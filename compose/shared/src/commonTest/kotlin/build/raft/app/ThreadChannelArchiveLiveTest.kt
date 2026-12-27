package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.data.CanonicalChannelEntity
import build.raft.app.data.ChannelEntityPatch
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.SharedChannelEntityStore
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadPendingSendContext
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadDataSource
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadStore
import build.raft.app.thread.ThreadMessageDeliveryFailed
import build.raft.app.thread.ThreadMessageDeliverySending
import build.raft.app.thread.ThreadTransientLocalSendIdPrefix
import build.raft.app.thread.applyRealtimeEvent
import build.raft.app.thread.channelTaskWritesShown
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.thread.threadComposerMemberScopedMentions
import build.raft.app.thread.threadFooterShowsArchived
import build.raft.app.thread.threadHeaderShowsArchivedBadge
import build.raft.app.thread.withCanonicalChannelEntity
import build.raft.app.thread.withChannelMetadataUpdate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * artin 11-18 (Android 1.26): archiving the channel he was looking at posted "artin archived this
 * channel" live, but the composer stayed. The archive's `channel:updated` row (slock
 * channelArchiveEffects.ts finishChannelArchive -> publishChannelUpdate) carries `archivedAt`;
 * the open page, and a reply thread in that channel, now follow it both ways.
 */
class ThreadChannelArchiveLiveTest {
    @Test
    fun theArchiveFrameNamesTheChannelAndSaysItIsArchived() {
        val archived = assertIs<RealtimeRefreshRequired>(RealtimeEventMapper().map(RealtimeSocketEvents.ChannelUpdated, channelUpdatedFrame("channel-1", archived = true)))
        assertEquals(RealtimeRefreshScope.Home, archived.scope)
        assertEquals(ChannelId("channel-1"), archived.channelId)
        assertEquals(true, archived.channelArchived)

        val unarchived = assertIs<RealtimeRefreshRequired>(RealtimeEventMapper().map(RealtimeSocketEvents.ChannelUpdated, channelUpdatedFrame("channel-1", archived = false)))
        assertEquals(ChannelId("channel-1"), unarchived.channelId)
        assertEquals(false, unarchived.channelArchived)

        // routes/channels.ts emitExternalRelationChanged: id-only, says nothing of the archive.
        val idOnly = assertIs<RealtimeRefreshRequired>(RealtimeEventMapper().map(RealtimeSocketEvents.ChannelUpdated, """{"channelId":"channel-1"}"""))
        assertEquals(ChannelId("channel-1"), idOnly.channelId)
        assertNull(idOnly.channelArchived)
    }

    @Test
    fun anArchiveArrivingLiveSwapsTheComposerForTheBannerAndAnUnarchiveBringsItBack() = runTest {
        val store = loadedStore(basePayload(), channelId = "channel-1")
        assertFalse(store.state.value.payload.channelArchived)
        assertFalse(threadFooterShowsArchived(store.state.value.payload))

        store.accept(SharedThreadIntent.ApplyRealtimeEvent(channelUpdated("channel-1", archived = true)))
        val archived = store.state.value.payload
        assertTrue(archived.channelArchived)
        assertTrue(threadFooterShowsArchived(archived))
        assertTrue(threadHeaderShowsArchivedBadge(archived, directoryArchived = false))
        assertFalse(archived.channelTaskWritesShown())

        store.accept(SharedThreadIntent.ApplyRealtimeEvent(channelUpdated("channel-1", archived = false)))
        val unarchived = store.state.value.payload
        assertFalse(unarchived.channelArchived)
        assertFalse(threadFooterShowsArchived(unarchived))
    }

    @Test
    fun aSendRefusedAsArchivedTurnsThePageArchived() = runTest {
        val (store, dataSource) = loadedStoreAndDataSource(basePayload(), channelId = "channel-1")
        failLocalSend(store, dataSource, id = "${ThreadTransientLocalSendIdPrefix}net-1", errorCode = "thread_send_network")
        assertFalse(store.state.value.payload.channelArchived, "an ordinary send failure keeps the composer")

        val localId = "${ThreadTransientLocalSendIdPrefix}archived-1"
        failLocalSend(store, dataSource, id = localId, errorCode = "channel_archived")

        val payload = store.state.value.payload
        assertTrue(payload.channelArchived)
        assertTrue(threadFooterShowsArchived(payload))
        // The refused message stays, failed, so its text is not lost.
        assertEquals(ThreadMessageDeliveryFailed, payload.messages.first { it.id == localId }.deliveryState)
    }

