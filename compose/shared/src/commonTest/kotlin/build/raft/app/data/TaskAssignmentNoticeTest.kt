package build.raft.app.data

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A task's assignment line (`actionMetadata.kind: "task-assignment"`), read as botiverse/slock
 * #15631 (`4635757f2`) reads it: `packages/shared/src/taskAssignmentNotice.ts`, the cases of
 * `packages/web/tests/taskHandoffNotice.test.ts`, and the shape `buildTaskAssignmentNotice` /
 * `buildTaskReleaseNoticeMetadata` (`packages/server/src/services/taskConversationNotice.ts`)
 * write.
 */
class TaskAssignmentNoticeTest {
    private val otter = TaskAssignmentNoticeParty(TaskAssignmentPartyType.Agent, "agent-otter", "otter", "Otter")
    private val xx = TaskAssignmentNoticeParty(TaskAssignmentPartyType.User, "user-xx", "xxchan", "xxchan")
    private val bob = TaskAssignmentNoticeParty(TaskAssignmentPartyType.User, "user-bob", "bob", "Bob")

    private fun partyJson(party: TaskAssignmentNoticeParty?): String =
        party?.let { """{"type":"${it.type.wireValue}","id":"${it.id}","name":"${it.name}","displayName":"${it.displayName}"}""" } ?: "null"

