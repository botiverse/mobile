package build.raft.app

import androidx.compose.foundation.lazy.LazyListState
import build.raft.app.model.ResolvedInlineQuote
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadBottomScrollPaddingListItemKey
import build.raft.app.thread.ThreadListViewport
import build.raft.app.thread.ThreadNewerMessagesListItemKey
import build.raft.app.thread.ThreadOlderMessagesListItemKey
import build.raft.app.thread.ThreadOpenEnd
import build.raft.app.thread.ThreadOpenFrameInputs
import build.raft.app.thread.ThreadOpenFrameRows
import build.raft.app.thread.ThreadOpenMilestone
import build.raft.app.thread.ThreadOpenShiftCause
import build.raft.app.thread.ThreadOpenShiftRowKind
import build.raft.app.thread.ThreadOpenStableQuietMs
import build.raft.app.thread.ThreadOpenTimeoutMs
import build.raft.app.thread.ThreadOpenTraceSession
import build.raft.app.thread.ThreadOriginListItemKey
import build.raft.app.thread.ThreadReplyEmptyListItemKey
import build.raft.app.thread.ThreadReplyLoadingListItemKey
import build.raft.app.thread.ThreadTimelineSlice
import build.raft.app.thread.ThreadViewportOwnerTag
import build.raft.app.thread.classifyThreadOpenShiftMessageRowKind
import build.raft.app.thread.isThreadOpenPersistentChromeKey
import build.raft.app.thread.key
import build.raft.app.thread.messageListItemKey
import build.raft.app.thread.threadOpenShiftRowKindForKey
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThreadOpenTraceTest {
    private data class FakeRow(val key: Any, val offset: Int, val size: Int)

    private class FakeFrameRows(
        var rows: List<FakeRow>,
        override var totalItems: Int = rows.size,
        override var viewportWidth: Int = 400,
        override var viewportHeight: Int = 800,
        override var contentPadding: Int = 0,
        private val kinds: Map<Any, String> = emptyMap(),
    ) : ThreadOpenFrameRows {
        override val count: Int
            get() = rows.size

        override fun key(index: Int): Any = rows[index].key

        override fun offset(index: Int): Int = rows[index].offset

        override fun size(index: Int): Int = rows[index].size

        override fun rowKind(key: Any): String = kinds[key] ?: ThreadOpenShiftRowKind.Unknown

        override fun isPersistentChromeKey(key: Any): Boolean = isThreadOpenPersistentChromeKey(key)
    }

    @Test
    fun summaryAttrsAndDiagnosticsIncludeAppBuildAndLayoutMode() {
        var now = 0L
        val wide =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "focused",
                sampleRate = 0.25,
                recordCondition = "trace_sample",
                viewKey = "view-wide",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(1),
                appBuild = " 130042 ",
                layoutMode = "wide",
            )
        wide.finish(ThreadOpenEnd.Stable, t = 120L)

        val attrs = wide.summaryAttrs()
        assertEquals("130042", attrs["app_build"])
        assertEquals("wide", attrs["layout_mode"])
        val summaryLine = wide.diagnosticsLines(uploaded = true).first()
        assertTrue("app_build=130042" in summaryLine, summaryLine)
        assertTrue("layout_mode=wide" in summaryLine, summaryLine)

        val (span, _) = wide.traceRecords()
        assertEquals("130042", span.attrs["app_build"]?.jsonPrimitive?.content)
        assertEquals("wide", span.attrs["layout_mode"]?.jsonPrimitive?.content)

        // Blank or absent values are omitted cleanly.
        val minimal =
            ThreadOpenTraceSession(
                surfaceKind = "dm",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-minimal",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L },
                random = Random(2),
                appBuild = "   ",
                layoutMode = null,
            )
        minimal.finish(ThreadOpenEnd.Left, t = 10L)
        assertFalse("app_build" in minimal.summaryAttrs())
        assertFalse("layout_mode" in minimal.summaryAttrs())
    }

    @Test
    fun shiftEventsEmitPaddingAndViewportDeltasEvenWhenAnotherCauseWins() {
        var now = 0L
        val session =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "focused",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-same-frame-deltas",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(3),
                appBuild = "130042",
                layoutMode = "narrow",
            )
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                messageRows = 2
                durableLastKnown = true
                backgroundRefreshing = true
                positioned = true
            }
        val frame1 =
            FakeFrameRows(
                rows = listOf(FakeRow("m1", offset = 0, size = 100), FakeRow("m2", offset = 100, size = 100)),
                viewportHeight = 1600,
                contentPadding = 80, // 40dp
            )
        session.onFrame(frame1, inputs)

        // Same-frame owner scroll + 40dp padding collapse + 20dp viewport resize + row height change.
        now = 16L
        inputs.ownerScrollCount = 1
        inputs.ownerTag = ThreadViewportOwnerTag.ReadingAnchor
        inputs.ownerAttempt = 2
        val frame2 =
            FakeFrameRows(
                rows = listOf(FakeRow("m1", offset = 80, size = 140), FakeRow("m2", offset = 220, size = 100)),
                viewportHeight = 1560, // -40px = -20dp
                contentPadding = 0, // -80px = -40dp
            )
        session.onFrame(frame2, inputs)

        // Second shift with unchanged padding & viewport height: deltas must be omitted.
        now = 48L
        val frame3 =
            FakeFrameRows(
                rows = listOf(FakeRow("m1", offset = 80, size = 140), FakeRow("m2", offset = 250, size = 100)),
                viewportHeight = 1560,
                contentPadding = 0,
            )
        session.onFrame(frame3, inputs)
        session.finish(ThreadOpenEnd.Left, t = 64L)

        assertEquals(2, session.recordedShifts)
        assertEquals(ThreadViewportOwnerTag.ReadingAnchor, session.shiftCauseAt(0))
        assertEquals(2, session.shiftAttemptAt(0))
        assertEquals(-40f, session.shiftPaddingDeltaDpAt(0))
        assertEquals(-20f, session.shiftViewportDeltaDpAt(0))

        val firstAttrs = session.shiftAttrs(0)
        assertEquals("reading_anchor", firstAttrs["cause"])
        assertEquals(2, firstAttrs["owner_attempt"])
        assertEquals(-40.0, firstAttrs["padding_delta_dp"])
        assertEquals(-20.0, firstAttrs["viewport_delta_dp"])
        assertEquals(ThreadOpenShiftRowKind.Unknown, firstAttrs["row_kind"])

        val (_, events) = session.traceRecords()
        assertEquals(-40.0, events[0].attrs["padding_delta_dp"]?.jsonPrimitive?.double)
        assertEquals(-20.0, events[0].attrs["viewport_delta_dp"]?.jsonPrimitive?.double)
        assertEquals(2, events[0].attrs["owner_attempt"]?.jsonPrimitive?.int)
        assertEquals(ThreadOpenShiftRowKind.Unknown, events[0].attrs["row_kind"]?.jsonPrimitive?.content)

        val secondAttrs = session.shiftAttrs(1)
        assertFalse("padding_delta_dp" in secondAttrs)
        assertFalse("viewport_delta_dp" in secondAttrs)
        assertFalse("row_kind" in secondAttrs)
        assertNull(session.shiftRowKindAt(1))
    }

    @Test
    fun shiftEventsRecordLargestResizedRowKindAndPreserveLargestAcrossMergedFrames() {
        var now = 0L
        val session =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-row-kind",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(7),
            )
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                messageRows = 3
                positioned = true
            }
        val kinds =
            mapOf<Any, String>(
                "m-text" to ThreadOpenShiftRowKind.Text,
                "m-artifact" to ThreadOpenShiftRowKind.ArtifactCard,
                "m-media" to ThreadOpenShiftRowKind.Media,
            )

        // Baseline frame.
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m-text", offset = 0, size = 100),
                        FakeRow("m-artifact", offset = 100, size = 100),
                        FakeRow("m-media", offset = 200, size = 100),
                    ),
                kinds = kinds,
            ),
            inputs,
        )

        // Shift 1, frame 1: text grows +20px (10dp), media grows +40px (20dp) -> media wins.
        now = 16L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m-text", offset = 0, size = 120),
                        FakeRow("m-artifact", offset = 120, size = 100),
                        FakeRow("m-media", offset = 220, size = 140),
                    ),
                kinds = kinds,
            ),
            inputs,
        )

        // Shift 1, consecutive merged frame (same cause content_mutation:row_height):
        // artifact grows +120px (60dp) -> artifact_card overtakes media as max_row_delta_dp owner.
        now = 32L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m-text", offset = 0, size = 120),
                        FakeRow("m-artifact", offset = 120, size = 220),
                        FakeRow("m-media", offset = 340, size = 140),
                    ),
                kinds = kinds,
            ),
            inputs,
        )

        // Shift 1, third merged frame with smaller text growth (+10px = 5dp): artifact_card stays winner.
        now = 48L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m-text", offset = 0, size = 130),
                        FakeRow("m-artifact", offset = 130, size = 220),
                        FakeRow("m-media", offset = 350, size = 140),
                    ),
                kinds = kinds,
            ),
            inputs,
        )

        // Quiet frame breaks merge.
        now = 64L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m-text", offset = 0, size = 130),
                        FakeRow("m-artifact", offset = 130, size = 220),
                        FakeRow("m-media", offset = 350, size = 140),
                    ),
                kinds = kinds,
            ),
            inputs,
        )

        // Shift 2: pure scroll without row resize -> rows_resized == 0 -> row_kind omitted.
        now = 80L
        inputs.ownerScrollCount = 1
        inputs.ownerTag = ThreadViewportOwnerTag.FollowLatest
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m-text", offset = -60, size = 130),
                        FakeRow("m-artifact", offset = 70, size = 220),
                        FakeRow("m-media", offset = 290, size = 140),
                    ),
                kinds = kinds,
            ),
            inputs,
        )
        session.finish(ThreadOpenEnd.Left, t = 96L)

        assertEquals(2, session.recordedShifts)
        assertEquals(ThreadOpenShiftCause.ContentRowHeight, session.shiftCauseAt(0))
        assertEquals(ThreadOpenShiftRowKind.ArtifactCard, session.shiftRowKindAt(0))
        val mergedAttrs = session.shiftAttrs(0)
        assertEquals(4, mergedAttrs["rows_resized"])
        assertEquals(60.0, mergedAttrs["max_row_delta_dp"])
        assertEquals(ThreadOpenShiftRowKind.ArtifactCard, mergedAttrs["row_kind"])

        val shiftLines = session.diagnosticsLines(uploaded = true).filter { it.startsWith("open_trace_shift ") }
        assertEquals(2, shiftLines.size)
        assertTrue("row_kind=artifact_card" in shiftLines[0], shiftLines[0])
        assertFalse("row_kind=" in shiftLines[1], shiftLines[1])

        val (_, events) = session.traceRecords()
        assertEquals(ThreadOpenShiftRowKind.ArtifactCard, events[0].attrs["row_kind"]?.jsonPrimitive?.content)
        assertFalse("row_kind" in events[1].attrs)
        assertNull(session.shiftRowKindAt(1))
    }

    @Test
    fun rowKindClassifierFollowsLateExpansionPrecedenceAndResolvesTimelineKeys() {
        val appHosts = listOf("app.raft.build")
        val artifactUrl = "https://app.raft.build/artifacts/pt_11111111-1111-4111-8111-111111111111"
        val actionCardMeta = mapOf("actionCard.kind" to "action-card", "actionCard.type" to "channel:create")
        val messageCardMeta = mapOf("messageCard.revision" to "2")
        val imageAttachment = RaftThreadAttachmentItem(id = "att-img", name = "photo.png", mimeType = "image/png")
        val pdfAttachment = RaftThreadAttachmentItem(id = "att-pdf", name = "spec.pdf", mimeType = "application/pdf")
        val quoteMap = mapOf("0" to ResolvedInlineQuote(messageId = "q-1", shortId = "12345678", authorName = "Ada"))

        fun msg(
            id: String,
            body: String = "hello",
            metadata: Map<String, String> = emptyMap(),
            attachments: List<RaftThreadAttachmentItem> = emptyList(),
            resolvedQuotes: Map<String, ResolvedInlineQuote>? = null,
            messageType: String = "Chat",
            randomId: String? = null,
        ) = RaftThreadMessageItem(
            id = id,
            authorId = "u-1",
            authorName = "Ada",
            body = body,
            metadata = metadata,
            attachments = attachments,
            resolvedQuotes = resolvedQuotes,
            messageType = messageType,
            randomId = randomId,
        )

        // Precedence: artifact_card > action_card > message_card > media > file > quote_reply > system > text.
        val artifactOverAll =
            msg(
                id = "m-artifact",
                body = "Check $artifactUrl and https://example.com/card",
                metadata = actionCardMeta + messageCardMeta,
                attachments = listOf(imageAttachment, pdfAttachment),
                resolvedQuotes = quoteMap,
            )
        val actionOverCard =
            msg(
                id = "m-action",
                body = "Action https://example.com/card",
                metadata = actionCardMeta + messageCardMeta,
                attachments = listOf(imageAttachment),
                resolvedQuotes = quoteMap,
            )
        val cardOverMedia =
            msg(
                id = "m-card",
                body = "Card body",
                metadata = messageCardMeta,
                attachments = listOf(imageAttachment),
                resolvedQuotes = quoteMap,
            )
        val appLinkCardOverMedia =
            msg(
                id = "m-applink",
                body = "https://github.com/botiverse/mobile/pull/1",
                attachments = listOf(imageAttachment),
            )
        val mediaOverFile =
            msg(
                id = "m-media",
                attachments = listOf(pdfAttachment, imageAttachment),
                resolvedQuotes = quoteMap,
                randomId = "rnd-media",
            )
        val fileOverQuote =
            msg(
                id = "m-file",
                attachments = listOf(pdfAttachment),
                resolvedQuotes = quoteMap,
            )
        val quoteOverText =
            msg(
                id = "m-quote",
                body = "> quoted text\n> msg=12345678\n\nreply",
            )
        val systemMsg =
            msg(
                id = "m-system",
                body = "Channel created",
                messageType = "System",
            )
        val plainText = msg(id = "m-text", body = "Just plain prose")

        assertEquals(ThreadOpenShiftRowKind.ArtifactCard, classifyThreadOpenShiftMessageRowKind(artifactOverAll, appHosts))
        assertEquals(ThreadOpenShiftRowKind.ActionCard, classifyThreadOpenShiftMessageRowKind(actionOverCard, appHosts))
        assertEquals(ThreadOpenShiftRowKind.MessageCard, classifyThreadOpenShiftMessageRowKind(cardOverMedia, appHosts))
        assertEquals(ThreadOpenShiftRowKind.MessageCard, classifyThreadOpenShiftMessageRowKind(appLinkCardOverMedia, appHosts))
        assertEquals(ThreadOpenShiftRowKind.Media, classifyThreadOpenShiftMessageRowKind(mediaOverFile, appHosts))
        assertEquals(ThreadOpenShiftRowKind.File, classifyThreadOpenShiftMessageRowKind(fileOverQuote, appHosts))
        assertEquals(ThreadOpenShiftRowKind.QuoteReply, classifyThreadOpenShiftMessageRowKind(quoteOverText, appHosts))
        assertEquals(ThreadOpenShiftRowKind.System, classifyThreadOpenShiftMessageRowKind(systemMsg, appHosts))
        assertEquals(ThreadOpenShiftRowKind.Text, classifyThreadOpenShiftMessageRowKind(plainText, appHosts))

        fun slice(origin: RaftThreadMessageItem?, messages: List<RaftThreadMessageItem>) =
            ThreadTimelineSlice(
                status = "content",
                originStatus = "content",
                messages = messages,
                originMessage = origin,
                focusedMessageId = null,
                focusedMessageRequestNonce = 0,
                canLoadMoreBefore = false,
                canLoadMoreAfter = false,
                olderMessagesStatus = "idle",
                newerMessagesStatus = "idle",
                emptyTitle = "",
                emptyDetail = null,
                sourceThreadId = null,
                alignOwnMessagesRight = false,
                compactConsecutiveMessages = false,
                surfaceKind = "channel",
                showMessageSaveAction = true,
                showReactionActions = true,
                showTaskOpenActions = true,
                showTaskStatusActions = true,
                canConvertMessagesToTasks = true,
                beginningReplyCountLabel = null,
            )

        val populated = slice(origin = artifactOverAll, messages = listOf(mediaOverFile, plainText))
        assertEquals(ThreadOpenShiftRowKind.ArtifactCard, threadOpenShiftRowKindForKey(ThreadOriginListItemKey, populated, appHosts))
        assertEquals(
            ThreadOpenShiftRowKind.Media,
            threadOpenShiftRowKindForKey(mediaOverFile.messageListItemKey(), populated, appHosts),
        )
        assertEquals(
            ThreadOpenShiftRowKind.Text,
            threadOpenShiftRowKindForKey(plainText.messageListItemKey(), populated, appHosts),
        )
        assertEquals(
            ThreadOpenShiftRowKind.ChromeBottomPadding,
            threadOpenShiftRowKindForKey(ThreadBottomScrollPaddingListItemKey, populated, appHosts),
        )
        assertEquals(
            ThreadOpenShiftRowKind.ChromeOlderBoundary,
            threadOpenShiftRowKindForKey(ThreadOlderMessagesListItemKey, populated, appHosts),
        )
        assertEquals(
            ThreadOpenShiftRowKind.ChromeNewerBoundary,
            threadOpenShiftRowKindForKey(ThreadNewerMessagesListItemKey, populated, appHosts),
        )
        assertEquals(
            ThreadOpenShiftRowKind.ChromeLoadingEmpty,
            threadOpenShiftRowKindForKey(ThreadReplyEmptyListItemKey, populated, appHosts),
        )
        assertEquals(
            ThreadOpenShiftRowKind.ChromeLoadingEmpty,
            threadOpenShiftRowKindForKey(ThreadReplyLoadingListItemKey, populated, appHosts),
        )
        assertEquals(ThreadOpenShiftRowKind.Unknown, threadOpenShiftRowKindForKey("thread-page:missing-id", populated, appHosts))
        assertEquals(ThreadOpenShiftRowKind.Unknown, threadOpenShiftRowKindForKey("other-key", populated, appHosts))

        // Null origin message falls back to chrome_origin_placeholder (loading/error origin placeholder row).
        val noOrigin = slice(origin = null, messages = emptyList())
        assertEquals(
            ThreadOpenShiftRowKind.ChromeOriginPlaceholder,
            threadOpenShiftRowKindForKey(ThreadOriginListItemKey, noOrigin, appHosts),
        )
    }

    @Test
    fun persistentChromeSentinelDoesNotMaskFullPageReplaceOrBreakBottomPaddingResize() {
        var now = 0L
        val session =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-persistent-chrome",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(19),
            )
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                messageRows = 2
                positioned = true
            }
        val kinds =
            mapOf<Any, String>(
                ThreadBottomScrollPaddingListItemKey to ThreadOpenShiftRowKind.ChromeBottomPadding,
                ThreadOlderMessagesListItemKey to ThreadOpenShiftRowKind.ChromeOlderBoundary,
                "m-old-1" to ThreadOpenShiftRowKind.Text,
                "m-old-2" to ThreadOpenShiftRowKind.Text,
                "m-new-1" to ThreadOpenShiftRowKind.Text,
                "m-new-2" to ThreadOpenShiftRowKind.Text,
            )

        // Frame 1: cached page with persistent bottom padding + older boundary sentinels.
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 0, size = 32),
                        FakeRow("m-old-1", offset = 32, size = 100),
                        FakeRow("m-old-2", offset = 132, size = 100),
                        FakeRow(ThreadOlderMessagesListItemKey, offset = 232, size = 40),
                    ),
                totalItems = 4,
                viewportHeight = 800,
                kinds = kinds,
            ),
            inputs,
        )

        // Frame 2: full-page replacement with equal totalItems where only persistent sentinels overlap.
        // Must classify as content_mutation:replace (not unknown).
        now = 16L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 0, size = 32),
                        FakeRow("m-new-1", offset = 32, size = 100),
                        FakeRow("m-new-2", offset = 132, size = 100),
                        FakeRow(ThreadOlderMessagesListItemKey, offset = 232, size = 40),
                    ),
                totalItems = 4,
                viewportHeight = 800,
                kinds = kinds,
            ),
            inputs,
        )

        // Quiet frame breaks merge.
        now = 32L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 0, size = 32),
                        FakeRow("m-new-1", offset = 32, size = 100),
                        FakeRow("m-new-2", offset = 132, size = 100),
                        FakeRow(ThreadOlderMessagesListItemKey, offset = 232, size = 40),
                    ),
                totalItems = 4,
                viewportHeight = 800,
                kinds = kinds,
            ),
            inputs,
        )

        // Frame 4: bottom padding grows +60px (+30dp working line) while messages overlap ->
        // must classify as content_mutation:row_height with row_kind=chrome_bottom_padding.
        now = 48L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 0, size = 92),
                        FakeRow("m-new-1", offset = 92, size = 100),
                        FakeRow("m-new-2", offset = 192, size = 100),
                        FakeRow(ThreadOlderMessagesListItemKey, offset = 292, size = 40),
                    ),
                totalItems = 4,
                viewportHeight = 800,
                kinds = kinds,
            ),
            inputs,
        )
        session.finish(ThreadOpenEnd.Left, t = 64L)

        assertEquals(2, session.recordedShifts)
        assertEquals(ThreadOpenShiftCause.ContentReplace, session.shiftCauseAt(0))
        assertNull(session.shiftRowKindAt(0))
        assertEquals(ThreadOpenShiftCause.ContentRowHeight, session.shiftCauseAt(1))
        assertEquals(ThreadOpenShiftRowKind.ChromeBottomPadding, session.shiftRowKindAt(1))
        assertEquals(30.0, session.shiftAttrs(1)["max_row_delta_dp"])

        // Chrome-only frames (no content rows in either frame) must NOT falsely classify as replace.
        var chromeNow = 0L
        val chromeOnly =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-chrome-only",
                nowMs = { chromeNow },
                nowEpochMs = { 1_794_391_200_000L + chromeNow },
                random = Random(20),
            )
        val chromeInputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "loading"
                messageRows = 0
                positioned = false
            }
        val onlyBottomPadding =
            FakeFrameRows(
                rows = listOf(FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 0, size = 32)),
                totalItems = 1,
                viewportHeight = 800,
                kinds = kinds,
            )
        chromeOnly.onFrame(onlyBottomPadding, chromeInputs)
        chromeNow = 16L
        chromeOnly.onFrame(onlyBottomPadding, chromeInputs)
        chromeOnly.finish(ThreadOpenEnd.Left, t = 32L)
        assertEquals(0, chromeOnly.recordedShifts)
    }

    @Test
    fun viewportOwnerTagsTrackPerTagOneBasedAttemptsAutomatically() {
        val viewport = ThreadListViewport(LazyListState(), reverse = true)

        // ReadingAnchor direct viewport owner increments 1, 2 independently of other tags.
        viewport.noteViewportOwner(ThreadViewportOwnerTag.ReadingAnchor)
        assertEquals(ThreadViewportOwnerTag.ReadingAnchor, viewport.activeScrollOwnerTag)
        assertEquals(1, viewport.activeScrollOwnerAttempt)

        viewport.noteViewportOwner(ThreadViewportOwnerTag.ReadingAnchor)
        assertEquals(2, viewport.activeScrollOwnerAttempt)

        // Dispatched FocusedReanchor commands increment 1, 2 without sharing ReadingAnchor's counter.
        viewport.noteDispatchOwner(ThreadViewportOwnerTag.FocusedReanchor)
        viewport.noteCommandOwner(ThreadViewportOwnerTag.AnchorRestore)
        assertEquals(ThreadViewportOwnerTag.FocusedReanchor, viewport.activeScrollOwnerTag)
        assertEquals(1, viewport.activeScrollOwnerAttempt)

        viewport.noteDispatchOwner(ThreadViewportOwnerTag.FocusedReanchor)
        viewport.noteCommandOwner(ThreadViewportOwnerTag.AnchorRestore)
        assertEquals(2, viewport.activeScrollOwnerAttempt)

        // Command without prior noteDispatchOwner uses defaultTag and assigns 1-based attempt.
        viewport.noteCommandOwner(ThreadViewportOwnerTag.AnchorRestore)
        assertEquals(ThreadViewportOwnerTag.AnchorRestore, viewport.activeScrollOwnerTag)
        assertEquals(1, viewport.activeScrollOwnerAttempt)

        // Raw viewport writes also assign 1-based attempts.
        viewport.noteRawViewportWrite(ThreadViewportOwnerTag.TailLayoutAnchor)
        assertEquals(ThreadViewportOwnerTag.TailLayoutAnchor, viewport.lastScrollOwnerTag)
        assertEquals(1, viewport.lastScrollOwnerAttempt)
        viewport.noteRawViewportWrite(ThreadViewportOwnerTag.TailLayoutAnchor)
        assertEquals(2, viewport.lastScrollOwnerAttempt)

        // Explicit positive attempt is honored and raises the counter floor for subsequent implicit calls.
        viewport.noteDispatchOwner(ThreadViewportOwnerTag.InitialBottomRetry, attempt = 3)
        viewport.noteCommandOwner(ThreadViewportOwnerTag.FollowLatest)
        assertEquals(ThreadViewportOwnerTag.InitialBottomRetry, viewport.activeScrollOwnerTag)
        assertEquals(3, viewport.activeScrollOwnerAttempt)
        viewport.noteDispatchOwner(ThreadViewportOwnerTag.InitialBottomRetry)
        viewport.noteCommandOwner(ThreadViewportOwnerTag.FollowLatest)
        assertEquals(4, viewport.activeScrollOwnerAttempt)
    }

    @Test
    fun hotMemoryCacheOpenWithoutNetworkRefreshSettlesToStableInsteadOfTimeout() {
        var now = 0L
        val session =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-hot-memory",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(11),
            )
        val rows = FakeFrameRows(listOf(FakeRow("m1", offset = 0, size = 100), FakeRow("m2", offset = 100, size = 100)))
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                originStatus = "none"
                messageRows = 2
                durableLastKnown = false
                backgroundRefreshing = false
                positioned = true
            }

        session.onFrame(rows, inputs)
        assertFalse(session.ended)
        assertEquals("memory", session.cache)
        assertEquals("none", session.networkResult)

        // Still inside the quiet window: must not end early.
        now = ThreadOpenStableQuietMs - 1L
        session.onFrame(rows, inputs)
        assertFalse(session.ended)

        // Quiet window elapsed with no shift and no network refresh started -> settles cleanly to Stable.
        now = ThreadOpenStableQuietMs
        session.onFrame(rows, inputs)
        assertEquals(ThreadOpenEnd.Stable, session.end)
        assertEquals("memory", session.cache)
        assertEquals("none", session.networkResult)
        assertNull(session.milestoneMs(ThreadOpenMilestone.NetworkApplied))
        assertEquals(ThreadOpenStableQuietMs, session.timeToStableMs)
        assertEquals(ThreadOpenStableQuietMs, session.durationMs)
    }

    @Test
    fun originLoadingBlocksPrematureStableAndSettlesAfterOriginLoads() {
        var now = 0L
        val session =
            ThreadOpenTraceSession(
                surfaceKind = "thread",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-origin-loading",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(12),
            )
        val rows = FakeFrameRows(listOf(FakeRow("r1", offset = 0, size = 100)))
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                originStatus = "loading"
                messageRows = 1
                durableLastKnown = false
                backgroundRefreshing = false
                positioned = true
            }

        // Frame 0: replies cached in memory, but reply-thread origin is still loading.
        session.onFrame(rows, inputs)
        assertEquals("memory", session.cache)
        assertFalse(session.ended)

        // Past quiet window while originStatus is still loading: must NOT settle prematurely.
        now = ThreadOpenStableQuietMs + 500L
        session.onFrame(rows, inputs)
        assertFalse(session.ended)
        assertNull(session.milestoneMs(ThreadOpenMilestone.NetworkApplied))

        // Origin finishes loading: NetworkApplied recorded, still waits for quiet window.
        now = 1_300L
        inputs.originStatus = "loaded"
        session.onFrame(rows, inputs)
        assertFalse(session.ended)
        assertEquals("applied", session.networkResult)
        assertEquals(1_300L, session.milestoneMs(ThreadOpenMilestone.NetworkApplied))

        now = 1_300L + ThreadOpenStableQuietMs - 1L
        session.onFrame(rows, inputs)
        assertFalse(session.ended)

        now = 1_300L + ThreadOpenStableQuietMs
        session.onFrame(rows, inputs)
        assertEquals(ThreadOpenEnd.Stable, session.end)
        assertEquals(1_300L + ThreadOpenStableQuietMs, session.timeToStableMs)
    }

    @Test
    fun lateStartingRefreshDurableStandInAndHungOriginStillWaitForNetworkOrTimeout() {
        // (a) Hot memory open whose background refresh starts within the quiet window waits for NetworkApplied.
        var now = 0L
        val lateRefresh =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-late-refresh",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(13),
            )
        val rows = FakeFrameRows(listOf(FakeRow("m1", offset = 0, size = 100)))
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                originStatus = "none"
                messageRows = 1
                durableLastKnown = false
                backgroundRefreshing = false
                positioned = true
            }
        lateRefresh.onFrame(rows, inputs)

        now = 48L
        inputs.backgroundRefreshing = true
        lateRefresh.onFrame(rows, inputs)

        now = ThreadOpenStableQuietMs + 200L
        lateRefresh.onFrame(rows, inputs)
        assertFalse(lateRefresh.ended, "in-flight background refresh must not settle before NetworkApplied")

        now = 1_000L
        inputs.backgroundRefreshing = false
        lateRefresh.onFrame(rows, inputs)
        assertEquals(1_000L, lateRefresh.milestoneMs(ThreadOpenMilestone.NetworkApplied))
        assertFalse(lateRefresh.ended)

        now = 1_000L + ThreadOpenStableQuietMs
        lateRefresh.onFrame(rows, inputs)
        assertEquals(ThreadOpenEnd.Stable, lateRefresh.end)
        assertEquals("applied", lateRefresh.networkResult)

        // (b) Durable stand-in without network never settles without refresh; times out at ThreadOpenTimeoutMs.
        var durableNow = 0L
        val durableSession =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-durable-wait",
                nowMs = { durableNow },
                nowEpochMs = { 1_794_391_200_000L + durableNow },
                random = Random(14),
            )
        val durableInputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                originStatus = "none"
                messageRows = 1
                durableLastKnown = true
                backgroundRefreshing = false
                positioned = true
            }
        durableSession.onFrame(rows, durableInputs)
        durableNow = ThreadOpenStableQuietMs + 500L
        durableSession.onFrame(rows, durableInputs)
        assertFalse(durableSession.ended, "durableLastKnown stand-in must wait for live reconciliation")
        durableNow = ThreadOpenTimeoutMs
        durableSession.onFrame(rows, durableInputs)
        assertEquals(ThreadOpenEnd.Timeout, durableSession.end)
    }

    @Test
    fun durableTraceEmitsSeedOnlyAndSeedAppendedWhileKeepingCacheDurable() {
        var now = 0L
        val rows = FakeFrameRows(listOf(FakeRow("m1", offset = 0, size = 100)))

        val seedOnly =
            ThreadOpenTraceSession(
                surfaceKind = "thread",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-seed-only",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(21),
            )
        seedOnly.onFrame(
            rows,
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                messageRows = 1
                durableLastKnown = true
                durableSeedOnly = true
                durableSeedAppended = false
                positioned = true
            },
        )
        seedOnly.finish(ThreadOpenEnd.Left, t = 20L)
        assertEquals("durable", seedOnly.summaryAttrs()["cache"])
        assertEquals(true, seedOnly.summaryAttrs()["seed_only"])
        assertEquals(false, seedOnly.summaryAttrs()["seed_appended"])

        val seedAppended =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-seed-appended",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(22),
            )
        seedAppended.onFrame(
            rows,
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                messageRows = 2
                durableLastKnown = true
                durableSeedOnly = false
                durableSeedAppended = true
                positioned = true
            },
        )
        seedAppended.finish(ThreadOpenEnd.Left, t = 20L)
        assertEquals("durable", seedAppended.summaryAttrs()["cache"])
        assertEquals(false, seedAppended.summaryAttrs()["seed_only"])
        assertEquals(true, seedAppended.summaryAttrs()["seed_appended"])

        val memory =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-memory-no-seed-attrs",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(23),
            )
        memory.onFrame(
            rows,
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                messageRows = 2
                durableLastKnown = false
                positioned = true
            },
        )
        memory.finish(ThreadOpenEnd.Left, t = 20L)
        assertEquals("memory", memory.summaryAttrs()["cache"])
        assertFalse("seed_only" in memory.summaryAttrs())
        assertFalse("seed_appended" in memory.summaryAttrs())
    }

    @Test
    fun chromeOnlyMovementCountsInLegacyShiftButZeroInContentShift() {
        var now = 0L
        val session =
            ThreadOpenTraceSession(
                surfaceKind = "channel",
                openKind = "focused",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-chrome-only-shift",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(24),
            )
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                messageRows = 2
                durableLastKnown = true
                backgroundRefreshing = true
                positioned = true
            }
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m1", offset = 100, size = 100),
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 200, size = 32),
                    ),
            ),
            inputs,
        )

        // Anchor m1 stays at offset 100 while bottom padding moves +300px (+150dp) off below.
        now = 16L
        inputs.ownerScrollCount = 1
        inputs.ownerTag = ThreadViewportOwnerTag.ReadingAnchor
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m1", offset = 100, size = 100),
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 500, size = 32),
                    ),
            ),
            inputs,
        )
        session.finish(ThreadOpenEnd.Left, t = 32L)

        // Legacy shift_* stays unchanged for trend continuity; content_shift_* reports 0.
        assertEquals(1, session.shiftCount)
        assertEquals(150.0, session.summaryAttrs()["shift_sum_dp"])
        assertEquals(150.0, session.shiftAttrs(0)["delta_dp"])
        assertEquals(0, session.contentShiftCount)
        assertEquals(0.0, session.summaryAttrs()["content_shift_sum_dp"])
        assertEquals(0.0, session.summaryAttrs()["content_shift_max_dp"])
        assertEquals(0, session.summaryAttrs()["content_shifts_after_positioned"])
        assertEquals(0.0, session.shiftAttrs(0)["content_delta_dp"])
    }

    @Test
    fun contentRowMovementTracksContentShiftParallelToLegacyShift() {
        var now = 0L
        val session =
            ThreadOpenTraceSession(
                surfaceKind = "thread",
                openKind = "latest",
                sampleRate = 1.0,
                recordCondition = "trace_sample",
                viewKey = "view-content-shift-merge",
                nowMs = { now },
                nowEpochMs = { 1_794_391_200_000L + now },
                random = Random(25),
            )
        val inputs =
            ThreadOpenFrameInputs().apply {
                density = 2f
                status = "content"
                messageRows = 2
                durableLastKnown = true
                backgroundRefreshing = true
                positioned = true
            }
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m1", offset = 100, size = 100),
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 200, size = 32),
                    ),
                totalItems = 2,
            ),
            inputs,
        )

        // Content row m1 moves +120px (+60dp) across frame 1 and +100px (+50dp) across frame 2 with same cause.
        now = 16L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m1", offset = 220, size = 100),
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 360, size = 32),
                    ),
                totalItems = 3,
            ),
            inputs,
        )
        now = 32L
        session.onFrame(
            FakeFrameRows(
                rows =
                    listOf(
                        FakeRow("m1", offset = 320, size = 100),
                        FakeRow(ThreadBottomScrollPaddingListItemKey, offset = 520, size = 32),
                    ),
                totalItems = 4,
            ),
            inputs,
        )
        session.finish(ThreadOpenEnd.Left, t = 48L)

        assertEquals(1, session.shiftCount)
        assertEquals(1, session.contentShiftCount)
        assertEquals(1, session.contentShiftsAfterPositioned)
        assertEquals(110.0, session.summaryAttrs()["content_shift_sum_dp"])
        assertEquals(110.0, session.summaryAttrs()["content_shift_max_dp"])
        assertEquals(110.0, session.shiftAttrs(0)["content_delta_dp"])
        assertEquals(160.0, session.summaryAttrs()["shift_sum_dp"])
    }
}
