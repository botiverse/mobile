package build.raft.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.RaftNavigationRailTabItem
import build.raft.app.shell.RaftSharedBottomTabBarBand
import build.raft.designsystem.theme.RaftTheme
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import coil3.compose.asPainter
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #proj-apps:#152 (raft-design#1646, AppRail "An App's monochrome icon"): an App with a
 * monochrome icon is drawn as a glyph in the item's colour, like the built-in places, on the
 * phone bar and on the wide-layout rail, light and dark.
 *
 * Each strip: a built-in place, an App glyph selected, an App glyph unselected, and an App whose
 * monochrome icon fails to load (its coloured logo instead, never an empty box).
 *
 * Coil's preview handler stands in for the network: `fixture://glyph` is a 96×96 white + alpha
 * shape in the centred 80px (as the server stores it), `fixture://logo` a coloured square, and
 * `fixture://fail` fails. Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h300dp-xxhdpi")
class AppPlaceMonochromeIconScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun placesLight() = capture("shell.app-place-monochrome-icon", RaftAppAppearance.Light)

    @Test
    fun placesDark() = capture("shell.app-place-monochrome-icon.dark", RaftAppAppearance.Dark)

    @OptIn(ExperimentalCoilApi::class)
    private fun capture(name: String, appearance: RaftAppAppearance) {
        build.raft.app.image.raftInstallImageLoader()
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalInspectionMode provides true,
                LocalAsyncImagePreviewHandler provides FixtureImages,
            ) {
                RaftDesignSystemTheme { Places() }
            }
        }
    }

    @Composable
    private fun Places() {
        Column(
            modifier = Modifier.fillMaxSize().background(RaftTheme.colors.layerFrame),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                railItems.forEach { item -> RaftNavigationRailTabItem(item = item, onSelect = {}) }
            }
            RaftSharedBottomTabBarBand(
                items = barItems,
                onSelect = {},
                modifier = Modifier.fillMaxWidth(),
                bottomSafeArea = 0.dp,
            )
        }
    }
}

private fun app(key: String, label: String, monochrome: String?, selected: Boolean = false) =
    RaftBottomTabItemPayload(
        key = key,
        label = label,
        iconName = RaftLucideIconName.Blocks,
        selected = selected,
        isAppPlace = true,
        avatarSource = "fixture://logo",
        avatarFallbackLabel = label,
        monochromeIconSource = monochrome,
    )

private val appItems =
    listOf(
        app("app:11111111-2222-4333-8444-555555555555", "Stamp", "fixture://glyph", selected = true),
        app("app:11111111-2222-4333-8444-666666666666", "Vault", "fixture://glyph"),
        app("app:11111111-2222-4333-8444-777777777777", "Linear", "fixture://fail"),
    )

private val railItems =
    listOf(RaftBottomTabItemPayload(key = "tasks", label = "Tasks", iconName = RaftLucideIconName.ListChecks)) + appItems

private val barItems =
    listOf(RaftBottomTabItemPayload(key = "home", label = "Home", iconName = RaftLucideIconName.House)) +
        appItems +
        RaftBottomTabItemPayload(key = "activity", label = "Activity", iconName = RaftLucideIconName.Bell)

/** A white + alpha shape fitted into the centred 80px of a 96px square, as the server stores it. */
private fun glyphBitmap(): Bitmap =
    Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply {
        val canvas = Canvas(this)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        canvas.drawRoundRect(RectF(8f, 8f, 88f, 48f), 10f, 10f, paint)
        paint.alpha = 160
        canvas.drawCircle(48f, 70f, 18f, paint)
    }

@OptIn(ExperimentalCoilApi::class)
private val FixtureImages =
    AsyncImagePreviewHandler { _, request ->
        val bitmap =
            when (request.data as? String) {
                "fixture://glyph" -> glyphBitmap()
                "fixture://logo" ->
                    Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF4F7BE8.toInt()) }
                else -> null
            }
        if (bitmap == null) {
            AsyncImagePainter.State.Error(null, ErrorResult(null, request, IllegalStateException("fixture: no image")))
        } else {
            val image = bitmap.asImage()
            AsyncImagePainter.State.Success(image.asPainter(request.context), SuccessResult(image, request))
        }
    }
