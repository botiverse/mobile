package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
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
 * The picker's rows with agent DMs and Lounges told apart. [enabled] false: unchanged. Else every
 * agent DM row is marked [ForwardAgentConversationSide.Private] and followed by its agent's Lounge
 * (DM first, the two adjacent); a Lounge whose agent has no DM row here follows the list. The
 * empty-query list ([query] blank) offers listed Lounges only (the ones the viewer has been to);
 * a search offers a matched agent's Lounge whenever it exists. A Lounge the viewer may not post in
 * is never offered. Any plain channel row of a Lounge is replaced by its Lounge row.
 */
fun List<ForwardMessageTarget>.withAgentLoungeTargets(
    enabled: Boolean,
    serverId: ServerId,
    candidates: List<ForwardLoungeCandidate>,
    query: String,
): List<ForwardMessageTarget> {
    if (!enabled) return this
    val cleanQuery = query.trim()
    val offered = candidates.filter { it.postable && (cleanQuery.isNotEmpty() || it.listed) }
    val byAgent = offered.associateBy { it.agentId }
    val loungeChannelIds = candidates.mapTo(HashSet()) { it.channelId.value }
    val emitted = HashSet<String>()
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
        val lounge = target.memberId?.value?.let(byAgent::get) ?: continue
        if (emitted.add(lounge.channelId.value)) {
            result += lounge.toForwardLoungeTarget(target.serverId, fallbackAvatarWireValue = target.avatarWireValue)
        }
    }
    for (lounge in offered) {
        if (lounge.channelId.value in emitted) continue
        if (cleanQuery.isNotEmpty() && lounge.agentName?.contains(cleanQuery, ignoreCase = true) != true) continue
        emitted += lounge.channelId.value
        result += lounge.toForwardLoungeTarget(serverId)
    }
    return result
}
