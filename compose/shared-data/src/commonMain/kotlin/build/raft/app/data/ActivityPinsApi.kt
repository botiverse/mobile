package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.parseConversationKindOrNull
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.strictTaskStatusOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Activity Pins (`#proj-chat:#78`, botiverse/slock `packages/shared/src/activityPins.ts`,
 * `#19946`/`#19949`/`#19967`/`#19970`): rows a person keeps at the top of Activity, in their own
 * order, per server, across devices. Behind [ACTIVITY_PINS_FEATURE_FLAG_KEY].
 */
const val ACTIVITY_PINS_MAX: Int = 50

/** Pin ref `kind` for conversations (channel, DM, thread, task conversation). */
const val ACTIVITY_PIN_CONVERSATION_KIND: String = "conversation"

/** Error codes returned by `/api/activity/pins` routes (`ACTIVITY_PINS_ERROR_CODES`). */
const val ACTIVITY_PINS_ERROR_OFF: String = "activity_pins_off"
const val ACTIVITY_PINS_ERROR_TARGET_NOT_FOUND: String = "activity_pin_target_not_found"
const val ACTIVITY_PINS_ERROR_FULL: String = "activity_pins_full"

/** `ActivityPinRef`: `kind` is `"conversation"` or an object kind (e.g. `"artifact"`). */
@Serializable
data class ActivityPinRef(
    val kind: String,
    val id: String,
)

/**
 * `ActivityPinPlace`: describes a pinned conversation or object while Activity has no live row for
 * it (muted, no message yet, older than plan history, or read warehouse behind/down).
 */
@Serializable
data class ActivityPinPlace(
    val kind: String,
    // channel | dm
    val channelId: String? = null,
    val channelName: String? = null,
    val channelType: String? = null,
    // thread | task
    val threadChannelId: String? = null,
    val parentChannelId: String? = null,
    val parentChannelName: String? = null,
    val parentChannelType: String? = null,
    val parentMessageId: String? = null,
    val title: String? = null,
    val taskId: String? = null,
    val taskNumber: Int? = null,
    val taskStatus: String? = null,
    // channel | thread | task
    val loungeAgent: ChannelLoungeAgent? = null,
    // object
    val objectKind: String? = null,
    val objectId: String? = null,
    val summary: JsonElement? = null,
)

/** One wire entry in `GET /api/activity/pins`. */
@Serializable
data class WireActivityPin(
    val kind: String,
    val id: String,
    val pinnedAt: String,
    val item: JsonElement? = null,
    val place: ActivityPinPlace? = null,
)

/** Wire response of `GET /api/activity/pins`. */
@Serializable
data class WireActivityPinsResponse(
    val pins: List<WireActivityPin> = emptyList(),
)

/** Wire request body of `PUT /api/activity/pins/order`. */
@Serializable
data class ActivityPinsOrderBody(
    val pins: List<ActivityPinRef>,
)

/**
 * One row of Activity's Pinned group (web `ActivityPinRow`).
 *
 * When [placeholder] is true, Activity had no row for this pin, so [item] was synthesized from
 * [place] — enough to display and open it, with nothing to mark Done (Done simply unpins it).
 */
data class ActivityPinRow(
    val key: String,
    val item: InboxItem,
    val placeholder: Boolean,
    val place: ActivityPinPlace? = null,
)

/** The Activity row/pin key for a thread or task conversation (`thread:<threadChannelId>`). */
fun threadPinKey(threadChannelId: String): String = "thread:${threadChannelId.trim()}"

/**
 * What [item] is pinned as (`ActivityPinRef`), or null when the row cannot be pinned (e.g. a
 * mention action or system row that has no conversation or object identity of its own).
 */
fun activityPinRefOf(item: InboxItem): ActivityPinRef? =
    when (item.kind) {
        InboxItemKind.Object ->
            item.activityObject
                ?.takeIf { it.objectKind.isNotBlank() && it.objectId.isNotBlank() }
                ?.let { ActivityPinRef(kind = it.objectKind, id = it.objectId) }
        InboxItemKind.MentionAction,
        InboxItemKind.System -> null
        InboxItemKind.Thread ->
            (item.threadChannelId ?: item.channelId).value
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { ActivityPinRef(kind = ACTIVITY_PIN_CONVERSATION_KIND, id = it) }
        InboxItemKind.Channel,
        InboxItemKind.DirectMessage ->
            item.channelId.value
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let { ActivityPinRef(kind = ACTIVITY_PIN_CONVERSATION_KIND, id = it) }
    }

private val activityPinsJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/**
 * Synthesizes a quiet placeholder [InboxItem] from [place] when `GET /api/activity/pins` returned
 * `item == null && place != null` (matching web `activityPinRows.ts` `placeRowOf`). Timestamps
 * stay empty/null so a full Activity row never shows `pinnedAt` as a message time or fabricates a
 * deleted-message / synthetic object event line.
 */
