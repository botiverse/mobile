package build.raft.app.data

import build.raft.app.model.AgentReasoningSetting
import build.raft.app.model.AgentStatus
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.model.MemberId
import build.raft.app.model.ChannelId
import build.raft.app.model.Presence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MemberAgentParserTest {
    @Test
    fun humanProfileParsesTheGravatarHashButShowsThePlaceholder() {
        val hash = "a".repeat(64)
        val profile = assertNotNull(
            parseSharedMemberProfile(
                """
                {
                  "userId":"user-cindy",
                  "name":"cindyz",
                  "displayName":"cindyz",
                  "email":"cindyz@example.com",
                  "gravatarHash":"$hash",
                  "avatarUrl":null,
                  "role":"member",
                  "membershipStatus":"active"
                }
                """.trimIndent()
            )
        )

        // The optional wire field still parses; Gravatar is retired (slock #13674), so no face from it.
        assertEquals(hash, profile.gravatarHash)
        assertNull(profile.avatarWireValueForAvatarSlot())
    }

    @Test
    fun agentChannelsPreserveMembershipMuteState() {
        val channels = assertNotNull(
            parseSharedAgentChannels(
                """
                [
                  {"id":"channel-1","name":"general","description":"Team updates","type":"channel","createdAt":"2026-06-01T00:00:00Z","archivedAt":null,"activityMuted":false,"muteFromSeq":null},
                  {"id":"channel-2","name":"private-ops","description":null,"type":"private","createdAt":"2026-06-02T00:00:00Z","archivedAt":null,"activityMuted":true,"muteFromSeq":7},
                  {"id":"channel-3","name":"agent-lounge","description":null,"type":"channel","createdAt":"2026-06-03T00:00:00Z","archivedAt":null,"activityMuted":false,"muteFromSeq":null,"loungeAgentId":"agent-1"}
                ]
                """.trimIndent(),
                MemberId("agent-1")
            )
        )

        assertEquals("agent-1", channels.agentId.value)
        assertEquals(3, channels.channels.size)
        assertEquals("general", channels.channels[0].name)
        assertEquals(false, channels.channels[0].activityMuted)
        assertNull(channels.channels[0].loungeAgentId)
        assertEquals("private", channels.channels[1].type)
        assertEquals(true, channels.channels[1].activityMuted)
        assertEquals(7L, channels.channels[1].muteFromSeq)
        assertNull(channels.channels[1].loungeAgentId)
        assertEquals("agent-1", channels.channels[2].loungeAgentId)
    }

    @Test
    fun agentsListUsesProfileComputerFieldsWhenPresent() {
        val members = parseSharedSettingsAgentsAsMembers(
            """
            [
              {
                "id": "agent-1",
                "name": "builder",
                "displayName": "Builder",
                "status": "active",
                "runtime": "claude",
                "computerId": "computer-1",
                "computerName": "Office Mini",
                "computerHostname": "office-mini.local"
              }
            ]
            """.trimIndent()
        )

        val profile = assertNotNull(members).single()
        assertEquals(
            listOf("claude", "computer:Office Mini", "computer-id:computer-1"),
            profile.permissionBadges
        )
    }

    @Test
    fun agentsListAcceptsWrappedAgentsPayload() {
        val members = parseSharedSettingsAgentsAsMembers(
            """
            {
              "data": {
                "agents": [
                  {
                    "id": "agent-1",
                    "name": "builder",
                    "displayName": "Builder",
                    "status": "online"
                  }
                ]
              }
            }
            """.trimIndent()
        )

        val profile = assertNotNull(members).single()
        assertEquals("agent-1", profile.id.value)
        assertEquals("Builder", profile.displayName)
    }

    @Test
    fun agentsListNeverDerivesLivenessFromActiveLifecycleStatus() {
        // task #135 regression lock: "active" is the ACCOUNT lifecycle (not
        // archived/stopped) and stays "active" while the agent's machine is
        // offline. Without a runtime activity fact liveness is UNKNOWN — the
        // old fallback ("active" → Working, mirrored from web) rendered every
        // agent green on the Members page when the machine was down.
        val members = parseSharedSettingsAgentsAsMembers(
            """
            [
              {
                "id": "agent-1",
                "name": "builder",
                "displayName": "Builder",
                "status": "active"
              }
            ]
            """.trimIndent()
        )

        val profile = assertNotNull(members).single()
        assertNull(profile.agentStatus)
        assertEquals(Presence.Offline, profile.presence)
    }

    @Test
    fun agentsListFiltersDeletedAgentsLikeReactMembersTab() {
        val members = parseSharedSettingsAgentsAsMembers(
            """
            [
              {
                "id": "agent-active",
                "name": "active",
                "displayName": "Active Agent",
                "status": "online",
                "gravatarHash": "agenthash"
              },
              {
                "id": "agent-deleted",
                "name": "deleted",
                "displayName": "Deleted Agent",
                "status": "offline",
                "deletedAt": "2026-06-06T00:00:00.000Z"
              }
            ]
            """.trimIndent()
        )

        val profiles = assertNotNull(members)
        assertEquals(listOf("agent-active"), profiles.map { it.id.value })
    }

    @Test
    fun agentProfilePreservesDeletedStateForHistorySenders() {
        val profile = parseSharedAgentProfile(
            """
            {
              "id": "agent-deleted",
              "name": "deleted",
              "displayName": "Deleted Agent",
              "status": "offline",
              "deletedAt": "2026-06-06T00:00:00.000Z"
            }
            """.trimIndent()
        )

        assertNotNull(profile)
        assertEquals("deleted", profile.membershipStatus)
        assertEquals("2026-06-06T00:00:00.000Z", profile.agentDeletedAt)
    }

    @Test
    fun serverMembersAcceptsWrappedMembersPayload() {
        val snapshot = parseSharedServerMemberSnapshot(
            bodyText =
                """
                {
                  "members": [
                    {
                      "userId": "user-1",
                      "name": "artin",
                      "displayName": "Artin"
                    }
                  ]
                }
                """.trimIndent(),
            server = build.raft.app.model.ServerSummary(
                id = build.raft.app.model.ServerId("server-1"),
                name = "Slock"
            )
        )

        val profile = assertNotNull(snapshot).members.single()
        assertEquals("user-1", profile.id.value)
        assertEquals("Artin", profile.displayName)
    }

    @Test
    fun serverMembersExcludeExplicitRemoteJointParticipants() {
        val snapshot = parseSharedServerMemberSnapshot(
            bodyText =
                """
                {
                  "members": [
                    {
                      "userId": "local-user",
                      "serverId": "server-1",
                      "name": "local",
                      "displayName": "Local Member"
                    },
                    {
                      "userId": "legacy-user",
                      "name": "legacy",
                      "displayName": "Legacy Member"
                    },
                    {
                      "userId": "remote-user",
                      "serverId": "server-remote",
                      "serverName": "Remote Lab",
                      "serverSlug": "remote-lab",
                      "name": "remote",
                      "displayName": "Remote Joint Participant"
                    }
                  ]
                }
                """.trimIndent(),
            server = build.raft.app.model.ServerSummary(
                id = build.raft.app.model.ServerId("server-1"),
                name = "Slock"
            )
        )

        val members = assertNotNull(snapshot).members
        assertEquals(listOf("local-user", "legacy-user"), members.map { it.id.value })
        assertEquals(listOf("server-1", "server-1"), members.map { it.serverId?.value })
    }

    @Test
    fun channelMembersPreserveSourceServerMetadata() {
        val snapshot = parseSharedChannelMemberSnapshot(
            bodyText =
                """
                {
                  "humans": [
                    {
                      "id": "remote-user",
                      "serverId": "server-remote",
                      "serverName": "Remote Lab",
                      "serverSlug": "remote-lab",
                      "name": "remote",
                      "displayName": "Remote User"
                    }
                  ],
                  "agents": [
                    {
                      "id": "remote-agent",
                      "serverId": "server-remote",
                      "serverName": "Remote Lab",
                      "serverSlug": "remote-lab",
                      "name": "builder",
                      "displayName": "Remote Builder",
                      "status": "online"
                    }
                  ]
                }
                """.trimIndent(),
            channelId = ChannelId("joint-1")
        )

        val members = assertNotNull(snapshot).members
        assertEquals(listOf("server-remote", "server-remote"), members.map { it.serverId?.value })
        assertEquals(listOf("Remote Lab", "Remote Lab"), members.map { it.serverName })
        assertEquals(listOf("remote-lab", "remote-lab"), members.map { it.serverSlug })
    }

    @Test
    fun memberProfilePreservesMembershipAndCreatedAgents() {
        val profile = parseSharedMemberProfile(
            """
            {
              "userId": "user-1",
              "name": "artin",
              "displayName": "Artin",
              "role": "owner",
              "joinedAt": "2026-06-01T00:00:00.000Z",
              "membershipStatus": "active",
              "createdAgents": [
                {
                  "id": "agent-1",
                  "name": "builder",
                  "displayName": "Builder",
                  "runtime": "claude",
                  "status": "inactive",
                  "activity": "working"
                }
              ]
            }
            """.trimIndent()
        )

        assertNotNull(profile)
        assertEquals("2026-06-01T00:00:00.000Z", profile.joinedAt)
        assertEquals("active", profile.membershipStatus)
        assertEquals("Owner", profile.roleDescription)
        assertEquals("owner", profile.serverRole)
        val agent = profile.createdAgents.single()
        assertEquals("agent-1", agent.id.value)
        assertEquals("Builder", agent.displayName)
        assertEquals("claude", agent.runtime)
        assertEquals(AgentStatus.Working, agent.agentStatus)
        assertEquals("Working", agent.statusLabel)
    }

    @Test
    fun agentProfilePreservesServerRole() {
        val profile = parseSharedAgentProfile(
            """
            {
              "id": "agent-1",
              "name": "builder",
              "displayName": "Builder",
              "runtime": "codex",
              "serverRole": "Admin"
            }
            """.trimIndent()
        )

        assertNotNull(profile)
        assertEquals("admin", profile.serverRole)
        assertEquals("codex", profile.roleDescription)
    }

    @Test
    fun workspaceLookupReadsRuntimeProfileSummaryCurrent() {
        val lookup = parseSharedAgentWorkspaceLookup(
            """
            [
              {
                "id": "agent-1",
                "name": "builder",
                "status": "active",
                "runtimeProfile": {
                  "current": {
                    "machineId": "machine-1",
                    "machineName": "Mac Studio",
                    "workspaceRef": {
                      "label": "Slock",
                      "path": "/Users/artin/AndroidStudioProjects/Slock",
                      "machineId": "machine-1",
                      "runtime": "claude",
                      "reachable": true
                    }
                  },
                  "migrationStatus": "stable"
                }
              }
            ]
            """.trimIndent(),
            MemberId("agent-1")
        )

        val snapshot = assertNotNull(lookup)
        assertEquals("machine-1", snapshot.computerId)
        assertEquals("Mac Studio", snapshot.computerName)
        assertEquals("Slock", snapshot.directWorkspaces.single().name)
        assertEquals("/Users/artin/AndroidStudioProjects/Slock", snapshot.directWorkspaces.single().path)
    }

    // task #1119: web keeps `agent.external === true || runtime === "external"` as
    // parallel sources (agentStore.ts); either alone must mark the agent external so a
    // payload missing one key cannot silently demote it to a managed (green) agent.
    @Test
    fun agentsListMarksExternalFromRuntimeSentinelWhenBooleanMissing() {
        val profile =
            assertNotNull(
                parseSharedSettingsAgentsAsMembers(
                    """
                    [{"id":"agent-x","name":"bridge","displayName":"Bridge","status":"active","runtime":"external"}]
                    """.trimIndent()
                )
            ).single()
        assertTrue(profile.isExternal)
    }

    @Test
    fun agentsListKeepsManagedAgentsNonExternal() {
        val profiles =
            assertNotNull(
                parseSharedSettingsAgentsAsMembers(
                    """
                    [
                      {"id":"agent-a","name":"claude","displayName":"Claude","status":"active","runtime":"claude","external":false},
                      {"id":"agent-b","name":"codex","displayName":"Codex","status":"active","runtime":"codex"},
                      {"id":"agent-c","name":"odd","displayName":"Odd","status":"active","runtime":"External"}
                    ]
                    """.trimIndent()
                )
            )
        assertEquals(3, profiles.size)
        // Exact sentinel match only (shared isExternalAgentRuntime parity): "External" is not it.
        profiles.forEach { assertFalse(it.isExternal, "${it.handle} must stay managed") }
    }

    /**
     * `GET /agents` rows as botiverse/slock staging c0f6195c6 projects them (`routes/agents.ts`
     * `buildAgentListItems`: `withAgentProjection` sends the hydrated `RuntimeConfig` to viewers who
     * may edit the agent, `stripEnvVars` drops it for the rest). The `reasoningEffort` column never
     * holds Pi's `off` (`agents.api.test.ts`, "Pi's off is kept in runtimeConfig only") nor Kimi
     * Code's levels (`agents.mobileV1120SaveRequests.api.test.ts`), so the list reads the config
     * first, as the profile does (web #15691; Kimi's `thinking-max` from its test).
     */
    @Test
    fun agentsListReadsTheReasoningAsTheProfileDoes() {
        val agents =
            parseSharedSettingsAgentsAsMembers(
                """
                [
                  {"id":"agent-pi","name":"pi-off","status":"active","runtime":"pi","model":"anthropic/sonnet-live","reasoningEffort":null,
                   "runtimeConfig":{"version":1,"runtime":"pi","provider":{"kind":"default"},"model":{"kind":"preset","id":"anthropic/sonnet-live"},"mode":{"kind":"default"},"reasoningEffort":"off","envVars":null}},
                  {"id":"agent-kimi","name":"kimi","status":"active","runtime":"kimi-sdk","model":"kimi-k2","reasoningEffort":null,
                   "runtimeConfig":{"version":1,"runtime":"kimi-sdk","model":{"kind":"default"},"mode":{"kind":"default"},"reasoningEffort":"thinking-max","envVars":null}},
                  {"id":"agent-member-view","name":"builder","status":"active","runtime":"codex","model":"gpt-5.5","reasoningEffort":"high"},
                  {"id":"agent-odd-config","name":"odd","status":"active","runtime":"claude","model":"sonnet","reasoningEffort":"medium",
                   "runtimeConfig":{"version":1,"runtime":"gemini","reasoningEffort":{"level":"high"}}}
                ]
                """.trimIndent()
            )
        val byId = assertNotNull(agents).associateBy { it.id.value }
        assertEquals(AgentReasoningSetting("pi", "off"), byId.getValue("agent-pi").agentReasoning)
        assertEquals(AgentReasoningSetting("kimi-sdk", "thinking-max"), byId.getValue("agent-kimi").agentReasoning)
        assertEquals(AgentReasoningSetting("codex", "high"), byId.getValue("agent-member-view").agentReasoning)
        // A config this client can't read keeps the row, on the agent's own fields.
        assertEquals(AgentReasoningSetting("claude", "medium"), byId.getValue("agent-odd-config").agentReasoning)
    }

    /**
     * botiverse/slock staging ee41b3f3 `services/assistantLifecycleService.ts` `projectAssistantPause`:
     * `GET /agents` (a bare array) and `GET /agents/:id` carry `assistantPausedAt` (a serialized
     * Date, or null once started again) to everyone who sees the agent; only the owner and server
     * owners/admins also get `assistantPausedBy`. `assistantPausedByUserId` never leaves the server.
     * Shapes as `routes/assistantOwnerOnly.api.test.ts` asserts them.
     */
    @Test
    fun agentsCarryTheAssistantPause() {
        val agents =
            parseSharedSettingsAgentsAsMembers(
                """
                [
                  {"id":"asst-paused","name":"ada-assistant","displayName":"Ada","status":"active","runtime":"antiproton",
                   "assistantOwnerUserId":"user-owner","assistantPausedAt":"2026-10-30T09:12:44.512Z",
                   "assistantPausedBy":{"id":"user-admin","name":"Admin"}},
                  {"id":"asst-running","name":"bea-assistant","status":"active","runtime":"antiproton",
                   "assistantOwnerUserId":"user-bea","assistantPausedAt":null},
                  {"id":"agent-plain","name":"builder","status":"active","runtime":"codex"}
                ]
                """.trimIndent()
            )
        assertNotNull(agents)
        val byId = agents.associateBy { it.id.value }
        assertEquals("2026-10-30T09:12:44.512Z", byId.getValue("asst-paused").assistantPausedAt)
        assertNull(byId.getValue("asst-running").assistantPausedAt)
        assertNull(byId.getValue("agent-plain").assistantPausedAt)
        // Who paused it, for the owner's notice ("Paused by Admin · …").
        assertEquals("Admin", byId.getValue("asst-paused").assistantPausedByName)
        assertNull(byId.getValue("asst-running").assistantPausedByName)

        // A member's view of GET /agents/:id: the pause without who paused it.
        val memberView =
            parseSharedAgentProfile(
                """{"id":"asst-paused","name":"ada-assistant","status":"active","assistantOwnerUserId":"user-owner","assistantPausedAt":"2026-10-30T09:12:44.512Z"}"""
            )
        assertEquals("2026-10-30T09:12:44.512Z", memberView?.assistantPausedAt)
        assertNull(memberView?.assistantPausedByName)
        // No guessed spellings.
        val snake = parseSharedAgentProfile("""{"id":"a1","name":"x","assistant_paused_at":"2026-10-30T09:12:44.512Z","pausedAt":"2026-10-30T09:12:44.512Z"}""")
        assertNull(snake?.assistantPausedAt)
    }

    @Test
    fun agentsGuestListAndChannelMembersParseRunningWorkers() {
        val agents =
            parseSharedSettingsAgentsAsMembers(
                """
                [
                  {"id":"a-local","name":"kirby","status":"active","activity":"online","runningWorkers":2},
                  {"id":"a-guest","name":"guest-bot","status":"active","activity":"online","runningWorkers":3,"profileProjection":"channel_summary"},
                  {"id":"a-zero","name":"idle","status":"active","activity":"online","runningWorkers":0},
                  {"id":"a-frac","name":"odd","status":"active","activity":"online","runningWorkers":1.5}
                ]
                """.trimIndent()
            )
        val byId = assertNotNull(agents).associateBy { it.id.value }
        assertEquals(2, byId.getValue("a-local").agentRunningWorkers)
        assertEquals(3, byId.getValue("a-guest").agentRunningWorkers)
        assertNull(byId.getValue("a-zero").agentRunningWorkers)
        assertNull(byId.getValue("a-frac").agentRunningWorkers)

        val channelSnapshot =
            parseSharedChannelMemberSnapshot(
                """
                {
                  "humans": [],
                  "agents": [
                    {"id":"a-local","name":"kirby","status":"active","activity":"online","runningWorkers":2,"inViewerServer":true,"serverId":"s1"},
                    {"id":"a-peer","name":"peer","status":"active","activity":"online","runningWorkers":1,"inViewerServer":false,"serverId":"s2"}
                  ]
                }
                """.trimIndent(),
                ChannelId("ch-1"),
            )
        val channelById = assertNotNull(channelSnapshot).members.associateBy { it.id.value }
        assertEquals(2, channelById.getValue("a-local").agentRunningWorkers)
        assertEquals(1, channelById.getValue("a-peer").agentRunningWorkers)
        assertEquals(false, channelById.getValue("a-peer").inViewerServer)
    }

    @Test
    fun agentsListParsesCreatorSummaryAndRawCreatorFields() {
        val agents =
            parseSharedSettingsAgentsAsMembers(
                """
                [
                  {
                    "id":"a-human-summary",
                    "name":"reef",
                    "status":"active",
                    "creatorType":"user",
                    "creatorId":"user-1",
                    "creator":{"type":"human","id":"user-1","name":"artin","displayName":"Artin"}
                  },
                  {
                    "id":"a-agent-summary",
                    "name":"sub-worker",
                    "status":"active",
                    "creatorType":"agent",
                    "creatorId":"agent-lead",
                    "creator":{"type":"agent","id":"agent-lead","name":"Lagoon","displayName":null}
                  },
                  {
                    "id":"a-raw-only",
                    "name":"legacy-agent",
                    "status":"active",
                    "creatorType":"user",
                    "creatorId":"user-2",
                    "creator":null
                  },
                  {
                    "id":"a-none",
                    "name":"system-agent",
                    "status":"active",
                    "creatorType":null,
                    "creatorId":null,
                    "creator":null
                  }
                ]
                """.trimIndent()
            )
        val byId = assertNotNull(agents).associateBy { it.id.value }

        val humanSummary = byId.getValue("a-human-summary")
        assertEquals("human", humanSummary.agentCreatorType)
        assertEquals("user-1", humanSummary.agentCreatorId)
        assertEquals("Artin", humanSummary.agentCreatorName)
        assertEquals("user-1", humanSummary.agentCreatorUserId)

        val agentSummary = byId.getValue("a-agent-summary")
        assertEquals("agent", agentSummary.agentCreatorType)
        assertEquals("agent-lead", agentSummary.agentCreatorId)
        assertEquals("Lagoon", agentSummary.agentCreatorName)
        assertNull(agentSummary.agentCreatorUserId)

        val rawOnly = byId.getValue("a-raw-only")
        assertEquals("human", rawOnly.agentCreatorType)
        assertEquals("user-2", rawOnly.agentCreatorId)
        assertNull(rawOnly.agentCreatorName)
        assertEquals("user-2", rawOnly.agentCreatorUserId)

        val none = byId.getValue("a-none")
        assertNull(none.agentCreatorType)
        assertNull(none.agentCreatorId)
        assertNull(none.agentCreatorName)
        assertNull(none.agentCreatorUserId)
    }
}
