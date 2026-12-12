package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * slock #18915 for the plain read routes (read, read-all, conversation-read-all, unread,
 * inbox/read-all): a `429 read_mutation_busy` resend goes out only as the person (account and
 * server) the write was first sent as. A switch during the 1..10 s wait stops it, and the last 429
 * is the answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadMutationResendSenderTest {

    @Test
    fun everyReadRouteStopsItsResendAfterAnAccountSwitch() = runTest {
        assertNoResendAfterAccountSwitch("read") { it.markChannelReadToSeq(ServerId("server-1"), ChannelId("channel-1"), 7L) }
        assertNoResendAfterAccountSwitch("read-all") { it.markChannelReadAll(ServerId("server-1"), ChannelId("channel-1")) }
        assertNoResendAfterAccountSwitch("conversation-read-all") { it.markConversationReadAll(ChannelId("channel-1")) }
        assertNoResendAfterAccountSwitch("unread") { it.markChannelUnread(ChannelId("channel-1")) }
        assertNoResendAfterAccountSwitch("inbox/read-all") { it.markInboxReadAll(ServerId("server-1")) }
        assertNoResendAfterAccountSwitch("inbox/read-all with request id") {
            it.markInboxReadAll(ServerId("server-1"), clientRequestId = "0f8fad5b-d9cb-469f-a165-70867728950e")
        }
    }

    private suspend fun assertNoResendAfterAccountSwitch(
        label: String,
        call: suspend (RealReadReceiptRepository) -> DataResult<*>,
    ) {
        val store = InMemoryRaftAuthSessionStore(sampleSession(userId = "user-1"))
        val network = BusyThenOkNetworkClient { store.saveSession(sampleSession(userId = "user-2")) }
        val result = call(RealReadReceiptRepository(sessionStore = store, networkClient = network))
        assertEquals(1, network.sends, "$label: no resend as the new account")
        assertTrue(result is DataResult.Error, "$label: the last 429 is the answer: $result")
    }

    @Test
    fun everyReadRouteStopsItsResendAfterSignOut() = runTest {
        val store = InMemoryRaftAuthSessionStore(sampleSession(userId = "user-1"))
        val network = BusyThenOkNetworkClient { store.clearSession(reason = "test", source = "test") }
        val result = RealReadReceiptRepository(sessionStore = store, networkClient = network)
            .markChannelReadAll(ServerId("server-1"), ChannelId("channel-1"))
        assertEquals(1, network.sends)
        assertTrue(result is DataResult.Error, "$result")
    }

    @Test
    fun theSamePersonIsResentAndSucceeds() = runTest {
        val store = InMemoryRaftAuthSessionStore(sampleSession(userId = "user-1"))
        val network = BusyThenOkNetworkClient { store.saveSession(sampleSession(userId = "user-1")) }
        RealReadReceiptRepository(sessionStore = store, networkClient = network)
            .markChannelUnread(ChannelId("channel-1"))
        assertEquals(2, network.sends, "the same person on the same server is resent")
    }

    @Test
    fun aWriteToTheSelectedServerStopsWhenTheSelectedServerChanged() = runTest {
        val store = InMemoryRaftAuthSessionStore(twoServerSession(selected = "server-1"))
        val network = BusyThenOkNetworkClient { store.saveSession(twoServerSession(selected = "server-2")) }
        val result = RealReadReceiptRepository(sessionStore = store, networkClient = network)
            .markChannelUnread(ChannelId("channel-1"))
        assertEquals(1, network.sends, "unread names no server: a resend would go to server-2")
        assertTrue(result is DataResult.Error, "$result")
    }

    @Test
    fun aWriteNamingItsServerIsStillResentAfterTheSamePersonSelectsAnotherServer() = runTest {
        val store = InMemoryRaftAuthSessionStore(twoServerSession(selected = "server-1"))
        val network = BusyThenOkNetworkClient { store.saveSession(twoServerSession(selected = "server-2")) }
        val result = RealReadReceiptRepository(sessionStore = store, networkClient = network)
            .markChannelReadAll(ServerId("server-1"), ChannelId("channel-1"))
        assertEquals(2, network.sends, "read-all carries server-1 itself")
        assertTrue(result is DataResult.Content, "$result")
    }

    @Test
    fun anOuterGuardStillApplies() = runTest {
        val store = InMemoryRaftAuthSessionStore(sampleSession(userId = "user-1"))
        val network = BusyThenOkNetworkClient {}
        val result =
            withContext(ReadMutationResendGuard { false }) {
                RealReadReceiptRepository(sessionStore = store, networkClient = network)
                    .markChannelReadAll(ServerId("server-1"), ChannelId("channel-1"))
            }
        assertEquals(1, network.sends)
        assertTrue(result is DataResult.Error, "$result")
    }

    @Test
    fun theSenderIsTheAccountAndTheServerItWritesTo() {
        val session = twoServerSession(selected = "server-1")
        val selected = ReadMutationSender.of(session, serverId = null)
        assertEquals(ReadMutationSender("user-1", "server-1", pinnedToSelectedServer = true), selected)
        assertTrue(selected!!.matches(session))
        assertFalse(selected.matches(twoServerSession(selected = "server-2")))
        assertFalse(selected.matches(sampleSession(userId = "user-2")))
        assertFalse(selected.matches(null))

        val named = ReadMutationSender.of(session, serverId = "server-2")!!
        assertTrue(named.matches(twoServerSession(selected = "server-1")))
        assertFalse(named.matches(sampleSession(userId = "user-1")), "server-2 is no longer in the session")

        assertNull(ReadMutationSender.of(null, serverId = "server-1"))
    }

    /** Answers the first send `429 read_mutation_busy` after running [duringFirstSend], then 200. */
    private class BusyThenOkNetworkClient(private val duringFirstSend: suspend () -> Unit) : RaftNetworkClient {
        var sends = 0

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            sends += 1
            if (sends == 1) {
                duringFirstSend()
                return HomeNetworkResponse(
                    code = 429,
                    bodyText = null,
                    errorBodyText = """{"error":"busy","code":"read_mutation_busy","errorCode":"read_mutation_busy","retryAfterSeconds":1}""",
                    responseHeaders = mapOf("Retry-After" to listOf("1")),
                )
            }
            return HomeNetworkResponse(code = 200, bodyText = """{"ok":true,"channelId":"channel-1","seq":7}""")
        }
    }

    private fun twoServerSession(selected: String): StoredAuthSession =
        sampleSession(userId = "user-1", serverId = selected).copy(
            servers = listOf(StoredAuthServer(id = "server-1", name = "One"), StoredAuthServer(id = "server-2", name = "Two")),
        )
}
