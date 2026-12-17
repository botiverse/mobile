package build.raft.app.thread

import build.raft.designsystem.haptics.rememberRaftHaptics
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftTraceIdNote
import build.raft.app.components.RaftSlotIcon
import build.raft.app.currentRaftEffectiveDateTimeContext
import build.raft.app.data.KtorVoiceDictationCodecCapabilityProbe
import build.raft.app.data.KtorVoiceDictationHttpUploader
import build.raft.app.data.LocalVoiceDictationPlatformPorts
import build.raft.app.data.RaftClientTraceEvents
import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RaftTelemetryPrivacy
import build.raft.app.data.RaftVoiceDictationAudioRecorder
import build.raft.app.data.RaftVoiceDictationV2PermitApi
import build.raft.app.data.defaultVoiceDictationPlatformPorts
import build.raft.app.data.VoiceDictationReusablePoolRegistry
import build.raft.app.data.VoiceDictationUsageMarker
import build.raft.app.data.VoiceDictationUsageMarkerRepository
import build.raft.app.data.buildVoiceDictationReusableScopeKey
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationOpusEncoderFactory
import build.raft.dictation.core.DictationReusablePool
import build.raft.app.data.RaftVoiceFeedbackNetworkApi
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.VOICE_DICTATION_FEEDBACK_AUTO_DISMISS_MS
import build.raft.app.data.VOICE_DICTATION_FEEDBACK_THANKS_DISMISS_MS
import build.raft.app.data.VoiceDictationButtonGesture
import build.raft.app.data.VoiceDictationCodecCapabilityProbe
import build.raft.app.data.VoiceDictationDurationCapReason
import build.raft.app.data.VoiceDictationDurationWarning
import build.raft.app.data.VoiceDictationFallbackRetryState
import build.raft.app.data.VoiceDictationHttpUploader
import build.raft.app.data.VoiceDictationFeedbackRequest
import build.raft.app.data.VoiceDictationFeedbackThrottle
import build.raft.app.data.VoiceDictationGestureMode
import build.raft.app.data.VoiceDictationSessionMode
import build.raft.app.data.VoiceDictationSessionSummary
import build.raft.app.data.VoiceDictationStopReason
import build.raft.app.data.VoiceDictationV2Controller
import build.raft.app.data.VoiceDictationV2Error
import build.raft.app.data.VoiceDictationV2ErrorCode
import build.raft.app.data.VoiceDictationV2PermitApi
import build.raft.app.data.VoiceDictationV2PermitFailure
import build.raft.app.data.VoiceDictationQuotaWarningLevel
import build.raft.app.data.VoiceDictationV2Phase
import build.raft.app.data.VoiceDictationV2Quota
import build.raft.app.data.VoiceDictationV2State
import build.raft.app.data.VoiceDictationV2StreamClient
import build.raft.app.data.VoiceDictationV2StreamConnection
import build.raft.app.data.VoiceDictationV2StreamConnector
import build.raft.app.data.VoiceFeedbackApi
import build.raft.app.data.VoiceFeedbackSubmitOutcome
import build.raft.app.data.createDefaultVoiceDictationFeedbackThrottleStore
import build.raft.app.data.isNetworkFailure
import build.raft.app.data.normalizeVoiceDictationLanguage
import build.raft.app.data.offsetMinutesAt
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.model.MillisPerDay
import build.raft.app.model.MillisPerMinute
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.floorDiv
import build.raft.app.model.formatRaftLocalClock
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.raftValidTraceIdOrNull
import build.raft.app.resources.*
import build.raft.app.traceId
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.RaftSpinnerCycleMillis
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import build.raft.realtime.socket.KtorRaftWebSocketConnector
import build.raft.realtime.socket.createRaftRealtimeHttpClient
import kotlin.time.Clock
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Composer streaming voice dictation UI controls, gating, dual-mode gesture, hold pill, and
// localized feedback (`#wg-mobile-sync:#334`). Mirrors web `ComposerVoiceDictationControls.tsx`,
// `ComposerVoiceDictationNotice.tsx`, `voiceDictationGesture.ts`, and `voiceDictationPresentation.ts`.

internal const val ThreadVoiceDictationButtonTestTag: String = "composer-voice-dictation-button"
internal const val ThreadVoiceDictationHaloTestTag: String = "composer-voice-dictation-halo"
internal const val ThreadVoiceDictationSpinnerRingTestTag: String = "composer-voice-dictation-spinner-ring"
internal const val ThreadVoiceDictationHoldPillTestTag: String = "composer-voice-dictation-hold-popover"
internal const val ThreadVoiceDictationErrorTestTag: String = "composer-voice-dictation-error"
internal const val ThreadVoiceDictationQuotaTestTag: String = "composer-voice-dictation-quota"
internal const val ThreadVoiceDictationDurationWarningTestTag: String = "composer-voice-dictation-duration-warning"
internal const val ThreadVoiceDictationDurationAnnouncementTestTag: String = "composer-voice-dictation-duration-announcement"
internal const val ThreadVoiceDictationFallbackTestTag: String = "composer-voice-dictation-fallback"
internal const val ThreadVoiceDictationFallbackRetryTestTag: String = "composer-voice-dictation-fallback-retry"
internal const val ThreadVoiceDictationReconnectingTestTag: String = "composer-voice-dictation-reconnecting"
internal const val ThreadVoiceDictationInfoNoticeTestTag: String = "composer-voice-dictation-info-notice"

/**
 * Semantics property published on [ThreadVoiceDictationSpinnerRingTestTag] reporting whether the
 * neutral spinner ring is actively rotating (`true`) or held static under reduced motion / still
 * screenshot capture (`false`).
 */
internal val VoiceDictationSpinnerRingAnimatedSemanticsKey: SemanticsPropertyKey<Boolean> =
    SemanticsPropertyKey("VoiceDictationSpinnerRingAnimated")

internal var SemanticsPropertyReceiver.voiceDictationSpinnerRingAnimated: Boolean
    get() = throw UnsupportedOperationException("VoiceDictationSpinnerRingAnimated is write-only on SemanticsPropertyReceiver")
    set(value) {
        this[VoiceDictationSpinnerRingAnimatedSemanticsKey] = value
    }

private const val VOICE_DICTATION_SPINNER_ARC_SWEEP_DEGREES: Float = 90f
private const val VOICE_DICTATION_SPINNER_START_ANGLE_DEGREES: Float = -90f

/** Resting outer halo scale around the 28 dp active mic circle (32 dp outer, 2 dp flat ring). */
private const val VOICE_DICTATION_HALO_SCALE_MIN: Float = 32f / 28f

/** Additional outward expansion at peak speech (+6 dp per side -> 44 dp outer). */
private const val VOICE_DICTATION_HALO_SCALE_RANGE: Float = 12f / 28f

/** Fixed still halo scale under reduced motion (34 dp outer around 28 dp disc; matches web HALO_SCALE_REDUCED_MOTION). */
private const val VOICE_DICTATION_HALO_SCALE_REDUCED_MOTION: Float = 34f / 28f

/** Outer halo alpha range matching web Kirby spec (`0.25` at rest -> `0.60` at peak speech). */
private const val VOICE_DICTATION_HALO_ALPHA_MIN: Float = 0.25f
private const val VOICE_DICTATION_HALO_ALPHA_MAX: Float = 0.60f

/** Fixed still halo alpha under reduced motion (matches web HALO_OPACITY_REDUCED_MOTION). */
private const val VOICE_DICTATION_HALO_ALPHA_REDUCED_MOTION: Float = 0.35f

private const val VOICE_DICTATION_HOLD_CLOCK_TICK_MS: Long = 250L
private const val VOICE_DICTATION_MAX_RESET_TIMER_MS: Long = 86_400_000L

// not a token: matches RaftIconButtonSize.Md (32 dp touch box, 18 dp glyph; web size-8 + MIC_ICON_SIZE = 18)
private val VoiceDictationButtonTouchBoxSize = 32.dp
private val VoiceDictationMicIconSize = 18.dp

// not a token: web ComposerVoiceDictationControls size-7 (28 px) active mic circle keeping full idle glyph size (slock #17225)
internal val VoiceDictationActiveCircleSize = 28.dp

// not a token: web ComposerVoiceDictationControls hold popover dot (`size-2` = 8 px) & `sideOffset={10}`
private val VoiceDictationHoldDotSize = 8.dp
private val VoiceDictationHoldPillAnchorGap = 10.dp
private val VoiceDictationHoldPillEdgeMargin = 8.dp

/**
 * Pure visibility gate for the composer voice dictation mic button:
 * requires `voice_dictation_v1` ON for the server, a non-guest member, an installed native
 * audio recorder, and an editable (non-archived, non-read-only) composer.
 */
internal fun canShowComposerVoiceDictation(
    flagEnabled: Boolean,
    viewerIsGuest: Boolean,
    recorderAvailable: Boolean,
    composerEditable: Boolean,
): Boolean = flagEnabled && !viewerIsGuest && recorderAvailable && composerEditable

/** Formats an elapsed dictation duration (ms) as `m:ss`, e.g. `0:04` or `1:23`. */
internal fun formatVoiceDictationClock(elapsedMs: Long): String {
    val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "$minutes:${if (seconds < 10L) "0" else ""}$seconds"
}

/**
 * Computes rounded remaining minutes for the low-quota banner, matching web `voiceDictationLowQuotaMessage`:
 * returns `null` when `< 60 s` (triggers `"Less than 1 minute"` copy), otherwise `max(1, round(remainingSeconds / 60))`
 * using half-up rounding (`(remainingSeconds + 30) / 60`).
 */
internal fun voiceDictationLowQuotaRemainingMinutes(remainingSeconds: Int): Int? {
    if (remainingSeconds < 60) return null
    return ((remainingSeconds + 30) / 60).coerceAtLeast(1)
}

/** Computes outer-halo scale (`1.167..1.667`, or fixed `1.25` under reduced motion). */
internal fun voiceDictationHaloScale(
    audioLevel: Float,
    reducedMotion: Boolean = false,
): Float {
    if (reducedMotion) return VOICE_DICTATION_HALO_SCALE_REDUCED_MOTION
    val clamped = if (audioLevel.isFinite()) audioLevel.coerceIn(0f, 1f) else 0f
    return VOICE_DICTATION_HALO_SCALE_MIN + clamped * VOICE_DICTATION_HALO_SCALE_RANGE
}

/** Computes outer-halo alpha (`0.25..0.60`, or fixed `0.35` under reduced motion). */
internal fun voiceDictationHaloAlpha(
    audioLevel: Float,
    reducedMotion: Boolean = false,
): Float {
    if (reducedMotion) return VOICE_DICTATION_HALO_ALPHA_REDUCED_MOTION
    val clamped = if (audioLevel.isFinite()) audioLevel.coerceIn(0f, 1f) else 0f
    return VOICE_DICTATION_HALO_ALPHA_MIN + clamped * (VOICE_DICTATION_HALO_ALPHA_MAX - VOICE_DICTATION_HALO_ALPHA_MIN)
}

/**
 * Returns true when daily dictation quota warning should be shown, driven strictly by the
 * server-authoritative `clientPolicy.quotaWarning` (`low` | `critical`, `slock#17593` / `#17604`).
 * Older servers omitting `clientPolicy` resolve to [VoiceDictationQuotaWarningLevel.None] and
 * degrade silently to hidden without guessing from client threshold constants.
 */
internal fun isVoiceDictationV2QuotaLow(
    quota: VoiceDictationV2Quota?,
    quotaWarning: VoiceDictationQuotaWarningLevel = VoiceDictationQuotaWarningLevel.None,
): Boolean {
    if (quota == null || quota.limitSeconds <= 0 || quota.remainingSeconds <= 0) return false
    return quotaWarning == VoiceDictationQuotaWarningLevel.Low ||
        quotaWarning == VoiceDictationQuotaWarningLevel.Critical
}

