package build.raft.app.thread

import build.raft.app.data.MessageDeleteResult
import build.raft.app.data.MessageEditResult
import build.raft.app.data.MessageEditSource
import build.raft.app.data.MessageEditSourceResult
import build.raft.app.data.MessageHideResult
import build.raft.app.data.MessageMutationRefusal
import build.raft.app.data.RaftMessageMutationApi
import build.raft.app.data.RaftPendingMessageDeleteLogoutFlusher
import build.raft.app.data.ScreenError
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageHidden
import build.raft.app.model.MessageId
import build.raft.app.model.MessageUpdated
import build.raft.app.model.ResolvedInlineQuote
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #proj-mobile:#523 (flag `message_edit_delete_v0`): who may edit or delete what and when (design
 * "编辑与删除消息" v18 a–d, Architecture #46), what a save's answer does to the edit, the merge that
 * never lets an older text come back, and the page host end to end against a fake server.
 */
class ThreadMessageMutationTest {
    private val created = "2026-12-02T08:00:00.000Z"
    private val until = "2026-12-02T08:02:00.000Z"
    private val createdMillis = parseRaftTimestampEpochMillisOrNull(created)!!
    private val untilMillis = parseRaftTimestampEpochMillisOrNull(until)!!

    private fun own(
        id: String = "m1",
        body: String = "hello",
        // Shaped like a list row: the server sends mutableUntil but no bodyRevision.
        bodyRevision: Long? = null,
        mutableUntil: String? = until,
    ) = RaftThreadMessageItem(
        id = id,
        authorId = "u-me",
        authorName = "Me",
        authorKind = "human",
        isOwn = true,
        timestampLabel = created,
        createdAtEpochMillis = createdMillis,
        body = body,
        bodyRevision = bodyRevision,
        mutableUntil = mutableUntil,
    )

    private fun ability(message: RaftThreadMessageItem, now: Long = createdMillis + 1_000, canPost: Boolean = true, hide: Boolean = false) =
        threadMessageMutationAbility(message, now, canPost, hide)

    // ---- Who may do what ----------------------------------------------------------------------

    @Test
    fun theAuthorMayEditAndDeleteOnlyInsideTheWindow() {
        val message = own()
        assertEquals(ThreadMessageMutationAbility(edit = true, deleteForEveryone = true), ability(message))
        assertEquals(ThreadMessageMutationAbility(edit = true, deleteForEveryone = true), ability(message, now = untilMillis - 1_000))
        assertEquals(ThreadMessageMutationAbility.None, ability(message, now = untilMillis))
        assertEquals(ThreadMessageMutationAbility.None, ability(message, now = untilMillis + 1_000))
        assertEquals(2, message.mutationWindowMinutes())
        // No window from the server (old payloads, flag on before the server): nothing offered.
        assertEquals(ThreadMessageMutationAbility.None, ability(own(mutableUntil = null)))
    }

    @Test
    fun deleteDoesNotNeedPostingRightsButEditDoes() {
        assertEquals(ThreadMessageMutationAbility(edit = false, deleteForEveryone = true), ability(own(), canPost = false))
    }

    @Test
    fun othersMessagesOfferOnlyDeleteForMeOnceTheRouteExists() {
        val theirs = own().copy(isOwn = false, authorId = "u-other")
        assertEquals(ThreadMessageMutationAbility.None, ability(theirs))
        assertEquals(ThreadMessageMutationAbility(hideForMe = true), ability(theirs, hide = true))
        val agent = own().copy(authorKind = "agent")
        assertFalse(ability(agent).edit)
        assertFalse(ability(agent).deleteForEveryone)
        assertEquals(listOf(ThreadMessageDeleteChoice.ForEveryone, ThreadMessageDeleteChoice.ForMe), threadMessageDeleteChoices(ability(own(), hide = true)))
        assertEquals(listOf(ThreadMessageDeleteChoice.ForEveryone), threadMessageDeleteChoices(ability(own())))
    }

    @Test
    fun v0CannotEditCardsAssistantSentMessagesOrForwards() {
        assertFalse(ability(own().copy(delegatedBy = MessageDelegatedBy(id = "a", name = "Friday"))).edit)
        // The server's authorize refuses cards for delete too (409 edit_unavailable).
        assertEquals(ThreadMessageMutationAbility.None, ability(own().copy(metadata = mapOf("kind" to "action-card"))))
        assertFalse(ability(own().copy(messageType = "System")).delete)
        assertFalse(ability(own().copy(deletedAt = created)).delete)
        assertFalse(ability(own().copy(deliveryState = ThreadMessageDeliveryFailed)).delete)
        // An assistant-sent message keeps only its Retract (no time limit), never a Delete for everyone.
        assertEquals(ThreadMessageMutationAbility.None, ability(own().copy(delegatedBy = MessageDelegatedBy(id = "a", name = "Friday"))))
    }

    @Test
    fun nearWindowDeleteForEveryoneSendsAtOnceInsteadOfWaitingFiveSeconds() {
        // 5s Undo + 3s margin = 8s cutoff (matching web MESSAGE_DELETE_UNDO_MS + MESSAGE_DELETE_SEND_MARGIN_MS).
        assertFalse(sendsMessageDeleteAtOnce(untilMillis, ThreadMessageDeleteChoice.ForEveryone, nowMillis = untilMillis - 9_000L))
        assertTrue(sendsMessageDeleteAtOnce(untilMillis, ThreadMessageDeleteChoice.ForEveryone, nowMillis = untilMillis - 8_000L))
        assertTrue(sendsMessageDeleteAtOnce(untilMillis, ThreadMessageDeleteChoice.ForEveryone, nowMillis = untilMillis - 1_000L))
        assertFalse(sendsMessageDeleteAtOnce(untilMillis, ThreadMessageDeleteChoice.ForMe, nowMillis = untilMillis - 1_000L))
        assertFalse(sendsMessageDeleteAtOnce(mutableUntilMillis = null, choice = ThreadMessageDeleteChoice.ForMe, nowMillis = untilMillis))
    }

    @Test
    fun markersShowOnlyWithTheFlag() {
        val edited = own().copy(editedAt = "2026-12-02T08:00:30.000Z")
        assertTrue(threadMessageShowsEditedMarker(edited, enabled = true))
        assertFalse(threadMessageShowsEditedMarker(edited, enabled = false))
        assertFalse(threadMessageShowsEditedMarker(edited.copy(deletedAt = created), enabled = true))
        val deleted = own().copy(deletedAt = created, deletedBy = ThreadMessageDeletedByAuthor)
        assertTrue(threadMessageDeletedByAuthorLine(deleted, enabled = true))
        assertFalse(threadMessageDeletedByAuthorLine(deleted, enabled = false))
        assertFalse(threadMessageDeletedByAuthorLine(deleted.copy(deletedBy = "owner"), enabled = true))
    }

    // ---- Merge -------------------------------------------------------------------------------

    @Test
    fun anOlderFrameNeverPutsAnEarlierTextBack() {
        val held = own(body = "third", bodyRevision = 3L).copy(editedAt = "t3")
        val late = own(body = "second", bodyRevision = 2L).copy(editedAt = "t2")
        val merged = late.withMessageMutationFieldsMerged(held = held, update = late)
        assertEquals("third", merged.body)
        assertEquals(3L, merged.bodyRevision)
        assertEquals("t3", merged.editedAt)
        val newer = own(body = "fourth", bodyRevision = 4L).copy(editedAt = "t4")
        val forward = newer.withMessageMutationFieldsMerged(held = held, update = newer)
        assertEquals("fourth", forward.body)
        assertEquals(4L, forward.bodyRevision)
        // An update without the edit fields keeps what was known.
        val sparse = own(body = "third", bodyRevision = null).copy(editedAt = null, mutableUntil = null)
        val kept = sparse.withMessageMutationFieldsMerged(held = held, update = sparse)
        assertEquals(3L, kept.bodyRevision)
        assertEquals("t3", kept.editedAt)
        assertEquals(until, kept.mutableUntil)
    }

