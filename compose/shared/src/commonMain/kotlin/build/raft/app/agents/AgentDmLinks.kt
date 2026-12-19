package build.raft.app.agents

import build.raft.app.ConversationOpenSource
import build.raft.app.ConversationOpenSourceMessageIdentity
import build.raft.app.data.ChannelRepository
import build.raft.app.data.DataResult
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.OpenedDirectMessageAuthority
import build.raft.app.data.RaftClientConfigAppHosts
import build.raft.app.data.RaftDirectMessageOpens
import build.raft.app.data.SharedAuthResult
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.WindowNavigationIntent
import build.raft.app.members.MembersDirectMessageEligibility
import build.raft.app.members.isListedInMembers
import build.raft.app.members.membersDirectMessageEligibility
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.thread.RaftMessageLinkInbox
import build.raft.app.thread.isRaftLinkIdentifier
import build.raft.app.thread.raftLinkPercentDecodeOrNull
import build.raft.app.thread.raftOwnWebLinkPath
import build.raft.app.thread.raftOwnWebLinkRawQueryOrNull
import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val AGENT_DM_LINK_INTENT_PARAM: String = "intent"
internal const val AGENT_DM_LINK_INTENT_VALUE: String = "dm"
internal const val AGENT_DM_LINK_PROFILE_PARAM: String = "profile"
internal const val AGENT_DM_LINK_PROFILE_PREFIX: String = "agent:"
internal const val AGENT_DM_LINK_DRAFT_PARAM: String = "draft"
internal const val AGENT_DM_LINK_NAVIGATION_SOURCE: String = "agent_dm_link"

/**
 * A parsed agent-DM link intent (`botiverse/slock#19070` `AgentDmLinkIntent`, `#proj-mobile:#655`):
 * - `/s/<slug>/agent/<agentId>?intent=dm`
 * - `/s/<slug>/members?profile=agent:<agentId>&intent=dm`
 *
 * [serverSlug] and [agentId] are percent-decoded and validated by [isRaftLinkIdentifier] (`[A-Za-z0-9_-]{1,128}`).
 * [draftPreset]: the optional `&draft=<preset>` (`botiverse/slock#19569`), only an allowlisted key.
 */
internal data class RaftAgentDmLink(
    val serverSlug: String,
    val agentId: String,
    val draftPreset: RaftAgentDmDraftPreset? = null,
)

/**
 * The presets `?intent=dm&draft=<preset>` accepts (web `AgentDmLinkIntent.tsx`
 * `DM_DRAFT_PRESET_MESSAGE_IDS`, `botiverse/slock#19569`). Text in the URL is never copied into the
 * composer: only these keys, each resolved to the app's own localized text. Any other value is
 * ignored and the link still opens the DM.
 */
internal enum class RaftAgentDmDraftPreset(val key: String) {
    /** "Hi! Here's something I'd like to do with you:" (`agent.dm.draftPreset.hello`). */
    Hello("hello"),
    ;

    companion object {
        fun fromKey(raw: String?): RaftAgentDmDraftPreset? = entries.firstOrNull { it.key == raw }
    }
}

/** RFC 3986 path-segment percent-decoding (`+` stays literal `+`, invalid escapes/UTF-8 return null). */
private fun decodeAgentLinkPathSegmentOrNull(segment: String): String? {
    if ('%' !in segment) return segment
    val bytes = ArrayList<Byte>(segment.length)
    var index = 0
    while (index < segment.length) {
        val ch = segment[index]
        if (ch == '%') {
            if (index + 2 >= segment.length) return null
            val byteValue = segment.substring(index + 1, index + 3).toIntOrNull(16) ?: return null
            bytes += byteValue.toByte()
            index += 3
        } else {
            ch.toString().encodeToByteArray().forEach { bytes += it }
            index++
        }
    }
    return runCatching { bytes.toByteArray().decodeToString(throwOnInvalidSequence = true) }.getOrNull()
}

/**
 * Parses an agent-DM link on one of Raft's own web origins ([raftOwnWebLinkPath]), or returns null
 * when [url] is not one:
 * - First `intent` query parameter (percent-decoded) must equal `"dm"` case-sensitively.
 * - Path + query matches either:
 *   1. `/s/<slug>/agent/<agentId>` (no extra segments; `/s/<slug>/agent/<agentId>/activity?intent=dm`
 *      has no Message button on mobile/phone in web `AgentDmLinkIntent.tsx`, so it returns null and
 *      remains `WebPage(NoInAppRoute)`).
 *   2. `/s/<slug>/members` where the first `profile` query parameter starts with `"agent:"` followed
 *      by a non-blank `<agentId>`.
 * - Never throws on blank, control-character, backslash, or invalid-percent URLs.
 */
