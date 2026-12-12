package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A card press under a confirmation version the card has moved past (it was reopened, or
 * confirmed again after a conversation move, since this client drew it): 409 with shared
 * `ActionCardConfirmationVersionMismatchBody` (botiverse/slock #18929)
 *
 * ```
 * { error, code: "CONFIRMATION_VERSION_MISMATCH", errorCode: "CONFIRMATION_VERSION_MISMATCH", metadata? }
 * ```
 *
 * on every route that takes `expectedConfirmationVersion` (execute, mark-executed,
 * create-external-agent, a feedback card's send) or `actionCardConfirmationVersion` (the create
 * channel / create agent / add members dialogs). Nothing ran. `metadata`, when the caller may
 * see the card, is the card as served now: the client redraws it and asks the person to check it
 * and press again, never pressing for them. Without it the refusal stands alone: the client shows
 * the error and re-reads the message. `POST /api/product-feedback` names it in `code` only, so
 * both fields are read.
 */
@RaftCoreInternalApi const val ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_CODE: String = "CONFIRMATION_VERSION_MISMATCH"

@RaftCoreInternalApi const val ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_STATUS: Int = 409

private val actionCardVersionMismatchJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** Shared `ActionCardConfirmationVersionMismatchBody`. */
@Serializable
private data class ActionCardConfirmationVersionMismatchBodyDto(
    val error: String? = null,
    val code: String? = null,
    val errorCode: String? = null,
    val metadata: WireActionCardMetadata? = null,
)

/** A 409 `CONFIRMATION_VERSION_MISMATCH` as read: [card] is the card as served now, when the body carried it. */
@RaftCoreInternalApi data class ActionCardVersionMismatch(val card: ThreadActionCard?)

/** This response as a 409 `CONFIRMATION_VERSION_MISMATCH` ([ActionCardVersionMismatch]), else null. */
@RaftCoreInternalApi fun HomeNetworkResponse.actionCardVersionMismatchOrNull(): ActionCardVersionMismatch? {
    if (code != ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_STATUS) return null
    val payload = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText?.takeIf { it.isNotBlank() } ?: return null
    val body =
        runCatching {
            actionCardVersionMismatchJson.decodeFromString(ActionCardConfirmationVersionMismatchBodyDto.serializer(), payload)
        }.getOrNull() ?: return null
    val refusalCode = body.errorCode?.trim()?.takeIf { it.isNotEmpty() } ?: body.code?.trim()
    if (refusalCode != ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_CODE) return null
    return ActionCardVersionMismatch(card = body.metadata.toThreadActionCard())
}

/**
 * [response] read as a 409 `CONFIRMATION_VERSION_MISMATCH`: this error naming it in
 * [ScreenError.serverCode], with the card it carried in [ScreenError.currentActionCard]. Any
 * other response leaves the error as it is.
 */
@RaftCoreInternalApi fun ScreenError.withActionCardVersionMismatchOf(response: HomeNetworkResponse): ScreenError {
    val mismatch = response.actionCardVersionMismatchOrNull() ?: return this
    return copy(
        serverCode = ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_CODE,
        currentActionCard = mismatch.card,
        serverFields = serverFields + (ACTION_CARD_HTTP_STATUS_SERVER_FIELD to response.code.toString()),
    )
}

/** [withActionCardVersionMismatchOf] on an error result; any other result as it is. */
@RaftCoreInternalApi fun <T> DataResult<T>.withActionCardVersionMismatchOf(response: HomeNetworkResponse): DataResult<T> =
    if (this is DataResult.Error) DataResult.Error(error.withActionCardVersionMismatchOf(response)) else this

/** Whether a refusal is a 409 `CONFIRMATION_VERSION_MISMATCH` (with or without the card). */
@RaftCoreInternalApi fun ScreenError.isActionCardVersionMismatch(): Boolean =
    currentActionCard != null || serverCode?.trim() == ACTION_CARD_CONFIRMATION_VERSION_MISMATCH_CODE
