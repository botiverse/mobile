@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package build.raft.app.data

import build.raft.app.data.generated.VoiceDictationPermitModeDto
import build.raft.app.thread.ThreadVoiceDictationBannerKind
import build.raft.app.thread.resolveThreadVoiceDictationBannerKind
import build.raft.app.thread.voiceDictationDictionaryNoticeVisible
import build.raft.dictation.core.DictationResumeOutcome
import build.raft.dictation.core.DictationSocketEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * Shared-layer tests for voice dictation stream resume (`#wg-live:#85`, `slock#19356`):
 * - `POST /api/voice/dictation/permits` `resumeToken` encoding & redaction
 * - 7 client resume telemetry fields & content-safety trace drop rules
 * - `VoiceDictationV2Controller` `state.reconnecting` & Stop-while-reconnecting HTTP fallback headers
 * - Exact banner priority order: `error > fallbackNotice > reconnecting > durationWarning > infoNotice > lowQuota > autoLearn`
 */
class VoiceDictationStreamResumeControllerTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun permitRequestBodyIncludesResumeTokenOnlyOnSingleUseV2WsPermits() {
        val rt = "hrt1.k1.eyJzZWciOjB9.c2ln"
        val singleUseWs =
            json.parseToJsonElement(
                buildVoiceDictationV2PermitRequestBody(
                    language = "en",
                    resumeToken = rt,
                ),
            ).jsonObject
        assertEquals(2L, singleUseWs["v"]?.jsonPrimitive?.long)
        assertEquals(rt, singleUseWs["resumeToken"]?.jsonPrimitive?.content)

        // HTTP mode must never send resumeToken.
        val httpBody =
            json.parseToJsonElement(
                buildVoiceDictationV2PermitRequestBody(
                    mode = VoiceDictationPermitModeDto.Http,
                    supersedesSessionId = "QmMIzPaI9yt4VZXTZXb_2Q.r1",
                    resumeToken = rt,
                ),
            ).jsonObject
        assertFalse("resumeToken" in httpBody)
        assertEquals("QmMIzPaI9yt4VZXTZXb_2Q.r1", httpBody["supersedesSessionId"]?.jsonPrimitive?.content)

        // Reusable v3 permit must never send resumeToken.
        val reusableBody =
            json.parseToJsonElement(
                buildVoiceDictationV2PermitRequestBody(
                    reusable = true,
                    resumeToken = rt,
                ),
            ).jsonObject
        assertFalse("resumeToken" in reusableBody)

