package build.raft.app.data

import build.raft.dictation.core.DictationAudioCodec
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import build.raft.dictation.core.DictationCaptureProfile
import build.raft.dictation.core.DictationError
import build.raft.dictation.core.DictationErrorCode
import build.raft.dictation.core.DictationHttpResponse
import build.raft.dictation.core.DictationHttpTransport
import build.raft.dictation.core.DictationLogger
import build.raft.dictation.core.DictationOpusEncoder
import build.raft.dictation.core.DictationOpusEncoderFactory
import build.raft.dictation.core.DictationPermit
import build.raft.dictation.core.DictationPermitMode
import build.raft.dictation.core.DictationPermitProvider
import build.raft.dictation.core.DictationPermitRequest
import build.raft.dictation.core.DictationPermitResult
import build.raft.dictation.core.DictationQuota
import build.raft.dictation.core.DictationSessionMode
import build.raft.dictation.core.DictationSocketEvent
import build.raft.dictation.core.DictationStreamSocket
import build.raft.dictation.core.DictationStreamTransport
import build.raft.dictation.core.stripDictationStreamUrlTraceParam
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// Adapters bridging :shared-data's Raft permit API, WebSocket connector, Ktor HTTP uploader/probe,
// platform audio recorder/encoder, and diagnostic logger into :dictation-core's host-agnostic ports.

private val adapterJson = Json { ignoreUnknownKeys = true }
private val EMPTY_AUDIO_CHUNK = ByteArray(0)
internal const val VOICE_DICTATION_DIAGNOSTIC_LOG_TAG: String = "RaftVoiceDictation"

internal fun VoiceDictationV2Owner.toConversationKey(): String =
    "$serverId|${channelId.orEmpty()}|${threadId.orEmpty()}"

internal class RaftDictationSessionTag(
    val owner: VoiceDictationV2Owner,
    val draftBefore: String?,
    val draftAfter: String?,
    val contactHints: List<String>?,
    val span: VoiceDictationComposerSpan,
    val onComposerUpdate: (VoiceDictationComposerUpdate) -> Unit,
    val startedAtMs: Long,
    val requestedCaptureProfile: DictationCaptureProfile = DictationCaptureProfile.Raw,
) {
    // Protected by VoiceDictationV2Controller's appLock.
    var transcriptCapture: DictationTranscriptCapture = DictationTranscriptCapture()
    var sessionId: String? = null
    var connectedAtMs: Long? = null
    var firstPartialAtMs: Long? = null
    var usedFallback: Boolean = false
    var activeCaptureProfile: DictationCaptureProfile? = null
}

internal fun VoiceDictationV2Quota.toCoreQuota(): DictationQuota =
    DictationQuota(
        usedSeconds = usedSeconds,
        limitSeconds = limitSeconds,
        remainingSeconds = remainingSeconds,
        resetsAtIso = resetsAtIso,
        resetsAtEpochMs = resetsAtEpochMs,
    )

internal fun DictationQuota.toV2Quota(): VoiceDictationV2Quota =
    VoiceDictationV2Quota(
        usedSeconds = usedSeconds,
        limitSeconds = limitSeconds,
        remainingSeconds = remainingSeconds,
        resetsAtIso = resetsAtIso,
        resetsAtEpochMs = resetsAtEpochMs,
    )

internal fun VoiceDictationV2Permit.toCorePermit(): DictationPermit =
    DictationPermit(
        token = permit,
        url = url,
        fallbackUrl = fallbackUrl,
        expiresAtIso = expiresAtIso,
        expiresAtMs = expiresAtEpochMs,
        maxDurationSeconds = maxDurationSeconds,
        capReason = null,
        quota = quota.toCoreQuota(),
        quotaDegraded = quotaDegraded,
        sessionId = sessionId,
        traceId = traceId,
        streamUrlSource = streamUrlSource,
        policy = clientPolicy,
        reusable = reusable,
        ttlMs = ttlMs,
    )

