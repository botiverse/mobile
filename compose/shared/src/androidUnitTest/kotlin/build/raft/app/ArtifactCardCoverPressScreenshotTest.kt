package build.raft.app

import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ArtifactExcerpt
import build.raft.app.data.ArtifactFacts
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.ArtifactScreenshot
import build.raft.app.data.ArtifactScreenshotReader
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.ArtifactsHomeActor
import build.raft.app.data.ArtifactsHomeNews
import build.raft.app.data.ArtifactsHomeRow
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalArtifactScreenshotReader
import build.raft.app.thread.ThreadArtifactMessageRef
import build.raft.app.thread.ThreadArtifactMessageRefsContent
import build.raft.app.thread.ThreadArtifactMessageRefsView
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import coil3.compose.asPainter
import coil3.request.SuccessResult
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An Artifact card's opaque cover presses with the card (#proj-mobile:#529): a finger held on the
 * card's text (the title row of a message card, the meta row of a home tile) darkens the cover as
 * much as the rest of the card, through the design system's `raftCoverStateOverlay`. Each capture
 * is the card at rest (left / top) and pressed (right / bottom), light and dark:
 *  - `artifacts.cover-press.message-card`: a message-stream card with its screenshot cover;
 *  - `artifacts.cover-press.message-card-cover`: a message-stream card with its publisher's cover
 *    image (`coverPath`), the same opaque cover box;
 *  - `artifacts.cover-press.tile-screenshot`: a home grid tile with a screenshot cover (its Public
 *    corner badge sits over the cover, untinted);
 *  - `artifacts.cover-press.tile-excerpt`: a home grid tile with a Markdown excerpt cover: the
 *    tier lies over the excerpt's fill and under its words (web slock #18020), so the fill darkens
 *    and the words keep their ink.
 *
 * The press is a real finger down (no up), drawn before a long press could open the card's menu.
 */
