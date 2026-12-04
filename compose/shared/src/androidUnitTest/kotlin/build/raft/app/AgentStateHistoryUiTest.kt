package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.agents.AGENT_STATE_HISTORY_ADD_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_GRANT_CONFIRM_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_GRANT_DISCLOSURE_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_GRANT_READER_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_GRANT_TARGET_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_READS_RETRY_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_RETRY_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_REVOKE_TAG
import build.raft.app.agents.AGENT_STATE_HISTORY_SECTION_TAG
import build.raft.app.agents.AgentStateHistorySection
import build.raft.app.agents.AgentStateHistorySectionScope
import build.raft.app.agents.AgentStateReadLogUiState
import build.raft.app.agents.GrantStateReadDialogSurface
import build.raft.app.agents.LocalAgentStateHistorySectionScope
import build.raft.app.agents.SETTINGS_STATE_HISTORY_GRANTS_NEW_TAG
import build.raft.app.agents.SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG
import build.raft.app.agents.StateReadLogSection
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentStateHistoryRepository
import build.raft.app.data.AgentStateReadAgentRef
import build.raft.app.data.AgentStateReadGrant
import build.raft.app.data.AgentStateReadGrantedBy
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
import build.raft.app.settings.AgentStateHistoryGrantsSection
import build.raft.designsystem.text.RaftText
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

    // Kirby (created by Lee) is read by Warden (created by Rae).
    private val kirby =
        StateHistoryAgent(
            id = "kirby",
            name = "kirby",
            displayName = "Kirby",
            serverId = serverId.value,
            creatorType = "user",
            creatorId = "lee",
        )
    private val warden =
        StateHistoryAgent(
            id = "warden",
            name = "warden",
            displayName = "Warden",
            serverId = serverId.value,
            creatorType = "user",
            creatorId = "rae",
        )
    private val scout =
        StateHistoryAgent(
            id = "scout",
            name = "scout",
            displayName = "Scout",
            serverId = serverId.value,
            creatorType = "user",
            creatorId = "lee",
        )
    private val agents = listOf(kirby, warden, scout)

    private val grantWardenOnKirbyJson =
        """{"id":"grant-1","reader":{"id":"warden","name":"warden"},"target":{"id":"kirby","name":"kirby"},"grantedBy":{"id":"owner","name":"Olive"},"grantedAt":"2026-12-01T09:00:00.000Z"}"""
    private val readWardenOnKirbyJson =
        """{"id":"read-1","reader":{"id":"warden","name":"warden"},"target":{"id":"kirby","name":"kirby"},"from":"2026-12-02T09:00:00.000Z","to":"2026-12-03T09:00:00.000Z","eventCount":4,"readAt":"2026-12-03T09:00:00.000Z"}"""

    @BeforeTest
    fun setup() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    /**
     * Fake server mirroring `packages/server/src/routes/agentStateHistory.ts`:
     * owners/admins see everything; other members see grants and reads whose target they created
     * (reads `?agentId=` for an agent they didn't create returns 403); Guests get 403 everywhere.
     */
    private class RoleAwareFakeApi(
        private val role: String,
        private val userId: String,
        private val agents: List<StateHistoryAgent>,
        private val grantJson: String,
        private val readJson: String,
        private val forceGrantsStatus: Int? = null,
        private val forceReadsStatus: Int? = null,
        private val forceGrantsBody: String? = null,
        private val forceReadsBody: String? = null,
    ) : RaftAgentStateHistoryApi {
        val requests = mutableListOf<String>()

        private val isAdmin = role == "owner" || role == "admin"
        private fun created(agentId: String): Boolean =
            agents.any { it.id == agentId && it.creatorId == userId }

        override suspend fun listGrants(serverId: ServerId, agentId: String?): HomeNetworkResponse {
            requests.add(if (agentId != null) "/grants?agentId=$agentId" else "/grants")
            forceGrantsStatus?.let { return HomeNetworkResponse(code = it, bodyText = forceGrantsBody) }
            forceGrantsBody?.let { return HomeNetworkResponse(code = 200, bodyText = it) }
            if (role == "guest") return HomeNetworkResponse(code = 403, bodyText = """{"code":"forbidden"}""")
            val matchesAgent = agentId == null || agentId == "kirby" || agentId == "warden"
            val visible = matchesAgent && (isAdmin || created("kirby"))
            val body = if (visible) """{"grants":[$grantJson]}""" else """{"grants":[]}"""
            return HomeNetworkResponse(code = 200, bodyText = body)
        }

        override suspend fun createGrant(serverId: ServerId, body: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 403, bodyText = """{"code":"state_history_grant_forbidden"}""")

        override suspend fun revokeGrant(serverId: ServerId, grantId: String): HomeNetworkResponse =
            HomeNetworkResponse(code = 200, bodyText = """{"ok":true,"revoked":true}""")

        override suspend fun listReads(
            serverId: ServerId,
            agentId: String?,
            before: AgentStateReadLogCursor?,
            limit: Int,
        ): HomeNetworkResponse {
            requests.add(if (agentId != null) "/reads?agentId=$agentId" else "/reads")
            forceReadsStatus?.let { return HomeNetworkResponse(code = it, bodyText = forceReadsBody) }
            forceReadsBody?.let { return HomeNetworkResponse(code = 200, bodyText = it) }
            if (role == "guest") return HomeNetworkResponse(code = 403, bodyText = """{"code":"forbidden"}""")
            if (!isAdmin && agentId != null && !created(agentId)) {
                return HomeNetworkResponse(code = 403, bodyText = """{"code":"state_history_reads_forbidden"}""")
            }
            val matchesTarget = agentId == null || agentId == "kirby"
            val visible = matchesTarget && (isAdmin || created("kirby"))
            val body = if (visible) """{"reads":[$readJson],"nextBefore":null}""" else """{"reads":[],"nextBefore":null}"""
            return HomeNetworkResponse(code = 200, bodyText = body)
        }
    }

    @Test
    fun ownerSeesProfileSectionWithAddAndRevokeAndAdminSectionWithNewGrant() = runRobolectricComposeUiTest {
        assertOwnerOrAdminRole("owner")
    }

    @Test
    fun adminSeesProfileSectionWithAddAndRevokeAndAdminSectionWithNewGrant() = runRobolectricComposeUiTest {
        assertOwnerOrAdminRole("admin")
    }

    private fun androidx.compose.ui.test.ComposeUiTest.assertOwnerOrAdminRole(role: String) {
        val api = RoleAwareFakeApi(role, "olive", agents, grantWardenOnKirbyJson, readWardenOnKirbyJson)
        val repo = AgentStateHistoryRepository(api)
        val scope =
            AgentStateHistorySectionScope(
                repository = repo,
                serverId = serverId,
                serverRole = role,
                currentUserId = "olive",
                boundedProjection = false,
                targetAgent = kirby,
                serverAgents = agents,
                timeContext = fixedTimeContext,
            )
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalAgentStateHistorySectionScope provides scope) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        AgentStateHistorySection(agentId = kirby.id) { content -> content() }
                        AgentStateHistoryGrantsSection(
                            serverId = serverId,
                            serverRole = role,
                            repository = repo,
                            agents = agents,
                            timeContext = fixedTimeContext,
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(AGENT_STATE_HISTORY_SECTION_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_ADD_TAG).assertIsDisplayed()
        onNodeWithTag(SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG).assertIsDisplayed()
        onNodeWithTag(SETTINGS_STATE_HISTORY_GRANTS_NEW_TAG).assertIsDisplayed()
        onAllNodesWithTag(AGENT_STATE_HISTORY_REVOKE_TAG).assertCountEquals(2)
        assertEquals(
            listOf("/grants", "/grants?agentId=kirby", "/reads", "/reads?agentId=kirby"),
            api.requests.sorted(),
        )
    }

    @Test
    fun targetCreatorSeesRevokeOnlyAndNoAdminSection() = runRobolectricComposeUiTest {
        val api = RoleAwareFakeApi("member", "lee", agents, grantWardenOnKirbyJson, readWardenOnKirbyJson)
        val repo = AgentStateHistoryRepository(api)
        val scope =
            AgentStateHistorySectionScope(
                repository = repo,
                serverId = serverId,
                serverRole = "member",
                currentUserId = "lee",
                boundedProjection = false,
                targetAgent = kirby,
                serverAgents = agents,
                timeContext = fixedTimeContext,
            )
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalAgentStateHistorySectionScope provides scope) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        AgentStateHistorySection(agentId = kirby.id) { content -> content() }
                        AgentStateHistoryGrantsSection(
                            serverId = serverId,
                            serverRole = "member",
                            repository = repo,
                            agents = agents,
                            timeContext = fixedTimeContext,
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag(AGENT_STATE_HISTORY_SECTION_TAG).assertIsDisplayed()
        onAllNodesWithTag(AGENT_STATE_HISTORY_ADD_TAG).assertCountEquals(0)
        onAllNodesWithTag(AGENT_STATE_HISTORY_REVOKE_TAG).assertCountEquals(1)
        onAllNodesWithTag(SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG).assertCountEquals(0)
        assertEquals(listOf("/grants?agentId=kirby", "/reads?agentId=kirby"), api.requests.sorted())
    }

    @Test
    fun otherMemberMakesNoRequestsAndSeesNoSections() = runRobolectricComposeUiTest {
        val api = RoleAwareFakeApi("member", "sam", agents, grantWardenOnKirbyJson, readWardenOnKirbyJson)
        val repo = AgentStateHistoryRepository(api)
        val scope =
            AgentStateHistorySectionScope(
                repository = repo,
                serverId = serverId,
                serverRole = "member",
                currentUserId = "sam",
                boundedProjection = false,
                targetAgent = kirby,
                serverAgents = agents,
                timeContext = fixedTimeContext,
            )
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalAgentStateHistorySectionScope provides scope) {
                    Column(Modifier.fillMaxSize()) {
                        AgentStateHistorySection(agentId = kirby.id) { content -> content() }
                        AgentStateHistoryGrantsSection(
                            serverId = serverId,
                            serverRole = "member",
                            repository = repo,
                            agents = agents,
                            timeContext = fixedTimeContext,
                        )
                    }
                }
            }
        }
        waitForIdle()
        onAllNodesWithTag(AGENT_STATE_HISTORY_SECTION_TAG).assertCountEquals(0)
        onAllNodesWithTag(SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG).assertCountEquals(0)
        assertEquals(emptyList(), api.requests)
    }

    @Test
    fun guestEvenIfCreatorMakesNoRequestsAndSeesNoSections() = runRobolectricComposeUiTest {
        val api = RoleAwareFakeApi("guest", "lee", agents, grantWardenOnKirbyJson, readWardenOnKirbyJson)
        val repo = AgentStateHistoryRepository(api)
        val scope =
            AgentStateHistorySectionScope(
                repository = repo,
                serverId = serverId,
                serverRole = "guest",
                currentUserId = "lee",
                boundedProjection = false,
                targetAgent = kirby,
                serverAgents = agents,
                timeContext = fixedTimeContext,
            )
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalAgentStateHistorySectionScope provides scope) {
                    Column(Modifier.fillMaxSize()) {
                        AgentStateHistorySection(agentId = kirby.id) { content -> content() }
                        AgentStateHistoryGrantsSection(
                            serverId = serverId,
                            serverRole = "guest",
                            repository = repo,
                            agents = agents,
                            timeContext = fixedTimeContext,
                        )
                    }
                }
            }
        }
        waitForIdle()
        onAllNodesWithTag(AGENT_STATE_HISTORY_SECTION_TAG).assertCountEquals(0)
        onAllNodesWithTag(SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG).assertCountEquals(0)
        assertEquals(emptyList(), api.requests)
    }

    @Test
    fun readersCreatorOnReadersProfileGetsEmptyAnswersAndHidesSection() = runRobolectricComposeUiTest {
        val api = RoleAwareFakeApi("member", "rae", agents, grantWardenOnKirbyJson, readWardenOnKirbyJson)
        val repo = AgentStateHistoryRepository(api)
        val scope =
            AgentStateHistorySectionScope(
                repository = repo,
                serverId = serverId,
                serverRole = "member",
                currentUserId = "rae",
                boundedProjection = false,
                targetAgent = warden,
                serverAgents = agents,
                timeContext = fixedTimeContext,
            )
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalAgentStateHistorySectionScope provides scope) {
                    Column(Modifier.fillMaxSize()) {
                        AgentStateHistorySection(agentId = warden.id) { content -> content() }
                        AgentStateHistoryGrantsSection(
                            serverId = serverId,
                            serverRole = "member",
                            repository = repo,
                            agents = agents,
                            timeContext = fixedTimeContext,
                        )
                    }
                }
            }
        }
        waitForIdle()
        assertEquals(listOf("/grants?agentId=warden", "/reads?agentId=warden"), api.requests.sorted())
        onAllNodesWithTag(AGENT_STATE_HISTORY_SECTION_TAG).assertCountEquals(0)
        onAllNodesWithTag(AGENT_STATE_HISTORY_REVOKE_TAG).assertCountEquals(0)
        onAllNodesWithTag(SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG).assertCountEquals(0)
    }

    @Test
    fun forbiddenResponseHidesBothProfileAndAdminSectionsCleanly() = runRobolectricComposeUiTest {
        val api =
            RoleAwareFakeApi(
                role = "owner",
                userId = "olive",
                agents = agents,
                grantJson = grantWardenOnKirbyJson,
                readJson = readWardenOnKirbyJson,
                forceReadsStatus = 403,
            )
        val repo = AgentStateHistoryRepository(api)
        val scope =
            AgentStateHistorySectionScope(
                repository = repo,
                serverId = serverId,
                serverRole = "owner",
                currentUserId = "olive",
                boundedProjection = false,
                targetAgent = kirby,
                serverAgents = agents,
                timeContext = fixedTimeContext,
            )
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalAgentStateHistorySectionScope provides scope) {
                    Column(Modifier.fillMaxSize()) {
                        AgentStateHistorySection(agentId = kirby.id) { content -> content() }
                        AgentStateHistoryGrantsSection(
                            serverId = serverId,
                            serverRole = "owner",
                            repository = repo,
                            agents = agents,
                            timeContext = fixedTimeContext,
                        )
                    }
                }
            }
        }
        waitForIdle()
        onAllNodesWithTag(AGENT_STATE_HISTORY_SECTION_TAG).assertCountEquals(0)
        onAllNodesWithTag(SETTINGS_STATE_HISTORY_GRANTS_SECTION_TAG).assertCountEquals(0)
    }

    @Test
    fun malformedResponseFailsOnlySectionAndNeverCrashesProfile() = runRobolectricComposeUiTest {
        val api =
            RoleAwareFakeApi(
                role = "owner",
                userId = "olive",
                agents = agents,
                grantJson = grantWardenOnKirbyJson,
                readJson = readWardenOnKirbyJson,
                forceGrantsBody = "<html>proxy page</html>",
                forceReadsBody = """{"unexpected":true}""",
            )
        val repo = AgentStateHistoryRepository(api)
        val scope =
            AgentStateHistorySectionScope(
                repository = repo,
                serverId = serverId,
                serverRole = "owner",
                currentUserId = "olive",
                boundedProjection = false,
                targetAgent = kirby,
                serverAgents = agents,
                timeContext = fixedTimeContext,
            )
        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalAgentStateHistorySectionScope provides scope) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        RaftText(text = "Profile intact", modifier = Modifier.testTag("profile-intact-sentinel"))
                        AgentStateHistorySection(agentId = kirby.id) { content -> content() }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("profile-intact-sentinel").assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_SECTION_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_RETRY_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_READS_RETRY_TAG).assertIsDisplayed()
        onNodeWithText("Couldn't load who can read the state history.").assertIsDisplayed()
        onNodeWithText("Couldn't load the read log.").assertIsDisplayed()
    }

    @Test
    fun grantDialogSurfaceShowsPrePickDisclosureAndDisablesConfirmUntilSelection() = runRobolectricComposeUiTest {
        val existingGrants =
            listOf(
                AgentStateReadGrant(
                    id = "grant-1",
                    reader = AgentStateReadAgentRef("warden", "warden"),
                    target = AgentStateReadAgentRef("kirby", "kirby"),
                    grantedBy = AgentStateReadGrantedBy("owner", "Olive"),
                    grantedAt = "2026-12-01T09:00:00.000Z",
                ),
            )
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize()) {
                    // Settings > Administration two-picker mode
                    GrantStateReadDialogSurface(
                        serverId = serverId.value,
                        agents = agents,
                        grants = existingGrants,
                        fixedTarget = null,
                        granting = false,
                        errorMessage = null,
                        errorTraceId = null,
                        uiErrorRoute = "settings_agent_state_history_grants",
                        onDismiss = {},
                        onConfirm = { _, _ -> },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag(AGENT_STATE_HISTORY_GRANT_TARGET_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_GRANT_READER_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_GRANT_DISCLOSURE_TAG).assertIsDisplayed()
        onNodeWithTag(AGENT_STATE_HISTORY_GRANT_CONFIRM_TAG).assertIsNotEnabled()
    }

    @Test
    fun readLogUsesRussianPluralFormsForOneFewAndMany() = runRobolectricComposeUiTest {
        StringDesc.localeType = AppLocale.Russian.stringDescLocaleType
        val reads =
            listOf(
                AgentStateReadLogEntry(
                    id = "r-1",
                    reader = AgentStateReadAgentRef("warden", "Warden"),
                    target = AgentStateReadAgentRef("kirby", "Kirby"),
                    from = "2026-12-02T09:00:00.000Z",
                    to = "2026-12-03T09:00:00.000Z",
                    eventCount = 1,
                    readAt = "2026-12-03T09:05:00.000Z",
                ),
                AgentStateReadLogEntry(
                    id = "r-2",
                    reader = AgentStateReadAgentRef("warden", "Warden"),
                    target = AgentStateReadAgentRef("kirby", "Kirby"),
                    from = "2026-12-02T09:00:00.000Z",
                    to = "2026-12-03T09:00:00.000Z",
                    eventCount = 2,
                    readAt = "2026-12-03T09:04:00.000Z",
                ),
                AgentStateReadLogEntry(
                    id = "r-5",
                    reader = AgentStateReadAgentRef("warden", "Warden"),
                    target = AgentStateReadAgentRef("kirby", "Kirby"),
                    from = "2026-12-02T09:00:00.000Z",
                    to = "2026-12-03T09:00:00.000Z",
                    eventCount = 5,
                    readAt = "2026-12-03T09:03:00.000Z",
                ),
            )
        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    StateReadLogSection(
                        state = AgentStateReadLogUiState.Ready(reads = reads, nextBefore = null),
                        showTarget = true,
                        agentLabel = { it.name },
                        onRetry = {},
                        onLoadMore = {},
                        uiErrorRoute = "settings_agent_state_history_grants",
                        timeContext = fixedTimeContext,
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("1 смена состояния", substring = true).assertIsDisplayed()
        onNodeWithText("2 смены состояния", substring = true).assertIsDisplayed()
        onNodeWithText("5 смен состояния", substring = true).assertIsDisplayed()
    }
}
