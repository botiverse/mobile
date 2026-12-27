package build.raft.app.data

import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MessageId
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadConversation
import build.raft.app.model.ThreadId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

@OptIn(ExperimentalCoroutinesApi::class)
class SharedChannelEntityStoreTest {
    private val serverOne = ServerId("server-1")
    private val serverTwo = ServerId("server-2")

    private fun entity(
        serverId: ServerId = serverOne,
        channelId: String = "ch-1",
        name: String = "general",
        description: String? = "Main channel",
        channelType: String = "channel",
        visitorVisible: Boolean = false,
        archived: Boolean = false,
        hasExternalRelation: Boolean = false,
        bridgeProvider: String? = null,
        hasAnnouncement: Boolean = false,
        memberCount: Int? = null,
        joined: Boolean? = true,
    ): CanonicalChannelEntity =
        CanonicalChannelEntity(
            serverId = serverId,
            channelId = ChannelId(channelId),
            name = name,
            description = description,
            channelType = channelType,
            visitorVisible = visitorVisible,
            archived = archived,
            hasExternalRelation = hasExternalRelation,
            bridgeProvider = bridgeProvider,
            hasAnnouncement = hasAnnouncement,
            memberCount = memberCount,
            joined = joined,
        )

    @Test
    fun requestStartTokenOrderingRejectsOlderOutOfOrderHttpResponses() {
        val store = SharedChannelEntityStore()
        val olderToken = store.beginRequest("server-1")
        val newerToken = store.beginRequest("server-1")

        assertTrue(store.ingestChannelDetail(newerToken, entity(name = "new-name", channelType = "channel", memberCount = 12)))
        // Older GET /channels settles later with stale name and private type: must be dropped for ch-1,
        // while still accepting ch-2 which had no newer observation.
        assertTrue(
            store.ingestServerChannels(
                olderToken,
                listOf(
                    entity(channelId = "ch-1", name = "stale-name", channelType = "private"),
                    entity(channelId = "ch-2", name = "design", channelType = "channel"),
                ),
            )
        )

        val ch1 = assertNotNull(store.entityOf("server-1", "ch-1"))
        assertEquals("new-name", ch1.name)
        assertEquals("channel", ch1.channelType)
        assertEquals(12, ch1.memberCount)
        assertEquals("design", store.entityOf("server-1", "ch-2")?.name)
    }

    @Test
    fun lagGuardProtectsPrivateToPublicToggleAcrossLaggingReplicaSettlesEarlyAndExpiresAt60s() {
        val clock = TestTimeSource()
        val store = SharedChannelEntityStore(timeSource = clock, lagGuardDuration = 60.seconds)

        val initialToken = store.beginRequest("server-1")
        store.ingestChannelDetail(initialToken, entity(name = "secret", channelType = "private", visitorVisible = false))
        assertEquals("private", store.entityOf("server-1", "ch-1")?.channelType)

        // Confirmed visibility flip: private -> public.
        assertTrue(
            store.applyPatch(
                serverOne,
                ChannelId("ch-1"),
                ChannelEntityPatch(channelType = "channel"),
            )
        )
        assertEquals("channel", store.entityOf("server-1", "ch-1")?.channelType)

        // 5s later, lagging read replica returns stale "private" + fresh hasExternalRelation=true.
        clock += 5.seconds
        val laggingToken = store.beginRequest("server-1")
        store.ingestServerChannels(
            laggingToken,
            listOf(entity(name = "secret", channelType = "private", hasExternalRelation = true)),
        )
        val afterLag = assertNotNull(store.entityOf("server-1", "ch-1"))
        assertEquals("channel", afterLag.channelType)
        assertTrue(afterLag.hasExternalRelation)

        // 10s later, caught-up replica agrees ("channel"): guard settles early!
        clock += 10.seconds
        val caughtUpToken = store.beginRequest("server-1")
        store.ingestServerChannels(
            caughtUpToken,
            listOf(entity(name = "secret", channelType = "channel", hasExternalRelation = true)),
        )
        assertEquals("channel", store.entityOf("server-1", "ch-1")?.channelType)

        // Because guard settled early, a later remote flip back to "private" at t=20s is accepted immediately.
        clock += 5.seconds
        val laterToken = store.beginRequest("server-1")
        store.ingestServerChannels(laterToken, listOf(entity(name = "secret", channelType = "private")))
        assertEquals("private", store.entityOf("server-1", "ch-1")?.channelType)

        // Now test expiry without ever seeing agreement: patch to "channel", advance full 60s.
        store.applyPatch(serverOne, ChannelId("ch-1"), ChannelEntityPatch(channelType = "channel"))
        assertEquals("channel", store.entityOf("server-1", "ch-1")?.channelType)
        clock += 60.seconds
        val postExpiryToken = store.beginRequest("server-1")
        store.ingestServerChannels(postExpiryToken, listOf(entity(name = "secret", channelType = "private")))
        assertEquals("private", store.entityOf("server-1", "ch-1")?.channelType)
    }

