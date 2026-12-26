@file:OptIn(
    build.raft.app.RaftCoreInternalApi::class,
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class,
)

package build.raft.app.data

import build.raft.dictation.core.DICTATION_DEFAULT_SAMPLE_RATE_HZ
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import build.raft.dictation.core.DictationCaptureProfile
import build.raft.dictation.core.DictationStopReason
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
    fun opusEncoderHostSlices20MsFramesFiltersContainerHeadersAndFlushesPaddedTail() {
        val seenFrames = mutableListOf<ByteArray>()
        var flushCalls = 0
        var releaseCalls = 0
        val validPacket1 = byteArrayOf(0x78, 0x11, 0x22, 0x33)
        val validPacket2 = byteArrayOf(0x78, 0x44, 0x55)
        val oggHeaderPacket = "OggS\u0000\u0002".encodeToByteArray()
        val opusHeadPacket = "OpusHead\u0001".encodeToByteArray()
        val fakeFactory =
            object : RaftIosVoiceDictationNativeOpusEncoderFactory {
                override fun createOpusEncoder(inputSampleRateHz: Int): RaftIosVoiceDictationNativeOpusEncoder? {
                    if (inputSampleRateHz != DICTATION_DEFAULT_SAMPLE_RATE_HZ) return null
                    return object : RaftIosVoiceDictationNativeOpusEncoder {
                        override val wireSampleRateHz: Int = inputSampleRateHz

                        override fun encodeFrame(pcm16LeMono: NSData): List<NSData> {
                            val bytes = ByteArray(pcm16LeMono.length.toInt())
                            if (bytes.isNotEmpty() && pcm16LeMono.bytes != null) {
                                bytes.usePinned { pinned ->
                                    platform.posix.memcpy(pinned.addressOf(0), pcm16LeMono.bytes, pcm16LeMono.length)
                                }
                            }
                            seenFrames += bytes
                            return listOf(
                                oggHeaderPacket.toNsData(),
                                validPacket1.toNsData(),
                                ByteArray(0).toNsData(),
                            )
                        }

                        override fun flush(): List<NSData> {
                            flushCalls += 1
                            return listOf(opusHeadPacket.toNsData(), validPacket2.toNsData())
                        }

                        override fun releaseEncoder() {
                            releaseCalls += 1
                        }
                    }
                }
            }

        try {
            RaftIosVoiceDictationRecorderHost.installOpusEncoderFactory(fakeFactory)
            assertTrue(RaftIosVoiceDictationRecorderHost.isOpusEncoderFactoryInstalled())
            val factory = assertNotNull(defaultVoiceDictationPlatformPorts().opusEncoderFactoryProvider())

            // Unsupported input rate rejected before hitting native factory.
            assertNull(factory.createOpusEncoder(44_100))

            val encoder = assertNotNull(factory.createOpusEncoder(DICTATION_DEFAULT_SAMPLE_RATE_HZ))
            assertEquals(DICTATION_DEFAULT_SAMPLE_RATE_HZ, encoder.wireSampleRateHz)

            // 16 kHz * 20 ms * 2 bytes = 640 bytes per frame; feed 1.5 frames (960 bytes).
            val pcm = ByteArray(960) { index -> (index % 127).toByte() }
            val livePackets = encoder.encode(pcm)
            assertEquals(1, seenFrames.size)
            assertEquals(640, seenFrames[0].size)
            assertEquals(1, livePackets.size)
            assertContentEquals(validPacket1, livePackets[0])

            // Flush pads remaining 320 bytes with silence to a 640-byte 20 ms frame and drains flush().
            val flushed = encoder.flush()
            assertEquals(2, seenFrames.size)
            assertEquals(640, seenFrames[1].size)
            assertTrue(seenFrames[1].copyOfRange(320, 640).all { it == 0.toByte() })
            assertEquals(1, flushCalls)
            assertEquals(2, flushed.size)
            assertContentEquals(validPacket1, flushed[0])
            assertContentEquals(validPacket2, flushed[1])

            // Second flush and second release are safe idempotent no-ops.
            assertTrue(encoder.flush().isEmpty())
            encoder.release()
            encoder.release()
            assertEquals(1, releaseCalls)
        } finally {
            RaftIosVoiceDictationRecorderHost.unregister()
            assertFalse(RaftIosVoiceDictationRecorderHost.isOpusEncoderFactoryInstalled())
            assertNull(defaultVoiceDictationPlatformPorts().opusEncoderFactoryProvider())
        }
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

    @Test
    fun startWithCaptureProfileForwardsWireTokenAndMapsActiveCaptureProfileToken() = runTest {
        val startedProfiles = mutableListOf<String>()
        var reportedToken: String? = null
        var throwOnToken = false
        val fakeNative =
            object : RaftIosVoiceDictationNativeRecorder {
                override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ

                override fun activeCaptureProfileToken(): String? {
                    if (throwOnToken) throw IllegalStateException("audio session unavailable")
                    return reportedToken
                }

                override fun startCapture(listener: RaftIosVoiceDictationRecorderListener) {
                    startCaptureWithProfile(listener, DictationCaptureProfile.Raw.wire)
                }

                override fun startCaptureWithProfile(
                    listener: RaftIosVoiceDictationRecorderListener,
                    captureProfile: String,
                ) {
                    startedProfiles += captureProfile
                    reportedToken = captureProfile
                    listener.onStarted(RaftIosVoiceDictationStartStatus.STARTED, null)
                }

                override fun stopCapture() = Unit
            }

        val source = createIosVoiceDictationAudioSource(fakeNative)
        assertNull(source.activeCaptureProfile())

        assertEquals<DictationAudioStartResult>(
            DictationAudioStartResult.Started,
            source.start(DictationCaptureProfile.VoiceProcessing) { _, _ -> },
        )
        assertEquals(DictationCaptureProfile.VoiceProcessing, source.activeCaptureProfile())

        assertEquals<DictationAudioStartResult>(
            DictationAudioStartResult.Started,
            source.start { _, _ -> },
        )
        assertEquals(DictationCaptureProfile.Raw, source.activeCaptureProfile())
        assertEquals(listOf("voice_processing", "raw"), startedProfiles)

        reportedToken = "unexpected_token"
        assertNull(source.activeCaptureProfile())
        reportedToken = null
        assertNull(source.activeCaptureProfile())
        throwOnToken = true
        assertNull(source.activeCaptureProfile())
    }

    @Test
    fun captureInterruptionMapsReasonTokensDeliversTailFirstAndDropsLateCallbacks() = runTest {
        val tailBytes = byteArrayOf(11, 12, 13, 14)
        val lateBytes = byteArrayOf(15, 16)
        val receivedChunks = mutableListOf<ByteArray>()
        val interruptions = mutableListOf<DictationStopReason>()
        var activeListener: RaftIosVoiceDictationRecorderListener? = null

        val fakeNative =
            object : RaftIosVoiceDictationNativeRecorder {
                override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ

                override fun startCapture(listener: RaftIosVoiceDictationRecorderListener) {
                    activeListener = listener
                    listener.onStarted(RaftIosVoiceDictationStartStatus.STARTED, null)
                }

                override fun stopCapture() = Unit
            }

        val source = createIosVoiceDictationAudioSource(fakeNative)

        // 1. OS interruption token maps to Interruption after delivering tail chunks; post-interruption callbacks drop.
        assertEquals<DictationAudioStartResult>(
            DictationAudioStartResult.Started,
            source.start(
                captureProfile = DictationCaptureProfile.Raw,
                onChunk = { pcm, _ -> if (pcm.isNotEmpty()) receivedChunks += pcm },
                onInterrupted = { interruptions += it },
            ),
        )
        val firstListener = assertNotNull(activeListener)
        firstListener.onPcmChunk(tailBytes.toNsData(), 0.5f)
        firstListener.onCaptureInterrupted(RaftIosVoiceDictationInterruptionReason.INTERRUPTION)
        firstListener.onPcmChunk(lateBytes.toNsData(), 0.7f)
        firstListener.onCaptureInterrupted(RaftIosVoiceDictationInterruptionReason.ROUTE_CHANGE)

        assertEquals(1, receivedChunks.size)
        assertContentEquals(tailBytes, receivedChunks[0])
        assertEquals(listOf(DictationStopReason.Interruption), interruptions)

        // 2. Route change token maps to RouteChange on a fresh capture generation.
        assertEquals<DictationAudioStartResult>(
            DictationAudioStartResult.Started,
            source.start(
                captureProfile = DictationCaptureProfile.Raw,
                onChunk = { _, _ -> },
                onInterrupted = { interruptions += it },
            ),
        )
        assertNotNull(activeListener).onCaptureInterrupted(RaftIosVoiceDictationInterruptionReason.ROUTE_CHANGE)
        assertEquals(
            listOf(DictationStopReason.Interruption, DictationStopReason.RouteChange),
            interruptions,
        )

        // 3. Unknown reason token falls back safely to Interruption; stop() drops subsequent callbacks.
        assertEquals<DictationAudioStartResult>(
            DictationAudioStartResult.Started,
            source.start(
                captureProfile = DictationCaptureProfile.Raw,
                onChunk = { _, _ -> },
                onInterrupted = { interruptions += it },
            ),
        )
        val thirdListener = assertNotNull(activeListener)
        thirdListener.onCaptureInterrupted("unexpected_reason")
        assertEquals(
            listOf(
                DictationStopReason.Interruption,
                DictationStopReason.RouteChange,
                DictationStopReason.Interruption,
            ),
            interruptions,
        )

        assertEquals<DictationAudioStartResult>(
            DictationAudioStartResult.Started,
            source.start(
                captureProfile = DictationCaptureProfile.Raw,
                onChunk = { _, _ -> },
                onInterrupted = { interruptions += it },
            ),
        )
        val fourthListener = assertNotNull(activeListener)
        source.stop()
        fourthListener.onCaptureInterrupted(RaftIosVoiceDictationInterruptionReason.INTERRUPTION)
        assertEquals(3, interruptions.size)
    }

    private fun ByteArray.toNsData(): NSData =
        if (isEmpty()) {
            NSData()
        } else {
            usePinned { pinned ->
                NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
            }
        }
}