    @Test
    fun channelVisibilityUpdatesOpenChannelMentionScopeAndCachedPayloadStore() = runTest {
        val entityStore = SharedChannelEntityStore()
        val payloadStore = SharedThreadPayloadStore(scope = backgroundScope, channelEntityStore = entityStore)
        val dataSource =
            testSharedThreadDataSource(
                networkApi = FakeThreadApi(bodyText = messagesResponse("hello", channelId = "channel-1", historyLimited = false)),
                storeScope = backgroundScope,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
                payloadStore = payloadStore,
            )
        val store =
            SharedThreadStore(
                dataSource = dataSource,
                scope = backgroundScope,
                channelEntityStore = entityStore,
            )
        val privateRoute = basePayload().copy(channelKind = "private", memberScopedMentions = true)
        store.accept(SharedThreadIntent.Start(privateRoute))
        runCurrent()
        // Synthetic fallback snapshot (channelType == null) must preserve private route kind and mention scope.
        assertEquals("private", store.state.value.payload.channelKind)
        assertTrue(store.state.value.payload.memberScopedMentions)
        assertTrue(store.state.value.payload.threadComposerMemberScopedMentions())

        // Make private -> public via SharedChannelEntityStore (e.g. own ChannelSettings action before socket arrives).
        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("channel-1"),
            patch = ChannelEntityPatch(channelType = "channel"),
        )
        runCurrent()
        assertEquals("channel", store.state.value.payload.channelKind)
        assertFalse(store.state.value.payload.memberScopedMentions)
        assertFalse(store.state.value.payload.threadComposerMemberScopedMentions())

        // Refresh after visibility switch must keep "channel" (lastRoutePayload updated + canonical overlay never reverts to "private").
        store.accept(SharedThreadIntent.Refresh)
        runCurrent()
        assertEquals("channel", store.state.value.payload.channelKind)
        assertFalse(store.state.value.payload.memberScopedMentions)

        // Cross-server entity patch must be ignored.
        entityStore.applyPatch(
            serverId = ServerId("server-other"),
            channelId = ChannelId("channel-1"),
            patch = ChannelEntityPatch(channelType = "private"),
        )
        runCurrent()
        assertEquals("channel", store.state.value.payload.channelKind)