@RaftCoreInternalApi fun activityPinPlaceholderItem(
    place: ActivityPinPlace,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): InboxItem? {
    when (place.kind) {
        "object" -> {
            val objectKind = place.objectKind?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val objectId = place.objectId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val synthetic =
                buildJsonObject {
                    put("kind", JsonPrimitive("object"))
                    put("objectKind", JsonPrimitive(objectKind))
                    put("objectId", JsonPrimitive(objectId))
                    put("summary", place.summary ?: JsonNull)
                    put(
                        "home",
                        buildJsonObject {
                            put("kind", JsonPrimitive("orphan"))
                            put("label", JsonNull)
                            put("channelId", JsonNull)
                        },
                    )
                    put(
                        "latestEvent",
                        buildJsonObject {
                            put("eventKind", JsonPrimitive("version"))
                            put("reason", JsonPrimitive("following"))
                            put(
                                "actor",
                                buildJsonObject {
                                    put("type", JsonPrimitive("user"))
                                    put("id", JsonPrimitive(""))
                                    put("name", JsonNull)
                                },
                            )
                            put("at", JsonPrimitive(""))
                        },
                    )
                    put("preview", JsonNull)
                    put("target", JsonNull)
                    put("unreadCount", JsonPrimitive(0))
                    put("hasMention", JsonPrimitive(false))
                    put("isFollowing", JsonPrimitive(true))
                    put("lastActivityAt", JsonPrimitive(""))
                    put("doneFrontierSeq", JsonPrimitive("0"))
                }
            return parseActivityObjectInboxItem(synthetic, diagnostics)
        }
        "channel", "dm" -> {
            val channelId = place.channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val isDm = place.kind == "dm"
            val itemKind = if (isDm) InboxItemKind.DirectMessage else InboxItemKind.Channel
            return InboxItem(
                key = if (isDm) "dm:$channelId" else "channel:$channelId",
                kind = itemKind,
                channelId = ChannelId(channelId),
                channelName = place.channelName?.takeIf { it.isNotBlank() } ?: channelId,
                channelKind =
                    if (isDm) {
                        ConversationKind.DirectMessage
                    } else {
                        parseConversationKindOrNull(place.channelType)
                    },
                channelType = place.channelType?.takeIf { it.isNotBlank() },
                unreadCount = 0,
                hasMention = false,
                lastMessageAt = null,
                latestActivityAt = null,
                lastMessagePreview = "",
                loungeAgent = if (isDm) null else place.loungeAgent?.normalized(),
            )
        }
        "thread", "task" -> {
            val threadId = place.threadChannelId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val isTask = place.kind == "task"
            val parentKind = parseConversationKindOrNull(place.parentChannelType)
            val normalizedLounge = place.loungeAgent?.normalized()
            val cleanTitle = place.title?.trim()?.takeIf { it.isNotBlank() }
            val displayTitle =
                if (isTask) {
                    place.taskNumber?.let { number ->
                        formatTaskConversationTitle(
                            ref =
                                formatTaskConversationRef(
                                    taskNumber = number,
                                    channelName = place.parentChannelName,
                                    parentKind = parentKind,
                                    loungeAgentName =
                                        normalizedLounge
                                            ?.takeIf { !it.id.isNullOrBlank() }
                                            ?.let { it.name ?: it.preferredName },
                                    isLounge = normalizedLounge != null,
                                ),
                            title = cleanTitle,
                        )
                    } ?: cleanTitle
                } else {
                    place.title.orEmpty()
                }
            return InboxItem(
                key = threadPinKey(threadId),
                kind = InboxItemKind.Thread,
                channelId = ChannelId(threadId),
                channelName = place.parentChannelName ?: threadId,
                unreadCount = 0,
                hasMention = false,
                threadChannelId = ChannelId(threadId),
                parentChannelId = place.parentChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId),
                parentChannelName = place.parentChannelName,
                parentChannelKind = parentKind,
                parentChannelType = place.parentChannelType?.takeIf { it.isNotBlank() },
                parentMessageId = if (isTask) null else place.parentMessageId?.trim()?.takeIf { it.isNotEmpty() }?.let(::MessageId),
                parentMessagePreview = displayTitle,
                latestActivityAt = null,
                lastMessageAt = null,
                replyCount = 0,
                taskNumber = place.taskNumber,
                taskStatus = place.taskStatus?.strictTaskStatusOrNull("activity_pin_place", diagnostics),
                isFollowing = true,
                taskConversation =
                    if (isTask) {
                        InboxTaskConversation(
                            taskId = place.taskId?.trim()?.takeIf { it.isNotEmpty() }?.let(::TaskId),
                            taskTitle = cleanTitle,
                        )
                    } else {
                        null
                    },
                loungeAgent = normalizedLounge,
            )
        }
        else -> return null
    }
}

