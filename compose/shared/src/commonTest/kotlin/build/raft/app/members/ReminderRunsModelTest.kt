@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.members

import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentReminderMissed
import build.raft.app.data.AgentReminderRecurrence
import build.raft.app.data.AgentReminderRun
import build.raft.app.data.AgentReminderRunTask
import build.raft.app.data.AgentReminderRunsPage
import build.raft.app.data.AgentReminderSnapshot
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.AgentRemindersLoadState
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.REMINDER_RUNS_FEATURE_FLAG_KEY
import build.raft.app.data.REGISTERED_SERVER_FEATURE_FLAG_KEYS
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.ReminderManagedBy
import build.raft.app.data.SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS
import build.raft.app.data.SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedAgentDetailIntent
import build.raft.app.data.SharedAgentDetailStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.SystemNoticeSubject
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.isSystemNoticeMetadataKey
import build.raft.app.data.parseSharedAgentReminders
import build.raft.app.data.parseSharedReminderRunsPage
import build.raft.app.data.readSystemNotice
import build.raft.app.data.readSystemNoticeSubject
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.data.systemNotice
import build.raft.app.data.systemNoticeOf
import build.raft.app.data.systemNoticeSubject
import build.raft.app.data.systemNoticeSubjectOf
import build.raft.app.data.toJsonObject
import build.raft.app.data.toMessageItemMetadata
import build.raft.app.data.toMessageMetadata
import build.raft.app.members.reminders.EmptyRunsState
import build.raft.app.members.reminders.REMINDER_FIRED_ONCE_KEEP_MS
import build.raft.app.members.reminders.REMINDER_MISSED_LONG_MS
import build.raft.app.members.reminders.ReminderAccessRegistry
import build.raft.app.members.reminders.ReminderDurationPart
import build.raft.app.members.reminders.ReminderDurationUnit
import build.raft.app.members.reminders.ReminderRowState
import build.raft.app.members.reminders.ReminderRunState
import build.raft.app.members.reminders.ReminderRunsAction
import build.raft.app.members.reminders.ReminderRunsMoreFailure
import build.raft.app.members.reminders.ReminderRunsState
import build.raft.app.members.reminders.ReminderSchedule
import build.raft.app.members.reminders.ReminderTone
import build.raft.app.members.reminders.RunTasksLine
import build.raft.app.members.reminders.agentProfileAccessOf
import build.raft.app.members.reminders.canOpenAgentReminders
import build.raft.app.members.reminders.emptyRunsState
import build.raft.app.members.reminders.formatReminderClockAt
import build.raft.app.members.reminders.formatReminderRuleTime
import build.raft.app.members.reminders.formatReminderRunTaskLabel
import build.raft.app.members.reminders.groupRunsByDay
import build.raft.app.members.reminders.nextRunsCursor
import build.raft.app.members.reminders.reduceReminderRuns
import build.raft.app.members.reminders.reminderDurationParts
import build.raft.app.members.reminders.reminderRowState
import build.raft.app.members.reminders.reminderRowSummary
import build.raft.app.members.reminders.reminderRowTone
import build.raft.app.members.reminders.reminderRunState
import build.raft.app.members.reminders.reminderRunTone
import build.raft.app.members.reminders.reminderSchedule
import build.raft.app.members.reminders.reminderSetIn
import build.raft.app.members.reminders.resolveReminderRunsFlag
import build.raft.app.members.reminders.runTasksLine
import build.raft.app.members.reminders.splitReminders
import build.raft.app.members.reminders.stepReminderCivilDate
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftCivilDate
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.network.raftMobileApiRouteTemplate
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideController
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract & logic tests for reminder runs on the Agent Profile (`reminder_runs_v0`,
 * `#wg-mobile-sync:#566`, verified against `botiverse/slock` `346742ea` / `fd01b335`).
 */
class ReminderRunsModelTest {