internal fun VoiceDictationV2PermitFailure.toCoreError(): DictationError =
    when {
        isVoiceDictationReusableDisabled(this) ->
            DictationError(
                code = DictationErrorCode.ReusableDisabled,
                isNetworkFailure = false,
                fromPermit = true,
                opaqueCause = this,
            )
        isVoiceDictationHttpFallbackDisabled(this) ->
            DictationError(
                code = DictationErrorCode.HttpFallbackDisabled,
                isNetworkFailure = false,
                fromPermit = true,
                opaqueCause = this,
            )
        this is VoiceDictationV2PermitFailure.Disabled ->
            DictationError(
                code = DictationErrorCode.Disabled,
                isNetworkFailure = false,
                fromPermit = true,
                opaqueCause = this,
            )
        this is VoiceDictationV2PermitFailure.RateLimited ->
            DictationError(
                code = DictationErrorCode.RateLimited,
                retryAfterSeconds = retryAfterSeconds,
                isNetworkFailure = false,
                fromPermit = true,
                opaqueCause = this,
            )
        this is VoiceDictationV2PermitFailure.QuotaExceeded ->
            DictationError(
                code = DictationErrorCode.QuotaExceeded,
                retryAfterSeconds = retryAfterSeconds,
                isNetworkFailure = false,
                fromPermit = true,
                opaqueCause = this,
            )
        this is VoiceDictationV2PermitFailure.Unavailable ->
            DictationError(
                code = DictationErrorCode.Unavailable,
                isNetworkFailure = false,
                fromPermit = true,
                opaqueCause = this,
            )
        this is VoiceDictationV2PermitFailure.InvalidRequest ->
            DictationError(
                code = DictationErrorCode.InvalidRequest,
                isNetworkFailure = false,
                fromPermit = true,
                opaqueCause = this,
            )
        this is VoiceDictationV2PermitFailure.Failed ->
            DictationError(
                code = DictationErrorCode.Failed,
                reason = serverMessage,
                isNetworkFailure = isNetworkFailure(),
                fromPermit = true,
                opaqueCause = this,
            )
        else ->
            DictationError(
                code = DictationErrorCode.Failed,
                isNetworkFailure = false,
                fromPermit = true,
                opaqueCause = this,
            )
    }

internal fun mapDictationErrorToV2Error(error: DictationError): VoiceDictationV2Error {
    error.streamErrorCode?.let { streamCode ->
        return VoiceDictationV2Error.StreamError(
            code = streamCode.toVoiceDictationV2ErrorCode(),
            message = error.streamErrorMessage,
        )
    }
    (error.opaqueCause as? VoiceDictationV2PermitFailure)?.let { failure ->
        return VoiceDictationV2Error.PermitRefused(failure)
    }
    if (error.fromAudioCapture) {
        return VoiceDictationV2Error.AudioCaptureFailed(error.reason)
    }
    if (error.fromPermit) {
        val failure =
            when (error.code) {
                DictationErrorCode.Disabled -> VoiceDictationV2PermitFailure.Disabled()
                DictationErrorCode.InvalidRequest -> VoiceDictationV2PermitFailure.InvalidRequest()
                DictationErrorCode.QuotaExceeded ->
                    VoiceDictationV2PermitFailure.QuotaExceeded(retryAfterSeconds = error.retryAfterSeconds)
                DictationErrorCode.RateLimited ->
                    VoiceDictationV2PermitFailure.RateLimited(retryAfterSeconds = error.retryAfterSeconds)
                DictationErrorCode.Unavailable -> VoiceDictationV2PermitFailure.Unavailable()
                else ->
                    VoiceDictationV2PermitFailure.Failed(
                        code = if (error.isNetworkFailure) "voice_dictation_network_error" else null,
                        serverMessage = error.reason,
                    )
            }
        return VoiceDictationV2Error.PermitRefused(failure)
    }
    return when (error.code) {
        DictationErrorCode.MicPermission -> VoiceDictationV2Error.PermissionDenied
        DictationErrorCode.MicNone -> VoiceDictationV2Error.DeviceUnavailable
        DictationErrorCode.MicSilent -> VoiceDictationV2Error.MicrophoneSilent
        DictationErrorCode.MicUnsupported -> VoiceDictationV2Error.AudioCaptureFailed(error.reason)
        else ->
            VoiceDictationV2Error.ConnectionLost(
                reason = error.reason,
                isNetworkFailure = error.isNetworkFailure,
            )
    }
}

