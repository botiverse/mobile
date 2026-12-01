package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Compressed dictation upload (`#wg-live:#39`, holt-live contract `botiverse/raft-deck`
// `apps/holt-live/docs/client.md` §2.1): the v2 `start` frame may carry `"codec":"opus"`, after which
// every WebSocket binary message is exactly one raw RFC 6716 Opus packet (mono, no Ogg/WebM/OpusHead
// container, <= 4000 bytes). `GET /health` advertises `"codecs":["pcm16","opus"]`; a server without
// `"opus"` (or one that refuses the `start` frame with `protocol_error`) gets plain PCM16 with no
// `codec` key. One WebSocket never mixes codecs: the codec is chosen before `start` and the
// pre-ready PCM buffer is encoded with that same codec when it drains after `ready`. Opus is only
// tried when the permit's `clientPolicy.audioCodecs` lists it (server switch `dictation_opus_v0`,
// slock #17734); `/health` and the refusal fallback are a safety net behind that switch.
//
// Platform encoders plug in through [RaftVoiceDictationAudioEncoderRegistry]: Android registers a
// `MediaCodec` (`audio/opus`) factory; iOS can later register an `AVAudioConverter`
// (`kAudioFormatOpus`) one. Without a registered factory every session stays PCM16.

/** Audio payload codec announced in the v2 `start` frame (`codec`). */
@RaftCoreInternalApi
enum class VoiceDictationAudioCodec(val wire: String) {
    Pcm16("pcm16"),
    Opus("opus"),
}

/**
 * Why a session whose permit allowed Opus (`clientPolicy.audioCodecs`) uploaded PCM16 instead (telemetry `codec_fallback`).
 * Closed set; never carries server text.
 */
@RaftCoreInternalApi
enum class VoiceDictationCodecFallbackReason(val wire: String) {
    /** No platform Opus encoder (no registered factory, no `audio/opus` encoder, or it failed to configure). */
    EncoderUnavailable("encoder_unavailable"),

    /** The stream host's `GET /health` answered without `"opus"` in `codecs`. */
    HealthNoOpus("health_no_opus"),

    /** `GET /health` could not be read in time (network error, malformed body, or slower than the wait). */
    HealthUnknown("health_unknown"),

    /** The host refused `codec:"opus"` (`protocol_error` before `ready`, or an invalid-packet close) earlier. */
    StartRefused("start_refused"),
}

/** Opus frame duration fed to platform encoders, in ms (holt-live recommends 20 ms). */
@RaftCoreInternalApi
const val VOICE_DICTATION_OPUS_FRAME_DURATION_MS: Int = 20

/** Opus target bitrate for voice dictation (holt-live recommends 16–24 kbps, VOIP/speech). */
@RaftCoreInternalApi
const val VOICE_DICTATION_OPUS_BITRATE_BPS: Int = 24_000

/** holt-live rejects any single Opus packet larger than this with `4003 invalid opus packet`. */
@RaftCoreInternalApi
const val VOICE_DICTATION_OPUS_MAX_PACKET_BYTES: Int = 4_000

/** RFC 6716 sample rates holt-live accepts in `start.sample_rate` when `codec` is `"opus"`. */
@RaftCoreInternalApi
val VOICE_DICTATION_OPUS_SAMPLE_RATES_HZ: Set<Int> = setOf(8_000, 12_000, 16_000, 24_000, 48_000)

/** How long a dictation start may wait for an uncached `GET /health` before falling back to PCM16. */
@RaftCoreInternalApi
const val VOICE_DICTATION_CODEC_PROBE_WAIT_MS: Long = 600L

/** How long a `/health` answer about a stream host is trusted before it is asked again. */
@RaftCoreInternalApi
const val VOICE_DICTATION_CODEC_HEALTH_TTL_MS: Long = 10L * 60L * 1_000L

private val OGG_MAGIC = "OggS".encodeToByteArray()
private val OPUS_HEAD_MAGIC = "OpusHead".encodeToByteArray()
private val OPUS_TAGS_MAGIC = "OpusTags".encodeToByteArray()

private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
    if (size < prefix.size) return false
    for (i in prefix.indices) {
        if (this[i] != prefix[i]) return false
    }
    return true
}

