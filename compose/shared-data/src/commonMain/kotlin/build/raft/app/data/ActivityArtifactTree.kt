package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.links.raftMessageVisibleLinks
import build.raft.app.model.InboxItemKind
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry

/**
 * Activity Artifact tree grouping (`#wg-mobile-sync:#640`, `#proj-workspace:#533`,
 * botiverse/slock `#20319`, raft-design `#1747` / `#1751`): attaches conversation-homed
 * Artifact news directly under its parent conversation row (DM, channel, or followed thread/task)
 * behind [ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY].
 */

private const val MAX_LATEST_MESSAGE_ARTIFACT_LINKS: Int = 10

private val DefaultActivityArtifactAppHosts: List<String> = listOf("app.raft.build")

/**
 * Read-only evaluation of [ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY] for [serverId] combining the
 * server flag in [serverFeatureFlags] with any entitled process-local override in [registry].
 */
fun resolveEffectiveActivityArtifactTreeFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean {
    val normalizedServerId = serverId?.trim().orEmpty()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isActivityArtifactTreeEnabled(ServerId(normalizedServerId)) == true
    val snapshot = registry.snapshot(ACTIVITY_ARTIFACT_TREE_FEATURE_FLAG_KEY)
    if (!snapshot.entitled) return serverEffective
    return when (snapshot.mode) {
        DiagnosticFeatureFlagOverrideMode.ForceOn -> true
        DiagnosticFeatureFlagOverrideMode.ForceOff -> false
        DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
    }
}

/** Normalizes wire `latestMessageArtifactIds` from `GET /api/channels/inbox` / `inbox_row.v2`. */
internal fun parseWireLatestMessageArtifactIds(raw: List<String>?): List<String> {
    if (raw.isNullOrEmpty()) return emptyList()
    val seen = LinkedHashSet<String>(raw.size.coerceAtMost(MAX_LATEST_MESSAGE_ARTIFACT_LINKS))
    for (entry in raw) {
        val clean = entry.trim()
        if (clean.isEmpty()) continue
        val valid = artifactIdOrNull(clean) ?: continue
        seen += artifactCanonicalId(valid)
        if (seen.size >= MAX_LATEST_MESSAGE_ARTIFACT_LINKS) break
    }
    return if (seen.isEmpty()) emptyList() else seen.toList()
}

/**
 * Extracts canonical Artifact IDs (`pt_…`) visibly linked in a live message's text
 * (web `extractLatestMessageArtifactIds` in `activityArtifactLinks.ts`).
 */
@OptIn(RaftCoreInternalApi::class)
fun extractLatestMessageArtifactIds(
    content: String?,
    appHosts: Collection<String>? = null,
): List<String> {
    if (content.isNullOrBlank()) return emptyList()
    val hosts =
        if (appHosts != null) {
            appHosts.ifEmpty { DefaultActivityArtifactAppHosts }
        } else {
            val live = RaftClientConfigAppHosts.current
            if (live.isEmpty()) DefaultActivityArtifactAppHosts else live + DefaultActivityArtifactAppHosts
        }
    val visible = raftMessageVisibleLinks(content)
    if (visible.isEmpty()) return emptyList()
    val seen = LinkedHashSet<String>()
    for (link in visible) {
        val target = parseArtifactLinkTarget(link.href, hosts) ?: continue
        seen += target.canonicalId
        if (seen.size >= MAX_LATEST_MESSAGE_ARTIFACT_LINKS) break
    }
    return if (seen.isEmpty()) emptyList() else seen.toList()
}

/** Header metadata for a DM/channel brought back solely by Artifact news (no old message line). */
data class ActivityArtifactHomeMetadata(
    val kind: String, // "dm" or "channel"
    val channelId: String,
    val label: String?,
    val peerDisplayName: String?,
    val loungeAgent: ChannelLoungeAgent?,
)

/**
 * One visual entry in the Activity list when `activity_artifact_tree_v0` is on
 * (web `ActivityListEntry` in `activityArtifactTree.ts`):
 * - [Conversation]: a conversation row with zero or more attached Artifact rows (oldest -> newest).
 * - [ArtifactHome]: a Done or off-page DM/channel brought back by Artifact news without its old
 *   message line — header (conversation name & avatar) plus Artifact line(s).
 * - [StandaloneObject]: a standalone object row (server/public/orphan home, muted conversation,
 *   unfollowed/Done/missing thread or task, Artifacts filter, Pinned group, or flag off).
 */
sealed interface ActivityGroupedEntry {
    val key: String
    val sortAt: String

