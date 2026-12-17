package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftAppFontScaleLarge
import build.raft.app.data.RaftAppFontScaleSmall
import build.raft.app.data.RaftAppFontSizeRuntime
import build.raft.app.data.RaftAppFontSizeStorageKey
import build.raft.app.data.RaftProvideAppFontScale
import build.raft.app.data.ScreenError
import build.raft.app.data.ScreenLoadState
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.settings.LocalSettingsAppearancePreviewTimeLabel
import build.raft.app.settings.SettingsAppearanceContent
import build.raft.app.thread.rememberRaftMessageBodyTextStyle
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Verifies whole-app device-local font size scaling (#proj-mobile:#712):
 * - Changing Small / Medium / Large in Settings › Appearance updates root `LocalDensity.fontScale`
 *   live (multiplying cleanly with system `fontScale`, keeping `density` unchanged) with zero
 *   network calls and working offline.
 * - Nested [RaftProvideAppFontScale] never double-multiplies `fontScale`.
 * - Message body text stays at base `RaftType.Body` (no separate +/-2sp override -> no double-scaling).
 * - Modal overlays ([RaftWindowDialog]) inherit the scaled `LocalDensity.fontScale`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
class SettingsAppearanceAppFontScaleUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class MemoryStore : SharedPreferenceStore {
        private val values = mutableMapOf<String, String?>()

        override fun getString(key: String): String? = values[key]

        override fun putString(key: String, value: String?) {
            values[key] = value
        }
    }

    private lateinit var store: MemoryStore

    @BeforeTest
    fun setUp() {
        store = MemoryStore()
        RaftAppFontSizeRuntime.resetForTest(store)
    }

    @AfterTest
    fun tearDown() {
        RaftAppFontSizeRuntime.resetForTest(null)
    }

    @Test
    fun appearancePickerUpdatesRootFontScaleLiveOfflineWithoutDoubleScalingMessageBody() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val systemDensity = Density(density = 2f, fontScale = 1.2f)
            var rootDensity: Density? = null
            var nestedDensity: Density? = null
            var messageBodyFontSize: TextUnit? = null
            var expectedBaseBodyFontSize: TextUnit? = null
            var networkSaveCalls = 0

            setContent {
                CompositionLocalProvider(
                    LocalDensity provides systemDensity,
                    LocalSettingsAppearancePreviewTimeLabel provides "20:30",
                ) {
                    RaftProvideAppFontScale {
                        rootDensity = LocalDensity.current
                        RaftDesignSystemTheme {
                            expectedBaseBodyFontSize = RaftType.Body.fontSize
                            messageBodyFontSize = rememberRaftMessageBodyTextStyle(null).fontSize
                            // Simulate a nested RaftPagerHost / RaftChildPage: must not double-scale.
                            RaftProvideAppFontScale {
                                nestedDensity = LocalDensity.current
                            }
                            val selectedKey = RaftAppFontSizeRuntime.observeSelectedKey()
                            SettingsAppearanceContent(
                                // Offline / failed /auth/me load: font size picker still works locally.
                                state = ScreenLoadState.Error(ScreenError("offline", retryable = true)),
                                actionState = null,
                                fontSizeDraft = selectedKey,
                                bottomContentPadding = 16.dp,
                                onFontSizeDraftChange = { RaftAppFontSizeRuntime.select(it) },
                                onSave = { networkSaveCalls += 1 },
                                onRetry = {},
                                showModeCard = false,
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // Medium (default): 1.0x multiplier, exact host Density preserved.
            assertEquals(2f, assertNotNull(rootDensity).density)
            assertFloatNear(1.2f, assertNotNull(rootDensity).fontScale)
            assertFloatNear(assertNotNull(rootDensity).fontScale, assertNotNull(nestedDensity).fontScale)
            assertEquals(expectedBaseBodyFontSize, messageBodyFontSize)
            assertEquals(0, networkSaveCalls)

            // Switch to Large: whole-app fontScale multiplies cleanly, zero double-scaling, persisted locally.
            onNodeWithText("Large").performClick()
            waitForIdle()

            assertEquals("lg", RaftAppFontSizeRuntime.selectedKey)
            assertEquals("lg", store.getString(RaftAppFontSizeStorageKey))
            assertEquals(2f, assertNotNull(rootDensity).density)
            assertFloatNear(1.2f * RaftAppFontScaleLarge, assertNotNull(rootDensity).fontScale)
            assertFloatNear(assertNotNull(rootDensity).fontScale, assertNotNull(nestedDensity).fontScale)
            assertEquals(expectedBaseBodyFontSize, messageBodyFontSize, "message body must not add a second +2sp step")
            assertEquals(0, networkSaveCalls)

            // Switch to Small.
            onNodeWithText("Small").performClick()
            waitForIdle()

            assertEquals("sm", RaftAppFontSizeRuntime.selectedKey)
            assertEquals("sm", store.getString(RaftAppFontSizeStorageKey))
            assertEquals(2f, assertNotNull(rootDensity).density)
            assertFloatNear(1.2f * RaftAppFontScaleSmall, assertNotNull(rootDensity).fontScale)
            assertFloatNear(assertNotNull(rootDensity).fontScale, assertNotNull(nestedDensity).fontScale)
            assertEquals(expectedBaseBodyFontSize, messageBodyFontSize, "message body must not add a second -2sp step")
            assertEquals(0, networkSaveCalls)

            // Switch back to Medium.
            onNodeWithText("Medium").performClick()
            waitForIdle()

            assertEquals("md", RaftAppFontSizeRuntime.selectedKey)
            assertFloatNear(1.2f, assertNotNull(rootDensity).fontScale)
            assertEquals(0, networkSaveCalls)
        }

    @Test
    fun modalDialogInheritsScaledRootDensityFontScale() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var modalDensity: Density? = null
            var nestedModalDensity: Density? = null

            setContent {
                CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.0f)) {
                    RaftProvideAppFontScale {
                        RaftDesignSystemTheme {
                            Modal(onWillDismiss = {}) {
                                modalDensity = LocalDensity.current
                                // Nested theme inside modal must never double-scale.
                                RaftDesignSystemTheme {
                                    nestedModalDensity = LocalDensity.current
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()

            assertEquals(2f, assertNotNull(modalDensity).density)
            assertFloatNear(1.0f, assertNotNull(modalDensity).fontScale)
            assertFloatNear(1.0f, assertNotNull(nestedModalDensity).fontScale)

            runOnIdle { RaftAppFontSizeRuntime.select("lg") }
            waitForIdle()

            assertEquals(2f, assertNotNull(modalDensity).density)
            assertFloatNear(RaftAppFontScaleLarge, assertNotNull(modalDensity).fontScale)
            assertFloatNear(RaftAppFontScaleLarge, assertNotNull(nestedModalDensity).fontScale)
        }

    private fun assertFloatNear(expected: Float, actual: Float, tolerance: Float = 1e-4f) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "expected $expected (+/- $tolerance) but was $actual",
        )
    }
}
