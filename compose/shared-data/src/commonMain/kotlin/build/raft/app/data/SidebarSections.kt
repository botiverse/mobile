package build.raft.app.data

import kotlin.random.Random

/**
 * task #512: pure helpers for sidebar custom sections, ported from web
 * `packages/web/src/store/sidebarSections.ts`. These operate on the sidebar-order
 * snapshot models so the parser, the store, and the UI share one normalization
 * and placement semantics.
 */

/** System section ids, in web's canonical order. */
val SIDEBAR_SYSTEM_SECTION_IDS: List<String> =
    listOf("system:pinned", "system:joint", "system:channels", "system:dms")

const val SIDEBAR_SECTION_ITEM_KIND_CHANNEL = "channel"
const val SIDEBAR_SECTION_ITEM_KIND_AGENT = "agent"

val SIDEBAR_SECTION_SORT_MODES: Set<String> = setOf("manual", "recent", "az")

/**
 * Keep only well-formed custom sections (non-blank id/name, known sort mode),
 * deduplicated by id (first wins). Mirrors web `normalizeSidebarCustomSections`.
 */
fun normalizeSidebarCustomSections(
    sections: List<SettingsServerSidebarCustomSection>
): List<SettingsServerSidebarCustomSection> =
    sections
        .filter { section ->
            section.id.isNotBlank() &&
                section.name.isNotBlank() &&
                section.sortMode in SIDEBAR_SECTION_SORT_MODES
        }
        .distinctBy { it.id }

/**
 * Keep only well-formed placements (known kind, non-blank ids, sane position),
 * deduplicated by `kind:id` (first wins, matching server canonicalization).
 * Mirrors web `normalizeSidebarSectionPlacements`.
 */
fun normalizeSidebarSectionPlacements(
    placements: List<SettingsServerSidebarSectionPlacement>
): List<SettingsServerSidebarSectionPlacement> =
    placements
        .filter { placement ->
            (placement.kind == SIDEBAR_SECTION_ITEM_KIND_CHANNEL ||
                placement.kind == SIDEBAR_SECTION_ITEM_KIND_AGENT) &&
                placement.id.isNotBlank() &&
                placement.sectionId.isNotBlank() &&
                placement.position >= 0
        }
        .distinctBy { sidebarSectionItemKey(it.kind, it.id) }

/**
 * Dedupe [order] to known section ids (system + custom), then append any
 * section missing from the input: system sections first, then custom sections
 * in their declaration order. Mirrors web `normalizeSidebarSectionOrder`.
 */
fun normalizeSidebarSectionOrder(
    order: List<String>,
    sections: List<SettingsServerSidebarCustomSection>
): List<String> {
    val customIds = sections.map { it.id }
    val allowedIds = (SIDEBAR_SYSTEM_SECTION_IDS + customIds).toSet()
    val orderedIds = ArrayList<String>(allowedIds.size)
    val seen = HashSet<String>(allowedIds.size)
    for (id in order + SIDEBAR_SYSTEM_SECTION_IDS + customIds) {
        if (id !in allowedIds || !seen.add(id)) continue
        orderedIds.add(id)
    }
    return orderedIds
}

/** Move [activeId] to [overId]'s index. Mirrors web `reorderSidebarSectionOrder`. */
fun reorderSidebarSectionOrder(order: List<String>, activeId: String, overId: String): List<String> {
    val oldIndex = order.indexOf(activeId)
    val newIndex = order.indexOf(overId)
    if (oldIndex == -1 || newIndex == -1 || oldIndex == newIndex) return order
    val next = order.toMutableList()
    val active = next.removeAt(oldIndex)
    next.add(newIndex, active)
    return next
}

fun sidebarSectionItemKey(kind: String, id: String): String = "$kind:$id"

/**
 * The placement key of a sidebar conversation. Web keys agent-peer DMs by
 * their agent member id (kind "agent") and everything else — channels, joint
 * channels, human DMs — by channel id (kind "channel"); see Sidebar.tsx
 * `resolveMovableItemFromDragId` / `contextMovableItem`. Store writes and UI
 * resolution must derive the same key for the same conversation.
 */
