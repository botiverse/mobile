package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.AgentLiveWait
import build.raft.app.model.AgentLiveWaitBackground
import build.raft.app.model.AgentLiveWaitPhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow

/**
 * How long a `liveWait` holds without a newer frame: the server's `ACTIVITY_READ_STALE_SEC`
 * (botiverse/slock 32964a7e36, packages/server/src/services/agentOrchestrator.ts), past which its own
 * reads leave the snapshot out. A live agent's 60 s heartbeat brings a new one well before.
 */
@RaftCoreInternalApi const val ACTIVITY_READ_STALE_SEC: Long = 150L

private const val LiveWaitStaleMillis = ACTIVITY_READ_STALE_SEC * 1_000L
private const val LiveWaitMinuteMillis = 60_000L

/**
 * What one agent waits on now, ready to be worded (web `useLiveWaitWords`). Minutes are whole and
 * start at the first full one: 0 means "under a minute", which shows no time.
 *
 * There is no command text here on purpose: `liveWait` reaches every server member. The text of the
 * running call is only on the running turn's steps, which the server gives to the agent's creator and
 * the server's owners and admins: the `AgentActivityRecentStep` with the same `callId` as the
 * [AgentLiveWaitPhase.Tool].
 */
data class AgentLiveWaitView(
    val phase: AgentLiveWaitPhase?,
    /** Minutes since [phase] began. */
    val phaseMinutes: Long,
    /** Minutes a tool has printed nothing; 0 whenever the runtime does not report output. */
    val quietMinutes: Long,
    val background: AgentLiveWaitBackground?,
    /** Minutes since the oldest background task started. */
    val backgroundMinutes: Long,
    /** False: this runtime cannot report sub-agents, so their absence is not 0. */
    val subagentsReported: Boolean,
    /** The turn is over and only [background] is waited for. */
    val turnEnded: Boolean = false,
)

/** This wait as of [monotonicNowMs] (same clock as `receivedAtMonotonicMs`); null once it is stale. */
@RaftCoreInternalApi fun AgentLiveWait.viewAt(monotonicNowMs: Long): AgentLiveWaitView? {
    if (millisSinceReceipt(monotonicNowMs) > LiveWaitStaleMillis) return null
    fun minutesSince(startMs: Long?): Long = startMs?.let { ageMillis(it, monotonicNowMs) / LiveWaitMinuteMillis } ?: 0L
    return AgentLiveWaitView(
        phase = phase,
        phaseMinutes = minutesSince(phase?.sinceMs),
        quietMinutes = minutesSince(quietSinceMs()),
        background = background,
        backgroundMinutes = minutesSince(background?.oldestStartedAtMs()),
        subagentsReported = subagentsReported,
        turnEnded = turnEnded,
    )
}

/** [AgentLiveWait.viewAt] over time: a new value when a shown minute turns, then null once stale. */
@RaftCoreInternalApi fun AgentLiveWait.viewFlow(monotonicNowMillis: () -> Long): Flow<AgentLiveWaitView?> =
    flow {
        while (true) {
            val now = monotonicNowMillis()
            val view = viewAt(now)
            emit(view)
            if (view == null) return@flow
            delay(millisToNextChange(now))
        }
    }.distinctUntilChanged()

private fun AgentLiveWait.millisSinceReceipt(monotonicNowMs: Long): Long =
    (monotonicNowMs - receivedAtMonotonicMs).coerceAtLeast(0L)

/** Age of a server-clock [startMs]: the server's own difference when it sent this, plus the time since receipt. */
private fun AgentLiveWait.ageMillis(startMs: Long, monotonicNowMs: Long): Long =
    (serverNowMs - startMs).coerceAtLeast(0L) + millisSinceReceipt(monotonicNowMs)

private fun AgentLiveWait.millisToNextChange(monotonicNowMs: Long): Long {
    val untilStale = LiveWaitStaleMillis - millisSinceReceipt(monotonicNowMs) + 1L
    return listOfNotNull(phase?.sinceMs, quietSinceMs(), background?.oldestStartedAtMs())
        .map { start -> LiveWaitMinuteMillis - ageMillis(start, monotonicNowMs) % LiveWaitMinuteMillis }
        .fold(untilStale) { next, turn -> minOf(next, turn) }
}

private fun AgentLiveWait.quietSinceMs(): Long? = (phase as? AgentLiveWaitPhase.Tool)?.quietSinceMs

private fun AgentLiveWaitBackground.oldestStartedAtMs(): Long? =
    listOfNotNull(subagents, commands, remoteTasks).minOfOrNull { it.oldestStartedAtMs }
