package build.raft.app.thread

import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.VoiceDictationLocalAgentHint
import build.raft.app.data.VoiceDictationLocalChannelHint
import build.raft.app.data.VoiceDictationLocalDmHint
import build.raft.app.data.VoiceDictationLocalHintSnapshot
import build.raft.app.data.VoiceDictationLocalMemberHint
import build.raft.app.data.VoiceDictationLocalRecentMessage
import build.raft.app.data.VoiceDictationLocalRecentTextSnapshot
import build.raft.app.data.collectVoiceDictationContactHintsFromSnapshot
import build.raft.app.data.collectVoiceDictationRecentTextFromSnapshot
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.model.hidesHumanDirectoryForViewer

// Synchronous, zero-network collection of local server-scoped contact, agent, and channel
// vocabulary hints for composer voice dictation (#wg-call:#10).
// Mirrors `botiverse/slock/packages/web/src/features/composer/voiceDictationLocalHints.ts`.

/**
 * Pure adapter mapping already-read in-memory [SharedHomeState] and [SharedServerMembersState]
 * into a server-scoped [VoiceDictationLocalHintSnapshot]. Returns `null` when [serverId] is blank
 * or does not match [currentServerId].
 */
internal fun buildLocalVoiceDictationHintSnapshot(
    serverId: String,
    currentServerId: String?,
    currentUserId: String?,
    activeChannelId: String? = null,
    homeState: SharedHomeState? = null,
    membersState: SharedServerMembersState? = null,
): VoiceDictationLocalHintSnapshot? {
    val cleanServerId = serverId.trim()
    val cleanCurrentServerId = currentServerId?.trim()
    if (cleanServerId.isEmpty() || cleanCurrentServerId.isNullOrEmpty() || cleanCurrentServerId != cleanServerId) {
        return null
    }
    val cleanUserId = currentUserId?.trim()?.takeIf { it.isNotEmpty() }

    val homeSnapshot =
        (homeState?.content as? SharedHomeContentState.Content)
            ?.snapshot
            ?.takeIf { it.server.id.value.trim() == cleanServerId }

    val rawMembersEntry = membersState?.entryFor(ServerId(cleanServerId))
    val membersEntry =
        rawMembersEntry?.takeIf { entry ->
            val ownerAccount = entry.ownerAccountId?.trim()?.takeIf { it.isNotEmpty() }
            entry.serverId.trim() == cleanServerId &&
                (cleanUserId == null || ownerAccount == null || ownerAccount == cleanUserId)
        }
    val profileCache = membersState?.profileCacheByServerId?.get(cleanServerId).orEmpty()

    val recentConversationIds =
        buildList {
            activeChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            if (homeSnapshot != null) {
                homeState?.selectedConversationId
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() && it !in this }
                    ?.let(::add)
            }
        }

    val dmChannels =
        homeSnapshot?.directMessages.orEmpty().map { dm ->
            val peerId = dm.presenceMemberId?.value?.trim()?.takeIf { it.isNotEmpty() }
            val peerProfile =
                peerId?.let { id -> membersEntry?.membersById?.get(id) ?: profileCache[id] }
            val rowDisplayName =
                dm.name.trim().takeIf {
                    it.isNotEmpty() && it != dm.channelId.value && it != dm.threadId.value
                }
            val peerDisplayName =
                peerProfile?.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: rowDisplayName
            val peerHandle =
                peerProfile?.handle?.trim()?.takeIf { it.isNotEmpty() }
            VoiceDictationLocalDmHint(
                id = dm.channelId.value,
                serverId = homeSnapshot?.server?.id?.value,
                peerDisplayName = peerDisplayName,
                peerName = peerHandle,
                archived = dm.archived,
                lastActivityAt = dm.lastMessageAt,
            )
        }

    val channels =
        homeSnapshot?.channels.orEmpty().map { ch ->
            VoiceDictationLocalChannelHint(
                id = ch.channelId.value,
                serverId = homeSnapshot?.server?.id?.value,
                name = ch.name,
                joined = ch.joined,
                archived = ch.archived,
                isDmOrThread =
                    ch.kind == ConversationKind.DirectMessage ||
                        ch.channelType.equals("dm", ignoreCase = true) ||
                        ch.channelType.equals("thread", ignoreCase = true) ||
                        !ch.loungeAgentId.isNullOrBlank(),
                lastActivityAt = ch.lastMessageAt,
            )
        }

    val rosterMembers = membersEntry?.members.orEmpty()
    val hidesHumanDirectory = membersEntry?.server?.hidesHumanDirectoryForViewer() == true
    val agents = ArrayList<VoiceDictationLocalAgentHint>()
    val members = ArrayList<VoiceDictationLocalMemberHint>()
    for (profile in rosterMembers) {
        val profileServerId = profile.serverId?.value?.trim()?.takeIf { it.isNotEmpty() } ?: cleanServerId
        when (profile.kind) {
            MemberKind.Agent -> {
                agents.add(
                    VoiceDictationLocalAgentHint(
                        id = profile.id.value,
                        serverId = profileServerId,
                        displayName = profile.displayName,
                        name = profile.handle,
                        deleted = !profile.agentDeletedAt.isNullOrBlank() || profile.inMemberLists == false,
                        serviceAgent = profile.raftbenchService,
                    ),
                )
            }
            MemberKind.Human -> {
                if (!hidesHumanDirectory) {
                    members.add(
                        VoiceDictationLocalMemberHint(
                            userId = profile.id.value,
                            serverId = profileServerId,
                            displayName = profile.displayName,
                            name = profile.handle,
                        ),
                    )
                }
            }
            MemberKind.System, MemberKind.External -> Unit
        }
    }

    return VoiceDictationLocalHintSnapshot(
        serverId = cleanServerId,
        currentServerId = cleanCurrentServerId,
        currentUserId = cleanUserId,
        recentConversationIds = recentConversationIds,
        dmChannels = dmChannels,
        channels = channels,
        agents = agents,
        members = members,
    )
}