fun sidebarSectionPlacementKindId(
    peerType: String?,
    presenceMemberId: String?,
    conversationId: String
): Pair<String, String> =
    if (peerType.equals(SIDEBAR_SECTION_ITEM_KIND_AGENT, ignoreCase = true) && !presenceMemberId.isNullOrBlank()) {
        SIDEBAR_SECTION_ITEM_KIND_AGENT to presenceMemberId
    } else {
        SIDEBAR_SECTION_ITEM_KIND_CHANNEL to conversationId
    }

/**
 * Find the custom section id currently placing [conversationId], preferring
 * its canonical placement key (`agent:<memberId>` for an agent DM, else
 * `channel:<conversationId>`), then falling back to a legacy
 * `channel:<conversationId>` entry for an agent DM when no canonical `agent:`
 * placement exists. When [validSectionIds] is provided, placements targeting a
 * live custom section take priority over orphaned ones (which are still
 * returned if no live placement matches, so "Home" can clear them).
 */
fun resolveSidebarPlacementSectionId(
    placements: List<SettingsServerSidebarSectionPlacement>,
    peerType: String?,
    presenceMemberId: String?,
    conversationId: String,
    validSectionIds: Set<String>? = null
): String? {
    val (canonicalKind, canonicalId) =
        sidebarSectionPlacementKindId(
            peerType = peerType,
            presenceMemberId = presenceMemberId,
            conversationId = conversationId
        )
    fun firstMatch(kind: String, id: String, onlyValid: Boolean): String? =
        placements.firstOrNull { placement ->
            placement.kind == kind &&
                placement.id == id &&
                (!onlyValid || validSectionIds == null || placement.sectionId in validSectionIds)
        }?.sectionId

    if (validSectionIds != null) {
        firstMatch(canonicalKind, canonicalId, onlyValid = true)?.let { return it }
        if (canonicalKind == SIDEBAR_SECTION_ITEM_KIND_AGENT) {
            firstMatch(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, conversationId, onlyValid = true)?.let { return it }
        }
    }
    firstMatch(canonicalKind, canonicalId, onlyValid = false)?.let { return it }
    if (canonicalKind == SIDEBAR_SECTION_ITEM_KIND_AGENT) {
        return firstMatch(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, conversationId, onlyValid = false)
    }
    return null
}

/**
 * New custom-section id. Web uses `crypto.randomUUID()`; commonMain has no
 * java.util.UUID, so this produces the same version-4 UUID shape (the server
 * accepts any non-"system:" id up to 80 chars).
 */
fun newSidebarSectionId(randomLong: () -> Long = { Random.nextLong() }): String {
    val high = randomLong().toULong()
    val low = randomLong().toULong()
    val timeLow = (high shr 32).toString(16).padStart(8, '0')
    val timeMid = (high shr 16 and 0xffffuL).toString(16).padStart(4, '0')
    val timeHigh = ((high and 0x0fffuL) or 0x4000uL).toString(16).padStart(4, '0')
    val clock = ((low shr 48 and 0x3fffuL) or 0x8000uL).toString(16).padStart(4, '0')
    val node = (low and 0xffffffffffffuL).toString(16).padStart(12, '0')
    return "$timeLow-$timeMid-$timeHigh-$clock-$node"
}

/** Append the item to the end of [sectionId]. Mirrors web `moveSidebarItemToCustomSection`. */
fun moveSidebarItemToCustomSection(
    placements: List<SettingsServerSidebarSectionPlacement>,
    kind: String,
    id: String,
    sectionId: String
): List<SettingsServerSidebarSectionPlacement> =
    moveSidebarItemToCustomSectionAtPosition(placements, kind, id, sectionId, Int.MAX_VALUE)

/**
 * Move the item into [sectionId] at [requestedPosition] (clamped), reindexing
 * the destination section's positions to 0..n-1. Mirrors web
 * `moveSidebarItemToCustomSectionAtPosition`.
 */
