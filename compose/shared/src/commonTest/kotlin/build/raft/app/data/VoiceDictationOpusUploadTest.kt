package build.raft.app.data

import build.raft.app.data.generated.VoiceDictationClientPolicyDto
import build.raft.dictation.core.DictationAudioCodec
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import build.raft.dictation.core.DictationOpusEncoder
import build.raft.dictation.core.DictationOpusEncoderFactory
import build.raft.realtime.socket.RaftWebSocketFrame
import build.raft.realtime.socket.RaftWebSocketSession
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

// Opus dictation upload (#wg-live:#39): start frame, packet framing guard, health capability,
// PCM16 fallback paths, and one codec per WebSocket.
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceDictationOpusUploadTest {
    private val streamUrl = "wss://live-dev.holt.botiverse.build/v1/stream"
    private val healthOpus = """{"service":"holt-live","ok":true,"codecs":["pcm16","opus"]}"""
    private val healthPcmOnly = """{"service":"holt-live","ok":true,"dictation":[1,2]}"""

    // ---------------------------------------------------------------------------------------------
    // Pure contract helpers
    // ---------------------------------------------------------------------------------------------

    @Test
    fun startFrameCarriesCodecOnlyForOpus() {
        val opus = Json.parseToJsonElement(buildVoiceDictationV2StartFrame(16_000, VoiceDictationSessionMode.Tap, VoiceDictationAudioCodec.Opus)).jsonObject
        assertEquals(setOf("deck", "v", "sample_rate", "mode", "codec"), opus.keys)
        assertEquals("opus", opus["codec"]?.jsonPrimitive?.content)
        assertEquals(16_000L, opus["sample_rate"]?.jsonPrimitive?.long)

        val pcm = Json.parseToJsonElement(buildVoiceDictationV2StartFrame(16_000, VoiceDictationSessionMode.Hold, VoiceDictationAudioCodec.Pcm16)).jsonObject
        assertEquals(setOf("deck", "v", "sample_rate", "mode"), pcm.keys, "PCM16 never sends a codec key")

        assertEquals(
            buildVoiceDictationV2StartFrame(48_000, codec = VoiceDictationAudioCodec.Opus).contains("\"sample_rate\":48000"),
            true,
        )
        assertFailsWith<IllegalArgumentException> {
            buildVoiceDictationV2StartFrame(44_100, codec = VoiceDictationAudioCodec.Opus)
        }
    }

    @Test
    fun packetGuardSkipsCodecConfigEmptyOversizedAndContainerHeaders() {
        val packet = byteArrayOf(0x48, 0x01, 0x02)
        assertTrue(isVoiceDictationOpusPacketSendable(packet, isCodecConfig = false))
        assertFalse(isVoiceDictationOpusPacketSendable(packet, isCodecConfig = true), "BUFFER_FLAG_CODEC_CONFIG never sent")
        assertFalse(isVoiceDictationOpusPacketSendable(ByteArray(0), isCodecConfig = false), "empty buffers never sent")
        assertTrue(isVoiceDictationOpusPacketSendable(ByteArray(VOICE_DICTATION_OPUS_MAX_PACKET_BYTES) { 1 }, isCodecConfig = false))
        assertFalse(isVoiceDictationOpusPacketSendable(ByteArray(VOICE_DICTATION_OPUS_MAX_PACKET_BYTES + 1) { 1 }, isCodecConfig = false))
        for (magic in listOf("OpusHead", "OpusTags", "OggS")) {
            val header = (magic + "\u0001\u0001").encodeToByteArray()
            assertFalse(isVoiceDictationOpusPacketSendable(header, isCodecConfig = false), "$magic header never sent")
        }
    }

    @Test
    fun frameAccumulatorSlicesChunksIntoExactFramesAndPadsTail() {
        val frameBytes = voiceDictationOpusFrameByteSize(16_000)
        assertEquals(640, frameBytes)
        val accumulator = VoiceDictationPcmFrameAccumulator(frameBytes)
        val chunk = ByteArray(3_200) { (it % 127).toByte() }
        val frames = accumulator.push(chunk)
        assertEquals(5, frames.size)
        frames.forEachIndexed { index, frame ->
            assertContentEquals(chunk.copyOfRange(index * 640, (index + 1) * 640), frame)
        }
        assertEquals(0, accumulator.pendingBytes)
        assertTrue(accumulator.push(ByteArray(600) { 7 }).isEmpty())
        val next = accumulator.push(ByteArray(100) { 9 })
        assertEquals(1, next.size)
        assertEquals(7, next.single()[599].toInt())
        assertEquals(9, next.single()[600].toInt())
        assertEquals(60, accumulator.pendingBytes)
        val tail = accumulator.drainPadded()!!
        assertEquals(640, tail.size)
        assertEquals(9, tail[59].toInt())
        assertEquals(0, tail[60].toInt())
        assertNull(accumulator.drainPadded())
    }

    @Test
    fun healthCodecsUrlsAndCapabilityCache() {
        assertEquals(setOf("pcm16", "opus"), parseVoiceDictationHealthCodecs(healthOpus))
        assertEquals(emptySet(), parseVoiceDictationHealthCodecs(healthPcmOnly), "older server without codecs = PCM16 only")
        assertNull(parseVoiceDictationHealthCodecs("not json"))
        assertNull(parseVoiceDictationHealthCodecs(null))

        assertEquals("wss://live-dev.holt.botiverse.build", voiceDictationStreamOrigin(streamUrl))
        assertEquals("https://live-dev.holt.botiverse.build/health", voiceDictationHealthUrlForStreamUrl(streamUrl))
        assertEquals("https://h.example:8443/live/health", voiceDictationHealthUrlForStreamUrl("wss://H.example:8443/live/v1/stream?x=1"))
        assertEquals("http://localhost:8787/health", voiceDictationHealthUrlForStreamUrl("ws://localhost:8787/v1/stream"))
        assertNull(voiceDictationHealthUrlForStreamUrl("https://not-a-socket/v1/stream"))

        var now = 0L
        val cache = VoiceDictationOpusCapabilityCache(nowMillis = { now }, healthTtlMs = 1_000L)
        val origin = "wss://a"
        assertEquals(VoiceDictationOpusHostStatus.Unknown, cache.status(origin))
        cache.recordHealth(origin, null)
        assertEquals(VoiceDictationOpusHostStatus.Unknown, cache.status(origin), "unreadable health stays unknown")
        cache.recordHealth(origin, setOf("pcm16"))
        assertEquals(VoiceDictationOpusHostStatus.NoOpus, cache.status(origin))
        now = 1_000L
        assertEquals(VoiceDictationOpusHostStatus.Unknown, cache.status(origin), "health answers expire so a deploy heals")
        cache.recordHealth(origin, setOf("pcm16", "opus"))
        assertEquals(VoiceDictationOpusHostStatus.Supported, cache.status(origin))
        cache.recordRefused(origin)
        cache.recordHealth(origin, setOf("pcm16", "opus"))
        // D5 (Tenny §10): pre-ready Opus refusal expires after 10 min (600,000 ms) so deploys auto-heal.
        now = 1_000L + 600_000L - 1L
        assertEquals(VoiceDictationOpusHostStatus.Refused, cache.status(origin), "refusal stays active inside 10-min TTL")
        now = 1_000L + 600_000L
        assertEquals(VoiceDictationOpusHostStatus.Unknown, cache.status(origin), "refusal expires after 10-min TTL")
        cache.recordHealth(origin, setOf("pcm16", "opus"))
        assertEquals(VoiceDictationOpusHostStatus.Supported, cache.status(origin), "health re-enables Opus after TTL")
        assertFalse(cache.encoderFailed())
        cache.recordEncoderFailure()
        assertTrue(cache.encoderFailed())
    }

    @Test
    fun clientPolicyAudioCodecsMirrorSharedVectors() {
        // slock #17734 voiceDictationClientPolicy.vectors.json audio-codecs-* cases (dictation_opus_v0).
        val cases =
            listOf(
                null to listOf(VoiceDictationAudioCodec.Pcm16),
                """{"audioCodecs":["pcm16"]}""" to listOf(VoiceDictationAudioCodec.Pcm16),
                """{"audioCodecs":["opus","pcm16"]}""" to listOf(VoiceDictationAudioCodec.Opus, VoiceDictationAudioCodec.Pcm16),
                """{"audioCodecs":["future_codec",123,"OPUS"]}""" to listOf(VoiceDictationAudioCodec.Pcm16),
                """{"audioCodecs":["opus","future_codec","opus"]}""" to listOf(VoiceDictationAudioCodec.Opus, VoiceDictationAudioCodec.Pcm16),
                """{"audioCodecs":"opus"}""" to listOf(VoiceDictationAudioCodec.Pcm16),
                """{"audioCodecs":[]}""" to listOf(VoiceDictationAudioCodec.Pcm16),
            )
        for ((policyJson, expected) in cases) {
            val policyField = policyJson?.let { "\"clientPolicy\": $it," }.orEmpty()
            val permit =
                parseVoiceDictationV2Permit(
                    """
                    {
                      "permit": "hv2.k1.payload.sig",
                      "url": "$streamUrl",
                      $policyField
                      "expiresAt": "2026-12-01T20:00:00.000Z",
                      "maxDurationSeconds": 600,
                      "quota": {"usedSeconds": 0, "limitSeconds": 7200, "remainingSeconds": 7200, "resetsAt": "2026-12-02T00:00:00.000Z"}
                    }
                    """.trimIndent(),
                )
            assertEquals(expected, permit!!.clientPolicy.audioCodecs, "audioCodecs for $policyJson")
            assertEquals(VoiceDictationAudioCodec.Opus in expected, permit.clientPolicy.opusAllowed)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Controller: codec choice, pre-ready buffer, fallbacks
    // ---------------------------------------------------------------------------------------------

    @Test
    fun opusSessionAnnouncesCodecAndEncodesPreReadyAndLiveAudioIntoPackets() = runTest {
        val harness = Harness(backgroundScope, opusAllowed = true, health = healthOpus)
        harness.start()
        runCurrent() // mic live before chunks arrive
        harness.recorder.emit(ByteArray(3_200) { 1 })
        harness.recorder.emit(ByteArray(3_200) { 2 })
        harness.permitApi.release()
        runCurrent()

        val ws = harness.sockets.single()
        val start = Json.parseToJsonElement(ws.sentText.single()).jsonObject
        assertEquals("opus", start["codec"]?.jsonPrimitive?.content)
        assertEquals(listOf("https://live-dev.holt.botiverse.build/health"), harness.probe.urls)
        assertTrue(ws.sentBinary.isEmpty(), "nothing goes out before ready")

        ws.push("""{"deck":"ready"}""")
        runCurrent()
        harness.recorder.emit(ByteArray(3_200) { 3 })
        runCurrent()
        harness.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()

        // Pre-ready + live chunks went through the encoder; the tail flush lands before `stop`.
        assertEquals(listOf(1, 2, 3), harness.encoders.single().encodedFirstBytes)
        assertTrue(ws.sentBinary.isNotEmpty())
        assertTrue(ws.sentBinary.all { FakeEncoder.isPacket(it) }, "no raw PCM mixed into an Opus stream")
        assertEquals(FakeEncoder.FLUSH_MARK, ws.sentBinary.last()[1])
        assertTrue(ws.sentText.last().contains("\"stop\""))

        ws.push("""{"deck":"done"}""")
        runCurrent()
        val summary = harness.summaries.single()
        assertEquals(VoiceDictationAudioCodec.Opus, summary.audioCodec)
        assertEquals(9_600L, summary.pcmAudioBytes)
        assertEquals(ws.sentBinary.sumOf { it.size }.toLong(), summary.wireAudioBytes)
        assertTrue(summary.wireAudioBytes < summary.pcmAudioBytes)
        assertNull(summary.codecFallback)
        val attrs = voiceDictationSessionTraceAttrs(summary)
        assertEquals("opus", attrs["audio_codec"]?.jsonPrimitive?.content)
        assertEquals(summary.wireAudioBytes, attrs["wire_audio_bytes"]?.jsonPrimitive?.long)
        assertFalse("codec_fallback" in attrs)
        assertTrue(harness.encoders.single().released)
    }

    @Test
    fun healthWithoutOpusUploadsPcmWithoutCodecKey() = runTest {
        val harness = Harness(backgroundScope, opusAllowed = true, health = healthPcmOnly)
        harness.start()
        runCurrent() // mic live before chunks arrive
        harness.recorder.emit(ByteArray(3_200) { 5 })
        harness.permitApi.release()
        runCurrent()
        val ws = harness.sockets.single()
        assertFalse("codec" in Json.parseToJsonElement(ws.sentText.single()).jsonObject)
        ws.push("""{"deck":"ready"}""")
        runCurrent()
        assertContentEquals(ByteArray(3_200) { 5 }, ws.sentBinary.single())
        assertTrue(harness.encoders.isEmpty(), "no encoder is created for a PCM16 host")

        harness.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        ws.push("""{"deck":"done"}""")
        runCurrent()
        val summary = harness.summaries.single()
        assertEquals(VoiceDictationAudioCodec.Pcm16, summary.audioCodec)
        assertEquals(VoiceDictationCodecFallbackReason.HealthNoOpus, summary.codecFallback)
        assertEquals(3_200L, summary.wireAudioBytes)
        assertEquals("health_no_opus", voiceDictationSessionTraceAttrs(summary)["codec_fallback"]?.jsonPrimitive?.content)
    }

    @Test
    fun protocolErrorBeforeReadyRedialsOnceWithPcmAndRemembersTheHost() = runTest {
        val harness = Harness(backgroundScope, opusAllowed = true, health = healthOpus)
        harness.start()
        runCurrent() // mic live before chunks arrive
        harness.recorder.emit(ByteArray(3_200) { 1 })
        harness.permitApi.release()
        runCurrent()

        val refused = harness.sockets.single()
        assertTrue(refused.sentText.single().contains("\"codec\":\"opus\""))
        refused.push("""{"deck":"error","code":"protocol_error","message":"invalid control frame"}""")
        runCurrent()
        // D2: redialing PCM16 after 101 handshake mints a fresh single-use permit.
        harness.permitApi.release()
        runCurrent()

        assertEquals(2, harness.permitApi.requestCount, "fresh permit minted for PCM16 redial")
        assertEquals(2, harness.sockets.size, "redialled once")
        assertEquals(VOICE_DICTATION_CLOSE_REASON_CODEC_FALLBACK, refused.closeReason)
        assertTrue(refused.sentBinary.isEmpty())
        assertTrue(harness.encoders.single().released, "the refused attempt's encoder is released")
        val pcm = harness.sockets[1]
        assertFalse("codec" in Json.parseToJsonElement(pcm.sentText.single()).jsonObject)
        harness.recorder.emit(ByteArray(3_200) { 2 })
        pcm.push("""{"deck":"ready"}""")
        runCurrent()
        assertEquals(2, pcm.sentBinary.size)
        assertContentEquals(ByteArray(3_200) { 1 }, pcm.sentBinary[0], "the PCM pre-ready buffer survives the redial")
        assertTrue(pcm.sentBinary.none { FakeEncoder.isPacket(it) })
        assertEquals(VoiceDictationOpusHostStatus.Refused, harness.cache.status("wss://live-dev.holt.botiverse.build"))

        harness.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        pcm.push("""{"deck":"done"}""")
        runCurrent()
        assertEquals(VoiceDictationCodecFallbackReason.StartRefused, harness.summaries.single().codecFallback)

        // The next session on the same host goes straight to PCM16: no probe, no encoder, one socket.
        harness.start()
        harness.permitApi.release()
        runCurrent()
        assertEquals(3, harness.sockets.size)
        assertFalse(harness.sockets[2].sentText.single().contains("codec"))
        assertEquals(1, harness.probe.urls.size)
        assertEquals(1, harness.encoders.size)
    }

    @Test
    fun close4003BeforeReadyRedialsOnceWithPcmAndFreshPermit() = runTest {
        val harness = Harness(backgroundScope, opusAllowed = true, health = healthOpus)
        harness.start()
        runCurrent()
        harness.recorder.emit(ByteArray(3_200) { 4 })
        harness.permitApi.release()
        runCurrent()

        val refused = harness.sockets.single()
        assertTrue(refused.sentText.single().contains("\"codec\":\"opus\""))
        refused.closeFromServer(code = 4003)
        runCurrent()
        harness.permitApi.release()
        runCurrent()

        assertEquals(2, harness.permitApi.requestCount, "fresh permit minted for PCM16 redial after 4003")
        assertEquals(2, harness.sockets.size)
        val pcm = harness.sockets[1]
        assertFalse("codec" in Json.parseToJsonElement(pcm.sentText.single()).jsonObject)
        assertEquals(VoiceDictationOpusHostStatus.Refused, harness.cache.status("wss://live-dev.holt.botiverse.build"))
        pcm.push("""{"deck":"ready"}""")
        runCurrent()
        assertEquals(1, pcm.sentBinary.size)
        assertContentEquals(ByteArray(3_200) { 4 }, pcm.sentBinary.single())

        harness.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        pcm.push("""{"deck":"done"}""")
        runCurrent()
        assertEquals(VoiceDictationCodecFallbackReason.StartRefused, harness.summaries.single().codecFallback)
    }

    @Test
    fun protocolErrorAfterReadyFailsSessionWithoutPoisoningOriginOpusCache() = runTest {
        val harness = Harness(backgroundScope, opusAllowed = true, health = healthOpus)
        harness.start()
        harness.permitApi.release()
        runCurrent()
        val ws = harness.sockets.single()
        ws.push("""{"deck":"ready"}""")
        harness.recorder.emit(ByteArray(3_200) { 1 })
        runCurrent()
        ws.push("""{"deck":"error","code":"protocol_error","message":"invalid opus packet"}""")
        runCurrent()
        assertEquals(1, harness.sockets.size, "audio already went out: no silent redial")
        // D4 (Tenny §10): post-ready protocol_error fails closed without marking the origin Opus-unsupported.
        assertEquals(VoiceDictationOpusHostStatus.Supported, harness.cache.status("wss://live-dev.holt.botiverse.build"))
    }

    @Test
    fun noEncoderOrPermitWithoutOpusKeepsPcmWithoutProbing() = runTest {
        val noEncoder = Harness(backgroundScope, opusAllowed = true, health = healthOpus, registerEncoder = false)
        noEncoder.start()
        noEncoder.permitApi.release()
        runCurrent()
        assertFalse(noEncoder.sockets.single().sentText.single().contains("codec"))
        assertTrue(noEncoder.probe.urls.isEmpty())
        noEncoder.sockets.single().push("""{"deck":"ready"}""")
        runCurrent()
        noEncoder.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        noEncoder.sockets.single().push("""{"deck":"done"}""")
        runCurrent()
        assertEquals(VoiceDictationCodecFallbackReason.EncoderUnavailable, noEncoder.summaries.single().codecFallback)

        val flagOff = Harness(backgroundScope, opusAllowed = false, health = healthOpus)
        flagOff.start()
        flagOff.permitApi.release()
        runCurrent()
        assertFalse(flagOff.sockets.single().sentText.single().contains("codec"))
        assertTrue(flagOff.probe.urls.isEmpty())
        assertTrue(flagOff.encoders.isEmpty())
        flagOff.sockets.single().push("""{"deck":"ready"}""")
        runCurrent()
        flagOff.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        flagOff.sockets.single().push("""{"deck":"done"}""")
        runCurrent()
        val summary = flagOff.summaries.single()
        assertEquals(VoiceDictationAudioCodec.Pcm16, summary.audioCodec)
        assertNull(summary.codecFallback, "a permit without opus is not a fallback")
        assertEquals("pcm16", voiceDictationSessionTraceAttrs(summary)["audio_codec"]?.jsonPrimitive?.content)
    }

    @Test
    fun unreadableHealthFallsBackToPcmAndEncoderCreationFailureToo() = runTest {
        val unreadable = Harness(backgroundScope, opusAllowed = true, health = null)
        unreadable.start()
        unreadable.permitApi.release()
        runCurrent()
        assertFalse(unreadable.sockets.single().sentText.single().contains("codec"))

        val brokenEncoder = Harness(backgroundScope, opusAllowed = true, health = healthOpus, encoderCreateFails = true)
        brokenEncoder.start()
        brokenEncoder.permitApi.release()
        runCurrent()
        assertFalse(brokenEncoder.sockets.single().sentText.single().contains("codec"))
        brokenEncoder.sockets.single().push("""{"deck":"ready"}""")
        runCurrent()
        brokenEncoder.controller.stop(VoiceDictationStopReason.Button)
        runCurrent()
        brokenEncoder.sockets.single().push("""{"deck":"done"}""")
        runCurrent()
        assertEquals(VoiceDictationCodecFallbackReason.EncoderUnavailable, brokenEncoder.summaries.single().codecFallback)
    }

    @Test
    fun directCoreAudioSourceAndOpusEncoderFactoryWorkForNewEngineAndLegacyRollback() = runTest {
        for (useLegacy in listOf(false, true)) {
            val socket = Socket()
            val permitApi = GatedPermitApi(streamUrl, opusAllowed = true)
            var onChunkCallback: ((ByteArray, Float?) -> Unit)? = null
            val directAudioSource =
                object : DictationAudioSource {
                    override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult {
                        onChunkCallback = onChunk
                        return DictationAudioStartResult.Started
                    }

                    override suspend fun stop() {
                        onChunkCallback = null
                    }
                }
            var encoderReleased = false
            val directEncoderFactory =
                DictationOpusEncoderFactory { rate ->
                    object : DictationOpusEncoder {
                        override val codec: DictationAudioCodec = DictationAudioCodec.Opus
                        override val wireSampleRateHz: Int = rate

                        override fun encode(pcm16LeMono: ByteArray): List<ByteArray> =
                            listOf(byteArrayOf(FakeEncoder.PACKET_MARK, pcm16LeMono.first()))

                        override fun flush(): List<ByteArray> =
                            listOf(byteArrayOf(FakeEncoder.PACKET_MARK, FakeEncoder.FLUSH_MARK))

                        override fun release() {
                            encoderReleased = true
                        }
                    }
                }
            val controller =
                VoiceDictationV2Controller(
                    permitApi = permitApi,
                    streamConnector = VoiceDictationV2StreamClient { _, _ -> socket },
                    scope = backgroundScope,
                    stopPostRollMs = 0L,
                    minRecordingMs = 0L,
                    codecCapabilityProbe = RecordingProbe(healthOpus),
                    opusCapabilityCache = VoiceDictationOpusCapabilityCache(nowMillis = { 0L }),
                    encoderDispatcher = null,
                    useLegacyController = useLegacy,
                    audioSourceProvider = { directAudioSource },
                    opusEncoderFactoryProvider = { directEncoderFactory },
                )

            controller.start(
                serverId = "srv-direct-$useLegacy",
                onComposerUpdate = {},
            )
            runCurrent()
            permitApi.release()
            runCurrent()

            assertEquals(1, socket.sentText.size, "useLegacy=$useLegacy")
            assertTrue(socket.sentText.single().contains("\"codec\":\"opus\""), "useLegacy=$useLegacy")

            socket.push("""{"deck":"ready"}""")
            runCurrent()

            onChunkCallback?.invoke(ByteArray(3_200) { 0x11 }, 0.5f)
            runCurrent()
            assertEquals(1, socket.sentBinary.size, "useLegacy=$useLegacy")
            assertContentEquals(byteArrayOf(FakeEncoder.PACKET_MARK, 0x11), socket.sentBinary.single())

            controller.stop(VoiceDictationStopReason.Button)
            runCurrent()
            socket.push("""{"deck":"done"}""")
            runCurrent()

            assertTrue(encoderReleased, "useLegacy=$useLegacy")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Fakes
    // ---------------------------------------------------------------------------------------------

    private inner class Harness(
        scope: CoroutineScope,
        opusAllowed: Boolean, // permit clientPolicy.audioCodecs includes opus
        health: String?,
        registerEncoder: Boolean = true,
        encoderCreateFails: Boolean = false,
    ) {
        val recorder = Recorder()
        val permitApi = GatedPermitApi(streamUrl, opusAllowed = opusAllowed)
        val sockets = mutableListOf<Socket>()
        val encoders = mutableListOf<FakeEncoder>()
        val summaries = mutableListOf<VoiceDictationSessionSummary>()
        val probe = RecordingProbe(health)
        val cache = VoiceDictationOpusCapabilityCache()
        val controller: VoiceDictationV2Controller

        init {
            val factory =
                VoiceDictationAudioEncoderFactory { rate ->
                    if (encoderCreateFails) null else FakeEncoder(rate).also { encoders += it }
                }
            controller =
                VoiceDictationV2Controller(
                    permitApi = permitApi,
                    streamConnector = VoiceDictationV2StreamClient { _, _ -> Socket().also { sockets += it } },
                    scope = scope,
                    audioRecorderProvider = { recorder },
                    stopPostRollMs = 0L,
                    minRecordingMs = 0L,
                    onSessionTelemetry = { _, summary -> summaries += summary },
                    audioEncoderFactoryProvider = { if (registerEncoder) factory else null },
                    codecCapabilityProbe = probe,
                    opusCapabilityCache = cache,
                    encoderDispatcher = null,
                )
        }

        fun start() {
            controller.start(serverId = "srv-opus", onComposerUpdate = {})
        }
    }

    private class RecordingProbe(private val body: String?) : VoiceDictationCodecCapabilityProbe {
        val urls = mutableListOf<String>()

        override suspend fun fetchHealthBody(healthUrl: String): String? {
            urls += healthUrl
            return body
        }
    }

    /** Maps each 3200-byte chunk to one short packet `[0x7E, firstByte]`; flush emits `[0x7E, FLUSH_MARK]`. */
    private class FakeEncoder(override val wireSampleRateHz: Int) : VoiceDictationAudioEncoder {
        override val codec: VoiceDictationAudioCodec = VoiceDictationAudioCodec.Opus
        val encodedFirstBytes = mutableListOf<Int>()
        var released = false

        override fun encode(pcm16LeMono: ByteArray): List<ByteArray> {
            encodedFirstBytes += pcm16LeMono.first().toInt()
            return listOf(byteArrayOf(PACKET_MARK, pcm16LeMono.first()))
        }

        override fun flush(): List<ByteArray> = listOf(byteArrayOf(PACKET_MARK, FLUSH_MARK))

        override fun release() {
            released = true
        }

        companion object {
            const val PACKET_MARK: Byte = 0x7E
            const val FLUSH_MARK: Byte = 0x55

            fun isPacket(bytes: ByteArray): Boolean = bytes.size == 2 && bytes[0] == PACKET_MARK
        }
    }

    private class Recorder : RaftVoiceDictationAudioRecorder {
        private var onChunk: ((ByteArray) -> Unit)? = null

        override suspend fun start(
            onPcmChunk: (ByteArray) -> Unit,
            onAudioLevel: (Float) -> Unit,
        ): VoiceDictationAudioStartResult {
            onChunk = onPcmChunk
            return VoiceDictationAudioStartResult.Started
        }

        override suspend fun stop() {
            onChunk = null
        }

        fun emit(bytes: ByteArray) {
            onChunk?.invoke(bytes)
        }
    }

    private class GatedPermitApi(
        private val url: String,
        private val opusAllowed: Boolean,
    ) : VoiceDictationV2PermitApi {
        private var gate = CompletableDeferred<Unit>()
        var requestCount: Int = 0
            private set

        fun release() {
            gate.complete(Unit)
        }

        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome {
            requestCount += 1
            gate.await()
            gate = CompletableDeferred()
            return VoiceDictationV2PermitOutcome.Issued(
                permit =
                    VoiceDictationV2Permit(
                        permit = "hv2.k1.payload.sig",
                        url = url,
                        fallbackUrl = null,
                        expiresAtIso = "2026-12-01T20:01:00.000Z",
                        expiresAtEpochMs = 1_796_158_860_000L,
                        maxDurationSeconds = 600,
                        quota =
                            VoiceDictationV2Quota(
                                usedSeconds = 0,
                                limitSeconds = 7200,
                                remainingSeconds = 7200,
                                resetsAtIso = "2026-12-02T00:00:00.000Z",
                                resetsAtEpochMs = 1_796_169_600_000L,
                            ),
                        quotaDegraded = false,
                        sessionId = null,
                        traceId = null,
                        streamUrlSource = null,
                        clientPolicy =
                            resolveVoiceDictationClientPolicy(
                                dto = VoiceDictationClientPolicyDto(audioCodecs = if (opusAllowed) listOf("opus", "pcm16") else listOf("pcm16")),
                                hasFallbackUrl = false,
                            ),
                    ),
            )
        }
    }

    private class Socket : RaftWebSocketSession {
        private val toClient = Channel<RaftWebSocketFrame>(Channel.UNLIMITED)
        override val incoming: ReceiveChannel<RaftWebSocketFrame> = toClient
        override var closeCode: Int? = null
            private set
        val sentText = mutableListOf<String>()
        val sentBinary = mutableListOf<ByteArray>()
        var closeReason: String? = null

        override suspend fun send(text: String) {
            sentText += text
        }

        override suspend fun sendBinary(bytes: ByteArray) {
            sentBinary += bytes.copyOf()
        }

        override suspend fun close(code: Int, reason: String) {
            if (closeReason == null) closeReason = reason
            toClient.close()
        }

        fun push(text: String) {
            toClient.trySend(RaftWebSocketFrame.Text(text))
        }

        fun closeFromServer(code: Int? = null) {
            closeCode = code
            toClient.close()
        }
    }
}
