@file:OptIn(
    build.raft.app.RaftCoreInternalApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class,
)

package build.raft.app.data

import build.raft.dictation.core.DICTATION_DEFAULT_SAMPLE_RATE_HZ
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSData
import platform.Foundation.create

class IosVoiceDictationAudioRecorderBridgeIosTest {
    @Test
    fun stopDeliversSynchronousTailChunkBeforeInvalidatingGenerationAndDropsPostStopCallbacks() = runTest {
        val liveBytes = byteArrayOf(1, 2, 3, 4)
        val tailBytes = byteArrayOf(5, 6, 7, 8)
        val lateBytes = byteArrayOf(9, 10)

        var activeListener: RaftIosVoiceDictationRecorderListener? = null
        val fakeNative =
            object : RaftIosVoiceDictationNativeRecorder {
                override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ

                override fun startCapture(listener: RaftIosVoiceDictationRecorderListener) {
                    activeListener = listener
                    listener.onStarted(RaftIosVoiceDictationStartStatus.STARTED, null)
                }

                override fun stopCapture() {
                    activeListener?.onPcmChunk(tailBytes.toNsData(), 0.45f)
                }
            }

        try {
            RaftIosVoiceDictationRecorderHost.install(fakeNative)
            assertTrue(RaftIosVoiceDictationRecorderHost.isInstalled())
            assertEquals(DICTATION_DEFAULT_SAMPLE_RATE_HZ, RaftIosVoiceDictationRecorderHost.currentSampleRateHz())

            val ports = defaultVoiceDictationPlatformPorts()
            assertNull(ports.opusEncoderFactoryProvider())
            val audioSource: DictationAudioSource = assertNotNull(ports.audioSourceProvider())

            val receivedChunks = mutableListOf<ByteArray>()
            val receivedLevels = mutableListOf<Float>()
            val startResult =
                audioSource.start { pcm16, level ->
                    if (pcm16.isNotEmpty()) receivedChunks += pcm16
                    if (level != null) receivedLevels += level
                }
            assertEquals<DictationAudioStartResult>(DictationAudioStartResult.Started, startResult)

            activeListener?.onPcmChunk(liveBytes.toNsData(), 0.6f)
            assertEquals(1, receivedChunks.size)
            assertContentEquals(liveBytes, receivedChunks[0])

            audioSource.stop()
            assertEquals(2, receivedChunks.size)
            assertContentEquals(tailBytes, receivedChunks[1])
            assertEquals(listOf(0.6f, 0.45f), receivedLevels)

            // Any stray callback arriving after stop() returns must be dropped by the bumped generation.
            activeListener?.onPcmChunk(lateBytes.toNsData(), 0.8f)
            assertEquals(2, receivedChunks.size)
        } finally {
            RaftIosVoiceDictationRecorderHost.unregister()
            assertFalse(RaftIosVoiceDictationRecorderHost.isInstalled())
            assertNull(defaultVoiceDictationPlatformPorts().audioSourceProvider())
        }
    }

    @Test
    fun createIosVoiceDictationAudioSourceWrapsNativeRecorderDirectlyWithoutHostState() = runTest {
        RaftIosVoiceDictationRecorderHost.unregister()
        val fakeNative =
            object : RaftIosVoiceDictationNativeRecorder {
                override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ

                override fun startCapture(listener: RaftIosVoiceDictationRecorderListener) {
                    listener.onStarted(RaftIosVoiceDictationStartStatus.PERMISSION_DENIED, null)
                }

                override fun stopCapture() = Unit
            }

        val source = createIosVoiceDictationAudioSource(fakeNative)
        assertFalse(RaftIosVoiceDictationRecorderHost.isInstalled())
        assertEquals(DICTATION_DEFAULT_SAMPLE_RATE_HZ, source.sampleRateHz)
        assertFalse(source.hasPermission())
        assertEquals<DictationAudioStartResult>(
            DictationAudioStartResult.PermissionDenied,
            source.start { _, _ -> },
        )
    }

    @Test
    fun hasPermissionDelegatesToNativeRecorderAndFailsClosedOnThrow() {
        var granted = false
        var shouldThrow = false
        val fakeNative =
            object : RaftIosVoiceDictationNativeRecorder {
                override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ

                override fun hasMicrophonePermission(): Boolean {
                    if (shouldThrow) throw IllegalStateException("audio session unavailable")
                    return granted
                }

                override fun startCapture(listener: RaftIosVoiceDictationRecorderListener) = Unit

                override fun stopCapture() = Unit
            }

        val source = createIosVoiceDictationAudioSource(fakeNative)
        assertFalse(source.hasPermission())
        granted = true
        assertTrue(source.hasPermission())
        shouldThrow = true
        assertFalse(source.hasPermission())
    }

    private fun ByteArray.toNsData(): NSData =
        usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
        }
}
