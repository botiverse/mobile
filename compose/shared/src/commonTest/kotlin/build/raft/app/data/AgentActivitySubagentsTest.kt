package build.raft.app.data

import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.AgentActivitySubagentLineage
import build.raft.app.model.MemberId
import build.raft.app.model.MemberPresenceUpdated
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

// Cases ported from botiverse/slock 853c6998bcef45df5c25e63b1035e2388608721d
// packages/web/tests/subagentGroups.test.ts (#proj-runtime:#41, #13383): the Sub-agents view is
// folded only from explicit lineage markers, here through the activity-log parser it reads.
class AgentActivitySubagentsTest {
    private val base = 1_793_728_800_000L

    private fun at(seconds: Int): Long = base + seconds * 1000L

    private fun log(vararg rows: Pair<Int, String>): List<AgentActivityEntry> =
        parseSharedAgentActivity(
            rows.joinToString(",", "[", "]") { (seconds, entry) -> """{"timestamp":${at(seconds)},"entry":$entry}""" },
            MemberId("agent-1"),
        )!!.activity

    @Test
    fun claudeSpawnRowTitlesItInnerRowsAreItsStepsAndTheEndMarkerSaysHowItEnded() {
        val sub = """"parentToolUseId":"toolu_a","subagentType":"Explore""""
        val groups = groupAgentActivitySubagents(
            log(
                0 to """{"kind":"tool_start","toolName":"Agent","toolInput":"Find stale call sites","callId":"toolu_a"}""",
                1 to """{"kind":"status","activity":"working","detail":"Subagent started (Explore)","detailKind":"subagent_activity","subagent":{$sub,"taskId":"task-1","phase":"started"}}""",
                2 to """{"kind":"tool_start","toolName":"Grep","toolInput":"isSecondaryThreadId","callId":"toolu_g","subagent":{$sub}}""",
                3 to """{"kind":"text","text":"found 3","subagent":{$sub}}""",
                4 to """{"kind":"text","text":"the agent's own text"}""",
                9 to """{"kind":"status","activity":"working","detail":"Subagent completed (Explore)","detailKind":"subagent_activity","subagent":{$sub,"taskId":"task-1","phase":"notification","outcome":"done"}}""",
            )
        )
        val group = groups.single()
        assertEquals("Find stale call sites", group.title)
        assertEquals("Explore", group.subagentType)
        assertEquals("task-1", group.taskId)
        assertEquals(AgentActivitySubagentState.Done, group.state)
        assertEquals(1, group.steps)
        assertEquals("Grep", group.lastToolName)
        assertEquals(at(0), group.startedAtMillis)
        assertEquals(at(9), group.endedAtMillis)
        assertEquals(listOf("tool_start", "text"), group.items.map { it.type }, "its own rows, not the lifecycle or the agent's")
        assertNull(group.items[0].subagent, "the view is already this sub-agent's")
        assertEquals(false, group.items[0].isSubagent)
    }

    @Test
    fun codexSpawnDropsTheOperationRunningSortsFirstAndAFollowUpTurnReopensIt() {
        val a = """"parentToolUseId":"call_a","taskId":"thread-a""""
        val b = """"parentToolUseId":"call_b","taskId":"thread-b""""
        fun status(phase: String, lineage: String, outcome: String? = null) =
            """{"kind":"status","activity":"working","detail":"Subagent","detailKind":"subagent_activity","subagent":{$lineage,"phase":"$phase"${outcome?.let { ""","outcome":"$it"""" } ?: ""}}}"""
        val groups = groupAgentActivitySubagents(
            log(
                0 to """{"kind":"tool_start","toolName":"collab_tool_call","toolInput":"spawnAgent: Run the daemon tests","callId":"call_a"}""",
                1 to status("started", a),
                2 to status("notification", a, "done"),
                3 to """{"kind":"tool_start","toolName":"collab_tool_call","toolInput":"spawnAgent: Check the schema","callId":"call_b"}""",
                4 to status("started", b),
                5 to status("notification", b, "failed"),
                6 to status("started", a),
            )
        )
        assertEquals(
            listOf("Run the daemon tests" to AgentActivitySubagentState.Running, "Check the schema" to AgentActivitySubagentState.Failed),
            groups.map { it.title to it.state },
        )
        assertNull(groups[0].endedAtMillis)
    }

