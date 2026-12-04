package build.raft.app.data

import build.raft.app.model.ServerId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Owner-only "Public access" server settings (public server phase 1).
 *
 * Contract source: botiverse/slock@16aff9f5c (`slock#18178`) packages/server/src/routes/servers.ts.
 * Every route answers 403 for a non-owner and 404 while the `public_server_v0` gate (evaluated
 * server-side with platform "web") is off for the server. Web UI reference:
 * packages/web/src/features/settings/server/PublicVisibilitySection.tsx.
 * Search-engine indexing (`publicSearchEnabled`, `PATCH /servers/:id/public-search`) was retired
 * in botiverse/slock#18178; all wire DTO fields carry defaults so omitted future fields never fail
 * deserialization.
 */

private val serverPublicVisibilityJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

/**
 * `GET /api/servers/:id/public-visibility` (servers.ts).
 * `exposedChannels` is the exact set that becomes world-readable: non-deleted, non-archived
 * `type = "channel"` rows with `guestVisible = true`, ordered by name.
 */
@Serializable
data class ServerPublicVisibilityWireDto(
    val publiclyVisible: Boolean? = null,
    val slug: String = "",
    val exposedChannels: List<ServerPublicExposedChannelWireDto> = emptyList(),
)

/** One `exposedChannels` row: `{ id, name, description }`; description is nullable. */
@Serializable
data class ServerPublicExposedChannelWireDto(
    val id: String = "",
    val name: String = "",
    val description: String? = null,
)

/**
 * `PATCH /api/servers/:id/public-visibility` response: `{ publiclyVisible }`.
 * Public Guest join was retired in botiverse/slock#13829 and search-engine indexing in #18178.
 */
@Serializable
data class ServerPublicVisibilityUpdateWireDto(
    val publiclyVisible: Boolean? = null,
)

/** Request body for `PATCH /servers/:id/public-visibility` (`publiclyVisible` must be a boolean). */
@Serializable
data class ServerPublicVisibilityPatchBody(val publiclyVisible: Boolean)

@Serializable
private data class ServerPublicVisibilityErrorBody(val error: String? = null)

data class ServerPublicExposedChannel(
    val id: String,
    val name: String,
    val description: String?,
)

data class ServerPublicVisibilityReadback(
    val publiclyVisible: Boolean,
    val slug: String,
    val exposedChannels: List<ServerPublicExposedChannel>,
)

data class ServerPublicVisibilityUpdate(
    val publiclyVisible: Boolean,
)

fun encodeServerPublicVisibilityPatchBody(publiclyVisible: Boolean): String =
    serverPublicVisibilityJson.encodeToString(
        ServerPublicVisibilityPatchBody.serializer(),
        ServerPublicVisibilityPatchBody(publiclyVisible),
    )

fun parseSharedServerPublicVisibility(bodyText: String): ServerPublicVisibilityReadback? =
    runCatching {
        val wire = serverPublicVisibilityJson.decodeFromString(ServerPublicVisibilityWireDto.serializer(), bodyText)
        val publiclyVisible = wire.publiclyVisible ?: return@runCatching null
        ServerPublicVisibilityReadback(
            publiclyVisible = publiclyVisible,
            slug = wire.slug,
            exposedChannels =
                wire.exposedChannels
                    .filter { it.id.isNotBlank() || it.name.isNotBlank() }
                    .map { channel ->
                        ServerPublicExposedChannel(
                            id = channel.id,
                            name = channel.name,
                            description = channel.description?.takeIf { it.isNotBlank() },
                        )
                    },
        )
    }.getOrNull()

fun parseSharedServerPublicVisibilityUpdate(bodyText: String): ServerPublicVisibilityUpdate? =
    runCatching {
        val wire = serverPublicVisibilityJson.decodeFromString(ServerPublicVisibilityUpdateWireDto.serializer(), bodyText)
        val publiclyVisible = wire.publiclyVisible ?: return@runCatching null
        ServerPublicVisibilityUpdate(
            publiclyVisible = publiclyVisible,
        )
    }.getOrNull()

