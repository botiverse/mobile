package build.raft.app.files

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAppSpacing
import build.raft.app.data.AttachmentPreviewContent
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.parseSharedAttachmentPreview
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.gesture.raftKeepsHorizontalDrags
import build.raft.designsystem.gesture.rememberRaftBackSwipeScroll
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

private val DiffPatchMimeTypes = setOf("text/x-diff", "text/x-patch", "application/x-patch")

/**
 * Web `isDiffPatchAttachment` (`packages/shared/src/attachmentPreview.ts:14-18`): `.diff` or
 * `.patch` filename extension, or a diff/patch MIME type.
 */
internal fun isDiffPatchAttachment(name: String, mimeType: String?): Boolean {
    val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (normalizedMime in DiffPatchMimeTypes) return true
    val ext = name.substringAfterLast('.', "").trim().lowercase()
    return ext == "diff" || ext == "patch"
}

/** Result of looking up `GET attachments/:id/preview?view=summary` for a diff/patch card. */
internal sealed interface RaftDiffSummaryLookup {
    data object Loading : RaftDiffSummaryLookup
    data class Stats(val diff: AttachmentPreviewContent.Diff) : RaftDiffSummaryLookup
    data object None : RaftDiffSummaryLookup
}

private sealed interface CachedDiffSummary {
    data class Found(val diff: AttachmentPreviewContent.Diff) : CachedDiffSummary
    data object Absent : CachedDiffSummary
}

/**
 * Session-scoped, in-flight-deduplicated cache for `GET attachments/:id/preview?view=summary`
 * (mirrors web `attachmentPreviewSummaryCache.ts`). Transient errors and `reason == "unavailable"`
 * are never pinned so a subsequent render or retry can recover. Cancellation of one caller cleans
 * up under [NonCancellable] and lets any still-active waiter retry rather than getting stuck in
 * [RaftDiffSummaryLookup.Loading].
 */
internal class RaftThreadAttachmentDiffSummaryHost(
    private val networkClient: RaftNetworkClient,
) {
    private val mutex = Mutex()
    private val cached = mutableMapOf<String, CachedDiffSummary>()
    private val inFlight = mutableMapOf<String, CompletableDeferred<AttachmentPreviewContent.Diff?>>()
    @Volatile
    private var cacheSnapshot: Map<String, CachedDiffSummary> = emptyMap()

    /** Lock-free read of an already-settled cache entry to avoid scroll-back flicker. */
    fun peekCached(attachmentId: String): RaftDiffSummaryLookup? {
        val cleanId = attachmentId.trim().takeIf { it.isNotEmpty() } ?: return RaftDiffSummaryLookup.None
        return when (val entry = cacheSnapshot[cleanId]) {
            is CachedDiffSummary.Found -> RaftDiffSummaryLookup.Stats(entry.diff)
            CachedDiffSummary.Absent -> RaftDiffSummaryLookup.None
            null -> null
        }
    }

    suspend fun loadDiffStats(attachmentId: String): AttachmentPreviewContent.Diff? {
        val cleanId = attachmentId.trim().takeIf { it.isNotEmpty() } ?: return null
        while (true) {
            var ownedDeferred: CompletableDeferred<AttachmentPreviewContent.Diff?>? = null
            val waitFor: CompletableDeferred<AttachmentPreviewContent.Diff?>? =
                mutex.withLock {
                    when (val entry = cached[cleanId]) {
                        is CachedDiffSummary.Found -> return entry.diff
                        CachedDiffSummary.Absent -> return null
                        null -> {
                            val existing = inFlight[cleanId]
                            if (existing != null) {
                                existing
                            } else {
                                val created = CompletableDeferred<AttachmentPreviewContent.Diff?>()
                                inFlight[cleanId] = created
                                ownedDeferred = created
                                null
                            }
                        }
                    }
                }
            if (waitFor != null) {
                try {
                    return waitFor.await()
                } catch (cancellation: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw cancellation
                    // Owner cancelled while we are still active; loop to take over or read cache.
                    continue
                }
            }
            val deferred = ownedDeferred ?: return null
            return try {
                val response =
                    networkClient.request(
                        priority = DataRequestPriority.Background,
                        path = "attachments/$cleanId/preview",
                        query = listOf("view" to "summary"),
                    )
                val parsed =
                    if (response.isSuccessful) {
                        response.bodyText?.let(::parseSharedAttachmentPreview)
                    } else {
                        null
                    }
                val diff = parsed?.takeIf { it.isOk }?.content as? AttachmentPreviewContent.Diff
                val pinTerminal =
                    when {
                        diff != null -> CachedDiffSummary.Found(diff)
                        parsed != null && parsed.reason != "unavailable" -> CachedDiffSummary.Absent
                        else -> null
                    }
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (pinTerminal != null) {
                            cached[cleanId] = pinTerminal
                            cacheSnapshot = cached.toMap()
                        }
                        if (inFlight[cleanId] === deferred) {
                            inFlight.remove(cleanId)
                        }
                    }
                    deferred.complete(diff)
                }
                diff
            } catch (cancellation: CancellationException) {
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (inFlight[cleanId] === deferred) {
                            inFlight.remove(cleanId)
                        }
                    }
                    deferred.cancel(cancellation)
                }
                throw cancellation
            } catch (_: Throwable) {
                withContext(NonCancellable) {
                    mutex.withLock {
                        if (inFlight[cleanId] === deferred) {
                            inFlight.remove(cleanId)
                        }
                    }
                    deferred.complete(null)
                }
                null
            }
        }
    }
}

