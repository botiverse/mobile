package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId

/**
 * Pickers that choose where to send (Forward, share to a conversation) tell an agent's two
 * conversations apart (Jasper's design, approved by huxijin 2026-12-02): its private DM and its
 * Lounge are two rows. While the Lounge is available to the viewer ([agentLoungeEnabled]) every
 * agent DM row carries the lock mark and "Direct message", and a Lounge the viewer can reach is its
 * own row (sofa mark, "{Name}'s Lounge", "Visible to everyone"), right after its agent's DM row.
 * Not available: no Lounge row and no mark, the picker as before. Human DMs never change.
 */
enum class ForwardAgentConversationSide {
    /** The agent's private DM: lock mark, "Direct message". */
    Private,

    /** The agent's Lounge: sofa mark, "{Name}'s Lounge", "Visible to everyone". */
    Lounge,
}

/** A Lounge a picker may offer: known from its agent's DM row or from [RaftAgentLounges]. */
data class ForwardLoungeCandidate(
    val channelId: ChannelId,
    val agentId: String,
    /** The agent's name; null while unknown (the row then reads the bare "Lounge"). */
    val agentName: String?,
    val avatarWireValue: String? = null,
    /** Shown in the sidebar (followed or joined): what the empty-query Recent list offers. */
    val listed: Boolean,
    /** Not archived and not refused by the open answer: a forward may post there. */
    val postable: Boolean = true,
)

/** An agent DM: an existing one (peer kind `agent`) or a new DM to an agent. */
fun ForwardMessageTarget.isAgentDirectMessageTarget(): Boolean =
    kind == ForwardMessageTargetKind.AgentDirectMessageCandidate ||
        (kind == ForwardMessageTargetKind.RecentDirectMessage && peerKind.equals("agent", ignoreCase = true))

/** A Lounge row ([withAgentLoungeTargets]). */
fun ForwardMessageTarget.isAgentLoungeTarget(): Boolean = agentSide == ForwardAgentConversationSide.Lounge

/**
 * The Lounges of [serverId] a picker may offer: the ones carried on agent DM rows, refined by
 * what [known] says about each (name, listing, archive, posting), plus the ones only [known] has
 * (standalone listed Lounges, Lounges opened by id).
 */
fun forwardLoungeCandidates(
    directMessages: List<HomeDirectMessageRow>,
    known: Collection<RaftAgentLounge>,
): List<ForwardLoungeCandidate> {
    val knownById = known.associateBy { it.channelId.value }
    val result = LinkedHashMap<String, ForwardLoungeCandidate>()
    for (dm in directMessages) {
        val summary = dm.lounge ?: continue
        val agentId = dm.presenceMemberId?.value?.takeIf { it.isNotBlank() } ?: continue
        val id = summary.channelId.value
        val lounge = knownById[id]
        result[id] =
            ForwardLoungeCandidate(
                channelId = summary.channelId,
                agentId = agentId,
                agentName = loungeAgentDisplayName(dm.name) ?: lounge?.displayAgentName,
                avatarWireValue = dm.directMessagePeerAvatarWireValue?.takeIf { it.isNotBlank() },
                listed = lounge?.listed ?: summary.listed ?: (summary.joined || lounge?.joined == true),
                postable = lounge?.postable ?: true,
            )
    }
    for (lounge in known) {
        val id = lounge.channelId.value
        if (id in result) continue
        result[id] =
            ForwardLoungeCandidate(
                channelId = lounge.channelId,
                agentId = lounge.agentId,
                agentName = lounge.displayAgentName,
                listed = lounge.listed ?: lounge.joined,
                postable = lounge.postable,
            )
    }
    return result.values.toList()
}

/** A picker row for [candidate]: a plain channel on the wire, so it forwards like one. */
fun ForwardLoungeCandidate.toForwardLoungeTarget(serverId: ServerId, fallbackAvatarWireValue: String? = null): ForwardMessageTarget =
    ForwardMessageTarget(
        serverId = serverId,
        kind = ForwardMessageTargetKind.RecentChannel,
        id = channelId.value,
        // The agent's name; the picker shows "{Name}'s Lounge" (never the Lounge's reserved slug).
        title = agentName.orEmpty(),
        avatarWireValue = avatarWireValue ?: fallbackAvatarWireValue,
        channelId = channelId,
        channelKind = ConversationKind.Channel,
        channelType = "channel",
        joined = true,
        canForwardNow = true,
        agentSide = ForwardAgentConversationSide.Lounge,
        loungeAgentId = agentId,
    )

/**
 * An unresolved Lounge row for an agent found by search whose Lounge this client does not hold yet
 * (botiverse/slock #18125): picking it resolves (and creates the first time) the Lounge via
 * `POST /agents/:id/lounge` (`ForwardMessageTargetRequiredAction.OpenAgentLounge`).
 */