@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h700dp-xxhdpi")
class ArtifactCardCoverPressScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun messageCardLight() = messageCard("artifacts.cover-press.message-card", RaftAppAppearance.Light)

    @Test
    fun messageCardDark() = messageCard("artifacts.cover-press.message-card.dark", RaftAppAppearance.Dark)

    @Test
    fun messageCardPublisherCoverLight() = messageCard("artifacts.cover-press.message-card-cover", RaftAppAppearance.Light, publisherCover = true)

    @Test
    fun messageCardPublisherCoverDark() = messageCard("artifacts.cover-press.message-card-cover.dark", RaftAppAppearance.Dark, publisherCover = true)

    @Test
    fun tileScreenshotLight() = tile("artifacts.cover-press.tile-screenshot", RaftAppAppearance.Light, excerpt = false)

    @Test
    fun tileScreenshotDark() = tile("artifacts.cover-press.tile-screenshot.dark", RaftAppAppearance.Dark, excerpt = false)

    @Test
    fun tileExcerptLight() = tile("artifacts.cover-press.tile-excerpt", RaftAppAppearance.Light, excerpt = true)

    @Test
    fun tileExcerptDark() = tile("artifacts.cover-press.tile-excerpt.dark", RaftAppAppearance.Dark, excerpt = true)

    private fun messageCard(name: String, appearance: RaftAppAppearance, publisherCover: Boolean = false) {
        val boxes = PressBoxes()
        val summary =
            ArtifactSummary(
                id = "pt_0b6e0f7e-1c1a-4c4e-9a65-0f5e2b1d7a11",
                title = "Pricing page draft",
                description = "Plans and prices for teams, with the FAQ.",
                kind = ArtifactKind.Html,
                version = 4,
                pinned = false,
                latestVersion = 4,
                home = ArtifactHome.Conversation("proj-workspace", dm = false),
                authorName = "Lagoon",
                updatedAt = Instant.ofEpochMilli(Now - 2 * 60 * 60 * 1000L).toString(),
                commentCount = 3,
                facts = ArtifactFacts(sizeBytes = 24_000),
                screenshot = ArtifactScreenshot(desktop = ShotFile, phone = ShotFile),
            ).let {
                // The publisher's cover image (web `coverPath`): a Markdown card with no screenshot.
                if (publisherCover) it.copy(kind = ArtifactKind.Markdown, screenshot = null, coverPath = "assets/cover.png") else it
            }
        val view = ThreadArtifactMessageRefsView.Cards(listOf(ThreadArtifactMessageRef.Card("a", ArtifactLinkTarget(summary.id), summary)))
        // The finger on the title row, 16dp in from the top; the probe in the cover's middle.
        pressAndCapture(name, appearance, boxes, press = { Offset(it.left + it.width * 0.6f, it.top + 16f * boxes.density) }) {
            Column(Modifier.padding(16.dp)) {
                Caption("Rest")
                ThreadArtifactMessageRefsContent(view = view, onOpen = {}, modifier = Modifier.onGloballyPositioned { boxes.rest = it.boundsInRoot() })
                Caption("Pressed (finger on the title)")
                ThreadArtifactMessageRefsContent(view = view, onOpen = {}, modifier = Modifier.onGloballyPositioned { boxes.target = it.boundsInRoot() })
            }
        }
    }

    private fun tile(name: String, appearance: RaftAppAppearance, excerpt: Boolean) {
        val boxes = PressBoxes()
        val remy = ArtifactsHomeActor("agent", "a1", "remy", "Remy")
        val row =
            ArtifactsHomeRow(
                summary =
                    ArtifactSummary(
                        id = if (excerpt) "tile-md" else "tile-shot",
                        title = if (excerpt) "Weekly notes" else "Pricing page draft",
                        description = null,
                        kind = if (excerpt) ArtifactKind.Markdown else ArtifactKind.Html,
                        version = 2,
                        pinned = false,
                        latestVersion = 2,
                        home = if (excerpt) ArtifactHome.Conversation("proj-workspace", dm = false) else ArtifactHome.Public,
                        updatedAt = "2026-11-18T08:00:00.000Z",
                        commentCount = 0,
                        following = true,
                        excerpt =
                            if (excerpt) {
                                ArtifactExcerpt(
                                    text = "Decisions this week: the cover presses with the card, the badges stay as they are.\n\nNext: the list view.",
                                )
                            } else {
                                null
                            },
                        screenshot = if (excerpt) null else ArtifactScreenshot(desktop = ShotFile, phone = null),
                    ),
                author = remy,
                openedAt = null,
                news = ArtifactsHomeNews(),
            )
        // The finger on the meta row, 14dp up from the tile's foot; the probe in the cover.
        pressAndCapture(
            name,
            appearance,
            boxes,
            press = { Offset(it.center.x, it.bottom - 14f * boxes.density) },
            wordsKeepInk = excerpt,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(16.dp).height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf("Rest" to { r: Rect -> boxes.rest = r }, "Pressed" to { r: Rect -> boxes.target = r }).forEach { (label, onBounds) ->
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Caption(label)
                        Box(Modifier.weight(1f, fill = true).onGloballyPositioned { onBounds(it.boundsInRoot()) }) {
                            ArtifactsHomeTile(
                                row = row,
                                readerId = "u1",
                                serverName = "Northwind Labs",
                                byOpened = false,
                                dimmed = false,
                                settledEnabled = true,
                                settling = false,
                                onOpen = {},
                                onCopyLink = null,
                                onSetSettled = null,
                                fillHeight = true,
                                modifier = Modifier.fillMaxHeight(),
                                cover = { r, d, c -> ArtifactsHomeTileCover(r, d, c) },
                            )
                        }
                    }
                }
            }
        }
    }

    /**
     * Renders [content], holds a finger down at [press] (of the pressed copy's bounds) and draws
     * that frame, then lifts it as a cancel (no click, no long press). Asserts the cover's middle
     * differs between the rest and the pressed copy, and verifies or records the golden. With
     * [wordsKeepInk] (an excerpt cover), also asserts a pixel of the words' ink is the same in both.
     */
    private fun pressAndCapture(
        name: String,
        appearance: RaftAppAppearance,
        boxes: PressBoxes,
        press: (Rect) -> Offset,
        wordsKeepInk: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        build.raft.app.image.raftInstallImageLoader()
        var pressed: Bitmap? = null
        val reader =
            object : ArtifactScreenshotReader {
                override fun kept(cardId: String, fileId: String): ByteArray = fileId.encodeToByteArray()

                override suspend fun read(cardId: String, fileId: String): ByteArray? = awaitCancellation()
            }
        val timeContext = RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = raftEpochDayForDate(2026, 11, 18), nowEpochMillis = Now)
        RaftRobolectricScreenshot.render(
            appearance,
            activities,
            interact = { view ->
                val at = press(boxes.target)
                touch(view, MotionEvent.ACTION_DOWN, at)
                // A few frames: the press shows at once, well before the long-press timeout.
                repeat(6) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
                pressed = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(android.graphics.Canvas(it)) }
                touch(view, MotionEvent.ACTION_CANCEL, at)
            },
            content = {
                CompositionLocalProvider(
                    LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext),
                    LocalInspectionMode provides true,
                    LocalAsyncImagePreviewHandler provides CoverPressPreviewHandler,
                    LocalArtifactScreenshotReader provides reader,
                ) {
                    RaftDesignSystemTheme {
                        boxes.density = LocalDensity.current.density
                        Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) { content() }
                    }
                }
            },
        ) { _, _ -> }
        val bitmap = requireNotNull(pressed)
        RaftRobolectricScreenshot.verifyOrRecord(name, bitmap, File(ReportDir))
        val probe: (Rect) -> Int = { if (wordsKeepInk) excerptFillProbe(bitmap, it, boxes.density) else coverProbe(bitmap, it) }
        assertNotEquals(
            probe(boxes.rest),
            probe(boxes.target),
            "$name: the cover shows no press when the card is pressed",
        )
        if (wordsKeepInk) {
            val (dx, dy) = inkOffset(bitmap, boxes.rest, boxes.density)
            assertEquals(
                bitmap.getPixel((boxes.rest.left + dx).toInt(), (boxes.rest.top + dy).toInt()),
                bitmap.getPixel((boxes.target.left + dx).toInt(), (boxes.target.top + dy).toInt()),
                "$name: the excerpt's words are tinted by the press; only the fill under them should be",
            )
        }
    }

    /**
     * Where the words' ink is in the resting copy of an excerpt cover, relative to [box]: the pixel
     * farthest in colour from the cover's fill ([coverProbe]) among the opening lines (above the
     * fade, left of a corner badge). A glyph's solid core, so anti-aliasing plays no part.
     */
    private fun inkOffset(bitmap: Bitmap, box: Rect, density: Float): Pair<Float, Float> {
        val fill = excerptFillProbe(bitmap, box, density)
        var best = 0
        var at = 0f to 0f
        var y = 8f * density
        while (y < box.width * 0.3f) {
            var x = box.width * 0.04f
            while (x < box.width * 0.7f) {
                val pixel = bitmap.getPixel((box.left + x).toInt(), (box.top + y).toInt())
                val distance =
                    abs(((pixel shr 16) and 0xFF) - ((fill shr 16) and 0xFF)) +
                        abs(((pixel shr 8) and 0xFF) - ((fill shr 8) and 0xFF)) +
                        abs((pixel and 0xFF) - (fill and 0xFF))
                if (distance > best) {
                    best = distance
                    at = x to y
                }
                x += 1f
            }
            y += 1f
        }
        check(best > 200) { "no ink found in the excerpt cover (best colour distance $best)" }
        return at
    }

    /** A pixel in the cover: a third of the way down a home tile, mid-height of a message card. */
    private fun coverProbe(bitmap: Bitmap, box: Rect): Int {
        val y = if (box.height > box.width) box.top + box.width * 0.3f else box.top + box.height * 0.5f
        return bitmap.getPixel((box.left + box.width * 0.5f).toInt(), y.toInt())
    }

    /** A pixel of an excerpt cover's fill, with no words on it: in its 12dp top padding, mid-width. */
    private fun excerptFillProbe(bitmap: Bitmap, box: Rect, density: Float): Int =
        bitmap.getPixel((box.left + box.width * 0.5f).toInt(), (box.top + 5f * density).toInt())

    private companion object {
        const val ReportDir = "build/reports/home-screenshots"
        const val ShotFile = "of_tile_shot"
        const val Now = 1_794_996_000_000L
    }
}

