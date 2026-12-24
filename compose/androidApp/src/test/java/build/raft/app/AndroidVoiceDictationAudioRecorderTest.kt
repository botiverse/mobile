package build.raft.app

import android.media.MediaRecorder
import build.raft.app.data.VoiceDictationPlatformPorts
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import build.raft.dictation.core.DictationCaptureProfile
import build.raft.dictation.core.computeDictationPcm16LeLevel
import build.raft.dictation.core.dictationChunkByteSize
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidVoiceDictationAudioRecorderTest {

    @Test
    fun permissionDeniedReturnsPermissionDeniedWithoutOpeningAudioSource() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var sourceCreated = false
        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Denied },
                sourceFactory = { _, _ ->
                    sourceCreated = true
                    FakePcmSource(emptyList())
                },
                captureDispatcher = dispatcher,
                logWarning = {},
            )

        val result = recorder.start { _, _ -> }
        assertEquals(DictationAudioStartResult.PermissionDenied, result)
        assertFalse(sourceCreated)
    }

    @Test
    fun missingForegroundActivityReturnsDeviceUnavailable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var sourceCreated = false
        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.NoForegroundActivity },
                sourceFactory = { _, _ ->
                    sourceCreated = true
                    FakePcmSource(emptyList())
                },
                captureDispatcher = dispatcher,
                logWarning = {},
            )

        val result = recorder.start { _, _ -> }
        assertEquals(DictationAudioStartResult.DeviceUnavailable, result)
        assertFalse(sourceCreated)
    }

    @Test
    fun unavailableAudioSourceReturnsDeviceUnavailable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> null },
                captureDispatcher = dispatcher,
                logWarning = {},
            )

        val result = recorder.start { _, _ -> }
        assertEquals(DictationAudioStartResult.DeviceUnavailable, result)
    }

    @Test
    fun accumulatesPartialReadsInto100msChunksComputesRmsLevelsAndReleasesOnceOnIdempotentStop() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val chunkBytes = dictationChunkByteSize(sampleRateHz = 16_000, durationMs = 100)
        assertEquals(3_200, chunkBytes)

        // Feed partial reads (1,000 + 1,000 + 1,200 = 3,200 bytes for chunk 1, plus 600-byte tail).
        val speechSample = pcm16LeChunk(sample = 4_000, byteSize = 3_800)
        val fakeSource =
            FakePcmSource(
                reads =
                    listOf(
                        speechSample.copyOfRange(0, 1_000),
                        speechSample.copyOfRange(1_000, 2_000),
                        speechSample.copyOfRange(2_000, 3_200),
                        speechSample.copyOfRange(3_200, 3_800),
                    ),
            )
        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { rate, bytes ->
                    assertEquals(16_000, rate)
                    assertEquals(3_200, bytes)
                    fakeSource
                },
                captureDispatcher = dispatcher,
                logWarning = {},
            )

        val chunks = mutableListOf<ByteArray>()
        val levels = mutableListOf<Float>()

        val result =
            recorder.start { pcm16, level ->
                if (pcm16.isNotEmpty()) chunks += pcm16
                if (level != null) levels += level
            }
        assertEquals(DictationAudioStartResult.Started, result)

        advanceUntilIdle()

        assertEquals(2, chunks.size)
        assertArrayEquals(speechSample.copyOfRange(0, 3_200), chunks[0])
        assertArrayEquals(speechSample.copyOfRange(3_200, 3_800), chunks[1])
        assertEquals(2, levels.size)
        assertTrue(levels[0] > 0.2f && levels[0] <= 1f)
        assertTrue(levels[1] > 0.2f && levels[1] <= 1f)

        // Idempotent stop never throws and releases underlying AudioRecord cleanly.
        recorder.stop()
        recorder.stop()
        assertTrue(fakeSource.releaseCount.get() >= 1)
    }

    @Test
    fun emitsUntouchedRawPcmBytesWhileCalibratingHandheldAndLoudSpeechVisualLevels() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val roomNoise = pcm16LeChunk(sample = 100, byteSize = 3_200)
        val handheldSpeech = pcm16LeChunk(sample = 700, byteSize = 3_200)
        val loudCloseSpeech = pcm16LeChunk(sample = 6_000, byteSize = 3_200)
        val moderateCloseSyllable = pcm16LeChunk(sample = 2_600, byteSize = 3_200)
        val inputChunks =
            listOf(
                roomNoise,
                handheldSpeech,
                loudCloseSpeech,
                loudCloseSpeech,
                loudCloseSpeech,
                loudCloseSpeech,
                loudCloseSpeech,
                loudCloseSpeech,
                moderateCloseSyllable,
            )
        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> FakePcmSource(reads = inputChunks) },
                captureDispatcher = dispatcher,
                logWarning = {},
            )

        val emittedChunks = mutableListOf<ByteArray>()
        val emittedLevels = mutableListOf<Float>()
        val result =
            recorder.start { pcm16, level ->
                if (pcm16.isNotEmpty()) emittedChunks += pcm16
                if (level != null) emittedLevels += level
            }
        assertEquals(DictationAudioStartResult.Started, result)
        advanceUntilIdle()

        assertEquals(inputChunks.size, emittedChunks.size)
        for (i in inputChunks.indices) {
            assertArrayEquals("chunk $i raw PCM bytes must never be altered", inputChunks[i], emittedChunks[i])
        }

        // Room noise stays at 0f; handheld un-AGC'd speech (~0.021 RMS) registers strongly;
        // loud close-up speech adapts ceiling upward so the quieter 2600-sample syllable drops visibly.
        assertEquals(0f, emittedLevels[0], 0.0001f)
        assertTrue("expected strong handheld speech level, got ${emittedLevels[1]}", emittedLevels[1] > 0.35f && emittedLevels[1] < 0.70f)
        assertTrue("expected loud close-up peak > 0.95, got ${emittedLevels[7]}", emittedLevels[7] > 0.95f)
        assertTrue(
            "expected adapted ceiling to preserve syllable modulation (${emittedLevels[7]} -> ${emittedLevels[8]})",
            emittedLevels[8] < emittedLevels[7] - 0.05f,
        )
        recorder.stop()
    }

    @Test
    fun stopFlushesPartialSub100msTailChunkViaStopRecordingBeforeRelease() = runBlocking<Unit> {
        val fullChunk = pcm16LeChunk(sample = 3_500, byteSize = 3_200)
        // Odd byte count (1,201) verifies PCM16 2-byte alignment -> flushes 1,200 bytes.
        val tailBytes = pcm16LeChunk(sample = 4_200, byteSize = 1_201)
        val events = CopyOnWriteArrayList<String>()
        val blockingReadEntered = CountDownLatch(1)
        val unblockRead = CountDownLatch(1)
        val released = CountDownLatch(1)

        val blockingSource =
            object : AndroidVoiceDictationPcmSource {
                private var step = 0

                override fun startRecording(): Boolean = true

                override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
                    return when (step++) {
                        0 -> {
                            fullChunk.copyInto(buffer, destinationOffset = offset, startIndex = 0, endIndex = fullChunk.size)
                            fullChunk.size
                        }
                        1 -> {
                            val count = minOf(size, tailBytes.size)
                            tailBytes.copyInto(buffer, destinationOffset = offset, startIndex = 0, endIndex = count)
                            count
                        }
                        else -> {
                            blockingReadEntered.countDown()
                            unblockRead.await(2, TimeUnit.SECONDS)
                            0
                        }
                    }
                }

                override fun stopRecording() {
                    events += "stopRecording"
                    unblockRead.countDown()
                }

                override fun stopAndRelease() {
                    events += "stopAndRelease"
                    unblockRead.countDown()
                    released.countDown()
                }
            }

        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> blockingSource },
                captureDispatcher = Dispatchers.IO,
                logWarning = {},
            )

        val chunks = CopyOnWriteArrayList<ByteArray>()
        val levels = CopyOnWriteArrayList<Float>()
        val result =
            recorder.start { pcm16, level ->
                if (pcm16.isNotEmpty()) chunks += pcm16
                if (level != null) levels += level
            }
        assertEquals(DictationAudioStartResult.Started, result)
        assertTrue(blockingReadEntered.await(2, TimeUnit.SECONDS))
        assertEquals(1, chunks.size)

        recorder.stop()

        assertEquals(2, chunks.size)
        assertArrayEquals(fullChunk, chunks[0])
        assertEquals(1_200, chunks[1].size)
        assertArrayEquals(tailBytes.copyOf(1_200), chunks[1])
        assertEquals(2, levels.size)
        assertTrue(levels[1] > 0.2f && levels[1] <= 1f)
        assertTrue("background release must finish promptly", released.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("stopRecording", "stopAndRelease"), events.toList())
    }

    @Test
    fun stopReturnsImmediatelyAfterTailFlushWithoutWaitingForSlowRelease() = runBlocking<Unit> {
        val tailBytes = pcm16LeChunk(sample = 4_000, byteSize = 640)
        val blockingReadEntered = CountDownLatch(1)
        val unblockRead = CountDownLatch(1)
        val releaseEntered = CountDownLatch(1)
        val allowReleaseFinish = CountDownLatch(1)
        val releaseCompleted = CountDownLatch(1)

        val slowReleaseSource =
            object : AndroidVoiceDictationPcmSource {
                private var step = 0

                override fun startRecording(): Boolean = true

                override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
                    return if (step++ == 0) {
                        val count = minOf(size, tailBytes.size)
                        tailBytes.copyInto(buffer, destinationOffset = offset, startIndex = 0, endIndex = count)
                        count
                    } else {
                        blockingReadEntered.countDown()
                        unblockRead.await(2, TimeUnit.SECONDS)
                        0
                    }
                }

                override fun stopRecording() {
                    unblockRead.countDown()
                }

                override fun stopAndRelease() {
                    releaseEntered.countDown()
                    allowReleaseFinish.await(2, TimeUnit.SECONDS)
                    releaseCompleted.countDown()
                }
            }

        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> slowReleaseSource },
                captureDispatcher = Dispatchers.IO,
                logWarning = {},
            )

        val chunks = CopyOnWriteArrayList<ByteArray>()
        assertEquals(
            DictationAudioStartResult.Started,
            recorder.start { pcm16, _ -> if (pcm16.isNotEmpty()) chunks += pcm16 },
        )
        assertTrue(blockingReadEntered.await(2, TimeUnit.SECONDS))

        // stop() must return as soon as the tail chunk is flushed, even while release() is still blocked.
        recorder.stop()
        assertEquals(1, chunks.size)
        assertArrayEquals(tailBytes, chunks[0])
        assertTrue(releaseEntered.await(2, TimeUnit.SECONDS))
        assertEquals(1L, releaseCompleted.count)

        allowReleaseFinish.countDown()
        assertTrue(releaseCompleted.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun stopTimesOutAndForcesReleaseWithoutLeakingTailWhenReadIgnoresStopRecording() = runBlocking<Unit> {
        val partialTail = pcm16LeChunk(sample = 4_000, byteSize = 800)
        val blockingReadEntered = CountDownLatch(1)
        val unblockOnRelease = CountDownLatch(1)
        val releaseCalls = AtomicInteger(0)

        val stubbornSource =
            object : AndroidVoiceDictationPcmSource {
                private var step = 0

                override fun startRecording(): Boolean = true

                override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
                    return if (step++ == 0) {
                        partialTail.copyInto(buffer, destinationOffset = offset, startIndex = 0, endIndex = partialTail.size)
                        partialTail.size
                    } else {
                        blockingReadEntered.countDown()
                        unblockOnRelease.await(2, TimeUnit.SECONDS)
                        0
                    }
                }

                override fun stopRecording() {
                    // Simulate a buggy HAL whose read() ignores stop() until release().
                }

                override fun stopAndRelease() {
                    releaseCalls.incrementAndGet()
                    unblockOnRelease.countDown()
                }
            }

        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> stubbornSource },
                captureDispatcher = Dispatchers.IO,
                logWarning = {},
                stopJoinTimeoutMs = 50L,
            )

        val chunks = CopyOnWriteArrayList<ByteArray>()
        assertEquals(
            DictationAudioStartResult.Started,
            recorder.start { pcm16, _ -> if (pcm16.isNotEmpty()) chunks += pcm16 },
        )
        assertTrue(blockingReadEntered.await(2, TimeUnit.SECONDS))

        recorder.stop()

        assertTrue(releaseCalls.get() >= 1)
        assertTrue("timed-out stop fallback must discard stale tail", chunks.isEmpty())
    }

    @Test
    fun startSupersedingActiveCaptureDiscardsOrphanedTailFromPreviousSession() = runBlocking<Unit> {
        val partialFirst = pcm16LeChunk(sample = 3_800, byteSize = 600)
        val fullSecond = pcm16LeChunk(sample = 3_900, byteSize = 3_200)
        val firstReadBlocked = CountDownLatch(1)
        val firstReleased = CountDownLatch(1)
        val secondReadDone = CountDownLatch(1)
        val sourceCount = AtomicInteger(0)

        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ ->
                    if (sourceCount.getAndIncrement() == 0) {
                        object : AndroidVoiceDictationPcmSource {
                            private var step = 0

                            override fun startRecording(): Boolean = true

                            override fun read(buffer: ByteArray, offset: Int, size: Int): Int =
                                if (step++ == 0) {
                                    partialFirst.copyInto(buffer, destinationOffset = offset)
                                    partialFirst.size
                                } else {
                                    firstReadBlocked.countDown()
                                    firstReleased.await(2, TimeUnit.SECONDS)
                                    0
                                }

                            override fun stopAndRelease() {
                                firstReleased.countDown()
                            }
                        }
                    } else {
                        object : AndroidVoiceDictationPcmSource {
                            private var step = 0

                            override fun startRecording(): Boolean = true

                            override fun read(buffer: ByteArray, offset: Int, size: Int): Int =
                                if (step++ == 0) {
                                    fullSecond.copyInto(buffer, destinationOffset = offset)
                                    fullSecond.size
                                } else {
                                    secondReadDone.countDown()
                                    0
                                }

                            override fun stopAndRelease() = Unit
                        }
                    }
                },
                captureDispatcher = Dispatchers.IO,
                logWarning = {},
            )

        val firstChunks = CopyOnWriteArrayList<ByteArray>()
        val secondChunks = CopyOnWriteArrayList<ByteArray>()
        assertEquals(
            DictationAudioStartResult.Started,
            recorder.start { pcm16, _ -> if (pcm16.isNotEmpty()) firstChunks += pcm16 },
        )
        assertTrue(firstReadBlocked.await(2, TimeUnit.SECONDS))

        assertEquals(
            DictationAudioStartResult.Started,
            recorder.start { pcm16, _ -> if (pcm16.isNotEmpty()) secondChunks += pcm16 },
        )
        assertTrue(secondReadDone.await(2, TimeUnit.SECONDS))
        recorder.stop()

        assertTrue("superseded capture must discard orphaned tail", firstChunks.isEmpty())
        assertEquals(1, secondChunks.size)
        assertArrayEquals(fullSecond, secondChunks[0])
    }

    @Test
    fun releaseAfterMicrophoneOpensButBeforeStartResumesClosesIt() {
        val caller = ManualDispatcher()
        val capture = ManualDispatcher()
        val source = OpenTrackingSource(capture)
        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> source },
                captureDispatcher = capture,
                logWarning = {},
            )
        val startJob = CoroutineScope(caller).launch { recorder.start { _, _ -> } }
        caller.runAll()
        capture.runAll()
        assertEquals("the microphone is open while start still waits for its caller", 1, source.startCount)

        startJob.cancel()
        drain(caller, capture)
        assertTrue("start must end as cancelled", startJob.isCancelled && startJob.isCompleted)
        CoroutineScope(caller).launch { recorder.stop() }
        drain(caller, capture)

        assertEquals("the microphone must be released once, on the capture dispatcher", listOf(true), source.releasedOnCaptureDispatcher)
    }

    @Test
    fun releaseWhileMicrophoneIsBeingCreatedNeverOpensItAndReleasesIt() {
        val caller = ManualDispatcher()
        val capture = ManualDispatcher()
        val source = OpenTrackingSource(capture)
        lateinit var startJob: Job
        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> source.also { startJob.cancel() } },
                captureDispatcher = capture,
                logWarning = {},
            )
        startJob = CoroutineScope(caller).launch { recorder.start { _, _ -> } }
        drain(caller, capture)

        assertTrue("start must end as cancelled", startJob.isCancelled && startJob.isCompleted)
        assertEquals("a cancelled start must not open the microphone", 0, source.startCount)
        assertEquals("the microphone must be released once, on the capture dispatcher", listOf(true), source.releasedOnCaptureDispatcher)
    }

    @Test
    fun pcmLevelMatchesZeroForSilenceAndRoomNoiseAndNonZeroForHandheldSpeech() {
        assertEquals(0f, computeDictationPcm16LeLevel(ByteArray(3_200)), 0.0001f)
        assertEquals(0f, computeDictationPcm16LeLevel(pcm16LeChunk(sample = 100, byteSize = 3_200)), 0.0001f)
        val speech = pcm16LeChunk(sample = 700, byteSize = 3_200)
        val level = computeDictationPcm16LeLevel(speech)
        assertTrue("expected mid-range handheld speech level, got $level", level > 0.35f && level < 1f)
    }

    @Test
    fun hasPermissionDefaultsFalseDelegatesToProviderAndFailsClosedOnThrow() {
        val defaultRecorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> null },
                logWarning = {},
            )
        assertFalse(defaultRecorder.hasPermission())

        var granted = false
        val dynamicRecorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> null },
                logWarning = {},
                hasRecordAudioPermissionProvider = { granted },
            )
        assertFalse(dynamicRecorder.hasPermission())
        granted = true
        assertTrue(dynamicRecorder.hasPermission())

        val throwingRecorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> null },
                logWarning = {},
                hasRecordAudioPermissionProvider = { throw SecurityException("denied") },
            )
        assertFalse(throwingRecorder.hasPermission())
    }

    @Test
    fun androidRecorderImplementsDictationAudioSourceDirectlyForPlatformPorts() {
        val recorder: DictationAudioSource =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = { _, _ -> null },
                logWarning = {},
            )
        val ports = VoiceDictationPlatformPorts(audioSourceProvider = { recorder })
        assertEquals(recorder, ports.audioSourceProvider())
    }

    @Test
    fun candidateAudioSourcesDifferentiateRawAndVoiceProcessing() {
        assertArrayEquals(
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
            ),
            androidVoiceDictationCandidateAudioSources(DictationCaptureProfile.Raw),
        )
        assertArrayEquals(
            intArrayOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC,
            ),
            androidVoiceDictationCandidateAudioSources(DictationCaptureProfile.VoiceProcessing),
        )
    }

    @Test
    fun selectPcmSourceAttachesNoiseSuppressorForVoiceProcessingAndFallsBackCleanly() {
        // 1. Raw profile opens VOICE_RECOGNITION without attempting NoiseSuppressor.
        run {
            val tried = mutableListOf<Int>()
            var nsRequested = false
            val selected =
                selectAndroidVoiceDictationPcmSource(
                    captureProfile = DictationCaptureProfile.Raw,
                    tryOpenRecord = { source ->
                        tried += source
                        "rec-$source" to 42
                    },
                    createNoiseSuppressor = {
                        nsRequested = true
                        null
                    },
                    wrap = { _, _, profile -> FakePcmSource(emptyList(), captureProfile = profile) },
                )
            assertNotNull(selected)
            assertEquals(listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION), tried)
            assertFalse(nsRequested)
            assertEquals(DictationCaptureProfile.Raw, selected!!.captureProfile)
        }

        // 2. VoiceProcessing opens VOICE_COMMUNICATION, attaches/enables NoiseSuppressor, and releases it before record.
        run {
            val tried = mutableListOf<Int>()
            val events = mutableListOf<String>()
            val suppressor =
                object : AndroidVoiceDictationAudioEffectHandle {
                    override fun enable(): Boolean {
                        events += "ns.enable"
                        return true
                    }

                    override fun release() {
                        events += "ns.release"
                    }
                }
            val selected =
                selectAndroidVoiceDictationPcmSource(
                    captureProfile = DictationCaptureProfile.VoiceProcessing,
                    tryOpenRecord = { source ->
                        tried += source
                        "rec-$source" to 101
                    },
                    createNoiseSuppressor = { sessionId ->
                        assertEquals(101, sessionId)
                        suppressor
                    },
                    wrap = { record, ns, profile ->
                        object : AndroidVoiceDictationPcmSource {
                            override val captureProfile: DictationCaptureProfile = profile
                            override fun startRecording(): Boolean = true
                            override fun read(buffer: ByteArray, offset: Int, size: Int): Int = 0
                            override fun stopAndRelease() {
                                ns?.release()
                                events += "record.release:$record"
                            }
                        }
                    },
                )
            assertNotNull(selected)
            assertEquals(listOf(MediaRecorder.AudioSource.VOICE_COMMUNICATION), tried)
            assertEquals(DictationCaptureProfile.VoiceProcessing, selected!!.captureProfile)
            selected.stopAndRelease()
            assertEquals(
                listOf(
                    "ns.enable",
                    "ns.release",
                    "record.release:rec-${MediaRecorder.AudioSource.VOICE_COMMUNICATION}",
                ),
                events,
            )
        }

        // 3. VOICE_COMMUNICATION fails -> VOICE_RECOGNITION + enabled NoiseSuppressor reports VoiceProcessing.
        run {
            val tried = mutableListOf<Int>()
            val selected =
                selectAndroidVoiceDictationPcmSource(
                    captureProfile = DictationCaptureProfile.VoiceProcessing,
                    tryOpenRecord = { source ->
                        tried += source
                        if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) null else "rec-$source" to 202
                    },
                    createNoiseSuppressor = {
                        object : AndroidVoiceDictationAudioEffectHandle {
                            override fun enable(): Boolean = true
                            override fun release() = Unit
                        }
                    },
                    wrap = { _, _, profile -> FakePcmSource(emptyList(), captureProfile = profile) },
                )
            assertNotNull(selected)
            assertEquals(
                listOf(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                ),
                tried,
            )
            assertEquals(DictationCaptureProfile.VoiceProcessing, selected!!.captureProfile)
        }

        // 4. VOICE_COMMUNICATION fails & NoiseSuppressor fails to enable on VOICE_RECOGNITION -> releases NS and falls back to Raw.
        run {
            var nsReleased = false
            var attachedToWrap: AndroidVoiceDictationAudioEffectHandle? = null
            val selected =
                selectAndroidVoiceDictationPcmSource(
                    captureProfile = DictationCaptureProfile.VoiceProcessing,
                    tryOpenRecord = { source ->
                        if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) null else "rec-$source" to 303
                    },
                    createNoiseSuppressor = {
                        object : AndroidVoiceDictationAudioEffectHandle {
                            override fun enable(): Boolean = false
                            override fun release() {
                                nsReleased = true
                            }
                        }
                    },
                    wrap = { _, ns, profile ->
                        attachedToWrap = ns
                        FakePcmSource(emptyList(), captureProfile = profile)
                    },
                )
            assertNotNull(selected)
            assertTrue("disabled NoiseSuppressor must be released immediately", nsReleased)
            assertNull(attachedToWrap)
            assertEquals(DictationCaptureProfile.Raw, selected!!.captureProfile)
        }

        // 5. VOICE_COMMUNICATION & VOICE_RECOGNITION both fail -> final MIC fallback reports Raw without NS.
        run {
            var nsRequested = false
            val selected =
                selectAndroidVoiceDictationPcmSource(
                    captureProfile = DictationCaptureProfile.VoiceProcessing,
                    tryOpenRecord = { source ->
                        if (source == MediaRecorder.AudioSource.MIC) "rec-mic" to 404 else null
                    },
                    createNoiseSuppressor = {
                        nsRequested = true
                        null
                    },
                    wrap = { _, _, profile -> FakePcmSource(emptyList(), captureProfile = profile) },
                )
            assertNotNull(selected)
            assertFalse(nsRequested)
            assertEquals(DictationCaptureProfile.Raw, selected!!.captureProfile)
        }
    }

    @Test
    fun recorderForwardsCaptureProfileAndPublishesActiveCaptureProfile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val requestedProfiles = mutableListOf<DictationCaptureProfile>()
        var nextSource: AndroidVoiceDictationPcmSource? =
            FakePcmSource(emptyList(), captureProfile = DictationCaptureProfile.VoiceProcessing)
        val factory =
            object : AndroidVoiceDictationPcmSourceFactory {
                override fun create(sampleRateHz: Int, chunkBytes: Int): AndroidVoiceDictationPcmSource? =
                    create(sampleRateHz, chunkBytes, DictationCaptureProfile.Raw)

                override fun create(
                    sampleRateHz: Int,
                    chunkBytes: Int,
                    captureProfile: DictationCaptureProfile,
                ): AndroidVoiceDictationPcmSource? {
                    requestedProfiles += captureProfile
                    return nextSource
                }
            }
        val recorder =
            AndroidVoiceDictationAudioRecorder(
                permissionRequester = { AndroidRecordAudioPermissionOutcome.Granted },
                sourceFactory = factory,
                captureDispatcher = dispatcher,
                logWarning = {},
            )

        assertNull(recorder.activeCaptureProfile())

        assertEquals(
            DictationAudioStartResult.Started,
            recorder.start(DictationCaptureProfile.VoiceProcessing) { _, _ -> },
        )
        assertEquals(DictationCaptureProfile.VoiceProcessing, recorder.activeCaptureProfile())
        recorder.stop()
        // Retains last opened profile until next start so telemetry read during/after stop sees it.
        assertEquals(DictationCaptureProfile.VoiceProcessing, recorder.activeCaptureProfile())

        nextSource = FakePcmSource(emptyList(), captureProfile = DictationCaptureProfile.Raw)
        assertEquals(
            DictationAudioStartResult.Started,
            recorder.start { _, _ -> },
        )
        assertEquals(DictationCaptureProfile.Raw, recorder.activeCaptureProfile())
        recorder.stop()

        // Failed start clears stale profile.
        nextSource = null
        assertEquals(
            DictationAudioStartResult.DeviceUnavailable,
            recorder.start(DictationCaptureProfile.VoiceProcessing) { _, _ -> },
        )
        assertNull(recorder.activeCaptureProfile())
        assertEquals(
            listOf(
                DictationCaptureProfile.VoiceProcessing,
                DictationCaptureProfile.Raw,
                DictationCaptureProfile.VoiceProcessing,
            ),
            requestedProfiles,
        )
    }

    private fun pcm16LeChunk(sample: Short, byteSize: Int): ByteArray {
        val out = ByteArray(byteSize)
        val lo = (sample.toInt() and 0xFF).toByte()
        val hi = ((sample.toInt() shr 8) and 0xFF).toByte()
        var i = 0
        while (i + 1 < out.size) {
            out[i] = lo
            out[i + 1] = hi
            i += 2
        }
        return out
    }

    private class FakePcmSource(
        private val reads: List<ByteArray>,
        override val captureProfile: DictationCaptureProfile = DictationCaptureProfile.Raw,
    ) : AndroidVoiceDictationPcmSource {
        private var index = 0
        val releaseCount = AtomicInteger(0)

        override fun startRecording(): Boolean = true

        override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
            if (index >= reads.size) return 0
            val next = reads[index++]
            val count = minOf(size, next.size)
            next.copyInto(buffer, destinationOffset = offset, startIndex = 0, endIndex = count)
            return count
        }

        override fun stopAndRelease() {
            releaseCount.incrementAndGet()
        }
    }

    private class OpenTrackingSource(private val capture: ManualDispatcher) : AndroidVoiceDictationPcmSource {
        var startCount = 0
        val releasedOnCaptureDispatcher = mutableListOf<Boolean>()

        override fun startRecording(): Boolean {
            startCount += 1
            return true
        }

        override fun read(buffer: ByteArray, offset: Int, size: Int): Int = 0

        override fun stopAndRelease() {
            releasedOnCaptureDispatcher += capture.running
        }
    }

    private fun drain(vararg dispatchers: ManualDispatcher) {
        while (dispatchers.any { it.hasWork }) dispatchers.forEach { it.runAll() }
    }

    /** Runs queued work only when told to, so a test can cancel between a result and its resumption. */
    private class ManualDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        val hasWork: Boolean get() = tasks.isNotEmpty()
        var running = false
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun runAll() {
            running = true
            try {
                while (tasks.isNotEmpty()) tasks.removeFirst().run()
            } finally {
                running = false
            }
        }
    }
}