/** Returns the banner status for a [VoiceDictationV2Error]: Info for session length limit, Warning otherwise. */
internal fun voiceDictationErrorBannerStatus(error: VoiceDictationV2Error): RaftBannerStatus =
    if (error is VoiceDictationV2Error.StreamError && error.code == VoiceDictationV2ErrorCode.SessionLimitReached) {
        RaftBannerStatus.Info
    } else {
        RaftBannerStatus.Warning
    }

/** Formatted daily quota reset clock time + local today/tomorrow distinction. */
internal data class VoiceDictationResetTimeDisplay(
    val clockText: String,
    val isTomorrow: Boolean,
)

/**
 * Formats an ISO-8601 `resetsAt` timestamp in the viewer's [RaftTimeContext] (respecting timezone,
 * DST offset, and 12h/24h preference). Returns `null` when missing or unparseable.
 */
internal fun formatVoiceDictationResetTime(
    resetsAtIso: String?,
    timeContext: RaftTimeContext,
): VoiceDictationResetTimeDisplay? {
    val trimmed = resetsAtIso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val epochMillis = parseRaftTimestampEpochMillisOrNull(trimmed, timeContext.localOffsetMinutes) ?: return null
    val offsetMinutes = timeContext.offsetMinutesAt(epochMillis)
    val clockText = formatRaftLocalClock(epochMillis, offsetMinutes, timeContext.timeFormat)
    val todayEpochDay = timeContext.resolvedTodayEpochDay()
    val resetEpochDay = floorDiv(epochMillis + offsetMinutes.toLong() * MillisPerMinute, MillisPerDay)
    val isTomorrow = todayEpochDay != null && resetEpochDay == todayEpochDay + 1L
    return VoiceDictationResetTimeDisplay(clockText = clockText, isTomorrow = isTomorrow)
}

/** Extracts the server trace ID from a [VoiceDictationV2Error] when present. */
internal fun voiceDictationErrorTraceId(error: VoiceDictationV2Error): String? =
    when (error) {
        is VoiceDictationV2Error.PermitRefused -> error.failure.traceId
        else -> null
    }

/** Lazy process-scoped HttpClient shared by the dictation WebSocket and its `/health` codec probe. */
private val sharedVoiceDictationHttpClient by lazy { createRaftRealtimeHttpClient() }

/** Process-scoped `/health` reader for the Opus upload capability check (#wg-live:#39). */
private val SharedVoiceDictationCodecCapabilityProbe: VoiceDictationCodecCapabilityProbe =
    KtorVoiceDictationCodecCapabilityProbe(httpClientProvider = { sharedVoiceDictationHttpClient })

/** No OkHttp connection-failure retry: the `mode: "http"` permit is single-use, so a POST is never re-sent. */
private val sharedVoiceDictationUploadHttpClient by lazy { createRaftRealtimeHttpClient(retryOnConnectionFailure = false) }

/** Process-scoped whole-utterance `POST /v1/dictate` uploader for the weak-network fallback (#wg-live:#42). */
private val SharedVoiceDictationHttpUploader: VoiceDictationHttpUploader =
    KtorVoiceDictationHttpUploader(httpClientProvider = { sharedVoiceDictationUploadHttpClient })

/** Lazy process-scoped WebSocket connector so no HttpClient is allocated until dictation starts or prewarms. */
private object SharedVoiceDictationStreamConnector : VoiceDictationV2StreamConnector {
    private val delegate: VoiceDictationV2StreamClient by lazy {
        VoiceDictationV2StreamClient(KtorRaftWebSocketConnector(sharedVoiceDictationHttpClient))
    }

    override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection =
        delegate.connect(url, permit)

    override suspend fun connect(
        url: String,
        permit: String,
        traceId: String?,
    ): VoiceDictationV2StreamConnection = delegate.connect(url = url, permit = permit, traceId = traceId)
}

/**
 * Process-scoped dictation warmup & telemetry state (#wg-live:#62 Phase 1):
 * - Tracks 1-based `session_seq` across composer mounts in the same process.
 * - Tracks `engine_preloaded` once the shared HTTP client & platform Opus codec discovery have warmed.
 * - Remembers the last observed stream URL per signed-in account (cleared on sign-out) so subsequent
 *   composer mounts can trigger a throttled, permit-free `GET /health` to keep DNS/TLS warm.
 */
private object VoiceDictationProcessWarmup {
    private const val HEALTH_PREWARM_MIN_INTERVAL_MS: Long = 60_000L

    private val lock = SynchronizedObject()
    private val sessionSeqCounter = atomic(0)
    private val enginePreloaded = atomic(false)
    private var lastAccountId: String? = null
    private var lastServerId: String? = null
    private var lastStreamUrl: String? = null
    private var lastHealthPrewarmAtMs: Long = 0L

    fun onActiveServerChanged(serverId: String?): Boolean {
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() }
        return synchronized(lock) {
            val switched = lastServerId != null && cleanServer != null && lastServerId != cleanServer
            if (cleanServer != null) {
                lastServerId = cleanServer
            }
            switched
        }
    }

    fun nextSessionSeq(): Int = sessionSeqCounter.incrementAndGet()

    fun isEnginePreloaded(): Boolean = enginePreloaded.value

    fun markEnginePreloaded() {
        enginePreloaded.value = true
    }

    fun recordStreamUrl(accountId: String?, url: String) {
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val cleanUrl = url.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            lastAccountId = cleanAccount
            lastStreamUrl = cleanUrl
        }
    }

    fun consumeStreamUrlForHealthPrewarm(accountId: String?, nowMs: Long): String? {
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return synchronized(lock) {
            if (lastAccountId != cleanAccount) return null
            val url = lastStreamUrl ?: return null
            if (nowMs - lastHealthPrewarmAtMs < HEALTH_PREWARM_MIN_INTERVAL_MS) return null
            lastHealthPrewarmAtMs = nowMs
            url
        }
    }

    fun clearAccountState() {
        synchronized(lock) {
            lastAccountId = null
            lastServerId = null
            lastStreamUrl = null
            lastHealthPrewarmAtMs = 0L
        }
    }
}

/**
 * Shared low-quota banner dismissal state so the inline [ThreadVoiceDictationNoticeSlot] and
 * floating [ThreadVoiceDictationFeedbackOverlaySlot] always agree on whether the low-quota banner
 * is currently displayed.
 */
internal class ThreadVoiceDictationLowQuotaDismissState {
    private data class DismissedQuotaWarning(
        val serverId: String?,
        val level: VoiceDictationQuotaWarningLevel,
        val remainingSeconds: Int,
        val resetsAtIso: String,
    )

    private var dismissed by mutableStateOf<DismissedQuotaWarning?>(null)

    fun shouldShowLowQuota(
        state: VoiceDictationV2State,
        serverId: String? = state.owner?.serverId,
    ): Boolean {
        if (state.error != null || state.quotaDegraded) return false
        val quota = state.quota ?: return false
        val warning = state.quotaWarning
        if (!isVoiceDictationV2QuotaLow(quota = quota, quotaWarning = warning)) return false
        val currentDismissed = dismissed ?: return true
        if (currentDismissed.serverId != serverId) return true
        if (currentDismissed.resetsAtIso != quota.resetsAtIso) return true
        if (
            warning == VoiceDictationQuotaWarningLevel.Critical &&
            (currentDismissed.level != VoiceDictationQuotaWarningLevel.Critical ||
                quota.remainingSeconds < currentDismissed.remainingSeconds)
        ) {
            return true
        }
        return false
    }

    fun dismiss(
        state: VoiceDictationV2State,
        serverId: String? = state.owner?.serverId,
    ) {
        val quota = state.quota ?: return
        if (state.quotaWarning == VoiceDictationQuotaWarningLevel.None) return
        dismissed =
            DismissedQuotaWarning(
                serverId = serverId,
                level = state.quotaWarning,
                remainingSeconds = quota.remainingSeconds,
                resetsAtIso = quota.resetsAtIso,
            )
    }
}

/**
 * Single-flight coordinator for [VoiceDictationV2Controller.prewarmReusable] within a composer
 * host so passive mount, composer focus, foreground return, mic hover/focus, and first-time mic
 * tap never dial overlapping warm streams for the same `(serverId, userId)` scope.
 */
private class VoiceDictationReusablePrewarmCoordinator(
    private val scope: CoroutineScope,
) {
    private var activeTarget: Pair<String, String>? = null
    private var activeGated: Boolean = false
    private var activeJob: Job? = null

    fun launchIfNeeded(
        controller: VoiceDictationV2Controller,
        serverId: String,
        userId: String,
        openWarmStream: Boolean = true,
        requireUsageMarker: VoiceDictationUsageMarkerRepository? = null,
        hasReadyWarmStream: (() -> Boolean)? = null,
        isStillEligible: (() -> Boolean)? = null,
    ) {
        if (isStillEligible?.invoke() == false) return
        if (hasReadyWarmStream?.invoke() == true) return
        val target = serverId to userId
        val gated = requireUsageMarker != null
        if (activeTarget == target && activeJob?.isActive == true && (gated || !activeGated)) return
        activeJob?.cancel()
        activeTarget = target
        activeGated = gated
        activeJob =
            scope.launch {
                runCatchingPreservingCancellation {
                    if (requireUsageMarker != null && !requireUsageMarker.ensureLoaded()) {
                        return@runCatchingPreservingCancellation
                    }
                    if (isStillEligible?.invoke() == false) return@runCatchingPreservingCancellation
                    if (hasReadyWarmStream?.invoke() == true) return@runCatchingPreservingCancellation
                    controller.prewarmReusable(
                        serverId = serverId,
                        userId = userId,
                        openWarmStream = openWarmStream,
                    )
                }
            }
    }

    fun cancel() {
        activeTarget = null
        activeGated = false
        activeJob?.cancel()
        activeJob = null
    }
}

/**
 * Conversation-scoped voice dictation host provided to the composer via
 * [LocalThreadVoiceDictationHost].
 */
internal class ThreadVoiceDictationHost(
    val flagEnabled: Boolean,
    val viewerIsGuest: Boolean,
    val recorderAvailable: Boolean,
    val serverId: String?,
    val channelId: String?,
    val threadId: String?,
    val languageHint: String?,
    val controller: VoiceDictationV2Controller,
    val sampleFeedbackEnabled: Boolean = false,
    val onSubmitFeedback: (suspend (serverId: String, request: VoiceDictationFeedbackRequest) -> VoiceFeedbackSubmitOutcome)? = null,
    val collectContactHints: () -> List<String>? = { null },
    val collectConversationText: () -> String? = { null },
    val lowQuotaDismissState: ThreadVoiceDictationLowQuotaDismissState = ThreadVoiceDictationLowQuotaDismissState(),
    val reusablePermitEnabled: Boolean = false,
    val reusableScopeKey: String? = null,
    val onDictationInitiated: () -> Unit = {},
    val onMicPrewarmInteraction: () -> Unit = {},
    val onComposerFocusPrewarm: () -> Unit = {},
    val active: Boolean = true,
) {
    fun canShow(composerEditable: Boolean): Boolean =
        canShowComposerVoiceDictation(
            flagEnabled = flagEnabled,
            viewerIsGuest = viewerIsGuest,
            recorderAvailable = recorderAvailable,
            composerEditable = composerEditable,
        )
}

internal val LocalThreadVoiceDictationHost =
    compositionLocalOf<ThreadVoiceDictationHost?> { null }

