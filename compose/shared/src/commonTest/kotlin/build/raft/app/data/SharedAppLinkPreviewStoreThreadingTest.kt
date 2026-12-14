package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies that [SharedAppLinkPreviewStore] confines every `_state` mutation to
 * [RaftStoreThreading.dispatcher] even when `clearAll()`, `dropServer()`, `prewarmFromDisk()`, or
 * `readMessageCard()` are invoked from `Dispatchers.Default` or the platform main thread, and that
 * `clearAll()` / `dropServer()` synchronously fence in-flight older-generation responses before
 * returning.
 */
@OptIn(RaftCoreInternalApi::class)
class SharedAppLinkPreviewStoreThreadingTest {
    private val server1 = "server-1"
    private val server2 = "server-2"
    private val viewer1 = appLinkViewerKey("user-1", server1)
    private val viewer2 = appLinkViewerKey("user-1", server2)
    private val msg1 = "11111111-1111-1111-1111-111111111111"
    private val msg2 = "22222222-2222-2222-2222-222222222222"
    private val msg3 = "33333333-3333-3333-3333-333333333333"
    private val msg4 = "44444444-4444-4444-4444-444444444444"
    private val content1 = "See https://alpha.example.test/pr/1"
    private val content2 = "See https://alpha.example.test/pr/2"
    private val content3 = "See https://alpha.example.test/pr/3"
    private val content4 = "See https://alpha.example.test/pr/4"

    private fun previewBody(url: String, title: String) =
        """{"previews":[{"version":1,"title":"$title","url":"$url","appName":"Alpha"}],"prompts":[],"appIcons":{}}"""

    private class GatedApi(
        private val responses: Map<String, HomeNetworkResponse> = emptyMap(),
        private val cardResponse: HomeNetworkResponse = HomeNetworkResponse(200, """{"items":[],"prompts":[]}"""),
    ) : RaftAppLinkPreviewApi {
        private val lock = SynchronizedObject()
        private val startedByMessage = HashMap<String, CompletableDeferred<Unit>>()
        private val releaseByMessage = HashMap<String, CompletableDeferred<Unit>>()

        fun gate(messageId: String): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            synchronized(lock) {
                startedByMessage[messageId] = started
                releaseByMessage[messageId] = release
            }
            return started to release
        }

        override suspend fun readPreviews(messageId: String, serverId: String): HomeNetworkResponse {
            val (started, release) =
                synchronized(lock) {
                    startedByMessage[messageId] to releaseByMessage[messageId]
                }
            started?.complete(Unit)
            release?.await()
            return responses[messageId] ?: HomeNetworkResponse(200, """{"previews":[],"prompts":[]}""")
        }

        override suspend fun readLinkCards(
            messageId: String,
            serverId: String,
            body: AppLinkCardReadRequestBody,
        ): HomeNetworkResponse = cardResponse

        private val allowGateLock = SynchronizedObject()
        private var allowStarted: CompletableDeferred<Unit>? = null
        private var allowRelease: CompletableDeferred<Unit>? = null
        private var declineStarted: CompletableDeferred<Unit>? = null
        private var declineRelease: CompletableDeferred<Unit>? = null
        var declineResponse: HomeNetworkResponse = HomeNetworkResponse(200, "{}")

        fun gateAllow(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            synchronized(allowGateLock) {
                allowStarted = started
                allowRelease = release
            }
            return started to release
        }

        fun gateDecline(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            synchronized(allowGateLock) {
                declineStarted = started
                declineRelease = release
            }
            return started to release
        }

        override suspend fun allow(appId: String, serverId: String): HomeNetworkResponse {
            val (started, release) = synchronized(allowGateLock) { allowStarted to allowRelease }
            started?.complete(Unit)
            release?.await()
            return HomeNetworkResponse(200, "{}")
        }

