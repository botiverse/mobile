package build.raft.dictation.core

// Opus on the dictation wire (`#wg-live:#39`, holt-live `apps/holt-live/docs/client.md` §2.1):
// - WebSocket: after a `start` frame with `"codec":"opus"`, every binary message is exactly one raw
//   RFC 6716 Opus packet (mono, no Ogg/WebM/OpusHead container, <= 4000 bytes).
// - `POST /v1/dictate`: `application/vnd.holt.opus-frames`, each packet as `[uint16 BE length][packet]`
//   back to back (<= 1500 bytes per packet).
// Platform encoders produce the packets; this file only checks, slices and frames them.

/** Opus frame duration fed to platform encoders, in ms (holt-live recommends 20 ms). */
const val DICTATION_OPUS_FRAME_DURATION_MS: Int = 20

/** Opus target bitrate for voice dictation (holt-live recommends 16–24 kbps, VOIP/speech). */
const val DICTATION_OPUS_BITRATE_BPS: Int = 24_000

/** holt-live rejects any single WebSocket Opus packet larger than this with `4003 invalid opus packet`. */
const val DICTATION_OPUS_MAX_PACKET_BYTES: Int = 4_000

/** Largest single Opus packet `POST /v1/dictate` accepts inside a frame stream. */
const val DICTATION_HTTP_OPUS_MAX_PACKET_BYTES: Int = 1_500

/** RFC 6716 sample rates holt-live accepts in `start.sample_rate` when `codec` is `"opus"`. */
val DICTATION_OPUS_SAMPLE_RATES_HZ: Set<Int> = setOf(8_000, 12_000, 16_000, 24_000, 48_000)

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

internal fun ByteArray.isOpusContainerHeader(): Boolean =
    startsWith(OGG_MAGIC) || startsWith(OPUS_HEAD_MAGIC) || startsWith(OPUS_TAGS_MAGIC)

/** What one encoder output buffer is, for the wire (vector `packetClassificationCases`). */
enum class DictationOpusPacketClass(val wire: String) {
    /** A raw RFC 6716 packet within the size limit: send it. */
    Valid("valid"),

    /** Zero bytes: nothing to send. */
    SkipEmpty("skip_empty"),

    /** `OpusHead` / `OpusTags` codec-config header: never on the wire, not an error. */
    SkipHeader("skip_header"),

    /** An `OggS` container page: the encoder is misconfigured. */
    InvalidContainer("invalid_container"),

    /** Larger than the transport's packet limit. */
    InvalidOversized("invalid_oversized"),
}

/** Classifies one encoder output buffer against a transport's [maxPacketBytes]. */
fun classifyDictationOpusPacket(
    packet: ByteArray,
    maxPacketBytes: Int = DICTATION_OPUS_MAX_PACKET_BYTES,
): DictationOpusPacketClass =
    when {
        packet.isEmpty() -> DictationOpusPacketClass.SkipEmpty
        packet.startsWith(OPUS_HEAD_MAGIC) || packet.startsWith(OPUS_TAGS_MAGIC) -> DictationOpusPacketClass.SkipHeader
        packet.startsWith(OGG_MAGIC) -> DictationOpusPacketClass.InvalidContainer
        packet.size > maxPacketBytes -> DictationOpusPacketClass.InvalidOversized
        else -> DictationOpusPacketClass.Valid
    }

/**
 * Whether one encoder output buffer may go on the WebSocket as a single binary message: never a codec
 * config buffer (`MediaCodec.BUFFER_FLAG_CODEC_CONFIG`, i.e. the `OpusHead` CSD), never empty, never
 * above [DICTATION_OPUS_MAX_PACKET_BYTES], and never a container header (`OggS`, `OpusHead`,
 * `OpusTags`): holt-live closes the stream `4003 invalid opus packet` for any of those.
 */
fun isDictationOpusPacketSendable(
    packet: ByteArray,
    isCodecConfig: Boolean,
): Boolean = !isCodecConfig && classifyDictationOpusPacket(packet, DICTATION_OPUS_MAX_PACKET_BYTES) == DictationOpusPacketClass.Valid

/** PCM16 mono bytes in one Opus frame of [frameDurationMs] at [sampleRateHz]. */
fun dictationOpusFrameByteSize(
    sampleRateHz: Int,
    frameDurationMs: Int = DICTATION_OPUS_FRAME_DURATION_MS,
): Int = (sampleRateHz.toLong() * frameDurationMs.toLong() / 1_000L).toInt().coerceAtLeast(1) *
    DICTATION_PCM16_BYTES_PER_SAMPLE

/**
 * Re-slices the recorder's PCM16 chunks (100 ms) into exact Opus frames ([frameBytes], 20 ms), so a
 * platform encoder receives one whole frame per input buffer and emits one packet per output buffer.
 */