/**
 * Decodes `GET /api/activity/pins` into ordered [ActivityPinRow]s. A pin of an unknown kind (from
 * a newer server) is skipped cleanly without dropping the rest of the list.
 */
@RaftCoreInternalApi fun parseActivityPinsResponse(
    bodyText: String,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): List<ActivityPinRow>? =
    runCatching {
        val decoded = activityPinsJson.decodeFromString(WireActivityPinsResponse.serializer(), bodyText)
        decoded.pins
            .mapNotNull { pin ->
                val rawItem = pin.item as? JsonObject
                val served =
                    if (rawItem == null) {
                        null
                    } else if ((rawItem["kind"] as? JsonPrimitive)?.content == "object") {
                        parseActivityObjectInboxItem(rawItem, diagnostics)
                    } else {
                        parseSharedInboxRow(rawItem, diagnostics)
                    }
                val item =
                    served
                        ?: pin.place?.let { place -> activityPinPlaceholderItem(place, diagnostics) }
                        ?: return@mapNotNull null
                ActivityPinRow(
                    key = item.key,
                    item = item,
                    placeholder = served == null,
                    place = pin.place.takeIf { served == null },
                )
            }
            .distinctBy { it.key }
    }.getOrNull()

/** Encodes `PUT /api/activity/pins/order` request body. */
@RaftCoreInternalApi fun encodeActivityPinsOrderBody(pins: List<ActivityPinRef>): String =
    activityPinsJson.encodeToString(ActivityPinsOrderBody.serializer(), ActivityPinsOrderBody(pins = pins))

/** Repository for `/api/activity/pins` routes. */
interface ActivityPinsRepository {
    suspend fun listPins(
        serverId: ServerId,
        priority: DataRequestPriority = DataRequestPriority.Foreground,
    ): DataResult<List<ActivityPinRow>>

    suspend fun pin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit>

    suspend fun unpin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit>

    suspend fun reorder(serverId: ServerId, pins: List<ActivityPinRef>): DataResult<Unit>
}

@RaftCoreInternalApi class NetworkActivityPinsRepository(
    private val networkClient: RaftNetworkClient,
) : ActivityPinsRepository {
    override suspend fun listPins(
        serverId: ServerId,
        priority: DataRequestPriority,
    ): DataResult<List<ActivityPinRow>> {
        val response =
            try {
                networkClient.request(
                    priority = priority,
                    path = "activity/pins",
                    method = "GET",
                    serverIdOverride = serverId,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return DataResult.Error(ScreenError(code = "network", retryable = true, traceId = null))
            }
        if (!response.isSuccessful) {
            return response.toActivityPinsError()
        }
        val body = response.bodyText
            ?: return DataResult.Error(ScreenError(code = "empty_body", retryable = true, traceId = response.traceId))
        val parsed = parseActivityPinsResponse(body)
            ?: return DataResult.Error(ScreenError(code = "decode_failed", retryable = false, traceId = response.traceId))
        return DataResult.Content(parsed)
    }

    override suspend fun pin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> =
        unitRequest {
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = pinPath(ref),
                method = "PUT",
                serverIdOverride = serverId,
            )
        }

    override suspend fun unpin(serverId: ServerId, ref: ActivityPinRef): DataResult<Unit> =
        unitRequest {
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = pinPath(ref),
                method = "DELETE",
                serverIdOverride = serverId,
            )
        }

    override suspend fun reorder(serverId: ServerId, pins: List<ActivityPinRef>): DataResult<Unit> =
        unitRequest {
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = "activity/pins/order",
                method = "PUT",
                serverIdOverride = serverId,
                bodyText = encodeActivityPinsOrderBody(pins),
            )
        }

    private fun pinPath(ref: ActivityPinRef): String =
        "activity/pins/${ref.kind.appLinkPathSegment()}/${ref.id.appLinkPathSegment()}"

    private suspend fun unitRequest(block: suspend () -> HomeNetworkResponse): DataResult<Unit> {
        val response =
            try {
                block()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return DataResult.Error(ScreenError(code = "network", retryable = true, traceId = null))
            }
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toActivityPinsError()
    }

    private fun HomeNetworkResponse.toActivityPinsError(): DataResult.Error {
        val envelope = parseHttpErrorEnvelope()
        return DataResult.Error(
            ScreenError(
                code = "http_$code",
                retryable = code >= 500 || code == 429,
                serverMessage = envelope?.serverMessage,
                serverCode = envelope?.serverCode,
                traceId = traceId,
            ),
        )
    }
}
