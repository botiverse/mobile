package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

@RaftCoreInternalApi const val THREAD_REPLIES_SYNC_DOMAIN: String = "threadReplies"

@RaftCoreInternalApi data class ThreadRepliesPageIdentity(
    val serverId: String,
    val principalId: String,
    val parentScopeKind: String,
    val parentScopeId: String,
) {
    val key: String = listOf(serverId, principalId, parentScopeKind, parentScopeId).joinToString("\u001f")

    fun isValid(): Boolean =
        serverId.isNotBlank() &&
            principalId.isNotBlank() &&
            parentScopeKind in ThreadRepliesAllowedParentScopeKinds &&
            parentScopeId.isNotBlank()
}

@RaftCoreInternalApi data class ThreadRepliesScopeIdentity(
    val page: ThreadRepliesPageIdentity,
    val parentMessageId: String,
    val threadChannelId: String,
) {
    val scopeId: String =
        listOf(
            page.serverId,
            page.principalId,
            page.parentScopeKind,
            page.parentScopeId,
            parentMessageId,
            threadChannelId,
        ).joinToString("\u001f")

    fun isValid(): Boolean = page.isValid() && parentMessageId.isNotBlank() && threadChannelId.isNotBlank()
}

@RaftCoreInternalApi data class ThreadRepliesAuthoritativeSnapshot(
    val identity: ThreadRepliesScopeIdentity,
    val replies: List<ReplyPreview>,
    val replyCount: Int,
)

@RaftCoreInternalApi data class ThreadRepliesAcceptedProjection(
    val identity: ThreadRepliesScopeIdentity,
    val model: ThreadRepliesReadModel,
    val revision: Long,
    /**
     * The window was seeded from [RaftThreadReplyWindowCache] and has not been confirmed by an
     * authoritative summary or a realtime frame in this screen yet: its replyCount is a last-known
     * lower bound, never a reason to lower a fresher count.
     */
    val fromLocalCache: Boolean = false,
)

@RaftCoreInternalApi data class SeededThreadReplyWindowsResult(
    val seededCount: Int,
    val projections: Map<String, ThreadRepliesAcceptedProjection>,
)

@RaftCoreInternalApi typealias ThreadRepliesAuthoritativeCommit =
    () -> Map<String, ThreadRepliesAcceptedProjection>?

@RaftCoreInternalApi typealias ThreadRepliesAuthoritativeCommitAdmission =
    (ThreadRepliesAuthoritativeCommit) -> Map<String, ThreadRepliesAcceptedProjection>?

private data class ThreadRepliesDomainEvent(
    val reply: ReplyPreview,
    val replyCount: Int,
)

/**
 * Mobile host for the already-shipped replies SyncCore v1/null-epoch domain.
 *
 * A page request starts a generation before transport. Eligible create frames update the active
 * accepted core and are also parked. A successful embedded/targeted summary builds a replacement
 * core from the authoritative snapshot, replays that generation's parked frames with the shared
 * reducer, then atomically swaps. Missing/invalid summaries and stale generations never swap.
 */