/**
 * Synchronously collects up to 20 normalized contact, agent, and channel vocabulary hints strictly
 * scoped to [serverId] from already-hydrated in-memory stores on [sharedStores]. Performs zero
 * network calls, zero blocking I/O, and never crosses Server boundaries.
 */
internal fun collectLocalVoiceDictationContactHints(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    currentUserId: String?,
    activeChannelId: String? = null,
): List<String>? {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val homeStore = sharedStores.sharedHomeStore(storeScope)
    val homeState = homeStore?.state?.value
    val currentServerId =
        sharedStores.currentSelectedServerIdOrNull(storeScope)
            ?: (homeState?.content as? SharedHomeContentState.Content)
                ?.snapshot
                ?.server
                ?.id
                ?.value
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: sharedStores.authStore.readInMemorySessionSnapshot()?.session?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
    if (currentServerId != cleanServerId) return null

    val membersState =
        sharedStores.existingServerMembersStoreOrNull(storeScope, ServerId(cleanServerId))?.state?.value
    val effectiveUserId =
        currentUserId?.trim()?.takeIf { it.isNotEmpty() }
            ?: sharedStores.currentInstalledAppAccountIdSync()
    val snapshot =
        buildLocalVoiceDictationHintSnapshot(
            serverId = cleanServerId,
            currentServerId = currentServerId,
            currentUserId = effectiveUserId,
            activeChannelId = activeChannelId,
            homeState = homeState,
            membersState = membersState,
        ) ?: return null
    return collectVoiceDictationContactHintsFromSnapshot(snapshot)
}

/**
 * Pure adapter mapping already-loaded in-memory [RaftThreadMessageItem] rows into a server-scoped
 * [VoiceDictationLocalRecentTextSnapshot] (`#wg-live:#83`, `slock#19250`).
 *
 * When a reply thread has an [originMessage] not already at the start of [timelineMessages], it is
 * placed ahead of the replies so short/empty reply threads still carry the thread root as context
 * while keeping newest-first priority and strict `<= 6` messages / `<= 500` cp limits.
 */
