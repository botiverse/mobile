package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.AgentProviderLimitWindow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/*
 * Owner notices of a long delivery hold (`docs/contracts/agent-delivery-hold.md`,
 * `packages/shared/src/deliveryHoldNotice.ts`, botiverse/slock #17582):
 * system messages the server posts in a Computer owner's DM when its agents have not been able
 * to reply for over an hour (`held_long`) and once they can again (`recovered`).
 *
 * The stored message text is the English UTC record; `actionMetadata` carries the facts so each
 * client can render the notice in the reader's language, time zone, and 12h/24h clock.
 */

/** `actionMetadata.kind` of a delivery-hold owner notice (the stored spelling; never rename it). */
@RaftCoreInternalApi const val DELIVERY_HOLD_NOTICE_KIND: String = "delivery-hold-notice"

/** The metadata shape this reader knows. */
@RaftCoreInternalApi const val DELIVERY_HOLD_NOTICE_VERSION: Int = 1

private const val DeliveryHoldNoticeTypeHeldLong = "held_long"
private const val DeliveryHoldNoticeTypeRecovered = "recovered"
private const val DeliveryHoldNoticeMetadataKey = "deliveryHoldNotice.json"

/** An agent a notice names: its id and its handle ([name], shown as `@name`). */
@RaftCoreInternalApi data class DeliveryHoldNoticeAgentRef(
    val id: String,
    val name: String,
)

/** An agent a long-hold notice names, with its runtime id and optional model (null: runtime default). */
@RaftCoreInternalApi data class DeliveryHoldNoticeAgent(
    val id: String,
    val name: String,
    val runtime: String,
    val model: String? = null,
)

@RaftCoreInternalApi sealed interface DeliveryHoldNotice {
    val computerName: String

    data class HeldLong(
        override val computerName: String,
        val agents: List<DeliveryHoldNoticeAgent>,
        val reason: AgentDeliveryHoldReason,
        val credentialDetail: AgentCredentialHoldReason? = null,
        val providerLimitDetail: AgentProviderLimitHoldKind? = null,
        val window: AgentProviderLimitWindow? = null,
        val model: String? = null,
        val untilMs: Long? = null,
    ) : DeliveryHoldNotice

    data class Recovered(
        override val computerName: String,
        val agents: List<DeliveryHoldNoticeAgentRef>,
        val noticeAtMs: Long,
    ) : DeliveryHoldNotice
}

private fun JsonElement?.nonEmptyStringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonElement?.epochMsOrNull(): Long? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    primitive.longOrNull?.let { return it.takeIf { value -> value >= 0L } }
    val doubleValue = primitive.doubleOrNull ?: return null
    if (!doubleValue.isFinite() || doubleValue < 0.0) return null
    return doubleValue.toLong()
}

private fun JsonElement?.isExactVersionOne(): Boolean {
    val primitive = this as? JsonPrimitive ?: return false
    if (primitive.isString) return false
    val doubleValue = primitive.doubleOrNull ?: return false
    return doubleValue.isFinite() && doubleValue == DELIVERY_HOLD_NOTICE_VERSION.toDouble()
}

private fun readAgentRef(element: JsonElement): DeliveryHoldNoticeAgentRef? {
    val obj = element as? JsonObject ?: return null
    val id = obj["id"].nonEmptyStringOrNull() ?: return null
    val name = obj["name"].nonEmptyStringOrNull() ?: return null
    return DeliveryHoldNoticeAgentRef(id = id, name = name)
}

private fun readHeldAgent(element: JsonElement): DeliveryHoldNoticeAgent? {
    val ref = readAgentRef(element) ?: return null
    val obj = element as JsonObject
    val runtime = obj["runtime"].nonEmptyStringOrNull() ?: return null
    return DeliveryHoldNoticeAgent(
        id = ref.id,
        name = ref.name,
        runtime = runtime,
        model = obj["model"].nonEmptyStringOrNull(),
    )
}

private fun <T> readAgents(element: JsonElement?, read: (JsonElement) -> T?): List<T>? {
    val array = element as? JsonArray ?: return null
    val parsed = array.mapNotNull(read)
    return parsed.takeIf { it.isNotEmpty() }
}

/**
 * Shared `readDeliveryHoldNotice` (`packages/shared/src/deliveryHoldNotice.ts`, botiverse/slock #17582):
 * returns null for any other kind/version or a notice missing required fields so the UI falls back
 * to the stored English text. Unknown optional `detail`/`window` or over-long `model` are dropped.
 */
