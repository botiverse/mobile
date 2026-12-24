package build.raft.app.thread

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.assistant.ThreadAssistantOtter
import build.raft.app.assistant.ThreadAssistantPanelConversationMissing
import build.raft.app.assistant.ThreadAssistantPanelSheet
import build.raft.app.assistant.assistantOtterDmOpenRequest
import build.raft.app.base.BridgeModule
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedConversationIdentityProvider
import build.raft.app.settings.buildAppShellThreadPayload
import build.raft.app.shell.RaftChildPage
import build.raft.app.shell.RaftForegroundBannerHandoff
import build.raft.app.shell.RaftForegroundMessageBannerView
import build.raft.app.shell.foregroundBannerMemberServerId
import build.raft.app.shell.withRaftConversationServer
import build.raft.app.shell.withRaftShellStoreScope

// Subtrees of the banner host's content lambda in `SharedThreadRouteContentContent`, moved verbatim
// (dedent only) and called where they were: the route reads like a list of its parts, and its
// method stays under the JVM's size limit. Non-restartable, so each runs whenever the route's
// content does, never skipped on its own.

/**
 * The assistant over this page (web AssistantOtter's phone Drawer): its head, then its DM as the
 * conversation page itself (THREAD_PAGE embedded, without its head). [bannerHandoff] is the
 * route's foreground banner, drawn over the panel while it is open.
 */
@Composable
@NonRestartableComposable
internal fun ThreadRouteAssistantPanel(
    otter: ThreadAssistantOtter,
    bannerHandoff: RaftForegroundBannerHandoff?,
    renderedThread: RaftThreadScreenPayload,
    conversationIdentityProvider: SharedConversationIdentityProvider?,
    bridge: BridgeModule,
    storeScope: RaftShellStoreScope,
) {
    val coverOwner = remember { Any() }
    DisposableEffect(bannerHandoff, coverOwner) {
        onDispose { bannerHandoff?.setWindowCover(coverOwner, false) }
    }
    ThreadAssistantPanelSheet(
        otter,
        // A phone's drawer covers the page: its banner goes over the drawer instead.
        onCoversPageChange = { covers -> bannerHandoff?.setWindowCover(coverOwner, covers) },
        // The page's banner stays over the drawer window for the full time the drawer owns
        // coverage (including its closing slide), avoiding both Frame-1 double-draw and
        // close-frame blank gaps.
        windowOverlay = {
            val handoff = bannerHandoff
            handoff?.banner?.takeIf { handoff.isCoveredByWindow }?.let { banner ->
                RaftForegroundMessageBannerView(
                    banner = banner,
                    topSafeArea = handoff.topSafeArea,
                    serverMembersStore = handoff.serverMembersStore,
                    currentServerId = foregroundBannerMemberServerId(banner, handoff.currentServerId),
                    onClick = { handoff.onClick(banner) },
                    onDismiss = { handoff.onDismiss(banner) },
                )
            }
        },
    ) {
        val dmPageData =
            remember(otter.serverId, otter.dmChannelId) {
                val request = assistantOtterDmOpenRequest(otter.serverId, otter.dmChannelId, conversationIdentityProvider)
                val launch =
                    request
                        ?.let {
                            buildAppShellThreadPayload(
                                conversation = it.conversationIdentity,
                                timeContext = renderedThread.toRaftTimeCapabilities().staticContext(),
                                alignOwnMessagesRight = renderedThread.alignOwnMessagesRight,
                                compactConsecutiveMessages = renderedThread.compactConsecutiveMessages,
                                onWarn = bridge::logWarn
                            )
                        }
                        ?.toWireThreadLaunchPayloadOrNull()
                launch?.let {
                    threadLaunchPageData(it)
                        .withRaftShellStoreScope(RaftShellStoreScope.create(storeScope.shellInstanceId, otter.serverId))
                        .withRaftConversationServer(otter.serverId)
                }
            }
        LaunchedEffect(dmPageData == null) {
            if (dmPageData == null) bridge.logWarn("assistant_panel_dm_unresolved dm=${otter.dmChannelId}")
        }
        if (dmPageData == null) {
            ThreadAssistantPanelConversationMissing(otter.assistantName)
        } else {
            RaftChildPage(
                pageName = THREAD_PAGE,
                pageData = dmPageData,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}
