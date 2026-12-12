package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.network.RaftFailedRequestTraceIds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * An `agent:create_external` card (botiverse/slock #18640 contract, #18647 server, #18652 / #18809
 * web; #raft-architecture:#64): what the App sends from the native external agent dialog and how it
 * reads the answers.
 *
 * Confirm: `POST /api/actions/:messageId/create-external-agent` with
 * `{ expectedConfirmationVersion, name, description?, runBy, channelIds }`
 * (shared `createExternalAgentFromCardRequestSchema`, a strict object). The dialog only tightens the
 * card: `runBy: "proposer"` only when the card's is, the channels a subset of the card's, in its
 * order. 200 `{ messageId, metadata, agentId }` (the card executed, its `external-agent` result).
 * Refusals: `{ code, error }` (web `externalAgentConfirmRefusalText`), a capacity refusal with a
 * top-level `capacityLimit`, 403 `second_factor_step_up_required` (step-up `agent_credential_mint`),
 * and 409 `CARD_WITHDRAWN` / `CARD_CLOSED` with the ended card in `metadata`.
 *
 * Cancel login: `POST /api/actions/:messageId/external-agent-login/cancel`, no body. 200
 * `{ login: "cancelled", alreadyCancelled }`; 404 `handoff_not_found`; 409 `handoff_claimed` /
 * `handoff_expired` (web `externalAgentLoginCancelErrorText`).
 */

private val externalAgentCardJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** A served card leaves `confirmationVersion` out until a re-confirmation bumps it; the server stores the first as 1 (slock #18809). */
@RaftCoreInternalApi const val EXTERNAL_AGENT_CARD_INITIAL_CONFIRMATION_VERSION: Int = 1

/** The server's `StepUpAction` key for this card's confirm (slock `actionCardSecondFactor.ts`). */
@RaftCoreInternalApi const val EXTERNAL_AGENT_CARD_STEP_UP_ACTION: String = "agent_credential_mint"

/** Who runs the new agent (shared `AGENT_CREATE_EXTERNAL_RUN_BY`). */
@RaftCoreInternalApi enum class ExternalAgentRunBy(val wire: String) {
    /** The proposing agent runs and controls it and gets its login (the default). */
    Proposer("proposer"),

    /** A person signs it in on the machine that runs it. */
    Human("human");

    companion object {
        /** Absent or unknown: the contract's default, [Proposer]; `human` only when said. */
        fun fromWire(raw: String?): ExternalAgentRunBy = if (raw?.trim().equals(Human.wire, ignoreCase = true)) Human else Proposer
    }
}

/** The card's own choices, as the dialog opens with them (web `externalAgentCardDefaults`). */
@RaftCoreInternalApi data class ExternalAgentCardDefaults(
    val name: String,
    val description: String,
    val runBy: ExternalAgentRunBy,
    /** Lowercased, without repeats, in the card's order. */
    val channelIds: List<String>,
)

@RaftCoreInternalApi fun ThreadActionCard.externalAgentCardDefaults(): ExternalAgentCardDefaults =
    ExternalAgentCardDefaults(
        name = name.trim().removePrefix("@"),
        description = description.orEmpty(),
        runBy = ExternalAgentRunBy.fromWire(externalAgentRunBy),
        channelIds = externalAgentChannels.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct(),
    )

/** What the person chose in the dialog. */
@RaftCoreInternalApi data class ExternalAgentCardChoice(
    val name: String,
    val description: String,
    val runBy: ExternalAgentRunBy,
    /** The card channels still ticked (any case). */
    val channelIds: Set<String>,
)

/** The `expectedConfirmationVersion` a confirm of [this] sends: the card's, else 1 (never absent: slock #18809). */
@RaftCoreInternalApi val ThreadActionCard.externalAgentExpectedConfirmationVersion: Int
    get() = confirmationVersion ?: EXTERNAL_AGENT_CARD_INITIAL_CONFIRMATION_VERSION

/**
 * The confirm body (web `externalAgentConfirmBody`). Only ever tightens the card: `runBy: "proposer"`
 * only when the card's is and the person kept it; the kept channels in the card's order; an empty
 * description left out; the name trimmed, without a leading `@`.
 */
@RaftCoreInternalApi fun buildCreateExternalAgentFromCardBody(card: ThreadActionCard, choice: ExternalAgentCardChoice): String {
    val defaults = card.externalAgentCardDefaults()
    val description = choice.description.trim()
    val kept = choice.channelIds.map { it.trim().lowercase() }.toSet()
    val runBy =
        if (defaults.runBy == ExternalAgentRunBy.Proposer && choice.runBy == ExternalAgentRunBy.Proposer) ExternalAgentRunBy.Proposer else ExternalAgentRunBy.Human
    return buildJsonObject {
        put("expectedConfirmationVersion", card.externalAgentExpectedConfirmationVersion)
        put("name", choice.name.trim().removePrefix("@"))
        if (description.isNotEmpty()) put("description", description)
        put("runBy", runBy.wire)
        put("channelIds", buildJsonArray { defaults.channelIds.filter { it in kept }.forEach { add(JsonPrimitive(it)) } })
    }.toString()
}

/** The confirm's refusals a person can act on (web `CONFIRM_REFUSAL_TEXT`); any other shows the server's words. */
@RaftCoreInternalApi enum class ExternalAgentConfirmRefusal {
    FeatureDisabled,
    Widens,
    ProposerGone,
    NameTaken,
    NameConfusable,
    InvalidName,
    Forbidden,
    NoSeat,
}

/** What a confirm came to. A refusal the App does not name stays a [DataResult.Error] (step-up included). */
@RaftCoreInternalApi sealed interface CreateExternalAgentOutcome {
    /** 200: the card as the server now has it ([card], executed with its `external-agent` result) and the agent made. */
    data class Created(
        val card: ThreadActionCard?,
        val agentId: String?,
        val name: String,
        val runBy: ExternalAgentRunBy,
        val channelIds: List<String>,
        val loginClaimExpiresAt: String?,
    ) : CreateExternalAgentOutcome

    /** 409 `CARD_WITHDRAWN` / `CARD_CLOSED`: withdrawn or closed meanwhile; [card] is the ended card. */
    data class Ended(val card: ThreadActionCard?) : CreateExternalAgentOutcome

    /** A refusal in the person's words ([refusal]), with the server's own sentence and trace id. */
    data class Refused(val refusal: ExternalAgentConfirmRefusal, val serverMessage: String?, val traceId: String?) : CreateExternalAgentOutcome
}

/** Why a cancel failed (web `CANCEL_REFUSAL_TEXT`): [Failed] for anything else. */
@RaftCoreInternalApi enum class ExternalAgentLoginCancelRefusal { NotFound, Claimed, Expired, Failed }

@RaftCoreInternalApi sealed interface ExternalAgentLoginCancelOutcome {
    /** 200: cancelled now, or it already was ([alreadyCancelled]); the server pushes the card redrawn. */
    data class Cancelled(val alreadyCancelled: Boolean) : ExternalAgentLoginCancelOutcome

    data class Refused(val refusal: ExternalAgentLoginCancelRefusal, val serverMessage: String?, val traceId: String?) : ExternalAgentLoginCancelOutcome
}

private fun String?.externalAgentBodyObject(): JsonObject? =
    this?.takeIf { it.isNotBlank() }?.let { runCatching { externalAgentCardJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }

private fun JsonObject.externalAgentString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

private fun HomeNetworkResponse.externalAgentBody(): JsonObject? =
    errorBodyText.externalAgentBodyObject() ?: bodyText.externalAgentBodyObject()

/** The refusal's code: `code` (the route's `refuse`), else `errorCode` (`handleError`). */
private fun JsonObject.externalAgentRefusalCode(): String? = externalAgentString("code") ?: externalAgentString("errorCode")

private val CONFIRM_REFUSALS: Map<String, ExternalAgentConfirmRefusal> =
    mapOf(
        "FEATURE_DISABLED" to ExternalAgentConfirmRefusal.FeatureDisabled,
        "CONFIRM_WIDENS_CARD" to ExternalAgentConfirmRefusal.Widens,
        "PROPOSER_GONE" to ExternalAgentConfirmRefusal.ProposerGone,
        "agent_name_taken" to ExternalAgentConfirmRefusal.NameTaken,
        "NAME_TAKEN" to ExternalAgentConfirmRefusal.NameTaken,
        "NAME_CONFUSABLE" to ExternalAgentConfirmRefusal.NameConfusable,
        "handle_confusable" to ExternalAgentConfirmRefusal.NameConfusable,
        "agent_name_reserved_for_assistants" to ExternalAgentConfirmRefusal.InvalidName,
        "INVALID_NAME" to ExternalAgentConfirmRefusal.InvalidName,
        "FORBIDDEN" to ExternalAgentConfirmRefusal.Forbidden,
    )

/** A confirm refusal the person can act on (web `externalAgentConfirmRefusalText`): a capacity refusal first, then the code. */
@RaftCoreInternalApi fun parseExternalAgentConfirmRefusal(bodyText: String?): ExternalAgentConfirmRefusal? {
    val body = bodyText.externalAgentBodyObject() ?: return null
    val capacity = body["capacityLimit"]
    if (capacity != null && capacity !is JsonNull && (capacity as? JsonPrimitive)?.booleanOrNull != false) {
        return ExternalAgentConfirmRefusal.NoSeat
    }
    return body.externalAgentRefusalCode()?.let(CONFIRM_REFUSALS::get)
}

/** A cancel refusal (web `externalAgentLoginCancelErrorText`). */
@RaftCoreInternalApi fun parseExternalAgentLoginCancelRefusal(bodyText: String?): ExternalAgentLoginCancelRefusal =
    when (bodyText.externalAgentBodyObject()?.externalAgentRefusalCode()) {
        "handoff_not_found" -> ExternalAgentLoginCancelRefusal.NotFound
        "handoff_claimed" -> ExternalAgentLoginCancelRefusal.Claimed
        "handoff_expired" -> ExternalAgentLoginCancelRefusal.Expired
        else -> ExternalAgentLoginCancelRefusal.Failed
    }

private fun JsonElement?.externalAgentCardOrNull(): ThreadActionCard? =
    (this as? JsonObject)?.let { metadata ->
        runCatching { externalAgentCardJson.decodeFromJsonElement(WireActionCardMetadata.serializer(), metadata) }.getOrNull()
    }.toThreadActionCard()

/**
 * Reads the confirm's answer. 2xx: [CreateExternalAgentOutcome.Created] from the card it carries
 * (the agent's id, name, runBy, channels and claim deadline from its `external-agent` result, else
 * from what was sent). 409 `CARD_WITHDRAWN` / `CARD_CLOSED`: [CreateExternalAgentOutcome.Ended].
 * A refusal [parseExternalAgentConfirmRefusal] names: [CreateExternalAgentOutcome.Refused]. 401:
 * NoPermission. Anything else (403 `second_factor_step_up_required` included): an error with the
 * server's words, code, HTTP status, trace id and step-up challenge.
 */
@RaftCoreInternalApi fun HomeNetworkResponse.toCreateExternalAgentOutcome(sent: ExternalAgentCardChoice): DataResult<CreateExternalAgentOutcome> {
    val resolvedTraceId = this.traceId ?: RaftFailedRequestTraceIds.recent()
    if (isSuccessful) {
        val body = bodyText.externalAgentBodyObject()
            ?: return DataResult.Error(ScreenError(code = "action_create_external_agent_contract_mismatch", retryable = false, traceId = resolvedTraceId))
        val card = body["metadata"].externalAgentCardOrNull()
        val external = card?.takeIf { it.resultKind == "external-agent" }
        return DataResult.Content(
            CreateExternalAgentOutcome.Created(
                card = card,
                agentId = external?.resultId ?: body.externalAgentString("agentId"),
                name = external?.resultName ?: sent.name.trim().removePrefix("@"),
                runBy = external?.resultRunBy?.let(ExternalAgentRunBy::fromWire) ?: sent.runBy,
                channelIds = external?.resultChannelIds ?: sent.channelIds.toList(),
                loginClaimExpiresAt = external?.resultLoginClaimExpiresAt,
            )
        )
    }
    val body = externalAgentBody()
    val code = body?.externalAgentRefusalCode()
    val serverMessage = body?.externalAgentString("error")
    if (this.code == 409 && (code == "CARD_WITHDRAWN" || code == "CARD_CLOSED")) {
        return DataResult.Content(CreateExternalAgentOutcome.Ended(body["metadata"].externalAgentCardOrNull()))
    }
    parseExternalAgentConfirmRefusal(errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText)?.let { refusal ->
        return DataResult.Content(CreateExternalAgentOutcome.Refused(refusal, serverMessage, resolvedTraceId))
    }
    if (this.code == 401) {
        return DataResult.NoPermission(
            PermissionBlocker(code = "auth_required", requiredCapability = "auth_session", serverMessage = serverMessage, traceId = resolvedTraceId)
        )
    }
    return DataResult.Error(
        ScreenError(
            code = "action_create_external_agent_failed",
            retryable = this.code >= 500 || this.code <= 0,
            serverMessage = serverMessage,
            serverCode = code,
            serverFields = if (this.code > 0) mapOf(ACTION_CARD_HTTP_STATUS_SERVER_FIELD to this.code.toString()) else emptyMap(),
            secondFactorStepUp = secondFactorStepUpChallengeOrNull(),
            traceId = resolvedTraceId,
            // 409 CONFIRMATION_VERSION_MISMATCH: the card as it is now, to redraw from (slock #18929).
        ).withActionCardVersionMismatchOf(this)
    )
}

/** Reads the cancel's answer: 2xx cancelled (or already), else the refusal ([parseExternalAgentLoginCancelRefusal]). */
@RaftCoreInternalApi fun HomeNetworkResponse.toExternalAgentLoginCancelOutcome(): ExternalAgentLoginCancelOutcome {
    if (isSuccessful) {
        val already = (bodyText.externalAgentBodyObject()?.get("alreadyCancelled") as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
        return ExternalAgentLoginCancelOutcome.Cancelled(alreadyCancelled = already)
    }
    val raw = errorBodyText?.takeIf { it.isNotBlank() } ?: bodyText
    return ExternalAgentLoginCancelOutcome.Refused(
        refusal = parseExternalAgentLoginCancelRefusal(raw),
        serverMessage = raw.externalAgentBodyObject()?.externalAgentString("error"),
        traceId = this.traceId ?: RaftFailedRequestTraceIds.recent(),
    )
}

/** The two routes of an `agent:create_external` card, on the card's server. */
@RaftCoreInternalApi interface ExternalAgentCardApi {
    suspend fun createExternalAgent(messageId: String, card: ThreadActionCard, choice: ExternalAgentCardChoice): DataResult<CreateExternalAgentOutcome>

    suspend fun cancelExternalAgentLogin(messageId: String): ExternalAgentLoginCancelOutcome
}

@RaftCoreInternalApi class NetworkExternalAgentCardApi(
    private val networkClient: RaftNetworkClient,
) : ExternalAgentCardApi {
    override suspend fun createExternalAgent(
        messageId: String,
        card: ThreadActionCard,
        choice: ExternalAgentCardChoice,
    ): DataResult<CreateExternalAgentOutcome> =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "actions/${messageId.trim()}/create-external-agent",
            method = "POST",
            bodyText = buildCreateExternalAgentFromCardBody(card, choice),
        ).toCreateExternalAgentOutcome(choice)

    override suspend fun cancelExternalAgentLogin(messageId: String): ExternalAgentLoginCancelOutcome =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "actions/${messageId.trim()}/external-agent-login/cancel",
            method = "POST",
        ).toExternalAgentLoginCancelOutcome()
}
