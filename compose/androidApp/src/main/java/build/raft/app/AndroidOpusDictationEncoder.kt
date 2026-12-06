package build.raft.app

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import build.raft.dictation.core.DICTATION_OPUS_BITRATE_BPS
import build.raft.dictation.core.DICTATION_OPUS_FRAME_DURATION_MS
import build.raft.dictation.core.DICTATION_OPUS_SAMPLE_RATES_HZ
import build.raft.dictation.core.DictationAudioCodec
import build.raft.dictation.core.DictationOpusEncoder
import build.raft.dictation.core.DictationOpusEncoderFactory
import build.raft.dictation.core.DictationOpusPacketClass
import build.raft.dictation.core.DictationPcmFrameAccumulator
import build.raft.dictation.core.classifyDictationOpusPacket
import build.raft.dictation.core.dictationOpusFrameByteSize

/**
 * The few `MediaCodec` calls [AndroidOpusDictationEncoder] needs, so packet framing is unit-testable
 * without a real codec.
 */
internal interface AndroidOpusCodecPort {
    class Output(
        val bytes: ByteArray,
        val isCodecConfig: Boolean,
        val isEndOfStream: Boolean,
    )

    /** Queues one input buffer; `false` when no input buffer freed up within the port's wait. */
    fun queueInput(pcm: ByteArray, presentationTimeUs: Long, endOfStream: Boolean): Boolean

    /** Next output buffer, or `null` when none is ready within [timeoutUs]. */
    fun dequeueOutput(timeoutUs: Long): Output?

    fun release()
}

/**
 * Opus dictation encoder (`#wg-live:#39`): feeds exactly one 20 ms PCM16 frame per input buffer and
 * returns each encoded output buffer as one raw RFC 6716 packet, dropping `BUFFER_FLAG_CODEC_CONFIG`
 * (`OpusHead` CSD) and empty buffers, so every returned packet is one WebSocket binary message.
 */
internal class AndroidOpusDictationEncoder(
    private val port: AndroidOpusCodecPort,
    override val wireSampleRateHz: Int,
    private val outputWaitUs: Long = DEFAULT_OUTPUT_WAIT_US,
    private val maxInputStalls: Int = DEFAULT_MAX_INPUT_STALLS,
    private val maxEndOfStreamPolls: Int = DEFAULT_MAX_END_OF_STREAM_POLLS,
) : DictationOpusEncoder {
    override val codec: DictationAudioCodec = DictationAudioCodec.Opus

    private val accumulator = DictationPcmFrameAccumulator(dictationOpusFrameByteSize(wireSampleRateHz))
    private var framesQueued = 0L
    private var endOfStreamQueued = false
    private var released = false

    override fun encode(pcm16LeMono: ByteArray): List<ByteArray> {
        check(!released && !endOfStreamQueued) { "Opus encoder already finished" }
        val packets = ArrayList<ByteArray>()
        for (frame in accumulator.push(pcm16LeMono)) {
            queue(frame, endOfStream = false, packets = packets)
        }
        drainReady(packets, firstWaitUs = 0L)
        return packets
    }

    override fun flush(): List<ByteArray> {
        if (released || endOfStreamQueued) return emptyList()
        val packets = ArrayList<ByteArray>()
        accumulator.drainPadded()?.let { tail -> queue(tail, endOfStream = false, packets = packets) }
        queue(ByteArray(0), endOfStream = true, packets = packets)
        endOfStreamQueued = true
        var idlePolls = 0
        while (idlePolls < maxEndOfStreamPolls) {
            val output = port.dequeueOutput(outputWaitUs)
            if (output == null) {
                idlePolls += 1
                continue
            }
            collect(output, packets)
            if (output.isEndOfStream) break
        }
        return packets
    }

    override fun release() {
        if (released) return
        released = true
        port.release()
    }

    private fun queue(
        frame: ByteArray,
        endOfStream: Boolean,
        packets: MutableList<ByteArray>,
    ) {
        val ptsUs = framesQueued * DICTATION_OPUS_FRAME_DURATION_MS * 1_000L
        var stalls = 0
        while (!port.queueInput(frame, ptsUs, endOfStream)) {
            // Every input buffer is busy: pull finished packets out so the codec can take more.
            drainReady(packets, firstWaitUs = outputWaitUs)
            stalls += 1
            check(stalls < maxInputStalls) { "Opus encoder input stalled" }
        }
        if (frame.isNotEmpty()) framesQueued += 1
    }

    private fun drainReady(
        packets: MutableList<ByteArray>,
        firstWaitUs: Long,
    ) {
        var waitUs = firstWaitUs
        while (true) {
            val output = port.dequeueOutput(waitUs) ?: return
            waitUs = 0L
            collect(output, packets)
            if (output.isEndOfStream) return
        }
    }

    private fun collect(
        output: AndroidOpusCodecPort.Output,
        packets: MutableList<ByteArray>,
    ) {
        if (!output.isCodecConfig && classifyDictationOpusPacket(output.bytes) == DictationOpusPacketClass.Valid) {
            packets += output.bytes
        }
    }

    companion object {
        internal const val DEFAULT_OUTPUT_WAIT_US: Long = 10_000L
        internal const val DEFAULT_MAX_INPUT_STALLS: Int = 50
        internal const val DEFAULT_MAX_END_OF_STREAM_POLLS: Int = 4
    }
}