internal val LocalThreadAttachmentDiffSummaryHost =
    staticCompositionLocalOf<RaftThreadAttachmentDiffSummaryHost?> { null }

@Composable
internal fun rememberThreadAttachmentDiffSummary(
    attachmentId: String,
    name: String,
    mimeType: String?,
    enabled: Boolean,
): RaftDiffSummaryLookup {
    val host = LocalThreadAttachmentDiffSummaryHost.current
    val isDiff = remember(name, mimeType) { isDiffPatchAttachment(name, mimeType) }
    val initial =
        remember(attachmentId, isDiff, enabled, host) {
            if (!enabled || !isDiff || host == null) {
                RaftDiffSummaryLookup.None
            } else {
                host.peekCached(attachmentId) ?: RaftDiffSummaryLookup.Loading
            }
        }
    var lookup by remember(attachmentId, isDiff, enabled, host) { mutableStateOf(initial) }
    LaunchedEffect(attachmentId, isDiff, enabled, host) {
        if (!enabled || !isDiff || host == null) {
            lookup = RaftDiffSummaryLookup.None
            return@LaunchedEffect
        }
        host.peekCached(attachmentId)?.let { settled ->
            lookup = settled
            return@LaunchedEffect
        }
        lookup = RaftDiffSummaryLookup.Loading
        val stats = host.loadDiffStats(attachmentId)
        lookup = if (stats != null) RaftDiffSummaryLookup.Stats(stats) else RaftDiffSummaryLookup.None
    }
    return lookup
}

@Composable
internal fun localizedDiffPatchStatsMeta(diff: AttachmentPreviewContent.Diff): String {
    val filesLabel =
        stringResource(
            if (diff.files == 1) Res.string.thread_attachment_diff_files_one else Res.string.thread_attachment_diff_files_other,
            diff.files,
        )
    val hunksLabel =
        stringResource(
            if (diff.hunks == 1) Res.string.thread_attachment_diff_hunks_one else Res.string.thread_attachment_diff_hunks_other,
            diff.hunks,
        )
    return stringResource(
        Res.string.thread_attachment_diff_stats,
        filesLabel,
        hunksLabel,
        diff.additions,
        diff.deletions,
    )
}

internal enum class RaftUnifiedDiffLineKind {
    FileHeader,
    HunkHeader,
    Addition,
    Deletion,
    Context,
}

internal fun classifyUnifiedDiffLine(line: String): RaftUnifiedDiffLineKind =
    when {
        line.startsWith("diff --git ") ||
            line.startsWith("Index: ") ||
            line.startsWith("+++ ") ||
            line.startsWith("--- ") -> RaftUnifiedDiffLineKind.FileHeader
        line.startsWith("@@") -> RaftUnifiedDiffLineKind.HunkHeader
        line.startsWith("+") -> RaftUnifiedDiffLineKind.Addition
        line.startsWith("-") -> RaftUnifiedDiffLineKind.Deletion
        else -> RaftUnifiedDiffLineKind.Context
    }

