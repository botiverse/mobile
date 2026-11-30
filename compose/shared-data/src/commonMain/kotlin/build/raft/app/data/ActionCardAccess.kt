package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * Action card types that do not require a server authority capability (slock
 * `packages/shared/src/actionCardAuthority.ts` `ACTION_CARD_TYPES_WITHOUT_AUTHORITY`).
 * Guests are blocked on every other card type even inside their bound channel.
 */
@RaftCoreInternalApi val ACTION_CARD_TYPES_WITHOUT_AUTHORITY: Set<String> =
    setOf(
        "feedback:submit",
        "agent:approve_call",
        "question:ask",
        "assistant:owner_action",
        "request:prepare",
    )

/**
 * True when the viewer is outside an action card's carrier channel and cannot run its actions
 * (slock `packages/web/src/components/actions/actionCardCarrierAccess.ts` `isOutsideActionCardCarrier`).
 * Owners, admins, DMs, and agent lounges are never blocked as outside the carrier.
 */
@RaftCoreInternalApi fun isOutsideActionCardCarrier(
    isDirectMessage: Boolean,
    isLounge: Boolean,
    joined: Boolean,
    viewerServerRole: String?,
): Boolean {
    val role = viewerServerRole?.trim()?.lowercase()
    if (role == "owner" || role == "admin") return false
    if (isDirectMessage || isLounge) return false
    return !joined
}

/**
 * Why a live action card is view-only for the current viewer (slock `actionCardCommon.tsx`
 * `useActionCardAccess`). Evaluated in exact web priority order.
 */
@RaftCoreInternalApi sealed interface ThreadActionCardBlockedReason {
    /** Cross-server card with a known target server name. */
    data class TargetServer(val serverName: String) : ThreadActionCardBlockedReason

    /** Cross-server card without a known target server name (history copy). */
    data object SourceWorkspace : ThreadActionCardBlockedReason

    /** Carrier channel is archived. */
    data object Archived : ThreadActionCardBlockedReason

    /** Viewer is a Guest on a card outside their bound channel or requiring server authority. */
    data object Guest : ThreadActionCardBlockedReason

    /** Non-admin viewer has not joined the carrier channel. */
    data class NotMember(val channelName: String?) : ThreadActionCardBlockedReason

    /** `agent:create` requires owner/admin Create Agents capability. */
    data object NeedCreateAgents : ThreadActionCardBlockedReason

    /** `agent:migrate` requires agent creator, assistant owner, or Migrate Agents capability. */
    data class NeedMigrateAgents(val agentName: String?) : ThreadActionCardBlockedReason

    /** `channel:invite_external` requires owner/admin Federate Channels capability. */
    data object NeedFederateChannels : ThreadActionCardBlockedReason

    /** `seats:add` requires Server Owner billing permission. */
    data object OwnerOnly : ThreadActionCardBlockedReason

    /** `question:ask` addressed to someone other than the viewer. */
    data class QuestionWaiting(val addresseeName: String?) : ThreadActionCardBlockedReason

    /** `request:prepare` addressed to someone other than the viewer. */
    data class PreparedRequestWaiting(val addresseeName: String?) : ThreadActionCardBlockedReason

    /** Addressed `integration:connect_mcp` account-request card asking someone other than the viewer. */
    data class McpAccountRequestWaiting(val addresseeName: String?) : ThreadActionCardBlockedReason

    /** Viewer sent the request (`requesterUserId == viewerUserId`). */
    data object OwnRequest : ThreadActionCardBlockedReason
}

/**
 * Evaluates web `useActionCardAccess` priority rules for a live (non-done, non-ended) action card.
 * Returns `null` when the viewer is permitted to operate the card.
 */