private class MediaCodecOpusPort(
    private val codec: MediaCodec,
) : AndroidOpusCodecPort {
    private val info = MediaCodec.BufferInfo()

    override fun queueInput(pcm: ByteArray, presentationTimeUs: Long, endOfStream: Boolean): Boolean {
        val index = codec.dequeueInputBuffer(INPUT_WAIT_US)
        if (index < 0) return false
        val buffer = checkNotNull(codec.getInputBuffer(index)) { "Opus encoder input buffer missing" }
        buffer.clear()
        check(pcm.size <= buffer.remaining()) { "Opus encoder input buffer too small" }
        buffer.put(pcm)
        codec.queueInputBuffer(
            index,
            0,
            pcm.size,
            presentationTimeUs,
            if (endOfStream) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0,
        )
        return true
    }

    override fun dequeueOutput(timeoutUs: Long): AndroidOpusCodecPort.Output? {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, timeoutUs)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (index < 0) return null
            val bytes =
                if (info.size > 0) {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer == null) {
                        ByteArray(0)
                    } else {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        ByteArray(info.size).also { buffer.get(it) }
                    }
                } else {
                    ByteArray(0)
                }
            val flags = info.flags
            codec.releaseOutputBuffer(index, false)
            return AndroidOpusCodecPort.Output(
                bytes = bytes,
                isCodecConfig = flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0,
                isEndOfStream = flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0,
            )
        }
    }

    override fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private companion object {
        const val INPUT_WAIT_US: Long = 10_000L
    }
}

/**
 * Platform Opus encoders over `MediaCodec` `audio/opus` (Android 10+ ships `c2.android.opus.encoder`).
 * Returns `null` — and the session uploads PCM16 — when the device has no Opus encoder for the rate or
 * it fails to configure/start.
 */
internal class AndroidMediaCodecOpusEncoderFactory(
    private val findEncoderName: (MediaFormat) -> String? = { format ->
        MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
    },
    private val createPort: (codecName: String, format: MediaFormat) -> AndroidOpusCodecPort = { name, format ->
        val codec = MediaCodec.createByCodecName(name)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (error: Throwable) {
            runCatching { codec.release() }
            throw error
        }
        MediaCodecOpusPort(codec)
    },
    private val logWarning: (String) -> Unit = {},
) : DictationOpusEncoderFactory {
    private val lookupLock = Any()
    private val cachedEncoderNameByRate = HashMap<Int, String?>()

    override fun prewarm(inputSampleRateHz: Int) {
        if (inputSampleRateHz !in DICTATION_OPUS_SAMPLE_RATES_HZ) return
        runCatching { resolveEncoderName(inputSampleRateHz, opusEncoderFormat(inputSampleRateHz)) }
    }

    override fun createOpusEncoder(inputSampleRateHz: Int): DictationOpusEncoder? {
        if (inputSampleRateHz !in DICTATION_OPUS_SAMPLE_RATES_HZ) return null
        return try {
            val format = opusEncoderFormat(inputSampleRateHz)
            val name = resolveEncoderName(inputSampleRateHz, format) ?: return null
            AndroidOpusDictationEncoder(port = createPort(name, format), wireSampleRateHz = inputSampleRateHz)
        } catch (error: Throwable) {
            logWarning("dictation_opus_encoder_unavailable error=${error.javaClass.simpleName}")
            null
        }
    }

    private fun resolveEncoderName(
        inputSampleRateHz: Int,
        format: MediaFormat,
    ): String? {
        synchronized(lookupLock) {
            if (cachedEncoderNameByRate.containsKey(inputSampleRateHz)) {
                return cachedEncoderNameByRate[inputSampleRateHz]
            }
        }
        val resolved = findEncoderName(format)
        synchronized(lookupLock) {
            cachedEncoderNameByRate[inputSampleRateHz] = resolved
        }
        return resolved
    }

    internal companion object {
        /** Mono 16-bit PCM in, VOIP-rate Opus out; 4 KiB input buffers comfortably hold one 20 ms frame. */
        fun opusEncoderFormat(sampleRateHz: Int): MediaFormat =
            MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRateHz, 1).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, DICTATION_OPUS_BITRATE_BPS)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_BYTES)
                setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            }

        private const val MAX_INPUT_BYTES = 4_096
    }
}