/**
 * Creates and lifecycle-manages a [ThreadVoiceDictationHost] for any composer surface (chat thread,
 * feedback form, ticket reply, etc.): observes `voice_dictation_v1` reactively (optionally
 * prefetching when the resolved server's snapshot is not cached yet), tracks server/channel/thread/
 * sign-out/active/editable changes, and aborts any active microphone capture or WebSocket on owner
 * switch, deactivation, or disposal.
 */
@Composable
internal fun rememberComposerVoiceDictationHost(
    serverFeatureFlags: SharedServerFeatureFlags,
    permitApi: VoiceDictationV2PermitApi,
    active: Boolean,
    currentSession: StoredAuthSession?,
    serverId: String?,
    channelId: String? = null,
    threadId: String? = null,
    viewerIsGuest: Boolean = currentSession.threadViewerIsGuest(serverId),
    surfaceEditable: Boolean = true,
    prefetchIfUnresolved: Boolean = false,
    streamConnector: VoiceDictationV2StreamConnector = SharedVoiceDictationStreamConnector,
    audioRecorderProvider: (() -> RaftVoiceDictationAudioRecorder?)? = null,
    feedbackApi: VoiceFeedbackApi? = null,
    collectContactHints: () -> List<String>? = { null },
    collectConversationText: () -> String? = { null },
    onSessionTelemetry: ((serverId: String, summary: VoiceDictationSessionSummary) -> Unit)? = null,
    feedbackThrottle: VoiceDictationFeedbackThrottle? = null,
    codecCapabilityProbe: VoiceDictationCodecCapabilityProbe? = SharedVoiceDictationCodecCapabilityProbe,
    httpUploader: VoiceDictationHttpUploader? = SharedVoiceDictationHttpUploader,
    audioSourceProvider: (() -> DictationAudioSource?)? = null,
    opusEncoderFactoryProvider: (() -> DictationOpusEncoderFactory?)? = null,
    usageMarker: VoiceDictationUsageMarkerRepository = VoiceDictationUsageMarker.repository,
    onUserDictationStart: (() -> Unit)? = null,
    reusablePool: DictationReusablePool? = null,
    appForegroundFlow: StateFlow<Boolean> = RaftProcessForegroundGate.foreground,
): ThreadVoiceDictationHost {
    val latestOnUserDictationStart by rememberUpdatedState(onUserDictationStart)
    val flagRevision = rememberServerFeatureFlagRevision(serverFeatureFlags)
    val effectiveServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val serverIdObj = remember(effectiveServerId) { effectiveServerId?.let(::ServerId) }
    val signedInUserId = currentSession?.user?.id?.trim()?.takeIf { it.isNotEmpty() }

    if (prefetchIfUnresolved && signedInUserId != null && serverIdObj != null) {
        ThreadAfterMotionEffect(serverFeatureFlags, serverIdObj, signedInUserId) {
            if (!serverFeatureFlags.snapshotFor(serverIdObj).resolved) {
                runCatchingPreservingCancellation {
                    serverFeatureFlags.prefetch(serverIdObj)
                }
            }
        }
    }

    val flagEnabled =
        remember(serverFeatureFlags, serverIdObj, flagRevision) {
            serverFeatureFlags.isVoiceDictationEnabled(serverIdObj)
        }
    if (flagEnabled && signedInUserId != null && serverIdObj != null) {
        ThreadAfterMotionEffect(serverFeatureFlags, serverIdObj, signedInUserId) {
            runCatchingPreservingCancellation {
                serverFeatureFlags.prefetchVoiceDictationCoreLegacy(serverIdObj)
            }
        }
    }
    val useLegacyDictationController =
        remember(serverFeatureFlags, serverIdObj, flagRevision) {
            serverFeatureFlags.isVoiceDictationCoreLegacyEnabled(serverIdObj)
        }
    val reusableFlagEnabled =
        remember(serverFeatureFlags, serverIdObj, flagRevision, flagEnabled, useLegacyDictationController) {
            flagEnabled && !useLegacyDictationController && serverFeatureFlags.isVoiceDictationReusablePermitEnabled(serverIdObj)
        }
    val sampleFeedbackEnabled =
        remember(serverFeatureFlags, serverIdObj, flagRevision) {
            serverFeatureFlags.isVoiceFeedbackSampleEnabled(serverIdObj)
        }
    val platformPorts = LocalVoiceDictationPlatformPorts.current ?: remember { defaultVoiceDictationPlatformPorts() }
    val resolvedAudioSourceProvider: (() -> DictationAudioSource?)? =
        audioSourceProvider ?: if (audioRecorderProvider == null) platformPorts.audioSourceProvider else null
    val resolvedOpusEncoderFactoryProvider: (() -> DictationOpusEncoderFactory?) =
        opusEncoderFactoryProvider ?: platformPorts.opusEncoderFactoryProvider
    val recorderAvailable =
        if (resolvedAudioSourceProvider != null) {
            resolvedAudioSourceProvider() != null
        } else {
            audioRecorderProvider?.invoke() != null
        }
    val effectiveChannelId = channelId?.trim()?.takeIf { it.isNotEmpty() }
    val effectiveThreadId = threadId?.trim()?.takeIf { it.isNotEmpty() }
    val localeTag = rememberRaftUiLocaleTag()
    val languageHint = remember(localeTag) { normalizeVoiceDictationLanguage(localeTag) }

    val dictationScope = rememberCoroutineScope()
    val currentOnSessionTelemetry by rememberUpdatedState(onSessionTelemetry)
    val submitFeedbackHandler: (suspend (String, VoiceDictationFeedbackRequest) -> VoiceFeedbackSubmitOutcome)? =
        remember(feedbackApi) {
            feedbackApi?.let { api ->
                { targetServerId, request ->
                    api.submitDictationFeedback(serverId = targetServerId, request = request)
                }
            }
        }
    val resolvedFeedbackThrottle =
        remember(feedbackThrottle, signedInUserId) {
            feedbackThrottle
                ?: VoiceDictationFeedbackThrottle(
                    store = createDefaultVoiceDictationFeedbackThrottleStore(accountId = signedInUserId),
                )
        }
    val useProcessWarmup = streamConnector === SharedVoiceDictationStreamConnector
    val isolatedTestReusablePool =
        remember(useProcessWarmup, reusablePool) {
            if (reusablePool != null || useProcessWarmup) null else DictationReusablePool()
        }
    val resolvedReusablePool =
        reusablePool ?: if (useProcessWarmup) VoiceDictationReusablePoolRegistry.pool else isolatedTestReusablePool
    val currentActive by rememberUpdatedState(active)
    val currentSurfaceEditable by rememberUpdatedState(surfaceEditable)
    val currentFlagEnabled by rememberUpdatedState(flagEnabled)
    val currentReusableFlagEnabled by rememberUpdatedState(reusableFlagEnabled)
    val currentViewerIsGuest by rememberUpdatedState(viewerIsGuest)
    val currentRecorderAvailable by rememberUpdatedState(recorderAvailable)
    val currentEffectiveServerId by rememberUpdatedState(effectiveServerId)
    val currentSignedInUserId by rememberUpdatedState(signedInUserId)
    val currentUsageMarker by rememberUpdatedState(usageMarker)
    val controller =
        remember(
            permitApi,
            streamConnector,
            dictationScope,
            audioRecorderProvider,
            resolvedAudioSourceProvider,
            resolvedOpusEncoderFactoryProvider,
            feedbackApi,
            resolvedFeedbackThrottle,
            codecCapabilityProbe,
            httpUploader,
            useLegacyDictationController,
            useProcessWarmup,
            resolvedReusablePool,
        ) {
            VoiceDictationV2Controller(
                permitApi = permitApi,
                streamConnector = streamConnector,
                scope = dictationScope,
                audioRecorderProvider = audioRecorderProvider ?: { null },
                onOutcomeReport =
                    feedbackApi?.let { api ->
                        { report ->
                            dictationScope.launch {
                                runCatching {
                                    api.submitDictationFeedback(
                                        serverId = report.serverId,
                                        request = report.toFeedbackRequest(),
                                    )
                                }
                            }
                        }
                    },
                onSessionTelemetry = { targetServerId, summary ->
                    currentOnSessionTelemetry?.invoke(targetServerId, summary)
                },
                feedbackThrottle = resolvedFeedbackThrottle,
                codecCapabilityProbe = codecCapabilityProbe,
                httpUploader = httpUploader,
                useLegacyController = useLegacyDictationController,
                audioSourceProvider = resolvedAudioSourceProvider,
                opusEncoderFactoryProvider = resolvedOpusEncoderFactoryProvider,
                nextSessionSeq = if (useProcessWarmup) VoiceDictationProcessWarmup::nextSessionSeq else null,
                isEnginePreloaded = if (useProcessWarmup) VoiceDictationProcessWarmup::isEnginePreloaded else ({ false }),
                onStreamUrlObserved =
                    if (useProcessWarmup) {
                        { url -> VoiceDictationProcessWarmup.recordStreamUrl(currentSignedInUserId, url) }
                    } else {
                        null
                    },
                reusablePool = resolvedReusablePool,
            )
        }
    val lowQuotaDismissState = remember(controller) { ThreadVoiceDictationLowQuotaDismissState() }
    val reusablePrewarmCoordinator =
        remember(controller, dictationScope) { VoiceDictationReusablePrewarmCoordinator(dictationScope) }

    DisposableEffect(controller) {
        onDispose {
            reusablePrewarmCoordinator.cancel()
            controller.cancel()
            isolatedTestReusablePool?.clearAll("disposed")
        }
    }

    LaunchedEffect(controller, effectiveServerId, effectiveChannelId, effectiveThreadId, signedInUserId) {
        if (signedInUserId == null || effectiveServerId == null) {
            reusablePrewarmCoordinator.cancel()
            if (useProcessWarmup && signedInUserId == null) {
                VoiceDictationProcessWarmup.clearAccountState()
                VoiceDictationReusablePoolRegistry.clearAll("signed_out")
            }
            controller.onOwnerChanged(serverId = null)
        } else {
            if (useProcessWarmup && VoiceDictationProcessWarmup.onActiveServerChanged(effectiveServerId)) {
                VoiceDictationReusablePoolRegistry.closeWarmStreams("server_switched")
            }
            controller.onOwnerChanged(
                serverId = effectiveServerId,
                channelId = effectiveChannelId,
                threadId = effectiveThreadId,
            )
        }
    }

    LaunchedEffect(useProcessWarmup, effectiveServerId, flagEnabled, reusableFlagEnabled, serverFeatureFlags, serverIdObj, flagRevision) {
        if (!flagEnabled || !reusableFlagEnabled) {
            reusablePrewarmCoordinator.cancel()
        }
        if (!useProcessWarmup || effectiveServerId == null || serverIdObj == null) return@LaunchedEffect
        if (!serverFeatureFlags.snapshotFor(serverIdObj).resolved) return@LaunchedEffect
        if (!flagEnabled || !reusableFlagEnabled) {
            VoiceDictationReusablePoolRegistry.invalidateServer(
                serverId = effectiveServerId,
                reason = if (!flagEnabled) "dictation_flag_disabled" else "reusable_flag_disabled",
            )
        }
    }

    LaunchedEffect(controller, active, flagEnabled, viewerIsGuest, recorderAvailable, surfaceEditable) {
        if (!active || !flagEnabled || viewerIsGuest || !recorderAvailable || !surfaceEditable) {
            reusablePrewarmCoordinator.cancel()
            controller.cancel()
        }
    }

    // #wg-live:#79: close idle warm sockets on app background and prewarm once on foreground
    // return while this composer host is active & editable (strictly gated by `usageMarker`;
    // never starts a renewal timer/loop).
    LaunchedEffect(controller, reusablePrewarmCoordinator, appForegroundFlow, resolvedReusablePool) {
        var wasForeground = appForegroundFlow.value
        appForegroundFlow.collect { foreground ->
            if (!foreground) {
                if (wasForeground) {
                    reusablePrewarmCoordinator.cancel()
                    resolvedReusablePool?.closeWarmStreams("app_background")
                }
                wasForeground = false
                return@collect
            }
            val returnedFromBackground = !wasForeground
            wasForeground = true
            if (!returnedFromBackground) return@collect
            val targetServerId = currentEffectiveServerId ?: return@collect
            val targetUserId = currentSignedInUserId ?: return@collect
            if (
                !currentActive ||
                !currentSurfaceEditable ||
                !currentFlagEnabled ||
                !currentReusableFlagEnabled ||
                currentViewerIsGuest ||
                !currentRecorderAvailable ||
                controller.state.value.isActive
            ) {
                return@collect
            }
            val scopeKey = buildVoiceDictationReusableScopeKey(targetServerId, targetUserId)
            reusablePrewarmCoordinator.launchIfNeeded(
                controller = controller,
                serverId = targetServerId,
                userId = targetUserId,
                openWarmStream = true,
                requireUsageMarker = currentUsageMarker,
                hasReadyWarmStream = { resolvedReusablePool?.hasWarmStream(scopeKey) == true },
                isStillEligible = {
                    appForegroundFlow.value &&
                        currentActive &&
                        currentSurfaceEditable &&
                        currentFlagEnabled &&
                        currentReusableFlagEnabled &&
                        !currentViewerIsGuest &&
                        currentRecorderAvailable &&
                        currentEffectiveServerId == targetServerId &&
                        currentSignedInUserId == targetUserId &&
                        !controller.state.value.isActive
                },
            )
        }
    }

    ThreadAfterMotionEffect(
        controller,
        active,
        flagEnabled,
        reusableFlagEnabled,
        viewerIsGuest,
        recorderAvailable,
        surfaceEditable,
        effectiveServerId,
        signedInUserId,
        useProcessWarmup,
        usageMarker,
        appForegroundFlow,
        resolvedReusablePool,
    ) {
        if (
            !active ||
            !flagEnabled ||
            viewerIsGuest ||
            !recorderAvailable ||
            !surfaceEditable ||
            signedInUserId == null ||
            !appForegroundFlow.value
        ) {
            return@ThreadAfterMotionEffect
        }
        runCatchingPreservingCancellation {
            if (useProcessWarmup) {
                withContext(Dispatchers.Default) {
                    // Warm lazy OkHttp/Darwin client & SSL context off the critical mic-tap path.
                    sharedVoiceDictationHttpClient
                }
                val streamUrlForHealth =
                    VoiceDictationProcessWarmup.consumeStreamUrlForHealthPrewarm(
                        accountId = signedInUserId,
                        nowMs = Clock.System.now().toEpochMilliseconds(),
                    )
                controller.prewarm(streamUrl = streamUrlForHealth)
                VoiceDictationProcessWarmup.markEnginePreloaded()
            }
            // Narrow passive reusable-permit + warm-WS prewarm to devices that have previously
            // initiated voice dictation (#wg-live:#69, parity with web `voiceDictationUsageMarker.ts`).
            // Never-used devices mint zero permits and open zero warm WebSockets on conversation/form
            // open and warm on first mic interaction instead.
            if (
                reusableFlagEnabled &&
                effectiveServerId != null &&
                appForegroundFlow.value &&
                usageMarker.ensureLoaded() &&
                !controller.state.value.isActive
            ) {
                val scopeKey = buildVoiceDictationReusableScopeKey(effectiveServerId, signedInUserId)
                reusablePrewarmCoordinator.launchIfNeeded(
                    controller = controller,
                    serverId = effectiveServerId,
                    userId = signedInUserId,
                    openWarmStream = true,
                    hasReadyWarmStream = { resolvedReusablePool?.hasWarmStream(scopeKey) == true },
                    isStillEligible = {
                        appForegroundFlow.value &&
                            currentActive &&
                            currentSurfaceEditable &&
                            currentFlagEnabled &&
                            currentReusableFlagEnabled &&
                            !currentViewerIsGuest &&
                            currentRecorderAvailable &&
                            currentEffectiveServerId == effectiveServerId &&
                            currentSignedInUserId == signedInUserId &&
                            !controller.state.value.isActive
                    },
                )
            }
        }
    }

    return remember(
        active,
        flagEnabled,
        reusableFlagEnabled,
        sampleFeedbackEnabled,
        viewerIsGuest,
        recorderAvailable,
        effectiveServerId,
        effectiveChannelId,
        effectiveThreadId,
        signedInUserId,
        languageHint,
        controller,
        submitFeedbackHandler,
        surfaceEditable,
        collectContactHints,
        collectConversationText,
        lowQuotaDismissState,
        useProcessWarmup,
        usageMarker,
        reusablePrewarmCoordinator,
        resolvedReusablePool,
        appForegroundFlow,
    ) {
        val dictationEligible = flagEnabled && surfaceEditable && effectiveServerId != null && signedInUserId != null
        val reusableEligible = dictationEligible && reusableFlagEnabled
        val reusableScopeKey =
            if (reusableEligible) {
                if (useProcessWarmup) {
                    VoiceDictationReusablePoolRegistry.trackScope(effectiveServerId, signedInUserId)
                } else {
                    buildVoiceDictationReusableScopeKey(effectiveServerId, signedInUserId)
                }
            } else {
                null
            }
        val onDictationInitiated: () -> Unit =
            if (dictationEligible && !viewerIsGuest && recorderAvailable) {
                {
                    latestOnUserDictationStart?.invoke()
                    val wasUsed = usageMarker.hasUsedCached()
                    usageMarker.markUsed()
                    val needsWarm =
                        reusableEligible &&
                            reusableScopeKey != null &&
                            (!wasUsed || resolvedReusablePool?.hasCachedPermit(reusableScopeKey) != true)
                    if (needsWarm) {
                        reusablePrewarmCoordinator.launchIfNeeded(
                            controller = controller,
                            serverId = effectiveServerId,
                            userId = signedInUserId,
                            openWarmStream = true,
                        )
                    }
                }
            } else {
                {}
            }
        val onMicPrewarmInteraction: () -> Unit =
            if (reusableEligible && !viewerIsGuest && recorderAvailable) {
                {
                    if (!controller.state.value.isActive) {
                        reusablePrewarmCoordinator.launchIfNeeded(
                            controller = controller,
                            serverId = effectiveServerId,
                            userId = signedInUserId,
                            openWarmStream = true,
                            hasReadyWarmStream = {
                                reusableScopeKey != null && resolvedReusablePool?.hasWarmStream(reusableScopeKey) == true
                            },
                        )
                    }
                }
            } else {
                {}
            }
        val onComposerFocusPrewarm: () -> Unit =
            if (reusableEligible && !viewerIsGuest && recorderAvailable && reusableScopeKey != null) {
                {
                    if (
                        currentActive &&
                        currentSurfaceEditable &&
                        appForegroundFlow.value &&
                        !controller.state.value.isActive
                    ) {
                        reusablePrewarmCoordinator.launchIfNeeded(
                            controller = controller,
                            serverId = effectiveServerId,
                            userId = signedInUserId,
                            openWarmStream = true,
                            requireUsageMarker = usageMarker,
                            hasReadyWarmStream = { resolvedReusablePool?.hasWarmStream(reusableScopeKey) == true },
                            isStillEligible = {
                                appForegroundFlow.value &&
                                    currentActive &&
                                    currentSurfaceEditable &&
                                    currentFlagEnabled &&
                                    currentReusableFlagEnabled &&
                                    !currentViewerIsGuest &&
                                    currentRecorderAvailable &&
                                    currentEffectiveServerId == effectiveServerId &&
                                    currentSignedInUserId == signedInUserId &&
                                    !controller.state.value.isActive
                            },
                        )
                    }
                }
            } else {
                {}
            }
        ThreadVoiceDictationHost(
            flagEnabled = dictationEligible,
            viewerIsGuest = viewerIsGuest,
            recorderAvailable = recorderAvailable,
            serverId = effectiveServerId,
            channelId = effectiveChannelId,
            threadId = effectiveThreadId,
            languageHint = languageHint,
            controller = controller,
            sampleFeedbackEnabled = sampleFeedbackEnabled && dictationEligible,
            onSubmitFeedback = submitFeedbackHandler,
            collectContactHints = collectContactHints,
            collectConversationText = collectConversationText,
            lowQuotaDismissState = lowQuotaDismissState,
            reusablePermitEnabled = reusableEligible,
            reusableScopeKey = reusableScopeKey,
            onDictationInitiated = onDictationInitiated,
            onMicPrewarmInteraction = onMicPrewarmInteraction,
            onComposerFocusPrewarm = onComposerFocusPrewarm,
            active = active,
        )
    }
}