class DictationPcmFrameAccumulator(
    val frameBytes: Int,
) {
    init {
        require(frameBytes > 0 && frameBytes % DICTATION_PCM16_BYTES_PER_SAMPLE == 0) {
            "frameBytes must be a positive multiple of $DICTATION_PCM16_BYTES_PER_SAMPLE"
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

/** Why Opus framing refused its input; [opusErrorCode] is the libopus-style code the vectors use. */
enum class DictationOpusFramingError(val opusErrorCode: Int) {
    /** `OPUS_BAD_ARG`: a limit outside the uint16 wire field, or a non-positive packet count. */
    InvalidArgument(-1),

    /** `OPUS_INVALID_PACKET`: an empty, oversized, truncated or container-header packet. */
    InvalidPacket(-4),
}

/** Result of [packDictationOpusFrames]. */
sealed interface DictationOpusPackResult {
    /** The `application/vnd.holt.opus-frames` body (empty byte array when zero packets are packed). */
    class Packed(val bytes: ByteArray) : DictationOpusPackResult

    data class Rejected(val error: DictationOpusFramingError) : DictationOpusPackResult
}

/**
 * Packs Opus packets into the `application/vnd.holt.opus-frames` body: each packet as
 * `[uint16 big-endian length][raw packet]`, back to back, no container. A packet that is empty,
 * larger than [maxPacketBytes], or begins with a container header (`OggS`, `OpusHead`, `OpusTags`)
 * rejects the whole body (`OPUS_INVALID_PACKET`, -4); an empty list packs to an empty byte array.
 */
fun packDictationOpusFrames(
    packets: List<ByteArray>,
    maxPacketBytes: Int = DICTATION_HTTP_OPUS_MAX_PACKET_BYTES,
): DictationOpusPackResult {
    if (maxPacketBytes !in 1..0xFFFF) return DictationOpusPackResult.Rejected(DictationOpusFramingError.InvalidArgument)
    if (packets.isEmpty()) return DictationOpusPackResult.Packed(ByteArray(0))
    var total = 0
    for (packet in packets) {
        if (packet.isEmpty() || packet.size > maxPacketBytes || packet.isOpusContainerHeader()) {
            return DictationOpusPackResult.Rejected(DictationOpusFramingError.InvalidPacket)
        }
        total += 2 + packet.size
    }
    val out = ByteArray(total)
    var offset = 0
    for (packet in packets) {
        out[offset] = ((packet.size ushr 8) and 0xFF).toByte()
        out[offset + 1] = (packet.size and 0xFF).toByte()
        packet.copyInto(out, destinationOffset = offset + 2)
        offset += 2 + packet.size
    }
    return DictationOpusPackResult.Packed(out)
}

/** Result of [unpackDictationOpusFrames]. */
sealed interface DictationOpusUnpackResult {
    class Unpacked(val packets: List<ByteArray>) : DictationOpusUnpackResult

    data class Rejected(val error: DictationOpusFramingError) : DictationOpusUnpackResult
}

/**
 * Reads an `application/vnd.holt.opus-frames` body back into packets, the way holt-live does: every frame
 * needs a whole uint16 BE length header, a length in `1..maxPacketBytes`, its whole payload, and a payload
 * that is not a container header (`OggS`, `OpusHead`, `OpusTags`); more than [maxPackets] frames is
 * refused before reading on. An empty body is zero packets.
 */
fun unpackDictationOpusFrames(
    framed: ByteArray,
    maxPacketBytes: Int = DICTATION_HTTP_OPUS_MAX_PACKET_BYTES,
    maxPackets: Int? = null,
): DictationOpusUnpackResult {
    if (maxPacketBytes !in 1..0xFFFF || (maxPackets != null && maxPackets < 1)) {
        return DictationOpusUnpackResult.Rejected(DictationOpusFramingError.InvalidArgument)
    }
    val packets = ArrayList<ByteArray>()
    var offset = 0
    while (offset < framed.size) {
        if (framed.size - offset < 2) return DictationOpusUnpackResult.Rejected(DictationOpusFramingError.InvalidPacket)
        val length = ((framed[offset].toInt() and 0xFF) shl 8) or (framed[offset + 1].toInt() and 0xFF)
        offset += 2
        if (length == 0 || length > maxPacketBytes || framed.size - offset < length) {
            return DictationOpusUnpackResult.Rejected(DictationOpusFramingError.InvalidPacket)
        }
        if (maxPackets != null && packets.size >= maxPackets) {
            return DictationOpusUnpackResult.Rejected(DictationOpusFramingError.InvalidPacket)
        }
        val packet = framed.copyOfRange(offset, offset + length)
        if (packet.isOpusContainerHeader()) {
            return DictationOpusUnpackResult.Rejected(DictationOpusFramingError.InvalidPacket)
        }
        packets += packet
        offset += length
    }
    return DictationOpusUnpackResult.Unpacked(packets)
}
