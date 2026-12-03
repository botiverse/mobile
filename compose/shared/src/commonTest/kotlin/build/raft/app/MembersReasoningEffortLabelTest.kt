package build.raft.app

import build.raft.app.members.membersAgentReasoningEffortLabel
import build.raft.app.members.membersAgentReasoningEffortLine
import build.raft.app.members.membersReasoningEffortLabel
import build.raft.app.model.AgentReasoningSetting
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.resources.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MembersReasoningEffortLabelTest {
    @Test
    fun sharedEffortIdsMapToWebLabels() {
        // Web `REASONING_EFFORT_LABEL_ID`: every shared `ReasoningEffort` id, incl. Pi's off/minimal/max.
        assertEquals(Res.string.agent_create_reasoning_off, membersReasoningEffortLabel("off"))
        assertEquals(Res.string.agent_create_reasoning_minimal, membersReasoningEffortLabel("minimal"))
        assertEquals(Res.string.agent_create_reasoning_low, membersReasoningEffortLabel("low"))
        assertEquals(Res.string.agent_create_reasoning_medium, membersReasoningEffortLabel("medium"))
        assertEquals(Res.string.agent_create_reasoning_high, membersReasoningEffortLabel("high"))
        assertEquals(Res.string.agent_create_reasoning_extra_high, membersReasoningEffortLabel("xhigh"))
        assertEquals(Res.string.agent_create_reasoning_max, membersReasoningEffortLabel("max"))
        assertEquals(Res.string.agent_create_reasoning_ultra, membersReasoningEffortLabel("ultra"))
    }

    @Test
    fun unknownEffortIdHasNoCatalogLabel() {
        // The display label then shows the raw id as-is.
        assertNull(membersReasoningEffortLabel("turbo"))
        assertNull(membersReasoningEffortLabel(""))
    }

    /** Web `agentReasoningEffortFact` and the row's description, "Reasoning: High". */
    @Test
    fun membersAgentRowShowsTheProfilesLevel() {
        fun member(reasoning: AgentReasoningSetting?, kind: MemberKind = MemberKind.Agent, appInstallId: String? = null) =
            MemberProfile(
                id = MemberId("agent-1"),
                displayName = "Ada",
                handle = "ada",
                kind = kind,
                agentReasoning = reasoning,
                managedByAppInstallId = appInstallId,
            )

        assertEquals(
            Res.string.agent_create_reasoning_high.desc(),
            member(AgentReasoningSetting("codex", "high")).membersAgentReasoningEffortLabel(),
        )
        assertEquals(
            Res.string.members_agent_reasoning_effort.format(Res.string.member_label_default.desc()),
            member(AgentReasoningSetting("claude", null)).membersAgentReasoningEffortLine(),
        )
        assertEquals(
            Res.string.agent_create_reasoning_off.desc(),
            member(AgentReasoningSetting("pi-sdk", "off")).membersAgentReasoningEffortLabel(),
        )
        assertEquals(
            Res.string.members_agent_reasoning_effort.format(Res.string.member_label_default.desc()),
            member(AgentReasoningSetting("pi-sdk", null)).membersAgentReasoningEffortLine(),
        )
        // None for an App's identity, a runtime that takes no effort, a row without the facts, a person.
        val none =
            listOf(
                member(AgentReasoningSetting("claude", "high"), appInstallId = "install-1"),
                member(AgentReasoningSetting("gemini", "high")),
                member(null),
                member(AgentReasoningSetting("claude", "high"), kind = MemberKind.Human),
            )
        for (profile in none) {
            assertNull(profile.membersAgentReasoningEffortLabel(), profile.toString())
            assertNull(profile.membersAgentReasoningEffortLine(), profile.toString())
        }
    }

    @Test
    fun membersAgentRowPrefersLiveAppliedReasoningEffortWhenOnline() {
        val highClaude =
            MemberProfile(
                id = MemberId("agent-claude"),
                displayName = "Claude",
                handle = "claude",
                kind = MemberKind.Agent,
                agentStatus = AgentStatus.Online,
                agentReasoning = AgentReasoningSetting("claude", "high"),
                agentAppliedReasoningEffort = "medium",
            )
        // Profile carries live Online + appliedReasoningEffort="medium" -> shows Medium.
        assertEquals(Res.string.agent_create_reasoning_medium.desc(), highClaude.membersAgentReasoningEffortLabel())
        assertEquals(
            Res.string.members_agent_reasoning_effort.format(Res.string.agent_create_reasoning_medium.desc()),
            highClaude.membersAgentReasoningEffortLine(),
        )
        // Explicit live status/effort override from resolver takes precedence.
        assertEquals(
            Res.string.agent_create_reasoning_low.desc(),
            highClaude.membersAgentReasoningEffortLabel(liveStatus = AgentStatus.Working, liveAppliedReasoningEffort = "low"),
        )
        // Offline or cleared live effort falls back to configured High.
        assertEquals(
            Res.string.agent_create_reasoning_high.desc(),
            highClaude.membersAgentReasoningEffortLabel(liveStatus = AgentStatus.Offline, liveAppliedReasoningEffort = "medium"),
        )
        assertEquals(
            Res.string.agent_create_reasoning_high.desc(),
            highClaude.membersAgentReasoningEffortLabel(liveStatus = AgentStatus.Online, liveAppliedReasoningEffort = null),
        )
        // Default-configured agent surfaces live applied effort when online.
        val defaultClaude = highClaude.copy(agentReasoning = AgentReasoningSetting("claude", null))
        assertEquals(Res.string.agent_create_reasoning_medium.desc(), defaultClaude.membersAgentReasoningEffortLabel())
    }
}
