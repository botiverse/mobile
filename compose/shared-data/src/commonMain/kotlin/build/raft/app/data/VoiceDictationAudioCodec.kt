package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DICTATION_CODEC_HEALTH_TIMEOUT_MS
import build.raft.dictation.core.DICTATION_CODEC_HEALTH_TTL_MS
import build.raft.dictation.core.DICTATION_CODEC_PROBE_WAIT_MS
import build.raft.dictation.core.DICTATION_OPUS_BITRATE_BPS
import build.raft.dictation.core.DICTATION_OPUS_FRAME_DURATION_MS
import build.raft.dictation.core.DICTATION_OPUS_MAX_PACKET_BYTES
import build.raft.dictation.core.DICTATION_OPUS_SAMPLE_RATES_HZ
import build.raft.dictation.core.DictationAudioCodec
import build.raft.dictation.core.DictationCodecFallbackReason
import build.raft.dictation.core.DictationOpusCapabilityCache
import build.raft.dictation.core.DictationOpusHostStatus
import build.raft.dictation.core.DictationPcmFrameAccumulator
import build.raft.dictation.core.dictationHealthUrlForStreamUrl
import build.raft.dictation.core.dictationOpusFrameByteSize
import build.raft.dictation.core.dictationStreamOrigin
import build.raft.dictation.core.isDictationOpusPacketSendable
import build.raft.dictation.core.parseDictationHealthCodecs
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

// Compressed dictation upload (`#wg-live:#39`, holt-live contract `botiverse/raft-deck`
// `apps/holt-live/docs/client.md` §2.1). Core framing, packet checks, `/health` parsing and the host
// capability cache live in :dictation-core; this file keeps the old names, the platform encoder
// registry (removed in PR3), and the Ktor `/health` probe.

/** Audio payload codec announced in the v2 `start` frame (`codec`). */
@RaftCoreInternalApi
typealias VoiceDictationAudioCodec = DictationAudioCodec

/**
 * Why a session whose permit allowed Opus (`clientPolicy.audioCodecs`) uploaded PCM16 instead
 * (telemetry `codec_fallback`). Closed set; never carries server text.
 */
@RaftCoreInternalApi
typealias VoiceDictationCodecFallbackReason = DictationCodecFallbackReason

/** Opus frame duration fed to platform encoders, in ms (holt-live recommends 20 ms). */
@RaftCoreInternalApi
const val VOICE_DICTATION_OPUS_FRAME_DURATION_MS: Int = DICTATION_OPUS_FRAME_DURATION_MS

/** Opus target bitrate for voice dictation (holt-live recommends 16–24 kbps, VOIP/speech). */
@RaftCoreInternalApi
const val VOICE_DICTATION_OPUS_BITRATE_BPS: Int = DICTATION_OPUS_BITRATE_BPS

/** holt-live rejects any single Opus packet larger than this with `4003 invalid opus packet`. */
@RaftCoreInternalApi
const val VOICE_DICTATION_OPUS_MAX_PACKET_BYTES: Int = DICTATION_OPUS_MAX_PACKET_BYTES

/** RFC 6716 sample rates holt-live accepts in `start.sample_rate` when `codec` is `"opus"`. */
@RaftCoreInternalApi
val VOICE_DICTATION_OPUS_SAMPLE_RATES_HZ: Set<Int> = DICTATION_OPUS_SAMPLE_RATES_HZ

/** How long a dictation start may wait for an uncached `GET /health` before falling back to PCM16. */
@RaftCoreInternalApi
const val VOICE_DICTATION_CODEC_PROBE_WAIT_MS: Long = DICTATION_CODEC_PROBE_WAIT_MS

/** How long a `/health` answer about a stream host is trusted before it is asked again. */
@RaftCoreInternalApi
const val VOICE_DICTATION_CODEC_HEALTH_TTL_MS: Long = DICTATION_CODEC_HEALTH_TTL_MS

/**
 * Whether one encoder output buffer may go on the wire as a single binary message (see
 * [isDictationOpusPacketSendable]).
 */
@RaftCoreInternalApi
fun isVoiceDictationOpusPacketSendable(
    packet: ByteArray,
    isCodecConfig: Boolean,
): Boolean = isDictationOpusPacketSendable(packet = packet, isCodecConfig = isCodecConfig)

/** PCM16 mono bytes in one Opus frame of [frameDurationMs] at [sampleRateHz]. */
@RaftCoreInternalApi
fun voiceDictationOpusFrameByteSize(
    sampleRateHz: Int,
    frameDurationMs: Int = VOICE_DICTATION_OPUS_FRAME_DURATION_MS,
): Int = dictationOpusFrameByteSize(sampleRateHz = sampleRateHz, frameDurationMs = frameDurationMs)

