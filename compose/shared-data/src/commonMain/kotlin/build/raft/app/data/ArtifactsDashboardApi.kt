package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/**
 * The Artifacts home page's reads (botiverse/slock staging aae2b7a89; contract
 * `packages/shared/src/webArtifactsContract.ts` `artifactWebPaths.dashboardAll` / `dashboardAuthors` /
 * `dashboardConversations` and the types `ArtifactWebDashboardAll`, `ArtifactDashboardAllRow`,
 * `ArtifactDashboardAllNews`, `ArtifactDashboardAllCounts`, `ArtifactWebDashboardAuthors`,
 * `ArtifactWebDashboardConversations`; served by `packages/server/src/apps/artifacts/webDashboard.ts`;
 * the web page is `packages/web/src/apps/artifacts/ArtifactsDashboard.tsx`).
 *
 * - `GET /api/artifacts/dashboard/all?home=&conversation=&author=&q=&sort=&relevant=1&cursor=`, in the
 *   reader's server (X-Server-Id): every Artifact the reader can see there, 50 a page. `sort` absent is
 *   `updated` (the only order older servers know); `relevant=1` keeps what concerns the reader and
 *   fixes the order. A cursor continues only the exact query it came from (else 400).
 *   Answer `{ rows: [{ card, openedAt?, news? }], nextCursor, counts? }`; `counts` on a first page only.
 * - `GET /api/artifacts/dashboard/authors?q=` → `{ authors: [ArtifactActor & { count }] }`.
 * - `GET /api/artifacts/dashboard/conversations?q=` → `{ conversations: [{ id, name, type,
 *   peerDisplayName?, count, updatedAt, peer? }] }`.
 * - 403 `{ code: "ARTIFACTS_NOT_ENABLED" }` (workspace_artifacts_v0 off), 400 INVALID_REQUEST, 429
 *   RATE_LIMITED (120 a minute per user for the three). Reads only: no read position moves.
 */
@Serializable
data class ArtifactDashboardAllWireDto(
    val rows: List<ArtifactDashboardAllRowWireDto>,
    val nextCursor: String? = null,
    val counts: ArtifactDashboardAllCountsWireDto? = null,
)

@Serializable
data class ArtifactDashboardAllRowWireDto(
    val card: ArtifactCardWireDto,
    val openedAt: String? = null,
    val news: ArtifactDashboardAllNewsWireDto? = null,
)

@Serializable
data class ArtifactDashboardAllNewsWireDto(
    val mentions: Int = 0,
    val versions: Int = 0,
    val comments: Int = 0,
)

@Serializable
data class ArtifactDashboardAllCountsWireDto(
    val total: Int,
    val filtered: Int,
    val relevant: Int,
)

@Serializable
data class ArtifactDashboardAuthorsWireDto(
    val authors: List<ArtifactActorWireDto>,
)

@Serializable
data class ArtifactDashboardConversationWireDto(
    val id: String,
    val name: String,
    val type: String,
    val peerDisplayName: String? = null,
    val count: Int = 0,
    val updatedAt: String? = null,
    val archived: Boolean? = null,
    val peer: ArtifactActorWireDto? = null,
    val loungeAgent: ChannelLoungeAgent? = null,
)

@Serializable
data class ArtifactDashboardConversationsWireDto(
    val conversations: List<ArtifactDashboardConversationWireDto>,
)

/**
 * How settling an Artifact handles open comment threads (botiverse/slock
 * `packages/shared/src/webArtifactsContract.ts` `ArtifactWebSettleOpenComments`, #proj-workspace:#516).
 */
@RaftCoreInternalApi enum class ArtifactSettleOpenComments(val wireValue: String) {
    /** Settle only when zero open comment threads exist, else 409 OPEN_COMMENTS. */
    RequireNone("require_none"),

    /** Atomically resolve every open comment thread (requires resolve permission on each) and settle. */
    ResolveAll("resolve_all"),

    /** Settle while leaving open comment threads untouched. */
    Ignore("ignore"),
}

@Serializable
private data class ArtifactWebSettleInputWireDto(
    val openComments: String,
)