    @Test
    fun publicToPrivateClearsVisitorVisibleExceptAllChannelAndRetainsFalseAcrossRapidReopen() {
        val clock = TestTimeSource()
        val store = SharedChannelEntityStore(timeSource = clock, lagGuardDuration = 60.seconds)

        val token = store.beginRequest("server-1")
        store.ingestServerChannels(
            token,
            listOf(
                entity(channelId = "ch-1", name = "announcements", channelType = "channel", visitorVisible = true),
                entity(channelId = "ch-all", name = "all", channelType = "channel", visitorVisible = true),
            ),
        )
        assertTrue(store.entityOf("server-1", "ch-1")!!.visitorVisible)

        // Flip ch-1: public + visitorVisible=true -> private -> public (without re-enabling visitorVisible).
        store.applyPatch(serverOne, ChannelId("ch-1"), ChannelEntityPatch(channelType = "channel", visitorVisible = true))
        clock += 1.seconds
        store.applyPatch(serverOne, ChannelId("ch-1"), ChannelEntityPatch(channelType = "private"))
        val ch1Private = assertNotNull(store.entityOf("server-1", "ch-1"))
        assertEquals("private", ch1Private.channelType)
        assertFalse(ch1Private.visitorVisible)

        clock += 1.seconds
        store.applyPatch(serverOne, ChannelId("ch-1"), ChannelEntityPatch(channelType = "channel"))
        // Lagging replica from step 1 returning public + visitorVisible=true must NOT flip visitorVisible back on.
        clock += 2.seconds
        val lagging = store.beginRequest("server-1")
        store.ingestServerChannels(
            lagging,
            listOf(entity(channelId = "ch-1", name = "announcements", channelType = "channel", visitorVisible = true)),
        )
        val guarded = assertNotNull(store.entityOf("server-1", "ch-1"))
        assertEquals("channel", guarded.channelType)
        assertFalse(guarded.visitorVisible)

        // #all retains its guarded visitorVisible=true when switched to private without an explicit false.
        store.applyPatch(serverOne, ChannelId("ch-all"), ChannelEntityPatch(visitorVisible = true))
        store.applyPatch(serverOne, ChannelId("ch-all"), ChannelEntityPatch(channelType = "private"))
        assertTrue(store.entityOf("server-1", "ch-all")!!.visitorVisible)
        val laggingAll = store.beginRequest("server-1")
        store.ingestServerChannels(
            laggingAll,
            listOf(entity(channelId = "ch-all", name = "all", channelType = "private", visitorVisible = false)),
        )
        assertTrue(store.entityOf("server-1", "ch-all")!!.visitorVisible)
    }

