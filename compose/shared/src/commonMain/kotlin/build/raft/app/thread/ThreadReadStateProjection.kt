package build.raft.app.thread

import build.raft.app.ThreadRouteIdentity
import build.raft.app.messages
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.settings.observe
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.resolveThreadRouteIdentity
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Read pushes lower reply badges even when this page has not loaded the replies.
 * Kept by the visible store, bound to its existing account/environment owner and route.
 * A later hydration of the same reply range cannot resurrect a badge; additional replies
 * can still contribute unread. This is not a replacement for canonical refresh.
 */
internal class ThreadReadStateProjection {
    private data class Fact(val version: Long, val maxReadSeq: Long, val unreadCount: Int?, val replyCount: Int?, val latestReplySeq: Long?)
    private val lock = SynchronizedObject()
    private var owner: String? = null
    private var route: ThreadRouteIdentity? = null
    private val facts = linkedMapOf<String, Fact>()
    private val threadChannelIdByParentId = linkedMapOf<String, String>()

    fun observe(
        payload: RaftThreadScreenPayload,
        ownerScopeId: String,
        scopes: List<PerReceiverReadStateScope>,
        replyMetadataByParentId: Map<String, ThreadReplyMetadata> = emptyMap(),
    ) {
        synchronized(lock) {
            val identity = payload.resolveThreadRouteIdentity()
            if (owner != ownerScopeId || route != identity) {
                facts.clear()
                threadChannelIdByParentId.clear()
                owner = ownerScopeId
                route = identity
            }
            val parents = payload.messages + listOfNotNull(payload.originMessage)
            for (scope in scopes) {
                val maxReadSeq = scope.maxReadSeq ?: continue
                if (maxReadSeq < 0 || scope.readStateVersion <= 0) continue
                val previous = facts[scope.scopeId.value]
                if (previous != null && (scope.readStateVersion <= previous.version || maxReadSeq < previous.maxReadSeq)) continue
                val matchingParents =
                    parents.filter { parent ->
                        parent.threadChannelId == scope.scopeId.value ||
                            replyMetadataByParentId[parent.id]?.threadChannelId == scope.scopeId.value
                    }
                for (parent in matchingParents) {
                    threadChannelIdByParentId[parent.id] = scope.scopeId.value
                }
                val baseline =
                    matchingParents.maxOfOrNull { parent ->
                        maxOf(parent.replyCount, replyMetadataByParentId[parent.id]?.replyCount ?: 0)
                    }
                val latestSeq =
                    matchingParents
                        .flatMap { parent ->
                            val normalized = replyMetadataByParentId[parent.id]?.inlineReplies?.replies.orEmpty()
                            val embedded = parent.inlineReplies?.replies.orEmpty()
                            when {
                                normalized.isEmpty() -> embedded
                                embedded.isEmpty() -> normalized
                                else -> normalized + embedded
                            }
                        }
                        .mapNotNull { it.seq }
                        .maxOrNull()
                facts[scope.scopeId.value] = Fact(scope.readStateVersion, maxReadSeq, scope.unreadCount?.takeIf { it >= 0 }, baseline, latestSeq)
            }
            while (facts.size > 2048) facts.remove(facts.keys.first())
            while (threadChannelIdByParentId.size > 2048) {
                threadChannelIdByParentId.remove(threadChannelIdByParentId.keys.first())
            }
        }
    }

    // Duplicate/late content events must not undo a read. Require evidence of new replies;
    // after reading everything, the read watermark itself is a complete tail witness.
    fun contentChanged(threadChannelId: String, latestReplySeq: Long?) {
        synchronized(lock) {
            val fact = facts[threadChannelId] ?: return
            val tail = fact.latestReplySeq ?: fact.maxReadSeq.takeIf { fact.unreadCount == 0 }
            val tailAdvanced = tail != null && latestReplySeq != null && latestReplySeq > maxOf(tail, fact.maxReadSeq)
            if (tailAdvanced) facts[threadChannelId] = fact.copy(unreadCount = null)
        }
    }

    fun project(
        payload: RaftThreadScreenPayload,
        ownerScopeId: String?,
        replyMetadataByParentId: Map<String, ThreadReplyMetadata> = emptyMap(),
    ): RaftThreadScreenPayload =
        synchronized(lock) {
            if (ownerScopeId == null || ownerScopeId != owner || route != payload.resolveThreadRouteIdentity()) return@synchronized payload
            fun RaftThreadMessageItem.project(): RaftThreadMessageItem {
                val resolvedThreadChannelId =
                    threadChannelId?.takeIf { it.isNotBlank() }
                        ?: threadChannelIdByParentId[id]
                        ?: replyMetadataByParentId[id]?.threadChannelId
                val fact = facts[resolvedThreadChannelId] ?: return this
                val count = fact.unreadCount ?: return this
                val baseline = fact.replyCount ?: return this
                val upperBound = (count.toLong() + (replyCount.toLong() - baseline).coerceAtLeast(0)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val nextCount = minOf(unreadReplyCount, upperBound)
                val nextJump = if (upperBound == 0) null else firstUnreadReplyMessageId
                if (nextCount == unreadReplyCount && nextJump == firstUnreadReplyMessageId) return this
                return copy(unreadReplyCount = nextCount, firstUnreadReplyMessageId = nextJump)
            }
            val nextMessages = payload.messages.map { it.project() }
            val nextOrigin = payload.originMessage?.project()
            if (nextMessages == payload.messages && nextOrigin == payload.originMessage) payload
            else payload.copy(messages = nextMessages, originMessage = nextOrigin)
        }
}
