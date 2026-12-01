package build.raft.app.settings

import build.raft.app.AuthenticatedProductPager
import build.raft.app.AuthenticatedProductRoute
import build.raft.app.shell.RAFT_SHELL_INSTANCE_ID
import build.raft.app.shell.RAFT_SHELL_SERVER_ID
import build.raft.app.data.SharedSettingsDestination
import build.raft.app.matches
import build.raft.app.optLong
import build.raft.app.optString
import build.raft.app.settings.matches
import build.raft.app.thread.key
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.compat.pager.Page
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.Pager

const val SETTINGS_NATIVE_DETAIL_PAGE = "compose_settings_native_detail"

internal const val SETTINGS_NATIVE_DETAIL_PAGE_KEY = "settingsPage"
internal const val SETTINGS_NATIVE_DETAIL_ITEM_ID = "settingsItemId"
internal const val SETTINGS_NATIVE_DETAIL_AUTO_CLOSE_MS = "settingsAutoCloseMs"

private const val SETTINGS_NATIVE_DETAIL_MAX_AUTO_CLOSE_MS = 10 * 60 * 1_000L
private val SettingsNativeDetailLocalFeatureOverrideKey = Regex("^[a-z][a-z0-9_]{2,95}$")

internal enum class SettingsNativeDetailPage(
    val key: String,
    val storeDestination: SharedSettingsDestination,
) {
    LanguageRegion("language-region", SharedSettingsDestination.LanguageRegion),
    Appearance("appearance", SharedSettingsDestination.Appearance),
    Notifications("notifications", SharedSettingsDestination.Notifications),
    /**
     * Voice dictation (web Settings › Voice dictation, slock #17796): the account's personal
     * dictation dictionary (#wg-live:#47). It reads its own store, not a settings snapshot;
     * Language & region's (account-level) is the nearest.
     */
    VoiceDictation("voice-dictation", SharedSettingsDestination.LanguageRegion),
    /**
     * The member's own look on the current server (web Settings > Theme). It loads no settings
     * snapshot of its own; Appearance's is the nearest (the server theme reads the stored session).
     */
    Theme("theme", SharedSettingsDestination.Appearance),
    /**
     * How the current server notifies the member (web Settings > On {server} > Notifications,
     * `CurrentServerNotificationsCard`): the server's notification level alone. It reads the
     * Notifications snapshot, which holds that level.
     */
    ServerNotifications("server-notifications", SharedSettingsDestination.Notifications),
    Server("server", SharedSettingsDestination.Server),
    About("about", SharedSettingsDestination.About),
    Developer("developer", SharedSettingsDestination.Developer),
    OpenSourceLicenses("open-source-licenses", SharedSettingsDestination.OpenSourceLicenses),
    ApiEnvironment("api-environment", SharedSettingsDestination.Developer),
    Diagnostics("diagnostics", SharedSettingsDestination.Diagnostics),
    LocalFeatureOverrides("local-feature-overrides", SharedSettingsDestination.Diagnostics),
    LocalFeatureOverride("local-feature-override", SharedSettingsDestination.Diagnostics),
    ;

    companion object {
        /**
         * The former Settings > Mobile page (gone in 1.27.0, its rows are under Appearance): an old
         * link or restored route to it opens Appearance.
         */
        internal const val LegacyMobileKey = "mobile"

        fun fromKey(key: String): SettingsNativeDetailPage? {
            val trimmed = key.trim()
            if (trimmed == LegacyMobileKey) return Appearance
            return entries.firstOrNull { page -> page.key == trimmed }
        }
    }
}

internal val settingsNativeDetailPageKeys: Set<String> =
    SettingsNativeDetailPage.entries.mapTo(linkedSetOf()) { page -> page.key }

internal data class SettingsNativeDetailLaunchIntent(
    val autoCloseMs: Long = 0L,
)

internal class SettingsNativeDetailRoute private constructor(
    val page: SettingsNativeDetailPage,
    val itemId: String? = null,
    val launchIntent: SettingsNativeDetailLaunchIntent = SettingsNativeDetailLaunchIntent(),
) {
    companion object {
        fun create(
            page: SettingsNativeDetailPage,
            itemId: String? = null,
            launchIntent: SettingsNativeDetailLaunchIntent = SettingsNativeDetailLaunchIntent(),
        ): SettingsNativeDetailRoute? {
            val normalizedItemId =
                itemId
                    ?.trim()
                    ?.takeIf {
                        page == SettingsNativeDetailPage.LocalFeatureOverride &&
                            it.matches(SettingsNativeDetailLocalFeatureOverrideKey)
                    }
            if (page == SettingsNativeDetailPage.LocalFeatureOverride && normalizedItemId == null) {
                return null
            }
            return SettingsNativeDetailRoute(
                page = page,
                itemId = normalizedItemId,
                launchIntent =
                    launchIntent.takeIf { page == SettingsNativeDetailPage.Diagnostics }
                        ?: SettingsNativeDetailLaunchIntent(),
            )
        }
    }
}

internal suspend fun runSettingsNativeDetailLaunchSequence(
    route: SettingsNativeDetailRoute,
    loadPageContent: suspend () -> Unit,
    waitForAutoClose: suspend (Long) -> Unit,
    closePage: () -> Unit,
) {
    loadPageContent()
    route.launchIntent.autoCloseMs.takeIf { it > 0L }?.let { delayMs ->
        waitForAutoClose(delayMs)
        closePage()
    }
}

