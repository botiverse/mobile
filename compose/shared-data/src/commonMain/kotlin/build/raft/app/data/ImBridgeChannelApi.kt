package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Unified IM Bridge channel endpoints (`botiverse/slock` `origin/staging` `caa599f52`,
 * `#botiverse-raft-IM-bridge:#87`, `packages/shared/src/imBridges.ts`,
 * `packages/server/src/routes/imBridgeChannel.ts`, `packages/server/src/routes/imBridges.ts`):
 *
 * - `GET    channels/:id/im-bridge`
 * - `GET    channels/:id/im-bridge/conversations?provider=<provider>`
 * - `PUT    channels/:id/im-bridge` `{ provider, conversationId, replaces?: { bindingId, bindingEpoch } }`
 * - `DELETE channels/:id/im-bridge` `{ expectedBindingId, expectedBindingEpoch }`
 * - `POST   channels/:id/im-bridge/pause` `{ expectedBindingId, expectedBindingEpoch }`
 * - `POST   channels/:id/im-bridge/resume` `{ expectedBindingId, expectedBindingEpoch }`
 *
 * All responses are decoded leniently (`ignoreUnknownKeys = true`) so future providers,
 * statuses, or extra fields never crash older clients. Requests are encoded strictly so
 * omitted optional fields like `replaces` are never serialized as `null`.
 */
const val IM_BRIDGE_PROVIDER_SLACK: String = "slack"
const val IM_BRIDGE_PROVIDER_FEISHU: String = "feishu"

/** Providers in canonical display order (matching web `IM_BRIDGE_PROVIDER_IDS`). */
val IM_BRIDGE_KNOWN_PROVIDER_IDS: List<String> =
    listOf(IM_BRIDGE_PROVIDER_SLACK, IM_BRIDGE_PROVIDER_FEISHU)

const val IM_BRIDGE_CODE_LINK_CHANGED: String = "im_bridge_link_changed"
const val IM_BRIDGE_REASON_CONNECTION_CHANGED: String = "connection_changed"
const val IM_BRIDGE_CODE_CONVERSATION_TAKEN: String = "im_bridge_conversation_linked_elsewhere"
const val IM_BRIDGE_CODE_CONVERSATION_UNAVAILABLE: String = "im_bridge_conversation_unavailable"
const val IM_BRIDGE_CODE_PROVIDER_NEEDS_ATTENTION: String = "im_bridge_provider_needs_attention"
const val IM_BRIDGE_CODE_FEISHU_STATEMENT_REQUIRED: String = "feishu_group_msg_statement_required"

/** Status of a channel's IM link (`IM_BRIDGE_LINK_STATUSES`). */
enum class ImBridgeLinkStatus {
    Syncing,
    Pending,
    Paused,
    Stuck,
    ;

    companion object {
        fun fromWire(value: String?): ImBridgeLinkStatus? =
            when (value?.trim()?.lowercase()) {
                "syncing" -> Syncing
                "pending" -> Pending
                "paused" -> Paused
                "stuck" -> Stuck
                else -> null
            }
    }
}

/** Why a provider cannot link this channel right now (`IM_BRIDGE_CHANNEL_UNUSABLE_REASONS`). */
enum class ImBridgeChannelUnusableReason {
    Disabled,
    NotConnected,
    SettingUp,
    NeedsAttention,
    Unavailable,
    ChannelKind,
    Unknown,
    ;

    companion object {
        fun fromWire(value: String?): ImBridgeChannelUnusableReason? {
            val normalized = value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return when (normalized) {
                "disabled" -> Disabled
                "not_connected" -> NotConnected
                "setting_up" -> SettingUp
                "needs_attention" -> NeedsAttention
                "unavailable" -> Unavailable
                "channel_kind" -> ChannelKind
                else -> Unknown
            }
        }
    }
}

