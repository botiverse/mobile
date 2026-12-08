package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Local-only non-PII preference key tracking whether this device has ever initiated voice
 * dictation (`#wg-live:#69`, parity with Web `VOICE_DICTATION_USED_STORAGE_KEY`).
 *
 * Carries no user ID, server ID, or token; never synced to the server.
 */
@RaftCoreInternalApi
const val VOICE_DICTATION_USED_STORAGE_KEY: String = "raft:voice-dictation:used:v1"

/**
 * Local-only non-PII marker repository gating passive `dictation_reusable_permit_v0` prewarm on
 * prior device dictation usage (`#wg-live:#69`, parity with Web `voiceDictationUsageMarker.ts`).
 *
 * - Fails closed (`false`) when local preference storage is unavailable, throws, or contains any
 *   value other than `"1"`, so never-used devices mint zero permits and open zero warm WebSockets
 *   on passive thread/composer mount.
 * - Keeps an in-memory cache + [StateFlow] and runs all preference reads and writes on
 *   [ioDispatcher] so Compose composition and mic-tap handlers never block the UI thread on disk
 *   I/O.
 */
@RaftCoreInternalApi
class VoiceDictationUsageMarkerRepository(
    private val storeProvider: () -> SharedPreferenceStore? = {
        runCatching { raftSharedPreferenceStore() }.getOrNull()
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val persistScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
) {
    private val lock = SynchronizedObject()
    private var loaded: Boolean = false
    private var markedInMemory: Boolean = false
    private val usedState = MutableStateFlow(false)

    /** Reactive in-memory view of whether this device has previously initiated voice dictation. */
    val hasUsedFlow: StateFlow<Boolean> = usedState.asStateFlow()

    /**
     * Non-blocking in-memory read of the cached usage marker (`false` until [ensureLoaded]
     * observes a persisted `"1"` or [markUsed] runs). Never touches disk.
     */
    fun hasUsedCached(): Boolean = usedState.value

    /**
     * Hydrates the marker once from local storage off the main thread on [ioDispatcher] and
     * returns whether this device has previously initiated voice dictation.
     *
     * Fails closed (`false`) when storage is unavailable or throws.
     */
    suspend fun ensureLoaded(): Boolean {
        val cached =
            synchronized(lock) {
                when {
                    markedInMemory -> true
                    loaded -> usedState.value
                    else -> null
                }
            }
        if (cached != null) return cached

        val readOutcome =
            withContext(ioDispatcher) {
                val store = runCatching { storeProvider() }.getOrNull() ?: return@withContext null
                runCatching { store.getString(VOICE_DICTATION_USED_STORAGE_KEY) == USED_VALUE }.getOrNull()
            }

        return synchronized(lock) {
            if (readOutcome != null) {
                loaded = true
            }
            val effective = markedInMemory || (readOutcome == true)
            usedState.value = effective
            effective
        }
    }

    /**
     * Records that this device has initiated voice dictation.
     *
     * Updates the in-memory cache and [hasUsedFlow] synchronously (zero main-thread I/O) and
     * persists `"1"` asynchronously on [ioDispatcher]. Returns `true` when this call transitioned
     * the cached state from unused (`false`) to used (`true`).
     */
    fun markUsed(): Boolean {
        val transitioned =
            synchronized(lock) {
                val wasUsed = usedState.value
                markedInMemory = true
                loaded = true
                usedState.value = true
                !wasUsed
            }
        if (transitioned) {
            persistScope.launch(ioDispatcher) {
                runCatching {
                    storeProvider()?.putString(VOICE_DICTATION_USED_STORAGE_KEY, USED_VALUE)
                }
            }
        }
        return transitioned
    }

    /** Test helper: clears both the in-memory cache and any persisted marker in local storage. */
    fun clearForTests() {
        synchronized(lock) {
            loaded = false
            markedInMemory = false
            usedState.value = false
        }
        runCatching {
            storeProvider()?.putString(VOICE_DICTATION_USED_STORAGE_KEY, null)
        }
    }

    private companion object {
        const val USED_VALUE = "1"
    }
}

/** Process-wide [VoiceDictationUsageMarkerRepository] backed by the local shared preference store. */
@RaftCoreInternalApi
object VoiceDictationUsageMarker {
    /** Tests may swap this for an isolated in-memory repository. */
    var repository: VoiceDictationUsageMarkerRepository = VoiceDictationUsageMarkerRepository()
}