@RaftCoreInternalApi fun readDeliveryHoldNotice(actionMetadata: JsonElement?): DeliveryHoldNotice? {
    val metadata = actionMetadata as? JsonObject ?: return null
    if (metadata["kind"].nonEmptyStringOrNull() != DELIVERY_HOLD_NOTICE_KIND) return null
    if (!metadata["version"].isExactVersionOne()) return null
    val computerName = metadata["computerName"].nonEmptyStringOrNull() ?: return null
    val noticeType = metadata["notice"].nonEmptyStringOrNull() ?: return null
    if (noticeType == DeliveryHoldNoticeTypeRecovered) {
        val agents = readAgents(metadata["agents"], ::readAgentRef) ?: return null
        val noticeAtMs = metadata["noticeAtMs"].epochMsOrNull() ?: return null
        return DeliveryHoldNotice.Recovered(
            computerName = computerName,
            agents = agents,
            noticeAtMs = noticeAtMs,
        )
    }
    if (noticeType != DeliveryHoldNoticeTypeHeldLong) return null
    val reason = AgentDeliveryHoldReason.fromWireValue(metadata["reason"].nonEmptyStringOrNull()) ?: return null
    val agents = readAgents(metadata["agents"], ::readHeldAgent) ?: return null
    val rawDetail = metadata["detail"].nonEmptyStringOrNull()
    val isProviderLimit = reason == AgentDeliveryHoldReason.ProviderLimit
    val model =
        if (isProviderLimit) {
            metadata["model"].nonEmptyStringOrNull()?.trim()?.takeIf { it.length <= DeliveryHoldModelMaxLength }
        } else {
            null
        }
    return DeliveryHoldNotice.HeldLong(
        computerName = computerName,
        agents = agents,
        reason = reason,
        credentialDetail =
            if (reason == AgentDeliveryHoldReason.CredentialInvalid) {
                AgentCredentialHoldReason.fromWireValue(rawDetail)
            } else {
                null
            },
        providerLimitDetail =
            if (isProviderLimit) {
                AgentProviderLimitHoldKind.fromWireValue(rawDetail)
            } else {
                null
            },
        window = if (isProviderLimit) AgentProviderLimitWindow.fromWireValue(metadata["window"].nonEmptyStringOrNull()) else null,
        model = model,
        untilMs = if (isProviderLimit) metadata["untilMs"].epochMsOrNull() else null,
    )
}

/** Whether [key] is the projected delivery-hold notice metadata key (excluded from expanded system details). */
@RaftCoreInternalApi fun isDeliveryHoldNoticeMetadataKey(key: String): Boolean = key == DeliveryHoldNoticeMetadataKey

/** Encodes [this] as a canonical `actionMetadata` JSON string under [DeliveryHoldNoticeMetadataKey]. */
@RaftCoreInternalApi fun DeliveryHoldNotice.toMessageMetadata(): Map<String, String> {
    val payload =
        when (this) {
            is DeliveryHoldNotice.HeldLong ->
                JsonObject(
                    buildMap {
                        put("kind", JsonPrimitive(DELIVERY_HOLD_NOTICE_KIND))
                        put("version", JsonPrimitive(DELIVERY_HOLD_NOTICE_VERSION))
                        put("notice", JsonPrimitive(DeliveryHoldNoticeTypeHeldLong))
                        put("computerName", JsonPrimitive(computerName))
                        put(
                            "agents",
                            JsonArray(
                                agents.map { agent ->
                                    JsonObject(
                                        buildMap {
                                            put("id", JsonPrimitive(agent.id))
                                            put("name", JsonPrimitive(agent.name))
                                            put("runtime", JsonPrimitive(agent.runtime))
                                            agent.model?.let { put("model", JsonPrimitive(it)) }
                                        }
                                    )
                                }
                            )
                        )
                        put("reason", JsonPrimitive(reason.wireValue))
                        val detailWire =
                            when (reason) {
                                AgentDeliveryHoldReason.CredentialInvalid -> credentialDetail?.wireValue
                                AgentDeliveryHoldReason.ProviderLimit -> providerLimitDetail?.wireValue
                            }
                        detailWire?.let { put("detail", JsonPrimitive(it)) }
                        if (reason == AgentDeliveryHoldReason.ProviderLimit) {
                            window?.let { put("window", JsonPrimitive(it.wireValue)) }
                            model?.let { put("model", JsonPrimitive(it)) }
                            untilMs?.let { put("untilMs", JsonPrimitive(it)) }
                        }
                    }
                )
            is DeliveryHoldNotice.Recovered ->
                JsonObject(
                    buildMap {
                        put("kind", JsonPrimitive(DELIVERY_HOLD_NOTICE_KIND))
                        put("version", JsonPrimitive(DELIVERY_HOLD_NOTICE_VERSION))
                        put("notice", JsonPrimitive(DeliveryHoldNoticeTypeRecovered))
                        put("computerName", JsonPrimitive(computerName))
                        put(
                            "agents",
                            JsonArray(
                                agents.map { agent ->
                                    JsonObject(
                                        mapOf(
                                            "id" to JsonPrimitive(agent.id),
                                            "name" to JsonPrimitive(agent.name),
                                        )
                                    )
                                }
                            )
                        )
                        put("noticeAtMs", JsonPrimitive(noticeAtMs))
                    }
                )
        }
    return mapOf(DeliveryHoldNoticeMetadataKey to payload.toString())
}

/** Reads the projected [DeliveryHoldNotice] from a message's metadata map; null for any other message. */
@RaftCoreInternalApi fun deliveryHoldNoticeOf(metadata: Map<String, String>): DeliveryHoldNotice? {
    val raw = metadata[DeliveryHoldNoticeMetadataKey] ?: return null
    val parsed = runCatching { Json.parseToJsonElement(raw) }.getOrNull() ?: return null
    return readDeliveryHoldNotice(parsed)
}
