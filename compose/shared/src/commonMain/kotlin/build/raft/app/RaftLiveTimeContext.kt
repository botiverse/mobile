package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import build.raft.app.data.ProcessRaftDatetimeFoundationOwner
import build.raft.app.data.RaftDatetimeFoundationOwner
import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.RaftTimeFormatRuntime
import build.raft.app.data.RaftTimeZoneRuntime
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.raftOffsetMinutesForTimeZoneOrNull
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftTimeContextRefreshDelayMillis
import build.raft.app.settings.observe
import build.raft.app.thread.toRaftTimeCapabilities
import build.raft.app.toRaftTimeCapabilities
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Pager
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val LocalRaftTimeContextProvider = compositionLocalOf<RaftTimeContextProvider?> { null }

/**
 * Every page's base live time context (device zone, reactive 12h/24h preference), provided once by
 * [build.raft.app.base.BasePager], so a relative time ("resets tomorrow", "updated 1 minute ago")
 * on a page that provides no [LocalRaftTimeContextProvider] of its own, in a sheet or a card too,
 * resolves instead of reading "unknown time" (artin 11-05: fix it once, not page by page). Kept
 * apart from [LocalRaftTimeContextProvider] so a page's "inherited ?: own" check still sees only a
 * real host context. Read through [currentRaftTimeContextProvider].
 */
internal val LocalRaftPageBaseTimeContextProvider = compositionLocalOf<RaftTimeContextProvider?> { null }

/** The page's own time context when it has one, else the page base one. */
internal val currentRaftTimeContextProvider: RaftTimeContextProvider?
    @Composable get() = LocalRaftTimeContextProvider.current ?: LocalRaftPageBaseTimeContextProvider.current

/** [LocalRaftPageBaseTimeContextProvider] for one page; called by BasePager only. */
@Composable
internal fun ProvideRaftPageBaseTimeContext(pageVisibleTick: Int, content: @Composable () -> Unit) {
    val timeFormat = RaftTimeFormatRuntime.observe()
    val preferredTimeZone = RaftTimeZoneRuntime.observe()
    val capabilities =
        remember(timeFormat, preferredTimeZone) {
            RaftTimeCapabilities(
                localOffsetMinutes = ProcessRaftDatetimeFoundationOwner.localOffsetMinutesAt(RaftSystemTimeClock.nowEpochMillis(), 0),
                timeFormat = timeFormat,
                preferredTimeZoneId = preferredTimeZone,
            )
        }
    val provider = rememberLiveRaftTimeContext(capabilities = capabilities, pageVisibleTick = pageVisibleTick, active = true)
    CompositionLocalProvider(LocalRaftPageBaseTimeContextProvider provides provider, content = content)
}

@Stable
internal class RaftTimeContextProvider(initial: RaftTimeContext?) {
    var current by mutableStateOf(initial)
        private set
    var todayEpochDay by mutableStateOf(initial?.todayEpochDay)
        private set

    /**
     * Low-frequency date/clock context (`nowEpochMillis = null`): changes only on local midnight,
     * timezone/DST offset shift, or 12h/24h format change — never on 1-minute relative-time ticks.
     */
    var dateContext by mutableStateOf(initial?.copy(nowEpochMillis = null))
        private set

    fun update(value: RaftTimeContext?) {
        current = value
        todayEpochDay = value?.todayEpochDay
        val nextDate = value?.copy(nowEpochMillis = null)
        if (dateContext != nextDate) {
            dateContext = nextDate
        }
    }
}