/** Outcome returned by channel-level link mutations (`IM_BRIDGE_CHANNEL_LINK_OUTCOMES`). */
enum class ImBridgeChannelLinkOutcome {
    Linked,
    Waiting,
    Unchanged,
    Unlinked,
    Paused,
    Resumed,
    Unknown,
    ;

    companion object {
        fun fromWire(value: String?): ImBridgeChannelLinkOutcome =
            when (value?.trim()?.lowercase()) {
                "linked" -> Linked
                "waiting" -> Waiting
                "unchanged" -> Unchanged
                "unlinked" -> Unlinked
                "paused" -> Paused
                "resumed" -> Resumed
                else -> Unknown
            }
    }
}

/** Remote IM conversation identified by a channel link. */
data class ImBridgeRemoteConversation(
    val id: String,
    val name: String? = null,
)

/** Optimistic concurrency coordinates for an IM bridge link (`ImBridgeLinkRef`). */
data class ImBridgeLinkRef(
    val bindingId: String,
    val bindingEpoch: Long,
)

/** One channel's active/pending/paused/stuck link to an IM conversation (`ImBridgeLink`). */
data class ImBridgeLink(
    val provider: String,
    val raftChannelId: String,
    val remoteConversation: ImBridgeRemoteConversation,
    val status: ImBridgeLinkStatus,
    val reason: String? = null,
    val bindingId: String,
    val bindingEpoch: Long,
) {
    fun ref(): ImBridgeLinkRef = ImBridgeLinkRef(bindingId = bindingId, bindingEpoch = bindingEpoch)
}

/** User-visible provider capabilities (`ImBridgeProviderUserCapabilities`). */
data class ImBridgeProviderCapabilities(
    val pausable: Boolean = false,
    val deliveriesList: Boolean = false,
    val reauthorize: Boolean = false,
    val replaceCredentials: Boolean = false,
)

/** One provider entry in `GET /api/channels/:id/im-bridge` (`ImBridgeChannelProvider`). */
data class ImBridgeChannelProvider(
    val id: String,
    val displayName: String,
    val usable: Boolean,
    val unusableReason: ImBridgeChannelUnusableReason? = null,
    val attentionReason: String? = null,
    val accountName: String? = null,
    val conversationsPath: String? = null,
    val capabilities: ImBridgeProviderCapabilities = ImBridgeProviderCapabilities(),
)

/** Response of `GET /api/channels/:id/im-bridge` (`ImBridgeChannelStateResponse`). */
data class ImBridgeChannelState(
    val channelId: String,
    val canManage: Boolean,
    val link: ImBridgeLink?,
    val providers: List<ImBridgeChannelProvider>,
)

/** One candidate conversation from `GET /api/channels/:id/im-bridge/conversations`. */
data class ImBridgeConversationOption(
    val id: String,
    val name: String? = null,
    val available: Boolean,
    val unavailableReason: String? = null,
    val current: Boolean = false,
)

/** Response of `GET /api/channels/:id/im-bridge/conversations`. */
data class ImBridgeConversationsPage(
    val provider: String,
    val conversations: List<ImBridgeConversationOption>,
)

/** Request body of `PUT /api/channels/:id/im-bridge` (`ImBridgeChannelLinkRequest`). */
data class ImBridgeChannelLinkRequest(
    val provider: String,
    val conversationId: String,
    val replaces: ImBridgeLinkRef? = null,
)

/** Response of `PUT`/`DELETE` `/api/channels/:id/im-bridge` and `POST .../pause|resume`. */
data class ImBridgeChannelLinkResult(
    val outcome: ImBridgeChannelLinkOutcome,
    val waitingReason: String? = null,
    val link: ImBridgeLink? = null,
)

/** Why a chosen conversation was refused by `PUT /api/channels/:id/im-bridge`. */
enum class ImBridgeConversationRefusal {
    /** 409 `im_bridge_conversation_linked_elsewhere`. */
    Taken,

    /** 409 `im_bridge_conversation_unavailable`. */
    Unavailable,
}