    data class Conversation(
        override val key: String,
        val item: InboxItem,
        /** Visible Artifact lines under this conversation (filtered by the read-collapse rule). */
        val artifacts: List<InboxItem>,
        /**
         * All active Artifacts grouped under this conversation, including read-collapsed ones, so
         * reading never moves/redates the row and Done clears both sides.
         */
        val allArtifacts: List<InboxItem>,
        override val sortAt: String,
    ) : ActivityGroupedEntry

    data class ArtifactHome(
        override val key: String,
        val home: ActivityArtifactHomeMetadata,
        val artifacts: List<InboxItem>,
        override val sortAt: String,
    ) : ActivityGroupedEntry

    data class StandaloneObject(
        override val key: String,
        val item: InboxItem,
        override val sortAt: String,
    ) : ActivityGroupedEntry
}

/** Attached Artifact lines for a pinned conversation row (in the Pinned group on `All`). */
data class PinnedConversationArtifacts(
    val artifacts: List<InboxItem>,
    val allArtifacts: List<InboxItem>,
    val sortAt: String,
)

data class GroupedActivityListResult(
    val entries: List<ActivityGroupedEntry>,
    val pinnedAttachments: Map<String, PinnedConversationArtifacts>,
)

fun artifactHomeGroupKey(kind: String, channelId: String): String = "artifact-home:$kind:$channelId"

/** Whether [parent]'s latest shown message visibly links [artifact]. */
fun isArtifactLinkedByLatestMessage(
    parent: InboxItem,
    artifact: InboxItem,
): Boolean {
    val objectId = artifact.activityObject?.objectId?.takeIf { it.isNotBlank() } ?: return false
    return objectId in parent.latestMessageArtifactIds
}

/**
 * Read-collapse rule (`raft-design` `#proj-workspace:#533`):
 * keep an unread Artifact line until it is read; once read, keep it only while the parent's latest
 * message links it or while that Artifact is currently open beside the list.
 */
fun shouldShowAttachedArtifact(
    parent: InboxItem,
    artifact: InboxItem,
    openItemKey: String?,
): Boolean {
    if (artifact.unreadCount > 0) return true
    if (isArtifactLinkedByLatestMessage(parent, artifact)) return true
    if (openItemKey != null && openItemKey == artifact.key) return true
    return false
}

/** The canonical activity timestamp of a conversation or object [InboxItem] (web `inboxItemTime`). */
fun activityItemSortTimestamp(item: InboxItem): String =
    when (item.kind) {
        InboxItemKind.Thread -> item.latestActivityAt ?: item.lastMessageAt.orEmpty()
        InboxItemKind.Object -> item.latestActivityAt ?: item.lastMessageAt ?: item.activityObject?.eventAt.orEmpty()
        else -> item.lastMessageAt ?: item.latestActivityAt.orEmpty()
    }

private fun newerActivityTimestamp(a: String, b: String): String {
    val aMs = parseRaftTimestampEpochMillisOrNull(a)
    val bMs = parseRaftTimestampEpochMillisOrNull(b)
    return when {
        aMs == null -> b
        bMs == null -> a
        bMs > aMs -> b
        else -> a
    }
}

/** Sorts Artifacts oldest -> newest so the newest is always last (at the bottom). */
private fun sortArtifactsOldestFirst(list: List<InboxItem>): List<InboxItem> {
    if (list.size <= 1) return list
    return list.sortedWith { left, right ->
        val lMs = parseRaftTimestampEpochMillisOrNull(activityItemSortTimestamp(left))
        val rMs = parseRaftTimestampEpochMillisOrNull(activityItemSortTimestamp(right))
        when {
            lMs == null && rMs == null -> 0
            lMs == null -> 1
            rMs == null -> -1
            lMs != rMs -> lMs.compareTo(rMs)
            else -> (left.activityObject?.objectId.orEmpty()).compareTo(right.activityObject?.objectId.orEmpty())
        }
    }
}

/**
 * Groups unpinned Activity rows (plus attachments onto [pinnedItems] conversations) into
 * [ActivityGroupedEntry] items according to `activity_artifact_tree_v0` (`slock#20319`).
 *
 * Preserves the incoming relative order for conversations while ordering grouped entries by
 * descending [ActivityGroupedEntry.sortAt] (or keeping exact flat order when [enabled] is false or
 * [isArtifactsFilter] is true).
 */