/**
 * `ArtifactWebSettlement` (botiverse/slock `packages/shared/src/webArtifactsContract.ts`
 * `artifactWebPaths.settle`: `POST /api/artifacts/:id/settle`, `DELETE /api/artifacts/:id/settle`):
 * `{ settled: ArtifactSettled | null, changed: boolean, resolvedCount?: number }`.
 */
@Serializable
data class ArtifactWebSettlementWireDto(
    val settled: ArtifactOptionalJson = ArtifactOptionalJson.Absent,
    val changed: Boolean = false,
    val resolvedCount: Int? = null,
)

/** Parsed answer from settling or unsettling an Artifact. */
data class ArtifactsHomeSettlement(
    val settled: ArtifactSettled?,
    val changed: Boolean = true,
    val resolvedCount: Int? = null,
)

/** Details from 409 `OPEN_COMMENTS` when settling with `openComments: "require_none"` (#proj-workspace:#516). */
@RaftCoreInternalApi data class ArtifactsHomeSettleOpenComments(
    val openThreadCount: Int,
    val canResolveAll: Boolean,
)

/** Details from 403 `OPEN_COMMENTS_RESOLVE_FORBIDDEN` when settling with `openComments: "resolve_all"` (#proj-workspace:#516). */
@RaftCoreInternalApi data class ArtifactsHomeSettleResolveForbidden(
    val openThreadCount: Int,
    val unresolvableCount: Int,
)

/** Typed outcome of settling or unsettling an Artifact from Home (#proj-workspace:#516). */
@RaftCoreInternalApi sealed interface ArtifactsHomeSettleOutcome {
    data class Ok(val value: ArtifactsHomeSettlement) : ArtifactsHomeSettleOutcome

    data class OpenComments(val details: ArtifactsHomeSettleOpenComments) : ArtifactsHomeSettleOutcome

    data class ResolveForbidden(val details: ArtifactsHomeSettleResolveForbidden) : ArtifactsHomeSettleOutcome

    data object Off : ArtifactsHomeSettleOutcome

    data class Missing(val error: ScreenError) : ArtifactsHomeSettleOutcome

    data class Failed(val error: ScreenError) : ArtifactsHomeSettleOutcome

    fun errorOrNull(): ScreenError? =
        when (this) {
            is Missing -> error
            is Failed -> error
            is Ok, is OpenComments, is ResolveForbidden, Off -> null
        }
}

@Serializable
private data class ArtifactSettleOpenCommentsDetailsWireDto(
    val openThreadCount: Int? = null,
    val canResolveAll: Boolean? = null,
)

@Serializable
private data class ArtifactSettleOpenCommentsErrorWireDto(
    val code: String? = null,
    val details: ArtifactSettleOpenCommentsDetailsWireDto? = null,
)

@Serializable
private data class ArtifactSettleResolveForbiddenDetailsWireDto(
    val openThreadCount: Int? = null,
    val unresolvableCount: Int? = null,
)

@Serializable
private data class ArtifactSettleResolveForbiddenErrorWireDto(
    val code: String? = null,
    val details: ArtifactSettleResolveForbiddenDetailsWireDto? = null,
)

/**
 * Subscription write answer (botiverse/slock `packages/shared/src/webArtifactsContract.ts`
 * `artifactWebPaths.subscription`: `PUT` / `DELETE /api/artifacts/:id/subscription`):
 * `{ following: boolean }`.
 */
@Serializable
data class ArtifactWebSubscriptionWireDto(
    val following: Boolean,
)

/** `ArtifactShownActor` as the home page names it (web `artifactAuthorText.ts`). */
data class ArtifactsHomeActor(
    val type: String,
    /** Absent for a reader outside the Artifact's server. */
    val id: String?,
    val name: String,
    val displayName: String,
    val avatarUrl: String? = null,
    /** `deleted` / `system`: no one stands behind it any more. */
    val gone: String? = null,
    /** The person whose personal assistant this agent is. */
    val onBehalfOf: ArtifactsHomeBehalf? = null,
) {
    /** The `author` filter value (`user:<id>` / `agent:<id>`), or null without an id. */
    val filterValue: String? get() = id?.takeIf { it.isNotBlank() }?.let { "$type:$it" }
}

