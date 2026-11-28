package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SidebarBulkMoveTest {
    private val ch1 =
        SidebarBulkMoveEntry(
            key = "channel:c1",
            item = SidebarBulkMoveItem(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "c1"),
            ref = SettingsServerSidebarPinnedItem(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "c1"),
        )
    private val ch2 =
        SidebarBulkMoveEntry(
            key = "channel:c2",
            item = SidebarBulkMoveItem(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "c2"),
            ref = SettingsServerSidebarPinnedItem(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "c2"),
        )
    private val lounge =
        SidebarBulkMoveEntry(
            key = "lounge:l1",
            item = null,
            ref = SettingsServerSidebarPinnedItem(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "l1"),
        )

    @Test
    fun movesSelectedEntriesToCustomSectionSkipsUnsupportedAndUndoesCleanly() {
        val initial =
            SidebarBulkMoveState(
                sectionPlacements =
                    listOf(
                        SettingsServerSidebarSectionPlacement(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "c1", "sec-a", 0),
                        SettingsServerSidebarSectionPlacement(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "other", "sec-a", 1),
                    ),
                pinned = listOf(SettingsServerSidebarPinnedItem(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "c2")),
            )

        val result = sidebarBulkMoveUpdate(initial, listOf(ch1, ch2, lounge), SidebarBulkMoveTarget.Custom("sec-b"))
        assertEquals(listOf("channel:c1", "channel:c2"), result.moved)
        assertEquals(listOf("lounge:l1"), result.skipped)
        assertTrue(result.placementsChanged)
        assertTrue(result.pinnedChanged)
        assertTrue(result.next.pinned.isEmpty())
        assertEquals(
            listOf("c1", "c2"),
            result.next.sectionPlacements.filter { it.sectionId == "sec-b" }.sortedBy { it.position }.map { it.id },
        )

        val restored = sidebarBulkMoveUndoUpdate(result.next, result.undo)
        assertEquals(listOf("c2"), restored.pinned.map { it.id })
        assertEquals(
            listOf("c1", "other"),
            restored.sectionPlacements.filter { it.sectionId == "sec-a" }.sortedBy { it.position }.map { it.id },
        )
        assertTrue(restored.sectionPlacements.none { it.sectionId == "sec-b" })
    }

    @Test
    fun pinAndReturnHomeLeaveUnchangedEntriesUntouched() {
        val initial =
            SidebarBulkMoveState(
                sectionPlacements = listOf(SettingsServerSidebarSectionPlacement(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "c1", "sec-a", 0)),
                pinned = listOf(SettingsServerSidebarPinnedItem(SIDEBAR_SECTION_ITEM_KIND_CHANNEL, "c2")),
            )

        val pinned = sidebarBulkMoveUpdate(initial, listOf(ch1, ch2), SidebarBulkMoveTarget.Pinned)
        assertEquals(listOf("channel:c1"), pinned.moved)
        assertEquals(emptyList(), pinned.skipped)
        assertEquals(listOf("c2", "c1"), pinned.next.pinned.map { it.id })
        assertTrue(pinned.next.sectionPlacements.isEmpty())

        val home = sidebarBulkMoveUpdate(pinned.next, listOf(ch1, ch2), SidebarBulkMoveTarget.Home)
        assertEquals(listOf("channel:c1", "channel:c2"), home.moved)
        assertTrue(home.next.pinned.isEmpty())
        assertTrue(home.next.sectionPlacements.isEmpty())

        val noOp = sidebarBulkMoveUpdate(home.next, listOf(ch1), SidebarBulkMoveTarget.Home)
        assertTrue(noOp.moved.isEmpty())
        assertFalse(noOp.placementsChanged)
        assertFalse(noOp.pinnedChanged)
    }
}
