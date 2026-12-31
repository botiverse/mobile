package build.raft.app

import build.raft.app.agents.RaftPendingSetupDialogLink
import build.raft.app.agents.RaftSetupDialog
import build.raft.app.agents.RaftSetupDialogLink
import build.raft.app.agents.RaftSetupDialogLinkExecutionHost
import build.raft.app.agents.RaftSetupDialogLinkInbox
import build.raft.app.agents.executeRaftSetupDialogLink
import build.raft.app.agents.parseRaftSetupDialogLink
import build.raft.app.agents.switchToRaftLinkServer
import build.raft.app.data.ScreenError
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SettingsComputersSnapshot
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.SharedAuthErrorCode
import build.raft.app.data.SharedAuthResult
import build.raft.app.data.SharedWindowNavigationCoordinator
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.shell.RaftOwnLinkRoute
import build.raft.app.shell.RaftShellNavigationIntake
import build.raft.app.shell.raftOwnLinkIsWebPage
import build.raft.app.shell.raftOwnLinkRoute
import build.raft.app.shell.raftOwnLinkShellOpener
import build.raft.app.thread.RaftArtifactLinkInbox
import build.raft.app.thread.RaftExternalInviteLinkInbox
import build.raft.app.thread.RaftMessageLinkInbox
import build.raft.app.thread.RaftMessageLinkIngress
import build.raft.app.thread.RaftServerJoinLinkInbox
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * `?dialog=add-computer` / `?dialog=create-agent` links (`botiverse/slock#19569`
 * `SetupDialogLinkIntent.tsx`): the 2026 recap's short-version buttons and any Raft link with them
 * open the native Computers page with Add Computer or Create Agent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SetupDialogLinkTest {
    private val prod = SharedApiEnvironmentStore.Production.webUrl
    private val noHosts = emptySet<String>()

    private fun session(selectedServerId: String = "server-1"): StoredAuthSession {
        val servers =
            listOf(
                StoredAuthServer(id = "server-1", name = "Server", slug = "server", role = "member"),
                StoredAuthServer(id = "server-2", name = "Acme", slug = "acme", role = "admin"),
                StoredAuthServer(id = "server-3", name = "GuestHub", slug = "guesthub", role = "guest"),
            )
        return StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@example.test", displayName = "User"),
            accessToken = "access-token",
            refreshToken = "refresh-token",
            selectedServerId = selectedServerId,
            selectedServerSlug = servers.firstOrNull { it.id == selectedServerId }?.slug,
            servers = servers,
        )
    }

    @Test
    fun parsesBothDialogsUnderAServerPathOnRaftOrigins() {
        assertEquals(
            RaftSetupDialogLink("server", RaftSetupDialog.AddComputer),
            parseRaftSetupDialogLink("$prod/s/server/computers?dialog=add-computer", configuredWebUrl = null, appHosts = noHosts),
        )
        assertEquals(
            RaftSetupDialogLink("server", RaftSetupDialog.CreateAgent),
            parseRaftSetupDialogLink("https://open.raft.build/s/server?x=1&dialog=create-agent#top", configuredWebUrl = null, appHosts = noHosts),
        )
        val rejected =
            listOf(
                "$prod/s/server/computers",
                "$prod/s/server/computers?dialog=send-prompt",
                "$prod/s/server/computers?dialog=Add-Computer",
                "$prod/s/server/computers?dialog=&dialog=add-computer",
                // Web acts on the current server outside /s/; the app needs the server named.
                "$prod/computers?dialog=add-computer",
                "$prod/s/ser%2Fver/computers?dialog=add-computer",
                "https://evil.example/s/server/computers?dialog=add-computer",
                "/s/server/computers?dialog=add-computer",
                "$prod/s/server/computers?dialog=%ZZ",
                "",
            )
        for (url in rejected) {
            assertNull(parseRaftSetupDialogLink(url, configuredWebUrl = null, appHosts = noHosts), "expected null for $url")
        }
    }

    @Test
    fun ownLinkRouteOpenerAndIngressQueueTheLinkForTheShell() {
        val url = "$prod/s/server/computers?dialog=create-agent"
        val route = assertIs<RaftOwnLinkRoute.SetupDialog>(raftOwnLinkRoute(url, configuredWebUrl = prod, appHosts = noHosts))
        assertEquals(RaftSetupDialogLink("server", RaftSetupDialog.CreateAgent), route.link)
        assertFalse(raftOwnLinkIsWebPage(url, webUrl = prod, appHosts = noHosts))

        val inbox = RaftSetupDialogLinkInbox(nowEpochMillis = { 1_000L })
        val opener = raftOwnLinkShellOpener(webUrl = { prod }, appHosts = { noHosts }, setupDialogInbox = inbox)
        assertTrue(opener(url))
        assertEquals(RaftSetupDialog.CreateAgent, assertNotNull(inbox.pending.value).link.dialog)

        RaftSetupDialogLinkInbox.Process.clear()
        try {
            assertTrue(
                RaftMessageLinkIngress.accept("$prod/s/acme/computers?dialog=add-computer", source = "ios_universal_link", configuredWebUrl = prod)
            )
            assertEquals(
                RaftSetupDialogLink("acme", RaftSetupDialog.AddComputer),
                assertNotNull(RaftSetupDialogLinkInbox.Process.pending.value).link,
            )
        } finally {
            RaftSetupDialogLinkInbox.Process.clear()
        }
    }

    @Test
    fun shellIntakeDeliversThePendingLinkOnceTheSessionIsReady() = runTest {
        val inbox = RaftSetupDialogLinkInbox(nowEpochMillis = { 1_000L })
        val intake =
            RaftShellNavigationIntake(
                coordinator = SharedWindowNavigationCoordinator(),
                inbox = RaftMessageLinkInbox(nowEpochMillis = { 1_000L }),
                artifactInbox = RaftArtifactLinkInbox(nowEpochMillis = { 1_000L }),
                externalInviteInbox = RaftExternalInviteLinkInbox(nowEpochMillis = { 1_000L }),
                serverJoinInbox = RaftServerJoinLinkInbox(nowEpochMillis = { 1_000L }),
                sendPromptInbox = RaftSendPromptLinkInbox(nowEpochMillis = { 1_000L }),
                downloadCenterInbox = RaftDownloadCenterLaunchInbox(nowEpochMillis = { 1_000L }),
                dataExportInbox = build.raft.app.settings.RaftDataExportLinkInbox(nowEpochMillis = { 1_000L }),
                agentDmInbox = build.raft.app.agents.RaftAgentDmLinkInbox(nowEpochMillis = { 1_000L }),
                setupDialogInbox = inbox,
            )
        val host = FakeShellNavigationIntakeHost()
        host.sessionReady = false
        val job = launch { intake.run(host) }
        try {
            inbox.submit(RaftSetupDialogLink("server", RaftSetupDialog.AddComputer), "android_view")
            advanceUntilIdle()
            assertTrue(host.openedSetupDialogLinks.isEmpty(), "must wait until the session is ready")
            host.sessionReady = true
            intake.wake()
            advanceUntilIdle()
            assertNull(inbox.pending.value)
            assertEquals(RaftSetupDialog.AddComputer, host.openedSetupDialogLinks.single().link.dialog)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun executeOpensTheDialogForAdminsAndMembersThePageAloneForGuestsAndNotFoundForOtherServers() = runTest {
        // An admin of another server: switch, then Computers with the dialog.
        val admin = FakeSetupDialogHost(session("server-1"))
        executeRaftSetupDialogLink(RaftPendingSetupDialogLink(1L, RaftSetupDialogLink("ACME", RaftSetupDialog.CreateAgent), 1_000L, "tap"), admin)
        assertEquals(listOf("server-2"), admin.switchedServers)
        assertEquals(listOf<Triple<String, RaftSetupDialog?, Boolean>>(Triple("server-2", RaftSetupDialog.CreateAgent, true)), admin.opened)

        // A member (slock #20326): Computers page receives the pending dialog and decides from the machine list.
        val member = FakeSetupDialogHost(session("server-1"))
        executeRaftSetupDialogLink(RaftPendingSetupDialogLink(2L, RaftSetupDialogLink("server", RaftSetupDialog.AddComputer), 1_000L, "tap"), member)
        assertTrue(member.switchedServers.isEmpty())
        assertEquals(listOf<Triple<String, RaftSetupDialog?, Boolean>>(Triple("server-1", RaftSetupDialog.AddComputer, false)), member.opened)

        // A guest: the page alone, no dialog.
        val guest = FakeSetupDialogHost(session("server-3"))
        executeRaftSetupDialogLink(RaftPendingSetupDialogLink(3L, RaftSetupDialogLink("guesthub", RaftSetupDialog.AddComputer), 1_000L, "tap"), guest)
        assertTrue(guest.switchedServers.isEmpty())
        assertEquals(listOf<Triple<String, RaftSetupDialog?, Boolean>>(Triple("server-3", null, false)), guest.opened)

        val stranger = FakeSetupDialogHost(session("server-1"))
        executeRaftSetupDialogLink(RaftPendingSetupDialogLink(4L, RaftSetupDialogLink("elsewhere", RaftSetupDialog.AddComputer), 1_000L, "tap"), stranger)
        assertEquals(1, stranger.serverNotFound)
        assertTrue(stranger.opened.isEmpty())
    }

    /** The setup-blocked shell's switch for an agent-DM link into another server (the recap's "Say hi"). */
    @Test
    fun aLinkServerSwitchSwitchesOnlyToAnotherOfTheAccountsServers() = runTest {
        val host = FakeSetupDialogHost(session("server-1"))
        assertEquals("switched", switchToRaftLinkServer("ACME", host))
        assertEquals(listOf("server-2"), host.switchedServers)
        assertEquals("same_server", switchToRaftLinkServer("acme", host))
        assertEquals("server_not_found", switchToRaftLinkServer("elsewhere", host))
        assertEquals(listOf("server-2"), host.switchedServers)
        assertTrue(host.opened.isEmpty(), "a switch opens no page of its own")
    }

    @Test
    fun computersPageOpensAddAndCreateAgentOnlyOnceLoadedAndAllowed() {
        assertNull(raftComputersOpenAddOnLoad(ScreenLoadState.Loading))
        assertEquals(true, raftComputersOpenAddOnLoad(ScreenLoadState.Content(SettingsComputersSnapshot(emptyList(), canAddComputer = true))))
        assertEquals(false, raftComputersOpenAddOnLoad(ScreenLoadState.Content(SettingsComputersSnapshot(emptyList(), canAddComputer = false))))

        assertNull(raftComputersOpenCreateAgentOnLoad(ScreenLoadState.Loading))
        assertEquals(true, raftComputersOpenCreateAgentOnLoad(ScreenLoadState.Content(SettingsComputersSnapshot(emptyList(), canAddComputer = true))))
        assertEquals(false, raftComputersOpenCreateAgentOnLoad(ScreenLoadState.Content(SettingsComputersSnapshot(emptyList(), canAddComputer = false))))
        val memberComputer =
            build.raft.app.data.SettingsComputerSnapshot(
                id = "m-1",
                name = "Lin Mac",
                daemonVersion = "",
                isComputer = true,
                online = true,
                placementEditor = "attacher",
                canCreateAgents = true,
            )
        assertEquals(
            true,
            raftComputersOpenCreateAgentOnLoad(
                ScreenLoadState.Content(
                    SettingsComputersSnapshot(
                        computers = listOf(memberComputer),
                        canAddComputer = false,
                        serverCanAddComputer = false,
                        canManageServer = false,
                    )
                )
            ),
        )
        assertEquals(
            false,
            raftComputersOpenCreateAgentOnLoad(
                ScreenLoadState.Content(
                    SettingsComputersSnapshot(
                        computers = listOf(memberComputer.copy(canCreateAgents = false)),
                        canAddComputer = true,
                        serverCanAddComputer = true,
                        canManageServer = false,
                    )
                )
            ),
        )
        assertEquals(false, raftComputersOpenCreateAgentOnLoad(ScreenLoadState.Empty(build.raft.app.data.EmptyReason.NoSettingsAvailable)))
        assertEquals(false, raftComputersOpenCreateAgentOnLoad(ScreenLoadState.Error(ScreenError(code = "network", retryable = true))))
        val emptyAdminModel =
            assertIs<RaftComputersListModel.Empty>(
                raftComputersListModel(
                    ScreenLoadState.Content(
                        SettingsComputersSnapshot(
                            computers = emptyList(),
                            canAddComputer = true,
                            canManageServer = true,
                        )
                    )
                )
            )
        assertTrue(emptyAdminModel.canManageServer)
        val emptyMemberModel =
            assertIs<RaftComputersListModel.Empty>(
                raftComputersListModel(
                    ScreenLoadState.Content(
                        SettingsComputersSnapshot(
                            computers = emptyList(),
                            canAddComputer = true,
                            canManageServer = false,
                        )
                    )
                )
            )
        assertFalse(emptyMemberModel.canManageServer)
    }

    private class FakeSetupDialogHost(initial: StoredAuthSession) : RaftSetupDialogLinkExecutionHost {
        private var current: StoredAuthSession = initial
        val switchedServers = mutableListOf<String>()
        val opened = mutableListOf<Triple<String, RaftSetupDialog?, Boolean>>()
        var serverNotFound = 0

        override fun currentSession(): StoredAuthSession = current

        override fun currentSelectedServerId(): String? = current.selectedServerId

        override suspend fun selectServer(targetServerId: String): SharedAuthResult<StoredAuthSession> {
            val server =
                current.servers.firstOrNull { it.id == targetServerId }
                    ?: return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "unknown server")
            current = current.copy(selectedServerId = server.id, selectedServerSlug = server.slug)
            return SharedAuthResult.Success(current)
        }

        override fun onServerSwitched(updatedSession: StoredAuthSession, targetServerId: String) {
            switchedServers += targetServerId
        }

        override fun onServerSwitchFailed(result: SharedAuthResult.Failure, targetServerId: String) = Unit

        override fun onUnauthenticated(targetServerId: String) = Unit

        override fun onDismissServerMenu() = Unit

        override fun openServerNotFound() {
            serverNotFound += 1
        }

        override fun openComputers(targetServerId: String, dialog: RaftSetupDialog?, switchedServer: Boolean) {
            opened += Triple(targetServerId, dialog, switchedServer)
        }

        override fun log(message: String) = Unit
    }
}
