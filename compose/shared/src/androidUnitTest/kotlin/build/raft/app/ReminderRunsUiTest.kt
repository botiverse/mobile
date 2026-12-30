@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentOperatorEvent
import build.raft.app.data.AgentOperatorEventActor
import build.raft.app.data.AgentOperatorEventKind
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
import build.raft.app.members.MembersAgentActivityOperatorEvents
import build.raft.app.members.MembersAgentRemindersTab
import build.raft.app.members.profilev2.AgentProfileV2Page
import build.raft.app.members.profilev2.AgentProfileV2PushedPageHeader
import build.raft.app.members.profilev2.AgentProfileV2WorksInGroup
import build.raft.app.members.reminders.MembersAgentRemindersRunsInputs
import build.raft.app.members.reminders.ReminderAccessRegistry
import build.raft.app.members.reminders.ReminderDetailPage
import build.raft.app.members.reminders.ReminderRowSummary
import build.raft.app.members.reminders.formatReminderDuration
import build.raft.app.members.reminders.formatReminderSchedule
import build.raft.app.members.reminders.formatRunDayHeading
import build.raft.app.members.reminders.formatRunScheduledFor
import build.raft.app.members.reminders.reminderSchedule
import build.raft.app.members.reminders.reminderScheduleLine
import build.raft.designsystem.text.RaftText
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

    @Test
    fun polishCopyCoversWholeDurationsCrossDayDueDatesHourlyDailyMissedScheduleAndDateStyle() = runRobolectricComposeUiTest {
        val shanghai =
            RaftTimeContext(
                localOffsetMinutes = 8 * 60,
                todayEpochDay = 20_805L,
                nowEpochMillis = fixedNowMs, // 2026-12-18 18:00 Asia/Shanghai
                timeFormat = "24h",
                timeZoneId = "Asia/Shanghai",
            )
        val minute = 60_000L
        val hour = 60L * minute
        val lateCrossDay =
            AgentReminderRun(
                runId = "run-cross",
                ownerAgentId = "ag-1",
                scheduledAt = "2026-12-17T15:02:00Z", // 2026-12-17 23:02 Shanghai
                firedAt = "2026-12-18T09:08:00Z", // 2026-12-18 17:08 Shanghai
                timing = "late",
                lateByMs = 18 * hour + 6 * minute,
                skippedSlots = 36,
                handledAt = "2026-12-18T09:08:10Z",
            )
        val lateSameDay =
            AgentReminderRun(
                runId = "run-same",
                ownerAgentId = "ag-1",
                scheduledAt = "2026-12-17T22:30:00Z", // 2026-12-18 06:30 Shanghai
                firedAt = "2026-12-18T00:30:00Z", // 2026-12-18 08:30 Shanghai
                timing = "late",
                lateByMs = 2 * hour,
                handledAt = "2026-12-18T00:31:00Z",
            )
        val latePrevYear =
            AgentReminderRun(
                runId = "run-prev-year",
                ownerAgentId = "ag-1",
                scheduledAt = "2025-12-31T15:00:00Z", // 2025-12-31 23:00 Shanghai
                firedAt = "2026-01-01T02:00:00Z", // 2026-01-01 10:00 Shanghai
                timing = "late",
                lateByMs = 11 * hour,
            )
        val missedDaily =
            AgentReminderSummary(
                id = "rem-missed-daily",
                title = "Daily digest",
                fireAt = "2026-12-16T00:30:00Z",
                status = "scheduled",
                recurrence = AgentReminderRecurrence("daily", "daily at 08:30 Asia/Shanghai", hour = 8, minute = 30, timeZone = "Asia/Shanghai"),
                hasRunFields = true,
                missed = AgentReminderMissed("2026-12-16T00:30:00Z"),
            )
        val hourlyReminder =
            AgentReminderSummary(
                id = "rem-hourly",
                title = "Hourly check",
                fireAt = "2026-12-18T11:00:00Z",
                status = "scheduled",
                recurrence = AgentReminderRecurrence("interval", "every 60m", everyMs = hour),
                hasRunFields = true,
            )
        val everyDayReminder =
            AgentReminderSummary(
                id = "rem-daily-int",
                title = "24h check",
                fireAt = "2026-12-19T10:00:00Z",
                status = "scheduled",
                recurrence = AgentReminderRecurrence("interval", "every 24h", everyMs = 24 * hour),
                hasRunFields = true,
            )
        val ninetyMinReminder =
            AgentReminderSummary(
                id = "rem-90m",
                title = "90m check",
                fireAt = "2026-12-18T11:30:00Z",
                status = "scheduled",
                recurrence = AgentReminderRecurrence("interval", "every 90m", everyMs = 90 * minute),
                hasRunFields = true,
            )

        var activeLocale by mutableStateOf(AppLocale.SimplifiedChinese)
        StringDesc.localeType = activeLocale.stringDescLocaleType

        setContent {
            key(activeLocale) {
                RaftDesignSystemTheme {
                    Column {
                        RaftText(formatReminderDuration(18 * hour + 6 * minute), modifier = Modifier.testTag("dur-18h6m"))
                        RaftText(formatReminderDuration(24 * hour), modifier = Modifier.testTag("dur-1d"))
                        RaftText(formatReminderDuration(51 * hour), modifier = Modifier.testTag("dur-51h"))
                        RaftText(formatReminderDuration(120 * hour), modifier = Modifier.testTag("dur-5d"))
                        RaftText(formatReminderDuration(21 * 24 * hour), modifier = Modifier.testTag("dur-21d"))
                        RaftText(formatRunScheduledFor(lateCrossDay, shanghai, fixedNowMs), modifier = Modifier.testTag("sched-cross"))
                        RaftText(formatRunScheduledFor(lateSameDay, shanghai, fixedNowMs), modifier = Modifier.testTag("sched-same"))
                        RaftText(formatRunScheduledFor(latePrevYear, shanghai, fixedNowMs), modifier = Modifier.testTag("sched-prev-year"))
                        RaftText(formatRunDayHeading("2026-12-15", shanghai, fixedNowMs), modifier = Modifier.testTag("day-same-year"))
                        RaftText(formatRunDayHeading("2025-12-31", shanghai, fixedNowMs), modifier = Modifier.testTag("day-prev-year"))
                        RaftText(reminderScheduleLine(missedDaily, shanghai, fixedNowMs), modifier = Modifier.testTag("missed-line"))
                        RaftText(formatReminderSchedule(reminderSchedule(hourlyReminder), shanghai, fixedNowMs), modifier = Modifier.testTag("sched-hourly"))
                        RaftText(formatReminderSchedule(reminderSchedule(everyDayReminder), shanghai, fixedNowMs), modifier = Modifier.testTag("sched-everyday"))
                        RaftText(formatReminderSchedule(reminderSchedule(ninetyMinReminder), shanghai, fixedNowMs), modifier = Modifier.testTag("sched-90m"))
                    }
                }
            }
        }

        // Simplified Chinese checks (exact parity with botiverse/slock#19493).
        onNodeWithTag("dur-18h6m").assertTextEquals("18 小时 6 分钟")
        onNodeWithTag("dur-51h").assertTextEquals("2 天 3 小时")
        onNodeWithTag("sched-cross").assertTextEquals("原定 12月17日 23:02")
        onNodeWithTag("sched-same").assertTextEquals("原定 06:30")
        onNodeWithTag("sched-prev-year").assertTextEquals("原定 2025年12月31日 23:00")
        onNodeWithTag("day-same-year").assertTextEquals("12月15日")
        onNodeWithTag("day-prev-year").assertTextEquals("2025年12月31日")
        onNodeWithTag("missed-line").assertTextEquals("每天 08:30")
        onNodeWithTag("sched-hourly").assertTextEquals("每小时")
        onNodeWithTag("sched-everyday").assertTextEquals("每天")
        onNodeWithTag("sched-90m").assertTextEquals("每 1 小时 30 分钟")

        // Switch to English.
        runOnIdle {
            StringDesc.localeType = AppLocale.English.stringDescLocaleType
            activeLocale = AppLocale.English
        }
        waitForIdle()
        onNodeWithTag("dur-18h6m").assertTextEquals("18 hours 6 minutes")
        onNodeWithTag("dur-51h").assertTextEquals("2 days 3 hours")
        onNodeWithTag("sched-cross").assertTextEquals("due Dec 17, 23:02")
        onNodeWithTag("sched-same").assertTextEquals("due 06:30")
        onNodeWithTag("sched-prev-year").assertTextEquals("due Dec 31, 2025, 23:00")
        onNodeWithTag("missed-line").assertTextEquals("Daily at 08:30")
        onNodeWithTag("sched-hourly").assertTextEquals("Hourly")
        onNodeWithTag("sched-everyday").assertTextEquals("Every day")
        onNodeWithTag("sched-90m").assertTextEquals("Every 1 hour 30 minutes")

        // Switch to Japanese (verifies fixed agent_reminder_runs_date_with_year includes 月).
        runOnIdle {
            StringDesc.localeType = AppLocale.Japanese.stringDescLocaleType
            activeLocale = AppLocale.Japanese
        }
        waitForIdle()
        onNodeWithTag("sched-prev-year").assertTextEquals("予定 2025年12月31日 23:00")
        onNodeWithTag("day-same-year").assertTextEquals("12月15日")
        onNodeWithTag("day-prev-year").assertTextEquals("2025年12月31日")
        onNodeWithTag("sched-hourly").assertTextEquals("毎時")
        onNodeWithTag("sched-everyday").assertTextEquals("毎日")

        // Switch to Russian (verifies ru.json plural rules for days: 1 день / 2 дня / 5 дней / 21 день).
        runOnIdle {
            StringDesc.localeType = AppLocale.Russian.stringDescLocaleType
            activeLocale = AppLocale.Russian
        }
        waitForIdle()
        onNodeWithTag("dur-1d").assertTextEquals("1 день")
        onNodeWithTag("dur-51h").assertTextEquals("2 дня 3 часа")
        onNodeWithTag("dur-5d").assertTextEquals("5 дней")
        onNodeWithTag("dur-21d").assertTextEquals("21 день")
        onNodeWithTag("sched-hourly").assertTextEquals("Каждый час")
        onNodeWithTag("sched-everyday").assertTextEquals("Каждый день")
    }

    @Test
    fun missedDetailHeaderOmitsNextAndTaskChipKeepsFullRefBesideLongTitle() = runRobolectricComposeUiTest {
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        val reminder =
            AgentReminderSummary(
                id = "rem-missed-detail",
                title = "CI 巡检",
                fireAt = "2026-12-18T09:00:00Z",
                createdAt = "2026-12-12T08:00:00Z",
                status = "scheduled",
                messageRef = "#proj-frontend:m1",
                messagePermalink = "https://app.raft.build/s/raft/c/proj-frontend/m/m1",
                recurrence = AgentReminderRecurrence("interval", "every 30m", everyMs = 30 * 60_000L),
                hasRunFields = true,
                missed = AgentReminderMissed("2026-12-18T09:00:00Z"),
            )
        val crossDayRun =
            AgentReminderRun(
                runId = "run-task-chip",
                ownerAgentId = "ag-1",
                scheduledAt = "2026-12-17T22:02:00Z",
                firedAt = "2026-12-18T08:08:00Z",
                timing = "late",
                lateByMs = (10 * 60 + 6) * 60_000L,
                skippedSlots = 20,
                handledAt = "2026-12-18T08:09:00Z",
                tasks =
                    listOf(
                        AgentReminderRunTask(
                            id = "task-long",
                            channelId = "ch-1",
                            channelType = "channel",
                            taskNumber = 79,
                            ref = "#proj-frontend:#79",
                            title = "A very long task title that must truncate cleanly while keeping the task reference chip completely intact",
                            status = "in_progress",
                            conversationChannelId = "conv-79",
                            legacy = false,
                        )
                    ),
            )

        setContent {
            RaftDesignSystemTheme {
                ReminderDetailPage(
                    reminderId = reminder.id,
                    reminder = reminder,
                    loading = false,
                    error = null,
                    onRetryList = null,
                    managedBy = ReminderManagedBy.Builtin,
                    timeContext = utcTime,
                    nowEpochMillis = fixedNowMs,
                    onOpenMessageRef = {},
                    loadRuns = { _, _, _ -> DataResult.Content(AgentReminderRunsPage(listOf(crossDayRun), nextCursor = null)) },
                )
            }
        }

        // Missed reminder header omits "· 下次 ..." and uses unified Chinese date "12月12日".
        onNodeWithTag("reminder-detail-schedule").assertTextEquals("每 30 分钟")
        onNodeWithTag("reminder-set-in").assertTextEquals("在 #proj-frontend 设置 · 12月12日")
        onNodeWithTag("reminder-run-scheduled").assertTextEquals("原定 12月17日 22:02")
        onNodeWithText("晚了 10 小时 6 分钟，补响 · 跳过了 20 次 · 已处理").assertIsDisplayed()
        onNodeWithTag("reminder-run-task-chip-task-long").assertIsDisplayed()
        onNodeWithText("#proj-frontend:#79").assertIsDisplayed()
    }

    @Test
    fun systemNoticeReminderLinkPlainSystemLineAndOperatorEventWrapInNarrowPane() = runRobolectricComposeUiTest {
        val reminderSetMeta = """
            {
              "kind": "system-notice",
              "version": 1,
              "lines": [
                {
                  "key": "systemNotice.reminder.set.interval",
                  "text": {
                    "en": "{agent} set a reminder · every {every} · first {first}",
                    "zh-cn": "{agent} 设好了提醒 · 每 {every} · 首次 {first}"
                  },
                  "params": {
                    "agent": { "kind": "agent", "id": "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b", "fallback": "rem-agent" },
                    "every": { "type": "duration", "ms": 1800000 },
                    "first": { "type": "time", "epochMs": 1797595200000 }
                  }
                }
              ],
              "subject": {
                "kind": "reminder",
                "reminderId": "rem-wrap-1",
                "ownerAgentId": "ag-1"
              }
            }
        """.trimIndent()
        val wireMeta = Json { ignoreUnknownKeys = true }.decodeFromString(WireActionCardMetadata.serializer(), reminderSetMeta)
        val reminderMessage =
            RaftThreadMessageItem(
                id = "msg-wrap-link",
                authorId = "system",
                authorName = "System",
                body = "rem-agent set a reminder · every 30 minutes · first Dec 18, 12:00",
                timestampLabel = "2026-12-18T10:00:00Z",
                messageType = "system",
                metadata = wireMeta.toMessageItemMetadata(),
            )
        val longPlainSystem =
            RaftThreadMessageItem(
                id = "msg-wrap-plain",
                authorId = "system",
                authorName = "System",
                body = "Migration completed: rem-agent moved from old-workstation-box to new-production-cluster in 16 minutes.",
                timestampLabel = "2026-12-18T10:05:00Z",
                messageType = "system",
            )
        val longOperatorEvent =
            AgentOperatorEvent(
                id = "op-wrap-1",
                atEpochMillis = fixedNowMs,
                kind = AgentOperatorEventKind.MigrationStarted,
                actor = AgentOperatorEventActor.User("Administrator"),
                fromComputer = "old-workstation-box-east",
                toComputer = "new-production-cluster-west",
            )
        val agent =
            MemberProfile(
                id = MemberId("ag-1"),
                displayName = "rem-agent",
                handle = "rem-agent",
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
                        // 220dp narrow pane forces wrapping on all three system-line surfaces (botiverse/slock#19499).
                        Box(Modifier.width(220.dp)) {
                            Column {
                                ThreadSystemMessageRow(
                                    message = reminderMessage,
                                    timestampValue = "2026-12-18T10:00:00Z",
                                )
                                ThreadSystemMessageRow(
                                    message = longPlainSystem,
                                    timestampValue = "2026-12-18T10:05:00Z",
                                )
                                MembersAgentActivityOperatorEvents(
                                    events = listOf(longOperatorEvent),
                                    timeContext = utcTime,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Caption lineHeight is 16dp; wrapped multi-line text is strictly taller than 24dp.
        val linkNode = onNodeWithTag("system-notice-reminder-link").assertIsDisplayed()
        assertTrue(linkNode.getUnclippedBoundsInRoot().height > 24.dp, "reminder link must wrap instead of clipping to 1 line")
        val linkText =
            linkNode.fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString("") { it.text }
                .orEmpty()
        assertTrue(linkText.contains("\u00a0· "), "system-notice separators must bind to preceding words (slock#19502): $linkText")
        assertFalse(linkText.contains(" · "), "unbound ' · ' separator must not appear in system-notice text: $linkText")
        linkNode.performClick()
        assertEquals(listOf("ag-1" to "rem-wrap-1"), opened)

        val plainNode = onNode(hasText("Migration completed:", substring = true), useUnmergedTree = true).assertIsDisplayed()
        assertTrue(plainNode.getUnclippedBoundsInRoot().height > 24.dp, "plain system line must wrap instead of clipping to 1 line")

        val opNode = onNodeWithTag("activity-overview-operator-event").assertIsDisplayed()
        assertTrue(opNode.getUnclippedBoundsInRoot().height > 28.dp, "operator event line must wrap instead of clipping to 1 line")
    }

    @Test
    fun systemNoticeAgentTurnRefusedShowsManagerSuffixOnlyForSameServerManagers() = runRobolectricComposeUiTest {
        val agentId = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
        val turnId = "11111111-2222-4333-8444-555555555555"
        val refusedMeta = """
            {
              "kind": "system-notice",
              "version": 1,
              "lines": [
                {
                  "key": "systemNotice.agent.turnRefused.cyber",
                  "text": {
                    "en": "{agent} couldn't reply: blocked by a cybersecurity safety check."
                  },
                  "params": {
                    "agent": { "kind": "agent", "id": "$agentId", "fallback": "Niko" }
                  }
                }
              ],
              "subject": {
                "kind": "agent_turn_refused",
                "agentId": "$agentId",
                "turnId": "$turnId",
                "refusalCategory": "cyber",
                "partialOutput": false
              }
            }
        """.trimIndent()
        val wireMeta = Json { ignoreUnknownKeys = true }.decodeFromString(WireActionCardMetadata.serializer(), refusedMeta)
        val refusedMessage =
            RaftThreadMessageItem(
                id = "msg-turn-refused",
                authorId = "system",
                authorName = "System",
                body = "Niko couldn't reply: blocked by a cybersecurity safety check.",
                timestampLabel = "2026-12-30T10:00:00Z",
                messageType = "system",
                systemSubtype = "agent.turn_refused",
                metadata = wireMeta.toMessageItemMetadata(),
            )
        val agent =
            MemberProfile(
                id = MemberId(agentId),
                displayName = "Niko",
                handle = "niko",
                kind = MemberKind.Agent,
                serverId = ServerId("srv-1"),
                agentCreatorUserId = "user-manager",
                agentCreatorType = "human",
            )
        val openedLogsFor = mutableListOf<String>()
        var viewerUserId by mutableStateOf("user-manager")
        var readOnlyProjection by mutableStateOf(false)
        var shareImageMode by mutableStateOf(false)

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = viewerUserId),
                LocalThreadActionCardNames provides ThreadActionCardNameLookup.None,
                LocalThreadViewerServerId provides "srv-1",
                LocalThreadReminderNoticeHost provides
                    ThreadReminderNoticeHost(
                        reminderRunsEnabled = true,
                        currentUserId = viewerUserId,
                        currentServerId = "srv-1",
                        canEditAgents = false,
                        findAgent = { id -> if (id == agentId) agent else null },
                        onOpenReminder = { _, _ -> },
                        readOnlyProjection = readOnlyProjection,
                        onOpenAgentActivity = { id -> openedLogsFor.add(id) },
                    ),
            ) {
                RaftDesignSystemTheme {
                    ThreadTaskHandoffFixtures.WithTime {
                        ThreadSystemMessageRow(
                            message = refusedMessage,
                            timestampValue = "2026-12-30T10:00:00Z",
                            onOpenMember = if (shareImageMode) null else { _ -> },
                        )
                    }
                }
            }
        }

        // Same-server manager sees short turnId + View logs link.
        onNodeWithTag("system-notice-turn-refused-manager", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("system-notice-turn-refused-turn-id", useUnmergedTree = true).assertTextEquals("11111111")
        onNodeWithTag("system-notice-turn-refused-view-logs", useUnmergedTree = true).assertIsDisplayed().performClick()
        assertEquals(listOf(agentId), openedLogsFor)

        // Read-only cross-server projection hides manager suffix.
        runOnIdle { readOnlyProjection = true }
        waitForIdle()
        onNodeWithTag("system-notice-turn-refused-manager", useUnmergedTree = true).assertDoesNotExist()

        // Share image mode (onOpenMember == null) hides manager suffix.
        runOnIdle {
            readOnlyProjection = false
            shareImageMode = true
        }
        waitForIdle()
        onNodeWithTag("system-notice-turn-refused-manager", useUnmergedTree = true).assertDoesNotExist()

        // Non-manager sees plain notice text with no manager suffix.
        runOnIdle {
            shareImageMode = false
            viewerUserId = "user-member"
        }
        waitForIdle()
        onNodeWithTag("system-notice-turn-refused-manager", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Niko couldn't reply: blocked by a cybersecurity safety check.", useUnmergedTree = true).assertExists()
    }
}