        override suspend fun decline(appId: String, serverId: String): HomeNetworkResponse {
            val (started, release) = synchronized(allowGateLock) { declineStarted to declineRelease }
            started?.complete(Unit)
            release?.await()
            return declineResponse
        }
    }

    @Test
    fun clearAllAndDropServerFromDefaultDispatcherConfineWritesAndSynchronouslyFenceInFlightReads() = runBlocking {
        val violationsLock = SynchronizedObject()
        val violations = mutableListOf<RaftStoreThreadingViolation>()
        val previousHandler = RaftStoreThreading.violationHandler
        RaftStoreThreading.installViolationHandler { violation ->
            synchronized(violationsLock) { violations += violation }
        }
        val storeScope = RaftStoreThreading.newScope()
        try {
            val api =
                GatedApi(
                    responses =
                        mapOf(
                            msg1 to HomeNetworkResponse(200, previewBody("https://alpha.example.test/pr/1", "PR 1")),
                            msg2 to HomeNetworkResponse(200, previewBody("https://alpha.example.test/pr/2", "PR 2")),
                            msg3 to HomeNetworkResponse(200, previewBody("https://alpha.example.test/pr/3", "PR 3")),
                            msg4 to HomeNetworkResponse(200, previewBody("https://alpha.example.test/pr/4", "PR 4")),
                        ),
                )
            val store =
                SharedAppLinkPreviewStore(
                    api = api,
                    scope = storeScope,
                    retryJitterMs = { 0L },
                    readCommitBatchWindowMs = 0L,
                )

            val scope1 = appLinkReadScope(viewer1, msg1, content1, APP_LINK_READ_MODE_V1)
            val scope2 = appLinkReadScope(viewer2, msg2, content2, APP_LINK_READ_MODE_V1)
            val scope3 = appLinkReadScope(viewer1, msg3, content3, APP_LINK_READ_MODE_V1)
            val scope4 = appLinkReadScope(viewer2, msg4, content4, APP_LINK_READ_MODE_V1)

            // Seed one entry on server-1 and one on server-2.
            store.read(viewer1, server1, msg1, content1, "conv-1")
            store.read(viewer2, server2, msg2, content2, "conv-2")
            withTimeout(5_000) {
                store.state.first { scope1 in it.entries && scope2 in it.entries }
            }

            // Start an in-flight server-1 read, then call dropServer(server-1) from Dispatchers.Default.
            val (s1Started, s1Release) = api.gate(msg3)
            store.read(viewer1, server1, msg3, content3, "conv-1")
            withTimeout(5_000) { s1Started.await() }

            withContext(Dispatchers.Default) {
                store.dropServer(server1)
            }
            // Release immediately after dropServer() returns: serverGenerations must already fence it.
            s1Release.complete(Unit)

            withTimeout(5_000) {
                store.state.first { scope1 !in it.entries && scope2 in it.entries }
            }
            // Drain the serial store dispatcher twice to confirm the fenced in-flight read did not land.
            withContext(RaftStoreThreading.dispatcher) {}
            withContext(RaftStoreThreading.dispatcher) {}
            assertFalse(scope1 in store.state.value.entries)
            assertFalse(scope3 in store.state.value.entries, "in-flight server-1 read must be fenced after dropServer")
            assertTrue(scope2 in store.state.value.entries, "sibling server-2 entry must stay intact")

            // Start an in-flight server-2 read, then call clearAll() from Dispatchers.Default (logout path).
            val (s2Started, s2Release) = api.gate(msg4)
            store.read(viewer2, server2, msg4, content4, "conv-2")
            withTimeout(5_000) { s2Started.await() }

            val generationBeforeClear = store.state.value.generation
            withContext(Dispatchers.Default) {
                store.clearAll()
            }
            // Release immediately after clearAll() returns: activeGeneration must already fence it.
            s2Release.complete(Unit)

            withTimeout(5_000) {
                store.state.first { it.generation > generationBeforeClear && it.entries.isEmpty() }
            }
            withContext(RaftStoreThreading.dispatcher) {}
            withContext(RaftStoreThreading.dispatcher) {}
            assertTrue(store.state.value.entries.isEmpty(), "in-flight old-generation read must be fenced after clearAll")
            assertFalse(scope4 in store.state.value.entries)

            val observed = synchronized(violationsLock) { violations.toList() }
            assertTrue(
                observed.none { it.kind == RaftStoreThreadingViolation.Kind.WriteOffStoreDispatcher },
                "Expected zero SharedAppLinkPreviewStore WriteOffStoreDispatcher violations, got: $observed",
            )
            assertTrue(
                observed.none { it.kind == RaftStoreThreadingViolation.Kind.BlockingCallOnStoreDispatcher },
                "Expected zero BlockingCallOnStoreDispatcher violations, got: $observed",
            )
        } finally {
            storeScope.cancel()
            RaftStoreThreading.installViolationHandler(previousHandler)
        }
    }

    @Test
    fun readMessageCardAndPrewarmFromDiskConfineWritesToStoreDispatcher() = runBlocking {
        val violationsLock = SynchronizedObject()
        val violations = mutableListOf<RaftStoreThreadingViolation>()
        val previousHandler = RaftStoreThreading.violationHandler
        RaftStoreThreading.installViolationHandler { violation ->
            synchronized(violationsLock) { violations += violation }
        }
        val storeScope = RaftStoreThreading.newScope()
        val offlineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val simulatedMain = raftSimulatedMainThreadDispatcherForTest(Dispatchers.Default)
        try {
            val rows = InMemoryRaftOfflineResourceRows()
            val offline = RaftOfflineResourceCache(rows, environmentId = { "https://api.example" }, scope = offlineScope)
            val resource = offline.resource(AppLinkPreviewResourceSpec)

            val actingCardBody =
                """{"items":[],"message_card":{"card_revision":"1","app":{"id":"app-1","name":"Approvals","icon":null},""" +
                    """"actions":[{"element_id":"approve","action_id":"approve","url":"https://app.example.test/req/1","ticket":"t-1","handle":"h-1"}]},""" +
                    """"prompts":[]}"""
            val api =
                GatedApi(
                    responses = mapOf(msg1 to HomeNetworkResponse(200, previewBody("https://alpha.example.test/pr/1", "Disk Card"))),
                    cardResponse = HomeNetworkResponse(200, actingCardBody),
                )

            // Seed offline disk cache via a first store instance.
            val seedStore =
                SharedAppLinkPreviewStore(
                    api = api,
                    scope = storeScope,
                    offlineResource = resource,
                    currentAccountId = { "user-1" },
                    retryJitterMs = { 0L },
                    readCommitBatchWindowMs = 0L,
                )
            val scope1 = appLinkReadScope(viewer1, msg1, content1, APP_LINK_READ_MODE_V1)
            seedStore.read(viewer1, server1, msg1, content1, "conv-1")
            withTimeout(5_000) { seedStore.state.first { scope1 in it.entries } }
            // Wait for disk write to settle.
            val diskKey = resource.key("user-1", server1, "$msg1:${content1.length}:${content1.hashCode()}:$APP_LINK_READ_MODE_V1")
            assertNotNull(diskKey)
            withTimeout(5_000) {
                while (resource.read(diskKey) == null) {
                    withContext(Dispatchers.Default) {}
                }
            }

            // Cold store: prewarmFromDisk on Dispatchers.Default + readMessageCard on simulated main thread.
            val coldStore =
                SharedAppLinkPreviewStore(
                    api = api,
                    scope = storeScope,
                    offlineResource = resource,
                    currentAccountId = { "user-1" },
                    retryJitterMs = { 0L },
                    readCommitBatchWindowMs = 0L,
                )
            withContext(Dispatchers.Default) {
                coldStore.prewarmFromDisk(viewer1, server1, listOf(msg1 to content1), mode = APP_LINK_READ_MODE_V1)
            }
            assertNotNull(coldStore.state.value.entries[scope1])
            assertTrue(coldStore.state.value.entries[scope1]?.staleFromDisk == true)

            val view = AppLinkCardView.create()
            val readOk =
                withContext(simulatedMain) {
                    coldStore.readMessageCard(viewer1, server1, msg2, view, "en")
                }
            assertTrue(readOk)
            assertNotNull(coldStore.heldMessageCard(viewer1, msg2))

            // Clean clearAll from simulated main thread, immediately followed by prewarmFromDisk from Dispatchers.Default:
            // prewarm must not skip against stale pre-clear _state.value while clearAll's async reset is queued.
            val generationBeforeClear = coldStore.state.value.generation
            withContext(simulatedMain) { coldStore.clearAll() }
            withContext(Dispatchers.Default) {
                coldStore.prewarmFromDisk(viewer1, server1, listOf(msg1 to content1), mode = APP_LINK_READ_MODE_V1)
            }
            withTimeout(5_000) {
                coldStore.state.first { it.generation > generationBeforeClear && scope1 in it.entries && it.messageCards.isEmpty() }
            }
            assertNull(coldStore.heldMessageCard(viewer1, msg2))
            assertTrue(coldStore.state.value.entries[scope1]?.staleFromDisk == true)

            // Final clearAll from simulated main thread leaves everything empty.
            withContext(simulatedMain) { coldStore.clearAll() }
            withTimeout(5_000) { coldStore.state.first { it.entries.isEmpty() && it.messageCards.isEmpty() } }
            assertNull(coldStore.heldMessageCard(viewer1, msg2))

            val observed = synchronized(violationsLock) { violations.toList() }
            assertTrue(
                observed.none { it.kind == RaftStoreThreadingViolation.Kind.WriteOffStoreDispatcher },
                "Expected zero WriteOffStoreDispatcher violations, got: $observed",
            )
            assertTrue(
                observed.none { it.kind == RaftStoreThreadingViolation.Kind.BlockingCallOnStoreDispatcher },
                "Expected zero BlockingCallOnStoreDispatcher violations, got: $observed",
            )
        } finally {
            storeScope.cancel()
            offlineScope.cancel()
            RaftStoreThreading.installViolationHandler(previousHandler)
        }
    }

    @Test
    fun clearAllAndDropServerSynchronouslyFenceInFlightAllowAndDecline() = runBlocking {
        val violationsLock = SynchronizedObject()
        val violations = mutableListOf<RaftStoreThreadingViolation>()
        val previousHandler = RaftStoreThreading.violationHandler
        RaftStoreThreading.installViolationHandler { violation ->
            synchronized(violationsLock) { violations += violation }
        }
        val storeScope = RaftStoreThreading.newScope()
        try {
            val api = GatedApi()
            val store =
                SharedAppLinkPreviewStore(
                    api = api,
                    scope = storeScope,
                    retryJitterMs = { 0L },
                    readCommitBatchWindowMs = 0L,
                )
            val app = AppLinkPromptApp(id = "app-1", name = "Alpha", icon = null)
            val appKey = appLinkAppKey(viewer1, app.id)

            // 1. In-flight allow() fenced by dropServer() from Dispatchers.Default.
            val (allowStarted, allowRelease) = api.gateAllow()
            val allowDeferred = store.allow(viewer1, server1, app)
            withTimeout(5_000) { allowStarted.await() }
            withContext(Dispatchers.Default) { store.dropServer(server1) }
            allowRelease.complete(Unit)
            withTimeout(5_000) { allowDeferred.await() }
            withContext(RaftStoreThreading.dispatcher) {}
            withContext(RaftStoreThreading.dispatcher) {}
            assertNull(store.state.value.status[appKey], "in-flight allow must not land after dropServer")
            assertNull(store.state.value.epoch[appKey], "in-flight allow epoch must not land after dropServer")

            // 2. Seed a prior status, then start a failing decline() and call clearAll() from Dispatchers.Default.
            val unblockedApi = GatedApi().apply { declineResponse = HomeNetworkResponse(500, "{}") }
            val store2 =
                SharedAppLinkPreviewStore(
                    api = unblockedApi,
                    scope = storeScope,
                    retryJitterMs = { 0L },
                    readCommitBatchWindowMs = 0L,
                )
            withTimeout(5_000) { store2.allow(viewer1, server1, app).await() }
            assertNotNull(store2.state.value.status[appKey])

            val (declineStarted, declineRelease) = unblockedApi.gateDecline()
            val declineDeferred = store2.decline(viewer1, server1, app)
            withTimeout(5_000) { declineStarted.await() }
            val genBeforeClear = store2.state.value.generation
            withContext(Dispatchers.Default) { store2.clearAll() }
            declineRelease.complete(Unit)
            withTimeout(5_000) { declineDeferred.await() }
            withTimeout(5_000) { store2.state.first { it.generation > genBeforeClear } }
            withContext(RaftStoreThreading.dispatcher) {}
            withContext(RaftStoreThreading.dispatcher) {}
            assertTrue(store2.state.value.status.isEmpty(), "failing decline must not restore pre-clear status after clearAll")
            assertTrue(store2.state.value.epoch.isEmpty(), "post-clear epoch must remain empty")

            val observed = synchronized(violationsLock) { violations.toList() }
            assertTrue(
                observed.none { it.kind == RaftStoreThreadingViolation.Kind.WriteOffStoreDispatcher },
                "Expected zero WriteOffStoreDispatcher violations, got: $observed",
            )
            assertTrue(
                observed.none { it.kind == RaftStoreThreadingViolation.Kind.BlockingCallOnStoreDispatcher },
                "Expected zero BlockingCallOnStoreDispatcher violations, got: $observed",
            )
        } finally {
            storeScope.cancel()
            RaftStoreThreading.installViolationHandler(previousHandler)
        }
    }
}
