package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProducerContext
import build.raft.app.ReplyCacheProvenance
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.RaftPrefetchRequestContext
import build.raft.app.data.RaftRateLimitNote
import build.raft.app.data.SelectedServerStore
import build.raft.app.data.SyncCorePrefetchFetchOutcome
import build.raft.app.data.SyncCorePrefetchFetcher
import build.raft.app.data.SyncCorePrefetchKind
import build.raft.app.data.SyncCorePrefetchResult
import build.raft.app.data.SyncCorePrefetchTarget
import build.raft.app.model.ChannelId
import build.raft.app.network.sync.ThreadDurableEnteredPage
import build.raft.app.settings.buildStandaloneConversationThreadLaunchPayload
import build.raft.app.taskConversationLaunchIdentity
import build.raft.app.threadPayloadOwnerScopeId
import build.raft.app.data.ScreenError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * #proj-mobile:#604 (Sync Core background prefetch, P1): loads one viewport target of the open channel, a
 * task conversation or a reply thread, exactly as its open would, and leaves the answer where that open
 * reads it:
 *
 * - memory: the app-scope payload cache's single-flight prewarm slot ([SharedThreadPayloadStore.prefetchPrewarm]),
 *   which the open consumes without a request ([SharedThreadPayloadStore.joinOrConsumePrewarmWithOutcome])
 *   or shows as its first frame;
 * - durable: the open's own verified page write ([SharedThreadDataSource.persistEnteredPageIfCurrent],
 *   ticket taken before the request), so the stored head moves through the same path as an open's.
 *
 * The fetch is the open's ([SharedThreadDataSource.fetchThreadPayloadForContext]) and runs inside the
 * queue's [build.raft.app.data.RaftPrefetchRequestContext]: every request is a Background GET with
 * `X-Raft-Prefetch`, and a write is refused. A reply thread's stream is resolved from the channel message
 * that shows it (as the channel page itself does), so the reply-by-parent `POST .../threads` is never
 * needed. Nothing here touches read state: no markRead, read cursor, unread count, room lease or presence.
 */
