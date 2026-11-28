package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeSidebarSelectionTest {
    @Test
    fun serverIsolationToggleExtendAndTriStateSectionBox() {
        val started = startHomeSidebarSelection(serverId = "srv-1", key = "channel:c1")
        assertTrue(started.forServer("srv-1").active)
        assertFalse(started.forServer("srv-2").active)

        val order = listOf("channel:c1", "channel:c2", "channel:c3", "channel:c4")
        val extended = started.extendTo(order, "channel:c3")
        assertEquals(setOf("channel:c1", "channel:c2", "channel:c3"), extended.keys)

        val sectionKeys = listOf("channel:c1", "channel:c2", "channel:c3", "channel:c4")
        assertEquals(HomeSidebarSectionSelection.Some, homeSidebarSectionSelection(extended.keys, sectionKeys))

        // Pressing a partial section clears all in that section (raft-design spec)
        val cleared = extended.toggleSection(sectionKeys)
        assertEquals(emptySet(), cleared.keys)
        assertEquals(HomeSidebarSectionSelection.None, homeSidebarSectionSelection(cleared.keys, sectionKeys))

        // Pressing an empty section ticks every row in that section
        val all = cleared.toggleSection(sectionKeys)
        assertEquals(sectionKeys.toSet(), all.keys)
        assertEquals(HomeSidebarSectionSelection.All, homeSidebarSectionSelection(all.keys, sectionKeys))

        // Collapsed sections stay excluded from visible order but included in ordered selection
        val sections =
            listOf(
                HomeSidebarSelectionSection(rows = listOf("channel:c1", "channel:c2"), collapsed = false),
                HomeSidebarSelectionSection(rows = listOf("channel:c3", "channel:c4"), collapsed = true),
            )
        assertEquals(listOf("channel:c1", "channel:c2"), homeSidebarVisibleRowOrder(sections))
        assertEquals(sectionKeys, orderedHomeSidebarSelection(all.keys, sections))
    }

    @Test
    fun canBulkLeaveMatchesWebEligibilityRules() {
        fun row(
            name: String = "eng",
            kind: String = "channel",
            channelType: String? = "channel",
            joined: Boolean = true,
            archived: Boolean = false,
            external: Boolean = false,
        ) = RaftHomeConversationItem(
            id = "c-1",
            name = name,
            kind = kind,
            channelType = channelType,
            joined = joined,
            archived = archived,
            hasExternalRelation = external,
        )

        assertTrue(canBulkLeaveHomeChannel(row()))
        assertFalse(canBulkLeaveHomeChannel(row(name = "all")))
        assertFalse(canBulkLeaveHomeChannel(row(channelType = "private")))
        assertFalse(canBulkLeaveHomeChannel(row(channelType = "joint")))
        assertFalse(canBulkLeaveHomeChannel(row(kind = "dm", channelType = "dm")))
        assertFalse(canBulkLeaveHomeChannel(row(joined = false)))
        assertFalse(canBulkLeaveHomeChannel(row(archived = true)))
        assertFalse(canBulkLeaveHomeChannel(row(external = true)))
    }
}
