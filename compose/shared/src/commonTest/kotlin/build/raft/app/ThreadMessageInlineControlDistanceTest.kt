package build.raft.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import build.raft.app.thread.threadMessageInlineControlDistance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** #proj-mobile #498: where a tap near an inline control of a message row is still that control's. */
class ThreadMessageInlineControlDistanceTest {
    private val minTouchTarget = Size(48f, 48f)
    private val maxSlop = 8f

    private fun distance(local: Offset, size: Size) = threadMessageInlineControlDistance(local, size, minTouchTarget, maxSlop)

    @Test
    fun insideIsADirectHit() {
        assertEquals(0f, distance(Offset(10f, 8f), Size(64f, 16f)))
        assertEquals(0f, distance(Offset(0f, 0f), Size(64f, 16f)))
    }

    @Test
    fun aSmallControlReachesUpToTheMaxSlopAllAround() {
        // A 64x16 link lacks 32dp of height: slop min(8, 16) = 8, beside it as well as under it.
        assertEquals(5f, distance(Offset(10f, 21f), Size(64f, 16f)))
        assertEquals(3f, distance(Offset(-3f, 8f), Size(64f, 16f)))
        assertEquals(8f, distance(Offset(10f, -8f), Size(64f, 16f)))
        assertNull(distance(Offset(10f, 25f), Size(64f, 16f)))
        assertNull(distance(Offset(-9f, 8f), Size(64f, 16f)))
    }

    @Test
    fun aSlopNeverExceedsWhatTheControlLacks() {
        // A 44x44 chip lacks 4dp: 2dp all around.
        assertEquals(2f, distance(Offset(20f, 46f), Size(44f, 44f)))
        assertNull(distance(Offset(20f, 47f), Size(44f, 44f)))
    }

    @Test
    fun aControlAtLeastTheTouchTargetHasNoSlop() {
        assertNull(distance(Offset(20f, 81f), Size(300f, 80f)))
        assertNull(distance(Offset(-1f, 20f), Size(300f, 80f)))
    }
}