fun groupActivityListWithPins(
    items: List<InboxItem>,
    pinnedItems: List<InboxItem> = emptyList(),
    enabled: Boolean,
    isArtifactsFilter: Boolean,
    openItemKey: String?,
    isChannelMuted: (channelId: String) -> Boolean,
): GroupedActivityListResult {
    if (!enabled || isArtifactsFilter) {
        val flat =
            items.map { item ->
                val sortAt = activityItemSortTimestamp(item)
                if (item.kind == InboxItemKind.Object) {
                    ActivityGroupedEntry.StandaloneObject(key = item.key, item = item, sortAt = sortAt)
                } else {
                    ActivityGroupedEntry.Conversation(
                        key = item.key,
                        item = item,
                        artifacts = emptyList(),
                        allArtifacts = emptyList(),
                        sortAt = sortAt,
                    )
                }
            }
        return GroupedActivityListResult(entries = flat, pinnedAttachments = emptyMap())
    }

    val channelOrDmById = HashMap<String, InboxItem>()
    val followedThreadById = HashMap<String, InboxItem>()
    val pinnedConversations = ArrayList<InboxItem>()
    val conversations = ArrayList<InboxItem>()
    val objects = ArrayList<InboxItem>()

    for (item in pinnedItems) {
        if (item.kind == InboxItemKind.Object) continue
        pinnedConversations += item
        when (item.kind) {
            InboxItemKind.Channel, InboxItemKind.DirectMessage -> channelOrDmById[item.channelId.value] = item
            InboxItemKind.Thread ->
                if (item.isFollowing != false) {
                    val threadId = (item.threadChannelId ?: item.channelId).value
                    followedThreadById[threadId] = item
                }
            else -> Unit
        }
    }

    for (item in items) {
        if (item.kind == InboxItemKind.Object) {
            objects += item
            continue
        }
        conversations += item
        when (item.kind) {
            InboxItemKind.Channel, InboxItemKind.DirectMessage -> {
                if (item.channelId.value !in channelOrDmById) {
                    channelOrDmById[item.channelId.value] = item
                }
            }
            InboxItemKind.Thread ->
                if (item.isFollowing != false) {
                    val threadId = (item.threadChannelId ?: item.channelId).value
                    if (threadId !in followedThreadById) {
                        followedThreadById[threadId] = item
                    }
                }
            else -> Unit
        }
    }

    val visibleAttachedByParentKey = HashMap<String, MutableList<InboxItem>>()
    val allAttachedByParentKey = HashMap<String, MutableList<InboxItem>>()
    val homeGroups = LinkedHashMap<String, Pair<ActivityArtifactHomeMetadata, MutableList<InboxItem>>>()
    val standaloneObjects = ArrayList<InboxItem>()

    fun attachToParent(parent: InboxItem, obj: InboxItem) {
        allAttachedByParentKey.getOrPut(parent.key) { ArrayList() } += obj
        if (shouldShowAttachedArtifact(parent, obj, openItemKey)) {
            visibleAttachedByParentKey.getOrPut(parent.key) { ArrayList() } += obj
        }
    }

    for (obj in objects) {
        val row = obj.activityObject
        if (row == null || row.objectKind != "artifact") {
            standaloneObjects += obj
            continue
        }
        val homeKind = row.homeKind
        val homeChannelId = row.homeChannelId?.takeIf { it.isNotBlank() }
        if ((homeKind != "dm" && homeKind != "channel") || homeChannelId == null) {
            standaloneObjects += obj
            continue
        }
        if (isChannelMuted(homeChannelId)) {
            standaloneObjects += obj
            continue
        }
        val threadId = row.homeThreadChannelId?.takeIf { it.isNotBlank() }
        if (threadId != null) {
            val parentThread = followedThreadById[threadId]
            if (parentThread == null) {
                standaloneObjects += obj
            } else {
                attachToParent(parentThread, obj)
            }
            continue
        }

        val parentChat = channelOrDmById[homeChannelId]
        if (parentChat != null) {
            attachToParent(parentChat, obj)
            continue
        }

        // DM or channel is Done or off-page: header-only block (read Artifacts stay visible until Done/new message).
        val groupKey = artifactHomeGroupKey(homeKind, homeChannelId)
        val existing = homeGroups[groupKey]
        if (existing != null) {
            existing.second += obj
        } else {
            val meta =
                ActivityArtifactHomeMetadata(
                    kind = homeKind,
                    channelId = homeChannelId,
                    label = row.homeLabel,
                    peerDisplayName = row.homePeerDisplayName,
                    loungeAgent = row.homeLoungeAgent,
                )
            homeGroups[groupKey] = meta to mutableListOf(obj)
        }
    }

    val pinnedAttachments = HashMap<String, PinnedConversationArtifacts>()
    for (conv in pinnedConversations) {
        val rawAll = allAttachedByParentKey[conv.key]
        if (rawAll.isNullOrEmpty()) continue
        val rawVisible = visibleAttachedByParentKey[conv.key]
        val attached = if (rawVisible.isNullOrEmpty()) emptyList() else sortArtifactsOldestFirst(rawVisible)
        val allAttached = sortArtifactsOldestFirst(rawAll)
        var sortAt = activityItemSortTimestamp(conv)
        for (art in allAttached) {
            sortAt = newerActivityTimestamp(sortAt, activityItemSortTimestamp(art))
        }
        pinnedAttachments[conv.key] = PinnedConversationArtifacts(
            artifacts = attached,
            allArtifacts = allAttached,
            sortAt = sortAt,
        )
    }

    val entries = ArrayList<ActivityGroupedEntry>(conversations.size + homeGroups.size + standaloneObjects.size)
    for (conv in conversations) {
        val rawVisible = visibleAttachedByParentKey[conv.key]
        val rawAll = allAttachedByParentKey[conv.key]
        val attached = if (rawVisible.isNullOrEmpty()) emptyList() else sortArtifactsOldestFirst(rawVisible)
        val allAttached = if (rawAll.isNullOrEmpty()) emptyList() else sortArtifactsOldestFirst(rawAll)
        var sortAt = activityItemSortTimestamp(conv)
        for (art in allAttached) {
            sortAt = newerActivityTimestamp(sortAt, activityItemSortTimestamp(art))
        }
        entries += ActivityGroupedEntry.Conversation(
            key = conv.key,
            item = conv,
            artifacts = attached,
            allArtifacts = allAttached,
            sortAt = sortAt,
        )
    }
    for ((groupKey, pair) in homeGroups) {
        val sorted = sortArtifactsOldestFirst(pair.second)
        val sortAt = sorted.lastOrNull()?.let(::activityItemSortTimestamp).orEmpty()
        entries += ActivityGroupedEntry.ArtifactHome(
            key = groupKey,
            home = pair.first,
            artifacts = sorted,
            sortAt = sortAt,
        )
    }
    for (obj in standaloneObjects) {
        entries += ActivityGroupedEntry.StandaloneObject(
            key = obj.key,
            item = obj,
            sortAt = activityItemSortTimestamp(obj),
        )
    }

    val sortedEntries =
        entries
            .mapIndexed { index, entry -> Triple(entry, parseRaftTimestampEpochMillisOrNull(entry.sortAt), index) }
            .sortedWith { a, b ->
                val aMs = a.second
                val bMs = b.second
                when {
                    aMs == null && bMs == null -> a.third.compareTo(b.third)
                    aMs == null -> 1
                    bMs == null -> -1
                    aMs != bMs -> bMs.compareTo(aMs)
                    else -> a.third.compareTo(b.third)
                }
            }
            .map { it.first }

    return GroupedActivityListResult(
        entries = sortedEntries,
        pinnedAttachments = pinnedAttachments,
    )
}

