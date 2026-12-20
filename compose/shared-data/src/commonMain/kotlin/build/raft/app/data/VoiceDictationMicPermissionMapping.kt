package build.raft.app.data

import build.raft.dictation.core.DictationMicPermissionState

/**
 * Maps the iOS `recordPermission` token reported by the Swift recorder
 * (`granted` / `denied` / `undetermined`) to `mic_permission_state`.
 * `undetermined` (never asked) is `prompt`; unknown tokens stay uncaptured (`null`).
 */
fun mapIosRecordPermissionToken(token: String?): DictationMicPermissionState? =
    when (token) {
        "granted" -> DictationMicPermissionState.Granted
        "denied" -> DictationMicPermissionState.Denied
        "undetermined" -> DictationMicPermissionState.Prompt
        else -> null
    }

/**
 * Maps Android `RECORD_AUDIO` state to `mic_permission_state`.
 *
 * Android has no "undetermined" API, so: granted -> `granted`; not granted and either a request in
 * this process already came back denied or `shouldShowRequestPermissionRationale` is true ->
 * `denied`; otherwise `prompt` (never asked). A "Don't ask again" denial from a previous process
 * is indistinguishable from never asked and reports `prompt`.
 */
fun mapAndroidRecordAudioPermission(
    granted: Boolean,
    deniedByRequestThisProcess: Boolean,
    shouldShowRationale: Boolean,
): DictationMicPermissionState =
    when {
        granted -> DictationMicPermissionState.Granted
        deniedByRequestThisProcess || shouldShowRationale -> DictationMicPermissionState.Denied
        else -> DictationMicPermissionState.Prompt
    }