/**
 * Convenience overload of [rememberComposerVoiceDictationHost] wired to [RaftSharedStoreProvider]
 * and [RaftShellStoreScope].
 */
@Composable
internal fun rememberComposerVoiceDictationHost(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    active: Boolean,
    currentSession: StoredAuthSession?,
    serverId: String?,
    channelId: String? = null,
    threadId: String? = null,
    viewerIsGuest: Boolean = currentSession.threadViewerIsGuest(serverId),
    surfaceEditable: Boolean = true,
    prefetchIfUnresolved: Boolean = false,
    audioRecorderProvider: (() -> RaftVoiceDictationAudioRecorder?)? = null,
    collectConversationText: () -> String? = { null },
    onSessionTelemetry: ((serverId: String, summary: VoiceDictationSessionSummary) -> Unit)? =
        RaftClientTraceEvents::emitVoiceDictationSession,
    audioSourceProvider: (() -> DictationAudioSource?)? = null,
    opusEncoderFactoryProvider: (() -> DictationOpusEncoderFactory?)? = null,
    usageMarker: VoiceDictationUsageMarkerRepository = VoiceDictationUsageMarker.repository,
    onUserDictationStart: (() -> Unit)? = null,
): ThreadVoiceDictationHost {
    val networkClient = remember(sharedStores, storeScope) { sharedStores.networkClient(storeScope) }
    val permitApi = remember(networkClient) { RaftVoiceDictationV2PermitApi(networkClient) }
    val feedbackApi = remember(networkClient) { RaftVoiceFeedbackNetworkApi(networkClient) }
    val signedInUserId = currentSession?.user?.id
    val collectContactHints: () -> List<String>? =
        remember(sharedStores, storeScope, serverId, signedInUserId, channelId) {
            {
                collectLocalVoiceDictationContactHints(
                    sharedStores = sharedStores,
                    storeScope = storeScope,
                    serverId = serverId,
                    currentUserId = signedInUserId,
                    activeChannelId = channelId,
                )
            }
        }
    return rememberComposerVoiceDictationHost(
        serverFeatureFlags = sharedStores.serverFeatureFlags,
        permitApi = permitApi,
        active = active,
        currentSession = currentSession,
        serverId = serverId,
        channelId = channelId,
        threadId = threadId,
        viewerIsGuest = viewerIsGuest,
        surfaceEditable = surfaceEditable,
        prefetchIfUnresolved = prefetchIfUnresolved,
        audioRecorderProvider = audioRecorderProvider,
        feedbackApi = feedbackApi,
        collectContactHints = collectContactHints,
        collectConversationText = collectConversationText,
        onSessionTelemetry = onSessionTelemetry,
        audioSourceProvider = audioSourceProvider,
        opusEncoderFactoryProvider = opusEncoderFactoryProvider,
        usageMarker = usageMarker,
        onUserDictationStart = onUserDictationStart,
    )
}

