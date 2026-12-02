package build.raft.app

import androidx.compose.runtime.Composable
import build.raft.app.resources.Res
import build.raft.app.resources.channel_bridge_provider_feishu
import build.raft.app.resources.channel_bridge_provider_slack
import build.raft.app.resources.channel_settings_members_external
import build.raft.app.resources.channel_settings_members_feishu
import build.raft.app.resources.channel_settings_members_slack
import build.raft.app.resources.desc
import build.raft.app.resources.resolve
import build.raft.app.resources.stringResource
import build.raft.app.resources.thread_members_external
import build.raft.app.resources.thread_members_external_feishu
import build.raft.app.resources.thread_members_external_neutral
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

/*
 * How a bridged channel's external members are named as a group (botiverse/slock #17896
 * `externalMemberWording.ts`): by the chat app they come from. The provider is the one the server
 * attaches to each member; a channel is bridged to one chat app, so its members agree. When every
 * member has the same known provider the group takes its name (Slack keeps its words, Feishu gets
 * its own); mixed providers, or one the app does not know, read the neutral "external".
 */

/** The wording of a channel's external members as a group (web `ExternalMembersWording`). */
@RaftCoreInternalApi enum class ExternalMembersWording { Slack, Feishu, External }

/** Web `externalMembersWording`: one distinct known provider names the group, anything else is neutral. */
@RaftCoreInternalApi fun externalMembersWording(providers: Iterable<String?>): ExternalMembersWording {
    val distinct = providers.mapTo(mutableSetOf()) { it?.trim()?.lowercase() }
    if (distinct.size != 1) return ExternalMembersWording.External
    return when (distinct.single()) {
        RaftBridgeProviderSlack -> ExternalMembersWording.Slack
        RaftBridgeProviderFeishu -> ExternalMembersWording.Feishu
        else -> ExternalMembersWording.External
    }
}

/** The members list section header (web `EXTERNAL_PARTICIPANTS_ID`): "Slack participants", "Feishu participants", "External participants". */
@RaftCoreInternalApi fun ExternalMembersWording.participantsTitleResource(): StringResource =
    when (this) {
        ExternalMembersWording.Slack -> Res.string.thread_members_external
        ExternalMembersWording.Feishu -> Res.string.thread_members_external_feishu
        ExternalMembersWording.External -> Res.string.thread_members_external_neutral
    }

/** The count part of the members summary (web `EXTERNAL_MEMBERS_SUMMARY_ID`): "1 Slack", "1 Feishu", "2 external". */
@RaftCoreInternalApi fun ExternalMembersWording.membersCountResource(): StringResource =
    when (this) {
        ExternalMembersWording.Slack -> Res.string.channel_settings_members_slack
        ExternalMembersWording.Feishu -> Res.string.channel_settings_members_feishu
        ExternalMembersWording.External -> Res.string.channel_settings_members_external
    }
