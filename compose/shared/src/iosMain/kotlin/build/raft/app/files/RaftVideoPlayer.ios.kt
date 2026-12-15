package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.viewinterop.UIKitViewController
import build.raft.app.compat.ui.PlayState
import build.raft.app.compat.ui.VideoPlayControl
import build.raft.app.components.RaftSlotIcon
import build.raft.app.resources.*
import build.raft.designsystem.tokens.RaftUiPalette
import kotlin.math.roundToLong
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCAction
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionModeDefault
import platform.AVFoundation.*
import platform.AVKit.AVPlayerViewController
import platform.AVKit.AVPlayerViewControllerDelegateProtocol
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSLog
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSSelectorFromString
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.UIKit.NSLayoutConstraint
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIColor
import platform.UIKit.UIControl
import platform.UIKit.UIFont
import platform.UIKit.UIFontWeightSemibold
import platform.UIKit.UIGestureRecognizer
import platform.UIKit.UIGestureRecognizerDelegateProtocol
import platform.UIKit.UIGestureRecognizerStateBegan
import platform.UIKit.UIGestureRecognizerStateCancelled
import platform.UIKit.UIGestureRecognizerStateEnded
import platform.UIKit.UIGestureRecognizerStateFailed
import platform.UIKit.UIImage
import platform.UIKit.UIImageView
import platform.UIKit.UILabel
import platform.UIKit.UILayoutConstraintAxisHorizontal
import platform.UIKit.UILongPressGestureRecognizer
import platform.UIKit.UIStackView
import platform.UIKit.UIStackViewAlignmentCenter
import platform.UIKit.UITouch
import platform.UIKit.UITransitionContextToViewControllerKey
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.UIViewControllerTransitionCoordinatorProtocol
import platform.darwin.NSObject
import platform.darwin.NSObjectProtocol

internal const val RAFT_IOS_INLINE_FORWARD_BUFFER_SECONDS = 5.0
internal const val RAFT_IOS_PREVIEW_FORWARD_BUFFER_SECONDS = 15.0

internal fun raftIosVideoPreferredForwardBufferSeconds(
    role: RaftMediaPlayerRole,
    audioOnly: Boolean,
): Double =
    if (role == RaftMediaPlayerRole.FilePreview) {
        RAFT_IOS_PREVIEW_FORWARD_BUFFER_SECONDS
    } else {
        RAFT_IOS_INLINE_FORWARD_BUFFER_SECONDS
    }

internal fun raftIosVideoSourceUrl(src: String): NSURL? {
    val trimmed = src.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("/")) return NSURL.fileURLWithPath(trimmed)
    NSURL.URLWithString(trimmed)?.let { return it }
    if (trimmed.startsWith("file://", ignoreCase = true)) {
        val rawPath = trimmed.substring("file://".length)
        if (rawPath.startsWith("/")) return NSURL.fileURLWithPath(rawPath)
    }
    return null
}

private class RaftIosCompositionActiveFlag(var active: Boolean = true)

/**
 * The badge texts last resolved, with the UI language they are in. Read and written on the main
 * thread only (composition and its effects).
 */
private var raftIosResolvedSpeedBadgeTexts: Pair<String, Map<Float, String>>? = null

/**
 * The long-press pill text for every pickable speed, in the app language.
 *
 * Resolved off the main thread, not with [stringResource]: the formatted lookup has no resolved
 * string cache, so every first composition of a player ran `runBlocking { getString(...) }` on the
 * main thread four times. In shared iosTest (no compose-resources catalog in the test binary, and
 * composition nested in the UI test harness's own `runBlocking`) that failing lookup never returned
 * and hung the suite. Until the texts arrive (the first player in a language only; later ones read
 * the cache), or if the catalog cannot be read, the pill shows the bare
 * speed label, as [raftVideoSpeedBadgeText] does for an unknown rate; nobody can long-press a
 * player in the few milliseconds that takes.
 */
