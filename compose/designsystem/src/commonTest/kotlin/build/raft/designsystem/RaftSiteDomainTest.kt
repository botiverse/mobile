package build.raft.designsystem

import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftQuoteDefaults
import build.raft.designsystem.components.RaftSiteDomainSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** raft-ui 0.107.4 SiteDomain and Quote: the values the two components take from the web. */
class RaftSiteDomainTest {
    @Test
    fun siteDomainCutsItsStartReadsLeftToRightOnOneLine() {
        // `accounts.google.com.….evil-example.net` must show `…evil-example.net`, never `accounts.google.com…`.
        assertEquals(TextOverflow.StartEllipsis, RaftSiteDomainSpec.overflow)
        assertEquals(TextDirection.Ltr, RaftSiteDomainSpec.textDirection)
        assertEquals(1, RaftSiteDomainSpec.MAX_LINES)
        assertFalse(RaftSiteDomainSpec.SOFT_WRAP)
    }

    @Test
    fun quoteBarIsTwoWideWithTenBeforeTheText() {
        // quote.recipe.ts quoteBar: `border-l-2 border-line-seam pl-2.5`.
        assertEquals(2.dp, RaftQuoteDefaults.BarWidth)
        assertEquals(10.dp, RaftQuoteDefaults.Gap)
    }
}