data class ArtifactsHomeBehalf(val id: String, val displayName: String)

/**
 * Whether [actor] can be opened in the native profile card (web `useOpenArtifactActor.ts`
 * `isOpenableArtifactActor`, botiverse/slock #19069): has a non-blank id, is neither deleted nor
 * system (`gone` absent/blank), and is an `"agent"` or `"user"` (own `"You"` actor included).
 */
@RaftCoreInternalApi fun isOpenableArtifactActor(actor: ArtifactsHomeActor?): Boolean =
    actor != null &&
        !actor.id.isNullOrBlank() &&
        actor.gone.isNullOrBlank() &&
        (actor.type == "agent" || actor.type == "user")

/** Native [MemberKind] for an openable Artifact [actor], or null when not openable. */
@RaftCoreInternalApi fun artifactActorMemberKindOrNull(actor: ArtifactsHomeActor?): MemberKind? {
    if (!isOpenableArtifactActor(actor)) return null
    return when (actor?.type) {
        "agent" -> MemberKind.Agent
        "user" -> MemberKind.Human
        else -> null
    }
}

/** web `ArtifactNews` (`artifactNews.ts`): the one pink sticker's facts. */
data class ArtifactsHomeNews(
    val mentioned: Boolean = false,
    val newerVersion: Boolean = false,
    val newComments: Int = 0,
) {
    val any: Boolean get() = mentioned || newerVersion || newComments > 0
}

/** One row of the list: the card, who made it, when the reader last opened it, what is new. */
data class ArtifactsHomeRow(
    val summary: ArtifactSummary,
    val author: ArtifactsHomeActor,
    /** ISO 8601; null if never opened, or the server is older. */
    val openedAt: String?,
    val news: ArtifactsHomeNews,
    /** Another server's public Artifact read as an outsider. */
    val fromAnotherServer: Boolean = false,
)

/** web `ArtifactDashboardAllCounts`: the header's "5 of 24" and the toggle's number. */
data class ArtifactsHomeCounts(
    val total: Int,
    val filtered: Int,
    val relevant: Int,
)

data class ArtifactsHomePage(
    val rows: List<ArtifactsHomeRow>,
    val nextCursor: String?,
    val counts: ArtifactsHomeCounts?,
)

/** A conversation the Conversation filter offers (`dashboardConversations`). */
data class ArtifactsHomeConversation(
    val id: String,
    val name: String,
    /** `channel`, `private`, `joint` or `dm`. */
    val type: String,
    val peerDisplayName: String? = null,
    val peer: ArtifactsHomeActor? = null,
    val count: Int = 0,
    val updatedAt: String? = null,
    val archived: Boolean = false,
    /** Present when this channel is an Agent Lounge (slock #18487). */
    val loungeAgent: ChannelLoungeAgent? = null,
) {
    /** web `conversationName`: a DM by its peer's display name, else the handle. */
    val shownName: String get() = peerDisplayName?.takeIf { it.isNotBlank() } ?: name

    /** web `conversationLabel`: `#name` for a channel or private channel, a DM by its peer, a joint by its name. */
    val label: String
        get() = when (type) {
            "dm" -> shownName
            "channel", "private" -> "#$name"
            else -> name
        }
}

/**
 * Status filter on the Artifacts home page (web `ARTIFACT_HOME_STATUS_FILTERS`, slock #16137):
 * `unsettled` (default: hides settled except mentioned/new comments), `all` (shows all with settled
 * dimmed), `settled` (shows only settled). Client-side only; hidden when `settledEnabled` is false.
 */
enum class ArtifactsHomeStatusFilter(val wire: String) {
    Unsettled("unsettled"),
    All("all"),
    Settled("settled");

    companion object {
        val Default = Unsettled
        fun fromWire(value: String?): ArtifactsHomeStatusFilter = entries.firstOrNull { it.wire == value } ?: Default
    }
}