internal fun parseRaftAgentDmLink(
    url: String,
    configuredWebUrl: String? = null,
    appHosts: Set<String> = RaftClientConfigAppHosts.current,
): RaftAgentDmLink? {
    val raw = url.trim()
    if (raw.isEmpty() || raw.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f } || '\\' in raw) {
        return null
    }
    val ownPath = raftOwnWebLinkPath(raw, configuredWebUrl, appHosts) ?: return null
    val rawQuery = raftOwnWebLinkRawQueryOrNull(raw, configuredWebUrl, appHosts) ?: return null
    if (rawQuery.isEmpty()) return null

    var seenIntent = false
    var intentValue: String? = null
    var seenProfile = false
    var profileValue: String? = null
    var seenDraft = false
    var draftValue: String? = null
    for (part in rawQuery.split('&')) {
        if (part.isEmpty()) continue
        val key = raftLinkPercentDecodeOrNull(part.substringBefore('=')) ?: return null
        val value = raftLinkPercentDecodeOrNull(part.substringAfter('=', missingDelimiterValue = "")) ?: return null
        if (key == AGENT_DM_LINK_INTENT_PARAM && !seenIntent) {
            seenIntent = true
            intentValue = value
        } else if (key == AGENT_DM_LINK_PROFILE_PARAM && !seenProfile) {
            seenProfile = true
            profileValue = value
        } else if (key == AGENT_DM_LINK_DRAFT_PARAM && !seenDraft) {
            seenDraft = true
            draftValue = value
        }
    }
    val draftPreset = RaftAgentDmDraftPreset.fromKey(draftValue)
    if (intentValue != AGENT_DM_LINK_INTENT_VALUE) return null

    val rawPath = ownPath.path
    if (rawPath.isEmpty() || rawPath == "/" || !rawPath.startsWith("/")) return null
    val trimmedPath = if (rawPath.length > 1 && rawPath.endsWith("/")) rawPath.dropLast(1) else rawPath
    val segments = trimmedPath.drop(1).split('/')
    if (segments.any(String::isEmpty)) return null
    if (segments.size < 3 || segments[0] != "s") return null

    val slug =
        decodeAgentLinkPathSegmentOrNull(segments[1])
            ?.takeIf(::isRaftLinkIdentifier)
            ?: return null

    return when {
        segments.size == 4 && segments[2] == "agent" -> {
            val agentId =
                decodeAgentLinkPathSegmentOrNull(segments[3])
                    ?.takeIf(::isRaftLinkIdentifier)
                    ?: return null
            RaftAgentDmLink(serverSlug = slug, agentId = agentId, draftPreset = draftPreset)
        }
        segments.size == 3 && segments[2] == "members" -> {
            val profile = profileValue ?: return null
            if (!profile.startsWith(AGENT_DM_LINK_PROFILE_PREFIX)) return null
            val agentId =
                profile.removePrefix(AGENT_DM_LINK_PROFILE_PREFIX)
                    .takeIf(::isRaftLinkIdentifier)
                    ?: return null
            RaftAgentDmLink(serverSlug = slug, agentId = agentId, draftPreset = draftPreset)
        }
        else -> null
    }
}

/**
 * Strips ONLY the `intent` query parameter(s) from [url], preserving the origin, path, remaining
 * query parameters in their original order and encoding, and any `#fragment` (matching web
 * `AgentDmLinkIntent.tsx` `query.delete("intent")`).
 */
internal fun stripRaftAgentDmIntentParam(url: String): String {
    val trimmed = url.trim()
    val fragmentIndex = trimmed.indexOf('#')
    val beforeFragment = if (fragmentIndex >= 0) trimmed.substring(0, fragmentIndex) else trimmed
    val fragment = if (fragmentIndex >= 0) trimmed.substring(fragmentIndex) else ""
    val queryIndex = beforeFragment.indexOf('?')
    if (queryIndex < 0) return trimmed
    val base = beforeFragment.substring(0, queryIndex)
    val rawQuery = beforeFragment.substring(queryIndex + 1)
    val kept =
        rawQuery.split('&').filter { part ->
            if (part.isEmpty()) {
                false
            } else {
                raftLinkPercentDecodeOrNull(part.substringBefore('=')) != AGENT_DM_LINK_INTENT_PARAM
            }
        }
    val rebuilt = if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    return "$rebuilt$fragment"
}

