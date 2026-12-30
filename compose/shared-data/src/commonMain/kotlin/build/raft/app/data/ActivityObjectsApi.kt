package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.reportProjectionRowDropped
import build.raft.app.reportUnknownTypeDropped
import build.raft.app.strictProjectionDiagnosticsLogger
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.ServerId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * Activity rows for first-party objects (botiverse/slock feat/workspace-artifacts 542e922d6,
 * `packages/shared/src/activityObjectsContract.ts`), behind each app's server flag (Artifacts:
 * `workspace_artifacts_v0`). With every object app off the inbox and unread-summary answers are
 * exactly what they were: no object rows, none of the count fields.
 *
 * - `GET /api/channels/inbox` `items` may hold `ObjectInboxItem`s (`kind: "object"`), ordered and
 *   paged with the conversation rows by `lastActivityAt`; the answer adds `objectUnreadCount`,
 *   `objectMentionUnreadCount`, `objectCount` ([ActivityObjectCounts]). `totalCount`,
 *   `totalUnreadCount` and `activeUnreadCount` count no object rows.
 * - `GET /api/servers/unread-summary` adds `activityObjectUnreadCount` per server.
 * - `POST /api/objects/activity/{done,undone,read}` (`objectActivityWebPaths`):
 *   `{ kind, objectId, throughSeq? }` → `{ ok: true }`.
 * - Unfollow is the app's own route: Artifacts `DELETE /api/artifacts/:id/subscription`
 *   (`webArtifactsContract.ts` `artifactWebPaths.subscription`) → `{ following: false }`.
 * - Socket `activity:changed { serverId, source: "object" }` to the person's room: refetch.
 */
@Serializable
@RaftCoreInternalApi data class WireObjectInboxHome(
    val kind: String,
    val label: String? = null,
    val channelId: String? = null,
    val peerDisplayName: String? = null,
    val loungeAgent: ChannelLoungeAgent? = null,
    val threadChannelId: String? = null,
)

@Serializable
@RaftCoreInternalApi data class WireObjectInboxActor(
    val type: String,
    val id: String,
    val name: String? = null,
)

@Serializable
@RaftCoreInternalApi data class WireObjectInboxEvent(
    val eventKind: String,
    val reason: String,
    val actor: WireObjectInboxActor,
    val at: String,
)

@Serializable
@RaftCoreInternalApi data class WireObjectInboxPreview(
    val text: String,
    val truncated: Boolean = false,
    val author: WireObjectInboxActor? = null,
    val at: String? = null,
    val images: Int? = null,
)

@Serializable
@RaftCoreInternalApi data class WireObjectActivityReviewTarget(
    val id: String = "",
    val comments: Int = 0,
)

@Serializable
@RaftCoreInternalApi data class WireObjectUnreadParts(
    val versions: Int = 0,
    val comments: Int = 0,
)

/**
 * `ArtifactActivityTarget` (`webObjectsContract.ts`). [wasSettled] (botiverse/slock #15649, behind
 * `artifact_settled_v0`): on a row whose newest event is a `version` that took a settled Artifact back
 * to Working, the version it had been settled at; absent otherwise and from older servers.
 */
@Serializable
@RaftCoreInternalApi data class WireObjectActivityTarget(
    val version: Int,
    val comment: String? = null,
    val wasSettled: Int? = null,
    val review: WireObjectActivityReviewTarget? = null,
)

/** `ObjectInboxItem` (summary kept raw: its shape is the kind's, Artifacts `ArtifactCard`). */
@Serializable
@RaftCoreInternalApi data class WireObjectInboxItem(
    val kind: String,
    val objectKind: String,
    val objectId: String,
    val summary: JsonElement? = null,
    val home: WireObjectInboxHome,
    val latestEvent: WireObjectInboxEvent,
    val preview: WireObjectInboxPreview? = null,
    val target: WireObjectActivityTarget? = null,
    val unreadCount: Int,
    val unreadParts: WireObjectUnreadParts? = null,
    val hasMention: Boolean,
    val isFollowing: Boolean,
    val lastActivityAt: String,
    val doneFrontierSeq: String,
)

/** The inbox answer's object counts (`ObjectInboxFields`); null when the server sent none (app off). */
@Serializable
data class ActivityObjectCounts(
    val objectUnreadCount: Int = 0,
    val objectMentionUnreadCount: Int = 0,
    val objectCount: Int = 0,
) {
    /** The unread object rows the [filter] lists (web `objectUnreadCountForFilter`). */
    fun unreadFor(filter: InboxFilter): Int =
        when (filter) {
            InboxFilter.All -> objectUnreadCount
            InboxFilter.Mentions -> objectMentionUnreadCount
            // Every row Unread lists is unread.
            InboxFilter.Unread -> objectCount
            // A conversation scope lists no object rows.
            InboxFilter.Pinned -> 0
            InboxFilter.Saved -> 0
            InboxFilter.Tasks -> 0
            // Only Artifact rows, under the All read filter (web `objectUnreadCountForFilter("all")`):
            // the server counts that app's rows alone.
            InboxFilter.Artifacts -> objectUnreadCount
        }
}