    @Test
    fun rapidFlipClearDescriptionAndArchivedGuardMergeCorrectly() {
        val clock = TestTimeSource()
        val store = SharedChannelEntityStore(timeSource = clock, lagGuardDuration = 60.seconds)

        val token = store.beginRequest("server-1")
        store.ingestChannelDetail(token, entity(name = "ops", description = "Old desc", channelType = "private", archived = false))

        // Rapid flip: private -> public + visitorVisible=true -> immediately back to private.
        store.applyPatch(serverOne, ChannelId("ch-1"), ChannelEntityPatch(channelType = "channel", visitorVisible = true))
        clock += 2.seconds
        store.applyPatch(serverOne, ChannelId("ch-1"), ChannelEntityPatch(channelType = "private"))
        // Clear description to empty string + archive.
        store.applyPatch(
            serverOne,
            ChannelId("ch-1"),
            ChannelEntityPatch(description = "", updateDescription = true, archived = true),
        )

        val current = assertNotNull(store.entityOf("server-1", "ch-1"))
        assertEquals("private", current.channelType)
        assertFalse(current.visitorVisible)
        assertNull(current.description)
        assertTrue(current.archived)

        // Lagging read returns old public + visitorVisible=true + Old desc + archived=false: all guarded!
        clock += 3.seconds
        val lagging = store.beginRequest("server-1")
        store.ingestChannelDetail(
            lagging,
            entity(name = "ops", description = "Old desc", channelType = "channel", visitorVisible = true, archived = false),
        )
        val afterLag = assertNotNull(store.entityOf("server-1", "ch-1"))
        assertEquals("private", afterLag.channelType)
        assertFalse(afterLag.visitorVisible)
        assertNull(afterLag.description)
        assertTrue(afterLag.archived)
    }

    @Test
    fun prePatchFetchCannotPrematurelySettlePendingPatchGuard() {
        val clock = TestTimeSource()
        val store = SharedChannelEntityStore(timeSource = clock, lagGuardDuration = 60.seconds)

        // Capture a pre-patch GET /channels token while server was "channel".
        val prePatchToken = store.beginRequest("server-1")

        // Before that fetch lands, channel flips public -> private -> public.
        store.applyPatch(serverOne, ChannelId("ch-race"), ChannelEntityPatch(channelType = "private"))
        store.applyPatch(serverOne, ChannelId("ch-race"), ChannelEntityPatch(channelType = "channel"))

        // Pre-patch GET /channels returns "channel": populates entity, but MUST NOT settle the guard
        // because prePatchToken.observedSeq <= guard.armedAtSeq.
        store.ingestServerChannels(
            prePatchToken,
            listOf(entity(channelId = "ch-race", name = "race", channelType = "channel")),
        )
        assertNull(store.pendingPatchOf("server-1", "ch-race"))
        assertEquals("channel", store.entityOf("server-1", "ch-race")?.channelType)

        // Next fetch hits an intermediate lagging replica returning "private": guard MUST still hold "channel"!
        clock += 2.seconds
        val intermediateLagToken = store.beginRequest("server-1")
        store.ingestServerChannels(
            intermediateLagToken,
            listOf(entity(channelId = "ch-race", name = "race", channelType = "private")),
        )
        assertEquals("channel", store.entityOf("server-1", "ch-race")?.channelType)
    }

    @Test
    fun pendingPatchBeforeFirstFetchOverlaysIngestedEntityAndClearsPendingMap() {
        val store = SharedChannelEntityStore()

        // Patch arrives before any GET /channels response.
        assertTrue(
            store.applyPatch(
                serverOne,
                ChannelId("ch-early"),
                ChannelEntityPatch(name = "renamed-early", channelType = "channel", archived = false),
            )
        )
        assertNull(store.entityOf("server-1", "ch-early"))
        val pending = assertNotNull(store.pendingPatchOf("server-1", "ch-early"))
        assertEquals("renamed-early", pending.name)
        assertEquals("channel", pending.channelType)

        // First GET /channels returns stale name/type: guard overlays it and clears pendingPatches.
        val token = store.beginRequest("server-1")
        store.ingestServerChannels(
            token,
            listOf(entity(channelId = "ch-early", name = "old-name", channelType = "private")),
        )
        assertNull(store.pendingPatchOf("server-1", "ch-early"))
        val ingested = assertNotNull(store.entityOf("server-1", "ch-early"))
        assertEquals("renamed-early", ingested.name)
        assertEquals("channel", ingested.channelType)
    }