/** Structured refusal/transport error from the unified IM bridge channel API. */
data class ImBridgeApiError(
    val httpStatus: Int,
    val code: String? = null,
    val reason: String? = null,
    val serverMessage: String? = null,
    val traceId: String? = null,
    val retryable: Boolean = false,
) {
    /** Someone else changed this channel's link since it was read (409 `im_bridge_link_changed`). */
    fun isLinkChanged(): Boolean = code == IM_BRIDGE_CODE_LINK_CHANGED

    /**
     * The link is as it was, but the chosen conversation's connection changed meanwhile
     * (409 `im_bridge_link_changed` with `reason: "connection_changed"`).
     */
    fun isConnectionChanged(): Boolean =
        isLinkChanged() && reason == IM_BRIDGE_REASON_CONNECTION_CHANGED

    /** The chosen conversation is already taken elsewhere or unavailable (`imBridgeConversationRefusal`). */
    fun conversationRefusal(): ImBridgeConversationRefusal? =
        when (code) {
            IM_BRIDGE_CODE_CONVERSATION_TAKEN -> ImBridgeConversationRefusal.Taken
            IM_BRIDGE_CODE_CONVERSATION_UNAVAILABLE -> ImBridgeConversationRefusal.Unavailable
            else -> null
        }

    /** The provider's connection must be fixed before linking (`isImBridgeConnectionRefusal`). */
    fun isConnectionRefusal(): Boolean =
        code == IM_BRIDGE_CODE_PROVIDER_NEEDS_ATTENTION ||
            code == IM_BRIDGE_CODE_FEISHU_STATEMENT_REQUIRED
}

/** Outcome of an IM bridge channel API call. */
sealed interface ImBridgeApiResult<out T> {
    data class Success<T>(val data: T) : ImBridgeApiResult<T>

    data class Failure(val error: ImBridgeApiError) : ImBridgeApiResult<Nothing>
}

interface ImBridgeChannelClient {
    suspend fun channelState(channelId: ChannelId): ImBridgeApiResult<ImBridgeChannelState>

    suspend fun conversations(
        channelId: ChannelId,
        provider: String,
    ): ImBridgeApiResult<ImBridgeConversationsPage>

    suspend fun link(
        channelId: ChannelId,
        request: ImBridgeChannelLinkRequest,
    ): ImBridgeApiResult<ImBridgeChannelLinkResult>

    suspend fun unlink(
        channelId: ChannelId,
        seen: ImBridgeLinkRef,
    ): ImBridgeApiResult<ImBridgeChannelLinkResult>

    suspend fun pause(
        channelId: ChannelId,
        seen: ImBridgeLinkRef,
    ): ImBridgeApiResult<ImBridgeChannelLinkResult>

    suspend fun resume(
        channelId: ChannelId,
        seen: ImBridgeLinkRef,
    ): ImBridgeApiResult<ImBridgeChannelLinkResult>
}

private val imBridgeChannelJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
private data class ImBridgeRemoteConversationWire(
    val id: String,
    val name: String? = null,
)

@Serializable
private data class ImBridgeLinkWire(
    val provider: String,
    val raftChannelId: String,
    val remoteConversation: ImBridgeRemoteConversationWire,
    val status: String,
    val reason: String? = null,
    val bindingId: String,
    val bindingEpoch: Long,
)

@Serializable
private data class ImBridgeProviderCapabilitiesWire(
    val pausable: Boolean = false,
    val deliveriesList: Boolean = false,
    val reauthorize: Boolean = false,
    val replaceCredentials: Boolean = false,
)

@Serializable
private data class ImBridgeChannelProviderWire(
    val id: String,
    val displayName: String,
    val usable: Boolean,
    val unusableReason: String? = null,
    val attentionReason: String? = null,
    val accountName: String? = null,
    val conversationsPath: String? = null,
    val capabilities: ImBridgeProviderCapabilitiesWire = ImBridgeProviderCapabilitiesWire(),
)

