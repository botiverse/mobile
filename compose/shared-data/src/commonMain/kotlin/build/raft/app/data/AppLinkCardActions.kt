package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * Pressing a block card's buttons (RFC 076 sections 6.2 and 6.3; botiverse/slock
 * `packages/server/src/routes/linkCards.ts`, `services/linkCardActionService.ts`,
 * `services/linkCardDescription.ts`):
 *  - `POST /api/link-cards/prepare` `{ handle, claimed: { business_revision } }` answers
 *    `{ prepared_action_id, prepared_digest, description }` for a button with `confirm: "prepare"`;
 *    Raft's confirmation shows the description.
 *  - `POST /api/link-cards/execute` `{ client_request_id, handle, prepared_action_id?, prepared_digest? }`
 *    answers `{ operation_id, state, toast? }`; the card is read again afterwards.
 *  - `POST /api/link-cards/status` `{ operation_id }` answers the receipt
 *    `{ operation_id, state, receipt_revision, hint?, app_result? }` (or `state: "not_visible"`); read
 *    when a `link_card.operation_changed` hint names an operation a card follows (RFC 076 §6.4, §6.8).
 * The handle is the one the read gave for the button's action id ([AppLinkResult.Card.handles]).
 */

private val appLinkActionJson = Json { explicitNulls = false; ignoreUnknownKeys = true }

@Serializable
@RaftCoreInternalApi data class AppLinkPrepareClaim(@SerialName("business_revision") val businessRevision: String)

@Serializable
@RaftCoreInternalApi data class AppLinkPrepareRequestBody(val handle: String, val claimed: AppLinkPrepareClaim) {
    fun toJson(): String = appLinkActionJson.encodeToString(serializer(), this)
}

@Serializable
@RaftCoreInternalApi data class AppLinkExecuteRequestBody(
    @SerialName("client_request_id") val clientRequestId: String,
    val handle: String,
    @SerialName("prepared_action_id") val preparedActionId: String? = null,
    @SerialName("prepared_digest") val preparedDigest: String? = null,
    val inputs: Map<String, String>? = null,
    @SerialName("sealed_inputs") val sealedInputs: String? = null,
) {
    fun toJson(): String = appLinkActionJson.encodeToString(serializer(), this)
}

@Serializable
@RaftCoreInternalApi data class AppLinkStatusRequestBody(@SerialName("operation_id") val operationId: String) {
    fun toJson(): String = appLinkActionJson.encodeToString(serializer(), this)
}

/** The App's description of what a `confirm: "prepare"` button is about to do, as Raft's confirmation shows it. */
data class AppLinkActionDescription(
    val title: String,
    val body: String? = null,
    val rows: List<Pair<String, String>> = emptyList(),
    val finePrint: String? = null,
    val confirmLabel: String,
    val cancelLabel: String,
)

data class AppLinkPrepared(
    val preparedActionId: String,
    val preparedDigest: String,
    val description: AppLinkActionDescription,
    /**
     * Canonical representation of the App's description excluding `prepared_action_id` and `read_at`
     * (RFC 076 §18 `words` in `linkCardFormConfirm.ts`), used to tell whether a re-prepared
     * confirmation says the same words as the one on screen.
     */
    val descriptionWords: String = canonicalAppLinkActionDescriptionWords(description),
)

/** What a prepare or an execute came to. */
sealed interface AppLinkActionResult<out T> {
    data class Ok<T>(val value: T) : AppLinkActionResult<T>

    /**
     * Refused or failed: [message] is the server's own words (it never carries the App's), [outOfDate]
     * for 410 (the card or its confirmation is stale: read it again), [code] the server's code,
     * [traceId] this failed response's `X-Trace-Id` (null for local/unanswered failures),
     * [httpStatus] the HTTP response status (null when unanswered), and [refused] true when the
     * App refused a prepare (`{ status: "refused" }`).
     */
    data class Failed(
        val message: String?,
        val code: String?,
        val outOfDate: Boolean,
        val traceId: String? = null,
        val httpStatus: Int? = null,
        val refused: Boolean = false,
    ) : AppLinkActionResult<Nothing>
}