internal data class RaftTimeCapabilities(
    val localOffsetMinutes: Int,
    val timeFormat: String,
    val preferredTimeZoneId: String? = null,
) {
    fun staticContext(): RaftTimeContext =
        RaftTimeContext(
            localOffsetMinutes = localOffsetMinutes,
            timeFormat = timeFormat,
            timeZoneId = preferredTimeZoneId,
        )

    fun contextAt(
        nowEpochMillis: Long,
        foundationOwner: RaftDatetimeFoundationOwner,
    ): RaftTimeContext {
        val resolvedOffset =
            preferredTimeZoneId?.let { raftOffsetMinutesForTimeZoneOrNull(it, nowEpochMillis) }
                ?: foundationOwner.localOffsetMinutesAt(
                    epochMillis = nowEpochMillis,
                    legacyOffsetMinutes = localOffsetMinutes,
                )
        val resolvedTimeZoneId = preferredTimeZoneId ?: foundationOwner.effectiveTimeZoneIdOrNull()
        return RaftTimeContext(
            localOffsetMinutes = resolvedOffset,
            timeFormat = timeFormat,
            timeZoneId = resolvedTimeZoneId,
        ).refreshedAt(nowEpochMillis)
    }
}

internal fun RaftTimeCapabilities.withRuntimePreferences(
    timeFormat: String,
    preferredTimeZoneId: String?,
    foundationOwner: RaftDatetimeFoundationOwner = ProcessRaftDatetimeFoundationOwner,
    nowEpochMillis: Long = RaftSystemTimeClock.nowEpochMillis(),
): RaftTimeCapabilities =
    copy(
        localOffsetMinutes =
            preferredTimeZoneId?.let { raftOffsetMinutesForTimeZoneOrNull(it, nowEpochMillis) }
                ?: if (this.preferredTimeZoneId != null) {
                    foundationOwner.localOffsetMinutesAt(nowEpochMillis, localOffsetMinutes)
                } else {
                    localOffsetMinutes
                },
        timeFormat = timeFormat,
        preferredTimeZoneId = preferredTimeZoneId,
    )

internal fun RaftTimeContext.toRaftTimeCapabilities(): RaftTimeCapabilities =
    RaftTimeCapabilities(
        localOffsetMinutes = localOffsetMinutes,
        timeFormat = timeFormat,
        preferredTimeZoneId = timeZoneId,
    )

internal fun interface RaftTimeClock {
    fun nowEpochMillis(): Long
}

private val RaftSystemTimeClock = RaftTimeClock(::defaultNowMillis)

@Composable
internal fun rememberLiveRaftTimeContext(
    capabilities: RaftTimeCapabilities?,
    pageVisibleTick: Int = 0,
    active: Boolean = true,
    clock: RaftTimeClock = RaftSystemTimeClock,
    foundationOwner: RaftDatetimeFoundationOwner = ProcessRaftDatetimeFoundationOwner,
): RaftTimeContextProvider {
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = remember(pager) { build.raft.app.base.Utils.bridgeModule(pager.pagerId) }
    val composeScope = rememberCoroutineScope()
    val provider = remember(capabilities, clock, foundationOwner) {
        RaftTimeContextProvider(capabilities?.contextAt(clock.nowEpochMillis(), foundationOwner))
    }
    DisposableEffect(pager, capabilities, pageVisibleTick, active, clock, foundationOwner) {
        val timeoutScheduler =
            RaftIndependentTimeoutScheduler(
                timerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
                dispatchCallback = { callback -> composeScope.launch { callback() } }
            )
        val controller =
            RaftTimeContextRefreshController(
                capabilities = capabilities,
                clock = clock,
                foundationOwner = foundationOwner,
                scheduleTimeout = timeoutScheduler::schedule,
                onRefresh = { refreshed ->
                    val previousDay = provider.current?.todayEpochDay
                    val previousOffsetMinutes = provider.current?.localOffsetMinutes
                    val refreshedDay = refreshed?.todayEpochDay
                    val refreshedOffsetMinutes = refreshed?.localOffsetMinutes
                    if (previousDay != null && refreshedDay != null && previousDay != refreshedDay) {
                        bridge.log(
                            "live_time_context_day_changed pagerId=${pager.pagerId} " +
                                "previousDay=$previousDay refreshedDay=$refreshedDay " +
                                "nowEpochMillis=${refreshed.nowEpochMillis}"
                        )
                    }
                    if (
                        previousOffsetMinutes != null &&
                        refreshedOffsetMinutes != null &&
                        previousOffsetMinutes != refreshedOffsetMinutes
                    ) {
                        bridge.log(
                            "live_time_context_offset_changed pagerId=${pager.pagerId} " +
                                "foundation=kuiklybase " +
                                "previousOffsetMinutes=$previousOffsetMinutes " +
                                "refreshedOffsetMinutes=$refreshedOffsetMinutes " +
                                "nowEpochMillis=${refreshed.nowEpochMillis}"
                        )
                    }
                    provider.update(refreshed)
                },
                onTimeoutScheduled = { generation, delayMillis, armedAt ->
                    bridge.log(
                        "live_time_context_timer_armed pagerId=${pager.pagerId} " +
                            "generation=$generation delayMillis=$delayMillis " +
                            "nowEpochMillis=$armedAt"
                    )
                },
                onTimeoutDelivered = { generation, deliveredAt ->
                    bridge.log(
                        "live_time_context_timer_delivered pagerId=${pager.pagerId} " +
                            "generation=$generation nowEpochMillis=$deliveredAt"
                    )
                }
            )
        // Observe the process foreground gate directly via a coroutine instead of collectAsState()
        // so Android's paused Recomposer on ON_STOP never blocks controller.stop() from cancelling
        // the 60-second background timer.
        val foregroundGateJob =
            composeScope.launch {
                RaftProcessForegroundGate.foreground.collect { foreground ->
                    if (active && foreground) {
                        controller.start()
                    } else {
                        controller.stop()
                    }
                }
            }
        onDispose {
            foregroundGateJob.cancel()
            controller.stop()
            timeoutScheduler.close()
        }
    }
    return provider
}

