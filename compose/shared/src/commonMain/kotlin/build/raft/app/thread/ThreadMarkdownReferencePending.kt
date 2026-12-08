package build.raft.app.thread

import build.raft.app.data.SharedReferenceFetch
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class ThreadMarkdownRefCancelReason(val wireValue: String) {
    RouteInactive("route_inactive"),
    HostBackground("host_background"),
    AttachmentPicker("attachment_picker"),
    ComposerInteraction("composer_interaction"),
    ModalOrOverlay("modal_or_overlay"),
    Superseded("superseded"),
    Disposed("disposed"),
}

internal data class ThreadMarkdownReferencePendingToken(
    val actionId: String,
    val generation: Long,
    val epoch: Long = 0L,
)

/**
 * One reference-chip open at a time per message list. [active] is the single-flight guard: it
 * holds from the tap until the open settles. The busy chip is not drawn from here: it is the
 * reference resolver's fetch phase (`SharedReferenceResolver.inFlight`), so a reference opened from
 * local data never shows a spinner and one that fetches shows it for exactly the fetch.
 */
internal data class ThreadMarkdownReferencePendingState(
    val active: ThreadMarkdownReferencePendingToken? = null,
    val generation: Long = 0L,
    /** The chips the reference resolver is fetching for right now (any page). */
    val fetchingActionIds: Set<String> = emptySet()
) {
    /** The chip drawn busy: this list's open, while one of the resolver's fetches is for it. */
    val busyActionId: String?
        get() = active?.actionId?.takeIf { it in fetchingActionIds }

    fun start(actionId: String, epoch: Long = 0L): ThreadMarkdownReferencePendingStart {
        val normalizedActionId = actionId.trim()
        if (normalizedActionId.isBlank() || active != null) {
            return ThreadMarkdownReferencePendingStart(state = this, token = null)
        }
        val token = ThreadMarkdownReferencePendingToken(normalizedActionId, generation + 1L, epoch)
        return ThreadMarkdownReferencePendingStart(
            state = copy(active = token, generation = token.generation),
            token = token
        )
    }

    fun finish(token: ThreadMarkdownReferencePendingToken): ThreadMarkdownReferencePendingState =
        if (active == token) copy(active = null) else this
}

internal data class ThreadMarkdownReferencePendingStart(
    val state: ThreadMarkdownReferencePendingState,
    val token: ThreadMarkdownReferencePendingToken?
)

/**
 * Store for reference-chip opens (artin 10-29: "点击这个 能不能有点加载态 还能防呆") and
 * route-scoped navigation cancellation (Hands f69f1a4f: until loading completes and the user is
 * still actively on this foreground route with no picker/composer/modal interruption, an in-flight
 * reference or task open must never mutate or hijack navigation).
 *
 * Every channel / thread / DM / task ref open in one message list goes through [begin] and
 * [finish]; a tap while another open is in flight gets no token and is dropped, whichever chip it
 * hits. Any launched coroutine job is attached via [attachJob] or [trackNavigationJob] so leaving
 * the foreground, opening an attachment picker, interacting with the composer, opening another
 * sheet, or disposing the page cancels the fetch immediately and clears the busy chip.
 *
 * After [finish] the guard holds [settleMillis] longer, so a double tap on an instant open (a
 * local hit: the navigation is dispatched within the tap) cannot push the destination twice while
 * the page transition starts.
 */
