package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.agents.AGENT_STATE_HISTORY_READS_EMPTY_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_READS_MORE_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_READS_RETRY_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_READS_TAG
import build.raft.app.agents.AgentStateReadLogUiState
import build.raft.app.agents.SETTINGS_STATE_HISTORY_READS_SECTION_TAG
import build.raft.app.agents.StateReadLogSection
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentStateHistoryRepository
import build.raft.app.data.AgentStateReadAgentRef
import build.raft.app.data.AgentStateReadLogCursor
import build.raft.app.data.AgentStateReadLogEntry
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftAgentStateHistoryApi
import build.raft.app.data.StateHistoryAgent
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.settings.AgentStateReadsSection
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class AgentStateHistoryUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType
    private val fixedTimeContext = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = 1_796_292_000_000L)
    private val serverId = ServerId("server-1")

    private val kirby = StateHistoryAgent(id = "kirby", name = "kirby", displayName = "Kirby")
    private val warden = StateHistoryAgent(id = "warden", name = "warden", displayName = "Warden")

    @BeforeTest
    fun setUpLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun memberAndGuestDoNotSeeServerStateReadsSection() = runRobolectricComposeUiTest {
        var apiCalls = 0
        val repo =
            AgentStateHistoryRepository(
                object : RaftAgentStateHistoryApi {
                    override suspend fun listReads(
                        serverId: ServerId,
                        agentId: String?,
                        before: AgentStateReadLogCursor?,
                        limit: Int,
                    ): HomeNetworkResponse {
                        apiCalls += 1
                        return HomeNetworkResponse(200, """{"reads":[],"nextBefore":null}""")
                    }
                },
            )

        setContent {
            RaftDesignSystemTheme {
                Column(modifier = Modifier.fillMaxSize()) {
                    AgentStateReadsSection(
                        serverId = serverId,
                        serverRole = "member",
                        repository = repo,
                        agents = listOf(kirby, warden),
                        timeContext = fixedTimeContext,
                    )
                    AgentStateReadsSection(
                        serverId = serverId,
                        serverRole = "guest",
                        repository = repo,
                        agents = listOf(kirby, warden),
                        timeContext = fixedTimeContext,
                    )
                }
            }
        }
        waitForIdle()

        onAllNodesWithTag(SETTINGS_STATE_HISTORY_READS_SECTION_TAG).assertCountEquals(0)
        assertEquals(0, apiCalls)
    }

    @Test
    fun adminSeesReadOnlyRoleBasedDescriptionAndReadLogWithNoGrantControls() = runRobolectricComposeUiTest {
        val repo =
            AgentStateHistoryRepository(
                object : RaftAgentStateHistoryApi {
                    override suspend fun listReads(
                        serverId: ServerId,
                        agentId: String?,
                        before: AgentStateReadLogCursor?,
                        limit: Int,
                    ): HomeNetworkResponse =
                        HomeNetworkResponse(
                            200,
                            """{"reads":[{"id":"r-1","reader":{"id":"warden","name":"warden"},"target":{"id":"kirby","name":"kirby"},"from":"2026-12-04T00:00:00.000Z","to":"2026-12-04T01:00:00.000Z","eventCount":1,"readAt":"2026-12-04T01:05:00.000Z"}],"nextBefore":{"readAt":"2026-12-04T01:05:00.000Z","id":"r-1"}}""",
                        )
                },
            )

        setContent {
            RaftDesignSystemTheme {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    AgentStateReadsSection(
                        serverId = serverId,
                        serverRole = "admin",
                        repository = repo,
                        agents = listOf(kirby, warden),
                        timeContext = fixedTimeContext,
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(SETTINGS_STATE_HISTORY_READS_SECTION_TAG).assertIsDisplayed()
        onNodeWithText("Admin agents can read any agent's states and times on this server with raft agent state-history", substring = true)
            .assertIsDisplayed()
        onNodeWithText("Warden → Kirby").assertIsDisplayed()
        onNodeWithText("1 state change", substring = true).assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_READS_MORE_TAG).assertIsDisplayed()
    }

    @Test
    fun forbiddenResponseHidesServerStateReadsSectionCleanly() = runRobolectricComposeUiTest {
        val repo =
            AgentStateHistoryRepository(
                object : RaftAgentStateHistoryApi {
                    override suspend fun listReads(
                        serverId: ServerId,
                        agentId: String?,
                        before: AgentStateReadLogCursor?,
                        limit: Int,
                    ): HomeNetworkResponse = HomeNetworkResponse(403, """{"error":"Forbidden"}""")
                },
            )

        setContent {
            RaftDesignSystemTheme {
                AgentStateReadsSection(
                    serverId = serverId,
                    serverRole = "owner",
                    repository = repo,
                    agents = listOf(kirby, warden),
                    timeContext = fixedTimeContext,
                )
            }
        }
        waitForIdle()

        onAllNodesWithTag(SETTINGS_STATE_HISTORY_READS_SECTION_TAG).assertCountEquals(0)
        onAllNodesWithTag(AGENT_STATE_HISTORY_READS_TAG).assertCountEquals(0)
    }

    @Test
    fun failedLoadShowsRetryAndRecoversToEmptyReadLog() = runRobolectricComposeUiTest {
        val responses =
            ArrayDeque(
                listOf(
                    HomeNetworkResponse(
                        500,
                        """{"error":"boom"}""",
                        responseHeaders = mapOf("X-Trace-Id" to listOf("0123456789abcdef0123456789abcdef")),
                    ),
                    HomeNetworkResponse(200, """{"reads":[],"nextBefore":null}"""),
                ),
            )
        val repo =
            AgentStateHistoryRepository(
                object : RaftAgentStateHistoryApi {
                    override suspend fun listReads(
                        serverId: ServerId,
                        agentId: String?,
                        before: AgentStateReadLogCursor?,
                        limit: Int,
                    ): HomeNetworkResponse = responses.removeFirst()
                },
            )

        setContent {
            RaftDesignSystemTheme {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    AgentStateReadsSection(
                        serverId = serverId,
                        serverRole = "owner",
                        repository = repo,
                        agents = listOf(kirby, warden),
                        timeContext = fixedTimeContext,
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(AGENT_STATE_HISTORY_READS_RETRY_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_READS_RETRY_TAG).performClick()
        waitForIdle()

        onNodeWithTag(AGENT_STATE_HISTORY_READS_EMPTY_TAG).assertIsDisplayed()
    }

    @Test
    fun readLogSectionShowsMoreFailedWarningAndPaginationButton() = runRobolectricComposeUiTest {
        val entry =
            AgentStateReadLogEntry(
                id = "r-2",
                reader = AgentStateReadAgentRef("warden", "Warden"),
                target = AgentStateReadAgentRef("kirby", "Kirby"),
                from = "2026-12-04T00:00:00.000Z",
                to = "2026-12-04T02:00:00.000Z",
                eventCount = 3,
                readAt = "2026-12-04T02:05:00.000Z",
            )
        setContent {
            RaftDesignSystemTheme {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    StateReadLogSection(
                        state =
                            AgentStateReadLogUiState.Ready(
                                reads = listOf(entry),
                                nextBefore = AgentStateReadLogCursor("2026-12-04T02:05:00.000Z", "r-2"),
                                moreFailed = true,
                            ),
                        agentLabel = { it.name },
                        onRetry = {},
                        onLoadMore = {},
                        uiErrorRoute = "settings_agent_state_reads",
                        timeContext = fixedTimeContext,
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("Warden → Kirby").assertIsDisplayed()
        onNodeWithText("3 state changes", substring = true).assertIsDisplayed()
        onNodeWithText("Couldn't load more reads.").assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_READS_MORE_TAG).assertIsDisplayed()
    }

    @Test
    fun loadMoreAppendsPageTwoShowsFailureWarningAndHidesOn403() = runRobolectricComposeUiTest {
        val responses =
            ArrayDeque(
                listOf(
                    HomeNetworkResponse(
                        200,
                        """{"reads":[{"id":"r-1","reader":{"id":"warden","name":"warden"},"target":{"id":"kirby","name":"kirby"},"from":"2026-12-04T00:00:00.000Z","to":"2026-12-04T01:00:00.000Z","eventCount":1,"readAt":"2026-12-04T01:05:00.000Z"}],"nextBefore":{"readAt":"2026-12-04T01:05:00.000Z","id":"r-1"}}""",
                    ),
                    HomeNetworkResponse(500, """{"error":"temporary"}"""),
                    HomeNetworkResponse(
                        200,
                        """{"reads":[{"id":"r-2","reader":{"id":"kirby","name":"kirby"},"target":{"id":"warden","name":"warden"},"from":"2026-12-03T00:00:00.000Z","to":"2026-12-03T01:00:00.000Z","eventCount":2,"readAt":"2026-12-03T01:05:00.000Z"}],"nextBefore":{"readAt":"2026-12-03T01:05:00.000Z","id":"r-2"}}""",
                    ),
                    HomeNetworkResponse(403, """{"error":"Forbidden"}"""),
                ),
            )
        val repo =
            AgentStateHistoryRepository(
                object : RaftAgentStateHistoryApi {
                    override suspend fun listReads(
                        serverId: ServerId,
                        agentId: String?,
                        before: AgentStateReadLogCursor?,
                        limit: Int,
                    ): HomeNetworkResponse = responses.removeFirst()
                },
            )

        setContent {
            RaftDesignSystemTheme {
                Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    AgentStateReadsSection(
                        serverId = serverId,
                        serverRole = "owner",
                        repository = repo,
                        agents = listOf(kirby, warden),
                        timeContext = fixedTimeContext,
                    )
                }
            }
        }
        waitForIdle()

        // First pagination attempt fails -> keeps page 1 + shows warning + keeps Show older reads button.
        onNodeWithTag(AGENT_STATE_HISTORY_READS_MORE_TAG).performClick()
        waitForIdle()
        onNodeWithText("Couldn't load more reads.").assertIsDisplayed()

        // Second pagination attempt succeeds -> appends page 2.
        onNodeWithTag(AGENT_STATE_HISTORY_READS_MORE_TAG).performClick()
        waitForIdle()
        onNodeWithText("Kirby → Warden").assertIsDisplayed()

        // Third pagination attempt returns 403 -> hides section cleanly.
        onNodeWithTag(AGENT_STATE_HISTORY_READS_MORE_TAG).performClick()
        waitForIdle()
        onAllNodesWithTag(SETTINGS_STATE_HISTORY_READS_SECTION_TAG).assertCountEquals(0)
    }
}
