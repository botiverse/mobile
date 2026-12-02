package build.raft.app.data

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationOpusEncoderFactory

/**
 * Platform dictation media ports (`DictationAudioSource` and optional `DictationOpusEncoderFactory`)
 * injected into the composition root by Android (`RaftApplication` + `RaftCmpActivity`) and Desktop
 * (`Main.kt`), or resolved via the iOS native recorder bridge ([defaultVoiceDictationPlatformPorts]).
 */
data class VoiceDictationPlatformPorts(
    val audioSourceProvider: () -> DictationAudioSource? = { null },
    val opusEncoderFactoryProvider: () -> DictationOpusEncoderFactory? = { null },
) {
    companion object {
        val Empty: VoiceDictationPlatformPorts = VoiceDictationPlatformPorts()
    }
}

/** Composition-root provider for platform dictation audio capture and Opus encoding. */
val LocalVoiceDictationPlatformPorts: ProvidableCompositionLocal<VoiceDictationPlatformPorts?> =
    staticCompositionLocalOf { null }

/**
 * Platform fallback when no [LocalVoiceDictationPlatformPorts] was explicitly provided by a
 * composition root (used by iOS's Swift-installed recorder bridge; Android and Desktop return
 * [VoiceDictationPlatformPorts.Empty] and inject their instances at the composition root).
 */
expect fun defaultVoiceDictationPlatformPorts(): VoiceDictationPlatformPorts