/**
 * Creates and lifecycle-manages the conversation's [ThreadVoiceDictationHost]:
 * observes `voice_dictation_v1` reactively, tracks server/channel/thread/sign-out/active changes,
 * and aborts any active microphone capture or WebSocket on owner switch or disposal.
 */
@Composable
internal fun rememberThreadVoiceDictationHost(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    active: Boolean,
    currentSession: StoredAuthSession?,
    currentServerId: String?,
    headerProjectionServerId: ServerId?,
    renderedThread: RaftThreadScreenPayload,
    viewerIsGuest: Boolean,
    timelineMessages: List<RaftThreadMessageItem> = emptyList(),
    originMessage: RaftThreadMessageItem? = null,
    audioRecorderProvider: (() -> RaftVoiceDictationAudioRecorder?)? = null,
    audioSourceProvider: (() -> DictationAudioSource?)? = null,
    opusEncoderFactoryProvider: (() -> DictationOpusEncoderFactory?)? = null,
    usageMarker: VoiceDictationUsageMarkerRepository = VoiceDictationUsageMarker.repository,
    onUserDictationStart: (() -> Unit)? = null,
): ThreadVoiceDictationHost {
    val effectiveServerId = headerProjectionServerId?.value ?: currentServerId
    val effectiveChannelId =
        renderedThread.streamChannelId?.trim()?.takeIf { it.isNotEmpty() }
            ?: renderedThread.parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
    val effectiveThreadId =
        renderedThread.parentMessageId?.trim()?.takeIf { it.isNotEmpty() }
            ?: renderedThread.sourceThreadId?.trim()?.takeIf { it.isNotEmpty() }
    val latestTimelineMessages by rememberUpdatedState(timelineMessages)
    val latestOriginMessage by rememberUpdatedState(originMessage)
    val headerServerIdString = headerProjectionServerId?.value
    val collectConversationText: () -> String? =
        remember(sharedStores, storeScope, effectiveServerId, effectiveChannelId, headerServerIdString) {
            {
                collectLocalVoiceDictationRecentText(
                    sharedStores = sharedStores,
                    storeScope = storeScope,
                    serverId = effectiveServerId,
                    channelId = effectiveChannelId,
                    timelineMessages = latestTimelineMessages,
                    originMessage = latestOriginMessage,
                    headerProjectionServerId = headerServerIdString,
                )
            }
        }
    return rememberComposerVoiceDictationHost(
        sharedStores = sharedStores,
        storeScope = storeScope,
        active = active,
        currentSession = currentSession,
        serverId = effectiveServerId,
        channelId = effectiveChannelId,
        threadId = effectiveThreadId,
        viewerIsGuest = viewerIsGuest,
        surfaceEditable = !renderedThread.channelArchived,
        prefetchIfUnresolved = false,
        audioRecorderProvider = audioRecorderProvider,
        collectConversationText = collectConversationText,
        audioSourceProvider = audioSourceProvider,
        opusEncoderFactoryProvider = opusEncoderFactoryProvider,
        usageMarker = usageMarker,
        onUserDictationStart = onUserDictationStart,
    )
}

/**
 * Renders the composer voice dictation dismissible error or low-quota banner inline above the
 * composer card when [host] has a notice to show. Emits nothing when idle with no error.
 * Post-dictation feedback is mounted separately via [ThreadVoiceDictationFeedbackOverlaySlot] so
 * feedback prompts float above the composer with zero layout shift.
 */
@Composable
internal fun ThreadVoiceDictationNoticeSlot(
    host: ThreadVoiceDictationHost?,
    composerEditable: Boolean,
    modifier: Modifier = Modifier,
) {
    if (host == null) return
    val state by host.controller.state.collectAsState()
    val error = state.error
    val quota = state.quota

    val canShowSurface = host.canShow(composerEditable)
    if (error == null && !canShowSurface) return

    val showLowQuota =
        !state.reconnecting &&
            state.durationWarning == null &&
            host.lowQuotaDismissState.shouldShowLowQuota(state, serverId = host.serverId)
    ThreadVoiceDictationNotice(
        error = error,
        quota = quota,
        showLowQuota = showLowQuota,
        onDismissError = host.controller::clearError,
        onDismissLowQuota = { host.lowQuotaDismissState.dismiss(state, serverId = host.serverId) },
        modifier = modifier,
        durationWarning = state.durationWarning,
        fallbackUploading = state.fallbackUploading,
        fallbackRetry = state.fallbackRetry,
        reconnecting = state.reconnecting,
        onRetryFallback = host.controller::retryFallbackTranscription,
        onDismissFallback = host.controller::dismissFallbackRetry,
    )
}

/**
 * Floating post-dictation feedback overlay slot anchored to the composer frame. Contributes 0 dp
 * to the composer's layout height so showing, expanding, or dismissing feedback never shifts the
 * message list.
 */
@Composable
internal fun ThreadVoiceDictationFeedbackOverlaySlot(
    host: ThreadVoiceDictationHost?,
    composerEditable: Boolean,
    composerWidthPx: Int,
    stackedAbovePx: Int = 0,
    autoDismissMs: Long = VOICE_DICTATION_FEEDBACK_AUTO_DISMISS_MS,
    thanksDismissMs: Long = VOICE_DICTATION_FEEDBACK_THANKS_DISMISS_MS,
) {
    if (host == null) return
    val onSubmitFeedback = host.onSubmitFeedback ?: return
    if (!host.canShow(composerEditable)) return
    val state by host.controller.state.collectAsState()
    val recentFeedbackTarget = state.recentFeedbackTarget ?: return
    val privacyMode by RaftTelemetryPrivacy.state.collectAsState()

    val showLowQuota = host.lowQuotaDismissState.shouldShowLowQuota(state, serverId = host.serverId)
    if (
        !canShowVoiceDictationFeedbackStrip(
            recentFeedbackTarget = recentFeedbackTarget,
            sampleFeedbackEnabled = host.sampleFeedbackEnabled,
            privacyMode = privacyMode,
            hasError = state.error != null,
            isDictationActive = state.isActive,
            showLowQuota = showLowQuota,
        )
    ) {
        return
    }
    ThreadVoiceDictationFeedbackOverlay(
        target = recentFeedbackTarget,
        composerWidthPx = composerWidthPx,
        stackedAbovePx = stackedAbovePx,
        onDismiss = host.controller::dismissFeedbackTarget,
        onAutoDismiss = host.controller::autoDismissFeedbackTarget,
        onSubmitted = host.controller::recordFeedbackSubmitted,
        onSavedDismiss = host.controller::clearRecentFeedbackTarget,
        onPageCoverDismiss = host.controller::clearRecentFeedbackTarget,
        onSubmit = onSubmitFeedback,
        autoDismissMs = autoDismissMs,
        thanksDismissMs = thanksDismissMs,
    )
}

/**
 * Screen-reader milestone tracker for the ticking final-60s countdown (`slock#17797`): keeps the
 * visible banner non-live (`live = false`) and announces ONLY when the countdown first appears
 * (e.g. 60 s) and once more at `<= 10 s`, staying silent on all other per-second ticks.
 */
internal class VoiceDictationDurationAnnouncementTracker {
    private var sessionKey: String? = null
    private var announcedTen: Boolean = false
    private var lastAnnouncement: String = ""

    fun update(
        warning: VoiceDictationDurationWarning?,
        message: String?,
    ): String {
        if (warning == null || message.isNullOrBlank()) {
            sessionKey = null
            announcedTen = false
            lastAnnouncement = ""
            return ""
        }
        val nextKey = "${warning.capReason.wire}:${warning.maxDurationSeconds}"
        if (sessionKey != nextKey) {
            sessionKey = nextKey
            announcedTen = warning.remainingSeconds <= 10
            lastAnnouncement = message
            return message
        }
        if (warning.remainingSeconds <= 10 && !announcedTen) {
            announcedTen = true
            lastAnnouncement = message
            return message
        }
        return lastAnnouncement
    }
}

/**
 * Closed composer voice dictation banner priority order (`slock#19356` / `#wg-live:#85`):
 * `Error > FallbackNotice > Reconnecting > DurationWarning > InfoNotice > LowQuota > AutoLearn`.
 */
internal enum class ThreadVoiceDictationBannerKind {
    Error,
    FallbackNotice,
    Reconnecting,
    DurationWarning,
    InfoNotice,
    LowQuota,
    AutoLearn,
}

/** Resolves the single highest-priority banner to display above the composer, or `null` when none apply. */
internal fun resolveThreadVoiceDictationBannerKind(
    hasError: Boolean,
    hasFallbackNotice: Boolean,
    reconnecting: Boolean,
    hasDurationWarning: Boolean,
    hasInfoNotice: Boolean = false,
    showLowQuota: Boolean,
    showAutoLearn: Boolean = false,
): ThreadVoiceDictationBannerKind? =
    when {
        hasError -> ThreadVoiceDictationBannerKind.Error
        hasFallbackNotice -> ThreadVoiceDictationBannerKind.FallbackNotice
        reconnecting -> ThreadVoiceDictationBannerKind.Reconnecting
        hasDurationWarning -> ThreadVoiceDictationBannerKind.DurationWarning
        hasInfoNotice -> ThreadVoiceDictationBannerKind.InfoNotice
        showLowQuota -> ThreadVoiceDictationBannerKind.LowQuota
        showAutoLearn -> ThreadVoiceDictationBannerKind.AutoLearn
        else -> null
    }

/**
 * Pure presentation composable for the composer voice dictation warning/info banner.
 * Enforces exact priority: `error > fallbackNotice > reconnecting > durationWarning > infoNotice > lowQuota > autoLearn`.
 */
