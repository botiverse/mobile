package build.raft.app

import build.raft.app.data.ArtifactReviewDraftSummary
import build.raft.app.data.ArtifactReviewDraftsState
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RaftDraftChannelPlace
import build.raft.app.data.RaftDraftPlaceKind
import build.raft.app.data.RaftPendingOutboxStore
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedTasksDataStore
import build.raft.app.data.SharedTasksScope
import build.raft.app.data.TaskSnapshot
import build.raft.app.data.ThreadPendingSendFailedListing
import build.raft.app.data.ThreadPendingSendJournal
import build.raft.app.data.parseRaftDraftChannelPlace
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadId
import build.raft.app.model.topLevelThreadId
import build.raft.app.settings.buildStandaloneConversationThreadLaunchPayload
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.appendThreadQuoteToComposer
import build.raft.app.thread.key
import build.raft.app.thread.toInitialPayloadOrNull
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Drafts (drafts_section_v0, web botiverse/slock #12159 `useDrafts.ts` / `draftPlaces.ts`): which drafts
 * are listed and counted, where each is placed, their order, and the edit times kept beside the drafts.
 */
class RaftDraftsTest {
    private val directory =
        RaftDraftDirectory(
            serverId = "s1",
            channels =
                mapOf(
                    "general" to HomeChannelRow(threadId = topLevelThreadId(ChannelId("general")), channelId = ChannelId("general"), name = "general"),
                ),
            directMessages =
                mapOf(
                    "dm-alice" to
                        HomeDirectMessageRow(
                            threadId = topLevelThreadId(ChannelId("dm-alice")),
                            channelId = ChannelId("dm-alice"),
                            name = "Alice",
                        ),
                ),
            channelSymbols = mapOf("general" to "#"),
            tasks =
                listOf(
                    TaskSummary(
                        id = TaskId("task-7"),
                        title = "Ship drafts",
                        status = TaskStatus.InProgress,
                        taskNumber = 7,
                        channelId = ChannelId("general"),
                        conversationChannelId = ChannelId("conv-7"),
                        updatedAtLabel = "",
                    ),
                ),
        )

    private fun root(send: String) = record("send=$send|parent=_|mention=$send", send)

    private fun reply(stream: String, parent: String, channel: String) =
        record("send=$stream|parent=$parent|mention=$channel", stream, parent, channel)

    private fun record(key: String, send: String, parent: String? = null, mention: String? = null) =
        SharedThreadComposerDraftRecord(key = key, sendChannelId = send, parentMessageId = parent, mentionChannelId = mention ?: send)

    private fun draft(
        record: SharedThreadComposerDraftRecord,
        text: String,
        at: Long?,
        serverId: String? = null,
    ) = SharedThreadComposerDraftListing(
        record = record,
        text = text,
        editedAtEpochMillis = at,
        serverId = serverId,
    )

    @Test
    fun placesEachKindFromWhatTheDeviceHasWithoutAsking() {
        val drafts =
            listOf(
                draft(root("general"), "channel draft", 10),
                draft(root("dm-alice"), "dm draft", 20),
                draft(reply("thread-1", "msg-1", "general"), "thread draft", 30),
                // A thread nobody has replied to yet: the stream is still the parent channel.
                draft(reply("general", "msg-2", "general"), "first reply", 40),
                draft(root("conv-7"), "task draft", 50),
            )
        val listing = raftDraftListing(drafts, directory, lookups = emptyMap())

        assertEquals(emptySet(), listing.lookupChannelIds)
        assertEquals(5, listing.count)
        assertEquals(
            listOf(
                RaftDraftPlace.Task("conv-7", parentChannelId = "general", taskId = "task-7"),
                RaftDraftPlace.Thread("general", "msg-2", threadChannelId = null),
                RaftDraftPlace.Thread("general", "msg-1", threadChannelId = "thread-1"),
                RaftDraftPlace.Conversation("dm-alice", directMessage = true),
                RaftDraftPlace.Conversation("general", directMessage = false),
            ),
            listing.entries.map { it.place },
        )
    }

    @Test
    fun whitespaceOnlyDraftsAreNeitherListedNorCountedNorLookedUp() {
        val drafts =
            listOf(
                draft(root("general"), "   \n\t ", 10),
                draft(root("unknown"), "  ", 20),
                draft(root("dm-alice"), " hi ", 30),
            )
        val listing = raftDraftListing(drafts, directory, lookups = emptyMap())
        assertEquals(1, listing.count)
        assertEquals("send=dm-alice|parent=_|mention=dm-alice", listing.entries.single().key)
        assertEquals(emptySet(), listing.lookupChannelIds)
    }

    @Test
    fun newestEditFirstAndDraftsWithoutATimeLastInKeyOrder() {
        val drafts =
            listOf(
                draft(root("b-old"), "b", null),
                draft(root("general"), "older", 100),
                draft(root("a-old"), "a", null),
                draft(root("dm-alice"), "newer", 200),
            )
        val lookups =
            mapOf<String, RaftDraftChannelPlace?>(
                "a-old" to RaftDraftChannelPlace("a-old", "channel"),
                "b-old" to RaftDraftChannelPlace("b-old", "private"),
            )
        val keys = raftDraftListing(drafts, directory, lookups).entries.map { it.record() }
        assertEquals(listOf("dm-alice", "general", "a-old", "b-old"), keys)
    }

    private fun RaftDraftEntry.record(): String = key.substringAfter("send=").substringBefore('|')

    @Test
    fun unknownConversationsAreLookedUpAndOnlyAnswersPlaceThem() {
        val drafts =
            listOf(
                draft(root("conv-9"), "task elsewhere", 10),
                draft(root("other-server"), "not here", 20),
                draft(reply("thread-x", "msg-x", "unjoined"), "thread in an unjoined channel", 30),
            )
        val asking = raftDraftListing(drafts, directory, lookups = emptyMap())
        assertEquals(0, asking.count)
        assertEquals(setOf("conv-9", "other-server", "unjoined"), asking.lookupChannelIds)

        val answered =
            raftDraftListing(
                drafts,
                directory,
                lookups =
                    mapOf(
                        "conv-9" to RaftDraftChannelPlace("conv-9", "task", parentChannelId = "general", taskId = "task-9"),
                        // 404 / 403: remembered as "not here".
                        "other-server" to null,
                        "unjoined" to RaftDraftChannelPlace("unjoined", "channel"),
                    ),
            )
        assertEquals(emptySet(), answered.lookupChannelIds)
        assertEquals(
            listOf(
                RaftDraftPlace.Thread("unjoined", "msg-x", "thread-x"),
                RaftDraftPlace.Task("conv-9", "general", "task-9"),
            ),
            answered.entries.map { it.place },
        )
    }

    @Test
    fun channelLookupParsesTheChannelRow() {
        assertEquals(
            RaftDraftChannelPlace("c1", "task", parentChannelId = "p1", parentMessageId = null, taskId = "t1"),
            parseRaftDraftChannelPlace("""{"id":"c1","type":"Task","parentChannelId":"p1","taskId":"t1","name":"x"}"""),
        )
        assertNull(parseRaftDraftChannelPlace("""{"error":"Channel not found"}"""))
        assertNull(parseRaftDraftChannelPlace(null))
    }

    @Test
    fun anotherAccountOnTheSameServerDoesNotSeeTheFirstAccountsAnswers() = runTest {
        val lookups = RaftDraftPlaceLookups()
        val asked = mutableListOf<Pair<String, String>>()
        var account = "env|user-a"
        val fetch: suspend (String, String) -> RaftDraftLookupResult = { _, id ->
            asked += account to id
            if (account == "env|user-a") RaftDraftLookupResult.Found(RaftDraftChannelPlace(id, "channel")) else RaftDraftLookupResult.NotFound
        }

        // Signed out: nothing is asked or kept.
        assertTrue(lookups.ensure("s1", listOf("c1"), fetch))
        assertEquals(emptyList(), asked)

        lookups.bindAccount(account)
        lookups.ensure("s1", listOf("c1", "c2"), fetch)
        val a = RaftDraftPlaceLookups.Scope("env|user-a", "s1")
        assertEquals(setOf("c1", "c2"), lookups.state.value[a]?.keys)

        // Account B on the same server: A's answers (found and not-here alike) are gone and B asks again.
        account = "env|user-b"
        lookups.bindAccount(account)
        assertEquals(emptyMap(), lookups.state.value)
        assertEquals(RaftDraftPlaceLookups.Scope("env|user-b", "s1"), lookups.scope("s1"))
        lookups.ensure("s1", listOf("c1"), fetch)
        assertEquals(listOf("env|user-a" to "c1", "env|user-a" to "c2", "env|user-b" to "c1"), asked)
        assertEquals(mapOf("c1" to null), lookups.state.value[RaftDraftPlaceLookups.Scope("env|user-b", "s1")])
        assertNull(lookups.state.value[a])

        // Sign-out clears B's answers too.
        lookups.bindAccount(null)
        assertEquals(emptyMap(), lookups.state.value)
        assertNull(lookups.scope("s1"))
    }

    @Test
    fun editTimesAreKeptBesideTheDraftsAndOlderDraftsHaveNone() {
        val storage = InMemoryRaftKeyValueStore()
        var now = 1_000L
        val persistence = SharedThreadComposerDraftPersistence(storage, nowEpochMillis = { now })
        val key = "send=general|parent=_|mention=general"

        persistence.save(key, text = "hello", asTask = false)
        assertEquals(1_000L, persistence.draftListings().single().editedAtEpochMillis)

        // A save that leaves the text as it was (a flush, an attachment change) keeps the time.
        now = 2_000L
        persistence.save(key, text = "hello", asTask = true)
        assertEquals(1_000L, persistence.draftListings().single().editedAtEpochMillis)

        now = 3_000L
        persistence.save(key, text = "hello world", asTask = true)
        val listed = persistence.draftListings().single()
        assertEquals(3_000L, listed.editedAtEpochMillis)
        assertEquals("hello world", listed.text)
        assertEquals(key, listed.record.key)

        persistence.clear(key)
        assertEquals(emptyList(), persistence.draftListings())
        assertNull(storage.getString("${SharedThreadComposerDraftPersistence.DraftStoragePrefix}$key:editedAt"))

        // A draft written before edit times existed: listed, without a time, until its text changes.
        val legacy = "send=dm-alice|parent=_|mention=dm-alice"
        storage.putString("${SharedThreadComposerDraftPersistence.DraftStoragePrefix}$legacy:text", "from before")
        storage.putString(SharedThreadComposerDraftPersistence.ActiveIndexKey, legacy)
        assertNull(persistence.draftListings().single().editedAtEpochMillis)
        persistence.save(legacy, text = "from before", asTask = false)
        assertNull(persistence.draftListings().single().editedAtEpochMillis)
        now = 4_000L
        persistence.save(legacy, text = "from before, edited", asTask = false)
        assertEquals(4_000L, persistence.draftListings().single().editedAtEpochMillis)
    }

    @Test
    fun aQuoteReplyDraftsRowReadsItsReplyOrTheQuotesWords() {
        // web DraftsPanel (botiverse/slock #16158): the draft through `extractQuoteReplyPreviewText`.
        val labels = RaftDraftRowLabels(threadIn = { "Thread in $it" }, taskUntitled = "Untitled", unknownConversation = "Unknown", prefix = { "$it ·" })
        fun preview(text: String) =
            RaftDraftEntry("k", text, 1L, RaftDraftPlace.Conversation("general", directMessage = false)).toRaftDraftRowModel(directory, labels).preview
        val quoted = appendThreadQuoteToComposer("", "> Status page banner goes live at 9:00 PT\n> msg=c54e1234")
        // Quoted, nothing typed yet: the quote's words, without `>` or its ref line.
        assertEquals("Status page banner goes live at 9:00 PT", preview(quoted))
        assertEquals("Can we move it to 8:30?", preview(quoted + "Can we move it to 8:30?"))
    }

    @Test
    fun opensWhereTheDraftWasTyped() {
        fun open(place: RaftDraftPlace) =
            RaftDraftEntry("k", "x", 1L, place).toHomeMessageOpenRequest("s1", directory, SharedConversationDirectoryState())

        val channel = open(RaftDraftPlace.Conversation("general", directMessage = false))
        assertEquals(ChannelId("general"), channel?.conversationIdentity?.channelId)
        assertEquals(ConversationKind.Channel, channel?.conversationIdentity?.kind)
        assertNull(channel?.anchorMessageId)

        val thread = open(RaftDraftPlace.Thread("general", "msg-1", "thread-1"))
        assertEquals(ConversationKind.Thread, thread?.conversationIdentity?.kind)
        assertEquals(ChannelId("general"), thread?.conversationIdentity?.thread?.parentChannelId)
        assertEquals(MessageId("msg-1"), thread?.conversationIdentity?.thread?.parentMessageId)
        assertEquals(ChannelId("thread-1"), thread?.conversationIdentity?.thread?.streamChannelId)

        val task = open(RaftDraftPlace.Task("conv-7", "general", "task-7"))
        assertEquals(ConversationKind.Task, task?.conversationIdentity?.kind)
        assertEquals(ChannelId("conv-7"), task?.conversationIdentity?.channelId)
        assertIs<ThreadId>(task?.conversationIdentity?.threadId)
    }

    @Test
    fun jointChannelRootAndReplyDraftsAreListedAndOpenableInBothServersDrafts() {
        val serverADirectory =
            RaftDraftDirectory(
                serverId = "server-a",
                channels =
                    mapOf(
                        "chan-a" to
                            HomeChannelRow(
                                threadId = topLevelThreadId(ChannelId("chan-a")),
                                channelId = ChannelId("chan-a"),
                                kind = ConversationKind.Joint,
                                name = "wg-shared",
                                jointChannelId = "joint-42",
                            ),
                    ),
                channelSymbols = mapOf("chan-a" to "⇄"),
            )
        val serverBDirectory =
            RaftDraftDirectory(
                serverId = "server-b",
                channels =
                    mapOf(
                        "chan-b" to
                            HomeChannelRow(
                                threadId = topLevelThreadId(ChannelId("chan-b")),
                                channelId = ChannelId("chan-b"),
                                kind = ConversationKind.Joint,
                                name = "wg-shared",
                                jointChannelId = "joint-42",
                            ),
                    ),
                channelSymbols = mapOf("chan-b" to "⇄"),
            )
        val unrelatedServerDirectory =
            RaftDraftDirectory(
                serverId = "server-c",
                channels =
                    mapOf(
                        "other" to
                            HomeChannelRow(
                                threadId = topLevelThreadId(ChannelId("other")),
                                channelId = ChannelId("other"),
                                name = "general",
                            ),
                    ),
            )

        val rootRecord =
            SharedThreadComposerDraftRecord(
                key = "send=chan-a|parent=_|mention=chan-a|joint=joint-42",
                sendChannelId = "chan-a",
                mentionChannelId = "chan-a",
                jointChannelId = "joint-42",
            )
        val replyRecord =
            SharedThreadComposerDraftRecord(
                key = "send=thread-a|parent=msg-9|mention=chan-a|joint=joint-42",
                sendChannelId = "thread-a",
                parentMessageId = "msg-9",
                mentionChannelId = "chan-a",
                jointChannelId = "joint-42",
            )
        val drafts =
            listOf(
                draft(rootRecord, "shared channel note", 100),
                draft(replyRecord, "shared thread note", 200),
            )

        val listingA = raftDraftListing(drafts, serverADirectory, lookups = emptyMap())
        assertEquals(emptySet(), listingA.lookupChannelIds)
        assertEquals(
            listOf(
                RaftDraftPlace.Thread("chan-a", "msg-9", threadChannelId = "thread-a"),
                RaftDraftPlace.Conversation("chan-a", directMessage = false),
            ),
            listingA.entries.map { it.place },
        )

        // Server B places both onto its own local projection `chan-b` with zero server lookups!
        val listingB = raftDraftListing(drafts, serverBDirectory, lookups = emptyMap())
        assertEquals(emptySet(), listingB.lookupChannelIds)
        assertEquals(
            listOf(
                RaftDraftPlace.Thread("chan-b", "msg-9", threadChannelId = null),
                RaftDraftPlace.Conversation("chan-b", directMessage = false),
            ),
            listingB.entries.map { it.place },
        )

        // Opening both entries on Server B routes directly into Server B's local joint channel / reply thread.
        val openThreadB = listingB.entries[0].toHomeMessageOpenRequest("server-b", serverBDirectory, SharedConversationDirectoryState())
        assertEquals(ConversationKind.Thread, openThreadB?.conversationIdentity?.kind)
        assertEquals(ChannelId("chan-b"), openThreadB?.conversationIdentity?.thread?.parentChannelId)
        assertEquals(MessageId("msg-9"), openThreadB?.conversationIdentity?.thread?.parentMessageId)
        assertNull(openThreadB?.conversationIdentity?.thread?.streamChannelId)
        assertEquals("joint-42", openThreadB?.conversationIdentity?.jointChannelId)

        val openRootB = listingB.entries[1].toHomeMessageOpenRequest("server-b", serverBDirectory, SharedConversationDirectoryState())
        assertEquals(ConversationKind.Joint, openRootB?.conversationIdentity?.kind)
        assertEquals(ChannelId("chan-b"), openRootB?.conversationIdentity?.channelId)
        assertEquals("joint-42", openRootB?.conversationIdentity?.jointChannelId)

        // Activity/resolver path without explicit jointChannelId inherits it from the parent projection in conversationDirectory.
        val serverBConversationDir =
            SharedConversationDirectoryState(
                projectionsByCanonicalId =
                    mapOf(
                        "chan-b" to
                            build.raft.app.data.SharedConversationDirectoryProjection(
                                serverId = "server-b",
                                canonicalChannelId = "chan-b",
                                aliases = setOf("chan-b"),
                                conversationKind = ConversationKind.Joint,
                                surfaceKind = RaftThreadSurfaceKind.Channel,
                                channelKind = "joint",
                                title = "wg-shared",
                                jointChannelId = "joint-42",
                            ),
                    ),
            )
        val resolvedFromDir =
            resolveOpenRequest(
                serverId = "server-b",
                sourceMessageIdentity =
                    ConversationOpenSourceMessageIdentity(
                        source = ConversationOpenSource.ActivityRow,
                        messageId = "msg-reply-1",
                        channelId = null,
                        threadChannelId = "thread-b",
                        parentChannelId = "chan-b",
                        parentMessageId = "msg-9",
                        conversationKind = ConversationKind.Thread,
                    ),
                conversationDirectory = serverBConversationDir,
            )
        assertIs<ConversationOpenResolution.Resolved>(resolvedFromDir)
        assertEquals("joint-42", resolvedFromDir.request.conversationIdentity.jointChannelId)

        // Unrelated server does not show the joint channel draft once lookup returns 404 (null).
        val listingC = raftDraftListing(drafts, unrelatedServerDirectory, lookups = mapOf("chan-a" to null))
        assertEquals(0, listingC.count)
    }

    @Test
    fun duplicateSiblingJointDraftsDeduplicateKeepingNewestEdit() {
        val serverBDirectory =
            RaftDraftDirectory(
                serverId = "server-b",
                channels =
                    mapOf(
                        "chan-b" to
                            HomeChannelRow(
                                threadId = topLevelThreadId(ChannelId("chan-b")),
                                channelId = ChannelId("chan-b"),
                                kind = ConversationKind.Joint,
                                name = "wg-shared",
                                jointChannelId = "joint-42",
                            ),
                    ),
            )
        val older =
            draft(
                SharedThreadComposerDraftRecord(
                    key = "send=chan-a|parent=_|mention=chan-a|joint=joint-42",
                    sendChannelId = "chan-a",
                    mentionChannelId = "chan-a",
                    jointChannelId = "joint-42",
                ),
                "older text",
                100,
            )
        val newer =
            draft(
                SharedThreadComposerDraftRecord(
                    key = "send=chan-b|parent=_|mention=chan-b|joint=joint-42",
                    sendChannelId = "chan-b",
                    mentionChannelId = "chan-b",
                    jointChannelId = "joint-42",
                ),
                "newer text",
                200,
            )
        val listing = raftDraftListing(listOf(older, newer), serverBDirectory, lookups = emptyMap())
        assertEquals(1, listing.count)
        assertEquals("newer text", listing.entries.single().text)
    }

    @Test
    fun channelLookupParsesOptionalJointChannelId() {
        assertEquals(
            RaftDraftChannelPlace("c1", "joint", jointChannelId = "j1"),
            parseRaftDraftChannelPlace("""{"id":"c1","type":"joint","jointChannelId":"j1"}"""),
        )
    }

    @Test
    fun nonJointDraftFromAnotherServerResolvesNotHereWithoutLookup() {
        val drafts =
            listOf(
                draft(root("chan-on-s2"), "channel on server 2", 100, serverId = "s2"),
                draft(reply("thread-on-s2", "msg-2", "chan-on-s2"), "reply on server 2", 200, serverId = "s2"),
                draft(root("task-on-s2"), "task on server 2", 300, serverId = "s2"),
                // Draft on this server still resolves normally.
                draft(root("general"), "channel on server 1", 400, serverId = "s1"),
                // Legacy draft without serverId still falls back to lookup.
                draft(root("legacy-unjoined"), "legacy draft", 500, serverId = null),
            )

        assertEquals(
            RaftDraftPlaceResolution.NotHere,
            root("chan-on-s2").resolveRaftDraftPlace(directory, lookups = emptyMap(), draftServerId = "s2"),
        )
        assertEquals(
            RaftDraftPlaceResolution.NotHere,
            reply("thread-on-s2", "msg-2", "chan-on-s2").resolveRaftDraftPlace(directory, lookups = emptyMap(), draftServerId = "s2"),
        )

        val listing = raftDraftListing(drafts, directory, lookups = emptyMap())
        assertEquals(listOf(RaftDraftPlace.Conversation("general", directMessage = false)), listing.entries.map { it.place })
        assertEquals(setOf("legacy-unjoined"), listing.lookupChannelIds)
    }

    @Test
    fun jointChannelDraftSavedOnSiblingServerStillResolvesViaJointChannelRow() {
        val serverADirectory =
            RaftDraftDirectory(
                serverId = "s1",
                channels =
                    mapOf(
                        "chan-a" to
                            HomeChannelRow(
                                threadId = topLevelThreadId(ChannelId("chan-a")),
                                channelId = ChannelId("chan-a"),
                                kind = ConversationKind.Joint,
                                name = "wg-shared",
                                jointChannelId = "joint-42",
                            ),
                    ),
            )
        val jointRootRecord =
            SharedThreadComposerDraftRecord(
                key = "send=chan-b|parent=_|mention=chan-b|joint=joint-42",
                sendChannelId = "chan-b",
                mentionChannelId = "chan-b",
                jointChannelId = "joint-42",
            )
        val jointReplyRecord =
            SharedThreadComposerDraftRecord(
                key = "send=thread-b|parent=msg-9|mention=chan-b|joint=joint-42",
                sendChannelId = "thread-b",
                parentMessageId = "msg-9",
                mentionChannelId = "chan-b",
                jointChannelId = "joint-42",
            )
        val drafts =
            listOf(
                draft(jointRootRecord, "joint root from s2", 100, serverId = "s2"),
                draft(jointReplyRecord, "joint reply from s2", 200, serverId = "s2"),
            )

        val listing = raftDraftListing(drafts, serverADirectory, lookups = emptyMap())
        assertEquals(emptySet(), listing.lookupChannelIds)
        assertEquals(
            listOf(
                RaftDraftPlace.Thread("chan-a", "msg-9", threadChannelId = null),
                RaftDraftPlace.Conversation("chan-a", directMessage = false),
            ),
            listing.entries.map { it.place },
        )
    }

    @Test
    fun legacyDraftNotFoundPersistsAcrossColdRestartWithZeroLookups() = runTest {
        val storage = InMemoryRaftKeyValueStore()
        val legacyDrafts = listOf(draft(root("deleted-or-other-server"), "still kept", 100, serverId = null))
        val asked = mutableListOf<Pair<String, String>>()

        // Process 1: first cold start asks once, gets 404, remembers & persists it.
        val firstProcess = RaftDraftPlaceLookups(store = storage)
        firstProcess.bindAccount("env|user-a")
        val initialListing = raftDraftListing(legacyDrafts, directory, lookups = emptyMap())
        assertEquals(setOf("deleted-or-other-server"), initialListing.lookupChannelIds)

        assertTrue(
            firstProcess.ensure("s1", initialListing.lookupChannelIds) { serverId, channelId ->
                asked += serverId to channelId
                RaftDraftLookupResult.NotFound
            }
        )
        assertEquals(listOf("s1" to "deleted-or-other-server"), asked)
        val firstScope = RaftDraftPlaceLookups.Scope("env|user-a", "s1")
        assertEquals(mapOf("deleted-or-other-server" to null), firstProcess.state.value[firstScope])

        // Process 2 (simulated cold restart): fresh lookups instance on the same store hydrates 404s.
        val restartedProcess = RaftDraftPlaceLookups(store = storage)
        restartedProcess.bindAccount("env|user-a")
        val restartedAnswers = restartedProcess.state.value[firstScope].orEmpty()
        assertEquals(mapOf("deleted-or-other-server" to null), restartedAnswers)

        val restartedListing = raftDraftListing(legacyDrafts, directory, lookups = restartedAnswers)
        assertEquals(0, restartedListing.count)
        assertEquals(emptySet(), restartedListing.lookupChannelIds)

        assertTrue(
            restartedProcess.ensure("s1", listOf("deleted-or-other-server")) { serverId, channelId ->
                asked += serverId to channelId
                RaftDraftLookupResult.NotFound
            }
        )
        assertEquals(listOf("s1" to "deleted-or-other-server"), asked)

        // Persisted 404 on s1 does not block lookups on s2.
        assertTrue(
            restartedProcess.ensure("s2", listOf("deleted-or-other-server")) { serverId, channelId ->
                asked += serverId to channelId
                RaftDraftLookupResult.Found(RaftDraftChannelPlace(channelId, "channel"))
            }
        )
        assertEquals(
            listOf("s1" to "deleted-or-other-server", "s2" to "deleted-or-other-server"),
            asked,
        )
    }

    @Test
    fun forbiddenLookupStaysInMemoryOnlyAndRetriesAfterColdRestart() = runTest {
        val storage = InMemoryRaftKeyValueStore()
        val asked = mutableListOf<String>()

        // Process 1: 403 is remembered in-memory for the session, never persisted.
        val firstProcess = RaftDraftPlaceLookups(store = storage)
        firstProcess.bindAccount("env|user-a")
        assertTrue(
            firstProcess.ensure("s1", listOf("private-chan")) { _, id ->
                asked += "p1:$id"
                RaftDraftLookupResult.Forbidden
            }
        )
        // Same session does not re-request.
        assertTrue(
            firstProcess.ensure("s1", listOf("private-chan")) { _, id ->
                asked += "p1-repeat:$id"
                RaftDraftLookupResult.Forbidden
            }
        )
        assertEquals(listOf("p1:private-chan"), asked)
        assertNull(storage.getString(RaftDraftPlaceNotFoundStorageKey))

        // Process 2 (cold restart): 403 was not persisted, so re-invited private channel recovers.
        val restartedProcess = RaftDraftPlaceLookups(store = storage)
        restartedProcess.bindAccount("env|user-a")
        assertNull(restartedProcess.state.value[RaftDraftPlaceLookups.Scope("env|user-a", "s1")])

        assertTrue(
            restartedProcess.ensure("s1", listOf("private-chan")) { _, id ->
                asked += "p2:$id"
                RaftDraftLookupResult.Found(RaftDraftChannelPlace(id, "private"))
            }
        )
        assertEquals(listOf("p1:private-chan", "p2:private-chan"), asked)
        assertEquals(
            RaftDraftChannelPlace("private-chan", "private"),
            restartedProcess.state.value[RaftDraftPlaceLookups.Scope("env|user-a", "s1")]?.get("private-chan"),
        )
    }

    @Test
    fun bindAccountSignOutAndAccountSwitchClearPersistedNotFoundMisses() = runTest {
        val storage = InMemoryRaftKeyValueStore()
        val lookups = RaftDraftPlaceLookups(store = storage)
        lookups.bindAccount("env|user-a")
        lookups.ensure("s1", listOf("gone-1")) { _, _ -> RaftDraftLookupResult.NotFound }
        assertTrue(storage.getString(RaftDraftPlaceNotFoundStorageKey)?.contains("gone-1") == true)

        // Sign-out wipes persisted 404 misses.
        lookups.bindAccount(null)
        assertNull(storage.getString(RaftDraftPlaceNotFoundStorageKey))
        assertEquals(emptyMap(), lookups.state.value)

        // Re-binding account A after sign-out starts clean (no stale persisted misses).
        lookups.bindAccount("env|user-a")
        assertEquals(emptyMap(), lookups.state.value)

        // Persist again, then switch directly to account B: wipes persisted misses too.
        lookups.ensure("s1", listOf("gone-2")) { _, _ -> RaftDraftLookupResult.NotFound }
        assertTrue(storage.getString(RaftDraftPlaceNotFoundStorageKey)?.contains("gone-2") == true)
        lookups.bindAccount("env|user-b")
        assertNull(storage.getString(RaftDraftPlaceNotFoundStorageKey))
        assertEquals(emptyMap(), lookups.state.value)

        // Cold restart binding a different account purges stale persisted misses left by the previous account.
        lookups.ensure("s1", listOf("gone-b")) { _, _ -> RaftDraftLookupResult.NotFound }
        assertTrue(storage.getString(RaftDraftPlaceNotFoundStorageKey)?.contains("gone-b") == true)
        val restartedForA = RaftDraftPlaceLookups(store = storage)
        restartedForA.bindAccount("env|user-a")
        assertNull(storage.getString(RaftDraftPlaceNotFoundStorageKey))
        assertEquals(emptyMap(), restartedForA.state.value)
    }

    @Test
    fun persistedNotFoundMissesStayBoundedKeepingMostRecentEntries() = runTest {
        val storage = InMemoryRaftKeyValueStore()
        val firstProcess = RaftDraftPlaceLookups(store = storage, maxPersistedNotFoundPerServer = 3)
        firstProcess.bindAccount("env|user-a")
        for (index in 1..5) {
            firstProcess.ensure("s1", listOf("c$index")) { _, _ -> RaftDraftLookupResult.NotFound }
        }

        val restarted = RaftDraftPlaceLookups(store = storage, maxPersistedNotFoundPerServer = 3)
        restarted.bindAccount("env|user-a")
        val scope = RaftDraftPlaceLookups.Scope("env|user-a", "s1")
        assertEquals(setOf("c3", "c4", "c5"), restarted.state.value[scope]?.keys)
    }

    @Test
    fun failedSendsAreListedAlongsideComposerDraftsSortedNewestFirst() {
        val drafts =
            listOf(
                draft(root("general"), "still typing in general", 200, serverId = "s1"),
                draft(root("dm-alice"), "draft for alice", 50, serverId = "s1"),
            )
        val failed =
            listOf(
                ThreadPendingSendFailedListing(
                    localId = "local-send-1",
                    serverId = "s1",
                    sendChannelId = "general",
                    parentMessageId = null,
                    mentionChannelId = "general",
                    text = "failed channel msg",
                    attachmentCount = 0,
                    createdAtEpochMillis = 300,
                    errorCode = "network_error",
                    errorMessage = "offline",
                ),
                ThreadPendingSendFailedListing(
                    localId = "local-send-2",
                    serverId = "s1",
                    sendChannelId = "thread-1",
                    parentMessageId = "msg-1",
                    mentionChannelId = "general",
                    text = "failed thread reply",
                    attachmentCount = 0,
                    createdAtEpochMillis = 150,
                    errorCode = "timeout",
                    errorMessage = null,
                ),
                ThreadPendingSendFailedListing(
                    localId = "local-send-3",
                    serverId = "s1",
                    sendChannelId = "conv-7",
                    parentMessageId = null,
                    mentionChannelId = "conv-7",
                    text = "failed task reply",
                    attachmentCount = 0,
                    createdAtEpochMillis = 100,
                    errorCode = "http_500",
                    errorMessage = null,
                ),
                // Failed send on another server is excluded without network lookup.
                ThreadPendingSendFailedListing(
                    localId = "local-send-other",
                    serverId = "s-other",
                    sendChannelId = "other-chan",
                    parentMessageId = null,
                    mentionChannelId = "other-chan",
                    text = "wrong server",
                    attachmentCount = 0,
                    createdAtEpochMillis = 999,
                    errorCode = "network_error",
                    errorMessage = null,
                ),
            )

        val listing = raftDraftListing(drafts, directory, lookups = emptyMap(), failedSends = failed)

        assertEquals(emptySet(), listing.lookupChannelIds)
        // Same conversation (#general) keeps BOTH the failed send AND the composer draft.
        assertEquals(5, listing.count)
        assertEquals(
            listOf(
                "failed-send:local-send-1" to true,
                "send=general|parent=_|mention=general" to false,
                "failed-send:local-send-2" to true,
                "failed-send:local-send-3" to true,
                "send=dm-alice|parent=_|mention=dm-alice" to false,
            ),
            listing.entries.map { it.key to it.isFailedSend },
        )
        assertEquals(
            listOf(
                RaftDraftPlace.Conversation("general", directMessage = false),
                RaftDraftPlace.Conversation("general", directMessage = false),
                RaftDraftPlace.Thread("general", "msg-1", "thread-1"),
                RaftDraftPlace.Task("conv-7", parentChannelId = "general", taskId = "task-7"),
                RaftDraftPlace.Conversation("dm-alice", directMessage = true),
            ),
            listing.entries.map { it.place },
        )
    }

    @Test
    fun attachmentOnlyFailedSendIsListedAndRendersAttachmentFallbackPreview() {
        val failed =
            listOf(
                ThreadPendingSendFailedListing(
                    localId = "local-send-att",
                    serverId = "s1",
                    sendChannelId = "dm-alice",
                    parentMessageId = null,
                    mentionChannelId = "dm-alice",
                    text = "   ",
                    attachmentCount = 2,
                    createdAtEpochMillis = 500,
                    errorCode = "network_error",
                    errorMessage = null,
                ),
                // Multiple failed sends in the same DM remain distinct entries.
                ThreadPendingSendFailedListing(
                    localId = "local-send-att-2",
                    serverId = "s1",
                    sendChannelId = "dm-alice",
                    parentMessageId = null,
                    mentionChannelId = "dm-alice",
                    text = "",
                    attachmentCount = 1,
                    createdAtEpochMillis = 400,
                    errorCode = "network_error",
                    errorMessage = null,
                ),
                // Truly empty (no text, no attachments) is skipped.
                ThreadPendingSendFailedListing(
                    localId = "local-send-empty",
                    serverId = "s1",
                    sendChannelId = "general",
                    parentMessageId = null,
                    mentionChannelId = "general",
                    text = " ",
                    attachmentCount = 0,
                    createdAtEpochMillis = 600,
                    errorCode = "network_error",
                    errorMessage = null,
                ),
            )

        val listing = raftDraftListing(emptyList(), directory, lookups = emptyMap(), failedSends = failed)
        assertEquals(2, listing.count)

        val labels =
            RaftDraftRowLabels(
                threadIn = { "Thread in $it" },
                taskUntitled = "Task",
                unknownConversation = "A conversation",
                prefix = { "$it ·" },
                attachments = { count -> if (count == 1) "1 attachment" else "$count attachments" },
            )
        val rows = listing.entries.map { it.toRaftDraftRowModel(directory, labels) }
        assertTrue(rows.all { it.isFailedSend })
        assertEquals(listOf("2 attachments", "1 attachment"), rows.map { it.preview })
    }

    @Test
    fun failedSendInUnknownChannelRequestsLookupAndPlacesOnceResolved() {
        val failed =
            listOf(
                ThreadPendingSendFailedListing(
                    localId = "local-send-unjoined",
                    serverId = "s1",
                    sendChannelId = "unjoined-chan",
                    parentMessageId = null,
                    mentionChannelId = "unjoined-chan",
                    text = "retry me",
                    attachmentCount = 0,
                    createdAtEpochMillis = 100,
                    errorCode = "network_error",
                    errorMessage = null,
                ),
            )
        val asking = raftDraftListing(emptyList(), directory, lookups = emptyMap(), failedSends = failed)
        assertEquals(0, asking.count)
        assertEquals(setOf("unjoined-chan"), asking.lookupChannelIds)

        val resolved =
            raftDraftListing(
                emptyList(),
                directory,
                lookups = mapOf("unjoined-chan" to RaftDraftChannelPlace("unjoined-chan", "channel")),
                failedSends = failed,
            )
        assertEquals(emptySet(), resolved.lookupChannelIds)
        assertEquals(1, resolved.count)
        assertTrue(resolved.entries.single().isFailedSend)
        assertEquals(RaftDraftPlace.Conversation("unjoined-chan", directMessage = false), resolved.entries.single().place)
    }

    @Test
    fun artifactReviewDraftsMergeSortFormatRowsAndPropagateHasMoreAndSettled() {
        val convDraft = draft(root("general"), "hello channel", 200L)
        val artifactState =
            ArtifactReviewDraftsState(
                entries =
                    listOf(
                        ArtifactReviewDraftSummary(
                            artifactId = "pt_11111111-1111-4111-8111-111111111111",
                            title = "Design Review",
                            draftCount = 3,
                            previewText = "Check @Alice notes",
                            latestHasImages = false,
                            updatedAtIso = "2026-12-07T05:00:00.000Z",
                            updatedAtEpochMillis = 300L,
                        ),
                        ArtifactReviewDraftSummary(
                            artifactId = "pt_22222222-2222-4222-8222-222222222222",
                            title = "  ",
                            draftCount = 1,
                            previewText = "",
                            latestHasImages = true,
                            updatedAtIso = "2026-12-07T04:00:00.000Z",
                            updatedAtEpochMillis = 100L,
                        ),
                    ),
                hasMore = true,
                settled = false,
            )

        val listing =
            raftDraftListing(
                drafts = listOf(convDraft),
                directory = directory,
                lookups = emptyMap(),
                artifactDrafts = artifactState,
            )
        assertEquals(3, listing.count)
        assertTrue(listing.hasMore)
        assertEquals(false, listing.settled)
        assertEquals(
            listOf(
                "artifact:pt_11111111-1111-4111-8111-111111111111",
                "send=general|parent=_|mention=general",
                "artifact:pt_22222222-2222-4222-8222-222222222222",
            ),
            listing.entries.map { it.key },
        )
        assertEquals(RaftDraftPlaceKind.Artifact, listing.entries[0].place.productEventPlace())
        assertNull(listing.entries[0].toHomeMessageOpenRequest("s1", directory, SharedConversationDirectoryState()))

        val labels =
            RaftDraftRowLabels(
                threadIn = { "Thread in $it" },
                taskUntitled = "Task",
                unknownConversation = "A conversation",
                prefix = { "$it ·" },
                untitledArtifact = "Untitled Artifact",
                artifactPendingCount = { count -> "$count drafts" },
                artifactImageOnly = "Image",
            )
        val firstRow = listing.entries[0].toRaftDraftRowModel(directory, labels)
        assertEquals(ActivityConversationLeadingKind.Object, firstRow.leading.leadingKind)
        assertEquals(RaftLucideIconName.Artifact, firstRow.leading.objectIcon)
        assertEquals("Design Review", firstRow.title)
        assertEquals("3 drafts ·", firstRow.prefix)
        assertEquals("Check @Alice notes", firstRow.preview)

        val imageOnlyRow = listing.entries[2].toRaftDraftRowModel(directory, labels)
        assertEquals("Untitled Artifact", imageOnlyRow.title)
        assertNull(imageOnlyRow.prefix)
        assertEquals("Image", imageOnlyRow.preview)
    }

    @Test
    fun formatHomeDraftsCountShowsPlusWhenHasMoreAndCapsAt99Plus() {
        assertNull(formatHomeDraftsCount(0, hasMore = false))
        assertNull(formatHomeDraftsCount(0, hasMore = true))
        assertEquals("5", formatHomeDraftsCount(5, hasMore = false))
        assertEquals("50+", formatHomeDraftsCount(50, hasMore = true))
        assertEquals("99+", formatHomeDraftsCount(100, hasMore = false))
        assertEquals("99+", formatHomeDraftsCount(100, hasMore = true))
    }

    @Test
    fun failedSendDraftRowsOpenTargetingLocalSendIdAcrossAllConversationKinds() {
        val dmLocalId = "${ThreadTransientLocalSendIdPrefix}dm-1"
        val channelLocalId = "${ThreadTransientLocalSendIdPrefix}chan-1"
        val replyExistingLocalId = "${ThreadTransientLocalSendIdPrefix}reply-existing"
        val replyFirstLocalId = "${ThreadTransientLocalSendIdPrefix}reply-first"
        val taskLocalId = "${ThreadTransientLocalSendIdPrefix}task-1"

        val drafts = listOf(draft(root("general"), "composer draft stays unanchored", 50, serverId = "s1"))
        val failed =
            listOf(
                ThreadPendingSendFailedListing(
                    localId = dmLocalId,
                    serverId = "s1",
                    sendChannelId = "dm-alice",
                    parentMessageId = null,
                    mentionChannelId = "dm-alice",
                    text = "failed dm msg",
                    attachmentCount = 0,
                    createdAtEpochMillis = 500,
                    errorCode = "network_error",
                    errorMessage = null,
                ),
                ThreadPendingSendFailedListing(
                    localId = channelLocalId,
                    serverId = "s1",
                    sendChannelId = "general",
                    parentMessageId = null,
                    mentionChannelId = "general",
                    text = "failed channel msg",
                    attachmentCount = 0,
                    createdAtEpochMillis = 400,
                    errorCode = "network_error",
                    errorMessage = null,
                ),
                ThreadPendingSendFailedListing(
                    localId = replyExistingLocalId,
                    serverId = "s1",
                    sendChannelId = "thread-1",
                    parentMessageId = "msg-1",
                    mentionChannelId = "general",
                    text = "failed reply in existing thread",
                    attachmentCount = 0,
                    createdAtEpochMillis = 300,
                    errorCode = "network_error",
                    errorMessage = null,
                    parentConversationKind = ConversationKind.Channel,
                ),
                ThreadPendingSendFailedListing(
                    localId = replyFirstLocalId,
                    serverId = "s1",
                    sendChannelId = "general",
                    parentMessageId = "msg-2",
                    mentionChannelId = "general",
                    text = "failed first reply before thread exists",
                    attachmentCount = 0,
                    createdAtEpochMillis = 200,
                    errorCode = "network_error",
                    errorMessage = null,
                    parentConversationKind = ConversationKind.Channel,
                ),
                ThreadPendingSendFailedListing(
                    localId = taskLocalId,
                    serverId = "s1",
                    sendChannelId = "conv-7",
                    parentMessageId = null,
                    mentionChannelId = "conv-7",
                    text = "failed task msg",
                    attachmentCount = 0,
                    createdAtEpochMillis = 100,
                    errorCode = "network_error",
                    errorMessage = null,
                ),
            )

        val listing = raftDraftListing(drafts, directory, lookups = emptyMap(), failedSends = failed)
        val byKey = listing.entries.associateBy { it.key }
        val emptyConvDir = SharedConversationDirectoryState()

        val dmReq = assertNotNull(byKey["failed-send:$dmLocalId"]?.toHomeMessageOpenRequest("s1", directory, emptyConvDir))
        assertEquals(ConversationKind.DirectMessage, dmReq.conversationIdentity.kind)
        assertEquals(ChannelId("dm-alice"), dmReq.conversationIdentity.channelId)
        assertEquals(dmLocalId, dmReq.anchorMessageId)

        val chanReq = assertNotNull(byKey["failed-send:$channelLocalId"]?.toHomeMessageOpenRequest("s1", directory, emptyConvDir))
        assertEquals(ConversationKind.Channel, chanReq.conversationIdentity.kind)
        assertEquals(ChannelId("general"), chanReq.conversationIdentity.channelId)
        assertEquals(channelLocalId, chanReq.anchorMessageId)

        val replyExistingReq = assertNotNull(byKey["failed-send:$replyExistingLocalId"]?.toHomeMessageOpenRequest("s1", directory, emptyConvDir))
        assertEquals(ConversationKind.Thread, replyExistingReq.conversationIdentity.kind)
        assertEquals(ChannelId("general"), replyExistingReq.conversationIdentity.thread?.parentChannelId)
        assertEquals(MessageId("msg-1"), replyExistingReq.conversationIdentity.thread?.parentMessageId)
        assertEquals(ChannelId("thread-1"), replyExistingReq.conversationIdentity.thread?.streamChannelId)
        assertEquals(replyExistingLocalId, replyExistingReq.anchorMessageId)

        val replyFirstReq = assertNotNull(byKey["failed-send:$replyFirstLocalId"]?.toHomeMessageOpenRequest("s1", directory, emptyConvDir))
        assertEquals(ConversationKind.Thread, replyFirstReq.conversationIdentity.kind)
        assertEquals(ChannelId("general"), replyFirstReq.conversationIdentity.thread?.parentChannelId)
        assertEquals(MessageId("msg-2"), replyFirstReq.conversationIdentity.thread?.parentMessageId)
        assertNull(replyFirstReq.conversationIdentity.thread?.streamChannelId)
        assertEquals(replyFirstLocalId, replyFirstReq.anchorMessageId)

        val taskReq = assertNotNull(byKey["failed-send:$taskLocalId"]?.toHomeMessageOpenRequest("s1", directory, emptyConvDir))
        assertEquals(ConversationKind.Task, taskReq.conversationIdentity.kind)
        assertEquals(ChannelId("conv-7"), taskReq.conversationIdentity.channelId)
        assertEquals(taskLocalId, taskReq.anchorMessageId)

        // Regular composer draft still opens unanchored at the latest messages.
        val composerReq = assertNotNull(byKey["send=general|parent=_|mention=general"]?.toHomeMessageOpenRequest("s1", directory, emptyConvDir))
        assertNull(composerReq.anchorMessageId)

        // Each failed-send open request builds a valid launch payload with a fresh focus nonce.
        listOf(dmReq, chanReq, replyExistingReq, replyFirstReq, taskReq).forEach { req ->
            val wire =
                assertNotNull(
                    buildStandaloneConversationThreadLaunchPayload(
                        conversation = req.conversationIdentity,
                        timeContext = null,
                        anchorMessageId = req.anchorMessageId,
                    )
                )
            assertEquals(req.anchorMessageId, wire.focusedMessageId)
            assertTrue(wire.focusedMessageRequestNonce > 0)
            val screen = assertNotNull(wire.toInitialPayloadOrNull(wire.instanceId))
            assertEquals(req.anchorMessageId, screen.focusedMessageId)
            assertEquals(wire.focusedMessageRequestNonce, screen.focusedMessageRequestNonce)
        }
    }

    @Test
    fun failedSendInLookedUpUnjoinedReplyThreadPreservesParentKindAndLaunchesCleanly() {
        val localId = "${ThreadTransientLocalSendIdPrefix}reply-unjoined"
        val failed =
            listOf(
                ThreadPendingSendFailedListing(
                    localId = localId,
                    serverId = "s1",
                    sendChannelId = "thread-unjoined",
                    parentMessageId = "msg-42",
                    mentionChannelId = "unjoined-wg",
                    text = "failed reply in unjoined channel",
                    attachmentCount = 0,
                    createdAtEpochMillis = 900,
                    errorCode = "network_error",
                    errorMessage = null,
                    // Even when the journal row didn't supply parentConversationKind, lookup resolves it.
                    parentConversationKind = null,
                ),
            )
        val lookups =
            mapOf<String, RaftDraftChannelPlace?>(
                "unjoined-wg" to RaftDraftChannelPlace("unjoined-wg", "channel"),
            )
        val listing = raftDraftListing(emptyList(), directory, lookups = lookups, failedSends = failed)
        val entry = listing.entries.single()
        assertEquals(ConversationKind.Channel, entry.parentConversationKind)

        val request = assertNotNull(entry.toHomeMessageOpenRequest("s1", directory, SharedConversationDirectoryState()))
        assertEquals(localId, request.anchorMessageId)
        assertEquals(RaftThreadSurfaceKind.Channel, request.conversationIdentity.thread?.parentSurfaceKind)
        assertEquals("channel", request.conversationIdentity.thread?.parentChannelKind)

        val wire =
            assertNotNull(
                buildStandaloneConversationThreadLaunchPayload(
                    conversation = request.conversationIdentity,
                    timeContext = null,
                    anchorMessageId = request.anchorMessageId,
                )
            )
        val screen = assertNotNull(wire.toInitialPayloadOrNull(wire.instanceId))
        assertEquals(RaftThreadSurfaceKind.ReplyThread, screen.surfaceKind)
        assertEquals(RaftThreadSurfaceKind.Channel, screen.parentSurfaceKind)
        assertEquals(localId, screen.focusedMessageId)
        assertTrue(screen.focusedMessageRequestNonce > 0)
    }

    @Test
    fun journalDecodeFailedListingExtractsChannelFromRouteParentKeyAndPreservesParentKind() {
        val journal = ThreadPendingSendJournal(outboxStore = RaftPendingOutboxStore(InMemoryRaftKeyValueStore()), nowMillis = { 500L })
        val provenance =
            ReplyCacheProvenance(
                environmentId = "env-test",
                principalId = "u1",
                serverId = "s1",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val replyRoute =
            resolveThreadRouteIdentity(
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                channelKind = null,
                instanceId = "reply-stream:thread-wg-cost",
                sourceThreadId = "thread-wg-cost",
                streamChannelId = "thread-wg-cost",
                parentChannelId = "wg-cost",
                parentMessageId = "msg-root",
                parentConversationKind = ConversationKind.Channel,
            )
        val localId = "${ThreadTransientLocalSendIdPrefix}reply-wg-cost-1"
        val pendingMessage =
            RaftThreadMessageItem(
                id = localId,
                authorId = "u1",
                authorName = "Artin",
                isOwn = true,
                body = "然后注意不要泄露到开源仓库",
                threadChannelId = "thread-wg-cost",
                createdAtEpochMillis = 500L,
                deliveryState = ThreadMessageDeliverySending,
                randomId = "rand-wg-cost-1",
                pendingSendContext =
                    RaftThreadPendingSendContext(
                        channelId = "thread-wg-cost",
                        body = "然后注意不要泄露到开源仓库",
                        asTask = false,
                        attachmentIds = emptyList(),
                        attachments = emptyList(),
                        // Simulate a row without context.mentionChannelId so routeParentKey fallback runs.
                        mentionChannelId = null,
                        parentMessageId = null,
                        streamChannelId = "thread-wg-cost",
                        memberScopedMentions = false,
                        randomId = "rand-wg-cost-1",
                    ),
            )
        assertTrue(journal.persistSending(provenance, replyRoute, pendingMessage))
        assertTrue(journal.markFailed(provenance, replyRoute, localId, errorCode = "network_error", errorMessage = "offline"))

        val listed = journal.listFailedSendsForServer("env-test", "u1", "s1").single()
        assertEquals(localId, listed.localId)
        assertEquals("thread-wg-cost", listed.sendChannelId)
        assertEquals("wg-cost", listed.mentionChannelId)
        assertEquals("msg-root", listed.parentMessageId)
        assertEquals(ConversationKind.Channel, listed.parentConversationKind)
    }

    @Test
    fun synchronousInitialDraftDirectoryTasksPlaceTaskConversationDraftsOnFirstFrameWithoutLookup() {
        val tasksDataStore = SharedTasksDataStore()
        val loadedTask =
            TaskSummary(
                id = TaskId("task-7"),
                title = "Ship drafts",
                status = TaskStatus.InProgress,
                taskNumber = 7,
                channelId = ChannelId("general"),
                conversationChannelId = ChannelId("conv-7"),
                updatedAtLabel = "",
            )
        tasksDataStore.publishSnapshot(
            serverId = "s1",
            scope = SharedTasksScope.Server,
            snapshot = TaskSnapshot(tasks = listOf(loadedTask), summaryCounts = mapOf(TaskStatus.InProgress to 1)),
        )
        val homeSnapshot =
            HomeSnapshot(
                server = ServerSummary(id = ServerId("s1"), name = "Botiverse"),
                currentMember = MemberProfile(id = MemberId("u1"), displayName = "Artin", handle = "artin", kind = MemberKind.Human),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = topLevelThreadId(ChannelId("general")),
                            channelId = ChannelId("general"),
                            name = "general",
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
            )

        // Frame 1 synchronous seed before cold projectionFlow emits: task conversation draft is
        // placed immediately alongside channel drafts with zero server channel lookups.
        val firstFrameTasks = initialRaftDraftDirectoryTasks(tasksDataStore, "s1")
        assertEquals(listOf(loadedTask), firstFrameTasks)
        val firstFrameDirectory = RaftDraftDirectory.from("s1", homeSnapshot, firstFrameTasks)
        val firstFrameListing =
            raftDraftListing(
                drafts =
                    listOf(
                        draft(root("general"), "channel draft", 10, serverId = "s1"),
                        draft(root("conv-7"), "task draft", 50, serverId = "s1"),
                    ),
                directory = firstFrameDirectory,
                lookups = emptyMap(),
            )
        assertEquals(2, firstFrameListing.count)
        assertEquals(emptySet(), firstFrameListing.lookupChannelIds)
        assertEquals(
            listOf(
                RaftDraftPlace.Task("conv-7", parentChannelId = "general", taskId = "task-7"),
                RaftDraftPlace.Conversation("general", directMessage = false),
            ),
            firstFrameListing.entries.map { it.place },
        )

        // Switching servers synchronously reads the target server's tasks without leaking s1's tasks.
        assertEquals(emptyList(), initialRaftDraftDirectoryTasks(tasksDataStore, "s2"))
        assertEquals(emptyList(), initialRaftDraftDirectoryTasks(null, "s1"))
    }

    @Test
    fun draftRowModelsExposeCanDeleteForFailedSendsAndLocalComposerDraftsButNotArtifacts() {
        val labels =
            RaftDraftRowLabels(
                threadIn = { "Thread in $it" },
                taskUntitled = "Task",
                unknownConversation = "A conversation",
                prefix = { "$it ·" },
            )
        val listing =
            raftDraftListing(
                drafts =
                    listOf(
                        draft(root("general"), "channel draft", 100L),
                        draft(reply("thread-1", "msg-1", "general"), "thread draft", 200L),
                        draft(root("conv-7"), "task draft", 300L),
                    ),
                directory = directory,
                lookups = emptyMap(),
                failedSends =
                    listOf(
                        ThreadPendingSendFailedListing(
                            localId = "${ThreadTransientLocalSendIdPrefix}dm-del-1",
                            serverId = "s1",
                            sendChannelId = "dm-alice",
                            parentMessageId = null,
                            mentionChannelId = "dm-alice",
                            text = "failed dm",
                            attachmentCount = 0,
                            createdAtEpochMillis = 400L,
                            errorCode = "network_error",
                            errorMessage = null,
                        ),
                    ),
                artifactDrafts =
                    ArtifactReviewDraftsState(
                        entries =
                            listOf(
                                ArtifactReviewDraftSummary(
                                    artifactId = "pt_33333333-3333-4333-8333-333333333333",
                                    title = "Spec",
                                    draftCount = 1,
                                    previewText = "looks good",
                                    latestHasImages = false,
                                    updatedAtIso = "2026-12-14T07:00:00Z",
                                    updatedAtEpochMillis = 500L,
                                ),
                            ),
                        hasMore = false,
                        settled = true,
                    ),
            )
        val rowsByKey = listing.entries.associate { it.key to it.toRaftDraftRowModel(directory, labels) }

        val artifactRow = assertNotNull(rowsByKey["artifact:pt_33333333-3333-4333-8333-333333333333"])
        assertFalse(artifactRow.isFailedSend)
        assertFalse(artifactRow.canDelete)

        val failedRow = assertNotNull(rowsByKey["failed-send:${ThreadTransientLocalSendIdPrefix}dm-del-1"])
        assertTrue(failedRow.isFailedSend)
        assertTrue(failedRow.canDelete)

        assertTrue(assertNotNull(rowsByKey["send=general|parent=_|mention=general"]).canDelete)
        assertTrue(assertNotNull(rowsByKey["send=thread-1|parent=msg-1|mention=general"]).canDelete)
        assertTrue(assertNotNull(rowsByKey["send=conv-7|parent=_|mention=conv-7"]).canDelete)
    }

    @Test
    fun mmkvOutboxJournalDeletesAndRetriesFailedSendsAcrossGenerationsAndDismissesFromDrafts() {
        val journal = ThreadPendingSendJournal(outboxStore = RaftPendingOutboxStore(InMemoryRaftKeyValueStore()), nowMillis = { 700L })
        val gen1 =
            ReplyCacheProvenance(
                environmentId = "env-test",
                principalId = "u1",
                serverId = "s1",
                generation = 1L,
                authGeneration = 1L,
                selectionGeneration = 1L,
                bindingGeneration = 1L,
            )
        val gen2 = gen1.copy(selectionGeneration = 2L)
        val gen3 = gen1.copy(authGeneration = 2L, selectionGeneration = 3L)
        val channelRoute =
            resolveThreadRouteIdentity(
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = "channel",
                instanceId = "general",
                sourceThreadId = "general",
                streamChannelId = "general",
                parentChannelId = null,
                parentMessageId = null,
            )

        fun pending(localId: String, randomId: String) =
            RaftThreadMessageItem(
                id = localId,
                authorId = "u1",
                authorName = "Artin",
                isOwn = true,
                body = "body-$localId",
                threadChannelId = "general",
                createdAtEpochMillis = 700L,
                deliveryState = ThreadMessageDeliverySending,
                randomId = randomId,
                pendingSendContext =
                    RaftThreadPendingSendContext(
                        channelId = "general",
                        body = "body-$localId",
                        streamChannelId = "general",
                        randomId = randomId,
                    ),
            )

        // 1. Cross-generation consume after server switch + restart.
        val firstId = "${ThreadTransientLocalSendIdPrefix}mmkv-1"
        assertTrue(journal.persistSending(gen1, channelRoute, pending(firstId, "rand-mmkv-1")))
        assertTrue(journal.markFailed(gen1, channelRoute, firstId, "network_error", "offline"))
        assertEquals(listOf(firstId), journal.listFailedSendsForServer("env-test", "u1", "s1").map { it.localId })
        assertEquals(
            ThreadPendingSendJournal.ConsumeResult.Deleted,
            journal.consumeAcrossGenerations(gen3, channelRoute, firstId),
        )
        assertEquals(emptyList(), journal.listFailedSendsForServer("env-test", "u1", "s1"))

        // 2. Cross-generation retry replaces prior-generation row without creating a second row, then dismisses from Drafts.
        val secondId = "${ThreadTransientLocalSendIdPrefix}mmkv-2"
        assertTrue(journal.persistSending(gen1, channelRoute, pending(secondId, "rand-mmkv-2")))
        assertTrue(journal.markFailed(gen1, channelRoute, secondId, "network_error", "offline"))
        val restoredFailed = journal.restore(gen2, channelRoute).single()
        assertTrue(journal.persistSending(gen2, channelRoute, restoredFailed))
        assertEquals(1, journal.restore(gen3, channelRoute).size)
        assertTrue(journal.markFailed(gen2, channelRoute, secondId, "network_error", "offline"))
        assertEquals(1, journal.listFailedSendsForServer("env-test", "u1", "s1").size)

        val vBeforeDismiss = journal.changeVersion.value
        val dismissed = journal.dismissFailedSendForServer("env-test", "u1", "s1", secondId)
        assertEquals(1, dismissed.size)
        assertEquals(secondId, dismissed.single().localId)
        assertEquals("general", dismissed.single().streamChannelId)
        assertEquals("rand-mmkv-2", dismissed.single().randomId)
        assertTrue(journal.changeVersion.value > vBeforeDismiss)
        assertEquals(emptyList(), journal.listFailedSendsForServer("env-test", "u1", "s1"))
        assertTrue(journal.restore(gen3, channelRoute).isEmpty())
    }
}
