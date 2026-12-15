package build.raft.app.shared

import build.raft.app.data.DataResult
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.realtime.RealtimeConnectionState
import build.raft.app.data.realtime.RealtimeAuth
import build.raft.app.data.realtime.RealtimeConnectRequest
import build.raft.app.data.realtime.RealtimeConnectionWitnessToken
import build.raft.app.data.realtime.RealtimeSocketConnectionContext
import build.raft.app.data.realtime.RealtimeSocketTransport
import build.raft.app.data.realtime.RaftRealtimeAppScopeConnection
import build.raft.app.data.realtime.RaftRealtimeAppScopeRuntime
import build.raft.app.data.realtime.RaftRealtimeAppScopeSink
import build.raft.app.data.realtime.bootstrapRealtime
import build.raft.app.data.realtime.SocketIoRealtimeClient
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.model.ConversationKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidAppScopeRealtimeOwnerTest {
    // AndroidAppScopeRealtimeOwner's scope runs on Dispatchers.Main.immediate; since the CMP switch
    // (kotlinx-coroutines 1.10) a JVM unit test has no platform Main dispatcher to fall back to.
    @Before
    fun installTestMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetTestMainDispatcher() {
        Dispatchers.resetMain()
    }

    @Test
    fun configurationReplacementDoesNotCreateFalseProcessLifecycleEdges() {
        val transitions = mutableListOf<Pair<Boolean, Long>>()
        val tracker = AndroidProcessVisibilityTracker { foreground, epoch ->
            transitions += foreground to epoch
        }

        tracker.onActivityStarted()
        tracker.onActivityStopped(changingConfigurations = true)
        tracker.onActivityStarted()
        tracker.onActivityStopped(changingConfigurations = false)

        assertEquals(listOf(true to 1L, false to 1L), transitions)
    }

    @Test
    fun backgroundUnreadNotificationPolicyRequiresBackgroundEnabledPreferenceAndNoConsumers() {
        assertTrue(
            AndroidAppScopeRealtimeOwner.shouldPostBackgroundUnreadNotification(
                hasAttachedConsumers = false,
                preferenceEnabled = true,
                isAppInForeground = false
            )
        )
        assertFalse(
            AndroidAppScopeRealtimeOwner.shouldPostBackgroundUnreadNotification(
                hasAttachedConsumers = true,
                preferenceEnabled = true,
                isAppInForeground = false
            )
        )
        assertFalse(
            AndroidAppScopeRealtimeOwner.shouldPostBackgroundUnreadNotification(
                hasAttachedConsumers = false,
                preferenceEnabled = false,
                isAppInForeground = false
            )
        )
        assertFalse(
            AndroidAppScopeRealtimeOwner.shouldPostBackgroundUnreadNotification(
                hasAttachedConsumers = false,
                preferenceEnabled = true,
                isAppInForeground = true
            )
        )
        // FCM covers this server: the background socket must not post a second copy.
        assertFalse(
            AndroidAppScopeRealtimeOwner.shouldPostBackgroundUnreadNotification(
                hasAttachedConsumers = false,
                preferenceEnabled = true,
                isAppInForeground = false,
                remotePushActive = true
            )
        )
    }

    @Test
    fun backgroundKeepAliveLetsOnlyThePrimarySessionReconnect() {
        val sessions = connectedMultiSessionClients("server-a", "server-b", "server-c")
        val primary = ServerId("server-a")

        AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
            clients = sessions.map { it.serverId to it.client },
            primaryServerId = primary,
            visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
            backgroundKeepAliveEnabled = true,
            backgroundConnectionServiceActive = true,
        )

        assertEquals(
            "only the primary session stays up while FGS is active; the others are suspended",
            mapOf("server-a" to 0, "server-b" to 1, "server-c" to 1),
            sessions.associate { it.serverId.value to it.transport.disconnectCount }
        )
        // A suspended session does not connect again on its own; the primary one does.
        sessions.forEach { it.client.connect(connectRequest(it.serverId)) }
        assertEquals(
            mapOf("server-a" to 2, "server-b" to 1, "server-c" to 1),
            sessions.associate { it.serverId.value to it.transport.connectCount }
        )
        assertTrue(
            listOf("server-b", "server-c").all { id -> sessions.single { it.serverId.value == id }.client.state == RealtimeConnectionState.Disconnected }
        )

        // FGS stops in the background: the primary one is suspended too.
        AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
            clients = sessions.map { it.serverId to it.client },
            primaryServerId = primary,
            visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
            backgroundKeepAliveEnabled = false,
            backgroundConnectionServiceActive = false,
        )
        assertEquals(1, sessions.first().transport.disconnectCount)
    }

    @Test
    fun foregroundAfterFiveMinutesReconnectsEveryDesiredSession() {
        val desired = listOf("server-a", "server-b", "server-c").map(::ServerId)
        val hiddenAt = 10_000L

        assertEquals(
            "every desired session, not only the primary one",
            desired,
            AndroidAppScopeRealtimeOwner.longBackgroundReconnectServers(desired, hiddenAt, hiddenAt + 300_000L)
        )
        assertTrue(AndroidAppScopeRealtimeOwner.longBackgroundReconnectServers(desired, hiddenAt, hiddenAt + 299_999L).isEmpty())
        assertTrue(AndroidAppScopeRealtimeOwner.longBackgroundReconnectServers(desired, null, hiddenAt).isEmpty())

        // Back in the foreground the suspended sessions may reconnect again.
        val sessions = connectedMultiSessionClients("server-a", "server-b")
        AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
            clients = sessions.map { it.serverId to it.client },
            primaryServerId = ServerId("server-a"),
            visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
            backgroundKeepAliveEnabled = true,
            backgroundConnectionServiceActive = true,
        )
        AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
            clients = sessions.map { it.serverId to it.client },
            primaryServerId = ServerId("server-a"),
            visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Foreground,
            backgroundKeepAliveEnabled = true,
            backgroundConnectionServiceActive = true,
        )
        sessions.forEach { it.client.connect(connectRequest(it.serverId)) }
        assertEquals(listOf(2, 2), sessions.map { it.transport.connectCount })
    }

    @Test
    fun reconnectPredicateAlignsStrictlyWithForegroundGraceOrActiveFgs() {
        val primary = ServerId("server-a")
        val secondary = ServerId("server-b")

        // GMS device with keepAlivePreferenceEnabled=true (stale/legacy) and NO active FGS:
        // once grace is false, reconnect MUST be disallowed for every session.
        assertFalse(
            AndroidAppScopeRealtimeOwner.realtimeReconnectAllowed(
                visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
                backgroundKeepAliveEnabled = true,
                backgroundConnectionServiceActive = false,
                backgroundGraceActive = false,
            )
        )
        assertFalse(
            AndroidAppScopeRealtimeOwner.multiSessionReconnectAllowed(
                serverId = primary,
                primaryServerId = primary,
                visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
                backgroundKeepAliveEnabled = true,
                backgroundConnectionServiceActive = false,
                backgroundGraceActive = false,
            )
        )

        // Direct-install GMS override / no-GMS edge case: FGS IS actively running while
        // backgroundKeepAliveEnabled is false (e.g. legacy switch off or mid-transition).
        // Primary session MUST stay allowed while FGS is running so it never disconnects under an active FGS.
        assertTrue(
            AndroidAppScopeRealtimeOwner.realtimeReconnectAllowed(
                visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
                backgroundKeepAliveEnabled = false,
                backgroundConnectionServiceActive = true,
                backgroundGraceActive = false,
            )
        )
        assertTrue(
            AndroidAppScopeRealtimeOwner.multiSessionReconnectAllowed(
                serverId = primary,
                primaryServerId = primary,
                visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
                backgroundKeepAliveEnabled = false,
                backgroundConnectionServiceActive = true,
                backgroundGraceActive = false,
            )
        )
        assertFalse(
            AndroidAppScopeRealtimeOwner.multiSessionReconnectAllowed(
                serverId = secondary,
                primaryServerId = primary,
                visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
                backgroundKeepAliveEnabled = false,
                backgroundConnectionServiceActive = true,
                backgroundGraceActive = false,
            )
        )

        // Active Codex Realtime voice call FGS keeps sideband socket connected while backgrounded.
        assertTrue(
            AndroidAppScopeRealtimeOwner.realtimeReconnectAllowed(
                visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
                backgroundKeepAliveEnabled = false,
                backgroundConnectionServiceActive = false,
                backgroundGraceActive = false,
                voiceCallServiceActive = true,
            )
        )
        assertTrue(
            AndroidAppScopeRealtimeOwner.multiSessionReconnectAllowed(
                serverId = secondary,
                primaryServerId = primary,
                visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background,
                backgroundKeepAliveEnabled = false,
                backgroundConnectionServiceActive = false,
                backgroundGraceActive = false,
                voiceCallServiceActive = true,
            )
        )
    }

    @Test
    fun gmsDeviceWithoutFgsStaysConnectedFor60sGraceThenDisconnectsAndReconnectsOnForeground() {
        val scheduler = VirtualGraceScheduler()
        val sessions = connectedMultiSessionClients("server-a", "server-b")
        val primary = ServerId("server-a")
        var visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Foreground
        val fgsActive = false

        lateinit var grace: AndroidBackgroundGraceController
        fun syncPolicy() {
            AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
                clients = sessions.map { it.serverId to it.client },
                primaryServerId = primary,
                visibility = visibility,
                backgroundKeepAliveEnabled = true, // Even if legacy preference is true on GMS
                backgroundConnectionServiceActive = fgsActive,
                backgroundGraceActive = grace.graceActive,
            )
        }
        grace =
            AndroidBackgroundGraceController(
                graceMillis = BackgroundRealtimeGraceMillis,
                scheduler = scheduler,
                onGraceExpired = ::syncPolicy,
            )

        // Transition Foreground -> Background without FGS: 60s grace starts, sockets stay connected.
        visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background
        grace.onBackground(foregroundServiceActive = false)
        syncPolicy()

        assertTrue(grace.graceActive)
        assertEquals(listOf(0, 0), sessions.map { it.transport.disconnectCount })

        // Still connected just before 60s expires.
        scheduler.advanceBy(BackgroundRealtimeGraceMillis - 1L)
        assertTrue(grace.graceActive)
        assertEquals(listOf(0, 0), sessions.map { it.transport.disconnectCount })

        // At exactly 60s: grace expires, ALL sockets disconnect cleanly and cannot reconnect while backgrounded.
        scheduler.advanceBy(1L)
        assertFalse(grace.graceActive)
        assertEquals(listOf(1, 1), sessions.map { it.transport.disconnectCount })
        assertTrue(sessions.all { it.client.state == RealtimeConnectionState.Disconnected })
        sessions.forEach { it.client.connect(connectRequest(it.serverId)) }
        assertEquals(
            "suspended background sockets must not reconnect after grace expiry",
            listOf(1, 1),
            sessions.map { it.transport.connectCount },
        )

        // Return to Foreground: reconnectAllowed restored immediately and every session reconnects cleanly.
        grace.onForeground()
        visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Foreground
        syncPolicy()
        sessions.forEach { it.client.connect(connectRequest(it.serverId)) }
        assertEquals(listOf(2, 2), sessions.map { it.transport.connectCount })
    }

    @Test
    fun returningToForegroundWithin60sCancelsGraceWithZeroDisconnectChurn() {
        val scheduler = VirtualGraceScheduler()
        val sessions = connectedMultiSessionClients("server-a", "server-b")
        val primary = ServerId("server-a")
        var visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Foreground

        lateinit var grace: AndroidBackgroundGraceController
        fun syncPolicy() {
            AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
                clients = sessions.map { it.serverId to it.client },
                primaryServerId = primary,
                visibility = visibility,
                backgroundKeepAliveEnabled = true,
                backgroundConnectionServiceActive = false,
                backgroundGraceActive = grace.graceActive,
            )
        }
        grace =
            AndroidBackgroundGraceController(
                graceMillis = BackgroundRealtimeGraceMillis,
                scheduler = scheduler,
                onGraceExpired = ::syncPolicy,
            )

        // Quick app switch: background for 25s, then return to foreground.
        visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background
        grace.onBackground(foregroundServiceActive = false)
        syncPolicy()
        scheduler.advanceBy(25_000L)
        assertEquals(listOf(0, 0), sessions.map { it.transport.disconnectCount })

        grace.onForeground()
        visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Foreground
        syncPolicy()

        // Advance well past original 60s deadline: cancelled timer never disconnects.
        scheduler.advanceBy(120_000L)
        assertFalse(grace.graceActive)
        assertEquals(listOf(0, 0), sessions.map { it.transport.disconnectCount })
        assertEquals(listOf(1, 1), sessions.map { it.transport.connectCount })
    }

    @Test
    fun staleGraceTimerFromFirstBackgroundCannotPrematurelyDisconnectSecondBackgroundSession() {
        val scheduler = VirtualGraceScheduler(deliverCancelledForFenceTest = true)
        val sessions = connectedMultiSessionClients("server-a")
        val primary = ServerId("server-a")
        var visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Foreground

        lateinit var grace: AndroidBackgroundGraceController
        fun syncPolicy() {
            AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
                clients = sessions.map { it.serverId to it.client },
                primaryServerId = primary,
                visibility = visibility,
                backgroundKeepAliveEnabled = false,
                backgroundConnectionServiceActive = false,
                backgroundGraceActive = grace.graceActive,
            )
        }
        grace =
            AndroidBackgroundGraceController(
                graceMillis = BackgroundRealtimeGraceMillis,
                scheduler = scheduler,
                onGraceExpired = ::syncPolicy,
            )

        // Background #1 for 50s -> return to Foreground -> Background #2.
        visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background
        grace.onBackground(foregroundServiceActive = false)
        syncPolicy()
        scheduler.advanceBy(50_000L)
        assertEquals(0, sessions.single().transport.disconnectCount)

        grace.onForeground()
        visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Foreground
        syncPolicy()

        visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background
        grace.onBackground(foregroundServiceActive = false)
        syncPolicy()

        // Advance 15s (65s after first bg, 15s into second bg): first timer was cancelled AND
        // generation-fenced, so socket MUST still be connected.
        scheduler.advanceBy(15_000L)
        assertTrue(grace.graceActive)
        assertEquals(0, sessions.single().transport.disconnectCount)

        // Still connected at 59_999ms into second bg.
        scheduler.advanceBy(44_999L)
        assertTrue(grace.graceActive)
        assertEquals(0, sessions.single().transport.disconnectCount)

        // Only disconnects after the full 60s of the second background session.
        scheduler.advanceBy(1L)
        assertFalse(grace.graceActive)
        assertEquals(1, sessions.single().transport.disconnectCount)
    }

    @Test
    fun activeFgsStaysConnectedPast60sAndStoppingFgsWhileBackgroundedDisconnectsImmediately() {
        val scheduler = VirtualGraceScheduler()
        val sessions = connectedMultiSessionClients("server-a", "server-b")
        val primary = ServerId("server-a")
        var visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Foreground
        var fgsActive = true

        lateinit var grace: AndroidBackgroundGraceController
        fun syncPolicy() {
            AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
                clients = sessions.map { it.serverId to it.client },
                primaryServerId = primary,
                visibility = visibility,
                backgroundKeepAliveEnabled = false, // Even if legacy flag is false, active FGS keeps primary up
                backgroundConnectionServiceActive = fgsActive,
                backgroundGraceActive = grace.graceActive,
            )
        }
        grace =
            AndroidBackgroundGraceController(
                graceMillis = BackgroundRealtimeGraceMillis,
                scheduler = scheduler,
                onGraceExpired = ::syncPolicy,
            )

        visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background
        grace.onBackground(foregroundServiceActive = fgsActive)
        syncPolicy()

        assertFalse(grace.graceActive)
        assertEquals(mapOf("server-a" to 0, "server-b" to 1), sessions.associate { it.serverId.value to it.transport.disconnectCount })

        // Primary stays connected well past 60s while FGS is active.
        scheduler.advanceBy(300_000L)
        assertEquals(0, sessions.first().transport.disconnectCount)

        // FGS stops while still backgrounded -> primary disconnects immediately.
        fgsActive = false
        grace.onForegroundServiceActiveChanged(false)
        syncPolicy()
        assertEquals(1, sessions.first().transport.disconnectCount)
    }

    @Test
    fun fgsActivatingDuringGraceCancelsGraceSoStoppingFgsDisconnectsImmediately() {
        val scheduler = VirtualGraceScheduler()
        val sessions = connectedMultiSessionClients("server-a")
        val primary = ServerId("server-a")
        var visibility = AndroidAppScopeRealtimeOwner.AppVisibility.Background
        var fgsActive = false

        lateinit var grace: AndroidBackgroundGraceController
        fun syncPolicy() {
            AndroidAppScopeRealtimeOwner.applyMultiSessionReconnectPolicy(
                clients = sessions.map { it.serverId to it.client },
                primaryServerId = primary,
                visibility = visibility,
                backgroundKeepAliveEnabled = false,
                backgroundConnectionServiceActive = fgsActive,
                backgroundGraceActive = grace.graceActive,
            )
        }
        grace =
            AndroidBackgroundGraceController(
                graceMillis = BackgroundRealtimeGraceMillis,
                scheduler = scheduler,
                onGraceExpired = ::syncPolicy,
            )

        // App leaves foreground before async IO starts FGS -> grace protects socket transiently.
        grace.onBackground(foregroundServiceActive = false)
        syncPolicy()
        assertTrue(grace.graceActive)

        // 5s later FGS starts -> cancels grace; socket stays connected under FGS.
        scheduler.advanceBy(5_000L)
        fgsActive = true
        grace.onForegroundServiceActiveChanged(true)
        syncPolicy()
        assertFalse(grace.graceActive)
        assertEquals(0, sessions.single().transport.disconnectCount)

        // 20s later (still < 60s!) FGS stops -> disconnects immediately because grace was cancelled.
        scheduler.advanceBy(20_000L)
        fgsActive = false
        grace.onForegroundServiceActiveChanged(false)
        syncPolicy()
        assertEquals(1, sessions.single().transport.disconnectCount)
    }

    private class MultiSessionClient(
        val serverId: ServerId,
        val transport: OwnerPolicyFakeTransport,
        val client: SocketIoRealtimeClient
    )

    private fun connectRequest(serverId: ServerId): RealtimeConnectRequest =
        RealtimeConnectRequest(auth = RealtimeAuth(token = "access", serverId = serverId))

    private fun connectedMultiSessionClients(vararg serverIds: String): List<MultiSessionClient> =
        serverIds.map { id ->
            val transport = OwnerPolicyFakeTransport()
            val client = SocketIoRealtimeClient(transport)
            client.connect(connectRequest(ServerId(id)))
            MultiSessionClient(ServerId(id), transport, client)
        }

    @Test
    fun apiEnvironmentChangeDisposesAppScopeRealtimeRuntime() {
        assertTrue(AndroidAppScopeRealtimeOwner.shouldDisposeRuntimeForSessionEnd("api_environment_changed"))
        assertFalse(AndroidAppScopeRealtimeOwner.shouldDisposeRuntimeForSessionEnd("logout"))
        assertFalse(AndroidAppScopeRealtimeOwner.shouldDisposeRuntimeForSessionEnd("server_switch"))
    }

    @Test
    fun silentTokenAndConnectionFamilyRotationKeepsSameProcessBinding() {
        val before =
            AndroidAppScopeRealtimeOwner.MultiSessionIdentity(
                environmentId = "https://api.raft.build/api",
                socketUrl = "https://api.raft.build",
                principalId = "user-1",
                authGeneration = 3L,
                connectionFamilyId = "proc:family:1",
                accessToken = "token-old",
            )
        val afterSilentRefresh =
            before.copy(
                authGeneration = 4L,
                connectionFamilyId = "proc:family:2",
                accessToken = "token-new",
            )

        assertTrue(
            "silent token refresh rotates authGeneration, connectionFamilyId, and accessToken on the same binding",
            before.sameBindingAs(afterSilentRefresh),
        )
        assertFalse(before.sameBindingAs(before.copy(principalId = "user-2")))
        assertFalse(before.sameBindingAs(before.copy(environmentId = "https://staging.raft.build/api")))
        assertFalse(before.sameBindingAs(before.copy(socketUrl = "https://staging.raft.build")))
    }

    private fun message(
        channelId: String? = null,
        threadChannelId: String? = null,
        parentMessageId: String? = null
    ): Message =
        Message(
            id = MessageId("message-1"),
            threadId = ThreadId(threadChannelId ?: channelId ?: "thread-1"),
            channelId = channelId?.let(::ChannelId),
            threadChannelId = threadChannelId?.let(::ChannelId),
            author =
                MemberProfile(
                    id = MemberId("member-2"),
                    displayName = "Ada",
                    handle = "ada",
                    kind = MemberKind.Human
                ),
            timestampLabel = "now",
            body = "Hello",
            parentMessageId = parentMessageId?.let(::MessageId)
        )

    private class VirtualGraceScheduler(
        private val deliverCancelledForFenceTest: Boolean = false,
    ) : AndroidRealtimeReleaseScheduler {
        private class Entry(
            val dueAtMillis: Long,
            val block: () -> Unit,
            var cancelled: Boolean = false,
        )

        private var nowMillis = 0L
        private val entries = mutableListOf<Entry>()

        override fun schedule(delayMillis: Long, block: () -> Unit): AndroidRealtimePendingRelease {
            val entry = Entry(dueAtMillis = nowMillis + delayMillis, block = block)
            entries += entry
            return AndroidRealtimePendingRelease { entry.cancelled = true }
        }

        fun advanceBy(deltaMillis: Long) {
            nowMillis += deltaMillis
            while (true) {
                val next =
                    entries
                        .filter { it.dueAtMillis <= nowMillis }
                        .minByOrNull { it.dueAtMillis }
                        ?: break
                entries.remove(next)
                if (!next.cancelled || deliverCancelledForFenceTest) {
                    next.block()
                }
            }
        }
    }

    private class OwnerPolicyFakeTransport : RealtimeSocketTransport {
        var connectCount = 0
            private set
        var disconnectCount = 0
            private set

        override fun <T> linearize(block: () -> T): T = block()

        override fun connect(auth: Map<String, String>, context: RealtimeSocketConnectionContext) {
            connectCount += 1
        }

        override fun disconnect() {
            disconnectCount += 1
        }

        override fun emit(eventName: String, payload: Map<String, Any>) = Unit

        override fun on(
            eventName: String,
            listener: (RealtimeSocketConnectionContext, Any?) -> Unit,
        ): RealtimeSubscription = RealtimeSubscription {}
    }
}
