package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.TaskWireDto
import build.raft.app.data.TasksContent
import build.raft.app.data.TasksPresentationState
import build.raft.app.data.TasksUiState
import build.raft.app.data.TasksViewMode
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.summaryCounts
import build.raft.app.data.tasksIdentityFilterId
import build.raft.app.data.toTaskSummary
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.TaskSummary
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ConversationSideCard
import build.raft.app.thread.ConversationSideCardsCover
import build.raft.app.thread.ConversationSideCardsState
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.RaftThreadSurfaceKind
import build.raft.app.thread.ThreadHeaderSideCardToggles
import build.raft.app.thread.ThreadPageHeader
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Roborazzi phone screenshots covering all 4 phone states of the channel Tasks one-Filter redesign
 * (`botiverse/slock#20100`, `dm:@Noel:#2`):
 * 1. `channel.tasks.phone.default`: default list with `Tasks`, Board/List icons, `+`, `All 6 | For me 1`, `Filter`, and trailing last-moved times (amber on 3-day stale).
 * 2. `channel.tasks.phone.filter-root`: dimmed list with `Filter` bottom sheet root (`Assignee >`, `Creator >`, `Done`).
 * 3. `channel.tasks.phone.filter-assignee`: dimmed list with bottom sheet drilled into `< Assignee` (`Search…`, `Unassigned`, `Builder`, `Cindy`, `Done`).
 * 4. `channel.tasks.phone.filtered`: filtered by `Assignee: Cindy` with chip row (`Assignee: Cindy ×`, `Clear all`) and narrowed list.
 *
 * Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ChannelTasksOneFilterScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        val store = InMemoryRaftKeyValueStore()
        RaftSharedKeyValueStoreProvider.installAppScopeFactory(RaftLocalPreferenceStore.KuiklyNamespace) { store }
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
    }

    @Test
    fun defaultList() = capture("channel.tasks.phone.default", sheetField = null, sheetOpen = false, filterCindy = false)

    @Test
    fun filterSheetRoot() = capture("channel.tasks.phone.filter-root", sheetField = null, sheetOpen = true, filterCindy = false)

    @Test
    fun filterSheetAssignee() = capture("channel.tasks.phone.filter-assignee", sheetField = ChannelTasksFilterField.Assignee, sheetOpen = true, filterCindy = false)

    @Test
    fun filteredByCindy() = capture("channel.tasks.phone.filtered", sheetField = null, sheetOpen = false, filterCindy = true)

    private fun capture(
        name: String,
        sheetField: ChannelTasksFilterField?,
        sheetOpen: Boolean,
        filterCindy: Boolean,
    ) =
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
            val people = remember { listOf(Viewer, Cindy, Builder) }
            val tasks = remember { sampleBillingTasks() }
            val openCards = remember { ConversationSideCardsState().withOpen(ConversationSideCard.Tasks, true) }
            val presentation =
                remember(filterCindy) {
                    TasksPresentationState.Default.copy(
                        selectedMode = TasksViewMode.List,
                        selectedAssigneeIds = if (filterCindy) setOf(Cindy.tasksIdentityFilterId()) else emptySet(),
                    )
                }
            val membersById = remember(people) { people.associateBy { it.tasksIdentityFilterId() } }
            val assigneeOptions =
                remember(people) {
                    tasksIdentityComboboxOptions(
                        members = people,
                        viewerUserId = Viewer.id.value,
                        selfLabel = null,
                        unassignedLabel = "Unassigned",
                    )
                }
            val creatorOptions =
                remember(people) {
                    tasksIdentityComboboxOptions(
                        members = people,
                        viewerUserId = Viewer.id.value,
                        selfLabel = "Created by me",
                    )
                }

            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = BillingChannelPayload,
                                applyTopSafeArea = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = {},
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                                sideCardToggles = ThreadHeaderSideCardToggles(tasksAvailable = true, cards = openCards, onToggle = {}),
                            )
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                ConversationSideCardsCover(
                                    cards = openCards,
                                    onPick = {},
                                    onBack = null,
                                    onSwipeClose = {},
                                    tasksContent = {
                                        SharedTasksPanel(
                                            state =
                                                TasksUiState(
                                                    loadState = ScreenLoadState.Content(TasksContent(summaryCounts = tasks.summaryCounts(), tasks = tasks)),
                                                ),
                                            showHeader = false,
                                            showChannelFilter = false,
                                            createTasksChannelId = ChannelId("ch-billing"),
                                            viewerUserId = Viewer.id.value,
                                            identityOptions = people,
                                            timeContext = BillingShotTimeContext,
                                            initialPresentationOverride = presentation,
                                            onIntent = {},
                                        )
                                    },
                                    filesContent = {},
                                )
                            }
                        }
                        if (sheetOpen) {
                            Box(
                                modifier = Modifier.fillMaxSize().background(RaftTheme.scrim),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                ChannelTasksFilterSheetSurface(
                                    activeField = sheetField,
                                    onSelectField = {},
                                    onBackToRoot = {},
                                    searchQuery = "",
                                    onSearchQueryChange = {},
                                    assigneeOptions = assigneeOptions,
                                    creatorOptions = creatorOptions,
                                    selectedAssigneeIds = emptySet(),
                                    selectedCreatorIds = emptySet(),
                                    onToggleAssignee = {},
                                    onClearAssignees = {},
                                    onToggleCreator = {},
                                    onClearCreators = {},
                                    membersByIdentityId = membersById,
                                    viewerIdentityId = "user:${Viewer.id.value}",
                                    serverId = null,
                                    onDone = {},
                                    clearNavigationBar = false,
                                )
                            }
                        }
                    }
                }
            }
        }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60L * MINUTE
        const val DAY = 24L * HOUR
        const val NOW_MILLIS = 1_798_369_200_000L // 2026-12-27T11:00:00Z

        val BillingShotTimeContext =
            RaftTimeContext(
                localOffsetMinutes = 0,
                todayEpochDay = raftEpochDayForDate(2026, 12, 27),
                nowEpochMillis = NOW_MILLIS,
            )

        val Viewer = MemberProfile(MemberId("u-me"), "Alex", "alex", MemberKind.Human, Presence.Active)
        val Cindy = MemberProfile(MemberId("cindy"), "Cindy", "cindy", MemberKind.Agent, Presence.Active)
        val Builder = MemberProfile(MemberId("builder"), "Builder", "builder", MemberKind.Agent, Presence.Active)

        val BillingChannelPayload =
            RaftThreadScreenPayload(
                instanceId = "channel-tasks-phone-billing",
                sourceThreadId = "ch-billing",
                title = "#billing",
                subtitle = "",
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                selectedTab = "chat",
                showModeTabs = true,
                showSettingsAction = false,
                showMembersAction = false,
                showOpenInChannelAction = false,
            )

        fun sampleBillingTasks(): List<TaskSummary> =
            listOf(
                shotTask(31, "Export the invoice as PDF", "in_progress", 0L, Cindy, replies = 12),
                shotTask(28, "Billing page: empty state", "in_progress", 48 * MINUTE, Builder, replies = 4),
                shotTask(24, "Retry a failed card payment before the plan lapses", "in_progress", 4 * DAY, Cindy, replies = 9),
                shotTask(19, "Which currencies do we launch with?", "in_progress", DAY, Viewer, replies = 6),
                shotTask(33, "Email receipts", "todo", 3 * HOUR, Builder, replies = 0),
                shotTask(32, "Tax lines on the invoice", "todo", 12 * DAY, null, replies = 0),
                shotTask(12, "Yearly plans", "backlog", 30 * DAY, null, replies = 2),
                shotTask(9, "Move to the new invoice numbers", "done", 6 * DAY, Builder, replies = 3),
            )

        fun shotTask(
            number: Int,
            title: String,
            status: String,
            movedAgoMillis: Long,
            assignee: MemberProfile?,
            replies: Int,
        ): TaskSummary {
            val activityIso = kotlin.time.Instant.fromEpochMilliseconds(NOW_MILLIS - movedAgoMillis).toString()
            return TaskWireDto(
                id = "billing-shot-$number",
                messageId = "msg-billing-shot-$number",
                channelId = "ch-billing",
                channelName = "billing",
                channelType = "channel",
                taskNumber = number,
                title = title,
                status = status,
                createdByType = "user",
                createdById = Viewer.id.value,
                createdByName = Viewer.displayName,
                claimedByType = assignee?.let { if (it.kind == MemberKind.Agent) "agent" else "user" },
                claimedById = assignee?.id?.value,
                claimedByName = assignee?.displayName,
                conversationChannelId = if (replies > 0) "conv-billing-shot-$number" else null,
                conversationReplyCount = replies,
                createdAt = "2026-11-01T09:00:00Z",
                updatedAt = activityIso,
                activityAt = activityIso,
            ).toTaskSummary(diagnostics = {}) ?: error("fixture task #$number must map")
        }
    }
}
