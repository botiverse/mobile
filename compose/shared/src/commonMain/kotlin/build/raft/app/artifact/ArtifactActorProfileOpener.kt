package build.raft.app

import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.Pager
import build.raft.app.data.ArtifactsHomeActor
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.artifactActorMemberKindOrNull
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.members.MemberDetailProfileChannelIdKey
import build.raft.app.members.RaftMembersPayload
import build.raft.app.members.toMemberDetailPageData
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.shell.openRaftPage

/**
 * Resolves the authoritative [ServerId] for opening an Artifact actor's native profile card from
 * [serverId]: uses the local server roster or profile cache when present, falls back to
 * [SharedServerMembersStore.jointActors] (`homeServerId`) so joint-channel peer actors open in
 * `RemoteProfileOnly` mode, and otherwise uses [serverId].
 */
internal fun resolveRaftArtifactActorSourceServerId(
    actorId: String,
    kind: MemberKind,
    serverId: String?,
    membersStore: SharedServerMembersStore?,
): ServerId? {
    val cleanActorId = actorId.trim().takeIf { it.isNotEmpty() } ?: return null
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val store = membersStore ?: return ServerId(cleanServerId)
    val state = store.state.value
    val localMember = state.entriesByServerId[cleanServerId]?.membersById?.get(cleanActorId)
    if (localMember != null) {
        val localServerId = localMember.serverId?.value?.trim()?.takeIf { it.isNotEmpty() }
        return ServerId(localServerId ?: cleanServerId)
    }
    val cachedProfile = state.profileCacheByServerId[cleanServerId]?.get(cleanActorId)
    val cachedServerId = cachedProfile?.serverId?.value?.trim()?.takeIf { it.isNotEmpty() }
    if (cachedServerId != null) {
        return ServerId(cachedServerId)
    }
    val jointActor = store.jointActors?.current(ServerId(cleanServerId), cleanActorId, kind)
    val jointHomeServerId = jointActor?.homeServerId?.trim()?.takeIf { it.isNotEmpty() }
    if (jointHomeServerId != null) {
        return ServerId(jointHomeServerId)
    }
    return ServerId(cleanServerId)
}

/** Builds identity-only [MEMBER_DETAIL_PAGE] `pageData` for an Artifact actor profile open. */
internal fun raftArtifactActorProfilePageData(
    actorId: String,
    kind: MemberKind,
    sourceServerId: ServerId?,
    instancePrefix: String,
    profileChannelId: String? = null,
): JSONObject? {
    val cleanId = actorId.trim().takeIf { it.isNotEmpty() } ?: return null
    val identity = MemberDetailIdentity(MemberId(cleanId), kind, sourceServerId)
    val pageData = RaftMembersPayload(instanceId = instancePrefix).toMemberDetailPageData(identity) ?: return null
    val cleanChannelId = profileChannelId?.trim()?.takeIf { it.isNotEmpty() }
    if (kind == MemberKind.Human && cleanChannelId != null) {
        pageData.put(MemberDetailProfileChannelIdKey, cleanChannelId)
    }
    return pageData
}

/**
 * Opens the native Agent or Human profile card ([MEMBER_DETAIL_PAGE]) over the current surface
 * (or in the wide supporting Profile column when inside a pane host).
 */
internal fun Pager.openRaftArtifactActorProfilePage(
    actorId: String,
    kind: MemberKind,
    serverId: String?,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope?,
    instancePrefix: String,
    profileChannelId: String? = null,
): Boolean {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val membersStore =
        storeScope?.let { scope ->
            runCatching { sharedStores.serverMembersStore(scope) }.getOrNull()
        }
    val sourceServerId = resolveRaftArtifactActorSourceServerId(actorId, kind, cleanServerId, membersStore)
    val pageData =
        raftArtifactActorProfilePageData(
            actorId = actorId,
            kind = kind,
            sourceServerId = sourceServerId,
            instancePrefix = instancePrefix,
            profileChannelId = profileChannelId,
        ) ?: return false
    return openRaftPage(
        pageName = MEMBER_DETAIL_PAGE,
        pageData = pageData,
        storeScopeOverride = storeScope,
    )
}

/** Opens [actor]'s native profile card when [actor] is openable ([isOpenableArtifactActor]). */
internal fun Pager.openRaftArtifactActorProfile(
    actor: ArtifactsHomeActor?,
    serverId: String?,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope?,
    instancePrefix: String,
    profileChannelId: String? = null,
): Boolean {
    val actorId = actor?.id?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val kind = artifactActorMemberKindOrNull(actor) ?: return false
    return openRaftArtifactActorProfilePage(
        actorId = actorId,
        kind = kind,
        serverId = serverId,
        sharedStores = sharedStores,
        storeScope = storeScope,
        instancePrefix = instancePrefix,
        profileChannelId = profileChannelId,
    )
}