    @Test
    fun removeChannelTombstonesExplicitDeletesWhileEvictIfUnarchivedPreservesArchivedAndAllowsUnarchive() {
        val store = SharedChannelEntityStore()
        val preDeleteToken = store.beginRequest("server-1")
        val seedToken = store.beginRequest("server-1")
        store.ingestServerChannels(
            seedToken,
            listOf(
                entity(channelId = "ch-del", name = "ephemeral"),
                entity(channelId = "ch-arch", name = "legacy", archived = true),
                entity(channelId = "ch-sync-arch", name = "offline-archived", archived = false),
            ),
        )

        // Explicit DELETE /channels/:id tombstones pre-delete fetches and delayed patches.
        assertTrue(store.removeChannel(serverOne, ChannelId("ch-del")))
        assertNull(store.entityOf("server-1", "ch-del"))
        assertFalse(store.ingestChannelDetail(preDeleteToken, entity(channelId = "ch-del", name = "ephemeral")))
        assertFalse(store.applyPatch(serverOne, ChannelId("ch-del"), ChannelEntityPatch(name = "ghost")))
        assertFalse(store.seedOffline(serverOne, listOf(entity(channelId = "ch-del", name = "offline-ghost"))))
        assertNull(store.entityOf("server-1", "ch-del"))

        // Post-delete fetch started afterward is admitted normally.
        val postDeleteToken = store.beginRequest("server-1")
        assertTrue(store.ingestChannelDetail(postDeleteToken, entity(channelId = "ch-del", name = "reborn")))
        assertEquals("reborn", store.entityOf("server-1", "ch-del")?.name)

        // sync/changes channel delete on already-archived channel must preserve it intact.
        assertFalse(store.evictIfUnarchived(serverOne, ChannelId("ch-arch")))
        assertEquals(true, store.entityOf("server-1", "ch-arch")?.archived)

        // sync/changes channel delete on unarchived channel soft-evicts without tombstoning future unarchive patches.
        assertTrue(store.evictIfUnarchived(serverOne, ChannelId("ch-sync-arch")))
        assertNull(store.entityOf("server-1", "ch-sync-arch"))
        assertTrue(
            store.applyPatch(
                serverOne,
                ChannelId("ch-sync-arch"),
                ChannelEntityPatch(name = "offline-archived", archived = false),
            )
        )
        assertEquals(false, store.pendingPatchOf("server-1", "ch-sync-arch")?.archived)
    }

    @Test
    fun seedOfflineHydratesAbsentRowsNeverOverwritesLiveRowsAndRespectsGuards() {
        val store = SharedChannelEntityStore()

        val liveToken = store.beginRequest("server-1")
        store.ingestChannelDetail(liveToken, entity(channelId = "ch-live", name = "live-name", channelType = "channel"))
        store.applyPatch(serverOne, ChannelId("ch-patched"), ChannelEntityPatch(name = "fresh-name", channelType = "channel"))

        assertTrue(
            store.seedOffline(
                serverOne,
                listOf(
                    entity(channelId = "ch-live", name = "stale-disk", channelType = "private"),
                    entity(channelId = "ch-offline", name = "disk-only", channelType = "private"),
                    entity(channelId = "ch-patched", name = "stale-disk-patched", channelType = "private"),
                ),
            )
        )
        assertEquals("live-name", store.entityOf("server-1", "ch-live")?.name)
        assertEquals("disk-only", store.entityOf("server-1", "ch-offline")?.name)
        // Guard overlaid onto offline-seeded row and pendingPatch cleared.
        val patched = assertNotNull(store.entityOf("server-1", "ch-patched"))
        assertEquals("fresh-name", patched.name)
        assertEquals("channel", patched.channelType)
        assertNull(store.pendingPatchOf("server-1", "ch-patched"))

        // First network fetch supersedes observedSeq=0 offline seed.
        val networkToken = store.beginRequest("server-1")
        assertTrue(
            store.ingestChannelDetail(
                networkToken,
                entity(channelId = "ch-offline", name = "network-fresh", channelType = "channel"),
            )
        )
        assertEquals("network-fresh", store.entityOf("server-1", "ch-offline")?.name)
    }

