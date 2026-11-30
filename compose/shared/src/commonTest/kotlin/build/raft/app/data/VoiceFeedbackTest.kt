package build.raft.app.data

import build.raft.app.model.ServerId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class VoiceFeedbackTest {
    @AfterTest
    fun tearDownPrivacyMode() {
        RaftTelemetryPrivacy.publish(RaftPrivacyMode.Unknown)
    }

    // -------------------------------------------------------------------------
    // 1. Request schema encoding parity with slock#17246 (z.strictObject)
    // -------------------------------------------------------------------------

    @Test
    fun dictationFeedbackRequestEncodingMatchesStrictServerSchema() {
        // Missing both rating and clientMetrics -> rejected locally
        assertNull(
            buildVoiceDictationFeedbackRequestBody(
                VoiceDictationFeedbackRequest(sessionId = "jti_1"),
            ),
        )
        // Blank or oversized sessionId -> rejected locally
        assertNull(
            buildVoiceDictationFeedbackRequestBody(
                VoiceDictationFeedbackRequest(sessionId = "   ", rating = VoiceFeedbackRating.Good),
            ),
        )
        assertNull(
            buildVoiceDictationFeedbackRequestBody(
                VoiceDictationFeedbackRequest(
                    sessionId = "a".repeat(VOICE_FEEDBACK_SESSION_ID_MAX_CHARS + 1),
                    rating = VoiceFeedbackRating.Good,
                ),
            ),
        )

        // Metrics-only implicit payload (no rating, no text, no traceId/streamUrlSource)
        val metricsBody =
            assertNotNull(
                buildVoiceDictationFeedbackRequestBody(
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_0123456789abcdef",
                        clientMetrics =
                            VoiceDictationClientMetrics(
                                dictatedChars = 42,
                                sentChars = 40,
                                editDistance = 3,
                                editRatio = 0.0714,
                                sentAsIs = false,
                                abandoned = false,
                                reRecorded = false,
                                sentBeforeRefineDone = false,
                                clientConnectMs = 185,
                                clientFirstPartialMs = 410,
                                clientPlatform = VoiceFeedbackClientPlatform.Mobile,
                            ),
                    ),
                ),
            )
        val metricsJson = Json.parseToJsonElement(metricsBody).jsonObject
        assertEquals(setOf("sessionId", "clientMetrics"), metricsJson.keys)
        assertEquals("jti_0123456789abcdef", metricsJson["sessionId"]?.jsonPrimitive?.content)
        val cm = metricsJson["clientMetrics"]!!.jsonObject
        assertFalse("streamUrlSource" in cm)
        assertFalse("traceId" in metricsJson)
        assertEquals(42, cm["dictatedChars"]?.jsonPrimitive?.int)
        assertEquals(40, cm["sentChars"]?.jsonPrimitive?.int)
        assertEquals(3, cm["editDistance"]?.jsonPrimitive?.int)
        assertEquals(0.0714, cm["editRatio"]?.jsonPrimitive?.double)
        assertEquals(false, cm["sentAsIs"]?.jsonPrimitive?.boolean)
        assertEquals(false, cm["abandoned"]?.jsonPrimitive?.boolean)
        assertEquals(false, cm["reRecorded"]?.jsonPrimitive?.boolean)
        assertEquals(false, cm["sentBeforeRefineDone"]?.jsonPrimitive?.boolean)
        assertEquals(185, cm["clientConnectMs"]?.jsonPrimitive?.int)
        assertEquals(410, cm["clientFirstPartialMs"]?.jsonPrimitive?.int)
        assertEquals("mobile", cm["clientPlatform"]?.jsonPrimitive?.content)

        // Explicit bad feedback with opt-in sample consent + deduped tags + bounded note/sample
        val badBody =
            assertNotNull(
                buildVoiceDictationFeedbackRequestBody(
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_bad_case",
                        rating = VoiceFeedbackRating.Bad,
                        tags =
                            listOf(
                                VoiceFeedbackTag.WrongWord,
                                VoiceFeedbackTag.BadRefine,
                                VoiceFeedbackTag.WrongWord,
                            ),
                        note = "  ${"n".repeat(VOICE_FEEDBACK_NOTE_MAX_CHARS + 50)}  ",
                        sample =
                            VoiceFeedbackSample(
                                consent = true,
                                raw = "r".repeat(VOICE_FEEDBACK_SAMPLE_TEXT_MAX_CHARS + 100),
                                refined = "Open rafted.",
                                sent = "Open Raft.",
                            ),
                    ),
                ),
            )
        val badJson = Json.parseToJsonElement(badBody).jsonObject
        assertEquals("bad", badJson["rating"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("wrong_word", "bad_refine"),
            badJson["tags"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(VOICE_FEEDBACK_NOTE_MAX_CHARS, badJson["note"]!!.jsonPrimitive.content.length)
        val sampleObj = badJson["sample"]!!.jsonObject
        assertEquals(true, sampleObj["consent"]?.jsonPrimitive?.boolean)
        assertEquals(VOICE_FEEDBACK_SAMPLE_TEXT_MAX_CHARS, sampleObj["raw"]!!.jsonPrimitive.content.length)
        assertEquals("Open rafted.", sampleObj["refined"]?.jsonPrimitive?.content)
        assertEquals("Open Raft.", sampleObj["sent"]?.jsonPrimitive?.content)

        // Sample MUST be stripped client-side if consent=false OR rating != Bad
        val unconsented =
            Json.parseToJsonElement(
                assertNotNull(
                    buildVoiceDictationFeedbackRequestBody(
                        VoiceDictationFeedbackRequest(
                            sessionId = "jti_2",
                            rating = VoiceFeedbackRating.Bad,
                            sample = VoiceFeedbackSample(consent = false, raw = "a", refined = "b"),
                        ),
                    ),
                ),
            ).jsonObject
        assertFalse("sample" in unconsented)

        val goodWithSample =
            Json.parseToJsonElement(
                assertNotNull(
                    buildVoiceDictationFeedbackRequestBody(
                        VoiceDictationFeedbackRequest(
                            sessionId = "jti_3",
                            rating = VoiceFeedbackRating.Good,
                            sample = VoiceFeedbackSample(consent = true, raw = "a", refined = "b"),
                        ),
                    ),
                ),
            ).jsonObject
        assertFalse("sample" in goodWithSample)
    }

    @Test
    fun agentVoiceCallFeedbackRequestEncodingMatchesStrictServerSchema() {
        val minimal =
            Json.parseToJsonElement(
                buildAgentVoiceCallFeedbackRequestBody(
                    AgentVoiceCallFeedbackRequest(rating = VoiceFeedbackRating.Good, note = "   "),
                ),
            ).jsonObject
        assertEquals(setOf("rating"), minimal.keys)
        assertEquals("good", minimal["rating"]?.jsonPrimitive?.content)

        val detailed =
            Json.parseToJsonElement(
                buildAgentVoiceCallFeedbackRequestBody(
                    AgentVoiceCallFeedbackRequest(
                        rating = VoiceFeedbackRating.Bad,
                        tags =
                            listOf(
                                VoiceFeedbackTag.WrongAnswer,
                                VoiceFeedbackTag.TooSlow,
                                VoiceFeedbackTag.CutOff,
                                VoiceFeedbackTag.Interrupted,
                                VoiceFeedbackTag.Other,
                                VoiceFeedbackTag.TooSlow,
                            ),
                        note = "  Agent interrupted mid-sentence  ",
                    ),
                ),
            ).jsonObject
        assertEquals(setOf("rating", "tags", "note"), detailed.keys)
        assertEquals("bad", detailed["rating"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("wrong_answer", "too_slow", "cut_off", "interrupted", "other"),
            detailed["tags"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("Agent interrupted mid-sentence", detailed["note"]?.jsonPrimitive?.content)
    }

    // -------------------------------------------------------------------------
    // 2. HTTP proxy routes, refusal handling & fail-closed privacy mode
    // -------------------------------------------------------------------------

    @Test
    fun dictationFeedbackApiSubmitsToRaftProxyRouteAndMapsAllRefusals() = runTest {
        val client = FakeFeedbackNetworkClient()
        val api =
            RaftVoiceFeedbackNetworkApi(
                networkClient = client,
                privacyModeProvider = { RaftPrivacyMode.Off },
            )
        val traceId = "4bf92f3577b34da6a3ce929d0e0e4736"
        val traceHeaders = mapOf("X-Trace-Id" to listOf(traceId))

        // 204 No Content -> Submitted (metrics-only uses Background priority)
        client.nextResponse = HomeNetworkResponse(code = 204, bodyText = null)
        val metricsOutcome =
            api.submitDictationFeedback(
                serverId = "srv-1",
                request =
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_1",
                        clientMetrics = VoiceDictationClientMetrics(sentAsIs = true),
                    ),
            )
        assertEquals(VoiceFeedbackSubmitOutcome.Submitted, metricsOutcome)
        assertEquals(DataRequestPriority.Background, client.lastPriority)
        assertEquals("voice/dictation/feedback", client.lastPath)
        assertEquals("POST", client.lastMethod)
        assertEquals(ServerId("srv-1"), client.lastServerIdOverride)

        // 200 OK with explicit rating uses Foreground priority
        client.nextResponse = HomeNetworkResponse(code = 200, bodyText = "")
        val ratingOutcome =
            api.submitDictationFeedback(
                serverId = "srv-1",
                request = VoiceDictationFeedbackRequest(sessionId = "jti_1", rating = VoiceFeedbackRating.Bad),
            )
        assertEquals(VoiceFeedbackSubmitOutcome.Submitted, ratingOutcome)
        assertEquals(DataRequestPriority.Foreground, client.lastPriority)

        // 503 voice_feedback_unavailable (e.g. server RAFT_PRIVACY_MODE)
        client.nextResponse =
            HomeNetworkResponse(
                code = 503,
                bodyText = null,
                errorBodyText = """{"code":"voice_feedback_unavailable","error":"Voice feedback isn't available right now."}""",
                responseHeaders = traceHeaders,
            )
        val unavailable =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitDictationFeedback(
                    serverId = "srv-1",
                    request = VoiceDictationFeedbackRequest(sessionId = "jti_1", rating = VoiceFeedbackRating.Bad),
                ),
            )
        val unavailableFailure = assertIs<VoiceFeedbackSubmitFailure.Unavailable>(unavailable.failure)
        assertEquals(traceId, unavailableFailure.traceId)
        assertEquals("Voice feedback isn't available right now.", unavailableFailure.serverMessage)

        // 429 voice_feedback_rate_limited (body retryAfterSeconds wins over header)
        client.nextResponse =
            HomeNetworkResponse(
                code = 429,
                bodyText = null,
                errorBodyText = """{"code":"voice_feedback_rate_limited","error":"Too many feedback submissions.","retryAfterSeconds":12}""",
                responseHeaders = traceHeaders + ("Retry-After" to listOf("30")),
            )
        val rateLimited =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitDictationFeedback(
                    serverId = "srv-1",
                    request = VoiceDictationFeedbackRequest(sessionId = "jti_1", rating = VoiceFeedbackRating.Bad),
                ),
            )
        val rateFailure = assertIs<VoiceFeedbackSubmitFailure.RateLimited>(rateLimited.failure)
        assertEquals(12, rateFailure.retryAfterSeconds)
        assertEquals(traceId, rateFailure.traceId)

        // 429 with header-only Retry-After fallback
        client.nextResponse =
            HomeNetworkResponse(
                code = 429,
                bodyText = null,
                errorBodyText = """{"code":"voice_feedback_rate_limited"}""",
                responseHeaders = traceHeaders + ("Retry-After" to listOf("45")),
            )
        val rateHeader =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitDictationFeedback(
                    serverId = "srv-1",
                    request = VoiceDictationFeedbackRequest(sessionId = "jti_1", rating = VoiceFeedbackRating.Bad),
                ),
            )
        assertEquals(45, assertIs<VoiceFeedbackSubmitFailure.RateLimited>(rateHeader.failure).retryAfterSeconds)

        // 404 voice_session_not_found
        client.nextResponse =
            HomeNetworkResponse(
                code = 404,
                bodyText = null,
                errorBodyText = """{"code":"voice_session_not_found","error":"Voice dictation session not found."}""",
                responseHeaders = traceHeaders,
            )
        val notFound =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitDictationFeedback(
                    serverId = "srv-1",
                    request = VoiceDictationFeedbackRequest(sessionId = "jti_missing", rating = VoiceFeedbackRating.Good),
                ),
            )
        val notFoundFailure = assertIs<VoiceFeedbackSubmitFailure.NotFound>(notFound.failure)
        assertEquals("voice_session_not_found", notFoundFailure.code)
        assertEquals(traceId, notFoundFailure.traceId)

        // 400 invalid_request
        client.nextResponse =
            HomeNetworkResponse(
                code = 400,
                bodyText = null,
                errorBodyText = """{"code":"invalid_request","error":"Invalid voice dictation feedback payload."}""",
                responseHeaders = traceHeaders,
            )
        val invalid =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitDictationFeedback(
                    serverId = "srv-1",
                    request = VoiceDictationFeedbackRequest(sessionId = "jti_1", rating = VoiceFeedbackRating.Good),
                ),
            )
        assertIs<VoiceFeedbackSubmitFailure.InvalidRequest>(invalid.failure)
    }

    @Test
    fun agentVoiceCallFeedbackApiSubmitsToRaftProxyRouteAndMapsRefusals() = runTest {
        val client = FakeFeedbackNetworkClient()
        val api =
            RaftVoiceFeedbackNetworkApi(
                networkClient = client,
                privacyModeProvider = { RaftPrivacyMode.Off },
            )
        val callId = "123e4567-e89b-12d3-a456-426614174000"

        client.nextResponse = HomeNetworkResponse(code = 204, bodyText = null)
        val ok =
            api.submitAgentVoiceCallFeedback(
                serverId = "srv-9",
                agentId = "agent/1",
                callId = callId,
                request =
                    AgentVoiceCallFeedbackRequest(
                        rating = VoiceFeedbackRating.Bad,
                        tags = listOf(VoiceFeedbackTag.WrongAnswer),
                        note = "Missed context",
                    ),
            )
        assertEquals(VoiceFeedbackSubmitOutcome.Submitted, ok)
        assertEquals(DataRequestPriority.Foreground, client.lastPriority)
        assertEquals("agents/agent%2F1/voice/calls/$callId/feedback", client.lastPath)
        assertEquals("POST", client.lastMethod)
        assertEquals(ServerId("srv-9"), client.lastServerIdOverride)

        // 404 agent_not_found
        client.nextResponse =
            HomeNetworkResponse(
                code = 404,
                bodyText = null,
                errorBodyText = """{"code":"agent_not_found","error":"Agent not found."}""",
            )
        val notFound =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitAgentVoiceCallFeedback(
                    serverId = "srv-9",
                    agentId = "agent-1",
                    callId = callId,
                    request = AgentVoiceCallFeedbackRequest(rating = VoiceFeedbackRating.Good),
                ),
            )
        assertEquals("agent_not_found", assertIs<VoiceFeedbackSubmitFailure.NotFound>(notFound.failure).code)

        // 503 voice_feedback_unavailable
        client.nextResponse =
            HomeNetworkResponse(
                code = 503,
                bodyText = null,
                errorBodyText = """{"code":"voice_feedback_unavailable","error":"Voice feedback isn't available right now."}""",
            )
        val unavailable =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitAgentVoiceCallFeedback(
                    serverId = "srv-9",
                    agentId = "agent-1",
                    callId = callId,
                    request = AgentVoiceCallFeedbackRequest(rating = VoiceFeedbackRating.Good),
                ),
            )
        assertIs<VoiceFeedbackSubmitFailure.Unavailable>(unavailable.failure)

        // Blank identifiers rejected locally without hitting network
        val callsBefore = client.requestCount
        val blankCall =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitAgentVoiceCallFeedback(
                    serverId = "srv-9",
                    agentId = "agent-1",
                    callId = "   ",
                    request = AgentVoiceCallFeedbackRequest(rating = VoiceFeedbackRating.Good),
                ),
            )
        assertIs<VoiceFeedbackSubmitFailure.InvalidRequest>(blankCall.failure)
        assertEquals(callsBefore, client.requestCount)
    }

    @Test
    fun voiceFeedbackApiFailsClosedUnderPrivacyModeUnknownAndOnWithZeroNetworkCalls() = runTest {
        val client = FakeFeedbackNetworkClient()
        client.nextResponse = HomeNetworkResponse(code = 204, bodyText = null)
        val api = RaftVoiceFeedbackNetworkApi(networkClient = client)

        // Unknown -> blocked with zero network requests
        RaftTelemetryPrivacy.publish(RaftPrivacyMode.Unknown)
        assertFalse(voiceFeedbackAllowed())
        val unknownDictation =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitDictationFeedback(
                    serverId = "srv-1",
                    request = VoiceDictationFeedbackRequest(sessionId = "jti_1", rating = VoiceFeedbackRating.Good),
                ),
            )
        assertEquals(
            VoiceFeedbackSubmitFailure.PrivacyModeBlocked(RaftPrivacyMode.Unknown),
            unknownDictation.failure,
        )
        val unknownCall =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitAgentVoiceCallFeedback(
                    serverId = "srv-1",
                    agentId = "agent-1",
                    callId = "call-1",
                    request = AgentVoiceCallFeedbackRequest(rating = VoiceFeedbackRating.Good),
                ),
            )
        assertEquals(
            VoiceFeedbackSubmitFailure.PrivacyModeBlocked(RaftPrivacyMode.Unknown),
            unknownCall.failure,
        )
        assertEquals(0, client.requestCount)

        // On -> blocked with zero network requests
        RaftTelemetryPrivacy.publish(RaftPrivacyMode.On)
        assertFalse(voiceFeedbackAllowed())
        val onDictation =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitDictationFeedback(
                    serverId = "srv-1",
                    request = VoiceDictationFeedbackRequest(sessionId = "jti_1", rating = VoiceFeedbackRating.Bad),
                ),
            )
        assertEquals(
            VoiceFeedbackSubmitFailure.PrivacyModeBlocked(RaftPrivacyMode.On),
            onDictation.failure,
        )
        val onCall =
            assertIs<VoiceFeedbackSubmitOutcome.Refused>(
                api.submitAgentVoiceCallFeedback(
                    serverId = "srv-1",
                    agentId = "agent-1",
                    callId = "call-1",
                    request = AgentVoiceCallFeedbackRequest(rating = VoiceFeedbackRating.Bad),
                ),
            )
        assertEquals(
            VoiceFeedbackSubmitFailure.PrivacyModeBlocked(RaftPrivacyMode.On),
            onCall.failure,
        )
        assertEquals(0, client.requestCount)

        // Off -> allowed and forwards to proxy
        RaftTelemetryPrivacy.publish(RaftPrivacyMode.Off)
        assertTrue(voiceFeedbackAllowed())
        assertEquals(
            VoiceFeedbackSubmitOutcome.Submitted,
            api.submitDictationFeedback(
                serverId = "srv-1",
                request = VoiceDictationFeedbackRequest(sessionId = "jti_1", rating = VoiceFeedbackRating.Good),
            ),
        )
        assertEquals(
            VoiceFeedbackSubmitOutcome.Submitted,
            api.submitAgentVoiceCallFeedback(
                serverId = "srv-1",
                agentId = "agent-1",
                callId = "call-1",
                request = AgentVoiceCallFeedbackRequest(rating = VoiceFeedbackRating.Good),
            ),
        )
        assertEquals(2, client.requestCount)
    }

    // -------------------------------------------------------------------------
    // 3. Edit-distance metrics & VoiceDictationOutcomeTracker
    // -------------------------------------------------------------------------

    @Test
    fun computeDictationEditMetricsHandlesExactMatchCjkEmojiAbandonedAndBoundedLongDrafts() {
        assertEquals(
            DictationEditMetrics(
                dictatedChars = 10,
                sentChars = 10,
                editDistance = 0,
                editRatio = 0.0,
                sentAsIs = true,
            ),
            computeDictationEditMetrics("  Hello Raft  ", "Hello Raft"),
        )

        val cjk = computeDictationEditMetrics("打开拉夫特文档", "打开Raft文档")
        assertEquals(7, cjk.dictatedChars)
        assertEquals(8, cjk.sentChars)
        assertEquals(4, cjk.editDistance)
        assertEquals(0.5, cjk.editRatio)
        assertFalse(cjk.sentAsIs)

        // Unicode surrogate-pair emoji counts as 1 code point, matching JS Array.from()
        val emoji = computeDictationEditMetrics("Ship \uD83D\uDE80", "Ship \uD83C\uDF89")
        assertEquals(6, emoji.dictatedChars)
        assertEquals(6, emoji.sentChars)
        assertEquals(1, emoji.editDistance)
        assertEquals(0.1667, emoji.editRatio)
        assertFalse(emoji.sentAsIs)

        val cleared = computeDictationEditMetrics("discarded text", "")
        assertEquals(
            DictationEditMetrics(
                dictatedChars = 14,
                sentChars = 0,
                editDistance = 14,
                editRatio = 1.0,
                sentAsIs = false,
            ),
            cleared,
        )

        val bothEmpty = computeDictationEditMetrics("   ", "")
        assertEquals(
            DictationEditMetrics(
                dictatedChars = 0,
                sentChars = 0,
                editDistance = 0,
                editRatio = 0.0,
                sentAsIs = true,
            ),
            bothEmpty,
        )

        // Bounded tail length diff for drafts exceeding 2000 code points
        val longBase = "a".repeat(2_050)
        val longEdited = "a".repeat(2_060)
        val longMetrics = computeDictationEditMetrics(longBase, longEdited)
        assertEquals(2_050, longMetrics.dictatedChars)
        assertEquals(2_060, longMetrics.sentChars)
        assertEquals(10, longMetrics.editDistance)
        assertFalse(longMetrics.sentAsIs)
    }

    @Test
    fun outcomeTrackerCoversSentEditedClearedReRecordedCancelledAndPrivacySuppression() {
        assertEquals(VoiceFeedbackClientPlatform.Desktop, currentVoiceFeedbackClientPlatform("desktop"))
        assertEquals(VoiceFeedbackClientPlatform.Mobile, currentVoiceFeedbackClientPlatform("android"))
        assertEquals(VoiceFeedbackClientPlatform.Mobile, currentVoiceFeedbackClientPlatform("ios"))

        var nowMs = 50_000L
        var privacyMode = RaftPrivacyMode.Off
        val reports = mutableListOf<VoiceDictationOutcomeReport>()
        val tracker =
            VoiceDictationOutcomeTracker(
                nowMillis = { nowMs },
                clientPlatformProvider = { VoiceFeedbackClientPlatform.Mobile },
                privacyModeProvider = { privacyMode },
                onOutcomeReport = { reports += it },
            )

        // 1. Unedited send
        val t1 =
            assertNotNull(
                tracker.capture(
                    VoiceDictationOutcomeCaptureInput(
                        serverId = "srv-1",
                        sessionId = "jti_1",
                        composerText = "Ship it.",
                        transcript = DictationTranscriptCapture(v2LastRawText = "ship it", v2LastRefinedText = "Ship it."),
                        startedAtMs = nowMs - 1_000L,
                        connectedAtMs = nowMs - 850L,
                        firstPartialAtMs = nowMs - 600L,
                    ),
                ),
            )
        assertEquals("ship it", t1.raw)
        assertEquals("Ship it.", t1.refined)
        assertNull(t1.sent)

        val submitted1 = assertNotNull(tracker.reportSubmitted("Ship it."))
        assertEquals("Ship it.", submitted1.target.sent)
        assertEquals(0.0, submitted1.editRatio)
        assertFalse(submitted1.abandoned)
        assertFalse(submitted1.reRecorded)
        assertEquals(1, reports.size)
        assertEquals(true, reports.last().clientMetrics.sentAsIs)
        assertEquals(0, reports.last().clientMetrics.editDistance)
        assertEquals(150, reports.last().clientMetrics.clientConnectMs)
        assertEquals(400, reports.last().clientMetrics.clientFirstPartialMs)
        assertEquals(VoiceFeedbackClientPlatform.Mobile, reports.last().clientMetrics.clientPlatform)
        assertFalse(tracker.hasPendingOutcome())

        // 2. Edited send with sentBeforeRefineDone = true returns null on capture, reports on submit
        val t2 =
            tracker.capture(
                VoiceDictationOutcomeCaptureInput(
                    serverId = "srv-1",
                    sessionId = "jti_2",
                    composerText = "hello world",
                    transcript = DictationTranscriptCapture(v2LastRawText = "hello world"),
                    startedAtMs = nowMs - 500L,
                    sentBeforeRefineDone = true,
                ),
            )
        assertNull(t2)
        assertTrue(tracker.hasPendingOutcome())
        val submitted2 = assertNotNull(tracker.reportSubmitted("hello Raft"))
        assertEquals("hello Raft", submitted2.target.sent)
        assertTrue((submitted2.editRatio ?: 0.0) > VOICE_DICTATION_FEEDBACK_EARLY_EDIT_RATIO_THRESHOLD)
        assertFalse(submitted2.abandoned)
        assertFalse(submitted2.reRecorded)
        assertEquals(2, reports.size)
        assertEquals(false, reports.last().clientMetrics.sentAsIs)
        assertEquals(true, reports.last().clientMetrics.sentBeforeRefineDone)
        assertEquals(5, reports.last().clientMetrics.editDistance)

        // 3. Cleared composer -> abandoned = true, reRecorded = false
        tracker.capture(
            VoiceDictationOutcomeCaptureInput(
                serverId = "srv-1",
                sessionId = "jti_3",
                composerText = "wrong text",
                transcript = DictationTranscriptCapture(v2LastRawText = "wrong text"),
                startedAtMs = nowMs,
            ),
        )
        assertNull(tracker.onComposerTextChanged("still editing"))
        assertEquals(2, reports.size)
        val abandoned3 = assertNotNull(tracker.onComposerTextChanged("   "))
        assertEquals("jti_3", abandoned3.target.sessionId)
        assertNull(abandoned3.target.sent)
        assertNull(abandoned3.editRatio)
        assertTrue(abandoned3.abandoned)
        assertFalse(abandoned3.reRecorded)
        assertEquals(3, reports.size)
        assertEquals(true, reports.last().clientMetrics.abandoned)
        assertEquals(false, reports.last().clientMetrics.reRecorded)
        assertEquals(0, reports.last().clientMetrics.sentChars)
        assertEquals(1.0, reports.last().clientMetrics.editRatio)

        // 4. Re-dictation within <= 10 s -> abandoned = true, reRecorded = true
        tracker.capture(
            VoiceDictationOutcomeCaptureInput(
                serverId = "srv-1",
                sessionId = "jti_4",
                composerText = "try one",
                transcript = DictationTranscriptCapture(v2LastRawText = "try one"),
                startedAtMs = nowMs,
            ),
        )
        nowMs += VOICE_DICTATION_RE_RECORD_WINDOW_MS
        val abandoned4 = assertNotNull(tracker.onStartNewSession(nowMs))
        assertEquals("jti_4", abandoned4.target.sessionId)
        assertNull(abandoned4.editRatio)
        assertTrue(abandoned4.abandoned)
        assertTrue(abandoned4.reRecorded)
        assertEquals(4, reports.size)
        assertEquals(true, reports.last().clientMetrics.abandoned)
        assertEquals(true, reports.last().clientMetrics.reRecorded)

        // 5. New dictation after > 10 s -> abandoned = true, reRecorded = false
        tracker.capture(
            VoiceDictationOutcomeCaptureInput(
                serverId = "srv-1",
                sessionId = "jti_5",
                composerText = "try two",
                transcript = DictationTranscriptCapture(v2LastRawText = "try two"),
                startedAtMs = nowMs,
            ),
        )
        nowMs += VOICE_DICTATION_RE_RECORD_WINDOW_MS + 1L
        val abandoned5 = assertNotNull(tracker.onStartNewSession(nowMs))
        assertEquals("jti_5", abandoned5.target.sessionId)
        assertTrue(abandoned5.abandoned)
        assertFalse(abandoned5.reRecorded)
        assertEquals(5, reports.size)
        assertEquals(true, reports.last().clientMetrics.abandoned)
        assertEquals(false, reports.last().clientMetrics.reRecorded)

        // 6. Explicit cancel clears pending outcome without emitting
        tracker.capture(
            VoiceDictationOutcomeCaptureInput(
                serverId = "srv-1",
                sessionId = "jti_6",
                composerText = "cancelled draft",
                transcript = DictationTranscriptCapture(v2LastRawText = "cancelled draft"),
                startedAtMs = nowMs,
            ),
        )
        tracker.clear()
        assertFalse(tracker.hasPendingOutcome())
        assertNull(tracker.reportSubmitted("cancelled draft"))
        assertEquals(5, reports.size)

        // 7. Privacy mode Unknown and On suppress emission completely
        for (blockedMode in listOf(RaftPrivacyMode.Unknown, RaftPrivacyMode.On)) {
            privacyMode = blockedMode
            tracker.capture(
                VoiceDictationOutcomeCaptureInput(
                    serverId = "srv-1",
                    sessionId = "jti_priv_${blockedMode.name}",
                    composerText = "private speech",
                    transcript = DictationTranscriptCapture(v2LastRawText = "private speech"),
                    startedAtMs = nowMs,
                ),
            )
            tracker.reportSubmitted("private speech")
            assertEquals(5, reports.size, "outcome must be dropped under privacyMode=$blockedMode")
        }
    }

    // -------------------------------------------------------------------------
    // 4. VoiceDictationFeedbackThrottle (cooldown, sampling, persistence & skew)
    // -------------------------------------------------------------------------

    @Test
    fun feedbackThrottleFirstShowAndHardCooldownOnSubmitAndManualDismissIgnoreAllEarlySignals() {
        var nowMs = 1_000_000L
        val store = InMemoryVoiceDictationFeedbackThrottleStore()
        val throttle = VoiceDictationFeedbackThrottle(store = store, nowMillis = { nowMs })

        // First-ever dictation is eligible immediately.
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))

        // 👍/👎 submit -> 15-minute hard cooldown; NEVER overridden by editRatio, abandoned, or reRecorded.
        throttle.recordSubmitted()
        assertEquals(nowMs + VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS, throttle.snapshot().hardCooldownUntilMs)

        nowMs += 60_000L
        assertFalse(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
        assertFalse(throttle.shouldShowForOutcome(editRatio = 0.95, abandoned = false, reRecorded = false))
        assertFalse(throttle.shouldShowForOutcome(editRatio = null, abandoned = true, reRecorded = false))
        assertFalse(throttle.shouldShowForOutcome(editRatio = null, abandoned = true, reRecorded = true))

        // 1 ms before 15 min -> still blocked.
        nowMs = 1_000_000L + VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS - 1L
        assertFalse(throttle.shouldShowForOutcome(editRatio = 1.0, abandoned = true, reRecorded = true))

        // Exact 15 min boundary -> allowed again.
        nowMs = 1_000_000L + VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
        assertEquals(0L, throttle.snapshot().hardCooldownUntilMs)

        // Manual ✕ dismiss -> 15-minute hard cooldown; NEVER overridden by editRatio, abandoned, or reRecorded.
        val dismissAt = nowMs
        throttle.recordManualDismiss()
        nowMs = dismissAt + VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS - 1L
        assertFalse(throttle.shouldShowForOutcome(editRatio = 0.8, abandoned = false, reRecorded = false))
        assertFalse(throttle.shouldShowForOutcome(editRatio = null, abandoned = true, reRecorded = true))

        nowMs = dismissAt + VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
    }

    @Test
    fun feedbackThrottleAutoDismissEntersSoftWindowWaiting3DictationsOr5Minutes() {
        var nowMs = 2_000_000L
        val throttle =
            VoiceDictationFeedbackThrottle(
                store = InMemoryVoiceDictationFeedbackThrottleStore(),
                nowMillis = { nowMs },
            )

        // 10 s untouched auto-dismiss -> soft window (3 completed dictations OR 5 minutes).
        throttle.recordAutoDismiss()
        assertEquals(nowMs + VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS, throttle.snapshot().softCooldownUntilMs)
        assertEquals(0, throttle.snapshot().completedSinceAutoDismiss)
        assertFalse(throttle.snapshot().earlyTriggerUsedInWindow)

        // Clean dictations #1 and #2 inside 5 min are suppressed (including boundary editRatio == 0.15).
        nowMs += 30_000L
        assertFalse(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
        assertEquals(1, throttle.snapshot().completedSinceAutoDismiss)

        nowMs += 30_000L
        assertFalse(
            throttle.shouldShowForOutcome(
                editRatio = VOICE_DICTATION_FEEDBACK_EARLY_EDIT_RATIO_THRESHOLD,
                abandoned = false,
                reRecorded = false,
            ),
        )
        assertEquals(2, throttle.snapshot().completedSinceAutoDismiss)

        // 3rd completed dictation satisfies VOICE_DICTATION_FEEDBACK_SOFT_SKIP_DICTATIONS -> allowed & clears soft window.
        nowMs += 30_000L
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
        assertEquals(0L, throttle.snapshot().softCooldownUntilMs)
        assertEquals(0, throttle.snapshot().completedSinceAutoDismiss)

        // Time-based expiry: after auto-dismiss, waiting 5 minutes allows showing even with 0 intermediate dictations.
        val secondAutoDismissAt = nowMs
        throttle.recordAutoDismiss()
        nowMs = secondAutoDismissAt + VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS - 1L
        assertFalse(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))

        nowMs = secondAutoDismissAt + VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
        assertEquals(0L, throttle.snapshot().softCooldownUntilMs)
    }

    @Test
    fun feedbackThrottleSoftWindowEarlyTriggerFiresAtMostOnceForHighEditRatioAbandonedOrReRecorded() {
        var nowMs = 3_000_000L
        val throttle =
            VoiceDictationFeedbackThrottle(
                store = InMemoryVoiceDictationFeedbackThrottleStore(),
                nowMillis = { nowMs },
            )

        // Case A: editRatio > 0.15 triggers early ONCE, consecutive edits do not spam (even if auto-dismissed).
        throttle.recordAutoDismiss()
        nowMs += 10_000L
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.16, abandoned = false, reRecorded = false))
        assertTrue(throttle.snapshot().earlyTriggerUsedInWindow)

        // Auto-dismissing that early-triggered prompt keeps earlyTriggerUsedInWindow = true in the active window.
        nowMs += VOICE_DICTATION_FEEDBACK_AUTO_DISMISS_MS
        throttle.recordAutoDismiss()
        assertTrue(throttle.snapshot().earlyTriggerUsedInWindow)

        nowMs += 10_000L
        assertFalse(throttle.shouldShowForOutcome(editRatio = 0.9, abandoned = false, reRecorded = false))
        nowMs += 10_000L
        assertFalse(throttle.shouldShowForOutcome(editRatio = null, abandoned = true, reRecorded = true))
        // 3rd dictation completes the soft window and opens a fresh window.
        nowMs += 10_000L
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
        assertFalse(throttle.snapshot().earlyTriggerUsedInWindow)

        // Case B: abandoned = true triggers early ONCE per soft window.
        throttle.recordAutoDismiss()
        nowMs += 10_000L
        assertTrue(throttle.shouldShowForOutcome(editRatio = null, abandoned = true, reRecorded = false))
        nowMs += 10_000L
        assertFalse(throttle.shouldShowForOutcome(editRatio = null, abandoned = true, reRecorded = false))

        // Case C: reRecorded = true triggers early ONCE per soft window (after soft window expires).
        nowMs += VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
        throttle.recordAutoDismiss()
        nowMs += 10_000L
        assertTrue(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = true))
        nowMs += 10_000L
        assertFalse(throttle.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = true))
    }

    @Test
    fun feedbackThrottlePersistsAcrossChannelSwitchesIsolatesAccountsClearsOnSignOutAndHandlesClockSkew() {
        val kv = InMemoryRaftKeyValueStore()
        var nowMs = 5_000_000L

        val throttleChannelA =
            VoiceDictationFeedbackThrottle(
                store = KeyValueVoiceDictationFeedbackThrottleStore(store = kv, accountId = "user-a"),
                nowMillis = { nowMs },
            )
        throttleChannelA.recordManualDismiss()

        // New throttle instance (e.g. after switching channels or restarting the app) reads persisted hard cooldown.
        val throttleChannelB =
            VoiceDictationFeedbackThrottle(
                store = KeyValueVoiceDictationFeedbackThrottleStore(store = kv, accountId = "user-a"),
                nowMillis = { nowMs },
            )
        nowMs += 60_000L
        assertFalse(throttleChannelB.shouldShowForOutcome(editRatio = 0.9, abandoned = true, reRecorded = true))

        // Separate account on the same device is isolated and unaffected.
        val throttleUserB =
            VoiceDictationFeedbackThrottle(
                store = KeyValueVoiceDictationFeedbackThrottleStore(store = kv, accountId = "user-b"),
                nowMillis = { nowMs },
            )
        assertTrue(throttleUserB.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))

        // Small backward NTP drift (-5 s) keeps hard cooldown intact; large backward jump (-2 h) recovers cleanly.
        val smallBackward = 5_000_000L - 5_000L
        assertFalse(
            throttleChannelB.shouldShowForOutcome(
                editRatio = 0.0,
                abandoned = false,
                reRecorded = false,
                nowMs = smallBackward,
            ),
        )
        val largeBackwardJump = 5_000_000L - 2 * 60 * 60 * 1_000L
        assertTrue(
            throttleChannelB.shouldShowForOutcome(
                editRatio = 0.0,
                abandoned = false,
                reRecorded = false,
                nowMs = largeBackwardJump,
            ),
        )

        // Sign-out clears the account's persisted throttle entry cleanly.
        throttleChannelA.recordSubmitted(nowMs = nowMs)
        assertFalse(throttleChannelB.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
        clearVoiceDictationFeedbackThrottle(accountId = "user-a", store = kv)
        assertTrue(throttleChannelB.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))

        // Corrupted persisted JSON fails open to default state without throwing.
        kv.putString("voice:dictation:feedback_throttle:v1:user-a", "{not-json")
        assertEquals(VoiceDictationFeedbackThrottleState(), throttleChannelB.snapshot())
        assertTrue(throttleChannelB.shouldShowForOutcome(editRatio = 0.0, abandoned = false, reRecorded = false))
    }

    @Test
    fun clientMetricsSerializesUsedFallbackAndOutcomeTrackerPropagatesItOnSubmitAndAbandon() {
        val withTrue =
            assertNotNull(
                buildVoiceDictationFeedbackRequestBody(
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_fb_1",
                        clientMetrics = VoiceDictationClientMetrics(sentAsIs = true, usedFallback = true),
                    ),
                ),
            )
        assertTrue(withTrue.contains(""""usedFallback":true"""), "expected usedFallback=true in $withTrue")

        val withFalse =
            assertNotNull(
                buildVoiceDictationFeedbackRequestBody(
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_fb_2",
                        clientMetrics = VoiceDictationClientMetrics(sentAsIs = true, usedFallback = false),
                    ),
                ),
            )
        assertTrue(withFalse.contains(""""usedFallback":false"""), "expected usedFallback=false in $withFalse")

        val withNull =
            assertNotNull(
                buildVoiceDictationFeedbackRequestBody(
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_fb_3",
                        clientMetrics = VoiceDictationClientMetrics(sentAsIs = true, usedFallback = null),
                    ),
                ),
            )
        assertFalse(withNull.contains("usedFallback"), "expected null usedFallback omitted from $withNull")

        val reports = mutableListOf<VoiceDictationOutcomeReport>()
        val tracker =
            VoiceDictationOutcomeTracker(
                nowMillis = { 10_000L },
                clientPlatformProvider = { VoiceFeedbackClientPlatform.Mobile },
                privacyModeProvider = { RaftPrivacyMode.Off },
                onOutcomeReport = { reports += it },
            )
        tracker.capture(
            VoiceDictationOutcomeCaptureInput(
                serverId = "srv-1",
                sessionId = "jti_sub",
                composerText = "hello",
                transcript = DictationTranscriptCapture(v2LastRawText = "hello"),
                startedAtMs = 9_000L,
                usedFallback = true,
            ),
        )
        tracker.reportSubmitted("hello")
        assertEquals(true, reports.last().clientMetrics.usedFallback)

        tracker.capture(
            VoiceDictationOutcomeCaptureInput(
                serverId = "srv-1",
                sessionId = "jti_ab",
                composerText = "discard me",
                transcript = DictationTranscriptCapture(v2LastRawText = "discard me"),
                startedAtMs = 9_500L,
                usedFallback = true,
            ),
        )
        tracker.flushAbandoned(reRecorded = true)
        assertEquals(true, reports.last().clientMetrics.usedFallback)
    }

    private class FakeFeedbackNetworkClient : RaftNetworkClient {
        var requestCount: Int = 0
        var lastPriority: DataRequestPriority? = null
        var lastPath: String? = null
        var lastMethod: String? = null
        var lastBodyText: String? = null
        var lastServerIdOverride: ServerId? = null
        var nextResponse: HomeNetworkResponse = HomeNetworkResponse(code = 204, bodyText = null)

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse {
            requestCount += 1
            lastPriority = priority
            lastPath = path
            lastMethod = method
            lastBodyText = bodyText
            lastServerIdOverride = serverIdOverride
            return nextResponse
        }
    }
}
