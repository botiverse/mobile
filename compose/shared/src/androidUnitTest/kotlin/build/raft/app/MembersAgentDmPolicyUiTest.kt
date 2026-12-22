@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.base.BridgeModule
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDmPolicyDirection
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftAgentsApi
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.data.SharedServerMembersState
import build.raft.app.members.AGENT_DM_POLICY_FAILED_TAG
import build.raft.app.members.AGENT_DM_POLICY_SECTION_TAG
import build.raft.app.members.MembersAgentChatTab
import build.raft.app.members.agentDmPolicySelectTag
import build.raft.app.model.MemberId
import build.raft.app.model.RaftTimeContext
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import java.lang.reflect.Proxy
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import build.raft.app.compat.json.JSONObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The agent page's Channels & DMs › Can send / Can receive (`agent_dm_policy_v0`,
 * `#wg-mobile-sync:#588`, web `AgentDmPolicyControls.tsx`, botiverse/slock `bdc6574ed`), on a real
 * composition of [MembersAgentChatTab] for an agent with no channels and no DMs.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MembersAgentDmPolicyUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val unused =
        Proxy.newProxyInstance(RaftAgentsApi::class.java.classLoader, arrayOf(RaftAgentsApi::class.java)) { _, method, _ ->
            error("unused: ${method.name}")
        } as RaftAgentsApi

    /** `AgentDmPolicySettings` as `GET /api/agents/:id/dm-policy` sends it (slock `packages/shared/src/index.ts:8324`). */
    private val defaults =
        """{"sendOverride":null,"receiveOverride":null,"serverSendDefault":true,"serverReceiveDefault":false,""" +
            """"effectiveSend":true,"effectiveReceive":false,"canManage":true}"""

    private inner class FakeApi(
        var getResponse: HomeNetworkResponse = HomeNetworkResponse(code = 200, bodyText = defaults),
    ) : RaftAgentsApi by unused {
        var getCalls = 0
        val patchBodies = mutableListOf<String>()
        var patchAnswer: CompletableDeferred<HomeNetworkResponse>? = null

        override suspend fun agentDmPolicy(agentId: MemberId): HomeNetworkResponse {
            getCalls += 1
            return getResponse
        }

        override suspend fun updateAgentDmPolicy(agentId: MemberId, body: String): HomeNetworkResponse {
            patchBodies += body
            return patchAnswer?.await() ?: HomeNetworkResponse(code = 200, bodyText = defaults)
        }
    }

    // MembersAgentChatTab's live time context reads LocalActivity + Utils.bridgeModule(pager.pagerId).
    private val livePager =
        object : Pager() {}.apply {
            pagerId = "members-agent-dm-policy"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest fun registerPager() = PagerManager.register(livePager)

    @AfterTest fun unregisterPager() = PagerManager.unregister(livePager)

    private val agent = MemberId("agent-1")
    private val noChannelsNoDms =
        AgentDetailSnapshot(agentId = agent, directMessages = emptyList(), reminders = emptyList(), activity = emptyList())

    private val timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = 20_000L, nowEpochMillis = 1_728_000_000_000L)

    /** What the page host provides: its live page and a fixed time context. */
    @androidx.compose.runtime.Composable
    private fun Host(content: @androidx.compose.runtime.Composable () -> Unit) {
        RaftTheme(appearance = RaftAppearance.Light) {
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(livePager),
                LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
                content = content,
            )
        }
    }

    private fun ComposeUiTest.showChatTab(api: FakeApi, enabled: Boolean) {
        setContent {
            Host {
                MembersAgentChatTab(
                    detail = noChannelsNoDms,
                    currentServerId = "server-1",
                    serverMembersState = SharedServerMembersState(),
                    timeContext = timeContext,
                    pageVisibleTick = 0,
                    agentDmPolicyEnabled = enabled,
                    agentsApiClient = RaftAgentsApiClient(api),
                )
            }
        }
    }

    private fun ComposeUiTest.selectShows(direction: AgentDmPolicyDirection, label: String): Boolean =
        onAllNodes(hasText(label) and hasAnyAncestor(hasTestTag(agentDmPolicySelectTag(direction))))
            .fetchSemanticsNodes()
            .isNotEmpty()

    private fun ComposeUiTest.exists(tag: String): Boolean =
        onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun withTheFlagOffThePageIsUnchangedAndAsksNothing() = runRobolectricComposeUiTest {
        val api = FakeApi()
        showChatTab(api, enabled = false)
        waitForIdle()
        assertEquals(0, api.getCalls)
        assertEquals(false, exists(AGENT_DM_POLICY_SECTION_TAG))
        assertEquals(false, exists(AGENT_DM_POLICY_FAILED_TAG))
    }

    @Test
    fun withTheFlagOnAnAgentWithNoChatsShowsItsDefaults() = runRobolectricComposeUiTest {
        val api = FakeApi()
        showChatTab(api, enabled = true)
        waitUntil { exists(AGENT_DM_POLICY_SECTION_TAG) && selectShows(AgentDmPolicyDirection.Receive, "Default (off)") }
        assertEquals(1, api.getCalls)
        onNodeWithText("Can send").assertExists()
        onNodeWithText("Can receive").assertExists()
        assertEquals(true, selectShows(AgentDmPolicyDirection.Send, "Default (on)"))
        onNodeWithText(
            "Past DMs stay readable. If only one side is off, the DM goes one way. Default is set in Settings › Administration."
        ).assertExists()
    }

    @Test
    fun forbiddenOrNotFoundHidesTheSectionQuietly() = runRobolectricComposeUiTest {
        // 403: not this agent's creator or an owner/admin; 404: flag off on the server or agent gone.
        val forbidden = FakeApi(HomeNetworkResponse(code = 403, bodyText = null, errorBodyText = """{"code":"insufficient_role","error":"x"}"""))
        val notFound = FakeApi(HomeNetworkResponse(code = 404, bodyText = null, errorBodyText = """{"error":"Agent not found"}"""))
        setContent {
            Host {
                Column {
                    for (api in listOf(forbidden, notFound)) {
                        MembersAgentChatTab(
                            detail = noChannelsNoDms,
                            currentServerId = "server-1",
                            serverMembersState = SharedServerMembersState(),
                            timeContext = timeContext,
                            pageVisibleTick = 0,
                            agentDmPolicyEnabled = true,
                            agentsApiClient = RaftAgentsApiClient(api),
                        )
                    }
                }
            }
        }
        waitUntil { forbidden.getCalls == 1 && notFound.getCalls == 1 }
        waitForIdle()
        assertEquals(false, exists(AGENT_DM_POLICY_SECTION_TAG))
        assertEquals(false, exists(AGENT_DM_POLICY_FAILED_TAG))
    }

    @Test
    fun aChoiceSendsItsOverrideAndAFailedSaveGoesBackWithTheReason() = runRobolectricComposeUiTest {
        val api = FakeApi()
        showChatTab(api, enabled = true)
        // "Default (off)" only shows once the settings arrived (before that every select reads Default (on)).
        waitUntil { selectShows(AgentDmPolicyDirection.Receive, "Default (off)") }

        val answer = CompletableDeferred<HomeNetworkResponse>()
        api.patchAnswer = answer
        onNodeWithTag(agentDmPolicySelectTag(AgentDmPolicyDirection.Send)).performClick()
        onNodeWithText("Off").performClick()
        waitUntil { api.patchBodies.size == 1 }
        val body = Json.parseToJsonElement(api.patchBodies.single()).jsonObject
        assertEquals(setOf("sendOverride"), body.keys)
        assertEquals(JsonPrimitive(false), body["sendOverride"])
        // Shown at once, before the server answers.
        waitUntil { selectShows(AgentDmPolicyDirection.Send, "Off") }

        answer.complete(HomeNetworkResponse(code = 500, bodyText = null, errorBodyText = """{"error":"boom"}"""))
        waitUntil { selectShows(AgentDmPolicyDirection.Send, "Default (on)") }
        onNodeWithText("Failed to update agent DM settings").assertExists()
        assertEquals(true, exists(AGENT_DM_POLICY_SECTION_TAG))
    }
}