/** An agent-DM link waiting for a ready app shell, as [RaftPendingMessageLink] waits. */
internal data class RaftPendingAgentDmLink(
    val id: Long,
    val link: RaftAgentDmLink,
    val receivedAtEpochMillis: Long,
    val source: String,
)

/**
 * The process-wide single slot for an agent-DM link ([parseRaftAgentDmLink]), tapped in a message
 * or opened from outside the app: newest wins, taken once by a shell with a ready session, dropped
 * after [ttlMillis].
 */
internal class RaftAgentDmLinkInbox(
    private val nowEpochMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val ttlMillis: Long = RaftMessageLinkInbox.DefaultTtlMillis,
) {
    private val lock = SynchronizedObject()
    private var nextId = 1L
    private val mutablePending = MutableStateFlow<RaftPendingAgentDmLink?>(null)
    val pending: StateFlow<RaftPendingAgentDmLink?> = mutablePending.asStateFlow()

    fun submit(link: RaftAgentDmLink, source: String): RaftPendingAgentDmLink = synchronized(lock) {
        RaftPendingAgentDmLink(
            id = nextId++,
            link = link,
            receivedAtEpochMillis = nowEpochMillis(),
            source = source,
        ).also { mutablePending.value = it }
    }

    /** Takes the pending link [id]; null when already taken, replaced, or expired (then cleared). */
    fun take(id: Long): RaftPendingAgentDmLink? = synchronized(lock) {
        val current = mutablePending.value?.takeIf { it.id == id } ?: return null
        mutablePending.value = null
        current.takeIf { nowEpochMillis() - it.receivedAtEpochMillis <= ttlMillis }
    }

    fun clear() = synchronized(lock) { mutablePending.value = null }

    companion object {
        /** The slot platform ingresses, message link taps, and every app shell share. */
        val Process: RaftAgentDmLinkInbox = RaftAgentDmLinkInbox()
    }
}

/**
 * Whom an agent-DM link may open a DM with (matches web `canMessageFromLink` in
 * `AgentDmLinkIntent.tsx` and mobile [membersDirectMessageEligibility]):
 * - Present [MemberKind.Agent] with a non-blank id on a non-blank [serverId];
 * - Not archived/deleted (`agentDeletedAt`, `agentLifecycleStatus`, `membershipStatus`);
 * - Belongs to [serverId] (`serverId` when present matches, `inViewerServer != false`, and not a
 *   `"channel_summary"` bounded public projection);
 * - Listed in member lists (`isListedInMembers()`: `inMemberLists != false`, excluding removed App Bots);
 * - Not a personal assistant (`assistantOwnerUserId` and `assistantPausedAt` blank/null);
 * - Not a RaftBench service (`!raftbenchService`).
 */
internal fun canMessageAgentFromDmLink(
    agent: MemberProfile?,
    serverId: String,
): Boolean {
    if (agent == null || agent.kind != MemberKind.Agent) return false
    val cleanServerId = serverId.trim()
    if (cleanServerId.isEmpty()) return false
    val cleanAgentId = agent.id.value.trim()
    if (cleanAgentId.isEmpty()) return false
    val deletedAt = agent.agentDeletedAt
    if (!deletedAt.isNullOrBlank()) return false
    val lifecycleStatus = agent.agentLifecycleStatus?.trim()?.lowercase()
    if (lifecycleStatus == "deleted") return false
    val membershipStatus = agent.membershipStatus?.trim()?.lowercase()?.takeIf(String::isNotEmpty)
    if (membershipStatus != null && membershipStatus != "active") return false
    val agentServerId = agent.serverId?.value?.trim().orEmpty()
    if (agentServerId.isNotEmpty() && agentServerId != cleanServerId) return false
    if (agent.inViewerServer == false) return false
    val projection = agent.profileProjection?.trim()
    if (projection != null && projection.equals("channel_summary", ignoreCase = true)) return false
    if (!agent.isListedInMembers()) return false
    val assistantOwner = agent.assistantOwnerUserId
    val assistantPaused = agent.assistantPausedAt
    if (!assistantOwner.isNullOrBlank() || !assistantPaused.isNullOrBlank()) return false
    if (agent.raftbenchService) return false
    return membersDirectMessageEligibility(
        member = agent,
        currentUserId = null,
        currentServerId = cleanServerId,
        deleted = false,
    ) == MembersDirectMessageEligibility.Peer
}

/**
 * Whether resolving an agent-DM link should perform/await a foreground server-members load before
 * inspecting the roster (matches web `AgentDmLinkIntent.tsx` waiting on `agentsLoading` so cold
 * start from an external link does not see an empty or durable-only list before the first load).
 */
