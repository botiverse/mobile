package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// Post-dictation feedback prompt cooldown & sampling state machine (`voice_feedback_sample_v0`,
// `#wg-live:0cf4c42b`, 1:1 parity with web).

/** Hard cooldown after 👍/👎 submission or manual ✕ dismissal (15 minutes). Never overridden by edit/abandon signals. */
@RaftCoreInternalApi
const val VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS: Long = 15 * 60 * 1_000L

/** Soft cooldown window after a 10 s untouched auto-dismiss (5 minutes). */
@RaftCoreInternalApi
const val VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS: Long = 5 * 60 * 1_000L

/** Number of subsequent qualifying dictation outcomes before re-showing inside a soft window. */
@RaftCoreInternalApi
const val VOICE_DICTATION_FEEDBACK_SOFT_SKIP_DICTATIONS: Int = 3

/** Minimum edit ratio (`editRatio > 0.15`) that qualifies for the single early trigger per soft window. */
@RaftCoreInternalApi
const val VOICE_DICTATION_FEEDBACK_EARLY_EDIT_RATIO_THRESHOLD: Double = 0.15

/** Untouched collapsed floating pill auto-dismiss delay (10 seconds -> enters soft window). */
@RaftCoreInternalApi
const val VOICE_DICTATION_FEEDBACK_AUTO_DISMISS_MS: Long = 10_000L

/** Post-submission "Thanks for the feedback." auto-dismiss delay (1.5 seconds). */
@RaftCoreInternalApi
const val VOICE_DICTATION_FEEDBACK_THANKS_DISMISS_MS: Long = 1_500L

/** Bounded tolerance for minor NTP backward clock drift before treating persisted future timestamps as clock skew. */
private const val VOICE_DICTATION_FEEDBACK_CLOCK_SKEW_TOLERANCE_MS: Long = 60_000L

/** Persisted snapshot of [VoiceDictationFeedbackThrottle]. */
@RaftCoreInternalApi
data class VoiceDictationFeedbackThrottleState(
    val hardCooldownUntilMs: Long = 0L,
    val softCooldownUntilMs: Long = 0L,
    val completedSinceAutoDismiss: Int = 0,
    val earlyTriggerUsedInWindow: Boolean = false,
)

/** Storage seam for [VoiceDictationFeedbackThrottle] so cooldown survives channel switches and app restarts. */
@RaftCoreInternalApi
interface VoiceDictationFeedbackThrottleStore {
    fun read(): VoiceDictationFeedbackThrottleState

    fun write(state: VoiceDictationFeedbackThrottleState)

    fun clear()
}

/** Thread-safe in-memory [VoiceDictationFeedbackThrottleStore] (default for unit tests and fallback). */
@RaftCoreInternalApi
class InMemoryVoiceDictationFeedbackThrottleStore(
    initial: VoiceDictationFeedbackThrottleState = VoiceDictationFeedbackThrottleState(),
) : VoiceDictationFeedbackThrottleStore {
    private val lock = SynchronizedObject()
    private var state: VoiceDictationFeedbackThrottleState = initial

    override fun read(): VoiceDictationFeedbackThrottleState = synchronized(lock) { state }

    override fun write(state: VoiceDictationFeedbackThrottleState) {
        synchronized(lock) {
            this.state = state
        }
    }

    override fun clear() {
        synchronized(lock) {
            state = VoiceDictationFeedbackThrottleState()
        }
    }
}

@Serializable
private data class PersistedVoiceDictationFeedbackThrottleState(
    val hardCooldownUntilMs: Long = 0L,
    val softCooldownUntilMs: Long = 0L,
    val completedSinceAutoDismiss: Int = 0,
    val earlyTriggerUsedInWindow: Boolean = false,
)

/**
 * Durable [SharedPreferenceStore]-backed [VoiceDictationFeedbackThrottleStore], scoped per account
 * so switching channels/threads/servers or restarting the app preserves cooldown state while
 * accounts never leak cooldowns to each other.
 */
