@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.members

import build.raft.app.data.AGENT_PROFILE_V2_FEATURE_FLAG_KEY
import build.raft.app.data.AgentAppLoginItem
import build.raft.app.data.AgentAppLoginLoadState
import build.raft.app.data.AgentAppLoginSnapshot
import build.raft.app.data.AgentAppLoginType
import build.raft.app.data.AgentChannelSummary
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentDmSummary
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.AgentSkillGroup
import build.raft.app.data.AgentSkillPathGroup
import build.raft.app.data.AgentSkillSummary
import build.raft.app.data.AgentSkillsSnapshot
import build.raft.app.data.AgentSkillsState
import build.raft.app.data.AgentUsageAgentEntry
import build.raft.app.data.AgentUsageResponse
import build.raft.app.data.AgentUsageRow
import build.raft.app.data.CLAUDE_OAUTH_APPS_WINDOW_LABEL
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.RuntimeAccountUsageAccount
import build.raft.app.data.RuntimeAccountUsageHealth
import build.raft.app.data.RuntimeAccountUsageSnapshot
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.members.profilev2.AgentProfileV2Access
import build.raft.app.members.profilev2.AgentProfileV2HeaderControls
import build.raft.app.members.profilev2.agentProfileV2HeaderControls
import build.raft.app.members.profilev2.AgentProfileV2AccountUsage
import build.raft.app.members.profilev2.AgentProfileV2ExpandingRow
import build.raft.app.members.profilev2.AgentProfileV2Page
import build.raft.app.members.profilev2.agentProfileV2AccountUsageWarns
import build.raft.app.members.profilev2.agentProfileV2AppsCount
import build.raft.app.members.profilev2.agentProfileV2ChatCount
import build.raft.app.members.profilev2.agentProfileV2ComputerPlatformName
import build.raft.app.members.profilev2.agentProfileV2ReminderCount
import build.raft.app.members.profilev2.agentProfileV2SkillsCount
import build.raft.app.members.profilev2.agentProfileV2TokenUsage7dValue
import build.raft.app.members.profilev2.initialAgentProfileV2Page
import build.raft.app.members.profilev2.parseAgentProfileV2ExpandingRow
import build.raft.app.members.profilev2.resolveAgentProfileV2AccountUsage
import build.raft.app.members.profilev2.resolveAgentProfileV2Flag
import build.raft.app.members.profilev2.runtimeReportsTurnTokens
import build.raft.app.members.profilev2.toLegacyTabOrderKey
import build.raft.app.members.profilev2.toggleAgentProfileV2ExpandingRow
import build.raft.app.members.profilev2.visibleAgentProfileV2Pages
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.MemberDetailAccessMode
import build.raft.app.MemberDetailIdentity
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentProfileV2Test {

    private class FakeFeatureFlagsApi(private val response: HomeNetworkResponse) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse = response
    }

    @Test
    fun agentProfileV2FlagDefaultsOffAndSupportsServerAndDiagnosticsOverrides() = runTest {
        val server = ServerId("srv-1")
        assertEquals("agent_profile_v2", AGENT_PROFILE_V2_FEATURE_FLAG_KEY)
        assertTrue(AGENT_PROFILE_V2_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(AGENT_PROFILE_V2_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(AGENT_PROFILE_V2_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val flags =
            SharedServerFeatureFlags(
                FakeFeatureFlagsApi(
                    HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"evaluations":[{"key":"$AGENT_PROFILE_V2_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                    )
                )
            )
        assertFalse(flags.isAgentProfileV2Enabled(null))
        assertFalse(flags.isAgentProfileV2Enabled(server), "unresolved defaults OFF")
        flags.prefetch(server)
        assertTrue(flags.isAgentProfileV2Enabled(server))
        assertFalse(flags.isAgentProfileV2Enabled(ServerId("srv-2")), "other server stays OFF")

        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { 1000L },
                readStateController = ReadStateV1DiagnosticOverrideController(nowMillis = { 1000L }),
            )
        assertTrue(AGENT_PROFILE_V2_FEATURE_FLAG_KEY in registry.supportedKeys)

        // Without entitlement, overrides are ignored (fail-closed to server effective).
        registry.setMode(AGENT_PROFILE_V2_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertFalse(resolveAgentProfileV2Flag(flags, registry, "srv-2"))

        registry.configureEntitlement(true)
        registry.setMode(AGENT_PROFILE_V2_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(resolveAgentProfileV2Flag(flags, registry, server.value))

        registry.setMode(AGENT_PROFILE_V2_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertTrue(resolveAgentProfileV2Flag(flags, registry, "srv-2"))

        registry.setMode(AGENT_PROFILE_V2_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server)
        assertTrue(resolveAgentProfileV2Flag(flags, registry, server.value))
        assertFalse(resolveAgentProfileV2Flag(flags, registry, "srv-2"))
    }

    @Test
    fun visiblePagesMatchViewerRightsAcrossAllAgentTypes() {
        val fullManager =
            visibleAgentProfileV2Pages(
                AgentProfileV2Access(canViewPrivate = true, bounded = false, appManaged = false, archived = false)
            )
        assertEquals(AgentProfileV2Page.entries.toSet(), fullManager)

        val nonCreatorMember =
            visibleAgentProfileV2Pages(
                AgentProfileV2Access(canViewPrivate = false, bounded = false, appManaged = false, archived = false)
            )
        assertEquals(setOf(AgentProfileV2Page.Runtime), nonCreatorMember)

        val boundedRemote =
            visibleAgentProfileV2Pages(
                AgentProfileV2Access(canViewPrivate = false, bounded = true, appManaged = false, archived = false)
            )
        assertEquals(emptySet(), boundedRemote)

        val appManaged =
            visibleAgentProfileV2Pages(
                AgentProfileV2Access(canViewPrivate = true, bounded = false, appManaged = true, archived = false)
            )
        assertEquals(emptySet(), appManaged)

        val archivedPrivate =
            visibleAgentProfileV2Pages(
                AgentProfileV2Access(canViewPrivate = true, bounded = false, appManaged = false, archived = true)
            )
        assertEquals(setOf(AgentProfileV2Page.Workspace), archivedPrivate)

        val archivedPublic =
            visibleAgentProfileV2Pages(
                AgentProfileV2Access(canViewPrivate = false, bounded = false, appManaged = false, archived = true)
            )
        assertEquals(emptySet(), archivedPublic)
    }

    @Test
    fun initialPageRoutingAndLegacyKeysRespectVisibility() {
        val allPages = AgentProfileV2Page.entries.toSet()
        assertNull(initialAgentProfileV2Page(null, allPages))
        assertNull(initialAgentProfileV2Page(MembersAgentDetailTab.Profile, allPages))
        assertEquals(AgentProfileV2Page.Activity, initialAgentProfileV2Page(MembersAgentDetailTab.Activity, allPages))
        assertEquals(AgentProfileV2Page.Usage, initialAgentProfileV2Page(MembersAgentDetailTab.Usage, allPages))
        assertEquals(AgentProfileV2Page.Chat, initialAgentProfileV2Page(MembersAgentDetailTab.Chat, allPages))
        assertEquals(AgentProfileV2Page.Reminders, initialAgentProfileV2Page(MembersAgentDetailTab.Reminders, allPages))
        assertEquals(AgentProfileV2Page.Workspace, initialAgentProfileV2Page(MembersAgentDetailTab.Workspace, allPages))
        assertEquals(AgentProfileV2Page.Integrations, initialAgentProfileV2Page(MembersAgentDetailTab.Apps, allPages))

        val runtimeOnly = setOf(AgentProfileV2Page.Runtime)
        assertNull(initialAgentProfileV2Page(MembersAgentDetailTab.Activity, runtimeOnly))
        assertEquals("profile", null.toLegacyTabOrderKey())
        assertEquals("activity", AgentProfileV2Page.Activity.toLegacyTabOrderKey())
        assertEquals("integrations", AgentProfileV2Page.Integrations.toLegacyTabOrderKey())
    }

    @Test
    fun runtimeReportsTurnTokensMatchesSlockCatalog() {
        assertTrue(runtimeReportsTurnTokens("claude"))
        assertTrue(runtimeReportsTurnTokens("codex"))
        assertTrue(runtimeReportsTurnTokens("bottega"))
        assertTrue(runtimeReportsTurnTokens("pi-sdk"))
        assertTrue(runtimeReportsTurnTokens("CLAUDE"))
        assertFalse(runtimeReportsTurnTokens("opencode"))
        assertFalse(runtimeReportsTurnTokens("antigravity"))
        assertFalse(runtimeReportsTurnTokens("grok"))
        assertFalse(runtimeReportsTurnTokens("external"))
        assertFalse(runtimeReportsTurnTokens(null))
    }

    @Test
    fun expandingRowParsingAndSingleOpenToggleWork() {
        assertEquals(AgentProfileV2ExpandingRow.Computer, parseAgentProfileV2ExpandingRow("computer"))
        assertEquals(AgentProfileV2ExpandingRow.Runtime, parseAgentProfileV2ExpandingRow("runtime"))
        assertNull(parseAgentProfileV2ExpandingRow("unknown"))
        assertNull(parseAgentProfileV2ExpandingRow(null))

        assertEquals(AgentProfileV2ExpandingRow.Computer, toggleAgentProfileV2ExpandingRow(null, AgentProfileV2ExpandingRow.Computer))
        assertNull(toggleAgentProfileV2ExpandingRow(AgentProfileV2ExpandingRow.Computer, AgentProfileV2ExpandingRow.Computer))
        assertEquals(AgentProfileV2ExpandingRow.Runtime, toggleAgentProfileV2ExpandingRow(AgentProfileV2ExpandingRow.Computer, AgentProfileV2ExpandingRow.Runtime))
    }

    @Test
    fun computerPlatformNameFormatsKnownPlatformsAndPreservesArch() {
        assertEquals("macOS arm64", agentProfileV2ComputerPlatformName("darwin arm64"))
        assertEquals("Linux x64", agentProfileV2ComputerPlatformName("linux x64"))
        assertEquals("Windows x64", agentProfileV2ComputerPlatformName("win32 x64"))
        assertEquals("macOS", agentProfileV2ComputerPlatformName("Darwin"))
        assertEquals("freebsd arm64", agentProfileV2ComputerPlatformName("freebsd arm64"))
        assertNull(agentProfileV2ComputerPlatformName("   "))
        assertNull(agentProfileV2ComputerPlatformName(null))
    }

    @Test
    fun rowCountsIgnoreSeedsArchivedChannelsAndNonOkSnapshots() {
        val agentId = MemberId("agent-1")
        val detail =
            AgentDetailSnapshot(
                agentId = agentId,
                summary = AgentDetailSummary(id = "agent-1", name = "atlas", machineId = "m-1"),
                channels =
                    listOf(
                        AgentChannelSummary(id = "c1", name = "general"),
                        AgentChannelSummary(id = "c2", name = "old", archivedAt = "2026-01-01T00:00:00Z"),
                    ),
                directMessages = listOf(AgentDmSummary(id = "dm1", peerId = "u1", peerName = "Alice")),
                reminders = listOf(AgentReminderSummary(id = "r1", title = "Check PR")),
                activity = emptyList(),
                skills =
                    AgentSkillsSnapshot(
                        agentId = agentId,
                        state = AgentSkillsState.Ok,
                        groups =
                            listOf(
                                AgentSkillGroup(
                                    title = "Global",
                                    paths =
                                        listOf(
                                            AgentSkillPathGroup(
                                                path = "/skills",
                                                skills =
                                                    listOf(
                                                        AgentSkillSummary("s1", "One"),
                                                        AgentSkillSummary("s2", "Two"),
                                                    ),
                                            )
                                        ),
                                )
                            ),
                    ),
                appLogins =
                    AgentAppLoginSnapshot(
                        agentId = agentId,
                        loadState = AgentAppLoginLoadState.Content,
                        items =
                            listOf(
                                AgentAppLoginItem(id = "g1", type = AgentAppLoginType.Active, clientId = "app-a", clientName = "App A"),
                                AgentAppLoginItem(id = "g2", type = AgentAppLoginType.Active, clientId = "app-a", clientName = "App A"),
                                AgentAppLoginItem(id = "g3", type = AgentAppLoginType.Pending, clientId = "app-b", clientName = "App B"),
                            ),
                    ),
                fromSeed = false,
            )

        assertEquals(2, agentProfileV2ChatCount(detail))
        assertEquals(1, agentProfileV2ReminderCount(detail))
        assertEquals(2, agentProfileV2SkillsCount(detail))
        assertEquals(1, agentProfileV2AppsCount(detail))

        val seeded = detail.copy(fromSeed = true)
        assertNull(agentProfileV2ChatCount(seeded))
        assertNull(agentProfileV2ReminderCount(seeded))
        assertNull(agentProfileV2SkillsCount(seeded))
        assertNull(agentProfileV2AppsCount(seeded))

        val staleSkills = detail.copy(skills = detail.skills.copy(state = AgentSkillsState.Stale))
        assertNull(agentProfileV2SkillsCount(staleSkills))
    }

    @Test
    fun tokenUsage7dFormatsReadyAndZeroAndReturnsNullWhenUnreported() {
        val ready =
            AgentUsageResponse(
                from = "2026-12-04",
                to = "2026-12-17",
                asOf = "2026-12-17T12:00:00Z",
                since = "2026-12-01",
                visibleAgents = 1,
                agents = listOf(AgentUsageAgentEntry(agentId = "a1", since = "2026-12-01", usageReported = true)),
                rows =
                    listOf(
                        AgentUsageRow(
                            day = "2026-12-16",
                            agentId = "a1",
                            runtime = "claude",
                            model = "claude-opus-4-6",
                            inputNew = 1_000_000L,
                            cacheRead = 5_000_000L,
                            cacheWrite = 100_000L,
                            output = 100_000L,
                            reasoningOutput = 0L,
                            turns = 5L,
                        )
                    ),
                context = emptyList(),
            )
        assertEquals(
            "1.2M tokens · 7d",
            agentProfileV2TokenUsage7dValue(ready, "a1", "%1\$s tokens · 7d"),
        )

        val empty = ready.copy(rows = emptyList())
        assertEquals(
            "0 tokens · 7d",
            agentProfileV2TokenUsage7dValue(empty, "a1", "%1\$s tokens · 7d"),
        )

        val unreported =
            ready.copy(
                agents = listOf(AgentUsageAgentEntry(agentId = "a1", since = null, usageReported = false)),
                rows = emptyList(),
            )
        assertNull(agentProfileV2TokenUsage7dValue(unreported, "a1", "%1\$s tokens · 7d"))
    }

    @Test
    fun accountUsageResolvesWarningsExcludesOAuthAppsAndHidesOwnAccount() {
        val normalWindow =
            RuntimeAccountUsageWindow(
                id = "w5h",
                label = "5-hour",
                status = RuntimeAccountUsageWindowStatus.Ok,
                usedRatio = 0.40,
                resetsAt = null,
            )
        val highWindow =
            RuntimeAccountUsageWindow(
                id = "w7d",
                label = "Weekly",
                status = RuntimeAccountUsageWindowStatus.Ok,
                usedRatio = 0.85,
                resetsAt = null,
            )
        val oauthAppsWindow =
            RuntimeAccountUsageWindow(
                id = "woauth",
                label = CLAUDE_OAUTH_APPS_WINDOW_LABEL,
                status = RuntimeAccountUsageWindowStatus.LimitReached,
                usedRatio = 1.0,
                resetsAt = null,
            )

        assertFalse(agentProfileV2AccountUsageWarns(listOf(normalWindow)))
        assertTrue(agentProfileV2AccountUsageWarns(listOf(normalWindow, highWindow)))

        val sharedSnapshot =
            RuntimeAccountUsageSnapshot(
                provider = "claude",
                collectedAt = "2026-12-17T12:00:00Z",
                accounts =
                    listOf(
                        RuntimeAccountUsageAccount(
                            accountKey = "default",
                            planLabel = "Max",
                            identityLabel = "a@b.com",
                            health = RuntimeAccountUsageHealth.Ok,
                            windows = listOf(normalWindow, oauthAppsWindow),
                            agentIds = null,
                        )
                    ),
            )
        val resolved = resolveAgentProfileV2AccountUsage(sharedSnapshot, "agent-1", signedOutOnComputer = false)
        val windowsResult = assertIs<AgentProfileV2AccountUsage.Windows>(resolved)
        assertEquals(listOf(normalWindow), windowsResult.windows)
        assertFalse(windowsResult.warn)

        val ownAccountSnapshot =
            sharedSnapshot.copy(
                accounts = listOf(sharedSnapshot.accounts.first().copy(agentIds = listOf("agent-1")))
            )
        assertEquals(
            AgentProfileV2AccountUsage.None,
            resolveAgentProfileV2AccountUsage(ownAccountSnapshot, "agent-1", signedOutOnComputer = true),
        )
        assertEquals(
            AgentProfileV2AccountUsage.SignedOut,
            resolveAgentProfileV2AccountUsage(null, "agent-1", signedOutOnComputer = true),
        )
    }

    @Test
    fun headerControlsFollowWebAgentRuntimeControls() {
        fun controls(
            canManage: Boolean = true,
            deleted: Boolean = false,
            appManaged: Boolean = false,
            isExternalAgent: Boolean = false,
            online: Boolean? = true,
            computerOffline: Boolean = false,
            stoppedByPerson: Boolean = false,
        ) = agentProfileV2HeaderControls(
            canManage = canManage,
            deleted = deleted,
            appManaged = appManaged,
            isExternalAgent = isExternalAgent,
            online = online,
            computerOffline = computerOffline,
            stoppedByPerson = stoppedByPerson,
        )

        // slock #19555: a running agent offers Stop and Restart / Reset in the head.
        assertEquals(AgentProfileV2HeaderControls(start = false, stop = true, restartReset = true), controls())
        assertEquals(AgentProfileV2HeaderControls(start = true, stop = false, restartReset = true), controls(online = false))
        // Presence not known yet: neither Start nor Stop.
        assertEquals(AgentProfileV2HeaderControls(start = false, stop = false, restartReset = true), controls(online = null))
        // Offline Computer: no Start, no Restart / Reset; Stop only for an agent a person did not stop.
        assertEquals(AgentProfileV2HeaderControls(start = false, stop = true, restartReset = false), controls(online = false, computerOffline = true))
        assertEquals(
            AgentProfileV2HeaderControls(start = false, stop = false, restartReset = false),
            controls(online = false, computerOffline = true, stoppedByPerson = true),
        )
        // An App's identity is the App's to run; external and archived agents and non-managers get none.
        val none = AgentProfileV2HeaderControls(start = false, stop = false, restartReset = false)
        assertEquals(none, controls(appManaged = true))
        assertEquals(none, controls(isExternalAgent = true))
        assertEquals(none, controls(deleted = true))
        assertEquals(none, controls(canManage = false))
        assertFalse(none.startStop)
    }

    @Test
    fun membersListLaunchIgnoresLegacyTabOrderUnderAgentProfileV2() {
        val identity = MemberDetailIdentity(memberId = MemberId("agent-1"), kind = MemberKind.Agent)

        // Normal tap from Members list when user's legacy sidebar-order puts Activity first:
        // pageData keeps agentPanelTabOrder for legacy v1, but does NOT bake Activity into initialAgentTab.
        val listLaunch =
            RaftMembersPayload(
                instanceId = "members",
                agentPanelTabOrder = listOf("activity", "profile", "usage"),
            ).toMemberDetailPageData(identity)!!
                .toRaftMemberDetailPayload()
        assertNull(listLaunch.initialAgentTab)
        assertEquals(listOf("activity", "profile", "usage"), listLaunch.agentPanelTabOrder)

        val legacyRenderTab =
            membersInitialAgentDetailTabForRender(
                expectedKind = MemberKind.Agent,
                explicitInitialTab = listLaunch.initialAgentTab.toMembersAgentDetailTabOrNull(),
                payloadAgentPanelTabOrder = listLaunch.agentPanelTabOrder,
                orderKnown = true,
            )
        assertEquals(MembersAgentDetailTab.Activity, legacyRenderTab)

        // Under agent_profile_v2, normal Members list tap lands on the grouped Profile root page (null).
        assertNull(
            membersResolvedInitialAgentDetailTab(
                allowsPrivateAgentSurfaces = true,
                agentProfileV2Enabled = true,
                explicitInitialTab = listLaunch.initialAgentTab.toMembersAgentDetailTabOrNull(),
                legacyInitialTabForRender = legacyRenderTab,
            )
        )
        // Legacy v1 still opens on the user's ordered first tab.
        assertEquals(
            MembersAgentDetailTab.Activity,
            membersResolvedInitialAgentDetailTab(
                allowsPrivateAgentSurfaces = true,
                agentProfileV2Enabled = false,
                explicitInitialTab = listLaunch.initialAgentTab.toMembersAgentDetailTabOrNull(),
                legacyInitialTabForRender = legacyRenderTab,
            ),
        )

        // Explicit deep link (e.g. Members > Usage) still opens Usage under agent_profile_v2.
        val usageLaunch =
            RaftMembersPayload(
                instanceId = "members",
                initialAgentTab = MembersAgentDetailTab.Usage.serverOrderKey,
                agentPanelTabOrder = listOf("activity", "profile", "usage"),
            ).toMemberDetailPageData(identity)!!
                .toRaftMemberDetailPayload()
        assertEquals("usage", usageLaunch.initialAgentTab)
        assertEquals(
            MembersAgentDetailTab.Usage,
            membersResolvedInitialAgentDetailTab(
                allowsPrivateAgentSurfaces = true,
                agentProfileV2Enabled = true,
                explicitInitialTab = usageLaunch.initialAgentTab.toMembersAgentDetailTabOrNull(),
                legacyInitialTabForRender = legacyRenderTab,
            ),
        )
        // Without private surface access, always pins Profile.
        assertEquals(
            MembersAgentDetailTab.Profile,
            membersResolvedInitialAgentDetailTab(
                allowsPrivateAgentSurfaces = false,
                agentProfileV2Enabled = true,
                explicitInitialTab = MembersAgentDetailTab.Usage,
                legacyInitialTabForRender = legacyRenderTab,
            ),
        )
    }

    @Test
    fun jointChannelRemoteAgentEvaluatesAgentProfileV2AgainstViewerServer() {
        val viewerServer = ServerSummary(id = ServerId("srv-viewer"), name = "Viewer Server")
        val remoteServer = ServerSummary(id = ServerId("srv-remote"), name = "Remote Server")
        val remoteRoute =
            MemberDetailRouteState.Agent(
                server = remoteServer,
                currentUserId = "user-1",
                accessMode = MemberDetailAccessMode.RemoteProfileOnly,
                viewerServer = viewerServer,
            )
        val localRoute =
            MemberDetailRouteState.Agent(
                server = viewerServer,
                currentUserId = "user-1",
                accessMode = MemberDetailAccessMode.LocalFull,
            )

        assertEquals("srv-viewer", agentProfileV2FlagServerId(remoteRoute))
        assertEquals("srv-viewer", agentProfileV2FlagServerId(localRoute))
    }
}