/** Why the newest event reached the person. */
enum class ActivityObjectReason { Mentioned, Following, Owner, Other }

/**
 * One object's Activity row, as [InboxItem.activityObject] carries it. Persisted with the Activity
 * snapshot, so every field has a default.
 */
@Serializable
data class ActivityObjectRow(
    val objectKind: String = "",
    val objectId: String = "",
    /** The summary's title (Artifacts `ArtifactCard.title`); null when there is no summary now. */
    val title: String? = null,
    /** Artifacts `ArtifactCard.kind`, for the row's icon. */
    val artifactKind: String? = null,
    val latestVersion: Int? = null,
    val homeKind: String = "",
    val homeLabel: String? = null,
    val homeChannelId: String? = null,
    /** DM peer display name when `homeKind == "dm"` (slock `ObjectInboxHome.peerDisplayName`). */
    val homePeerDisplayName: String? = null,
    /** Present when the home channel is an Agent Lounge (slock #18487). */
    val homeLoungeAgent: ChannelLoungeAgent? = null,
    /** Thread or task channel id when `activity_artifact_tree_v0` is on (slock #20319). */
    val homeThreadChannelId: String? = null,
    val eventKind: String = "",
    val reason: String = "",
    val actorType: String = "",
    val actorId: String = "",
    val actorName: String? = null,
    val eventAt: String = "",
    val previewText: String? = null,
    val previewAuthorType: String? = null,
    val previewAuthorId: String? = null,
    val previewAuthorName: String? = null,
    val previewImages: Int? = null,
    val targetVersion: Int? = null,
    val targetComment: String? = null,
    /** `target.wasSettled` (#334): this version took it back to Working from the settle at that version. */
    val targetWasSettled: Int? = null,
    /** Counted review summary (`target.review` on `eventKind == "review"`). */
    val targetReviewId: String? = null,
    val targetReviewComments: Int? = null,
    val unreadVersions: Int? = null,
    val unreadComments: Int? = null,
    val isFollowing: Boolean = true,
    val doneFrontierSeq: String = "",
) {
    val reasonKind: ActivityObjectReason
        get() = when (reason) {
            "mentioned" -> ActivityObjectReason.Mentioned
            "following" -> ActivityObjectReason.Following
            "owner" -> ActivityObjectReason.Owner
            else -> ActivityObjectReason.Other
        }

    /** The row's second line's place (web `objectRowHome`): `#channel`, `@peer`; null otherwise. */
    val homeText: String?
        get() {
            val label = homeLabel?.takeIf { it.isNotBlank() } ?: return null
            return when (homeKind) {
                "channel" -> "#$label"
                "dm" -> "@$label"
                else -> null
            }
        }

}

/** What the row says the newest event was (web `artifactActivityRowParts`). */
enum class ActivityObjectEventVerb {
    MentionedYou,
    Commented,
    EditedComment,

    /** "{name} settled it" (#334: recorded read, it adds no unread). */
    Settled,

    /** "{name} unsettled it" (#334). */
    Unsettled,

    /** "{name} published v{version}, a new version since it was settled" (#334, `target.wasSettled`). */
    PublishedVersionSinceSettled,
    PublishedVersion,
    Published,
    Updated,
}

/**
 * Every event kind an Artifact records (botiverse/slock `packages/server/src/apps/artifacts/kinds.ts`
 * `ARTIFACT_OBJECT_EVENTS`, origin/staging c0f6195c6, with `settled` / `unsettled` from #15649). Those
 * the row has no words of its own for read "updated it", as on the web; any other is a newer server's
 * and is logged ([parseActivityObjectInboxItem]).
 */
@RaftCoreInternalApi val ArtifactObjectEventKinds: Set<String> =
    setOf(
        "version", "comment", "comment_edited", "comment_deleted", "renamed", "moved", "deleted", "review",
        "comment_resolved", "comment_reopened", "settled", "unsettled",
    )

