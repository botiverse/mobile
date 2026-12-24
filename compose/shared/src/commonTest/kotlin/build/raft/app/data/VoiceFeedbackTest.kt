package build.raft.app.data

import build.raft.app.model.ServerId
import build.raft.dictation.core.DictationCaptureProfile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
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
        val metrics = VoiceDictationClientMetrics(sentAsIs = true)
        // Blank or oversized sessionId -> rejected locally
        assertNull(buildVoiceDictationFeedbackRequestBody(VoiceDictationFeedbackRequest("   ", metrics)))
        assertNull(
            buildVoiceDictationFeedbackRequestBody(
                VoiceDictationFeedbackRequest("a".repeat(VOICE_FEEDBACK_SESSION_ID_MAX_CHARS + 1), metrics),
            ),
        )

        // Only the session id and metrics: no rating, no text, no traceId/streamUrlSource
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
    }

    // -------------------------------------------------------------------------
    // 2. HTTP proxy route & fail-closed privacy mode
    // -------------------------------------------------------------------------

    @Test
    fun dictationFeedbackApiPostsToRaftProxyRouteInBackground() = runTest {
        val client = FakeFeedbackNetworkClient()
        val api =
            RaftVoiceFeedbackNetworkApi(
                networkClient = client,
                privacyModeProvider = { RaftPrivacyMode.Off },
            )

        api.submitDictationFeedback(serverId = "srv-1", request = sampleRequest)

        assertEquals(1, client.requestCount)
        assertEquals(DataRequestPriority.Background, client.lastPriority)
        assertEquals("voice/dictation/feedback", client.lastPath)
        assertEquals("POST", client.lastMethod)
        assertEquals(ServerId("srv-1"), client.lastServerIdOverride)
    }

    @Test
    fun voiceFeedbackApiFailsClosedUnderPrivacyModeUnknownAndOnWithZeroNetworkCalls() = runTest {
        val client = FakeFeedbackNetworkClient()
        val api = RaftVoiceFeedbackNetworkApi(networkClient = client)

        for (blockedMode in listOf(RaftPrivacyMode.Unknown, RaftPrivacyMode.On)) {
            RaftTelemetryPrivacy.publish(blockedMode)
            api.submitDictationFeedback(serverId = "srv-1", request = sampleRequest)
            assertEquals(0, client.requestCount, "nothing may be sent under privacyMode=$blockedMode")
        }

        RaftTelemetryPrivacy.publish(RaftPrivacyMode.Off)
        api.submitDictationFeedback(serverId = "srv-1", request = sampleRequest)
        assertEquals(1, client.requestCount)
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
        )
        tracker.reportSubmitted("Ship it.")
        assertEquals(1, reports.size)
        assertEquals(true, reports.last().clientMetrics.sentAsIs)
        assertEquals(0, reports.last().clientMetrics.editDistance)
        assertEquals(150, reports.last().clientMetrics.clientConnectMs)
        assertEquals(400, reports.last().clientMetrics.clientFirstPartialMs)
        assertEquals(VoiceFeedbackClientPlatform.Mobile, reports.last().clientMetrics.clientPlatform)
        assertFalse(tracker.hasPendingOutcome())

        // 2. Edited send with sentBeforeRefineDone = true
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
        assertTrue(tracker.hasPendingOutcome())
        tracker.reportSubmitted("hello Raft")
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
        tracker.onComposerTextChanged("still editing")
        assertEquals(2, reports.size)
        tracker.onComposerTextChanged("   ")
        assertEquals(3, reports.size)
        assertEquals("jti_3", reports.last().sessionId)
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
        tracker.onStartNewSession(nowMs)
        assertEquals(4, reports.size)
        assertEquals("jti_4", reports.last().sessionId)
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
        tracker.onStartNewSession(nowMs)
        assertEquals(5, reports.size)
        assertEquals("jti_5", reports.last().sessionId)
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
        tracker.reportSubmitted("cancelled draft")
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

        // captureProfile encoding & tracker propagation (#wg-live:#93)
        val withVp =
            assertNotNull(
                buildVoiceDictationFeedbackRequestBody(
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_cp_1",
                        clientMetrics =
                            VoiceDictationClientMetrics(
                                sentAsIs = false,
                                editRatio = 0.25,
                                captureProfile = DictationCaptureProfile.VoiceProcessing,
                            ),
                    ),
                ),
            )
        assertTrue(withVp.contains(""""captureProfile":"voice_processing""""), "expected voice_processing in $withVp")

        val withRaw =
            assertNotNull(
                buildVoiceDictationFeedbackRequestBody(
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_cp_2",
                        clientMetrics =
                            VoiceDictationClientMetrics(
                                sentAsIs = true,
                                captureProfile = DictationCaptureProfile.Raw,
                            ),
                    ),
                ),
            )
        assertTrue(withRaw.contains(""""captureProfile":"raw""""), "expected raw in $withRaw")

        val withoutProfile =
            assertNotNull(
                buildVoiceDictationFeedbackRequestBody(
                    VoiceDictationFeedbackRequest(
                        sessionId = "jti_cp_3",
                        clientMetrics = VoiceDictationClientMetrics(sentAsIs = true, captureProfile = null),
                    ),
                ),
            )
        assertFalse(withoutProfile.contains("captureProfile"), "expected null captureProfile omitted from $withoutProfile")

        tracker.capture(
            VoiceDictationOutcomeCaptureInput(
                serverId = "srv-1",
                sessionId = "jti_cp_sub",
                composerText = "hello",
                transcript = DictationTranscriptCapture(v2LastRawText = "hello"),
                startedAtMs = 9_000L,
                captureProfile = DictationCaptureProfile.VoiceProcessing,
            ),
        )
        tracker.reportSubmitted("hello!")
        assertEquals(DictationCaptureProfile.VoiceProcessing, reports.last().clientMetrics.captureProfile)
    }

    private val sampleRequest =
        VoiceDictationFeedbackRequest(
            sessionId = "jti_1",
            clientMetrics = VoiceDictationClientMetrics(sentAsIs = true),
        )

    private class FakeFeedbackNetworkClient : RaftNetworkClient {
        var requestCount: Int = 0
        var lastPriority: DataRequestPriority? = null
        var lastPath: String? = null
        var lastMethod: String? = null
        var lastServerIdOverride: ServerId? = null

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
            lastServerIdOverride = serverIdOverride
            return HomeNetworkResponse(code = 204, bodyText = null)
        }
    }
}
