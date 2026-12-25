package build.raft.app

import build.raft.designsystem.theme.RaftControlMetrics
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.formatRaftTimestampLabel
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.key
import kotlinx.coroutines.CompletableDeferred
import build.raft.designsystem.components.LocalRaftFrameInsets
import build.raft.designsystem.components.LocalRaftWindowTitleBar
import build.raft.designsystem.components.RaftFrameInsets
import build.raft.designsystem.components.RaftWindowTitleBar
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeDown
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The desktop / wide image lightbox on a real composition: Left / Right step through the
 * conversation's images and stop at its ends, Escape closes, a click on the backdrop or on the
 * page outside the image closes, a click on the image does not. On a tablet (#305) it has the phone
 * viewer's Save to Photos with any input, and by touch its swipe down to close.
 * Window: a 1280x800dp desktop.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
class RaftImageLightboxUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class Calls {
        var dismissed = 0
        val downloads = mutableListOf<String>()
        val photoSaves = mutableListOf<String>()
    }

    private fun ComposeUiTest.showLightbox(
        calls: Calls,
        index: Int = 0,
        items: List<RaftImageLightboxItem> = lightboxFixtureItems,
        frameInsets: RaftFrameInsets = RaftFrameInsets.Zero,
        topSafeArea: Dp = 0.dp,
        timeContext: RaftTimeContext? = null,
        titleBar: RaftWindowTitleBar = RaftWindowTitleBar.None,
        // The input in use, pinned for the lightbox (as the app's theme provides it); null: unpinned.
        pointerInput: State<RaftPointerInput>? = null,
        download: Boolean = true,
        resolveFullUrl: suspend (String) -> String? = { null },
    ) {
        // Compose string resources read the app context through the shared SQLDelight holder.
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        setContent {
            val content: @Composable () -> Unit = {
                CompositionLocalProvider(
                    LocalRaftFrameInsets provides frameInsets,
                    LocalRaftWindowTitleBar provides titleBar,
                    LocalRaftTimeContextProvider provides timeContext?.let { RaftTimeContextProvider(it) }
                ) {
                    RaftImageLightboxContent(
                        request = RaftImageLightboxRequest(items, index),
                        resolveFullUrl = resolveFullUrl,
                        onDismiss = { calls.dismissed++ },
                        onDownload = if (download) ({ calls.downloads += it.id }) else null,
                        onOpenWith = {},
                        topSafeArea = topSafeArea,
                        onSaveToPhotos = { calls.photoSaves += it.id },
                        pageImage = { item, _, onContentSize -> LightboxFixtureImage(item, onContentSize) }
                    )
                }
            }
            if (pointerInput != null) {
                RaftTheme(appearance = RaftAppearance.Light, pointerInput = pointerInput.value, content = content)
            } else {
                content()
            }
        }
        mainClock.advanceTimeBy(500)
    }

    private fun ComposeUiTest.press(key: Key) {
        onNodeWithTag(RaftImageLightboxTag).performKeyInput { pressKey(key) }
        mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun aClickBesideTheImageClosesAndOnTheImageDoesNot() =
        runRobolectricComposeUiTest {
            val calls = Calls()
            showLightbox(calls)
            // A 4:3 image fitted in the 1152x688 page leaves ~117dp of page either side of it.
            onNodeWithTag(raftImageLightboxPageTag("img-1")).performMouseInput { click(center) }
            mainClock.advanceTimeBy(1_000)
            assertEquals(0, calls.dismissed, "a click on the image must not close")
            onNodeWithTag(raftImageLightboxPageTag("img-1")).performMouseInput { click(Offset(20f, centerY)) }
            mainClock.advanceTimeBy(1_000)
            assertEquals(1, calls.dismissed)
        }

    @Test
    fun downloadActsOnTheShownImage() =
        runRobolectricComposeUiTest {
            val calls = Calls()
            showLightbox(calls)
            press(Key.DirectionRight)
            // The bar's Download button (Save to Photos sits before it where the device has photos).
            onNodeWithTagContentDescription("Download").performMouseInput { click(center) }
            mainClock.advanceTimeBy(500)
            assertEquals(listOf("img-2"), calls.downloads)
            assertEquals(0, calls.dismissed)
        }

    /** #305: a tablet opens images here, not in the phone's viewer; by touch it closes as that one does. */
    @Test
    fun aSwipeDownClosesByTouchButADragWithAMouseDoesNot() =
        runRobolectricComposeUiTest {
            val calls = Calls()
            val input = mutableStateOf(RaftPointerInput.Fine)
            showLightbox(calls, pointerInput = input)
            val page = onNodeWithTag(raftImageLightboxPageTag("img-1"))
            page.performMouseInput {
                moveTo(center)
                press()
                repeat(6) { moveBy(Offset(0f, 50f)) }
                release()
            }
            mainClock.advanceTimeBy(1_000)
            assertEquals(0, calls.dismissed, "a mouse or trackpad keeps the desktop lightbox: no swipe down")

            input.value = RaftPointerInput.Touch
            mainClock.advanceTimeBy(500)
            page.performTouchInput { swipeDown(startY = centerY - 100f, endY = centerY + 200f) }
            mainClock.advanceTimeBy(1_000)
            assertEquals(1, calls.dismissed, "by touch a swipe down on the image closes, as on a phone")
        }

    /** #305: a tablet's bar has the phone viewer's Save to Photos, for the image shown, with any input. */
    @Test
    fun saveToPhotosIsOnTheBarForTheShownImageWithATrackpadOrAFinger() =
        runRobolectricComposeUiTest {
            val calls = Calls()
            val input = mutableStateOf(RaftPointerInput.Fine)
            showLightbox(calls, pointerInput = input)
            onNodeWithTagContentDescription("Save to Photos").performMouseInput { click(center) }
            mainClock.advanceTimeBy(500)
            assertEquals(listOf("img-1"), calls.photoSaves, "a trackpad on a tablet saves to Photos too")

            input.value = RaftPointerInput.Touch
            mainClock.advanceTimeBy(500)
            press(Key.DirectionRight)
            onNodeWithTagContentDescription("Save to Photos").performTouchInput { click() }
            mainClock.advanceTimeBy(500)
            assertEquals(listOf("img-1", "img-2"), calls.photoSaves)
            assertEquals(0, calls.dismissed)
        }

    /** The macOS window title bar (#4193): the bar is the title bar's row, its items after the lights. */
    @Test
    fun underAWindowTitleBarTheBarIsItsRowAndCloseStillCloses() =
        runRobolectricComposeUiTest {
            val calls = Calls()
            showLightbox(
                calls,
                frameInsets = RaftFrameInsets(top = 48.dp),
                topSafeArea = 48.dp,
                titleBar = RaftWindowTitleBar(height = 48.dp, startInset = 70.dp)
            )
            val bar = onNodeWithTag(RaftImageLightboxTopBarTag).getBoundsInRoot()
            val sender = onNodeWithTag(RaftImageLightboxSenderTag).getBoundsInRoot()
            assertEquals(RaftControlMetrics.MobileShortHead.headHeight, bar.bottom, "one row with the title bar, not under it")
            assertTrue(sender.left >= 70.dp + 16.dp, "sender after the traffic lights: ${sender.left}")
            onNodeWithTagContentDescription("Close").performMouseInput { click(center) }
            mainClock.advanceTimeBy(500)
            assertEquals(1, calls.dismissed)
        }

    /** artin 11-03: the time read "2026-11-03T03:23:35.313Z"; it is the message header's time. */
    @Test
    fun theTimeIsTheMessageHeadersTimeNotTheWireString() =
        runRobolectricComposeUiTest {
            val wire = "2026-11-03T03:23:35.313Z"
            val context =
                RaftTimeContext(
                    localOffsetMinutes = 8 * 60,
                    todayEpochDay = raftEpochDayForDate(2026, 11, 3),
                    nowEpochMillis = 1_793_680_800_000L // 04:00Z
                )
            val items = listOf(lightboxFixtureItems.first().copy(timeLabel = wire))
            showLightbox(Calls(), items = items, timeContext = context)
            val expected = formatRaftTimestampLabel(wire, context)
            assertNotEquals(wire, expected)
            onNodeWithTag(RaftImageLightboxTimeTag).assertTextEquals(expected)
        }

    /** slock #14486: an announcement's picture opens full size here; it is no attachment, so no Download. */
    @Test
    fun anAnnouncementPictureOpensAloneWithoutDownload() =
        runRobolectricComposeUiTest {
            val source = "https://api.test/announcements/images/asset-1"
            val request = announcementImageLightboxRequest(assetId = "asset-1", alt = "New sidebar", source = source)
            assertEquals(1, request.items.size)
            assertEquals(source, request.items.single().inlinePlaceholderUrl)
            val calls = Calls()
            showLightbox(calls, items = request.items, download = false, resolveFullUrl = { source })
            onNodeWithTag(raftImageLightboxPageTag("announcement-image-asset-1")).assertExists()
            onNodeWithTagContentDescription("Download").assertDoesNotExist()
            onNodeWithTag(RaftImageLightboxCounterTag).assertDoesNotExist()
            onNodeWithTagContentDescription("Close").performMouseInput { click(center) }
            mainClock.advanceTimeBy(500)
            assertEquals(1, calls.dismissed)
        }

    /** slock #19947: an SVG opens on its 320px thumbnail, then upgrades to the server's large rasterPreviewUrl. */
    @Test
    fun svgOpensOnThumbnailThenUpgradesToServerRasterPreview() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val answer = CompletableDeferred<ThreadAttachmentOpenTarget?>()
            val requested = mutableListOf<Pair<String, Boolean>>()
            val shownById = mutableMapOf<String, String?>()
            val svgItem =
                RaftImageLightboxItem(
                    RaftThreadAttachmentItem(
                        id = "tiger.svg",
                        name = "tiger.svg",
                        mimeType = "image/svg+xml",
                        thumbnailUrl = "/thumb/tiger.svg.webp",
                    )
                )
            setContent {
                RaftImageLightboxContent(
                    request = RaftImageLightboxRequest(listOf(svgItem), 0),
                    resolveFullUrl = { null },
                    resolveTarget = { id, force ->
                        requested += id to force
                        answer.await()
                    },
                    onDismiss = {},
                    onDownload = null,
                    onOpenWith = null,
                    pageImageWithError = { item, fullUrl, onContentSize, _ ->
                        shownById[item.attachment.id] = fullUrl ?: item.attachment.thumbnailUrl
                        LightboxFixtureImage(item, onContentSize)
                    },
                )
            }
            mainClock.advanceTimeBy(500)
            assertEquals("/thumb/tiger.svg.webp", shownById["tiger.svg"])
            assertEquals(listOf("tiger.svg" to false), requested)

            answer.complete(
                ThreadAttachmentOpenTarget(
                    url = "/raw/tiger.svg",
                    expiresAt = "2999-01-01T00:00:00.000Z",
                    rasterPreviewUrl = "/large/tiger.webp",
                )
            )
            mainClock.advanceTimeBy(500)
            assertEquals("/large/tiger.webp", shownById["tiger.svg"])
        }

    /** slock #19947: SVG without a server rasterPreviewUrl keeps its thumbnail and never renders the raw SVG. */
    @Test
    fun svgKeepsThumbnailWhenServerHasNoRasterPreviewNeverRawSvg() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val shownById = mutableMapOf<String, String?>()
            val svgItem =
                RaftImageLightboxItem(
                    RaftThreadAttachmentItem(
                        id = "plain.svg",
                        name = "plain.svg",
                        mimeType = "image/svg+xml",
                        thumbnailUrl = "/thumb/plain.svg.webp",
                    )
                )
            setContent {
                RaftImageLightboxContent(
                    request = RaftImageLightboxRequest(listOf(svgItem), 0),
                    resolveFullUrl = { null },
                    resolveTarget = { _, _ -> ThreadAttachmentOpenTarget(url = "/raw/plain.svg", expiresAt = null) },
                    onDismiss = {},
                    onDownload = null,
                    onOpenWith = null,
                    pageImageWithError = { item, fullUrl, onContentSize, _ ->
                        shownById[item.attachment.id] = fullUrl ?: item.attachment.thumbnailUrl
                        LightboxFixtureImage(item, onContentSize)
                    },
                )
            }
            mainClock.advanceTimeBy(500)
            assertEquals("/thumb/plain.svg.webp", shownById["plain.svg"])
        }

    /** slock #19947: an expired cached SVG rasterPreviewUrl is refreshed before showing, never shown expired. */
    @Test
    fun svgRefreshesExpiredCachedRasterPreviewWithoutShowingExpiredUrl() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val seen = mutableListOf<String?>()
            val calls = mutableListOf<Boolean>()
            val svgItem =
                RaftImageLightboxItem(
                    RaftThreadAttachmentItem(
                        id = "old.svg",
                        name = "old.svg",
                        mimeType = "image/svg+xml",
                        thumbnailUrl = "/thumb/old.svg.webp",
                    )
                )
            setContent {
                RaftImageLightboxContent(
                    request = RaftImageLightboxRequest(listOf(svgItem), 0),
                    resolveFullUrl = { null },
                    resolveTarget = { _, forceRefresh ->
                        calls += forceRefresh
                        if (!forceRefresh) {
                            ThreadAttachmentOpenTarget(
                                url = "/raw/old.svg",
                                expiresAt = "2020-01-01T00:00:00.000Z",
                                rasterPreviewUrl = "/large/expired.webp",
                            )
                        } else {
                            ThreadAttachmentOpenTarget(
                                url = "/raw/old.svg",
                                expiresAt = "2999-01-01T00:00:00.000Z",
                                rasterPreviewUrl = "/large/fresh.webp",
                            )
                        }
                    },
                    onDismiss = {},
                    onDownload = null,
                    onOpenWith = null,
                    pageImageWithError = { item, fullUrl, onContentSize, _ ->
                        seen += (fullUrl ?: item.attachment.thumbnailUrl)
                        LightboxFixtureImage(item, onContentSize)
                    },
                )
            }
            mainClock.advanceTimeBy(500)
            assertEquals(listOf(false, true), calls)
            assertEquals("/large/fresh.webp", seen.last())
            assertTrue("/large/expired.webp" !in seen, "expired rasterPreviewUrl must never be placed over thumbnail: $seen")
        }

    /** slock #19947: a failed image's late refresh does not land on the image paged to, and paging back keeps its one retry. */
    @Test
    fun failedImageLateRefreshDoesNotLandOnPagedToImageAndKeepsRetryOnRevisit() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val firstRefresh = CompletableDeferred<ThreadAttachmentOpenTarget?>()
            val secondRefresh = CompletableDeferred<ThreadAttachmentOpenTarget?>()
            val refreshCalls = mutableListOf<String>()
            val shownById = mutableMapOf<String, String?>()
            val errorTriggers = mutableMapOf<String, (String) -> Unit>()
            val items =
                listOf(
                    RaftImageLightboxItem(
                        RaftThreadAttachmentItem(
                            id = "first.svg",
                            name = "first.svg",
                            mimeType = "image/svg+xml",
                            rasterPreviewUrl = "/large/gone.webp",
                        )
                    ),
                    RaftImageLightboxItem(
                        RaftThreadAttachmentItem(
                            id = "photo.heic",
                            name = "photo.heic",
                            mimeType = "image/heic",
                            thumbnailUrl = "/thumb/photo.heic.webp",
                        )
                    ),
                )
            setContent {
                RaftImageLightboxContent(
                    request = RaftImageLightboxRequest(items, 0),
                    resolveFullUrl = { null },
                    resolveTarget = { id, force ->
                        if (force) {
                            refreshCalls += id
                            if (refreshCalls.size == 1) firstRefresh.await() else secondRefresh.await()
                        } else {
                            null
                        }
                    },
                    onDismiss = {},
                    onDownload = null,
                    onOpenWith = null,
                    pageImageWithError = { item, fullUrl, onContentSize, onImageError ->
                        shownById[item.attachment.id] = fullUrl ?: item.attachment.thumbnailUrl
                        errorTriggers[item.attachment.id] = onImageError
                        LightboxFixtureImage(item, onContentSize)
                    },
                )
            }
            mainClock.advanceTimeBy(500)
            assertEquals("/large/gone.webp", shownById["first.svg"])
            assertEquals("/thumb/photo.heic.webp", shownById["photo.heic"])

            // Trigger load error on first.svg, then immediately page to photo.heic before refresh returns.
            errorTriggers.getValue("first.svg").invoke("/large/gone.webp")
            press(Key.DirectionRight)
            assertEquals(listOf("first.svg"), refreshCalls)

            // Late refresh finishes while user is on photo.heic: must NOT update photo.heic or first.svg.
            firstRefresh.complete(
                ThreadAttachmentOpenTarget(
                    url = "/raw/first.svg",
                    expiresAt = "2999-01-01T00:00:00.000Z",
                    rasterPreviewUrl = "/large/first-late.webp",
                )
            )
            mainClock.advanceTimeBy(500)
            assertEquals("/thumb/photo.heic.webp", shownById["photo.heic"])
            assertEquals("/large/gone.webp", shownById["first.svg"], "dropped late refresh must not mutate off-screen page")

            // Paging back to first.svg keeps its one retry: a subsequent error triggers a fresh fetch.
            press(Key.DirectionLeft)
            errorTriggers.getValue("first.svg").invoke("/large/gone.webp")
            mainClock.advanceTimeBy(500)
            assertEquals(listOf("first.svg", "first.svg"), refreshCalls)
            secondRefresh.complete(
                ThreadAttachmentOpenTarget(
                    url = "/raw/first.svg",
                    expiresAt = "2999-01-01T00:00:00.000Z",
                    rasterPreviewUrl = "/large/first-fresh.webp",
                )
            )
            mainClock.advanceTimeBy(500)
            assertEquals("/large/first-fresh.webp", shownById["first.svg"])
        }

    /** slock #19947: a HEIC carrying its thumbnail asks nothing from `/attachments/urls`. */
    @Test
    fun heicWithThumbnailDoesNotRequestAttachmentUrls() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var resolveCalls = 0
            val shownById = mutableMapOf<String, String?>()
            val heicItem =
                RaftImageLightboxItem(
                    RaftThreadAttachmentItem(
                        id = "photo.heic",
                        name = "photo.heic",
                        mimeType = "image/heic",
                        thumbnailUrl = "/thumb/photo.heic.webp",
                    )
                )
            setContent {
                RaftImageLightboxContent(
                    request = RaftImageLightboxRequest(listOf(heicItem), 0),
                    resolveFullUrl = {
                        resolveCalls += 1
                        "/raw/photo.heic"
                    },
                    resolveTarget = { _, _ ->
                        resolveCalls += 1
                        ThreadAttachmentOpenTarget(url = "/raw/photo.heic", expiresAt = null)
                    },
                    onDismiss = {},
                    onDownload = null,
                    onOpenWith = null,
                    pageImageWithError = { item, fullUrl, onContentSize, _ ->
                        shownById[item.attachment.id] = fullUrl ?: item.attachment.thumbnailUrl
                        LightboxFixtureImage(item, onContentSize)
                    },
                )
            }
            mainClock.advanceTimeBy(500)
            assertEquals("/thumb/photo.heic.webp", shownById["photo.heic"])
            assertEquals(0, resolveCalls)
        }

    private fun ComposeUiTest.onNodeWithTagContentDescription(label: String) =
        onNode(androidx.compose.ui.test.hasContentDescription(label))
}