/** The two homes the Conversation filter offers above the conversations (web `ARTIFACT_PLACE_HOMES`). */
enum class ArtifactsHomeScope(val wire: String) { Public("public"), Server("server") }

/** The Conversation filter's one value. */
sealed interface ArtifactsHomePlace {
    data class Home(val scope: ArtifactsHomeScope) : ArtifactsHomePlace
    data class Conversation(val conversation: ArtifactsHomeConversation) : ArtifactsHomePlace
}

/** The sorts the page offers (web `ARTIFACT_HOME_SORTS`), recently opened the default. */
enum class ArtifactsHomeSort(val wire: String) {
    Opened("opened"), Updated("updated");

    companion object {
        val Default = Opened
        fun fromWire(value: String?): ArtifactsHomeSort = entries.firstOrNull { it.wire == value } ?: Default
    }
}

/** web `WEB_SEARCH_QUERY_MAX_CHARS`: a longer `q` is a 400. */
const val ARTIFACTS_HOME_SEARCH_MAX_CHARS: Int = 200

/** What one read of the list asks for (the cursor aside: a page continues only its own query). */
data class ArtifactsHomeQuery(
    val place: ArtifactsHomePlace? = null,
    /** One `user:<id>` / `agent:<id>`. */
    val author: String? = null,
    val q: String = "",
    val sort: ArtifactsHomeSort = ArtifactsHomeSort.Default,
    val relevant: Boolean = false,
) {
    /** Any filter, search or the toggle: the count line says "5 of 24". */
    val narrowed: Boolean get() = place != null || author != null || q.isNotEmpty() || relevant

    /**
     * web `useAllArtifacts` options: each sort in its default direction (no `dir`), `updated` asked
     * for by no `sort`, and no `sort` under `relevant`.
     */
    fun params(cursor: String? = null): List<Pair<String, String>> =
        buildList {
            when (val p = place) {
                is ArtifactsHomePlace.Home -> add("home" to p.scope.wire)
                is ArtifactsHomePlace.Conversation -> add("conversation" to p.conversation.id)
                null -> Unit
            }
            author?.let { add("author" to it) }
            q.trim().takeIf { it.isNotEmpty() }?.let { add("q" to it) }
            if (relevant) add("relevant" to "1") else if (sort != ArtifactsHomeSort.Updated) add("sort" to sort.wire)
            cursor?.takeIf { it.isNotBlank() }?.let { add("cursor" to it) }
        }
}

/** One read's outcome. */
sealed interface ArtifactsHomeLoad<out T> {
    data class Ok<T>(val value: T) : ArtifactsHomeLoad<T>

    /** 403 ARTIFACTS_NOT_ENABLED: the page says Artifacts aren't on for this server. */
    data object Off : ArtifactsHomeLoad<Nothing>

    /** 404: an older server without the route (the author filter falls back to the rows on screen). */
    data class Missing(val error: ScreenError) : ArtifactsHomeLoad<Nothing>

    data class Failed(val error: ScreenError) : ArtifactsHomeLoad<Nothing>
}

private val artifactsDashboardJson = Json { ignoreUnknownKeys = true }

@RaftCoreInternalApi fun ArtifactActorWireDto.toArtifactsHomeActor(): ArtifactsHomeActor =
    ArtifactsHomeActor(
        type = type,
        id = id?.takeIf { it.isNotBlank() },
        name = name,
        displayName = displayName,
        avatarUrl = avatarUrl?.takeIf { it.isNotBlank() },
        gone = gone?.takeIf { it.isNotBlank() },
        onBehalfOf = onBehalfOf?.takeIf { it.id.isNotBlank() }?.let { ArtifactsHomeBehalf(it.id, it.displayName) },
    )