@RaftCoreInternalApi class ThreadRepliesSyncHost(
    /** Deterministic concurrency seam: pending consumed, replacement not yet swapped. */
    private val beforeAuthoritativeSwap: (() -> Unit)? = null,
    /** Deterministic concurrency seam: current revisions re-read, Store callback not yet committed. */
    private val beforeProjectionCommit: (() -> Unit)? = null,
    /** Deterministic observation seam for owner/route retirement tests. */
    private val onAuthoritativeRebaselineAborted: ((ThreadRepliesPageIdentity, Long) -> Unit)? = null,
) {
    private class ScopeOwner(
        val identity: ThreadRepliesScopeIdentity,
        val lock: SynchronizedObject = SynchronizedObject(),
        var activeCore: SyncCore = newThreadRepliesSyncCore(),
        var revision: Long = 0L,
        var seededFromCache: Boolean = false,
    )

    private data class PendingRebaseline(
        val page: ThreadRepliesPageIdentity,
        val generation: Long,
        val parkedFrames: MutableMap<String, MutableList<SyncFrame>> = mutableMapOf(),
    )

    /** One linearization boundary for frame apply+park and pending consume+scope swap. */
    private val linearizationLock = SynchronizedObject()
    private val ownersLock = SynchronizedObject()
    private val owners = mutableMapOf<String, ScopeOwner>()
    private val pendingLock = SynchronizedObject()
    private val pendingByPage = mutableMapOf<String, PendingRebaseline>()

    private fun owner(identity: ThreadRepliesScopeIdentity): ScopeOwner =
        synchronized(ownersLock) { owners.getOrPut(identity.scopeId) { ScopeOwner(identity = identity) } }

    private fun ownerOrNull(scopeId: String): ScopeOwner? =
        synchronized(ownersLock) { owners[scopeId] }

    fun beginAuthoritativeRebaseline(page: ThreadRepliesPageIdentity, generation: Long): Boolean =
        synchronized(linearizationLock) {
            beginAuthoritativeRebaselineLocked(page, generation)
        }

    private fun beginAuthoritativeRebaselineLocked(page: ThreadRepliesPageIdentity, generation: Long): Boolean {
        if (!page.isValid() || generation <= 0L) return false
        return synchronized(pendingLock) {
            val current = pendingByPage[page.key]
            if (current != null && generation <= current.generation) {
                false
            } else {
                pendingByPage[page.key] = PendingRebaseline(page, generation)
                true
            }
        }
    }

    fun abortAuthoritativeRebaseline(page: ThreadRepliesPageIdentity, generation: Long) {
        val aborted =
            synchronized(linearizationLock) {
                synchronized(pendingLock) {
                    if (pendingByPage[page.key]?.generation == generation) {
                        pendingByPage.remove(page.key)
                        true
                    } else {
                        false
                    }
                }
            }
        if (aborted) {
            onAuthoritativeRebaselineAborted?.invoke(page, generation)
        }
    }

    /**
     * [baseline] is the replies window the Store currently renders for the frame's parent (cold
     * cache / last-known payload). It only seeds a scope this host has never seen, so the first
     * live frame folds into the visible rows instead of replacing them with a one-row window.
     */
    fun ingestFrame(
        page: ThreadRepliesPageIdentity,
        event: ThreadUpdated,
        baseline: ThreadRepliesReadModel? = null,
    ): ThreadRepliesAcceptedProjection? =
        synchronized(linearizationLock) {
            ingestFrameLocked(page, event, baseline)
        }

    private fun ingestFrameLocked(
        page: ThreadRepliesPageIdentity,
        event: ThreadUpdated,
        baseline: ThreadRepliesReadModel?,
    ): ThreadRepliesAcceptedProjection? {
        val identity = event.scopeIdentityOrNull(page) ?: return null
        val reply = event.latestReply ?: return null
        if (baseline != null) seedOwnerIfAbsent(identity, baseline)
        val frame =
            SyncFrame(
                scopeId = identity.scopeId,
                seq = reply.seq.toSyncSeq(),
                epoch = null,
                event = ThreadRepliesDomainEvent(reply, event.replyCount.coerceAtLeast(0)),
            )
        val scopeOwner = owner(identity)
        var revision = 0L
        val model =
            synchronized(scopeOwner.lock) {
                val before = scopeOwner.activeCore.threadRepliesState(identity.scopeId)
                val outcome = scopeOwner.activeCore.ingestFrame(THREAD_REPLIES_SYNC_DOMAIN, frame)
                var accepted = scopeOwner.activeCore.threadRepliesState(identity.scopeId)
                // The deployed v1 contract may redeliver an at/below-seam create with a newer
                // authoritative count. Generic SyncCore correctly drops it by seq; the replies
                // reducer still owns that count merge inside this domain host.
                if (outcome is SyncIngestOutcome.DuplicateDropped) {
                    val merged = accepted.applyReplyFrame(reply, event.replyCount, InlineThreadReplyPreviewLimit)
                    if (merged !== accepted) {
                        val syncState = scopeOwner.activeCore.scopeSyncState(THREAD_REPLIES_SYNC_DOMAIN, identity.scopeId)
                        val replacement = newThreadRepliesSyncCore()
                        replacement.ingestSnapshot(
                            THREAD_REPLIES_SYNC_DOMAIN,
                            SyncSnapshot(
                                scopeId = identity.scopeId,
                                watermark = syncState?.appliedSeq ?: reply.seq.toSyncSeq(),
                                epoch = null,
                                state = merged,
                            ),
                        )
                        scopeOwner.activeCore = replacement
                        accepted = merged
                    }
                }
                if (accepted != before) {
                    scopeOwner.revision += 1L
                    scopeOwner.seededFromCache = false
                }
                revision = scopeOwner.revision
                accepted
            }
        synchronized(pendingLock) {
            pendingByPage[page.key]
                ?.takeIf { it.page == page }
                ?.parkedFrames
                ?.getOrPut(identity.scopeId) { mutableListOf() }
                ?.add(frame)
        }
        return ThreadRepliesAcceptedProjection(identity, model, revision)
    }

    /**
     * Folds an edited reply (`thread:reply_updated`) into the accepted window of its scope, as web
     * `consumeThreadReplyUpdateWithSyncCore` does: only a reply the window already holds changes,
     * the seq watermark stays put, and nothing happens for a scope this host never accepted.
     * [baseline] seeds a never-seen scope from the rendered window, as [ingestFrame] does.
     */
    fun ingestReplyUpdate(
        page: ThreadRepliesPageIdentity,
        event: ThreadReplyUpdated,
        baseline: ThreadRepliesReadModel? = null,
    ): ThreadRepliesAcceptedProjection? =
        synchronized(linearizationLock) {
            if (event.parentChannelType != page.parentScopeKind || event.parentChannelId.value != page.parentScopeId) {
                return@synchronized null
            }
            val identity =
                ThreadRepliesScopeIdentity(page, event.parentMessageId.value, event.threadChannelId.value)
                    .takeIf(ThreadRepliesScopeIdentity::isValid)
                    ?: return@synchronized null
            if (baseline != null) seedOwnerIfAbsent(identity, baseline)
            val scopeOwner = ownerOrNull(identity.scopeId) ?: return@synchronized null
            synchronized(scopeOwner.lock) {
                val before = scopeOwner.activeCore.threadRepliesState(identity.scopeId)
                val updated = before.applyReplyUpdate(event.messageId.value, event.seq, event.content, event.updatedAt, event.attachmentCount)
                if (updated === before) return@synchronized null
                val syncState = scopeOwner.activeCore.scopeSyncState(THREAD_REPLIES_SYNC_DOMAIN, identity.scopeId)
                    ?: return@synchronized null
                val replacement = newThreadRepliesSyncCore()
                val outcome =
                    replacement.ingestSnapshot(
                        THREAD_REPLIES_SYNC_DOMAIN,
                        SyncSnapshot(
                            scopeId = identity.scopeId,
                            watermark = syncState.appliedSeq,
                            epoch = null,
                            state = updated,
                        ),
                    )
                if (outcome !is SyncIngestOutcome.Applied) return@synchronized null
                scopeOwner.activeCore = replacement
                scopeOwner.revision += 1L
                scopeOwner.seededFromCache = false
                ThreadRepliesAcceptedProjection(identity, updated, scopeOwner.revision)
            }
        }

    fun ingestAuthoritativeSnapshots(
        page: ThreadRepliesPageIdentity,
        generation: Long,
        snapshots: List<ThreadRepliesAuthoritativeSnapshot>,
        // The host lock remains outer so Store admission can hold its owner lock
        // through the swap without reversing the realtime host -> owner order.
        withCommitAdmission: ThreadRepliesAuthoritativeCommitAdmission? = null,
    ): Map<String, ThreadRepliesAcceptedProjection>? =
        synchronized(linearizationLock) {
            val commit = {
                ingestAuthoritativeSnapshotsLocked(page, generation, snapshots)
            }
            if (withCommitAdmission == null) {
                commit()
            } else {
                withCommitAdmission(commit)
            }
        }

    private fun ingestAuthoritativeSnapshotsLocked(
        page: ThreadRepliesPageIdentity,
        generation: Long,
        snapshots: List<ThreadRepliesAuthoritativeSnapshot>,
    ): Map<String, ThreadRepliesAcceptedProjection>? {
        if (snapshots.any { !it.identity.isValid() || it.identity.page != page }) return null
        val pending =
            synchronized(pendingLock) {
                pendingByPage[page.key]
                    ?.takeIf { it.page == page && it.generation == generation }
                    ?.also { pendingByPage.remove(page.key) }
            } ?: return null

        beforeAuthoritativeSwap?.invoke()

        val projections = linkedMapOf<String, ThreadRepliesAcceptedProjection>()
        for (snapshot in snapshots) {
            val identity = snapshot.identity
            val parked = pending.parkedFrames[identity.scopeId].orEmpty().sortedBy { it.seq }
            var replacementState =
                initialThreadRepliesReadModel(
                    replies = snapshot.replies,
                    replyCount = snapshot.replyCount.coerceAtLeast(0),
                    limit = InlineThreadReplyPreviewLimit,
                )
            var watermark = replacementState.snapshotSeq.toSyncSeq()
            for (frame in parked) {
                val event = frame.event as? ThreadRepliesDomainEvent ?: continue
                replacementState =
                    replacementState.applyReplyFrame(
                        reply = event.reply,
                        frameReplyCount = event.replyCount,
                        limit = InlineThreadReplyPreviewLimit,
                    )
                watermark = maxOf(watermark, frame.seq)
            }
            val replacement = newThreadRepliesSyncCore()
            val outcome =
                replacement.ingestSnapshot(
                    THREAD_REPLIES_SYNC_DOMAIN,
                    SyncSnapshot(
                        scopeId = identity.scopeId,
                        watermark = watermark,
                        epoch = null,
                        state = replacementState,
                    ),
                )
            if (outcome !is SyncIngestOutcome.Applied) return null
            val scopeOwner = owner(identity)
            val revision =
                synchronized(scopeOwner.lock) {
                    scopeOwner.activeCore = replacement
                    scopeOwner.revision += 1L
                    scopeOwner.seededFromCache = false
                    scopeOwner.revision
                }
            projections[identity.parentMessageId] =
                ThreadRepliesAcceptedProjection(identity, replacementState, revision)
        }
        return projections
    }

    /**
     * Seeds last-known windows from the durable reply-window cache (Hands dd79da45) so the first
     * frame and the first network commit of a cold-started screen carry the replies blocks. Only
     * scopes this host has never seen are seeded: anything accepted in this screen (authoritative
     * summary or realtime frame) is newer by construction. Returns the newly seeded projections,
     * keyed by parent message id.
     */
    fun seedCachedWindows(
        page: ThreadRepliesPageIdentity,
        windows: Map<String, RaftCachedThreadReplyWindow>,
    ): Map<String, ThreadRepliesAcceptedProjection> {
        if (!page.isValid() || windows.isEmpty()) return emptyMap()
        val seeded = linkedMapOf<String, ThreadRepliesAcceptedProjection>()
        synchronized(linearizationLock) {
            windows.forEach { (parentMessageId, window) ->
                val identity =
                    ThreadRepliesScopeIdentity(page, parentMessageId, window.threadChannelId)
                        .takeIf(ThreadRepliesScopeIdentity::isValid)
                        ?: return@forEach
                val model = window.model
                if (seedOwnerIfAbsent(identity, model)) {
                    seeded[parentMessageId] =
                        ThreadRepliesAcceptedProjection(identity, model, revision = 0L, fromLocalCache = true)
                }
            }
        }
        return seeded
    }

    /**
     * Seeds last-known windows from the durable reply-window cache for scopes this host has never
     * seen, and returns the host's current accepted projection for every scope represented in
     * [windows] or already owned in [page] for [parentMessageIds].
     *
     * Unlike [seedCachedWindows], scopes already owned in memory (from an earlier cold seed,
     * authoritative summary, or realtime frame) are returned with their current accepted model so
     * mid-channel durable jumps and disk pages never lose inline reply previews when `seededCount == 0`.
     */
    fun seedAndReadAcceptedWindows(
        page: ThreadRepliesPageIdentity,
        windows: Map<String, RaftCachedThreadReplyWindow>,
        parentMessageIds: Collection<String> = emptyList(),
    ): SeededThreadReplyWindowsResult {
        if (!page.isValid()) return SeededThreadReplyWindowsResult(0, emptyMap())
        var seededCount = 0
        val projections = linkedMapOf<String, ThreadRepliesAcceptedProjection>()
        synchronized(linearizationLock) {
            windows.forEach { (parentMessageId, window) ->
                val identity =
                    ThreadRepliesScopeIdentity(page, parentMessageId, window.threadChannelId)
                        .takeIf(ThreadRepliesScopeIdentity::isValid)
                        ?: return@forEach
                val model = window.model
                if (seedOwnerIfAbsent(identity, model)) {
                    seededCount += 1
                    projections[parentMessageId] =
                        ThreadRepliesAcceptedProjection(identity, model, revision = 0L, fromLocalCache = true)
                } else {
                    val existingOwner = ownerOrNull(identity.scopeId) ?: return@forEach
                    synchronized(existingOwner.lock) {
                        var accepted = existingOwner.activeCore.threadRepliesState(identity.scopeId)
                        if (
                            existingOwner.seededFromCache &&
                            model.replies.isNotEmpty() &&
                            (
                                accepted.replies.isEmpty() ||
                                    model.snapshotSeq > accepted.snapshotSeq ||
                                    model.replyCount > accepted.replyCount ||
                                    model.replies.size > accepted.replies.size
                                )
                        ) {
                            val merged = mergeMonotonicSeedModel(accepted, model)
                            if (merged.replies.isNotEmpty()) {
                                val watermark = maxOf(merged.snapshotSeq, merged.replies.maxOfOrNull { it.seq } ?: 0L)
                                val replacement = newThreadRepliesSyncCore()
                                val outcome =
                                    replacement.ingestSnapshot(
                                        THREAD_REPLIES_SYNC_DOMAIN,
                                        SyncSnapshot(
                                            scopeId = identity.scopeId,
                                            watermark = watermark.toSyncSeq(),
                                            epoch = null,
                                            state = merged,
                                        ),
                                    )
                                if (outcome is SyncIngestOutcome.Applied) {
                                    existingOwner.activeCore = replacement
                                    accepted = merged
                                }
                            }
                        }
                        if (accepted.replies.isNotEmpty()) {
                            projections[parentMessageId] =
                                ThreadRepliesAcceptedProjection(
                                    identity = existingOwner.identity,
                                    model = accepted,
                                    revision = existingOwner.revision,
                                    fromLocalCache = existingOwner.seededFromCache,
                                )
                        }
                    }
                }
            }
            val missingParentIds =
                parentMessageIds
                    .asSequence()
                    .map(String::trim)
                    .filter { it.isNotEmpty() && it !in projections }
                    .toSet()
            if (missingParentIds.isNotEmpty()) {
                val matchingOwners =
                    synchronized(ownersLock) {
                        owners.values.filter { scopeOwner ->
                            scopeOwner.identity.page == page &&
                                scopeOwner.identity.parentMessageId in missingParentIds
                        }
                    }
                matchingOwners.forEach { scopeOwner ->
                    synchronized(scopeOwner.lock) {
                        val accepted = scopeOwner.activeCore.threadRepliesState(scopeOwner.identity.scopeId)
                        if (accepted.replies.isNotEmpty()) {
                            val candidate =
                                ThreadRepliesAcceptedProjection(
                                    identity = scopeOwner.identity,
                                    model = accepted,
                                    revision = scopeOwner.revision,
                                    fromLocalCache = scopeOwner.seededFromCache,
                                )
                            val existing = projections[scopeOwner.identity.parentMessageId]
                            val prefersCandidate =
                                when {
                                    existing == null -> true
                                    candidate.fromLocalCache != existing.fromLocalCache -> !candidate.fromLocalCache
                                    candidate.revision != existing.revision -> candidate.revision > existing.revision
                                    else -> candidate.model.snapshotSeq > existing.model.snapshotSeq
                                }
                            if (prefersCandidate) {
                                projections[scopeOwner.identity.parentMessageId] = candidate
                            }
                        }
                    }
                }
            }
        }
        return SeededThreadReplyWindowsResult(
            seededCount = seededCount,
            projections = projections,
        )
    }

    /**
     * Installs a last-known [model] as the baseline of a scope this host has never seen. Returns
     * false (and changes nothing) when the scope already has an owner or the window is empty.
     */
    private fun seedOwnerIfAbsent(identity: ThreadRepliesScopeIdentity, model: ThreadRepliesReadModel): Boolean {
        if (model.replies.isEmpty()) return false
        if (ownerOrNull(identity.scopeId) != null) return false
        val watermark = maxOf(model.snapshotSeq, model.replies.maxOf { it.seq })
        val core = newThreadRepliesSyncCore()
        val outcome =
            core.ingestSnapshot(
                THREAD_REPLIES_SYNC_DOMAIN,
                SyncSnapshot(
                    scopeId = identity.scopeId,
                    watermark = watermark.toSyncSeq(),
                    epoch = null,
                    state = model,
                ),
            )
        if (outcome !is SyncIngestOutcome.Applied) return false
        return synchronized(ownersLock) {
            if (identity.scopeId in owners) {
                false
            } else {
                owners[identity.scopeId] = ScopeOwner(identity = identity, activeCore = core, seededFromCache = true)
                true
            }
        }
    }

    /**
     * Re-read accepted revisions and execute the Store projection commit while the same host
     * linearization lock is held. A realtime frame can therefore commit either before this block
     * (and be re-read here) or after it (and publish after HTTP), never in the rollback seam.
     */
    fun <T> withCurrentAcceptedProjections(
        identities: Collection<ThreadRepliesScopeIdentity>,
        block: (Map<String, ThreadRepliesAcceptedProjection>) -> T,
    ): T =
        synchronized(linearizationLock) {
            val current = linkedMapOf<String, ThreadRepliesAcceptedProjection>()
            identities.distinctBy { it.scopeId }.forEach { identity ->
                val scopeOwner = ownerOrNull(identity.scopeId) ?: return@forEach
                synchronized(scopeOwner.lock) {
                    current[identity.parentMessageId] =
                        ThreadRepliesAcceptedProjection(
                            identity = identity,
                            model = scopeOwner.activeCore.threadRepliesState(identity.scopeId),
                            revision = scopeOwner.revision,
                            fromLocalCache = scopeOwner.seededFromCache,
                        )
                }
            }
            beforeProjectionCommit?.invoke()
            block(current)
        }
}

