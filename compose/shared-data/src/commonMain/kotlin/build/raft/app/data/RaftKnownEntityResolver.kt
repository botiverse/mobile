package build.raft.app.data

import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftCoreInternalApi
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.conversationIdentityLikeTitle
import build.raft.app.model.conversationSafeDisplayTitleOrNull
import build.raft.app.toRaftAvatarLabel

/**
 * The identity a pushed page renders for. A known-entity candidate is usable only when it was
 * collected for this exact account and server (AGENTS.md: Route / PageData MVI Contract Rule).
 */
@RaftCoreInternalApi data class KnownEntityScope(
    val accountId: String,
    val serverId: ServerId,
) {
    fun normalizedOrNull(): KnownEntityScope? {
        val account = accountId.trim().takeIf { it.isNotBlank() } ?: return null
        val server = serverId.value.trim().takeIf { it.isNotBlank() } ?: return null
        return KnownEntityScope(accountId = account, serverId = ServerId(server))
    }
}

/** One in-memory store that may already hold a conversation row (Home sidebar, identity hub, Activity, ...). */
@RaftCoreInternalApi fun interface KnownConversationSource {
    fun conversation(scope: KnownEntityScope, id: String): SharedConversationDirectoryProjection?
}

/** One in-memory store that may already hold a server member profile ([SharedServerMembersStore], ...). */
@RaftCoreInternalApi fun interface KnownMemberSource {
    fun member(scope: KnownEntityScope, memberId: String): MemberProfile?
}

/**
 * Single lookup for "what does the app already know about this entity" so a pushed page can paint
 * its first frame from memory while its canonical load runs in the background.
 *
 * Results are candidate snapshots: they are identity-checked here (account + server + id) and the
 * caller must still let canonical page state win over them. Sources are consulted in order; the
 * first identity-matching row wins.
 */
@RaftCoreInternalApi class RaftKnownEntityResolver(
    private val conversationSources: List<KnownConversationSource>,
    private val memberSources: List<KnownMemberSource> = emptyList(),
) {
    fun conversation(
        scope: KnownEntityScope,
        ids: List<String>,
        dmPeerIdentity: MemberDetailIdentity? = null,
    ): SharedConversationDirectoryProjection? {
        val normalizedScope = scope.normalizedOrNull() ?: return null
        val normalizedIds =
            ids.asSequence()
                .map(String::trim)
                .filter(String::isNotBlank)
                .toList()
        val matchedConversation =
            normalizedIds.firstNotNullOfOrNull { id ->
                conversationSources.firstNotNullOfOrNull { source ->
                    source.conversation(normalizedScope, id)
                        ?.takeIf { it.matchesKnownIdentity(normalizedScope, id) }
                }
            }
        if (matchedConversation != null) return matchedConversation
        if (dmPeerIdentity != null) {
            return directMessageCandidateFromPeer(normalizedScope, normalizedIds, dmPeerIdentity)
        }
        return null
    }

    fun member(
        scope: KnownEntityScope,
        memberId: String,
    ): MemberProfile? {
        val normalizedScope = scope.normalizedOrNull() ?: return null
        val cleanMemberId = memberId.trim().takeIf(String::isNotBlank) ?: return null
        return memberSources.firstNotNullOfOrNull { source ->
            source.member(normalizedScope, cleanMemberId)
                ?.takeIf { it.matchesKnownMemberIdentity(normalizedScope, cleanMemberId) }
        }
    }

    private fun directMessageCandidateFromPeer(
        scope: KnownEntityScope,
        normalizedIds: List<String>,
        dmPeerIdentity: MemberDetailIdentity,
    ): SharedConversationDirectoryProjection? {
        val canonicalChannelId = normalizedIds.firstOrNull() ?: return null
        val peerSourceServerId = dmPeerIdentity.sourceServerId?.value?.trim()?.takeIf(String::isNotBlank)
        if (peerSourceServerId != null && peerSourceServerId != scope.serverId.value) return null
        val cleanPeerMemberId = dmPeerIdentity.memberId.value.trim().takeIf(String::isNotBlank) ?: return null
        val peerProfile = member(scope, cleanPeerMemberId) ?: return null
        if (peerProfile.kind != dmPeerIdentity.kind) return null
        val identityIds = normalizedIds.toSet() + cleanPeerMemberId
        val safeTitle =
            conversationSafeDisplayTitleOrNull(
                peerProfile.displayName.ifBlank { peerProfile.handle },
                identityIds,
            )?.takeUnless { candidate ->
                candidate.equals("Direct Message", ignoreCase = true) ||
                    candidate.equals("Channel", ignoreCase = true) ||
                    candidate.equals("Thread", ignoreCase = true) ||
                    conversationIdentityLikeTitle(candidate, identityIds)
            } ?: return null
        val avatarWireValue = peerProfile.avatar?.wireValue?.trim()?.takeIf(String::isNotBlank)
        val avatarLabel =
            peerProfile.avatarLabel.trim().takeIf(String::isNotBlank)
                ?: safeTitle.toRaftAvatarLabel()
        return SharedConversationDirectoryProjection(
            serverId = scope.serverId.value,
            canonicalChannelId = canonicalChannelId,
            aliases = normalizedIds.toSet(),
            conversationKind = ConversationKind.DirectMessage,
            surfaceKind = RaftThreadSurfaceKind.DirectMessage,
            channelKind = "dm",
            title = safeTitle,
            subtitle = null,
            avatarWireValue = avatarWireValue,
            avatarLabel = avatarLabel,
            peerIdentity = dmPeerIdentity,
        )
    }

    companion object {
        val Empty = RaftKnownEntityResolver(emptyList())
    }
}

