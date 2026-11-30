package build.raft.app

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals

/** raft-ui's inline chip is the body line less 2px tall and grows a shorter line to it. */
class ActionCardChipLineHeightTest {
    private val callout = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)

    @Test
    fun aPhoneCalloutLineWithAChipIsTheChipsHeight() {
        assertEquals(22.sp, callout.withRaftCardChipLineHeight(chips = true, bodyLineHeight = 24.sp).lineHeight)
    }

    @Test
    fun withoutAChipTheLineKeepsItsHeight() {
        assertEquals(20.sp, callout.withRaftCardChipLineHeight(chips = false, bodyLineHeight = 24.sp).lineHeight)
    }

    @Test
    fun aDesktopCalloutLineIsAlreadyTallerThanItsChip() {
        val wide = TextStyle(fontSize = 14.sp, lineHeight = 22.sp)
        assertEquals(22.sp, wide.withRaftCardChipLineHeight(chips = true, bodyLineHeight = 22.sp).lineHeight)
    }

    @Test
    fun anUnspecifiedLineHeightIsLeftAlone() {
        val plain = TextStyle(fontSize = 14.sp)
        assertEquals(TextUnit.Unspecified, plain.withRaftCardChipLineHeight(chips = true, bodyLineHeight = 24.sp).lineHeight)
    }
}
