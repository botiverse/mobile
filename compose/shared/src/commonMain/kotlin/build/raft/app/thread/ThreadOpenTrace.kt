@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.data.MOBILE_THREAD_OPEN_TRACE_NAME
import build.raft.app.data.RaftWebEventRecord
import build.raft.app.data.RaftWebSpanRecord
import build.raft.app.fill
import build.raft.app.get
import build.raft.app.model.raftEpochMillisUtcIso
import build.raft.app.offset
import build.raft.app.origin
import build.raft.app.randomTraceHex
import build.raft.app.toJsonObject
import build.raft.app.traceId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.time.TimeSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Open-path jitter tracing, phase 1 (#proj-mobile:#199): how a thread / channel open settles, and
 * every user-visible move of its message list until it does.
 *
 * One [ThreadOpenTraceSession] per sampled open (trace_sample flags, RaftTraceSampling.kt), observe-only: it reads
 * the list's layout once per frame and never scrolls. It ends when the open is stable (positioned,
 * the network answer applied, then [ThreadOpenStableQuietMs] without a shift), the user touches the
 * list, another open replaces it, the page leaves, or after [ThreadOpenTimeoutMs]. Then it writes
 * an `open_trace_summary` line and up to [ThreadOpenMaxShiftRecords] `open_trace_shift` lines to the
 * diagnostics log and uploads the `mobile.thread_open` span with its `mobile.thread_open.shift`
 * events (privacy mode permitting, RaftClientTraceEvents).
 *
 * A shift is a frame where a row on screen in both frames moved by at least [ThreadOpenShiftMinDp]
 * (or every row was replaced: one viewport height) while the
 * user was not touching the list (they would have ended the session). Its cause is the viewport
 * owner that scrolled in that frame ([ThreadViewportOwnerTag], noted at the list's viewport writers),
 * else what changed: [ThreadOpenShiftCause].
 */
internal const val ThreadOpenStableQuietMs = 600L
internal const val ThreadOpenTimeoutMs = 8_000L
internal const val ThreadOpenShiftMinDp = 2f
internal const val ThreadOpenMaxShiftRecords = 20

/** Rows compared frame to frame; a thread viewport shows far fewer. Fixed, so a frame allocates nothing. */
internal const val ThreadOpenMaxTrackedRows = 64

/** A reopen of the same view this soon after the last one ended is reported (`reopen_same_view_within_ms`). */
internal const val ThreadOpenReopenWindowMs = 10_000L

internal const val ThreadOpenShiftEventName = "mobile.thread_open.shift"

/**
 * Who issued a programmatic scroll of the thread list (the viewport writers in ThreadMessagesList,
 * RaftThreadImeLayout and the controller's command executor). Observe-only labels.
 */
internal object ThreadViewportOwnerTag {
    const val InitialBottomRetry = "initial_bottom_retry"
    const val FollowLatest = "follow_latest"
    const val FocusedReanchor = "focused_reanchor"
    const val OriginCorrection = "origin_correction"
    const val TailLayoutAnchor = "tail_layout_anchor"

    /** The task head's editor stayed in place while the viewport changed size (raftThreadTaskHeadEditAnchor). */
    const val TaskHeadEditAnchor = "task_head_edit_anchor"
    const val ImeCorrection = "ime_correction"
    const val OlderRestore = "older_restore"
    const val NewerSettle = "newer_settle"
    const val RenderedTail = "rendered_tail"
    const val JumpPill = "jump_pill"
    const val Top = "top"
    const val AnchorRestore = "anchor_restore"
    const val AdaptiveRestore = "adaptive_restore"
    const val LongMessageToggle = "long_message_toggle"

    /** The typing / working line came or went while the list rested on its end (ThreadMessagesList). */
    const val TypingLineEnd = "typing_line_end"

    /** A conversation opened on its newest message follows the ones that arrive (ThreadFocusedTailFollow). */
    const val FocusedTailFollow = "focused_tail_follow"

    /** The reading anchor kept the anchored row's top in place across an in-place row height change (ThreadReadingAnchorKeeper). */
    const val ReadingAnchor = "reading_anchor"

    /** Initial focus re-placed after timeline viewport height changed before user scroll (ThreadTimelinePlacement). */
    const val FocusedResize = "focused_resize"
}

/** A shift's cause when no viewport owner scrolled in its frame. */
internal object ThreadOpenShiftCause {
    const val ContentInsert = "content_mutation:insert"
    const val ContentReplace = "content_mutation:replace"
    const val ContentRowHeight = "content_mutation:row_height"
    const val InsetViewport = "inset:viewport"
    const val InsetPadding = "inset:padding"
    const val WidthChange = "width_change"
    const val FontScale = "font_scale"
    const val Unknown = "unknown"
}

/**
 * Bounded low-cardinality kind of the row with the largest height delta (`max_row_delta_dp`)
 * during a `mobile.thread_open.shift` frame (`#proj-mobile:c4c0c505`).
 *
 * Omitted when `rows_resized == 0`; falls back to [Unknown] whenever `rows_resized > 0` and
 * the row key cannot be resolved, so an absent `row_kind` strictly means `rows_resized == 0`.
 * Precedence for multi-content message rows (most likely to arrive late and expand height):
 * `artifact_card > action_card > message_card > media > file > quote_reply > system > text`.
 */
internal object ThreadOpenShiftRowKind {
    const val ArtifactCard = "artifact_card"
    const val ActionCard = "action_card"
    const val MessageCard = "message_card"
    const val Media = "media"
    const val File = "file"
    const val QuoteReply = "quote_reply"
    const val System = "system"
    const val Text = "text"
    const val ChromeBottomPadding = "chrome_bottom_padding"
    const val ChromeOlderBoundary = "chrome_older_boundary"
    const val ChromeNewerBoundary = "chrome_newer_boundary"
    const val ChromeOriginPlaceholder = "chrome_origin_placeholder"
    const val ChromeLoadingEmpty = "chrome_loading_empty"
    const val Unknown = "unknown"
}

internal enum class ThreadOpenMilestone(val wire: String) {
    TransitionEnd("transition_end"),
    FirstFrame("first_frame"),
    CacheRowsShown("cache_rows_shown"),
    NetworkApplied("network_applied"),
    TargetPositioned("target_positioned"),
    Stable("stable"),
}

internal enum class ThreadOpenEnd(val wire: String) {
    Stable("stable"),
    UserTookOver("user_took_over"),
    Superseded("superseded"),
    Left("left"),
    Timeout("timeout"),
}

/** The list rows of one frame, read in place (no copies): LazyListLayoutInfo in production. */
internal interface ThreadOpenFrameRows {
    val count: Int
    val totalItems: Int
    val viewportWidth: Int
    val viewportHeight: Int
    val contentPadding: Int

    fun key(index: Int): Any

    fun offset(index: Int): Int

    fun size(index: Int): Int

    /** Bounded [ThreadOpenShiftRowKind] for [key]; called only on shift frames with `rows_resized > 0`. */
    fun rowKind(key: Any): String = ThreadOpenShiftRowKind.Unknown

    /**
     * Whether [key] is a persistent non-content chrome sentinel (e.g. bottom scroll padding or
     * pagination boundary) that can stay visible across a full-page content replacement. Persistent
     * chrome rows still contribute to `deltaPx` and `rows_resized`, but do not count as content
     * overlap when classifying `content_mutation:replace`.
     */
    fun isPersistentChromeKey(key: Any): Boolean = false

    /** The message id a row [key] shows, null for structural rows (or when unknown). */
    fun messageId(key: Any): String? = null
}

/** Everything else a frame reads; one instance per recorder, refilled every frame. */
internal class ThreadOpenFrameInputs {
    var density: Float = 1f
    var userTouching: Boolean = false
    var pageLeaving: Boolean = false
    var pageInMotion: Boolean = false
    var positioned: Boolean = false
    var typeScaleKey: Int = 0
    var ownerScrollCount: Int = 0
    var ownerTag: String = ThreadOpenShiftCause.Unknown
    var ownerAttempt: Int = 0

    // The payload the list renders.
    var status: String = "loading"
    var originStatus: String = "none"
    var messageRows: Int = 0
    var durableLastKnown: Boolean = false
    var backgroundRefreshing: Boolean = false
    var mainLoadFailed: Boolean = false
    /** Unified Message Sync Engine Phase 1b: count of simultaneously visible loading placeholders on this frame. */
    var visibleLoadingPlaceholderCount: Int = 0
    /** Unified Message Sync Engine Phase 1b: true once the reply thread's origin parent message is rendered. */
    var hasOriginContent: Boolean = false

    /** The newest loaded message's id (#proj-mobile:#601: what the list was positioned on). */
    var newestMessageId: String? = null

    /** Loaded messages newer than the one with this id; -1 when it is no longer loaded. Set once per recorder. */
    var messagesNewerThan: (String) -> Int = { -1 }

    /** Loaded rows whose list key is held across a change of their fields (ThreadMessageListKeys.heldKeyRows). */
    var heldKeyRows: Int = 0

    /** The durable stand-in is known to miss newer messages (ThreadOpenGapHold.sawTailGap). */
    var tailGapKnown: Boolean = false

    /** How long the open gap hold delayed the initial positioning (0 = no hold). */
    var revealHeldMs: Long = 0L

    /** How the open gap hold ended ([ThreadOpenGapHoldEnd]), null while none ended. */
    var gapHoldEnd: String? = null

    /** #proj-mobile:#687: durable stand-in came solely from Activity/preview seed (0 canonical SQLite rows). */
    var durableSeedOnly: Boolean = false

    /** #proj-mobile:#687: Activity/preview seed was appended past stored SQLite rows. */
    var durableSeedAppended: Boolean = false
}

/** One process-wide monotonic clock for every session, so reopen gaps compare. */
internal object ThreadOpenClock {
    private val origin = TimeSource.Monotonic.markNow()

    fun nowMs(): Long = origin.elapsedNow().inWholeMilliseconds
}

/** The last few ended opens (view key hash, end time), in memory only: never uploaded or logged. */
internal object ThreadOpenReopenMemory {
    private const val Slots = 4
    private val keys = IntArray(Slots)
    private val ends = LongArray(Slots) { Long.MIN_VALUE }
    private var next = 0

    fun reopenGapMs(viewKey: String, nowMs: Long): Long? {
        val hash = viewKey.hashCode()
        var best: Long? = null
        for (i in 0 until Slots) {
            if (ends[i] == Long.MIN_VALUE || keys[i] != hash) continue
            val gap = nowMs - ends[i]
            if (gap in 0..ThreadOpenReopenWindowMs && (best == null || gap < best)) best = gap
        }
        return best
    }

    fun ended(viewKey: String, nowMs: Long) {
        keys[next] = viewKey.hashCode()
        ends[next] = nowMs
        next = (next + 1) % Slots
    }

    internal fun clearForTest() {
        ends.fill(Long.MIN_VALUE)
        next = 0
    }
}

internal class ThreadOpenTraceSession(
    /** `channel` / `dm` / `thread` (RaftThreadSurfaceKind). */
    val surfaceKind: String,
    /** `focused` (aimed at a message) or `latest`. */
    val openKind: String,
    val sampleRate: Double,
    /** The flag-resolution rule that admitted it: `trace_sample` (a flag decided) or `trace_sample_default`. */
    val recordCondition: String,
    private val viewKey: String,
    private val nowMs: () -> Long = ThreadOpenClock::nowMs,
    private val nowEpochMs: () -> Long,
    random: Random = Random,
    val appBuild: String? = null,
    val layoutMode: String? = null,
) {
    val traceId: String = randomTraceHex(16, random)
    val spanId: String = randomTraceHex(8, random)
    private val startMs = nowMs()
    private val startEpochMs = nowEpochMs()
    val reopenSameViewWithinMs: Long? = ThreadOpenReopenMemory.reopenGapMs(viewKey, startMs)

    private val milestones = LongArray(ThreadOpenMilestone.entries.size) { -1L }
    var end: ThreadOpenEnd? = null
        private set
    private var endMs = -1L
    private var phase = "open"
    var cache: String = ""
        private set
    var networkResult: String = "none"
        private set
    private var sawRefresh = false
    private var sawInMotion = false

    // Frame-to-frame rows (double buffer, swapped each frame).
    private var prevKeys = arrayOfNulls<Any>(ThreadOpenMaxTrackedRows)
    private var prevOffsets = IntArray(ThreadOpenMaxTrackedRows)
    private var prevSizes = IntArray(ThreadOpenMaxTrackedRows)
    private var prevCount = -1
    private var prevHasContent = false
    private var curKeys = arrayOfNulls<Any>(ThreadOpenMaxTrackedRows)
    private var prevIds = arrayOfNulls<String>(ThreadOpenMaxTrackedRows)
    private var curIds = arrayOfNulls<String>(ThreadOpenMaxTrackedRows)
    private var curOffsets = IntArray(ThreadOpenMaxTrackedRows)
    private var curSizes = IntArray(ThreadOpenMaxTrackedRows)
    private var prevTotal = -1
    private var prevWidth = -1
    private var prevHeight = -1
    private var prevPadding = -1
    private var prevTypeScale = 0
    private var prevOwnerScrolls = -1
    private var previousFrameShift = false
    private var lastShiftMs = -1L
    private var previousContentFrameShift = false
    private var lastContentCause: String? = null
    private var currentContentShiftDp = 0f

    // Score.
    var shiftCount = 0
        private set
    var shiftSumDp = 0f
        private set
    var shiftMaxDp = 0f
        private set
    private var shiftViewportHeights = 0f
    var shiftsAfterPositioned = 0
        private set

    // #proj-mobile:#687: parallel content-row-only shift score (excludes persistent chrome rows
    // such as BottomScrollPadding / OlderBoundary / NewerBoundary while keeping legacy shift_*
    // unchanged for dashboard trend continuity).
    var contentShiftCount = 0
        private set
    var contentShiftSumDp = 0f
        private set
    var contentShiftMaxDp = 0f
        private set
    var contentShiftsAfterPositioned = 0
        private set

    // Unified Message Sync Engine Phase 1b metrics (RFC v8 §5):
    // TTFC (`first_content_ms`) and visible loading placeholder counts.
    var firstContentMs: Long? = null
        private set
    var firstFrameLoadingPlaceholderCount: Int = 0
        private set
    var maxVisibleLoadingPlaceholderCount: Int = 0
        private set
    private var observedFirstFrame = false

    // #proj-mobile:#601: what a post-positioning insert / replace is made of.
    /** Visible rows that came back under another key in the next frame (the same message, re-keyed). */
    var rekeyedRows = 0
        private set
    /** Most loaded rows whose key was held across a field change in any frame. */
    var maxHeldKeyRows = 0
        private set
    private var positionedNewestId: String? = null
    /**
     * Messages the network answer put below the newest message the list was positioned on (the
     * cached tail's staleness): null when not positioned before the answer, -1 when that message
     * was no longer loaded (more than a page arrived, or the window was swapped).
     */
    var tailGapRows: Int? = null
        private set
    /** #proj-mobile:#601: the stand-in was known to miss newer messages in some frame. */
    var tailGapKnown = false
        private set
    var revealHeldMs = 0L
        private set
    var gapHoldEnd: String? = null
        private set
    /** #proj-mobile:#687: latched when `cache == "durable"` — true iff stand-in had 0 canonical SQLite rows. */
    var durableSeedOnly = false
        private set
    /** #proj-mobile:#687: latched when `cache == "durable"` — true iff seed/preview rows were appended past SQLite tail. */
    var durableSeedAppended = false
        private set

    // The first [ThreadOpenMaxShiftRecords] shifts.
    private val shiftT = IntArray(ThreadOpenMaxShiftRecords)
    private val shiftDelta = FloatArray(ThreadOpenMaxShiftRecords)
    private val shiftContentDelta = FloatArray(ThreadOpenMaxShiftRecords)
    private val shiftPhase = arrayOfNulls<String>(ThreadOpenMaxShiftRecords)
    private val shiftRowsResized = IntArray(ThreadOpenMaxShiftRecords)
    private val shiftMaxRowDelta = FloatArray(ThreadOpenMaxShiftRecords)
    private val shiftRowKind = arrayOfNulls<String>(ThreadOpenMaxShiftRecords)
    private val shiftPaddingDelta = FloatArray(ThreadOpenMaxShiftRecords)
    private val shiftViewportDelta = FloatArray(ThreadOpenMaxShiftRecords)
    private val shiftCause = arrayOfNulls<String>(ThreadOpenMaxShiftRecords)
    private val shiftAttempt = IntArray(ThreadOpenMaxShiftRecords)
    private var lastCause: String? = null

    val ended: Boolean
        get() = end != null

    private var reported = false

    /** Writes the lines and uploads (set by the page that owns the session; ThreadOpenTraceRecorder.kt). */
    var reporter: ((ThreadOpenTraceSession) -> Unit)? = null

    /** Ends at [reason] if still open, then reports (once). */
    fun finishAndReport(reason: ThreadOpenEnd) {
        finish(reason)
        reporter?.invoke(this)
    }

    /** True once, for the one caller that reports this session (log lines + upload). */
    fun claimReport(): Boolean {
        if (end == null || reported) return false
        reported = true
        return true
    }

    fun milestoneMs(milestone: ThreadOpenMilestone): Long? = milestones[milestone.ordinal].takeIf { it >= 0 }

    private fun mark(milestone: ThreadOpenMilestone, t: Long) {
        if (milestones[milestone.ordinal] >= 0) return
        milestones[milestone.ordinal] = t
        phase = milestone.wire
    }

    /** One frame. Allocates nothing; a no-op once ended. */
    fun onFrame(rows: ThreadOpenFrameRows, inputs: ThreadOpenFrameInputs) {
        if (end != null) return
        val t = nowMs() - startMs
        if (inputs.pageLeaving) return finish(ThreadOpenEnd.Left, t)
        if (inputs.userTouching) return finish(ThreadOpenEnd.UserTookOver, t)
        mark(ThreadOpenMilestone.FirstFrame, t)
        if (inputs.pageInMotion) sawInMotion = true else if (sawInMotion) mark(ThreadOpenMilestone.TransitionEnd, t)
        val positionedBefore = milestones[ThreadOpenMilestone.TargetPositioned.ordinal] >= 0
        val networkBefore = milestones[ThreadOpenMilestone.NetworkApplied.ordinal] >= 0
        observeContent(inputs, t)
        if (inputs.positioned && !positionedBefore) {
            mark(ThreadOpenMilestone.TargetPositioned, t)
            if (!networkBefore) positionedNewestId = inputs.newestMessageId
        }
        if (!networkBefore && positionedBefore && milestones[ThreadOpenMilestone.NetworkApplied.ordinal] >= 0) {
            tailGapRows = positionedNewestId?.let(inputs.messagesNewerThan)
        }
        if (inputs.heldKeyRows > maxHeldKeyRows) maxHeldKeyRows = inputs.heldKeyRows
        if (inputs.tailGapKnown) tailGapKnown = true
        if (inputs.revealHeldMs > revealHeldMs) revealHeldMs = inputs.revealHeldMs
        if (gapHoldEnd == null) gapHoldEnd = inputs.gapHoldEnd
        observeRows(rows, inputs, t)
        val positionedAt = milestones[ThreadOpenMilestone.TargetPositioned.ordinal]
        val networkAt = milestones[ThreadOpenMilestone.NetworkApplied.ordinal]
        val settledWithoutNetwork =
            networkAt < 0 &&
                !sawRefresh &&
                !inputs.backgroundRefreshing &&
                !inputs.durableLastKnown &&
                inputs.status.isNotBlank() &&
                inputs.status != "loading" &&
                inputs.originStatus != "loading"
        if (positionedAt >= 0 && (networkAt >= 0 || settledWithoutNetwork)) {
            val readyAt = if (networkAt >= 0) max(positionedAt, networkAt) else positionedAt
            val quietSince = max(readyAt, lastShiftMs)
            if (t - quietSince >= ThreadOpenStableQuietMs) {
                mark(ThreadOpenMilestone.Stable, t)
                return finish(ThreadOpenEnd.Stable, t)
            }
        }
        if (t >= ThreadOpenTimeoutMs) finish(ThreadOpenEnd.Timeout, t)
    }

    /** Cache first frame and network answer, from the payload the list renders. */
    private fun observeContent(inputs: ThreadOpenFrameInputs, t: Long) {
        val placeholders = inputs.visibleLoadingPlaceholderCount.coerceAtLeast(0)
        if (!observedFirstFrame) {
            observedFirstFrame = true
            firstFrameLoadingPlaceholderCount = placeholders
        }
        if (placeholders > maxVisibleLoadingPlaceholderCount) {
            maxVisibleLoadingPlaceholderCount = placeholders
        }
        if (firstContentMs == null && (inputs.messageRows > 0 || inputs.hasOriginContent)) {
            firstContentMs = t
        }
        val statusLoading = inputs.status == "loading"
        val originLoading = inputs.originStatus == "loading"
        val refreshing = inputs.backgroundRefreshing || statusLoading || originLoading
        if (cache.isEmpty() && inputs.messageRows > 0) {
            cache =
                when {
                    inputs.durableLastKnown -> "durable"
                    statusLoading -> "seed"
                    sawRefresh && !inputs.backgroundRefreshing -> "none"
                    else -> "memory"
                }
            if (cache == "durable") {
                durableSeedOnly = inputs.durableSeedOnly
                durableSeedAppended = inputs.durableSeedAppended
            }
            if (cache != "none") mark(ThreadOpenMilestone.CacheRowsShown, t)
        }
        if (refreshing) sawRefresh = true
        if (networkResult == "none" && !refreshing && (sawRefresh || inputs.mainLoadFailed)) {
            networkResult = if (inputs.mainLoadFailed) "failed" else "applied"
            mark(ThreadOpenMilestone.NetworkApplied, t)
        }
    }

    private fun observeRows(rows: ThreadOpenFrameRows, inputs: ThreadOpenFrameInputs, t: Long) {
        val count = minOf(rows.count, ThreadOpenMaxTrackedRows)
        var curHasContent = false
        for (i in 0 until count) {
            val key = rows.key(i)
            curKeys[i] = key
            curOffsets[i] = rows.offset(i)
            curSizes[i] = rows.size(i)
            curIds[i] = rows.messageId(key)
            if (!rows.isPersistentChromeKey(key)) curHasContent = true
        }
        val total = rows.totalItems
        val width = rows.viewportWidth
        val height = rows.viewportHeight
        val padding = rows.contentPadding
        if (prevCount > 0 && count > 0) {
            // The largest move of a row on screen in both frames (CLS-like: a row growing pushes
            // its neighbours; a scroll moves them all).
            var deltaPx = 0
            var contentDeltaPx = 0
            var commonAny = false
            var commonContent = false
            var rowsResized = 0
            var maxRowDeltaPx = 0
            var maxRowKey: Any? = null
            for (i in 0 until count) {
                val key = curKeys[i] ?: continue
                val p = indexOfPrevious(key)
                if (p < 0) {
                    val id = curIds[i]
                    if (id != null && indexOfPreviousId(id, count) >= 0) rekeyedRows += 1
                    continue
                }
                commonAny = true
                val isChrome = rows.isPersistentChromeKey(key)
                if (!isChrome) commonContent = true
                val moved = abs(curOffsets[i] - prevOffsets[p])
                if (moved > deltaPx) deltaPx = moved
                if (!isChrome && moved > contentDeltaPx) contentDeltaPx = moved
                val sizeDelta = abs(curSizes[i] - prevSizes[p])
                if (sizeDelta > 0) {
                    rowsResized += 1
                    if (sizeDelta > maxRowDeltaPx) {
                        maxRowDeltaPx = sizeDelta
                        maxRowKey = key
                    }
                }
            }
            val replaced =
                if (prevHasContent && curHasContent) {
                    !commonContent
                } else {
                    !commonAny
                }
            val movedPx = if (replaced) height else deltaPx
            val contentMovedPx =
                if (replaced && (prevHasContent || curHasContent)) {
                    height
                } else {
                    contentDeltaPx
                }
            val density = if (inputs.density > 0f) inputs.density else 1f
            val movedDp = movedPx / density
            val contentMovedDp = contentMovedPx / density
            val effectiveContentMovedDp = if (contentMovedDp >= ThreadOpenShiftMinDp) contentMovedDp else 0f
            if (movedDp >= ThreadOpenShiftMinDp) {
                val ownerScrolled = prevOwnerScrolls >= 0 && inputs.ownerScrollCount != prevOwnerScrolls
                val cause =
                    when {
                        ownerScrolled -> inputs.ownerTag
                        inputs.typeScaleKey != prevTypeScale -> ThreadOpenShiftCause.FontScale
                        width != prevWidth -> ThreadOpenShiftCause.WidthChange
                        height != prevHeight -> ThreadOpenShiftCause.InsetViewport
                        padding != prevPadding -> ThreadOpenShiftCause.InsetPadding
                        replaced -> ThreadOpenShiftCause.ContentReplace
                        total != prevTotal -> ThreadOpenShiftCause.ContentInsert
                        rowsResized > 0 -> ThreadOpenShiftCause.ContentRowHeight
                        else -> ThreadOpenShiftCause.Unknown
                    }
                val paddingDeltaDp = if (prevPadding >= 0 && padding != prevPadding) (padding - prevPadding) / density else 0f
                val viewportDeltaDp = if (prevHeight >= 0 && height != prevHeight) (height - prevHeight) / density else 0f
                val rowKind =
                    if (rowsResized > 0) {
                        maxRowKey?.let(rows::rowKind) ?: ThreadOpenShiftRowKind.Unknown
                    } else {
                        null
                    }
                recordShift(
                    t = t,
                    movedDp = movedDp,
                    contentMovedDp = effectiveContentMovedDp,
                    rowsResized = rowsResized,
                    maxRowDeltaDp = maxRowDeltaPx / density,
                    rowKind = rowKind,
                    paddingDeltaDp = paddingDeltaDp,
                    viewportDeltaDp = viewportDeltaDp,
                    viewportHeight = height,
                    movedPx = movedPx,
                    cause = cause,
                    attempt = if (ownerScrolled) inputs.ownerAttempt else 0,
                )
            } else {
                previousFrameShift = false
                previousContentFrameShift = false
                currentContentShiftDp = 0f
            }
        }
        // Swap buffers: this frame becomes the previous one.
        val k = prevKeys; prevKeys = curKeys; curKeys = k
        val o = prevOffsets; prevOffsets = curOffsets; curOffsets = o
        val s = prevSizes; prevSizes = curSizes; curSizes = s
        val ids = prevIds; prevIds = curIds; curIds = ids
        for (i in count until ThreadOpenMaxTrackedRows) {
            if (prevKeys[i] == null) break
            prevKeys[i] = null
            prevIds[i] = null
        }
        prevCount = count
        prevHasContent = curHasContent
        prevTotal = total
        prevWidth = width
        prevHeight = height
        prevPadding = padding
        prevTypeScale = inputs.typeScaleKey
        prevOwnerScrolls = inputs.ownerScrollCount
    }

    private fun indexOfPrevious(key: Any?): Int {
        for (j in 0 until prevCount) if (prevKeys[j] == key) return j
        return -1
    }

    /** A previous-frame row showing message [id] whose key is gone from this frame. */
    private fun indexOfPreviousId(id: String, curCount: Int): Int {
        for (j in 0 until prevCount) {
            if (prevIds[j] != id) continue
            val previousKey = prevKeys[j]
            var stillShown = false
            for (i in 0 until curCount) {
                if (curKeys[i] == previousKey) {
                    stillShown = true
                    break
                }
            }
            if (!stillShown) return j
        }
        return -1
    }

    /**
     * Consecutive shifting frames with one cause (an animated scroll, a row growing over a few
     * frames) are one shift: what the eye sees as one move.
     */
    private fun recordShift(
        t: Long,
        movedDp: Float,
        contentMovedDp: Float,
        rowsResized: Int,
        maxRowDeltaDp: Float,
        rowKind: String?,
        paddingDeltaDp: Float,
        viewportDeltaDp: Float,
        viewportHeight: Int,
        movedPx: Int,
        cause: String,
        attempt: Int,
    ) {
        if (contentMovedDp >= ThreadOpenShiftMinDp) {
            contentShiftSumDp += contentMovedDp
            val mergeContent = previousContentFrameShift && lastContentCause == cause
            previousContentFrameShift = true
            if (mergeContent) {
                currentContentShiftDp += contentMovedDp
            } else {
                lastContentCause = cause
                contentShiftCount += 1
                if (milestones[ThreadOpenMilestone.TargetPositioned.ordinal] >= 0) contentShiftsAfterPositioned += 1
                currentContentShiftDp = contentMovedDp
            }
            if (currentContentShiftDp > contentShiftMaxDp) contentShiftMaxDp = currentContentShiftDp
        } else {
            previousContentFrameShift = false
            currentContentShiftDp = 0f
        }
        lastShiftMs = t
        if (viewportHeight > 0) shiftViewportHeights += movedPx.toFloat() / viewportHeight
        shiftSumDp += movedDp
        val merge = previousFrameShift && lastCause == cause
        previousFrameShift = true
        if (merge) {
            val slot = shiftCount - 1
            if (slot < ThreadOpenMaxShiftRecords) {
                shiftDelta[slot] += movedDp
                shiftContentDelta[slot] += contentMovedDp
                shiftRowsResized[slot] += rowsResized
                if (maxRowDeltaDp > shiftMaxRowDelta[slot]) {
                    shiftMaxRowDelta[slot] = maxRowDeltaDp
                    if (rowsResized > 0) {
                        shiftRowKind[slot] = rowKind ?: ThreadOpenShiftRowKind.Unknown
                    }
                } else if (shiftRowKind[slot] == null && rowsResized > 0) {
                    shiftRowKind[slot] = rowKind ?: ThreadOpenShiftRowKind.Unknown
                }
                shiftPaddingDelta[slot] += paddingDeltaDp
                shiftViewportDelta[slot] += viewportDeltaDp
                if (shiftDelta[slot] > shiftMaxDp) shiftMaxDp = shiftDelta[slot]
            } else if (movedDp > shiftMaxDp) {
                shiftMaxDp = movedDp
            }
            return
        }
        lastCause = cause
        val slot = shiftCount
        shiftCount += 1
        if (milestones[ThreadOpenMilestone.TargetPositioned.ordinal] >= 0) shiftsAfterPositioned += 1
        if (movedDp > shiftMaxDp) shiftMaxDp = movedDp
        if (slot >= ThreadOpenMaxShiftRecords) return
        shiftT[slot] = t.toInt()
        shiftDelta[slot] = movedDp
        shiftContentDelta[slot] = contentMovedDp
        shiftPhase[slot] = phase
        shiftRowsResized[slot] = rowsResized
        shiftMaxRowDelta[slot] = maxRowDeltaDp
        shiftRowKind[slot] = if (rowsResized > 0) (rowKind ?: ThreadOpenShiftRowKind.Unknown) else null
        shiftPaddingDelta[slot] = paddingDeltaDp
        shiftViewportDelta[slot] = viewportDeltaDp
        shiftCause[slot] = cause
        shiftAttempt[slot] = attempt
    }

    /** Ends the session (once). [ThreadOpenEnd.Superseded] / [ThreadOpenEnd.Left] come from the page. */
    fun finish(reason: ThreadOpenEnd, t: Long = nowMs() - startMs) {
        if (end != null) return
        end = reason
        endMs = t
        ThreadOpenReopenMemory.ended(viewKey, startMs + t)
    }

    val recordedShifts: Int
        get() = minOf(shiftCount, ThreadOpenMaxShiftRecords)

    fun shiftCauseAt(index: Int): String? = shiftCause.getOrNull(index)?.takeIf { index < recordedShifts }

    fun shiftDeltaDpAt(index: Int): Float = shiftDelta[index]

    fun shiftContentDeltaDpAt(index: Int): Float = shiftContentDelta[index]

    fun shiftPhaseAt(index: Int): String? = shiftPhase[index]

    fun shiftAttemptAt(index: Int): Int = shiftAttempt[index]

    fun shiftRowKindAt(index: Int): String? = shiftRowKind.getOrNull(index)?.takeIf { index < recordedShifts }

    fun shiftPaddingDeltaDpAt(index: Int): Float = shiftPaddingDelta[index]

    fun shiftViewportDeltaDpAt(index: Int): Float = shiftViewportDelta[index]

    val timeToStableMs: Long?
        get() = milestoneMs(ThreadOpenMilestone.Stable)

    val durationMs: Long
        get() = endMs

    private fun Float.oneDecimal(): Double = (this * 10f).roundToInt() / 10.0

    /** Span attributes (also the summary line's fields). Ids: only the random trace id. */
    fun summaryAttrs(): Map<String, Any> =
        buildMap {
            put("surface_kind", surfaceKind)
            put("open_kind", openKind)
            appBuild?.trim()?.takeIf { it.isNotEmpty() }?.let { put("app_build", it) }
            layoutMode?.trim()?.takeIf { it.isNotEmpty() }?.let { put("layout_mode", it) }
            put("end", end?.wire ?: "open")
            put("duration_ms", endMs)
            put("cache", cache.ifEmpty { "none" })
            if (cache == "durable") {
                put("seed_only", durableSeedOnly)
                put("seed_appended", durableSeedAppended)
            }
            put("network_result", networkResult)
            ThreadOpenMilestone.entries.forEach { milestone -> milestoneMs(milestone)?.let { put("${milestone.wire}_ms", it) } }
            put("shift_count", shiftCount)
            put("shift_sum_dp", shiftSumDp.oneDecimal())
            put("shift_max_dp", shiftMaxDp.oneDecimal())
            put("shift_vh", ((shiftViewportHeights * 100f).roundToInt() / 100.0))
            put("shifts_after_positioned", shiftsAfterPositioned)
            put("content_shift_count", contentShiftCount)
            put("content_shift_sum_dp", contentShiftSumDp.oneDecimal())
            put("content_shift_max_dp", contentShiftMaxDp.oneDecimal())
            put("content_shifts_after_positioned", contentShiftsAfterPositioned)
            put("shifts_recorded", recordedShifts)
            timeToStableMs?.let { put("time_to_stable_ms", it) }
            firstContentMs?.let { put("first_content_ms", it) }
            put("visible_loading_placeholder_count", maxVisibleLoadingPlaceholderCount)
            put("rekeyed_rows", rekeyedRows)
            put("held_key_rows", maxHeldKeyRows)
            tailGapRows?.let { put("tail_gap_rows", it) }
            put("tail_gap_known", tailGapKnown)
            if (revealHeldMs > 0L) put("reveal_held_ms", revealHeldMs)
            gapHoldEnd?.let { put("gap_hold_end", it) }
            put("first_frame_loading_placeholder_count", firstFrameLoadingPlaceholderCount)
            put("preview_refetch_body_diff_changed", build.raft.app.network.sync.MessageSyncEngineMetrics.previewRefetchBodyDiffChangedCount)
            put("preview_refetch_body_diff_unchanged", build.raft.app.network.sync.MessageSyncEngineMetrics.previewRefetchBodyDiffUnchangedCount)
            put("db_auto_reset_count", build.raft.app.network.sync.MessageSyncEngineMetrics.dbAutoResetCount)
            reopenSameViewWithinMs?.let { put("reopen_same_view_within_ms", it) }
            put("sample_rate", sampleRate)
            put("record_condition", recordCondition)
        }

    fun shiftAttrs(index: Int): Map<String, Any> =
        buildMap {
            put("seq", index + 1)
            put("t_ms", shiftT[index])
            put("delta_dp", shiftDelta[index].oneDecimal())
            put("content_delta_dp", shiftContentDelta[index].oneDecimal())
            put("phase", shiftPhase[index] ?: "open")
            put("cause", shiftCause[index] ?: ThreadOpenShiftCause.Unknown)
            if (shiftAttempt[index] > 0) put("owner_attempt", shiftAttempt[index])
            put("rows_resized", shiftRowsResized[index])
            put("max_row_delta_dp", shiftMaxRowDelta[index].oneDecimal())
            if (shiftRowsResized[index] > 0) {
                put("row_kind", shiftRowKind[index] ?: ThreadOpenShiftRowKind.Unknown)
            }
            if (shiftPaddingDelta[index] != 0f) put("padding_delta_dp", shiftPaddingDelta[index].oneDecimal())
            if (shiftViewportDelta[index] != 0f) put("viewport_delta_dp", shiftViewportDelta[index].oneDecimal())
        }

    /** Diagnostics lines (kept in every build, RaftDiagnosticsVolume `open_trace_`). */
    fun diagnosticsLines(uploaded: Boolean): List<String> =
        buildList {
            add(
                "open_trace_summary trace_id=$traceId " +
                    summaryAttrs().entries.joinToString(" ") { (k, v) -> "$k=$v" } +
                    " uploaded=$uploaded",
            )
            for (i in 0 until recordedShifts) {
                add("open_trace_shift trace_id=$traceId " + shiftAttrs(i).entries.joinToString(" ") { (k, v) -> "$k=$v" })
            }
        }

    /** The `mobile.thread_open` span and its shift events (web-trace records). */
    fun traceRecords(): Pair<RaftWebSpanRecord, List<RaftWebEventRecord>> {
        val span =
            RaftWebSpanRecord(
                traceId = traceId,
                spanId = spanId,
                name = MOBILE_THREAD_OPEN_TRACE_NAME,
                startTime = raftEpochMillisUtcIso(startEpochMs),
                endTime = raftEpochMillisUtcIso(startEpochMs + max(endMs, 0L)),
                attrs = summaryAttrs().toJsonObject(),
            )
        val events =
            (0 until recordedShifts).map { i ->
                RaftWebEventRecord(
                    name = ThreadOpenShiftEventName,
                    time = raftEpochMillisUtcIso(startEpochMs + shiftT[i]),
                    traceId = traceId,
                    spanId = spanId,
                    attrs = shiftAttrs(i).toJsonObject(),
                )
            }
        return span to events
    }
}

private fun Map<String, Any>.toJsonObject(): JsonObject =
    JsonObject(
        mapValues { (_, value) ->
            when (value) {
                is Number -> JsonPrimitive(value)
                is Boolean -> JsonPrimitive(value)
                else -> JsonPrimitive(value.toString())
            }
        },
    )

/** The owner a controller command stands for when its dispatcher did not name itself. */
internal fun LazyViewportCommandTarget.openTraceOwnerTag(): String =
    when (this) {
        is LazyViewportCommandTarget.Top -> ThreadViewportOwnerTag.Top
        LazyViewportCommandTarget.Latest -> ThreadViewportOwnerTag.FollowLatest
        is LazyViewportCommandTarget.Anchor ->
            when (placement) {
                LazyViewportAnchorPlacement.ExactOffset -> ThreadViewportOwnerTag.AnchorRestore
                LazyViewportAnchorPlacement.Focused -> ThreadViewportOwnerTag.FocusedReanchor
                LazyViewportAnchorPlacement.RenderedBottom -> ThreadViewportOwnerTag.RenderedTail
                LazyViewportAnchorPlacement.FocusedThreadReplies -> ThreadViewportOwnerTag.JumpPill
            }
    }