        // Empty or > 2048 chars resumeToken is omitted.
        val emptyRt = json.parseToJsonElement(buildVoiceDictationV2PermitRequestBody(resumeToken = "")).jsonObject
        assertFalse("resumeToken" in emptyRt)
        val tooLongRt =
            json.parseToJsonElement(buildVoiceDictationV2PermitRequestBody(resumeToken = "a".repeat(2_049))).jsonObject
        assertFalse("resumeToken" in tooLongRt)
    }

    @Test
    fun permitRefusalRedactsHrt1TokensFromServerErrorMessages() {
        val secret = "hrt1.k1.eyJzZWNyZXQiOjF9.c2lnU2VjcmV0"
        val refusal =
            parseVoiceDictationV2PermitRefusal(
                HomeNetworkResponse(
                    code = 400,
                    bodyText = """{"code":"invalid_request","error":"Rejected resumeToken=$secret for $secret"}""",
                ),
            )
        val msg = refusal.serverMessage.orEmpty()
        assertFalse(secret in msg, "resumeToken leaked in refusal message: $msg")
        assertFalse("hrt1." in msg, "hrt1 prefix leaked in refusal message: $msg")
    }

    @Test
    fun traceAttrsEmitAll7ResumeFieldsAndContentSafetyDropsResumeTokenKeys() {
        for (outcome in DictationResumeOutcome.entries) {
            val summary =
                VoiceDictationSessionSummary(
                    mode = VoiceDictationSessionMode.Tap,
                    stoppedBy = VoiceDictationStopReason.Button,
                    durationMs = 5_000L,
                    utterances = 1,
                    finalsCount = 1,
                    stopAfterFinalMs = 100L,
                    stopAfterLastPartialMs = 100L,
                    maxMidSentenceGapMs = null,
                    maxGapBetweenFinalsMs = null,
                    preReadyChunksQueued = 1,
                    preReadyChunksSent = 1,
                    micStartMs = 50L,
                    connectMs = 200L,
                    firstPartialMs = 400L,
                    finishingMs = 300L,
                    streamUrlSource = "direct",
                    errorCode = null,
                    resumes = 2,
                    resumeAttempts = 3,
                    resumeReplayedMs = 1_450L,
                    resumeGapMsTotal = 980L,
                    resumeGapMsMax = 610L,
                    resumeBufferPeakMs = 5_200L,
                    resumeOutcome = outcome,
                )
            val attrs = voiceDictationSessionTraceAttrs(summary)
            assertEquals(2, attrs["resumes"]?.jsonPrimitive?.int)
            assertEquals(3, attrs["resume_attempts"]?.jsonPrimitive?.int)
            assertEquals(1_450L, attrs["resume_replayed_ms"]?.jsonPrimitive?.long)
            assertEquals(980L, attrs["resume_gap_ms_total"]?.jsonPrimitive?.long)
            assertEquals(610L, attrs["resume_gap_ms_max"]?.jsonPrimitive?.long)
            assertEquals(5_200L, attrs["resume_buffer_peak_ms"]?.jsonPrimitive?.long)
            assertEquals(outcome.wire, attrs["resume_outcome"]?.jsonPrimitive?.content)
        }

        // Negative values clamp to 0.
        val clamped =
            voiceDictationSessionTraceAttrs(
                VoiceDictationSessionSummary(
                    mode = VoiceDictationSessionMode.Tap,
                    stoppedBy = VoiceDictationStopReason.Button,
                    durationMs = 100L,
                    utterances = 0,
                    finalsCount = 0,
                    stopAfterFinalMs = null,
                    stopAfterLastPartialMs = null,
                    maxMidSentenceGapMs = null,
                    maxGapBetweenFinalsMs = null,
                    preReadyChunksQueued = 0,
                    preReadyChunksSent = 0,
                    micStartMs = null,
                    connectMs = null,
                    firstPartialMs = null,
                    finishingMs = null,
                    streamUrlSource = null,
                    errorCode = null,
                    resumes = -1,
                    resumeAttempts = -2,
                    resumeReplayedMs = -3L,
                    resumeGapMsTotal = -4L,
                    resumeGapMsMax = -5L,
                    resumeBufferPeakMs = -6L,
                    resumeOutcome = null,
                ),
            )
        assertEquals(0, clamped["resumes"]?.jsonPrimitive?.int)
        assertEquals(0, clamped["resume_attempts"]?.jsonPrimitive?.int)
        assertEquals(0L, clamped["resume_replayed_ms"]?.jsonPrimitive?.long)
        assertEquals(0L, clamped["resume_gap_ms_total"]?.jsonPrimitive?.long)
        assertEquals(0L, clamped["resume_gap_ms_max"]?.jsonPrimitive?.long)
        assertEquals(0L, clamped["resume_buffer_peak_ms"]?.jsonPrimitive?.long)
        assertNull(clamped["resume_outcome"])

        // Content safety strips resume_token and resumeToken (including nested objects).
        val dirty =
            buildJsonObject {
                put("resume_token", "hrt1.k1.secret1.sig")
                put("resumeToken", "hrt1.k1.secret2.sig")
                put(
                    "nested",
                    buildJsonObject {
                        put("resumeToken", "hrt1.k1.secret3.sig")
                        put("ok", "kept")
                    },
                )
            }
        val clean = sanitizeRaftClientTraceAttrs(dirty)
        assertFalse("resume_token" in clean)
        assertFalse("resumeToken" in clean)
        assertFalse("hrt1." in clean.toString())
        assertEquals("kept", clean["nested"]?.jsonObject?.get("ok")?.jsonPrimitive?.content)
    }

    @Test
    fun bannerPriorityEnforcesExactOrderErrorFallbackReconnectingDurationInfoLowQuotaAutoLearn() {
        // Priority order: error > fallbackNotice > reconnecting > durationWarning > infoNotice > lowQuota > autoLearn.
        assertEquals(
            ThreadVoiceDictationBannerKind.Error,
            resolveThreadVoiceDictationBannerKind(
                hasError = true,
                hasFallbackNotice = true,
                reconnecting = true,
                hasDurationWarning = true,
                hasInfoNotice = true,
                showLowQuota = true,
                showAutoLearn = true,
            ),
        )
        assertEquals(
            ThreadVoiceDictationBannerKind.FallbackNotice,
            resolveThreadVoiceDictationBannerKind(
                hasError = false,
                hasFallbackNotice = true,
                reconnecting = true,
                hasDurationWarning = true,
                hasInfoNotice = true,
                showLowQuota = true,
                showAutoLearn = true,
            ),
        )
        assertEquals(
            ThreadVoiceDictationBannerKind.Reconnecting,
            resolveThreadVoiceDictationBannerKind(
                hasError = false,
                hasFallbackNotice = false,
                reconnecting = true,
                hasDurationWarning = true,
                hasInfoNotice = true,
                showLowQuota = true,
                showAutoLearn = true,
            ),
        )
        assertEquals(
            ThreadVoiceDictationBannerKind.DurationWarning,
            resolveThreadVoiceDictationBannerKind(
                hasError = false,
                hasFallbackNotice = false,
                reconnecting = false,
                hasDurationWarning = true,
                hasInfoNotice = true,
                showLowQuota = true,
                showAutoLearn = true,
            ),
        )
        assertEquals(
            ThreadVoiceDictationBannerKind.InfoNotice,
            resolveThreadVoiceDictationBannerKind(
                hasError = false,
                hasFallbackNotice = false,
                reconnecting = false,
                hasDurationWarning = false,
                hasInfoNotice = true,
                showLowQuota = true,
                showAutoLearn = true,
            ),
        )
        assertEquals(
            ThreadVoiceDictationBannerKind.LowQuota,
            resolveThreadVoiceDictationBannerKind(
                hasError = false,
                hasFallbackNotice = false,
                reconnecting = false,
                hasDurationWarning = false,
                hasInfoNotice = false,
                showLowQuota = true,
                showAutoLearn = true,
            ),
        )
        assertEquals(
            ThreadVoiceDictationBannerKind.AutoLearn,
            resolveThreadVoiceDictationBannerKind(
                hasError = false,
                hasFallbackNotice = false,
                reconnecting = false,
                hasDurationWarning = false,
                hasInfoNotice = false,
                showLowQuota = false,
                showAutoLearn = true,
            ),
        )
        assertNull(
            resolveThreadVoiceDictationBannerKind(
                hasError = false,
                hasFallbackNotice = false,
                reconnecting = false,
                hasDurationWarning = false,
                hasInfoNotice = false,
                showLowQuota = false,
                showAutoLearn = false,
            ),
        )

        // Dictionary autoLearn banner is suppressed when reconnecting or durationWarning is active.
        assertFalse(
            voiceDictationDictionaryNoticeVisible(
                hasNotice = true,
                learningOn = true,
                canShowSurface = true,
                hasError = false,
                fallbackActive = false,
                showLowQuota = false,
                reconnecting = true,
            ),
        )
        assertFalse(
            voiceDictationDictionaryNoticeVisible(
                hasNotice = true,
                learningOn = true,
                canShowSurface = true,
                hasError = false,
                fallbackActive = false,
                showLowQuota = false,
                hasDurationWarning = true,
            ),
        )
        assertTrue(
            voiceDictationDictionaryNoticeVisible(
                hasNotice = true,
                learningOn = true,
                canShowSurface = true,
                hasError = false,
                fallbackActive = false,
                showLowQuota = false,
                reconnecting = false,
                hasDurationWarning = false,
            ),
        )
    }

    @Test
    fun controllerExposesReconnectingStateAndHandsOffHeadersOnStopWhileReconnecting() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.ctrlSig0"
        val receivedResumeTokens = mutableListOf<String?>()
        val uploadedHeaders = mutableListOf<List<Pair<String, String>>>()
        val summaries = mutableListOf<VoiceDictationSessionSummary>()
        val connections = mutableListOf<Channel<DictationSocketEvent>>()
        val sentStartFrames = mutableListOf<String>()

        var pcmHandler: ((ByteArray) -> Unit)? = null
        val recorder =
            object : RaftVoiceDictationAudioRecorder {
                override fun hasRecordAudioPermission(): Boolean = true

                override suspend fun start(
                    onPcmChunk: (ByteArray) -> Unit,
                    onAudioLevel: (Float) -> Unit,
                ): VoiceDictationAudioStartResult {
                    pcmHandler = onPcmChunk
                    return VoiceDictationAudioStartResult.Started
                }

                override suspend fun stop() {
                    pcmHandler = null
                }
            }

        val permitApi =
            object : VoiceDictationV2PermitApi {
                override suspend fun requestPermit(
                    serverId: String,
                    language: String?,
                    channelId: String?,
                ): VoiceDictationV2PermitOutcome =
                    requestPermit(serverId, language, channelId, null, null, null, null)

                override suspend fun requestPermit(
                    serverId: String,
                    language: String?,
                    channelId: String?,
                    draftBefore: String?,
                    draftAfter: String?,
                    contactHints: List<String>?,
                    resumeToken: String?,
                ): VoiceDictationV2PermitOutcome {
                    receivedResumeTokens += resumeToken
                    return VoiceDictationV2PermitOutcome.Issued(
                        VoiceDictationV2Permit(
                            permit = "hv2.k1.ws.sig",
                            url = "wss://live.example.test/v1/stream",
                            expiresAtIso = "2027-01-01T00:00:00Z",
                            expiresAtEpochMs = 2_000_000_000L,
                            maxDurationSeconds = 600,
                            quota = VoiceDictationV2Quota(0, 3600, 3600, "2027-01-02T00:00:00Z"),
                            sessionId = "QmMIzPaI9yt4VZXTZXb_2Q",
                            clientPolicy =
                                resolveVoiceDictationClientPolicy(
                                    dto = null,
                                    hasFallbackUrl = false,
                                    streamResume = true,
                                ).copy(httpFallback = true),
                        ),
                    )
                }

                override suspend fun requestHttpFallbackPermit(
                    serverId: String,
                    language: String?,
                    channelId: String?,
                    supersedesSessionId: String?,
                ): VoiceDictationV2PermitOutcome =
                    VoiceDictationV2PermitOutcome.Issued(
                        VoiceDictationV2Permit(
                            permit = "hv2.k1.http.sig",
                            url = "https://live.example.test/v1/dictate",
                            expiresAtIso = "2027-01-01T00:00:00Z",
                            expiresAtEpochMs = 2_000_000_000L,
                            maxDurationSeconds = 600,
                            quota = VoiceDictationV2Quota(0, 3600, 3600, "2027-01-02T00:00:00Z"),
                            clientPolicy = resolveVoiceDictationClientPolicy(dto = null).copy(httpFallback = true),
                        ),
                    )
            }

        val connector =
            object : VoiceDictationV2StreamConnector {
                override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection {
                    val ch = Channel<DictationSocketEvent>(Channel.UNLIMITED)
                    connections += ch
                    return object : VoiceDictationV2StreamConnection {
                        override val events: Flow<VoiceDictationV2StreamEvent> = emptyFlow()
                        override val rawSocketEvents: Flow<DictationSocketEvent> = ch.receiveAsFlow()

                        override suspend fun sendStart(sampleRateHz: Int, mode: VoiceDictationSessionMode): Boolean = true

                        override suspend fun sendRawStart(frameJson: String): Boolean {
                            sentStartFrames += frameJson
                            return true
                        }

                        override suspend fun sendAudio(pcm16LeMonoBytes: ByteArray): Boolean = true

                        override suspend fun sendStop(): Boolean = true

                        override suspend fun close(code: Int, reason: String) {
                            ch.close()
                        }
                    }
                }
            }

        val httpUploader =
            VoiceDictationHttpUploader { _, _, request ->
                uploadedHeaders += request.headers
                VoiceDictationHttpUploadResponse(
                    statusCode = 200,
                    bodyText = """{"text":"fallback hello","duration_ms":200,"refined":false,"session_id":"http_sess_00000009"}""",
                )
            }

        val controller =
            VoiceDictationV2Controller(
                permitApi = permitApi,
                streamConnector = connector,
                scope = backgroundScope,
                audioRecorderProvider = { recorder },
                stopPostRollMs = 0L,
                httpUploader = httpUploader,
                httpFallbackGateCache =
                    VoiceDictationHttpFallbackGateCache().apply {
                        record("srv-1", httpFallback = true, opusAllowed = false, nowMs = testScheduler.currentTime)
                    },
                encoderDispatcher = null,
                onDiagnosticLog = { _, _ -> },
                reusablePool = null,
                nowMillis = { testScheduler.currentTime },
                onSessionTelemetry = { _, summary -> summaries += summary },
            )

        var lastComposerText = ""
        controller.start(serverId = "srv-1") { update -> lastComposerText = update.composerText }
        runCurrent()
        connections[0].trySend(
            DictationSocketEvent.Text("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}"""),
        )
        runCurrent()
        pcmHandler?.invoke(ByteArray(3_200) { 1 })
        runCurrent()

        // Drop WS -> controller enters reconnecting and sends resumeToken on fresh permit + start frame.
        connections[0].trySend(DictationSocketEvent.Closed(code = 1006, unexpected = true))
        connections[0].close()
        runCurrent()

        assertTrue(controller.state.value.reconnecting)
        assertEquals(listOf(null, rt0), receivedResumeTokens)
        assertEquals(1, sentStartFrames.size)
        assertTrue(""""resume"""" in sentStartFrames[0])

        // Stop while reconnecting -> clears reconnecting, uploads via HTTP fallback with all 3 headers!
        controller.stop(VoiceDictationStopReason.Button)
        runCurrent()

        assertFalse(controller.state.value.reconnecting)
        assertEquals("fallback hello", lastComposerText)
        assertEquals(1, uploadedHeaders.size)
        val headerMap = uploadedHeaders[0].toMap()
        assertEquals("QmMIzPaI9yt4VZXTZXb_2Q", headerMap[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertEquals(rt0, headerMap[VOICE_DICTATION_HTTP_HEADER_RESUME_TOKEN])
        assertEquals("1", headerMap[VOICE_DICTATION_HTTP_HEADER_RESUME_ATTEMPTS])
        val lastSummary = assertNotNull(summaries.lastOrNull())
        assertEquals(DictationResumeOutcome.UserStopped, lastSummary.resumeOutcome)
    }

    @Test
    fun resumeStartNeverFallsBackToPlainStartWhenSendRawStartFails() = runTest {
        val rt0 = "hrt1.k1.eyJzZWciOjAsIndtIjowfQ.noPlainStart"
        val rt1 = "hrt1.k1.eyJzZWciOjEsIndtIjowfQ.noPlainStart1"
        val connections = mutableListOf<Channel<DictationSocketEvent>>()
        val summaries = mutableListOf<VoiceDictationSessionSummary>()
        var seg0PlainStartCalls = 0
        var resumeSocketPlainStartCalls = 0
        var resumeSocketRawStartCalls = 0
        var resumeSocketAudioCalls = 0
        val resumeRawStartFrames = mutableListOf<String>()
        var pcmHandler: ((ByteArray) -> Unit)? = null
        val recorder =
            object : RaftVoiceDictationAudioRecorder {
                override fun hasRecordAudioPermission(): Boolean = true

                override suspend fun start(
                    onPcmChunk: (ByteArray) -> Unit,
                    onAudioLevel: (Float) -> Unit,
                ): VoiceDictationAudioStartResult {
                    pcmHandler = onPcmChunk
                    return VoiceDictationAudioStartResult.Started
                }

                override suspend fun stop() {
                    pcmHandler = null
                }
            }
        val permitApi =
            object : VoiceDictationV2PermitApi {
                override suspend fun requestPermit(
                    serverId: String,
                    language: String?,
                    channelId: String?,
                ): VoiceDictationV2PermitOutcome =
                    requestPermit(serverId, language, channelId, null, null, null, null)

                override suspend fun requestPermit(
                    serverId: String,
                    language: String?,
                    channelId: String?,
                    draftBefore: String?,
                    draftAfter: String?,
                    contactHints: List<String>?,
                    resumeToken: String?,
                ): VoiceDictationV2PermitOutcome =
                    VoiceDictationV2PermitOutcome.Issued(
                        VoiceDictationV2Permit(
                            permit = "hv2.k1.ws.sig",
                            url = "wss://live.example.test/v1/stream",
                            expiresAtIso = "2027-01-01T00:00:00Z",
                            expiresAtEpochMs = 2_000_000_000L,
                            maxDurationSeconds = 600,
                            quota = VoiceDictationV2Quota(0, 3600, 3600, "2027-01-02T00:00:00Z"),
                            sessionId = "QmMIzPaI9yt4VZXTZXb_2Q",
                            clientPolicy =
                                resolveVoiceDictationClientPolicy(
                                    dto = null,
                                    hasFallbackUrl = false,
                                    streamResume = true,
                                ).copy(httpFallback = false),
                        ),
                    )
            }
        val connector =
            object : VoiceDictationV2StreamConnector {
                override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection {
                    val idx = connections.size
                    val ch = Channel<DictationSocketEvent>(Channel.UNLIMITED)
                    connections += ch
                    return object : VoiceDictationV2StreamConnection {
                        override val events: Flow<VoiceDictationV2StreamEvent> = emptyFlow()
                        override val rawSocketEvents: Flow<DictationSocketEvent> = ch.receiveAsFlow()

                        override suspend fun sendStart(sampleRateHz: Int, mode: VoiceDictationSessionMode): Boolean {
                            if (idx == 0) {
                                seg0PlainStartCalls += 1
                            } else {
                                resumeSocketPlainStartCalls += 1
                            }
                            return true
                        }

                        override suspend fun sendRawStart(frameJson: String): Boolean {
                            if (idx > 0) {
                                resumeSocketRawStartCalls += 1
                                // First resume attempt fails sendRawStart; must NOT fall through to plain sendStart.
                                if (idx == 1) return false
                                resumeRawStartFrames += frameJson
                                return true
                            }
                            return true
                        }

                        override suspend fun sendAudio(pcm16LeMonoBytes: ByteArray): Boolean {
                            if (idx == 1) resumeSocketAudioCalls += 1
                            return true
                        }

                        override suspend fun sendStop(): Boolean = true

                        override suspend fun close(code: Int, reason: String) {
                            ch.close()
                        }
                    }
                }
            }
        val controller =
            VoiceDictationV2Controller(
                permitApi = permitApi,
                streamConnector = connector,
                scope = backgroundScope,
                audioRecorderProvider = { recorder },
                stopPostRollMs = 0L,
                httpUploader = null,
                encoderDispatcher = null,
                onDiagnosticLog = { _, _ -> },
                reusablePool = null,
                nowMillis = { testScheduler.currentTime },
                onSessionTelemetry = { _, summary -> summaries += summary },
            )

        controller.start(serverId = "srv-1") { }
        runCurrent()
        assertEquals(1, seg0PlainStartCalls, "plain start on initial segment 0 still uses sendStart")
        connections[0].trySend(
            DictationSocketEvent.Text("""{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","wm_ms":0,"rt":"$rt0"}"""),
        )
        runCurrent()
        pcmHandler?.invoke(ByteArray(3_200) { 1 })
        runCurrent()

        // Drop WS -> attempt 1 calls sendRawStart which returns false; must NOT call sendStart or sendAudio.
        connections[0].trySend(DictationSocketEvent.Closed(code = 1006, unexpected = true))
        connections[0].close()
        runCurrent()

        assertEquals(1, resumeSocketRawStartCalls)
        assertEquals(0, resumeSocketPlainStartCalls, "failed resume sendRawStart must never fall back to plain sendStart")
        assertEquals(0, resumeSocketAudioCalls, "no audio may be sent on a failed resume socket")
        assertTrue(controller.state.value.reconnecting, "failed resume attempt must retry cleanly within resume loop")

        // After backoff (250 ms ± 20%, <= 300 ms), attempt 2 connects and succeeds via sendRawStart.
        advanceTimeBy(350L)
        runCurrent()
        assertEquals(2, resumeSocketRawStartCalls)
        assertEquals(0, resumeSocketPlainStartCalls)
        assertEquals(1, resumeRawStartFrames.size)
        assertTrue(""""resume"""" in resumeRawStartFrames[0])

        connections[2].trySend(
            DictationSocketEvent.Text(
                """{"deck":"ready","session_id":"QmMIzPaI9yt4VZXTZXb_2Q","seg":1,"lease":"QmMIzPaI9yt4VZXTZXb_2Q.r1","wm_ms":0,"rt":"$rt1"}""",
            ),
        )
        runCurrent()
        assertFalse(controller.state.value.reconnecting)

        advanceTimeBy(300L)
        controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        assertTrue(controller.state.value.isFinishing, "resumed drain must stay finishing until done")
        connections[2].trySend(
            DictationSocketEvent.Text("""{"deck":"text","text":"First resumed.","stable_len":14,"refined":true}"""),
        )
        runCurrent()
        assertNull(controller.state.value.provisionalRange)
        assertTrue(controller.state.value.isFinishing, "settled resumed replay snapshot must not exit finishing before done")
        connections[2].trySend(
            DictationSocketEvent.Text("""{"deck":"text","text":"First resumed. Second resumed.","stable_len":30,"refined":true}"""),
        )
        runCurrent()
        assertNull(controller.state.value.provisionalRange)
        assertTrue(controller.state.value.isFinishing)
        connections[2].trySend(DictationSocketEvent.Text("""{"deck":"done"}"""))
        runCurrent()
        assertFalse(controller.state.value.isFinishing)

        val summary = assertNotNull(summaries.singleOrNull())
        assertEquals(1, summary.resumes)
        assertEquals(2, summary.resumeAttempts)
        assertEquals(DictationResumeOutcome.Resumed, summary.resumeOutcome)
    }
}
