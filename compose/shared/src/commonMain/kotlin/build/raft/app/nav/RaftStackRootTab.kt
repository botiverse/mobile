package build.raft.app.nav

import androidx.compose.runtime.staticCompositionLocalOf
import build.raft.app.HomeDestinationActivity
import build.raft.app.HomeDestinationDrafts
import build.raft.app.HomeDestinationSaved
import build.raft.app.HomeDestinationSearch
import build.raft.app.data.RaftRailAppPlacePrefix
import build.raft.app.raftAppShellLaunchTab
import build.raft.app.settings.AppShellInitialTabKey
import build.raft.app.settings.AppShellRailAppsKey
import build.raft.app.settings.AppShellRailArtifactsKey
import build.raft.app.settings.AppShellRailAssistantKey
import build.raft.app.settings.AppShellRailComputersKey
import build.raft.app.settings.AppShellRailDraftsKey
import build.raft.app.settings.AppShellRailSavedKey
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.settings.HOME_ACTIVITY_PAGE
import build.raft.app.shell.RaftShellDestination
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The app shell tab under a stack's pages (the stack's root page is the shell). The phone Settings
 * is a shell tab, not a page of its own, so a stack restored after process death needs it too:
 * Settings > About restored over Home would make Back skip Settings. The shell writes its selected
 * tab and allowlisted frame-trace surface here while a host provides [LocalRaftStackRootTab]; the
 * host saves [tab] beside the page keys and gives it back to the shell on restore
 * ([raftAppShellPageDataWithTab]), and reads [traceSurface] for `mobile.frames.nav_transition`
 * (`from_surface` / `to_surface`) without subscribing to Compose snapshot state.
 */
class RaftStackRootTab {
    var tab: String? = null
    var traceSurface: String? = null
}

/** Provided by a host that draws the shell as a stack's root page; null elsewhere (no-op). */
val LocalRaftStackRootTab = staticCompositionLocalOf<RaftStackRootTab?> { null }

/**
 * The shell's pageData opening on [tab] (the shell's own launch tab key): unchanged for a missing,
 * unknown or Home tab.
 */
fun raftAppShellPageDataWithTab(pageData: JsonObject, tab: String?): JsonObject {
    val launchTab = tab?.let(::raftAppShellLaunchTab)
    if (launchTab == null || launchTab == "home") return pageData
    return JsonObject(pageData + (AppShellInitialTabKey to JsonPrimitive(launchTab)))
}

/** Typed [RaftShellDestination] trace surface projection (`mobile.frames.nav_transition`). */
internal fun appShellTraceSurfaceOf(
    destination: RaftShellDestination,
    mobileAppTabVisible: Boolean = false,
): String = destination.traceSurface(mobileAppTabVisible = mobileAppTabVisible)

/**
 * Allowlisted frame-metrics surface (`mobile.frames.nav_transition` `from_surface` / `to_surface`)
 * for `compose_slock_app_shell` (#proj-mobile:#685). Never includes user, server, channel or
 * third-party app client IDs (`app:<clientId>` collapses to `"app_tab"`).
 */
fun appShellTraceSurfaceOf(
    selectedTab: String?,
    selectedHomeDestination: String? = null,
    railInlineSecondaryDestination: String? = null,
    mobileAppTabVisible: Boolean = false,
): String? {
    if (mobileAppTabVisible) return "app_tab"
    val railInline = railInlineSecondaryDestination?.trim().orEmpty()
    if (railInline.isNotEmpty()) {
        return when (railInline) {
            AppShellRailSearchKey -> "search"
            AppShellRailSavedKey -> "saved"
            AppShellRailDraftsKey -> "drafts"
            AppShellRailComputersKey -> "computers"
            AppShellRailAppsKey -> "apps"
            AppShellRailArtifactsKey -> "artifacts"
            AppShellRailAssistantKey -> "assistant"
            else -> "other"
        }
    }
    val rawTab = selectedTab?.trim().orEmpty()
    if (rawTab.isEmpty()) return null
    if (rawTab.startsWith(RaftRailAppPlacePrefix)) return "app_tab"
    return when (rawTab) {
        "home" -> {
            val homeDest = selectedHomeDestination?.trim().orEmpty()
            when {
                homeDest.isEmpty() -> "home"
                homeDest == HomeDestinationActivity -> "activity"
                homeDest == HomeDestinationSaved -> "saved"
                homeDest == HomeDestinationSearch -> "search"
                homeDest == HomeDestinationDrafts -> "drafts"
                else -> "other"
            }
        }
        "activity", "inbox", "home_activity", HOME_ACTIVITY_PAGE -> "activity"
        "tasks" -> "tasks"
        "search" -> "search"
        "saved" -> "saved"
        "drafts" -> "drafts"
        "artifacts" -> "artifacts"
        "members" -> "members"
        "computers" -> "computers"
        "apps" -> "apps"
        "assistant" -> "assistant"
        "more" -> "more"
        "settings" -> "settings"
        else -> "other"
    }
}

/**
 * Initial shell trace surface from `pageData[AppShellInitialTabKey]` (or `"home"` when absent)
 * for hosts seeding [RaftStackRootTab.traceSurface] before the shell's first effect runs.
 */
fun appShellInitialTraceSurfaceOf(pageData: JsonObject): String =
    appShellTraceSurfaceOf(
        selectedTab =
            (pageData[AppShellInitialTabKey] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
                ?: "home",
    ) ?: "home"

/** Seeds [RaftStackRootTab.tab] and [RaftStackRootTab.traceSurface] from initial/restored shell pageData. */
fun RaftStackRootTab.seedFromShellPageData(pageData: JsonObject) {
    val rawTab =
        (pageData[AppShellInitialTabKey] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    tab = rawTab
    traceSurface = appShellInitialTraceSurfaceOf(pageData)
}

/**
 * Per-window live trace surface for `compose_slock_app_shell` on hosts without a shared Compose
 * stack around pushed pages (iOS `UINavigationController`, keyed by `slockWindowId`). Plain map
 * guarded by a lock so tab switches never invalidate unrelated compositions.
 */
internal object RaftAppShellTraceSurfaceRegistry {
    private val lock = SynchronizedObject()
    private val surfacesByWindowId = HashMap<String, String>()

    fun publish(windowId: String?, surface: String?) {
        val key = windowId?.trim().orEmpty()
        if (key.isEmpty()) return
        synchronized(lock) {
            if (surface.isNullOrBlank()) {
                surfacesByWindowId.remove(key)
            } else {
                surfacesByWindowId[key] = surface
            }
        }
    }

    fun surfaceForWindow(windowId: String?): String? {
        val key = windowId?.trim().orEmpty()
        if (key.isEmpty()) return null
        return synchronized(lock) { surfacesByWindowId[key] }
    }

    fun forget(windowId: String?) {
        val key = windowId?.trim().orEmpty()
        if (key.isEmpty()) return
        synchronized(lock) { surfacesByWindowId.remove(key) }
    }

    fun clearForTests() {
        synchronized(lock) { surfacesByWindowId.clear() }
    }
}