private fun ThreadUpdated.scopeIdentityOrNull(page: ThreadRepliesPageIdentity): ThreadRepliesScopeIdentity? {
    val envelope = syncCoreReplyWindow ?: return null
    if (envelope.producer != ThreadRepliesSyncWindowProducer) return null
    if (envelope.rootKind != "message" || envelope.rootServerId != page.serverId) return null
    if (envelope.rootMessageId != parentMessageId.value) return null
    if (envelope.relationKind != "replies" || envelope.backing != "sync-scope") return null
    if (envelope.parentScopeServerId != page.serverId) return null
    if (envelope.parentScopeKind != page.parentScopeKind || envelope.parentScopeId != page.parentScopeId) return null
    if (envelope.windowKind != "sync-scope-window") return null
    // scopeCursor/epoch are intentionally not admission/version axes in v1/null-epoch compat.
    return ThreadRepliesScopeIdentity(
        page = page,
        parentMessageId = parentMessageId.value,
        threadChannelId = threadChannelId.value,
    ).takeIf(ThreadRepliesScopeIdentity::isValid)
}

private fun newThreadRepliesSyncCore(): SyncCore =
    createSyncCore(SyncCoreConfig(domains = listOf(threadRepliesSyncDomain())))

private fun threadRepliesSyncDomain(): SyncDomainConfig =
    SyncDomainConfig(
        name = THREAD_REPLIES_SYNC_DOMAIN,
        density = SyncDensity.Sparse,
        initialState = {
            initialThreadRepliesReadModel(emptyList(), 0, InlineThreadReplyPreviewLimit)
        },
        fold = { state, event, _ ->
            val current =
                state as? ThreadRepliesReadModel
                    ?: initialThreadRepliesReadModel(emptyList(), 0, InlineThreadReplyPreviewLimit)
            val replyEvent = event as? ThreadRepliesDomainEvent
            if (replyEvent == null) {
                current
            } else {
                current.applyReplyFrame(replyEvent.reply, replyEvent.replyCount, InlineThreadReplyPreviewLimit)
            }
        },
        fromSnapshot = { snapshot ->
            snapshot.state as? ThreadRepliesReadModel
                ?: initialThreadRepliesReadModel(emptyList(), 0, InlineThreadReplyPreviewLimit)
        },
    )

private fun SyncCore.threadRepliesState(scopeId: String): ThreadRepliesReadModel =
    state(THREAD_REPLIES_SYNC_DOMAIN, scopeId) as? ThreadRepliesReadModel
        ?: initialThreadRepliesReadModel(emptyList(), 0, InlineThreadReplyPreviewLimit)

private fun mergeMonotonicSeedModel(
    existing: ThreadRepliesReadModel,
    incoming: ThreadRepliesReadModel,
): ThreadRepliesReadModel {
    val targetCount = maxOf(existing.replyCount, incoming.replyCount)
    val rebuilt =
        initialThreadRepliesReadModel(
            replies = existing.replies + incoming.replies,
            replyCount = targetCount,
            limit = InlineThreadReplyPreviewLimit,
        )
    val finalSnapshotSeq = maxOf(rebuilt.snapshotSeq, existing.snapshotSeq, incoming.snapshotSeq)
    return if (rebuilt.snapshotSeq == finalSnapshotSeq) {
        rebuilt
    } else {
        rebuilt.copy(snapshotSeq = finalSnapshotSeq)
    }
}

private val ThreadRepliesAllowedParentScopeKinds = setOf("channel", "private", "joint", "dm")