@RaftCoreInternalApi fun evaluateThreadActionCardAccess(
    card: ThreadActionCard,
    viewerServerId: String?,
    viewerUserId: String?,
    viewerServerRole: String?,
    carrierArchived: Boolean,
    carrierJoined: Boolean,
    carrierIsDirectMessage: Boolean,
    carrierIsLounge: Boolean,
    carrierChannelName: String?,
    canMigrateAgent: Boolean?,
    migrateAgentName: String?,
    canFederateChannels: Boolean?,
    preparedRequestAddressedToViewer: Boolean,
    preparedRequestAddresseeName: String?,
): ThreadActionCardBlockedReason? {
    val cleanViewerServerId = viewerServerId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanSourceServerId = card.sourceServerId?.trim()?.takeIf { it.isNotEmpty() }
    // 1. Cross-server history copy.
    if (cleanSourceServerId != null && cleanViewerServerId != null && cleanSourceServerId != cleanViewerServerId) {
        val targetName = card.targetServerName?.trim()?.takeIf { it.isNotEmpty() }
        return if (targetName != null) {
            ThreadActionCardBlockedReason.TargetServer(targetName)
        } else {
            ThreadActionCardBlockedReason.SourceWorkspace
        }
    }
    // 2. Archived carrier channel.
    if (carrierArchived) {
        return ThreadActionCardBlockedReason.Archived
    }
    val normalizedRole = viewerServerRole?.trim()?.lowercase()
    val normalizedType = card.type.trim().lowercase()
    // 3. Guest cannot run authority-requiring cards or cards outside their joined channel.
    if (normalizedRole == "guest" && (!carrierJoined || normalizedType !in ACTION_CARD_TYPES_WITHOUT_AUTHORITY)) {
        return ThreadActionCardBlockedReason.Guest
    }
    // 4. Unjoined non-admin member outside carrier channel.
    if (isOutsideActionCardCarrier(carrierIsDirectMessage, carrierIsLounge, carrierJoined, normalizedRole)) {
        return ThreadActionCardBlockedReason.NotMember(carrierChannelName?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() })
    }
    val isOwner = normalizedRole == "owner"
    val isOwnerOrAdmin = isOwner || normalizedRole == "admin"
    // 5. `agent:create` requires owner/admin (Create Agents capability).
    if (normalizedType == "agent:create" && normalizedRole != null && !isOwnerOrAdmin) {
        return ThreadActionCardBlockedReason.NeedCreateAgents
    }
    // 6. `agent:migrate` requires creator / assistant owner / Migrate Agents capability.
    if (card.isAgentMigrateAction() && canMigrateAgent == false) {
        return ThreadActionCardBlockedReason.NeedMigrateAgents(migrateAgentName?.trim()?.takeIf { it.isNotEmpty() })
    }
    // 7. `channel:invite_external` requires owner/admin (Federate Channels capability).
    if (card.isInviteExternalAction() && (canFederateChannels == false || (canFederateChannels == null && normalizedRole != null && !isOwnerOrAdmin))) {
        return ThreadActionCardBlockedReason.NeedFederateChannels
    }
    // 8. `seats:add` requires owner (manage billing).
    if (normalizedType == "seats:add" && normalizedRole != null && !isOwner) {
        return ThreadActionCardBlockedReason.OwnerOnly
    }
    // 9. `question:ask` / `request:prepare` addressed to someone else.
    if (normalizedType == QuestionAskActionCardType && !card.questionAsksAnyone) {
        val addressee = card.questionAddresseeUserId?.trim()?.takeIf { it.isNotEmpty() }
        val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() }
        if (addressee != null && (viewer == null || !addressee.equals(viewer, ignoreCase = true))) {
            return ThreadActionCardBlockedReason.QuestionWaiting(preparedRequestAddresseeName?.trim()?.takeIf { it.isNotEmpty() })
        }
    }
    if (card.isPreparedRequestAction && !preparedRequestAddressedToViewer) {
        return ThreadActionCardBlockedReason.PreparedRequestWaiting(preparedRequestAddresseeName?.trim()?.takeIf { it.isNotEmpty() })
    }
    if (card.isMcpAccountRequestAction && !card.mcpAccountRequestAsksViewer(viewerUserId)) {
        return ThreadActionCardBlockedReason.McpAccountRequestWaiting(preparedRequestAddresseeName?.trim()?.takeIf { it.isNotEmpty() })
    }
    // 10. Viewer sent the request (`requesterUserId == viewerUserId`).
    val cleanRequester = card.requesterUserId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanViewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanRequester != null && cleanViewer != null && cleanRequester.equals(cleanViewer, ignoreCase = true)) {
        return ThreadActionCardBlockedReason.OwnRequest
    }
    return null
}