/**
 * An execute that Raft accepted: the operation and its state (`sent`, `accepted`, `done`, `refused`...)
 * with Raft's fixed hint and its [tone] (`info`, `success`, `warning`: the state's). [appToast] is the
 * App's own words (`app_result.toast.text`, RFC 076 §6.3), only in the answer to a press whose read
 * declared `execute.toast.v1` (a link card's or a card message's), when the App's answer finished the operation.
 */
data class AppLinkExecuted(
    val operationId: String,
    val state: String,
    val hint: String?,
    val tone: String? = null,
    val appToast: String? = null,
) {
    /** The App has not finished: read the card again soon. */
    val isOpen: Boolean get() = state !in AppLinkTerminalStates
}

/**
 * What `POST /link-cards/status` came to (web `readStatus`): a [Receipt]; [Closed] when the operation
 * is no longer this viewer's to follow (404, or `not_visible`: the card is read again under the
 * viewer's current access); [Open] when the read failed and the next hint may try again.
 */
sealed interface AppLinkOperationStatus {
    /** The receipt at [receiptRevision]: Raft's [hint] for [state] in its [tone], and the App's own words [appToast] when Raft's gates passed. */
    data class Receipt(
        val operationId: String,
        val state: String,
        val receiptRevision: Long,
        val hint: String?,
        val tone: String?,
        val appToast: String?,
    ) : AppLinkOperationStatus {
        val isTerminal: Boolean get() = state in AppLinkTerminalStates
    }

    data class Closed(val reread: Boolean) : AppLinkOperationStatus

    data object Open : AppLinkOperationStatus
}

@RaftCoreInternalApi fun parseAppLinkStatusAnswer(status: Int, bodyText: String?): AppLinkOperationStatus {
    if (status == 404) return AppLinkOperationStatus.Closed(reread = false)
    if (status !in 200..299) return AppLinkOperationStatus.Open
    val obj = answerObject(bodyText) ?: return AppLinkOperationStatus.Open
    val operation = obj.string("operation_id") ?: return AppLinkOperationStatus.Open
    val state = obj.string("state") ?: return AppLinkOperationStatus.Open
    if (state == "not_visible") return AppLinkOperationStatus.Closed(reread = true)
    val revision = (obj["receipt_revision"] as? kotlinx.serialization.json.JsonPrimitive)
        ?.takeIf { !it.isString }?.content?.toLongOrNull()?.takeIf { it >= 0 } ?: return AppLinkOperationStatus.Open
    val hint = obj["hint"] as? JsonObject
    val appToast = ((obj["app_result"] as? JsonObject)?.get("toast") as? JsonObject)?.string("text")?.trim()?.takeIf(String::isNotEmpty)
    return AppLinkOperationStatus.Receipt(operation, state, revision, hint?.string("text"), hint?.string("tone"), appToast)
}

private val AppLinkTerminalStates = setOf("done", "refused", "failed_not_sent", "resolved_manually")

/** A `client_request_id` (16-128 of `A-Za-z0-9._~:-`) for one press: the same id repeats the same intent. */
@RaftCoreInternalApi fun appLinkClientRequestId(random: String): String = "mobile-$random".take(128)

