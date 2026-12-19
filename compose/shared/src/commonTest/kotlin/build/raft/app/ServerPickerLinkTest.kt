package build.raft.app

import build.raft.app.data.SharedWindowNavigationCoordinator
import build.raft.app.shell.RaftOwnLinkRoute
import build.raft.app.shell.RaftServerPickerLinkInbox
import build.raft.app.shell.RaftShellNavigationIntake
import build.raft.app.shell.parseRaftServerPickerLink
import build.raft.app.shell.raftOwnLinkIsNativeIntent
import build.raft.app.shell.raftOwnLinkIsWebPage
import build.raft.app.shell.raftOwnLinkRoute
import build.raft.app.shell.raftOwnLinkShellOpener
import build.raft.app.thread.RaftArtifactLinkInbox
import build.raft.app.thread.RaftExternalInviteLinkInbox
import build.raft.app.thread.RaftMessageLinkInbox
import build.raft.app.thread.RaftServerJoinLinkInbox
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/** `/servers` (the 2026 recap's "Create server") opens the app's own choose-or-create server page. */
class ServerPickerLinkTest {
    private val prod = "https://app.raft.build"
    private val staging = "https://raft-app-staging.botiverse.dev"
    private val noHosts = emptySet<String>()

    @Test
    fun serversIsTheNativeServerPickerButNeverAServerSubpage() {
        for (url in listOf(
            "$prod/servers",
            "$prod/servers/",
            "$prod/servers?embed=raft-settings-v1&shell=host",
            "$prod/servers#x",
        )) {
            assertEquals(RaftOwnLinkRoute.ServerPicker, raftOwnLinkRoute(url, prod, noHosts), url)
            assertTrue(raftOwnLinkIsNativeIntent(url, prod, noHosts), url)
            assertFalse(raftOwnLinkIsWebPage(url, prod, noHosts), url)
        }
        // The Developer environment's own web URL counts; another environment's host does not.
        assertTrue(parseRaftServerPickerLink("$staging/servers", staging, noHosts))
        assertNull(raftOwnLinkRoute("$staging/servers", prod, noHosts))
        // `/servers/<id>/upgrade` is an App Store restricted purchase page: never the picker.
        for (url in listOf(
            "$prod/servers/srv_1/upgrade",
            "$prod/servers/srv_1",
            "$prod/servers%2Fsrv_1%2Fupgrade",
            "$prod/s/hq/servers",
            "$prod/serverss",
        )) {
            assertFalse(parseRaftServerPickerLink(url, prod, noHosts), url)
            assertFalse(raftOwnLinkIsNativeIntent(url, prod, noHosts), url)
        }
    }

    @Test
    fun aTappedServersLinkWaitsForTheShellAndOpensOnce() = runTest {
        val inbox = RaftServerPickerLinkInbox(nowEpochMillis = { 1_000L })
        assertTrue(raftOwnLinkShellOpener(webUrl = { prod }, appHosts = { noHosts }, serverPickerInbox = inbox)("$prod/servers"))
        assertNotNull(inbox.pending.value)

        val intake =
            RaftShellNavigationIntake(
                coordinator = SharedWindowNavigationCoordinator(),
                inbox = RaftMessageLinkInbox(nowEpochMillis = { 1_000L }),
                artifactInbox = RaftArtifactLinkInbox(nowEpochMillis = { 1_000L }),
                externalInviteInbox = RaftExternalInviteLinkInbox(nowEpochMillis = { 1_000L }),
                serverJoinInbox = RaftServerJoinLinkInbox(nowEpochMillis = { 1_000L }),
                serverPickerInbox = inbox,
            )
        val host = FakeShellNavigationIntakeHost()
        host.sessionReady = false
        val job = launch { intake.run(host) }
        try {
            advanceUntilIdle()
            assertTrue(host.openedServerPickerLinks.isEmpty(), "must wait until the session is ready")
            host.sessionReady = true
            intake.wake()
            advanceUntilIdle()
            assertNull(inbox.pending.value)
            assertEquals(1, host.openedServerPickerLinks.size)
        } finally {
            job.cancel()
        }
    }
}
