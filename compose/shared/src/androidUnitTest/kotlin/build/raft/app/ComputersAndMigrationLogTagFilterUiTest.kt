package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentMigrationLog
import build.raft.app.data.AgentMigrationLogEntry
import build.raft.app.data.AgentMigrationLogFilters
import build.raft.app.data.AgentMigrationLogLoad
import build.raft.app.data.AgentMigrationLogMachine
import build.raft.app.data.AgentMigrationLogOutcome
import build.raft.app.data.AppLocale
import build.raft.app.data.ComputersRackView
import build.raft.app.data.agentMigrationLogNodes
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [build.raft.designsystem.components.RaftComboboxTagFilter] coverage for Computers Runtime and
 * Migration Log (Agents, Computers, Result), plus named Clear-filter and Remove-tag copy across
 * all 8 locales (`botiverse/slock#18008` / `botiverse/slock#17961`).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1280dp-h900dp-xxhdpi")
class ComputersAndMigrationLogTagFilterUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun computersRuntimeTagFilterSelectsWithoutSearchRemovesPerTagAndClearsWithNamedLabel() =
        runRobolectricComposeUiTest {
            val runtimeOptions =
                listOf(
                    RaftComputersRackRuntimeFilter.Claude,
                    RaftComputersRackRuntimeFilter.Codex,
                    RaftComputersRackRuntimeFilter.Other,
                )
            var filters by mutableStateOf(RaftComputersRackFilters())

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val state = RaftComputersRackToolbarState(serverId = "server-1", filters = filters)
                val model =
                    RaftComputersRackToolbarModel(
                        runtimeOptions = runtimeOptions,
                        filters = filters,
                        sort = null,
                        sortMenuSections = listOf(listOf(null)),
                    )
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        RaftComputersTheme {
                            RaftComputersRackToolbar(
                                state = state,
                                model = model,
                                onIntent = { intent ->
                                    filters =
                                        when (intent) {
                                            is RaftComputersRackToolbarIntent.SetRuntimes -> filters.copy(runtimes = intent.runtimes)
                                            RaftComputersRackToolbarIntent.ClearFilters -> RaftComputersRackFilters()
                                            else -> filters
                                        }
                                },
                                view = ComputersRackView.Cards,
                                onAddComputer = null,
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // Unset: Runtime trigger opens a multi-select list with NO search input (toolbar search is the only text field).
            val textFieldsBefore = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size
            onNodeWithTag("${RaftComputersRackTags.Runtime}-trigger").performClick()
            waitForIdle()
            assertEquals(
                textFieldsBefore,
                onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size,
                "Computers Runtime filter must not render a search input",
            )

            // Pick Codex then Claude Code: tags stay in chosen order.
            onNodeWithTag("${RaftComputersRackTags.Runtime}-codex").performClick()
            waitForIdle()
            onNodeWithTag("${RaftComputersRackTags.Runtime}-claude").performClick()
            waitForIdle()
            assertEquals(listOf(RaftComputersRackRuntimeFilter.Codex, RaftComputersRackRuntimeFilter.Claude), filters.runtimes)

            // Trigger lists every chosen runtime; each tag has its own remove ×; clear × names Runtime.
            onNodeWithContentDescription("Runtime: Codex, Claude Code").assertExists()
            onNodeWithContentDescription("Remove Codex").assertExists()
            onNodeWithContentDescription("Remove Claude Code").assertExists()
            onNodeWithContentDescription("Clear Runtime").assertExists()

            // Per-tag removal drops only Codex.
            onNodeWithContentDescription("Remove Codex").performClick()
            waitForIdle()
            assertEquals(listOf(RaftComputersRackRuntimeFilter.Claude), filters.runtimes)
            onNodeWithContentDescription("Runtime: Claude Code").assertExists()

            // Named clear × resets the filter and disappears.
            onNodeWithContentDescription("Clear Runtime").performClick()
            waitForIdle()
            assertTrue(filters.runtimes.isEmpty())
            onNodeWithContentDescription("Clear Runtime").assertDoesNotExist()
        }

    @Test
    fun migrationLogTagFiltersSupportAgentsComputersShortCodeTagAndSearchlessResult() =
        runRobolectricComposeUiTest {
            val machines =
                listOf(
                    AgentMigrationLogMachine("mig-hx1", "hetzner-ax42-1", hostProvider = "hetzner"),
                    AgentMigrationLogMachine("mig-studio", "mac-studio-2", deviceClass = "desktop"),
                )
            val entries =
                listOf(
                    AgentMigrationLogEntry(
                        migrationRef = "m-1",
                        agentId = "a-kirby",
                        sourceMachineId = "mig-hx1",
                        sourceMachineName = "hetzner-ax42-1",
                        toCloud = false,
                        targetMachineId = "mig-studio",
                        targetMachineName = "mac-studio-2",
                        initiatedBy = null,
                        outcome = AgentMigrationLogOutcome.Completed,
                        startedAt = "2026-10-11T08:00:00.000Z",
                        endedAt = "2026-10-11T08:03:00.000Z",
                        failureKind = null,
                    ),
                    AgentMigrationLogEntry(
                        migrationRef = "m-2",
                        agentId = "a-atlas",
                        sourceMachineId = "mig-studio",
                        sourceMachineName = "mac-studio-2",
                        toCloud = false,
                        targetMachineId = "mig-hx1",
                        targetMachineName = "hetzner-ax42-1",
                        initiatedBy = null,
                        outcome = AgentMigrationLogOutcome.Failed,
                        startedAt = "2026-10-12T08:00:00.000Z",
                        endedAt = "2026-10-12T08:02:00.000Z",
                        failureKind = null,
                    ),
                )
            val nodes = agentMigrationLogNodes(entries, machines).associateBy { it.id }
            val hx1 = nodes.getValue("mig-hx1")
            val studio = nodes.getValue("mig-studio")
            val hx1Full = "${hx1.code} · ${hx1.name}"
            val studioFull = "${studio.code} · ${studio.name}"
            val agents =
                mapOf(
                    "a-kirby" to AgentMigrationLogAgent("a-kirby", "Kirby", "mig-studio"),
                    "a-atlas" to AgentMigrationLogAgent("a-atlas", "Atlas", "mig-hx1"),
                )
            var state by mutableStateOf(
                AgentMigrationLogState(
                    load = AgentMigrationLogLoad.Loaded(AgentMigrationLog(entries, truncated = false)),
                    // Table view avoids Robolectric JDK 17 PathIterator/java.nio restrictions in AgentMigrationChord.
                    view = AgentMigrationLogView.Table,
                ),
            )

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    AgentMigrationLogScreen(
                        state = state,
                        machines = machines,
                        agents = agents,
                        wide = true,
                        onIntent = { intent ->
                            state =
                                when (intent) {
                                    is AgentMigrationLogIntent.SetFilters -> state.copy(filters = intent.filters)
                                    is AgentMigrationLogIntent.SetView -> state.copy(view = intent.view)
                                    is AgentMigrationLogIntent.Search -> state.copy(query = intent.query)
                                    else -> state
                                }
                        },
                        onOpenAgent = {},
                        onOpenPerson = {},
                        onCopy = {},
                        onBack = {},
                        avatar = { _, size -> Box(Modifier.size(size).background(RaftTheme.colors.fillMuted)) },
                    )
                }
            }
            waitForIdle()

            // Result (Outcome) has three fixed values and NO search row (slock#17961): table search stays the only text field.
            val textFieldsBefore = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size
            onNodeWithTag("${AgentMigrationLogTags.OutcomeFilter}-trigger").performClick()
            waitForIdle()
            assertEquals(textFieldsBefore, onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size, "Result filter has no search input")
            onNodeWithTag("${AgentMigrationLogTags.OutcomeFilter}-completed").performClick()
            waitForIdle()
            onNodeWithTag("${AgentMigrationLogTags.OutcomeFilter}-failed").performClick()
            waitForIdle()
            onNodeWithContentDescription("Result: Succeeded, Failed").assertExists()
            onNodeWithContentDescription("Remove Succeeded").performClick()
            waitForIdle()
            assertEquals(listOf(AgentMigrationLogOutcome.Failed), state.filters.outcomes)
            onNodeWithContentDescription("Clear Result").performClick()
            waitForIdle()
            assertTrue(state.filters.outcomes.isEmpty())

            // Agents keeps its search row, shows removable tags, and clears via named button.
            onNodeWithTag("${AgentMigrationLogTags.AgentsFilter}-trigger").performClick()
            waitForIdle()
            assertEquals(textFieldsBefore + 1, onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size, "Agents filter renders a search input")
            onNodeWithTag("${AgentMigrationLogTags.AgentsFilter}-a-kirby").performClick()
            waitForIdle()
            onNodeWithTag("${AgentMigrationLogTags.AgentsFilter}-a-atlas").performClick()
            waitForIdle()
            onNodeWithContentDescription("Agents: Kirby, Atlas").assertExists()
            onNodeWithContentDescription("Remove Kirby").performClick()
            waitForIdle()
            assertEquals(listOf("a-atlas"), state.filters.agents)
            onNodeWithContentDescription("Clear Agents").performClick()
            waitForIdle()
            assertTrue(state.filters.agents.isEmpty())

            // Computers tag displays short code alone; trigger name and per-tag remove × keep code · name (slock#18008).
            state = state.copy(filters = AgentMigrationLogFilters(computers = listOf("mig-hx1", "mig-studio")))
            waitForIdle()
            onNodeWithContentDescription("Computers: $hx1Full, $studioFull").assertExists()
            onAllNodes(hasTestTag(AgentMigrationLogTags.ComputersFilter)).assertCountEquals(1)
            // Merged tree excludes the silent SubcomposeLayout ruler slot and verifies only the short code renders.
            onNode(hasText(hx1.code) and hasAnyAncestor(hasTestTag(AgentMigrationLogTags.ComputersFilter))).assertExists()
            onNode(hasText(studio.code) and hasAnyAncestor(hasTestTag(AgentMigrationLogTags.ComputersFilter))).assertExists()
            onAllNodes(hasText(hx1Full) and hasAnyAncestor(hasTestTag(AgentMigrationLogTags.ComputersFilter)))
                .assertCountEquals(0)
            onNodeWithContentDescription("Remove $hx1Full").performClick()
            waitForIdle()
            assertEquals(listOf("mig-studio"), state.filters.computers)
            onNodeWithContentDescription("Computers: $studioFull").assertExists()
            onNodeWithContentDescription("Clear Computers").performClick()
            waitForIdle()
            assertTrue(state.filters.computers.isEmpty())
            onNodeWithContentDescription("Clear Computers").assertDoesNotExist()
        }

    @Test
    fun namedClearAndRemoveLabelsLocalizeAcrossAllEightLocales() =
        runRobolectricComposeUiTest {
            val runtimeOptions = listOf(RaftComputersRackRuntimeFilter.Codex)
            val filters = RaftComputersRackFilters(runtimes = listOf(RaftComputersRackRuntimeFilter.Codex))

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                val state = RaftComputersRackToolbarState(serverId = "server-1", filters = filters)
                val model =
                    RaftComputersRackToolbarModel(
                        runtimeOptions = runtimeOptions,
                        filters = filters,
                        sort = null,
                        sortMenuSections = listOf(listOf(null)),
                    )
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        RaftComputersTheme {
                            RaftComputersRackToolbar(
                                state = state,
                                model = model,
                                onIntent = {},
                                view = ComputersRackView.Cards,
                                onAddComputer = null,
                            )
                        }
                    }
                }
            }

            val expectedByLocale =
                listOf(
                    Triple("en", "Clear Runtime", "Remove Codex"),
                    Triple("es", "Quitar filtro de Runtime", "Quitar Codex"),
                    Triple("ja", "ランタイムの絞り込みを解除", "Codex を削除"),
                    Triple("ko", "런타임 필터 지우기", "‘Codex’ 제거"),
                    Triple("pt-BR", "Limpar filtro de Runtime", "Remover Codex"),
                    Triple("ru", "Сбросить фильтр «Среда»", "Убрать «Codex»"),
                    Triple("zh-CN", "清除运行时筛选", "移除 Codex"),
                    Triple("zh-TW", "清除執行環境篩選", "移除 Codex"),
                )
            expectedByLocale.forEach { (localeTag, expectedClear, expectedRemove) ->
                StringDesc.localeType = StringDesc.LocaleType.Custom(localeTag)
                waitForIdle()
                onNodeWithContentDescription(expectedClear).assertExists()
                onNodeWithContentDescription(expectedRemove).assertExists()
            }
        }
}