    @Test
    fun epochFencingIsolatesResetServerAndGlobalClearAndPreservesEqualReferences() {
        val store = SharedChannelEntityStore()
        val s1Token = store.beginRequest("server-1")
        val s2Token = store.beginRequest("server-2")

        store.ingestChannelDetail(s1Token, entity(serverId = serverOne, channelId = "ch-1", name = "one"))
        store.ingestChannelDetail(s2Token, entity(serverId = serverTwo, channelId = "ch-1", name = "two"))

        val beforeState = store.state.value
        val beforeEntity = store.entityOf("server-1", "ch-1")!!
        val repeatToken = store.beginRequest("server-1")
        store.ingestChannelDetail(repeatToken, entity(serverId = serverOne, channelId = "ch-1", name = "one"))
        // Identical content preserves both object reference and StateFlow instance (zero spurious recompositions).
        assertSame(beforeEntity, store.entityOf("server-1", "ch-1"))
        assertSame(beforeState, store.state.value)

        // Reset server-1: pre-reset token rejected, server-2 untouched.
        val preResetS1 = store.beginRequest("server-1")
        store.resetServer("server-1")
        assertNull(store.entityOf("server-1", "ch-1"))
        assertEquals("two", store.entityOf("server-2", "ch-1")?.name)
        assertFalse(store.ingestChannelDetail(preResetS1, entity(serverId = serverOne, channelId = "ch-1", name = "stale")))
        assertNull(store.entityOf("server-1", "ch-1"))

        // Global clear fences all servers.
        val preClearS2 = store.beginRequest("server-2")
        store.clear()
        assertEquals(ChannelEntityStoreState.Empty, store.state.value)
        assertFalse(store.ingestChannelDetail(preClearS2, entity(serverId = serverTwo, channelId = "ch-1", name = "stale")))
        assertNull(store.entityOf("server-2", "ch-1"))
    }

    @Test
    fun mappersRejectDmsAndThreadsAndRespectMembershipKnown() {
        val dmSummary =
            ConversationSummary(
                threadId = ThreadId("dm-1"),
                channelId = ChannelId("dm-1"),
                channelType = "dm",
                kind = ConversationKind.DirectMessage,
                name = "Alice",
            )
        val replyThreadSummary =
            ConversationSummary(
                threadId = ThreadId("th-1"),
                channelId = ChannelId("ch-1"),
                channelType = "channel",
                thread = ThreadConversation(parentChannelId = ChannelId("ch-1"), parentMessageId = MessageId("msg-1")),
                kind = ConversationKind.Thread,
                name = "Thread",
            )
        val unknownMembershipSummary =
            ConversationSummary(
                threadId = ThreadId("ch-u"),
                channelId = ChannelId("ch-u"),
                channelType = "channel",
                kind = ConversationKind.Channel,
                name = "general",
                joined = true,
                membershipKnown = false,
            )
        val validJointRow =
            HomeChannelRow(
                threadId = ThreadId("ch-j"),
                channelId = ChannelId("ch-j"),
                channelType = "joint",
                kind = ConversationKind.Joint,
                name = "#partners",
                subtitle = "  Shared work  ",
                hasExternalRelation = true,
                bridgeProvider = "Slack",
            )

        assertNull(dmSummary.toCanonicalChannelEntity(serverOne))
        assertNull(replyThreadSummary.toCanonicalChannelEntity(serverOne))
        assertNull(assertNotNull(unknownMembershipSummary.toCanonicalChannelEntity(serverOne)).joined)
        val mapped = assertNotNull(validJointRow.toCanonicalChannelEntity(serverOne))
        assertEquals("partners", mapped.name)
        assertEquals("Shared work", mapped.description)
        assertEquals("joint", mapped.channelType)
        assertEquals(ConversationKind.Joint, mapped.conversationKind)
        assertEquals("slack", mapped.bridgeProvider)
    }

