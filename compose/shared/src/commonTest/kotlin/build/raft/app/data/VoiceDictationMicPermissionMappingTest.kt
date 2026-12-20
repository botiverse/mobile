package build.raft.app.data

import build.raft.dictation.core.DictationMicPermissionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VoiceDictationMicPermissionMappingTest {
    @Test
    fun iosTokensMapUndeterminedToPrompt() {
        assertEquals(DictationMicPermissionState.Granted, mapIosRecordPermissionToken("granted"))
        assertEquals(DictationMicPermissionState.Denied, mapIosRecordPermissionToken("denied"))
        assertEquals(DictationMicPermissionState.Prompt, mapIosRecordPermissionToken("undetermined"))
        assertNull(mapIosRecordPermissionToken(null))
        assertNull(mapIosRecordPermissionToken("weird"))
    }

    @Test
    fun androidMapsGrantedDeniedAndNeverAsked() {
        assertEquals(DictationMicPermissionState.Granted, mapAndroidRecordAudioPermission(true, false, false))
        assertEquals(DictationMicPermissionState.Granted, mapAndroidRecordAudioPermission(true, true, true))
        assertEquals(DictationMicPermissionState.Prompt, mapAndroidRecordAudioPermission(false, false, false))
        assertEquals(DictationMicPermissionState.Denied, mapAndroidRecordAudioPermission(false, true, false))
        assertEquals(DictationMicPermissionState.Denied, mapAndroidRecordAudioPermission(false, false, true))
    }
}
