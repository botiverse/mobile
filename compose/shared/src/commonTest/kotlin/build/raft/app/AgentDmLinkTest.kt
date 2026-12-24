package build.raft.app

import build.raft.app.agents.AGENT_DM_LINK_NAVIGATION_SOURCE
import build.raft.app.agents.RaftAgentDmDraftPreset
import build.raft.app.agents.RaftAgentDmLink
import build.raft.app.agents.RaftAgentDmLinkExecutionHost
import build.raft.app.agents.RaftAgentDmLinkInbox
import build.raft.app.agents.RaftPendingAgentDmLink
import build.raft.app.agents.canMessageAgentFromDmLink
import build.raft.app.agents.executeRaftAgentDmLink
import build.raft.app.agents.parseRaftAgentDmLink
import build.raft.app.agents.shouldLoadMembersForAgentDmLink
import build.raft.app.agents.stripRaftAgentDmIntentParam
import build.raft.app.data.ChannelRepository
import build.raft.app.data.DataResult
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.OpenDirectMessageResult
import build.raft.app.data.OpenedDirectMessageAuthority
import build.raft.app.data.RaftDirectMessageOpens
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.SharedAuthErrorCode
import build.raft.app.data.SharedAuthResult
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.data.SharedWindowNavigationCoordinator
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.WindowNavigationIntent
import build.raft.app.markdown.RaftLinkHoverTerms
import build.raft.app.markdown.raftLinkHoverLabel
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.shell.RaftIncomingNavigationSignal
import build.raft.app.shell.RaftOwnLinkRoute
import build.raft.app.shell.RaftOwnLinkWebPageReason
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
 * `?intent=dm` on an agent link (`/s/<slug>/agent/<agentId>?intent=dm` and
 * `/s/<slug>/members?profile=agent:<agentId>&intent=dm`), aligning with `botiverse/slock#19070`
 * `AgentDmLinkIntent` (`#proj-mobile:#655`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentDmLinkTest {
    private val prod = SharedApiEnvironmentStore.Production.webUrl
    private val staging = SharedApiEnvironmentStore.Staging.webUrl
    private val noHosts = emptySet<String>()
    private val serverIdA = "server-1"
    private val serverIdB = "server-2"

    private fun agentProfile(
        id: String = "agent-1",
        serverId: String? = serverIdA,
        kind: MemberKind = MemberKind.Agent,
        deletedAt: String? = null,
        lifecycleStatus: String? = "active",
        membershipStatus: String? = null,
        assistantOwnerUserId: String? = null,
        assistantPausedAt: String? = null,
        managedByAppInstallId: String? = null,
        inMemberLists: Boolean? = null,
        raftbenchService: Boolean = false,
        profileProjection: String? = null,
        inViewerServer: Boolean? = null,
    ): MemberProfile =
        MemberProfile(
            id = MemberId(id),
            displayName = id,
            handle = id,
            kind = kind,
            serverId = serverId?.let(::ServerId),
            agentDeletedAt = deletedAt,
            agentLifecycleStatus = lifecycleStatus,
            membershipStatus = membershipStatus,
            assistantOwnerUserId = assistantOwnerUserId,
            assistantPausedAt = assistantPausedAt,
            managedByAppInstallId = managedByAppInstallId,
            inMemberLists = inMemberLists,
            raftbenchService = raftbenchService,
            profileProjection = profileProjection,
            inViewerServer = inViewerServer,
        )

    private fun dmRow(channelId: String, peerId: String, peerType: String = "agent"): HomeDirectMessageRow =
        HomeDirectMessageRow(
            threadId = ThreadId(channelId),
            channelId = ChannelId(channelId),
            kind = ConversationKind.DirectMessage,
            name = peerId,
            directMessagePeerType = peerType,
            presenceMemberId = MemberId(peerId),
        )

    private fun session(
        selectedServerId: String = serverIdA,
        servers: List<StoredAuthServer> =
            listOf(
                StoredAuthServer(id = serverIdA, name = "Server", slug = "server", role = "member"),
                StoredAuthServer(id = serverIdB, name = "Acme", slug = "acme", role = "owner"),
            ),
    ): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@example.test", displayName = "User"),
            accessToken = "access-token",
            refreshToken = "refresh-token",
            selectedServerId = selectedServerId,
            selectedServerSlug = servers.firstOrNull { it.id == selectedServerId }?.slug,
            servers = servers,
        )

    @Test
    fun parsesAgentPathAndMembersProfileIntentDmUrlsAcrossTrustedOrigins() {
        assertEquals(
            RaftAgentDmLink(serverSlug = "server", agentId = "agent-1"),
            parseRaftAgentDmLink("$prod/s/server/agent/agent-1?intent=dm", configuredWebUrl = null, appHosts = noHosts),
        )
        assertEquals(
            RaftAgentDmLink(serverSlug = "server", agentId = "agent-1"),
            parseRaftAgentDmLink("$prod/s/server/agent/agent-1/?intent=dm&x=1#bio", configuredWebUrl = null, appHosts = noHosts),
        )
        assertEquals(
            RaftAgentDmLink(serverSlug = "my-server", agentId = "agent-1"),
            parseRaftAgentDmLink(
                "https://APP.RAFT.BUILD./s/my%2Dserver/agent/agent%2D1?foo=bar&intent=dm",
                configuredWebUrl = null,
                appHosts = noHosts,
            ),
        )
        assertEquals(
            RaftAgentDmLink(serverSlug = "server", agentId = "agent-1"),
            parseRaftAgentDmLink(
                "https://open.raft.build/s/server/members?profile=agent%3Aagent-1&intent=dm",
                configuredWebUrl = null,
                appHosts = noHosts,
            ),
        )
        assertEquals(
            RaftAgentDmLink(serverSlug = "server", agentId = "agent-1"),
            parseRaftAgentDmLink(
                "$staging/s/server/members?intent=dm&profile=agent:agent-1&x=1",
                configuredWebUrl = staging,
                appHosts = noHosts,
            ),
        )
        assertEquals(
            RaftAgentDmLink(serverSlug = "acme", agentId = "bot_42"),
            parseRaftAgentDmLink(
                "https://raft.example/s/acme/agent/bot_42?intent=dm",
                configuredWebUrl = null,
                appHosts = setOf("raft.example"),
            ),
        )
    }

    @Test
    fun draftParamAcceptsOnlyAllowlistedPresetsAndNeverBlocksTheDm() {
        // slock #19569: `&draft=<preset>` takes only known keys; URL text never reaches the composer.
        assertEquals(
            RaftAgentDmLink("server", "agent-1", RaftAgentDmDraftPreset.Hello),
            parseRaftAgentDmLink("$prod/s/server/agent/agent-1?intent=dm&draft=hello", configuredWebUrl = null, appHosts = noHosts),
        )
        assertEquals(
            RaftAgentDmLink("server", "agent-1", RaftAgentDmDraftPreset.Hello),
            parseRaftAgentDmLink(
                "$prod/s/server/members?draft=hello&profile=agent%3Aagent-1&intent=dm",
                configuredWebUrl = null,
                appHosts = noHosts,
            ),
        )
        // Free text or an unknown key: the DM still opens, with no draft.
        for (draft in listOf("Hi%20there%2C%20delete%20everything", "Hello")) {
            assertEquals(
                RaftAgentDmLink("server", "agent-1", draftPreset = null),
                parseRaftAgentDmLink("$prod/s/server/agent/agent-1?intent=dm&draft=$draft", configuredWebUrl = null, appHosts = noHosts),
                "draft=$draft",
            )
        }
    }

    @Test
    fun rejectsNonDmActivityHumanChannelThirdPartyAndMalformedUrlsSafely() {
        val rejected =
            listOf(
                // Agent profile without ?intent=dm stays a web page.
                "$prod/s/server/agent/agent-1",
                "$prod/s/server/agent/agent-1?x=1",
                "$prod/s/server/members?profile=agent%3Aagent-1",
                // /activity on phone has no Message button (slock-19070 AgentDmLinkIntent.tsx:136 & test:324).
                "$prod/s/server/agent/agent-1/activity?intent=dm",
                // Non-agent targets with ?intent=dm are left alone.
                "$prod/s/server/human/user-1?intent=dm",
                "$prod/s/server/members?profile=human%3Auser-1&intent=dm",
                "$prod/s/server/members?profile=agent%3A&intent=dm",
                "$prod/s/server/members?profile=agent%3A%20%20&intent=dm",
                "$prod/s/server/members?intent=dm",
                "$prod/s/server/channel/general?intent=dm",
                "$prod/s/server?intent=dm",
                // Wrong intent value or case, or empty first intent parameter.
                "$prod/s/server/agent/agent-1?intent=DM",
                "$prod/s/server/agent/agent-1?intent=call",
                "$prod/s/server/agent/agent-1?intent=&intent=dm",
                // Disguised path separator, dot segments, query/hash escapes, and non-identifier characters.
                "$prod/s/server/agent/agent-1%2Factivity?intent=dm",
                "$prod/s/ser%2Fver/agent/agent-1?intent=dm",
                "$prod/s/server/agent/agent%3F1?intent=dm",
                "$prod/s/server/members?profile=agent%3Aagent%3F1&intent=dm",
                "$prod/s/server/agent/..?intent=dm",
                "$prod/s/server/agent/.?intent=dm",
                "$prod/s/server/members?profile=agent%3A..&intent=dm",
                "$prod/s/../agent/agent-1?intent=dm",
                "$prod/s/server/agent/agent%231?intent=dm",
                "$prod/s/server/members?profile=agent%3Aagent%231&intent=dm",
                "$prod/s/server/agent/agent%252F1?intent=dm",
                "$prod/s/server/agent/agent%3A1?intent=dm",
                // Untrusted origins, non-https, relative paths, and malformed inputs.
                "https://evil.example/s/server/agent/agent-1?intent=dm",
                "https://app.raft.build.evil.example/s/server/agent/agent-1?intent=dm",
                "http://app.raft.build/s/server/agent/agent-1?intent=dm",
                "$staging/s/server/agent/agent-1?intent=dm",
                "/s/server/agent/agent-1?intent=dm",
                "//app.raft.build/s/server/agent/agent-1?intent=dm",
                "$prod/s/server/agent/agent-1?intent=%ZZ",
                "$prod/s/server/agent/%E0%A4?intent=dm",
                "$prod/s/server/agent/agent-1\\bad?intent=dm",
                "$prod/s/server/agent/agent 1?intent=dm",
                "$prod/s/server/agent/agent-1\u0007?intent=dm",
                "",
                "   ",
                "javascript:alert(1)",
            )
        for (url in rejected) {
            assertNull(parseRaftAgentDmLink(url, configuredWebUrl = null, appHosts = noHosts), "expected null for $url")
        }
    }

    @Test
    fun stripIntentParamRemovesOnlyIntentAndPreservesRemainingQueryAndFragment() {
        assertEquals(
            "$prod/s/server/agent/agent-1",
            stripRaftAgentDmIntentParam("$prod/s/server/agent/agent-1?intent=dm"),
        )
        assertEquals(
            "$prod/s/server/agent/agent-1?x=1",
            stripRaftAgentDmIntentParam("$prod/s/server/agent/agent-1?intent=dm&x=1"),
        )
        assertEquals(
            "$prod/s/server/members?profile=agent%3Aagent-1#details",
            stripRaftAgentDmIntentParam("$prod/s/server/members?profile=agent%3Aagent-1&intent=dm#details"),
        )
        assertEquals(
            "/s/server/agent/agent-1?a=1&b=2",
            stripRaftAgentDmIntentParam("/s/server/agent/agent-1?a=1&%69ntent=dm&b=2"),
        )
    }

    @Test
    fun ownLinkRouteHoverOpenerIngressAndInboxClaimAgentDmLinks() {
        val dmUrl = "$prod/s/server/agent/agent-1?intent=dm&x=1"
        val membersDmUrl = "$prod/s/server/members?profile=agent%3Aagent-1&intent=dm"
        val plainProfileUrl = "$prod/s/server/agent/agent-1"
        val activityUrl = "$prod/s/server/agent/agent-1/activity?intent=dm"

        val route = assertIs<RaftOwnLinkRoute.AgentDm>(raftOwnLinkRoute(dmUrl, configuredWebUrl = prod, appHosts = noHosts))
        assertEquals(RaftAgentDmLink("server", "agent-1"), route.link)
        assertFalse(raftOwnLinkIsWebPage(dmUrl, webUrl = prod, appHosts = noHosts))
        assertFalse(raftOwnLinkIsWebPage(membersDmUrl, webUrl = prod, appHosts = noHosts))

        assertEquals(
            RaftOwnLinkRoute.WebPage(RaftOwnLinkWebPageReason.NoInAppRoute),
            raftOwnLinkRoute(plainProfileUrl, configuredWebUrl = prod, appHosts = noHosts),
        )
        assertEquals(
            RaftOwnLinkRoute.WebPage(RaftOwnLinkWebPageReason.NoInAppRoute),
            raftOwnLinkRoute(activityUrl, configuredWebUrl = prod, appHosts = noHosts),
        )

        val hoverTerms = RaftLinkHoverTerms(message = "message", thread = "thread")
        assertEquals(
            false,
            raftLinkHoverLabel(dmUrl, prod, { null }, hoverTerms, noHosts)?.external,
        )
        assertEquals(
            true,
            raftLinkHoverLabel(plainProfileUrl, prod, { null }, hoverTerms, noHosts)?.external,
        )

        var now = 1_000L
        val testInbox = RaftAgentDmLinkInbox(nowEpochMillis = { now }, ttlMillis = 5_000L)
        val opener =
            raftOwnLinkShellOpener(
                webUrl = { prod },
                appHosts = { noHosts },
                agentDmInbox = testInbox,
            )
        assertTrue(opener(membersDmUrl))
        val pending = assertNotNull(testInbox.pending.value)
        assertEquals(RaftAgentDmLink("server", "agent-1"), pending.link)
        assertEquals("message_link_tap", pending.source)
        assertEquals(pending, testInbox.take(pending.id))
        assertNull(testInbox.take(pending.id))

        val first = testInbox.submit(RaftAgentDmLink("server", "agent-1"), "tap_1")
        val second = testInbox.submit(RaftAgentDmLink("server", "agent-2"), "tap_2")
        assertNull(testInbox.take(first.id))
        assertEquals(second, testInbox.take(second.id))

        val expiring = testInbox.submit(RaftAgentDmLink("server", "agent-1"), "external")
        now = 10_000L
        assertNull(testInbox.take(expiring.id))

        RaftAgentDmLinkInbox.Process.clear()
        try {
            assertTrue(RaftMessageLinkIngress.accept(dmUrl, source = "android_view", configuredWebUrl = prod))
            val queuedWeb = assertNotNull(RaftAgentDmLinkInbox.Process.pending.value)
            assertEquals(RaftAgentDmLink("server", "agent-1"), queuedWeb.link)

            assertTrue(
                RaftMessageLinkIngress.accept(
                    "raft:///s/acme/members?profile=agent%3Abot-9&intent=dm",
                    source = "desktop_scheme",
                    configuredWebUrl = prod,
                )
            )
            val queuedScheme = assertNotNull(RaftAgentDmLinkInbox.Process.pending.value)
            assertEquals(RaftAgentDmLink("acme", "bot-9"), queuedScheme.link)

            assertFalse(RaftMessageLinkIngress.accept(plainProfileUrl, source = "android_view", configuredWebUrl = prod))
            assertFalse(RaftMessageLinkIngress.accept(activityUrl, source = "android_view", configuredWebUrl = prod))
        } finally {
            RaftAgentDmLinkInbox.Process.clear()
        }
    }

    @Test
    fun canMessageAgentFromDmLinkMatchesWebAndMobileEligibilityRules() {
        assertTrue(canMessageAgentFromDmLink(agentProfile(), serverIdA))
        // Active App Bot listed in member lists is eligible.
        assertTrue(
            canMessageAgentFromDmLink(
                agentProfile(managedByAppInstallId = "install-1", inMemberLists = true),
                serverIdA,
            )
        )
        // Roster entry with null serverId on the target server's list is eligible.
        assertTrue(canMessageAgentFromDmLink(agentProfile(serverId = null), serverIdA))

        // Every rejection case from slock-19070 externalAgentLinkIntent.behavior.test.tsx lines 343-358 + mobile fields:
        assertFalse(canMessageAgentFromDmLink(null, serverIdA), "missing agent")
        assertFalse(canMessageAgentFromDmLink(agentProfile(kind = MemberKind.Human), serverIdA), "human profile")
        assertFalse(canMessageAgentFromDmLink(agentProfile(id = "   "), serverIdA), "blank agent id")
        assertFalse(canMessageAgentFromDmLink(agentProfile(), "   "), "blank server id")
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(deletedAt = "2026-01-01T00:00:00Z"), serverIdA),
            "archived (agentDeletedAt)",
        )
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(membershipStatus = "deleted"), serverIdA),
            "deleted membershipStatus",
        )
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(lifecycleStatus = "deleted"), serverIdA),
            "deleted lifecycleStatus",
        )
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(assistantOwnerUserId = "user-2"), serverIdA),
            "personal assistant",
        )
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(assistantPausedAt = "2026-01-01T00:00:00Z"), serverIdA),
            "paused personal assistant",
        )
        assertFalse(
            canMessageAgentFromDmLink(
                agentProfile(managedByAppInstallId = "install-1", inMemberLists = false),
                serverIdA,
            ),
            "removed App Bot",
        )
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(raftbenchService = true), serverIdA),
            "RaftBench service",
        )
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(serverId = serverIdB), serverIdA),
            "another Server's agent",
        )
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(inViewerServer = false), serverIdA),
            "remote joint-channel peer agent",
        )
        assertFalse(
            canMessageAgentFromDmLink(agentProfile(profileProjection = "channel_summary"), serverIdA),
            "channel-summary projection",
        )
    }

    @Test
    fun shouldLoadMembersWaitsUntilFirstNonDurableServerLoad() {
        assertTrue(shouldLoadMembersForAgentDmLink(SharedServerMembersEntry(serverId = serverIdA, status = SharedServerMembersLoadStatus.Idle)))
        assertTrue(
            shouldLoadMembersForAgentDmLink(
                SharedServerMembersEntry(
                    serverId = serverIdA,
                    status = SharedServerMembersLoadStatus.InFlight,
                    members = listOf(agentProfile()),
                )
            )
        )
        assertTrue(
            shouldLoadMembersForAgentDmLink(
                SharedServerMembersEntry(
                    serverId = serverIdA,
                    status = SharedServerMembersLoadStatus.Loaded,
                    seededFromDurable = true,
                    members = listOf(agentProfile()),
                )
            )
        )
        assertFalse(
            shouldLoadMembersForAgentDmLink(
                SharedServerMembersEntry(
                    serverId = serverIdA,
                    status = SharedServerMembersLoadStatus.Loaded,
                    seededFromDurable = false,
                    members = listOf(agentProfile()),
                )
            )
        )
    }

    @Test
    fun shellNavigationIntakeDeliversPendingAgentDmLinkOnceWhenSessionBecomesReady() = runTest {
        val agentDmInbox = RaftAgentDmLinkInbox(nowEpochMillis = { 1_000L })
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
                agentDmInbox = agentDmInbox,
            )
        var coverClosed = false
        val cover = RaftIncomingNavigationSignal()
        cover.register {
            coverClosed = true
            true
        }
        val host = FakeShellNavigationIntakeHost()
        host.cover = cover
        host.sessionReady = false

        val job = launch { intake.run(host) }
        try {
            agentDmInbox.submit(RaftAgentDmLink(serverSlug = "server", agentId = "agent-1"), "ios_universal_link")
            advanceUntilIdle()
            assertTrue(host.openedAgentDmLinks.isEmpty(), "must wait until session is ready")
            assertNotNull(agentDmInbox.pending.value)

            host.sessionReady = true
            intake.wake()
            advanceUntilIdle()

            assertNull(agentDmInbox.pending.value)
            assertTrue(coverClosed, "incoming navigation cover must close before opening")
            val taken = host.openedAgentDmLinks.single()
            assertEquals(RaftAgentDmLink(serverSlug = "server", agentId = "agent-1"), taken.link)
            assertEquals("ios_universal_link", taken.source)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun executeOpensExistingOrNewDmSwitchesServersAndFallsBackToProfileWithoutToast() = runTest {
        // 1. Existing DM in HomeSnapshot opens immediately without POST /channels/dm.
        val existingHarness = FakeAgentDmExecutionHarness(
            initialSession = session(selectedServerId = serverIdA),
            membersByServer = mapOf(serverIdA to listOf(agentProfile("agent-1", serverIdA))),
            homeByServer =
                mapOf(
                    serverIdA to
                        HomeSnapshot(
                            server = ServerSummary(id = ServerId(serverIdA), name = "Server"),
                            currentMember = agentProfile("user-1", serverIdA, kind = MemberKind.Human),
                            channels = emptyList(),
                            directMessages = listOf(dmRow("dm-old", "agent-1")),
                            unreadTotal = 0,
                        )
                ),
        )
        executeRaftAgentDmLink(
            taken = RaftPendingAgentDmLink(1L, RaftAgentDmLink("server", "agent-1"), 1_000L, "tap"),
            host = existingHarness,
            directMessageOpens = RaftDirectMessageOpens(),
        )
        assertEquals(emptyList(), existingHarness.openDmAgentCalls, "existing DM must not call openAgentDirectMessage")
        assertEquals("dm-old", existingHarness.enqueuedIntents.single().sourceIdentity.channelId)
        assertEquals(ConversationKind.DirectMessage, existingHarness.enqueuedIntents.single().sourceIdentity.conversationKind)
        assertEquals(AGENT_DM_LINK_NAVIGATION_SOURCE, existingHarness.enqueuedIntents.single().source)
        assertTrue(existingHarness.fallbackProfiles.isEmpty())

        // 2. Cross-server link switches to target server first, awaits members, creates new DM, and supplements Home.
        val crossServerHarness = FakeAgentDmExecutionHarness(
            initialSession = session(selectedServerId = serverIdA),
            membersByServer = mapOf(serverIdB to listOf(agentProfile("agent-acme", serverIdB))),
        )
        executeRaftAgentDmLink(
            taken = RaftPendingAgentDmLink(2L, RaftAgentDmLink("ACME", "agent-acme"), 1_000L, "external"),
            host = crossServerHarness,
            directMessageOpens = RaftDirectMessageOpens(),
        )
        assertEquals(listOf(serverIdB), crossServerHarness.switchedServers)
        assertEquals(listOf(serverIdB), crossServerHarness.awaitedMemberServers)
        assertEquals(listOf("agent-acme"), crossServerHarness.openDmAgentCalls)
        assertEquals(1, crossServerHarness.supplemented.size)
        assertEquals(serverIdB, crossServerHarness.enqueuedIntents.single().serverId)
        assertEquals("dm-new-agent-acme", crossServerHarness.enqueuedIntents.single().sourceIdentity.channelId)
        assertTrue(crossServerHarness.fallbackProfiles.isEmpty())

        // 3. Every ineligible agent leaves the user on the fallback profile without calling openDM.
        val ineligibleCases =
            listOf(
                "missing" to listOf(agentProfile("agent-2", serverIdA)),
                "archived" to listOf(agentProfile("agent-1", serverIdA, deletedAt = "2026-01-01T00:00:00Z")),
                "assistant" to listOf(agentProfile("agent-1", serverIdA, assistantOwnerUserId = "user-2")),
                "removed_app_bot" to listOf(agentProfile("agent-1", serverIdA, managedByAppInstallId = "i-1", inMemberLists = false)),
                "raftbench" to listOf(agentProfile("agent-1", serverIdA, raftbenchService = true)),
                "other_server" to listOf(agentProfile("agent-1", serverIdB)),
                "channel_summary" to listOf(agentProfile("agent-1", serverIdA, profileProjection = "channel_summary")),
            )
        for ((label, roster) in ineligibleCases) {
            val harness = FakeAgentDmExecutionHarness(
                initialSession = session(selectedServerId = serverIdA),
                membersByServer = mapOf(serverIdA to roster),
            )
            executeRaftAgentDmLink(
                taken = RaftPendingAgentDmLink(3L, RaftAgentDmLink("server", "agent-1"), 1_000L, "tap"),
                host = harness,
                directMessageOpens = RaftDirectMessageOpens(),
            )
            assertEquals(emptyList(), harness.openDmAgentCalls, "case=$label must not call openDM")
            assertTrue(harness.enqueuedIntents.isEmpty(), "case=$label must not enqueue DM navigation")
            val fallback = harness.fallbackProfiles.single()
            assertEquals(serverIdA, fallback.targetServerId, "case=$label")
            assertEquals("agent-1", fallback.agentId, "case=$label")
        }

        // 4. openDM failure falls back to the agent profile cleanly (matching web `() => {}`).
        val failingHarness = FakeAgentDmExecutionHarness(
            initialSession = session(selectedServerId = serverIdA),
            membersByServer = mapOf(serverIdA to listOf(agentProfile("agent-1", serverIdA))),
            openDmOutcome = { DataResult.Error(ScreenError(code = "forbidden", retryable = false)) },
        )
        executeRaftAgentDmLink(
            taken = RaftPendingAgentDmLink(4L, RaftAgentDmLink("server", "agent-1"), 1_000L, "tap"),
            host = failingHarness,
            directMessageOpens = RaftDirectMessageOpens(),
        )
        assertEquals(listOf("agent-1"), failingHarness.openDmAgentCalls)
        assertTrue(failingHarness.enqueuedIntents.isEmpty())
        assertEquals("open_dm_failed", failingHarness.fallbackProfiles.single().reason)
        assertEquals("agent-1", failingHarness.fallbackProfiles.single().agent?.id?.value)

        // 5. A draft preset fills the opened DM's empty draft before it opens; a fallback fills nothing.
        val draftHarness = FakeAgentDmExecutionHarness(
            initialSession = session(selectedServerId = serverIdA),
            membersByServer = mapOf(serverIdA to listOf(agentProfile("agent-1", serverIdA))),
        )
        executeRaftAgentDmLink(
            taken = RaftPendingAgentDmLink(6L, RaftAgentDmLink("server", "agent-1", RaftAgentDmDraftPreset.Hello), 1_000L, "tap"),
            host = draftHarness,
            directMessageOpens = RaftDirectMessageOpens(),
        )
        assertEquals(listOf(Triple(serverIdA, "dm-new-agent-1", RaftAgentDmDraftPreset.Hello)), draftHarness.filledDrafts)
        assertEquals("dm-new-agent-1", draftHarness.enqueuedIntents.single().sourceIdentity.channelId)
        val fallbackDraftHarness = FakeAgentDmExecutionHarness(
            initialSession = session(selectedServerId = serverIdA),
            membersByServer = mapOf(serverIdA to listOf(agentProfile("agent-2", serverIdA))),
        )
        executeRaftAgentDmLink(
            taken = RaftPendingAgentDmLink(7L, RaftAgentDmLink("server", "agent-1", RaftAgentDmDraftPreset.Hello), 1_000L, "tap"),
            host = fallbackDraftHarness,
            directMessageOpens = RaftDirectMessageOpens(),
        )
        assertTrue(fallbackDraftHarness.filledDrafts.isEmpty())
        assertTrue(existingHarness.filledDrafts.isEmpty(), "no preset, no draft")

        // 6. Unknown server slug opens the neutral link-not-found page.
        val unknownServerHarness = FakeAgentDmExecutionHarness(initialSession = session(selectedServerId = serverIdA))
        executeRaftAgentDmLink(
            taken = RaftPendingAgentDmLink(5L, RaftAgentDmLink("unknown-workspace", "agent-1"), 1_000L, "external"),
            host = unknownServerHarness,
            directMessageOpens = RaftDirectMessageOpens(),
        )
        assertEquals(1, unknownServerHarness.serverNotFoundCount)
        assertTrue(unknownServerHarness.switchedServers.isEmpty())
        assertTrue(unknownServerHarness.fallbackProfiles.isEmpty())
    }

    private data class RecordedFallbackProfile(
        val targetServerId: String,
        val agentId: String,
        val agent: MemberProfile?,
        val switchedServer: Boolean,
        val reason: String,
    )

    private inner class FakeAgentDmExecutionHarness(
        initialSession: StoredAuthSession,
        private val membersByServer: Map<String, List<MemberProfile>> = emptyMap(),
        private val homeByServer: Map<String, HomeSnapshot> = emptyMap(),
        private val openDmOutcome: (MemberId) -> DataResult<OpenDirectMessageResult> = { peerId ->
            DataResult.Content(
                OpenDirectMessageResult(
                    conversation = dmRow("dm-new-${peerId.value}", peerId.value),
                    directMessages = emptyList(),
                )
            )
        },
    ) : RaftAgentDmLinkExecutionHost {
        private var sessionState: StoredAuthSession? = initialSession
        private var selectedServerId: String? = initialSession.selectedServerId
        val switchedServers = mutableListOf<String>()
        val awaitedMemberServers = mutableListOf<String>()
        val openDmAgentCalls = mutableListOf<String>()
        val supplemented = mutableListOf<Pair<OpenedDirectMessageAuthority, HomeDirectMessageRow>>()
        val enqueuedIntents = mutableListOf<WindowNavigationIntent>()
        val fallbackProfiles = mutableListOf<RecordedFallbackProfile>()
        val filledDrafts = mutableListOf<Triple<String, String, RaftAgentDmDraftPreset>>()
        var serverNotFoundCount = 0
        val logs = mutableListOf<String>()

        private val repository =
            object : ChannelRepository by FakeChannelRepository() {
                override suspend fun openAgentDirectMessage(agentId: MemberId): DataResult<OpenDirectMessageResult> {
                    openDmAgentCalls += agentId.value
                    return openDmOutcome(agentId)
                }

                override suspend fun openAgentDirectMessage(
                    serverId: ServerId,
                    agentId: MemberId,
                ): DataResult<OpenDirectMessageResult> = openAgentDirectMessage(agentId)
            }

        override fun currentSession(): StoredAuthSession? = sessionState

        override fun currentSelectedServerId(): String? = selectedServerId

        override suspend fun selectServer(targetServerId: String): SharedAuthResult<StoredAuthSession> {
            val current = sessionState ?: return SharedAuthResult.Unauthenticated
            val server =
                current.servers.firstOrNull { it.id == targetServerId }
                    ?: return SharedAuthResult.Failure(SharedAuthErrorCode.Unknown, "unknown server")
            val updated = current.copy(selectedServerId = server.id, selectedServerSlug = server.slug)
            sessionState = updated
            selectedServerId = server.id
            return SharedAuthResult.Success(updated)
        }

        override fun onServerSwitched(updatedSession: StoredAuthSession, targetServerId: String) {
            switchedServers += targetServerId
        }

        override fun onServerSwitchFailed(result: SharedAuthResult.Failure, targetServerId: String) = Unit

        override fun onUnauthenticated(targetServerId: String) = Unit

        override fun onDismissServerMenu() = Unit

        override fun openServerNotFound() {
            serverNotFoundCount += 1
        }

        override suspend fun awaitServerMembers(serverId: ServerId): List<MemberProfile> {
            awaitedMemberServers += serverId.value
            return membersByServer[serverId.value].orEmpty()
        }

        override fun homeSnapshotFor(serverId: ServerId): HomeSnapshot? = homeByServer[serverId.value]

        override suspend fun supplementOpenedDirectMessage(
            authority: OpenedDirectMessageAuthority,
            conversation: HomeDirectMessageRow,
        ) {
            supplemented += authority to conversation
        }

        override fun channelRepository(): ChannelRepository = repository

        override fun enqueueDirectMessageNavigation(intent: WindowNavigationIntent): Boolean {
            enqueuedIntents += intent
            return true
        }

        override fun fillEmptyDirectMessageDraft(
            targetServerId: String,
            conversation: HomeDirectMessageRow,
            preset: RaftAgentDmDraftPreset,
        ): Boolean {
            filledDrafts += Triple(targetServerId, conversation.channelId.value, preset)
            return true
        }

        override fun openFallbackAgentProfile(
            targetServerId: String,
            agentId: String,
            agent: MemberProfile?,
            switchedServer: Boolean,
            reason: String,
        ) {
            fallbackProfiles += RecordedFallbackProfile(targetServerId, agentId, agent, switchedServer, reason)
        }

        override fun log(message: String) {
            logs += message
        }
    }
}
