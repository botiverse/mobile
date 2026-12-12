package build.raft.app.thread

import build.raft.app.data.isOlderActionCardCopy
import build.raft.app.data.isTerminalState
import build.raft.app.data.messageMetadataHasActionCard

/**
 * [this] copy of a message with the action card [known] already holds when this copy's card is
 * older ([isOlderActionCardCopy], Hands 2d3ecca4): a refresh, catch-up or restored copy read
 * before an answer never takes an answered card back to open or drops its answers. Everything
 * else of this copy is kept; an action card message's metadata is its card.
 */
internal fun RaftThreadMessageItem.withKnownActionCardFrom(known: RaftThreadMessageItem?): RaftThreadMessageItem =
    when {
        known == null || known.id != id || known.metadata === metadata -> this
        isOlderActionCardCopy(held = known.metadata, incoming = metadata) -> copy(metadata = known.metadata)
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
