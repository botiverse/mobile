package build.raft.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import build.raft.app.thread.key
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftComposerImageEditorTransformTest {

    private fun assertNear(expected: Float, actual: Float, what: String = "", eps: Float = 0.01f) =
        assertTrue(abs(expected - actual) <= eps, "$what: expected $expected, got $actual")

    private fun assertNear(expected: Offset, actual: Offset, what: String = "", eps: Float = 0.01f) {
        assertNear(expected.x, actual.x, "$what x", eps)
        assertNear(expected.y, actual.y, "$what y", eps)
    }

    @Test
    fun turnedCanvasFitsTheStageWithSwappedSides() {
        // 4:3 photo on a 400x800 stage: upright it is 400x300; turned it must be 300 wide on
        // screen, so the unrotated canvas is 400 tall... i.e. fit into 800x400 -> 533.3x400.
        val upright = assertNotNull(
            raftComposerImageEditorCanvasSize(4000, 3000, 400f, 800f, RaftComposerImageCropRect.Uncropped, 0)
        )
        assertNear(400f, upright.width)
        assertNear(300f, upright.height)
        val turned = assertNotNull(
            raftComposerImageEditorCanvasSize(4000, 3000, 400f, 800f, RaftComposerImageCropRect.Uncropped, 1)
        )
        assertNear(533.33f, turned.width)
        assertNear(400f, turned.height)
        // On screen the turned canvas spans turned.height x turned.width = 400 x 533, inside the stage.
        assertTrue(turned.height <= 400.01f && turned.width <= 800.01f)
    }

    @Test
    fun rotateKeepsEditsOnTheSamePhotoPixels() {
        val stroke = RaftComposerImageStroke(points = listOf(Offset(100f, 150f), Offset(200f, 150f)))
        val content = RaftComposerImageEditorContent().raftComposerImageAppendStroke(stroke)
        // Upright canvas 400x300 (scale 0.1 of 4000x3000); turned canvas 533.3x400 (scale 0.1333).
        val turned = raftApplyRotateToContent(content, 4000, 3000, 400f, 800f)
        assertEquals(1, turned.rotationQuarterTurns)
        val first = turned.strokes.single().points.first()
        assertNear(Offset(133.33f, 200f), first, "rescaled with the fit")
        // The line keeps its weight on the photo: 6 px on the 0.1 fit is 8 px on the 0.1333 fit.
        assertNear(RaftComposerImagePencilStrokeWidthPx * 4f / 3f, turned.strokes.single().width, "width", eps = 0.02f)
        // The draw operation list follows the strokes.
        val op = turned.raftComposerImageResolvedDrawOperations().single() as RaftComposerImageDrawOperation.Pencil
        assertNear(first, op.stroke.points.first(), "op")
        // Four turns are the identity (up to float rounding).
        var full = content
        repeat(4) { full = raftApplyRotateToContent(full, 4000, 3000, 400f, 800f) }
        assertEquals(0, full.rotationQuarterTurns)
        assertNear(Offset(100f, 150f), full.strokes.single().points.first(), "full circle")
    }

    @Test
    fun pinchKeepsTheCentroidPointAndClampsThePan() {
        val stage = Size(400f, 400f)
        val visible = Size(400f, 300f)
        val zoomed =
            RaftComposerImageViewTransform.Identity.raftComposerImagePinch(
                centroid = Offset(300f, 200f),
                zoomChange = 2f,
                panChange = Offset.Zero,
                stageSize = stage,
                visibleSize = visible,
            )
        assertEquals(2f, zoomed.zoom)
        // The stage point under the fingers (300, 200) still shows the same canvas point.
        val canvas = Size(400f, 300f)
        val before = raftComposerImageViewToCanvas(Offset(300f, 200f), canvas, stage, 0)
        val after = raftComposerImageViewToCanvas(Offset(300f, 200f), canvas, stage, 0, zoomed)
        assertNear(before, after, "centroid")
        // Panning far is clamped to the zoomed picture's overhang: (800 - 400) / 2 = 200.
        val far = zoomed.raftComposerImagePinch(Offset(200f, 200f), 1f, Offset(1000f, 1000f), stage, visible)
        assertEquals(Offset(200f, 100f), far.pan)
        // Zooming back out to 1 recentres.
        val reset = far.raftComposerImagePinch(Offset(200f, 200f), 0.1f, Offset.Zero, stage, visible)
        assertEquals(RaftComposerImageViewTransform.Identity, reset)
    }

    @Test
    fun aspectChoicesStartFromTheLargestCentredRect() {
        assertNull(RaftComposerImageCropAspect.Free.pixelRatio(4000, 3000))
        assertEquals(1f, RaftComposerImageCropAspect.Square.pixelRatio(4000, 3000))
        val square = raftCropRectForAspect(RaftComposerImageCropRect.Uncropped, 1f, 4000, 3000)
        assertNear(0.125f, square.left)
        assertNear(0.875f, square.right)
        assertNear(0f, square.top)
        assertNear(1f, square.bottom)
        assertTrue(raftCropMatchesRatio(square, 1f, 4000, 3000))
        // Original on an uncropped image is the whole image.
        val original = raftCropRectForAspect(RaftComposerImageCropRect.Uncropped, 4000f / 3000f, 4000, 3000)
        assertNear(0f, original.left)
        assertNear(1f, original.right)
        assertNear(1f, original.bottom)
        // A square from a crop near the right edge stays inside the image.
        val shifted = raftCropRectForAspect(RaftComposerImageCropRect(0.8f, 0f, 1f, 1f), 1f, 4000, 3000)
        assertNear(1f, shifted.right)
        assertNear(0.25f, shifted.left)
    }

    @Test
    fun aspectLockedDragsKeepTheRatio() {
        val canvas = Size(400f, 300f)
        val start = raftCropRectForAspect(RaftComposerImageCropRect.Uncropped, 1f, 4000, 3000)
        // Corner: drag the top-left corner inwards; bottom-right stays put.
        val corner =
            raftCropApplyDragWithAspect(RaftCropDragHandle.TopLeft, start, Offset(40f, 10f), canvas, 1f, 4000, 3000)
        assertTrue(raftCropMatchesRatio(corner, 1f, 4000, 3000), "corner keeps 1:1: $corner")
        assertNear(start.right, corner.right)
        assertNear(start.bottom, corner.bottom)
        assertTrue(corner.left > start.left)
        // Edge: drag the right edge inwards; height follows about the centre.
        val edge =
            raftCropApplyDragWithAspect(RaftCropDragHandle.Right, start, Offset(-60f, 0f), canvas, 1f, 4000, 3000)
        assertTrue(raftCropMatchesRatio(edge, 1f, 4000, 3000), "edge keeps 1:1: $edge")
        assertNear(start.left, edge.left)
        assertNear(0.5f, (edge.top + edge.bottom) / 2f, "vertical centre")
        // Growing past the image is clamped, still at the ratio.
        val grown =
            raftCropApplyDragWithAspect(RaftCropDragHandle.BottomRight, corner, Offset(500f, 500f), canvas, 1f, 4000, 3000)
        assertTrue(raftCropMatchesRatio(grown, 1f, 4000, 3000), "clamped keeps 1:1: $grown")
        assertTrue(grown.right <= 1.0001f && grown.bottom <= 1.0001f)
        // Free is the plain drag.
        assertEquals(
            raftCropApplyDrag(RaftCropDragHandle.Right, start, Offset(-60f, 0f), canvas),
            raftCropApplyDragWithAspect(RaftCropDragHandle.Right, start, Offset(-60f, 0f), canvas, null, 4000, 3000),
        )
    }

    @Test
    fun undoRedoCoversRotateAndPenWidth() {
        val state = RaftComposerImageEditorState()
        val thick =
            RaftComposerImageStroke(points = listOf(Offset(1f, 1f), Offset(5f, 5f)), width = RaftComposerImagePenWidth.Thick.px)
        state.update(state.history.apply(state.history.content.raftComposerImageAppendStroke(thick)))
        state.update(state.history.apply(raftApplyRotateToContent(state.history.content, 400, 300, 400f, 400f)))
        assertEquals(1, state.history.content.rotationQuarterTurns)
        assertTrue(state.history.canUndo)
        state.undo()
        assertEquals(0, state.history.content.rotationQuarterTurns)
        assertEquals(RaftComposerImagePenWidth.Thick.px, state.history.content.strokes.single().width)
        state.undo()
        assertTrue(state.history.content.strokes.isEmpty())
        assertFalse(state.history.canUndo)
        state.redo()
        state.redo()
        assertEquals(1, state.history.content.rotationQuarterTurns)
        assertFalse(state.history.canRedo)
        // A new edit after undo drops the redo branch.
        state.undo()
        state.update(state.history.apply(state.history.content.copy(cropRect = RaftComposerImageCropRect(0f, 0f, 0.5f, 0.5f))))
        assertFalse(state.history.canRedo)
    }

    @Test
    fun undoRedoShortcuts() {
        val z = androidx.compose.ui.input.key.Key.Z
        val y = androidx.compose.ui.input.key.Key.Y
        assertEquals(RaftComposerImageEditorShortcut.Undo, raftComposerImageEditorShortcut(z, command = true, shift = false))
        assertEquals(RaftComposerImageEditorShortcut.Redo, raftComposerImageEditorShortcut(z, command = true, shift = true))
        assertEquals(RaftComposerImageEditorShortcut.Redo, raftComposerImageEditorShortcut(y, command = true, shift = false))
        assertNull(raftComposerImageEditorShortcut(z, command = false, shift = false))
        assertNull(raftComposerImageEditorShortcut(androidx.compose.ui.input.key.Key.A, command = true, shift = false))
    }

    @Test
    fun viewDeltaToCanvasMatchesViewToCanvasAcrossAllRotations() {
        val canvas = Size(400f, 300f)
        val stage = Size(500f, 800f)
        val start = Offset(260f, 540f)
        val delta = Offset(18f, -42f)

        for (turns in 0..3) {
            for (zoom in listOf(1f, 2f)) {
                val view = RaftComposerImageViewTransform(zoom = zoom, pan = Offset(10f, -15f))
                val c0 = raftComposerImageViewToCanvas(start, canvas, stage, turns, view)
                val c1 = raftComposerImageViewToCanvas(start + delta, canvas, stage, turns, view)
                val mapped = raftComposerImageViewDeltaToCanvas(delta, turns, zoom)
                assertNear(c1 - c0, mapped, "turns=$turns zoom=$zoom")
            }
        }

        // End-to-end bottom handle drag from the black stage margin below an uncropped portrait image:
        // stage 400x700, inset 16px => canvas 368x668 centred at (200, 350), bottom at y=684.
        val portraitStage = Size(400f, 700f)
        val portraitCanvas = Size(368f, 668f)
        val downInBottomMargin = Offset(200f, 694f) // 10px below photo bottom, inside stage margin
        val canvasDown = raftComposerImageViewToCanvas(downInBottomMargin, portraitCanvas, portraitStage, 0)
        val handle = raftCropDetectHandle(canvasDown, RaftComposerImageCropRect.Uncropped, portraitCanvas, hitRadius = 44f)
        assertEquals(RaftCropDragHandle.Bottom, handle)
        val dragged = raftCropApplyDrag(
            handle = handle,
            cropRect = RaftComposerImageCropRect.Uncropped,
            dragAmount = raftComposerImageViewDeltaToCanvas(Offset(0f, -100f), turns = 0),
            canvasSize = portraitCanvas,
        )
        assertTrue(dragged.bottom < 0.9f, "dragging up from bottom margin must raise crop bottom: $dragged")
    }
}