@Page(SETTINGS_NATIVE_DETAIL_PAGE, supportInLocal = true)
internal class ComposeSettingsNativeDetailPage :
    AuthenticatedProductPager(AuthenticatedProductRoute.SettingsNativeDetail) {
    override fun willInit() {
        super.willInit()
        setAuthenticatedContent { SettingsNativeDetailScreen() }
    }
}

internal fun settingsNativeDetailPageData(
    page: SettingsNativeDetailPage,
    storeScope: RaftShellStoreScope,
    itemId: String? = null,
    launchIntent: SettingsNativeDetailLaunchIntent = SettingsNativeDetailLaunchIntent(),
    /** A search result's setting to open the page at (scrolled to and located). */
    anchor: SettingsSearchAnchorRequest? = null,
): JSONObject? {
    val route = SettingsNativeDetailRoute.create(page, itemId, launchIntent) ?: return null
    return JSONObject().apply {
        putSettingsSearchAnchor(anchor)
        put("pageName", SETTINGS_NATIVE_DETAIL_PAGE)
        put(SETTINGS_NATIVE_DETAIL_PAGE_KEY, route.page.key)
        route.itemId?.let { put(SETTINGS_NATIVE_DETAIL_ITEM_ID, it) }
        put(RAFT_SHELL_INSTANCE_ID, storeScope.shellInstanceId)
        storeScope.initialServerId?.let { put(RAFT_SHELL_SERVER_ID, it) }
        if (route.page == SettingsNativeDetailPage.Diagnostics) {
            route.launchIntent.autoCloseMs
                .coerceIn(0L, SETTINGS_NATIVE_DETAIL_MAX_AUTO_CLOSE_MS)
                .takeIf { it > 0L }
                ?.let { put(SETTINGS_NATIVE_DETAIL_AUTO_CLOSE_MS, it) }
        }
    }
}

internal fun settingsNativeDetailRoute(params: JSONObject): SettingsNativeDetailRoute? {
    val page =
        SettingsNativeDetailPage.fromKey(
            params.optString(SETTINGS_NATIVE_DETAIL_PAGE_KEY),
        ) ?: return null
    val itemId =
        params
            .optString(SETTINGS_NATIVE_DETAIL_ITEM_ID)
            .trim()
            .takeIf {
                page == SettingsNativeDetailPage.LocalFeatureOverride &&
                    it.matches(SettingsNativeDetailLocalFeatureOverrideKey)
            }
    if (page == SettingsNativeDetailPage.LocalFeatureOverride && itemId == null) return null
    val launchIntent =
        if (page == SettingsNativeDetailPage.Diagnostics) {
            SettingsNativeDetailLaunchIntent(
                autoCloseMs =
                    params.optLong(SETTINGS_NATIVE_DETAIL_AUTO_CLOSE_MS, 0L)
                        .coerceIn(0L, SETTINGS_NATIVE_DETAIL_MAX_AUTO_CLOSE_MS),
            )
        } else {
            SettingsNativeDetailLaunchIntent()
        }
    return SettingsNativeDetailRoute.create(
        page = page,
        itemId = itemId,
        launchIntent = launchIntent,
    )
}

internal fun Pager.openSettingsNativeDetailPage(
    page: SettingsNativeDetailPage,
    storeScope: RaftShellStoreScope,
    itemId: String? = null,
    launchIntent: SettingsNativeDetailLaunchIntent = SettingsNativeDetailLaunchIntent(),
    anchor: SettingsSearchAnchorRequest? = null,
): Boolean {
    val pageData =
        settingsNativeDetailPageData(
            page = page,
            storeScope = storeScope,
            itemId = itemId,
            launchIntent = launchIntent,
            anchor = anchor,
        ) ?: return false
    acquireModule<RouterModule>(RouterModule.MODULE_NAME).openPage(SETTINGS_NATIVE_DETAIL_PAGE, pageData)
    return true
}

internal fun settingsStandalonePageData(
    pageName: String,
    storeScope: RaftShellStoreScope,
    anchor: SettingsSearchAnchorRequest? = null,
): JSONObject =
    JSONObject().apply {
        put("pageName", pageName)
        putSettingsSearchAnchor(anchor)
        put(RAFT_SHELL_INSTANCE_ID, storeScope.shellInstanceId)
        storeScope.initialServerId?.let { put(RAFT_SHELL_SERVER_ID, it) }
    }

internal fun Pager.openSettingsAccountPage(storeScope: RaftShellStoreScope, anchor: SettingsSearchAnchorRequest? = null) {
    acquireModule<RouterModule>(RouterModule.MODULE_NAME)
        .openPage(SETTINGS_ACCOUNT_PAGE, settingsStandalonePageData(SETTINGS_ACCOUNT_PAGE, storeScope, anchor))
}

internal fun Pager.openSettingsStoragePage(storeScope: RaftShellStoreScope) {
    acquireModule<RouterModule>(RouterModule.MODULE_NAME)
        .openPage(SETTINGS_STORAGE_PAGE, settingsStandalonePageData(SETTINGS_STORAGE_PAGE, storeScope))
}