/** One page of the list; null when the answer can't be read. A card with a home this client can't read is left out. */
fun parseArtifactsHomePage(bodyText: String?): ArtifactsHomePage? {
    val wire =
        bodyText?.let { runCatching { artifactsDashboardJson.decodeFromString(ArtifactDashboardAllWireDto.serializer(), it) }.getOrNull() }
            ?: return null
    return ArtifactsHomePage(
        rows =
            wire.rows.mapNotNull { row ->
                val summary = row.card.toArtifactSummaryOrNull() ?: return@mapNotNull null
                ArtifactsHomeRow(
                    summary = summary,
                    author = row.card.author.toArtifactsHomeActor(),
                    openedAt = row.openedAt?.takeIf { it.isNotBlank() },
                    news =
                        ArtifactsHomeNews(
                            mentioned = (row.news?.mentions ?: 0) > 0,
                            newerVersion = (row.news?.versions ?: 0) > 0,
                            newComments = (row.news?.comments ?: 0).coerceAtLeast(0),
                        ),
                    fromAnotherServer = row.card.fromAnotherServer == true,
                )
            },
        nextCursor = wire.nextCursor?.takeIf { it.isNotBlank() },
        counts = wire.counts?.let { ArtifactsHomeCounts(total = it.total, filtered = it.filtered, relevant = it.relevant) },
    )
}

fun parseArtifactsHomeAuthors(bodyText: String?): List<ArtifactsHomeActor>? =
    bodyText
        ?.let { runCatching { artifactsDashboardJson.decodeFromString(ArtifactDashboardAuthorsWireDto.serializer(), it) }.getOrNull() }
        ?.authors
        ?.map { it.toArtifactsHomeActor() }

fun parseArtifactsHomeConversations(bodyText: String?): List<ArtifactsHomeConversation>? =
    bodyText
        ?.let { runCatching { artifactsDashboardJson.decodeFromString(ArtifactDashboardConversationsWireDto.serializer(), it) }.getOrNull() }
        ?.conversations
        ?.filter { it.id.isNotBlank() }
        ?.map {
            ArtifactsHomeConversation(
                id = it.id,
                name = it.name,
                type = it.type,
                peerDisplayName = it.peerDisplayName?.takeIf { peer -> peer.isNotBlank() },
                peer = it.peer?.toArtifactsHomeActor(),
                count = it.count.coerceAtLeast(0),
                updatedAt = it.updatedAt?.takeIf { ts -> ts.isNotBlank() },
                archived = it.archived == true,
                loungeAgent = it.loungeAgent?.normalized(),
            )
        }

fun parseArtifactsHomeSettlement(bodyText: String?): ArtifactsHomeSettlement? {
    val wire =
        bodyText?.let { runCatching { artifactsDashboardJson.decodeFromString(ArtifactWebSettlementWireDto.serializer(), it) }.getOrNull() }
            ?: return null
    val present = wire.settled as? ArtifactOptionalJson.Present ?: return null
    val settledElement = present.value.takeUnless { it is JsonNull }
    val settled =
        if (settledElement == null) {
            null
        } else {
            val dto = runCatching { artifactsDashboardJson.decodeFromJsonElement(ArtifactSettledWireDto.serializer(), settledElement) }.getOrNull()
                ?: return null
            ArtifactSettled(by = dto.by.toArtifactsHomeActor(), at = dto.at, version = dto.version)
        }
    return ArtifactsHomeSettlement(
        settled = settled,
        changed = wire.changed,
        resolvedCount = wire.resolvedCount?.takeIf { it >= 0 },
    )
}

@RaftCoreInternalApi fun parseArtifactsHomeSettleOpenComments(bodyText: String?): ArtifactsHomeSettleOpenComments? {
    val wire =
        bodyText?.let { runCatching { artifactsDashboardJson.decodeFromString(ArtifactSettleOpenCommentsErrorWireDto.serializer(), it) }.getOrNull() }
            ?: return null
    if (wire.code != "OPEN_COMMENTS") return null
    val details = wire.details ?: return null
    val openThreadCount = details.openThreadCount?.takeIf { it > 0 } ?: return null
    val canResolveAll = details.canResolveAll ?: return null
    return ArtifactsHomeSettleOpenComments(openThreadCount = openThreadCount, canResolveAll = canResolveAll)
}