    @Test
    fun revisionsAreComparedOnlyWhenBothSidesHaveOne() {
        // Web #17893: a list row has no bodyRevision; the edit echo has one → the echo applies.
        val fromList = own(body = "hello")
        val echo = own(body = "hello (edited)", bodyRevision = 2L).copy(editedAt = "t2")
        val applied = fromList.mergeRealtimeUpdate(echo)
        assertEquals("hello (edited)", applied.body)
        assertEquals(2L, applied.bodyRevision)
        assertEquals("t2", applied.editedAt)
        // Both known, the incoming one older → ignored for the text; its other fields still apply.
        val reaction = RaftThreadReactionItem(emoji = "👍", count = 1, reactorIds = listOf("u-other"))
        val late = own(body = "hello (first)", bodyRevision = 1L).copy(reactions = listOf(reaction))
        val kept = applied.mergeRealtimeUpdate(late)
        assertEquals("hello (edited)", kept.body)
        assertEquals(2L, kept.bodyRevision)
        assertEquals(listOf(reaction), kept.reactions)
        // The held copy has one, the incoming row (reaction, sync) has none → its text applies as usual.
        val sync = applied.mergeRealtimeUpdate(own(body = "hello (synced)").copy(replyCount = 1))
        assertEquals("hello (synced)", sync.body)
        assertEquals(1, sync.replyCount)
    }

    @Test
    fun anEditsRealtimeEchoReadsTheRevisionAsADecimalStringAndComparesItAsANumber() {
        // slock staging 9b413f53 (#17863 merged; messageRealtimeProducerRegistry.ts): an author edit's
        // message:updated carries `bodyRevision` as a decimal string; other sources omit it.
        fun echo(content: String, revision: String?) =
            assertIs<MessageUpdated>(
                RealtimeEventMapper().map(
                    RealtimeSocketEvents.MessageUpdated,
                    """{"id":"m1","channelId":"c1","senderType":"user","senderId":"u-me","senderName":"Me",
                    "content":"$content","createdAt":"$created","seq":7,"messageType":"chat",
                    "editedAt":"2026-12-02T08:01:00.000Z","deletedBy":null,"mutableUntil":"$until"""" +
                        (revision?.let { ""","bodyRevision":$it}""" } ?: "}"),
                )
            ).message.toRaftThreadMessageItem(currentUserId = "u-me")
        val ninth = echo("ninth", "\"9\"")
        val tenth = echo("tenth", "\"10\"")
        assertEquals(9L, ninth.bodyRevision)
        assertEquals(10L, tenth.bodyRevision)
        // "9" > "10" as text; as numbers the late ninth loses.
        assertEquals("tenth", tenth.mergeRealtimeUpdate(ninth).body)
        assertEquals(10L, tenth.mergeRealtimeUpdate(ninth).bodyRevision)
        // A JSON number is read leniently; no revision at all stays null (never 1).
        assertEquals(11L, echo("eleventh", "11").bodyRevision)
        assertNull(echo("reaction", null).bodyRevision)
    }

    @Test
    fun localMutationsApplyToTheListAndHideKeepsPlaceholderOnlyForRootsWithReplies() {
        val plain = own(id = "m2")
        val rootWithReplies = own(id = "m3").copy(replyCount = 2)
        val quoter =
            own(id = "m4", body = ">>msg:m2\nreplying").copy(
                resolvedQuotes = mapOf("m2" to ResolvedInlineQuote(messageId = "m2", shortId = "m2", authorName = "Me", createdAt = created)),
            )
        val payload =
            RaftThreadScreenPayload(
                sourceThreadId = "c1",
                status = "content",
                messages = listOf(own(), plain, rootWithReplies, quoter),
                originMessage = own(id = "m-origin"),
            )
        val edited = payload.withLocalMessageMutation(ThreadLocalMessageMutation.Edited("m1", "new", 2L, "t2"))
        assertEquals("new", edited.messages.first().body)
        assertEquals(2L, edited.messages.first().bodyRevision)
        val deleted = payload.withLocalMessageMutation(ThreadLocalMessageMutation.Deleted("m1", created, ThreadMessageDeletedByAuthor))
        assertTrue(deleted.messages.first().isRetracted)
        assertEquals(ThreadMessageDeletedByAuthor, deleted.messages.first().deletedBy)

        // Plain message hidden: removed from list, and quoting message's resolvedQuotes cleared.
        val hiddenPlain = payload.withLocalMessageMutation(ThreadLocalMessageMutation.Hidden("m2", keepPlaceholder = false))
        assertFalse(hiddenPlain.messages.any { it.id == "m2" })
        assertNull(hiddenPlain.messages.first { it.id == "m4" }.resolvedQuotes)

        // Thread root with replies hidden: kept as a hiddenForMe placeholder with replyCount preserved.
        val hiddenRoot = payload.withLocalMessageMutation(ThreadLocalMessageMutation.Hidden("m3", keepPlaceholder = true))
        val rootRow = hiddenRoot.messages.first { it.id == "m3" }
        assertTrue(rootRow.hiddenForMe)
        assertEquals("", rootRow.body)
        assertEquals(2, rootRow.replyCount)

        // Open thread origin hidden: kept as a hiddenForMe placeholder.
        val hiddenOrigin = payload.withMessageHidden("m-origin", hiddenForMe = true)
        assertTrue(hiddenOrigin.originMessage!!.hiddenForMe)
        assertEquals("", hiddenOrigin.originMessage!!.body)

        // Realtime MessageHidden in a reply thread whose reply quotes a channel root clears its resolvedQuotes.
        val threadReply =
            own(id = "r1", body = ">>msg:m-root\nreplying in thread").copy(
                resolvedQuotes = mapOf("m-root" to ResolvedInlineQuote(messageId = "m-root", shortId = "m-root", authorName = "Me", createdAt = created)),
            )
        val replyThreadPayload =
            RaftThreadScreenPayload(
                sourceThreadId = "thread-ch-1",
                parentChannelId = "c1",
                status = "content",
                messages = listOf(threadReply),
                originMessage = own(id = "m-root"),
            )
        val afterRootHidden =
            replyThreadPayload.applyRealtimeEvent(
                event = MessageHidden(MessageId("m-root"), ChannelId("c1"), hiddenForMe = true),
                currentUserId = "u-me",
            )
        assertTrue(afterRootHidden.originMessage!!.hiddenForMe)
        assertNull(afterRootHidden.messages.single().resolvedQuotes)

        // Realtime MessageUpdated retracting a quoted message clears resolvedQuotes in a reply thread too.
        val afterRootDeleted =
            replyThreadPayload.applyRealtimeEvent(
                event =
                    assertIs<MessageUpdated>(
                        RealtimeEventMapper().map(
                            RealtimeSocketEvents.MessageUpdated,
                            """{"id":"m-root","channelId":"c1","senderType":"user","senderId":"u-me","senderName":"Me",
                            "content":"","createdAt":"$created","deletedAt":"$until","deletedBy":"author","seq":9,"messageType":"chat"}""",
                        )
                    ),
                currentUserId = "u-me",
            )
        assertTrue(afterRootDeleted.originMessage!!.isRetracted)
        assertNull(afterRootDeleted.messages.single().resolvedQuotes)

        // A stale local edit doesn't beat a newer version already shown.
        val newer = RaftThreadScreenPayload(messages = listOf(own(body = "v5", bodyRevision = 5L)))
        assertEquals("v5", newer.withLocalMessageMutation(ThreadLocalMessageMutation.Edited("m1", "v3", 3L, "t3")).messages.first().body)
    }