/**
 * Computes unified diff summary counts directly from raw `.diff`/`.patch` text, matching server
 * `buildDiffPatchPreview` (`diff --git `, `Index: `, `+++ ` excluding `/dev/null`, and fallback
 * to `1` file when hunks/additions/deletions exist without file headers).
 */
private val DiffGitHeaderRegex = Regex("""^diff --git\s+a/(.+?)\s+b/(.+)$""")

internal fun computeUnifiedDiffStats(rawDiff: String): AttachmentPreviewContent.Diff {
    val files = linkedSetOf<String>()
    var hunks = 0
    var additions = 0
    var deletions = 0
    rawDiff.lineSequence().forEach { line ->
        when {
            line.startsWith("diff --git ") -> {
                val match = DiffGitHeaderRegex.matchEntire(line)
                val path =
                    if (match != null) {
                        match.groupValues[2].trim()
                    } else {
                        val tokens = line.removePrefix("diff --git ").trim().split(' ').filter { it.isNotBlank() }
                        (tokens.lastOrNull() ?: line).removePrefix("b/").removePrefix("a/")
                    }
                if (path.isNotBlank()) files += path
            }
            line.startsWith("Index: ") -> {
                val path = line.removePrefix("Index: ").trim()
                if (path.isNotBlank()) files += path
            }
            line.startsWith("+++ ") -> {
                val rawPath = line.removePrefix("+++ ").trim().substringBefore('\t')
                if (rawPath.isNotBlank() && rawPath != "/dev/null") {
                    files += rawPath.removePrefix("b/").removePrefix("a/")
                }
            }
            line.startsWith("@@") -> hunks++
            line.startsWith("+") && !line.startsWith("+++") -> additions++
            line.startsWith("-") && !line.startsWith("---") -> deletions++
        }
    }
    val fileCount =
        if (files.isEmpty() && (hunks > 0 || additions > 0 || deletions > 0)) {
            1
        } else {
            files.size
        }
    return AttachmentPreviewContent.Diff(
        files = fileCount,
        hunks = hunks,
        additions = additions,
        deletions = deletions,
    )
}

internal data class RaftUnifiedDiffVisualLine(
    val text: String,
    val kind: RaftUnifiedDiffLineKind,
    val isSplitLongLine: Boolean = false,
)

internal const val RaftFilePreviewDiffListTestTag = "raft_file_preview_diff_list"
internal const val RaftFilePreviewDiffHorizontalScrollTestTag = "raft_file_preview_diff_hscroll"
internal const val RaftDiffPreviewMaxSegmentChars = 1_000
internal val RaftDiffPreviewMaxCanvasWidthDp = 4_000.dp
internal const val RaftDiffPreviewMaxCanvasWidthPx = 16_384

private const val ComposeConstraints13BitMax = 8_190
private const val ComposeConstraints15BitMax = 32_766
private const val ComposeConstraints16BitMax = 65_534
private const val ComposeConstraints18BitMax = 262_142

/**
 * Splits unified-diff content into visual rows while preserving each original line's
 * [RaftUnifiedDiffLineKind]. Lines up to [maxSegmentChars] stay intact; ultra-long single lines
 * (e.g. minified bundles or snapshots in `.patch` files) are split into UTF-16 surrogate-safe
 * continuation rows so neither `TextMeasurer` nor a single `LazyColumn` item lays out an unbounded
 * paragraph.
 */
internal fun buildUnifiedDiffVisualLines(
    content: String,
    maxSegmentChars: Int = RaftDiffPreviewMaxSegmentChars,
): List<RaftUnifiedDiffVisualLine> {
    val segmentLimit = maxSegmentChars.coerceAtLeast(2)
    val result = mutableListOf<RaftUnifiedDiffVisualLine>()
    content.lineSequence().forEach { rawLine ->
        val kind = classifyUnifiedDiffLine(rawLine)
        if (rawLine.length <= segmentLimit) {
            result += RaftUnifiedDiffVisualLine(text = rawLine, kind = kind)
        } else {
            var start = 0
            while (start < rawLine.length) {
                var end = minOf(start + segmentLimit, rawLine.length)
                if (end < rawLine.length &&
                    end > start + 1 &&
                    rawLine[end - 1].isHighSurrogate() &&
                    rawLine[end].isLowSurrogate()
                ) {
                    end--
                }
                result +=
                    RaftUnifiedDiffVisualLine(
                        text = rawLine.substring(start, end),
                        kind = kind,
                        isSplitLongLine = true,
                    )
                start = end
            }
        }
    }
    return result
}