private fun SharedConversationDirectoryProjection.matchesKnownIdentity(
    scope: KnownEntityScope,
    id: String,
): Boolean =
    serverId.trim() == scope.serverId.value &&
        (canonicalChannelId.trim() == id || aliases.any { it.trim() == id })

private fun MemberProfile.matchesKnownMemberIdentity(
    scope: KnownEntityScope,
    memberId: String,
): Boolean {
    if (id.value.trim() != memberId) return false
    val memberServer = serverId?.value?.trim()?.takeIf(String::isNotBlank)
    return memberServer == null || memberServer == scope.serverId.value
}

/**
 * Production wiring: the authority-checked identity hub first, then the live Home store (which
 * keeps every visited server's rows, including servers the hub evicted from its LRU), then the
 * live Activity store (unjoined channels, reply-thread parents, or DMs opened from Activity), and
 * finally the scoped server members store (brand-new DMs opened from Members, Search, or mentions).
 * Stores are looked up per call so stores created after the page mounted are still consulted.
 */
@RaftCoreInternalApi fun raftKnownEntityResolver(
    identityHub: () -> SharedConversationIdentityHub?,
    homeStore: () -> SharedHomeStore?,
    activityStore: () -> SharedActivityStore? = { null },
    serverMembersStore: () -> SharedServerMembersStore? = { null },
): RaftKnownEntityResolver =
    RaftKnownEntityResolver(
        conversationSources =
            listOf(
                KnownConversationSource { scope, id ->
                    identityHub()?.resolveProjectionFor(scope.accountId, scope.serverId, id)
                },
                KnownConversationSource { scope, id ->
                    homeStore()?.knownConversationCandidate(scope.accountId, scope.serverId, id)
                },
                KnownConversationSource { scope, id ->
                    activityStore()?.knownConversationCandidate(scope.accountId, scope.serverId, id)
                },
            ),
        memberSources =
            listOf(
                KnownMemberSource { scope, memberId ->
                    serverMembersStore()?.knownMemberCandidate(scope.accountId, scope.serverId, memberId)
                },
            ),
    )
