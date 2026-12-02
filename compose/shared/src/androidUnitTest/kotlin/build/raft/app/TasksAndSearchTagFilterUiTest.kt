package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.SearchScope
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.data.SharedHomeSearchSavedIntent
import build.raft.app.data.TasksPageQuery
import build.raft.app.data.TasksPageScope
import build.raft.app.data.TasksQueryIntent
import build.raft.app.data.TasksQueryState
import build.raft.app.data.TasksUnassignedAssigneeFilterId
import build.raft.app.data.TasksViewMode
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.tasksIdentityFilterId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.TaskStatus
import build.raft.app.resources.StringDesc
import build.raft.app.settings.SharedHomeSearchFilters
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
 * Option C [build.raft.designsystem.components.RaftComboboxTagFilter] coverage for Tasks
 * (Channels & DMs, Status, Creator, Assignee) and Search (Scope), matching `botiverse/slock#17982`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1280dp-h900dp-xxhdpi")
class TasksAndSearchTagFilterUiTest {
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

    private fun option(label: String) = hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)

    @Test
    fun tasksFiltersRenderTagsShortcutsNoSearchForStatusAndSearchForPeople() =
        runRobolectricComposeUiTest {
            val artea =
                MemberProfile(
                    id = MemberId("user-1"),
                    displayName = "Artea",
                    handle = "artea",
                    kind = MemberKind.Human,
                    presence = Presence.Active,
                )
            val kirby =
                MemberProfile(
                    id = MemberId("agent-2"),
                    displayName = "Kirby",
                    handle = "kbot",
                    kind = MemberKind.Agent,
                    presence = Presence.Active,
                )
            val members = listOf(artea, kirby)
            val rawChannels =
                listOf(
                    RaftFilterOption("ch-design", "design", RaftLucideIconName.Hash, "Channels"),
                    RaftFilterOption("ch-ops", "ops", RaftLucideIconName.Hash, "Channels"),
                )
            val channelOptions = tasksChannelComboboxOptions(rawChannels)
            val channelIcons = rawChannels.mapNotNull { o -> o.icon?.let { o.id to it } }.toMap()
            val creatorOptions =
                tasksIdentityComboboxOptions(
                    members = members,
                    viewerUserId = "user-1",
                    selfLabel = "Created by me",
                    queryOnly = true,
                )
            val assigneeOptions =
                tasksIdentityComboboxOptions(
                    members = members,
                    viewerUserId = "user-1",
                    selfLabel = "Assigned to me",
                    unassignedLabel = "Unassigned",
                    queryOnly = true,
                )
            val membersById = members.associateBy { it.tasksIdentityFilterId() }

            var query by mutableStateOf(
                TasksPageQuery(
                    scope = TasksPageScope.All,
                    channelIds = linkedSetOf("ch-design", "ch-ops"),
                    statuses = linkedSetOf(TaskStatus.Todo, TaskStatus.InProgress),
                    creators = linkedSetOf("user:user-1", "agent:agent-2"),
                    assignees = linkedSetOf(TasksUnassignedAssigneeFilterId, "user:user-1"),
                ),
            )
            var openFilterId by mutableStateOf<String?>(null)

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        SharedTasksQueryToolbar(
                            state = TasksQueryState(query = query, started = true),
                            scopeCounts = mapOf(TasksPageScope.Mine to 0, TasksPageScope.All to 4),
                            onIntent = { intent ->
                                query =
                                    when (intent) {
                                        is TasksQueryIntent.ToggleStatus ->
                                            query.copy(statuses = query.statuses.toggleOrdered(intent.status))
                                        TasksQueryIntent.ClearStatuses -> query.copy(statuses = emptySet())
                                        is TasksQueryIntent.ToggleChannel ->
                                            query.copy(channelIds = query.channelIds.toggleOrdered(intent.channelId))
                                        TasksQueryIntent.ClearChannels -> query.copy(channelIds = emptySet())
                                        is TasksQueryIntent.ToggleCreator ->
                                            query.copy(creators = query.creators.toggleOrdered(intent.identity))
                                        TasksQueryIntent.ClearCreators -> query.copy(creators = emptySet())
                                        is TasksQueryIntent.ToggleAssignee ->
                                            query.copy(assignees = query.assignees.toggleOrdered(intent.identity))
                                        TasksQueryIntent.ClearAssignees -> query.copy(assignees = emptySet())
                                        TasksQueryIntent.ClearFilters ->
                                            query.copy(statuses = emptySet(), channelIds = emptySet(), creators = emptySet(), assignees = emptySet())
                                        else -> query
                                    }
                            },
                            selectedMode = TasksViewMode.List,
                            onModeSelected = {},
                            openFilterId = openFilterId,
                            onFilterClick = { id -> openFilterId = if (openFilterId == id) null else id },
                            onDismissFilter = { id -> if (openFilterId == id) openFilterId = null },
                            channelOptions = channelOptions,
                            channelIcons = channelIcons,
                            creatorOptions = creatorOptions,
                            assigneeOptions = assigneeOptions,
                            membersByIdentityId = membersById,
                            viewerIdentityId = "user:user-1",
                            serverId = "server-1",
                        )
                    }
                }
            }
            waitForIdle()

            // Every applied filter names all values with the localized list separator, and shortcuts use their own wording.
            onNodeWithContentDescription("Channels & DMs: #design, #ops").assertExists()
            onNodeWithContentDescription("Status: Todo, In progress").assertExists()
            onNodeWithContentDescription("Creator: Created by me, Kirby").assertExists()
            onNodeWithContentDescription("Assignee: Unassigned, Assigned to me").assertExists()

            // Individual tag remove × and filter clear × work directly.
            onNodeWithContentDescription("Remove #design").performClick()
            waitForIdle()
            assertEquals(setOf("ch-ops"), query.channelIds)
            onNodeWithContentDescription("Channels & DMs: #ops").assertExists()

            onNodeWithContentDescription("Clear Status").performClick()
            waitForIdle()
            assertTrue(query.statuses.isEmpty())

            // Status popup has NO search box (five fixed values); toolbar search is the only text field.
            val searchFieldsBeforeStatus = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size
            onNodeWithTag("${SharedTasksQueryToolbarTags.Status}-trigger").performClick()
            waitForIdle()
            onNodeWithTag("${SharedTasksQueryToolbarTags.Status}-backlog").assertExists()
            assertEquals(
                searchFieldsBeforeStatus,
                onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size,
                "Status filter must not render a search input",
            )

            // Opening Creator closes Status and shows "Created by me" without duplicating the viewer "Artea".
            onNodeWithTag("${SharedTasksToolbarTags.Creator}-trigger").performClick()
            waitForIdle()
            onNode(option("Created by me")).assertExists()
            onNode(option("Kirby")).assertExists()
            onAllNodes(option("Artea")).assertCountEquals(0)

            // Typing the viewer's own name finds "Created by me" and hides Kirby.
            val creatorSearch = onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size
            assertEquals(searchFieldsBeforeStatus + 1, creatorSearch, "Creator filter renders a search input")
            onNode(hasSetTextAction() and !hasTestTag(SharedTasksQueryToolbarTags.Search)).performTextInput("Artea")
            waitForIdle()
            onNode(option("Created by me")).assertExists()
            onAllNodes(option("Kirby")).assertCountEquals(0)
        }

    @Test
    @Config(qualifiers = "w390dp-h720dp-xxhdpi")
    fun searchScopeTagFilterMultiSelectsWithoutSearchRemovesTagsAndClears() =
        runRobolectricComposeUiTest {
            var scopes by mutableStateOf<List<SearchScope>>(emptyList())
            var scopeExpanded by mutableStateOf(false)

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        SharedHomeSearchFilters(
                            state = SharedHomeSearchPanelState(serverId = "server-1", selectedScopes = scopes),
                            channelFilters = emptyList(),
                            senderAnchorChanged = {},
                            channelAnchorChanged = {},
                            timeAnchorChanged = {},
                            sortAnchorChanged = {},
                            onOpenFilter = { _, _ -> },
                            onIntent = { intent ->
                                when (intent) {
                                    is SharedHomeSearchSavedIntent.ToggleSearchScope -> {
                                        scopes =
                                            if (intent.scope in scopes) {
                                                scopes.filterNot { it == intent.scope }
                                            } else {
                                                SearchScope.entries.filter { it == intent.scope || it in scopes }
                                            }
                                    }
                                    SharedHomeSearchSavedIntent.ClearSearchScopes -> scopes = emptyList()
                                    else -> Unit
                                }
                            },
                            scopeExpanded = scopeExpanded,
                            onScopeExpandedChange = { scopeExpanded = it },
                        )
                    }
                }
            }
            waitForIdle()

            // Unset: shows the Scope trigger button.
            onNodeWithTag("search-filter-scope-trigger").performClick()
            waitForIdle()

            // Short fixed 3-item list has no search input.
            assertEquals(0, onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size, "Scope filter has no search input")
            onNodeWithTag("search-filter-scope-mentioned").performClick()
            waitForIdle()
            onNodeWithTag("search-filter-scope-agents").performClick()
            waitForIdle()
            onNodeWithText("Done").performClick()
            waitForIdle()

            assertEquals(listOf(SearchScope.Mentioned, SearchScope.Agents), scopes)
            onNodeWithContentDescription("Scope: @ Me, Agents").assertExists()
            onNodeWithContentDescription("Remove @ Me").assertExists()
            onNodeWithContentDescription("Remove Agents").assertExists()
            onNodeWithContentDescription("Clear Scope").assertExists()

            // Removing one tag leaves the remaining tag.
            onNodeWithContentDescription("Remove @ Me").performClick()
            waitForIdle()
            assertEquals(listOf(SearchScope.Agents), scopes)
            onNodeWithContentDescription("Scope: Agents").assertExists()

            // Clearing returns to unset trigger button (scroll into view inside the narrow 390dp filter strip).
            onNodeWithContentDescription("Clear Scope").performScrollTo().performClick()
            waitForIdle()
            assertEquals(emptyList(), scopes)
            onNodeWithContentDescription("Clear Scope").assertDoesNotExist()

            // Selecting all 3 scopes on a narrow strip renders tags (folding if needed) and names all 3.
            scopes = listOf(SearchScope.Mentioned, SearchScope.Humans, SearchScope.Agents)
            waitForIdle()
            onNodeWithContentDescription("Scope: @ Me, Humans, Agents").assertExists()
            val removeCount = onAllNodesWithContentDescription("Remove ", substring = true).fetchSemanticsNodes().size
            assertTrue(removeCount in 1..3, "expected 1..3 visible scope tag remove buttons, saw $removeCount")
        }
}

private fun <T> Set<T>.toggleOrdered(value: T): Set<T> =
    if (value in this) this - value else this + value