    @Test
    fun pendingLocalDeletesProjectOntoSliceAndRestoreWhenCleared() {
        val plain = own(id = "m1")
        val rootWithReplies = own(id = "m2").copy(replyCount = 3)
        val deletedForEveryone = own(id = "m3")
        val slice =
            ThreadTimelineSlice(
                status = "content",
                originStatus = "idle",
                messages = listOf(plain, rootWithReplies, deletedForEveryone),
                originMessage = null,
                focusedMessageId = null,
                focusedMessageRequestNonce = 0,
                canLoadMoreBefore = false,
                canLoadMoreAfter = false,
                olderMessagesStatus = "idle",
                newerMessagesStatus = "idle",
                emptyTitle = "",
                emptyDetail = null,
                sourceThreadId = "c1",
                alignOwnMessagesRight = false,
                compactConsecutiveMessages = true,
                surfaceKind = "channel",
                showMessageSaveAction = true,
                showReactionActions = true,
                showTaskOpenActions = false,
                showTaskStatusActions = false,
                canConvertMessagesToTasks = false,
                beginningReplyCountLabel = null,
            )
        val pending =
            ThreadPendingLocalDeletes(
                forEveryone = mapOf("m3" to created),
                hiddenForMe = setOf("m1", "m2"),
            )
        val projected = slice.withPendingLocalDeletes(pending)
        assertEquals(listOf("m2", "m3"), projected.messages.map { it.id })
        assertTrue(projected.messages[0].hiddenForMe)
        assertEquals(3, projected.messages[0].replyCount)
        assertTrue(projected.messages[1].isRetracted)
        assertEquals(ThreadMessageDeletedByAuthor, projected.messages[1].deletedBy)

        // Clearing pending deletes restores the original slice verbatim (Undo path).
        val restored = slice.withPendingLocalDeletes(ThreadPendingLocalDeletes())
        assertEquals(slice, restored)
    }

    // ---- What a save's answer does -------------------------------------------------------------

    private val session = ThreadMessageEditSession(messageId = "m1", originalBody = "hello", draftBeforeEdit = "half a reply", expectedRevision = 1L, loading = false)

    @Test
    fun expiryHandsTheEditedTextToTheComposerAheadOfTheOldDraft() {
        val outcome = threadMessageEditOutcome(session, "hello!", MessageEditResult.Refused(MessageMutationRefusal.WindowExpired))
        assertEquals(ThreadMessageEditOutcome.HandOff("hello!\n\nhalf a reply", ThreadMessageComposerNotice.EditExpired(2)), outcome)
        assertEquals("hello!", threadMessageEditHandOffText("hello!", ""))
        assertEquals(
            ThreadMessageComposerNotice.EditLimitReached,
            (threadMessageEditOutcome(session, "x", MessageEditResult.Refused(MessageMutationRefusal.EditLimitReached)) as ThreadMessageEditOutcome.HandOff).notice,
        )
        assertEquals(
            ThreadMessageComposerNotice.DeletedElsewhere,
            (threadMessageEditOutcome(session, "x", MessageEditResult.Refused(MessageMutationRefusal.AlreadyDeleted)) as ThreadMessageEditOutcome.HandOff).notice,
        )
    }

    @Test
    fun aConflictKeepsTheBoxOpenAndBothButtonsMoveToTheCurrentVersion() {
        val outcome =
            threadMessageEditOutcome(session, "mine", MessageEditResult.Refused(MessageMutationRefusal.RevisionConflict(2L, "theirs")))
        val kept = assertIs<ThreadMessageEditOutcome.KeepEditing>(outcome).session
        assertEquals(ThreadMessageEditConflict(2L, "theirs"), kept.conflict)
        val (viewed, text) = kept.acceptCurrentVersion()!!
        assertEquals("theirs", text)
        assertEquals(2L, viewed.expectedRevision)
        assertNull(viewed.conflict)
        val overwritten = kept.overwriteWithMine()!!
        assertEquals(2L, overwritten.expectedRevision)
        assertNull(overwritten.conflict)
    }

    @Test
    fun rateLimitReadOnlyUnavailableAndFailuresEachHaveTheirOwnEnd() {
        val limited = threadMessageEditOutcome(session, "x", MessageEditResult.Refused(MessageMutationRefusal.RateLimited(30)))
        assertEquals(30, assertIs<ThreadMessageEditOutcome.KeepEditing>(limited).session.rateLimitedSeconds)
        assertEquals(
            ThreadMessageEditOutcome.ReadOnly("half a reply", "x"),
            threadMessageEditOutcome(session, "x", MessageEditResult.Refused(MessageMutationRefusal.ChannelReadOnly)),
        )
        assertEquals(
            ThreadMessageEditOutcome.Unavailable("half a reply"),
            threadMessageEditOutcome(session, "x", MessageEditResult.Refused(MessageMutationRefusal.EditUnavailable)),
        )
        val failed = threadMessageEditOutcome(session, "x", MessageEditResult.Refused(MessageMutationRefusal.Failed(ScreenError(code = "boom"))))
        assertEquals(ThreadMessageEditToast.SaveFailed, assertIs<ThreadMessageEditOutcome.KeepEditing>(failed).toast)
        val saved = threadMessageEditOutcome(session, "x", MessageEditResult.Saved(2L, "t2"))
        assertEquals(ThreadMessageEditOutcome.Saved(text = "x", bodyRevision = 2L, editedAt = "t2", draftBeforeEdit = "half a reply"), saved)
    }

    @Test
    fun aRetryOfTheSameTextAndVersionReusesTheRequestId() {
        var n = 0
        val next = { "id-${++n}" }
        val (s1, id1) = session.requestIdFor("x", 1L, next)
        val (s2, id2) = s1.requestIdFor("x", 1L, next)
        val (_, id3) = s2.requestIdFor("y", 1L, next)
        assertEquals("id-1", id1)
        assertEquals("id-1", id2)
        assertEquals("id-2", id3)
    }

    @Test
    fun theEditSourceDecidesWhetherAnEditStarts() {
        val source = MessageEditSource("hello", 3L)
        assertEquals(ThreadMessageEditStart.Begin(source), threadMessageEditStart(MessageEditSourceResult.Ready(source), 2))
        assertEquals(
            ThreadMessageEditStart.Refuse(ThreadMessageEditToast.LimitReached),
            threadMessageEditStart(MessageEditSourceResult.Ready(MessageEditSource("hello", 11L)), 2),
        )
        assertEquals(
            ThreadMessageEditStart.Refuse(ThreadMessageEditToast.LimitReached),
            threadMessageEditStart(MessageEditSourceResult.Refused(MessageMutationRefusal.EditLimitReached), 2),
        )
        assertEquals(
            ThreadMessageEditStart.Refuse(ThreadMessageEditToast.Unavailable),
            threadMessageEditStart(MessageEditSourceResult.Refused(MessageMutationRefusal.EditUnavailable), 2),
        )
        // Kirby (web #17893 `message.edit.readOnly`): nothing typed yet, so a plain "can't post" toast.
        assertEquals(
            ThreadMessageEditStart.Refuse(ThreadMessageEditToast.ReadOnly),
            threadMessageEditStart(MessageEditSourceResult.Refused(MessageMutationRefusal.ChannelReadOnly), 2),
        )
        assertEquals(
            ThreadMessageEditStart.Refuse(ThreadMessageEditToast.Expired(2)),
            threadMessageEditStart(MessageEditSourceResult.Refused(MessageMutationRefusal.WindowExpired), 2),
        )
    }