/** The server's `{ error }` text, which web shows in preference to its localized fallback. */
fun parseSharedServerPublicVisibilityErrorText(bodyText: String?): String? =
    bodyText
        ?.takeIf { it.isNotBlank() }
        ?.let { text ->
            runCatching {
                serverPublicVisibilityJson.decodeFromString(ServerPublicVisibilityErrorBody.serializer(), text).error
            }.getOrNull()
        }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

sealed interface ServerPublicVisibilityLoadResult {
    data class Loaded(val readback: ServerPublicVisibilityReadback) : ServerPublicVisibilityLoadResult

    /**
     * 404 (`public_server_v0` off for this server) or 403 (caller is not the owner): the section
     * is hidden, matching web which renders nothing when the gate is off or role != owner.
     */
    data object Unavailable : ServerPublicVisibilityLoadResult

    data class Failed(val serverMessage: String?) : ServerPublicVisibilityLoadResult
}

sealed interface ServerPublicMutationResult<out T> {
    data class Success<T>(val value: T) : ServerPublicMutationResult<T>
    data class Failed(val code: Int, val serverMessage: String?) : ServerPublicMutationResult<Nothing>
}

/** Shared API orchestration for the owner Public access section. */
interface ServerPublicVisibilityRepository {
    suspend fun load(serverId: ServerId): ServerPublicVisibilityLoadResult

    suspend fun setPubliclyVisible(serverId: ServerId, publiclyVisible: Boolean): ServerPublicMutationResult<ServerPublicVisibilityUpdate>
}

class NetworkServerPublicVisibilityRepository(
    private val networkClient: RaftNetworkClient,
) : ServerPublicVisibilityRepository {
    override suspend fun load(serverId: ServerId): ServerPublicVisibilityLoadResult {
        val response =
            runCatchingPreservingCancellation {
                networkClient.request(
                    priority = DataRequestPriority.Visible,
                    path = "servers/${serverId.value}/public-visibility",
                    serverIdOverride = serverId,
                )
            }.getOrNull() ?: return ServerPublicVisibilityLoadResult.Failed(serverMessage = null)
        if (response.code == 404 || response.code == 403) return ServerPublicVisibilityLoadResult.Unavailable
        if (!response.isSuccessful) {
            return ServerPublicVisibilityLoadResult.Failed(response.serverErrorText())
        }
        val readback =
            response.bodyText?.let(::parseSharedServerPublicVisibility)
                ?: return ServerPublicVisibilityLoadResult.Failed(serverMessage = null)
        return ServerPublicVisibilityLoadResult.Loaded(readback)
    }

    override suspend fun setPubliclyVisible(
        serverId: ServerId,
        publiclyVisible: Boolean,
    ): ServerPublicMutationResult<ServerPublicVisibilityUpdate> =
        patch(
            serverId = serverId,
            path = "servers/${serverId.value}/public-visibility",
            bodyText = encodeServerPublicVisibilityPatchBody(publiclyVisible),
            parse = ::parseSharedServerPublicVisibilityUpdate,
        )

    private suspend fun <T> patch(
        serverId: ServerId,
        path: String,
        bodyText: String,
        parse: (String) -> T?,
    ): ServerPublicMutationResult<T> {
        val response =
            runCatchingPreservingCancellation {
                networkClient.request(
                    priority = DataRequestPriority.Foreground,
                    path = path,
                    method = "PATCH",
                    serverIdOverride = serverId,
                    bodyText = bodyText,
                )
            }.getOrNull() ?: return ServerPublicMutationResult.Failed(code = 0, serverMessage = null)
        if (!response.isSuccessful) {
            return ServerPublicMutationResult.Failed(response.code, response.serverErrorText())
        }
        val value =
            response.bodyText?.let(parse)
                ?: return ServerPublicMutationResult.Failed(response.code, serverMessage = null)
        return ServerPublicMutationResult.Success(value)
    }

    private fun HomeNetworkResponse.serverErrorText(): String? =
        parseSharedServerPublicVisibilityErrorText(bodyText ?: errorBodyText)
}