@RaftCoreInternalApi fun parseArtifactsHomeSettleResolveForbidden(bodyText: String?): ArtifactsHomeSettleResolveForbidden? {
    val wire =
        bodyText?.let { runCatching { artifactsDashboardJson.decodeFromString(ArtifactSettleResolveForbiddenErrorWireDto.serializer(), it) }.getOrNull() }
            ?: return null
    if (wire.code != "OPEN_COMMENTS_RESOLVE_FORBIDDEN") return null
    val details = wire.details ?: return null
    val openThreadCount = details.openThreadCount?.takeIf { it > 0 } ?: return null
    val unresolvableCount = details.unresolvableCount?.takeIf { it > 0 } ?: return null
    return ArtifactsHomeSettleResolveForbidden(openThreadCount = openThreadCount, unresolvableCount = unresolvableCount)
}

private fun HomeNetworkResponse.toArtifactsHomeSettleOutcome(): ArtifactsHomeSettleOutcome {
    if (isSuccessful) {
        return parseArtifactsHomeSettlement(bodyText)?.let { ArtifactsHomeSettleOutcome.Ok(it) }
            ?: ArtifactsHomeSettleOutcome.Failed(ScreenError("artifacts_home_unreadable", retryable = true, traceId = traceId))
    }
    if (code > 0) {
        val payload = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText?.takeIf { it.isNotBlank() }
        if (code == 409) {
            parseArtifactsHomeSettleOpenComments(payload)?.let { return ArtifactsHomeSettleOutcome.OpenComments(it) }
        }
        if (code == 403) {
            parseArtifactsHomeSettleResolveForbidden(payload)?.let { return ArtifactsHomeSettleOutcome.ResolveForbidden(it) }
        }
    }
    return when (val load = toArtifactsHomeLoad(::parseArtifactsHomeSettlement)) {
        is ArtifactsHomeLoad.Ok -> ArtifactsHomeSettleOutcome.Ok(load.value)
        ArtifactsHomeLoad.Off -> ArtifactsHomeSettleOutcome.Off
        is ArtifactsHomeLoad.Missing -> ArtifactsHomeSettleOutcome.Missing(load.error)
        is ArtifactsHomeLoad.Failed -> ArtifactsHomeSettleOutcome.Failed(load.error)
    }
}

fun parseArtifactSubscription(bodyText: String?): Boolean? =
    bodyText
        ?.let { runCatching { artifactsDashboardJson.decodeFromString(ArtifactWebSubscriptionWireDto.serializer(), it) }.getOrNull() }
        ?.following

private fun <T> HomeNetworkResponse.toArtifactsHomeLoad(parse: (String?) -> T?): ArtifactsHomeLoad<T> {
    if (isSuccessful) {
        return parse(bodyText)?.let { ArtifactsHomeLoad.Ok(it) }
            ?: ArtifactsHomeLoad.Failed(ScreenError("artifacts_home_unreadable", retryable = true, traceId = traceId))
    }
    val envelope = parseHttpErrorEnvelope()
    val code = envelope?.serverCode
    val error =
        ScreenError(
            code = "artifacts_home_http_${this.code}",
            retryable = true,
            serverMessage = envelope?.serverMessage,
            serverCode = code,
            traceId = traceId,
        )
    return when {
        this.code == 403 && code == "ARTIFACTS_NOT_ENABLED" -> ArtifactsHomeLoad.Off
        this.code == 404 -> ArtifactsHomeLoad.Missing(error)
        else -> ArtifactsHomeLoad.Failed(error)
    }
}

@RaftCoreInternalApi interface RaftArtifactsDashboardApi {
    suspend fun all(serverId: String, query: ArtifactsHomeQuery, cursor: String?, priority: DataRequestPriority): HomeNetworkResponse

    suspend fun authors(serverId: String, q: String): HomeNetworkResponse

    suspend fun conversations(serverId: String, q: String): HomeNetworkResponse

    suspend fun setSettled(
        serverId: String,
        artifactId: String,
        settled: Boolean,
        openComments: ArtifactSettleOpenComments? = null,
    ): HomeNetworkResponse

    suspend fun setFollowing(serverId: String, artifactId: String, following: Boolean): HomeNetworkResponse
}

