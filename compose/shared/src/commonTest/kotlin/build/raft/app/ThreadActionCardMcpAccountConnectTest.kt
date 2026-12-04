package build.raft.app

import build.raft.app.data.ACTION_CARD_OPEN_IN_WEB_LABEL
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecIntent
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.CardStack
import build.raft.app.data.ConnectMcpActionCardType
import build.raft.app.data.McpGiveOutcome
import build.raft.app.data.McpNotGiven
import build.raft.app.data.RAFT_APP_ACTION_CARD_CAPABILITIES
import build.raft.app.data.ThreadActionCard
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.thread.RaftActionCardFrameState
import build.raft.app.thread.RaftActionCardStatus
import build.raft.app.thread.ThreadActionCardSpecPress
import build.raft.app.thread.actionCardFrameButtonState
import build.raft.app.thread.actionCardSpecCapabilitiesFor
import build.raft.app.thread.changesCard
import build.raft.app.thread.formatMcpGiveOutcome
import build.raft.app.thread.mcpModelAgentPickerItems
import build.raft.app.thread.threadActionCardSpecPress
import build.raft.app.thread.typedActionType
import build.raft.app.thread.withChangingButtonsLabelled
import build.raft.app.thread.withMcpAccountConnectAsOpenInWeb
import build.raft.app.thread.withoutMcpAccountConnectButtons
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure unit tests for `intent.mcp_account_connect` (`slock#18291`, `#wg-apps-ux:#63`).
 */
class ThreadActionCardMcpAccountConnectTest {
    private val connectButton =
        ActionCardSpecButton(
            label = ActionCardSpecMsg(key = "actionCard.verb.connectMyAccount", text = mapOf("en" to "Connect my account")),
            action = ActionCardSpecAction.Open(ActionCardSpecIntent.McpAccountConnect),
        )

    private val cardSpec =
        ActionCardSpecCard(
            title = ActionCardSpecMsg(key = "actionCard.mcpAccountRequest.title", text = mapOf("en" to "Atlas wants to use Linear")),
            spec =
                ActionCardSpecTree(
                    root = "root",
                    elements =
                        mapOf(
                            "root" to CardStack(children = listOf("actions")),
                            "actions" to CardStack(children = listOf("connect")),
                            "connect" to connectButton,
                        ),
                ),
        )

    private fun mcpCard(
        state: String = "prepared",
        executed: Boolean = false,
        mcpServerId: String? = "app-linear",
        agentId: String? = "ag-1",
    ) = ThreadActionCard(
        type = ConnectMcpActionCardType,
        state = if (executed) "executed" else state,
        mcpServerId = mcpServerId,
        agentId = agentId,
    )

    @Test
    fun typedActionTypeCapabilitiesAndNonChangingBehaviour() {
        assertEquals(ConnectMcpActionCardType, ActionCardSpecIntent.McpAccountConnect.typedActionType())
        assertTrue(ActionCardSpecIntent.McpAccountConnect.capability in mcpCard().actionCardSpecCapabilitiesFor(RAFT_APP_ACTION_CARD_CAPABILITIES))
        assertFalse(ActionCardSpecIntent.McpAccountConnect.capability in ThreadActionCard(type = "channel:create").actionCardSpecCapabilitiesFor(RAFT_APP_ACTION_CARD_CAPABILITIES))
        assertFalse(connectButton.action.changesCard)

        val relabelled = cardSpec.withChangingButtonsLabelled(ActionCardSpecMsg(key = "actionCard.reconfirm", text = mapOf("en" to "Confirm again")))
        val button = relabelled.spec.elements["connect"] as ActionCardSpecButton
        assertEquals("actionCard.verb.connectMyAccount", button.label.key)
    }