internal fun buildLocalVoiceDictationRecentTextSnapshot(
    serverId: String,
    currentServerId: String?,
    channelId: String?,
    timelineMessages: List<RaftThreadMessageItem>,
    originMessage: RaftThreadMessageItem? = null,
    knownChannelServerId: String? = null,
): VoiceDictationLocalRecentTextSnapshot? {
    val cleanServerId = serverId.trim()
    val cleanCurrentServerId = currentServerId?.trim()
    val cleanChannelId = channelId?.trim()
    if (
        cleanServerId.isEmpty() ||
        cleanCurrentServerId.isNullOrEmpty() ||
        cleanCurrentServerId != cleanServerId ||
        cleanChannelId.isNullOrEmpty()
    ) {
        return null
    }
    // Scan backwards skipping obviously excluded rows until we collect up to 64 candidate chat
    // rows, so long runs of system notices/deleted rows never starve recent human prose while
    // keeping mic-press collection strictly bounded.
    val maxCandidates = 64
    val reversedCandidates = ArrayList<VoiceDictationLocalRecentMessage>(minOf(timelineMessages.size + 1, maxCandidates))
    var originSeenInTimeline = false
    val originId = originMessage?.id
    for (index in timelineMessages.lastIndex downTo 0) {
        val item = timelineMessages[index]
        if (originId != null && item.id == originId) originSeenInTimeline = true
        if (
            !item.deletedAt.isNullOrBlank() ||
            item.hiddenForMe ||
            item.messageType.equals("system", ignoreCase = true) ||
            item.deliveryState == ThreadMessageDeliveryFailed ||
            item.isVoiceCallRecordMessage() ||
            item.body.isBlank()
        ) {
            continue
        }
        reversedCandidates.add(item.toVoiceDictationLocalRecentMessage())
        if (reversedCandidates.size >= maxCandidates) break
    }
    if (
        originMessage != null &&
        !originSeenInTimeline &&
        reversedCandidates.size < maxCandidates &&
        timelineMessages.none { it.id == originMessage.id }
    ) {
        reversedCandidates.add(originMessage.toVoiceDictationLocalRecentMessage())
    }
    if (reversedCandidates.isEmpty()) return null
    reversedCandidates.reverse()
    val mapped = reversedCandidates
    return VoiceDictationLocalRecentTextSnapshot(
        serverId = cleanServerId,
        currentServerId = cleanCurrentServerId,
        channelId = cleanChannelId,
        messages = mapped,
        knownChannelServerId = knownChannelServerId,
    )
}

private fun RaftThreadMessageItem.toVoiceDictationLocalRecentMessage(): VoiceDictationLocalRecentMessage =
    VoiceDictationLocalRecentMessage(
        content = body,
        senderDisplayName = authorName,
        senderName = authorHandle,
        externalAuthorDisplayName = externalAuthor?.displayName,
        deleted = !deletedAt.isNullOrBlank() || hiddenForMe,
        isSystem = messageType.equals("system", ignoreCase = true),
        sendFailed = deliveryState == ThreadMessageDeliveryFailed,
        isVoiceCallRecord = isVoiceCallRecordMessage(),
    )

/**
 * Synchronously collects up to 6 recent visible messages (`<= 500` cp total) from the active
 * conversation's already-loaded in-memory timeline for v3 reusable WS `start.context.text`
 * (`#wg-live:#83`, `slock#19250`). Performs zero network/DB calls and never crosses Server boundaries.
 */
internal fun collectLocalVoiceDictationRecentText(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    channelId: String?,
    timelineMessages: List<RaftThreadMessageItem>,
    originMessage: RaftThreadMessageItem? = null,
    headerProjectionServerId: String? = null,
): String? {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val cleanChannelId = channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val homeState = sharedStores.sharedHomeStore(storeScope)?.state?.value
    val homeSnapshotServerId =
        (homeState?.content as? SharedHomeContentState.Content)
            ?.snapshot
            ?.server
            ?.id
            ?.value
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    val currentServerId =
        sharedStores.currentSelectedServerIdOrNull(storeScope)
            ?: homeSnapshotServerId
            ?: sharedStores.authStore.readInMemorySessionSnapshot()?.session?.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
    if (currentServerId != cleanServerId) return null

    val snapshot =
        buildLocalVoiceDictationRecentTextSnapshot(
            serverId = cleanServerId,
            currentServerId = currentServerId,
            channelId = cleanChannelId,
            timelineMessages = timelineMessages,
            originMessage = originMessage,
            knownChannelServerId = headerProjectionServerId?.trim()?.takeIf { it.isNotEmpty() },
        ) ?: return null
    return collectVoiceDictationRecentTextFromSnapshot(snapshot)
}