@Serializable
private data class ImBridgeChannelStateWireResponse(
    val channelId: String,
    val canManage: Boolean,
    val link: ImBridgeLinkWire? = null,
    val providers: List<ImBridgeChannelProviderWire> = emptyList(),
)

@Serializable
private data class ImBridgeConversationOptionWire(
    val id: String,
    val name: String? = null,
    val available: Boolean,
    val unavailableReason: String? = null,
    val current: Boolean = false,
)

@Serializable
private data class ImBridgeConversationsWireResponse(
    val provider: String,
    val conversations: List<ImBridgeConversationOptionWire> = emptyList(),
)

@Serializable
private data class ImBridgeChannelLinkWireResponse(
    val outcome: String,
    val waitingReason: String? = null,
    val link: ImBridgeLinkWire? = null,
)

@Serializable
private data class ImBridgeReplacesWire(
    val bindingId: String,
    val bindingEpoch: Long,
)

@Serializable
private data class ImBridgeLinkWireRequestNoReplaces(
    val provider: String,
    val conversationId: String,
)

@Serializable
private data class ImBridgeLinkWireRequestWithReplaces(
    val provider: String,
    val conversationId: String,
    val replaces: ImBridgeReplacesWire,
)

@Serializable
private data class ImBridgeExpectedLinkWireRequest(
    val expectedBindingId: String,
    val expectedBindingEpoch: Long,
)

@Serializable
private data class ImBridgeErrorEnvelopeWire(
    val code: String? = null,
    val error: String? = null,
    val message: String? = null,
    val reason: String? = null,
)

private fun ImBridgeLinkWire.toDomainOrNull(): ImBridgeLink? {
    val parsedStatus = ImBridgeLinkStatus.fromWire(status) ?: return null
    val normalizedProvider = provider.trim().lowercase().takeIf { it.isNotEmpty() } ?: return null
    return ImBridgeLink(
        provider = normalizedProvider,
        raftChannelId = raftChannelId,
        remoteConversation =
            ImBridgeRemoteConversation(
                id = remoteConversation.id,
                name = remoteConversation.name,
            ),
        status = parsedStatus,
        reason = reason,
        bindingId = bindingId,
        bindingEpoch = bindingEpoch,
    )
}

private fun ImBridgeChannelProviderWire.toDomainOrNull(): ImBridgeChannelProvider? {
    val normalizedId = id.trim().lowercase().takeIf { it.isNotEmpty() } ?: return null
    val parsedReason = ImBridgeChannelUnusableReason.fromWire(unusableReason)
    return ImBridgeChannelProvider(
        id = normalizedId,
        displayName = displayName.ifBlank { normalizedId },
        usable = usable,
        unusableReason = parsedReason,
        attentionReason = attentionReason,
        accountName = accountName,
        conversationsPath = conversationsPath,
        capabilities =
            ImBridgeProviderCapabilities(
                pausable = capabilities.pausable,
                deliveriesList = capabilities.deliveriesList,
                reauthorize = capabilities.reauthorize,
                replaceCredentials = capabilities.replaceCredentials,
            ),
    )
}

@RaftCoreInternalApi
fun parseImBridgeChannelState(bodyText: String): ImBridgeChannelState? =
    runCatching {
        val wire = imBridgeChannelJson.decodeFromString(ImBridgeChannelStateWireResponse.serializer(), bodyText)
        ImBridgeChannelState(
            channelId = wire.channelId,
            canManage = wire.canManage,
            link = wire.link?.toDomainOrNull(),
            providers = wire.providers.mapNotNull { it.toDomainOrNull() },
        )
    }.getOrNull()

@RaftCoreInternalApi
fun parseImBridgeConversations(bodyText: String): ImBridgeConversationsPage? =
    runCatching {
        val wire = imBridgeChannelJson.decodeFromString(ImBridgeConversationsWireResponse.serializer(), bodyText)
        val normalizedProvider = wire.provider.trim().lowercase().takeIf { it.isNotEmpty() } ?: return null
        ImBridgeConversationsPage(
            provider = normalizedProvider,
            conversations =
                wire.conversations.map { item ->
                    ImBridgeConversationOption(
                        id = item.id,
                        name = item.name,
                        available = item.available,
                        unavailableReason = item.unavailableReason,
                        current = item.current,
                    )
                },
        )
    }.getOrNull()

