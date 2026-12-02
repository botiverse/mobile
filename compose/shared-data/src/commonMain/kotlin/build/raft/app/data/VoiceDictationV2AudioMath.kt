package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.dictation.core.DICTATION_CHUNK_DURATION_MS
import build.raft.dictation.core.DICTATION_PCM16_BYTES_PER_SAMPLE
import build.raft.dictation.core.DICTATION_RMS_CEILING
import build.raft.dictation.core.DICTATION_RMS_CEILING_INITIAL
import build.raft.dictation.core.DICTATION_RMS_CEILING_MAX
import build.raft.dictation.core.DICTATION_RMS_CEILING_MIN
import build.raft.dictation.core.DICTATION_RMS_NOISE_FLOOR
import build.raft.dictation.core.DictationAudioLevelMeter
import build.raft.dictation.core.computeDictationPcm16LeLevel
import build.raft.dictation.core.computeDictationPcm16LeRawRms
import build.raft.dictation.core.dictationChunkByteSize
import build.raft.dictation.core.isDictationPcm16LeAllZero
import build.raft.dictation.core.normalizeDictationRms
import build.raft.dictation.core.smoothDictationAudioLevel

// PCM16 chunking and the audio-level meter moved to :dictation-core (`DictationAudioMath.kt`). These
// are the old names, kept until the refactor's last step moves the callers to the core names.

@RaftCoreInternalApi
const val VOICE_DICTATION_CHUNK_DURATION_MS: Int = DICTATION_CHUNK_DURATION_MS

@RaftCoreInternalApi
const val VOICE_DICTATION_PCM16_BYTES_PER_SAMPLE: Int = DICTATION_PCM16_BYTES_PER_SAMPLE

@RaftCoreInternalApi
const val VOICE_DICTATION_RMS_NOISE_FLOOR: Float = DICTATION_RMS_NOISE_FLOOR

@RaftCoreInternalApi
const val VOICE_DICTATION_RMS_CEILING_MIN: Float = DICTATION_RMS_CEILING_MIN

@RaftCoreInternalApi
const val VOICE_DICTATION_RMS_CEILING_INITIAL: Float = DICTATION_RMS_CEILING_INITIAL

@RaftCoreInternalApi
const val VOICE_DICTATION_RMS_CEILING_MAX: Float = DICTATION_RMS_CEILING_MAX

@RaftCoreInternalApi
const val VOICE_DICTATION_RMS_CEILING: Float = DICTATION_RMS_CEILING

@RaftCoreInternalApi
fun voiceDictationChunkByteSize(
    sampleRateHz: Int = VOICE_DICTATION_DEFAULT_SAMPLE_RATE_HZ,
    durationMs: Int = VOICE_DICTATION_CHUNK_DURATION_MS,
): Int = dictationChunkByteSize(sampleRateHz = sampleRateHz, durationMs = durationMs)

@RaftCoreInternalApi
fun computeVoiceDictationPcm16LeRawRms(
    pcmBytes: ByteArray,
    byteCount: Int = pcmBytes.size,
): Float = computeDictationPcm16LeRawRms(pcmBytes, byteCount)

@RaftCoreInternalApi
fun isVoiceDictationPcm16LeAllZero(
    pcmBytes: ByteArray,
    byteCount: Int = pcmBytes.size,
): Boolean = isDictationPcm16LeAllZero(pcmBytes, byteCount)

@RaftCoreInternalApi
fun normalizeVoiceDictationRms(
    rawRms: Float,
    ceiling: Float = VOICE_DICTATION_RMS_CEILING,
): Float = normalizeDictationRms(rawRms, ceiling)

@RaftCoreInternalApi
fun computeVoiceDictationPcm16LeLevel(
    pcmBytes: ByteArray,
    byteCount: Int = pcmBytes.size,
): Float = computeDictationPcm16LeLevel(pcmBytes, byteCount)

@RaftCoreInternalApi
fun smoothVoiceDictationAudioLevel(
    previous: Float,
    target: Float,
    dtMs: Int = VOICE_DICTATION_CHUNK_DURATION_MS,
): Float = smoothDictationAudioLevel(previous = previous, target = target, dtMs = dtMs)

@RaftCoreInternalApi
typealias VoiceDictationAudioLevelMeter = DictationAudioLevelMeter
