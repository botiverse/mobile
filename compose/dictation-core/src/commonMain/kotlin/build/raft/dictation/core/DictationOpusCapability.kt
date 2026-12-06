package build.raft.dictation.core

import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Compressed dictation upload capability probe, encoder interfaces, and host Opus capability cache.

/**
 * Why a session whose permit allowed Opus (`clientPolicy.audioCodecs`) uploaded PCM16 instead
 * (telemetry `codec_fallback`). Closed set; never carries server text.
 */
enum class DictationCodecFallbackReason(val wire: String) {
    /** No platform Opus encoder (no registered factory, no `audio/opus` encoder, or it failed to configure). */
    EncoderUnavailable("encoder_unavailable"),

    /** The stream host's `GET /health` answered without `"opus"` in `codecs`. */
    HealthNoOpus("health_no_opus"),

    /** `GET /health` could not be read in time (network error, malformed body, or slower than the wait). */
    HealthUnknown("health_unknown"),

    /** The host refused `codec:"opus"` (`protocol_error` before `ready`, or an invalid-packet close) earlier. */
    StartRefused("start_refused"),
}

/** How long a dictation start may wait for an uncached `GET /health` before falling back to PCM16. */
const val DICTATION_CODEC_PROBE_WAIT_MS: Long = 600L

/** How long a `/health` answer about a stream host is trusted before it is asked again. */
const val DICTATION_CODEC_HEALTH_TTL_MS: Long = 10L * 60L * 1_000L

/** How long a stream origin that refused Opus before `ready` stays cached as Opus-unsupported (10 min; D5). */
const val DICTATION_OPUS_UNSUPPORTED_ORIGIN_TTL_MS: Long = 10L * 60L * 1_000L

/** Bound on one `GET /health` read so a hung host never holds a probe job open. */
const val DICTATION_CODEC_HEALTH_TIMEOUT_MS: Long = 5_000L

/**
 * One stateful compressed-audio encoder for a single WebSocket attempt or retention stream.
 * Calls come from one coroutine, strictly in order: [encode]* then optionally [flush], then
 * [release] exactly once.
 */
interface DictationOpusEncoder {
    val codec: DictationAudioCodec
        get() = DictationAudioCodec.Opus

    /** Sample rate announced in `start.sample_rate` for this encoder's packets. */
    val wireSampleRateHz: Int

    /** Encodes PCM16 LE mono at the recorder rate; returns zero or more wire-ready packets. */
    fun encode(pcm16LeMono: ByteArray): List<ByteArray>

    /** Encodes any buffered tail (padded with silence) and drains the encoder at end of stream. */
    fun flush(): List<ByteArray>

    fun release()
}

/** Creates platform Opus encoders; returns `null` when the device cannot encode Opus (session stays PCM16). */
fun interface DictationOpusEncoderFactory {
    fun createOpusEncoder(inputSampleRateHz: Int): DictationOpusEncoder?

    /** Optional idle/composer prewarm (e.g. caching platform codec discovery off the hot path). */
    fun prewarm(inputSampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ) = Unit
}

private val dictationHealthJson = Json { ignoreUnknownKeys = true }

/**
 * Reads `codecs` from a holt-live `GET /health` body: the advertised set, an empty set for an older
 * server without the field (PCM16 only), or `null` when the body is not a health object at all.
 */
fun parseDictationHealthCodecs(body: String?): Set<String>? {
    if (body.isNullOrBlank()) return null
    val root = runCatching { dictationHealthJson.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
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
fun dictationStreamOrigin(streamUrl: String): String? {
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
fun dictationHealthUrlForStreamUrl(streamUrl: String): String? {
    val origin = dictationStreamOrigin(streamUrl) ?: return null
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
enum class DictationOpusHostStatus {
    Unknown,
    Supported,
    NoOpus,
    Refused,
}

/** Stored capability record for one stream origin. */
data class DictationOpusCapabilityEntry(
    val status: DictationOpusHostStatus,
    val expiresAtMs: Long,
)

/** Backing storage seam for [DictationOpusCapabilityCache] (injected by hosts; defaults to in-memory). */
interface DictationOpusCapabilityStorage {
    fun get(origin: String): DictationOpusCapabilityEntry?

    fun put(origin: String, entry: DictationOpusCapabilityEntry)

    fun remove(origin: String)

    fun clear()
}

/** Default process-local in-memory [DictationOpusCapabilityStorage]. */
class InMemoryDictationOpusCapabilityStorage : DictationOpusCapabilityStorage {
    private val entries = HashMap<String, DictationOpusCapabilityEntry>()

    override fun get(origin: String): DictationOpusCapabilityEntry? = entries[origin]

    override fun put(origin: String, entry: DictationOpusCapabilityEntry) {
        entries[origin] = entry
    }

    override fun remove(origin: String) {
        entries.remove(origin)
    }

    override fun clear() {
        entries.clear()
    }
}

/**
 * Memory of which stream hosts take Opus. Both `/health` answers ([healthTtlMs]) and pre-ready Opus
 * refusals ([refusedTtlMs], 10 min per shared vectors) expire so a server deploy heals without a
 * restart. An encoder failure turns Opus off on this device for the cache's lifetime.
 */
class DictationOpusCapabilityCache(
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val healthTtlMs: Long = DICTATION_CODEC_HEALTH_TTL_MS,
    private val storage: DictationOpusCapabilityStorage = InMemoryDictationOpusCapabilityStorage(),
    private val refusedTtlMs: Long = DICTATION_OPUS_UNSUPPORTED_ORIGIN_TTL_MS,
) {
    private val lock = SynchronizedObject()
    private var encoderFailed = false

    fun status(origin: String): DictationOpusHostStatus =
        synchronized(lock) {
            val entry = storage.get(origin) ?: return DictationOpusHostStatus.Unknown
            if (nowMillis() >= entry.expiresAtMs) {
                storage.remove(origin)
                DictationOpusHostStatus.Unknown
            } else {
                entry.status
            }
        }

    /** Records a `/health` answer; ignored while a non-expired Opus refusal is cached for [origin]. `null` codecs = unreadable. */
    fun recordHealth(origin: String, codecs: Set<String>?) {
        if (codecs == null) return
        synchronized(lock) {
            val now = nowMillis()
            val existing = storage.get(origin)
            if (existing?.status == DictationOpusHostStatus.Refused) {
                if (now < existing.expiresAtMs) return
                storage.remove(origin)
            }
            val status =
                if (DictationAudioCodec.Opus.wire in codecs) {
                    DictationOpusHostStatus.Supported
                } else {
                    DictationOpusHostStatus.NoOpus
                }
            storage.put(origin, DictationOpusCapabilityEntry(status, now + healthTtlMs))
        }
    }

    fun recordRefused(origin: String) {
        synchronized(lock) {
            val now = nowMillis()
            storage.put(origin, DictationOpusCapabilityEntry(DictationOpusHostStatus.Refused, now + refusedTtlMs))
        }
    }

    fun recordEncoderFailure() {
        synchronized(lock) { encoderFailed = true }
    }

    fun encoderFailed(): Boolean = synchronized(lock) { encoderFailed }

    fun clear() {
        synchronized(lock) {
            storage.clear()
            encoderFailed = false
        }
    }

    companion object {
        val Process: DictationOpusCapabilityCache = DictationOpusCapabilityCache()
    }
}
