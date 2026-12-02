package build.raft.app

import androidx.compose.runtime.Composable
import build.raft.app.resources.Res
import build.raft.app.resources.channel_bridge_provider_feishu
import build.raft.app.resources.channel_bridge_provider_slack
import build.raft.app.resources.desc
import build.raft.app.resources.resolve
import build.raft.app.resources.stringResource
import org.jetbrains.compose.resources.StringResource

/*
 * The name of the IM a bridged (external) member or author comes from, web
 * `externalIdentityPresentation.ts` `formatExternalProviderLabel` (botiverse/slock #17777): the
 * provider the server sends (`slack`, `feishu`) has its own localized label; any other non-blank
 * value is shown as given, and a blank one is null. Every surface that names an external member's
 * provider (the message author line, the member list badge, the @ picker, the identity card)
 * reads it through these helpers instead of writing "Slack".
 */

/** The label resource of a provider the app knows, or null for any other value. */
@RaftCoreInternalApi fun externalProviderLabelResource(provider: String?): StringResource? =
    when (provider?.trim()?.lowercase()) {
        RaftBridgeProviderSlack -> Res.string.channel_bridge_provider_slack
        RaftBridgeProviderFeishu -> Res.string.channel_bridge_provider_feishu
        else -> null
    }

/** The provider's label in the app language, outside composition (parsers, stores, toasts). */
@RaftCoreInternalApi fun externalProviderLabel(provider: String?): String? {
    val given = provider?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val resource = externalProviderLabelResource(given) ?: return given
    return runCatching { resource.desc().resolve() }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: externalProviderBrandName(given)
}

/** The provider's label in the app language; recomposes on a language change. */
@Composable
@RaftCoreInternalApi fun rememberExternalProviderLabel(provider: String?): String? {
    val given = provider?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val resource = externalProviderLabelResource(given) ?: return given
    return stringResource(resource)
}

/** The English brand name, should a resource lookup fail. */
private fun externalProviderBrandName(provider: String): String =
    when (provider.lowercase()) {
        RaftBridgeProviderSlack -> "Slack"
        RaftBridgeProviderFeishu -> "Feishu"
        else -> provider
    }
