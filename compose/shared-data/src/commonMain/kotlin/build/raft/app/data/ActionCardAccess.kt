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
 * Card types a member of the target server may operate from a peer server's view of a joint
 * channel (slock #17716 `PEER_VIEW_OPERABLE_ACTION_TYPES`). Only types routed through
 * `/api/actions/:id/...` that need no viewed-server capability or dialogs (`question:ask`).
 */
@RaftCoreInternalApi val PEER_VIEW_OPERABLE_ACTION_TYPES: Set<String> =
    setOf(
        QuestionAskActionCardType,
    )

/**
 * Whether the viewer could operate another server's card from a peer server's view, regardless of
 * card type (slock #17716 `isPeerServerCarrierEligible`): a non-guest member of the card's target
 * server, on a carrier that is a joint channel the target server is an active side of (not a
 * history copy or pending side).
 */
@RaftCoreInternalApi fun isPeerServerCarrierEligible(
    targetServerId: String?,
    targetServerRole: String?,
    carrierIsJoint: Boolean,
    carrierActiveJointServerIds: Set<String>,
    carrierJointPeerServerId: String? = null,
    carrierJointPeerStatus: String? = null,
): Boolean {
    val cleanTargetId = targetServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val normalizedRole = targetServerRole?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    if (normalizedRole == "guest") return false
    if (!carrierIsJoint) return false
    if (carrierActiveJointServerIds.any { it.trim().equals(cleanTargetId, ignoreCase = true) }) return true
    val cleanPeerId = carrierJointPeerServerId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanPeerStatus = carrierJointPeerStatus?.trim()?.lowercase()
    return cleanPeerId != null && cleanPeerId.equals(cleanTargetId, ignoreCase = true) && cleanPeerStatus == "active"
}

/**
 * Whether another server's card may be operated from this peer server's view (slock #17716
 * `isActionCardOperableFromPeerServer`): [isPeerServerCarrierEligible] for a type in
 * [PEER_VIEW_OPERABLE_ACTION_TYPES].
 */
@RaftCoreInternalApi fun isActionCardOperableFromPeerServer(
    actionType: String,
    targetServerId: String?,
    targetServerRole: String?,
    carrierIsJoint: Boolean,
    carrierActiveJointServerIds: Set<String>,
    carrierJointPeerServerId: String? = null,
    carrierJointPeerStatus: String? = null,
): Boolean =
    actionType.trim().lowercase() in PEER_VIEW_OPERABLE_ACTION_TYPES &&
        isPeerServerCarrierEligible(
            targetServerId = targetServerId,
            targetServerRole = targetServerRole,
            carrierIsJoint = carrierIsJoint,
            carrierActiveJointServerIds = carrierActiveJointServerIds,
            carrierJointPeerServerId = carrierJointPeerServerId,
            carrierJointPeerStatus = carrierJointPeerStatus,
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
    /** Cross-server card operable on the target server (viewer is an eligible member on an active joint carrier), not from this peer view. */
    data class SwitchToTargetServer(val serverName: String) : ThreadActionCardBlockedReason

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

    /** `agent:create` and `agent:create_external` require owner/admin Create Agents capability. */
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
 * Whether [card] is a `question:ask` card naming [viewerUserId] when seen as a guest (slock #19391
 * `packages/web/src/components/actions/questionCardAddressee.ts` `isQuestionCardGuestAddressee`):
 * from another server's side of a joint channel ([viewedFromAnotherServer]: cross-server and not
 * peer-operable as a member of the target server), or as a Guest of the viewed server
 * ([viewerIsGuest]).
 *
 * Display only: the server judges every answer (host flag `question_card_guest_answer_v0`,
 * channel membership, active link, live account) and refuses 403 `NOT_ADDRESSEE` otherwise.
 * Matches only by stored [ThreadActionCard.questionAddresseeUserId] (case-insensitive, trimmed),
 * never by handle, and never for a card asked of anyone ([ThreadActionCard.questionAsksAnyone]).
 *
 * Never true for a non-guest member of the card's target server ([memberOfTargetServer]): the
 * server answers its own members only by the members' rule, so when the target server is not an
 * active side of the carrier they keep the target-server guidance rather than buttons the server
 * would refuse.
 */
@RaftCoreInternalApi fun isQuestionCardGuestAddressee(
    card: ThreadActionCard,
    viewerUserId: String?,
    viewedFromAnotherServer: Boolean,
    memberOfTargetServer: Boolean,
    viewerIsGuest: Boolean,
): Boolean {
    if (!card.type.trim().equals(QuestionAskActionCardType, ignoreCase = true)) return false
    if (card.questionAsksAnyone) return false
    val addressee = card.questionAddresseeUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return addressee.equals(viewer, ignoreCase = true) &&
        !memberOfTargetServer &&
        (viewedFromAnotherServer || viewerIsGuest)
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
    targetServerRole: String? = null,
    carrierIsJoint: Boolean = false,
    carrierActiveJointServerIds: Set<String> = emptySet(),
    carrierJointPeerServerId: String? = null,
    carrierJointPeerStatus: String? = null,
): ThreadActionCardBlockedReason? {
    val cleanViewerServerId = viewerServerId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanSourceServerId = card.sourceServerId?.trim()?.takeIf { it.isNotEmpty() }
    val sourceReadOnly = cleanSourceServerId != null && cleanViewerServerId != null && cleanSourceServerId != cleanViewerServerId
    val normalizedType = card.type.trim().lowercase()
    val peerCarrierEligible =
        sourceReadOnly &&
            isPeerServerCarrierEligible(
                targetServerId = cleanSourceServerId,
                targetServerRole = targetServerRole,
                carrierIsJoint = carrierIsJoint,
                carrierActiveJointServerIds = carrierActiveJointServerIds,
                carrierJointPeerServerId = carrierJointPeerServerId,
                carrierJointPeerStatus = carrierJointPeerStatus,
            )
    val peerViewOperable = peerCarrierEligible && normalizedType in PEER_VIEW_OPERABLE_ACTION_TYPES
    val operatingRole = if (peerViewOperable) targetServerRole else viewerServerRole
    val normalizedRole = operatingRole?.trim()?.lowercase()
    val normalizedTargetRole =
        if (sourceReadOnly) targetServerRole?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } else null
    // 0. Named guest addressee on `question:ask` (slock #19391): enabled unless carrier is archived.
    val guestAddressee =
        isQuestionCardGuestAddressee(
            card = card,
            viewerUserId = viewerUserId,
            viewedFromAnotherServer = sourceReadOnly && !peerViewOperable,
            memberOfTargetServer = normalizedTargetRole != null && normalizedTargetRole != "guest",
            viewerIsGuest = normalizedRole == "guest",
        )
    if (guestAddressee) {
        return if (carrierArchived) ThreadActionCardBlockedReason.Archived else null
    }
    // 1. Cross-server card not operable from this peer view.
    if (sourceReadOnly && !peerViewOperable) {
        val targetName = card.targetServerName?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            targetName != null && peerCarrierEligible -> ThreadActionCardBlockedReason.SwitchToTargetServer(targetName)
            targetName != null -> ThreadActionCardBlockedReason.TargetServer(targetName)
            else -> ThreadActionCardBlockedReason.SourceWorkspace
        }
    }
    // 2. Archived carrier channel.
    if (carrierArchived) {
        return ThreadActionCardBlockedReason.Archived
    }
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
    // 5. `agent:create` and `agent:create_external` (slock #18640: authority createAgents, as
    // Connect external agent) require owner/admin (Create Agents capability).
    if ((normalizedType == "agent:create" || normalizedType == AgentCreateExternalActionCardType) && normalizedRole != null && !isOwnerOrAdmin) {
        return ThreadActionCardBlockedReason.NeedCreateAgents
    }
    // 6. `agent:migrate` requires creator / assistant owner / Migrate Agents capability (never judged across servers).
    if (card.isAgentMigrateAction() && (sourceReadOnly || canMigrateAgent == false)) {
        return ThreadActionCardBlockedReason.NeedMigrateAgents(migrateAgentName?.trim()?.takeIf { it.isNotEmpty() })
    }
    // 7. `channel:invite_external` requires owner/admin (Federate Channels capability).
    val lacksFederateChannels =
        if (peerViewOperable) {
            normalizedRole != null && !isOwnerOrAdmin
        } else {
            canFederateChannels == false || (canFederateChannels == null && normalizedRole != null && !isOwnerOrAdmin)
        }
    if (card.isInviteExternalAction() && lacksFederateChannels) {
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