@RaftCoreInternalApi
class KeyValueVoiceDictationFeedbackThrottleStore(
    private val store: SharedPreferenceStore,
    accountId: String? = null,
) : VoiceDictationFeedbackThrottleStore {
    private val storageKey: String = voiceDictationFeedbackThrottleStorageKey(accountId)

    override fun read(): VoiceDictationFeedbackThrottleState {
        val encoded = runCatching { store.getString(storageKey) }.getOrNull() ?: return VoiceDictationFeedbackThrottleState()
        val parsed =
            runCatching {
                ThrottleJson.decodeFromString<PersistedVoiceDictationFeedbackThrottleState>(encoded)
            }.getOrNull() ?: return VoiceDictationFeedbackThrottleState()
        return VoiceDictationFeedbackThrottleState(
            hardCooldownUntilMs = parsed.hardCooldownUntilMs.coerceAtLeast(0L),
            softCooldownUntilMs = parsed.softCooldownUntilMs.coerceAtLeast(0L),
            completedSinceAutoDismiss = parsed.completedSinceAutoDismiss.coerceAtLeast(0),
            earlyTriggerUsedInWindow = parsed.earlyTriggerUsedInWindow,
        )
    }

    override fun write(state: VoiceDictationFeedbackThrottleState) {
        val defaultState = VoiceDictationFeedbackThrottleState()
        if (state == defaultState) {
            runCatching { store.putString(storageKey, null) }
            return
        }
        val persisted =
            PersistedVoiceDictationFeedbackThrottleState(
                hardCooldownUntilMs = state.hardCooldownUntilMs.coerceAtLeast(0L),
                softCooldownUntilMs = state.softCooldownUntilMs.coerceAtLeast(0L),
                completedSinceAutoDismiss = state.completedSinceAutoDismiss.coerceAtLeast(0),
                earlyTriggerUsedInWindow = state.earlyTriggerUsedInWindow,
            )
        val encoded = runCatching { ThrottleJson.encodeToString(persisted) }.getOrNull() ?: return
        runCatching { store.putString(storageKey, encoded) }
    }

    override fun clear() {
        runCatching { store.putString(storageKey, null) }
    }

    private companion object {
        val ThrottleJson =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
    }
}

private const val VOICE_DICTATION_FEEDBACK_THROTTLE_KEY_PREFIX = "voice:dictation:feedback_throttle:v1:"
private const val VOICE_DICTATION_FEEDBACK_THROTTLE_DEFAULT_ACCOUNT = "default"

private fun voiceDictationFeedbackThrottleStorageKey(accountId: String?): String {
    val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: VOICE_DICTATION_FEEDBACK_THROTTLE_DEFAULT_ACCOUNT
    return "$VOICE_DICTATION_FEEDBACK_THROTTLE_KEY_PREFIX$cleanAccount"
}

/**
 * Clears the persisted feedback throttle entry for [accountId] (invoked on explicit sign-out).
 * Never throws when no preference store is installed.
 */
@RaftCoreInternalApi
fun clearVoiceDictationFeedbackThrottle(
    accountId: String?,
    store: SharedPreferenceStore? = runCatching { raftSharedPreferenceStore() }.getOrNull(),
) {
    val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val prefStore = store ?: return
    runCatching {
        prefStore.putString(voiceDictationFeedbackThrottleStorageKey(cleanAccount), null)
    }
}

/**
 * Creates the default [VoiceDictationFeedbackThrottleStore]: backed by [raftSharedPreferenceStore]
 * when installed (surviving channel switches & app restarts), falling back to an isolated
 * [InMemoryVoiceDictationFeedbackThrottleStore] in tests where no app-scope KV store is installed.
 */
@RaftCoreInternalApi
fun createDefaultVoiceDictationFeedbackThrottleStore(
    accountId: String? = null,
    storeProvider: () -> SharedPreferenceStore? = { runCatching { raftSharedPreferenceStore() }.getOrNull() },
): VoiceDictationFeedbackThrottleStore {
    val prefStore = runCatching { storeProvider() }.getOrNull()
    return if (prefStore != null) {
        KeyValueVoiceDictationFeedbackThrottleStore(store = prefStore, accountId = accountId)
    } else {
        InMemoryVoiceDictationFeedbackThrottleStore()
    }
}

/**
 * Pure deterministic cooldown & sampling controller for the post-dictation feedback overlay:
 * - First-ever qualifying dictation outcome -> eligible to show.
 * - 👍/👎 submit or manual ✕ dismiss -> 15-minute hard cooldown (`VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS`),
 *   strictly suppressing all prompts regardless of `editRatio`, `abandoned`, or `reRecorded`.
 * - 10 s untouched auto-dismiss -> soft window requiring 3 subsequent qualifying dictations OR
 *   5 minutes (`VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS`), with at most ONE early trigger per
 *   soft window when `editRatio > 0.15`, `abandoned`, or `reRecorded`.
 */
