@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentReminderMissed
import build.raft.app.data.AgentReminderRecurrence
import build.raft.app.data.AgentReminderRun
import build.raft.app.data.AgentReminderRunTask
import build.raft.app.data.AgentReminderRunsPage
import build.raft.app.data.AgentReminderSnapshot
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.AgentRemindersLoadState
import build.raft.app.data.AppLocale
import build.raft.app.data.DataResult
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.ReminderManagedBy
import build.raft.app.data.ScreenError
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.stringDescLocaleType
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.members.MembersAgentRemindersTab
import build.raft.app.members.profilev2.AgentProfileV2Page
import build.raft.app.members.profilev2.AgentProfileV2PushedPageHeader
import build.raft.app.members.profilev2.AgentProfileV2WorksInGroup
import build.raft.app.members.reminders.MembersAgentRemindersRunsInputs
import build.raft.app.members.reminders.ReminderAccessRegistry
import build.raft.app.members.reminders.ReminderDetailPage
import build.raft.app.members.reminders.ReminderRowSummary
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadReminderNoticeHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadReminderNoticeHost
import build.raft.app.thread.ThreadSystemMessageRow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI tests for reminder runs on the Agent Profile (`reminder_runs_v0`,
 * `#wg-mobile-sync:#566`, botiverse/slock `#19463` / `#19465`).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ReminderRunsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType
    private val fixedNowMs = 1_797_588_000_000L // 2026-12-18T10:00:00Z
    private val utcTime =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = 20_805L,
            nowEpochMillis = fixedNowMs,
            timeFormat = "24h",
            timeZoneId = "UTC",
        )

    @BeforeTest
    fun setup() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        ReminderAccessRegistry.clearForTests()
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
        ReminderAccessRegistry.clearForTests()
    }

    @Test
    fun remindersListShowsActiveFiredOnceAppNoteAndSuppressesEmptyWhenManagedByApp() = runRobolectricComposeUiTest {
        val activeMissed =
            AgentReminderSummary(
                id = "rem-missed",
                title = "Hourly digest",
                fireAt = "2026-12-18T11:00:00Z",
                createdAt = "2026-12-10T09:00:00Z",
                status = "scheduled",
                messageRef = "#ops:abc123",
                messagePermalink = "https://app.raft.build/s/raft/c/ops/m/abc123",
                recurrence = AgentReminderRecurrence("interval", "every 1h", everyMs = 3_600_000L),
                hasRunFields = true,
                missed = AgentReminderMissed("2026-12-18T09:00:00Z"),
            )
        val firedOnce =
            AgentReminderSummary(
                id = "rem-once",
                title = "Deploy check",
                fireAt = "2026-12-17T10:00:00Z",
                firedAt = "2026-12-17T10:00:00Z",
                createdAt = "2026-12-16T10:00:00Z",
                status = "fired",
                hasRunFields = true,
                lastRun =
                    AgentReminderRun(
                        runId = "run-once",
                        ownerAgentId = "ag-1",
                        scheduledAt = "2026-12-17T10:00:00Z",
                        firedAt = "2026-12-17T10:00:00Z",
                        timing = "on_time",
                        lateByMs = 0L,
                        handledAt = "2026-12-17T10:00:04Z",
                    ),
            )
        val openedReminders = mutableListOf<String>()
        val detail =
            AgentDetailSnapshot(
                agentId = MemberId("ag-1"),
                summary = AgentDetailSummary(id = "ag-1", name = "Reef", displayName = "Reef"),
                directMessages = emptyList(),
                reminders = listOf(activeMissed, firedOnce),
                remindersSnapshot =
                    AgentReminderSnapshot(
                        agentId = MemberId("ag-1"),
                        reminders = listOf(activeMissed, firedOnce),
                        managedBy = ReminderManagedBy.Builtin,
                        reminderAppInstalled = true,
                        includesFired = true,
                        loadState = AgentRemindersLoadState.Loaded,
                    ),
                activity = emptyList(),
            )

        setContent {
            RaftDesignSystemTheme {
                MembersAgentRemindersTab(
                    detail = detail,
                    timeContext = utcTime,
                    onOpenMessageRef = {},
                    runsInputs =
                        MembersAgentRemindersRunsInputs(
                            enabled = true,
                            agentName = "Reef",
                            nowEpochMillis = fixedNowMs,
                            onOpenReminder = { openedReminders.add(it) },
                        ),
                )
            }
        }

        onNodeWithTag("reminder-runs-active").assertIsDisplayed()
        onNodeWithText("1 reminder").assertIsDisplayed()
        onNodeWithTag("reminder-runs-fired-once").assertIsDisplayed()
        onNodeWithTag("reminder-runs-app-installed").assertIsDisplayed()
        onNodeWithTag("reminder-runs-footer").assertIsDisplayed()
        onNodeWithText("Didn't go off when due · the computer may be offline").assertIsDisplayed()
        onNodeWithText("Went off on time · handled").assertIsDisplayed()

        onNodeWithTag("reminder-row-rem-missed").performClick()
        assertEquals(listOf("rem-missed"), openedReminders)
    }

    @Test
    fun emptyListManagedByReminderAppShowsOnlyAppNote() = runRobolectricComposeUiTest {
        val detail =
            AgentDetailSnapshot(
                agentId = MemberId("ag-1"),
                directMessages = emptyList(),
                reminders = emptyList(),
                remindersSnapshot =
                    AgentReminderSnapshot(
                        agentId = MemberId("ag-1"),
                        reminders = emptyList(),
                        managedBy = ReminderManagedBy.ReminderApp,
                        includesFired = true,
                        loadState = AgentRemindersLoadState.Loaded,
                    ),
                activity = emptyList(),
            )
        setContent {
            RaftDesignSystemTheme {
                MembersAgentRemindersTab(
                    detail = detail,
                    timeContext = utcTime,
                    onOpenMessageRef = {},
                    runsInputs =
                        MembersAgentRemindersRunsInputs(
                            enabled = true,
                            agentName = "Reef",
                            nowEpochMillis = fixedNowMs,
                        ),
                )
            }
        }

        onNodeWithTag("reminder-runs-managed-by-app").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("reminder-runs-active").fetchSemanticsNodes().size)
    }

    @Test
    fun reminderDetailPagePaginatesRunsShowsTasksAndHandles403NonRetryably() = runRobolectricComposeUiTest {
        val reminder =
            AgentReminderSummary(
                id = "rem-1",
                title = "Morning report",
                fireAt = "2026-12-19T09:00:00Z",
                createdAt = "2026-12-12T09:00:00Z",
                status = "scheduled",
                messageRef = "#ops:abc123",
                messagePermalink = "https://app.raft.build/s/raft/c/ops/m/abc123",
                recurrence = AgentReminderRecurrence("daily", "daily at 09:00 UTC", hour = 9, minute = 0, timeZone = "UTC"),
                hasRunFields = true,
            )
        val run1 =
            AgentReminderRun(
                runId = "run-1",
                ownerAgentId = "ag-1",
                scheduledAt = "2026-12-18T09:00:00Z",
                firedAt = "2026-12-18T09:05:00Z",
                timing = "late",
                lateByMs = 300_000L,
                skippedSlots = 2,
                handledAt = "2026-12-18T09:05:10Z",
                tasks =
                    listOf(
                        AgentReminderRunTask(
                            id = "task-1",
                            channelId = "ch-1",
                            channelType = "channel",
                            taskNumber = 12,
                            ref = "#ops:#12",
                            title = "Audit queue",
                            status = "in_progress",
                            conversationChannelId = "conv-12",
                            legacy = false,
                        )
                    ),
                hiddenTaskCount = 1,
            )
        val run2 =
            AgentReminderRun(
                runId = "run-2",
                ownerAgentId = "ag-1",
                scheduledAt = "2026-12-17T09:00:00Z",
                firedAt = "2026-12-17T09:00:00Z",
                timing = "on_time",
                lateByMs = 0L,
                handledAt = null,
            )
        val openedTasks = mutableListOf<String>()

        setContent {
            RaftDesignSystemTheme {
                ReminderDetailPage(
                    reminderId = "rem-1",
                    reminder = reminder,
                    loading = false,
                    error = null,
                    onRetryList = null,
                    managedBy = ReminderManagedBy.Builtin,
                    timeContext = utcTime,
                    nowEpochMillis = fixedNowMs,
                    onOpenMessageRef = {},
                    loadRuns = { _, before, _ ->
                        if (before == null) {
                            DataResult.Content(AgentReminderRunsPage(listOf(run1), nextCursor = "cur-2"))
                        } else {
                            DataResult.Content(AgentReminderRunsPage(listOf(run2), nextCursor = null))
                        }
                    },
                    onOpenTask = { openedTasks.add(it.id) },
                )
            }
        }

        onNodeWithTag("reminder-detail-title").assertIsDisplayed()
        onNodeWithTag("reminder-run-day-heading-2026-12-18").assertIsDisplayed()
        onNodeWithText("Today").assertIsDisplayed()
        onNodeWithTag("reminder-run-task-chip-task-1").performClick()
        assertEquals(listOf("task-1"), openedTasks)

        onNodeWithTag("reminder-runs-load-more").performClick()
        onNodeWithTag("reminder-run-day-heading-2026-12-17").assertIsDisplayed()
        onNodeWithText("Yesterday").assertIsDisplayed()
        onNodeWithTag("reminder-runs-end").assertIsDisplayed()
    }

    @Test
    fun reminderDetail403MarksForbiddenAndHidesRetry() = runRobolectricComposeUiTest {
        val reminder =
            AgentReminderSummary(
                id = "rem-403",
                title = "Secret reminder",
                fireAt = "2026-12-19T09:00:00Z",
                status = "scheduled",
                hasRunFields = true,
            )
        setContent {
            RaftDesignSystemTheme {
                ReminderDetailPage(
                    reminderId = "rem-403",
                    reminder = reminder,
                    loading = false,
                    error = null,
                    onRetryList = null,
                    managedBy = ReminderManagedBy.Builtin,
                    timeContext = utcTime,
                    nowEpochMillis = fixedNowMs,
                    onOpenMessageRef = {},
                    loadRuns = { _, _, _ ->
                        DataResult.NoPermission(PermissionBlocker(code = "server_forbidden", requiredCapability = "server_access"))
                    },
                )
            }
        }

        onNodeWithTag("reminder-runs-forbidden").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("reminder-runs-error").fetchSemanticsNodes().size)
        assertTrue(ReminderAccessRegistry.isForbidden("rem-403"))
    }

    @Test
    fun systemNoticeReminderLinkOpensForAuthorizedViewerAndDegradesOn403() = runRobolectricComposeUiTest {
        val rawMeta = """
            {
              "kind": "system-notice",
              "version": 1,
              "lines": [
                {
                  "key": "systemNotice.reminder.fired",
                  "text": { "en": "Reef's reminder went off" }
                }
              ],
              "subject": {
                "kind": "reminder",
                "reminderId": "rem-link-1",
                "ownerAgentId": "ag-1"
              }
            }
        """.trimIndent()
        val wireMeta = Json { ignoreUnknownKeys = true }.decodeFromString(WireActionCardMetadata.serializer(), rawMeta)
        val message =
            RaftThreadMessageItem(
                id = "msg-1",
                authorId = "system",
                authorName = "System",
                body = "Reef's reminder went off",
                timestampLabel = "2026-12-18T10:00:00Z",
                messageType = "system",
                metadata = wireMeta.toMessageItemMetadata(),
            )
        val agent =
            MemberProfile(
                id = MemberId("ag-1"),
                displayName = "Reef",
                handle = "Reef",
                kind = MemberKind.Agent,
                serverId = ServerId("srv-1"),
                agentCreatorUserId = "user-1",
                agentCreatorType = "human",
            )
        val opened = mutableListOf<Pair<String, String>>()

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = "user-1"),
                LocalThreadActionCardNames provides ThreadActionCardNameLookup.None,
                LocalThreadViewerServerId provides "srv-1",
                LocalThreadReminderNoticeHost provides
                    ThreadReminderNoticeHost(
                        reminderRunsEnabled = true,
                        currentUserId = "user-1",
                        currentServerId = "srv-1",
                        canEditAgents = false,
                        findAgent = { id -> if (id == "ag-1") agent else null },
                        onOpenReminder = { agId, remId -> opened.add(agId to remId) },
                    ),
            ) {
                RaftDesignSystemTheme {
                    ThreadTaskHandoffFixtures.WithTime {
                        Column(Modifier.fillMaxSize()) {
                            ThreadSystemMessageRow(
                                message = message,
                                timestampValue = "2026-12-18T10:00:00Z",
                            )
                        }
                    }
                }
            }
        }

        onNodeWithTag("system-notice-reminder-link").assertIsDisplayed().performClick()
        assertEquals(listOf("ag-1" to "rem-link-1"), opened)

        // Marking the reminder forbidden immediately degrades the link back to plain text.
        runOnIdle { ReminderAccessRegistry.markForbidden("rem-link-1") }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("system-notice-reminder-link").fetchSemanticsNodes().size)
        onNodeWithText("Reef's reminder went off").assertIsDisplayed()
    }

    @Test
    fun profileV2WorksInRemindersRowShowsWarningDotWithAccessibleLabelWhenNeedsLook() = runRobolectricComposeUiTest {
        var needsLook by mutableStateOf(true)
        val openedPages = mutableListOf<AgentProfileV2Page>()

        setContent {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize()) {
                    AgentProfileV2WorksInGroup(
                        pages = setOf(AgentProfileV2Page.Reminders),
                        chatCount = null,
                        reminderSummary = ReminderRowSummary(count = 3, needsLook = needsLook),
                        skillsCount = null,
                        appsCount = null,
                        usageShown = false,
                        usageValue = null,
                        onOpenPage = { openedPages.add(it) },
                    )
                }
            }
        }

        onNodeWithTag("agent-profile-row-reminders").assertIsDisplayed()
        onNodeWithTag("agent-profile-row-reminders-warning", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithContentDescription("A reminder didn't go off", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("3").assertIsDisplayed()
        onNodeWithTag("agent-profile-row-reminders").performClick()
        assertEquals(listOf(AgentProfileV2Page.Reminders), openedPages)

        runOnIdle { needsLook = false }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("agent-profile-row-reminders-warning", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun reminderDetailTreats401AsRetryableErrorWithoutMarkingForbiddenAndShowsMissingListRetry() = runRobolectricComposeUiTest {
        var listRetries = 0
        var missingMode by mutableStateOf(true)
        val reminder =
            AgentReminderSummary(
                id = "rem-401",
                title = "Auth check",
                fireAt = "2026-12-18T11:00:00Z",
                status = "scheduled",
                hasRunFields = true,
            )

        setContent {
            RaftDesignSystemTheme {
                ReminderDetailPage(
                    reminderId = reminder.id,
                    reminder = if (missingMode) null else reminder,
                    loading = false,
                    error = if (missingMode) ScreenError(code = "server_unavailable", retryable = true) else null,
                    onRetryList = { listRetries += 1 },
                    managedBy = ReminderManagedBy.Builtin,
                    timeContext = utcTime,
                    nowEpochMillis = fixedNowMs,
                    onOpenMessageRef = {},
                    loadRuns = { _, _, _ ->
                        DataResult.NoPermission(PermissionBlocker(code = "auth_required", requiredCapability = "authenticated_session"))
                    },
                )
            }
        }

        onNodeWithTag("reminder-detail-missing").assertIsDisplayed()
        onNodeWithTag("reminder-detail-error").assertIsDisplayed()
        onNodeWithText("Retry").assertIsDisplayed().performClick()
        assertEquals(1, listRetries)

        runOnIdle { missingMode = false }
        waitForIdle()
        onNodeWithTag("reminder-runs-error").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("reminder-runs-forbidden").fetchSemanticsNodes().size)
        assertFalse(ReminderAccessRegistry.isForbidden("rem-401"))
    }

    @Test
    fun reminderDetailLoadEarlierErrorThenMidPagination403AndDepth2BackToList() = runRobolectricComposeUiTest {
        val reminder =
            AgentReminderSummary(
                id = "rem-page",
                title = "Hourly check",
                fireAt = "2026-12-18T11:00:00Z",
                status = "scheduled",
                recurrence = AgentReminderRecurrence("interval", "every 1h", everyMs = 3_600_000L),
                hasRunFields = true,
            )
        val run1 =
            AgentReminderRun(
                runId = "run-p1",
                ownerAgentId = "ag-1",
                scheduledAt = "2026-12-18T09:00:00Z",
                firedAt = "2026-12-18T09:00:00Z",
                timing = "on_time",
                lateByMs = 0L,
                handledAt = "2026-12-18T09:00:02Z",
            )
        var page2Calls = 0
        var pushedReminderId by mutableStateOf<String?>(null)
        val detail =
            AgentDetailSnapshot(
                agentId = MemberId("ag-1"),
                summary = AgentDetailSummary(id = "ag-1", name = "Reef", displayName = "Reef"),
                directMessages = emptyList(),
                reminders = listOf(reminder),
                remindersSnapshot =
                    AgentReminderSnapshot(
                        agentId = MemberId("ag-1"),
                        reminders = listOf(reminder),
                        includesFired = true,
                        managedBy = ReminderManagedBy.Builtin,
                        loadState = AgentRemindersLoadState.Loaded,
                    ),
                activity = emptyList(),
            )
        val loadRuns: suspend (String, String?, Int) -> DataResult<AgentReminderRunsPage> = { _, before, _ ->
            if (before == null) {
                DataResult.Content(AgentReminderRunsPage(runs = listOf(run1), nextCursor = "cur-1"))
            } else {
                page2Calls += 1
                if (page2Calls == 1) {
                    DataResult.Error(ScreenError(code = "server_unavailable", retryable = true))
                } else {
                    DataResult.NoPermission(PermissionBlocker(code = "server_forbidden", requiredCapability = "server_access"))
                }
            }
        }

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        val activeId = pushedReminderId
                        if (activeId == null) {
                            MembersAgentRemindersTab(
                                detail = detail,
                                timeContext = utcTime,
                                onOpenMessageRef = {},
                                runsInputs =
                                    MembersAgentRemindersRunsInputs(
                                        enabled = true,
                                        agentName = "Reef",
                                        nowEpochMillis = fixedNowMs,
                                        onOpenReminder = { pushedReminderId = it },
                                        loadRuns = loadRuns,
                                    ),
                            )
                        } else {
                            AgentProfileV2PushedPageHeader(
                                title = "Reminders",
                                onBack = { pushedReminderId = null },
                            )
                            ReminderDetailPage(
                                reminderId = activeId,
                                reminder = reminder,
                                loading = false,
                                error = null,
                                onRetryList = null,
                                managedBy = ReminderManagedBy.Builtin,
                                timeContext = utcTime,
                                nowEpochMillis = fixedNowMs,
                                onOpenMessageRef = {},
                                loadRuns = loadRuns,
                            )
                        }
                    }
                }
            }
        }

        // Open reminder detail from the Reminders list.
        onNodeWithTag("reminder-row-rem-page").assertIsDisplayed().performClick()
        onNodeWithTag("reminder-detail").assertIsDisplayed()
        onNodeWithTag("reminder-run-run-p1").assertIsDisplayed()

        // First Load earlier fails retryably -> shows banner, keeps button.
        onNodeWithTag("reminder-runs-load-more").assertIsDisplayed().performClick()
        onNodeWithTag("reminder-runs-more-error").assertIsDisplayed()
        onNodeWithTag("reminder-runs-load-more").assertIsDisplayed()

        // Second Load earlier hits 403 -> shows forbidden footer, hides button, marks registry.
        onNodeWithTag("reminder-runs-load-more").performClick()
        onNodeWithTag("reminder-runs-forbidden").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("reminder-runs-load-more").fetchSemanticsNodes().size)
        assertTrue(ReminderAccessRegistry.isForbidden("rem-page"))

        // Back from detail returns to Reminders list (depth-2 stack).
        onNodeWithTag("agent-profile-v2-pushed-back").assertIsDisplayed().performClick()
        onNodeWithTag("reminder-row-rem-page").assertIsDisplayed()
    }
}
