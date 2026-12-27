package build.raft.app.nav

import build.raft.app.data.MOBILE_NAV3_STACK_FEATURE_FLAG_KEY
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.getBoolean
import build.raft.app.data.putBoolean
import kotlin.concurrent.Volatile

/**
 * The Navigation 3 page stack switch ([MOBILE_NAV3_STACK_FEATURE_FLAG_KEY]), decided once per app
 * process like the multi-window setting: the window structure must not change under open pages,
 * so a server or local change takes effect on the next app start.
 *
 * - Build default ([buildDefaultOn]): set by the Android host from BuildConfig.NAV3_STACK_DEFAULT_ON
 *   (on for release and Alpha builds since 1.19.1); off on other platforms.
 * - Server: every evaluation of the key (any server, the last one wins) is recorded here. Because
 *   `mobile_nav3_stack_v1` has `client_default_on = false` on the server, an omitted or default-off
 *   flag evaluates as `(enabled = false, variant = null)` and must NOT override [buildDefaultOn].
 *   An explicit remote kill-switch is signalled by enabling `mobile_nav3_stack_v1` with a kill
 *   variant (`"off"`, `"kill"`, or `"disabled"`, e.g. `clientPlatforms: ["mobile"]`, `enabled: true`,
 *   `variant: "off"`): that persists [KEY_SERVER_KILL] = true and reverts the device to
 *   multi-Activity on the next app start. Disabling or deleting the flag resets [KEY_SERVER_KILL]
 *   to false and restores the build default.
 * - Local: the developer setting [KEY_LOCAL_OVERRIDE]. Unset follows the server / build default;
 *   set on turns the stack on whatever the server says (including over [KEY_SERVER_KILL], for local
 *   debugging); set off turns the build default off (a non-kill server `true` can still turn it on).
 * - [launchDecision] reads them once; every later call in the process returns that first answer.
 */
object RaftNav3StackFlag {
    const val KEY_SERVER_LAST: String = "mobile:nav3_stack_v1:server_last"
    const val KEY_SERVER_KILL: String = "mobile:nav3_stack_v1:server_kill"
    const val KEY_LOCAL_OVERRIDE: String = "mobile:nav3_stack_v1:local_override"

    private val SERVER_KILL_VARIANTS: Set<String> = setOf("off", "kill", "disabled")

    /** The host's build default; set by the platform host before the first [launchDecision]. */
    @Volatile var buildDefaultOn: Boolean = false

    @Volatile private var decided: Boolean? = null

    /**
     * Stores a server evaluation of [key] when it is this flag's key (feature-flag observer).
     *
     * Enabling the flag with a kill variant (`"off"`, `"kill"`, or `"disabled"`) arms
     * [KEY_SERVER_KILL] and clears [KEY_SERVER_LAST]; any other evaluation clears [KEY_SERVER_KILL]
     * and stores [enabled] in [KEY_SERVER_LAST].
     */
    fun recordServerEvaluation(
        store: SharedPreferenceStore,
        key: String,
        enabled: Boolean,
        variant: String? = null,
    ) {
        if (key != MOBILE_NAV3_STACK_FEATURE_FLAG_KEY) return
        val isServerKill = enabled && variant?.trim()?.lowercase()?.let { it in SERVER_KILL_VARIANTS } == true
        val serverEnabled = enabled && !isServerKill
        if (store.getString(KEY_SERVER_KILL) != isServerKill.toString()) store.putBoolean(KEY_SERVER_KILL, isServerKill)
        if (store.getString(KEY_SERVER_LAST) != serverEnabled.toString()) store.putBoolean(KEY_SERVER_LAST, serverEnabled)
    }

    /** The developer switch as set: null when never touched (the build default applies). */
    fun localOverrideSetting(store: SharedPreferenceStore): Boolean? =
        when (store.getString(KEY_LOCAL_OVERRIDE)) {
            "true" -> true
            "false" -> false
            else -> null
        }

    /** What the developer switch shows: its setting, else the build default. */
    fun localOverride(store: SharedPreferenceStore, buildDefault: Boolean = buildDefaultOn): Boolean =
        localOverrideSetting(store) ?: buildDefault

    fun setLocalOverride(store: SharedPreferenceStore, enabled: Boolean) = store.putBoolean(KEY_LOCAL_OVERRIDE, enabled)

    /**
     * When [KEY_SERVER_KILL] is armed, off unless the local developer switch is explicitly set on.
     * Otherwise on when the local switch is set on, the last server evaluation is on, or the build
     * default is on and the local switch was not set off.
     */
    fun stored(store: SharedPreferenceStore, buildDefault: Boolean = buildDefaultOn): Boolean {
        val local = localOverrideSetting(store)
        if (store.getBoolean(KEY_SERVER_KILL, false)) return local == true
        return local == true || store.getBoolean(KEY_SERVER_LAST, false) || (buildDefault && local != false)
    }

    /** This process's answer: [stored] at the first call (failures read off), unchanged after. */
    fun launchDecision(store: () -> SharedPreferenceStore): Boolean =
        decided ?: (runCatching { stored(store()) }.getOrDefault(false)).also { decided = it }

    /** Unit tests only: forget the process decision. */
    internal fun resetForTests() {
        decided = null
        buildDefaultOn = false
    }
}