/**
 * Re-slices the recorder's PCM16 chunks (100 ms) into exact Opus frames (20 ms) for platform encoders.
 */
@RaftCoreInternalApi
typealias VoiceDictationPcmFrameAccumulator = DictationPcmFrameAccumulator

/**
 * One stateful compressed-audio encoder for a single WebSocket attempt. Calls come from one sender
 * coroutine, strictly in order: [encode]* then optionally [flush], then [release] exactly once.
 */
@RaftCoreInternalApi
interface VoiceDictationAudioEncoder {
    val codec: VoiceDictationAudioCodec

    /** Sample rate announced in `start.sample_rate` for this encoder's packets. */
    val wireSampleRateHz: Int

    /** Encodes PCM16 LE mono at the recorder rate; returns zero or more wire-ready packets. */
    fun encode(pcm16LeMono: ByteArray): List<ByteArray>

    /** Encodes any buffered tail (padded with silence) and drains the encoder at end of stream. */
    fun flush(): List<ByteArray>

    fun release()
}

/** Creates platform encoders; returns `null` when the device cannot encode Opus (session stays PCM16). */
@RaftCoreInternalApi
fun interface VoiceDictationAudioEncoderFactory {
    fun createOpusEncoder(inputSampleRateHz: Int): VoiceDictationAudioEncoder?
}

/** Process-wide platform Opus encoder factory slot (Android registers `MediaCodec` at app launch). */
@RaftCoreInternalApi
object RaftVoiceDictationAudioEncoderRegistry {
    @Volatile
    private var current: VoiceDictationAudioEncoderFactory? = null

    fun register(factory: VoiceDictationAudioEncoderFactory) {
        current = factory
    }

    fun unregister() {
        current = null
    }

    fun currentOrNull(): VoiceDictationAudioEncoderFactory? = current
}

/** Fetches a stream host's `GET /health` body (`null` on any failure). */
@RaftCoreInternalApi
fun interface VoiceDictationCodecCapabilityProbe {
    suspend fun fetchHealthBody(healthUrl: String): String?
}

/**
 * Reads `codecs` from a holt-live `GET /health` body: the advertised set, an empty set for an older
 * server without the field (PCM16 only), or `null` when the body is not a health object at all.
 */
@RaftCoreInternalApi
fun parseVoiceDictationHealthCodecs(body: String?): Set<String>? = parseDictationHealthCodecs(body)

/**
 * Lower-cased `scheme://authority` of a `ws(s)://` stream URL, used as the capability cache key, or
 * `null` when [streamUrl] has no authority.
 */
@RaftCoreInternalApi
fun voiceDictationStreamOrigin(streamUrl: String): String? = dictationStreamOrigin(streamUrl)

/**
 * `http(s)://<host>/health` for a `ws(s)://<host>/v1/stream` URL. A path prefix in front of
 * `/v1/stream` is kept (`wss://h/live/v1/stream` → `https://h/live/health`); otherwise `/health` sits
 * at the root.
 */
@RaftCoreInternalApi
fun voiceDictationHealthUrlForStreamUrl(streamUrl: String): String? = dictationHealthUrlForStreamUrl(streamUrl)

/** What a dictation session knows about a stream host's Opus support. */
@RaftCoreInternalApi
typealias VoiceDictationOpusHostStatus = DictationOpusHostStatus

/** Process-wide memory of which stream hosts take Opus (lives in :dictation-core). */
@RaftCoreInternalApi
typealias VoiceDictationOpusCapabilityCache = DictationOpusCapabilityCache

/** Bound on one `GET /health` read so a hung host never holds a probe job open. */
@RaftCoreInternalApi
const val VOICE_DICTATION_CODEC_HEALTH_TIMEOUT_MS: Long = DICTATION_CODEC_HEALTH_TIMEOUT_MS

/** [VoiceDictationCodecCapabilityProbe] over a Ktor [HttpClient]: plain unauthenticated `GET`. */
@RaftCoreInternalApi
class KtorVoiceDictationCodecCapabilityProbe(
    private val httpClientProvider: () -> HttpClient,
    private val timeoutMs: Long = VOICE_DICTATION_CODEC_HEALTH_TIMEOUT_MS,
) : VoiceDictationCodecCapabilityProbe {
    override suspend fun fetchHealthBody(healthUrl: String): String? =
        try {
            withTimeoutOrNull(timeoutMs) {
                val response = httpClientProvider().get(healthUrl)
                if (response.status.value == 200) response.bodyAsText() else null
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            null
        }
}