internal class RaftDictationPermitProvider(
    private val permitApi: VoiceDictationV2PermitApi,
) : DictationPermitProvider {
    override suspend fun requestPermit(request: DictationPermitRequest): DictationPermitResult {
        val tag = request.sessionTag as? RaftDictationSessionTag
        // D7: enforce Raft's 9-language allowlist in the Raft permit adapter while keeping the original
        // tag shape (e.g. "en-US") when allowed so downstream request builders normalize it cleanly.
        val allowedLanguage = request.language?.takeIf { normalizeVoiceDictationLanguage(it) != null }
        val outcome =
            when {
                request.mode == DictationPermitMode.Ws && request.reusable ->
                    permitApi.requestReusablePermit(serverId = request.scopeKey)
                request.mode == DictationPermitMode.Ws ->
                    if (request.resumeToken != null) {
                        permitApi.requestPermit(
                            serverId = request.scopeKey,
                            language = allowedLanguage,
                            channelId = tag?.owner?.channelId,
                            draftBefore = tag?.draftBefore,
                            draftAfter = tag?.draftAfter,
                            contactHints = tag?.contactHints,
                            resumeToken = request.resumeToken,
                        )
                    } else {
                        permitApi.requestPermit(
                            serverId = request.scopeKey,
                            language = allowedLanguage,
                            channelId = tag?.owner?.channelId,
                            draftBefore = tag?.draftBefore,
                            draftAfter = tag?.draftAfter,
                            contactHints = tag?.contactHints,
                        )
                    }
                else ->
                    permitApi.requestHttpFallbackPermit(
                        serverId = request.scopeKey,
                        language = allowedLanguage,
                        channelId = tag?.owner?.channelId,
                        supersedesSessionId = request.supersedesSessionId,
                    )
            }
        return when (outcome) {
            is VoiceDictationV2PermitOutcome.Issued ->
                DictationPermitResult.Issued(
                    permit = outcome.permit.toCorePermit(),
                    traceId = outcome.traceId,
                    usedCallerContextFallback = outcome.usedCallerContextFallback,
                )
            is VoiceDictationV2PermitOutcome.Refused ->
                DictationPermitResult.Refused(
                    error = outcome.failure.toCoreError(),
                    networkFailure = outcome.failure.isNetworkFailure(),
                    opaqueRefusal = outcome.failure,
                )
        }
    }
}

internal class RaftDictationStreamTransport(
    private val streamConnector: VoiceDictationV2StreamConnector,
) : DictationStreamTransport {
    override suspend fun open(url: String, headers: Map<String, String>): DictationStreamSocket {
        val auth = headers["Authorization"] ?: headers.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }?.value
        val permit = auth?.removePrefix("Bearer ") ?: ""
        val (baseUrl, traceId) = stripDictationStreamUrlTraceParam(url)
        val connection =
            streamConnector.connect(
                url = baseUrl,
                permit = permit,
                traceId = traceId,
            )
        return RaftDictationStreamSocket(connection)
    }
}