@Composable
internal fun ThreadVoiceDictationNotice(
    error: VoiceDictationV2Error?,
    quota: VoiceDictationV2Quota?,
    showLowQuota: Boolean,
    onDismissError: () -> Unit,
    onDismissLowQuota: () -> Unit,
    modifier: Modifier = Modifier,
    timeContext: RaftTimeContext? = null,
    durationWarning: VoiceDictationDurationWarning? = null,
    fallbackUploading: Boolean = false,
    fallbackRetry: VoiceDictationFallbackRetryState? = null,
    reconnecting: Boolean = false,
    infoNotice: String? = null,
    onDismissInfoNotice: (() -> Unit)? = null,
    onRetryFallback: () -> Unit = {},
    onDismissFallback: () -> Unit = {},
) {
    val effectiveTimeContext = currentRaftEffectiveDateTimeContext(timeContext)
    val dismissLabel = stringResource(Res.string.thread_voice_dictation_dismiss_notice)
    val visibleDurationWarning =
        if (error == null && !fallbackUploading && fallbackRetry == null && !reconnecting) durationWarning else null
    val durationMessage = visibleDurationWarning?.let { voiceDictationDurationWarningMessage(it) }
    val announcementTracker = remember { VoiceDictationDurationAnnouncementTracker() }
    val durationAnnouncement =
        remember(visibleDurationWarning, durationMessage) {
            announcementTracker.update(visibleDurationWarning, durationMessage)
        }

    if (error != null) {
        val message = voiceDictationErrorMessage(error = error, quota = quota, timeContext = effectiveTimeContext)
        val validTraceId = raftValidTraceIdOrNull(voiceDictationErrorTraceId(error))
        RaftBanner(
            description = AnnotatedString(message),
            status = voiceDictationErrorBannerStatus(error),
            size = RaftBannerSize.Sm,
            showIcon = true,
            onDismiss = onDismissError,
            dismissLabel = dismissLabel,
            modifier = modifier.testTag(ThreadVoiceDictationErrorTestTag),
            content =
                validTraceId?.let { traceId ->
                    {
                        RaftTraceIdNote(
                            traceId = traceId,
                            uiErrorRoute = "voice/dictation/permits",
                        )
                    }
                },
        )
        return
    }

    // Weak-network whole-utterance upload (#wg-live:#42): a pending banner while it runs, then a
    // "Retry transcription" entry for as long as the recording is retained (3 minutes, never extended).
    if (fallbackUploading) {
        RaftBanner(
            description = stringResource(Res.string.thread_voice_dictation_fallback_uploading),
            status = RaftBannerStatus.Info,
            size = RaftBannerSize.Sm,
            pending = true,
            modifier = modifier.testTag(ThreadVoiceDictationFallbackTestTag),
        )
        return
    }
    if (fallbackRetry != null) {
        ThreadVoiceDictationFallbackRetryBanner(
            networkFailure = fallbackRetry.networkFailure,
            onRetry = onRetryFallback,
            onDismiss = onDismissFallback,
            dismissLabel = dismissLabel,
            modifier = modifier,
        )
        return
    }

    // Non-blocking WS disconnect-resume banner (#wg-live:#85): mic stays live while reconnecting.
    if (reconnecting) {
        RaftBanner(
            description = stringResource(Res.string.thread_voice_dictation_reconnecting),
            status = RaftBannerStatus.Info,
            size = RaftBannerSize.Sm,
            showIcon = true,
            onDismiss = null,
            modifier = modifier.testTag(ThreadVoiceDictationReconnectingTestTag),
        )
        return
    }

    if (visibleDurationWarning != null && durationMessage != null) {
        Box(modifier = modifier) {
            if (durationAnnouncement.isNotEmpty()) {
                Box(
                    modifier =
                        Modifier
                            .size(0.dp)
                            .testTag(ThreadVoiceDictationDurationAnnouncementTestTag)
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                                contentDescription = durationAnnouncement
                            },
                )
            }
            RaftBanner(
                description =
                    AnnotatedString(
                        text = durationMessage,
                        spanStyle = SpanStyle(fontFeatureSettings = "tnum"),
                    ),
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
                showIcon = true,
                live = false,
                onDismiss = null,
                modifier = Modifier.testTag(ThreadVoiceDictationDurationWarningTestTag),
            )
        }
        return
    }

    if (!infoNotice.isNullOrBlank()) {
        RaftBanner(
            description = AnnotatedString(infoNotice),
            status = RaftBannerStatus.Info,
            size = RaftBannerSize.Sm,
            showIcon = true,
            live = false,
            onDismiss = onDismissInfoNotice,
            dismissLabel = dismissLabel,
            modifier = modifier.testTag(ThreadVoiceDictationInfoNoticeTestTag),
        )
        return
    }

    if (showLowQuota && quota != null) {
        val message = voiceDictationLowQuotaMessage(quota = quota, timeContext = effectiveTimeContext)
        RaftBanner(
            description = AnnotatedString(message),
            status = RaftBannerStatus.Info,
            size = RaftBannerSize.Sm,
            showIcon = true,
            live = false,
            onDismiss = onDismissLowQuota,
            dismissLabel = dismissLabel,
            modifier = modifier.testTag(ThreadVoiceDictationQuotaTestTag),
        )
    }
}

/** The lightweight "Retry transcription" (重试转写) entry; it removes itself when the retained audio expires. */
@Composable
private fun ThreadVoiceDictationFallbackRetryBanner(
    networkFailure: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String,
    modifier: Modifier = Modifier,
) {
    RaftBanner(
        description =
            stringResource(
                if (networkFailure) {
                    Res.string.thread_voice_dictation_error_network
                } else {
                    Res.string.thread_voice_dictation_fallback_failed
                },
            ),
        status = RaftBannerStatus.Warning,
        size = RaftBannerSize.Sm,
        showIcon = true,
        action = {
            RaftButton(
                text = stringResource(Res.string.thread_voice_dictation_fallback_retry),
                onClick = onRetry,
                size = RaftButtonSize.Md,
                variant = RaftButtonVariant.Default,
                modifier = Modifier.testTag(ThreadVoiceDictationFallbackRetryTestTag),
            )
        },
        onDismiss = onDismiss,
        dismissLabel = dismissLabel,
        modifier = modifier.testTag(ThreadVoiceDictationFallbackTestTag),
    )
}

/**
 * Toolbar Mic control for composer streaming voice dictation.
 * Hidden unless [host] satisfies all visibility gates (`voice_dictation_v1` ON, non-guest,
 * platform recorder available, editable composer).
 */
@Composable
internal fun ThreadVoiceDictationToolbarButton(
    host: ThreadVoiceDictationHost?,
    composerEditable: Boolean,
    onStart: (deferStartMode: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (host == null) return
    val visible = host.canShow(composerEditable = composerEditable)
    LaunchedEffect(host.controller, visible) {
        if (!visible) {
            host.controller.cancel()
        }
    }
    if (!visible) return

    val state by host.controller.state.collectAsState()
    val resetsAtEpochMs = state.quotaExhaustedResetsAtEpochMs
    LaunchedEffect(host.controller, state.quotaExhausted, resetsAtEpochMs) {
        if (!state.quotaExhausted || resetsAtEpochMs == null) return@LaunchedEffect
        val remainingMs = resetsAtEpochMs - host.controller.currentEpochMillis()
        if (remainingMs <= 0L) {
            host.controller.refreshQuotaExhaustedState()
        } else {
            delay(remainingMs.coerceAtMost(VOICE_DICTATION_MAX_RESET_TIMER_MS))
            host.controller.refreshQuotaExhaustedState()
        }
    }

    ThreadVoiceDictationButton(
        state = state,
        enabled = composerEditable,
        onStart = { deferStartMode ->
            host.onDictationInitiated()
            onStart(deferStartMode)
        },
        onStop = { host.controller.stop(VoiceDictationStopReason.Button) },
        isActiveNow = { host.controller.state.value.isActive },
        nowEpochMs = host.controller.currentEpochMillis(),
        onSessionModeSettled = host.controller::setSessionMode,
        onPrewarmInteraction = host.onMicPrewarmInteraction,
        modifier = modifier,
    )
}

/**
 * Visual presentation state for [ThreadVoiceDictationButton] (`#proj-mobile:#532`):
 * - [Idle]: quiet ghost Mic icon button (or disabled Mic with reset-time tooltip when quota is exhausted).
 * - [Starting]: waiting for microphone/stream to open — Mic icon with a thin neutral spinner ring
 *   (no active recording fill, no volume halo, no hold pill).
 * - [Listening]: mic capture is live — active Raft-yellow circle with audio-reactive halo and
 *   optional hold-to-talk pill.
 * - [Finishing]: stopped recording while post-roll/server finalization is still active with the
 *   composing dotted underline visible — shares the exact same thin neutral spinner ring as
 *   [Starting], stays completely non-blocking, and exits on the exact same frame as the underline.
 */
internal enum class VoiceDictationButtonVisualState {
    Idle,
    Starting,
    Listening,
    Finishing,
}

/** Resolves the button's [VoiceDictationButtonVisualState] strictly from [state] and [disabled]. */
internal fun resolveVoiceDictationButtonVisualState(
    state: VoiceDictationV2State,
    disabled: Boolean = false,
): VoiceDictationButtonVisualState =
    when {
        state.phase == VoiceDictationV2Phase.Connecting -> VoiceDictationButtonVisualState.Starting
        state.phase == VoiceDictationV2Phase.Listening -> VoiceDictationButtonVisualState.Listening
        !disabled && state.isFinishing -> VoiceDictationButtonVisualState.Finishing
        else -> VoiceDictationButtonVisualState.Idle
    }

/**
 * Circular hover/press overlay specification for [ThreadVoiceDictationButton]: always [CircleShape]
 * across Idle, Starting, Listening, and Finishing so pressing never flashes a rounded square
 * (`#proj-mobile:#532`).
 */
internal data class VoiceDictationPressOverlaySpec(
    val shape: Shape,
    val diameter: Dp,
    val surface: RaftPressSurface,
    val hoverTier: RaftHoverTier,
)

/**
 * A circle of [diameter] centred in the element's box: the dictation button's press, clip and
 * focus outline when the disc it shows (28dp while active) is smaller than its touch box.
 */
internal class VoiceDictationPressDiscShape(private val diameter: Dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val d = minOf(with(density) { diameter.toPx() }, size.minDimension)
        val left = (size.width - d) / 2f
        val top = (size.height - d) / 2f
        return Outline.Rounded(RoundRect(left, top, left + d, top + d, CornerRadius(d / 2f)))
    }

    override fun equals(other: Any?): Boolean = other is VoiceDictationPressDiscShape && other.diameter == diameter

    override fun hashCode(): Int = diameter.hashCode()
}

/** Resolves the circular hover/press overlay for [visualState] inside a button of [buttonBoxSize]. */
internal fun resolveVoiceDictationPressOverlaySpec(
    visualState: VoiceDictationButtonVisualState,
    buttonBoxSize: Dp = VoiceDictationButtonTouchBoxSize,
): VoiceDictationPressOverlaySpec =
    when (visualState) {
        VoiceDictationButtonVisualState.Idle ->
            VoiceDictationPressOverlaySpec(
                shape = CircleShape,
                diameter = buttonBoxSize,
                surface = RaftPressSurface.Paper,
                hoverTier = RaftHoverTier.Medium,
            )
        VoiceDictationButtonVisualState.Starting,
        VoiceDictationButtonVisualState.Finishing ->
            VoiceDictationPressOverlaySpec(
                shape = CircleShape,
                diameter = VoiceDictationActiveCircleSize,
                surface = RaftPressSurface.Paper,
                hoverTier = RaftHoverTier.Medium,
            )
        VoiceDictationButtonVisualState.Listening ->
            VoiceDictationPressOverlaySpec(
                shape = CircleShape,
                diameter = VoiceDictationActiveCircleSize,
                surface = RaftPressSurface.Sticker,
                hoverTier = RaftHoverTier.None,
            )
    }

/**
 * Pure presentation composable for the single-button dual-mode composer dictation control:
 * - [VoiceDictationButtonVisualState.Idle]: quiet ghost Mic icon button (or greyed-out disabled
 *   Mic with reset-time tooltip/tap feedback when daily quota is exhausted, even after dismissing
 *   the banner).
 * - [VoiceDictationButtonVisualState.Starting] / [VoiceDictationButtonVisualState.Finishing]:
 *   Mic icon surrounded by a thin neutral spinner ring (static when reduced motion is enabled)
 *   with no recording fill and no volume halo; distinct accessibility/tooltip copy distinguishes
 *   "Starting microphone" from "Finishing dictation".
 * - [VoiceDictationButtonVisualState.Listening]: active Raft-yellow circle with audio-reactive
 *   halo (fixed ring under reduced motion).
 * - Dual-mode 350 ms gesture: short tap locks continuous listening (next tap stops); press & hold
 *   >= 350 ms shows a non-modal floating pill (`red dot + "Release to stop" + m:ss`) once truly
 *   listening and stops on release. Stopping stays non-blocking: typing, Send, and tapping the mic
 *   to immediately end finishing and start a new recording all remain available.
 */
