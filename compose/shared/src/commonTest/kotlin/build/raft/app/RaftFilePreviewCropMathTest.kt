package build.raft.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RaftFilePreviewCropMathTest {

    @Test
    fun handleDetectionIdentifiesCornersEdgesAndCenter() {
        val canvasSize = Size(1000f, 1000f)
        val cropRect = RaftComposerImageCropRect(0.2f, 0.2f, 0.8f, 0.8f)
        val hitRadius = 30f

        // Corners
        assertEquals(
            RaftCropDragHandle.TopLeft,
            raftCropDetectHandle(Offset(200f, 200f), cropRect, canvasSize, hitRadius)
        )
        assertEquals(
            RaftCropDragHandle.TopRight,
            raftCropDetectHandle(Offset(800f, 200f), cropRect, canvasSize, hitRadius)
        )
        assertEquals(
            RaftCropDragHandle.BottomLeft,
            raftCropDetectHandle(Offset(200f, 800f), cropRect, canvasSize, hitRadius)
        )
        assertEquals(
            RaftCropDragHandle.BottomRight,
            raftCropDetectHandle(Offset(800f, 800f), cropRect, canvasSize, hitRadius)
        )

        // Edges (middle of edge, excluding corner radius)
        assertEquals(
            RaftCropDragHandle.Top,
            raftCropDetectHandle(Offset(500f, 200f), cropRect, canvasSize, hitRadius)
        )
        assertEquals(
            RaftCropDragHandle.Bottom,
            raftCropDetectHandle(Offset(500f, 800f), cropRect, canvasSize, hitRadius)
        )
        assertEquals(
            RaftCropDragHandle.Left,
            raftCropDetectHandle(Offset(200f, 500f), cropRect, canvasSize, hitRadius)
        )
        assertEquals(
            RaftCropDragHandle.Right,
            raftCropDetectHandle(Offset(800f, 500f), cropRect, canvasSize, hitRadius)
        )

        // Center
        assertEquals(
            RaftCropDragHandle.Center,
            raftCropDetectHandle(Offset(500f, 500f), cropRect, canvasSize, hitRadius)
        )

        // Outside crop box
        assertEquals(
            RaftCropDragHandle.None,
            raftCropDetectHandle(Offset(50f, 50f), cropRect, canvasSize, hitRadius)
        )
    }

    @Test
    fun handleDetectionZeroCanvasReturnsNone() {
        val cropRect = RaftComposerImageCropRect.Uncropped
        assertEquals(
            RaftCropDragHandle.None,
            raftCropDetectHandle(Offset(10f, 10f), cropRect, Size.Zero)
        )
    }

    @Test
    fun cropDragCornerRespectsMinDimensionFraction() {
        val canvasSize = Size(1000f, 1000f)
        val initial = RaftComposerImageCropRect(0.1f, 0.1f, 0.5f, 0.5f)

        // Drag TopLeft past right boundary
        val clamped = raftCropApplyDrag(
            handle = RaftCropDragHandle.TopLeft,
            cropRect = initial,
            dragAmount = Offset(800f, 800f),
            canvasSize = canvasSize,
            minDimensionFraction = 0.1f,
        )
        assertEquals(0.4f, clamped.left, 0.001f)
        assertEquals(0.4f, clamped.top, 0.001f)
    }

    @Test
    fun cropDragCenterTranslatesWithoutChangingSize() {
        val canvasSize = Size(1000f, 1000f)
        val initial = RaftComposerImageCropRect(0.2f, 0.2f, 0.6f, 0.6f)
        val width = initial.widthFraction
        val height = initial.heightFraction

        // Drag Center (+100px, +100px)
        val moved = raftCropApplyDrag(
            handle = RaftCropDragHandle.Center,
            cropRect = initial,
            dragAmount = Offset(100f, 100f),
            canvasSize = canvasSize,
        )
        assertEquals(0.3f, moved.left, 0.001f)
        assertEquals(0.3f, moved.top, 0.001f)
        assertEquals(0.7f, moved.right, 0.001f)
        assertEquals(0.7f, moved.bottom, 0.001f)
        assertEquals(width, moved.widthFraction, 0.001f)
        assertEquals(height, moved.heightFraction, 0.001f)

        // Drag Center beyond right/bottom boundary
        val clamped = raftCropApplyDrag(
            handle = RaftCropDragHandle.Center,
            cropRect = moved,
            dragAmount = Offset(500f, 500f),
            canvasSize = canvasSize,
        )
        assertEquals(0.6f, clamped.left, 0.001f)
        assertEquals(0.6f, clamped.top, 0.001f)
        assertEquals(1.0f, clamped.right, 0.001f)
        assertEquals(1.0f, clamped.bottom, 0.001f)
    }

    @Test
    fun remapStrokePreservesColorAndRemapsPoints() {
        val stroke = RaftComposerImageStroke(
            points = listOf(Offset(500f, 500f), Offset(600f, 600f)),
            color = Color.Red,
        )
        val oldCrop = RaftComposerImageCropRect.Uncropped
        val newCrop = RaftComposerImageCropRect(0.25f, 0.25f, 0.75f, 0.75f)
        val oldCanvas = Size(1000f, 1000f)
        val newCanvas = Size(500f, 500f)

        val remapped = raftRemapStroke(stroke, oldCrop, newCrop, oldCanvas, newCanvas)
        assertEquals(Color.Red, remapped.color)
        assertEquals(2, remapped.points.size)
        assertEquals(250f, remapped.points[0].x, 0.01f)
        assertEquals(250f, remapped.points[0].y, 0.01f)
    }

    @Test
    fun captureSizeCalculatesEffectiveCropAspectFit() {
        // Square stage 400x400, image 1000x500 (2:1 aspect ratio)
        val uncroppedCapture = raftComposerImageEditorCaptureSize(
            imageWidth = 1000,
            imageHeight = 500,
            maxWidth = 400f,
            maxHeight = 400f,
            cropRect = RaftComposerImageCropRect.Uncropped,
        )
        assertEquals(400f, uncroppedCapture?.width)
        assertEquals(200f, uncroppedCapture?.height)

        // Crop to left half (500x500 square)
        val croppedSquare = raftComposerImageEditorCaptureSize(
            imageWidth = 1000,
            imageHeight = 500,
            maxWidth = 400f,
            maxHeight = 400f,
            cropRect = RaftComposerImageCropRect(0f, 0f, 0.5f, 1f),
        )
        assertEquals(400f, croppedSquare?.width)
        assertEquals(400f, croppedSquare?.height)
    }

    @Test
    fun backgroundImageSrcRectCalculatesCorrectSubRectangle() {
        val imageWidth = 1000
        val imageHeight = 800

        // Uncropped
        val (uncroppedOffset, uncroppedSize) = raftComposerBackgroundImageSrcRect(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            cropRect = RaftComposerImageCropRect.Uncropped,
        )
        assertEquals(IntOffset(0, 0), uncroppedOffset)
        assertEquals(IntSize(1000, 800), uncroppedSize)

        // Sub-crop
        val (croppedOffset, croppedSize) = raftComposerBackgroundImageSrcRect(
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            cropRect = RaftComposerImageCropRect(0.2f, 0.3f, 0.7f, 0.8f),
        )
        assertEquals(IntOffset(200, 240), croppedOffset)
        assertEquals(IntSize(500, 400), croppedSize)

        // Zero/negative dimensions
        val (zeroOffset, zeroSize) = raftComposerBackgroundImageSrcRect(
            imageWidth = 0,
            imageHeight = 0,
        )
        assertEquals(IntOffset.Zero, zeroOffset)
        assertEquals(IntSize.Zero, zeroSize)
    }

    @Test
    fun applyCropToContentUpdatesCropRectAndRemapsStrokesAndAnnotations() {
        val initialContent = RaftComposerImageEditorContent(
            strokes = listOf(
                RaftComposerImageStroke(
                    points = listOf(Offset(250f, 250f), Offset(300f, 300f)),
                    color = Color.Red,
                )
            ),
            textAnnotations = listOf(
                RaftComposerImageTextAnnotation(
                    id = 1,
                    text = "Hello",
                    position = Offset(250f, 250f),
                )
            ),
            mosaicTiles = setOf(
                RaftComposerImageMosaicTile(
                    column = 10,
                    row = 10,
                )
            ),
            cropRect = RaftComposerImageCropRect.Uncropped,
        )

        // Sub-crop: center region (0.25..0.75 in both X and Y)
        val newCrop = RaftComposerImageCropRect(0.25f, 0.25f, 0.75f, 0.75f)
        val imageWidth = 1000
        val imageHeight = 1000
        val maxWidth = 500f
        val maxHeight = 500f

        val updated = raftApplyCropToContent(
            content = initialContent,
            newCrop = newCrop,
            imageWidth = imageWidth,
            imageHeight = imageHeight,
            maxWidth = maxWidth,
            maxHeight = maxHeight,
        )

        assertEquals(newCrop, updated.cropRect)
        assertEquals(1, updated.strokes.size)
        // Center (250, 250) of old 500x500 canvas corresponds to norm (0.5, 0.5)
        // In newCrop (0.25..0.75), norm 0.5 is at relative 0.5 -> center (250, 250) of new 500x500 canvas
        assertEquals(250f, updated.strokes[0].points[0].x, 0.1f)
        assertEquals(250f, updated.strokes[0].points[0].y, 0.1f)
        assertEquals(1, updated.textAnnotations.size)
        assertEquals(250f, updated.textAnnotations[0].position.x, 0.1f)
        assertEquals(250f, updated.textAnnotations[0].position.y, 0.1f)
    }

    @Test
    fun handleDetectionCapturesTouchesOutsideUncroppedEdges() {
        val canvasSize = Size(400f, 600f)
        val cropRect = RaftComposerImageCropRect.Uncropped
        val hitRadius = 44f

        // Finger touching slightly below the bottom edge (in the black stage margin).
        assertEquals(
            RaftCropDragHandle.Bottom,
            raftCropDetectHandle(Offset(200f, 616f), cropRect, canvasSize, hitRadius),
        )
        // Finger touching slightly above the top edge, or outside left / right edges.
        assertEquals(
            RaftCropDragHandle.Top,
            raftCropDetectHandle(Offset(200f, -14f), cropRect, canvasSize, hitRadius),
        )
        assertEquals(
            RaftCropDragHandle.Left,
            raftCropDetectHandle(Offset(-14f, 300f), cropRect, canvasSize, hitRadius),
        )
        assertEquals(
            RaftCropDragHandle.Right,
            raftCropDetectHandle(Offset(414f, 300f), cropRect, canvasSize, hitRadius),
        )
        // Finger touching slightly outside bottom-right corner.
        assertEquals(
            RaftCropDragHandle.BottomRight,
            raftCropDetectHandle(Offset(412f, 612f), cropRect, canvasSize, hitRadius),
        )
    }

    @Test
    fun handleDetectionHasNoDeadNotchBesideCorners() {
        val canvasSize = Size(1000f, 1000f)
        val cropRect = RaftComposerImageCropRect(0.2f, 0.2f, 0.8f, 0.8f)
        val hitRadius = 40f

        // (232, 768) is 45.25px from BottomLeft (200, 800) so outside corner circle, yet only 32px
        // from both the bottom and left edges; it must resolve to an edge handle, never Center.
        val nearBottomEdge = raftCropDetectHandle(Offset(235f, 772f), cropRect, canvasSize, hitRadius)
        assertEquals(RaftCropDragHandle.Bottom, nearBottomEdge)

        val nearLeftEdge = raftCropDetectHandle(Offset(228f, 765f), cropRect, canvasSize, hitRadius)
        assertEquals(RaftCropDragHandle.Left, nearLeftEdge)
    }

    @Test
    fun handleDetectionOutsideSmallCropUsesFullHitRadius() {
        val canvasSize = Size(1000f, 1000f)
        // Small 60x60 box: interior effective radius is 20px, but outside there is no Center to
        // protect so touches 35px below the bottom edge still grab Bottom.
        val small = RaftComposerImageCropRect(0.47f, 0.47f, 0.53f, 0.53f)
        assertEquals(
            RaftCropDragHandle.Bottom,
            raftCropDetectHandle(Offset(500f, 565f), small, canvasSize, hitRadius = 44f),
        )
        // Exact center inside the small box still drags Center.
        assertEquals(
            RaftCropDragHandle.Center,
            raftCropDetectHandle(Offset(500f, 500f), small, canvasSize, hitRadius = 44f),
        )
    }
}