internal class ThreadMarkdownRefOpenStore(
    private val scope: CoroutineScope,
    /** The reference resolver's fetches in flight (`SharedReferenceResolver.inFlight`). */
    fetches: StateFlow<Map<Long, SharedReferenceFetch>> = MutableStateFlow(emptyMap()),
    val settleMillis: Long = ThreadMarkdownRefOpenSettleMillis
) {
    private val lock = SynchronizedObject()
    private val mutableState =
        MutableStateFlow(ThreadMarkdownReferencePendingState(fetchingActionIds = fetches.value.fetchingActionIds()))
    /**
     * The busy chip is folded into this one state ([ThreadMarkdownReferencePendingState.busyActionId])
     * rather than read by the page from a second flow: the page's message-list content lambda
     * already captures this state, and one more captured value in that lambda made the task
     * conversation page never settle under Robolectric (TaskConversationHeadRealTapTest hung).
     */
    val state: StateFlow<ThreadMarkdownReferencePendingState> = mutableState.asStateFlow()

    private var timerJob: Job? = null
    private var activeJob: Job? = null
    private val trackedNavigationJobs = mutableSetOf<Job>()
    private var navigationEpoch: Long = 0L
    private var routeActive: Boolean = true
    private var hostForeground: Boolean = true
    private var attachmentPickerActive: Boolean = false

    val isRouteInteractive: Boolean
        get() = synchronized(lock) { routeActive && hostForeground && !attachmentPickerActive }

    fun currentEpoch(): Long = synchronized(lock) { navigationEpoch }

    private val collectorJob: Job =
        scope.launch {
            fetches.collect { inFlight ->
                val ids = inFlight.fetchingActionIds()
                mutableState.update { current ->
                    if (current.fetchingActionIds == ids) current else current.copy(fetchingActionIds = ids)
                }
            }
        }

    /** The open's token, or null when the route is not interactive or another open holds the list. */
    fun begin(actionId: String?): ThreadMarkdownReferencePendingToken? {
        var token: ThreadMarkdownReferencePendingToken? = null
        var previousTimer: Job? = null
        synchronized(lock) {
            if (!routeActive || !hostForeground || attachmentPickerActive) return null
            val epoch = navigationEpoch
            mutableState.update { current ->
                val started = current.start(actionId.orEmpty(), epoch = epoch)
                token = started.token
                started.state
            }
            if (token != null) {
                previousTimer = timerJob
                timerJob = null
            }
        }
        previousTimer?.cancel()
        return token
    }

    /** Associates an async open coroutine with [token]; cancels it immediately if already stale. */
    fun attachJob(token: ThreadMarkdownReferencePendingToken?, job: Job) {
        if (token == null) {
            trackNavigationJob(job)
            return
        }
        val shouldCancel =
            synchronized(lock) {
                val interactive = routeActive && hostForeground && !attachmentPickerActive
                if (!interactive || mutableState.value.active != token) {
                    true
                } else {
                    activeJob = job
                    false
                }
            }
        if (shouldCancel) {
            job.cancel()
            return
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                if (activeJob === job) activeJob = null
            }
        }
    }

    /** Tracks an async navigation coroutine that has no chip token so [cancel] aborts it too. */
    fun trackNavigationJob(job: Job) {
        val shouldCancel =
            synchronized(lock) {
                val interactive = routeActive && hostForeground && !attachmentPickerActive
                if (!interactive) {
                    true
                } else {
                    trackedNavigationJobs.add(job)
                    false
                }
            }
        if (shouldCancel) {
            job.cancel()
            return
        }
        job.invokeOnCompletion {
            synchronized(lock) {
                trackedNavigationJobs.remove(job)
            }
        }
    }

    /**
     * Re-verifies right before dispatching navigation that the source route is still active,
     * foreground, and free of intervening picker/composer/modal cancellations.
     */
    fun canDispatchNavigation(
        token: ThreadMarkdownReferencePendingToken? = null,
        startEpoch: Long? = null,
        hostVisibleNow: Boolean = true,
    ): Boolean =
        synchronized(lock) {
            if (!routeActive || !hostForeground || attachmentPickerActive || !hostVisibleNow) {
                return@synchronized false
            }
            if (startEpoch != null && navigationEpoch != startEpoch) {
                return@synchronized false
            }
            if (token != null && mutableState.value.active != token) {
                return@synchronized false
            }
            true
        }

    /**
     * Cancels every in-flight reference/task open on this route immediately, clearing the busy
     * chip without waiting for [settleMillis]. Returns true when an open or job was cancelled.
     */
    fun cancel(reason: ThreadMarkdownRefCancelReason): Boolean {
        val (jobsToCancel, hadActive) =
            synchronized(lock) {
                navigationEpoch += 1L
                val currentActive = mutableState.value.active
                val currentActiveJob = activeJob
                val currentTimerJob = timerJob
                val currentTracked = trackedNavigationJobs.toList()
                val activeFlag =
                    currentActive != null ||
                        currentActiveJob?.isActive == true ||
                        currentTracked.any { it.isActive }
                activeJob = null
                timerJob = null
                trackedNavigationJobs.clear()
                val jobs =
                    buildList {
                        currentTimerJob?.let(::add)
                        currentActiveJob?.let(::add)
                        addAll(currentTracked)
                    }
                mutableState.update { current ->
                    if (current.active == null) current else current.copy(active = null)
                }
                jobs to activeFlag
            }
        jobsToCancel.forEach { it.cancel() }
        return hadActive
    }

    /**
     * Updates route visibility and host foreground state. Leaving either cancels in-flight opens
     * immediately and returns true when something was cancelled.
     */
    fun updateRouteInteractive(routeActive: Boolean, hostForeground: Boolean): Boolean {
        val cancelReason =
            synchronized(lock) {
                this.routeActive = routeActive
                this.hostForeground = hostForeground
                when {
                    !routeActive -> ThreadMarkdownRefCancelReason.RouteInactive
                    !hostForeground -> ThreadMarkdownRefCancelReason.HostBackground
                    else -> null
                }
            }
        return cancelReason != null && cancel(cancelReason)
    }

    /** Marks an attachment / photo / camera picker as active; entering it cancels in-flight opens. */
    fun setAttachmentPickerActive(active: Boolean): Boolean {
        synchronized(lock) {
            attachmentPickerActive = active
        }
        return if (active) cancel(ThreadMarkdownRefCancelReason.AttachmentPicker) else false
    }

    /** Cancels all in-flight opens and stops collecting fetch updates when the route disposes. */
    fun dispose() {
        cancel(ThreadMarkdownRefCancelReason.Disposed)
        collectorJob.cancel()
    }

    /** The open was dispatched or failed. A null or stale token is a no-op. */
    fun finish(token: ThreadMarkdownReferencePendingToken?) {
        if (token == null) return
        var previousTimer: Job? = null
        var shouldClearNow = false
        var shouldScheduleTimer = false
        synchronized(lock) {
            if (mutableState.value.active != token) return
            previousTimer = timerJob
            timerJob = null
            if (settleMillis <= 0L) {
                shouldClearNow = true
            } else {
                shouldScheduleTimer = true
            }
        }
        previousTimer?.cancel()
        if (shouldClearNow) {
            mutableState.update { it.finish(token) }
            return
        }
        if (shouldScheduleTimer) {
            val nextTimer =
                scope.launch {
                    delay(settleMillis)
                    mutableState.update { it.finish(token) }
                }
            synchronized(lock) {
                if (mutableState.value.active == token) {
                    timerJob = nextTimer
                } else {
                    nextTimer.cancel()
                }
            }
        }
    }
}

private fun Map<Long, SharedReferenceFetch>.fetchingActionIds(): Set<String> =
    values.mapNotNullTo(mutableSetOf()) { it.actionId }

/** How long a settled open keeps ignoring ref taps while its page transition starts. */
internal const val ThreadMarkdownRefOpenSettleMillis = 600L