private fun isEastAsianWideBmpChar(ch: Char): Boolean {
    val code = ch.code
    return code in 0x1100..0x115F ||
        code in 0x2E80..0x9FFF ||
        code in 0xAC00..0xD7A3 ||
        code in 0xF900..0xFAFF ||
        code in 0xFE10..0xFE6F ||
        code in 0xFF01..0xFF60 ||
        code in 0xFFE0..0xFFE6
}

internal fun estimateDiffVisualColumns(line: String): Int {
    var cols = 0
    var i = 0
    while (i < line.length) {
        val ch = line[i]
        when {
            ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF' -> {
                i++
            }
            ch == '\t' -> {
                cols += 4
                i++
            }
            ch.isHighSurrogate() && i + 1 < line.length && line[i + 1].isLowSurrogate() -> {
                cols += 2
                i += 2
            }
            isEastAsianWideBmpChar(ch) -> {
                cols += 2
                i++
            }
            else -> {
                cols += 1
                i++
            }
        }
    }
    return cols
}

/**
 * Exact maximum finite width (in px) representable alongside [constraints]'s height in Compose
 * [Constraints], accounting for the shared 31-bit width+height budget and the reserved `Infinity`
 * sentinel in each bit-width bucket (`13/15/16/18` bits -> max finite `8,190 / 32,766 / 65,534 /
 * 262,142` px; never `262,143` or `65,535`).
 */
internal fun maxRepresentableConstraintsWidthPx(constraints: Constraints): Int {
    val heightVal =
        if (constraints.hasBoundedHeight) {
            constraints.maxHeight
        } else {
            constraints.minHeight
        }.coerceAtLeast(0)
    return when {
        heightVal <= ComposeConstraints13BitMax -> ComposeConstraints18BitMax
        heightVal <= ComposeConstraints15BitMax -> ComposeConstraints16BitMax
        heightVal <= ComposeConstraints16BitMax -> ComposeConstraints15BitMax
        heightVal <= ComposeConstraints18BitMax -> ComposeConstraints13BitMax
        else -> 0
    }
}

/**
 * Converts [px] to [Dp] guaranteed to satisfy `dp.roundToPx() <= maxPx` under [density], preventing
 * floating-point rounding from stepping +1 px across a Compose [Constraints] bit boundary.
 */
internal fun safePxToDpWithinLimit(
    px: Int,
    maxPx: Int,
    density: Density,
): Dp {
    val limit = maxPx.coerceAtLeast(0)
    val clampedPx = px.coerceIn(0, limit)
    if (clampedPx == 0) return 0.dp
    val candidate = with(density) { clampedPx.toDp() }
    if (with(density) { candidate.roundToPx() } <= limit) return candidate
    val steppedDown = with(density) { (clampedPx - 1).coerceAtLeast(0).toDp() }
    return if (with(density) { steppedDown.roundToPx() } <= limit) steppedDown else 0.dp
}

internal data class RaftDiffUnsplitLineMetrics(
    val index: Int,
    val asciiPrintableCount: Int,
    val tabCount: Int,
    val wideOrNonAsciiCount: Int,
) {
    /**
     * Sort key proportional to [upperBoundPx] (independent of font size and padding), allowing a
     * single `O(N)` classification pass and `O(N log N)` float-only sort per `content`.
     */
    val upperBoundUnits: Float
        get() = asciiPrintableCount * 1.05f + tabCount * 8f + wideOrNonAsciiCount * 3f

    fun upperBoundPx(
        maxAsciiCharWidthPx: Float,
        paddingAndBufferPx: Int,
    ): Float = upperBoundUnits * maxAsciiCharWidthPx.coerceAtLeast(1f) + paddingAndBufferPx.toFloat()

    /**
     * Conservative lower bound computed solely from printable ASCII (`0x20..0x7E`) so lines that
     * unconditionally exceed `effectiveMaxWidthPx` can be promoted to viewport-wrapping without
     * synchronous `TextMeasurer.measure` calls on the main thread.
     */
    fun lowerBoundPx(
        minAsciiCharWidthPx: Float,
        paddingAndBufferPx: Int,
    ): Float = asciiPrintableCount * (minAsciiCharWidthPx.coerceAtLeast(1f) * 0.95f) + paddingAndBufferPx.toFloat()
}