/** web `artifactActivityRowParts`: the verb from (`eventKind`, `reason`), and the version a publish names. */
fun ActivityObjectRow.eventVerb(): Pair<ActivityObjectEventVerb, Int?> {
    val version = targetVersion ?: latestVersion
    return when {
        reasonKind == ActivityObjectReason.Mentioned && eventKind != "version" -> ActivityObjectEventVerb.MentionedYou to null
        eventKind == "comment" -> ActivityObjectEventVerb.Commented to null
        eventKind == "comment_edited" -> ActivityObjectEventVerb.EditedComment to null
        eventKind == "settled" -> ActivityObjectEventVerb.Settled to null
        eventKind == "unsettled" -> ActivityObjectEventVerb.Unsettled to null
        eventKind == "version" && version != null && targetWasSettled != null -> ActivityObjectEventVerb.PublishedVersionSinceSettled to version
        eventKind == "version" && version != null -> ActivityObjectEventVerb.PublishedVersion to version
        eventKind == "version" -> ActivityObjectEventVerb.Published to null
        else -> ActivityObjectEventVerb.Updated to null
    }
}

private val activityObjectsJson = Json {
    ignoreUnknownKeys = true
}

/** Activity's key for an object row (web `getInboxItemKey`: `object:<kind>:<id>`). */
fun activityObjectRowKey(objectKind: String, objectId: String): String = "object:$objectKind:$objectId"

/**
 * One `kind: "object"` inbox row as an [InboxItem] of kind [InboxItemKind.Object], or null when it
 * can't be read (dropped, as older Apps drop it). Only Artifacts rows are read; another object kind
 * is dropped until this client knows how to draw it. The row's [InboxItem.channelId] is a
 * placeholder that names no conversation (`object:<id>`), so no conversation patch ever lands on it.
 */
@RaftCoreInternalApi fun parseActivityObjectInboxItem(
    element: JsonElement,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): InboxItem? {
    val wire =
        runCatching { activityObjectsJson.decodeFromJsonElement(WireObjectInboxItem.serializer(), element) }.getOrNull()
            ?: run {
                reportProjectionRowDropped("activity_object", "decode_failed", diagnostics = diagnostics)
                return null
            }
    if (wire.kind != "object") return null
    if (wire.objectKind != "artifact") {
        // The server's object counts still include this row; say so in diagnostics.
        reportUnknownTypeDropped("activity_object", "object_kind", wire.objectKind, diagnostics = diagnostics)
        return null
    }
    if (wire.objectId.isBlank()) {
        reportProjectionRowDropped("activity_object", "object_id_blank", diagnostics = diagnostics)
        return null
    }
    if (wire.latestEvent.eventKind !in ArtifactObjectEventKinds) {
        // A newer server's event: the row still shows, its line the generic "updated it" ([eventVerb]).
        reportUnknownTypeDropped("activity_object", "event_kind", wire.latestEvent.eventKind, fallback = "updated", diagnostics = diagnostics)
    }
    val card = wire.summary?.let { runCatching { activityObjectsJson.decodeFromJsonElement(ArtifactCardWireDto.serializer(), it) }.getOrNull() }
    val row =
        ActivityObjectRow(
            objectKind = wire.objectKind,
            objectId = wire.objectId,
            title = card?.title,
            artifactKind = card?.kind,
            latestVersion = card?.latestVersion,
            homeKind = wire.home.kind,
            homeLabel = wire.home.label,
            homeChannelId = wire.home.channelId,
            homePeerDisplayName = wire.home.peerDisplayName?.trim()?.takeIf { it.isNotEmpty() },
            homeLoungeAgent = wire.home.loungeAgent?.normalized(),
            homeThreadChannelId = wire.home.threadChannelId?.trim()?.takeIf { it.isNotEmpty() },
            eventKind = wire.latestEvent.eventKind,
            reason = wire.latestEvent.reason,
            actorType = wire.latestEvent.actor.type,
            actorId = wire.latestEvent.actor.id,
            actorName = wire.latestEvent.actor.name,
            eventAt = wire.latestEvent.at,
            previewText = wire.preview?.text,
            previewAuthorType = wire.preview?.author?.type?.trim()?.takeIf { it.isNotEmpty() },
            previewAuthorId = wire.preview?.author?.id?.trim()?.takeIf { it.isNotEmpty() },
            previewAuthorName = wire.preview?.author?.name?.trim()?.takeIf { it.isNotEmpty() },
            previewImages = wire.preview?.images?.takeIf { it > 0 },
            targetVersion = wire.target?.version,
            targetComment = wire.target?.comment,
            targetWasSettled = wire.target?.wasSettled,
            targetReviewId = wire.target?.review?.id?.trim()?.takeIf { it.isNotEmpty() },
            targetReviewComments = wire.target?.review?.comments?.takeIf { it >= 1 },
            unreadVersions = wire.unreadParts?.versions?.takeIf { it >= 0 },
            unreadComments = wire.unreadParts?.comments?.takeIf { it >= 0 },
            isFollowing = wire.isFollowing,
            doneFrontierSeq = wire.doneFrontierSeq,
        )
    return InboxItem(
        key = activityObjectRowKey(wire.objectKind, wire.objectId),
        kind = InboxItemKind.Object,
        channelId = ChannelId("object:${wire.objectId}"),
        channelName = card?.title.orEmpty(),
        unreadCount = wire.unreadCount.coerceAtLeast(0),
        hasMention = wire.hasMention,
        lastMessageAt = wire.lastActivityAt,
        latestActivityAt = wire.lastActivityAt,
        lastMessagePreview = wire.preview?.text,
        isFollowing = wire.isFollowing,
        activityObject = row,
    )
}

