package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Batch migration confirm page API & wire models (`#wg-mobile-sync:#398`, `botiverse/slock`
 * `#17520`/`#17521`/`#17528`/`#17544`, `packages/web/src/components/actions/agentMigrationBatchApi.ts`).
 *
 * All routes run under `/api/agent-migration-batches/:id` (server-scoped via [RaftNetworkClient]).
 * Server marks the card executed on `POST .../confirm`; the app never calls `mark-executed` for
 * `agent:migrate_batch`.
 */
@Serializable
@RaftCoreInternalApi data class AgentMigrationBatchCheck(
    val check: String = "",
    val status: String = "",
    val code: String? = null,
    val message: String? = null,
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationBatchItemPrecheck(
    val index: Int = 0,
    val agentId: String = "",
    val sourceMachineId: String = "",
    val targetMachineId: String = "",
    val ok: Boolean = false,
    val checks: List<AgentMigrationBatchCheck> = emptyList(),
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationBatchPrecheck(
    val ok: Boolean = false,
    val checkedAt: String = "",
    val items: List<AgentMigrationBatchItemPrecheck> = emptyList(),
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationBatchSummary(
    val id: String = "",
    val state: String = "",
    val manifestSha256: String = "",
    val expiresAt: String = "",
    val confirmedAt: String? = null,
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationBatchItem(
    val index: Int = 0,
    val agentId: String = "",
    val sourceMachineId: String = "",
    val targetMachineId: String = "",
    val state: String = "",
    val failureCode: String? = null,
    val failureMessage: String? = null,
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationBatchView(
    val batch: AgentMigrationBatchSummary,
    val items: List<AgentMigrationBatchItem> = emptyList(),
    val precheck: AgentMigrationBatchPrecheck? = null,
)

@RaftCoreInternalApi sealed interface AgentMigrationBatchRefusal {
    val message: String?
    val traceId: String?

    data class PrecheckFailed(
        override val message: String?,
        val precheck: AgentMigrationBatchPrecheck?,
        override val traceId: String? = null,
    ) : AgentMigrationBatchRefusal

    data class ManifestStale(
        override val message: String?,
        val precheck: AgentMigrationBatchPrecheck?,
        override val traceId: String? = null,
    ) : AgentMigrationBatchRefusal

    data class NotPending(
        override val message: String?,
        override val traceId: String? = null,
    ) : AgentMigrationBatchRefusal

    data class Expired(
        override val message: String?,
        override val traceId: String? = null,
    ) : AgentMigrationBatchRefusal

    data class PermissionDenied(
        override val message: String?,
        val items: List<Int>,
        override val traceId: String? = null,
    ) : AgentMigrationBatchRefusal

    data class Other(
        override val message: String?,
        val status: Int? = null,
        val code: String? = null,
        override val traceId: String? = null,
    ) : AgentMigrationBatchRefusal
}

@RaftCoreInternalApi sealed interface AgentMigrationBatchResult<out T> {
    data class Ok<T>(val data: T) : AgentMigrationBatchResult<T>
    data class Refused(val refusal: AgentMigrationBatchRefusal) : AgentMigrationBatchResult<Nothing>
}

private val agentMigrationBatchJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

@RaftCoreInternalApi fun parseAgentMigrationBatchView(bodyText: String): AgentMigrationBatchView? =
    runCatching {
        agentMigrationBatchJson.decodeFromString(AgentMigrationBatchView.serializer(), bodyText)
    }.getOrNull()

/**
 * Mirrors web `readAgentMigrationBatchRefusal` (`agentMigrationBatchApi.ts`): compares server
 * refusal codes (`BATCH_PRECHECK_FAILED`, `BATCH_MANIFEST_STALE`, `BATCH_NOT_PENDING`,
 * `BATCH_EXPIRED`, `BATCH_PERMISSION_DENIED`) and preserves usable server sentences via
 * [usableServerRefusalMessage] (`#proj-mobile:#319`).
 */
@RaftCoreInternalApi fun parseAgentMigrationBatchRefusal(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): AgentMigrationBatchRefusal {
    val root =
        bodyText
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { agentMigrationBatchJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
    val code =
        (root?.get("code") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?: (root?.get("errorCode") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
    val rawMessage =
        (root?.get("error") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: (root?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val serverSentence =
        if (statusCode in 400..499) usableServerRefusalMessage(rawMessage) else null
    val details = root?.get("details") as? JsonObject
    val parsedPrecheck =
        (details?.get("precheck") as? JsonObject)?.let { precheckObj ->
            if (precheckObj["items"] is JsonArray) {
                runCatching {
                    agentMigrationBatchJson.decodeFromJsonElement(
                        AgentMigrationBatchPrecheck.serializer(),
                        precheckObj,
                    )
                }.getOrNull()
            } else {
                null
            }
        }
    return when (code) {
        "BATCH_PRECHECK_FAILED" ->
            AgentMigrationBatchRefusal.PrecheckFailed(
                message = serverSentence,
                precheck = parsedPrecheck,
                traceId = traceId,
            )
        "BATCH_MANIFEST_STALE" ->
            AgentMigrationBatchRefusal.ManifestStale(
                message = serverSentence,
                precheck = parsedPrecheck,
                traceId = traceId,
            )
        "BATCH_NOT_PENDING" ->
            AgentMigrationBatchRefusal.NotPending(message = serverSentence, traceId = traceId)
        "BATCH_EXPIRED" ->
            AgentMigrationBatchRefusal.Expired(message = serverSentence, traceId = traceId)
        "BATCH_PERMISSION_DENIED" -> {
            val deniedItems =
                (details?.get("items") as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
                    .orEmpty()
            AgentMigrationBatchRefusal.PermissionDenied(
                message = serverSentence,
                items = deniedItems,
                traceId = traceId,
            )
        }
        else ->
            AgentMigrationBatchRefusal.Other(
                message = serverSentence,
                status = statusCode,
                code = code,
                traceId = traceId,
            )
    }
}

@RaftCoreInternalApi interface AgentMigrationBatchApi {
    suspend fun readBatch(batchId: String): AgentMigrationBatchResult<AgentMigrationBatchView>
    suspend fun confirmBatch(batchId: String, manifestSha256: String): AgentMigrationBatchResult<Unit>
    suspend fun stopBatch(batchId: String): AgentMigrationBatchResult<Unit>
    suspend fun withdrawBatch(batchId: String): AgentMigrationBatchResult<Unit>
}

@RaftCoreInternalApi class NetworkAgentMigrationBatchApi(
    private val networkClient: RaftNetworkClient,
) : AgentMigrationBatchApi {
    private fun batchPath(batchId: String): String =
        "agent-migration-batches/${encodeBatchPathSegment(batchId.trim())}"

    override suspend fun readBatch(batchId: String): AgentMigrationBatchResult<AgentMigrationBatchView> {
        val response =
            networkClient.request(
                priority = DataRequestPriority.Visible,
                path = batchPath(batchId),
                method = "GET",
            )
        if (response.code in 200..299) {
            val view = response.bodyText?.let(::parseAgentMigrationBatchView)
            if (view != null) return AgentMigrationBatchResult.Ok(view)
            return AgentMigrationBatchResult.Refused(
                AgentMigrationBatchRefusal.Other(
                    message = null,
                    status = response.code,
                    code = "invalid_response",
                    traceId = response.traceId,
                ),
            )
        }
        return AgentMigrationBatchResult.Refused(
            parseAgentMigrationBatchRefusal(response.code, response.bodyText, response.traceId),
        )
    }

    override suspend fun confirmBatch(batchId: String, manifestSha256: String): AgentMigrationBatchResult<Unit> {
        val body =
            JsonObject(mapOf("manifestSha256" to JsonPrimitive(manifestSha256))).toString()
        val response =
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = "${batchPath(batchId)}/confirm",
                method = "POST",
                bodyText = body,
            )
        return if (response.code in 200..299) {
            AgentMigrationBatchResult.Ok(Unit)
        } else {
            AgentMigrationBatchResult.Refused(
                parseAgentMigrationBatchRefusal(response.code, response.bodyText, response.traceId),
            )
        }
    }

    override suspend fun stopBatch(batchId: String): AgentMigrationBatchResult<Unit> {
        val response =
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = "${batchPath(batchId)}/stop",
                method = "POST",
                bodyText = "{}",
            )
        return if (response.code in 200..299) {
            AgentMigrationBatchResult.Ok(Unit)
        } else {
            AgentMigrationBatchResult.Refused(
                parseAgentMigrationBatchRefusal(response.code, response.bodyText, response.traceId),
            )
        }
    }

    override suspend fun withdrawBatch(batchId: String): AgentMigrationBatchResult<Unit> {
        val response =
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = "${batchPath(batchId)}/withdraw",
                method = "POST",
                bodyText = "{}",
            )
        return if (response.code in 200..299) {
            AgentMigrationBatchResult.Ok(Unit)
        } else {
            AgentMigrationBatchResult.Refused(
                parseAgentMigrationBatchRefusal(response.code, response.bodyText, response.traceId),
            )
        }
    }
}

private fun encodeBatchPathSegment(raw: String): String {
    val bytes = raw.encodeToByteArray()
    val sb = StringBuilder(bytes.size)
    for (byte in bytes) {
        val ch = byte.toInt() and 0xFF
        val safe =
            (ch in 'a'.code..'z'.code) ||
                (ch in 'A'.code..'Z'.code) ||
                (ch in '0'.code..'9'.code) ||
                ch == '-'.code || ch == '_'.code || ch == '.'.code || ch == '~'.code
        if (safe) {
            sb.append(ch.toChar())
        } else {
            sb.append('%')
            sb.append("0123456789ABCDEF"[ch ushr 4])
            sb.append("0123456789ABCDEF"[ch and 0x0F])
        }
    }
    return sb.toString()
}