fun moveSidebarItemToCustomSectionAtPosition(
    placements: List<SettingsServerSidebarSectionPlacement>,
    kind: String,
    id: String,
    sectionId: String,
    requestedPosition: Int
): List<SettingsServerSidebarSectionPlacement> {
    val itemKey = sidebarSectionItemKey(kind, id)
    val withoutItem = placements.filter { sidebarSectionItemKey(it.kind, it.id) != itemKey }
    val destination =
        withoutItem
            .filter { it.sectionId == sectionId }
            .sortedBy { it.position }
            .toMutableList()
    val position = requestedPosition.coerceIn(0, destination.size)
    destination.add(position, SettingsServerSidebarSectionPlacement(kind = kind, id = id, sectionId = sectionId, position = position))
    val reindexedDestination = destination.mapIndexed { index, placement -> placement.copy(position = index) }
    return withoutItem.filter { it.sectionId != sectionId } + reindexedDestination
}

/** Remove the item's placement, if any. Mirrors web `removeSidebarItemPlacement`. */
fun removeSidebarItemPlacement(
    placements: List<SettingsServerSidebarSectionPlacement>,
    kind: String,
    id: String
): List<SettingsServerSidebarSectionPlacement> {
    val itemKey = sidebarSectionItemKey(kind, id)
    if (placements.none { sidebarSectionItemKey(it.kind, it.id) == itemKey }) return placements
    return placements.filter { sidebarSectionItemKey(it.kind, it.id) != itemKey }
}

/**
 * The section order after adding new custom section [sectionId]: inserted
 * before [insertBeforeSectionId] when that id is in the (normalized) order,
 * appended otherwise. Mirrors web Sidebar.tsx `createCustomSection`.
 */
fun insertSidebarSectionIntoOrder(
    order: List<String>,
    customSections: List<SettingsServerSidebarCustomSection>,
    sectionId: String,
    insertBeforeSectionId: String?
): List<String> {
    val normalized = normalizeSidebarSectionOrder(order, customSections).filter { it != sectionId }
    val insertAt = insertBeforeSectionId?.let { normalized.indexOf(it) } ?: -1
    return if (insertAt >= 0) {
        normalized.subList(0, insertAt) + sectionId + normalized.subList(insertAt, normalized.size)
    } else {
        normalized + sectionId
    }
}

/** Target of a bulk sidebar move (web `SidebarBulkMoveTarget`, `sidebarSections.ts`). */
sealed interface SidebarBulkMoveTarget {
    data object Home : SidebarBulkMoveTarget
    data object Pinned : SidebarBulkMoveTarget
    data class Custom(val sectionId: String) : SidebarBulkMoveTarget
}

data class SidebarBulkMoveItem(
    val kind: String,
    val id: String,
)

/** One selected sidebar row offered to [sidebarBulkMoveUpdate]. */
data class SidebarBulkMoveEntry(
    val key: String,
    /** Placement identity (`channel:<id>` or `agent:<id>`); null for rows that cannot join a custom section (e.g. standalone Lounge). */
    val item: SidebarBulkMoveItem?,
    /** Pinned-list identity (`SettingsServerSidebarPinnedItem`); null if the row cannot be pinned. */
    val ref: SettingsServerSidebarPinnedItem?,
    /** Legacy/alternate pinned ref to clear when this entry moves. */
    val staleRef: SettingsServerSidebarPinnedItem? = null,
    /** Legacy/alternate placement item to clear when this entry moves (e.g. `channel:<dmId>` for an `agent:<memberId>` DM). */
    val staleItem: SidebarBulkMoveItem? = null,
)

/**
 * Resolves the canonical typed pinned list, falling back to legacy `pinnedChannelIds` /
 * `pinnedAgentIds` / `pinnedOrder` identically to `SettingsServerSidebarOrderSnapshot.typedPinnedOrLegacy()`.
 */
fun resolveCanonicalSidebarPinnedItems(
    pinned: List<SettingsServerSidebarPinnedItem>,
    pinnedChannelIds: List<String>,
    pinnedAgentIds: List<String>,
    pinnedOrder: List<String>,
): List<SettingsServerSidebarPinnedItem> {
    if (pinned.isNotEmpty()) return pinned
    val orderedIds =
        (pinnedOrder + pinnedChannelIds + pinnedAgentIds)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    return orderedIds.mapNotNull { id ->
        when {
            id in pinnedAgentIds -> SettingsServerSidebarPinnedItem(kind = "agent", id = id)
            id in pinnedChannelIds -> SettingsServerSidebarPinnedItem(kind = "channel", id = id)
            else -> null
        }
    }
}

