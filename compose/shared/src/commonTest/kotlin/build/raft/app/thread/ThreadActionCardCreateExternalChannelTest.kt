@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.CreateExternalChannelDataSource
import build.raft.app.CreateExternalChannelDraft
import build.raft.app.CreateExternalChannelIntent
import build.raft.app.CreateExternalChannelStore
import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.CreateChannelRequest
import build.raft.app.data.CreateChannelResult
import build.raft.app.data.DataResult
import build.raft.app.data.ExternalInviteAnswer
import build.raft.app.data.ExternalInvitePreview
import build.raft.app.data.ExternalInviteRefusal
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.InviteConnectableServer
import build.raft.app.data.SendExternalInvitesResult
import build.raft.app.data.SentExternalInvite
import build.raft.app.data.ServerConnectOutcome
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ThreadActionCardCreateExternalChannelTest {
    private class StubExternalDelegate : CreateExternalChannelDataSource {
        var freeLimit: Boolean? = false
        var servers: List<InviteConnectableServer>? = emptyList()
        var previewAnswer: DataResult<ExternalInviteAnswer<ExternalInvitePreview>> =
            DataResult.Content(ExternalInviteAnswer.Ok(ExternalInvitePreview(valid = listOf("partner@example.com"))))
        var createAnswer: DataResult<CreateChannelResult> =
            DataResult.Content(
                CreateChannelResult(
                    HomeChannelRow(threadId = ThreadId("ch-ext-1"), channelId = ChannelId("ch-ext-1"), name = "vendors"),
                ),
            )
        val sendAnswers = ArrayDeque<DataResult<ExternalInviteAnswer<SendExternalInvitesResult>>>()
        val createRequests = mutableListOf<CreateChannelRequest>()
        val sendCalls = mutableListOf<Pair<ChannelId, List<String>>>()

        override suspend fun freeLimitReached(): Boolean? = freeLimit

        override suspend fun ownServers(): List<InviteConnectableServer>? = servers

        override suspend fun previewForNewChannel(emails: List<String>) = previewAnswer

        override suspend fun create(request: CreateChannelRequest): DataResult<CreateChannelResult> {
            createRequests += request
            return createAnswer
        }

        override suspend fun send(
            channelId: ChannelId,
            emails: List<String>,
            connectMemberEmails: List<String>,
        ): DataResult<ExternalInviteAnswer<SendExternalInvitesResult>> {
            sendCalls += channelId to emails
            return sendAnswers.removeFirstOrNull()
                ?: DataResult.Content(
                    ExternalInviteAnswer.Ok(
                        SendExternalInvitesResult(sent = listOf(SentExternalInvite("inv-1", emails.first()))),
                    ),
                )
        }

        override suspend fun connect(
            channelId: ChannelId,
            serverIds: List<String>,
        ): DataResult<ExternalInviteAnswer<List<ServerConnectOutcome>>> =
            DataResult.Content(ExternalInviteAnswer.Ok(emptyList()))
    }

    @Test
    fun actionCardExternalDataSourceInjectsActionCardMetadataAndFiresOnChannelCreatedOnceAcrossSendRetries() = runTest {
        val delegate = StubExternalDelegate()
        // First send fails with daily_cap; second retry succeeds. Channel creation & onChannelCreated must run ONCE.
        delegate.sendAnswers.addLast(
            DataResult.Content(ExternalInviteAnswer.Refused(ExternalInviteRefusal(status = 429, code = "daily_cap", error = "cap"))),
        )
        val createdEvents = mutableListOf<Pair<HomeChannelRow, String>>()
        val decorated =
            ThreadActionCardCreateExternalChannelDataSource(
                delegate = delegate,
                messageId = "msg-card-42",
                confirmationVersion = 3,
                onChannelCreated = { row, fallbackName -> createdEvents += row to fallbackName },
            )
        val store = CreateExternalChannelStore(backgroundScope, decorated)
        store.dispatch(CreateExternalChannelIntent.Start)
        store.dispatch(CreateExternalChannelIntent.SetText("partner@example.com"))
        store.dispatch(CreateExternalChannelIntent.Review)
        runCurrent()

        val draft =
            CreateExternalChannelDraft(
                name = "vendors",
                description = "Shared partner channel",
                agentIds = listOf(" ag-1 ", "", "ag-1"),
                userIds = listOf(" u-1 ", "   "),
            )
        store.dispatch(CreateExternalChannelIntent.Commit(draft))
        runCurrent()

        assertEquals(1, delegate.createRequests.size)
        val req = delegate.createRequests.single()
        assertEquals("private", req.visibility)
        assertEquals("msg-card-42", req.actionCardMessageId)
        assertEquals(3, req.actionCardConfirmationVersion)
        assertEquals(listOf("ag-1"), req.agentMemberIds)
        assertEquals(listOf("u-1"), req.userMemberIds)
        assertEquals(1, createdEvents.size)
        assertEquals("ch-ext-1", createdEvents.single().first.channelId.value)
        assertEquals("vendors", createdEvents.single().second)
        assertNotNull(store.state.value.created)

        // Retry send after daily_cap refusal -> channel is NOT recreated and onChannelCreated does NOT re-fire.
        store.dispatch(CreateExternalChannelIntent.Commit(draft))
        runCurrent()
        assertEquals(1, delegate.createRequests.size)
        assertEquals(1, createdEvents.size)
        assertEquals(2, delegate.sendCalls.size)
    }

    @Test
    fun resolveThreadCreateChannelServerMetaPrefersMatchingHomeServerAndFallsBackToSession() {
        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = "u-1", name = "ada", email = "ada@acme.com"),
                accessToken = "tok",
                refreshToken = "refresh",
                selectedServerId = "srv-a",
                servers =
                    listOf(
                        StoredAuthServer(id = "srv-a", name = "Acme A", role = "admin"),
                        StoredAuthServer(id = "srv-b", name = "Acme B", role = "owner"),
                    ),
            )
        val homeServerA =
            ServerSummary(
                id = ServerId("srv-a"),
                name = "Acme A Live",
                role = "owner",
            )

        // Matching home server wins for name/role while email comes from session.
        val matched =
            resolveThreadCreateChannelServerMeta(
                currentServerId = "srv-a",
                homeServer = homeServerA,
                session = session,
            )
        assertEquals("srv-a", matched.serverId)
        assertEquals("Acme A Live", matched.serverName)
        assertEquals("owner", matched.serverRole)
        assertEquals("ada@acme.com", matched.viewerEmail)

        // Mismatched home server falls back to session server for srv-b.
        val fallback =
            resolveThreadCreateChannelServerMeta(
                currentServerId = "srv-b",
                homeServer = homeServerA,
                session = session,
            )
        assertEquals("srv-b", fallback.serverId)
        assertEquals("Acme B", fallback.serverName)
        assertEquals("owner", fallback.serverRole)
        assertEquals("ada@acme.com", fallback.viewerEmail)
    }
}