@Composable
internal fun ThreadVoiceDictationButton(
    state: VoiceDictationV2State,
    enabled: Boolean,
    onStart: (deferStartMode: Boolean) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    isActiveNow: (() -> Boolean)? = null,
    timeContext: RaftTimeContext? = null,
    nowEpochMs: Long? = null,
    gestureModeOverride: VoiceDictationGestureMode? = null,
    elapsedMsOverride: Long? = null,
    reducedMotionOverride: Boolean? = null,
    pressedOverride: Boolean = false,
    onHoldEngaged: (() -> Unit)? = null,
    onSessionModeSettled: ((VoiceDictationSessionMode) -> Unit)? = null,
    onPrewarmInteraction: (() -> Unit)? = null,
) {
    val phase = state.phase
    val isConnecting = phase == VoiceDictationV2Phase.Connecting
    val isListening = phase == VoiceDictationV2Phase.Listening
    val isActive = isConnecting || isListening

    val effectiveTimeContext = currentRaftEffectiveDateTimeContext(timeContext)
    val effectiveNowMs = nowEpochMs ?: Clock.System.now().toEpochMilliseconds()
    val isQuotaExhausted = !isActive && state.isQuotaExhaustedAt(effectiveNowMs)
    val isDisabled = !isActive && (!enabled || isQuotaExhausted)

    val visualState = resolveVoiceDictationButtonVisualState(state = state, disabled = isDisabled)
    val isStarting = visualState == VoiceDictationButtonVisualState.Starting
    val isFinishing = visualState == VoiceDictationButtonVisualState.Finishing
    val showSpinnerRing = isStarting || isFinishing

    val startLabel = stringResource(Res.string.thread_voice_dictation_start)
    val stopLabel = stringResource(Res.string.thread_voice_dictation_stop)
    val startingLabel = stringResource(Res.string.thread_voice_dictation_connecting)
    val listeningLabel = stringResource(Res.string.thread_voice_dictation_listening)
    val finishingLabel = stringResource(Res.string.thread_voice_dictation_finishing)
    val releaseToStopLabel = stringResource(Res.string.thread_voice_dictation_release_to_stop)
    val exhaustedTooltip =
        if (isQuotaExhausted) {
            voiceDictationQuotaExhaustedTooltip(
                resetsAtIso = state.quotaExhaustedResetsAtIso ?: state.quota?.resetsAtIso,
                timeContext = effectiveTimeContext,
            )
        } else {
            null
        }

    val gestureScope = rememberCoroutineScope()
    val currentIsActive by rememberUpdatedState(isActive)
    val currentIsActiveNow by rememberUpdatedState(isActiveNow)
    val currentIsDisabled by rememberUpdatedState(isDisabled)
    val currentOnStart by rememberUpdatedState(onStart)
    val currentOnStop by rememberUpdatedState(onStop)
    val currentOnHoldEngaged by rememberUpdatedState(onHoldEngaged)
    val currentOnSessionModeSettled by rememberUpdatedState(onSessionModeSettled)
    val currentOnPrewarmInteraction by rememberUpdatedState(onPrewarmInteraction)
    var liveGestureMode by remember { mutableStateOf(VoiceDictationGestureMode.Idle) }
    // Dictation haptics (Artea 12-02, Kirby 12-02, #proj-mobile #467, foundations/haptics): threshold
    // on the frame the mic is confirmed live (Listening, the waveform shows), and again on the frame
    // recording stops when the controller keeps it; a failed start (mic permission, mic unavailable or
    // failing, quota) buzzes result(false).
    val haptics = rememberRaftHaptics()
    val dictationHaptics =
        remember(haptics) {
            ThreadVoiceDictationHaptics(
                haptics,
                initialError = state.error,
                initialKeptRecordings = state.keptRecordings,
                initialActive = isActive,
            )
        }
    val gesture =
        remember(gestureScope) {
            var gestureRef: VoiceDictationButtonGesture? = null
            VoiceDictationButtonGesture(
                scope = gestureScope,
                isActive = { currentIsActiveNow?.invoke() ?: currentIsActive },
                onStart = {
                    val deferStartMode = gestureRef?.mode == VoiceDictationGestureMode.PendingHold
                    currentOnStart(deferStartMode)
                },
                onStop = { currentOnStop() },
                onModeChange = { nextMode ->
                    liveGestureMode = nextMode
                    when (nextMode) {
                        VoiceDictationGestureMode.Holding -> {
                            currentOnSessionModeSettled?.invoke(VoiceDictationSessionMode.Hold)
                            currentOnHoldEngaged?.invoke()
                        }
                        VoiceDictationGestureMode.Locked -> {
                            currentOnSessionModeSettled?.invoke(VoiceDictationSessionMode.Tap)
                        }
                        else -> Unit
                    }
                },
            ).also { gestureRef = it }
        }

    LaunchedEffect(gesture, isActive) {
        if (!isActive) {
            gesture.syncSessionInactive()
        }
    }
    // On the frame the UI settles: the waveform appearing or stopping, or the error banner.
    SideEffect {
        dictationHaptics.update(phase = state.phase, keptRecordings = state.keptRecordings)
        dictationHaptics.errorShown(state.error)
    }
    DisposableEffect(gesture) {
        onDispose { gesture.dispose() }
    }

    val effectiveGestureMode = gestureModeOverride ?: liveGestureMode
    val isHolding = isListening && effectiveGestureMode == VoiceDictationGestureMode.Holding

    var sessionStartMark by remember { mutableStateOf<TimeMark?>(null) }
    var liveElapsedMs by remember { mutableStateOf(0L) }
    LaunchedEffect(isListening) {
        if (isListening) {
            sessionStartMark = TimeSource.Monotonic.markNow()
            liveElapsedMs = 0L
        } else {
            sessionStartMark = null
            liveElapsedMs = 0L
        }
    }
    LaunchedEffect(isListening, isHolding, elapsedMsOverride) {
        if (!isListening || !isHolding || elapsedMsOverride != null) return@LaunchedEffect
        val startMark = sessionStartMark ?: TimeSource.Monotonic.markNow().also { sessionStartMark = it }
        while (true) {
            liveElapsedMs = startMark.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
            delay(VOICE_DICTATION_HOLD_CLOCK_TICK_MS)
        }
    }
    val effectiveElapsedMs = elapsedMsOverride ?: liveElapsedMs

    val reducedMotion = reducedMotionOverride ?: rememberRaftReducedMotion()
    val targetLevel = if (isListening) state.audioLevel else 0f
    val targetScale = voiceDictationHaloScale(audioLevel = targetLevel, reducedMotion = reducedMotion)
    val targetAlpha = voiceDictationHaloAlpha(audioLevel = targetLevel, reducedMotion = reducedMotion)
    // Match web `duration-100 ease-linear` so continuous 100 ms mic level ticks interpolate smoothly
    // instead of stalling at the start/end of every frame with FastOutSlowInEasing.
    val haloAnimSpec =
        if (reducedMotion) {
            snap<Float>()
        } else {
            tween(durationMillis = 100, easing = LinearEasing)
        }
    val animatedHaloScale =
        animateFloatAsState(
            targetValue = targetScale,
            animationSpec = haloAnimSpec,
        )
    val animatedHaloAlpha =
        animateFloatAsState(
            targetValue = targetAlpha,
            animationSpec = haloAnimSpec,
        )

    val phaseStateDescription =
        when {
            isHolding -> releaseToStopLabel
            isStarting -> startingLabel
            isListening -> listeningLabel
            isFinishing -> finishingLabel
            exhaustedTooltip != null -> exhaustedTooltip
            else -> null
        }

    val buttonLabel = if (isActive) stopLabel else startLabel
    val tooltipText =
        when {
            isStarting -> startingLabel
            isListening -> stopLabel
            isFinishing -> finishingLabel
            exhaustedTooltip != null -> exhaustedTooltip
            else -> startLabel
        }

    // Keep one persistent pointerInput + RaftTooltip tree across Idle -> PendingHold -> Holding ->
    // Locked -> Idle so touch capture is never cancelled when transitioning into hold-to-talk at 350 ms.
    val pointerGestureModifier =
        Modifier.pointerInput(gesture) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (currentIsDisabled) return@awaitEachGesture
                if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) {
                    return@awaitEachGesture
                }
                val pointerId = down.id.value
                if (!gesture.handlePointerDown(pointerId = pointerId, isPrimary = true)) {
                    return@awaitEachGesture
                }
                var endedNormally = false
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if (change.changedToUp()) {
                                gesture.handlePointerUp(pointerId = pointerId)
                                endedNormally = true
                            }
                            break
                        }
                    }
                } finally {
                    if (!endedNormally) {
                        gesture.handlePointerCancel(pointerId = pointerId)
                    }
                }
            }
        }

    val hoverPrewarmModifier =
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Enter && !currentIsDisabled && !currentIsActive) {
                        currentOnPrewarmInteraction?.invoke()
                    }
                }
            }
        }

    val buttonBoxSize = RaftTheme.controls.rowHeight ?: VoiceDictationButtonTouchBoxSize
    val pressOverlaySpec =
        resolveVoiceDictationPressOverlaySpec(
            visualState = visualState,
            buttonBoxSize = buttonBoxSize,
        )
    val pressShape =
        remember(pressOverlaySpec.diameter) { VoiceDictationPressDiscShape(pressOverlaySpec.diameter) }
    val micInk =
        when {
            isListening -> RaftUiPalette.stickerInk
            isDisabled -> RaftTheme.colors.foregroundDisabled
            else -> RaftTheme.colors.foregroundMuted
        }

    RaftTooltip(
        text = tooltipText,
        modifier = modifier,
        openOnLongPress = isQuotaExhausted,
        openOnTap = isQuotaExhausted,
    ) {
        Box(
            contentAlignment = Alignment.Center,
        ) {
            if (isListening) {
                // Draw directly via Canvas (no graphicsLayer offscreen compositing layer) so the
                // expanding 32–44 dp translucent halo never clips to the 28 dp disc bounds.
                Canvas(
                    modifier =
                        Modifier
                            .size(VoiceDictationActiveCircleSize)
                            .testTag(ThreadVoiceDictationHaloTestTag),
                ) {
                    val radius = (VoiceDictationActiveCircleSize.toPx() / 2f) * animatedHaloScale.value
                    drawCircle(
                        color = RaftUiPalette.selected.copy(alpha = animatedHaloAlpha.value),
                        radius = radius,
                        center = center,
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .size(pressOverlaySpec.diameter)
                            .background(RaftUiPalette.selected, CircleShape),
                )
            } else {
                if (showSpinnerRing) {
                    ThreadVoiceDictationSpinnerRing(reducedMotion = reducedMotion)
                }
            }
            Box(
                modifier =
                    Modifier
                        .size(buttonBoxSize)
                        .testTag(ThreadVoiceDictationButtonTestTag)
                        .then(hoverPrewarmModifier)
                        .then(pointerGestureModifier)
                        .onFocusChanged { focusState ->
                            if (focusState.isFocused && !currentIsDisabled && !currentIsActive) {
                                currentOnPrewarmInteraction?.invoke()
                            }
                        }
                        .semantics(mergeDescendants = true) {
                            contentDescription = buttonLabel
                            if (phaseStateDescription != null) {
                                stateDescription = phaseStateDescription
                            }
                        }
                        // The press, hover, clip and focus ring follow the disc the button shows
                        // (the whole touch box at rest, the 28dp circle while active), never a
                        // square (#proj-mobile:#532).
                        .raftClickable(
                            onClick = {
                                if (!isDisabled) {
                                    gesture.handleClick()
                                }
                            },
                            enabled = !isDisabled,
                            shape = pressShape,
                            tier = pressOverlaySpec.hoverTier,
                            surface = pressOverlaySpec.surface,
                            pressing = pressedOverride,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                RaftSlotIcon(
                    name = RaftLucideIconName.Mic,
                    size = VoiceDictationMicIconSize,
                    color = micInk,
                )
            }

            if (isHolding) {
                ThreadVoiceDictationHoldPill(
                    label = releaseToStopLabel,
                    elapsedMs = effectiveElapsedMs,
                )
            }
        }
    }
}

/**
 * Thin neutral spinner ring drawn around the composer Mic icon during [VoiceDictationButtonVisualState.Starting]
 * and [VoiceDictationButtonVisualState.Finishing] (`#proj-mobile:#532`). Renders static (no rotation)
 * whenever reduced motion or still-frame capture is active.
 */
@Composable
private fun ThreadVoiceDictationSpinnerRing(
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val holdStill = reducedMotion || LocalRaftSpinnerStillStep.current != null || LocalInspectionMode.current
    val rotationState =
        if (!holdStill) {
            rememberInfiniteTransition(label = "voice-dictation-spinner-ring").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec =
                    infiniteRepeatable(
                        animation = tween(durationMillis = RaftSpinnerCycleMillis, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart,
                    ),
                label = "voice-dictation-spinner-angle",
            )
        } else {
            null
        }
    val ringInk = RaftTheme.colors.foregroundMuted
    val trackColor = RaftTheme.colors.lineHairline
    Canvas(
        modifier =
            modifier
                .size(VoiceDictationActiveCircleSize)
                .testTag(ThreadVoiceDictationSpinnerRingTestTag)
                .semantics { voiceDictationSpinnerRingAnimated = !holdStill },
    ) {
        val strokePx = RaftStroke.Control.toPx()
        // Match web SVG viewBox="0 0 28 28" r=12.75 strokeWidth=1.5 (25.5 dp centerline diameter inside 28 dp box).
        val diameter = (minOf(size.width, size.height) - strokePx - 1.dp.toPx()).coerceAtLeast(0f)
        if (diameter <= 0f) return@Canvas
        val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
        val arcSize = Size(diameter, diameter)
        val strokeStyle = Stroke(width = strokePx, cap = StrokeCap.Round)
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = strokeStyle,
        )
        val startAngle = VOICE_DICTATION_SPINNER_START_ANGLE_DEGREES + (rotationState?.value ?: 0f)
        drawArc(
            color = ringInk,
            startAngle = startAngle,
            sweepAngle = VOICE_DICTATION_SPINNER_ARC_SWEEP_DEGREES,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = strokeStyle,
        )
    }
}