    // ---- The page host against a fake server -------------------------------------------------------

    private class FakeComposer(var text: String) : ThreadMessageEditComposerPort {
        val replaced = mutableListOf<String>()

        override fun currentText(): String = text

        override fun replaceText(text: String, focus: Boolean) {
            this.text = text
            replaced += text
        }
    }

    private class FakeApi : RaftMessageMutationApi {
        var source: MessageEditSourceResult = MessageEditSourceResult.Ready(MessageEditSource("hello", 1L))
        val edits = mutableListOf<MessageEditResult>()
        val editRequests = mutableListOf<Triple<String, Long, String>>()
        var delete: MessageDeleteResult = MessageDeleteResult.Deleted("2026-12-02T08:01:00.000Z", "author")
        val deleteRequests = mutableListOf<Pair<String, String>>()
        var hide: MessageHideResult = MessageHideResult.Done(messageId = "m1", channelId = "c1", hiddenForMe = false)
        val hideRequests = mutableListOf<Pair<String, String>>()
        var hideGate: CompletableDeferred<Unit>? = null

        override suspend fun editSource(serverId: ServerId, messageId: String) = source

        override suspend fun edit(serverId: ServerId, messageId: String, content: String, expectedRevision: Long, requestId: String): MessageEditResult {
            editRequests += Triple(content, expectedRevision, requestId)
            return edits.removeFirst()
        }

        override suspend fun deleteForEveryone(serverId: ServerId, messageId: String): MessageDeleteResult {
            deleteRequests += serverId.value to messageId
            return delete
        }

        override suspend fun hideForMe(serverId: ServerId, messageId: String): MessageHideResult {
            hideRequests += serverId.value to messageId
            hideGate?.await()
            return when (val current = hide) {
                is MessageHideResult.Done -> current.copy(messageId = messageId)
                is MessageHideResult.Refused -> current
            }
        }
    }

    private data class UndoToastRecord(
        val toast: ThreadMessageMutationToast.DeleteUndo,
        var dismissed: Boolean = false,
    )

    private class Harness(
        scope: TestScope,
        initialNow: Long,
        hideForMeAvailable: Boolean = true,
        uiScope: CoroutineScope = scope,
        flushScope: CoroutineScope = scope,
        serverId: String = "s1",
    ) {
        var now: Long = initialNow
        var activeServer: Boolean = true
        val api = FakeApi()
        val composer = FakeComposer("half a reply")
        val applied = mutableListOf<ThreadLocalMessageMutation>()
        val toasts = mutableListOf<ThreadMessageMutationToast>()
        val undoToasts = mutableListOf<UndoToastRecord>()
        val hiddenConfirmed = mutableListOf<String>()
        val restoredBatches = mutableListOf<List<String>>()
        private var ids = 0
        val host =
            ThreadMessageMutationHost(
                serverId = serverId,
                api = api,
                composer = composer,
                applyLocal = { applied += it },
                toast = { toasts += it },
                scope = uiScope,
                flushScope = flushScope,
                showUndoToast = { undoToast ->
                    val record = UndoToastRecord(undoToast)
                    undoToasts += record
                    ({ record.dismissed = true })
                },
                onMessageHiddenConfirmed = { messageId, _, _ -> hiddenConfirmed += messageId },
                isActiveServer = { activeServer },
                onRowsRestored = { restoredBatches += it },
                nowMillis = { now },
                nowIso = { "now" },
                newRequestId = { "req-${++ids}" },
                hideForMeAvailable = hideForMeAvailable,
            )
    }

