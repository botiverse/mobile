package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import build.raft.app.data.RuntimeAccountUsageKey
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeAccountUsageRefreshLoad
import build.raft.app.data.RuntimeAccountUsageRefreshReason
import build.raft.app.data.RuntimeAccountUsageRefreshState
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.data.defaultNowMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Web `TARGET_USAGE_FOLLOW_UP_DELAY_MS` (botiverse/slock #19332): same cadence as the Computer page's card. */
internal const val AGENT_MIGRATION_USAGE_FOLLOW_UP_DELAY_MILLIS: Long = 1_200L

/** Web `TARGET_USAGE_FOLLOW_UP_MAX_READS`: stops polling and reports timeout after ~25 s. */
internal const val AGENT_MIGRATION_USAGE_FOLLOW_UP_MAX_READS: Int = 21

/**
 * Manual usage refresh controller for the Move Agent dialog's Computer info card (web
 * `useTargetUsageRefresh`, botiverse/slock #19332).
 *
 * Runs the same manual check as the Computer detail page (`POST …/runtime-account-usage/:provider/refresh`,
 * `reason = "manual"`). A `Fresh` answer writes to [SharedRuntimeAccountUsageStore], whose
 * `cacheChanges` updates both the open info card and the target list row (and triggers an
 * eligibility re-read when newer). If a check is already running (server or client 2-minute
 * cooldown, or `Requested`), it polls the server cache with forced GETs until a newer reading, or
 * one younger than the 2-minute refresh window, lands.
 *
 * A settled failure (`Timeout`, `Failed`, `ComputerOffline`) is anchored to the `collectedAt`
 * shown when it happened, so if a newer reading lands from anywhere else, the stale error message
 * clears automatically.
 */
internal class AgentMigrationTargetUsageRefreshController(
    private val key: RuntimeAccountUsageKey,
    private val store: SharedRuntimeAccountUsageStore,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    private val onIdentityChanged: () -> Unit = {},
    private val onForbidden: () -> Unit = {},
    private val followUpDelayMillis: Long = AGENT_MIGRATION_USAGE_FOLLOW_UP_DELAY_MILLIS,
    private val followUpMaxReads: Int = AGENT_MIGRATION_USAGE_FOLLOW_UP_MAX_READS,
    private val nowMillis: () -> Long = ::defaultNowMillis,
) {
    private data class Outcome(
        val state: ComputerRuntimeUsageCheckState = ComputerRuntimeUsageCheckState.Idle,
        val aboutCollectedAt: String? = null,
    )

    private var outcome by mutableStateOf(Outcome())

    /** Increments on each answered manual check, flashing the card's "Updated …" line. */
    var answerFlash by mutableIntStateOf(0)
        private set

    private var latestCollectedAt: String? = null
    private var generation: Long = 0L
    private var activeJob: Job? = null

    /** Keeps the controller aware of the reading currently shown on the card. */
    fun syncDisplayedCollectedAt(collectedAt: String?) {
        latestCollectedAt = collectedAt
    }

    /**
     * The check state to display for [displayedCollectedAt]: clears a settled failure once a
     * different reading lands (matching web `useTargetUsageRefresh`).
     */
    fun effectiveCheckState(displayedCollectedAt: String?): ComputerRuntimeUsageCheckState {
        val current = outcome
        val settledFailure =
            current.state == ComputerRuntimeUsageCheckState.Timeout ||
                current.state == ComputerRuntimeUsageCheckState.Failed ||
                current.state == ComputerRuntimeUsageCheckState.ComputerOffline
        return if (settledFailure && current.aboutCollectedAt != displayedCollectedAt) {
            ComputerRuntimeUsageCheckState.Idle
        } else {
            current.state
        }
    }

    /** Starts a manual check (`reason = "manual"`). No-op while a check is already running. */
    fun refresh() {
        if (outcome.state == ComputerRuntimeUsageCheckState.Checking) return
        val runGeneration = ++generation
        activeJob?.cancel()
        val replacing = latestCollectedAt
        outcome = Outcome(ComputerRuntimeUsageCheckState.Checking, replacing)
        activeJob =
            scope.launch {
                val result = store.refresh(key, RuntimeAccountUsageRefreshReason.Manual)
                log("agent_migration_target_usage_refresh provider=${key.provider.wire} result=${result.diagnosticsLabel()}")
                if (generation != runGeneration) return@launch
                when (result) {
                    is RuntimeAccountUsageRefreshLoad.Done -> {
                        val answer = result.refresh
                        when (answer.state) {
                            RuntimeAccountUsageRefreshState.Fresh -> {
                                val snapshot = answer.snapshot
                                if (snapshot != null) {
                                    answered(snapshot.collectedAt)
                                } else {
                                    setState(ComputerRuntimeUsageCheckState.Timeout)
                                }
                            }
                            RuntimeAccountUsageRefreshState.Timeout -> setState(ComputerRuntimeUsageCheckState.Timeout)
                            RuntimeAccountUsageRefreshState.ComputerOffline -> setState(ComputerRuntimeUsageCheckState.ComputerOffline)
                            RuntimeAccountUsageRefreshState.Unsupported -> setState(ComputerRuntimeUsageCheckState.Idle)
                            RuntimeAccountUsageRefreshState.Requested,
                            RuntimeAccountUsageRefreshState.Cooldown -> pollForFollowUp(runGeneration, replacing)
                        }
                    }
                    RuntimeAccountUsageRefreshLoad.Forbidden -> {
                        setState(ComputerRuntimeUsageCheckState.Idle)
                        onForbidden()
                    }
                    is RuntimeAccountUsageRefreshLoad.Failed -> setState(ComputerRuntimeUsageCheckState.Failed)
                    RuntimeAccountUsageRefreshLoad.Superseded -> {
                        setState(ComputerRuntimeUsageCheckState.Idle)
                        onIdentityChanged()
                    }
                }
            }
    }

    /** Cancels any in-flight refresh wait or follow-up polling (e.g. when the card closes). */
    fun cancel() {
        generation += 1L
        activeJob?.cancel()
        activeJob = null
    }

    private suspend fun pollForFollowUp(runGeneration: Long, replacing: String?) {
        var reads = 0
        while (reads < followUpMaxReads) {
            delay(followUpDelayMillis)
            if (generation != runGeneration) return
            reads += 1
            val next = store.read(key, force = true)
            if (generation != runGeneration) return
            if (next is RuntimeAccountUsageLoad.Superseded) {
                setState(ComputerRuntimeUsageCheckState.Idle)
                onIdentityChanged()
                return
            }
            val available = (next as? RuntimeAccountUsageLoad.Loaded)?.read as? RuntimeAccountUsageRead.Available
            if (available != null && (available.snapshot.collectedAt != replacing || !computerRuntimeUsageCheckDue(next, nowMillis()))) {
                answered(available.snapshot.collectedAt)
                return
            }
        }
        if (generation == runGeneration) {
            setState(ComputerRuntimeUsageCheckState.Timeout)
        }
    }

    private fun answered(collectedAt: String?) {
        latestCollectedAt = collectedAt
        outcome = Outcome(ComputerRuntimeUsageCheckState.Idle, collectedAt)
        answerFlash += 1
    }

    private fun setState(state: ComputerRuntimeUsageCheckState) {
        outcome = Outcome(state, latestCollectedAt)
    }
}

private fun RuntimeAccountUsageRefreshLoad.diagnosticsLabel(): String =
    when (this) {
        is RuntimeAccountUsageRefreshLoad.Done -> refresh.state.wire
        RuntimeAccountUsageRefreshLoad.Forbidden -> "forbidden"
        is RuntimeAccountUsageRefreshLoad.Failed -> "failed:$code"
        RuntimeAccountUsageRefreshLoad.Superseded -> "superseded"
    }