data class SidebarBulkMoveUndoPlacement(
    val sectionId: String,
    val position: Int,
)

data class SidebarBulkMoveUndoEntry(
    val item: SidebarBulkMoveItem?,
    val ref: SettingsServerSidebarPinnedItem?,
    val placement: SidebarBulkMoveUndoPlacement?,
    val pinnedIndex: Int?,
)

data class SidebarBulkMoveState(
    val sectionPlacements: List<SettingsServerSidebarSectionPlacement>,
    val pinned: List<SettingsServerSidebarPinnedItem>,
)

data class SidebarBulkMoveResult(
    val next: SidebarBulkMoveState,
    val placementsChanged: Boolean,
    val pinnedChanged: Boolean,
    val moved: List<String>,
    val skipped: List<String>,
    val undo: List<SidebarBulkMoveUndoEntry>,
)

private fun sidebarPinnedRefKey(ref: SettingsServerSidebarPinnedItem): String =
    "${ref.kind}:${ref.id}"

private fun hasSidebarPinnedRef(
    pinned: List<SettingsServerSidebarPinnedItem>,
    ref: SettingsServerSidebarPinnedItem,
): Boolean {
    val key = sidebarPinnedRefKey(ref)
    return pinned.any { sidebarPinnedRefKey(it) == key }
}

private fun removeSidebarPinnedRef(
    pinned: List<SettingsServerSidebarPinnedItem>,
    ref: SettingsServerSidebarPinnedItem,
): List<SettingsServerSidebarPinnedItem> {
    val key = sidebarPinnedRefKey(ref)
    return if (pinned.any { sidebarPinnedRefKey(it) == key }) {
        pinned.filterNot { sidebarPinnedRefKey(it) == key }
    } else {
        pinned
    }
}

private fun upsertSidebarPinnedRef(
    pinned: List<SettingsServerSidebarPinnedItem>,
    ref: SettingsServerSidebarPinnedItem,
): List<SettingsServerSidebarPinnedItem> =
    if (hasSidebarPinnedRef(pinned, ref)) pinned else pinned + ref

/**
 * Pure bulk move across custom sections / Pinned / Home (mirrors web `sidebarBulkMoveUpdate` in
 * `packages/web/src/store/sidebarSections.ts:272-339`). Entries already at [target] are left alone
 * (neither moved nor skipped); entries [target] cannot hold are counted in [SidebarBulkMoveResult.skipped].
 */
