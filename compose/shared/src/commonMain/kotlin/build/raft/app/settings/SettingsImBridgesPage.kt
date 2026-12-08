package build.raft.app.settings

import build.raft.app.compat.pager.Pager
import build.raft.app.data.AppLocale
import build.raft.app.data.FEISHU_BRIDGE_FEATURE_FLAG_KEY
import build.raft.app.data.IM_BRIDGE_PROVIDER_FEISHU
import build.raft.app.data.IM_BRIDGE_PROVIDER_SLACK
import build.raft.app.data.SLACK_BRIDGE_FEATURE_FLAG_KEY
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StoredAuthSession
import build.raft.app.model.ServerId
import build.raft.app.sharedSettingsHostShellWebUrl

/**
 * Anchor on `/settings/im-bridges/feishu` for the `im:message.group_msg` statement
 * (`slock` `IM_BRIDGE_CONNECTION_SECTION_ANCHORS.groupMsgStatement`).
 */
internal const val SETTINGS_IM_BRIDGES_FEISHU_STATEMENT_ANCHOR: String = "im-bridge-feishu-statement"

/**
 * A specific section on a provider's connection page that a link can open at (`ImBridgeConnectionSection`).
 */
internal enum class ImBridgeConnectionSection(val wireName: String, val anchor: String) {
    GroupMsgStatement(wireName = "groupMsgStatement", anchor = SETTINGS_IM_BRIDGES_FEISHU_STATEMENT_ANCHOR),
    ;

    companion object {
        fun fromWire(value: String?): ImBridgeConnectionSection? {
            val normalized = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.wireName == normalized || it.anchor == normalized }
        }
    }
}

private val IM_BRIDGE_PROVIDER_SEGMENT_REGEX = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")

internal fun sanitizeImBridgeProviderSegment(provider: String?): String? =
    provider?.trim()?.lowercase()?.takeIf { IM_BRIDGE_PROVIDER_SEGMENT_REGEX.matches(it) }

/** Connection page path relative to `/settings/im-bridges/` (`imBridgeConnectionPath`). */
internal fun imBridgeConnectionPath(
    provider: String,
    section: ImBridgeConnectionSection? = null,
): String {
    val clean = sanitizeImBridgeProviderSegment(provider) ?: provider.trim().lowercase()
    return if (section != null) "$clean#${section.anchor}" else clean
}

// IM Bridges is the web's Settings section (botiverse/slock packages/web/src/components/settings/
// IMBridgesSettingsSection.tsx, `/settings/im-bridges`) in the Settings web page, like
// Administration: the Slack and Feishu connections are flows the web owns. The row is shown only
// while one provider is on for the server ([settingsImBridgesEnabled]).
internal fun Pager.openSettingsImBridgesPage(
    storeScope: build.raft.app.data.RaftShellStoreScope,
    provider: String? = null,
    section: ImBridgeConnectionSection? = null,
) {
    openSettingsWebViewPage(
        surface = SettingsWebViewSurface.ImBridges,
        storeScope = storeScope,
        imBridgeProvider = sanitizeImBridgeProviderSegment(provider),
        imBridgeSection = section?.wireName,
    )
}

internal val settingsImBridgesWebViewSpec: StandaloneSettingsWebViewSpec =
    StandaloneSettingsWebViewSpec(
        surface = SettingsWebViewSurface.ImBridges,
        buildWebUrl = { webBaseUrl, session, localeTag ->
            settingsImBridgesWebViewUrl(webBaseUrl, session, localeTag)
        },
    )

internal fun settingsImBridgesWebViewSpec(
    provider: String? = null,
    section: ImBridgeConnectionSection? = null,
): StandaloneSettingsWebViewSpec {
    val cleanProvider = sanitizeImBridgeProviderSegment(provider)
    if (cleanProvider == null && section == null) return settingsImBridgesWebViewSpec
    return settingsImBridgesWebViewSpec.copy(
        buildWebUrl = { webBaseUrl, session, localeTag ->
            settingsImBridgesWebViewUrl(
                webBaseUrl = webBaseUrl,
                session = session,
                localeTag = localeTag,
                provider = cleanProvider,
                section = section,
            )
        },
    )
}

internal fun settingsImBridgesWebViewUrl(
    webBaseUrl: String?,
    session: StoredAuthSession?,
    localeTag: String = AppLocale.Default.languageTag,
    provider: String? = null,
    section: ImBridgeConnectionSection? = null,
): String {
    val cleanProvider = sanitizeImBridgeProviderSegment(provider)
    val suffix = if (cleanProvider != null) "settings/im-bridges/$cleanProvider" else "settings/im-bridges"
    val path =
        standaloneSettingsServerSlug(session)
            ?.takeIf { it.isNotBlank() }
            ?.let { "s/$it/$suffix" }
            ?: suffix
    val url =
        sharedSettingsHostShellWebUrl(
            webUrl = webBaseUrl,
            path = path,
            extraQueryParameters = listOf("lang" to localeTag),
        )
    return if (cleanProvider != null && section != null) "$url#${section.anchor}" else url
}

/**
 * The IM bridge providers enabled on [serverId] for [serverRole], in canonical display order
 * (`web` `imBridgeProviders.ts` `imBridgesSurfaceGate`, `useIMBridgesSurfaceGate`):
 * - `slack`: `slack_bridge_v0` on for the server (any role).
 * - `feishu`: `feishu_bridge_v0` on for the server, and never for a Guest or unknown role.
 */
internal fun settingsImBridgesEnabledProviders(
    flags: SharedServerFeatureFlags,
    serverId: String?,
    serverRole: String? = null,
): List<String> {
    val id = serverId?.trim()?.takeIf { it.isNotBlank() } ?: return emptyList()
    val server = ServerId(id)
    return buildList {
        if (flags.isEnabled(server, SLACK_BRIDGE_FEATURE_FLAG_KEY)) {
            add(IM_BRIDGE_PROVIDER_SLACK)
        }
        if (settingsFeishuBridgeRoleAllows(serverRole) && flags.isEnabled(server, FEISHU_BRIDGE_FEATURE_FLAG_KEY)) {
            add(IM_BRIDGE_PROVIDER_FEISHU)
        }
    }
}

/**
 * Whether Settings shows IM Bridges for [serverId] (web `imBridgeProviders.ts`
 * `imBridgesSurfaceGate`, `useIMBridgesSurfaceGate`): any provider on for the server.
 */
internal fun settingsImBridgesEnabled(
    flags: SharedServerFeatureFlags,
    serverId: String?,
    serverRole: String? = null,
): Boolean = settingsImBridgesEnabledProviders(flags, serverId, serverRole).isNotEmpty()

/** Web `feishuBridgeGate`'s role half: a known role that is not `guest`. */
internal fun settingsFeishuBridgeRoleAllows(serverRole: String?): Boolean {
    val role = serverRole?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    return role != "guest"
}