internal class ThreadSyncCorePrefetchLoader(
    private val dataSource: SharedThreadDataSource,
    private val payloadCache: SharedThreadPayloadStore,
    private val selectedServerStore: SelectedServerStore?,
    private val cacheReplyThreadResolution:
        (provenance: ReplyCacheProvenance, parentChannelId: String, parentMessageId: String, threadChannelId: String) -> Boolean,
    private val diagnosticsLogger: (String) -> Unit,
) : SyncCorePrefetchFetcher {
    /** The owner a viewport is submitted under: a change (account, server, binding) clears the queue. */
    suspend fun ownerKey(): String? = dataSource.captureReplyCacheProducerContext()?.provenance?.syncCorePrefetchOwnerKey()

    private fun ReplyCacheProvenance.syncCorePrefetchOwnerKey(): String? =
        namespaceId?.let { namespace -> "$namespace\u001f$bindingGeneration" }

    /**
     * True only while an open would take the cached payload as its answer without a request: a ready
     * prewarm of the current generation younger than the payload store's ready window. A cache entry
     * older than that window is only a first frame (the open fetches anyway), so it is prefetched again.
     */
    override suspend fun isFresh(target: SyncCorePrefetchTarget): Boolean {
        val provenance = dataSource.captureReplyCacheProducerContext()?.provenance ?: return false
        if (provenance.serverId != target.serverId) return false
        val ownerScopeId = provenance.threadPayloadOwnerScopeId ?: return false
        return payloadCache.hasFreshReadyPrewarm(target.serverId, target.channelId, ownerScopeId)
    }

    override suspend fun pausedForMillis(): Long {
        val provenance = dataSource.captureReplyCacheProducerContext()?.provenance ?: return 0L
        return payloadCache.prewarmRateLimitPause.remainingMillis(
            accountId = provenance.principalId,
            environmentId = provenance.environmentId,
            serverId = null,
        )
    }

    /**
     * #proj-mobile:#743: a `messages/context` 429 of a prefetch holds the account's other early loads too, on
     * every server. Any other 429 of a prefetch (the server may refuse prefetch traffic alone) stays with the
     * queue's own backoff.
     */
    private fun rateLimitNote(provenance: ReplyCacheProvenance): RaftRateLimitNote =
        RaftRateLimitNote { everyServer, retryAfterMillis ->
            if (everyServer) {
                val wait =
                    payloadCache.prewarmRateLimitPause.noteRateLimited(
                        accountId = provenance.principalId,
                        environmentId = provenance.environmentId,
                        serverId = null,
                        retryAfterMillis = retryAfterMillis,
                    )
                diagnosticsLogger("sync_core_prefetch_rate_limited waitMs=$wait")
            }
        }

    override suspend fun fetch(target: SyncCorePrefetchTarget, submittedOwner: String): SyncCorePrefetchFetchOutcome {
        val context =
            dataSource.captureReplyCacheProducerContext()
                ?: return failed("prefetch_auth_missing")
        val provenance = context.provenance
        // Queued under another owner (sign-out, account / server / auth generation change since): dropped.
        if (provenance.syncCorePrefetchOwnerKey() != submittedOwner) return failed("prefetch_owner_changed")
        if (provenance.serverId != target.serverId || selectedServerStore?.isSelected(target.serverId) == false) {
            return failed("prefetch_server_changed")
        }
        val ownerScopeId = provenance.threadPayloadOwnerScopeId ?: return failed("prefetch_owner_missing")
        val basePayload = basePayloadFor(target) ?: return failed("prefetch_identity_missing")
        if (target.kind == SyncCorePrefetchKind.ReplyThread) {
            // The channel message names its thread's stream: the same resolution the channel page records
            // (ThreadReplyParentMessages), so the fetch reads the stream directly instead of POSTing.
            val parentChannelId = target.parentChannelId ?: return failed("prefetch_identity_missing")
            val parentMessageId = target.parentMessageId ?: return failed("prefetch_identity_missing")
            if (!cacheReplyThreadResolution(provenance, parentChannelId, parentMessageId, target.channelId)) {
                return failed("prefetch_owner_changed")
            }
        }
        val routeIdentity = basePayload.resolveThreadRouteIdentity()
        val replyParent = basePayload.durableReplyParentOrNull()
        val ticket = dataSource.beginEnteredPageIfCurrent(routeIdentity, context, replyParent)
        var enteredPage: ThreadDurableEnteredPage? = null
        // The prewarm slot runs its fetch on the payload store's own scope: carry the prefetch's request
        // context (header, Background, no writes) into it.
        val prefetchRequestElement = currentCoroutineContext()[RaftPrefetchRequestContext]
        val prefetchRequest = prefetchRequestElement ?: EmptyCoroutineContext
        val prefetched =
            try {
                // A ready prewarm past the open's ready window is fetched again (the open would not take it).
                payloadCache.prefetchPrewarm(
                    serverId = target.serverId,
                    threadId = target.channelId,
                    ownerScopeId = ownerScopeId,
                    request = prefetchRequestElement,
                ) {
                    // This runs on the payload store's scope: the queue counts it as in flight until it ends,
                    // and an aborted prefetch (owner change, app backgrounded) does not start it.
                    prefetchRequestElement?.track(currentCoroutineContext()[Job])
                    if (prefetchRequestElement?.aborted == true) {
                        return@prefetchPrewarm DataResult.Error(ScreenError(code = SharedThreadPrefetchAbortedCode, retryable = true))
                    }
                    withContext(prefetchRequest + rateLimitNote(provenance)) {
                        dataSource.fetchThreadPayloadForContext(
                            basePayload = basePayload,
                            expectedContext = context,
                            persistResult = false,
                            reusePrewarm = false,
                            onEnteredPage = if (ticket != null) ({ page -> enteredPage = page }) else null,
                        ).let { fetched ->
                            if (
                                fetched is DataResult.Empty &&
                                fetched.reason == EmptyReason.NoMessages &&
                                basePayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread
                            ) {
                                DataResult.Content(basePayload.toEmptyReplyThreadPayload())
                            } else {
                                fetched
                            }
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                ticket?.let { withContext(NonCancellable) { dataSource.abandonEnteredPage(it) } }
                throw cancellation
            } catch (throwable: Throwable) {
                ticket?.let { withContext(NonCancellable) { dataSource.abandonEnteredPage(it) } }
                throw throwable
            }
        persistEnteredPage(ticket, enteredPage, basePayload, context)
        val result = prefetched.result
        diagnosticsLogger(
            "sync_core_prefetch_load kind=${target.kind.wireValue} target=${target.channelId.take(8)} " +
                "result=${result.threadDiagnosticsResult()} source=${prefetched.source.name} " +
                "durable=${enteredPage != null && ticket != null}"
        )
        // Nothing of the prefetch's own was fetched: not a prefetched target (no token's worth, no outcome).
        when (prefetched.source) {
            SharedThreadPrefetchSource.Fetched -> Unit
            SharedThreadPrefetchSource.ReadyFresh ->
                return SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Skipped, errorCode = "fresh")
            SharedThreadPrefetchSource.JoinedInFlight ->
                return SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Skipped, errorCode = "joined_prewarm")
        }
        return when (result) {
            is DataResult.Content -> SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Fetched)
            is DataResult.Empty -> SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Empty, errorCode = result.reason.name)
            is DataResult.NoPermission ->
                SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.NoPermission, errorCode = result.blocker.code)
            is DataResult.Error -> SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, errorCode = result.error.code)
        }
    }

    /** The page the request fetched goes through the open's verified write, or the ticket is released. */
    private suspend fun persistEnteredPage(
        ticket: build.raft.app.network.sync.ThreadDurableEnterTicket?,
        page: ThreadDurableEnteredPage?,
        basePayload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
    ) {
        ticket ?: return
        try {
            if (page == null || page.channelId != ticket.channelId) {
                withContext(NonCancellable) { dataSource.abandonEnteredPage(ticket) }
                return
            }
            dataSource.persistEnteredPageIfCurrent(
                ticket = ticket,
                stamp = ticket.stamp,
                page = page,
                routeIdentity = basePayload.resolveThreadRouteIdentity(),
                context = context,
                replyParent = basePayload.durableReplyParentOrNull(),
            )
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable) { dataSource.abandonEnteredPage(ticket) }
            throw cancellation
        } catch (throwable: Throwable) {
            withContext(NonCancellable) { dataSource.abandonEnteredPage(ticket) }
            diagnosticsLogger("sync_core_prefetch_durable_failed reason=${throwable::class.simpleName ?: "unknown"}")
        }
    }

    private fun failed(code: String) = SyncCorePrefetchFetchOutcome(SyncCorePrefetchResult.Error, errorCode = code)

    private fun basePayloadFor(target: SyncCorePrefetchTarget): RaftThreadScreenPayload? =
        when (target.kind) {
            // The payload a task card's open starts from (buildTaskOpenLaunchPayload, unanchored).
            SyncCorePrefetchKind.TaskConversation ->
                buildStandaloneConversationThreadLaunchPayload(
                    conversation = taskConversationLaunchIdentity(ChannelId(target.channelId)),
                    timeContext = null,
                )?.toInitialPayloadOrNull(fallbackInstanceId = "sync-core-prefetch-${target.channelId}")
            // The payload the Activity / unread-pill reply prewarm warms and the reply open consumes.
            SyncCorePrefetchKind.ReplyThread -> {
                val parentChannelId = target.parentChannelId?.takeIf { it.isNotBlank() }
                val parentMessageId = target.parentMessageId?.takeIf { it.isNotBlank() }
                if (parentChannelId == null || parentMessageId == null || parentChannelId == target.channelId) {
                    null
                } else {
                    RaftThreadScreenPayload(
                        status = "loading",
                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                        channelKind = RaftThreadSurfaceKind.ReplyThread,
                        sourceThreadId = target.channelId,
                        streamChannelId = target.channelId,
                        parentChannelId = parentChannelId,
                        parentMessageId = parentMessageId,
                        originParentMessageId = parentMessageId,
                    )
                }
            }
        }
}