internal fun computeDiffUnsplitLineMetrics(
    index: Int,
    line: String,
): RaftDiffUnsplitLineMetrics {
    var asciiPrintable = 0
    var tabs = 0
    var wideOrNonAscii = 0
    var i = 0
    while (i < line.length) {
        val ch = line[i]
        when {
            ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF' || ch == '\r' || ch == '\n' -> {
                i++
            }
            ch == '\t' -> {
                tabs++
                i++
            }
            ch in '\u0020'..'\u007E' -> {
                asciiPrintable++
                i++
            }
            ch.isHighSurrogate() && i + 1 < line.length && line[i + 1].isLowSurrogate() -> {
                wideOrNonAscii++
                i += 2
            }
            else -> {
                wideOrNonAscii++
                i++
            }
        }
    }
    return RaftDiffUnsplitLineMetrics(
        index = index,
        asciiPrintableCount = asciiPrintable,
        tabCount = tabs,
        wideOrNonAsciiCount = wideOrNonAscii,
    )
}

internal fun buildUnsplitLineMetricsSortedDesc(
    visualLines: List<RaftUnifiedDiffVisualLine>,
): List<RaftDiffUnsplitLineMetrics> =
    visualLines.indices
        .asSequence()
        .filter { !visualLines[it].isSplitLongLine }
        .map { index -> computeDiffUnsplitLineMetrics(index, visualLines[index].text) }
        .filter { it.upperBoundUnits > 0f }
        .sortedByDescending { it.upperBoundUnits }
        .toList()

internal data class RaftDiffWidthPlan(
    val viewportWidthDp: Dp,
    val contentWidthDp: Dp,
    val viewportWidthPx: Int,
    val contentWidthPx: Int,
    val overflowWrappedIndices: Set<Int>,
) {
    val maxHorizontalOffsetPx: Int get() = (contentWidthPx - viewportWidthPx).coerceAtLeast(0)
    val canScrollHorizontally: Boolean get() = maxHorizontalOffsetPx > 0
}

internal fun resolveSafeDiffEffectiveMaxWidthPx(
    constraints: Constraints,
    density: Density,
    maxCanvasWidthDp: Dp = RaftDiffPreviewMaxCanvasWidthDp,
    maxCanvasWidthPx: Int = RaftDiffPreviewMaxCanvasWidthPx,
): Pair<Int, Int> {
    val constraintsLimitPx = maxRepresentableConstraintsWidthPx(constraints)
    val viewportWidthPx =
        (if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth)
            .coerceIn(0, constraintsLimitPx)
    val preferredCanvasPx =
        minOf(
            with(density) { maxCanvasWidthDp.toPx().toLong() },
            maxCanvasWidthPx.toLong(),
        ).coerceAtLeast(0L).coerceAtMost(constraintsLimitPx.toLong()).toInt()
    val effectiveMaxWidthPx = minOf(constraintsLimitPx, maxOf(viewportWidthPx, preferredCanvasPx))
    return viewportWidthPx to effectiveMaxWidthPx
}

internal fun resolveSafeDiffContentWidthDp(
    constraints: Constraints,
    measuredLongestWidthPx: Int,
    density: Density,
    maxCanvasWidthDp: Dp = RaftDiffPreviewMaxCanvasWidthDp,
    maxCanvasWidthPx: Int = RaftDiffPreviewMaxCanvasWidthPx,
): Dp {
    val (viewportWidthPx, effectiveMaxWidthPx) =
        resolveSafeDiffEffectiveMaxWidthPx(
            constraints = constraints,
            density = density,
            maxCanvasWidthDp = maxCanvasWidthDp,
            maxCanvasWidthPx = maxCanvasWidthPx,
        )
    val desiredWidthPx = maxOf(viewportWidthPx, measuredLongestWidthPx.coerceAtLeast(0))
    val targetWidthPx = desiredWidthPx.coerceIn(viewportWidthPx, effectiveMaxWidthPx)
    return safePxToDpWithinLimit(px = targetWidthPx, maxPx = effectiveMaxWidthPx, density = density)
}