    @Test
    fun olderDaemonsAndScrolledOutStartsReadAsEndedAtTheirLastRow() {
        val old = groupAgentActivitySubagents(
            log(
                0 to """{"kind":"tool_start","toolName":"Agent","toolInput":"","callId":"toolu_old"}""",
                1 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{"parentToolUseId":"toolu_old","subagentType":"Plan","phase":"started"}}""",
                2 to """{"kind":"status","activity":"working","detail":"Subagent completed (Plan)","detailKind":"subagent_activity","subagent":{"parentToolUseId":"toolu_old","subagentType":"Plan","phase":"notification"}}""",
            )
        ).single()
        assertNull(old.title)
        assertEquals(AgentActivitySubagentState.Ended, old.state)

        val scrolledOut = groupAgentActivitySubagents(
            log(
                0 to """{"kind":"tool_start","toolName":"Grep","toolInput":"x","subagent":{"parentToolUseId":"toolu_old"}}""",
                7 to """{"kind":"text","text":"done looking","subagent":{"parentToolUseId":"toolu_old"}}""",
            )
        ).single()
        assertEquals(AgentActivitySubagentState.Ended, scrolledOut.state)
        assertEquals(at(7), scrolledOut.endedAtMillis, "a fixed end, not a duration that keeps growing")
    }

    @Test
    fun rowsWithoutALineageMarkerMakeNoSubagentAndASpawnWithoutAPromptHasNoTitle() {
        assertEquals(
            emptyList(),
            groupAgentActivitySubagents(
                log(
                    0 to """{"kind":"tool_start","toolName":"Agent","toolInput":"x","callId":"toolu_x"}""",
                    1 to """{"kind":"text","text":"Subagent completed"}""",
                )
            ),
        )
        val untitled = groupAgentActivitySubagents(
            log(
                0 to """{"kind":"tool_start","toolName":"collab_tool_call","toolInput":"spawnAgent","callId":"call_x"}""",
                1 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{"parentToolUseId":"call_x","taskId":"t","phase":"started"}}""",
            )
        ).single()
        assertNull(untitled.title)
    }

    @Test
    fun aHostedAgentsSystemRowsAreTheLifecycleItsToolEndsAreNot() {
        val sub = """"parentToolUseId":"send_1","taskId":"send_1""""
        val group = groupAgentActivitySubagents(
            log(
                0 to """{"kind":"system","title":"Subagent started","text":"worker","subagent":{$sub,"phase":"started"}}""",
                1 to """{"kind":"tool_start","toolName":"Bash","toolInput":"ls","subagent":{$sub,"phase":"active"}}""",
                2 to """{"kind":"status","activity":"working","detail":"Tool finished","detailKind":"tool_end","subagent":{$sub,"phase":"active"}}""",
                5 to """{"kind":"system","title":"Subagent finished","text":"ceiling","subagent":{$sub,"phase":"ended","outcome":"ceiling","reportChars":10}}""",
            )
        ).single()
        assertEquals(AgentActivitySubagentState.Ceiling, group.state)
        assertEquals(at(5), group.endedAtMillis)
        assertEquals(1, group.steps)
    }

    @Test
    fun oneCallStartingSeveralGivesEachItsOwnRunAndClaudeInnerRowsJoinTheirCallsOneTask() {
        val a = """"parentToolUseId":"call_swarm","taskId":"sub-a""""
        val b = """"parentToolUseId":"call_swarm","taskId":"sub-b""""
        val swarm = groupAgentActivitySubagents(
            log(
                0 to """{"kind":"tool_start","toolName":"Agent","toolInput":"Review both halves","callId":"call_swarm"}""",
                1 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{$a,"phase":"started"}}""",
                2 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{$b,"phase":"started"}}""",
                3 to """{"kind":"text","text":"left half ok","subagent":{$a}}""",
                4 to """{"kind":"status","activity":"working","detail":"Subagent completed","detailKind":"subagent_activity","subagent":{$a,"phase":"notification","outcome":"done"}}""",
            )
        )
        assertEquals(
            listOf(
                listOf("sub-b", "Review both halves", AgentActivitySubagentState.Running, 0),
                listOf("sub-a", "Review both halves", AgentActivitySubagentState.Done, 1),
            ),
            swarm.map { listOf(it.taskId, it.title, it.state, it.items.size) },
        )

        val claudeLog =
            log(
                0 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{"parentToolUseId":"toolu_1","taskId":"task-1","phase":"started"}}""",
                1 to """{"kind":"tool_start","toolName":"Grep","toolInput":"x","subagent":{"parentToolUseId":"toolu_1"}}""",
            )
        val claude = groupAgentActivitySubagents(claudeLog)
        assertEquals(listOf(Triple("task-1", "toolu_1", 1)), claude.map { Triple(it.taskId, it.parentToolUseId, it.steps) })
        // The raw log's badge on the inner row opens that same run.
        val resolve = agentActivitySubagentKeyResolver(claudeLog)
        assertEquals(claude.single().key, resolve(claudeLog[1].subagent!!))
    }

    @Test
    fun aKimiResumeUnderANewCallIsItsOwnRunWithItsOwnTitle() {
        val first = """"parentToolUseId":"call_1","taskId":"sub-1""""
        val resumed = """"parentToolUseId":"call_2","taskId":"sub-1""""
        val groups = groupAgentActivitySubagents(
            log(
                0 to """{"kind":"tool_start","toolName":"Agent","toolInput":"Write the parser","callId":"call_1"}""",
                1 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{$first,"phase":"started"}}""",
                2 to """{"kind":"status","activity":"working","detail":"Subagent completed","detailKind":"subagent_activity","subagent":{$first,"phase":"notification","outcome":"done"}}""",
                30 to """{"kind":"tool_start","toolName":"Agent","toolInput":"Now add the tests","callId":"call_2"}""",
                31 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{$resumed,"phase":"started"}}""",
                32 to """{"kind":"text","text":"adding tests","subagent":{$resumed}}""",
            )
        )
        assertEquals(
            listOf(
                listOf("call_2", "Now add the tests", AgentActivitySubagentState.Running, at(30)),
                listOf("call_1", "Write the parser", AgentActivitySubagentState.Done, at(0)),
            ),
            groups.map { listOf(it.parentToolUseId, it.title, it.state, it.startedAtMillis) },
        )
    }

    @Test
    fun aSubagentLifecycleSystemRowReadsAsItsStateNotAsAnError() {
        fun presence(phase: String?, outcome: String? = null) =
            agentActivitySubagentRowPresence(AgentActivitySubagentLineage(taskId = "t", phase = phase, outcome = outcome))
        assertEquals("busy", presence("started"))
        assertEquals("busy", presence("progress"))
        assertEquals("online", presence("notification", "done"))
        assertEquals("online", presence("notification", "stopped"))
        assertEquals("error", presence("notification", "failed"))
        assertNull(presence(null))
        assertNull(agentActivitySubagentRowPresence(null))
    }

    @Test
    fun theLiveActivityFrameCarriesTheSameLineageCallIdAndDetailKind() {
        val event =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivity,
                """
                {
                  "agentId": "agent-1",
                  "activity": "working",
                  "detail": "Subagent started",
                  "entries": [
                    { "kind": "tool_start", "toolName": "Agent", "toolInput": "Find it", "callId": "toolu_a" },
                    {
                      "kind": "status", "activity": "working", "detail": "Subagent started", "detailKind": "subagent_activity",
                      "subagent": { "parentToolUseId": "toolu_a", "subagentType": "Explore", "taskId": "task-1", "phase": "started" }
                    },
                    { "kind": "system", "title": "Subagent finished", "text": "ok", "subagent": { "taskId": "task-1", "phase": "ended", "outcome": "done" } }
                  ]
                }
                """.trimIndent()
            )
        val rows = assertIs<MemberPresenceUpdated>(event).activityEntries
        assertEquals("toolu_a", rows[0].callId)
        assertEquals("Starting sub-agent", rows[0].title)
        assertEquals("subagent_activity", rows[1].statusDetailKind)
        assertEquals(
            AgentActivitySubagentLineage(parentToolUseId = "toolu_a", subagentType = "Explore", taskId = "task-1", phase = "started"),
            rows[1].subagent,
        )
        assertEquals(true, rows[2].isSubagent)
        assertEquals("done", rows[2].subagent?.outcome)
    }

    @Test
    fun toolRowsReadAsTheWebNamesThemOnEveryRuntime() {
        // slock #13446 / #13461: OAR runtimes' calls arrive as bash / read_file / edit_file / grep.
        val cases =
            mapOf(
                "bash" to "Running command",
                "Bash" to "Running command",
                "run_command" to "Running command",
                "read_file" to "Reading file",
                "edit_file" to "Editing file",
                "grep" to "Searching code",
                "Agent" to "Starting sub-agent",
                "collab_tool_call" to "Collaborating",
                "mcp__chat__check_messages" to "Checking messages",
                "mcp__fs__read_file" to "read_file",
                "my_tool" to "my_tool",
                "spawn_subagent" to "spawn_subagent",
            )
        cases.forEach { (tool, label) -> assertEquals(label, agentToolLogLabel(tool), tool) }
        assertEquals(true, agentToolStartHiddenInActivityLog("mcp__chat__send_message"))
        assertEquals(false, agentToolStartHiddenInActivityLog("check_messages"))
    }

    @Test
    fun subagentModelIsParsedFromRestAndLiveFramesPreservesLatestAndFormatsRawLogBadge() {
        val sub = """"parentToolUseId":"toolu_m","subagentType":"Explore""""
        val rows =
            log(
                0 to """{"kind":"tool_start","toolName":"Agent","toolInput":"Audit API","callId":"toolu_m"}""",
                1 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{$sub,"taskId":"task-m","phase":"started","model":"claude-haiku-4-5-20251001"}}""",
                2 to """{"kind":"text","text":"working","subagent":{$sub,"model":"claude-sonnet-4-6"}}""",
                3 to """{"kind":"status","activity":"working","detail":"Subagent completed","detailKind":"subagent_activity","subagent":{$sub,"taskId":"task-m","phase":"notification","outcome":"done"}}""",
            )
        val group = groupAgentActivitySubagents(rows).single()
        assertEquals("claude-sonnet-4-6", group.model, "latest reported model wins and survives rows without model")
        assertEquals("Explore · claude-haiku-4-5-20251001", build.raft.app.members.membersActivitySubagentBadgeDetail(rows[1]))

        val modelOnlyRow =
            log(
                0 to """{"kind":"text","text":"hi","subagent":{"parentToolUseId":"toolu_o","model":"gpt-5.4-mini"}}""",
            ).single()
        assertEquals("gpt-5.4-mini", build.raft.app.members.membersActivitySubagentBadgeDetail(modelOnlyRow))

        val unreportedGroup =
            groupAgentActivitySubagents(
                log(
                    0 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{"parentToolUseId":"toolu_none","subagentType":"Plan","phase":"started"}}""",
                )
            ).single()
        assertNull(unreportedGroup.model)

        val liveEvent =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivity,
                """
                {
                  "agentId": "agent-1",
                  "activity": "working",
                  "entries": [
                    {
                      "kind": "status", "activity": "working", "detail": "Subagent started", "detailKind": "subagent_activity",
                      "subagent": { "parentToolUseId": "toolu_live", "subagentType": "Explore", "taskId": "task-live", "phase": "started", "model": "claude-haiku-4-5-20251001" }
                    }
                  ]
                }
                """.trimIndent(),
            )
        val liveRows = assertIs<MemberPresenceUpdated>(liveEvent).activityEntries
        assertEquals("claude-haiku-4-5-20251001", liveRows.single().subagent?.model)
    }

    // slock #19869 (#proj-runtime:#180): lineage title & startedAt survive 500-row eviction.
    @Test
    fun lineageTitleAndStartedAtSurvive500RowEvictionPreferLineageTitleAndTakeEarliestStart() {
        val longAgo = at(0) - 12L * 60L * 60_000L

        // 1. Spawn row scrolled out of the 500-entry window: lifecycle rows still carry title + startedAt.
        val filler =
            (1..AgentActivityLogMaxEntries).map { i ->
                i to """{"kind":"text","text":"filler $i"}"""
            }
        val fullLog =
            log(
                *(
                    listOf(
                        0 to """{"kind":"tool_start","toolName":"Agent","toolInput":"Evicted spawn","callId":"toolu_orig"}""",
                    ) + filler + listOf(
                        510 to """{"kind":"system","title":"Subagent working","text":"","subagent":{"parentToolUseId":"toolu_orig","taskId":"sub-1","phase":"progress","title":"Market watcher","startedAt":$longAgo}}""",
                        511 to """{"kind":"tool_start","toolName":"Bash","toolInput":"curl ...","subagent":{"parentToolUseId":"toolu_orig","taskId":"sub-1"}}""",
                    )
                ).toTypedArray()
            )
        val afterEviction = fullLog.takeLast(AgentActivityLogMaxEntries)
        assertEquals(AgentActivityLogMaxEntries, afterEviction.size)
        val evicted = groupAgentActivitySubagents(afterEviction)
        assertEquals(1, evicted.size)
        assertEquals("Market watcher", evicted[0].title)
        assertEquals(longAgo, evicted[0].startedAtMillis)
        assertEquals(1, evicted[0].steps)
        assertEquals(AgentActivitySubagentState.Running, evicted[0].state)

        // 2. lineage.title wins over spawn summary so the title never changes when the spawn row scrolls out;
        //    startedAt takes the earliest of lineage.startedAt, spawn.at, and oldest loaded row.
        val withSpawn =
            groupAgentActivitySubagents(
                log(
                    0 to """{"kind":"tool_start","toolName":"Agent","toolInput":"Spawn summary","callId":"toolu_s"}""",
                    5 to """{"kind":"system","title":"Subagent started","text":"","subagent":{"parentToolUseId":"toolu_s","taskId":"sub-2","phase":"started","title":"Canonical task title","startedAt":${at(4)}}}""",
                )
            )
        assertEquals("Canonical task title", withSpawn.single().title, "lineage.title precedes spawn summary")
        assertEquals(at(0), withSpawn.single().startedAtMillis, "earliest of spawn.at (0), lineage.startedAt (4), and oldest row (5)")

        // 3. Kimi resume (same taskId under a new call) keeps startedAt and title per (call, task).
        val kimi =
            groupAgentActivitySubagents(
                log(
                    0 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{"parentToolUseId":"call_1","taskId":"kimi-1","phase":"started","title":"First pass","startedAt":${at(0)}}}""",
                    5 to """{"kind":"status","activity":"working","detail":"Subagent completed","detailKind":"subagent_activity","subagent":{"parentToolUseId":"call_1","taskId":"kimi-1","phase":"notification","outcome":"done","title":"First pass","startedAt":${at(0)}}}""",
                    30 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{"parentToolUseId":"call_2","taskId":"kimi-1","phase":"started","title":"Second pass","startedAt":${at(30)}}}""",
                )
            )
        assertEquals(
            listOf(
                Triple("call_2", "Second pass", at(30)),
                Triple("call_1", "First pass", at(0)),
            ),
            kimi.map { Triple(it.parentToolUseId, it.title, it.startedAtMillis) },
        )

        // 4. Backward compatibility: old daemon without title/startedAt keeps spawn summary + row timestamps.
        val oldDaemon =
            groupAgentActivitySubagents(
                log(
                    2 to """{"kind":"tool_start","toolName":"Agent","toolInput":"Legacy title","callId":"toolu_legacy"}""",
                    3 to """{"kind":"status","activity":"working","detail":"Subagent started","detailKind":"subagent_activity","subagent":{"parentToolUseId":"toolu_legacy","taskId":"old-1","phase":"started"}}""",
                )
            )
        assertEquals("Legacy title", oldDaemon.single().title)
        assertEquals(at(2), oldDaemon.single().startedAtMillis)
    }

    @Test
    fun subagentTitleAndStartedAtParseFromRestAndLiveFramesAndDropMalformedValuesCleanly() {
        val startedMs = at(0) - 3_600_000L
        val liveEvent =
            RealtimeEventMapper().map(
                RealtimeSocketEvents.AgentActivity,
                """
                {
                  "agentId": "agent-1",
                  "activity": "working",
                  "entries": [
                    {
                      "kind": "status", "activity": "working", "detail": "Subagent working", "detailKind": "subagent_activity",
                      "subagent": { "parentToolUseId": "toolu_live", "taskId": "task-live", "phase": "progress", "title": "  Watch\tlogs\n", "startedAt": $startedMs }
                    },
                    {
                      "kind": "status", "activity": "working", "detail": "Subagent working", "detailKind": "subagent_activity",
                      "subagent": { "parentToolUseId": "toolu_bad", "taskId": "task-bad", "phase": "progress", "title": 42, "startedAt": -1 }
                    },
                    {
                      "kind": "status", "activity": "working", "detail": "Subagent working", "detailKind": "subagent_activity",
                      "subagent": { "parentToolUseId": "toolu_bad2", "taskId": "task-bad2", "phase": "progress", "title": "   ", "startedAt": "not-a-number" }
                    }
                  ]
                }
                """.trimIndent(),
            )
        val liveRows = assertIs<MemberPresenceUpdated>(liveEvent).activityEntries
        assertEquals(3, liveRows.size)
        assertEquals("Watch logs", liveRows[0].subagent?.title)
        assertEquals(startedMs, liveRows[0].subagent?.startedAt)
        assertNull(liveRows[1].subagent?.title)
        assertNull(liveRows[1].subagent?.startedAt)
        assertNull(liveRows[2].subagent?.title)
        assertNull(liveRows[2].subagent?.startedAt)

        // REST parser also tolerates malformed title/startedAt without dropping the activity row.
        val restRows =
            log(
                0 to """{"kind":"status","activity":"working","detail":"Subagent working","detailKind":"subagent_activity","subagent":{"parentToolUseId":"toolu_r","taskId":"r-1","phase":"progress","title":true,"startedAt":"bad"}}""",
                1 to """{"kind":"status","activity":"working","detail":"Subagent working","detailKind":"subagent_activity","subagent":{"parentToolUseId":"toolu_r2","taskId":"r-2","phase":"progress","title":"Keep me","startedAt":0}}""",
            )
        assertEquals(2, restRows.size)
        assertNull(restRows[0].subagent?.title)
        assertNull(restRows[0].subagent?.startedAt)
        assertEquals("Keep me", restRows[1].subagent?.title)
        assertEquals(0L, restRows[1].subagent?.startedAt)

        // normalizeAgentSubagentTitle strips NUL, replaces lone surrogates, collapses Unicode whitespace, and caps at 100 chars without splitting surrogate pairs.
        assertEquals("a b", normalizeAgentSubagentTitle("  a\u0000\t\nb  "))
        assertEquals("中文 标题", normalizeAgentSubagentTitle("\uFEFF\u3000中文\u00A0\u3000标题\uFEFF"))
        assertEquals("x\uFFFDy", normalizeAgentSubagentTitle("x\uD83Dy"))
        assertNull(normalizeAgentSubagentTitle("\u0000   \uFEFF\u3000"))
        val withTrailingEmoji = "a".repeat(98) + "\uD83D\uDE80" + "z"
        val capped = normalizeAgentSubagentTitle(withTrailingEmoji)!!
        assertEquals("a".repeat(98) + "…", capped, "must not leave a lone high surrogate before ellipsis")
    }
}