private class PressBoxes {
    var rest: Rect = Rect.Zero
    var target: Rect = Rect.Zero
    var density: Float = 1f
}

@Composable
private fun Caption(text: String) {
    RaftText(
        text,
        style = RaftTheme.typography.caption,
        color = RaftTheme.colors.foregroundHint,
        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp),
    )
}

/** The tile fixture page for screenshots; a flat image with a band for a publisher cover (`assets/cover.png`). */
@OptIn(ExperimentalCoilApi::class)
private val CoverPressPreviewHandler =
    AsyncImagePreviewHandler { imageLoader, request ->
        val file = (request.data as? ByteArray)?.decodeToString()
        if (file != null && file.endsWith("assets/cover.png")) {
            val bitmap = Bitmap.createBitmap(1200, 630, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFF4C98E.toInt()) }
            android.graphics.Canvas(bitmap).drawRect(80f, 160f, 700f, 260f, android.graphics.Paint().apply { color = 0xFF5F3A1F.toInt() })
            val image = bitmap.asImage()
            AsyncImagePainter.State.Success(image.asPainter(request.context), SuccessResult(image, request))
        } else {
            TileScreenshotPreviewHandler.handle(imageLoader, request)
        }
    }

private fun touch(view: View, action: Int, point: Offset) {
    val now = SystemClock.uptimeMillis()
    val properties = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
    val coords = arrayOf(MotionEvent.PointerCoords().apply { x = point.x; y = point.y })
    val event = MotionEvent.obtain(now, now, action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    view.dispatchTouchEvent(event)
    event.recycle()
}
