package build.raft.app.thread

import build.raft.app.data.ForwardMessageTarget

/**
 * The destination types the forward / share picker's filter offers (Jasper's design, option A,
 * chosen 2026-12-02; web `forwardKinds.ts`, slock #17925): one "Destinations" filter button under
 * the search field. In the menu's order.
 */
enum class RaftForwardDestinationType {
    /** A DM: with a person or with an agent (an agent's private DM row counts here too). */
    DirectMessage,

    /** A channel: public, private, joint; joined or not. */
    Channel,

    /** A reply thread or a task discussion. */
    ThreadOrTask,

    /** An agent's Lounge; offered only while the Lounge is available to the viewer. */
    Lounge,
}

/** The type a picker row is filtered as; every visual kind has exactly one. */
internal fun RaftForwardTargetVisualKind.forwardDestinationType(): RaftForwardDestinationType =
    when (this) {
        RaftForwardTargetVisualKind.DirectMessage -> RaftForwardDestinationType.DirectMessage
        RaftForwardTargetVisualKind.PublicChannel,
        RaftForwardTargetVisualKind.PrivateChannel,
        RaftForwardTargetVisualKind.JointChannel -> RaftForwardDestinationType.Channel
        RaftForwardTargetVisualKind.Thread,
        RaftForwardTargetVisualKind.Task -> RaftForwardDestinationType.ThreadOrTask
        RaftForwardTargetVisualKind.AgentLounge -> RaftForwardDestinationType.Lounge
    }

/**
 * A forward target's type, from its [ForwardMessageTarget.kind] (and the Lounge side the repository
 * sets): Lounge rows are Lounges, every DM kind (human or agent, open or a new one) is a DM.
 */
internal fun ForwardMessageTarget.forwardDestinationType(): RaftForwardDestinationType =
    forwardTargetVisualKind().forwardDestinationType()

internal fun <T> RaftForwardTargetPickerItem<T>.forwardDestinationType(): RaftForwardDestinationType =
    visualKind.forwardDestinationType()

/** The menu's type rows: the Lounge only while it is available to the viewer. */
internal fun forwardDestinationFilterOptions(loungeAvailable: Boolean): List<RaftForwardDestinationType> =
    RaftForwardDestinationType.entries.filter { loungeAvailable || it != RaftForwardDestinationType.Lounge }

/**
 * The picker's type filter for one picker session. Empty: every row shows.
 * It only decides which rows show; what is ticked stays ticked (the selection lives elsewhere).
 */
data class RaftForwardDestinationFilter(
    val types: Set<RaftForwardDestinationType> = emptySet(),
) {
    /** The types in force: the Lounge drops out when it is not offered. */
    fun effectiveTypes(loungeAvailable: Boolean): Set<RaftForwardDestinationType> =
        if (loungeAvailable) types else types - RaftForwardDestinationType.Lounge

    fun isActive(loungeAvailable: Boolean): Boolean = effectiveTypes(loungeAvailable).isNotEmpty()

    fun toggle(type: RaftForwardDestinationType): RaftForwardDestinationFilter =
        copy(types = if (type in types) types - type else types + type)

    fun cleared(): RaftForwardDestinationFilter = RaftForwardDestinationFilter()

    fun matches(type: RaftForwardDestinationType, loungeAvailable: Boolean): Boolean {
        val effective = effectiveTypes(loungeAvailable)
        return effective.isEmpty() || type in effective
    }

    /** The chosen types in the menu's order. */
    fun orderedTypes(loungeAvailable: Boolean): List<RaftForwardDestinationType> {
        val effective = effectiveTypes(loungeAvailable)
        return forwardDestinationFilterOptions(loungeAvailable).filter { it in effective }
    }
}

/**
 * The filter applied to the rows a load or a search returned (search first, then the type filter).
 * Only the shown rows change: the selection, its count and the paging state are kept as they are.
 */
internal fun <T> RaftForwardTargetPickerUiState<T>.filteredByDestination(
    filter: RaftForwardDestinationFilter,
    loungeAvailable: Boolean,
): RaftForwardTargetPickerUiState<T> {
    if (!filter.isActive(loungeAvailable)) return this
    return copy(
        items = items.filter { filter.matches(it.forwardDestinationType(), loungeAvailable) },
        conversationItems = conversationItems.filter { filter.matches(it.forwardDestinationType(), loungeAvailable) },
    )
}

/**
 * What the filter button says (web `ForwardKindFilter`, slock #17925; the Tasks filters' rule):
 * nothing chosen, the filter's name ("Destinations"); one, that type's name; more, the filter's
 * name and how many ("Destinations 2").
 */
sealed interface RaftForwardDestinationFilterLabel {
    data object All : RaftForwardDestinationFilterLabel

    data class One(val type: RaftForwardDestinationType) : RaftForwardDestinationFilterLabel

    data class Count(val count: Int) : RaftForwardDestinationFilterLabel
}

internal fun RaftForwardDestinationFilter.label(loungeAvailable: Boolean): RaftForwardDestinationFilterLabel {
    val chosen = orderedTypes(loungeAvailable)
    return when (chosen.size) {
        0 -> RaftForwardDestinationFilterLabel.All
        1 -> RaftForwardDestinationFilterLabel.One(chosen.single())
        else -> RaftForwardDestinationFilterLabel.Count(chosen.size)
    }
}

/**
 * The filter hides every row the load returned while more pages are there: the picker asks for the
 * next page itself (no row is left to scroll to) instead of saying nothing matches.
 */
internal fun <T> RaftForwardTargetPickerUiState<T>.forwardFilterNeedsNextPage(filtered: RaftForwardTargetPickerUiState<T>): Boolean =
    filtered.items.isEmpty() && filtered.visibleConversationItems.isEmpty() &&
        items.isNotEmpty() && canLoadMore && interactive && !appending &&
        loadState == RaftForwardPickerLoadState.Loaded