    @Test
    fun pressRoutingAllowsPreparedFrozenAndReconfirmIgnoresEndedAndFallsBackWithoutIds() {
        assertEquals(ThreadActionCardSpecPress.OpenMcpAccountConnect, threadActionCardSpecPress(mcpCard(), cardSpec, "connect"))
        assertEquals(ThreadActionCardSpecPress.OpenMcpAccountConnect, threadActionCardSpecPress(mcpCard(state = "frozen"), cardSpec, "connect"))
        assertEquals(ThreadActionCardSpecPress.OpenMcpAccountConnect, threadActionCardSpecPress(mcpCard(state = "reconfirm_required"), cardSpec, "connect"))

        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(mcpCard(executed = true), cardSpec, "connect"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(mcpCard(state = "expired"), cardSpec, "connect"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(mcpCard(state = "withdrawn"), cardSpec, "connect"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(mcpCard(state = "closed"), cardSpec, "connect"))
        assertEquals(ThreadActionCardSpecPress.Ignore, threadActionCardSpecPress(mcpCard(state = "declined"), cardSpec, "connect"))

        assertEquals(ThreadActionCardSpecPress.OpenInWeb, threadActionCardSpecPress(mcpCard(mcpServerId = null), cardSpec, "connect"))
        assertEquals(ThreadActionCardSpecPress.OpenInWeb, threadActionCardSpecPress(mcpCard(agentId = ""), cardSpec, "connect"))
    }

    @Test
    fun frameButtonStateKeepsViewersOwnEnabledAcrossGatesAndHidesWhenEnded() {
        assertEquals(
            RaftCardButtonState.Enabled,
            actionCardFrameButtonState(
                RaftActionCardFrameState(
                    status = RaftActionCardStatus.Frozen,
                    readOnly = true,
                    blockedReason = "Another server",
                    waitingOnName = "Ava",
                    controlsDisabled = true,
                ),
                "connect",
                connectButton,
            ),
        )
        assertEquals(
            RaftCardButtonState.Busy,
            actionCardFrameButtonState(
                RaftActionCardFrameState(status = RaftActionCardStatus.Prepared, busyElementKey = "connect"),
                "connect",
                connectButton,
            ),
        )
        assertEquals(
            RaftCardButtonState.Disabled,
            actionCardFrameButtonState(
                RaftActionCardFrameState(status = RaftActionCardStatus.Prepared, busyElementKey = "other"),
                "connect",
                connectButton,
            ),
        )
        assertEquals(
            RaftCardButtonState.Hidden,
            actionCardFrameButtonState(
                RaftActionCardFrameState(status = RaftActionCardStatus.Executed),
                "connect",
                connectButton,
            ),
        )
        assertEquals(
            RaftCardButtonState.Hidden,
            actionCardFrameButtonState(
                RaftActionCardFrameState(status = RaftActionCardStatus.Expired),
                "connect",
                connectButton,
            ),
        )
        assertEquals(
            RaftCardButtonState.Hidden,
            actionCardFrameButtonState(
                RaftActionCardFrameState(status = RaftActionCardStatus.Prepared),
                "connect",
                connectButton,
                inSpecOfExecutedCard = true,
            ),
        )
    }

    @Test
    fun treeHelpersStripAndRewriteOpenInWebCleanly() {
        val stripped = cardSpec.spec.withoutMcpAccountConnectButtons()
        assertNull(stripped.elements["connect"])
        assertNull(stripped.elements["actions"])

        val fallback = cardSpec.spec.withMcpAccountConnectAsOpenInWeb()
        val rewritten = fallback.elements["connect"] as ActionCardSpecButton
        assertEquals(ActionCardSpecAction.OpenInWeb, rewritten.action)
        assertEquals(ACTION_CARD_OPEN_IN_WEB_LABEL, rewritten.label)
    }

    @Test
    fun pickerItemsFilterAppBotsUnlessInitialAndOutcomeFormattingReportsWarnings() {
        val agents =
            mapOf(
                "ag-1" to MemberProfile(id = MemberId("ag-1"), displayName = "Atlas", handle = "@atlas", kind = MemberKind.Agent),
                "ag-bot" to MemberProfile(id = MemberId("ag-bot"), displayName = "Linear Bot", handle = "@linear", kind = MemberKind.Agent, managedByAppInstallId = "inst-1"),
                "ag-2" to MemberProfile(id = MemberId("ag-2"), displayName = "Juno", handle = "@juno", kind = MemberKind.Agent),
            )
        val items = mcpModelAgentPickerItems(listOf("ag-1", "ag-bot", "ag-2"), setOf("ag-1"), agents)
        assertEquals(listOf("ag-1", "ag-2"), items.map { it.agentId })
        val itemsWithBotInitial = mcpModelAgentPickerItems(listOf("ag-bot", "ag-1"), setOf("ag-bot"), agents)
        assertEquals(listOf("ag-bot", "ag-1"), itemsWithBotInitial.map { it.agentId })

        val ok =
            formatMcpGiveOutcome(
                outcome = McpGiveOutcome(given = listOf("ag-1", "ag-2")),
                nameOf = { agents[it]?.displayName ?: it },
                connectedText = "Connected.",
                givenTemplate = "Given to __RAFT_MCP_OUTCOME_NAME__.",
                usesAnotherPersonalTemplate = "__RAFT_MCP_OUTCOME_NAME__ personal",
                usesAnotherSharedTemplate = "__RAFT_MCP_OUTCOME_NAME__ shared",
                appOffTemplate = "__RAFT_MCP_OUTCOME_NAME__ off",
                excludedByAdminTemplate = "__RAFT_MCP_OUTCOME_NAME__ excluded",
                notFoundTemplate = "__RAFT_MCP_OUTCOME_NAME__ missing",
                unavailableTemplate = "__RAFT_MCP_OUTCOME_NAME__ unavail",
                otherTemplate = "__RAFT_MCP_OUTCOME_NAME__ other",
            )
        assertEquals("Given to Atlas, Juno.", ok.text)
        assertFalse(ok.warning)

        val partial =
            formatMcpGiveOutcome(
                outcome = McpGiveOutcome(given = listOf("ag-1"), notGiven = listOf(McpNotGiven("ag-2", "uses_another_shared_account"))),
                nameOf = { agents[it]?.displayName ?: it },
                connectedText = "Connected.",
                givenTemplate = "Given to __RAFT_MCP_OUTCOME_NAME__.",
                usesAnotherPersonalTemplate = "__RAFT_MCP_OUTCOME_NAME__ personal",
                usesAnotherSharedTemplate = "__RAFT_MCP_OUTCOME_NAME__ shared",
                appOffTemplate = "__RAFT_MCP_OUTCOME_NAME__ off",
                excludedByAdminTemplate = "__RAFT_MCP_OUTCOME_NAME__ excluded",
                notFoundTemplate = "__RAFT_MCP_OUTCOME_NAME__ missing",
                unavailableTemplate = "__RAFT_MCP_OUTCOME_NAME__ unavail",
                otherTemplate = "__RAFT_MCP_OUTCOME_NAME__ other",
            )
        assertEquals("Given to Atlas. Juno shared", partial.text)
        assertTrue(partial.warning)
    }
}
