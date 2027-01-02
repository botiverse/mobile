package build.raft.app.data

import build.raft.app.data.generated.VoiceDictationClientPolicyDto
import build.raft.app.data.generated.VoiceDictationPermitModeDto
import build.raft.realtime.socket.RaftWebSocketFrame
import build.raft.realtime.socket.RaftWebSocketSession
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Weak-network whole-utterance HTTP fallback (`#wg-live:#42`, slock #17767, raft-deck #2722). */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceDictationHttpFallbackTest {
    // ---------------------------------------------------------------------
    // Framing
    // ---------------------------------------------------------------------

    @Test
    fun opusFramesAreU16BigEndianLengthPrefixedAndRejectOversizedPackets() {
        val small = byteArrayOf(1, 2, 3)
        val big = ByteArray(300) { (it % 7).toByte() }
        val packed = assertNotNull(packVoiceDictationOpusFrames(listOf(small, big)))
        assertEquals(2 + 3 + 2 + 300, packed.size)
        assertContentEquals(byteArrayOf(0x00, 0x03, 1, 2, 3), packed.copyOfRange(0, 5))
        // 300 = 0x012C, big-endian.
        assertEquals(0x01.toByte(), packed[5])
        assertEquals(0x2C.toByte(), packed[6])
        assertContentEquals(big, packed.copyOfRange(7, packed.size))

        assertNull(packVoiceDictationOpusFrames(emptyList()))
        assertNull(packVoiceDictationOpusFrames(listOf(ByteArray(0))))
        assertNull(packVoiceDictationOpusFrames(listOf(ByteArray(VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES + 1))))
        assertNotNull(packVoiceDictationOpusFrames(listOf(ByteArray(VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES))))
    }

    @Test
    fun opusRetentionBuildsFramedBodyWithoutSampleRateHeader() {
        val retained = VoiceDictationRetainedAudio(VoiceDictationRetainedAudioFormat.Opus, inputSampleRateHz = 16_000)
        assertTrue(retained.appendPcm(ByteArray(3_200)))
        assertTrue(retained.appendOpusPackets(listOf(byteArrayOf(9, 9), byteArrayOf(8))))
        val request = assertNotNull(retained.buildRequest(VoiceDictationFallbackReason.StopTimeout, supersedesSessionId = "ws_session_jti_0001"))
        assertEquals(VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES, request.contentType)
        assertContentEquals(byteArrayOf(0, 2, 9, 9, 0, 1, 8), request.body)
        assertEquals(
            listOf(
                VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON to "stop_timeout",
                VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION to "ws_session_jti_0001",
            ),
            request.headers,
        )
        assertEquals(100L, retained.bufferedMs)
        // A packet the endpoint would refuse makes the segment unusable instead of silently cutting it.
        assertFalse(retained.appendOpusPackets(listOf(ByteArray(VOICE_DICTATION_HTTP_OPUS_MAX_PACKET_BYTES + 1))))
        assertTrue(retained.failed)
        assertNull(retained.buildRequest(VoiceDictationFallbackReason.StopTimeout, supersedesSessionId = null))
    }

    // ---------------------------------------------------------------------
    // Header selection per reason
    // ---------------------------------------------------------------------

    @Test
    fun supersedesHeaderOnlyForEstablishedWebSocketSessions() {
        val ws = "abcdefghijklmnopqrstuv"
        assertEquals(ws, voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, ws))
        assertEquals(ws, voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.StopTimeout, VoiceDictationFallbackReason.StopTimeout, ws))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.ConnectFailed, VoiceDictationFallbackReason.ConnectFailed, ws))
        // A manual retry follows the original failure.
        assertEquals(ws, voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.ManualRetry, VoiceDictationFallbackReason.MidStreamDrop, ws))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.ManualRetry, VoiceDictationFallbackReason.ConnectFailed, ws))
        // No id, blank id, or an id that cannot be a header value: no header.
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, null))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, "  "))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, "a\nb"))
        assertNull(voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, "short_id"))
        assertEquals(ws, voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, "  $ws  "))
    }

    @Test
    fun headersCarryReasonAndSampleRateOnlyForPcm() {
        assertEquals(
            listOf(
                VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON to "connect_failed",
                VOICE_DICTATION_HTTP_HEADER_SAMPLE_RATE to "16000",
            ),
            buildVoiceDictationHttpFallbackHeaders(VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM, VoiceDictationFallbackReason.ConnectFailed, null, 16_000),
        )
        assertEquals(
            listOf(
                VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON to "manual_retry",
                VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION to "Qk3x9_aZ-0pL7mNcVb2wEe",
            ),
            buildVoiceDictationHttpFallbackHeaders(VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES, VoiceDictationFallbackReason.ManualRetry, "Qk3x9_aZ-0pL7mNcVb2wEe", 16_000),
        )
        // Only a well-formed session id (^[A-Za-z0-9_-]{16,32}$) is ever sent.
        for (malformed in listOf("s1", "short_id", "abcdefghijklmnop.q", "a".repeat(33))) {
            assertEquals(
                listOf(VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON to "manual_retry"),
                buildVoiceDictationHttpFallbackHeaders(VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES, VoiceDictationFallbackReason.ManualRetry, malformed, 16_000),
                malformed,
            )
        }
        assertEquals(
            listOf("connect_failed", "mid_stream_drop", "stop_timeout", "manual_retry"),
            VoiceDictationFallbackReason.entries.map { it.wire },
        )
    }

    // ---------------------------------------------------------------------
    // Gating
    // ---------------------------------------------------------------------

    @Test
    fun httpFallbackGateFailsClosedWhenMissingOrMalformed() {
        val json = Json { ignoreUnknownKeys = true }
        fun policyOf(raw: String) =
            resolveVoiceDictationClientPolicy(json.decodeFromString(VoiceDictationClientPolicyDto.serializer(), raw))
        assertTrue(policyOf("""{"httpFallback":true}""").httpFallback)
        assertFalse(policyOf("""{"httpFallback":false}""").httpFallback)
        assertFalse(policyOf("""{}""").httpFallback)
        assertFalse(policyOf("""{"httpFallback":"true"}""").httpFallback)
        assertFalse(policyOf("""{"httpFallback":1}""").httpFallback)
        assertFalse(resolveVoiceDictationClientPolicy(dto = null).httpFallback)

        val cache = VoiceDictationHttpFallbackGateCache()
        assertFalse(cache.lastKnown("srv", nowMs = 0L))
        cache.record("srv", httpFallback = true, opusAllowed = true, nowMs = 1_000L)
        assertTrue(cache.lastKnown("srv", nowMs = 1_000L))
        assertTrue(cache.lastKnownOpusAllowed("srv", nowMs = 1_000L))
        cache.recordDisabled("srv", nowMs = 2_000L)
        assertFalse(cache.lastKnown("srv", nowMs = 2_000L))
    }

    @Test
    fun rememberedGateIsTrustedForADayOnly() {
        val cache = VoiceDictationHttpFallbackGateCache()
        cache.record("srv", httpFallback = true, opusAllowed = true, nowMs = 1_000L)
        val freshUntil = 1_000L + VOICE_DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS
        assertEquals(86_400_000L, VOICE_DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS)
        // A dictation half an hour after the last one is still covered.
        assertTrue(cache.lastKnown("srv", nowMs = 1_000L + 30 * 60_000L))
        assertTrue(cache.lastKnown("srv", nowMs = freshUntil))
        assertTrue(cache.lastKnownOpusAllowed("srv", nowMs = freshUntil))
        // Older than 24 hours reads as off, like a missing policy.
        assertFalse(cache.lastKnown("srv", nowMs = freshUntil + 1L))
        assertFalse(cache.lastKnownOpusAllowed("srv", nowMs = freshUntil + 1L))
        // A clock that went backwards does not make an old value fresh.
        assertFalse(cache.lastKnown("srv", nowMs = 999L))
        // A new fetch refreshes it.
        cache.record("srv", httpFallback = true, opusAllowed = false, nowMs = freshUntil + 5L)
        assertTrue(cache.lastKnown("srv", nowMs = freshUntil + 5L))
    }

    @Test
    fun retentionQueueIsBoundedAndZeroesWhatIsStillQueued() {
        val queue = VoiceDictationRetentionPcmQueue(capacity = 2)
        val first = ByteArray(4) { 1 }
        val second = ByteArray(4) { 2 }
        val third = ByteArray(4) { 3 }
        assertTrue(queue.offer(first))
        assertTrue(queue.offer(second))
        // Full: refused, and the refused chunk is zeroed rather than kept.
        assertFalse(queue.offer(third))
        assertTrue(third.all { it == 0.toByte() })
        assertEquals(1.toByte(), first[0])
        queue.cancel()
        assertTrue(first.all { it == 0.toByte() })
        assertTrue(second.all { it == 0.toByte() })
        val late = ByteArray(4) { 4 }
        assertFalse(queue.offer(late))
        assertTrue(late.all { it == 0.toByte() })
        assertEquals(64, VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS)
    }

    @Test
    fun spanFollowsAnotherDictationsWriteOutsideItAndLatchesOnOverlap() {
        // Span A was "half" inserted after "Note: ".
        val a = VoiceDictationComposerSpan(baseText = "Note: ")
        assertEquals("Note: half", assertNotNull(a.applyText("half")).composerText)
        // A later dictation appends after it: A follows, and the echo is not a user edit.
        a.onOtherDictationWrote("Note: half more")
        a.onUserEditedComposer("Note: half more")
        assertFalse(a.ignoreSubsequentText)
        assertEquals("Note: whole thing more", assertNotNull(a.applyText("whole thing")).composerText)
        // A write before it shifts it.
        a.onOtherDictationWrote("Hi. Note: whole thing more")
        assertEquals("Hi. Note: done more", assertNotNull(a.applyText("done")).composerText)
        // A write that touches its own text counts as an edit.
        a.onOtherDictationWrote("Hi. Note: dXne more")
        assertTrue(a.ignoreSubsequentText)
        assertNull(a.applyText("late"))
    }

    /**
     * The permit URLs staging and production really issue (Raft server env + holt-live's permit route; see
     * :dictation-core DictationRealPermitShapesTest for the sources) still parse after the stricter URL checks.
     */
    @Test
    fun realStagingAndProductionPermitShapesParse() {
        fun permitJson(url: String, fallbackUrl: String?): String {
            val fallback = if (fallbackUrl != null) ",\"fallbackUrl\":\"$fallbackUrl\"" else ""
            return """
            {"permit":"hv2.k1.eyJ2IjoyfQ.4mQe1y7Zp0Vn-_kXb2Hc9sLrT6uJwA3f","url":"$url","expiresAt":"2026-11-26T20:01:00.000Z",
             "maxDurationSeconds":600,"quota":{"usedSeconds":1,"limitSeconds":7200,"remainingSeconds":7199,"resetsAt":"2026-11-27T00:00:00.000Z"},
             "sessionId":"Qk3x9_aZ-0pL7mNcVb2wEe","traceId":"0123456789abcdef0123456789abcdef","streamUrlSource":"direct"$fallback}
            """.trimIndent()
        }
        val wsShapes =
            listOf(
                "wss://live.holt.botiverse.build/v1/stream" to null, // production direct
                "wss://live-accel.holt.botiverse.build/v1/stream" to "wss://live.holt.botiverse.build/v1/stream", // production accel
                "wss://live-hk-a.botiverse.build/v1/stream" to null, // production HK edge
                "wss://live-dev.holt.botiverse.build/v1/stream" to null, // staging
            )
        for ((url, fallbackUrl) in wsShapes) {
            val permit = assertNotNull(parseVoiceDictationV2Permit(permitJson(url, fallbackUrl)), url)
            assertEquals(url, permit.url)
            assertEquals(fallbackUrl, permit.fallbackUrl)
            assertEquals("Qk3x9_aZ-0pL7mNcVb2wEe", permit.sessionId)
        }
        val httpShapes =
            listOf(
                "https://live.holt.botiverse.build/v1/dictate" to null,
                "https://live-accel.holt.botiverse.build/v1/dictate" to "https://live.holt.botiverse.build/v1/dictate",
                "https://live-hk-a.botiverse.build/v1/dictate" to null,
                "https://live-dev.holt.botiverse.build/v1/dictate" to null,
            )
        for ((url, fallbackUrl) in httpShapes) {
            val permit = assertNotNull(parseVoiceDictationV2Permit(permitJson(url, fallbackUrl), mode = VoiceDictationPermitModeDto.Http), url)
            assertEquals(url, permit.url)
            assertEquals(fallbackUrl, permit.fallbackUrl)
        }
        // The WebSocket session id of a real permit is what an upload sends as X-Holt-Supersedes-Session.
        assertEquals(
            "Qk3x9_aZ-0pL7mNcVb2wEe",
            voiceDictationHttpFallbackSupersedesSession(VoiceDictationFallbackReason.MidStreamDrop, VoiceDictationFallbackReason.MidStreamDrop, "Qk3x9_aZ-0pL7mNcVb2wEe"),
        )
    }

    @Test
    fun httpPermitRequestBodyIncludesValidSupersedesSessionIdAndOmitsInvalidOrWs() {
        val validSession = "ws_session_jti_12345678"
        val withSupersedes =
            Json.parseToJsonElement(
                buildVoiceDictationV2PermitRequestBody(
                    language = "zh-CN",
                    mode = VoiceDictationPermitModeDto.Http,
                    supersedesSessionId = "  $validSession  ",
                ),
            ).jsonObject
        assertEquals("http", withSupersedes["mode"]?.jsonPrimitive?.content)
        assertEquals(validSession, withSupersedes["supersedesSessionId"]?.jsonPrimitive?.content)

        // Omitted for malformed session ID, null, or WS mode.
        val malformed =
            Json.parseToJsonElement(
                buildVoiceDictationV2PermitRequestBody(
                    mode = VoiceDictationPermitModeDto.Http,
                    supersedesSessionId = "short_id",
                ),
            ).jsonObject
        assertNull(malformed["supersedesSessionId"])

        val wsMode =
            Json.parseToJsonElement(
                buildVoiceDictationV2PermitRequestBody(
                    mode = VoiceDictationPermitModeDto.Ws,
                    supersedesSessionId = validSession,
                ),
            ).jsonObject
        assertNull(wsMode["supersedesSessionId"])

        // D7: Raft allowlist accepts supported languages and drops unsupported 3-letter tags like yue-HK.
        assertEquals("zh", normalizeVoiceDictationLanguage("zh-Hans-CN"))
        assertNull(normalizeVoiceDictationLanguage("yue-HK"))
    }

    @Test
    fun controllerForwardsSupersedesSessionIdAndEnforcesRaftLanguageAllowlist() = runTest {
        // Case 1: Mid-stream drop with unsupported language ("yue-HK") -> D7 allowlist drops language to null,
        // and HTTP permit mint receives the interrupted WS session's supersedesSessionId.
        val h1 = Harness(this)
        h1.controller.start(serverId = "srv-1", language = "yue-HK", onComposerUpdate = {})
        runCurrent()
        h1.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h1.recorder.emitChunk(ByteArray(3_200) { 1 })
        h1.ws.closeFromServer()
        runCurrent()
        h1.controller.stop()
        runCurrent()
        assertEquals(listOf<String?>(null), h1.permitApi.wsLanguages)
        assertEquals(listOf<String?>(null), h1.permitApi.httpLanguages)
        assertEquals(listOf<String?>("ws-session-jti-0001"), h1.permitApi.httpSupersedesSessionIds)

        // Case 2: Connect failure with supported language ("en-US") -> language preserved and
        // supersedesSessionId omitted on HTTP permit mint (no established WS session).
        val gate2 = VoiceDictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        val h2 =
            Harness(
                this,
                gateCache = gate2,
                wsPermit = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error")),
            )
        h2.controller.start(serverId = "srv-1", language = "en-US", onComposerUpdate = {})
        runCurrent()
        h2.recorder.emitChunk(ByteArray(3_200) { 2 })
        h2.controller.stop()
        runCurrent()
        assertEquals(listOf<String?>("en-US"), h2.permitApi.wsLanguages)
        assertEquals(listOf<String?>("en-US"), h2.permitApi.httpLanguages)
        assertEquals(listOf<String?>(null), h2.permitApi.httpSupersedesSessionIds)
    }

    @Test
    fun raftPermitApiRetriesWithoutSupersedesSessionIdOnOlderServer400() = runTest {
        val sentBodies = mutableListOf<String>()
        val validPermitJson =
            """
            {"permit":"hv2.k1.http.sig","url":"https://live.holt.botiverse.build/v1/dictate",
             "expiresAt":"2026-11-26T20:01:00.000Z","maxDurationSeconds":600,
             "quota":{"usedSeconds":1,"limitSeconds":7200,"remainingSeconds":7199,"resetsAt":"2026-11-27T00:00:00.000Z"},
             "clientPolicy":{"httpFallback":true}}
            """.trimIndent()
        val fakeNetworkClient =
            object : RaftNetworkClient {
                override suspend fun request(
                    priority: DataRequestPriority,
                    path: String,
                    method: String,
                    query: List<Pair<String, String>>,
                    serverIdOverride: build.raft.app.model.ServerId?,
                    bodyText: String?,
                ): HomeNetworkResponse {
                    sentBodies += bodyText.orEmpty()
                    return if (sentBodies.size == 1) {
                        HomeNetworkResponse(code = 400, bodyText = """{"code":"invalid_request","error":"unknown key supersedesSessionId"}""")
                    } else {
                        HomeNetworkResponse(code = 201, bodyText = validPermitJson)
                    }
                }
            }
        val api = RaftVoiceDictationV2PermitApi(networkClient = fakeNetworkClient)
        val outcome =
            api.requestHttpFallbackPermit(
                serverId = "srv-1",
                language = "en-US",
                channelId = null,
                supersedesSessionId = "ws_session_jti_12345678",
            )
        assertIs<VoiceDictationV2PermitOutcome.Issued>(outcome)
        assertEquals(2, sentBodies.size)
        val firstObj = Json.parseToJsonElement(sentBodies[0]).jsonObject
        val secondObj = Json.parseToJsonElement(sentBodies[1]).jsonObject
        assertEquals("ws_session_jti_12345678", firstObj["supersedesSessionId"]?.jsonPrimitive?.content)
        assertNull(secondObj["supersedesSessionId"])
    }

    @Test
    fun httpPermitRequestAndParseUseModeHttpAndHttpsUrlOnly() {
        val body = buildVoiceDictationV2PermitRequestBody(language = "zh", mode = VoiceDictationPermitModeDto.Http)
        val obj = Json.parseToJsonElement(body).jsonObject
        assertEquals("http", obj["mode"]?.jsonPrimitive?.content)
        assertEquals("2", obj["v"]?.jsonPrimitive?.content)
        assertNull(Json.parseToJsonElement(buildVoiceDictationV2PermitRequestBody()).jsonObject["mode"])

        fun permitJson(url: String, fallbackUrl: String = "https://direct.example/v1/dictate") =
            """
            {"permit":"hv2.k1.p.s","url":"$url","expiresAt":"2026-11-26T20:01:00.000Z","maxDurationSeconds":180,
             "quota":{"usedSeconds":1,"limitSeconds":7200,"remainingSeconds":7199,"resetsAt":"2026-11-27T00:00:00.000Z"},
             "fallbackUrl":"$fallbackUrl","clientPolicy":{"httpFallback":true}}
            """.trimIndent()
        val http = assertNotNull(parseVoiceDictationV2Permit(permitJson("https://live.example/v1/dictate"), mode = VoiceDictationPermitModeDto.Http))
        assertEquals("https://live.example/v1/dictate", http.url)
        assertEquals("https://direct.example/v1/dictate", http.fallbackUrl)
        assertTrue(http.clientPolicy.httpFallback)
        val httpBadFallback =
            assertNotNull(
                parseVoiceDictationV2Permit(
                    permitJson("https://live.example/v1/dictate", fallbackUrl = "https://direct.example/v1/stream"),
                    mode = VoiceDictationPermitModeDto.Http,
                ),
            )
        assertNull(httpBadFallback.fallbackUrl)
        assertNull(parseVoiceDictationV2Permit(permitJson("wss://live.example/v1/stream"), mode = VoiceDictationPermitModeDto.Http))
        assertNull(parseVoiceDictationV2Permit(permitJson("https://live.example/v1/dictate")))
        assertFalse(isValidVoiceDictationHttpUrl("https://user:pw@live.example/v1/dictate"))
        assertFalse(isValidVoiceDictationHttpUrl("https://live.example/v1/dictate\n"))
        // D9: the path ends with /v1/dictate; no query, fragment, traversal or plaintext remote host.
        for (bad in listOf(
            "https://live.example/v1/dictate?permit=leak",
            "https://live.example/v1/dictate#f",
            "https://live.example/v1/stream",
            "https://live.example/a/../v1/dictate",
            "https://live.example/a/%2e%2e/v1/dictate",
            "http://live.example/v1/dictate",
            "http://localhost:8787/v1/dictate",
        )) {
            assertFalse(isValidVoiceDictationHttpUrl(bad), bad)
            assertNull(parseVoiceDictationV2Permit(permitJson(bad), mode = VoiceDictationPermitModeDto.Http), bad)
        }

        assertTrue(
            isVoiceDictationHttpFallbackDisabled(
                parseVoiceDictationV2PermitRefusal(
                    HomeNetworkResponse(
                        code = 404,
                        bodyText = """{"error":"off","code":"voice_dictation_http_fallback_disabled"}""",
                    ),
                ),
            ),
        )
    }

    // ---------------------------------------------------------------------
    // Retention caps and expiry
    // ---------------------------------------------------------------------

    @Test
    fun pcmRetentionCapsAtSixMibWireLimitAndReleaseZeroesTheAudio() {
        // D18 (Tenny §10): PCM16 retention follows the shared 6 MiB wire cap (6,291,456 bytes) with 2-byte
        // sample alignment while preserving graceful recording-cap retention of the captured prefix.
        val retained = VoiceDictationRetainedAudio(VoiceDictationRetainedAudioFormat.Pcm16, inputSampleRateHz = 16_000, ttlMs = 180_000L)
        val second = ByteArray(32_000) { 7 }
        val fullSeconds = VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES / second.size // 196
        val remainderBytes = VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES % second.size // 19,456
        repeat(fullSeconds) { assertTrue(retained.appendPcm(second)) }
        assertTrue(retained.appendPcm(ByteArray(remainderBytes) { 7 }))
        assertEquals(VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES, retained.keptByteCount)
        assertFalse(retained.appendPcm(ByteArray(2)))
        assertTrue(retained.capped)
        assertTrue(retained.uploadable)
        val request = assertNotNull(retained.buildRequest(VoiceDictationFallbackReason.ConnectFailed, supersedesSessionId = null))
        assertEquals(VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES, request.body.size)
        request.wipe()
        assertTrue(request.body.all { it == 0.toByte() })

        retained.release()
        assertTrue(retained.released)
        assertFalse(retained.uploadable)
        assertEquals(0, retained.keptByteCount)
        assertNull(retained.buildRequest(VoiceDictationFallbackReason.ConnectFailed, supersedesSessionId = null))
        assertFalse(retained.appendPcm(second))
    }

    @Test
    fun pcmRetentionAtHighRatesCapsAtTheWireLimit() {
        val retained = VoiceDictationRetainedAudio(VoiceDictationRetainedAudioFormat.Pcm16, inputSampleRateHz = 48_000)
        val chunk = ByteArray(96_000)
        var kept = 0
        while (retained.appendPcm(chunk)) kept += 1
        assertTrue(retained.capped)
        assertTrue(kept * chunk.size <= VOICE_DICTATION_HTTP_PCM_MAX_BODY_BYTES)
    }

    @Test
    fun retentionTtlStartsAtEndOfRecordingAndIsNeverExtended() {
        val retained = VoiceDictationRetainedAudio(VoiceDictationRetainedAudioFormat.Pcm16, inputSampleRateHz = 16_000, ttlMs = 180_000L)
        assertFalse(retained.isExpired(Long.MAX_VALUE - 1))
        retained.markEnded(1_000L)
        retained.markEnded(100_000L)
        assertEquals(181_000L, retained.expiresAtMs)
        assertFalse(retained.isExpired(180_999L))
        assertTrue(retained.isExpired(181_000L))
    }

    // ---------------------------------------------------------------------
    // Response classification
    // ---------------------------------------------------------------------

    @Test
    fun uploadAnswersAreClassified() {
        val ok =
            classifyVoiceDictationHttpUpload(
                VoiceDictationHttpUploadResponse(
                    200,
                    """{"text":"你好世界","raw_text":"你好 世界","duration_ms":14200,"refined":true,"session_id":"abcdefghijklmnopqrstuv"}""",
                ),
            )
        val transcript = assertIs<VoiceDictationHttpUploadOutcome.Ok>(ok).transcript
        assertEquals("你好世界", transcript.text)
        assertEquals("你好 世界", transcript.rawText)
        assertEquals(14_200L, transcript.durationMs)
        assertTrue(transcript.refined)

        fun err(status: Int, code: String) =
            classifyVoiceDictationHttpUpload(VoiceDictationHttpUploadResponse(status, """{"error":{"code":"$code","message":"x"}}"""))
        assertIs<VoiceDictationHttpUploadOutcome.TooLong>(err(413, "E_TOO_LARGE"))
        assertIs<VoiceDictationHttpUploadOutcome.TooLong>(err(400, "E_DURATION_EXCEEDED"))
        assertIs<VoiceDictationHttpUploadOutcome.QuotaExceeded>(err(429, "E_QUOTA"))
        assertIs<VoiceDictationHttpUploadOutcome.Retryable>(err(429, "E_BUSY"))
        assertTrue(assertIs<VoiceDictationHttpUploadOutcome.Retryable>(err(504, "E_TIMEOUT")).serverTimeout)
        assertFalse(assertIs<VoiceDictationHttpUploadOutcome.Retryable>(err(502, "E_UPSTREAM")).serverTimeout)
        assertIs<VoiceDictationHttpUploadOutcome.Rejected>(err(401, "E_PERMIT"))
        assertIs<VoiceDictationHttpUploadOutcome.Rejected>(err(400, "E_INVALID"))
        // A 200 without text is not a transcript.
        assertIs<VoiceDictationHttpUploadOutcome.Retryable>(
            classifyVoiceDictationHttpUpload(VoiceDictationHttpUploadResponse(200, """{"duration_ms":1}""")),
        )
    }

    @Test
    fun telemetryAttrsCarryFallbackFieldsOnlyWhenTheFallbackRan() {
        val base =
            VoiceDictationSessionMetrics(mode = VoiceDictationSessionMode.Hold, startedAtMs = 0L)
                .buildSummary(VoiceDictationStopReason.Button, finishingMs = 10L, errorCode = null, nowMs = 100L)
        val wsAttrs = voiceDictationSessionTraceAttrs(assertNotNull(base))
        assertEquals("ws", wsAttrs["transport"]?.jsonPrimitive?.content)
        assertNull(wsAttrs["fallback_reason"])
        assertNull(wsAttrs["fallback_result"])

        val fallback =
            base.copy(
                transport = VoiceDictationTransport.HttpFallback,
                fallbackReason = VoiceDictationFallbackReason.MidStreamDrop,
                fallbackAttempt = VoiceDictationFallbackAttempt.Auto,
                fallbackResult = VoiceDictationFallbackResult.DiscardedUserEdited,
                releaseToTextMs = 1_500L,
                bufferedMs = 42_000L,
            )
        val attrs = voiceDictationSessionTraceAttrs(fallback)
        assertEquals("http_fallback", attrs["transport"]?.jsonPrimitive?.content)
        assertEquals("mid_stream_drop", attrs["fallback_reason"]?.jsonPrimitive?.content)
        assertEquals("auto", attrs["fallback_attempt"]?.jsonPrimitive?.content)
        assertEquals("discarded_user_edited", attrs["fallback_result"]?.jsonPrimitive?.content)
        assertEquals("1500", attrs["release_to_text_ms"]?.jsonPrimitive?.content)
        assertEquals("42000", attrs["buffered_ms"]?.jsonPrimitive?.content)
    }

    // ---------------------------------------------------------------------
    // Controller: triggers, user-edited guard, retry entry expiry
    // ---------------------------------------------------------------------

    @Test
    fun midStreamDropKeepsRecordingAndUploadsTheWholeSegmentOnRelease() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", baseText = "Note: ", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 1 })
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"hello","stable_len":5}""")
        runCurrent()
        assertEquals("Note: hello", h.composer)

        // The WebSocket drops while the user is still talking: no forced stop.
        h.ws.closeFromServer()
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)
        assertNull(h.controller.state.value.error)
        assertEquals(0, h.recorder.stopCalls)
        h.recorder.emitChunk(ByteArray(3_200) { 2 })
        assertTrue(h.uploads.isEmpty())

        h.controller.stop()
        runCurrent()
        val upload = h.uploads.single()
        assertEquals("https://live.holt.botiverse.build/v1/dictate", upload.url)
        assertEquals("hv2.http.permit", upload.permit)
        assertEquals(VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM, upload.contentType)
        assertEquals("mid_stream_drop", upload.headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("ws-session-jti-0001", upload.headers[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertEquals("16000", upload.headers[VOICE_DICTATION_HTTP_HEADER_SAMPLE_RATE])
        assertEquals(6_400, upload.bodySize)
        assertTrue(h.controller.state.value.fallbackUploading)

        h.answer(200, """{"text":"hello world","duration_ms":400,"refined":true,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("Note: hello world", h.composer)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.fallbackRetry)
        val summary = h.summaries.single()
        assertEquals(VoiceDictationTransport.HttpFallback, summary.transport)
        assertEquals(VoiceDictationFallbackReason.MidStreamDrop, summary.fallbackReason)
        assertEquals(VoiceDictationFallbackAttempt.Auto, summary.fallbackAttempt)
        assertEquals(VoiceDictationFallbackResult.Ok, summary.fallbackResult)
        assertEquals(200L, summary.bufferedMs)
        assertNotNull(summary.releaseToTextMs)
    }

    @Test
    fun connectFailureUsesLastKnownGateAndSendsNoSupersedeHeader() = runTest {
        val gate = VoiceDictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        val h =
            Harness(
                this,
                gateCache = gate,
                wsPermit = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error")),
            )
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)
        h.controller.stop()
        runCurrent()
        val upload = h.uploads.single()
        assertEquals("connect_failed", upload.headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertNull(upload.headers[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        h.answer(200, """{"text":"hi","duration_ms":50,"refined":false,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("hi", h.composer)
    }

    @Test
    fun fallbackOffKeepsTheOldFailurePathAndNeverUploads() = runTest {
        val h = Harness(this, httpFallbackPolicy = false)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Idle, h.controller.state.value.phase)
        assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)
        assertTrue(h.uploads.isEmpty())
        assertEquals(0, h.permitApi.httpPermitCalls)
        assertEquals(VoiceDictationTransport.Ws, h.summaries.single().transport)
    }

    @Test
    fun stopTimeoutUploadsTheWholeSegment() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200))
        runCurrent()
        h.controller.stop()
        runCurrent()
        assertTrue(h.uploads.isEmpty())
        advanceTimeBy(VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS + 1L)
        runCurrent()
        val upload = h.uploads.single()
        assertEquals("stop_timeout", upload.headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("ws-session-jti-0001", upload.headers[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        assertEquals(VOICE_DICTATION_CLOSE_REASON_FALLBACK, h.ws.lastCloseReason)
    }

    @Test
    fun lateAnswerNeverOverwritesAUserEditedDraft() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"half","stable_len":4}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        runCurrent()
        assertEquals(1, h.uploads.size)
        h.controller.onUserEditedComposer("half, and my own words")
        h.answer(200, """{"text":"the whole utterance","duration_ms":900,"refined":true,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("half", h.composer)
        assertEquals(VoiceDictationFallbackResult.DiscardedUserEdited, h.summaries.single().fallbackResult)
    }

    @Test
    fun failedAutoUploadShowsRetryEntryThatExpiresWithoutExtension() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"partial","stable_len":7}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        val releasedAt = testScheduler.currentTime
        h.controller.stop()
        runCurrent()
        // A failed attempt, never an automatic loop.
        h.answer(502, """{"error":{"code":"E_UPSTREAM","message":"bad gateway"}}""")
        runCurrent()
        val retry = assertNotNull(h.controller.state.value.fallbackRetry)
        assertEquals(releasedAt + VOICE_DICTATION_FALLBACK_RETENTION_TTL_MS, retry.expiresAtEpochMs)
        assertEquals("partial", h.composer)
        assertNull(h.controller.state.value.error)
        assertEquals(1, h.uploads.size)
        assertEquals(VoiceDictationFallbackResult.Failed, h.summaries.single().fallbackResult)

        // A manual retry two minutes later fails again: the entry stays, its expiry does not move.
        advanceTimeBy(120_000L)
        runCurrent()
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertEquals("manual_retry", h.uploads[1].headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
        assertEquals("ws-session-jti-0001", h.uploads[1].headers[VOICE_DICTATION_HTTP_HEADER_SUPERSEDES_SESSION])
        h.answer(502, """{"error":{"code":"E_UPSTREAM","message":"bad gateway"}}""")
        runCurrent()
        assertEquals(retry, h.controller.state.value.fallbackRetry)

        advanceTimeBy(60_001L)
        runCurrent()
        assertNull(h.controller.state.value.fallbackRetry)
        assertEquals(VoiceDictationFallbackResult.Expired, h.summaries.last().fallbackResult)
        // Gone for good: a retry tap after expiry does nothing.
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertEquals(2, h.uploads.size)
    }

    @Test
    fun manualRetryAppliesTextAndSendReleasesTheEntry() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        runCurrent()
        h.answer(503, """{"error":{"code":"E_NOT_CONFIGURED","message":"x"}}""")
        runCurrent()
        assertNotNull(h.controller.state.value.fallbackRetry)
        h.controller.retryFallbackTranscription()
        runCurrent()
        h.answer(200, """{"text":"done now","duration_ms":50,"refined":false,"session_id":"http-2"}""")
        runCurrent()
        assertEquals("done now", h.composer)
        assertNull(h.controller.state.value.fallbackRetry)
        val last = h.summaries.last()
        assertEquals(VoiceDictationFallbackAttempt.Manual, last.fallbackAttempt)
        assertEquals(VoiceDictationFallbackReason.ManualRetry, last.fallbackReason)
        assertEquals(VoiceDictationFallbackResult.Ok, last.fallbackResult)

        // Another failure, then Send: the entry and its audio go away at once.
        val h2 = Harness(this)
        h2.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h2.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h2.ws.closeFromServer()
        runCurrent()
        h2.recorder.emitChunk(ByteArray(1_600))
        h2.controller.stop()
        runCurrent()
        h2.answer(502, """{"error":{"code":"E_UPSTREAM","message":"x"}}""")
        runCurrent()
        assertNotNull(h2.controller.state.value.fallbackRetry)
        h2.controller.finishForSubmit()
        assertNull(h2.controller.state.value.fallbackRetry)
        assertEquals(VoiceDictationFallbackResult.DiscardedUserEdited, h2.summaries.last().fallbackResult)
    }

    @Test
    fun fallbackDisabledRefusalGivesUpOnlyTheUpload() = runTest {
        val h =
            Harness(
                this,
                httpPermit =
                    VoiceDictationV2PermitOutcome.Refused(
                        VoiceDictationV2PermitFailure.Failed(statusCode = 404, code = VOICE_DICTATION_HTTP_FALLBACK_DISABLED_CODE),
                    ),
            )
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"kept","stable_len":4}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.controller.stop()
        runCurrent()
        assertTrue(h.uploads.isEmpty())
        assertEquals("kept", h.composer)
        assertNull(h.controller.state.value.fallbackRetry)
        assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)
        assertFalse(h.gateCache.lastKnown("srv-1", testScheduler.currentTime))
        assertEquals(VoiceDictationFallbackResult.Failed, h.summaries.single().fallbackResult)
    }

    @Test
    fun serverTimeoutAllowsOneManualRetryOnly() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"partial","stable_len":7}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        runCurrent()
        // Known holt-live-dev 504 E_TIMEOUT: retry is offered once.
        h.answer(504, """{"error":{"code":"E_TIMEOUT","message":"timed out"}}""")
        runCurrent()
        assertNotNull(h.controller.state.value.fallbackRetry)
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertEquals(2, h.uploads.size)
        h.answer(503, """{"error":{"code":"E_BUSY","message":"busy"}}""")
        runCurrent()
        // No further retry is offered; the half draft stays.
        assertNull(h.controller.state.value.fallbackRetry)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)
        assertEquals("partial", h.composer)
        assertEquals(VoiceDictationFallbackResult.Failed, h.summaries.last().fallbackResult)
        assertEquals(VoiceDictationFallbackAttempt.Manual, h.summaries.last().fallbackAttempt)
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertEquals(2, h.uploads.size)
    }

    @Test
    fun blankTranscriptKeepsTheHalfDraftAndCountsAsFailed() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"half","stable_len":4}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        runCurrent()
        h.answer(200, """{"text":"  ","duration_ms":50,"refined":false,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("half", h.composer)
        assertEquals(VoiceDictationFallbackResult.Failed, h.summaries.single().fallbackResult)
        assertNull(h.summaries.single().releaseToTextMs)
    }

    // Item 1: a remembered gate older than 24 hours does not turn the fallback on.
    @Test
    fun permitFailureAfterTheGateWentStaleKeepsTheOldFailurePath() = runTest {
        val gate = VoiceDictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L) }
        val h =
            Harness(
                this,
                gateCache = gate,
                wsPermit = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error")),
                wsPermitDelayMs = 2_000L,
            )
        // Fresh when the dictation starts (so audio is retained), stale by the time the permit fails.
        advanceTimeBy(VOICE_DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS - 1_000L)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        advanceTimeBy(2_001L)
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Idle, h.controller.state.value.phase)
        assertIs<VoiceDictationV2Error.PermitRefused>(h.controller.state.value.error)
        h.controller.stop()
        runCurrent()
        assertTrue(h.uploads.isEmpty())
        assertEquals(0, h.permitApi.httpPermitCalls)
        assertEquals(VoiceDictationTransport.Ws, h.summaries.single().transport)
    }

    // Item 3: flag off (or not known recently) means no copy of the audio and no second encoder.
    @Test
    fun noRetentionUnlessTheGateIsRecentlyKnownOn() = runTest {
        val refused = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error"))
        val off = FakeOpusEncoderFactory()
        val gateOff = VoiceDictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = false, opusAllowed = true, nowMs = 0L) }
        val hOff = Harness(this, gateCache = gateOff, wsPermit = refused, encoderFactory = off)
        hOff.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        hOff.recorder.emitChunk(ByteArray(3_200))
        runCurrent()
        assertEquals(0, off.created)
        assertEquals(0, off.encoded)
        assertTrue(hOff.uploads.isEmpty())

        // Same with a value that was on but is older than 24 hours.
        val stale = FakeOpusEncoderFactory()
        val gateStale = VoiceDictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = true, nowMs = 0L) }
        advanceTimeBy(VOICE_DICTATION_HTTP_FALLBACK_GATE_MAX_AGE_MS + 1L)
        val hStale = Harness(this, gateCache = gateStale, wsPermit = refused, encoderFactory = stale)
        hStale.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        hStale.recorder.emitChunk(ByteArray(3_200))
        runCurrent()
        assertEquals(0, stale.created)
        assertTrue(hStale.uploads.isEmpty())

        // Recently known on: retained (Opus) and uploaded.
        val on = FakeOpusEncoderFactory()
        val gateOn =
            VoiceDictationHttpFallbackGateCache().apply {
                record("srv-1", httpFallback = true, opusAllowed = true, nowMs = testScheduler.currentTime)
            }
        val hOn = Harness(this, gateCache = gateOn, wsPermit = refused, httpPermit = OPUS_HTTP_PERMIT, encoderFactory = on)
        hOn.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        hOn.recorder.emitChunk(ByteArray(3_200))
        runCurrent()
        assertEquals(1, on.created)
        hOn.controller.stop()
        runCurrent()
        assertEquals(VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES, hOn.uploads.single().contentType)
    }

    @Test
    fun aWebSocketSessionWithTheFlagOffLeavesTheRetentionOff() = runTest {
        // The first session of a server with nothing remembered: no copy, old failure path.
        val h = Harness(this, gateCache = VoiceDictationHttpFallbackGateCache())
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.ws.closeFromServer()
        runCurrent()
        assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)
        assertTrue(h.uploads.isEmpty())
        // Its permit said `httpFallback: true`, so the next session retains and can fall back.
        assertTrue(h.gateCache.lastKnown("srv-1", testScheduler.currentTime))
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.ws.closeFromServer()
        runCurrent()
        h.controller.stop()
        runCurrent()
        assertEquals("mid_stream_drop", h.uploads.single().headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])
    }

    // Item 4: the Opus retention queue never grows past its bound.
    @Test
    fun opusRetentionStopsWhenTheEncoderFallsBehind() = runTest {
        val refused = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error"))
        val encoder = FakeOpusEncoderFactory()
        val gate = VoiceDictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = true, nowMs = 0L) }
        val h = Harness(this, gateCache = gate, wsPermit = refused, encoderFactory = encoder)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        assertEquals(VoiceDictationV2Phase.Listening, h.controller.state.value.phase)
        // The encoder gets no chance to run between these chunks: past the bound, retention stops.
        repeat(VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS + 8) { h.recorder.emitChunk(ByteArray(320) { 5 }) }
        runCurrent()
        assertTrue(encoder.encoded <= VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS + 1)
        h.controller.stop()
        runCurrent()
        assertTrue(h.uploads.isEmpty())
        assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)

        // Within the bound (the encoder keeps up), the same amount of audio is uploaded.
        val encoder2 = FakeOpusEncoderFactory()
        val gate2 = VoiceDictationHttpFallbackGateCache().apply { record("srv-1", httpFallback = true, opusAllowed = true, nowMs = testScheduler.currentTime) }
        val h2 = Harness(this, gateCache = gate2, wsPermit = refused, httpPermit = OPUS_HTTP_PERMIT, encoderFactory = encoder2)
        h2.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        repeat(VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS + 8) {
            h2.recorder.emitChunk(ByteArray(320) { 5 })
            runCurrent()
        }
        h2.controller.stop()
        runCurrent()
        val upload = h2.uploads.single()
        assertEquals(VOICE_DICTATION_HTTP_CONTENT_TYPE_OPUS_FRAMES, upload.contentType)
        assertEquals((VOICE_DICTATION_FALLBACK_RETENTION_QUEUE_CHUNKS + 8) * 5, upload.bodySize)
    }

    // artin 12-02: tapping the voice button while the composer is still composing (here: the
    // whole-utterance upload is running) ends composing at once and cancels the upload. The half
    // draft stays as plain text and the late answer never lands. Web: `start` -> `abortBackground("restarted")`.
    @Test
    fun tapWhileUploadingEndsComposingAndDropsTheLateAnswer() = runTest {
        val h = Harness(this)
        startUploadingA(h, baseText = "Note: ") { h.composer = it.composerText }
        assertEquals("Note: half", h.composer)
        assertTrue(h.controller.state.value.fallbackUploading)

        // The tap starts dictation B (web behaviour); A's upload is gone on the same frame.
        h.controller.start(serverId = "srv-1", baseText = "Note: half", onComposerUpdate = { h.composer = it.composerText })
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.fallbackRetry)
        assertNull(h.controller.state.value.provisionalRange)
        assertFalse(h.controller.state.value.hasBackgroundDrain)
        assertEquals(VoiceDictationV2Phase.Connecting, h.controller.state.value.phase)
        val aSummary = h.summaries.single { it.transport == VoiceDictationTransport.HttpFallback }
        assertEquals(VoiceDictationFallbackResult.Failed, aSummary.fallbackResult)
        runCurrent()

        // A's answer arrives late: ignored, the composer keeps A's half draft.
        h.uploads.first().answer.complete(
            VoiceDictationHttpUploadResponse(200, """{"text":"whole utterance","duration_ms":900,"refined":true,"session_id":"http-1"}"""),
        )
        runCurrent()
        assertEquals("Note: half", h.composer)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertEquals(1, h.uploads.size)
        assertEquals(1, h.summaries.count { it.transport == VoiceDictationTransport.HttpFallback })

        // B works normally on top of the kept text.
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"more","stable_len":4}""")
        runCurrent()
        assertEquals("Note: half more", h.composer)
    }

    // A tap right after release, while the dropped WebSocket's utterance is still in its post-roll:
    // the upload never starts and the recorded audio is released.
    @Test
    fun tapRightAfterReleaseNeverStartsTheUpload() = runTest {
        val h = Harness(this, audioStallTimeoutMs = 0L)
        h.controller.start(serverId = "srv-1", baseText = "Note: ", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"half","stable_len":2}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        // Composing: stopped, provisional tail still underlined, upload not handed off yet.
        assertTrue(h.controller.state.value.hasBackgroundDrain)
        assertNotNull(h.controller.state.value.provisionalRange)

        h.controller.start(serverId = "srv-1", baseText = "Note: half", onComposerUpdate = { h.composer = it.composerText })
        assertFalse(h.controller.state.value.hasBackgroundDrain)
        assertNull(h.controller.state.value.provisionalRange)
        runCurrent()
        // Dictation B (the latest socket) is live, so nothing of its own times out below.
        h.ws.pushText("""{"deck":"ready"}""")
        advanceTimeBy(VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS + 1L)
        runCurrent()
        assertTrue(h.uploads.isEmpty())
        assertEquals(0, h.permitApi.httpPermitCalls)
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.fallbackRetry)
        // The provisional tail is kept as plain text.
        assertEquals("Note: half", h.composer)
        assertEquals(1, h.recorder.stopCalls)
        val aSummary = h.summaries.single { it.transport == VoiceDictationTransport.HttpFallback }
        assertEquals(VoiceDictationFallbackResult.Failed, aSummary.fallbackResult)
    }

    // A tap while the stopped WebSocket session still waits for its final / refine: composing ends at
    // once, the socket closes as superseded, a late final is dropped and no fallback upload follows.
    @Test
    fun tapWhileWaitingForTheFinalEndsComposingWithoutAnUpload() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", baseText = "", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.recorder.emitChunk(ByteArray(1_600))
        h.ws.pushText("""{"deck":"text","text":"hello wor","stable_len":6}""")
        runCurrent()
        assertEquals("hello wor", h.composer)
        h.controller.stop()
        runCurrent()
        assertTrue(h.controller.state.value.hasBackgroundDrain)
        assertNotNull(h.controller.state.value.provisionalRange)
        val wsA = h.ws

        h.controller.start(serverId = "srv-1", baseText = "hello wor", onComposerUpdate = { h.composer = it.composerText })
        assertFalse(h.controller.state.value.hasBackgroundDrain)
        assertNull(h.controller.state.value.provisionalRange)
        // The final for the old session arrives before its socket closed: ignored.
        wsA.pushText("""{"deck":"text","text":"Hello world.","stable_len":12,"refined":true}""")
        runCurrent()
        assertEquals("hello wor", h.composer)
        assertEquals(VOICE_DICTATION_CLOSE_REASON_SUPERSEDED, wsA.lastCloseReason)

        // Dictation B (the latest socket) is live, so nothing of its own times out below.
        h.ws.pushText("""{"deck":"ready"}""")
        advanceTimeBy(VOICE_DICTATION_DEFAULT_STOP_DRAIN_TIMEOUT_MS + 1L)
        runCurrent()
        assertTrue(h.uploads.isEmpty())
        assertFalse(h.controller.state.value.fallbackUploading)
        assertEquals("hello wor", h.composer)
    }

    @Test
    fun aLaterDictationKeepsTheRetryEntryOfAnEarlierOne() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        runCurrent()
        h.answer(502, """{"error":{"code":"E_UPSTREAM","message":"x"}}""")
        runCurrent()
        val retry = assertNotNull(h.controller.state.value.fallbackRetry)

        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        assertEquals(retry, h.controller.state.value.fallbackRetry)
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertEquals("manual_retry", h.uploads.last().headers[VOICE_DICTATION_HTTP_HEADER_FALLBACK_REASON])

        // Switching conversation releases it.
        h.controller.onOwnerChanged(serverId = "srv-1", channelId = "other")
        assertNull(h.controller.state.value.fallbackRetry)
        assertFalse(h.controller.state.value.fallbackUploading)
    }

    /** Dictation A in [h] lost its WebSocket after the half draft "half" and is uploading. */
    private fun TestScope.startUploadingA(
        h: Harness,
        baseText: String,
        targetKey: String? = null,
        onComposerUpdate: (VoiceDictationComposerUpdate) -> Unit,
    ) {
        h.controller.start(serverId = "srv-1", baseText = baseText, targetKey = targetKey, onComposerUpdate = onComposerUpdate)
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"half","stable_len":4}""")
        runCurrent()
        h.ws.closeFromServer()
        runCurrent()
        h.recorder.emitChunk(ByteArray(1_600))
        h.controller.stop()
        runCurrent()
        assertEquals(1, h.uploads.size)
    }

    /** Dictation A in [h] lost its WebSocket after the half draft "half"; its upload failed and offers a retry. */
    private fun TestScope.startRetryOfferedA(
        h: Harness,
        baseText: String,
        targetKey: String? = null,
        onComposerUpdate: (VoiceDictationComposerUpdate) -> Unit,
    ) {
        startUploadingA(h, baseText = baseText, targetKey = targetKey, onComposerUpdate = onComposerUpdate)
        h.answer(502, """{"error":{"code":"E_UPSTREAM","message":"x"}}""")
        runCurrent()
        assertNotNull(h.controller.state.value.fallbackRetry)
    }

    // Re-review item 1: Esc on dictation B ends only B; A's (retried) upload keeps going and still lands.
    @Test
    fun escOnALaterDictationKeepsTheEarlierUpload() = runTest {
        val h = Harness(this)
        startRetryOfferedA(h, baseText = "Note: ") { h.composer = it.composerText }
        assertEquals("Note: half", h.composer)

        h.controller.start(serverId = "srv-1", baseText = "Note: half", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"more","stable_len":0}""")
        runCurrent()
        assertEquals("Note: half more", h.composer)
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertEquals(2, h.uploads.size)

        // Esc (ThreadComposerPage): discards B's provisional tail, keeps A's upload.
        h.controller.cancel(discardProvisional = true, clearFallbacks = false)
        runCurrent()
        assertEquals("Note: half", h.composer)
        assertTrue(h.controller.state.value.fallbackUploading)
        // The composer echoes B's discard write: not a user edit for A.
        h.controller.onUserEditedComposer("Note: half")

        h.answer(200, """{"text":"whole utterance","duration_ms":900,"refined":true,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("Note: whole utterance", h.composer)
        val fallbackSummary = h.summaries.last { it.transport == VoiceDictationTransport.HttpFallback }
        assertEquals(VoiceDictationFallbackResult.Ok, fallbackSummary.fallbackResult)
    }

    @Test
    fun plainCancelStillDropsPendingUploads() = runTest {
        val h = Harness(this)
        startUploadingA(h, baseText = "") { h.composer = it.composerText }
        assertTrue(h.controller.state.value.fallbackUploading)
        // Dispose / leaving the page.
        h.controller.cancel()
        runCurrent()
        assertFalse(h.controller.state.value.fallbackUploading)
        assertEquals(VoiceDictationFallbackResult.Failed, h.summaries.single { it.transport == VoiceDictationTransport.HttpFallback }.fallbackResult)
    }

    // Re-review item 2: in segmented mode B writes another quote block; A's span must not compare it.
    @Test
    fun aDictationInAnotherQuoteBlockNeitherDiscardsNorLeaksIntoTheEarlierOne() = runTest {
        val h = Harness(this)
        var block1: String? = null
        var block2: String? = null
        startRetryOfferedA(h, baseText = "Note: ", targetKey = "block-1") { block1 = it.composerText }
        assertEquals("Note: half", block1)

        h.controller.start(serverId = "srv-1", baseText = "Hi", targetKey = "block-2", onComposerUpdate = { block2 = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"more","stable_len":4}""")
        runCurrent()
        assertEquals("Hi more", block2)
        h.controller.retryFallbackTranscription()
        runCurrent()
        h.controller.stop()
        runCurrent()

        h.answer(200, """{"text":"whole utterance","duration_ms":900,"refined":true,"session_id":"http-1"}""")
        runCurrent()
        assertEquals("Note: whole utterance", block1)
        assertEquals("Hi more", block2)
        val fallbackSummary = h.summaries.last { it.transport == VoiceDictationTransport.HttpFallback }
        assertEquals(VoiceDictationFallbackResult.Ok, fallbackSummary.fallbackResult)
    }

    @Test
    fun spansReanchorOnlyOnWritesIntoTheSameField() {
        val a = VoiceDictationComposerSpan(baseText = "Note: ", targetKey = "block-1")
        a.applyText("half")
        // A write into the same field after the span shifts nothing and keeps the span usable.
        a.onOtherDictationWrote("Note: half more")
        assertFalse(a.ignoreSubsequentText)
        assertEquals("Note: whole more", a.applyText("whole")?.composerText)
        // Comparing another block's text would look like an overlapping edit (why the controller filters).
        a.onOtherDictationWrote("Hi more")
        assertTrue(a.ignoreSubsequentText)
    }

    @Test
    fun httpFallbackMarksRetryAndTerminalErrorsWithNetworkFailureAccurately() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 1 })
        h.ws.closeFromServer()
        runCurrent()
        h.controller.stop()
        runCurrent()

        // While the fallback upload is in flight, no error banner is shown.
        assertTrue(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.error)

        // Upload transport failure (statusCode = 0) offers retry tagged as a network failure.
        h.answer(0, "")
        runCurrent()
        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.error)
        assertEquals(true, h.controller.state.value.fallbackRetry?.networkFailure)

        // Manual retry succeeds into a non-network 502 error -> retry banner drops the network flag.
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertTrue(h.controller.state.value.fallbackUploading)
        h.answer(502, """{"error":{"code":"E_UPSTREAM"}}""")
        runCurrent()
        assertEquals(false, h.controller.state.value.fallbackRetry?.networkFailure)

        // Next retry hits 504 E_TIMEOUT, then second 504 E_TIMEOUT exhausts retries with isNetworkFailure = false.
        h.controller.retryFallbackTranscription()
        runCurrent()
        h.answer(504, """{"error":{"code":"E_TIMEOUT"}}""")
        runCurrent()
        assertEquals(false, h.controller.state.value.fallbackRetry?.networkFailure)

        h.controller.retryFallbackTranscription()
        runCurrent()
        h.answer(504, """{"error":{"code":"E_TIMEOUT"}}""")
        runCurrent()
        assertNull(h.controller.state.value.fallbackRetry)
        val finalError = assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)
        assertEquals("fallback_failed", finalError.reason)
        assertFalse(finalError.isNetworkFailure)
    }

    @Test
    fun httpFallbackPermitNetworkFailureSetsNetworkFlagOnRetryBanner() = runTest {
        val h =
            Harness(
                this,
                httpPermit =
                    VoiceDictationV2PermitOutcome.Refused(
                        VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error", statusCode = 0),
                    ),
            )
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 1 })
        h.ws.closeFromServer()
        runCurrent()
        h.controller.stop()
        runCurrent()

        assertFalse(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.error)
        assertEquals(true, h.controller.state.value.fallbackRetry?.networkFailure)
    }

    @Test
    fun httpFallbackDisabledPreservesWhetherInitialFailureWasNetwork() = runTest {
        val disabledPermit =
            VoiceDictationV2PermitOutcome.Refused(
                VoiceDictationV2PermitFailure.Failed(code = VOICE_DICTATION_HTTP_FALLBACK_DISABLED_CODE, statusCode = 404),
            )

        // Case 1: initial permit failed due to network -> fallback_disabled surfaces isNetworkFailure = true.
        val netGate =
            VoiceDictationHttpFallbackGateCache().apply {
                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L)
            }
        val netHarness =
            Harness(
                this,
                gateCache = netGate,
                wsPermit = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Failed(statusCode = 0)),
                httpPermit = disabledPermit,
            )
        netHarness.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        netHarness.recorder.emitChunk(ByteArray(1_600))
        netHarness.controller.stop()
        runCurrent()
        val netError = assertIs<VoiceDictationV2Error.ConnectionLost>(netHarness.controller.state.value.error)
        assertEquals("fallback_disabled", netError.reason)
        assertTrue(netError.isNetworkFailure)

        // Case 2: initial permit failed with HTTP 503 Unavailable (non-network) -> fallback_disabled keeps isNetworkFailure = false.
        val serverGate =
            VoiceDictationHttpFallbackGateCache().apply {
                record("srv-1", httpFallback = true, opusAllowed = false, nowMs = 0L)
            }
        val serverHarness =
            Harness(
                this,
                gateCache = serverGate,
                wsPermit = VoiceDictationV2PermitOutcome.Refused(VoiceDictationV2PermitFailure.Unavailable()),
                httpPermit = disabledPermit,
            )
        serverHarness.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        serverHarness.recorder.emitChunk(ByteArray(1_600))
        serverHarness.controller.stop()
        runCurrent()
        val serverError = assertIs<VoiceDictationV2Error.ConnectionLost>(serverHarness.controller.state.value.error)
        assertEquals("fallback_disabled", serverError.reason)
        assertFalse(serverError.isNetworkFailure)

        // Case 3: WS pre-ready StreamError(Unavailable) -> fallback_disabled keeps isNetworkFailure = false.
        val wsUnavailableHarness = Harness(this, httpPermit = disabledPermit)
        wsUnavailableHarness.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        wsUnavailableHarness.recorder.emitChunk(ByteArray(1_600))
        wsUnavailableHarness.ws.pushText("""{"deck":"error","code":"unavailable","message":"busy"}""")
        runCurrent()
        wsUnavailableHarness.controller.stop()
        runCurrent()
        val wsUnavailableError = assertIs<VoiceDictationV2Error.ConnectionLost>(wsUnavailableHarness.controller.state.value.error)
        assertEquals("fallback_disabled", wsUnavailableError.reason)
        assertFalse(wsUnavailableError.isNetworkFailure)
    }

    @Test
    fun terminalFallbackNetworkFailureAfterServerTimeoutMarksConnectionLostAsNetworkFailure() = runTest {
        val h = Harness(this)
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 1 })
        h.ws.closeFromServer()
        runCurrent()
        h.controller.stop()
        runCurrent()

        // First attempt hits 504 E_TIMEOUT (budget = one manual retry remaining).
        h.answer(504, """{"error":{"code":"E_TIMEOUT"}}""")
        runCurrent()
        assertEquals(false, h.controller.state.value.fallbackRetry?.networkFailure)

        // Final retry hits a network transport failure (status 0) -> terminal ConnectionLost(isNetworkFailure = true).
        h.controller.retryFallbackTranscription()
        runCurrent()
        h.answer(0, "")
        runCurrent()
        assertNull(h.controller.state.value.fallbackRetry)
        val finalError = assertIs<VoiceDictationV2Error.ConnectionLost>(h.controller.state.value.error)
        assertEquals("fallback_network_failed", finalError.reason)
        assertTrue(finalError.isNetworkFailure)
    }

    @Test
    fun retryFallbackTranscriptionClearsStaleErrorBannerWhileUploading() = runTest {
        val h = Harness(this)
        // Session 1 drops and fails its auto upload with a network error -> retry banner offered.
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 1 })
        h.ws.closeFromServer()
        runCurrent()
        h.controller.stop()
        runCurrent()
        h.answer(0, "")
        runCurrent()
        assertEquals(true, h.controller.state.value.fallbackRetry?.networkFailure)

        // Session 2 fails with a server stream error (leaving a stale error banner alongside the pending retry).
        h.controller.start(serverId = "srv-1", onComposerUpdate = {})
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        runCurrent()
        h.ws.pushText("""{"deck":"error","code":"busy","message":"busy"}""")
        runCurrent()
        assertIs<VoiceDictationV2Error.StreamError>(h.controller.state.value.error)

        // Retrying the earlier fallback clears the stale error so the uploading banner is visible.
        h.controller.retryFallbackTranscription()
        runCurrent()
        assertTrue(h.controller.state.value.fallbackUploading)
        assertNull(h.controller.state.value.error)
    }

    // ---------------------------------------------------------------------
    // Diagnostic logs
    // ---------------------------------------------------------------------

    /**
     * Privacy contract of every dictation diagnostic log line (dictation-core refactor, Tenny's PR1
     * condition): an event name plus `key=value` fields whose values are numbers or closed-set enum
     * tokens. No transcript text, permit token, URL, server id or session id, on the WebSocket path, the
     * HTTP fallback path or the session summary.
     */
    @Test
    fun diagnosticLogLinesCarryOnlyEnumsAndNumbers() = runTest {
        val secretWsPermit = "hv2.k1.SECRET_WS_PERMIT.sig"
        val secretHttpPermit = "hv2.k1.SECRET_HTTP_PERMIT.sig"
        val secretWsUrl = "wss://secret-live.example.test/v1/stream"
        val secretHttpUrl = "https://secret-live.example.test/v1/dictate"
        val secretWsSession = "secret_ws_session_123456"
        val secretStreamText = "Secret streamed words"
        val secretFallbackText = "Secret fallback transcript"
        val h =
            Harness(
                this,
                wsPermit = permitOutcome(secretWsUrl, httpFallback = true, sessionId = secretWsSession, permit = secretWsPermit),
                httpPermit = permitOutcome(secretHttpUrl, httpFallback = true, sessionId = null, permit = secretHttpPermit),
            )
        h.controller.start(serverId = "srv-1", onComposerUpdate = { h.composer = it.composerText })
        runCurrent()
        h.ws.pushText("""{"deck":"ready"}""")
        h.ws.pushText("""{"deck":"text","text":"$secretStreamText","stable_len":6}""")
        runCurrent()
        h.recorder.emitChunk(ByteArray(3_200) { 7 })
        h.ws.closeFromServer()
        runCurrent()
        h.controller.stop()
        runCurrent()
        h.answer(200, """{"text":"$secretFallbackText","duration_ms":400,"refined":true,"session_id":"secret_http_session_1"}""")
        runCurrent()
        assertEquals(1, h.uploads.size)
        assertEquals(VoiceDictationFallbackResult.Ok, h.summaries.single().fallbackResult)

        val lines = h.diagLogs.map { it.second }
        val events = lines.map { it.substringBefore(' ') }.toSet()
        assertTrue(
            events.containsAll(
                setOf("voice_dictation_http_fallback", "voice_dictation_http_fallback_upload", "voice_dictation_session_timing"),
            ),
            "expected the fallback, upload and session lines, got $lines",
        )
        val enumTokens =
            buildSet {
                VoiceDictationSessionMode.entries.mapTo(this) { it.wire }
                VoiceDictationStopReason.entries.mapTo(this) { it.wire }
                VoiceDictationSessionErrorCode.entries.mapTo(this) { it.wire }
                VoiceDictationAudioCodec.entries.mapTo(this) { it.wire }
                VoiceDictationCodecFallbackReason.entries.mapTo(this) { it.wire }
                VoiceDictationFallbackReason.entries.mapTo(this) { it.wire }
                addAll(listOf("none", "true", "false", VOICE_STREAM_URL_SOURCE_UNKNOWN))
            }
        val field = Regex("^([A-Za-z_]+)=(.*)$")
        for ((tag, line) in h.diagLogs) {
            assertEquals("RaftVoiceDictation", tag)
            val parts = line.split(' ')
            assertTrue(Regex("^voice_dictation_[a-z_]+$").matches(parts.first()), "event name: $line")
            for (part in parts.drop(1)) {
                val (key, value) = assertNotNull(field.matchEntire(part), "not a key=value field: $part in $line").destructured
                val allowed =
                    value.toLongOrNull() != null ||
                        value in enumTokens ||
                        (key == "streamSource" && sanitizeVoiceStreamUrlSource(value) == value)
                assertTrue(allowed, "field $key=$value is neither a number nor a closed-set token: $line")
            }
            for (secret in
                listOf(
                    secretWsPermit, secretHttpPermit, secretWsUrl, secretHttpUrl, "secret-live", secretWsSession,
                    "secret_http_session_1", "Secret", "srv-1",
                )
            ) {
                assertFalse(line.contains(secret), "log line leaks $secret: $line")
            }
        }
    }

    @Test
    fun overlappingFallbackRetryDetachesDrainingSessionAndDrainTimeoutHandoffExitsFinishing() = runTest {
        for (useLegacy in listOf(false, true)) {
            val h = Harness(this, stopDrainTimeoutMs = 500L, useLegacyController = useLegacy)

            // 1. Session A enters drain timeout -> hands off to HTTP fallback (`fallbackUploading = true`,
            //    `hasBackgroundDrain = false` -> `isFinishing` exits cleanly as fallback upload starts).
            h.controller.start(serverId = "srv-1", baseText = "", onComposerUpdate = { h.composer = it.composerText })
            runCurrent()
            h.ws.pushText("""{"deck":"ready"}""")
            h.recorder.emitChunk(ByteArray(3200) { 3 })
            h.ws.pushText("""{"deck":"text","text":"hello","stable_len":5,"refined":true}""")
            runCurrent()
            assertEquals("hello", h.composer)
            h.controller.stop()
            runCurrent()
            assertTrue(h.controller.state.value.hasBackgroundDrain, "useLegacy=$useLegacy")
            assertTrue(h.controller.state.value.isFinishing, "useLegacy=$useLegacy")

            // Drain timeout hands off to HTTP fallback -> `isFinishing` clears while `fallbackUploading` runs.
            advanceTimeBy(500L)
            runCurrent()
            assertFalse(h.controller.state.value.hasBackgroundDrain, "useLegacy=$useLegacy")
            assertFalse(h.controller.state.value.isFinishing, "fallback handoff must exit finishing (useLegacy=$useLegacy)")
            assertTrue(h.controller.state.value.fallbackUploading, "useLegacy=$useLegacy")
            assertEquals(1, h.uploads.size)

            // First fallback attempt fails (503) -> retains idle "Retry transcription" entry for Session A.
            h.answer(503, """{"error":"unavailable"}""")
            runCurrent()
            assertFalse(h.controller.state.value.fallbackUploading)
            assertNotNull(h.controller.state.value.fallbackRetry, "useLegacy=$useLegacy")

            // 2. Session B starts with caret INSIDE Session A's "hello" span (offset 2), receives no text yet,
            //    and stops into background drain (`isFinishing == true`).
            h.controller.start(
                serverId = "srv-1",
                baseText = "hello",
                insertStart = 2,
                insertEnd = 2,
                onComposerUpdate = { h.composer = it.composerText },
            )
            runCurrent()
            h.ws.pushText("""{"deck":"ready"}""")
            h.recorder.emitChunk(ByteArray(3200) { 4 })
            runCurrent()
            h.controller.stop()
            runCurrent()
            assertTrue(h.controller.state.value.hasBackgroundDrain, "useLegacy=$useLegacy")
            assertFalse(h.controller.state.value.backgroundDrainDetached, "useLegacy=$useLegacy")
            assertTrue(h.controller.state.value.isFinishing, "useLegacy=$useLegacy")

            // 3. User taps "Retry transcription" for A -> A's fallback write overlaps B's span (`onOtherDictationWrote`
            //    latches `ignoreSubsequentText = true` on B) -> `backgroundDrainDetached` flips true and `isFinishing`
            //    exits immediately without waiting for B's `done` or drain timeout.
            h.controller.retryFallbackTranscription()
            runCurrent()
            assertEquals(2, h.uploads.size)
            h.answer(200, """{"text":"world","duration_ms":200,"refined":true,"session_id":"http-1"}""")
            runCurrent()
            assertEquals("world", h.composer)
            assertTrue(h.controller.state.value.hasBackgroundDrain, "useLegacy=$useLegacy")
            assertTrue(
                h.controller.state.value.backgroundDrainDetached,
                "overlapping fallback write must mark draining session detached (useLegacy=$useLegacy)",
            )
            assertFalse(
                h.controller.state.value.isFinishing,
                "detached draining session must exit finishing immediately (useLegacy=$useLegacy)",
            )

            // Late frame on B is ignored and does not resurrect finishing; B's `done` clears both flags cleanly.
            h.ws.pushText("""{"deck":"text","text":"late ignored","stable_len":0}""")
            runCurrent()
            assertEquals("world", h.composer)
            assertFalse(h.controller.state.value.isFinishing, "useLegacy=$useLegacy")

            h.ws.pushText("""{"deck":"done"}""")
            runCurrent()
            assertFalse(h.controller.state.value.hasBackgroundDrain, "useLegacy=$useLegacy")
            assertFalse(h.controller.state.value.backgroundDrainDetached, "useLegacy=$useLegacy")
            assertFalse(h.controller.state.value.isFinishing, "useLegacy=$useLegacy")
        }
    }

    // ---------------------------------------------------------------------
    // Fakes
    // ---------------------------------------------------------------------

    private class RecordedUpload(
        val url: String,
        val permit: String,
        val contentType: String,
        val headers: Map<String, String>,
        val bodySize: Int,
        val answer: CompletableDeferred<VoiceDictationHttpUploadResponse>,
    )

    private class Harness(
        scope: TestScope,
        httpFallbackPolicy: Boolean = true,
        /** `null`: a cache that saw this server's permit (with [httpFallbackPolicy]) just now. */
        gateCache: VoiceDictationHttpFallbackGateCache? = null,
        wsPermit: VoiceDictationV2PermitOutcome? = null,
        httpPermit: VoiceDictationV2PermitOutcome? = null,
        wsPermitDelayMs: Long = 0L,
        encoderFactory: VoiceDictationAudioEncoderFactory? = null,
        minRecordingMs: Long = 0L,
        deadMicSilenceMs: Long = 0L,
        audioStallTimeoutMs: Long = VOICE_DICTATION_DEFAULT_AUDIO_STALL_MS,
        stopDrainTimeoutMs: Long? = null,
        useLegacyController: Boolean = false,
    ) {
        val gateCache: VoiceDictationHttpFallbackGateCache =
            gateCache ?: VoiceDictationHttpFallbackGateCache().apply {
                record("srv-1", httpFallback = httpFallbackPolicy, opusAllowed = false, nowMs = scope.testScheduler.currentTime)
            }
        val sockets = mutableListOf<FakeWebSocketSession>()

        /** The most recent dictation's WebSocket. */
        val ws: FakeWebSocketSession get() = sockets.last()
        val recorder = FakeRecorder()
        val uploads = mutableListOf<RecordedUpload>()
        val summaries = mutableListOf<VoiceDictationSessionSummary>()

        /** Every diagnostic log line the controller wrote (tag to message). */
        val diagLogs = mutableListOf<Pair<String, String>>()
        var composer: String? = null
        val permitApi =
            FakePermitApi(
                wsOutcome = wsPermit ?: permitOutcome("wss://live.holt.botiverse.build/v1/stream", httpFallbackPolicy, sessionId = "ws-session-jti-0001"),
                httpOutcome = httpPermit ?: permitOutcome("https://live.holt.botiverse.build/v1/dictate", httpFallback = true, sessionId = null, permit = "hv2.http.permit"),
                wsDelayMs = wsPermitDelayMs,
            )
        val controller =
            VoiceDictationV2Controller(
                permitApi = permitApi,
                streamConnector = VoiceDictationV2StreamClient { _, _ -> FakeWebSocketSession().also { sockets += it } },
                scope = scope.backgroundScope,
                audioRecorderProvider = { recorder },
                stopPostRollMs = 0L,
                nowMillis = { scope.testScheduler.currentTime },
                onSessionTelemetry = { _, s -> summaries += s },
                onDiagnosticLog = { tag, line -> diagLogs += tag to line },
                audioEncoderFactoryProvider = { encoderFactory },
                encoderDispatcher = null,
                httpUploader =
                    VoiceDictationHttpUploader { url, permit, request ->
                        val answer = CompletableDeferred<VoiceDictationHttpUploadResponse>()
                        uploads +=
                            RecordedUpload(
                                url = url,
                                permit = permit,
                                contentType = request.contentType,
                                headers = request.headers.toMap(),
                                bodySize = request.body.size,
                                answer = answer,
                            )
                        answer.await()
                    },
                httpFallbackGateCache = this.gateCache,
                minRecordingMs = minRecordingMs,
                deadMicSilenceMs = deadMicSilenceMs,
                audioStallTimeoutMs = audioStallTimeoutMs,
                stopDrainTimeoutMs = stopDrainTimeoutMs,
                useLegacyController = useLegacyController,
            )

        fun answer(status: Int, body: String) {
            uploads.last().answer.complete(VoiceDictationHttpUploadResponse(status, body))
        }
    }

    private class FakePermitApi(
        val wsOutcome: VoiceDictationV2PermitOutcome,
        val httpOutcome: VoiceDictationV2PermitOutcome,
        val wsDelayMs: Long = 0L,
    ) : VoiceDictationV2PermitApi {
        var httpPermitCalls = 0
        val wsLanguages = mutableListOf<String?>()
        val httpLanguages = mutableListOf<String?>()
        val httpSupersedesSessionIds = mutableListOf<String?>()

        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome {
            wsLanguages += language
            if (wsDelayMs > 0L) delay(wsDelayMs)
            return wsOutcome
        }

        override suspend fun requestHttpFallbackPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome =
            requestHttpFallbackPermit(
                serverId = serverId,
                language = language,
                channelId = channelId,
                supersedesSessionId = null,
            )

        override suspend fun requestHttpFallbackPermit(
            serverId: String,
            language: String?,
            channelId: String?,
            supersedesSessionId: String?,
        ): VoiceDictationV2PermitOutcome {
            httpPermitCalls += 1
            httpLanguages += language
            httpSupersedesSessionIds += supersedesSessionId
            return httpOutcome
        }
    }

    private class FakeRecorder : RaftVoiceDictationAudioRecorder {
        var stopCalls = 0
        private var chunkCallback: ((ByteArray) -> Unit)? = null

        override suspend fun start(
            onPcmChunk: (ByteArray) -> Unit,
            onAudioLevel: (Float) -> Unit,
        ): VoiceDictationAudioStartResult {
            chunkCallback = onPcmChunk
            return VoiceDictationAudioStartResult.Started
        }

        override suspend fun stop() {
            stopCalls += 1
            chunkCallback = null
        }

        fun emitChunk(bytes: ByteArray) {
            chunkCallback?.invoke(bytes)
        }
    }

    /** Opus stand-in: one 3-byte packet per PCM chunk. */
    private class FakeOpusEncoderFactory : VoiceDictationAudioEncoderFactory {
        var created = 0
        var encoded = 0

        override fun createOpusEncoder(inputSampleRateHz: Int): VoiceDictationAudioEncoder {
            created += 1
            return object : VoiceDictationAudioEncoder {
                override val codec: VoiceDictationAudioCodec = VoiceDictationAudioCodec.Opus
                override val wireSampleRateHz: Int = 16_000

                override fun encode(pcm16LeMono: ByteArray): List<ByteArray> {
                    encoded += 1
                    return listOf(byteArrayOf(1, 2, 3))
                }

                override fun flush(): List<ByteArray> = emptyList()

                override fun release() = Unit
            }
        }
    }

    private class FakeWebSocketSession : RaftWebSocketSession {
        private val toClient = Channel<RaftWebSocketFrame>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<RaftWebSocketFrame> = toClient
        var lastCloseReason: String? = null

        override suspend fun send(text: String) = Unit

        override suspend fun sendBinary(bytes: ByteArray) = Unit

        override suspend fun close(code: Int, reason: String) {
            lastCloseReason = reason
            toClient.close()
        }

        fun pushText(text: String) {
            toClient.trySend(RaftWebSocketFrame.Text(text))
        }

        fun closeFromServer() {
            toClient.close()
        }
    }

    private companion object {
        val OPUS_HTTP_PERMIT: VoiceDictationV2PermitOutcome =
            permitOutcome(
                "https://live.holt.botiverse.build/v1/dictate",
                httpFallback = true,
                sessionId = null,
                permit = "hv2.http.permit",
                opusAllowed = true,
            )

        fun permitOutcome(
            url: String,
            httpFallback: Boolean,
            sessionId: String?,
            permit: String = "hv2.ws.permit",
            opusAllowed: Boolean = false,
        ): VoiceDictationV2PermitOutcome =
            VoiceDictationV2PermitOutcome.Issued(
                permit =
                    VoiceDictationV2Permit(
                        permit = permit,
                        url = url,
                        expiresAtIso = "2026-11-26T20:01:00.000Z",
                        expiresAtEpochMs = 1_795_723_260_000L,
                        maxDurationSeconds = 600,
                        quota =
                            VoiceDictationV2Quota(
                                usedSeconds = 120,
                                limitSeconds = 7200,
                                remainingSeconds = 7080,
                                resetsAtIso = "2026-11-27T00:00:00.000Z",
                            ),
                        sessionId = sessionId,
                        clientPolicy =
                            ResolvedVoiceDictationClientPolicy(
                                stopPostRollMs = 0L,
                                httpFallback = httpFallback,
                                audioCodecs =
                                    if (opusAllowed) {
                                        listOf(VoiceDictationAudioCodec.Pcm16, VoiceDictationAudioCodec.Opus)
                                    } else {
                                        listOf(VoiceDictationAudioCodec.Pcm16)
                                    },
                            ),
                    ),
            )
    }
}