private fun searchParam(q: String): List<Pair<String, String>> =
    listOfNotNull(q.trim().take(ARTIFACTS_HOME_SEARCH_MAX_CHARS).takeIf { it.isNotEmpty() }?.let { "q" to it })

@RaftCoreInternalApi class NetworkRaftArtifactsDashboardApi(private val networkClient: RaftNetworkClient) : RaftArtifactsDashboardApi {
    override suspend fun all(serverId: String, query: ArtifactsHomeQuery, cursor: String?, priority: DataRequestPriority): HomeNetworkResponse =
        networkClient.request(
            priority = priority,
            path = "artifacts/dashboard/all",
            query = query.params(cursor),
            serverIdOverride = ServerId(serverId),
        )

    override suspend fun authors(serverId: String, q: String): HomeNetworkResponse =
        networkClient.request(
            // An open filter's list, on screen.
            priority = DataRequestPriority.Visible,
            path = "artifacts/dashboard/authors",
            query = searchParam(q),
            serverIdOverride = ServerId(serverId),
        )

    override suspend fun conversations(serverId: String, q: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "artifacts/dashboard/conversations",
            query = searchParam(q),
            serverIdOverride = ServerId(serverId),
        )

    override suspend fun setSettled(
        serverId: String,
        artifactId: String,
        settled: Boolean,
        openComments: ArtifactSettleOpenComments?,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "artifacts/${artifactId.appLinkPathSegment()}/settle",
            method = if (settled) "POST" else "DELETE",
            bodyText =
                if (settled && openComments != null) {
                    artifactsDashboardJson.encodeToString(
                        ArtifactWebSettleInputWireDto.serializer(),
                        ArtifactWebSettleInputWireDto(openComments = openComments.wireValue),
                    )
                } else {
                    null
                },
            serverIdOverride = ServerId(serverId),
        )

    override suspend fun setFollowing(serverId: String, artifactId: String, following: Boolean): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "artifacts/${artifactId.appLinkPathSegment()}/subscription",
            method = if (following) "PUT" else "DELETE",
            serverIdOverride = ServerId(serverId),
        )
}

/** A failure to reach the server at all: no response, so no trace id. */
private fun unreachable(error: Throwable): ScreenError =
    ScreenError("artifacts_home_network", retryable = true, serverMessage = error.message, traceId = null)

@RaftCoreInternalApi suspend fun RaftArtifactsDashboardApi.loadArtifactsHomePage(
    serverId: String,
    query: ArtifactsHomeQuery,
    cursor: String?,
    priority: DataRequestPriority,
): ArtifactsHomeLoad<ArtifactsHomePage> =
    runCatchingPreservingCancellation { all(serverId, query, cursor, priority) }
        .fold({ it.toArtifactsHomeLoad(::parseArtifactsHomePage) }, { ArtifactsHomeLoad.Failed(unreachable(it)) })