@RaftCoreInternalApi fun parseAppLinkPrepareAnswer(
    status: Int,
    bodyText: String?,
    traceId: String? = null,
): AppLinkActionResult<AppLinkPrepared> {
    val responseTraceId = if (status == 0) null else traceId
    val obj = answerObject(bodyText)
    if (status !in 200..299) return failed(status, obj, responseTraceId)
    val unreadable = AppLinkActionResult.Failed(null, null, outOfDate = false, traceId = responseTraceId, httpStatus = status)
    if (obj == null) return unreadable
    if (obj.string("status") == "refused") {
        return AppLinkActionResult.Failed(
            message = obj.string("error"),
            code = obj.string("code") ?: "refused",
            outOfDate = false,
            traceId = responseTraceId,
            httpStatus = status,
            refused = true,
        )
    }
    val description = obj["description"] as? JsonObject ?: return unreadable
    val id = obj.string("prepared_action_id") ?: return unreadable
    val digest = obj.string("prepared_digest") ?: return unreadable
    val title = description.string("title") ?: return unreadable
    val confirm = description.string("confirm_label") ?: return unreadable
    val cancel = description.string("cancel_label") ?: return unreadable
    val rows =
        (description["rows"] as? JsonArray).orEmpty().mapNotNull { row ->
            val entry = row as? JsonObject ?: return@mapNotNull null
            val label = entry.string("label") ?: return@mapNotNull null
            val value = entry.string("value") ?: return@mapNotNull null
            label to value
        }
    val parsedDescription = AppLinkActionDescription(title, description.string("body"), rows, description.string("fine_print"), confirm, cancel)
    val words = canonicalJsonWithoutKeys(description, setOf("prepared_action_id", "read_at"))
    return AppLinkActionResult.Ok(AppLinkPrepared(id, digest, parsedDescription, descriptionWords = words))
}

@RaftCoreInternalApi fun parseAppLinkExecuteAnswer(
    status: Int,
    bodyText: String?,
    traceId: String? = null,
): AppLinkActionResult<AppLinkExecuted> {
    val responseTraceId = if (status == 0) null else traceId
    val obj = answerObject(bodyText)
    if (status !in 200..299) return failed(status, obj, responseTraceId)
    val unreadable = AppLinkActionResult.Failed(null, null, outOfDate = false, traceId = responseTraceId, httpStatus = status)
    if (obj == null) return unreadable
    val operation = obj.string("operation_id") ?: return unreadable
    val state = obj.string("state") ?: return unreadable
    val toast = obj["toast"] as? JsonObject
    val appToast = ((obj["app_result"] as? JsonObject)?.get("toast") as? JsonObject)?.string("text")?.trim()?.takeIf(String::isNotEmpty)
    return AppLinkActionResult.Ok(AppLinkExecuted(operation, state, toast?.string("text"), toast?.string("tone"), appToast))
}

private fun failed(status: Int, obj: JsonObject?, traceId: String?): AppLinkActionResult.Failed =
    AppLinkActionResult.Failed(
        message = obj?.string("error"),
        code = obj?.string("code"),
        outOfDate = status == 410,
        traceId = traceId,
        httpStatus = status.takeIf { it > 0 },
    )

private fun canonicalAppLinkActionDescriptionWords(description: AppLinkActionDescription): String =
    buildString {
        append(Json.encodeToString(String.serializer(), description.title))
        append('|')
        append(description.body?.let { Json.encodeToString(String.serializer(), it) } ?: "null")
        append('|')
        append(description.finePrint?.let { Json.encodeToString(String.serializer(), it) } ?: "null")
        append('|')
        append(Json.encodeToString(String.serializer(), description.confirmLabel))
        append('|')
        append(Json.encodeToString(String.serializer(), description.cancelLabel))
        append("|[")
        description.rows.forEachIndexed { index, (label, value) ->
            if (index > 0) append(',')
            append(Json.encodeToString(String.serializer(), label))
            append(':')
            append(Json.encodeToString(String.serializer(), value))
        }
        append(']')
    }

private fun canonicalJsonWithoutKeys(obj: JsonObject, excluded: Set<String>): String =
    canonicalJsonElement(JsonObject(obj.filterKeys { it !in excluded }))

private fun canonicalJsonElement(element: JsonElement): String =
    when (element) {
        is JsonObject ->
            element.entries.sortedBy { it.key }.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
                "${Json.encodeToString(String.serializer(), k)}:${canonicalJsonElement(v)}"
            }
        is JsonArray -> element.joinToString(prefix = "[", postfix = "]", separator = ",") { canonicalJsonElement(it) }
        else -> element.toString()
    }

private fun answerObject(bodyText: String?): JsonObject? =
    bodyText?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonObject

private fun JsonObject.string(key: String): String? = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content