/** Combined unread count of a grouped Activity entry (web `entryUnreadCount`). */
fun ActivityGroupedEntry.combinedUnreadCount(): Int =
    when (this) {
        is ActivityGroupedEntry.StandaloneObject -> item.unreadCount.coerceAtLeast(0)
        is ActivityGroupedEntry.ArtifactHome -> artifacts.sumOf { it.unreadCount.coerceAtLeast(0) }
        is ActivityGroupedEntry.Conversation -> item.unreadCount.coerceAtLeast(0) + artifacts.sumOf { it.unreadCount.coerceAtLeast(0) }
    }

/**
 * Comment excerpt carried by an Artifact row (web `artifactActivityExcerpt` in
 * `artifactActivityRow.ts`): non-null on comment/review rows (without a counted review summary) or
 * version rows that also carry unread comments, when either text or image count is present.
 */
data class ActivityArtifactCommentExcerpt(
    val text: String,
    val imagesCount: Int,
    val authorType: String?,
    val authorId: String?,
    val authorName: String?,
)

fun ActivityObjectRow.countedReviewCommentsOrNull(): Int? =
    if (eventKind == "review" && !targetReviewId.isNullOrBlank() && (targetReviewComments ?: 0) >= 1) {
        targetReviewComments
    } else {
        null
    }

fun InboxItem.activityArtifactCommentExcerpt(): ActivityArtifactCommentExcerpt? {
    val row = activityObject ?: return null
    val text = row.previewText?.trim().orEmpty()
    val images = row.previewImages?.takeIf { it > 0 } ?: 0
    if (text.isEmpty() && images == 0) return null
    if (row.eventKind == "version") {
        val unreadComments = if (unreadCount > 0) (row.unreadComments ?: 0) else 0
        if (unreadComments <= 0) return null
    } else if (row.eventKind != "comment" && row.eventKind != "review") {
        return null
    }
    if (row.countedReviewCommentsOrNull() != null) return null
    return ActivityArtifactCommentExcerpt(
        text = text,
        imagesCount = images,
        authorType = row.previewAuthorType ?: row.actorType.takeIf { it.isNotBlank() },
        authorId = row.previewAuthorId ?: row.actorId.takeIf { it.isNotBlank() },
        authorName = row.previewAuthorName ?: row.actorName,
    )
}