internal fun shouldLoadMembersForAgentDmLink(entry: SharedServerMembersEntry): Boolean =
    when (entry.status) {
        SharedServerMembersLoadStatus.Idle -> true
        SharedServerMembersLoadStatus.InFlight -> true
        SharedServerMembersLoadStatus.Loaded -> entry.seededFromDurable
        SharedServerMembersLoadStatus.Error -> entry.members.isEmpty()
    }

/** Shell hooks needed by [executeRaftAgentDmLink] to switch servers, open/create the DM, or fall back to the agent profile. */
internal interface RaftAgentDmLinkExecutionHost {
    fun currentSession(): StoredAuthSession?

    fun currentSelectedServerId(): String?

    suspend fun selectServer(targetServerId: String): SharedAuthResult<StoredAuthSession>

    fun onServerSwitched(updatedSession: StoredAuthSession, targetServerId: String)

    fun onServerSwitchFailed(result: SharedAuthResult.Failure, targetServerId: String)

    fun onUnauthenticated(targetServerId: String)

    fun onDismissServerMenu()

    fun openServerNotFound()

    suspend fun awaitServerMembers(serverId: ServerId): List<MemberProfile>

    fun homeSnapshotFor(serverId: ServerId): HomeSnapshot?

    suspend fun supplementOpenedDirectMessage(authority: OpenedDirectMessageAuthority, conversation: HomeDirectMessageRow)

    fun channelRepository(): ChannelRepository

    fun enqueueDirectMessageNavigation(intent: WindowNavigationIntent): Boolean

    /**
     * Writes [preset]'s localized text as [conversation]'s composer draft when that draft has no
     * text yet (web: `setDraft` only when `drafts[dmId].trim()` is empty). True when it was written.
     */
    fun fillEmptyDirectMessageDraft(
        targetServerId: String,
        conversation: HomeDirectMessageRow,
        preset: RaftAgentDmDraftPreset,
    ): Boolean = false

    fun openFallbackAgentProfile(
        targetServerId: String,
        agentId: String,
        agent: MemberProfile?,
        switchedServer: Boolean,
        reason: String,
    )

    fun log(message: String)
}

/**
 * Resolves and opens a taken [RaftPendingAgentDmLink] in the ready shell (`botiverse/slock#19070`):
 * 1. Matches `link.serverSlug` (case-insensitive) against the signed-in account's servers; opens
 *    the neutral link-not-found page when the account is not in that server.
 * 2. Switches to `targetServer.id` first when needed so member roster and `POST /channels/dm`
 *    execute against that server.
 * 3. Awaits the server's first loaded roster ([RaftAgentDmLinkExecutionHost.awaitServerMembers])
 *    and looks up the agent by id.
 * 4. If the agent is missing or ineligible ([canMessageAgentFromDmLink]), opens the agent's profile
 *    without `?intent=dm` and without an error toast.
 * 5. Otherwise opens the existing DM from Home or creates one via [RaftDirectMessageOpens],
 *    supplements Home, fills an empty draft with the link's [RaftAgentDmLink.draftPreset] (if any),
 *    and enqueues a [WindowNavigationIntent] for the DM; if opening fails, falls back to the
 *    agent's profile without an error toast (and no draft).
 */