private fun unresolvedForwardLoungeTarget(
    serverId: ServerId,
    agentId: String,
    fallbackAgentName: String,
    avatarWireValue: String?,
    membersById: Map<String, MemberProfile>,
): ForwardMessageTarget {
    val cleanName =
        loungeAgentDisplayName(membersById[agentId]?.displayName)
            ?: loungeAgentDisplayName(fallbackAgentName.trim().removePrefix("@"))
            ?: ""
    return ForwardMessageTarget(
        serverId = serverId,
        kind = ForwardMessageTargetKind.RecentChannel,
        id = "lounge-agent:$agentId",
        title = cleanName,
        avatarWireValue = avatarWireValue,
        channelId = null,
        channelKind = ConversationKind.Channel,
        channelType = "channel",
        memberId = MemberId(agentId),
        joined = true,
        canForwardNow = false,
        requiredAction = ForwardMessageTargetRequiredAction.OpenAgentLounge,
        agentSide = ForwardAgentConversationSide.Lounge,
        loungeAgentId = agentId,
    )
}

/**
 * The picker's rows with agent DMs and Lounges told apart. [enabled] false: unchanged. Else every
 * agent DM row is marked [ForwardAgentConversationSide.Private] and followed by its agent's Lounge
 * (DM first, the two adjacent); a Lounge whose agent has no DM row here follows the list. The
 * empty-query list ([query] blank) offers listed Lounges only (the ones the viewer has been to);
 * a search offers every eligible matched agent's Lounge on [serverId], held here or not (an unheld
 * one resolves via [ForwardMessageTargetRequiredAction.OpenAgentLounge] on pick, slock #18125).
 * A Lounge the viewer may not post in (archived or `canPost == false`), or a deleted/personal-
 * assistant agent, is never offered. Any plain channel row of a Lounge is replaced by its Lounge row.
 */
fun List<ForwardMessageTarget>.withAgentLoungeTargets(
    enabled: Boolean,
    serverId: ServerId,
    candidates: List<ForwardLoungeCandidate>,
    query: String,
    serverMembers: List<MemberProfile> = emptyList(),
    deletedAgentIds: Set<String> = emptySet(),
): List<ForwardMessageTarget> {
    if (!enabled) return this
    val cleanQuery = query.trim()
    val offered = candidates.filter { it.postable && (cleanQuery.isNotEmpty() || it.listed) }
    val byAgent = offered.associateBy { it.agentId }
    val knownLoungeAgentIds = candidates.mapTo(HashSet()) { it.agentId }
    val loungeChannelIds = candidates.mapTo(HashSet()) { it.channelId.value }
    val membersById = serverMembers.associateBy { it.id.value }
    val emitted = HashSet<String>()
    val emittedAgents = HashSet<String>()
    val result = ArrayList<ForwardMessageTarget>(size + offered.size)
    for (target in this) {
        if (target.isAgentLoungeTarget()) continue
        val targetChannelId = target.channelId?.value
        if (target.channelKind != ConversationKind.DirectMessage && targetChannelId != null && targetChannelId in loungeChannelIds) continue
        if (!target.isAgentDirectMessageTarget()) {
            result += target
            continue
        }
        result += target.copy(agentSide = ForwardAgentConversationSide.Private)
        if (target.serverId != serverId) continue
        val agentId = target.memberId?.value?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        if (agentId in emittedAgents) continue
        val lounge = byAgent[agentId]
        if (lounge != null) {
            if (emitted.add(lounge.channelId.value)) {
                emittedAgents += agentId
                result += lounge.toForwardLoungeTarget(target.serverId, fallbackAvatarWireValue = target.avatarWireValue)
            }
            continue
        }
        if (cleanQuery.isEmpty() || agentId in knownLoungeAgentIds || agentId in deletedAgentIds) continue
        val member = membersById[agentId]
        val offersLounge =
            member == null ||
                agentOffersLounge(
                    deleted = !member.agentDeletedAt.isNullOrBlank() || member.membershipStatus.equals("deleted", ignoreCase = true),
                    personalAssistant = !member.assistantOwnerUserId.isNullOrBlank() || !member.assistantPausedAt.isNullOrBlank(),
                    remoteProfile = false,
                )
        if (!offersLounge) continue
        if (emittedAgents.add(agentId)) {
            result +=
                unresolvedForwardLoungeTarget(
                    serverId = target.serverId,
                    agentId = agentId,
                    fallbackAgentName = target.title,
                    avatarWireValue = target.avatarWireValue,
                    membersById = membersById,
                )
        }
    }
    for (lounge in offered) {
        if (lounge.channelId.value in emitted || lounge.agentId in emittedAgents) continue
        if (cleanQuery.isNotEmpty() && lounge.agentName?.contains(cleanQuery, ignoreCase = true) != true) continue
        emitted += lounge.channelId.value
        emittedAgents += lounge.agentId
        result += lounge.toForwardLoungeTarget(serverId)
    }
    return result
}