@RaftCoreInternalApi suspend fun RaftArtifactsDashboardApi.loadArtifactsHomeAuthors(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeActor>> =
    runCatchingPreservingCancellation { authors(serverId, q) }
        .fold({ it.toArtifactsHomeLoad(::parseArtifactsHomeAuthors) }, { ArtifactsHomeLoad.Failed(unreachable(it)) })

@RaftCoreInternalApi suspend fun RaftArtifactsDashboardApi.loadArtifactsHomeConversations(
    serverId: String,
    q: String,
): ArtifactsHomeLoad<List<ArtifactsHomeConversation>> =
    runCatchingPreservingCancellation { conversations(serverId, q) }
        .fold({ it.toArtifactsHomeLoad(::parseArtifactsHomeConversations) }, { ArtifactsHomeLoad.Failed(unreachable(it)) })

@RaftCoreInternalApi suspend fun RaftArtifactsDashboardApi.updateArtifactSettled(
    serverId: String,
    artifactId: String,
    settled: Boolean,
    openComments: ArtifactSettleOpenComments? = null,
): ArtifactsHomeLoad<ArtifactsHomeSettlement> =
    runCatchingPreservingCancellation { setSettled(serverId, artifactId, settled, openComments) }
        .fold({ it.toArtifactsHomeLoad(::parseArtifactsHomeSettlement) }, { ArtifactsHomeLoad.Failed(unreachable(it)) })

@RaftCoreInternalApi suspend fun RaftArtifactsDashboardApi.updateArtifactSettledOutcome(
    serverId: String,
    artifactId: String,
    settled: Boolean,
    openComments: ArtifactSettleOpenComments? = null,
): ArtifactsHomeSettleOutcome =
    runCatchingPreservingCancellation { setSettled(serverId, artifactId, settled, openComments) }
        .fold({ it.toArtifactsHomeSettleOutcome() }, { ArtifactsHomeSettleOutcome.Failed(unreachable(it)) })

@RaftCoreInternalApi suspend fun RaftArtifactsDashboardApi.updateArtifactFollowing(
    serverId: String,
    artifactId: String,
    following: Boolean,
): ArtifactsHomeLoad<Boolean> =
    runCatchingPreservingCancellation { setFollowing(serverId, artifactId, following) }
        .fold({ it.toArtifactsHomeLoad(::parseArtifactSubscription) }, { ArtifactsHomeLoad.Failed(unreachable(it)) })

/** The store's typed reads and settle/follow writes: routes through response mapping (a test hands answers directly). */
@RaftCoreInternalApi interface ArtifactsHomeSource {
    suspend fun page(serverId: String, query: ArtifactsHomeQuery, cursor: String?, priority: DataRequestPriority): ArtifactsHomeLoad<ArtifactsHomePage>

    suspend fun authors(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeActor>>

    suspend fun conversations(serverId: String, q: String): ArtifactsHomeLoad<List<ArtifactsHomeConversation>>

    suspend fun setSettled(serverId: String, artifactId: String, settled: Boolean): ArtifactsHomeLoad<ArtifactsHomeSettlement> =
        ArtifactsHomeLoad.Failed(ScreenError("artifacts_settle_unsupported", retryable = false))

    suspend fun setSettled(
        serverId: String,
        artifactId: String,
        settled: Boolean,
        openComments: ArtifactSettleOpenComments?,
    ): ArtifactsHomeSettleOutcome =
        when (val load = setSettled(serverId, artifactId, settled)) {
            is ArtifactsHomeLoad.Ok -> ArtifactsHomeSettleOutcome.Ok(load.value)
            ArtifactsHomeLoad.Off -> ArtifactsHomeSettleOutcome.Off
            is ArtifactsHomeLoad.Missing -> ArtifactsHomeSettleOutcome.Missing(load.error)
            is ArtifactsHomeLoad.Failed -> ArtifactsHomeSettleOutcome.Failed(load.error)
        }

    suspend fun setFollowing(serverId: String, artifactId: String, following: Boolean): ArtifactsHomeLoad<Boolean> =
        ArtifactsHomeLoad.Failed(ScreenError("artifacts_follow_unsupported", retryable = false))
}

@RaftCoreInternalApi fun RaftArtifactsDashboardApi.asArtifactsHomeSource(): ArtifactsHomeSource {
    val api = this
    return object : ArtifactsHomeSource {
        override suspend fun page(serverId: String, query: ArtifactsHomeQuery, cursor: String?, priority: DataRequestPriority) =
            api.loadArtifactsHomePage(serverId, query, cursor, priority)

        override suspend fun authors(serverId: String, q: String) = api.loadArtifactsHomeAuthors(serverId, q)

        override suspend fun conversations(serverId: String, q: String) = api.loadArtifactsHomeConversations(serverId, q)

        override suspend fun setSettled(serverId: String, artifactId: String, settled: Boolean) =
            api.updateArtifactSettled(serverId, artifactId, settled)

        override suspend fun setSettled(
            serverId: String,
            artifactId: String,
            settled: Boolean,
            openComments: ArtifactSettleOpenComments?,
        ) = api.updateArtifactSettledOutcome(serverId, artifactId, settled, openComments)

        override suspend fun setFollowing(serverId: String, artifactId: String, following: Boolean) =
            api.updateArtifactFollowing(serverId, artifactId, following)
    }
}
