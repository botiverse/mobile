package build.raft.app.thread

import build.raft.app.data.isOlderActionCardCopy
import build.raft.app.data.isTerminalState
import build.raft.app.data.messageMetadataHasActionCard

/**
 * [this] copy of a message with the action card [known] already holds when this copy's card is
 * older ([isOlderActionCardCopy], Hands 2d3ecca4): a refresh, catch-up or restored copy read
 * before an answer never takes an answered card back to open or drops its answers. Everything
 * else of this copy is kept, its metadata too: only the card's keys come from [known]
 * ([withHeldActionCardKeys]).
 */
internal fun RaftThreadMessageItem.withKnownActionCardFrom(known: RaftThreadMessageItem?): RaftThreadMessageItem =
    when {
        known == null || known.id != id || known.metadata === metadata -> this
        isOlderActionCardCopy(held = known.metadata, incoming = metadata) ->
            copy(metadata = metadata.withHeldActionCardKeys(known.metadata))
        else -> this
    }

/**
 * [withKnownActionCardFrom] by id over a list; returns this list itself when nothing changes
 * (only messages [known] holds an ended action card on are looked at).
 */
internal fun List<RaftThreadMessageItem>.withKnownActionCardsFrom(known: List<RaftThreadMessageItem>): List<RaftThreadMessageItem> {
    if (isEmpty()) return this
    val ended =
        known
            .filter { messageMetadataHasActionCard(it.metadata) && it.threadActionCard()?.isTerminalState == true }
            .associateBy { it.id }
    if (ended.isEmpty()) return this
    var changed = false
    val merged =
        map { message ->
            val next = message.withKnownActionCardFrom(ended[message.id])
            if (next !== message) changed = true
            next
        }
    return if (changed) merged else this
}

/**
 * This (newer) metadata with its `actionCard.*` keys swapped for [held]'s: as `withActionCard` does,
 * the incoming read keeps every other key it carries, and only the card stays the one held.
 */
internal fun Map<String, String>.withHeldActionCardKeys(held: Map<String, String>): Map<String, String> =
    filterKeys { !it.startsWith(ACTION_CARD_METADATA_PREFIX) } + held.filterKeys { it.startsWith(ACTION_CARD_METADATA_PREFIX) }

private const val ACTION_CARD_METADATA_PREFIX = "actionCard."
