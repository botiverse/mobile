package build.raft.app

import build.raft.app.resources.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.data.ComputerRuntimeRescanResult
import build.raft.app.data.ServerRuntimeCatalog
import build.raft.app.data.SettingsComputerRuntimeDetection
import build.raft.app.data.SettingsComputerRuntimeDetectionStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Web `RESCAN_NO_RESULT_MS` (#587 site 4, slock #16477): if `POST …/runtimes/rescan` succeeds
 * (200) but the Computer reports no new detection state within 10 s, end as `NoResult` with Retry.
 */
internal const val COMPUTER_RUNTIME_RESCAN_NO_RESULT_MILLIS: Long = 10_000L

/** Web `RuntimeRescanError` (`useRuntimeRescan.ts`, slock #16477). */
internal enum class ComputerRuntimeRescanError {
    Forbidden,
    Offline,
    NotSent,
    Failed,
    NoResult,
}

/** Web `RuntimeRescanState` (`useRuntimeRescan.ts`, slock #16477). */
internal sealed interface ComputerRuntimeRescanState {
    data object Idle : ComputerRuntimeRescanState
    data object Running : ComputerRuntimeRescanState
    data class Failed(val error: ComputerRuntimeRescanError) : ComputerRuntimeRescanState
}

/**
 * Web `runtimeDetectionAnswerKey`: what the Computer last reported about detection (status + server
 * report timestamp), never object identity, so a machine-list refetch with unchanged data is not
 * mistaken for a new answer.
 */
internal fun computerRuntimeDetectionAnswerKey(detection: SettingsComputerRuntimeDetection?): String =
    detection?.let { "${it.status.wire}@${it.updatedAtMs ?: ""}" } ?: "none"

/**
 * Web `useRuntimeRescan` (#587 site 4, slock #16477): one `Running` state from pressing Retry until
 * the Computer reports a different [computerRuntimeDetectionAnswerKey], or early failure (403
 * Forbidden, 409 Offline, network NotSent, HTTP Failed, or 10 s NoResult). A newer answer key
 * clears both `Running` and any prior `Failed` state.
 *
 * [answers] false (slock #18922): the Computer never reports `runtimeDetection` (an older one), so
 * no answer can come; the 10 s wait then ends `Idle` (done), not `NoResult`.
 */
internal class ComputerRuntimeRescanController(
    private val scope: CoroutineScope,
    private val request: suspend () -> ComputerRuntimeRescanResult,
    private val noResultTimeoutMillis: Long = COMPUTER_RUNTIME_RESCAN_NO_RESULT_MILLIS,
) {
    private data class Pressed(val state: ComputerRuntimeRescanState, val answerKey: String)

    /** Whether this Computer reports `runtimeDetection` at all; read when the wait runs out. */
    var answers: Boolean = true

    private var currentAnswerKey by mutableStateOf("none")
    private var pressed by mutableStateOf<Pressed?>(null)
    private var attempt: Int = 0
    private var activeJob: Job? = null

    val state: ComputerRuntimeRescanState
        get() {
            val current = pressed ?: return ComputerRuntimeRescanState.Idle
            return if (current.answerKey == currentAnswerKey) current.state else ComputerRuntimeRescanState.Idle
        }

    fun updateAnswerKey(answerKey: String) {
        if (currentAnswerKey != answerKey) {
            currentAnswerKey = answerKey
            if (pressed != null && pressed?.answerKey != answerKey) {
                activeJob?.cancel()
                activeJob = null
                pressed = null
            }
        }
    }

    fun rescan() {
        val keyAtPress = currentAnswerKey
        val mine = ++attempt
        activeJob?.cancel()
        pressed = Pressed(ComputerRuntimeRescanState.Running, keyAtPress)
        activeJob =
            scope.launch {
                val result = request()
                if (attempt != mine || currentAnswerKey != keyAtPress) return@launch
                when (result) {
                    ComputerRuntimeRescanResult.Accepted -> {
                        delay(noResultTimeoutMillis)
                        if (attempt == mine && currentAnswerKey == keyAtPress) {
                            pressed =
                                if (answers) {
                                    Pressed(ComputerRuntimeRescanState.Failed(ComputerRuntimeRescanError.NoResult), keyAtPress)
                                } else {
                                    null
                                }
                        }
                    }
                    ComputerRuntimeRescanResult.Forbidden ->
                        pressed = Pressed(ComputerRuntimeRescanState.Failed(ComputerRuntimeRescanError.Forbidden), keyAtPress)
                    ComputerRuntimeRescanResult.Offline ->
                        pressed = Pressed(ComputerRuntimeRescanState.Failed(ComputerRuntimeRescanError.Offline), keyAtPress)
                    ComputerRuntimeRescanResult.NotSent ->
                        pressed = Pressed(ComputerRuntimeRescanState.Failed(ComputerRuntimeRescanError.NotSent), keyAtPress)
                    ComputerRuntimeRescanResult.Failed ->
                        pressed = Pressed(ComputerRuntimeRescanState.Failed(ComputerRuntimeRescanError.Failed), keyAtPress)
                }
            }
    }

    fun dispose() {
        attempt += 1
        activeJob?.cancel()
        activeJob = null
    }
}

internal const val COMPUTER_RUNTIME_DETECTION_TAG = "machine-runtime-detection"
internal const val COMPUTER_RUNTIME_DETECTION_RETRY_TAG = "machine-runtime-detection-rescan"
internal const val COMPUTER_RUNTIME_DETECTION_ERROR_TAG = "machine-runtime-detection-rescan-error"
internal const val COMPUTER_RUNTIME_DETECTION_HINT_TAG = "machine-runtime-detection-rescan-hint"
/** Web `machine-runtime-rescan`: Check again beside "Detected runtimes" (slock #18922 / #18924). */
internal const val COMPUTER_RUNTIME_RESCAN_TAG = "machine-runtime-rescan"

/**
 * The Computer page's answer key (web MachineDetailPanel `rescanAnswerKey`, slock #18922): the
 * detection report, and the Computer's online status with its version. A change of online status
 * ends a rescan too (a refused one included): an older Computer has no detection report to say so.
 */
internal fun computerRuntimeRescanPageAnswerKey(
    detection: SettingsComputerRuntimeDetection?,
    online: Boolean,
    statusVersion: Long,
): String = "${computerRuntimeDetectionAnswerKey(detection)}|${if (online) "online" else "offline"}@$statusVersion"

/**
 * One [ComputerRuntimeRescanController] per Computer for as long as [onRescan] is offered. The
 * request is read at press time, so a caller that rebuilds its lambda on every frame keeps the
 * same controller (and its running press). [answers]: the Computer reports `runtimeDetection`.
 */
@Composable
internal fun rememberComputerRuntimeRescanController(
    machineId: String,
    answerKey: String,
    answers: Boolean,
    onRescan: (suspend () -> ComputerRuntimeRescanResult)?,
): ComputerRuntimeRescanController? {
    val scope = rememberCoroutineScope()
    val latestRescan by rememberUpdatedState(onRescan)
    val offered = onRescan != null
    val controller =
        remember(machineId, offered) {
            if (!offered) {
                null
            } else {
                ComputerRuntimeRescanController(
                    scope = scope,
                    request = { latestRescan?.invoke() ?: ComputerRuntimeRescanResult.NotSent },
                )
            }
        }
    SideEffect {
        controller?.answers = answers
        controller?.updateAnswerKey(answerKey)
    }
    DisposableEffect(controller) { onDispose { controller?.dispose() } }
    return controller
}

/** Web MachineInfoSection `detectionLineShown` (slock #18922). */
internal fun computerRuntimeDetectionLineShown(
    online: Boolean,
    detection: SettingsComputerRuntimeDetection?,
    rescanState: ComputerRuntimeRescanState,
): Boolean {
    val incomplete = detection != null && detection.status != SettingsComputerRuntimeDetectionStatus.Complete
    val detecting = detection?.status == SettingsComputerRuntimeDetectionStatus.Pending || rescanState == ComputerRuntimeRescanState.Running
    val failed = !detecting && rescanState is ComputerRuntimeRescanState.Failed
    return online && (incomplete || detecting || failed)
}

/**
 * Web MachineInfoSection `rescanShown` (slock #18922 / #18924): Check again beside "Detected
 * runtimes" whenever the Computer is online, the viewer may rescan, and the detection line is not
 * showing its own control (Retry, or whom to ask).
 */
internal fun computerRuntimeRescanShown(
    online: Boolean,
    canRescan: Boolean,
    detection: SettingsComputerRuntimeDetection?,
    rescanState: ComputerRuntimeRescanState?,
): Boolean =
    rescanState != null &&
        online &&
        canRescan &&
        !computerRuntimeDetectionLineShown(online, detection, rescanState)

/**
 * Check again in the "Detected runtimes" label (web MachineInfoSection, slock #18922 / #18924):
 * asks an online Computer to detect its runtimes again, such as after a CLI was upgraded outside
 * Raft. Once pressed, the detection line takes over ("Detecting runtimes…", then its Retry), and
 * Check again comes back when the Computer has answered. Outlined compact, 8dp after the label.
 */
@Composable
internal fun ComputerRuntimeRescanButton(controller: ComputerRuntimeRescanController) {
    // The term row pulls an accessory 5dp in towards the label (for a ghost help button); this one
    // is outlined, so it stands 8dp off (6dp gap - 5dp + 7dp).
    Box(Modifier.padding(start = 7.dp)) {
        RaftButton(
            size = RaftButtonSize.Compact,
            variant = RaftButtonVariant.Default,
            text = stringResource(Res.string.settings_computers_runtime_detection_rescan),
            onClick = { controller.rescan() },
            modifier = Modifier.testTag(COMPUTER_RUNTIME_RESCAN_TAG),
        )
    }
}

/**
 * Web `MachineInfoSection` runtime detection line (#587 site 4, slock #16477), with its own
 * controller: the standalone form, for a page that has no Rescan button.
 */
@Composable
internal fun ComputerRuntimeDetectionLine(
    machineId: String,
    online: Boolean,
    detection: SettingsComputerRuntimeDetection?,
    canRescan: Boolean,
    runtimeCatalog: ServerRuntimeCatalog,
    onRescan: (suspend () -> ComputerRuntimeRescanResult)?,
) {
    val controller =
        rememberComputerRuntimeRescanController(
            machineId = machineId,
            answerKey = computerRuntimeDetectionAnswerKey(detection),
            answers = detection != null,
            onRescan = onRescan,
        )
    ComputerRuntimeDetectionLine(
        online = online,
        detection = detection,
        canRescan = canRescan,
        runtimeCatalog = runtimeCatalog,
        controller = controller,
    )
}

/**
 * Web `MachineInfoSection` runtime detection line (#587 site 4, slock #16477; slock #18922): shown
 * while the Computer is online and its last runtime detection is `pending` or `incomplete`, or a
 * rescan ([controller], shared with [ComputerRuntimeRescanButton]) is running or failed. Pressing
 * Retry or Rescan enters one "Detecting runtimes…" state until the Computer pushes a new detection
 * report or the request/timeout fails.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComputerRuntimeDetectionLine(
    online: Boolean,
    detection: SettingsComputerRuntimeDetection?,
    canRescan: Boolean,
    runtimeCatalog: ServerRuntimeCatalog,
    controller: ComputerRuntimeRescanController?,
) {
    val rescanState = controller?.state ?: ComputerRuntimeRescanState.Idle
    if (!computerRuntimeDetectionLineShown(online, detection, rescanState)) return
    val detectionIncomplete = detection != null && detection.status != SettingsComputerRuntimeDetectionStatus.Complete
    val detecting =
        detection?.status == SettingsComputerRuntimeDetectionStatus.Pending ||
            rescanState == ComputerRuntimeRescanState.Running
    val failure = if (!detecting) (rescanState as? ComputerRuntimeRescanState.Failed)?.error else null
    val canRetry =
        canRescan &&
            controller != null &&
            failure != ComputerRuntimeRescanError.Forbidden &&
            failure != ComputerRuntimeRescanError.Offline
    val bodyText =
        when {
            detecting -> stringResource(Res.string.settings_computers_runtime_detection_pending)
            !detectionIncomplete -> null
            detection?.unfinishedRuntimes.orEmpty().isNotEmpty() -> {
                val names =
                    detection?.unfinishedRuntimes.orEmpty().joinToString(", ") { id ->
                        (runtimeCatalog.entry(id) ?: build.raft.app.data.bundledRuntimeEntry(id))
                            ?.displayName?.takeIf { it.isNotBlank() } ?: id
                    }
                // Web slock#18635: the sentence no longer names why detection stopped (detection.reason).
                stringResource(Res.string.settings_computers_runtime_detection_incomplete, names)
            }
            else -> stringResource(Res.string.settings_computers_runtime_detection_incomplete_none)
        }
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag(COMPUTER_RUNTIME_DETECTION_TAG),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (detecting) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                RaftSpinner(size = RaftSpinnerSize.Sm)
                bodyText?.let { RaftText(it, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted) }
            }
        } else if (bodyText != null) {
            RaftText(bodyText, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
        }
        if (failure != null && failure != ComputerRuntimeRescanError.Forbidden) {
            val errorRes =
                when (failure) {
                    ComputerRuntimeRescanError.Offline -> Res.string.settings_computers_runtime_detection_rescan_failed_offline
                    // Web slock#18635: "no result" and "not sent" read as the one generic line.
                    ComputerRuntimeRescanError.NoResult,
                    ComputerRuntimeRescanError.NotSent,
                    ComputerRuntimeRescanError.Failed,
                    ComputerRuntimeRescanError.Forbidden -> Res.string.settings_computers_runtime_detection_rescan_failed_generic
                }
            RaftText(
                stringResource(errorRes),
                modifier = Modifier.testTag(COMPUTER_RUNTIME_DETECTION_ERROR_TAG),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.warningStrong,
            )
        }
        // No permission (on an incomplete detection), or the server said so (403): whom to ask.
        if (!detecting && ((detectionIncomplete && !canRescan) || failure == ComputerRuntimeRescanError.Forbidden)) {
            RaftText(
                stringResource(Res.string.settings_computers_runtime_detection_rescan_not_allowed),
                modifier =
                    Modifier.testTag(
                        if (failure == ComputerRuntimeRescanError.Forbidden) COMPUTER_RUNTIME_DETECTION_ERROR_TAG
                        else COMPUTER_RUNTIME_DETECTION_HINT_TAG
                    ),
                style = RaftTheme.typography.footnote,
                color = if (failure == ComputerRuntimeRescanError.Forbidden) RaftTheme.colors.warningStrong else RaftTheme.colors.foregroundMuted,
            )
        }
        if (!detecting && canRetry) {
            RaftButton(
                size = RaftButtonSize.Compact,
                text = stringResource(Res.string.status_line_retry),
                onClick = { controller.rescan() },
                modifier = Modifier.testTag(COMPUTER_RUNTIME_DETECTION_RETRY_TAG),
            )
        }
    }
}