    private fun json(
        actor: TaskAssignmentNoticeParty,
        assignee: TaskAssignmentNoticeParty?,
        reason: String? = null,
        includePreviousAssignee: Boolean = false,
        previousAssignee: TaskAssignmentNoticeParty? = null,
        rawPreviousAssignee: String? = null,
    ): String {
        val prevField =
            when {
                rawPreviousAssignee != null -> ""","previousAssignee":$rawPreviousAssignee"""
                includePreviousAssignee -> ""","previousAssignee":${partyJson(previousAssignee)}"""
                else -> ""
            }
        val reasonField = reason?.let { ""","reason":"$it"""" }.orEmpty()
        return """{"kind":"task-assignment","taskNumber":51,"actor":${partyJson(actor)},"assignee":${partyJson(assignee)}$prevField$reasonField}"""
    }

    private fun read(raw: String): TaskAssignmentNotice? = readTaskAssignmentNotice(Json.parseToJsonElement(raw))

    /** The line as the App projects it from a message's `actionMetadata` and reads it back where it draws the line. */
    private fun projected(raw: String, coerceInputValues: Boolean = true): TaskAssignmentNotice? {
        val wire =
            Json {
                ignoreUnknownKeys = true
                this.coerceInputValues = coerceInputValues
            }.decodeFromString(WireActionCardMetadata.serializer(), raw)
        return taskAssignmentNoticeOf(wire.toMessageItemMetadata())
    }

    @Test
    fun aHandOffToSomeoneElseWithOrWithoutAReasonReadsAsAHandOffCard() {
        val withReason = json(otter, xx, "Your call: Friday or Monday?")
        assertEquals("Your call: Friday or Monday?", read(withReason).asTaskHandoff()?.reason)
        val withoutReason = read(json(otter, xx)).asTaskHandoff()
        assertEquals(xx, withoutReason?.assignee, "no reason: still a hand-off")
        assertNull(withoutReason?.reason)
        assertNull(read(json(otter, otter)).asTaskHandoff(), "taking it yourself")
        assertNull(read(json(otter, otter, "mine")).asTaskHandoff(), "taking it yourself, with a reason")
        assertNull(read(json(otter, null)).asTaskHandoff(), "clearing the assignee")
        val blankReason = read(json(otter, xx, "   ")).asTaskHandoff()
        assertEquals(xx, blankReason?.assignee, "blank reason is still a hand-off without reason")
        assertNull(blankReason?.reason, "a blank reason is none")
        for (raw in listOf(
            withReason,
            json(otter, xx),
            json(otter, null),
            json(otter, xx, "Bob is out", includePreviousAssignee = true, previousAssignee = bob),
            json(otter, xx, "First pass", includePreviousAssignee = true, previousAssignee = null),
            json(otter, null, includePreviousAssignee = true, previousAssignee = xx),
        )) {
            assertEquals(read(raw), projected(raw, coerceInputValues = true), "coerce=true: $raw")
            assertEquals(read(raw), projected(raw, coerceInputValues = false), "coerce=false: $raw")
        }
    }

    @Test
    fun previousAssigneeDistinguishesPartyExplicitNullAbsentAndMalformed() {
        val withParty = checkNotNull(read(json(otter, xx, "Bob is out", includePreviousAssignee = true, previousAssignee = bob)))
        assertEquals(bob, withParty.previousAssignee)
        assertTrue(withParty.previousAssigneeRecorded)

        val explicitNull = checkNotNull(read(json(otter, xx, includePreviousAssignee = true, previousAssignee = null)))
        assertNull(explicitNull.previousAssignee)
        assertTrue(explicitNull.previousAssigneeRecorded, "explicit null stays apart from absent")

        val absent = checkNotNull(read(json(otter, xx)))
        assertNull(absent.previousAssignee)
        assertFalse(absent.previousAssigneeRecorded, "older line without previousAssignee")

        val malformed = checkNotNull(read(json(otter, xx, rawPreviousAssignee = """{"type":"bot","id":"x"}""")))
        assertNull(malformed.previousAssignee)
        assertFalse(malformed.previousAssigneeRecorded, "malformed previousAssignee falls back to unrecorded")
        assertEquals(malformed, projected(json(otter, xx, rawPreviousAssignee = """"not-a-party""""), coerceInputValues = true))
    }

    @Test
    fun theReadIsTheSharedOneRuleForRule() {
        val notice = checkNotNull(read(json(otter, xx, "Your call")))
        assertEquals(TaskAssignmentNotice(51, otter, xx, "Your call"), notice)
        // A party without a handle or display name keeps nulls (empty strings are none).
        assertEquals(
            TaskAssignmentNoticeParty(TaskAssignmentPartyType.User, "u1", null, null),
            read("""{"kind":"task-assignment","taskNumber":3,"actor":{"type":"user","id":"u1","name":"","displayName":null},"assignee":null}""")?.actor,
        )
        listOf(
            """{"kind":"channel-announcement","taskNumber":51,"actor":${partyJson(otter)},"assignee":null}""",
            """{"kind":"task-assignment","taskNumber":"51","actor":${partyJson(otter)},"assignee":null}""",
            """{"kind":"task-assignment","actor":${partyJson(otter)},"assignee":null}""",
            """{"kind":"task-assignment","taskNumber":51,"actor":{"type":"bot","id":"x"},"assignee":null}""",
            """{"kind":"task-assignment","taskNumber":51,"actor":{"type":"user","id":""},"assignee":null}""",
            """{"kind":"task-assignment","taskNumber":51,"actor":${partyJson(otter)},"assignee":{"type":"user"}}""",
            // An absent assignee is not a cleared one (`assignee === null`).
            """{"kind":"task-assignment","taskNumber":51,"actor":${partyJson(otter)}}""",
            "null",
            "[]",
        ).forEach { assertNull(read(it), it) }
    }

    @Test
    fun aHandOffGoesBackWhenLatestLineGivingTaskToActorWasMadeByNewAssignee() {
        fun line(id: String, notice: TaskAssignmentNotice?) = TaskAssignmentTimelineLine(id, notice)
        val first = line("h1", TaskAssignmentNotice(51, xx, otter, "Can you draft it?"))
        val status = line("s1", null)
        val back = line("h2", TaskAssignmentNotice(51, otter, xx, "Draft is up"))
        val timeline = taskHandoffTimeline(listOf(first, status, back))
        assertEquals(false, timeline["h1"]?.back, "nobody gave Otter the task before")
        assertEquals(true, timeline["h2"]?.back, "back to xxchan, who gave it to Otter")

        val onward = line("h3", TaskAssignmentNotice(51, otter, bob, "Bob reviews"))
        assertEquals(false, taskHandoffTimeline(listOf(first, onward))["h3"]?.back, "on to someone new")

        // Otter later took it themselves: the latest line giving it to Otter is Otter's own.
        val took = line("t1", TaskAssignmentNotice(51, otter, otter))
        val afterTake = line("h4", TaskAssignmentNotice(51, otter, xx, "Done"))
        assertEquals(false, taskHandoffTimeline(listOf(first, took, afterTake))["h4"]?.back, "Otter took it, nobody handed it over")
    }

    @Test
    fun previousHolderUsesRecordedPreviousAssigneeElseLatestEarlierAssignmentLine() {
        fun line(id: String, notice: TaskAssignmentNotice) = TaskAssignmentTimelineLine(id, notice)
        val first = line("h1", TaskAssignmentNotice(51, otter, xx, "Your call"))
        val reassigned = line("h2", TaskAssignmentNotice(51, otter, bob, "Bob instead"))
        // Older lines carry no previousAssignee: xxchan held it, from the line before.
        val olderTimeline = taskHandoffTimeline(listOf(first, reassigned))
        assertNull(olderTimeline["h1"]?.previous, "nobody held it before the first line here")
        assertEquals(xx, olderTimeline["h2"]?.previous)

        // A line that records nobody held it is not read from the line before (a release left no holder).
        val none = line("h3", TaskAssignmentNotice(51, otter, bob, "Bob instead", previousAssignee = null, previousAssigneeRecorded = true))
        assertNull(taskHandoffTimeline(listOf(first, none))["h3"]?.previous)

        val released = line("r1", TaskAssignmentNotice(51, xx, null, previousAssignee = xx, previousAssigneeRecorded = true))
        val again = line("h4", TaskAssignmentNotice(51, otter, xx, "Back to you"))
        val afterRelease = taskHandoffTimeline(listOf(first, released, again))
        assertNull(afterRelease["h4"]?.previous, "released: nobody held it")

        // The line's own record works even without an earlier line in the timeline.
        val recorded = line("h5", TaskAssignmentNotice(51, otter, bob, "Bob instead", previousAssignee = xx))
        assertEquals(xx, taskHandoffTimeline(listOf(recorded))["h5"]?.previous)
    }

    @Test
    fun theProjectedKeysStayOutOfTheLinesDetailsAndStayBackwardCompatible() {
        val metadata =
            checkNotNull(read(json(otter, xx, "Your call", includePreviousAssignee = true, previousAssignee = bob)))
                .toMessageMetadata()
        assertTrue(metadata.keys.all(::isTaskAssignmentNoticeMetadataKey))
        assertTrue(metadata.keys.any { it.startsWith("taskAssignment.assignee") })
        assertTrue(metadata.keys.any { it.startsWith("taskAssignment.previousAssignee") })

        val explicitNullMetadata =
            checkNotNull(read(json(otter, xx, includePreviousAssignee = true, previousAssignee = null)))
                .toMessageMetadata()
        assertTrue(explicitNullMetadata.keys.all(::isTaskAssignmentNoticeMetadataKey))
        val roundTrippedNull = checkNotNull(taskAssignmentNoticeOf(explicitNullMetadata))
        assertNull(roundTrippedNull.previousAssignee)
        assertTrue(roundTrippedNull.previousAssigneeRecorded)

        // Cached metadata stored by older builds (before previousAssignee existed) decodes cleanly as unrecorded.
        val legacyMetadata =
            mapOf(
                "taskAssignment.taskNumber" to "51",
                "taskAssignment.actorType" to "agent",
                "taskAssignment.actorId" to "agent-otter",
                "taskAssignment.actorName" to "otter",
                "taskAssignment.actorDisplayName" to "Otter",
                "taskAssignment.assigneeType" to "user",
                "taskAssignment.assigneeId" to "user-xx",
                "taskAssignment.assigneeName" to "xxchan",
                "taskAssignment.assigneeDisplayName" to "xxchan",
                "taskAssignment.reason" to "Your call",
            )
        val legacyNotice = checkNotNull(taskAssignmentNoticeOf(legacyMetadata))
        assertEquals(TaskAssignmentNotice(51, otter, xx, "Your call", previousAssignee = null, previousAssigneeRecorded = false), legacyNotice)
        assertFalse(checkNotNull(read(json(otter, null))).toMessageMetadata().keys.any { it.startsWith("taskAssignment.assignee") }, "cleared: no assignee keys")
    }

    @Test
    fun claimsReleasesAndUnassignsReadAsOneLineKindsAndLegacyOrHandOffLinesDoNot() {
        // Older lines written before previousAssignee was recorded keep their stored English text.
        assertNull(read(json(otter, otter))?.claimOrUnassignLine(), "claim without previousAssignee")
        assertNull(read(json(otter, null))?.claimOrUnassignLine(), "clear without previousAssignee")
        assertNull(projected(json(otter, otter))?.claimOrUnassignLine(), "projected claim without previousAssignee")
        assertNull(projected(json(otter, null))?.claimOrUnassignLine(), "projected clear without previousAssignee")
        // Malformed previousAssignee is unrecorded and also falls back to stored text.
        assertNull(
            read(json(otter, otter, rawPreviousAssignee = """{"type":"bot","id":"x"}"""))?.claimOrUnassignLine(),
            "malformed previousAssignee",
        )

        // "📌 Otter took #51 \"…\"": nobody held it (explicit null), or actor already held it.
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.Took, 51, otter),
            read(json(otter, otter, includePreviousAssignee = true, previousAssignee = null))?.claimOrUnassignLine(),
        )
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.Took, 51, otter),
            read(json(otter, otter, includePreviousAssignee = true, previousAssignee = otter))?.claimOrUnassignLine(),
        )
        // "📌 Otter took #51 \"…\" from Bob".
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.TookFrom, 51, otter, bob),
            read(json(otter, otter, includePreviousAssignee = true, previousAssignee = bob))?.claimOrUnassignLine(),
        )
        // "🔓 Otter released #51 \"…\"": actor cleared their own task.
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.Released, 51, otter),
            read(json(otter, null, includePreviousAssignee = true, previousAssignee = otter))?.claimOrUnassignLine(),
        )
        // "🔓 Otter unassigned #51 \"…\"": actor cleared someone else's task (or nobody held it).
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.Unassigned, 51, otter),
            read(json(otter, null, includePreviousAssignee = true, previousAssignee = xx))?.claimOrUnassignLine(),
        )
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.Unassigned, 51, otter),
            read(json(otter, null, includePreviousAssignee = true, previousAssignee = null))?.claimOrUnassignLine(),
        )

        // Hand-offs are cards, not one-line notices.
        assertNull(read(json(otter, xx))?.claimOrUnassignLine())
        assertNull(read(json(otter, xx, "Your call", includePreviousAssignee = true, previousAssignee = bob))?.claimOrUnassignLine())

        // The projected metadata reads the same for all four branches.
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.Took, 51, otter),
            projected(json(otter, otter, includePreviousAssignee = true, previousAssignee = null))?.claimOrUnassignLine(),
        )
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.TookFrom, 51, otter, bob),
            projected(json(otter, otter, includePreviousAssignee = true, previousAssignee = bob))?.claimOrUnassignLine(),
        )
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.Released, 51, otter),
            projected(json(otter, null, includePreviousAssignee = true, previousAssignee = otter))?.claimOrUnassignLine(),
        )
        assertEquals(
            TaskAssignmentLine(TaskAssignmentLineKind.Unassigned, 51, otter),
            projected(json(otter, null, includePreviousAssignee = true, previousAssignee = xx))?.claimOrUnassignLine(),
        )
    }

    @Test
    fun answersRoundTripThroughWireMetadataAndDrawnAnswersEnforcesBounds() {
        val raw =
            """{"kind":"task-assignment","taskNumber":51,"actor":${partyJson(otter)},"assignee":${partyJson(xx)},"reason":"When to ship?","answers":["Ship Friday","Wait for Monday"]}"""
        val direct = checkNotNull(read(raw))
        assertEquals(listOf("Ship Friday", "Wait for Monday"), direct.answers)
        assertEquals(direct, projected(raw, coerceInputValues = true))
        assertEquals(direct, projected(raw, coerceInputValues = false))

        val metadata = direct.toMessageMetadata()
        assertTrue(metadata.keys.all(::isTaskAssignmentNoticeMetadataKey))
        assertEquals(direct, taskAssignmentNoticeOf(metadata))

        val malformedAnswers =
            """{"kind":"task-assignment","taskNumber":51,"actor":${partyJson(otter)},"assignee":${partyJson(xx)},"reason":"When?","answers":["ok",123]}"""
        assertEquals(emptyList(), checkNotNull(read(malformedAnswers)).answers, "non-string element discards malformed answers list")

        val tooLong = "x".repeat(TASK_ASSIGN_ANSWER_MAX_LENGTH + 1)
        assertEquals(
            listOf("  A ", "B", "C", "D"),
            drawnTaskHandoffAnswers(listOf("  A ", "", "   ", tooLong, "B", "C", "D", "E")),
        )
    }

    @Test
    fun optionalTitleReadsRoundTripsAndDegradesMalformedWithoutRejectingNotice() {
        val astral500 = "😀".repeat(TASK_ASSIGNMENT_NOTICE_MAX_TITLE_LENGTH)
        val astral501 = "😀".repeat(TASK_ASSIGNMENT_NOTICE_MAX_TITLE_LENGTH + 1)
        val withTitle =
            """{"kind":"task-assignment","taskNumber":51,"title":"$astral500","actor":${partyJson(otter)},"assignee":${partyJson(otter)},"previousAssignee":null}"""
        val direct = checkNotNull(read(withTitle))
        assertEquals(astral500, direct.title)
        assertEquals(direct, projected(withTitle, coerceInputValues = true))
        assertEquals(direct, projected(withTitle, coerceInputValues = false))
        assertEquals(astral500, direct.claimOrUnassignLine()?.title)

        val handoffWithTitle =
            """{"kind":"task-assignment","taskNumber":51,"title":"Ship Friday","actor":${partyJson(otter)},"assignee":${partyJson(xx)},"reason":"Ready?"}"""
        assertEquals("Ship Friday", read(handoffWithTitle).asTaskHandoff()?.title)
        assertEquals("Ship Friday", projected(handoffWithTitle, coerceInputValues = true).asTaskHandoff()?.title)

        val metadata = direct.toMessageMetadata()
        assertTrue(metadata.keys.all(::isTaskAssignmentNoticeMetadataKey))
        assertEquals(direct, taskAssignmentNoticeOf(metadata))

        // Wire re-encode preserves optional title and explicit/omitted previousAssignee under both encodeDefaults settings.
        val omittedPrevWithTitle =
            """{"kind":"task-assignment","taskNumber":51,"title":"Ship Friday","actor":${partyJson(otter)},"assignee":${partyJson(xx)}}"""
        for (encodeDefaults in listOf(false, true)) {
            val wireJson = Json { ignoreUnknownKeys = true; coerceInputValues = true; this.encodeDefaults = encodeDefaults }
            for (raw in listOf(withTitle, omittedPrevWithTitle)) {
                val expected = checkNotNull(read(raw))
                val wire = wireJson.decodeFromString(WireActionCardMetadata.serializer(), raw)
                val reencoded = wireJson.encodeToString(WireActionCardMetadata.serializer(), wire)
                assertFalse("\"previousAssigneePresent\"" in reencoded, "encodeDefaults=$encodeDefaults leaked internal flag")
                val redecoded = wireJson.decodeFromString(WireActionCardMetadata.serializer(), reencoded)
                assertEquals(expected, taskAssignmentNoticeOf(redecoded.toMessageItemMetadata()), "encodeDefaults=$encodeDefaults raw=$raw")
            }
        }

        // Malformed titles degrade cleanly to null without rejecting the task-assignment notice itself.
        val malformedTitles =
            listOf(
                """""""",
                """"   """",
                """"\u00A0\u3000"""",
                """"line1\nline2"""",
                """"line1\u2028line2"""",
                """"$astral501"""",
                "123",
                "null",
                """{"nested":true}""",
            )
        for (badTitle in malformedTitles) {
            val raw =
                """{"kind":"task-assignment","taskNumber":51,"title":$badTitle,"actor":${partyJson(otter)},"assignee":${partyJson(otter)},"previousAssignee":null}"""
            val parsed = checkNotNull(read(raw)) { "expected notice to survive malformed title $badTitle" }
            assertNull(parsed.title, "expected null title for $badTitle")
            assertEquals(parsed, projected(raw, coerceInputValues = true), "coerce=true for $badTitle")
            assertEquals(parsed, projected(raw, coerceInputValues = false), "coerce=false for $badTitle")
        }

        // Corrupted projected metadata title degrades to null without breaking notice readback.
        val corruptedProjected = metadata + ("taskAssignment.title" to "line1\nline2")
        assertNull(checkNotNull(taskAssignmentNoticeOf(corruptedProjected)).title)
    }

    @Test
    fun taskHandoffTimelineTracksLatestHasNewerAndReturned() {
        fun line(id: String, notice: TaskAssignmentNotice?) = TaskAssignmentTimelineLine(id, notice)
        val first = line("h1", TaskAssignmentNotice(51, otter, xx, "When to ship?", answers = listOf("Ship Friday", "Wait for Monday")))
        val onlyOne = taskHandoffTimeline(listOf(first))
        assertEquals(true, onlyOne["h1"]?.latest)
        assertNull(onlyOne["h1"]?.returned)

        // A window ending before the conversation's tail has no latest handoff.
        val partialWindow = taskHandoffTimeline(listOf(first), hasNewer = true)
        assertEquals(false, partialWindow["h1"]?.latest)

        // Straight back from assignee to actor records `returned` on the earlier card.
        val backWithAnswer = line("h2", TaskAssignmentNotice(51, xx, otter, "Ship Friday"))
        val returnedTimeline = taskHandoffTimeline(listOf(first, backWithAnswer))
        assertEquals(false, returnedTimeline["h1"]?.latest)
        assertEquals(TaskHandoffReturned("Ship Friday"), returnedTimeline["h1"]?.returned)
        assertEquals(true, returnedTimeline["h2"]?.latest)
        assertEquals(true, returnedTimeline["h2"]?.back)
        assertNull(returnedTimeline["h2"]?.returned)

        // Returned without a reason still records returned (reason = null).
        val backNoReason = line("h3", TaskAssignmentNotice(51, xx, otter, null))
        val returnedNoReason = taskHandoffTimeline(listOf(first, backNoReason))
        assertEquals(TaskHandoffReturned(null), returnedNoReason["h1"]?.returned)

        // Handed onward to a third party is not a return.
        val onward = line("h4", TaskAssignmentNotice(51, xx, bob, "Bob reviews"))
        val onwardTimeline = taskHandoffTimeline(listOf(first, onward))
        assertEquals(false, onwardTimeline["h1"]?.latest)
        assertNull(onwardTimeline["h1"]?.returned)
    }

    @Test
    fun taskHandbackAnswersFeatureFlagIsRegisteredAndDefaultsOff() = kotlinx.coroutines.runBlocking {
        assertTrue(TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY in REGISTERED_SERVER_FEATURE_FLAG_KEYS)
        assertFalse(TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY in SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS)
        val server = build.raft.app.model.ServerId("srv-1")
        fun makeFlags(body: String) =
            SharedServerFeatureFlags(
                object : RaftFeatureFlagsApi {
                    override suspend fun evaluate(serverId: build.raft.app.model.ServerId, keys: List<String>): HomeNetworkResponse =
                        HomeNetworkResponse(code = 200, bodyText = body)
                },
            )
        val missing = makeFlags("""{"evaluations":[]}""")
        assertFalse(missing.isTaskHandbackAnswersEnabled(server))
        missing.prefetch(server)
        assertFalse(missing.isTaskHandbackAnswersEnabled(server))

        val enabled = makeFlags("""{"evaluations":[{"key":"$TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY","enabled":true}]}""")
        enabled.prefetch(server)
        assertTrue(enabled.isTaskHandbackAnswersEnabled(server))

        val disabled = makeFlags("""{"evaluations":[{"key":"$TASK_HANDBACK_ANSWERS_FEATURE_FLAG_KEY","enabled":false}]}""")
        disabled.prefetch(server)
        assertFalse(disabled.isTaskHandbackAnswersEnabled(server))
    }
}
