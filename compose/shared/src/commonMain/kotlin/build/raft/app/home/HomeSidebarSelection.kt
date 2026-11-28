package build.raft.app

/**
 * Pure sidebar multi-select state & reducers (mirrors web
 * `packages/web/src/features/sidebar/selection/sidebarSelection.ts` and
 * `sidebarSelectionEntries.ts`).
 */
internal data class HomeSidebarSelectionState(
    /** Server id where selection began; null means not selecting. */
    val serverId: String? = null,
    val keys: Set<String> = emptySet(),
    /** Last individually toggled row (range anchor). */
    val anchor: String? = null,
    /** Row that initiated selection. */
    val origin: String? = null,
) {
    val active: Boolean get() = serverId != null

    companion object {
        val Off = HomeSidebarSelectionState()
    }
}

internal enum class HomeSidebarSectionSelection {
    None,
    Some,
    All,
}

internal data class HomeSidebarSelectionSection(
    val rows: List<String>,
    val collapsed: Boolean,
)

internal fun HomeSidebarSelectionState.forServer(serverId: String?): HomeSidebarSelectionState =
    if (this.serverId != null && this.serverId == serverId) this else HomeSidebarSelectionState.Off

internal fun startHomeSidebarSelection(
    serverId: String,
    key: String? = null,
    origin: String? = key,
): HomeSidebarSelectionState =
    HomeSidebarSelectionState(
        serverId = serverId,
        keys = if (key == null) emptySet() else setOf(key),
        anchor = key,
        origin = origin,
    )

internal fun HomeSidebarSelectionState.toggleKey(key: String): HomeSidebarSelectionState {
    if (!active) return this
    val nextKeys = if (key in keys) keys - key else keys + key
    return copy(keys = nextKeys, anchor = key, origin = origin ?: key)
}

internal fun homeSidebarSelectionRun(order: List<String>, from: String?, to: String): List<String> {
    val end = order.indexOf(to)
    val start = if (from == null) -1 else order.indexOf(from)
    if (start < 0 || end < 0) return listOf(to)
    return order.subList(minOf(start, end), maxOf(start, end) + 1)
}

internal fun HomeSidebarSelectionState.extendTo(order: List<String>, key: String): HomeSidebarSelectionState {
    if (!active) return this
    val run = homeSidebarSelectionRun(order, anchor, key)
    return copy(keys = keys + run, anchor = key, origin = origin ?: key)
}

internal fun homeSidebarSectionSelection(
    selectedKeys: Set<String>,
    sectionKeys: List<String>,
): HomeSidebarSectionSelection {
    if (sectionKeys.isEmpty()) return HomeSidebarSectionSelection.None
    val ticked = sectionKeys.count { it in selectedKeys }
    return when (ticked) {
        0 -> HomeSidebarSectionSelection.None
        sectionKeys.size -> HomeSidebarSectionSelection.All
        else -> HomeSidebarSectionSelection.Some
    }
}

/**
 * Pressing a section header's tri-state checkbox: from `None` ticks every row in the section;
 * from `Some` or `All` clears every row in the section (raft-design bulk selection spec).
 */
internal fun HomeSidebarSelectionState.toggleSection(sectionKeys: List<String>): HomeSidebarSelectionState {
    if (!active || sectionKeys.isEmpty()) return this
    val nextKeys =
        if (homeSidebarSectionSelection(keys, sectionKeys) == HomeSidebarSectionSelection.None) {
            keys + sectionKeys
        } else {
            keys - sectionKeys.toSet()
        }
    return copy(keys = nextKeys)
}

internal fun homeSidebarVisibleRowOrder(sections: List<HomeSidebarSelectionSection>): List<String> =
    sections.flatMap { if (it.collapsed) emptyList() else it.rows }

internal fun orderedHomeSidebarSelection(
    selectedKeys: Set<String>,
    sections: List<HomeSidebarSelectionSection>,
): List<String> =
    sections.flatMap { section -> section.rows.filter { it in selectedKeys } }

/**
 * Web `canBulkLeaveChannel` (`sidebarSelectionEntries.ts:45-51`): only joined, non-archived,
 * non-external/joint public channels other than `#all` can be bulk-left.
 */
internal fun canBulkLeaveHomeChannel(item: RaftHomeConversationItem): Boolean =
    !item.isDirectMessageConversation() &&
        item.agentLounge == null &&
        item.homeChannelKind() == "channel" &&
        item.joined &&
        !item.archived &&
        !item.isHomeExternalSectionChannel() &&
        !item.name.equals("all", ignoreCase = true)
