package build.raft.app

import androidx.compose.ui.unit.dp
import build.raft.app.shell.toRaftSideColumnPosture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RaftDuoReservedRegionsTest {
    private fun duoEvent(
        widthPt: Int,
        heightPt: Int,
        sideColumn: Boolean,
        stripEdge: RaftAdaptiveSideColumn = RaftAdaptiveSideColumn.None,
        stripWidthPt: Float = 84f,
        display: RaftAdaptiveDisplay = RaftAdaptiveDisplay.DuoInner,
        reservedRegions: List<RaftAdaptiveReservedRegion> = emptyList(),
    ) = RaftAdaptivePaneEvent(
        widthPx = widthPt * 3,
        heightPx = heightPt * 3,
        density = 3f,
        posture = RaftAdaptivePanePosture.Flat,
        sideColumn = sideColumn,
        stripEdge = stripEdge,
        stripWidthPt = stripWidthPt,
        reservedRegions = reservedRegions,
        display = display,
    )

    @Test
    fun innerLandscapeSplitsStripOcclusionAndContentDivisionRegions() {
        val stripCamera =
            RaftAdaptiveReservedRegion(
                leftPt = 867f,
                topPt = 0f,
                widthPt = 84f,
                heightPt = 72f,
                kind = RaftAdaptiveReservedRegionKind.Occlusion,
            )
        val foldSeam =
            RaftAdaptiveReservedRegion(
                leftPt = 470f,
                topPt = 0f,
                widthPt = 12f,
                heightPt = 669f,
                kind = RaftAdaptiveReservedRegionKind.Division,
            )

        val posture =
            duoEvent(
                widthPt = 951,
                heightPt = 669,
                sideColumn = true,
                stripEdge = RaftAdaptiveSideColumn.Right,
                reservedRegions = listOf(stripCamera, foldSeam),
            ).toRaftSideColumnPosture()

        assertEquals(1, posture.keepOut.size)
        assertEquals(0.dp, posture.keepOut.single().top)
        assertEquals(72.dp, posture.keepOut.single().bottom)
        assertTrue(posture.contentOcclusionRegions.isEmpty(), "camera inside right strip does not intrude into canvas")
        assertEquals(0.dp, posture.contentTopOcclusionInset)
        assertEquals(1, posture.divisionRegions.size)
        assertEquals(470f, posture.divisionRegions.single().leftPt)
        assertEquals(12f, posture.divisionRegions.single().widthPt)
    }

    @Test
    fun leftSideColumnShiftsContentReservedRegionsIntoCanvasCoordinates() {
        val foldSeam =
            RaftAdaptiveReservedRegion(
                leftPt = 470f,
                topPt = 0f,
                widthPt = 12f,
                heightPt = 669f,
                kind = RaftAdaptiveReservedRegionKind.Division,
            )

        val posture =
            duoEvent(
                widthPt = 951,
                heightPt = 669,
                sideColumn = true,
                stripEdge = RaftAdaptiveSideColumn.Left,
                stripWidthPt = 84f,
                reservedRegions = listOf(foldSeam),
            ).toRaftSideColumnPosture()

        assertEquals(1, posture.divisionRegions.size)
        assertEquals(470f - 84f, posture.divisionRegions.single().leftPt)
        assertEquals(12f, posture.divisionRegions.single().widthPt)
    }

    @Test
    fun innerPortraitTopEdgeOcclusionProducesTopFrameInset() {
        val topCamera =
            RaftAdaptiveReservedRegion(
                leftPt = 580f,
                topPt = 12f,
                widthPt = 40f,
                heightPt = 36f,
                kind = RaftAdaptiveReservedRegionKind.Occlusion,
            )
        val horizontalFold =
            RaftAdaptiveReservedRegion(
                leftPt = 0f,
                topPt = 470f,
                widthPt = 669f,
                heightPt = 12f,
                kind = RaftAdaptiveReservedRegionKind.Division,
            )

        val posture =
            duoEvent(
                widthPt = 669,
                heightPt = 951,
                sideColumn = false,
                reservedRegions = listOf(topCamera, horizontalFold),
            ).toRaftSideColumnPosture()

        assertEquals(48.dp, posture.contentTopOcclusionInset)
        assertEquals(1, posture.contentOcclusionRegions.size)
        assertEquals(1, posture.divisionRegions.size)
        assertEquals(470f, posture.divisionRegions.single().topPt)
        assertTrue(posture.duoInner)
        assertTrue(posture.isDuoDisplay)
    }

    @Test
    fun standardDisplayOcclusionDoesNotAddTopFrameInset() {
        val dynamicIsland =
            RaftAdaptiveReservedRegion(
                leftPt = 134f,
                topPt = 11f,
                widthPt = 126f,
                heightPt = 37f,
                kind = RaftAdaptiveReservedRegionKind.Occlusion,
            )

        val standardPosture =
            duoEvent(
                widthPt = 393,
                heightPt = 852,
                sideColumn = false,
                display = RaftAdaptiveDisplay.Other,
                reservedRegions = listOf(dynamicIsland),
            ).toRaftSideColumnPosture()

        assertEquals(0.dp, standardPosture.contentTopOcclusionInset)
        assertEquals(false, standardPosture.isDuoDisplay)

        val duoOuterPosture =
            duoEvent(
                widthPt = 466,
                heightPt = 678,
                sideColumn = true,
                stripEdge = RaftAdaptiveSideColumn.Right,
                display = RaftAdaptiveDisplay.DuoOuter,
                reservedRegions = listOf(dynamicIsland),
            ).toRaftSideColumnPosture()

        assertEquals(0.dp, duoOuterPosture.contentTopOcclusionInset)
        assertTrue(duoOuterPosture.duoOuter)
        assertTrue(duoOuterPosture.isDuoDisplay)
    }
}
