package build.raft.app.thread

import build.raft.app.data.isOlderActionCardCopy
import build.raft.app.data.messageMetadataHasActionCard

/**
 * [this] copy of a message with the action card [known] already holds when this copy's card is
 * older ([isOlderActionCardCopy], Hands 2d3ecca4) or omits immutable action-definition keys
 * stripped by durable V2 storage ([withPreservedActionCardDefinitionKeys], Hands 4c92a239): a
 * refresh, catch-up or restored copy read before an answer never takes an answered card back to
 * open or drops its answers, and a V2 projection never drops `actionCard.questions` (which would
 * flip a single-choice `ButtonRow` question card into a bordered `SlimCard` and back).
 */
internal fun RaftThreadMessageItem.withKnownActionCardFrom(known: RaftThreadMessageItem?): RaftThreadMessageItem {
    if (isRetracted || known == null || known.id != id || known.metadata === metadata || !messageMetadataHasActionCard(known.metadata)) {
        return this
    }
    val nextMetadata =
        when {
            !messageMetadataHasActionCard(metadata) -> metadata
            isOlderActionCardCopy(held = known.metadata, incoming = metadata) ->
                metadata.withHeldActionCardKeys(known.metadata)
            else -> metadata.withPreservedActionCardDefinitionKeys(known.metadata)
        }
    return if (nextMetadata === metadata) this else copy(metadata = nextMetadata)
}

/**
 * [withKnownActionCardFrom] by id over a list; returns this list itself when nothing changes
 * (only messages [known] holds an action card on are looked at).
 */
internal fun List<RaftThreadMessageItem>.withKnownActionCardsFrom(known: List<RaftThreadMessageItem>): List<RaftThreadMessageItem> {
    if (isEmpty()) return this
    val knownCards =
        known
            .filter { messageMetadataHasActionCard(it.metadata) }
            .associateBy { it.id }
    if (knownCards.isEmpty()) return this
    var changed = false
    val merged =
        map { message ->
            val next = message.withKnownActionCardFrom(knownCards[message.id])
            if (next !== message) changed = true
            next
        }
    return if (changed) merged else this
}

/**
 * Merges incoming message metadata with [held] under the action-card monotonicity and immutable
 * definition-key preservation rules (Hands 2d3ecca4, Hands 4c92a239).
 */
internal fun Map<String, String>.mergedWithHeldActionCardFrom(held: Map<String, String>): Map<String, String> =
    when {
        this === held || held.isEmpty() || !messageMetadataHasActionCard(held) -> this
        !messageMetadataHasActionCard(this) -> withHeldActionCardKeys(held)
        isOlderActionCardCopy(held = held, incoming = this) -> withHeldActionCardKeys(held)
        else -> withPreservedActionCardDefinitionKeys(held)
    }

/**
 * Preserves immutable action-definition keys (`actionCard.questions`, `actionCard.questionHasPages`,
 * etc.) from [held] when both copies represent an action card of the same `actionCard.type` and
 * this incoming copy omits them (for example, projections from `CanonicalActionCardActionV2` or
 * client-rebuilt executed cards).
 */
internal fun Map<String, String>.withPreservedActionCardDefinitionKeys(held: Map<String, String>): Map<String, String> {
    if (this === held || held.isEmpty()) return this
    if (!messageMetadataHasActionCard(held) || !messageMetadataHasActionCard(this)) return this
    val heldType = held[ACTION_CARD_TYPE_KEY]?.trim().orEmpty()
    val incomingType = this[ACTION_CARD_TYPE_KEY]?.trim().orEmpty()
    if (heldType.isEmpty() || !heldType.equals(incomingType, ignoreCase = true)) return this
    var preserved: LinkedHashMap<String, String>? = null
    for (key in ImmutableActionCardDefinitionMetadataKeys) {
        if (this[key].isNullOrBlank()) {
            val heldValue = held[key]
            if (!heldValue.isNullOrBlank()) {
                val target = preserved ?: LinkedHashMap<String, String>(4).also { preserved = it }
                target[key] = heldValue
            }
        }
    }
    val additions = preserved ?: return this
    return this + additions
}

/**
 * This (newer) metadata with its `actionCard.*` keys swapped for [held]'s: as `withActionCard` does,
 * the incoming read keeps every other key it carries, and only the card stays the one held.
 */
internal fun Map<String, String>.withHeldActionCardKeys(held: Map<String, String>): Map<String, String> =
    filterKeys { !it.startsWith(ACTION_CARD_METADATA_PREFIX) } + held.filterKeys { it.startsWith(ACTION_CARD_METADATA_PREFIX) }

private const val ACTION_CARD_METADATA_PREFIX = "actionCard."
private const val ACTION_CARD_TYPE_KEY = "actionCard.type"

private val ImmutableActionCardDefinitionMetadataKeys =
    setOf(
        "actionCard.questions",
        "actionCard.questionHasPages",
        "actionCard.questionAsksAnyone",
        "actionCard.questionAddresseeUserId",
        "actionCard.questionAddresseeHandle",
        "actionCard.questionExpiresInMinutes",
        "actionCard.suggestedRuntime",
        "actionCard.suggestedModel",
        "actionCard.suggestedEffort",
        "actionCard.suggestedEnvVars",
        "actionCard.hosting",
        "actionCard.model",
        "actionCard.mcpServerId",
        "actionCard.clientNameSha256",
        "actionCard.installScopes",
        "actionCard.installGroups",
        "actionCard.installTextRevisionId",
        "actionCard.installText",
        "actionCard.targetAgent",
        "actionCard.metadataItems",
        "actionCard.seatsAddCount",
        "actionCard.seatsAddPurpose",
        "actionCard.externalInviteAddresses",
        "actionCard.externalAgentRunBy",
        "actionCard.externalAgentChannels",
    )