@RaftCoreInternalApi
fun parseImBridgeChannelLinkResult(bodyText: String): ImBridgeChannelLinkResult? =
    runCatching {
        val wire = imBridgeChannelJson.decodeFromString(ImBridgeChannelLinkWireResponse.serializer(), bodyText)
        ImBridgeChannelLinkResult(
            outcome = ImBridgeChannelLinkOutcome.fromWire(wire.outcome),
            waitingReason = wire.waitingReason,
            link = wire.link?.toDomainOrNull(),
        )
    }.getOrNull()

/**
 * Encodes `PUT /api/channels/:id/im-bridge` strictly (`z.strictObject`): `replaces` is omitted
 * completely when null rather than serialized as `null`.
 */
@RaftCoreInternalApi
fun encodeImBridgeChannelLinkRequest(request: ImBridgeChannelLinkRequest): String {
    val provider = request.provider.trim().lowercase()
    val conversationId = request.conversationId.trim()
    val replaces = request.replaces
    return if (replaces == null) {
        imBridgeChannelJson.encodeToString(
            ImBridgeLinkWireRequestNoReplaces.serializer(),
            ImBridgeLinkWireRequestNoReplaces(
                provider = provider,
                conversationId = conversationId,
            ),
        )
    } else {
        imBridgeChannelJson.encodeToString(
            ImBridgeLinkWireRequestWithReplaces.serializer(),
            ImBridgeLinkWireRequestWithReplaces(
                provider = provider,
                conversationId = conversationId,
                replaces =
                    ImBridgeReplacesWire(
                        bindingId = replaces.bindingId,
                        bindingEpoch = replaces.bindingEpoch,
                    ),
            ),
        )
    }
}

@RaftCoreInternalApi
fun encodeImBridgeExpectedLinkRequest(seen: ImBridgeLinkRef): String =
    imBridgeChannelJson.encodeToString(
        ImBridgeExpectedLinkWireRequest.serializer(),
        ImBridgeExpectedLinkWireRequest(
            expectedBindingId = seen.bindingId,
            expectedBindingEpoch = seen.bindingEpoch,
        ),
    )

@RaftCoreInternalApi
fun parseImBridgeApiError(response: HomeNetworkResponse): ImBridgeApiError {
    if (response.code <= 0) {
        return ImBridgeApiError(
            httpStatus = response.code,
            code = "im_bridge_network",
            retryable = true,
        )
    }
    val rawBody = response.errorBodyText?.takeIf { it.isNotBlank() } ?: response.bodyText
    val wire =
        rawBody?.let { text ->
            runCatching { imBridgeChannelJson.decodeFromString(ImBridgeErrorEnvelopeWire.serializer(), text) }.getOrNull()
        }
    val envelope = response.parseHttpErrorEnvelope()
    val rawCode = wire?.code?.trim()?.takeIf { it.isNotEmpty() } ?: envelope?.serverCode?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedCode = rawCode?.lowercase()
    val isAuthError =
        response.code == 401 ||
            normalizedCode == "unauthorized" ||
            normalizedCode.isAuthSessionErrorCode()
    val effectiveCode =
        when {
            isAuthError -> "auth_required"
            response.code >= 500 -> "im_bridge_http_${response.code}"
            else -> rawCode ?: "im_bridge_http_${response.code}"
        }
    val effectiveMessage =
        if (isAuthError || response.code >= 500) {
            null
        } else {
            wire?.error?.trim()?.takeIf { it.isNotEmpty() }
                ?: wire?.message?.trim()?.takeIf { it.isNotEmpty() }
                ?: envelope?.serverMessage
        }
    val effectiveReason =
        if (isAuthError || response.code >= 500) {
            null
        } else {
            wire?.reason?.trim()?.takeIf { it.isNotEmpty() }
        }
    return ImBridgeApiError(
        httpStatus = response.code,
        code = effectiveCode,
        reason = effectiveReason,
        serverMessage = effectiveMessage,
        traceId = response.traceId,
        retryable = response.code == 429 || response.code >= 500,
    )
}

