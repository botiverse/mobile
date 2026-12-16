@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.ReplyCacheProvenance
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.RaftStoreThreading
import build.raft.app.data.SharedAppLinkPreviewStore
import build.raft.app.data.SharedArtifactSummaryStore
import build.raft.app.data.SharedTasksDataStore
import build.raft.app.data.appLinkBatchReadMode
import build.raft.app.data.appLinkCardReadLocale
import build.raft.app.data.appLinkViewerKey
import build.raft.app.data.runtimeFormRequestLanguageTag
import build.raft.app.links.planRaftMessageLinks
import build.raft.app.model.ChannelId

internal const val DurableCardPrewarmMaxMessages = 12

/**
 * Picks up to [maxMessages] messages from [payload] that may carry App-link block cards or
 * Artifact cards on Frame 1:
 * - When [RaftThreadScreenPayload.focusedMessageId] is present, prioritizes the focused message
 *   and its immediate neighbors so focused historical jumps also hit disk cache on Frame 1.
 * - Then walks from the newest message backward (what `latest` opens render first).
 * - Also includes [RaftThreadScreenPayload.originMessage] for reply threads.
 */
internal fun selectDurableCardPrewarmMessages(
    payload: RaftThreadScreenPayload,
    maxMessages: Int = DurableCardPrewarmMaxMessages,
): List<Pair<String, String>> {
    if (maxMessages <= 0) return emptyList()
    val messages = payload.messages
    val selected = ArrayList<Pair<String, String>>(minOf(maxMessages, messages.size + 1))
    val seenIds = HashSet<String>(maxMessages)

    fun tryAdd(message: RaftThreadMessageItem?) {
        if (message == null || selected.size >= maxMessages) return
        if (message.isRetracted || message.hasLocalSendState()) return
        if (!message.id.isAppLinkMessageId() || "://" !in message.body) return
        if (seenIds.add(message.id)) {
            selected += message.id to message.body
        }
    }

    val focusedId = payload.focusedMessageId?.trim()?.takeIf { it.isNotEmpty() }
    if (focusedId != null) {
        val focusedIndex = messages.indexOfFirst { it.id == focusedId }
        if (focusedIndex >= 0) {
            val start = (focusedIndex - 2).coerceAtLeast(0)
            val end = (focusedIndex + 2).coerceAtMost(messages.lastIndex)
            for (idx in start..end) {
                tryAdd(messages[idx])
            }
        }
    }

    for (idx in messages.indices.reversed()) {
        if (selected.size >= maxMessages) break
        tryAdd(messages[idx])
    }

    tryAdd(payload.originMessage)
    return selected
}

/**
 * Hydrates display-only disk-cached App-link cards, Artifact summaries, and channel offline task
 * projections into memory before a thread's durable first frame is published, eliminating
 * cold-start post-open card and task-chip height growth (#proj-mobile:#687).
 */
internal suspend fun prewarmThreadDurableMessageCards(
    appLinkPreviewStore: SharedAppLinkPreviewStore,
    artifactSummaryStore: SharedArtifactSummaryStore,
    appHosts: Collection<String>,
    artifactsEnabled: Boolean,
    provenance: ReplyCacheProvenance,
    payload: RaftThreadScreenPayload,
    localeTag: String? = runtimeFormRequestLanguageTag(),
    tasksDataStore: SharedTasksDataStore? = null,
) {
    RaftStoreThreading.runOffStoreDispatcher {
        val serverId = provenance.serverId.trim().takeIf { it.isNotEmpty() } ?: return@runOffStoreDispatcher
        val principalId = provenance.principalId.trim().takeIf { it.isNotEmpty() } ?: return@runOffStoreDispatcher
        if (tasksDataStore != null && payload.supportsChannelTasks()) {
            val taskChannelId = payload.resolvedTaskLookupChannelId()?.trim()?.takeIf { it.isNotEmpty() }
            val environmentId = provenance.environmentId.trim().trimEnd('/')
            if (taskChannelId != null && environmentId.isNotEmpty()) {
                tasksDataStore.prewarmOfflineChannelProjectionIfEmpty(
                    serverId = serverId,
                    channelId = ChannelId(taskChannelId),
                    expectedOwnerIdentity = "$environmentId|$principalId",
                )
            }
        }
        val selected = selectDurableCardPrewarmMessages(payload)
        if (selected.isEmpty()) return@runOffStoreDispatcher
        val viewerKey = appLinkViewerKey(principalId, serverId)
        val mode = appLinkBatchReadMode(appLinkCardReadLocale(localeTag))
        appLinkPreviewStore.prewarmFromDisk(
            viewerKey = viewerKey,
            serverId = serverId,
            messages = selected,
            mode = mode,
        )
        if (!artifactsEnabled) return@runOffStoreDispatcher
        val targets = ArrayList<ArtifactLinkTarget>()
        val seenTargetKeys = HashSet<String>()
        for ((_, body) in selected) {
            for (target in planRaftMessageLinks(body, appHosts).objectTargets) {
                if (seenTargetKeys.add(target.key)) {
                    targets += target
                }
            }
        }
        if (targets.isNotEmpty()) {
            artifactSummaryStore.prewarmFromDisk(serverId = serverId, targets = targets)
        }
    }
}