internal fun interface RaftTimeoutHandle {
    fun cancel()
}

internal class RaftIndependentTimeoutScheduler(
    private val timerScope: CoroutineScope,
    private val dispatchCallback: (() -> Unit) -> Unit,
    private val wait: suspend (Long) -> Unit = { delay(it) }
) {
    private val closed = atomic(false)

    fun schedule(delayMillis: Int, callback: () -> Unit): RaftTimeoutHandle {
        val active = atomic(true)
        val timerJob: Job =
            timerScope.launch {
                wait(delayMillis.toLong())
                if (!active.value || closed.value) return@launch
                dispatchCallback {
                    if (active.compareAndSet(expect = true, update = false) && !closed.value) {
                        callback()
                    }
                }
            }
        return RaftTimeoutHandle {
            active.value = false
            timerJob.cancel()
        }
    }

    fun close() {
        closed.value = true
        timerScope.cancel()
    }
}

internal class RaftTimeContextRefreshController(
    private val capabilities: RaftTimeCapabilities?,
    private val clock: RaftTimeClock,
    private val foundationOwner: RaftDatetimeFoundationOwner,
    private val scheduleTimeout: (Int, () -> Unit) -> RaftTimeoutHandle,
    onRefresh: (RaftTimeContext?) -> Unit,
    private val onTimeoutScheduled: (Long, Int, Long) -> Unit = { _, _, _ -> },
    private val onTimeoutDelivered: (Long, Long) -> Unit = { _, _ -> }
) {
    private val onRefresh = onRefresh
    private var running = false
    private var timeoutHandle: RaftTimeoutHandle? = null
    private var timeoutGeneration = 0L

    fun start() {
        if (running) return
        running = true
        refreshAndSchedule()
    }

    fun stop() {
        running = false
        timeoutHandle?.cancel()
        timeoutHandle = null
    }

    private fun refreshAndSchedule() {
        if (!running) return
        val now = clock.nowEpochMillis()
        onRefresh(capabilities?.contextAt(now, foundationOwner))
        val delayMillis =
            raftTimeContextRefreshDelayMillis(now)
                .coerceIn(1L, Int.MAX_VALUE.toLong())
                .toInt()
        timeoutGeneration += 1L
        val generation = timeoutGeneration
        onTimeoutScheduled(generation, delayMillis, now)
        timeoutHandle =
            scheduleTimeout(delayMillis) {
                timeoutHandle = null
                if (!running) return@scheduleTimeout
                onTimeoutDelivered(generation, clock.nowEpochMillis())
                refreshAndSchedule()
            }
    }
}
