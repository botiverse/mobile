package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeServerDrawerConversationSection
import build.raft.app.data.HomeServerDrawerLoadStatus
import build.raft.app.data.HomeServerDrawerNormalizedContent
import build.raft.app.data.HomeServerDrawerNormalizedRow
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SharedHomeSavedPanelState
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.data.TasksContent
import build.raft.app.data.TasksUiState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersListContent
import build.raft.app.members.RaftMembersPayload
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.ThreadId
import build.raft.app.network.RaftAppIdentity
import build.raft.app.network.RaftAppIdentityRegistry
import build.raft.app.resources.StringDesc
import build.raft.app.settings.SharedHomeSavedPanel
import build.raft.app.settings.SharedSettingsAboutContent
import build.raft.app.settings.appShellAboutFallback
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class SecondaryPagesLoadingUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType
    private var previousIdentity: RaftAppIdentity? = null

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        previousIdentity = RaftAppIdentityRegistry.current()
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val store = InMemoryRaftKeyValueStore()
        RaftSharedKeyValueStoreProvider.installAppScopeFactory(RaftLocalPreferenceStore.KuiklyNamespace) { store }
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
        RaftAppIdentityRegistry.install(previousIdentity)
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
    }

    private fun testPager(): Pager =
        object : Pager() {}.apply {
            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
        }

    @Test
    fun multiServerDrawerHeaderHidesSpinnerWhenCachedChannelsAreDisplayedBelowIt() = runRobolectricComposeUiTest {
        val channelRow =
            HomeChannelRow(
                threadId = ThreadId("c-general"),
                channelId = ChannelId("c-general"),
                name = "general",
                kind = ConversationKind.Channel,
            )
        val cachedNormalized =
            HomeServerDrawerNormalizedContent(
                rows =
                    listOf(
                        HomeServerDrawerNormalizedRow.SectionHeader(
                            section = HomeServerDrawerConversationSection.Channel,
                            count = 1,
                        ),
                        HomeServerDrawerNormalizedRow.Conversation(
                            section = HomeServerDrawerConversationSection.Channel,
                            conversation = channelRow,
                        ),
                    ),
                firstConversationIndex = 1,
            )
        var sections by
            mutableStateOf(
                listOf(
                    RaftHomeServerDrawerHostedSection(
                        header =
                            RaftHomeServerDrawerSection(
                                server = RaftServerSwitcherItem(id = "srv-2", name = "Engineering", slug = "eng"),
                                expanded = true,
                                status = HomeServerDrawerLoadStatus.Refreshing,
                            ),
                        normalizedContent = cachedNormalized,
                        hasCachedConversations = true,
                    )
                )
            )

        setContent {
            val pager = remember { testPager() }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    HomeServerDrawerHostedPanel(
                        sections = sections,
                        labels = RaftHomeShellLabels(),
                        userHeader = RaftServerDrawerUserHeader(displayName = "Artin"),
                        topSafeArea = 0.dp,
                        bottomSafeArea = 0.dp,
                        serverMembersStore = null,
                        rowObservationGeneration = 1L,
                        interactiveGeneration = 1L,
                        authoritativeOpenGeneration = 1L,
                        onServerClick = {},
                        onSectionToggle = {},
                        onRetry = {},
                        onConversationClick = { _, _, _ -> },
                        onFirstInteractiveRow = { _, _ -> },
                    )
                }
            }
        }

        waitForIdle()
        onNodeWithText("general", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithContentDescription("Loading…", useUnmergedTree = true).assertDoesNotExist()

        // Cold-loading an uncached server still displays the 14dp header spinner.
        runOnIdle {
            sections =
                listOf(
                    RaftHomeServerDrawerHostedSection(
                        header =
                            RaftHomeServerDrawerSection(
                                server = RaftServerSwitcherItem(id = "srv-3", name = "Design", slug = "design"),
                                expanded = true,
                                status = HomeServerDrawerLoadStatus.Loading,
                            ),
                        normalizedContent = HomeServerDrawerNormalizedContent.Empty,
                        hasCachedConversations = false,
                    )
                )
        }
        waitForIdle()
        onNodeWithContentDescription("Loading…", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun tasksPageHidesTopBarSpinnerOverCachedTasksAndAvoidsDuplicateSpinnerOnColdLoad() = runRobolectricComposeUiTest {
        val cachedTask =
            TaskSummary(
                id = TaskId("task-1"),
                title = "Eliminate duplicate loading spinners",
                status = TaskStatus.InProgress,
                updatedAtLabel = "",
                channelId = ChannelId("proj-mobile"),
                channelName = "proj-mobile",
            )
        var state by
            mutableStateOf(
                TasksUiState(
                    loadState = ScreenLoadState.Loading,
                    refreshing = true,
                )
            )

        setContent {
            val pager = remember { testPager() }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    SharedTasksScreen(
                        state = state,
                        onIntent = {},
                    )
                }
            }
        }

        // Cold load shows only the centered loading body, never a second top-bar spinner.
        waitForIdle()
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()

        // Once cached tasks are displayed, background refresh stays silent in the top bar.
        runOnIdle {
            state =
                TasksUiState(
                    loadState = ScreenLoadState.Content(TasksContent(summaryCounts = emptyMap(), tasks = listOf(cachedTask))),
                    refreshing = true,
                )
        }
        waitForIdle()
        onNodeWithText("Eliminate duplicate loading spinners", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()
    }

    @Test
    fun savedPageHidesTopBarSpinnerOverCachedItemsAndAvoidsDuplicateSpinnerOnColdLoad() = runRobolectricComposeUiTest {
        val cachedSaved =
            InboxItem(
                key = "saved:msg-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("c-mobile"),
                channelName = "proj-mobile",
                channelKind = ConversationKind.Channel,
                lastMessagePreview = "Offline cached bookmark",
            )
        var state by
            mutableStateOf(
                SharedHomeSavedPanelState(
                    items = emptyList(),
                    loading = true,
                    refreshing = true,
                )
            )

        setContent {
            val pager = remember { testPager() }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    SharedHomeSavedPanel(
                        state = state,
                        onIntent = {},
                        onClose = {},
                        onOpenItem = {},
                        bottomContentPadding = 0.dp,
                        includeTopSafeArea = false,
                    )
                }
            }
        }

        // Cold empty load renders only RaftCenteredLoading without a second top-bar spinner.
        waitForIdle()
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()

        // Offline cached items displayed -> background refresh stays silent in the top bar.
        runOnIdle {
            state =
                SharedHomeSavedPanelState(
                    items = listOf(cachedSaved),
                    totalCount = 1,
                    loaded = true,
                    refreshing = true,
                )
        }
        waitForIdle()
        onNodeWithText("Offline cached bookmark", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()
    }

    @Test
    fun channelSettingsHidesHeaderSpinnerOverContentAndRendersKnownConversationMembersWithoutSkeleton() =
        runRobolectricComposeUiTest {
            val alice =
                MemberProfile(
                    id = MemberId("u-alice"),
                    displayName = "Alice",
                    handle = "alice",
                    kind = MemberKind.Human,
                    avatarLabel = "AL",
                )
            val lagoon =
                MemberProfile(
                    id = MemberId("a-lagoon"),
                    displayName = "Lagoon",
                    handle = "lagoon",
                    kind = MemberKind.Agent,
                    avatarLabel = "LA",
                )

            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    ChannelSettingsScaffold(
                        refreshing = channelSettingsHeaderRefreshIndicatorVisible(refreshing = true, hasDisplayedContent = true),
                        onBack = {},
                    ) {
                        ChannelMembersSection(
                            slice =
                                SharedServerChannelMembersSlice(
                                    serverId = "srv-1",
                                    channelId = "ch-1",
                                    status = SharedServerMembersLoadStatus.InFlight,
                                ),
                            fallbackCount = 2,
                            canAdd = false,
                            agentStatusResolver = EmptyRaftAgentStatusResolver,
                            onOpen = {},
                            onAdd = {},
                            fallbackMembers = listOf(alice, lagoon),
                        )
                    }
                }
            }

            waitForIdle()
            onNodeWithContentDescription("Refreshing").assertDoesNotExist()
            onNodeWithText("1 human · 1 agent", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Loading…", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun membersListHidesTopBarRefreshSpinnerWhenCachedMembersAreDisplayed() = runRobolectricComposeUiTest {
        val alice =
            MemberProfile(
                id = MemberId("u-alice"),
                displayName = "Alice",
                handle = "@alice",
                kind = MemberKind.Human,
                avatarLabel = "AL",
            )
        var payload by
            mutableStateOf(
                RaftMembersPayload(
                    instanceId = "srv-1",
                    title = "Members",
                    members = listOf(alice),
                )
            )

        setContent {
            val pager = remember { testPager() }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    MembersListContent(
                        payload = payload,
                        refreshing = true,
                        onBack = {},
                        onAddHuman = {},
                        onOpenMember = {},
                    )
                }
            }
        }

        waitForIdle()
        onNodeWithText("Alice", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()

        // Without cached members, initial load still permits the header refresh indicator.
        runOnIdle {
            payload = RaftMembersPayload(instanceId = "srv-1", title = "Members", members = emptyList())
        }
        waitForIdle()
        onNodeWithContentDescription("Refreshing").assertIsDisplayed()
    }

    @Test
    fun channelMembersHeaderHidesRefreshSpinnerOverCachedRosterAndDuringCenteredLoading() = runRobolectricComposeUiTest {
        var hasDisplayedMembers by mutableStateOf(true)
        var bodyShowsLoadingState by mutableStateOf(false)

        setContent {
            val pager = remember { testPager() }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    ChannelMembersPageHeader(
                        title = "Members",
                        count = 2.takeIf { !bodyShowsLoadingState },
                        refreshing =
                            channelMembersHeaderRefreshIndicatorVisible(
                                refreshing = true,
                                hasDisplayedMembers = hasDisplayedMembers,
                                bodyShowsLoadingState = bodyShowsLoadingState,
                            ),
                        onBack = {},
                    )
                }
            }
        }

        waitForIdle()
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()

        runOnIdle {
            hasDisplayedMembers = false
            bodyShowsLoadingState = true
        }
        waitForIdle()
        onNodeWithContentDescription("Refreshing").assertDoesNotExist()
    }

    @Test
    fun settingsAboutFallbackDisplaysInstalledVersionAndBuildInsteadOfLoadingPlaceholder() = runRobolectricComposeUiTest {
        RaftAppIdentityRegistry.install(
            RaftAppIdentity(
                name = "Raft",
                version = "1.41.0",
                buildNumber = "14100001",
                buildType = "release",
            )
        )

        setContent {
            val pager = remember { testPager() }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    SharedSettingsAboutContent(
                        state = ScreenLoadState.Loading,
                        fallback = appShellAboutFallback(session = null),
                        developerState = ScreenLoadState.Loading,
                        includeDeveloperShortcuts = false,
                        updateCheck = null,
                        actionState = null,
                        onCopyBuild = {},
                        onOpenUrl = {},
                        onCheckHandsUpdate = {},
                        onOpenSourceLicenses = {},
                        onCopyEnvironmentInfo = {},
                        onOpenApiEnvironment = {},
                        onOpenDiagnostics = {},
                    )
                }
            }
        }

        waitForIdle()
        onNodeWithText("1.41.0 (14100001)", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Loading…", useUnmergedTree = true).assertDoesNotExist()
    }
}