@RaftCoreInternalApi
class VoiceDictationFeedbackThrottle(
    private val store: VoiceDictationFeedbackThrottleStore = InMemoryVoiceDictationFeedbackThrottleStore(),
    private val nowMillis: () -> Long = ::raftNowEpochMillis,
) {
    private val lock = SynchronizedObject()

    fun snapshot(): VoiceDictationFeedbackThrottleState = synchronized(lock) { store.read() }

    /**
     * Evaluates whether the feedback prompt should be shown for a terminal dictation outcome
     * (submitted, cleared/abandoned, or re-recorded) and advances persisted soft-window state.
     */
    fun shouldShowForOutcome(
        editRatio: Double?,
        abandoned: Boolean,
        reRecorded: Boolean,
        nowMs: Long = nowMillis(),
    ): Boolean =
        synchronized(lock) {
            var state = store.read()
            var dirty = false

            // 1. Hard cooldown strictly blocks all prompts (never overridden by edit/abandon/re-record).
            if (state.hardCooldownUntilMs > 0L) {
                val remainingHard = state.hardCooldownUntilMs - nowMs
                val maxValidHard =
                    VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS + VOICE_DICTATION_FEEDBACK_CLOCK_SKEW_TOLERANCE_MS
                if (remainingHard in 1L..maxValidHard) {
                    return@synchronized false
                }
                state = state.copy(hardCooldownUntilMs = 0L)
                dirty = true
            }

            // 2. Soft window entered after an untouched 10 s auto-dismiss.
            if (state.softCooldownUntilMs > 0L) {
                val remainingSoft = state.softCooldownUntilMs - nowMs
                val maxValidSoft =
                    VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS + VOICE_DICTATION_FEEDBACK_CLOCK_SKEW_TOLERANCE_MS
                if (remainingSoft <= 0L || remainingSoft > maxValidSoft) {
                    store.write(
                        state.copy(
                            softCooldownUntilMs = 0L,
                            completedSinceAutoDismiss = 0,
                            earlyTriggerUsedInWindow = false,
                        ),
                    )
                    return@synchronized true
                }

                val nextCompleted = state.completedSinceAutoDismiss.coerceAtLeast(0) + 1
                if (nextCompleted >= VOICE_DICTATION_FEEDBACK_SOFT_SKIP_DICTATIONS) {
                    store.write(
                        state.copy(
                            softCooldownUntilMs = 0L,
                            completedSinceAutoDismiss = 0,
                            earlyTriggerUsedInWindow = false,
                        ),
                    )
                    return@synchronized true
                }

                val hasEarlySignal =
                    (editRatio != null && editRatio.isFinite() && editRatio > VOICE_DICTATION_FEEDBACK_EARLY_EDIT_RATIO_THRESHOLD) ||
                        abandoned ||
                        reRecorded
                if (hasEarlySignal && !state.earlyTriggerUsedInWindow) {
                    store.write(
                        state.copy(
                            completedSinceAutoDismiss = nextCompleted,
                            earlyTriggerUsedInWindow = true,
                        ),
                    )
                    return@synchronized true
                }

                store.write(state.copy(completedSinceAutoDismiss = nextCompleted))
                return@synchronized false
            }

            if (dirty) {
                store.write(state)
            }
            true
        }

    /** Records a successful 👍/👎 feedback submission (starts 15-minute hard cooldown). */
    fun recordSubmitted(nowMs: Long = nowMillis()) {
        recordHardCooldown(nowMs)
    }

    /** Records a manual ✕ dismissal (starts 15-minute hard cooldown). */
    fun recordManualDismiss(nowMs: Long = nowMillis()) {
        recordHardCooldown(nowMs)
    }

    /**
     * Records an untouched 10 s auto-dismiss (enters 5-minute / 3-dictation soft window).
     * If this auto-dismiss occurred on an early-triggered prompt inside an active soft window,
     * preserves `earlyTriggerUsedInWindow = true` so consecutive edits cannot re-trigger repeatedly.
     */
    fun recordAutoDismiss(nowMs: Long = nowMillis()) {
        synchronized(lock) {
            val current = store.read()
            val remainingHard = current.hardCooldownUntilMs - nowMs
            val maxValidHard =
                VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS + VOICE_DICTATION_FEEDBACK_CLOCK_SKEW_TOLERANCE_MS
            if (current.hardCooldownUntilMs > 0L && remainingHard in 1L..maxValidHard) {
                return@synchronized
            }

            val remainingSoft = current.softCooldownUntilMs - nowMs
            val maxValidSoft =
                VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS + VOICE_DICTATION_FEEDBACK_CLOCK_SKEW_TOLERANCE_MS
            val inActiveSoftWindow = current.softCooldownUntilMs > 0L && remainingSoft in 1L..maxValidSoft
            val preserveEarlyUsed = inActiveSoftWindow && current.earlyTriggerUsedInWindow

            store.write(
                VoiceDictationFeedbackThrottleState(
                    hardCooldownUntilMs = 0L,
                    softCooldownUntilMs = nowMs + VOICE_DICTATION_FEEDBACK_SOFT_COOLDOWN_MS,
                    completedSinceAutoDismiss = 0,
                    earlyTriggerUsedInWindow = preserveEarlyUsed,
                ),
            )
        }
    }

    fun reset() {
        synchronized(lock) {
            store.clear()
        }
    }

    private fun recordHardCooldown(nowMs: Long) {
        synchronized(lock) {
            store.write(
                VoiceDictationFeedbackThrottleState(
                    hardCooldownUntilMs = nowMs + VOICE_DICTATION_FEEDBACK_HARD_COOLDOWN_MS,
                    softCooldownUntilMs = 0L,
                    completedSinceAutoDismiss = 0,
                    earlyTriggerUsedInWindow = false,
                ),
            )
        }
    }
}