/**
 * Resolves viewport width, horizontal canvas width, and which unsplit lines must wrap to the
 * viewport. Enforces the invariant that no diff row simultaneously wraps vertically and extends
 * wider than the viewport horizontally:
 * - Split ultra-long lines ([RaftUnifiedDiffVisualLine.isSplitLongLine]) never inflate
 *   `contentWidthDp` and always wrap within `viewportWidthDp`.
 * - Any unsplit line whose single-line measured width still exceeds the safe canvas cap (for
 *   example a 600–1,000 char line above `4,000.dp` or a line crossing Compose's shared 31-bit
 *   width+height budget in a tall viewport) is promoted to [RaftDiffWidthPlan.overflowWrappedIndices]
 *   and excluded from `contentWidthDp` so it also wraps within `viewportWidthDp`.
 * - Candidates are ordered strictly descending by [RaftDiffUnsplitLineMetrics.upperBoundUnits] and
 *   pruned only when `upperBoundPx` cannot exceed either `effectiveMaxWidthPx` or the widest
 *   fitting line already measured, avoiding heuristic early breaks on tab-, CJK-, or emoji-heavy
 *   diffs. Lines whose conservative ASCII lower bound already exceeds `effectiveMaxWidthPx` are
 *   promoted without invoking `measureRowWidthPx`.
 */
internal fun resolveDiffWidthPlan(
    constraints: Constraints,
    density: Density,
    visualLines: List<RaftUnifiedDiffVisualLine>,
    unsplitMetricsSortedDesc: List<RaftDiffUnsplitLineMetrics>,
    maxAsciiCharWidthPx: Float,
    minAsciiCharWidthPx: Float = maxAsciiCharWidthPx,
    paddingAndBufferPx: Int,
    measureRowWidthPx: (String) -> Int,
    maxCanvasWidthDp: Dp = RaftDiffPreviewMaxCanvasWidthDp,
    maxCanvasWidthPx: Int = RaftDiffPreviewMaxCanvasWidthPx,
): RaftDiffWidthPlan {
    val (viewportWidthPx, effectiveMaxWidthPx) =
        resolveSafeDiffEffectiveMaxWidthPx(
            constraints = constraints,
            density = density,
            maxCanvasWidthDp = maxCanvasWidthDp,
            maxCanvasWidthPx = maxCanvasWidthPx,
        )
    val overflowWrapped = mutableSetOf<Int>()
    var widestFittingWidthPx = 0
    val effectiveMaxFloat = effectiveMaxWidthPx.toFloat()

    for (metrics in unsplitMetricsSortedDesc) {
        val upperBoundPx = metrics.upperBoundPx(maxAsciiCharWidthPx, paddingAndBufferPx)
        if (upperBoundPx <= effectiveMaxFloat && upperBoundPx <= widestFittingWidthPx.toFloat()) {
            break
        }
        if (metrics.lowerBoundPx(minAsciiCharWidthPx, paddingAndBufferPx) > effectiveMaxFloat) {
            overflowWrapped += metrics.index
            continue
        }
        val measuredPx = measureRowWidthPx(visualLines[metrics.index].text).coerceAtLeast(0)
        if (measuredPx > effectiveMaxWidthPx) {
            overflowWrapped += metrics.index
        } else if (measuredPx > widestFittingWidthPx) {
            widestFittingWidthPx = measuredPx
        }
    }

    val contentWidthDp =
        resolveSafeDiffContentWidthDp(
            constraints = constraints,
            measuredLongestWidthPx = widestFittingWidthPx,
            density = density,
            maxCanvasWidthDp = maxCanvasWidthDp,
            maxCanvasWidthPx = maxCanvasWidthPx,
        )
    val contentWidthPx = with(density) { contentWidthDp.roundToPx() }.coerceIn(0, effectiveMaxWidthPx)
    val viewportWidthDp =
        if (constraints.hasBoundedWidth && viewportWidthPx > 0) {
            safePxToDpWithinLimit(
                px = viewportWidthPx,
                maxPx = effectiveMaxWidthPx,
                density = density,
            )
        } else {
            contentWidthDp
        }
    val safeViewportPx = with(density) { viewportWidthDp.roundToPx() }.coerceIn(0, contentWidthPx)
    return RaftDiffWidthPlan(
        viewportWidthDp = viewportWidthDp,
        contentWidthDp = contentWidthDp,
        viewportWidthPx = safeViewportPx,
        contentWidthPx = contentWidthPx,
        overflowWrappedIndices = if (overflowWrapped.isEmpty()) emptySet() else overflowWrapped.toSet(),
    )
}