internal val lightboxFixtureItems =
    listOf(
        RaftImageLightboxItem(
            RaftThreadAttachmentItem(id = "img-1", name = "launch-board.png", mimeType = "image/png", width = 1600, height = 1200),
            senderName = "Lagoon",
            timeLabel = "Today 14:02"
        ),
        RaftImageLightboxItem(
            RaftThreadAttachmentItem(id = "img-2", name = "lightbox.png", mimeType = "image/png", width = 1600, height = 1200),
            senderName = "Artin",
            timeLabel = "Today 14:05"
        ),
        RaftImageLightboxItem(
            RaftThreadAttachmentItem(id = "img-3", name = "pager.png", mimeType = "image/png", width = 1600, height = 1200),
            senderName = "Tenny",
            timeLabel = "Today 14:09"
        )
    )

/** A drawn 4:3 "photo" standing in for the network image, reporting its pixel size. */
@Composable
internal fun LightboxFixtureImage(item: RaftImageLightboxItem, onContentSize: (Size) -> Unit) {
    LaunchedEffect(item.attachment.id) { onContentSize(Size(1600f, 1200f)) }
    val fill =
        when (item.attachment.id) {
            "img-1" -> Color(0xFF3A7BD5)
            "img-2" -> Color(0xFFE0A030)
            else -> Color(0xFF4CAF50)
        }
    Box(Modifier.aspectRatio(4f / 3f).background(fill).testTag("lightbox_fixture_${item.attachment.id}"))
}
