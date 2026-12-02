package build.raft.app

import build.raft.app.data.HomeChannelRow

/** The wire value of `channel.bridge.provider` for a channel connected to Slack. */
@RaftCoreInternalApi const val RaftBridgeProviderSlack = "slack"

/** The wire value of `channel.bridge.provider` for a channel connected to a Feishu group (slock #17777). */
@RaftCoreInternalApi const val RaftBridgeProviderFeishu = "feishu"

/**
 * People from outside the Server are in the channel (botiverse/slock e60211734
 * packages/web/src/components/layout/sidebarChannelVisibility.ts `isExternalMembersChannel`): a
 * joint channel (guest servers), or a public or private one with a Guest or an open external
 * invite (`hasExternalRelation`). Its icon is External and its details tag it External. The web
 * also keeps a joint channel whose conversion job is still running out of it; the app does not
 * read conversion jobs, so a joint channel always counts.
 */
@RaftCoreInternalApi fun isRaftExternalMembersChannel(channelType: String?, hasExternalRelation: Boolean): Boolean =
    when (channelType?.trim()?.lowercase()) {
        JointChannelKindWireValue -> true
        "channel", "private" -> hasExternalRelation
        else -> false
    }

/**
 * Connected to a Slack channel, its messages also reaching people in Slack (web
 * sidebarChannelVisibility.ts `isSlackChannel`: `bridge.provider === "slack"`). [bridgeProvider] is the
 * row's `bridge.provider`.
 */
@RaftCoreInternalApi fun isRaftSlackChannel(bridgeProvider: String?): Boolean =
    bridgeProvider?.trim()?.lowercase() == RaftBridgeProviderSlack

/**
 * Connected to a Feishu group, its messages also reaching people in Feishu (web
 * sidebarChannelVisibility.ts `isFeishuChannel`, botiverse/slock #17858:
 * `bridge.provider === "feishu"`). [bridgeProvider] is the row's `bridge.provider`.
 */
@RaftCoreInternalApi fun isRaftFeishuChannel(bridgeProvider: String?): Boolean =
    bridgeProvider?.trim()?.lowercase() == RaftBridgeProviderFeishu

/**
 * Connected to a channel of any IM, Slack or Feishu (web sidebarChannelVisibility.ts
 * `isBridgedChannel`, botiverse/slock #17777): the row has bridge metadata. [isRaftSlackChannel]
 * and [isRaftFeishuChannel] pick each provider's glyph and sync badge.
 */
@RaftCoreInternalApi fun isRaftBridgedChannel(bridgeProvider: String?): Boolean =
    !bridgeProvider.isNullOrBlank()

/**
 * The channel sits in the sidebar's External section (web sidebarChannelVisibility.ts
 * `isSidebarExternalSectionChannel` / `sidebarChannelHomeSectionKey`, botiverse/slock #16042,
 * #17777): every channel people outside the Server read, so one with people from outside
 * ([isRaftExternalMembersChannel]) and one bridged to an IM of any provider ([isRaftBridgedChannel])
 * (stdrc, #proj-raft-ui:5609bab0; raft-design channel.md).
 */
@RaftCoreInternalApi fun isRaftExternalSectionChannel(channelType: String?, hasExternalRelation: Boolean, bridgeProvider: String?): Boolean =
    isRaftExternalMembersChannel(channelType, hasExternalRelation) || isRaftBridgedChannel(bridgeProvider)

/** [isRaftExternalSectionChannel] for a Home channel row: where it sits in the sidebar and the server drawer. */
@RaftCoreInternalApi fun HomeChannelRow.isHomeExternalSectionChannel(): Boolean =
    isRaftExternalSectionChannel(
        channelType = if (kind == build.raft.app.model.ConversationKind.Joint) JointChannelKindWireValue else channelType,
        hasExternalRelation = hasExternalRelation,
        bridgeProvider = bridgeProvider,
    )
