package build.raft.app

import build.raft.app.data.InboxFilter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** System Back on the Activity tab clears a non-All filter first; everything on top keeps priority. */
class ActivityBackClearsFilterTest {
    private fun enabled(
        active: Boolean = true,
        mainTab: Boolean = true,
        filter: InboxFilter = InboxFilter.Unread,
        toAnswer: Boolean = false,
        detailOpen: Boolean = false,
        menu: Boolean = false,
    ) = activityBackClearsFilter(active, mainTab, filter, toAnswer, detailOpen, menu)

    @Test
    fun `every non-All filter and To answer take Back`() {
        for (filter in InboxFilter.entries.filter { it != InboxFilter.All }) assertTrue(enabled(filter = filter))
        assertTrue(enabled(filter = InboxFilter.All, toAnswer = true))
    }

    @Test
    fun `the default All filter lets Back leave Activity`() {
        assertFalse(enabled(filter = InboxFilter.All))
    }

    @Test
    fun `a hidden tab or a non-tab host or an open detail or the filter menu keep Back`() {
        assertFalse(enabled(active = false))
        assertFalse(enabled(mainTab = false))
        assertFalse(enabled(detailOpen = true))
        assertFalse(enabled(menu = true))
        assertFalse(enabled(filter = InboxFilter.All, toAnswer = true, detailOpen = true))
    }

    @Test
    fun `second Back leaves once the filter is All`() {
        var filter = InboxFilter.Mentions
        var left = false
        fun back() {
            if (enabled(filter = filter)) filter = InboxFilter.All else left = true
        }
        back()
        assertEquals(InboxFilter.All, filter)
        assertFalse(left)
        back()
        assertTrue(left)
    }
}
