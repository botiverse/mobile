package build.raft.app.settings

import build.raft.app.compat.pager.Pager
import build.raft.app.data.AppLocale
import build.raft.app.data.FEISHU_BRIDGE_FEATURE_FLAG_KEY
import build.raft.app.data.SLACK_BRIDGE_FEATURE_FLAG_KEY
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StoredAuthSession
import build.raft.app.model.ServerId
import build.raft.app.sharedSettingsHostShellWebUrl

// IM Bridges is the web's Settings section (botiverse/slock packages/web/src/components/settings/
// IMBridgesSettingsSection.tsx, `/settings/im-bridges`) in the Settings web page, like
// Administration: the Slack and Feishu connections are flows the web owns. The row is shown only
// while one provider is on for the server ([settingsImBridgesEnabled]).
internal fun Pager.openSettingsImBridgesPage(storeScope: build.raft.app.data.RaftShellStoreScope) {
    openSettingsWebViewPage(SettingsWebViewSurface.ImBridges, storeScope)
}

internal val settingsImBridgesWebViewSpec =
    StandaloneSettingsWebViewSpec(
        surface = SettingsWebViewSurface.ImBridges,
        buildWebUrl = ::settingsImBridgesWebViewUrl,
    )

internal fun settingsImBridgesWebViewUrl(
    webBaseUrl: String?,
    session: StoredAuthSession?,
    localeTag: String = AppLocale.Default.languageTag
): String {
    val path = standaloneSettingsServerSlug(session)
        ?.takeIf { it.isNotBlank() }
        ?.let { "s/$it/settings/im-bridges" }
        ?: "settings/im-bridges"
    return sharedSettingsHostShellWebUrl(
        webUrl = webBaseUrl,
        path = path,
        extraQueryParameters = listOf("lang" to localeTag)
    )
}

/**
 * Whether Settings shows IM Bridges for [serverId] (web `imBridgeProviders.ts`
 * `imBridgesSurfaceGate`, `useIMBridgesSurfaceGate`): any provider on for the server.
 * - Slack: the server's `slack_bridge_v0` evaluated on, for every role (the web section itself
 *   limits management to `manageIntegrations`).
 * - Feishu: the server's `feishu_bridge_v0` evaluated on, and never for a Guest (web
 *   `feishuBridgeGate`: the server refuses guests the Feishu state); a role not known yet counts
 *   as off, as a flag still loading does.
 * Off with no server or before a flag resolves.
 */
internal fun settingsImBridgesEnabled(flags: SharedServerFeatureFlags, serverId: String?, serverRole: String? = null): Boolean {
    val id = serverId?.trim()?.takeIf { it.isNotBlank() } ?: return false
    val server = ServerId(id)
    if (flags.isEnabled(server, SLACK_BRIDGE_FEATURE_FLAG_KEY)) return true
    return settingsFeishuBridgeRoleAllows(serverRole) && flags.isEnabled(server, FEISHU_BRIDGE_FEATURE_FLAG_KEY)
}

/** Web `feishuBridgeGate`'s role half: a known role that is not `guest`. */
internal fun settingsFeishuBridgeRoleAllows(serverRole: String?): Boolean {
    val role = serverRole?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    return role != "guest"
}