@RaftCoreInternalApi
class RealImBridgeChannelClient(
    private val networkClient: RaftNetworkClient,
    private val serverId: ServerId,
) : ImBridgeChannelClient {
    override suspend fun channelState(channelId: ChannelId): ImBridgeApiResult<ImBridgeChannelState> =
        execute(
            method = "GET",
            path = channelPath(channelId),
            priority = DataRequestPriority.Visible,
            parse = ::parseImBridgeChannelState,
        )

    override suspend fun conversations(
        channelId: ChannelId,
        provider: String,
    ): ImBridgeApiResult<ImBridgeConversationsPage> =
        execute(
            method = "GET",
            path = "${channelPath(channelId)}/conversations",
            query = listOf("provider" to provider.trim().lowercase()),
            priority = DataRequestPriority.Visible,
            parse = ::parseImBridgeConversations,
        )

    override suspend fun link(
        channelId: ChannelId,
        request: ImBridgeChannelLinkRequest,
    ): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        execute(
            method = "PUT",
            path = channelPath(channelId),
            priority = DataRequestPriority.Foreground,
            bodyText = encodeImBridgeChannelLinkRequest(request),
            parse = ::parseImBridgeChannelLinkResult,
        )

    override suspend fun unlink(
        channelId: ChannelId,
        seen: ImBridgeLinkRef,
    ): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        execute(
            method = "DELETE",
            path = channelPath(channelId),
            priority = DataRequestPriority.Foreground,
            bodyText = encodeImBridgeExpectedLinkRequest(seen),
            parse = ::parseImBridgeChannelLinkResult,
        )

    override suspend fun pause(
        channelId: ChannelId,
        seen: ImBridgeLinkRef,
    ): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        execute(
            method = "POST",
            path = "${channelPath(channelId)}/pause",
            priority = DataRequestPriority.Foreground,
            bodyText = encodeImBridgeExpectedLinkRequest(seen),
            parse = ::parseImBridgeChannelLinkResult,
        )

    override suspend fun resume(
        channelId: ChannelId,
        seen: ImBridgeLinkRef,
    ): ImBridgeApiResult<ImBridgeChannelLinkResult> =
        execute(
            method = "POST",
            path = "${channelPath(channelId)}/resume",
            priority = DataRequestPriority.Foreground,
            bodyText = encodeImBridgeExpectedLinkRequest(seen),
            parse = ::parseImBridgeChannelLinkResult,
        )

    private fun channelPath(channelId: ChannelId): String =
        "channels/${channelId.value.percentEncode()}/im-bridge"

    private suspend fun <T> execute(
        method: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
        priority: DataRequestPriority,
        bodyText: String? = null,
        parse: (String) -> T?,
    ): ImBridgeApiResult<T> {
        val response =
            try {
                networkClient.request(
                    priority = priority,
                    path = path,
                    method = method,
                    query = query,
                    serverIdOverride = serverId,
                    bodyText = bodyText,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return ImBridgeApiResult.Failure(
                    ImBridgeApiError(
                        httpStatus = 0,
                        code = "im_bridge_network",
                        retryable = true,
                    )
                )
            }
        if (!response.isSuccessful) {
            return ImBridgeApiResult.Failure(parseImBridgeApiError(response))
        }
        val parsed = response.bodyText?.let(parse)
            ?: return ImBridgeApiResult.Failure(
                ImBridgeApiError(
                    httpStatus = response.code,
                    code = "network_parse_failed",
                    traceId = response.traceId,
                    retryable = false,
                )
            )
        return ImBridgeApiResult.Success(parsed)
    }
}
