package build.raft.app

import android.app.Application
import build.raft.dictation.core.DictationAudioCodec
import build.raft.dictation.core.DictationOpusEncoder
import build.raft.dictation.core.DictationOpusEncoderFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Opus dictation upload (#wg-live:#39): MediaCodec output framing and the PCM16 fallback.
class AndroidOpusDictationEncoderTest {
    @Test
    fun feedsOneTwentyMsFramePerInputAndSkipsCodecConfigAndEmptyBuffers() {
        val opusHead = "OpusHead".encodeToByteArray() + ByteArray(11) { 1 }
        val port =
            FakePort(
                outputs =
                    ArrayDeque(
                        listOf(
                            AndroidOpusCodecPort.Output(opusHead, isCodecConfig = true, isEndOfStream = false),
                            AndroidOpusCodecPort.Output(ByteArray(8) { 2 }, isCodecConfig = true, isEndOfStream = false),
                            AndroidOpusCodecPort.Output(ByteArray(0), isCodecConfig = false, isEndOfStream = false),
                            AndroidOpusCodecPort.Output(byteArrayOf(0x48, 1), isCodecConfig = false, isEndOfStream = false),
                            AndroidOpusCodecPort.Output(byteArrayOf(0x48, 2), isCodecConfig = false, isEndOfStream = false),
                        ),
                    ),
            )
        val encoder: DictationOpusEncoder = AndroidOpusDictationEncoder(port = port, wireSampleRateHz = 16_000)
        assertEquals(DictationAudioCodec.Opus, encoder.codec)

        val packets = encoder.encode(ByteArray(3_200) { 3 })

        assertEquals(5, port.inputs.size)
        assertTrue(port.inputs.all { it.pcm.size == 640 && !it.endOfStream })
        assertEquals(listOf(0L, 20_000L, 40_000L, 60_000L, 80_000L), port.inputs.map { it.ptsUs })
        assertEquals(2, packets.size)
        assertArrayEquals(byteArrayOf(0x48, 1), packets[0])
        assertArrayEquals(byteArrayOf(0x48, 2), packets[1])
    }

    @Test
    fun flushPadsTheTailQueuesEndOfStreamAndDrainsTheLastPackets() {
        val port = FakePort(outputs = ArrayDeque())
        val encoder = AndroidOpusDictationEncoder(port = port, wireSampleRateHz = 16_000, maxEndOfStreamPolls = 3)
        assertTrue(encoder.encode(ByteArray(100) { 4 }).isEmpty())
        assertTrue("no input until a whole frame is buffered", port.inputs.isEmpty())

        port.outputs += AndroidOpusCodecPort.Output(byteArrayOf(0x48, 9), isCodecConfig = false, isEndOfStream = false)
        port.outputs += AndroidOpusCodecPort.Output(ByteArray(0), isCodecConfig = false, isEndOfStream = true)
        val tail = encoder.flush()

        assertEquals(2, port.inputs.size)
        assertEquals(640, port.inputs[0].pcm.size)
        assertEquals(4, port.inputs[0].pcm[99].toInt())
        assertEquals(0, port.inputs[0].pcm[100].toInt())
        assertTrue(port.inputs[1].endOfStream)
        assertEquals(0, port.inputs[1].pcm.size)
        assertEquals(1, tail.size)
        assertArrayEquals(byteArrayOf(0x48, 9), tail.single())
        assertTrue("flush is one-shot", encoder.flush().isEmpty())

        encoder.release()
        encoder.release()
        assertEquals(1, port.releaseCalls)
    }

    @Test
    fun busyInputDrainsOutputsAndGivesUpAfterTheStallBudget() {
        val port = FakePort(outputs = ArrayDeque(), acceptInput = { false })
        val encoder = AndroidOpusDictationEncoder(port = port, wireSampleRateHz = 16_000, maxInputStalls = 3)
        val failure = runCatching { encoder.encode(ByteArray(640)) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(3, port.dequeueCalls)
    }

    private class Input(val pcm: ByteArray, val ptsUs: Long, val endOfStream: Boolean)

    private class FakePort(
        val outputs: ArrayDeque<AndroidOpusCodecPort.Output>,
        private val acceptInput: () -> Boolean = { true },
    ) : AndroidOpusCodecPort {
        val inputs = mutableListOf<Input>()
        var dequeueCalls = 0
        var releaseCalls = 0

        override fun queueInput(pcm: ByteArray, presentationTimeUs: Long, endOfStream: Boolean): Boolean {
            if (!acceptInput()) return false
            inputs += Input(pcm.copyOf(), presentationTimeUs, endOfStream)
            return true
        }

        override fun dequeueOutput(timeoutUs: Long): AndroidOpusCodecPort.Output? {
            dequeueCalls += 1
            return outputs.removeFirstOrNull()
        }

        override fun release() {
            releaseCalls += 1
        }
    }
}

/** Robolectric has no `audio/opus` encoder in its codec list: the real factory falls back to PCM16. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidOpusDictationEncoderRobolectricTest {
    @Test
    fun deviceWithoutOpusEncoderYieldsNoEncoder() {
        assertNull(AndroidMediaCodecOpusEncoderFactory().createOpusEncoder(16_000))
    }

    @Test
    fun factoryReturnsNullForUnsupportedRateMissingEncoderOrConfigureFailure() {
        assertNull(AndroidMediaCodecOpusEncoderFactory(findEncoderName = { "c2.android.opus.encoder" }).createOpusEncoder(44_100))
        assertNull(AndroidMediaCodecOpusEncoderFactory(findEncoderName = { null }).createOpusEncoder(16_000))
        val warnings = mutableListOf<String>()
        val throwing =
            AndroidMediaCodecOpusEncoderFactory(
                findEncoderName = { "c2.android.opus.encoder" },
                createPort = { _, _ -> throw IllegalStateException("configure failed") },
                logWarning = { warnings += it },
            )
        assertNull(throwing.createOpusEncoder(16_000))
        assertEquals(listOf("dictation_opus_encoder_unavailable error=IllegalStateException"), warnings)
        val factory: DictationOpusEncoderFactory =
            AndroidMediaCodecOpusEncoderFactory(
                findEncoderName = { "c2.android.opus.encoder" },
                createPort = { _, _ -> NoopPort },
            )
        val ok = factory.createOpusEncoder(16_000)
        assertEquals(16_000, ok?.wireSampleRateHz)
        ok?.release()
    }

    @Test
    fun prewarmCachesCodecLookupSoCreateOpusEncoderDoesNotRescanMediaCodecList() {
        var lookupCount = 0
        val factory =
            AndroidMediaCodecOpusEncoderFactory(
                findEncoderName = {
                    lookupCount += 1
                    "c2.android.opus.encoder"
                },
                createPort = { _, _ -> NoopPort },
            )
        factory.prewarm(16_000)
        factory.prewarm(16_000)
        assertEquals(1, lookupCount)
        val first = factory.createOpusEncoder(16_000)
        val second = factory.createOpusEncoder(16_000)
        assertEquals(1, lookupCount)
        assertEquals(16_000, first?.wireSampleRateHz)
        assertEquals(16_000, second?.wireSampleRateHz)
        first?.release()
        second?.release()
    }
}

private object NoopPort : AndroidOpusCodecPort {
    override fun queueInput(pcm: ByteArray, presentationTimeUs: Long, endOfStream: Boolean): Boolean = true

    override fun dequeueOutput(timeoutUs: Long): AndroidOpusCodecPort.Output? = null

    override fun release() = Unit
}