/** `ObjectActivityInput` / `ObjectActivityDoneInput`. */
@Serializable
@RaftCoreInternalApi data class ObjectActivityInputWireDto(
    val kind: String,
    val objectId: String,
    val throughSeq: String? = null,
)

private val objectActivityRequestJson = Json { explicitNulls = false }

@RaftCoreInternalApi fun encodeObjectActivityInput(row: ActivityObjectRow, withThroughSeq: Boolean): String =
    objectActivityRequestJson.encodeToString(
        ObjectActivityInputWireDto.serializer(),
        ObjectActivityInputWireDto(
            kind = row.objectKind,
            objectId = row.objectId,
            throughSeq = row.doneFrontierSeq.takeIf { withThroughSeq && it.isNotBlank() },
        ),
    )

/** The core routes on an object row. */
enum class ActivityObjectAction(val path: String) {
    Done("objects/activity/done"),
    Undone("objects/activity/undone"),
    Read("objects/activity/read"),
}

/** Object-row writes for one Server. Repositories answer [DataResult]; nothing raw leaks upward. */
interface ActivityObjectsRepository {
    suspend fun act(serverId: String, action: ActivityObjectAction, row: ActivityObjectRow): DataResult<Unit>

    suspend fun act(
        serverId: String,
        action: ActivityObjectAction,
        row: ActivityObjectRow,
        clientRequestId: String?,
    ): DataResult<Unit> = act(serverId, action, row)

    /** Artifacts `DELETE /api/artifacts/:id/subscription` (other kinds: no route yet). */
    suspend fun unfollow(serverId: String, row: ActivityObjectRow): DataResult<Unit>
}

@RaftCoreInternalApi class NetworkActivityObjectsRepository(private val networkClient: RaftNetworkClient) : ActivityObjectsRepository {
    override suspend fun act(serverId: String, action: ActivityObjectAction, row: ActivityObjectRow): DataResult<Unit> =
        act(serverId, action, row, clientRequestId = null)

    override suspend fun act(
        serverId: String,
        action: ActivityObjectAction,
        row: ActivityObjectRow,
        clientRequestId: String?,
    ): DataResult<Unit> =
        result {
            val body = encodeObjectActivityInput(row, withThroughSeq = action == ActivityObjectAction.Done)
            val cleanRequestId = clientRequestId?.takeIf(::isValidActivityClientRequestId)
            if (cleanRequestId != null) {
                networkClient.requestWithHeaders(
                    priority = DataRequestPriority.Foreground,
                    path = action.path,
                    method = "POST",
                    serverIdOverride = ServerId(serverId),
                    bodyText = body,
                    headers = mapOf(ActivityClientRequestIdHeader to cleanRequestId),
                )
            } else {
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = action.path,
                    method = "POST",
                    serverIdOverride = ServerId(serverId),
                    bodyText = body,
                )
            }
        }

    override suspend fun unfollow(serverId: String, row: ActivityObjectRow): DataResult<Unit> {
        if (row.objectKind != "artifact") return DataResult.Empty(EmptyReason.NoInboxItems)
        return result {
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = "artifacts/${row.objectId.appLinkPathSegment()}/subscription",
                method = "DELETE",
                serverIdOverride = ServerId(serverId),
            )
        }
    }

    private suspend fun result(block: suspend () -> HomeNetworkResponse): DataResult<Unit> {
        val response =
            try {
                block()
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                return DataResult.Error(ScreenError(code = "network", traceId = null))
            }
        if (response.isSuccessful) return DataResult.Content(Unit)
        val envelope = response.parseHttpErrorEnvelope()
        return DataResult.Error(
            ScreenError(
                code = "http_${response.code}",
                retryable = response.code >= 500 || response.code == 429,
                serverMessage = envelope?.serverMessage,
                serverCode = envelope?.serverCode,
                traceId = response.traceId,
            )
        )
    }
}