    private class FakeFeatureFlagsApi(private val response: HomeNetworkResponse) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse = response
    }

    @AfterTest
    fun resetRegistry() {
        ReminderAccessRegistry.clearForTests()
    }

    @Test
    fun reminderRunsFlagDefaultsOffAndSupportsServerAndDiagnosticsOverrides() = runTest {
        val server = ServerId("srv-1")
        assertEquals("reminder_runs_v0", REMINDER_RUNS_FEATURE_FLAG_KEY)
        assertTrue(REMINDER_RUNS_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(REMINDER_RUNS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        assertFalse(REMINDER_RUNS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_LAST_KNOWN_KEYS)

        val flags =
            SharedServerFeatureFlags(
                FakeFeatureFlagsApi(
                    HomeNetworkResponse(
                        code = 200,
                        bodyText = """{"evaluations":[{"key":"$REMINDER_RUNS_FEATURE_FLAG_KEY","enabled":true,"reason":"server_rule"}]}""",
                    )
                )
            )
        assertFalse(flags.isReminderRunsEnabled(null))
        assertFalse(flags.isReminderRunsEnabled(server), "unresolved defaults OFF")
        flags.prefetch(server)
        assertTrue(flags.isReminderRunsEnabled(server))
        assertFalse(flags.isReminderRunsEnabled(ServerId("srv-2")), "other server stays OFF")

        val registry =
            DiagnosticFeatureFlagOverrideRegistry(
                nowMillis = { 1000L },
                readStateController = ReadStateV1DiagnosticOverrideController(nowMillis = { 1000L }),
            )
        assertTrue(REMINDER_RUNS_FEATURE_FLAG_KEY in registry.supportedKeys)

        registry.setMode(REMINDER_RUNS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertFalse(resolveReminderRunsFlag(flags, registry, "srv-2"), "unentitled override ignored")

        registry.configureEntitlement(true)
        registry.setMode(REMINDER_RUNS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOff)
        assertFalse(resolveReminderRunsFlag(flags, registry, server.value))

        registry.setMode(REMINDER_RUNS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.ForceOn)
        assertTrue(resolveReminderRunsFlag(flags, registry, "srv-2"))

        registry.setMode(REMINDER_RUNS_FEATURE_FLAG_KEY, DiagnosticFeatureFlagOverrideMode.Server)
        assertTrue(resolveReminderRunsFlag(flags, registry, server.value))
        assertFalse(resolveReminderRunsFlag(flags, registry, "srv-2"))
    }

    @Test
    fun apiRouteTemplateKeepsRunsWord() {
        assertEquals(
            "/api/reminders/:id/runs",
            raftMobileApiRouteTemplate("https://api.raft.build/api/reminders/00000000-0000-4000-8000-000000000001/runs?limit=20"),
        )
    }

    @Test
    fun parseSharedAgentRemindersDistinguishesAbsentVsNullLastRunAndParsesStructuredFields() {
        // Canonical upstream wire shape (`botiverse/slock` `346742ea` `packages/server/src/routes/reminders.ts`).
        val flagOffJson = """
            {
              "reminders": [
                {
                  "reminderId": "rem-off",
                  "ownerAgentId": "ag-1",
                  "title": "Daily standup",
                  "fireAt": "2026-12-19T09:00:00.000Z",
                  "createdAt": "2026-12-10T08:00:00.000Z",
                  "status": "scheduled",
                  "msgRef": "#eng:abc123",
                  "msgPermalink": "https://app.raft.build/s/raft/c/eng/m/abc123",
                  "recurrence": {
                    "kind": "daily",
                    "description": "daily at 09:00 Asia/Shanghai",
                    "hour": 9,
                    "minute": 0,
                    "timeZone": "Asia/Shanghai"
                  }
                }
              ]
            }
        """.trimIndent()

        val offSnap = parseSharedAgentReminders(flagOffJson, MemberId("ag-1"))
        assertNotNull(offSnap)
        assertNull(offSnap.managedBy)
        assertFalse(offSnap.reminderAppInstalled)
        val offRow = offSnap.reminders.single()
        assertFalse(offRow.hasRunFields, "omitted lastRun must not read as explicit null")
        assertNull(offRow.lastRun)
        assertEquals(9, offRow.recurrence?.hour)
        assertEquals(0, offRow.recurrence?.minute)
        assertEquals("Asia/Shanghai", offRow.recurrence?.timeZone)

        val flagOnJson = """
            {
              "managedBy": "builtin",
              "reminderAppInstalled": true,
              "reminders": [
                {
                  "reminderId": "rem-never",
                  "ownerAgentId": "ag-1",
                  "title": "Never ran",
                  "fireAt": "2026-12-19T10:00:00.000Z",
                  "createdAt": "2026-12-18T08:00:00.000Z",
                  "status": "scheduled",
                  "msgRef": null,
                  "msgPermalink": null,
                  "recurrence": {
                    "kind": "weekly",
                    "description": "weekly mon,fri at 10:00 America/New_York",
                    "hour": 10,
                    "minute": 0,
                    "timeZone": "America/New_York",
                    "weekdays": [1, 5]
                  },
                  "lastRun": null,
                  "missed": null
                },
                {
                  "reminderId": "rem-ran",
                  "ownerAgentId": "ag-1",
                  "title": "Heartbeat",
                  "fireAt": "2026-12-18T11:00:00.000Z",
                  "firedAt": "2026-12-18T10:05:00.000Z",
                  "createdAt": "2026-12-01T00:00:00.000Z",
                  "status": "scheduled",
                  "msgRef": "#ops:999",
                  "msgPermalink": null,
                  "recurrence": {
                    "kind": "interval",
                    "description": "every 1h",
                    "everyMs": 3600000
                  },
                  "lastRun": {
                    "runId": "run-1",
                    "ownerAgentId": "ag-1",
                    "scheduledAt": "2026-12-18T10:00:00.000Z",
                    "firedAt": "2026-12-18T10:05:00.000Z",
                    "timing": "late",
                    "lateByMs": 300000,
                    "skippedSlots": 2,
                    "handledAt": "2026-12-18T10:05:10.000Z"
                  },
                  "missed": { "dueAt": "2026-12-18T10:30:00.000Z" }
                }
              ]
            }
        """.trimIndent()

        val onSnap = parseSharedAgentReminders(flagOnJson, MemberId("ag-1"))
        assertNotNull(onSnap)
        assertEquals(ReminderManagedBy.Builtin, onSnap.managedBy)
        assertTrue(onSnap.reminderAppInstalled)
        assertEquals(2, onSnap.reminders.size)

        val neverRow = onSnap.reminders[0]
        assertTrue(neverRow.hasRunFields, "explicit lastRun: null sets hasRunFields = true")
        assertNull(neverRow.lastRun)
        assertEquals(listOf(1, 5), neverRow.recurrence?.weekdays)

        val ranRow = onSnap.reminders[1]
        assertTrue(ranRow.hasRunFields)
        assertEquals("run-1", ranRow.lastRun?.runId)
        assertEquals("late", ranRow.lastRun?.timing)
        assertEquals(300_000L, ranRow.lastRun?.lateByMs)
        assertEquals(2, ranRow.lastRun?.skippedSlots)
        assertEquals("2026-12-18T10:30:00.000Z", ranRow.missed?.dueAt)
    }

    @Test
    fun parseSharedReminderRunsPageParsesTasksHiddenCountAndCursor() {
        val pageJson = """
            {
              "runs": [
                {
                  "runId": "run-2",
                  "ownerAgentId": "ag-1",
                  "scheduledAt": "2026-12-18T09:00:00.000Z",
                  "firedAt": "2026-12-18T09:00:01.000Z",
                  "timing": "on_time",
                  "lateByMs": 1000,
                  "skippedSlots": 0,
                  "handledAt": "2026-12-18T09:00:05.000Z",
                  "tasks": [
                    {
                      "id": "t-1",
                      "channelId": "c-1",
                      "channelType": "channel",
                      "taskNumber": 7,
                      "ref": "#ops:#7",
                      "title": "Restart worker",
                      "status": "in_progress",
                      "conversationChannelId": "conv-7",
                      "legacy": false
                    },
                    {
                      "id": "t-2",
                      "channelId": "dm-1",
                      "channelType": "dm",
                      "taskNumber": 3,
                      "ref": null,
                      "title": "Follow up",
                      "status": "todo",
                      "conversationChannelId": "conv-3",
                      "legacy": false
                    }
                  ],
                  "hiddenTaskCount": 2
                }
              ],
              "nextCursor": "opaque-cursor-1"
            }
        """.trimIndent()

        val page = parseSharedReminderRunsPage(pageJson)
        assertNotNull(page)
        assertEquals("opaque-cursor-1", page.nextCursor)
        val run = page.runs.single()
        assertEquals("run-2", run.runId)
        assertEquals(2, run.tasks.size)
        assertEquals("#ops:#7", run.tasks[0].ref)
        assertNull(run.tasks[1].ref)
        assertEquals(2, run.hiddenTaskCount)
        assertEquals("dm:@artin:#3", formatReminderRunTaskLabel(run.tasks[1], dmPeerName = "artin"))
        assertEquals("#3", formatReminderRunTaskLabel(run.tasks[1], dmPeerName = null))
    }

    @Test
    fun systemNoticeSubjectParsesRoundTripsAndDegradesGracefully() {
        val rawWithSubject = """
            {
              "kind": "system-notice",
              "version": 1,
              "lines": [
                {
                  "key": "systemNotice.reminder.fired",
                  "text": { "en": "Reminder went off" }
                }
              ],
              "subject": {
                "kind": "reminder",
                "reminderId": "rem-42",
                "ownerAgentId": "ag-7"
              }
            }
        """.trimIndent()

        val meta = Json { ignoreUnknownKeys = true }.decodeFromString(WireActionCardMetadata.serializer(), rawWithSubject)
        val notice = meta.systemNotice()
        assertNotNull(notice)
        assertEquals(SystemNoticeSubject.Reminder("rem-42", "ag-7"), notice.subject)

        // Round-trip through message metadata string.
        val projected = meta.toMessageItemMetadata()
        val readBack = systemNoticeOf(projected)
        assertNotNull(readBack)
        assertEquals(SystemNoticeSubject.Reminder("rem-42", "ag-7"), readBack.subject)
        assertEquals(SystemNoticeSubject.Reminder("rem-42", "ag-7"), systemNoticeSubjectOf(projected))
        assertTrue(projected.keys.all { isSystemNoticeMetadataKey(it) })

        // Unknown subject kind is dropped without refusing the notice.
        val unknownSubjectObj =
            Json.parseToJsonElement(
                """{"kind":"system-notice","version":1,"lines":[{"key":"systemNotice.test.ok","text":{"en":"Hi"}}],"subject":{"kind":"future","id":"x"}}"""
            ).jsonObject
        val noticeWithDroppedSubject = readSystemNotice(unknownSubjectObj)
        assertNotNull(noticeWithDroppedSubject)
        assertNull(noticeWithDroppedSubject.subject)
        assertFalse("subject" in noticeWithDroppedSubject.toJsonObject())

        // Standalone subject still parses even when lines fail to parse (e.g. future version).
        val futureNotice =
            Json { ignoreUnknownKeys = true }.decodeFromString(
                WireActionCardMetadata.serializer(),
                """{"kind":"system-notice","version":99,"lines":[],"subject":{"kind":"reminder","reminderId":"rem-9","ownerAgentId":"ag-9"}}""",
            )
        assertNull(futureNotice.systemNotice())
        assertEquals(SystemNoticeSubject.Reminder("rem-9", "ag-9"), futureNotice.systemNoticeSubject())
        val fallbackMeta = futureNotice.toMessageItemMetadata()
        assertEquals(SystemNoticeSubject.Reminder("rem-9", "ag-9"), systemNoticeSubjectOf(fallbackMeta))
        assertTrue(fallbackMeta.keys.all { isSystemNoticeMetadataKey(it) })

        // Overlong IDs (> 200 chars) are rejected.
        val tooLongId = "a".repeat(201)
        val overlong =
            Json.parseToJsonElement(
                """{"kind":"system-notice","subject":{"kind":"reminder","reminderId":"$tooLongId","ownerAgentId":"ag-1"}}"""
            )
        assertNull(readSystemNoticeSubject(overlong))
    }

    @Test
    fun agentTurnRefusedSubjectParsesRoundTripsAndValidatesUuidFields() {
        val agentId = "3f2a1c4e-5b6d-4e7f-8a9b-0c1d2e3f4a5b"
        val turnId = "11111111-2222-4333-8444-555555555555"
        val raw =
            """
            {
              "kind": "system-notice",
              "version": 1,
              "lines": [
                {
                  "key": "systemNotice.agent.turnRefused.cyber",
                  "text": { "en": "Ada couldn't reply: blocked by a cybersecurity safety check." }
                }
              ],
              "subject": {
                "kind": "agent_turn_refused",
                "agentId": "$agentId",
                "turnId": "$turnId",
                "refusalCategory": "cyber",
                "partialOutput": true
              }
            }
            """.trimIndent()
        val wire = Json { ignoreUnknownKeys = true }.decodeFromString(WireActionCardMetadata.serializer(), raw)
        val expected =
            SystemNoticeSubject.AgentTurnRefused(
                agentId = agentId,
                turnId = turnId,
                refusalCategory = build.raft.app.model.AgentFailedTurnRefusalCategory.Cyber,
                partialOutput = true,
            )
        assertEquals(expected, wire.systemNotice()?.subject)
        val projected = wire.toMessageItemMetadata()
        assertEquals(expected, systemNoticeOf(projected)?.subject)
        assertEquals(expected, systemNoticeSubjectOf(projected))

        // Unknown refusalCategory string degrades to null without dropping the subject.
        val unknownCat =
            Json.parseToJsonElement(
                """{"kind":"system-notice","subject":{"kind":"agent_turn_refused","agentId":"$agentId","turnId":"$turnId","refusalCategory":"future_cat","partialOutput":false}}"""
            )
        assertEquals(
            SystemNoticeSubject.AgentTurnRefused(agentId = agentId, turnId = turnId, refusalCategory = null, partialOutput = false),
            readSystemNoticeSubject(unknownCat),
        )

        // Non-UUID ids, non-boolean partialOutput, or non-string refusalCategory are rejected.
        assertNull(
            readSystemNoticeSubject(
                Json.parseToJsonElement(
                    """{"kind":"system-notice","subject":{"kind":"agent_turn_refused","agentId":"not-a-uuid","turnId":"$turnId","partialOutput":false}}"""
                )
            )
        )
        assertNull(
            readSystemNoticeSubject(
                Json.parseToJsonElement(
                    """{"kind":"system-notice","subject":{"kind":"agent_turn_refused","agentId":"$agentId","turnId":"$turnId","partialOutput":"false"}}"""
                )
            )
        )
        assertNull(
            readSystemNoticeSubject(
                Json.parseToJsonElement(
                    """{"kind":"system-notice","subject":{"kind":"agent_turn_refused","agentId":"$agentId","turnId":"$turnId","refusalCategory":123,"partialOutput":false}}"""
                )
            )
        )
    }

    @Test
    fun realtimeEventMapperExtractsOwnerAgentIdOnAllReminderEvents() {
        val mapper = RealtimeEventMapper()

        val fired =
            mapper.map(
                RealtimeSocketEvents.ReminderFired,
                """{"reminderId":"rem-1","ownerAgentId":"ag-1","firedAt":"2026-12-18T10:00:00Z","catchup":false,"nextFireAt":null}""",
            )
        val firedRefresh = assertIs<RealtimeRefreshRequired>(fired)
        assertEquals(RealtimeRefreshScope.Reminders, firedRefresh.scope)
        assertEquals(MemberId("ag-1"), firedRefresh.memberId)
        assertEquals("rem-1", firedRefresh.subjectId)

        val scheduled =
            mapper.map(
                RealtimeSocketEvents.ReminderScheduled,
                """{"reminder":{"reminderId":"rem-2","ownerAgentId":"ag-2","title":"Ping","fireAt":"2026-12-19T10:00:00Z","status":"scheduled"}}""",
            )
        val scheduledRefresh = assertIs<RealtimeRefreshRequired>(scheduled)
        assertEquals(RealtimeRefreshScope.Reminders, scheduledRefresh.scope)
        assertEquals(MemberId("ag-2"), scheduledRefresh.memberId)
        assertEquals("rem-2", scheduledRefresh.subjectId)

        val canceled =
            mapper.map(
                RealtimeSocketEvents.ReminderCanceled,
                """{"reminderId":"rem-3","ownerAgentId":"ag-3"}""",
            )
        val canceledRefresh = assertIs<RealtimeRefreshRequired>(canceled)
        assertEquals(RealtimeRefreshScope.Reminders, canceledRefresh.scope)
        assertEquals(MemberId("ag-3"), canceledRefresh.memberId)
        assertEquals("rem-3", canceledRefresh.subjectId)
    }

    @Test
    fun sharedAgentDetailStoreSetAgentRemindersReplacesEmptyListCleanly() {
        val store = SharedAgentDetailStore()
        val agentId = MemberId("ag-1")
        val initialReminder = AgentReminderSummary(id = "r1", title = "Check", status = "scheduled")
        store.dispatch(SharedAgentDetailIntent.SelectMember(agentId))
        store.dispatch(
            SharedAgentDetailIntent.SetDetail(
                agentId = agentId,
                detail =
                    AgentDetailSnapshot(
                        agentId = agentId,
                        directMessages = emptyList(),
                        reminders = listOf(initialReminder),
                        remindersSnapshot = AgentReminderSnapshot(agentId = agentId, reminders = listOf(initialReminder), includesFired = true),
                        activity = emptyList(),
                    ),
                serverId = ServerId("srv-1"),
            )
        )
        assertEquals(1, store.state.value.detail?.reminders?.size)

        // Canceling the last reminder replaces the list with empty instead of retaining stale rows.
        store.dispatch(
            SharedAgentDetailIntent.SetAgentReminders(
                agentId = agentId,
                snapshot =
                    AgentReminderSnapshot(
                        agentId = agentId,
                        reminders = emptyList(),
                        managedBy = ReminderManagedBy.Builtin,
                        includesFired = true,
                        loadState = AgentRemindersLoadState.Loaded,
                    ),
            )
        )
        assertEquals(emptyList<AgentReminderSummary>(), store.state.value.detail?.reminders)
        assertEquals(AgentRemindersLoadState.Loaded, store.state.value.detail?.remindersSnapshot?.loadState)

        // Error state preserves error & traceId.
        val err = ScreenError(code = "reminders_failed", traceId = "0123456789abcdef0123456789abcdef")
        store.dispatch(SharedAgentDetailIntent.SetAgentRemindersError(agentId = agentId, error = err))
        assertEquals(AgentRemindersLoadState.Error, store.state.value.detail?.remindersSnapshot?.loadState)
        assertEquals(err, store.state.value.detail?.remindersSnapshot?.error)
    }

    @Test
    fun rowStateAndTonesFollowUpstreamPriority() {
        val nowMs = 1_797_588_000_000L // 2026-12-18T10:00:00Z
        val recentMissed =
            AgentReminderSummary(
                id = "r1",
                title = "Missed recent",
                hasRunFields = true,
                missed = AgentReminderMissed(dueAt = "2026-12-18T09:00:00.000Z"),
            )
        assertEquals(ReminderRowState.MissedRecent, reminderRowState(recentMissed, ReminderManagedBy.Builtin, nowMs))
        assertEquals(ReminderTone.Warning, reminderRowTone(ReminderRowState.MissedRecent))

        // Suppressed when managed by Reminder App.
        assertEquals(ReminderRowState.None, reminderRowState(recentMissed, ReminderManagedBy.ReminderApp, nowMs))

        val longMissed =
            AgentReminderSummary(
                id = "r2",
                title = "Missed >24h",
                hasRunFields = true,
                missed = AgentReminderMissed(dueAt = "2026-12-16T09:00:00.000Z"),
            )
        val longState = reminderRowState(longMissed, ReminderManagedBy.Builtin, nowMs)
        assertEquals(ReminderRowState.MissedSince("2026-12-16T09:00:00.000Z"), longState)
        assertEquals(ReminderTone.Warning, reminderRowTone(longState))

        // Absent run fields -> None; explicit null -> NeverRan.
        val noFields = AgentReminderSummary(id = "r3", title = "Old server", hasRunFields = false, lastRun = null)
        assertEquals(ReminderRowState.None, reminderRowState(noFields, null, nowMs))
        assertEquals(EmptyRunsState.NoneRecent, emptyRunsState(hasRunFields = false, lastRun = null))

        val neverRan = AgentReminderSummary(id = "r4", title = "New", hasRunFields = true, lastRun = null)
        assertEquals(ReminderRowState.NeverRan, reminderRowState(neverRan, ReminderManagedBy.Builtin, nowMs))
        assertEquals(ReminderTone.Muted, reminderRowTone(ReminderRowState.NeverRan))
        assertEquals(EmptyRunsState.NeverRan, emptyRunsState(hasRunFields = true, lastRun = null))

        val onTimeHandled =
            AgentReminderRun(
                runId = "run-ok",
                ownerAgentId = "ag-1",
                scheduledAt = "2026-12-18T09:00:00Z",
                firedAt = "2026-12-18T09:00:00Z",
                timing = "on_time",
                lateByMs = 0L,
                handledAt = "2026-12-18T09:00:02Z",
            )
        assertEquals(ReminderTone.Success, reminderRunTone(reminderRunState(onTimeHandled)))
        assertEquals(EmptyRunsState.NoneRecent, emptyRunsState(hasRunFields = true, lastRun = onTimeHandled))

        val onTimeUnhandled = onTimeHandled.copy(handledAt = null)
        assertEquals(ReminderTone.Neutral, reminderRunTone(reminderRunState(onTimeUnhandled)))

        val lateRun = onTimeHandled.copy(timing = "late", lateByMs = 120_000L, skippedSlots = 3)
        assertEquals(
            ReminderRunState.Late(lateByMs = 120_000L, skippedSlots = 3, handled = true),
            reminderRunState(lateRun),
        )
        assertEquals(ReminderTone.Warning, reminderRunTone(reminderRunState(lateRun)))
        assertTrue(REMINDER_MISSED_LONG_MS == 24L * 3_600_000L)
        assertTrue(REMINDER_FIRED_ONCE_KEEP_MS == 7L * 24L * 3_600_000L)
    }

    @Test
    fun splitRemindersAndSummarySortMissedFirstAndApply7DayOneTimeCut() {
        val nowMs = 1_797_588_000_000L // 2026-12-18T10:00:00Z
        val items =
            listOf(
                AgentReminderSummary(id = "sched-later", title = "Later", fireAt = "2026-12-19T12:00:00Z", status = "scheduled"),
                AgentReminderSummary(
                    id = "sched-missed",
                    title = "Missed",
                    fireAt = "2026-12-19T15:00:00Z",
                    status = "scheduled",
                    missed = AgentReminderMissed("2026-12-18T08:00:00Z"),
                ),
                AgentReminderSummary(id = "sched-sooner", title = "Sooner", fireAt = "2026-12-18T11:00:00Z", status = "scheduled"),
                AgentReminderSummary(id = "fired-recent", title = "Fired 1d", firedAt = "2026-12-17T10:00:00Z", status = "fired"),
                AgentReminderSummary(id = "fired-newer", title = "Fired 1h", firedAt = "2026-12-18T09:00:00Z", status = "fired"),
                AgentReminderSummary(id = "fired-old", title = "Fired 9d", firedAt = "2026-12-09T09:00:00Z", status = "fired"),
                AgentReminderSummary(
                    id = "fired-recurring",
                    title = "Recurring fired",
                    firedAt = "2026-12-18T09:30:00Z",
                    status = "fired",
                    recurrenceDescription = "every 1h",
                ),
                AgentReminderSummary(id = "canceled", title = "Canceled", status = "canceled"),
            )

        val split = splitReminders(items, nowMs)
        assertEquals(listOf("sched-missed", "sched-sooner", "sched-later"), split.active.map { it.id })
        assertEquals(listOf("fired-newer", "fired-recent"), split.firedOnce.map { it.id })

        val summaryOn = reminderRowSummary(items, runsOn = true, nowMs = nowMs)
        assertEquals(3, summaryOn.count)
        assertTrue(summaryOn.needsLook)

        val summaryOff = reminderRowSummary(items, runsOn = false, nowMs = nowMs)
        assertEquals(items.size, summaryOff.count)
        assertFalse(summaryOff.needsLook)
    }

    @Test
    fun groupRunsByDayScheduleParsingReducerAndAccessGuardsMatchWeb() {
        val run1 = AgentReminderRun("r1", "ag-1", "2026-12-18T08:00:00Z", "2026-12-18T08:00:00Z", "on_time", 0L)
        val run2 = AgentReminderRun("r2", "ag-1", "2026-12-17T08:00:00Z", "2026-12-17T08:00:00Z", "on_time", 0L)
        val run3 = AgentReminderRun("r3", "ag-1", "2026-12-18T10:00:00Z", "2026-12-18T10:00:00Z", "on_time", 0L)
        val grouped = groupRunsByDay(listOf(run1, run2, run3)) { it.firedAt.substring(0, 10) }
        assertEquals(listOf("2026-12-18", "2026-12-17"), grouped.map { it.day })
        assertEquals(listOf("r3", "r1"), grouped[0].runs.map { it.runId })

        // Schedule structured & fallback parsing.
        assertEquals(
            ReminderSchedule.Interval(1_800_000L),
            reminderSchedule(AgentReminderSummary("s1", "t", recurrenceDescription = "every 30m")),
        )
        assertEquals(
            ReminderSchedule.Interval(3_600_000L),
            reminderSchedule(AgentReminderSummary("s1h-m", "t", recurrenceDescription = "every 60m")),
        )
        assertEquals(
            ReminderSchedule.Interval(3_600_000L),
            reminderSchedule(AgentReminderSummary("s1h", "t", recurrenceDescription = "every 1h")),
        )
        assertEquals(
            ReminderSchedule.Interval(86_400_000L),
            reminderSchedule(AgentReminderSummary("s1d-h", "t", recurrenceDescription = "every 24h")),
        )
        assertEquals(
            ReminderSchedule.Interval(86_400_000L),
            reminderSchedule(AgentReminderSummary("s1d", "t", recurrenceDescription = "every 1d")),
        )
        assertEquals(
            ReminderSchedule.Daily(9, 0, "Asia/Shanghai"),
            reminderSchedule(AgentReminderSummary("s2", "t", recurrenceDescription = "daily at 09:00 Asia/Shanghai")),
        )
        assertEquals(
            ReminderSchedule.Weekly(listOf(1, 5), 10, 0, "America/New_York"),
            reminderSchedule(
                AgentReminderSummary(
                    "s3",
                    "t",
                    recurrence = AgentReminderRecurrence("weekly", "raw", hour = 10, minute = 0, timeZone = "America/New_York", weekdays = listOf(5, 1, 5)),
                )
            ),
        )
        assertEquals(
            ReminderSchedule.Text("every first Tuesday"),
            reminderSchedule(AgentReminderSummary("s4", "t", recurrenceDescription = "every first Tuesday")),
        )

        // SetIn anchor extraction.
        assertEquals("#eng", reminderSetIn("#eng:abc123"))
        assertEquals("dm:@artin:123", reminderSetIn("dm:@artin:123"))
        assertNull(reminderSetIn("  "))

        // RunTasksLine variants.
        assertEquals(RunTasksLine.None, runTasksLine(run1))
        assertEquals(RunTasksLine.HiddenOnly(2), runTasksLine(run1.copy(hiddenTaskCount = 2)))
        val t1 = AgentReminderRunTask("t1", "c1", "channel", 1, "#c:#1", "Fix", "todo")
        assertEquals(RunTasksLine.Tasks(listOf(t1), 1), runTasksLine(run1.copy(tasks = listOf(t1), hiddenTaskCount = 1)))

        // Pagination reducer (dedupe + 403 non-retryable).
        var state: ReminderRunsState = ReminderRunsState.Loading
        state = reduceReminderRuns(state, ReminderRunsAction.FirstPage(AgentReminderRunsPage(listOf(run3, run1), "cur-1")))
        assertEquals("cur-1", nextRunsCursor(state))
        state = reduceReminderRuns(state, ReminderRunsAction.MoreStarted)
        assertNull(nextRunsCursor(state))
        state = reduceReminderRuns(state, ReminderRunsAction.MorePage(AgentReminderRunsPage(listOf(run1, run2), "cur-2")))
        val ready = assertIs<ReminderRunsState.Ready>(state)
        assertEquals(listOf("r3", "r1", "r2"), ready.runs.map { it.runId })
        assertEquals("cur-2", ready.nextCursor)
        state = reduceReminderRuns(state, ReminderRunsAction.MoreFailed(forbidden = true))
        val forbiddenMore = assertIs<ReminderRunsState.Ready>(state)
        assertEquals(ReminderRunsMoreFailure.Forbidden, forbiddenMore.moreFailed)
        assertNull(forbiddenMore.nextCursor)

        // Access guards for SystemNoticeReminderLink.
        val baseAgent =
            MemberProfile(
                id = MemberId("ag-1"),
                displayName = "Reef",
                handle = "Reef",
                kind = MemberKind.Agent,
                serverId = ServerId("srv-1"),
                agentCreatorUserId = "user-creator",
                agentCreatorType = "human",
            )
        assertTrue(canOpenAgentReminders(agentProfileAccessOf(baseAgent, "user-creator", "srv-1", editAgents = false)))
        assertTrue(canOpenAgentReminders(agentProfileAccessOf(baseAgent, "user-admin", "srv-1", editAgents = true)))
        assertFalse(canOpenAgentReminders(agentProfileAccessOf(baseAgent, "user-other", "srv-1", editAgents = false)))
        assertFalse(canOpenAgentReminders(agentProfileAccessOf(baseAgent.copy(agentDeletedAt = "2026-12-01T00:00:00Z"), "user-creator", "srv-1", editAgents = true)))
        assertFalse(canOpenAgentReminders(agentProfileAccessOf(baseAgent.copy(managedByAppInstallId = "app-1"), "user-creator", "srv-1", editAgents = true)))
        assertFalse(canOpenAgentReminders(agentProfileAccessOf(baseAgent.copy(profileProjection = "channel_summary"), "user-creator", "srv-1", editAgents = true)))
        assertFalse(canOpenAgentReminders(agentProfileAccessOf(baseAgent.copy(serverId = ServerId("srv-other")), "user-creator", "srv-1", editAgents = true)))

        // Session 403 memory + clear on session switch.
        assertFalse(ReminderAccessRegistry.isForbidden("rem-403"))
        val revBefore = ReminderAccessRegistry.revision.value
        ReminderAccessRegistry.markForbidden("rem-403")
        assertTrue(ReminderAccessRegistry.isForbidden("rem-403"))
        assertTrue(ReminderAccessRegistry.revision.value > revBefore)
        val revAfterMark = ReminderAccessRegistry.revision.value
        ReminderAccessRegistry.clear()
        assertFalse(ReminderAccessRegistry.isForbidden("rem-403"))
        assertTrue(ReminderAccessRegistry.revision.value > revAfterMark)
    }

    @Test
    fun clockFormattingPreserves24hMidnightZeroAndStepsCalendarDaysSafely() {
        val ctx24h = RaftTimeContext(localOffsetMinutes = 0, timeFormat = "24h", timeZoneId = "UTC")
        val ctx12h = RaftTimeContext(localOffsetMinutes = 0, timeFormat = "12h", timeZoneId = "UTC")

        // 24h mode preserves tabular leading zero for midnight and single-digit hours.
        assertEquals("00:30", formatReminderClockAt("2026-12-18T00:30:00Z", ctx24h))
        assertEquals("09:05", formatReminderClockAt("2026-12-18T09:05:00Z", ctx24h))
        assertEquals("00:05", formatReminderRuleTime(0, 5, ctx24h))
        assertEquals("09:00", formatReminderRuleTime(9, 0, ctx24h))

        // 12h mode strips leading zero on single-digit hours while keeping 12:xx intact.
        assertEquals("12:30 AM", formatReminderClockAt("2026-12-18T00:30:00Z", ctx12h))
        assertEquals("9:05 AM", formatReminderClockAt("2026-12-18T09:05:00Z", ctx12h))
        assertEquals("12:05 AM", formatReminderRuleTime(0, 5, ctx12h))
        assertEquals("9:00 AM", formatReminderRuleTime(9, 0, ctx12h))

        // Calendar day stepping is DST-independent across month, leap-year, and year boundaries.
        assertEquals(RaftCivilDate(2024, 2, 29), stepReminderCivilDate(RaftCivilDate(2024, 3, 1), -1L))
        assertEquals(RaftCivilDate(2026, 12, 31), stepReminderCivilDate(RaftCivilDate(2027, 1, 1), -1L))
        assertEquals(RaftCivilDate(2027, 1, 1), stepReminderCivilDate(RaftCivilDate(2026, 12, 31), 1L))
    }

    @Test
    fun reminderDurationPartsUsesWholeUnitsAcrossEveryThreshold() {
        val minute = 60_000L
        val hour = 60L * minute

        // Under 1 minute: seconds, minimum 1 (never 0 seconds or 0 minutes).
        assertEquals(listOf(ReminderDurationPart(1, ReminderDurationUnit.Second)), reminderDurationParts(-5_000L))
        assertEquals(listOf(ReminderDurationPart(1, ReminderDurationUnit.Second)), reminderDurationParts(0L))
        assertEquals(listOf(ReminderDurationPart(1, ReminderDurationUnit.Second)), reminderDurationParts(400L))
        assertEquals(listOf(ReminderDurationPart(30, ReminderDurationUnit.Second)), reminderDurationParts(30_000L))
        assertEquals(listOf(ReminderDurationPart(60, ReminderDurationUnit.Second)), reminderDurationParts(59_500L))

        // Under 60 rounded minutes: minutes.
        assertEquals(listOf(ReminderDurationPart(1, ReminderDurationUnit.Minute)), reminderDurationParts(60_000L))
        assertEquals(listOf(ReminderDurationPart(45, ReminderDurationUnit.Minute)), reminderDurationParts(45 * minute))
        // Rounds to 60 minutes -> promoted to 1 hour with 0 minutes dropped.
        assertEquals(listOf(ReminderDurationPart(1, ReminderDurationUnit.Hour)), reminderDurationParts(59 * minute + 40_000L))

        // Under 24 hours: hours + remaining minutes (omitting 0 minutes).
        assertEquals(listOf(ReminderDurationPart(2, ReminderDurationUnit.Hour)), reminderDurationParts(2 * hour))
        assertEquals(
            listOf(ReminderDurationPart(1, ReminderDurationUnit.Hour), ReminderDurationPart(1, ReminderDurationUnit.Minute)),
            reminderDurationParts(hour + minute),
        )
        assertEquals(
            listOf(ReminderDurationPart(18, ReminderDurationUnit.Hour), ReminderDurationPart(6, ReminderDurationUnit.Minute)),
            reminderDurationParts(18 * hour + 6 * minute),
        )
        // Rounds to 1440 minutes (24h) -> promoted to 1 day with 0 hours dropped.
        assertEquals(listOf(ReminderDurationPart(1, ReminderDurationUnit.Day)), reminderDurationParts(23 * hour + 59 * minute + 40_000L))

        // 24 hours or more: days + rounded remaining hours (omitting 0 hours).
        assertEquals(listOf(ReminderDurationPart(1, ReminderDurationUnit.Day)), reminderDurationParts(24 * hour))
        assertEquals(
            listOf(ReminderDurationPart(1, ReminderDurationUnit.Day), ReminderDurationPart(2, ReminderDurationUnit.Hour)),
            reminderDurationParts(26 * hour + 20 * minute),
        )
        assertEquals(
            listOf(ReminderDurationPart(1, ReminderDurationUnit.Day), ReminderDurationPart(3, ReminderDurationUnit.Hour)),
            reminderDurationParts(26 * hour + 30 * minute),
        )
        assertEquals(listOf(ReminderDurationPart(2, ReminderDurationUnit.Day)), reminderDurationParts(48 * hour))
        assertEquals(
            listOf(ReminderDurationPart(2, ReminderDurationUnit.Day), ReminderDurationPart(3, ReminderDurationUnit.Hour)),
            reminderDurationParts(51 * hour),
        )
    }
}