    @Test
    fun repositoriesIngestWithRouteServerIdAndSparsePatchPreservesEnrichedMetadata() = runTest {
        val store = SharedChannelEntityStore()
        val session =
            StoredAuthSession(
                accessToken = "token",
                refreshToken = "refresh",
                user = StoredAuthUser(id = "user-1", email = "a@b.c", name = "Ada"),
                servers =
                    listOf(
                        StoredAuthServer(id = "server-1", name = "One", slug = "one", role = "owner"),
                        StoredAuthServer(id = "server-2", name = "Two", slug = "two", role = "owner"),
                    ),
                selectedServerId = "server-1",
                selectedServerSlug = "one",
            )
        val sessionStore =
            object : RaftAuthSessionStore {
                override suspend fun readSession(): StoredAuthSession = session
                override suspend fun saveSession(session: StoredAuthSession) = Unit
                override suspend fun updateTokens(accessToken: String, refreshToken: String) = Unit
                override suspend fun updateSelectedServer(serverId: String?, serverSlug: String?) = Unit
                override suspend fun clearSession(reason: String, source: String) = Unit
            }
        val listGate = CompletableDeferred<HomeNetworkResponse>()
        val client =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse =
                    when {
                        path == "channels" && method == "GET" -> listGate.await()
                        path == "channels/ch-1" && method == "GET" ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText =
                                    """
                                    {
                                      "id": "ch-1",
                                      "serverId": "server-2",
                                      "name": "sec-room",
                                      "type": "private",
                                      "description": "Before",
                                      "hasExternalRelation": true,
                                      "hasAnnouncement": true,
                                      "bridge": { "provider": "slack" },
                                      "joined": false
                                    }
                                    """.trimIndent(),
                            )
                        // Real backend PATCH /channels/:id returns sparse DB row omitting bridge/hasExternalRelation/hasAnnouncement/joined.
                        path == "channels/ch-1" && method == "PATCH" && bodyText?.contains("public") == true ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText =
                                    """
                                    {
                                      "id": "ch-1",
                                      "serverId": "server-2",
                                      "name": "sec-room",
                                      "type": "channel",
                                      "description": "Before",
                                      "guestVisible": false
                                    }
                                    """.trimIndent(),
                            )
                        path == "channels/ch-1/unarchive" && method == "POST" ->
                            HomeNetworkResponse(
                                code = 200,
                                bodyText =
                                    """
                                    {
                                      "id": "ch-1",
                                      "serverId": "server-2",
                                      "name": "sec-room",
                                      "type": "channel",
                                      "description": "Before",
                                      "archivedAt": null
                                    }
                                    """.trimIndent(),
                            )
                        path == "channels/ch-1" && method == "DELETE" ->
                            HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
                        else -> HomeNetworkResponse(code = 404, bodyText = null)
                    }
            }

        // Repository pinned to secondary window server-2 while session.currentServerId is server-1.
        val convRepo =
            RealConversationRepository(
                sessionStore = sessionStore,
                networkClient = client,
                routeServerIdProvider = { "server-2" },
                channelAuthorityStore = null,
                channelEntityStore = store,
            )
        val chanRepo =
            RealChannelRepository(
                sessionStore = sessionStore,
                networkClient = client,
                channelAuthorityStore = null,
                channelEntityStore = store,
                routeServerIdProvider = { "server-2" },
            )

        // Start GET /channels on server-2 first, then fetch enriched detail and flip visibility to public.
        val listJob = launch { chanRepo.getChannels(serverTwo) }
        runCurrent()

        assertIs<DataResult.Content<*>>(convRepo.getConversationDetail(ChannelId("ch-1"), DataRequestPriority.Visible))
        val afterDetail = assertNotNull(store.entityOf("server-2", "ch-1"))
        assertEquals("private", afterDetail.channelType)
        assertTrue(afterDetail.hasExternalRelation)
        assertTrue(afterDetail.hasAnnouncement)
        assertEquals("slack", afterDetail.bridgeProvider)
        assertEquals(false, afterDetail.joined)
        assertNull(store.entityOf("server-1", "ch-1"))

        // Sparse PATCH response updates channelType WITHOUT wiping enriched bridge/external/announcement/joined metadata!
        assertIs<DataResult.Content<*>>(chanRepo.updateChannel(ChannelId("ch-1"), ChannelVisibility.Public))
        val afterPatch = assertNotNull(store.entityOf("server-2", "ch-1"))
        assertEquals("channel", afterPatch.channelType)
        assertTrue(afterPatch.hasExternalRelation)
        assertTrue(afterPatch.hasAnnouncement)
        assertEquals("slack", afterPatch.bridgeProvider)
        assertEquals(false, afterPatch.joined)

        // Sparse unarchive response likewise preserves enriched metadata and clears archived.
        store.applyPatch(serverTwo, ChannelId("ch-1"), ChannelEntityPatch(archived = true))
        assertIs<DataResult.Content<*>>(chanRepo.unarchiveChannel(ChannelId("ch-1")))
        val afterUnarchive = assertNotNull(store.entityOf("server-2", "ch-1"))
        assertFalse(afterUnarchive.archived)
        assertTrue(afterUnarchive.hasExternalRelation)
        assertTrue(afterUnarchive.hasAnnouncement)
        assertEquals("slack", afterUnarchive.bridgeProvider)
        assertEquals(false, afterUnarchive.joined)

        // Older GET /channels settles with stale "private": rejected for ch-1, accepted for ch-other.
        listGate.complete(
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """
                    [
                      {"id":"ch-1","name":"sec-room","type":"private","joined":true},
                      {"id":"ch-other","name":"general","type":"channel","joined":true}
                    ]
                    """.trimIndent(),
            )
        )
        listJob.join()
        assertEquals("channel", store.entityOf("server-2", "ch-1")?.channelType)
        assertEquals("general", store.entityOf("server-2", "ch-other")?.name)

        // DELETE removes ch-1 from server-2 cleanly.
        assertIs<DataResult.Content<*>>(chanRepo.deleteChannel(ChannelId("ch-1")))
        assertNull(store.entityOf("server-2", "ch-1"))
        assertNull(store.observeChannel("server-2", "ch-1").first())
    }

    @Test
    fun realtimeDomainEventOwnerForwardsChannelArchivedAndAnnouncementUpdates() = runTest {
        val owner =
            SharedRealtimeDomainEventOwner(
                runIfCurrentGrant = { _, block ->
                    block()
                    true
                },
            )
        val grant =
            RealtimeGrantRecord(
                slotKey = RealtimeSlotKey(scopeLeaseId = "lease-1", serverId = "server-1"),
                principalId = "user-1",
                environmentId = "https://api.raft.build",
                authGeneration = 1L,
                connectionFamilyId = "fam-1",
                connectionEpochId = "epoch-1",
            )
        val received = mutableListOf<Pair<String, RealtimeRefreshRequired>>()
        owner.installChannelProfileUpdatedSink { serverId, event ->
            received += serverId to event
        }
        owner.acceptProcessMutation(
            grant = grant,
            event =
                RealtimeRefreshRequired(
                    scope = RealtimeRefreshScope.Home,
                    reason = RealtimeSocketEvents.ChannelUpdated,
                    serverId = serverOne,
                    channelId = ChannelId("ch-arch"),
                    channelArchived = true,
                ),
            source = "test",
        )
        owner.acceptProcessMutation(
            grant = grant,
            event =
                RealtimeRefreshRequired(
                    scope = RealtimeRefreshScope.Home,
                    reason = RealtimeSocketEvents.ChannelUpdated,
                    serverId = serverOne,
                    channelId = ChannelId("ch-ann"),
                    channelAnnouncement = RaftChannelRowAnnouncement("art-1"),
                ),
            source = "test",
        )
        assertEquals(2, received.size)
        assertEquals(true, received[0].second.channelArchived)
        assertEquals("art-1", received[1].second.channelAnnouncement?.artifactId)
    }
}