fun sidebarBulkMoveUpdate(
    state: SidebarBulkMoveState,
    entries: List<SidebarBulkMoveEntry>,
    target: SidebarBulkMoveTarget,
): SidebarBulkMoveResult {
    var placements = state.sectionPlacements
    var pinned = state.pinned
    val moved = mutableListOf<String>()
    val skipped = mutableListOf<String>()
    val undo = mutableListOf<SidebarBulkMoveUndoEntry>()

    for (entry in entries) {
        val item = entry.item
        val ref = entry.ref
        val itemKey = item?.let { sidebarSectionItemKey(it.kind, it.id) }
        val staleItemKey = entry.staleItem?.let { sidebarSectionItemKey(it.kind, it.id) }
        val placement =
            if (itemKey == null) {
                null
            } else {
                state.sectionPlacements.firstOrNull { candidate ->
                    val k = sidebarSectionItemKey(candidate.kind, candidate.id)
                    k == itemKey || (staleItemKey != null && k == staleItemKey)
                }
            }
        val pinnedIndex =
            if (ref == null) {
                -1
            } else {
                val refKey = sidebarPinnedRefKey(ref)
                state.pinned.indexOfFirst { sidebarPinnedRefKey(it) == refKey }
            }
        val isPinned = pinnedIndex >= 0

        val unsupported =
            when (target) {
                is SidebarBulkMoveTarget.Custom -> item == null
                SidebarBulkMoveTarget.Pinned -> ref == null
                SidebarBulkMoveTarget.Home -> false
            }
        if (unsupported) {
            skipped += entry.key
            continue
        }

        var changed = false
        when (target) {
            is SidebarBulkMoveTarget.Custom -> {
                if (item != null && (isPinned || placement?.sectionId != target.sectionId)) {
                    placements = moveSidebarItemToCustomSection(placements, item.kind, item.id, target.sectionId)
                    if (ref != null && isPinned) pinned = removeSidebarPinnedRef(pinned, ref)
                    changed = true
                }
            }
            SidebarBulkMoveTarget.Pinned -> {
                if (ref != null && !isPinned) {
                    pinned = upsertSidebarPinnedRef(pinned, ref)
                    if (item != null) placements = removeSidebarItemPlacement(placements, item.kind, item.id)
                    changed = true
                }
            }
            SidebarBulkMoveTarget.Home -> {
                if (isPinned || placement != null) {
                    if (item != null) placements = removeSidebarItemPlacement(placements, item.kind, item.id)
                    if (ref != null && isPinned) pinned = removeSidebarPinnedRef(pinned, ref)
                    changed = true
                }
            }
        }
        if (!changed) continue
        if (entry.staleItem != null) {
            placements = removeSidebarItemPlacement(placements, entry.staleItem.kind, entry.staleItem.id)
        }
        if (entry.staleRef != null && hasSidebarPinnedRef(pinned, entry.staleRef)) {
            pinned = removeSidebarPinnedRef(pinned, entry.staleRef)
        }
        moved += entry.key
        undo +=
            SidebarBulkMoveUndoEntry(
                item = item,
                ref = ref,
                placement =
                    placement?.let { existing ->
                        SidebarBulkMoveUndoPlacement(
                            sectionId = existing.sectionId,
                            position =
                                state.sectionPlacements.count { candidate ->
                                    candidate.sectionId == existing.sectionId && candidate.position < existing.position
                                },
                        )
                    },
                pinnedIndex = if (isPinned) pinnedIndex else null,
            )
    }

    return SidebarBulkMoveResult(
        next = SidebarBulkMoveState(sectionPlacements = placements, pinned = pinned),
        placementsChanged = placements != state.sectionPlacements,
        pinnedChanged = pinned != state.pinned,
        moved = moved,
        skipped = skipped,
        undo = undo,
    )
}

/**
 * Restores every moved item to its prior section rank and pinned index on top of the current
 * sidebar state (mirrors web `sidebarBulkMoveUndoUpdate` in `sidebarSections.ts:348-370`).
 */
fun sidebarBulkMoveUndoUpdate(
    state: SidebarBulkMoveState,
    undo: List<SidebarBulkMoveUndoEntry>,
): SidebarBulkMoveState {
    var placements = state.sectionPlacements
    var pinned = state.pinned

    for (entry in undo) {
        if (entry.item != null && entry.placement == null) {
            placements = removeSidebarItemPlacement(placements, entry.item.kind, entry.item.id)
        }
        if (entry.ref != null && entry.pinnedIndex == null && hasSidebarPinnedRef(pinned, entry.ref)) {
            pinned = removeSidebarPinnedRef(pinned, entry.ref)
        }
    }

    val placed =
        undo
            .mapNotNull { entry ->
                val item = entry.item ?: return@mapNotNull null
                val placement = entry.placement ?: return@mapNotNull null
                item to placement
            }
            .sortedBy { it.second.position }
    for ((item, placement) in placed) {
        placements =
            moveSidebarItemToCustomSectionAtPosition(
                placements = placements,
                kind = item.kind,
                id = item.id,
                sectionId = placement.sectionId,
                requestedPosition = placement.position,
            )
    }

    val repinned =
        undo
            .mapNotNull { entry ->
                val ref = entry.ref ?: return@mapNotNull null
                val index = entry.pinnedIndex ?: return@mapNotNull null
                ref to index
            }
            .sortedBy { it.second }
    for ((ref, index) in repinned) {
        val without = removeSidebarPinnedRef(pinned, ref).toMutableList()
        val insertAt = index.coerceIn(0, without.size)
        without.add(insertAt, ref)
        pinned = without
    }

    return SidebarBulkMoveState(sectionPlacements = placements, pinned = pinned)
}