        // Live realtime channel:updated switching public -> private updates channelKind, mention scope, and entityStore.
        val livePrivate =
            assertIs<RealtimeRefreshRequired>(
                RealtimeEventMapper().map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """{"channel":{"id":"channel-1","serverId":"server-1","type":"private","visitorVisible":false}}"""
                )
            )
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(livePrivate))
        assertEquals("private", store.state.value.payload.channelKind)
        assertTrue(store.state.value.payload.memberScopedMentions)
        assertTrue(store.state.value.payload.threadComposerMemberScopedMentions())

        // In-flight load replay via applyRealtimeEvent must also preserve channelType & name.
        val replayedPublic =
            store.state.value.payload.applyRealtimeEvent(
                event =
                    assertIs<RealtimeRefreshRequired>(
                        RealtimeEventMapper().map(
                            RealtimeSocketEvents.ChannelUpdated,
                            """{"channel":{"id":"channel-1","serverId":"server-1","name":"renamed-public","type":"channel"}}"""
                        )
                    ),
                currentUserId = "u1",
            )
        assertEquals("channel", replayedPublic.channelKind)
        assertEquals("renamed-public", replayedPublic.title)
        assertFalse(replayedPublic.memberScopedMentions)

        // Task conversation payload carrying parentChannelId must NEVER be corrupted by host channel updates.
        val taskConversation =
            RaftThreadScreenPayload(
                instanceId = "task-conv-1",
                title = "Task #775",
                subtitle = "Keep task surface",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                channelKind = RaftTaskConversationChannelKind,
                sourceThreadId = "task-conv-1",
                streamChannelId = "task-conv-1",
                parentChannelId = "channel-1",
            )
        val hostEntity =
            CanonicalChannelEntity(
                serverId = ServerId("server-1"),
                channelId = ChannelId("channel-1"),
                name = "renamed-host",
                description = "host desc",
                channelType = "channel",
            )
        val afterHostEntity = taskConversation.withCanonicalChannelEntity(hostEntity)
        assertEquals(RaftTaskConversationChannelKind, afterHostEntity.channelKind)
        assertEquals("Task #775", afterHostEntity.title)
        assertEquals("Keep task surface", afterHostEntity.subtitle)
        val afterHostUpdate =
            taskConversation.withChannelMetadataUpdate(
                channelId = "channel-1",
                name = "renamed-host",
                description = "host desc",
                updateDescription = true,
                channelType = "channel",
            )
        assertEquals(RaftTaskConversationChannelKind, afterHostUpdate.channelKind)
        assertEquals("Task #775", afterHostUpdate.title)
        assertEquals("Keep task surface", afterHostUpdate.subtitle)

        // Cached payload store overlays SharedChannelEntityStore onto cached channel & reply-thread reads automatically.
        val provenance = requireNotNull(dataSource.currentReplyCacheProvenance())
        val ownerScopeId = requireNotNull(provenance.threadPayloadOwnerScopeId)
        val replyCached =
            RaftThreadScreenPayload(
                instanceId = "thread-1",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                channelKind = "channel",
                sourceThreadId = "thread-1",
                streamChannelId = "thread-1",
                parentChannelId = "channel-1",
                parentMessageId = "msg-1",
                parentSurfaceKind = RaftThreadSurfaceKind.Channel,
                parentChannelKind = "private",
            )
        payloadStore.put("server-1", "thread-1", replyCached, ownerScopeId)
        entityStore.applyPatch(
            serverId = ServerId("server-1"),
            channelId = ChannelId("channel-1"),
            patch = ChannelEntityPatch(name = "public-cache", channelType = "channel"),
        )
        runCurrent()
        assertEquals(
            "channel",
            payloadStore.get(
                "server-1",
                "channel-1",
                provenance.environmentId,
                provenance.principalId,
                ownerScopeId,
            )?.channelKind,
        )
        assertEquals(
            "public-cache",
            payloadStore.get(
                "server-1",
                "channel-1",
                provenance.environmentId,
                provenance.principalId,
                ownerScopeId,
            )?.title,
        )
        assertEquals(
            "channel",
            payloadStore.get(
                "server-1",
                "thread-1",
                provenance.environmentId,
                provenance.principalId,
                ownerScopeId,
            )?.parentChannelKind,
        )
        store.clear()
    }

    private fun channelUpdated(channelId: String, archived: Boolean): RealtimeRefreshRequired =
        assertIs<RealtimeRefreshRequired>(RealtimeEventMapper().map(RealtimeSocketEvents.ChannelUpdated, channelUpdatedFrame(channelId, archived)))

    private suspend fun failLocalSend(
        store: SharedThreadStore,
        dataSource: SharedThreadDataSource,
        id: String,
        errorCode: String,
    ) {
        val provenance = requireNotNull(dataSource.currentReplyCacheProvenance())
        val route = store.state.value.payload.resolveThreadRouteIdentity()
        assertTrue(
            store.admitLocalSend(
                message = localSend(id),
                expectedProvenance = provenance,
                expectedRoute = route,
            ),
        )
        store.accept(
            SharedThreadIntent.ApplyLocalSendFailure(
                messageId = id,
                errorCode = errorCode,
                errorMessage = "This channel is archived",
                expectedProvenance = provenance,
                expectedRoute = route,
            ),
        )
    }

    private fun localSend(id: String): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "u1",
            authorName = "Artin",
            isOwn = true,
            body = "still there?",
            threadChannelId = "channel-1",
            deliveryState = ThreadMessageDeliverySending,
            pendingSendContext =
                RaftThreadPendingSendContext(
                    channelId = "channel-1",
                    body = "still there?",
                    asTask = false,
                    attachmentIds = emptyList(),
                    attachments = emptyList(),
                    mentionChannelId = "channel-1",
                    streamChannelId = "channel-1",
                    memberScopedMentions = false,
                    randomId = "random-$id",
                ),
        )

    private suspend fun TestScope.loadedStore(route: RaftThreadScreenPayload, channelId: String): SharedThreadStore =
        loadedStoreAndDataSource(route, channelId).first

    private suspend fun TestScope.loadedStoreAndDataSource(
        route: RaftThreadScreenPayload,
        channelId: String,
    ): Pair<SharedThreadStore, SharedThreadDataSource> {
        val scope: CoroutineScope = backgroundScope
        val dataSource =
            testSharedThreadDataSource(
                networkApi = FakeThreadApi(bodyText = messagesResponse("hello", channelId = channelId, historyLimited = false)),
                storeScope = scope,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = scope)
        store.accept(SharedThreadIntent.Start(route))
        return store to dataSource
    }

    private companion object {
        /** slock publishChannelUpdate's `{ channel }`: the channel row as archive / unarchive commit it. */
        fun channelUpdatedFrame(channelId: String, archived: Boolean): String =
            """
            {
              "channel": {
                "id": "$channelId",
                "serverId": "server-1",
                "name": "wg-testbed-app",
                "type": "channel",
                "createdAt": "2026-03-02T08:00:00.000Z",
                "archivedAt": ${if (archived) "\"2026-11-18T09:12:00.000Z\"" else "null"},
                "visitorVisible": false
              }
            }
            """.trimIndent()
    }
}