internal suspend fun executeRaftAgentDmLink(
    taken: RaftPendingAgentDmLink,
    host: RaftAgentDmLinkExecutionHost,
    directMessageOpens: RaftDirectMessageOpens = RaftDirectMessageOpens.shared,
) {
    val session = host.currentSession()
    if (session == null) {
        host.log("agent_dm_link_skip reason=no_ready_session id=${taken.id} source=${taken.source}")
        return
    }
    val targetServer =
        session.servers.firstOrNull { server ->
            val serverSlug = server.slug
            serverSlug != null && serverSlug.equals(taken.link.serverSlug, ignoreCase = true)
        }
    if (targetServer == null) {
        host.log(
            "agent_dm_link_open result=server_not_found id=${taken.id} " +
                "slug=${taken.link.serverSlug} source=${taken.source}"
        )
        host.openServerNotFound()
        return
    }

    val targetServerId = targetServer.id
    val initialServerId =
        host.currentSelectedServerId()?.trim()?.takeIf(String::isNotBlank)
            ?: session.currentServerId
    var switchedServer = false
    if (initialServerId != targetServerId) {
        when (val switchResult = host.selectServer(targetServerId)) {
            is SharedAuthResult.Success -> {
                switchedServer = true
                host.onServerSwitched(switchResult.data, targetServerId)
            }
            is SharedAuthResult.Failure -> {
                host.onServerSwitchFailed(switchResult, targetServerId)
                return
            }
            SharedAuthResult.Unauthenticated -> {
                host.onUnauthenticated(targetServerId)
                return
            }
        }
    }
    host.onDismissServerMenu()

    val scopedServerId = ServerId(targetServerId)
    val members = host.awaitServerMembers(scopedServerId)
    val activeAfterMembersLoad = host.currentSelectedServerId()?.trim()?.takeIf(String::isNotBlank)
    if (activeAfterMembersLoad != null && activeAfterMembersLoad != targetServerId) {
        host.log(
            "agent_dm_link_abort reason=server_changed_during_members_load id=${taken.id} " +
                "targetServerId=$targetServerId activeServerId=$activeAfterMembersLoad"
        )
        return
    }

    val agent = members.firstOrNull { it.kind == MemberKind.Agent && it.id.value == taken.link.agentId }
    if (!canMessageAgentFromDmLink(agent, targetServerId) || agent == null) {
        host.openFallbackAgentProfile(
            targetServerId = targetServerId,
            agentId = taken.link.agentId,
            agent = agent,
            switchedServer = switchedServer,
            reason = if (agent == null) "agent_not_in_roster" else "agent_not_eligible",
        )
        return
    }

    val openResult =
        directMessageOpens.open(
            channelRepository = host.channelRepository(),
            serverId = scopedServerId,
            peerKind = MemberKind.Agent,
            peerId = agent.id,
            homeSnapshot = host.homeSnapshotFor(scopedServerId),
        )
    if (openResult == null) {
        host.log(
            "agent_dm_link_open result=already_opening id=${taken.id} source=${taken.source} " +
                "targetServerId=$targetServerId agentId=${agent.id.value}"
        )
        return
    }

    val activeAfterOpen = host.currentSelectedServerId()?.trim()?.takeIf(String::isNotBlank)
    if (activeAfterOpen != null && activeAfterOpen != targetServerId) {
        host.log(
            "agent_dm_link_abort reason=server_changed_during_dm_open id=${taken.id} " +
                "targetServerId=$targetServerId activeServerId=$activeAfterOpen"
        )
        return
    }

    when (openResult) {
        is DataResult.Content -> {
            val conversation = openResult.data.conversation
            val dmChannelId = conversation.channelId.value.trim()
            if (dmChannelId.isEmpty()) {
                host.openFallbackAgentProfile(
                    targetServerId = targetServerId,
                    agentId = taken.link.agentId,
                    agent = agent,
                    switchedServer = switchedServer,
                    reason = "empty_dm_channel_id",
                )
                return
            }
            val accountId = host.currentSession()?.user?.id?.trim()?.takeIf(String::isNotEmpty)
            if (accountId != null) {
                host.supplementOpenedDirectMessage(
                    authority =
                        OpenedDirectMessageAuthority(
                            serverId = scopedServerId,
                            accountId = MemberId(accountId),
                        ),
                    conversation = conversation,
                )
            }
            val draftFilled =
                taken.link.draftPreset?.let { preset ->
                    host.fillEmptyDirectMessageDraft(targetServerId, conversation, preset)
                }
            val intent =
                WindowNavigationIntent(
                    serverId = targetServerId,
                    sourceIdentity =
                        ConversationOpenSourceMessageIdentity(
                            source = ConversationOpenSource.MessageLink,
                            messageId = null,
                            channelId = dmChannelId,
                            conversationKind = ConversationKind.DirectMessage,
                        ),
                    source = AGENT_DM_LINK_NAVIGATION_SOURCE,
                    launchId = "agent-dm-link-${taken.id}",
                )
            val enqueued = host.enqueueDirectMessageNavigation(intent)
            host.log(
                "agent_dm_link_open result=dm id=${taken.id} source=${taken.source} " +
                    "targetServerId=$targetServerId agentId=${agent.id.value} channelId=$dmChannelId enqueued=$enqueued " +
                    "draftPreset=${taken.link.draftPreset?.key ?: "none"} draftFilled=${draftFilled ?: false}"
            )
        }
        is DataResult.Error,
        is DataResult.NoPermission,
        is DataResult.Empty -> {
            host.openFallbackAgentProfile(
                targetServerId = targetServerId,
                agentId = taken.link.agentId,
                agent = agent,
                switchedServer = switchedServer,
                reason = "open_dm_failed",
            )
        }
    }
}