@Composable
private fun raftIosSpeedBadgeTexts(): Map<Float, String> {
    val localeTag = rememberRaftUiLocaleTag()
    val cached = raftIosResolvedSpeedBadgeTexts?.takeIf { it.first == localeTag }?.second
    val texts by produceState(initialValue = cached ?: emptyMap(), localeTag) {
        value = raftIosResolvedSpeedBadgeTexts?.takeIf { it.first == localeTag }?.second
            ?: withContext(Dispatchers.IO) {
                try {
                    RaftVideoPlaybackSpeedOptions.associateWith { rate ->
                        Res.string.video_player_long_press_speed_badge.format(raftVideoSpeedLabel(rate)).resolve()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A catalog that cannot be read (no compose-resources in the iosTest binary)
                    // must not take the player down: keep the bare speed labels.
                    NSLog("[RaftMedia] speed badge texts unavailable: ${e::class.simpleName}")
                    null
                }
            }?.also { raftIosResolvedSpeedBadgeTexts = localeTag to it }
            ?: emptyMap()
    }
    return cached ?: texts
}

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun RaftPlatformVideoPlayer(
    source: String,
    playControl: VideoPlayControl,
    seekRequestId: Int?,
    seekTimeMs: Int,
    muted: Boolean,
    rate: Float,
    onPlayStateChanged: (PlayState) -> Unit,
    onPlayTimeChanged: (currentMs: Int, totalMs: Int) -> Unit,
    onFirstFrame: () -> Unit,
    modifier: Modifier,
) {
    val stateCallback by rememberUpdatedState(onPlayStateChanged)
    val timeCallback by rememberUpdatedState(onPlayTimeChanged)
    val firstFrameCallback by rememberUpdatedState(onFirstFrame)
    val role = LocalRaftVideoPlayerRole.current
    val audioOnly = LocalRaftVideoPlayerAudioOnly.current || role == RaftMediaPlayerRole.InlineAudio
    val vlcFactory = RaftIosVlcVideoHost.factory
    if (LocalRaftVideoPlaybackEngine.current == RaftVideoPlaybackEngine.Vlc && vlcFactory != null) {
        RaftIosVlcVideoSurface(
            factory = vlcFactory,
            source = source,
            role = role,
            audioOnly = audioOnly,
            playControl = playControl,
            seekRequestId = seekRequestId,
            seekTimeMs = seekTimeMs,
            muted = muted,
            rate = rate,
            onPlayStateChanged = { stateCallback(it) },
            onPlayTimeChanged = { current, total -> timeCallback(current, total) },
            onFirstFrame = { firstFrameCallback() },
            modifier = modifier,
        )
    } else {
        key(source) {
            val shouldPrepareOnAttach = raftMediaPlayerShouldPrepareOnAttach(role, audioOnly)
            val compositionActive = remember { RaftIosCompositionActiveFlag(true) }
            DisposableEffect(compositionActive) { onDispose { compositionActive.active = false } }

            var lastConsumedSeekRequestId by remember { mutableStateOf<Int?>(null) }
            val hasUnconsumedSeek = seekRequestId != null && seekRequestId != lastConsumedSeekRequestId
            var dormant by remember {
                mutableStateOf(!shouldPrepareOnAttach && playControl != VideoPlayControl.PLAY && !hasUnconsumedSeek)
            }
            var sessionNonce by remember { mutableIntStateOf(0) }
            var savedPositionMs by remember { mutableLongStateOf(0L) }
            var wakeIntoPlay by remember { mutableStateOf(false) }
            val speedMemory = remember { RaftVideoSpeedMemory() }
            val speedBadgeTexts by rememberUpdatedState(raftIosSpeedBadgeTexts())

            LaunchedEffect(playControl, seekRequestId) {
                if (playControl != VideoPlayControl.PREPLAY) {
                    wakeIntoPlay = false
                }
                val pendingSeek = seekRequestId != null && seekRequestId != lastConsumedSeekRequestId
                if (dormant && (playControl == VideoPlayControl.PLAY || pendingSeek)) {
                    sessionNonce += 1
                    dormant = false
                }
            }

            if (dormant) {
                if (audioOnly) {
                    Box(modifier = modifier)
                } else {
                    RaftIosDormantVideoPlaceholder(
                        onPlay = {
                            wakeIntoPlay = true
                            sessionNonce += 1
                            dormant = false
                        },
                        modifier = modifier,
                    )
                }
            } else {
                val effectivePlayControl = if (wakeIntoPlay) VideoPlayControl.PLAY else playControl
                val initialPlaying = effectivePlayControl == VideoPlayControl.PLAY
                key(sessionNonce) {
                    val controller =
                        remember {
                            speedMemory.resetHostRate()
                            RaftIosVideoController(
                                src = source,
                                role = role,
                                audioOnly = audioOnly,
                                initialPlaying = initialPlaying,
                                initialSeekMs = savedPositionMs,
                                speedMemory = speedMemory,
                                speedBadgeText = { rate -> raftVideoSpeedBadgeText(speedBadgeTexts, rate) },
                                onState = { stateCallback(it) },
                                onTime = { current, total -> timeCallback(current, total) },
                                onFirstFrame = { firstFrameCallback() },
                                onDormantEvicted = { positionMs, preserveTerminalState, isError ->
                                    if (!compositionActive.active) return@RaftIosVideoController
                                    savedPositionMs = positionMs
                                    wakeIntoPlay = false
                                    dormant = true
                                    if (!audioOnly && !isError) firstFrameCallback()
                                    if (!preserveTerminalState) stateCallback(PlayState.PAUSED)
                                },
                            )
                        }
                    LaunchedEffect(controller) {
                        // Mirrors the 0.5s AVPlayer periodic time observer of the Kuikly handler; stops
                        // immediately once released, evicted to dormant, or unmounted off-page/off-screen.
                        while (isActive && !controller.isReleased) {
                            controller.tick()
                            delay(RAFT_IOS_VIDEO_TICK_MS)
                        }
                    }
                    UIKitViewController(
                        factory = { controller.viewController },
                        modifier = modifier,
                        update = {
                            controller.setMuted(muted)
                            controller.setRate(rate)
                            val pauseOrStop =
                                effectivePlayControl == VideoPlayControl.PAUSE ||
                                    effectivePlayControl == VideoPlayControl.STOP
                            if (pauseOrStop) {
                                controller.applyPlayControl(effectivePlayControl)
                            }
                            if (seekRequestId != null && seekRequestId != lastConsumedSeekRequestId) {
                                if (controller.applySeekRequest(seekRequestId, seekTimeMs.toLong())) {
                                    lastConsumedSeekRequestId = seekRequestId
                                }
                            }
                            if (!pauseOrStop) {
                                controller.applyPlayControl(effectivePlayControl)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RaftIosDormantVideoPlaceholder(
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val playLabel = stringResource(Res.string.common_play)
    Box(
        modifier =
            modifier
                .background(RaftUiPalette.black)
                .clickable(role = Role.Button, onClick = onPlay)
                .semantics { contentDescription = playLabel },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(RaftUiPalette.white.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            RaftSlotIcon(
                name = RaftLucideIconName.Play,
                size = 22.dp,
                color = RaftUiPalette.white,
            )
        }
    }
}

private const val RAFT_IOS_VIDEO_TICK_MS = 500L

@OptIn(ExperimentalForeignApi::class)
private class RaftIosAvPlayerFullscreenDelegate(
    private val onFullscreenChanged: (Boolean) -> Unit,
    private val onFullscreenPresented: (UIViewController?) -> Unit,
) : NSObject(), AVPlayerViewControllerDelegateProtocol {
    @ObjCSignatureOverride
    override fun playerViewController(
        playerViewController: AVPlayerViewController,
        willBeginFullScreenPresentationWithAnimationCoordinator: UIViewControllerTransitionCoordinatorProtocol,
    ) {
        onFullscreenChanged(true)
        willBeginFullScreenPresentationWithAnimationCoordinator.animateAlongsideTransition(
            animation = null,
            completion = { context ->
                if (context?.isCancelled() == true) {
                    onFullscreenChanged(false)
                } else {
                    onFullscreenPresented(
                        context?.viewControllerForKey(UITransitionContextToViewControllerKey)
                            ?: playerViewController.presentedViewController,
                    )
                }
            },
        )
    }

    @ObjCSignatureOverride
    override fun playerViewController(
        playerViewController: AVPlayerViewController,
        willEndFullScreenPresentationWithAnimationCoordinator: UIViewControllerTransitionCoordinatorProtocol,
    ) {
        willEndFullScreenPresentationWithAnimationCoordinator.animateAlongsideTransition(
            animation = null,
            completion = { context ->
                if (context?.isCancelled() != true) {
                    onFullscreenChanged(false)
                }
            },
        )
    }
}

/**
 * AVPlayer in an embedded AVPlayerViewController (system controller: play/pause, scrubbing, +-15s,
 * fullscreen), ported from the Kuikly-era `SlockKRVideoViewHandler.m` (task #11). Bounded by
 * [RaftProcessMediaPlayerBudget] with capped [AVPlayerItem.preferredForwardBufferDuration],
 * fullscreen deferral across landscape rotation, `RememberObserver` abandoned-composition cleanup,
 * and background release for inline cards so video-heavy threads never exhaust hardware pipelines.
 */
@OptIn(ExperimentalForeignApi::class)
private class RaftIosVideoController(
    src: String,
    private val role: RaftMediaPlayerRole,
    private val audioOnly: Boolean,
    initialPlaying: Boolean,
    initialSeekMs: Long,
    private val speedMemory: RaftVideoSpeedMemory,
    private val speedBadgeText: (Float) -> String,
    private val onState: (PlayState) -> Unit,
    private val onTime: (Int, Int) -> Unit,
    private val onFirstFrame: () -> Unit,
    private val onDormantEvicted: (positionMs: Long, preserveTerminalState: Boolean, isError: Boolean) -> Unit,
    private val budget: RaftMediaPlayerBudget = RaftProcessMediaPlayerBudget,
    private val playbackCoordinator: RaftActiveMediaPlaybackCoordinator = RaftProcessActiveMediaPlaybackCoordinator,
) : RememberObserver {
    private val budgetToken: Long
    private val playbackToken: Long = playbackCoordinator.newToken()
    private val item: AVPlayerItem?
    private val player: AVPlayer
    private val fullscreenDelegate: RaftIosAvPlayerFullscreenDelegate
    val viewController: AVPlayerViewController
    private val observers = mutableListOf<NSObjectProtocol>()
    private var released = false
    private var fullscreen = false
    private var releaseDeferred = false
    private var firstFrameReported = false
    private var readyReported = false
    private var ended = false
    private var lastReportedState: PlayState? = null
    private var appliedPlayControl: VideoPlayControl? = null
    private var appliedSeekRequestId: Int? = null
    private var preferredRate: Float = speedMemory.pickedRate ?: 1f
    private var lastKnownPositionMs: Long = initialSeekMs.coerceAtLeast(0L)
    private var pendingSeekMs: Long? = null
    private var pendingPlayAfterSeek: Boolean = false
    private val systemSpeedMenu: Boolean = raftIosOsMajorVersionForVideo() >= 16L
    private var lastSeenDefaultRate: Float = 0f
    private var longPressHandler: RaftIosVideoLongPressHandler? = null
    private var longPressRecognizer: UILongPressGestureRecognizer? = null
    private var fullscreenLongPressHandler: RaftIosVideoLongPressHandler? = null
    private var fullscreenLongPressRecognizer: UILongPressGestureRecognizer? = null
    private var speedBadge: UIView? = null
    private var speedBadgeLabel: UILabel? = null
    private val holdSpeed = RaftVideoHoldSpeed()

    val isReleased: Boolean
        get() = released

    init {
        // Acquire a concurrency slot BEFORE allocating AVPlayerItem/AVPlayer so any LRU victim
        // releases its decode pipeline first.
        budgetToken =
            budget.register(
                role = role,
                playing = initialPlaying,
                fullscreen = false,
                onEvict = { scheduleEvictToDormant(unregisterFromBudget = false) },
            )
        val builtDelegate = RaftIosAvPlayerFullscreenDelegate(::onFullscreenChanged, ::onFullscreenPresented)
        val builtItem: AVPlayerItem?
        val builtPlayer: AVPlayer
        val builtViewController: AVPlayerViewController
        try {
            builtItem =
                raftIosVideoSourceUrl(src)?.let { url ->
                    AVPlayerItem(uRL = url).also { playerItem ->
                        if (!url.scheme.equals("file", ignoreCase = true)) {
                            playerItem.preferredForwardBufferDuration =
                                raftIosVideoPreferredForwardBufferSeconds(role = role, audioOnly = audioOnly)
                            playerItem.canUseNetworkResourcesForLiveStreamingWhilePaused = false
                        }
                    }
                }
            builtPlayer = AVPlayer(playerItem = builtItem)
            builtViewController =
                AVPlayerViewController().also { controller ->
                    controller.player = builtPlayer
                    controller.delegate = builtDelegate
                    controller.showsPlaybackControls = true
                    controller.videoGravity = AVLayerVideoGravityResizeAspect
                    controller.view.backgroundColor = UIColor.blackColor
                }
        } catch (throwable: Throwable) {
            budget.unregister(budgetToken)
            throw throwable
        }
        fullscreenDelegate = builtDelegate
        item = builtItem
        player = builtPlayer
        viewController = builtViewController

        // Speed menu (iOS 16+): AVPlayerViewController's own playback speed menu, inline and full
        // screen, offering the same speeds as Android (0.5x to 3x), set up by the iOS app
        // ([RaftIosAvPlayerSpeedMenuHost]). It sets the player's defaultRate, which play() and tick()
        // follow so the pick holds for this card's playback.
        if (systemSpeedMenu) {
            RaftIosAvPlayerSpeedMenuHost.menu?.install(
                controller = viewController,
                rates = RaftVideoPlaybackSpeedOptions,
                labels = RaftVideoPlaybackSpeedOptions.map { raftVideoSpeedLabel(it) },
            )
            player.defaultRate = preferredRate
            lastSeenDefaultRate = preferredRate
        }
        if (!audioOnly) {
            installLongPressSpeed(viewController.view, inFullscreen = false).let { (handler, recognizer) ->
                longPressHandler = handler
                longPressRecognizer = recognizer
            }
        }

        raftIosConfigureMediaPlaybackAudioSession()
        // Playback must not continue in the background (the Playback category would allow it):
        // pause when the app enters the background, and release non-fullscreen inline pipelines to
        // dormant so backgrounded sessions do not retain decoders or 500ms tick loops.
        observers +=
            NSNotificationCenter.defaultCenter.addObserverForName(
                UIApplicationDidEnterBackgroundNotification,
                null,
                NSOperationQueue.mainQueue,
            ) { _ ->
                if (!released) {
                    if (player.rate > 0f || pendingPlayAfterSeek) pause()
                    if (role != RaftMediaPlayerRole.FilePreview && !fullscreen) {
                        evictToDormantOnMain(unregisterFromBudget = true)
                    }
                }
            }
        if (item != null) {
            val center = NSNotificationCenter.defaultCenter
            observers +=
                center.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { _ ->
                    ended = true
                    // After `ended`: the hold's pill goes, without putting the stopped player back to
                    // a playing rate.
                    endLongPressSpeed()
                    lastKnownPositionMs = 0L
                    playbackCoordinator.release(playbackToken)
                    budget.markActivity(budgetToken, playing = false, touch = false)
                    reportState(PlayState.PLAY_END)
                }
            observers +=
                center.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { _ ->
                    playbackCoordinator.release(playbackToken)
                    budget.markActivity(budgetToken, playing = false, touch = false)
                    reportState(PlayState.ERROR)
                }
            observers +=
                center.addObserverForName(AVPlayerItemPlaybackStalledNotification, item, NSOperationQueue.mainQueue) { _ ->
                    reportState(PlayState.BUFFERING)
                }
        }
        if (initialSeekMs > 0L) {
            seekTo(initialSeekMs)
        }
        if (initialPlaying) {
            playbackCoordinator.acquire(playbackToken, ::schedulePauseForOtherMedia)
        }
    }

    override fun onRemembered() = Unit

    override fun onForgotten() {
        release()
    }

    override fun onAbandoned() {
        releaseInternal(unregisterFromBudget = true)
    }

    private fun onFullscreenChanged(active: Boolean) {
        if (released) return
        endLongPressSpeed()
        if (!active) removeFullscreenLongPressSpeed()
        fullscreen = active
        budget.markActivity(budgetToken, fullscreen = active, touch = active)
        if (!active && releaseDeferred) {
            releaseInternal(unregisterFromBudget = true)
        }
    }

    /**
     * AVKit's full screen is its own view controller, outside [viewController]'s view: the hold for
     * 2x gets a recognizer of its own on that view for as long as full screen lasts.
     */
    private fun onFullscreenPresented(fullscreenController: UIViewController?) {
        if (released || audioOnly || !fullscreen) return
        removeFullscreenLongPressSpeed()
        val view = fullscreenController?.view ?: return
        val (handler, recognizer) = installLongPressSpeed(view, inFullscreen = true)
        fullscreenLongPressHandler = handler
        fullscreenLongPressRecognizer = recognizer
    }

    private fun removeFullscreenLongPressSpeed() {
        fullscreenLongPressRecognizer?.let(::detachRecognizer)
        fullscreenLongPressRecognizer = null
        fullscreenLongPressHandler = null
    }

    fun tick() {
        if (released) return
        followSystemSpeedMenu()
        val currentItem = player.currentItem ?: return
        when (currentItem.status) {
            AVPlayerItemStatusReadyToPlay -> {
                val deferredSeek = pendingSeekMs
                if (deferredSeek != null) {
                    pendingSeekMs = null
                    seekToImmediate(deferredSeek)
                }
                val startedDeferredPlay = pendingPlayAfterSeek
                if (startedDeferredPlay) {
                    pendingPlayAfterSeek = false
                    startNativePlayback()
                }
                if (!readyReported) {
                    readyReported = true
                    reportFirstFrameIfNeeded()
                }
                if (!ended && !startedDeferredPlay) {
                    when (player.timeControlStatus) {
                        AVPlayerTimeControlStatusPlaying -> {
                            playbackCoordinator.acquire(playbackToken, ::schedulePauseForOtherMedia)
                            budget.markActivity(budgetToken, playing = true, touch = true)
                            reportState(PlayState.PLAYING)
                        }
                        AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate -> {
                            playbackCoordinator.acquire(playbackToken, ::schedulePauseForOtherMedia)
                            budget.markActivity(budgetToken, playing = true, touch = true)
                            reportState(PlayState.BUFFERING)
                        }
                        AVPlayerTimeControlStatusPaused -> {
                            endLongPressSpeed()
                            playbackCoordinator.release(playbackToken)
                            budget.markActivity(budgetToken, playing = false, touch = false)
                            reportState(PlayState.PAUSED)
                        }
                        else -> Unit
                    }
                } else if (!ended) {
                    reportState(PlayState.PLAYING)
                }
                val current = millis(CMTimeGetSeconds(player.currentTime()))
                val total = millis(CMTimeGetSeconds(currentItem.duration))
                if (deferredSeek == null) {
                    if (!ended && current > 0) lastKnownPositionMs = current.toLong()
                    if (!releaseDeferred) onTime(current, total)
                } else if (!releaseDeferred) {
                    onTime(deferredSeek.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(), total)
                }
            }
            AVPlayerItemStatusFailed -> {
                pendingSeekMs = null
                pendingPlayAfterSeek = false
                playbackCoordinator.release(playbackToken)
                budget.markActivity(budgetToken, playing = false, touch = false)
                reportState(PlayState.ERROR)
            }
            else -> Unit
        }
    }

    fun applyPlayControl(control: VideoPlayControl) {
        if (released || control == appliedPlayControl) return
        appliedPlayControl = control
        when (control) {
            VideoPlayControl.PREPLAY -> if (lastKnownPositionMs == 0L && pendingSeekMs == null) seekTo(40L, rememberPosition = false)
            VideoPlayControl.PLAY -> play()
            VideoPlayControl.PAUSE -> pause()
            VideoPlayControl.STOP -> release()
        }
    }

    fun applySeekRequest(id: Int, timeMs: Long): Boolean {
        if (released || id == appliedSeekRequestId) return false
        appliedSeekRequestId = id
        seekTo(timeMs)
        return true
    }

    fun setMuted(muted: Boolean) {
        if (released) return
        if (player.muted != muted) player.muted = muted
    }

    /**
     * Applies the host's `rate` only when that value changes, so recompositions (a new play control,
     * a seek) never undo the speed the user picked in the player's menu.
     */
    fun setRate(rate: Float) {
        if (released) return
        val next = speedMemory.rateForHost(rate) ?: return
        applySessionRate(next)
    }

    private fun applySessionRate(rate: Float) {
        preferredRate = raftVideoNormalizedRate(rate)
        if (systemSpeedMenu) {
            player.defaultRate = preferredRate
            lastSeenDefaultRate = preferredRate
        }
        if (holdSpeed.pick(preferredRate)) speedBadge?.hidden = true
        if (player.rate > 0f && player.rate != preferredRate) {
            player.rate = preferredRate
        }
    }

    /** Picks up a speed chosen in AVPlayerViewController's menu (it writes the player's defaultRate). */
    private fun followSystemSpeedMenu() {
        if (!systemSpeedMenu) return
        val defaultRate = player.defaultRate
        if (defaultRate > 0f && defaultRate != lastSeenDefaultRate) {
            lastSeenDefaultRate = defaultRate
            preferredRate = raftVideoNormalizedRate(defaultRate)
            speedMemory.remember(preferredRate)
            // Picked in the menu while holding: the hold ends here (its 2x pill too) and the pick
            // plays now and after the finger lifts.
            if (holdSpeed.pick(preferredRate)) {
                speedBadge?.hidden = true
                if (!ended && player.rate > 0f && player.rate != preferredRate) player.rate = preferredRate
            }
        }
    }

    private fun sessionRate(): Float {
        followSystemSpeedMenu()
        return preferredRate
    }

    private fun play() {
        if (released) return
        val wasEnded = ended
        if (wasEnded) {
            ended = false
            lastKnownPositionMs = 0L
            seekTo(0L)
        }
        playbackCoordinator.acquire(playbackToken, ::schedulePauseForOtherMedia)
        budget.markActivity(budgetToken, playing = true, touch = true)
        if (pendingSeekMs != null && player.currentItem?.status != AVPlayerItemStatusReadyToPlay) {
            // Defer starting AVPlayer until the queued initial/handoff seek is issued once the
            // item becomes ReadyToPlay so remote streams do not start at 0:00 and drop the seek.
            pendingPlayAfterSeek = true
            reportState(PlayState.BUFFERING)
            return
        }
        pendingPlayAfterSeek = false
        if (wasEnded || player.rate == 0f) {
            startNativePlayback()
        }
        reportState(PlayState.PLAYING)
    }

    private fun startNativePlayback() {
        val rate = sessionRate()
        if (rate > 0f) player.playImmediatelyAtRate(rate) else player.play()
    }

    private fun pause() {
        if (released) return
        endLongPressSpeed()
        pendingPlayAfterSeek = false
        playbackCoordinator.release(playbackToken)
        player.pause()
        budget.markActivity(budgetToken, playing = false, touch = false)
        reportState(PlayState.PAUSED)
    }

    private fun schedulePauseForOtherMedia() {
        if (NSThread.isMainThread) {
            pauseForOtherMediaOnMain()
        } else {
            NSOperationQueue.mainQueue.addOperationWithBlock {
                pauseForOtherMediaOnMain()
            }
        }
    }

    private fun pauseForOtherMediaOnMain() {
        if (released) return
        val wasPendingPlay = pendingPlayAfterSeek
        pendingPlayAfterSeek = false
        if (wasPendingPlay || player.rate > 0f || player.timeControlStatus != AVPlayerTimeControlStatusPaused) {
            endLongPressSpeed()
            player.pause()
            budget.markActivity(budgetToken, playing = false, touch = false)
            if (!ended && lastReportedState != PlayState.ERROR) {
                reportState(PlayState.PAUSED)
            }
        }
    }

    private fun seekTo(timeMs: Long, rememberPosition: Boolean = true) {
        if (released) return
        ended = false
        val clamped = timeMs.coerceAtLeast(0L)
        if (rememberPosition) lastKnownPositionMs = clamped
        val currentItem = player.currentItem
        if (currentItem != null && currentItem.status != AVPlayerItemStatusReadyToPlay) {
            // AVFoundation can drop seeks issued before AVPlayerItemStatusReadyToPlay on remote URLs;
            // queue and apply as soon as tick() sees ReadyToPlay.
            if (rememberPosition) {
                pendingSeekMs = clamped
            } else if (pendingSeekMs == null) {
                seekToImmediate(clamped)
            }
            return
        }
        pendingSeekMs = null
        seekToImmediate(clamped)
    }

    private fun seekToImmediate(clampedMs: Long) {
        val zero = CMTimeMake(value = 0, timescale = 1)
        player.seekToTime(
            CMTimeMake(value = clampedMs, timescale = 1000),
            toleranceBefore = zero,
            toleranceAfter = zero,
        )
    }

    private fun scheduleEvictToDormant(unregisterFromBudget: Boolean) {
        if (NSThread.isMainThread) {
            evictToDormantOnMain(unregisterFromBudget)
        } else {
            NSOperationQueue.mainQueue.addOperationWithBlock {
                evictToDormantOnMain(unregisterFromBudget)
            }
        }
    }

    private fun evictToDormantOnMain(unregisterFromBudget: Boolean) {
        if (released || fullscreen) return
        val current = millis(CMTimeGetSeconds(player.currentTime())).toLong()
        val positionToRestore = if (ended) 0L else if (current > 0L) current else lastKnownPositionMs
        val isError = lastReportedState == PlayState.ERROR
        val preserveTerminalState = ended || isError
        // Release the native AVPlayer synchronously so hardware pipelines free up immediately, then
        // post Compose state updates to the next main-queue turn so we never mutate MutableState
        // inside another composable's remember{} snapshot.
        releaseInternal(unregisterFromBudget = unregisterFromBudget)
        NSOperationQueue.mainQueue.addOperationWithBlock {
            onDormantEvicted(positionToRestore, preserveTerminalState, isError)
        }
    }

    fun release() {
        if (released) return
        if (fullscreen) {
            releaseDeferred = true
            return
        }
        releaseInternal(unregisterFromBudget = true)
    }

    private fun releaseInternal(unregisterFromBudget: Boolean) {
        if (released) return
        endLongPressSpeed()
        released = true
        playbackCoordinator.release(playbackToken)
        if (unregisterFromBudget) budget.unregister(budgetToken)
        val center = NSNotificationCenter.defaultCenter
        observers.forEach { center.removeObserver(it) }
        observers.clear()
        longPressRecognizer?.let(::detachRecognizer)
        longPressRecognizer = null
        longPressHandler = null
        removeFullscreenLongPressSpeed()
        speedBadge?.removeFromSuperview()
        speedBadge = null
        speedBadgeLabel = null
        viewController.delegate = null
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        viewController.player = null
    }

    private fun reportFirstFrameIfNeeded() {
        if (firstFrameReported) return
        firstFrameReported = true
        if (!releaseDeferred) onFirstFrame()
    }

    private fun reportState(state: PlayState) {
        if (released || state == lastReportedState) return
        lastReportedState = state
        if (!releaseDeferred) onState(state)
    }

    private fun millis(seconds: Double): Int =
        if (seconds.isNaN() || seconds.isInfinite() || seconds <= 0.0) 0 else (seconds * 1000.0).roundToLong().toInt()

    // Long-press speed (inline and AVKit full screen): holding the right half of the playing video
    // plays at 2x (or the picked speed when faster) until the finger lifts, with a top-centre speed
    // pill, like Android. Full screen is AVKit's own view controller, so it gets its own recognizer
    // ([onFullscreenPresented]); each one only starts in its own mode.

    private fun installLongPressSpeed(
        view: UIView,
        inFullscreen: Boolean,
    ): Pair<RaftIosVideoLongPressHandler, UILongPressGestureRecognizer> {
        val handler =
            RaftIosVideoLongPressHandler(
                canBegin = { xFraction -> canBeginLongPressSpeed(xFraction, inFullscreen) },
                onBegan = { beginLongPressSpeed() },
                onEnded = { endLongPressSpeed() },
            )
        val recognizer =
            UILongPressGestureRecognizer(target = handler, action = NSSelectorFromString("handleLongPress:")).also {
                it.minimumPressDuration = RAFT_IOS_VIDEO_LONG_PRESS_SECONDS
                it.delegate = handler
            }
        view.addGestureRecognizer(recognizer)
        return handler to recognizer
    }

    private fun detachRecognizer(recognizer: UILongPressGestureRecognizer) {
        recognizer.delegate = null
        recognizer.view?.removeGestureRecognizer(recognizer)
    }

    private fun canBeginLongPressSpeed(
        xFraction: Double,
        inFullscreen: Boolean,
    ): Boolean =
        !released &&
            fullscreen == inFullscreen &&
            !ended &&
            player.rate > 0f &&
            lastReportedState != PlayState.ERROR &&
            xFraction >= RAFT_IOS_VIDEO_LONG_PRESS_ZONE_START_FRACTION

    private fun beginLongPressSpeed() {
        if (released || holdSpeed.holding || player.rate <= 0f) return
        val target = holdSpeed.begin(sessionRate()) ?: return
        player.rate = target
        showSpeedBadge(speedBadgeText(target))
    }

    private fun endLongPressSpeed() {
        val restore = holdSpeed.end() ?: return
        speedBadge?.hidden = true
        if (!released && !ended && player.rate > 0f) player.rate = restore
    }

    private fun showSpeedBadge(text: String) {
        val overlay = viewController.contentOverlayView ?: viewController.view
        val label = speedBadgeLabel ?: buildSpeedBadge(overlay)
        label.text = text
        speedBadge?.hidden = false
    }

    private fun buildSpeedBadge(overlay: UIView): UILabel {
        val pill = UIView()
        pill.translatesAutoresizingMaskIntoConstraints = false
        pill.backgroundColor = UIColor.blackColor.colorWithAlphaComponent(0.72)
        pill.layer.cornerRadius = 15.0
        pill.userInteractionEnabled = false
        val icon = UIImageView(image = UIImage.systemImageNamed("forward.fill"))
        icon.tintColor = UIColor.colorWithRed(0.29, green = 0.62, blue = 1.0, alpha = 1.0)
        icon.translatesAutoresizingMaskIntoConstraints = false
        val label = UILabel()
        label.textColor = UIColor.whiteColor
        label.font = UIFont.monospacedDigitSystemFontOfSize(13.0, weight = UIFontWeightSemibold)
        label.translatesAutoresizingMaskIntoConstraints = false
        val row = UIStackView(arrangedSubviews = listOf(icon, label))
        row.axis = UILayoutConstraintAxisHorizontal
        row.alignment = UIStackViewAlignmentCenter
        row.spacing = 6.0
        row.translatesAutoresizingMaskIntoConstraints = false
        pill.addSubview(row)
        overlay.addSubview(pill)
        NSLayoutConstraint.activateConstraints(
            listOf(
                pill.centerXAnchor.constraintEqualToAnchor(overlay.centerXAnchor),
                pill.topAnchor.constraintEqualToAnchor(overlay.safeAreaLayoutGuide.topAnchor, constant = 12.0),
                row.leadingAnchor.constraintEqualToAnchor(pill.leadingAnchor, constant = 14.0),
                row.trailingAnchor.constraintEqualToAnchor(pill.trailingAnchor, constant = -14.0),
                row.topAnchor.constraintEqualToAnchor(pill.topAnchor, constant = 7.0),
                row.bottomAnchor.constraintEqualToAnchor(pill.bottomAnchor, constant = -7.0),
                icon.widthAnchor.constraintEqualToConstant(14.0),
                icon.heightAnchor.constraintEqualToConstant(12.0),
            ),
        )
        speedBadge = pill
        speedBadgeLabel = label
        return label
    }
}

private const val RAFT_IOS_VIDEO_LONG_PRESS_SECONDS = 0.5

/** Same right-half zone as Android's long-press speed gesture. */
private const val RAFT_IOS_VIDEO_LONG_PRESS_ZONE_START_FRACTION = 0.5

/** iOS major version: AVPlayer's defaultRate and the system speed menu are iOS 16+. */
@OptIn(ExperimentalForeignApi::class)
private fun raftIosOsMajorVersionForVideo(): Long =
    NSProcessInfo.processInfo.operatingSystemVersion.useContents { majorVersion }

/**
 * Implemented by the iOS app (`RaftIosVideoSpeed.swift`): sets AVPlayerViewController's iOS 16+
 * playback speed menu to [rates] named [labels]. Swift owns it so the iOS 16 `AVPlaybackSpeed` class
 * is weak-linked behind `#available` and iOS 15 still launches. Called on iOS 16+ only.
 */
interface RaftIosAvPlayerSpeedMenu {
    fun install(
        controller: AVPlayerViewController,
        rates: List<Float>,
        labels: List<String>,
    )
}

/** Registered at launch (`RaftIosVideoSpeed.install()` in `iOSApp.swift`); null: the system default speeds. */
object RaftIosAvPlayerSpeedMenuHost {
    var menu: RaftIosAvPlayerSpeedMenu? = null
}

/**
 * Target and delegate of the AVPlayer long-press speed recognizer. It starts only in the right half
 * of a playing video and never on AVKit's own controls (buttons, scrubber), and, recognising before
 * AVKit's tap, keeps the hold from toggling the controls.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private class RaftIosVideoLongPressHandler(
    private val canBegin: (xFraction: Double) -> Boolean,
    private val onBegan: () -> Unit,
    private val onEnded: () -> Unit,
) : NSObject(), UIGestureRecognizerDelegateProtocol {
    @ObjCAction
    fun handleLongPress(recognizer: UILongPressGestureRecognizer) {
        when (recognizer.state) {
            UIGestureRecognizerStateBegan -> onBegan()
            UIGestureRecognizerStateEnded,
            UIGestureRecognizerStateCancelled,
            UIGestureRecognizerStateFailed,
            -> onEnded()
            else -> Unit
        }
    }

    override fun gestureRecognizerShouldBegin(gestureRecognizer: UIGestureRecognizer): Boolean {
        val view = gestureRecognizer.view ?: return false
        val width = view.bounds.useContents { size.width }
        if (width <= 0.0) return false
        val x = gestureRecognizer.locationInView(view).useContents { x }
        return canBegin(x / width)
    }

    @ObjCSignatureOverride
    override fun gestureRecognizer(
        gestureRecognizer: UIGestureRecognizer,
        shouldReceiveTouch: UITouch,
    ): Boolean {
        var current: UIView? = shouldReceiveTouch.view
        val host = gestureRecognizer.view
        while (current != null && current != host) {
            if (current is UIControl) return false
            current = current.superview
        }
        return true
    }
}

/**
 * Attachment audio is intentional media playback, including audio-only files: the default
 * SoloAmbient category silences it in Silent mode. AVPlayer and VLC activate the session only when
 * playback starts, so opening a preview does not interrupt other apps' audio.
 */
@OptIn(ExperimentalForeignApi::class)
private fun raftIosConfigureMediaPlaybackAudioSession() {
    val configured =
        AVAudioSession.sharedInstance().setCategory(
            AVAudioSessionCategoryPlayback,
            mode = AVAudioSessionModeDefault,
            options = 0u,
            error = null,
        )
    if (!configured) NSLog("[RaftMedia] audio session configuration failed")
}

/**
 * The VLC engine's surface: the app's MobileVLCKit player ([RaftIosVlcVideoPlayer]) hosted
 * through UIKitView. Like AVPlayerViewController it owns its controls (play/pause, seek, full
 * screen), shares [RaftProcessMediaPlayerBudget], preserves fullscreen across landscape rotation,
 * and enters dormant tap-to-play state when evicted or backgrounded on inline cards.
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
private fun RaftIosVlcVideoSurface(
    factory: RaftIosVlcVideoPlayerFactory,
    source: String,
    role: RaftMediaPlayerRole,
    audioOnly: Boolean,
    playControl: VideoPlayControl,
    seekRequestId: Int?,
    seekTimeMs: Int,
    muted: Boolean,
    rate: Float,
    onPlayStateChanged: (PlayState) -> Unit,
    onPlayTimeChanged: (currentMs: Int, totalMs: Int) -> Unit,
    onFirstFrame: () -> Unit,
    modifier: Modifier,
) {
    key(source) {
        val shouldPrepareOnAttach = raftMediaPlayerShouldPrepareOnAttach(role, audioOnly)
        val compositionActive = remember { RaftIosCompositionActiveFlag(true) }
        DisposableEffect(compositionActive) { onDispose { compositionActive.active = false } }

        var lastConsumedSeekRequestId by remember { mutableStateOf<Int?>(null) }
        val hasUnconsumedSeek = seekRequestId != null && seekRequestId != lastConsumedSeekRequestId
        var dormant by remember {
            mutableStateOf(!shouldPrepareOnAttach && playControl != VideoPlayControl.PLAY && !hasUnconsumedSeek)
        }
        var sessionNonce by remember { mutableIntStateOf(0) }
        var savedPositionMs by remember { mutableLongStateOf(0L) }
        var wakeIntoPlay by remember { mutableStateOf(false) }
        val speedMemory = remember { RaftVideoSpeedMemory() }

        LaunchedEffect(playControl, seekRequestId) {
            if (playControl != VideoPlayControl.PREPLAY) {
                wakeIntoPlay = false
            }
            val pendingSeek = seekRequestId != null && seekRequestId != lastConsumedSeekRequestId
            if (dormant && (playControl == VideoPlayControl.PLAY || pendingSeek)) {
                sessionNonce += 1
                dormant = false
            }
        }

        if (dormant) {
            if (audioOnly) {
                Box(modifier = modifier)
            } else {
                RaftIosDormantVideoPlaceholder(
                    onPlay = {
                        wakeIntoPlay = true
                        sessionNonce += 1
                        dormant = false
                    },
                    modifier = modifier,
                )
            }
        } else {
            val speedBadges = raftIosSpeedBadgeTexts()
            val labels =
                RaftIosVlcVideoLabels(
                    playLabel = stringResource(Res.string.common_play),
                    pauseLabel = stringResource(Res.string.common_pause),
                    fullScreenLabel = stringResource(Res.string.video_player_fullscreen),
                    exitFullScreenLabel = stringResource(Res.string.video_player_exit_fullscreen),
                    playbackFailedLabel = stringResource(Res.string.file_preview_media_playback_failed),
                    speedLabel = stringResource(Res.string.video_player_speed),
                    speedRates = RaftVideoPlaybackSpeedOptions,
                    speedRateLabels = RaftVideoPlaybackSpeedOptions.map { raftVideoSpeedLabel(it) },
                    speedBadges = RaftVideoPlaybackSpeedOptions.map { raftVideoSpeedBadgeText(speedBadges, it) },
                    longPressRate = RaftVideoLongPressSpeedRate,
                )
            val effectivePlayControl = if (wakeIntoPlay) VideoPlayControl.PLAY else playControl
            val initialPlaying = effectivePlayControl == VideoPlayControl.PLAY
            key(sessionNonce) {
                val controller =
                    remember {
                        speedMemory.resetHostRate()
                        RaftIosVlcVideoController(
                            factory = factory,
                            source = source,
                            labels = labels,
                            role = role,
                            initialPlaying = initialPlaying,
                            initialSeekMs = savedPositionMs,
                            speedMemory = speedMemory,
                            stateSink = onPlayStateChanged,
                            timeSink = onPlayTimeChanged,
                            firstFrameSink = onFirstFrame,
                            onDormantEvicted = { positionMs, preserveTerminalState, isError ->
                                if (!compositionActive.active) return@RaftIosVlcVideoController
                                savedPositionMs = positionMs
                                wakeIntoPlay = false
                                dormant = true
                                if (!audioOnly && !isError) onFirstFrame()
                                if (!preserveTerminalState) onPlayStateChanged(PlayState.PAUSED)
                            },
                        )
                    }
                UIKitView(
                    factory = { controller.view },
                    modifier = modifier,
                    update = {
                        controller.setMuted(muted)
                        controller.setRate(rate)
                        val pauseOrStop =
                            effectivePlayControl == VideoPlayControl.PAUSE ||
                                effectivePlayControl == VideoPlayControl.STOP
                        if (pauseOrStop) {
                            controller.applyPlayControl(effectivePlayControl)
                        }
                        if (seekRequestId != null && seekRequestId != lastConsumedSeekRequestId) {
                            if (controller.applySeekRequest(seekRequestId, seekTimeMs.toLong())) {
                                lastConsumedSeekRequestId = seekRequestId
                            }
                        }
                        if (!pauseOrStop) {
                            controller.applyPlayControl(effectivePlayControl)
                        }
                    },
                )
            }
        }
    }
}

/**
 * Drives one [RaftIosVlcVideoPlayer] with the AVPlayer controller's contract: the play control is
 * applied when it changes, a seek once per request id, and the player's reports become
 * [PlayState]s. `onReady` is the first frame; `onFailed` before anything played is VLC failing to
 * open the file, which the file page turns into the download card ([raftVideoFallbackEngineOpenFailed]).
 */
@OptIn(ExperimentalForeignApi::class)
private class RaftIosVlcVideoController(
    factory: RaftIosVlcVideoPlayerFactory,
    source: String,
    labels: RaftIosVlcVideoLabels,
    private val role: RaftMediaPlayerRole,
    initialPlaying: Boolean,
    initialSeekMs: Long,
    private val speedMemory: RaftVideoSpeedMemory,
    private val stateSink: (PlayState) -> Unit,
    private val timeSink: (Int, Int) -> Unit,
    private val firstFrameSink: () -> Unit,
    private val onDormantEvicted: (positionMs: Long, preserveTerminalState: Boolean, isError: Boolean) -> Unit,
    private val budget: RaftMediaPlayerBudget = RaftProcessMediaPlayerBudget,
    private val playbackCoordinator: RaftActiveMediaPlaybackCoordinator = RaftProcessActiveMediaPlaybackCoordinator,
) : RaftIosVlcVideoEvents, RememberObserver {
    private val budgetToken: Long
    private val playbackToken: Long = playbackCoordinator.newToken()
    private val player: RaftIosVlcVideoPlayer
    val view: UIView
    private var released = false
    private var fullscreen = false
    private var releaseDeferred = false
    private var playing = false
    private var playRequested = initialPlaying
    private var pendingCoordinatorPause = false
    private var ended = false
    private var firstFrameReported = false
    private var lastReportedState: PlayState? = null
    private var appliedPlayControl: VideoPlayControl? = null
    private var appliedSeekRequestId: Int? = null
    private var appliedMuted: Boolean? = null
    private var appliedRate: Float? = null
    private var lastKnownPositionMs: Long = initialSeekMs.coerceAtLeast(0L)
    private val backgroundObserver: NSObjectProtocol

    init {
        budgetToken =
            budget.register(
                role = role,
                playing = initialPlaying,
                fullscreen = false,
                onEvict = { scheduleEvictToDormant(unregisterFromBudget = false) },
            )
        player =
            try {
                factory.createPlayer(source, labels)
            } catch (throwable: Throwable) {
                budget.unregister(budgetToken)
                throw throwable
            }
        view = player.playerView()
        raftIosConfigureMediaPlaybackAudioSession()
        player.listen(this)
        // No playback in the background, as on the AVPlayer path: pause, and release non-fullscreen
        // inline VLC decoders into dormant state so backgrounded apps hold zero libVLC pipelines.
        backgroundObserver =
            NSNotificationCenter.defaultCenter.addObserverForName(
                UIApplicationDidEnterBackgroundNotification,
                null,
                NSOperationQueue.mainQueue,
            ) { _ ->
                if (!released) {
                    if (playing || playRequested) {
                        playRequested = false
                        pendingCoordinatorPause = true
                        playbackCoordinator.release(playbackToken)
                        player.pause()
                    }
                    if (role != RaftMediaPlayerRole.FilePreview && !fullscreen) {
                        evictToDormantOnMain(unregisterFromBudget = true)
                    }
                }
            }
        if (initialSeekMs > 0L) {
            player.seekTo(initialSeekMs)
        }
        if (initialPlaying) {
            playbackCoordinator.acquire(playbackToken, ::schedulePauseForOtherMedia)
        }
    }

    override fun onRemembered() = Unit

    override fun onForgotten() {
        release()
    }

    override fun onAbandoned() {
        releaseInternal(unregisterFromBudget = true)
    }

    fun applyPlayControl(control: VideoPlayControl) {
        if (released || control == appliedPlayControl) return
        appliedPlayControl = control
        when (control) {
            VideoPlayControl.PREPLAY -> player.prepare()
            VideoPlayControl.PLAY -> {
                val wasEnded = ended
                if (wasEnded) {
                    ended = false
                    lastKnownPositionMs = 0L
                    player.seekTo(0L)
                }
                playRequested = true
                pendingCoordinatorPause = false
                playbackCoordinator.acquire(playbackToken, ::schedulePauseForOtherMedia)
                budget.markActivity(budgetToken, playing = true, touch = true)
                if (wasEnded || !playing) {
                    player.play()
                }
            }
            VideoPlayControl.PAUSE -> {
                playRequested = false
                pendingCoordinatorPause = false
                playbackCoordinator.release(playbackToken)
                budget.markActivity(budgetToken, playing = false, touch = false)
                player.pause()
            }
            VideoPlayControl.STOP -> release()
        }
    }

    fun applySeekRequest(id: Int, timeMs: Long): Boolean {
        if (released || id == appliedSeekRequestId) return false
        appliedSeekRequestId = id
        ended = false
        val clamped = timeMs.coerceAtLeast(0L)
        lastKnownPositionMs = clamped
        player.seekTo(clamped)
        return true
    }

    fun setMuted(muted: Boolean) {
        if (released || muted == appliedMuted) return
        appliedMuted = muted
        player.applyMuted(muted)
    }

    /**
     * Applies the host's `rate` only when that value changes (a picked speed survives recomposition
     * and dormant wake, see [RaftVideoSpeedMemory]).
     */
    fun setRate(rate: Float) {
        if (released) return
        val next = speedMemory.rateForHost(rate) ?: return
        if (next == appliedRate) return
        appliedRate = next
        player.applyRate(next)
    }

    private fun scheduleEvictToDormant(unregisterFromBudget: Boolean) {
        if (NSThread.isMainThread) {
            evictToDormantOnMain(unregisterFromBudget)
        } else {
            NSOperationQueue.mainQueue.addOperationWithBlock {
                evictToDormantOnMain(unregisterFromBudget)
            }
        }
    }

    private fun evictToDormantOnMain(unregisterFromBudget: Boolean) {
        if (released || fullscreen) return
        val positionToRestore = if (ended) 0L else lastKnownPositionMs
        val isError = lastReportedState == PlayState.ERROR
        val preserveTerminalState = ended || isError
        releaseInternal(unregisterFromBudget = unregisterFromBudget)
        NSOperationQueue.mainQueue.addOperationWithBlock {
            onDormantEvicted(positionToRestore, preserveTerminalState, isError)
        }
    }

    fun release() {
        if (released) return
        if (fullscreen) {
            releaseDeferred = true
            return
        }
        releaseInternal(unregisterFromBudget = true)
    }

    private fun schedulePauseForOtherMedia() {
        if (NSThread.isMainThread) {
            pauseForOtherMediaOnMain()
        } else {
            NSOperationQueue.mainQueue.addOperationWithBlock {
                pauseForOtherMediaOnMain()
            }
        }
    }

    private fun pauseForOtherMediaOnMain() {
        if (released) return
        if (playing || playRequested || lastReportedState == PlayState.PLAYING || lastReportedState == PlayState.BUFFERING) {
            playRequested = false
            pendingCoordinatorPause = true
            playing = false
            player.pause()
            budget.markActivity(budgetToken, playing = false, touch = false)
            if (!ended && lastReportedState != PlayState.ERROR) {
                reportState(PlayState.PAUSED)
            }
        }
    }

    private fun releaseInternal(unregisterFromBudget: Boolean) {
        if (released) return
        released = true
        playRequested = false
        pendingCoordinatorPause = false
        playbackCoordinator.release(playbackToken)
        if (unregisterFromBudget) budget.unregister(budgetToken)
        NSNotificationCenter.defaultCenter.removeObserver(backgroundObserver)
        player.listen(null)
        player.dispose()
    }

    override fun onReady(durationMs: Long) {
        if (released) return
        if (!releaseDeferred) timeSink(lastKnownPositionMs.toPlayerMillis(), durationMs.toPlayerMillis())
        reportFirstFrameIfNeeded()
    }

    override fun onPlaying() {
        if (released) return
        if (pendingCoordinatorPause) {
            // Another media player displaced this VLC player while libVLC was still opening or
            // buffering (when native pause was a no-op): pause immediately instead of stealing focus.
            pendingCoordinatorPause = false
            playRequested = false
            playing = false
            player.pause()
            budget.markActivity(budgetToken, playing = false, touch = false)
            if (!ended && lastReportedState != PlayState.ERROR) {
                reportState(PlayState.PAUSED)
            }
            return
        }
        playing = true
        playRequested = true
        ended = false
        playbackCoordinator.acquire(playbackToken, ::schedulePauseForOtherMedia)
        budget.markActivity(budgetToken, playing = true, touch = true)
        reportFirstFrameIfNeeded()
        reportState(PlayState.PLAYING)
    }

    override fun onPaused() {
        playing = false
        playRequested = false
        pendingCoordinatorPause = false
        playbackCoordinator.release(playbackToken)
        budget.markActivity(budgetToken, playing = false, touch = false)
        reportState(PlayState.PAUSED)
    }

    override fun onBuffering() {
        reportState(PlayState.BUFFERING)
    }

    override fun onEnded() {
        playing = false
        playRequested = false
        pendingCoordinatorPause = false
        ended = true
        lastKnownPositionMs = 0L
        playbackCoordinator.release(playbackToken)
        budget.markActivity(budgetToken, playing = false, touch = false)
        reportState(PlayState.PLAY_END)
    }

    override fun onFailed() {
        playing = false
        playRequested = false
        pendingCoordinatorPause = false
        playbackCoordinator.release(playbackToken)
        budget.markActivity(budgetToken, playing = false, touch = false)
        NSLog("[RaftMedia] vlc playback failed")
        reportState(PlayState.ERROR)
    }

    override fun onTime(currentMs: Long, durationMs: Long) {
        if (released) return
        if (!ended && currentMs > 0L) lastKnownPositionMs = currentMs
        if (!releaseDeferred) timeSink(currentMs.toPlayerMillis(), durationMs.toPlayerMillis())
    }

    override fun onFullscreenChanged(fullscreen: Boolean) {
        if (released) return
        this.fullscreen = fullscreen
        budget.markActivity(budgetToken, fullscreen = fullscreen, touch = fullscreen)
        if (!fullscreen && releaseDeferred) {
            releaseInternal(unregisterFromBudget = true)
        }
    }

    override fun onRateChanged(rate: Float) {
        if (released) return
        val picked = raftVideoNormalizedRate(rate)
        appliedRate = picked
        speedMemory.remember(picked)
    }

    private fun reportFirstFrameIfNeeded() {
        if (released || firstFrameReported) return
        firstFrameReported = true
        if (!releaseDeferred) firstFrameSink()
    }

    private fun reportState(state: PlayState) {
        if (released || state == lastReportedState) return
        lastReportedState = state
        if (!releaseDeferred) stateSink(state)
    }

    private fun Long.toPlayerMillis(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
}
