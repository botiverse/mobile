package build.raft.app

import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.resources.*
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies #proj-mobile:#553: [RaftProvideTextRendering] hoists [build.raft.app.resources.RaftProvideResourceEnvironment]
 * and [LocalRaftPixelAvatarData] once per page so pushed pages share one locale and one pixel-avatar
 * StateFlow subscription instead of spawning per-call `collectAsState` coroutines.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftProvideTextRenderingHoistingUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @BeforeTest
    fun setUp() {
        RaftPixelAvatarRuntime.resetForTest()
    }

    @AfterTest
    fun tearDown() {
        RaftPixelAvatarRuntime.resetForTest()
    }

    @Test
    fun provideTextRenderingHoistsResourceEnvironmentAndPixelAvatarDataWithoutPerCallSubscriptions() =
        runRobolectricComposeUiTest {
            val baselineAvatarObservers = RaftPixelAvatarRuntime.observerCountForTest()
            val baselineLocaleObservers = StringDesc.localeTypeObserverCountForTest()
            var resourceEnvProvided = false
            var providedAvatarData: PixelAvatarData? = null
            var observedAvatarData: PixelAvatarData? = null

            setContent {
                RaftProvideTextRendering {
                    val envProvided = isRaftResourceEnvironmentProvided()
                    val localAvatar = LocalRaftPixelAvatarData.current
                    var latestObserved: PixelAvatarData? = null
                    // Many stringResource + observeCurrent calls under one RaftProvideTextRendering
                    // (plus a nested RaftDesignSystemTheme) must share the single hoisted observer.
                    repeat(12) {
                        stringResource(Res.string.common_copy)
                        latestObserved = RaftPixelAvatarRuntime.observeCurrent()
                    }
                    RaftDesignSystemTheme {
                        repeat(4) {
                            stringResource(Res.string.common_copy)
                            latestObserved = RaftPixelAvatarRuntime.observeCurrent()
                        }
                    }
                    val version = latestObserved?.version ?: -1
                    SideEffect {
                        resourceEnvProvided = envProvided
                        providedAvatarData = localAvatar
                        observedAvatarData = latestObserved
                    }
                    Text("v=$version", modifier = Modifier.testTag(TAG))
                }
            }

            val bundled = RaftPixelAvatarRuntime.bundled
            waitForIdle()

            assertTrue(resourceEnvProvided, "RaftProvideTextRendering must populate LocalRaftResourceEnvironment")
            assertNotNull(providedAvatarData, "RaftProvideTextRendering must populate LocalRaftPixelAvatarData")
            assertSame(providedAvatarData, observedAvatarData, "observeCurrent must read the provided LocalRaftPixelAvatarData")
            assertEquals(
                1,
                RaftPixelAvatarRuntime.observerCountForTest() - baselineAvatarObservers,
                "16 observeCurrent() calls + nested RaftDesignSystemTheme must share 1 pixel-avatar flow observer",
            )
            assertEquals(
                1,
                StringDesc.localeTypeObserverCountForTest() - baselineLocaleObservers,
                "16 stringResource() calls + nested RaftDesignSystemTheme must share 1 localeType flow observer",
            )
            onNodeWithTag(TAG).assertTextEquals("v=${bundled.version}")

            // A background pixel-avatar update still recomposes descendants reading observeCurrent().
            val nextVersion = bundled.version + 1
            runOnIdle {
                RaftPixelAvatarRuntime.applyParsed(
                    PixelAvatarData(
                        version = nextVersion,
                        palette = bundled.palette,
                        paletteArgb = bundled.paletteArgb,
                        specs = bundled.specs,
                        reservedKeys = bundled.reservedKeys,
                        defaultKey = bundled.defaultKey,
                        series = bundled.series,
                    ),
                    source = "test-hoisted",
                )
            }
            waitForIdle()
            onNodeWithTag(TAG).assertTextEquals("v=$nextVersion")
            assertEquals(nextVersion, providedAvatarData?.version)
            assertSame(providedAvatarData, observedAvatarData)
            assertEquals(1, RaftPixelAvatarRuntime.observerCountForTest() - baselineAvatarObservers)
        }

    private companion object {
        const val TAG = "hoist_status"
    }
}
