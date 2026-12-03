package build.raft.designsystem

import build.raft.designsystem.components.raftFitTagCount
import build.raft.designsystem.components.raftTagFilterShrinkTags
import build.raft.designsystem.theme.RaftStrings
import build.raft.designsystem.theme.joinList
import build.raft.designsystem.theme.raftFormatString
import kotlin.test.Test
import kotlin.test.assertEquals

/** raft-ui TagFilter `fitTagCount` (tag-filter.test.tsx) and the filter's words from [RaftStrings]. */
class RaftTagFilterFitTest {
    @Test
    fun everyTagShowsWhenAllFit() {
        assertEquals(3, raftFitTagCount(tags = listOf(40, 40, 40), room = 320, fixed = 100, more = 24, gap = 4))
    }

    @Test
    fun tagsFoldIntoMoreBeforeTheNameIsCut() {
        // 100 + 3 x 44 = 232 > 200; 100 + 2 x 44 + 28 = 216 > 200; one tag always shows.
        assertEquals(1, raftFitTagCount(tags = listOf(40, 40, 40), room = 200, fixed = 100, more = 24, gap = 4))
        // 100 + 2 x 44 + 28 = 216 <= 220.
        assertEquals(2, raftFitTagCount(tags = listOf(40, 40, 40), room = 220, fixed = 100, more = 24, gap = 4))
    }

    @Test
    fun theTagGivesWayBeforeTheName() {
        // raft-ui 0.111.2 (#1583): a tag shrinks to its floor (min-w-14) before the name is cut.
        assertEquals(listOf(90), raftTagFilterShrinkTags(listOf(150), listOf(56), overflow = 60))
        // Past the floor the tag stops; the rest (106) is the name's.
        assertEquals(listOf(56), raftTagFilterShrinkTags(listOf(150), listOf(56), overflow = 200))
        // By width, and a tag already at its floor keeps its size.
        assertEquals(listOf(70, 50), raftTagFilterShrinkTags(listOf(100, 50), listOf(56, 50), overflow = 30))
        assertEquals(listOf(100, 100), raftTagFilterShrinkTags(listOf(100, 100), listOf(56, 56), overflow = 0))
    }

    @Test
    fun oneTagShowsEvenWhenNoneFits() {
        assertEquals(1, raftFitTagCount(tags = listOf(400, 40), room = 120, fixed = 100, more = 24, gap = 4))
    }

    @Test
    fun noValuesShowNoTags() {
        assertEquals(0, raftFitTagCount(tags = emptyList(), room = 320, fixed = 100, more = 24, gap = 4))
    }

    @Test
    fun theWordsFormatInPlace() {
        val en = RaftStrings()
        assertEquals("Remove Kirby", raftFormatString(en.removeValue, "Kirby"))
        assertEquals("Clear Assignee", raftFormatString(en.clearFilter, "Assignee"))
        assertEquals(
            "Assignee: Kirby, Tenny, Lagoon",
            raftFormatString(en.filterValues, "Assignee", en.joinList(listOf("Kirby", "Tenny", "Lagoon"))),
        )
        val zh = RaftStrings(filterValues = "%1\$s：%2\$s", listPair = "%1\$s、%2\$s")
        assertEquals("负责人：Kirby、Tenny", raftFormatString(zh.filterValues, "负责人", zh.joinList(listOf("Kirby", "Tenny"))))
        // A value that holds a placeholder stays as written.
        assertEquals("Remove %2\$s", raftFormatString(en.removeValue, "%2\$s"))
        assertEquals("", en.joinList(emptyList()))
    }
}