/**
 * Non-modal floating pill anchored above the Mic button strictly during press-and-hold (`Holding`).
 * Uses `focusable = false` so it never steals composer focus or touch release events.
 */
@Composable
private fun ThreadVoiceDictationHoldPill(
    label: String,
    elapsedMs: Long,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { VoiceDictationHoldPillAnchorGap.roundToPx() }
    val edgePx = with(density) { VoiceDictationHoldPillEdgeMargin.roundToPx() }
    val positionProvider =
        remember(gapPx, edgePx) {
            ThreadVoiceDictationHoldPillPositionProvider(gapPx = gapPx, edgePx = edgePx)
        }
    val colors = RaftTheme.colors
    val elevation = if (RaftTheme.isDark) 8.dp else 4.dp

    Popup(
        popupPositionProvider = positionProvider,
        properties =
            PopupProperties(
                focusable = false,
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
            ),
    ) {
        Row(
            modifier =
                Modifier
                    .testTag(ThreadVoiceDictationHoldPillTestTag)
                    .shadow(elevation = elevation, shape = CircleShape)
                    .background(colors.layerPopover, CircleShape)
                    .border(RaftStroke.Hairline, colors.lineSeam, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(VoiceDictationHoldDotSize)
                        .background(RaftUiPalette.danger, CircleShape),
            )
            RaftText(
                text = label,
                style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
                maxLines = 1,
                softWrap = false,
            )
            RaftText(
                text = formatVoiceDictationClock(elapsedMs),
                style =
                    RaftTheme.typography.caption.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                color = colors.foreground,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** Places the hold pill above and end-aligned with the Mic button, clamped within window bounds. */
private class ThreadVoiceDictationHoldPillPositionProvider(
    private val gapPx: Int,
    private val edgePx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val preferredX =
            if (layoutDirection == LayoutDirection.Ltr) {
                anchorBounds.right - popupContentSize.width
            } else {
                anchorBounds.left
            }
        val maxX = (windowSize.width - popupContentSize.width - edgePx).coerceAtLeast(edgePx)
        val x = preferredX.coerceIn(edgePx, maxX)
        val aboveY = anchorBounds.top - popupContentSize.height - gapPx
        val y =
            if (aboveY >= edgePx) {
                aboveY
            } else {
                (anchorBounds.bottom + gapPx).coerceAtMost(
                    (windowSize.height - popupContentSize.height - edgePx).coerceAtLeast(edgePx),
                )
            }
        return IntOffset(x = x, y = y)
    }
}

@Composable
private fun voiceDictationErrorMessage(
    error: VoiceDictationV2Error,
    quota: VoiceDictationV2Quota?,
    timeContext: RaftTimeContext,
): String =
    when (error) {
        VoiceDictationV2Error.PermissionDenied ->
            stringResource(Res.string.thread_voice_dictation_error_mic_permission)

        VoiceDictationV2Error.DeviceUnavailable ->
            stringResource(Res.string.thread_voice_dictation_error_mic_none)

        VoiceDictationV2Error.MicrophoneSilent ->
            stringResource(Res.string.thread_voice_dictation_error_mic_silent)

        is VoiceDictationV2Error.AudioCaptureFailed ->
            stringResource(Res.string.thread_voice_dictation_error_failed)

        is VoiceDictationV2Error.PermitRefused -> {
            val failure = error.failure
            when (failure) {
                is VoiceDictationV2PermitFailure.Disabled ->
                    stringResource(Res.string.thread_voice_dictation_error_disabled)

                is VoiceDictationV2PermitFailure.QuotaExceeded ->
                    voiceDictationQuotaExceededMessage(
                        resetsAtIso = failure.resetsAtIso ?: quota?.resetsAtIso,
                        timeContext = timeContext,
                    )

                is VoiceDictationV2PermitFailure.RateLimited -> {
                    val seconds = failure.retryAfterSeconds
                    if (seconds != null && seconds > 0) {
                        stringResource(Res.string.thread_voice_dictation_error_rate_limited, seconds)
                    } else {
                        stringResource(Res.string.thread_voice_dictation_error_rate_limited_no_seconds)
                    }
                }

                is VoiceDictationV2PermitFailure.Unavailable ->
                    stringResource(Res.string.thread_voice_dictation_error_unavailable)

                is VoiceDictationV2PermitFailure.Failed ->
                    if (failure.isNetworkFailure()) {
                        stringResource(Res.string.thread_voice_dictation_error_network)
                    } else {
                        stringResource(Res.string.thread_voice_dictation_error_failed)
                    }

                is VoiceDictationV2PermitFailure.InvalidRequest ->
                    stringResource(Res.string.thread_voice_dictation_error_failed)
            }
        }

        is VoiceDictationV2Error.StreamError -> {
            val code = error.code
            when (code) {
                VoiceDictationV2ErrorCode.SessionLimitReached ->
                    stringResource(Res.string.thread_voice_dictation_error_session_limit)

                VoiceDictationV2ErrorCode.QuotaExceeded ->
                    voiceDictationQuotaExceededMessage(
                        resetsAtIso = quota?.resetsAtIso,
                        timeContext = timeContext,
                    )

                VoiceDictationV2ErrorCode.Busy ->
                    stringResource(Res.string.thread_voice_dictation_error_busy)

                VoiceDictationV2ErrorCode.Unavailable ->
                    stringResource(Res.string.thread_voice_dictation_error_unavailable)

                VoiceDictationV2ErrorCode.InvalidPermit,
                VoiceDictationV2ErrorCode.ProtocolError,
                VoiceDictationV2ErrorCode.ResumeRefused,
                is VoiceDictationV2ErrorCode.Unknown ->
                    stringResource(Res.string.thread_voice_dictation_error_failed)
            }
        }

        is VoiceDictationV2Error.ConnectionLost ->
            if (error.isNetworkFailure) {
                stringResource(Res.string.thread_voice_dictation_error_network)
            } else {
                stringResource(Res.string.thread_voice_dictation_error_connection_lost)
            }
    }

@Composable
private fun voiceDictationDurationWarningMessage(
    warning: VoiceDictationDurationWarning,
): String {
    val seconds = warning.remainingSeconds.coerceAtLeast(1)
    return when (warning.capReason) {
        VoiceDictationDurationCapReason.Quota ->
            if (seconds == 1) {
                stringResource(Res.string.thread_voice_dictation_duration_countdown_quota_one, seconds)
            } else {
                stringResource(Res.string.thread_voice_dictation_duration_countdown_quota_other, seconds)
            }
        VoiceDictationDurationCapReason.SessionLimit ->
            if (seconds == 1) {
                stringResource(Res.string.thread_voice_dictation_duration_countdown_session_one, seconds)
            } else {
                stringResource(Res.string.thread_voice_dictation_duration_countdown_session_other, seconds)
            }
    }
}

@Composable
private fun voiceDictationQuotaExceededMessage(
    resetsAtIso: String?,
    timeContext: RaftTimeContext,
): String {
    val reset = formatVoiceDictationResetTime(resetsAtIso = resetsAtIso, timeContext = timeContext)
    return when {
        reset == null ->
            stringResource(Res.string.thread_voice_dictation_error_quota_exceeded_no_reset)
        reset.isTomorrow ->
            stringResource(Res.string.thread_voice_dictation_error_quota_exceeded_tomorrow, reset.clockText)
        else ->
            stringResource(Res.string.thread_voice_dictation_error_quota_exceeded, reset.clockText)
    }
}

@Composable
private fun voiceDictationQuotaExhaustedTooltip(
    resetsAtIso: String?,
    timeContext: RaftTimeContext,
): String {
    val reset = formatVoiceDictationResetTime(resetsAtIso = resetsAtIso, timeContext = timeContext)
    return when {
        reset == null ->
            stringResource(Res.string.thread_voice_dictation_quota_exhausted_tooltip_no_reset)
        reset.isTomorrow ->
            stringResource(Res.string.thread_voice_dictation_quota_exhausted_tooltip_tomorrow, reset.clockText)
        else ->
            stringResource(Res.string.thread_voice_dictation_quota_exhausted_tooltip, reset.clockText)
    }
}

@Composable
private fun voiceDictationLowQuotaMessage(
    quota: VoiceDictationV2Quota,
    timeContext: RaftTimeContext,
): String {
    val minutes = voiceDictationLowQuotaRemainingMinutes(quota.remainingSeconds)
    val reset = formatVoiceDictationResetTime(resetsAtIso = quota.resetsAtIso, timeContext = timeContext)
    if (minutes == null) {
        return when {
            reset == null ->
                stringResource(Res.string.thread_voice_dictation_low_quota_under_minute_no_reset)
            reset.isTomorrow ->
                stringResource(Res.string.thread_voice_dictation_low_quota_under_minute_tomorrow, reset.clockText)
            else ->
                stringResource(Res.string.thread_voice_dictation_low_quota_under_minute, reset.clockText)
        }
    }
    val one = minutes == 1
    return when {
        reset == null ->
            stringResource(
                if (one) {
                    Res.string.thread_voice_dictation_low_quota_no_reset_one
                } else {
                    Res.string.thread_voice_dictation_low_quota_no_reset_other
                },
                minutes,
            )
        reset.isTomorrow ->
            stringResource(
                if (one) {
                    Res.string.thread_voice_dictation_low_quota_tomorrow_one
                } else {
                    Res.string.thread_voice_dictation_low_quota_tomorrow_other
                },
                minutes,
                reset.clockText,
            )
        else ->
            stringResource(
                if (one) {
                    Res.string.thread_voice_dictation_low_quota_one
                } else {
                    Res.string.thread_voice_dictation_low_quota_other
                },
                minutes,
                reset.clockText,
            )
    }
}
