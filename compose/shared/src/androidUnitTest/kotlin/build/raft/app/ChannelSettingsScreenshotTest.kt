package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.IM_BRIDGE_PROVIDER_SLACK
import build.raft.app.data.ImBridgeChannelProvider
import build.raft.app.data.ImBridgeChannelState
import build.raft.app.data.ImBridgeLink
import build.raft.app.data.ImBridgeLinkStatus
import build.raft.app.data.ImBridgeRemoteConversation
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.RaftLongMessageCollapseConversationPreference
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.model.AgentStatus
import build.raft.app.model.ChannelActivityNotificationPreference
import build.raft.app.model.ChannelCapabilities
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftLongMessageCollapseConversationSetting
import kotlin.test.Test
import kotlinx.coroutines.flow.flowOf
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The channel details on a phone (web ChannelDetailsSurface, raft-design channel.md), light and
 * dark, as a manager of a public channel visible to visitors who may stop its agents: Back and
 * Details, the identity with Edit and its description folded after three lines, the members card
 * (summary, agent activity lights, the add tile), Channel settings (Public with Make private,
 * Visible to visitors, Slack connected), Your preferences (the sidebar section under its title,
 * Collapse long messages) and the actions as risk rows. Fixed fixture data, no network faces. Reports land in
 * `build/reports/home-screenshots/` (uploaded by CI as `shared-home-screenshots`); verify / record
 * as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h2000dp-xxhdpi")
class ChannelSettingsScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun channelSettingsLight() = capture("channel.settings", RaftAppAppearance.Light)

    @Test
    fun channelSettingsDark() = capture("channel.settings.dark", RaftAppAppearance.Dark)

    /**
     * A tablet's full-width details: rows 32rem wide or wider put their select at the row's end
     * (forms.md, raft-design #1204), as wide as its longest option (raft-ui 0.95.1 `SelectTrigger
     * fit`, 11rem to 20rem), so the row's end doesn't move with the chosen section.
     */
    @Test
    @Config(qualifiers = "w700dp-h1600dp-mdpi")
    fun channelSettingsWideLight() = capture("channel.settings.wide", RaftAppAppearance.Light)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) { ChannelSettingsVisualContent() }
        }
}

private val triage =
    HomeChannelRow(
        threadId = ThreadId("triage"),
        channelId = ChannelId("triage"),
        channelType = "channel",
        name = "triage",
        subtitle = "Intake for bugs AND small feature requests. One top-level message per item, details in the thread.",
        memberCount = 22,
        activityNotificationPreference = ChannelActivityNotificationPreference(activityMuteSupported = true),
        guestVisible = true,
        channelCapabilities =
            ChannelCapabilities(
                editChannelMetadata = true,
                changeChannelVisibility = true,
                archiveChannels = true,
                deleteChannels = true,
                federateChannels = true,
            ),
    )

private val memberNames =
    listOf(
        "Artin", "Jiacheng", "Lin Zhou", "Mia", "Volta", "Lagoon", "Friday", "Echo", "Kirby", "Sindre", "Ada",
        "Grace", "Linus", "Ken", "Rob", "Bjarne", "Guido", "Yukihiro", "Margaret", "Barbara", "Edsger", "Donald",
    )

private val triageMembers =
    SharedServerChannelMembersSlice(
        channelId = "triage",
        members =
            memberNames.mapIndexed { index, name ->
                MemberProfile(
                    id = MemberId("member-$index"),
                    displayName = name,
                    handle = name.lowercase().replace(" ", ""),
                    kind = if (index % 3 == 2) MemberKind.Agent else MemberKind.Human,
                )
            },
        canAddMembers = true,
        canAddMembersKnown = true,
        status = SharedServerMembersLoadStatus.Loaded,
    )

/** Agents' live activity lights (web AgentActivityDot): working, online, offline in turn. */
private val visualAgentStatusResolver: RaftAgentStatusResolver = { memberId ->
    val index = memberId?.removePrefix("member-")?.toIntOrNull() ?: 0
    val (status, color) =
        when ((index / 3) % 3) {
            0 -> AgentStatus.Working to RaftColor.BrandYellow
            1 -> AgentStatus.Online to RaftColor.AccentLime
            else -> AgentStatus.Offline to RaftColor.PresenceOffline
        }
    flowOf(RaftAgentStatusIndicatorState(status = status, color = color, label = status.name, external = false))
}

@Composable
internal fun ChannelSettingsVisualContent() {
    ChannelSettingsScaffold(refreshing = false, onBack = {}) {
        ChannelSettingsContent(
            model =
                ChannelSettingsUiModel(
                    channel = triage,
                    memberSlice = triageMembers,
                    pinned = true,
                    muted = false,
                    permissions = channelSettingsPermissions(triage, canManage = true),
                    writeActionsEnabled = true,
                    canStopAllAgents = true,
                    imBridge =
                        ChannelImBridgeRowUiState(
                            readable = true,
                            loadState =
                                ChannelImBridgeLoadState.Ready(
                                    ImBridgeChannelState(
                                        channelId = "triage",
                                        canManage = true,
                                        link =
                                            ImBridgeLink(
                                                provider = IM_BRIDGE_PROVIDER_SLACK,
                                                raftChannelId = "triage",
                                                remoteConversation = ImBridgeRemoteConversation(id = "C1", name = "triage"),
                                                status = ImBridgeLinkStatus.Syncing,
                                                reason = null,
                                                bindingId = "00000000-0000-4000-8000-000000000001",
                                                bindingEpoch = 1L,
                                            ),
                                        providers =
                                            listOf(
                                                ImBridgeChannelProvider(
                                                    id = IM_BRIDGE_PROVIDER_SLACK,
                                                    displayName = "Slack",
                                                    usable = true,
                                                    accountName = "Botiverse",
                                                ),
                                            ),
                                    )
                                ),
                        ),
                    // Move to section (web parity): #triage is pinned.
                    section = ChannelSectionPlacement(customSections = emptyList(), pinned = true, placementSectionId = null),
                    serverName = "Botiverse",
                ),
            longMessageCollapseSetting =
                RaftLongMessageCollapseConversationSetting(
                    preference = RaftLongMessageCollapseConversationPreference(globalEnabled = false, channelOverride = null),
                    available = true,
                    onSetEnabled = {},
                ),
            agentStatusResolver = visualAgentStatusResolver,
            callbacks = ChannelSettingsCallbacks(),
        )
    }
}