private class RaftDictationStreamSocket(
    private val connection: VoiceDictationV2StreamConnection,
) : DictationStreamSocket {
    override val events: Flow<DictationSocketEvent> =
        connection.rawSocketEvents ?: connection.events.map { event ->
            when (event) {
                is VoiceDictationV2StreamEvent.Frame ->
                    DictationSocketEvent.Text(encodeV2ServerFrameForEngine(event.frame))
                is VoiceDictationV2StreamEvent.Closed ->
                    DictationSocketEvent.Closed(
                        code = event.closeCode,
                        reason = null,
                        causeMessage = event.causeMessage,
                        unexpected = event.unexpected,
                    )
            }
        }

    override suspend fun sendText(text: String): Boolean {
        val root = runCatching { adapterJson.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return false
        val deck = (root["deck"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull ?: return false
        return when (deck) {
            "start" -> {
                if ("resume" in root) {
                    // Never fall through to plain `sendStart` when a resume `start` fails to send:
                    // rebuilding without `"resume"` would open a fresh server segment while the engine
                    // treats its `ready` as resumed and replays audio into it.
                    return connection.sendRawStart(text)
                }
                if ("language" in root || "context" in root) {
                    if (connection.sendRawStart(text)) return true
                }
                val sampleRate = (root["sample_rate"] as? JsonPrimitive)?.intOrNull ?: return false
                val modeWire = (root["mode"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull
                val mode = DictationSessionMode.entries.firstOrNull { it.wire == modeWire } ?: DictationSessionMode.Tap
                val codecWire = (root["codec"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull
                val codec =
                    if (codecWire != null) {
                        DictationAudioCodec.entries.firstOrNull { it.wire == codecWire } ?: DictationAudioCodec.Pcm16
                    } else {
                        DictationAudioCodec.Pcm16
                    }
                if (codec == DictationAudioCodec.Pcm16) {
                    connection.sendStart(sampleRateHz = sampleRate, mode = mode)
                } else {
                    connection.sendStart(sampleRateHz = sampleRate, mode = mode, codec = codec)
                }
            }
            "metrics" -> connection.sendMetrics(text)
            "stop" -> connection.sendStop()
            else -> false
        }
    }

    override suspend fun sendBinary(bytes: ByteArray): Boolean = connection.sendAudio(bytes)

    override suspend fun close(code: Int, reason: String) {
        connection.close(code = code, reason = reason)
    }
}

private fun encodeV2ServerFrameForEngine(frame: VoiceDictationV2ServerFrame): String =
    when (frame) {
        VoiceDictationV2ServerFrame.Ready -> """{"deck":"ready"}"""
        VoiceDictationV2ServerFrame.Done -> """{"deck":"done"}"""
        is VoiceDictationV2ServerFrame.Text ->
            buildJsonObject {
                put("deck", "text")
                put("text", frame.text)
                put("stable_len", frame.stableLen)
                if (frame.refined) put("refined", true)
            }.toString()
        is VoiceDictationV2ServerFrame.Error ->
            buildJsonObject {
                put("deck", "error")
                put("code", frame.code.wireCode)
                frame.message?.let { put("message", it) }
            }.toString()
    }

internal class RaftDictationHttpTransport(
    private val httpUploader: VoiceDictationHttpUploader?,
    private val codecCapabilityProbe: VoiceDictationCodecCapabilityProbe?,
) : DictationHttpTransport {
    override suspend fun post(
        url: String,
        headers: List<Pair<String, String>>,
        body: ByteArray,
        timeoutMs: Long,
    ): DictationHttpResponse {
        val uploader = requireNotNull(httpUploader) { "HTTP fallback uploader is not configured" }
        var permit = ""
        var contentType = VOICE_DICTATION_HTTP_CONTENT_TYPE_PCM
        val extra = ArrayList<Pair<String, String>>(headers.size)
        for ((name, value) in headers) {
            when {
                name.equals("Authorization", ignoreCase = true) -> permit = value.removePrefix("Bearer ")
                name.equals("Content-Type", ignoreCase = true) -> contentType = value
                else -> extra += name to value
            }
        }
        val response =
            uploader.upload(
                url = url,
                permit = permit,
                request = VoiceDictationHttpFallbackRequest(contentType = contentType, headers = extra, body = body),
            )
        return DictationHttpResponse(status = response.statusCode, headers = response.headers, bodyText = response.bodyText)
    }

    override suspend fun get(
        url: String,
        timeoutMs: Long,
    ): DictationHttpResponse? {
        val probe = codecCapabilityProbe ?: return null
        val body = probe.fetchHealthBody(url) ?: return null
        return DictationHttpResponse(status = 200, bodyText = body)
    }
}

internal class RaftDictationAudioSource(
    private val recorder: RaftVoiceDictationAudioRecorder,
) : DictationAudioSource {
    override val sampleRateHz: Int
        get() = recorder.sampleRateHz

    override fun hasPermission(): Boolean = recorder.hasRecordAudioPermission()

    override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult =
        when (
            val result =
                recorder.start(
                    onPcmChunk = { bytes -> onChunk(bytes, null) },
                    onAudioLevel = { level -> onChunk(EMPTY_AUDIO_CHUNK, level) },
                )
        ) {
            VoiceDictationAudioStartResult.Started -> DictationAudioStartResult.Started
            VoiceDictationAudioStartResult.PermissionDenied -> DictationAudioStartResult.PermissionDenied
            VoiceDictationAudioStartResult.DeviceUnavailable -> DictationAudioStartResult.DeviceUnavailable
            is VoiceDictationAudioStartResult.Failed -> DictationAudioStartResult.Failed(result.reason)
        }

    override suspend fun stop() {
        recorder.stop()
    }
}

internal class RaftDictationOpusEncoderFactory(
    private val factory: VoiceDictationAudioEncoderFactory,
) : DictationOpusEncoderFactory {
    override fun createOpusEncoder(inputSampleRateHz: Int): DictationOpusEncoder? {
        val encoder = factory.createOpusEncoder(inputSampleRateHz) ?: return null
        return object : DictationOpusEncoder {
            override val codec: DictationAudioCodec
                get() = encoder.codec
            override val wireSampleRateHz: Int
                get() = encoder.wireSampleRateHz

            override fun encode(pcm16LeMono: ByteArray): List<ByteArray> = encoder.encode(pcm16LeMono)

            override fun flush(): List<ByteArray> = encoder.flush()

            override fun release() = encoder.release()
        }
    }
}

/** Adapts a direct `:dictation-core` [DictationAudioSource] for the frozen one-release legacy controller rollback. */
internal class LegacyDictationAudioRecorderAdapter(
    private val audioSource: DictationAudioSource,
) : RaftVoiceDictationAudioRecorder {
    override val sampleRateHz: Int
        get() = audioSource.sampleRateHz

    override fun hasRecordAudioPermission(): Boolean = audioSource.hasPermission()

    override suspend fun start(
        onPcmChunk: (ByteArray) -> Unit,
        onAudioLevel: (Float) -> Unit,
    ): VoiceDictationAudioStartResult =
        when (
            val result =
                audioSource.start { pcm16, level ->
                    if (level != null) onAudioLevel(level)
                    if (pcm16.isNotEmpty()) onPcmChunk(pcm16)
                }
        ) {
            DictationAudioStartResult.Started -> VoiceDictationAudioStartResult.Started
            DictationAudioStartResult.PermissionDenied -> VoiceDictationAudioStartResult.PermissionDenied
            DictationAudioStartResult.DeviceUnavailable -> VoiceDictationAudioStartResult.DeviceUnavailable
            is DictationAudioStartResult.Failed -> VoiceDictationAudioStartResult.Failed(result.reason)
        }

    override suspend fun stop() {
        audioSource.stop()
    }
}

/** Adapts a direct `:dictation-core` [DictationOpusEncoderFactory] for the frozen one-release legacy controller rollback. */
internal class LegacyDictationOpusEncoderFactoryAdapter(
    private val factory: DictationOpusEncoderFactory,
) : VoiceDictationAudioEncoderFactory {
    override fun createOpusEncoder(inputSampleRateHz: Int): VoiceDictationAudioEncoder? {
        val encoder = factory.createOpusEncoder(inputSampleRateHz) ?: return null
        return object : VoiceDictationAudioEncoder {
            override val codec: VoiceDictationAudioCodec
                get() = encoder.codec
            override val wireSampleRateHz: Int
                get() = encoder.wireSampleRateHz

            override fun encode(pcm16LeMono: ByteArray): List<ByteArray> = encoder.encode(pcm16LeMono)

            override fun flush(): List<ByteArray> = encoder.flush()

            override fun release() = encoder.release()
        }
    }
}

internal fun createRaftDictationLogger(
    onDiagnosticLog: (tag: String, message: String) -> Unit,
): DictationLogger =
    DictationLogger { event, fields ->
        val line =
            buildString {
                append(event)
                for ((key, value) in fields) {
                    append(' ').append(key).append('=').append(value ?: "none")
                }
            }
        onDiagnosticLog(VOICE_DICTATION_DIAGNOSTIC_LOG_TAG, line)
    }
