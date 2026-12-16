package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import build.raft.app.RaftCoreInternalApi
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.DelegatedReceipt
import build.raft.app.data.RaftIntegrationsActionsPushApiClient
import build.raft.app.data.RaftIntegrationsActionsPushNetworkApi
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.delegatedReceiptMetadata
import build.raft.app.data.delegatedReceiptOf
import build.raft.app.data.messageUiMetadata
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val MAX_FETCHED_ACTION_METADATA_CACHE = 64

/**
 * On-display live `actionMetadata` fetcher for durable schema-v7 rows whose storage intentionally
 * omitted a large or viewer-scoped field (`#raft-architecture:#79`):
 * - `message-ui.snapshot` above the 64 KiB durable storage cap: fetched once on display via
 *   `GET /api/messages/context/:messageId?channelId=&before=0&after=0` and cached in memory.
 * - `delegated-receipt.retractable` (viewer-scoped, stripped on write): refreshed on display
 *   online so the Retract button reflects live server authorization while staying safely hidden
 *   offline.
 */
@OptIn(RaftCoreInternalApi::class)
internal class ThreadMessageActionMetadataHost(
    private val fetchActionMetadata: suspend (messageId: String) -> Pair<Boolean, WireActionCardMetadata?>,
) {
    private val fetchMutex = Mutex()
    private val messageUiCache = atomic(LinkedHashMap<String, Map<String, String>>())

    /**
     * Single bounded cache for fetched `delegated-receipt` rows (key presence means the server was
     * reached; value is `null` when the message no longer carries a receipt). Bounded eviction
     * removes the key itself so evicted entries can be refetched cleanly instead of deadlocking.
     */
    private val delegatedReceiptCache = atomic(LinkedHashMap<String, DelegatedReceipt?>())
    private val _delegatedReceipts = MutableStateFlow<Map<String, DelegatedReceipt>>(emptyMap())
    val delegatedReceipts: StateFlow<Map<String, DelegatedReceipt>> = _delegatedReceipts.asStateFlow()

    private fun messageUiCacheKey(messageId: String, sourceHash: String?): String =
        "$messageId:${sourceHash.orEmpty()}"

    fun peekMessageUiMetadata(messageId: String, sourceHash: String?): Map<String, String>? =
        messageUiCache.value[messageUiCacheKey(messageId, sourceHash)]

    suspend fun fetchMessageUiMetadata(
        messageId: String,
        sourceHash: String?,
    ): Pair<Boolean, Map<String, String>> {
        val key = messageUiCacheKey(messageId, sourceHash)
        messageUiCache.value[key]?.let { return true to it }
        return fetchMutex.withLock {
            messageUiCache.value[key]?.let { return@withLock true to it }
            val (reached, wire) =
                try {
                    fetchActionMetadata(messageId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    return@withLock false to emptyMap()
                }
            if (!reached) return@withLock false to emptyMap()
            val projected = wire?.messageUiMetadata().orEmpty()
            messageUiCache.update { existing ->
                LinkedHashMap(existing).apply {
                    put(key, projected)
                    while (size > MAX_FETCHED_ACTION_METADATA_CACHE) {
                        val oldest = keys.firstOrNull() ?: break
                        remove(oldest)
                    }
                }
            }
            true to projected
        }
    }

    suspend fun ensureDelegatedReceipt(messageId: String): DelegatedReceipt? {
        val currentCache = delegatedReceiptCache.value
        if (currentCache.containsKey(messageId)) {
            return currentCache[messageId]
        }
        return fetchMutex.withLock {
            val lockedCache = delegatedReceiptCache.value
            if (lockedCache.containsKey(messageId)) {
                return@withLock lockedCache[messageId]
            }
            val (reached, wire) =
                try {
                    fetchActionMetadata(messageId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    return@withLock null
                }
            if (!reached) return@withLock null
            val receipt = wire?.delegatedReceiptMetadata()?.let(::delegatedReceiptOf)
            var nextNonNull = emptyMap<String, DelegatedReceipt>()
            delegatedReceiptCache.update { existing ->
                LinkedHashMap(existing).apply {
                    remove(messageId)
                    put(messageId, receipt)
                    while (size > MAX_FETCHED_ACTION_METADATA_CACHE) {
                        val oldest = keys.firstOrNull() ?: break
                        remove(oldest)
                    }
                }.also { updated ->
                    nextNonNull = buildMap(updated.size) {
                        updated.forEach { (id, value) -> if (value != null) put(id, value) }
                    }
                }
            }
            _delegatedReceipts.value = nextNonNull
            receipt
        }
    }
}

internal val LocalThreadMessageActionMetadataHost =
    compositionLocalOf<ThreadMessageActionMetadataHost?> { null }

/**
 * Resolves the `channelId` query param for `GET /api/messages/context/:messageId`:
 * on a [RaftThreadSurfaceKind.ReplyThread], the thread's `originMessage` lives in `parentChannelId`
 * (sending `sourceThreadId` makes `messages/context` return 404), whereas reply messages resolve
 * under either `parentChannelId` or `streamChannelId`. Passing `parentChannelId` for the origin
 * message (and `defaultChannelId` otherwise) resolves both cleanly, including joint channels.
 */
internal fun resolveMessageActionMetadataFetchChannelId(
    surfaceKind: String,
    defaultChannelId: String?,
    parentChannelId: String?,
    originMessageId: String?,
    messageId: String,
): String? {
    val cleanDefault = defaultChannelId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanParent = parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanOriginId = originMessageId?.trim()?.takeIf { it.isNotEmpty() }
    return if (surfaceKind == RaftThreadSurfaceKind.ReplyThread && cleanOriginId != null && messageId == cleanOriginId) {
        cleanParent ?: cleanDefault
    } else {
        cleanDefault ?: cleanParent
    }
}

@OptIn(RaftCoreInternalApi::class)
@Composable
internal fun rememberThreadMessageActionMetadataHost(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    serverId: String?,
    surfaceKind: String,
    defaultChannelId: String?,
    parentChannelId: String?,
    originMessageId: String?,
): ThreadMessageActionMetadataHost {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanDefaultChannelId = defaultChannelId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanParentChannelId = parentChannelId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanOriginMessageId = originMessageId?.trim()?.takeIf { it.isNotEmpty() }
    return remember(
        sharedStores,
        storeScope,
        cleanServerId,
        surfaceKind,
        cleanDefaultChannelId,
        cleanParentChannelId,
        cleanOriginMessageId,
    ) {
        val apiClient =
            RaftIntegrationsActionsPushApiClient(
                RaftIntegrationsActionsPushNetworkApi(sharedStores.networkClient(storeScope)),
            )
        val serverOverride = cleanServerId?.let(::ServerId)
        ThreadMessageActionMetadataHost { messageId ->
            val resolvedChannelId =
                resolveMessageActionMetadataFetchChannelId(
                    surfaceKind = surfaceKind,
                    defaultChannelId = cleanDefaultChannelId,
                    parentChannelId = cleanParentChannelId,
                    originMessageId = cleanOriginMessageId,
                    messageId = messageId,
                )
            apiClient.rereadMessageActionMetadata(
                messageId = MessageId(messageId),
                channelId = resolvedChannelId,
                serverIdOverride = serverOverride,
            )
        }
    }
}