/**
 * The sidebar-order placement/pinned write that puts a newly created channel where Create
 * channel's "Place in sidebar" chose (web `newChannelSidebarPlacementUpdate`, slock#18661),
 * or null when it stays home or the chosen custom section was deleted meanwhile.
 */
fun newChannelSidebarPlacementUpdate(
    state: SidebarBulkMoveState,
    customSections: List<SettingsServerSidebarCustomSection>,
    channelId: String,
    target: SidebarBulkMoveTarget,
): SidebarBulkMoveState? {
    if (channelId.isBlank()) return null
    val ref = SettingsServerSidebarPinnedItem(kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL, id = channelId)
    return when (target) {
        SidebarBulkMoveTarget.Home -> null
        SidebarBulkMoveTarget.Pinned ->
            SidebarBulkMoveState(
                sectionPlacements = removeSidebarItemPlacement(state.sectionPlacements, SIDEBAR_SECTION_ITEM_KIND_CHANNEL, channelId),
                pinned = upsertSidebarPinnedRef(state.pinned, ref),
            )
        is SidebarBulkMoveTarget.Custom -> {
            if (customSections.none { it.id == target.sectionId }) return null
            SidebarBulkMoveState(
                sectionPlacements =
                    moveSidebarItemToCustomSection(
                        placements = state.sectionPlacements,
                        kind = SIDEBAR_SECTION_ITEM_KIND_CHANNEL,
                        id = channelId,
                        sectionId = target.sectionId,
                    ),
                pinned = removeSidebarPinnedRef(state.pinned, ref),
            )
        }
    }
}

data class SidebarSectionAddCandidatePlace(
    val key: String,
    val label: String,
)

/**
 * Filters [candidates] to those shown outside [sectionId], annotating each with its current
 * section label (`where`) via [withWhere]. Mirrors web `sectionAddCandidatesFor` (slock#18661).
 */
fun <T> sectionAddCandidatesFor(
    candidates: List<T>,
    sectionId: String,
    placeOf: (T) -> SidebarSectionAddCandidatePlace?,
    withWhere: (T, String) -> T,
): List<T> =
    buildList(candidates.size) {
        for (candidate in candidates) {
            val place = placeOf(candidate)
            if (place?.key == sectionId) continue
            add(if (place != null) withWhere(candidate, place.label) else candidate)
        }
    }

/**
 * The section a conversation is shown in, as a `sectionOrder` key (`system:pinned`, a custom
 * section id, or its [homeKey] such as `system:channels`, `system:joint`, `system:dms`),
 * matching web `sidebarConversationSectionKey` (slock#18661 / #triage:#589):
 * - Pinned by its own [pinnedRef] wins (for a DM, its peer ref, never a legacy channel-id pin).
 * - Otherwise the live custom section it is placed in (counting an agent DM placed under either
 *   `agent:<agentPeerId>` or `channel:<channelId>`, with placements in a deleted section falling
 *   back to [homeKey]).
 * - Otherwise [homeKey].
 */
fun sidebarConversationSectionKey(
    channelId: String,
    homeKey: String,
    pinnedRef: SettingsServerSidebarPinnedItem?,
    agentPeerId: String?,
    pinnedRefs: List<SettingsServerSidebarPinnedItem>,
    sectionPlacements: List<SettingsServerSidebarSectionPlacement>,
    customSections: List<SettingsServerSidebarCustomSection>,
): String {
    if (pinnedRef != null && hasSidebarPinnedRef(pinnedRefs, pinnedRef)) {
        return "system:pinned"
    }
    val validSectionIds = customSections.mapTo(HashSet(customSections.size)) { it.id }
    val placedSectionId =
        resolveSidebarPlacementSectionId(
            placements = sectionPlacements,
            peerType = if (!agentPeerId.isNullOrBlank()) SIDEBAR_SECTION_ITEM_KIND_AGENT else null,
            presenceMemberId = agentPeerId,
            conversationId = channelId,
            validSectionIds = validSectionIds,
        )?.takeIf { it in validSectionIds }
    return placedSectionId ?: homeKey
}
