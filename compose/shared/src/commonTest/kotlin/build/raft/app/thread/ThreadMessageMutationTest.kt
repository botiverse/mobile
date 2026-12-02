package build.raft.app.thread

import build.raft.app.data.MessageDeleteResult
import build.raft.app.data.MessageEditResult
import build.raft.app.data.MessageEditSource
import build.raft.app.data.MessageEditSourceResult
import build.raft.app.data.MessageHideResult
import build.raft.app.data.MessageMutationRefusal
import build.raft.app.data.RaftMessageMutationApi
import build.raft.app.data.ScreenError
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.MessageUpdated
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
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
    fun theReceiptCountsOnlyAgentsAndOnlyWhenOneRead() {
        assertNull(threadMessageMutationReceiptAgents(null))
        assertNull(threadMessageMutationReceiptAgents(0))
        assertEquals(2, threadMessageMutationReceiptAgents(2))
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
    fun localMutationsApplyToTheListAndHideOnlyRemovesListRows() {
        val payload = RaftThreadScreenPayload(sourceThreadId = "c1", status = "content", messages = listOf(own(), own(id = "m2")), originMessage = own(id = "m2"))
        val edited = payload.withLocalMessageMutation(ThreadLocalMessageMutation.Edited("m1", "new", 2L, "t2"))
        assertEquals("new", edited.messages.first().body)
        assertEquals(2L, edited.messages.first().bodyRevision)
        val deleted = payload.withLocalMessageMutation(ThreadLocalMessageMutation.Deleted("m1", created, ThreadMessageDeletedByAuthor))
        assertTrue(deleted.messages.first().isRetracted)
        assertEquals(ThreadMessageDeletedByAuthor, deleted.messages.first().deletedBy)
        val hidden = payload.withLocalMessageMutation(ThreadLocalMessageMutation.Hidden("m2"))
        assertEquals(listOf("m1"), hidden.messages.map { it.id })
        assertEquals("m2", hidden.originMessage?.id)
        // A stale local edit doesn't beat a newer version already shown.
        val newer = RaftThreadScreenPayload(messages = listOf(own(body = "v5", bodyRevision = 5L)))
        assertEquals("v5", newer.withLocalMessageMutation(ThreadLocalMessageMutation.Edited("m1", "v3", 3L, "t3")).messages.first().body)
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
        val saved = threadMessageEditOutcome(session, "x", MessageEditResult.Saved(2L, "t2", readByAgents = 0))
        assertNull(assertIs<ThreadMessageEditOutcome.Saved>(saved).receiptAgents)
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
        var delete: MessageDeleteResult = MessageDeleteResult.Deleted("2026-12-02T08:01:00.000Z", "author", 2)

        override suspend fun editSource(serverId: ServerId, messageId: String) = source

        override suspend fun edit(serverId: ServerId, messageId: String, content: String, expectedRevision: Long, requestId: String): MessageEditResult {
            editRequests += Triple(content, expectedRevision, requestId)
            return edits.removeFirst()
        }

        override suspend fun deleteForEveryone(serverId: ServerId, messageId: String) = delete

        override suspend fun hideForMe(serverId: ServerId, messageId: String) = MessageHideResult.Done

        override suspend fun unhideForMe(serverId: ServerId, messageId: String) = MessageHideResult.Done
    }

    private class Harness(scope: TestScope, now: Long) {
        val api = FakeApi()
        val composer = FakeComposer("half a reply")
        val applied = mutableListOf<ThreadLocalMessageMutation>()
        val toasts = mutableListOf<ThreadMessageMutationToast>()
        private var ids = 0
        val host =
            ThreadMessageMutationHost(
                serverId = "s1",
                api = api,
                composer = composer,
                applyLocal = { applied += it },
                toast = { toasts += it },
                scope = scope,
                nowMillis = { now },
                nowIso = { "now" },
                newRequestId = { "req-${++ids}" },
            )
    }

    @Test
    fun anEditFetchesTheCurrentVersionSavesAndGivesTheDraftBack() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.api.source = MessageEditSourceResult.Ready(MessageEditSource("hello (server)", 2L))
        h.host.startEdit(own())
        assertTrue(h.host.editSession.value!!.loading)
        // A send while loading is the edit's and does nothing.
        assertTrue(h.host.submitEdit("whatever"))
        advanceUntilIdle()
        assertEquals("hello (server)", h.composer.text)
        h.api.edits += MessageEditResult.Saved(3L, "t3", readByAgents = 2)
        assertTrue(h.host.submitEdit("hello (edited)"))
        advanceUntilIdle()
        assertEquals(listOf(Triple("hello (edited)", 2L, "req-1")), h.api.editRequests)
        assertEquals(listOf<ThreadLocalMessageMutation>(ThreadLocalMessageMutation.Edited("m1", "hello (edited)", 3L, "t3")), h.applied)
        assertEquals("half a reply", h.composer.text)
        assertNull(h.host.editSession.value)
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.EditReceipt(2)), h.toasts)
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
        h.api.edits += MessageEditResult.Saved(3L, "t3", readByAgents = 0)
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
        h.api.edits += MessageEditResult.Saved(2L, "t2", readByAgents = 0)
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
        h.api.edits += MessageEditResult.Saved(3L, "t3", readByAgents = 0)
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
    fun deleteForEveryoneConfirmsAppliesAndCountsAgents() = runTest {
        val h = Harness(this, createdMillis + 1_000)
        h.host.requestDelete(own(), canPost = false)
        val request = h.host.deleteRequest.value!!
        assertEquals(listOf(ThreadMessageDeleteChoice.ForEveryone), request.choices)
        assertEquals(ThreadMessageDeleteChoice.ForEveryone, request.selected)
        h.host.confirmDelete()
        advanceUntilIdle()
        assertNull(h.host.deleteRequest.value)
        assertEquals(listOf<ThreadLocalMessageMutation>(ThreadLocalMessageMutation.Deleted("m1", "2026-12-02T08:01:00.000Z", "author")), h.applied)
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.DeleteReceipt(2)), h.toasts)
    }

    @Test
    fun receiptsShowTheServersAgentCountAsIsAndNothingForZero() = runTest {
        // Kirby / web: N is the server's readBefore.agents, never computed here; 0 → no receipt.
        val h = Harness(this, createdMillis + 1_000)
        h.host.startEdit(own())
        advanceUntilIdle()
        h.api.edits += MessageEditResult.Saved(2L, "t2", readByAgents = 0)
        h.host.submitEdit("hello, changed")
        advanceUntilIdle()
        h.host.startEdit(own(id = "m2"))
        advanceUntilIdle()
        h.api.edits += MessageEditResult.Saved(2L, "t2", readByAgents = 3)
        h.host.submitEdit("hello, again")
        advanceUntilIdle()
        h.api.delete = MessageDeleteResult.Deleted("2026-12-02T08:01:00.000Z", "author", 0)
        h.host.requestDelete(own(id = "m3"), canPost = true)
        h.host.confirmDelete()
        advanceUntilIdle()
        h.api.delete = MessageDeleteResult.Deleted("2026-12-02T08:01:00.000Z", "author", 5)
        h.host.requestDelete(own(id = "m4"), canPost = true)
        h.host.confirmDelete()
        advanceUntilIdle()
        assertEquals(
            listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.EditReceipt(3), ThreadMessageMutationToast.DeleteReceipt(5)),
            h.toasts,
        )
        assertEquals(4, h.applied.size)
    }

    @Test
    fun deleteAfterTheWindowSaysSoAndAFailureKeepsTheDialog() = runTest {
        val late = Harness(this, untilMillis + 1)
        late.host.requestDelete(own(), canPost = true)
        assertNull(late.host.deleteRequest.value)
        assertEquals(listOf<ThreadMessageMutationToast>(ThreadMessageMutationToast.DeleteExpired(2)), late.toasts)

        val h = Harness(this, createdMillis + 1_000)
        h.api.delete = MessageDeleteResult.Refused(MessageMutationRefusal.Failed(ScreenError(code = "boom", traceId = "t1")))
        h.host.requestDelete(own(), canPost = true)
        h.host.confirmDelete()
        advanceUntilIdle()
        assertEquals(false, h.host.deleteRequest.value?.working)
        assertIs<ThreadMessageMutationToast.DeleteFailed>(h.toasts.single())
        h.api.delete = MessageDeleteResult.Refused(MessageMutationRefusal.WindowExpired)
        h.host.confirmDelete()
        advanceUntilIdle()
        assertNull(h.host.deleteRequest.value)
        assertEquals(ThreadMessageMutationToast.DeleteExpired(2), h.toasts.last())
    }
}