    @Test
    fun anEditFetchesTheCurrentVersionSavesAndGivesTheDraftBackWithoutVerboseReceipt() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.api.source = MessageEditSourceResult.Ready(MessageEditSource("hello (server)", 2L))
        h.host.startEdit(own())
        assertTrue(h.host.editSession.value!!.loading)
        // A send while loading is the edit's and does nothing.
        assertTrue(h.host.submitEdit("whatever"))
        advanceUntilIdle()
        assertEquals("hello (server)", h.composer.text)
        h.api.edits += MessageEditResult.Saved(3L, "t3")
        assertTrue(h.host.submitEdit("hello (edited)"))
        advanceUntilIdle()
        assertEquals(listOf(Triple("hello (edited)", 2L, "req-1")), h.api.editRequests)
        assertEquals(listOf<ThreadLocalMessageMutation>(ThreadLocalMessageMutation.Edited("m1", "hello (edited)", 3L, "t3")), h.applied)
        assertEquals("half a reply", h.composer.text)
        assertNull(h.host.editSession.value)
        // slock#18119: no "N agents may have seen it" receipt toast after edit.
        assertTrue(h.toasts.isEmpty())
        // No edit open: the send is the composer's.
        assertFalse(h.host.submitEdit("a new message"))
    }

    @Test
    fun anExpiredRefusalWithoutMutationWindowMsStillSaysTwoMinutes() = runTest {
        // Staging (InNOut): the 409 carries only { code, error }, no mutationWindowMs.
        val refusal =
            build.raft.app.data.messageMutationRefusalOf(
                409,
                """{"code":"message_mutation_window_expired","error":"The time to edit or delete this message has expired."}""",
                traceId = "t1",
            )
        assertEquals(MessageMutationRefusal.WindowExpired, refusal)
        // Neither the answer nor the row says how long the window is: the server's 2 minutes.
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own().copy(createdAtEpochMillis = null, timestampLabel = ""))
        advanceUntilIdle()
        h.api.edits += MessageEditResult.Refused(refusal)
        h.host.submitEdit("late edit")
        advanceUntilIdle()
        assertEquals(ThreadMessageComposerNotice.EditExpired(2), h.host.composerNotice.value)
        h.api.delete = MessageDeleteResult.Refused(refusal)
        h.host.requestDelete(own(), canPost = true)
        h.host.confirmDelete()
        advanceUntilIdle()
        assertEquals(ThreadMessageMutationToast.DeleteExpired(2), h.toasts.last())
    }

    @Test
    fun expiryWhileEditingLeavesTheOriginalAndHandsTheTextOver() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.api.edits += MessageEditResult.Refused(MessageMutationRefusal.WindowExpired)
        h.host.submitEdit("late edit")
        advanceUntilIdle()
        assertTrue(h.applied.isEmpty())
        assertEquals("late edit\n\nhalf a reply", h.composer.text)
        assertEquals(ThreadMessageComposerNotice.EditExpired(2), h.host.composerNotice.value)
        h.host.onComposerSent()
        assertNull(h.host.composerNotice.value)
    }

    @Test
    fun aConflictThenOverwriteSavesOverTheCurrentVersionWithANewRequest() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.api.edits += MessageEditResult.Refused(MessageMutationRefusal.RevisionConflict(2L, "theirs"))
        h.host.submitEdit("mine")
        advanceUntilIdle()
        assertEquals(ThreadMessageEditConflict(2L, "theirs"), h.host.editSession.value?.conflict)
        h.api.edits += MessageEditResult.Saved(3L, "t3")
        h.composer.text = "mine"
        h.host.overwriteWithMine()
        advanceUntilIdle()
        assertEquals(listOf(Triple("mine", 1L, "req-1"), Triple("mine", 2L, "req-2")), h.api.editRequests)
        assertNull(h.host.editSession.value)
        assertTrue(h.toasts.isEmpty())
    }

    @Test
    fun cancelGivesTheDraftBackAndAnUnchangedSaveSendsNothing() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        assertTrue(h.host.submitEdit("hello"))
        assertTrue(h.api.editRequests.isEmpty())
        assertEquals("half a reply", h.composer.text)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.host.cancelEdit()
        assertEquals("half a reply", h.composer.text)
        assertNull(h.host.editSession.value)
    }

    @Test
    fun anUnavailableEditSourceSaysSoAndNeverOpensTheBox() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.api.source = MessageEditSourceResult.Refused(MessageMutationRefusal.EditUnavailable)
        h.host.startEdit(own())
        advanceUntilIdle()
        assertNull(h.host.editSession.value)
        assertTrue(h.composer.replaced.isEmpty())
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.Edit(ThreadMessageEditToast.Unavailable)), h.toasts)
    }

    @Test
    fun aRetriedSaveReusesItsRequestIdSoTheServerReplaysInsteadOfEditingTwice() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        val failure = ScreenError(code = "network", traceId = null)
        h.api.edits += MessageEditResult.Refused(MessageMutationRefusal.Failed(failure))
        h.host.submitEdit("hello, changed")
        advanceUntilIdle()
        assertEquals(ThreadMessageMutationToast.Edit(ThreadMessageEditToast.SaveFailed, failure), h.toasts.single())
        // The same text over the same version: same requestId (the server answers with the first save).
        h.api.edits += MessageEditResult.Saved(2L, "t2")
        h.host.submitEdit("hello, changed")
        advanceUntilIdle()
        assertEquals(listOf("req-1", "req-1"), h.api.editRequests.map { it.third })
        assertEquals(1, h.applied.size)
    }

    @Test
    fun aLateEchoOfAFailedSaveKeepsTheBoxOpenAndBecomesTheBase() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        // Save B fails on the way back (it did reach the server); the person types on to C.
        h.api.edits += MessageEditResult.Refused(MessageMutationRefusal.Failed(ScreenError(code = "network", traceId = null)))
        h.host.submitEdit("B")
        advanceUntilIdle()
        h.composer.text = "C"
        // Another device's edit is not adopted (it surfaces as a conflict on save).
        h.host.onMessagesChanged { own(body = "someone else", bodyRevision = 2L) }
        assertEquals(1L, h.host.editSession.value?.expectedRevision)
        // B's own echo: still editing, C stays, B's revision is the new base.
        h.host.onMessagesChanged { own(body = "B", bodyRevision = 2L) }
        val session = h.host.editSession.value!!
        assertEquals(2L, session.expectedRevision)
        assertNull(session.conflict)
        assertEquals("C", h.composer.text)
        h.api.edits += MessageEditResult.Saved(3L, "t3")
        h.host.submitEdit("C")
        advanceUntilIdle()
        assertEquals(Triple("C", 2L, "req-2"), h.api.editRequests.last())
        assertNull(h.host.editSession.value)
    }

    @Test
    fun aReadOnlyAnswerToTheEditFetchNeverDropsTypedText() = runTest {
        // Nothing typed while it loaded: the short toast.
        val quiet = Harness(this, createdMillis + 1_000)
        quiet.api.source = MessageEditSourceResult.Refused(MessageMutationRefusal.ChannelReadOnly)
        quiet.host.startEdit(own())
        advanceUntilIdle()
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.Edit(ThreadMessageEditToast.ReadOnly)), quiet.toasts)
        assertEquals("half a reply", quiet.composer.text)
        // The composer stays typeable while GET /edit is in flight; typed text stays and can be copied.
        val typing = Harness(this, createdMillis + 1_000)
        typing.api.source = MessageEditSourceResult.Refused(MessageMutationRefusal.ChannelReadOnly)
        typing.host.startEdit(own())
        typing.composer.text = "half a reply, more"
        advanceUntilIdle()
        assertNull(typing.host.editSession.value)
        assertEquals("half a reply, more", typing.composer.text)
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.ReadOnly("half a reply, more")), typing.toasts)
    }

    @Test
    fun textTypedWhileTheVersionLoadsComesBackWhenTheEditEnds() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        h.composer.text = "half a reply, more"
        advanceUntilIdle()
        assertEquals("hello", h.composer.text)
        h.host.cancelEdit()
        assertEquals("half a reply, more", h.composer.text)
    }

    @Test
    fun aRefusalThatEndsTheEditKeepsTheLatestBoxTextNotTheSubmittedOne() = runTest {
        // Cody (web #17893): B is submitted, C typed while the PATCH is in flight, then read-only.
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.api.edits += MessageEditResult.Refused(MessageMutationRefusal.ChannelReadOnly)
        h.composer.text = "B"
        h.host.submitEdit("B")
        h.composer.text = "C"
        advanceUntilIdle()
        assertEquals(Triple("B", 1L, "req-1"), h.api.editRequests.single())
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.ReadOnly("C")), h.toasts)
        assertEquals("half a reply", h.composer.text)
        // An ending that hands the text to the composer (expired) hands over C too.
        val late = Harness(this, createdMillis + 1_000)
        late.host.startEdit(own())
        advanceUntilIdle()
        late.api.edits += MessageEditResult.Refused(MessageMutationRefusal.WindowExpired)
        late.composer.text = "B"
        late.host.submitEdit("B")
        late.composer.text = "C"
        advanceUntilIdle()
        assertEquals("C\n\nhalf a reply", late.composer.text)
        // An emptied box falls back to the submitted text.
        val empty = Harness(this, createdMillis + 1_000)
        empty.host.startEdit(own())
        advanceUntilIdle()
        empty.api.edits += MessageEditResult.Refused(MessageMutationRefusal.ChannelReadOnly)
        empty.composer.text = "B"
        empty.host.submitEdit("B")
        empty.composer.text = ""
        advanceUntilIdle()
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.ReadOnly("B")), empty.toasts)
    }

    @Test
    fun aDeleteEchoDuringASaveHandsTheLatestBoxTextToTheDraft() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.api.edits += MessageEditResult.Refused(MessageMutationRefusal.AlreadyDeleted)
        h.composer.text = "B"
        h.host.submitEdit("B")
        h.composer.text = "C"
        // Deleted on another device while the PATCH is in flight.
        h.host.onMessagesChanged { own().copy(deletedAt = created, deletedBy = ThreadMessageDeletedByAuthor) }
        assertNull(h.host.editSession.value)
        assertEquals("C\n\nhalf a reply", h.composer.text)
        assertEquals(ThreadMessageComposerNotice.DeletedElsewhere, h.host.composerNotice.value)
        // The save's late answer changes nothing.
        advanceUntilIdle()
        assertEquals("C\n\nhalf a reply", h.composer.text)
    }

    @Test
    fun aReadOnlySaveOffersToCopyTheChangedText() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.api.edits += MessageEditResult.Refused(MessageMutationRefusal.ChannelReadOnly)
        h.host.submitEdit("hello, changed")
        advanceUntilIdle()
        assertNull(h.host.editSession.value)
        assertEquals("half a reply", h.composer.text)
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.ReadOnly("hello, changed")), h.toasts)
    }

    @Test
    fun aFailedEditSourceKeepsTheOpenEditAndShowsTheTraceId() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.composer.text = "hello, half-edited"
        val error = ScreenError(code = "message_mutation_failed_500", traceId = "a1b2c3d4")
        h.api.source = MessageEditSourceResult.Refused(MessageMutationRefusal.Failed(error))
        h.host.startEdit(own(id = "m2"))
        advanceUntilIdle()
        assertEquals("m1", h.host.editSession.value?.messageId)
        assertEquals(1L, h.host.editSession.value?.expectedRevision)
        assertEquals("hello, half-edited", h.composer.text)
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.Edit(ThreadMessageEditToast.StartFailed, error)), h.toasts)
    }

    @Test
    fun deletedElsewhereWhileEditingEndsTheEdit() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.composer.text = "half-edited"
        h.host.onMessagesChanged { own().copy(deletedAt = created) }
        assertNull(h.host.editSession.value)
        assertEquals("half-edited\n\nhalf a reply", h.composer.text)
        assertEquals(ThreadMessageComposerNotice.DeletedElsewhere, h.host.composerNotice.value)
    }

    @Test
    fun deleteForEveryoneWaitsFiveSecondsBeforeSendingAndSupportsUndo() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.requestDelete(own(), canPost = false)
        val request = h.host.deleteRequest.value!!
        assertEquals(listOf(ThreadMessageDeleteChoice.ForEveryone, ThreadMessageDeleteChoice.ForMe), request.choices)
        assertEquals(ThreadMessageDeleteChoice.ForEveryone, request.selected)

        // Confirm closes dialog, marks pending locally, shows Undo toast, and has NOT called the API yet.
        h.host.confirmDelete()
        assertNull(h.host.deleteRequest.value)
        assertTrue("m1" in h.host.pendingLocalDeletes.value.forEveryone)
        assertTrue(h.api.deleteRequests.isEmpty())
        assertEquals(1, h.undoToasts.size)
        assertEquals(1, h.undoToasts.single().toast.count)
        assertEquals(ThreadMessageDeleteChoice.ForEveryone, h.undoToasts.single().toast.singleChoice)

        // Tapping Undo before 5s cancels the request and restores the message without touching the server.
        h.undoToasts.single().toast.onUndo()
        advanceTimeBy(ThreadMessageDeleteUndoMillis + 1_000L)
        advanceUntilIdle()
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
        assertTrue(h.api.deleteRequests.isEmpty())
        assertTrue(h.applied.isEmpty())
        assertTrue(h.toasts.isEmpty())

        // Confirm again and let the 5s window elapse: API fires, mutation commits, no verbose receipt toast.
        h.host.requestDelete(own(), canPost = false)
        h.host.confirmDelete()
        advanceTimeBy(ThreadMessageDeleteUndoMillis - 1L)
        runCurrent()
        assertTrue(h.api.deleteRequests.isEmpty())
        advanceTimeBy(1L)
        advanceUntilIdle()
        assertEquals(listOf("s1" to "m1"), h.api.deleteRequests)
        assertEquals(listOf<ThreadLocalMessageMutation>(ThreadLocalMessageMutation.Deleted("m1", "2026-12-02T08:01:00.000Z", "author")), h.applied)
        // Held across the async SharedThreadStore hop until the rendered timeline observes the retraction.
        assertTrue("m1" in h.host.pendingLocalDeletes.value.forEveryone)
        h.host.onMessagesChanged { id ->
            if (id == "m1") own().copy(deletedAt = "2026-12-02T08:01:00.000Z", deletedBy = ThreadMessageDeletedByAuthor) else null
        }
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
        assertTrue(h.toasts.isEmpty())
    }

    @Test
    fun deleteForMeSendsPutHiddenAfterUndoWindowAndPassesHiddenForMeFlag() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        val other = own(id = "m-other").copy(isOwn = false, authorId = "u-other")
        h.api.hide = MessageHideResult.Done(messageId = "m-other", channelId = "c1", hiddenForMe = true)

        h.host.requestDelete(other, canPost = true)
        val request = h.host.deleteRequest.value!!
        assertEquals(listOf(ThreadMessageDeleteChoice.ForMe), request.choices)
        assertEquals(ThreadMessageDeleteChoice.ForMe, request.selected)
        assertFalse(request.offersForEveryoneOption)

        h.host.confirmDelete()
        assertTrue("m-other" in h.host.pendingLocalDeletes.value.hiddenForMe)
        assertEquals(1, h.undoToasts.single().toast.count)
        assertEquals(ThreadMessageDeleteChoice.ForMe, h.undoToasts.single().toast.singleChoice)
        assertTrue(h.api.hideRequests.isEmpty())

        advanceTimeBy(ThreadMessageDeleteUndoMillis)
        advanceUntilIdle()
        assertEquals(listOf("s1" to "m-other"), h.api.hideRequests)
        assertEquals(listOf<ThreadLocalMessageMutation>(ThreadLocalMessageMutation.Hidden("m-other", keepPlaceholder = true)), h.applied)
        assertEquals(listOf("m-other"), h.hiddenConfirmed)
        // Held across the async SharedThreadStore hop until the rendered timeline observes the hide.
        assertTrue("m-other" in h.host.pendingLocalDeletes.value.hiddenForMe)
        h.host.onMessagesChanged { id ->
            if (id == "m-other") other.asHiddenForMePlaceholder() else null
        }
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
        assertTrue(h.toasts.isEmpty())
    }

    @Test
    fun windowExpiringWhileModalOpenDisablesForEveryoneAndSwitchesToForMe() = runTest {
        val h = Harness(this, untilMillis - 1_000L)
        h.host.requestDelete(own(), canPost = true)
        val open = h.host.deleteRequest.value!!
        assertTrue(open.offersForEveryoneOption)
        assertFalse(open.windowClosed)
        assertEquals(ThreadMessageDeleteChoice.ForEveryone, open.effectiveSelected)

        h.host.onDeleteWindowClosed("m1")
        val afterClose = h.host.deleteRequest.value!!
        assertTrue(afterClose.windowClosed)
        assertEquals(ThreadMessageDeleteChoice.ForMe, afterClose.effectiveSelected)
        // Selecting ForEveryone while closed is ignored.
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForEveryone)
        assertEquals(ThreadMessageDeleteChoice.ForMe, h.host.deleteRequest.value!!.effectiveSelected)

        h.host.confirmDelete()
        advanceTimeBy(ThreadMessageDeleteUndoMillis)
        advanceUntilIdle()
        assertTrue(h.api.deleteRequests.isEmpty())
        assertEquals(listOf("s1" to "m1"), h.api.hideRequests)
    }

    @Test
    fun ownMessagePastTwoMinutesOpensSingleOptionDeleteForMeDialog() = runTest {
        val h = Harness(this, untilMillis + 1_000L)
        h.host.requestDelete(own(), canPost = true)
        val request = h.host.deleteRequest.value!!
        assertEquals(listOf(ThreadMessageDeleteChoice.ForMe), request.choices)
        assertEquals(ThreadMessageDeleteChoice.ForMe, request.selected)
        assertFalse(request.offersForEveryoneOption)
        assertTrue(h.toasts.isEmpty())
    }

    @Test
    fun deleteForEveryoneNearWindowEndSendsImmediatelyWithPlainDeletedToast() = runTest {
        val h = Harness(this, untilMillis - 4_000L)
        h.host.requestDelete(own(), canPost = true)
        h.host.confirmDelete()
        advanceUntilIdle()
        assertEquals(listOf("s1" to "m1"), h.api.deleteRequests)
        assertTrue(h.undoToasts.isEmpty())
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.DeletedPlain), h.toasts)
        assertEquals(1, h.applied.size)
    }

    @Test
    fun consecutiveDeletesCoalesceIntoOneUndoToastAndUndoRestoresAll() = runTest {
        val h = Harness(this, createdMillis + 1_000L)
        h.host.requestDelete(own(id = "m1"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        assertEquals(1, h.undoToasts.last().toast.count)

        advanceTimeBy(3_000L)
        runCurrent()
        assertTrue(h.api.hideRequests.isEmpty())

        // Second delete coalesces into the same Undo batch ("Deleted 2 messages") and restarts the 5s timer.
        h.host.requestDelete(own(id = "m2"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        assertEquals(2, h.undoToasts.last().toast.count)
        assertNull(h.undoToasts.last().toast.singleChoice)
        assertTrue(h.undoToasts[0].dismissed)
        assertEquals(setOf("m1", "m2"), h.host.pendingLocalDeletes.value.hiddenForMe)

        // 3s after second delete (6s after first): still waiting because the batch timer restarted.
        advanceTimeBy(3_000L)
        runCurrent()
        assertTrue(h.api.hideRequests.isEmpty())

        // Tapping Undo restores BOTH messages without calling the server.
        h.undoToasts.last().toast.onUndo()
        advanceTimeBy(ThreadMessageDeleteUndoMillis + 1_000L)
        advanceUntilIdle()
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
        assertTrue(h.api.hideRequests.isEmpty())
    }

    @Test
    fun hardDeadlineSendsDeleteForEveryoneBeforeWindowClosesEvenWhenCoalesced() = runTest {
        // m1 has 10s left in its 2m window -> hard deadline fires at 10s - 3s = 7s.
        val h = Harness(this, untilMillis - 10_000L)
        h.host.requestDelete(own(id = "m1"), canPost = true)
        h.host.confirmDelete()
        assertTrue("m1" in h.host.pendingLocalDeletes.value.forEveryone)

        // 4s later, a second ForMe delete restarts the 5s Undo timer (until t = 9s),
        // but m1's hard deadline at t = 7s still sends m1 on its own before the 2m cutoff!
        advanceTimeBy(4_000L)
        h.now += 4_000L
        h.host.requestDelete(own(id = "m2"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        assertEquals(2, h.undoToasts.last().toast.count)

        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(listOf("s1" to "m1"), h.api.deleteRequests)
        assertTrue(h.api.hideRequests.isEmpty())
        // m2 stays in the Undo toast with updated count 1.
        assertEquals(1, h.undoToasts.last().toast.count)
        assertEquals(ThreadMessageDeleteChoice.ForMe, h.undoToasts.last().toast.singleChoice)

        // Remaining 2s elapse -> m2 sends too.
        advanceTimeBy(2_000L)
        advanceUntilIdle()
        assertEquals(listOf("s1" to "m2"), h.api.hideRequests)
    }

    @Test
    fun flushAllPendingDeletesCompletesOnFlushScopeEvenWhenUiScopeCancels() = runTest {
        val uiScope = CoroutineScope(coroutineContext + Job())
        val h = Harness(this, createdMillis + 1_000L, uiScope = uiScope, flushScope = this)
        h.host.requestDelete(own(id = "m-bg"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        assertTrue(h.api.hideRequests.isEmpty())

        // Simulate app background / leaving screen: flush pending deletes, then cancel UI scope.
        h.host.flushAllPendingDeletes()
        uiScope.cancel()
        advanceUntilIdle()

        assertEquals(listOf("s1" to "m-bg"), h.api.hideRequests)
        assertTrue(h.undoToasts.single().dismissed)
        assertEquals(listOf("m-bg"), h.hiddenConfirmed)
    }

    @Test
    fun crossServerSwitchAndLogoutFlushSendToOriginalServerWithoutMutatingNewServer() = runTest {
        val h = Harness(this, createdMillis + 1_000L, serverId = "server-A")
        h.api.hide = MessageHideResult.Refused(MessageMutationRefusal.Failed(ScreenError(code = "boom", traceId = "t1")))
        h.host.requestDelete(own(id = "m-cross"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()

        // User switches away from server-A before the flushed delete returns.
        h.activeServer = false
        RaftPendingMessageDeleteLogoutFlusher.register(h.host, h.host::endForSignOutAndJoin)
        try {
            RaftPendingMessageDeleteLogoutFlusher.flushBeforeLogout()
        } finally {
            RaftPendingMessageDeleteLogoutFlusher.unregister(h.host)
        }
        advanceUntilIdle()

        // Request went to server-A (its own serverId), and neither local store nor active toasts were touched.
        assertEquals(listOf("server-A" to "m-cross"), h.api.hideRequests)
        assertTrue(h.applied.isEmpty())
        assertTrue(h.toasts.isEmpty())
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
    }

    @Test
    fun logoutFlushesForgetsLocalStateAndFencesLateResponsesEvenOnSameServer() = runTest {
        val h = Harness(this, createdMillis + 1_000L, serverId = "server-same")
        val gate = CompletableDeferred<Unit>()
        h.api.hideGate = gate
        h.api.hide = MessageHideResult.Done(messageId = "m-acct-a", channelId = "c1", hiddenForMe = true)
        h.host.requestDelete(own(id = "m-acct-a"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        assertTrue("m-acct-a" in h.host.pendingLocalDeletes.value.hiddenForMe)

        // Account A signs out while the flushed hide request is still in flight; account B signs in
        // on the SAME server (activeServer stays true!).
        RaftPendingMessageDeleteLogoutFlusher.register(h.host, h.host::endForSignOutAndJoin)
        try {
            RaftPendingMessageDeleteLogoutFlusher.flushBeforeLogout()
        } finally {
            RaftPendingMessageDeleteLogoutFlusher.unregister(h.host)
        }
        // Local delete state was forgotten immediately on sign-out so account B never sees it hidden.
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
        assertEquals(listOf("server-same" to "m-acct-a"), h.api.hideRequests)

        // Now account A's late response arrives: session generation fence drops it completely.
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(h.applied.isEmpty())
        assertTrue(h.hiddenConfirmed.isEmpty())
        assertTrue(h.toasts.isEmpty())
    }

    @Test
    fun heldFailureToastWaitsForUndoToastAndDropsIfServerSwitchedMeanwhile() = runTest {
        // m1 has 10s left -> hard deadline fires at 7s; m2 keeps Undo toast alive until 9s.
        val h = Harness(this, untilMillis - 10_000L, serverId = "server-1")
        h.api.delete = MessageDeleteResult.Refused(MessageMutationRefusal.Failed(ScreenError(code = "boom", traceId = "t1")))
        h.host.requestDelete(own(id = "m1"), canPost = true)
        h.host.confirmDelete()

        advanceTimeBy(4_000L)
        h.now += 4_000L
        h.host.requestDelete(own(id = "m2"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()

        // At t = 7s, m1 hits hard deadline and fails, but m2's Undo toast is still active -> held!
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(listOf("server-1" to "m1"), h.api.deleteRequests)
        assertTrue(h.toasts.isEmpty(), "failure toast must wait while Undo toast is showing")

        // User switches away from server-1 before m2's Undo toast ends -> held failure toast is dropped.
        h.activeServer = false
        advanceTimeBy(2_000L)
        advanceUntilIdle()
        assertTrue(h.toasts.isEmpty(), "held failure toast from server-1 must be dropped after switching servers")
    }

    @Test
    fun multiDeleteUndoReportsRestoredIdsNewestFirstForVisibleFocusSelection() = runTest {
        val h = Harness(this, createdMillis + 1_000L)
        h.host.requestDelete(own(id = "m1"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        h.host.requestDelete(own(id = "m2"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        h.host.requestDelete(own(id = "m3"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()

        h.undoToasts.last().toast.onUndo()
        assertEquals(listOf(listOf("m3", "m2", "m1")), h.restoredBatches)
        // Newest row m3 scrolled off screen -> scans newest-to-oldest and picks m2.
        assertEquals("m2", firstVisibleRestoredMessageId(h.restoredBatches.single(), visibleMessageIds = setOf("m1", "m2")))
        assertNull(firstVisibleRestoredMessageId(h.restoredBatches.single(), visibleMessageIds = setOf("other")))
    }

    @Test
    fun deleteFailureAfterUndoWindowRestoresMessageAndShowsErrorToast() = runTest {
        val h = Harness(this, createdMillis + 1_000L)
        val failure = ScreenError(code = "boom", traceId = "t1")
        h.api.delete = MessageDeleteResult.Refused(MessageMutationRefusal.Failed(failure))
        h.host.requestDelete(own(id = "m1"), canPost = true)
        h.host.confirmDelete()
        assertTrue("m1" in h.host.pendingLocalDeletes.value.forEveryone)
        advanceTimeBy(ThreadMessageDeleteUndoMillis)
        advanceUntilIdle()
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
        assertTrue(h.applied.isEmpty())
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.DeleteFailed(failure)), h.toasts)

        // Delete-for-me failure also restores the message and uses DeleteForMeFailed toast.
        h.api.hide = MessageHideResult.Refused(MessageMutationRefusal.Failed(failure))
        h.host.requestDelete(own(id = "m2"), canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        advanceTimeBy(ThreadMessageDeleteUndoMillis)
        advanceUntilIdle()
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
        assertEquals(ThreadMessageMutationToast.DeleteForMeFailed(failure), h.toasts.last())
    }

    @Test
    fun deleteWhenHideRouteUnavailableAndPastWindowShowsExpiredToast() = runTest {
        val late = Harness(this, untilMillis + 1L, hideForMeAvailable = false)
        late.host.requestDelete(own(), canPost = true)
        assertNull(late.host.deleteRequest.value)
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.DeleteExpired(2)), late.toasts)
    }

    @Test
    fun confirmedDeletesHoldOverlayUntilTimelineReflectsMutationAndOverlapIsIdempotent() = runTest {
        val h = Harness(this, createdMillis + 1_000L)
        val plain = own(id = "m-plain", body = "secret plain")
        val root = own(id = "m-root", body = "secret root").copy(replyCount = 2)
        val everyone = own(id = "m-all", body = "secret for everyone")
        val baseSlice =
            ThreadTimelineSlice(
                status = "content",
                originStatus = "idle",
                messages = listOf(plain, root, everyone),
                originMessage = null,
                focusedMessageId = null,
                focusedMessageRequestNonce = 0,
                canLoadMoreBefore = false,
                canLoadMoreAfter = false,
                olderMessagesStatus = "idle",
                newerMessagesStatus = "idle",
                emptyTitle = "",
                emptyDetail = null,
                sourceThreadId = "c1",
                alignOwnMessagesRight = false,
                compactConsecutiveMessages = true,
                surfaceKind = "channel",
                showMessageSaveAction = true,
                showReactionActions = true,
                showTaskOpenActions = false,
                showTaskStatusActions = false,
                canConvertMessagesToTasks = false,
                beginningReplyCountLabel = null,
            )

        // Initial timeline observed before any mutation commits.
        h.host.onMessagesChanged { id -> baseSlice.messages.firstOrNull { it.id == id } }

        // 1. Plain Hide-for-me + Delete-for-everyone committed together after Undo expires.
        h.host.requestDelete(plain, canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        h.host.requestDelete(everyone, canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForEveryone)
        h.host.confirmDelete()

        advanceTimeBy(ThreadMessageDeleteUndoMillis)
        advanceUntilIdle()
        assertEquals(2, h.applied.size)

        // Frame before SharedThreadStore accepts ApplyLocalMessageMutation: baseSlice still has original rows,
        // pendingLocalDeletes still holds both -> zero 1-frame flash of original message bodies!
        assertEquals(setOf("m-plain"), h.host.pendingLocalDeletes.value.hiddenForMe)
        assertTrue("m-all" in h.host.pendingLocalDeletes.value.forEveryone)
        val preStoreRendered = baseSlice.withPendingLocalDeletes(h.host.pendingLocalDeletes.value)
        assertEquals(listOf("m-root", "m-all"), preStoreRendered.messages.map { it.id })
        assertTrue(preStoreRendered.messages.last().isRetracted)

        // An unrelated message update arrives while Store still has not applied m-plain / m-all: neither prunes early.
        h.host.onMessagesChanged { id -> baseSlice.messages.firstOrNull { it.id == id } }
        assertEquals(setOf("m-plain"), h.host.pendingLocalDeletes.value.hiddenForMe)
        assertTrue("m-all" in h.host.pendingLocalDeletes.value.forEveryone)

        // Transition frame: SharedThreadStore has now applied both mutations, while pendingLocalDeletes has not pruned yet.
        // withPendingLocalDeletes must be strictly idempotent (no double tombstone, no extra allocation).
        val storeAppliedSlice =
            baseSlice.copy(
                messages =
                    listOf(
                        root,
                        everyone.copy(deletedAt = "2026-12-02T08:01:00.000Z", deletedBy = ThreadMessageDeletedByAuthor).withoutRetractedContent(),
                    ),
            )
        assertSame(storeAppliedSlice, storeAppliedSlice.withPendingLocalDeletes(h.host.pendingLocalDeletes.value))

        // Effect observes storeAppliedSlice -> prunes both pending entries cleanly.
        h.host.onMessagesChanged { id -> storeAppliedSlice.messages.firstOrNull { it.id == id } }
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)

        // 2. Realtime echo arriving BEFORE HTTP response finishes prunes immediately on HTTP commit.
        val gate = CompletableDeferred<Unit>()
        h.api.hideGate = gate
        h.api.hide = MessageHideResult.Done(messageId = "m-root", channelId = "c1", hiddenForMe = true)
        h.host.requestDelete(root, canPost = true)
        h.host.selectDeleteChoice(ThreadMessageDeleteChoice.ForMe)
        h.host.confirmDelete()
        advanceTimeBy(ThreadMessageDeleteUndoMillis)
        runCurrent()
        assertEquals(listOf("s1" to "m-plain", "s1" to "m-root"), h.api.hideRequests)

        // Realtime message:hidden updates the timeline while HTTP PUT is still in flight.
        val rootHiddenSlice = storeAppliedSlice.copy(messages = listOf(root.asHiddenForMePlaceholder(), storeAppliedSlice.messages.last()))
        h.host.onMessagesChanged { id -> rootHiddenSlice.messages.firstOrNull { it.id == id } }
        assertEquals(setOf("m-root"), h.host.pendingLocalDeletes.value.hiddenForMe, "in-flight request keeps overlay until HTTP settles")

        // HTTP PUT returns Done -> sees latest timeline already has hiddenForMe=true and prunes at once.
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(h.host.pendingLocalDeletes.value.isEmpty)
    }
}