/**
 * Structured unified-diff preview surface (Parity #23): stats header with colored `+N` / `-M`
 * totals above a horizontally & vertically scrollable monospace diff body with per-line styling.
 */
@Composable
internal fun RaftFilePreviewDiffPanel(
    stats: AttachmentPreviewContent.Diff,
    content: String,
    modifier: Modifier = Modifier,
) {
    val visualLines = remember(content) { buildUnifiedDiffVisualLines(content) }
    val unsplitMetricsSortedDesc =
        remember(visualLines) {
            buildUnsplitLineMetricsSortedDesc(visualLines)
        }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val monoStyle = RaftTheme.typography.monoCode
    val horizontalPadding = RaftAppSpacing.Md * 2
    val paddingAndBufferPx =
        remember(density, horizontalPadding) {
            with(density) { (horizontalPadding + 16.dp).roundToPx() }.coerceAtLeast(0)
        }
    val (maxAsciiCharWidthPx, minAsciiCharWidthPx) =
        remember(monoStyle, density, textMeasurer) {
            val boldMono = monoStyle.copy(fontWeight = FontWeight.SemiBold)
            val widePx =
                textMeasurer
                    .measure(
                        text = "MMMMMMMMMM",
                        style = boldMono,
                        softWrap = false,
                        maxLines = 1,
                    )
                    .size
                    .width / 10f
            val narrowPx =
                textMeasurer
                    .measure(
                        text = "iiiiiiiiii",
                        style = boldMono,
                        softWrap = false,
                        maxLines = 1,
                    )
                    .size
                    .width / 10f
            val safeMax = maxOf(widePx, narrowPx).coerceAtLeast(1f)
            val safeMin = minOf(widePx, narrowPx).coerceAtLeast(1f)
            safeMax to safeMin
        }
    val horizontalScroll = rememberScrollState()
    var lastContent by remember { mutableStateOf(content) }
    LaunchedEffect(content) {
        if (lastContent != content) {
            lastContent = content
            horizontalScroll.scrollTo(0)
        }
    }
    val filesLabel =
        stringResource(
            if (stats.files == 1) Res.string.thread_attachment_diff_files_one else Res.string.thread_attachment_diff_files_other,
            stats.files,
        )
    val hunksLabel =
        stringResource(
            if (stats.hunks == 1) Res.string.thread_attachment_diff_hunks_one else Res.string.thread_attachment_diff_hunks_other,
            stats.hunks,
        )
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(RaftTheme.colors.layerCard)
                    .raftSafeAreaHorizontalPadding()
                    .padding(horizontal = RaftAppSpacing.Md, vertical = RaftAppSpacing.Sm),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftText(
                text = "$filesLabel · $hunksLabel",
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.foregroundMuted,
            )
            RaftText(
                text = "+${stats.additions}",
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.successStrong,
            )
            RaftText(
                text = "-${stats.deletions}",
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.dangerStrong,
            )
        }
        RaftSeparator()
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .raftSafeAreaHorizontalPadding(),
        ) {
            val widthPlan =
                remember(
                    constraints,
                    density,
                    visualLines,
                    unsplitMetricsSortedDesc,
                    monoStyle,
                    maxAsciiCharWidthPx,
                    minAsciiCharWidthPx,
                    paddingAndBufferPx,
                    textMeasurer,
                ) {
                    resolveDiffWidthPlan(
                        constraints = constraints,
                        density = density,
                        visualLines = visualLines,
                        unsplitMetricsSortedDesc = unsplitMetricsSortedDesc,
                        maxAsciiCharWidthPx = maxAsciiCharWidthPx,
                        minAsciiCharWidthPx = minAsciiCharWidthPx,
                        paddingAndBufferPx = paddingAndBufferPx,
                        measureRowWidthPx = { lineText ->
                            val textPx =
                                textMeasurer
                                    .measure(
                                        text = lineText,
                                        style = monoStyle.copy(fontWeight = FontWeight.SemiBold),
                                        softWrap = false,
                                        maxLines = 1,
                                    )
                                    .size
                                    .width
                                    .toLong()
                                    .coerceAtLeast(0L)
                            (textPx + paddingAndBufferPx.toLong())
                                .coerceAtMost(Int.MAX_VALUE.toLong())
                                .toInt()
                        },
                    )
                }
            val backSwipe =
                rememberRaftBackSwipeScroll(
                    state = horizontalScroll,
                    enabled = widthPlan.canScrollHorizontally,
                )
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag(RaftFilePreviewDiffHorizontalScrollTestTag)
                        .raftKeepsHorizontalDrags()
                        .then(backSwipe.modifier)
                        .horizontalScroll(
                            state = horizontalScroll,
                            enabled = widthPlan.canScrollHorizontally && backSwipe.userScrollEnabled,
                        ),
            ) {
                LazyColumn(
                    modifier =
                        Modifier
                            .width(widthPlan.contentWidthDp)
                            .fillMaxHeight()
                            .testTag(RaftFilePreviewDiffListTestTag),
                    contentPadding = PaddingValues(vertical = RaftAppSpacing.Sm),
                ) {
                    itemsIndexed(
                        items = visualLines,
                        key = { index, _ -> index },
                        contentType = { index, line ->
                            if (line.isSplitLongLine || index in widthPlan.overflowWrappedIndices) {
                                "wrapped"
                            } else {
                                "normal"
                            }
                        },
                    ) { index, visualLine ->
                        val kind = visualLine.kind
                        val bg =
                            when (kind) {
                                RaftUnifiedDiffLineKind.FileHeader -> RaftTheme.colors.layerCard
                                RaftUnifiedDiffLineKind.HunkHeader -> RaftTheme.colors.infoSoft
                                RaftUnifiedDiffLineKind.Addition -> RaftTheme.colors.successSoft
                                RaftUnifiedDiffLineKind.Deletion -> RaftTheme.colors.dangerSoft
                                RaftUnifiedDiffLineKind.Context -> Color.Transparent
                            }
                        val fg =
                            when (kind) {
                                RaftUnifiedDiffLineKind.FileHeader -> RaftTheme.colors.foreground
                                RaftUnifiedDiffLineKind.HunkHeader -> RaftTheme.colors.infoStrong
                                RaftUnifiedDiffLineKind.Addition -> RaftTheme.colors.successStrong
                                RaftUnifiedDiffLineKind.Deletion -> RaftTheme.colors.dangerStrong
                                RaftUnifiedDiffLineKind.Context -> RaftTheme.colors.foreground
                            }
                        val weight =
                            if (kind == RaftUnifiedDiffLineKind.FileHeader) FontWeight.SemiBold else FontWeight.Normal
                        val wrapToViewport =
                            visualLine.isSplitLongLine || index in widthPlan.overflowWrappedIndices
                        if (wrapToViewport) {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .background(bg),
                            ) {
                                SelectionContainer(
                                    modifier =
                                        Modifier
                                            .width(widthPlan.viewportWidthDp)
                                            .then(
                                                if (widthPlan.canScrollHorizontally) {
                                                    Modifier.offset {
                                                        IntOffset(
                                                            x = horizontalScroll.value.coerceIn(0, widthPlan.maxHorizontalOffsetPx),
                                                            y = 0,
                                                        )
                                                    }
                                                } else {
                                                    Modifier
                                                },
                                            ),
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = RaftAppSpacing.Md, vertical = 1.dp),
                                    ) {
                                        RaftText(
                                            text = visualLine.text.ifEmpty { " " },
                                            style = monoStyle.copy(fontWeight = weight),
                                            color = fg,
                                            softWrap = true,
                                            maxLines = Int.MAX_VALUE,
                                        )
                                    }
                                }
                            }
                        } else {
                            SelectionContainer {
                                Row(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .background(bg)
                                            .padding(horizontal = RaftAppSpacing.Md, vertical = 1.dp),
                                ) {
                                    RaftText(
                                        text = visualLine.text.ifEmpty { " " },
                                        style = monoStyle.copy(fontWeight = weight),
                                        color = fg,
                                        softWrap = true,
                                        maxLines = Int.MAX_VALUE,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