/**
 * Whether one encoder output buffer may go on the wire as a single binary message: never a codec
 * config buffer (`MediaCodec.BUFFER_FLAG_CODEC_CONFIG`, i.e. the `OpusHead` CSD), never empty, never
 * above [VOICE_DICTATION_OPUS_MAX_PACKET_BYTES], and never a container header (`OggS`, `OpusHead`,
 * `OpusTags`) — holt-live closes the stream `4003 invalid opus packet` for any of those.
 */
@RaftCoreInternalApi
fun isVoiceDictationOpusPacketSendable(
    packet: ByteArray,
    isCodecConfig: Boolean,
): Boolean {
    if (isCodecConfig) return false
    if (packet.isEmpty() || packet.size > VOICE_DICTATION_OPUS_MAX_PACKET_BYTES) return false
    if (packet.startsWith(OGG_MAGIC) || packet.startsWith(OPUS_HEAD_MAGIC) || packet.startsWith(OPUS_TAGS_MAGIC)) {
        return false
    }
    return true
}

/** PCM16 mono bytes in one Opus frame of [frameDurationMs] at [sampleRateHz]. */
@RaftCoreInternalApi
fun voiceDictationOpusFrameByteSize(
    sampleRateHz: Int,
    frameDurationMs: Int = VOICE_DICTATION_OPUS_FRAME_DURATION_MS,
): Int = (sampleRateHz.toLong() * frameDurationMs.toLong() / 1_000L).toInt().coerceAtLeast(1) *
    VOICE_DICTATION_PCM16_BYTES_PER_SAMPLE

/**
 * Re-slices the recorder's PCM16 chunks (100 ms) into exact Opus frames ([frameBytes], 20 ms), so a
 * platform encoder receives one whole frame per input buffer and emits one packet per output buffer.
 */
@RaftCoreInternalApi
class VoiceDictationPcmFrameAccumulator(
    val frameBytes: Int,
) {
    init {
        require(frameBytes > 0 && frameBytes % VOICE_DICTATION_PCM16_BYTES_PER_SAMPLE == 0) {
            "frameBytes must be a positive multiple of $VOICE_DICTATION_PCM16_BYTES_PER_SAMPLE"
        }
    }

    private val pending = ByteArray(frameBytes)
    private var filled = 0

    /** Bytes buffered towards the next frame. */
    val pendingBytes: Int get() = filled

    /** Appends [pcm] and returns every completed frame, oldest first. */
    fun push(pcm: ByteArray): List<ByteArray> {
        if (pcm.isEmpty()) return emptyList()
        val frames = ArrayList<ByteArray>(pcm.size / frameBytes + 1)
        var offset = 0
        while (offset < pcm.size) {
            val take = minOf(frameBytes - filled, pcm.size - offset)
            pcm.copyInto(pending, destinationOffset = filled, startIndex = offset, endIndex = offset + take)
            filled += take
            offset += take
            if (filled == frameBytes) {
                frames += pending.copyOf()
                filled = 0
            }
        }
        return frames
    }

    /** Returns the partial tail frame padded with silence, or `null` when nothing is pending. */
    fun drainPadded(): ByteArray? {
        if (filled == 0) return null
        val frame = ByteArray(frameBytes)
        pending.copyInto(frame, destinationOffset = 0, startIndex = 0, endIndex = filled)
        filled = 0
        return frame
    }
}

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

private val voiceDictationHealthJson = Json { ignoreUnknownKeys = true }

/**
 * Reads `codecs` from a holt-live `GET /health` body: the advertised set, an empty set for an older
 * server without the field (PCM16 only), or `null` when the body is not a health object at all.
 */
@RaftCoreInternalApi
fun parseVoiceDictationHealthCodecs(body: String?): Set<String>? {
    if (body.isNullOrBlank()) return null
    val root = runCatching { voiceDictationHealthJson.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
    val codecs = root["codecs"] ?: return emptySet()
    val array = codecs as? JsonArray ?: return emptySet()
    return array.mapNotNull { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.contentOrNull?.trim()?.lowercase() }
        .filter { it.isNotEmpty() }
        .toSet()
}

/**
 * Lower-cased `scheme://authority` of a `ws(s)://` stream URL, used as the capability cache key, or
 * `null` when [streamUrl] has no authority.
 */
@RaftCoreInternalApi
fun voiceDictationStreamOrigin(streamUrl: String): String? {
    val trimmed = streamUrl.trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = trimmed.substring(0, schemeEnd).lowercase()
    if (scheme != "ws" && scheme != "wss") return null
    val rest = trimmed.substring(schemeEnd + 3)
    val authorityEnd = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, authorityEnd).lowercase()
    if (authority.isEmpty() || '@' in authority) return null
    return "$scheme://$authority"
}

/**
 * `http(s)://<host>/health` for a `ws(s)://<host>/v1/stream` URL. A path prefix in front of
 * `/v1/stream` is kept (`wss://h/live/v1/stream` → `https://h/live/health`); otherwise `/health` sits
 * at the root.
 */
@RaftCoreInternalApi
fun voiceDictationHealthUrlForStreamUrl(streamUrl: String): String? {
    val origin = voiceDictationStreamOrigin(streamUrl) ?: return null
    val httpOrigin = if (origin.startsWith("wss://")) "https://" + origin.removePrefix("wss://") else "http://" + origin.removePrefix("ws://")
    val trimmed = streamUrl.trim()
    val afterScheme = trimmed.substring(trimmed.indexOf("://") + 3)
    val pathStart = afterScheme.indexOf('/')
    val rawPath =
        if (pathStart < 0) {
            ""
        } else {
            afterScheme.substring(pathStart).substringBefore('?').substringBefore('#')
        }
    val prefix = if (rawPath.endsWith("/v1/stream")) rawPath.removeSuffix("/v1/stream") else ""
    return "$httpOrigin$prefix/health"
}

/** What a dictation session knows about a stream host's Opus support. */
@RaftCoreInternalApi
enum class VoiceDictationOpusHostStatus {
    Unknown,
    Supported,
    NoOpus,
    Refused,
}

/**
 * Process-wide memory of which stream hosts take Opus. `/health` answers expire after [healthTtlMs]
 * so a deploy heals without a restart; a host that refused `codec:"opus"` stays PCM16 for the rest
 * of the app process. An encoder failure turns Opus off on this device for the process.
 */
@RaftCoreInternalApi
class VoiceDictationOpusCapabilityCache(
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val healthTtlMs: Long = VOICE_DICTATION_CODEC_HEALTH_TTL_MS,
) {
    private class Entry(val status: VoiceDictationOpusHostStatus, val expiresAtMs: Long)

    private val lock = SynchronizedObject()
    private val entries = HashMap<String, Entry>()
    private var encoderFailed = false

    fun status(origin: String): VoiceDictationOpusHostStatus =
        synchronized(lock) {
            val entry = entries[origin] ?: return VoiceDictationOpusHostStatus.Unknown
            if (entry.status != VoiceDictationOpusHostStatus.Refused && nowMillis() >= entry.expiresAtMs) {
                entries.remove(origin)
                VoiceDictationOpusHostStatus.Unknown
            } else {
                entry.status
            }
        }

    /** Records a `/health` answer; ignored once the host has refused Opus. `null` codecs = unreadable. */
    fun recordHealth(origin: String, codecs: Set<String>?) {
        if (codecs == null) return
        synchronized(lock) {
            if (entries[origin]?.status == VoiceDictationOpusHostStatus.Refused) return
            val status =
                if (VoiceDictationAudioCodec.Opus.wire in codecs) {
                    VoiceDictationOpusHostStatus.Supported
                } else {
                    VoiceDictationOpusHostStatus.NoOpus
                }
            entries[origin] = Entry(status, nowMillis() + healthTtlMs)
        }
    }

    fun recordRefused(origin: String) {
        synchronized(lock) {
            entries[origin] = Entry(VoiceDictationOpusHostStatus.Refused, Long.MAX_VALUE)
        }
    }

    fun recordEncoderFailure() {
        synchronized(lock) { encoderFailed = true }
    }

    fun encoderFailed(): Boolean = synchronized(lock) { encoderFailed }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            encoderFailed = false
        }
    }

    companion object {
        val Process: VoiceDictationOpusCapabilityCache = VoiceDictationOpusCapabilityCache()
    }
}

/** Bound on one `GET /health` read so a hung host never holds a probe job open. */
@RaftCoreInternalApi
const val VOICE_DICTATION_CODEC_HEALTH_TIMEOUT_MS: Long = 5_000L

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
