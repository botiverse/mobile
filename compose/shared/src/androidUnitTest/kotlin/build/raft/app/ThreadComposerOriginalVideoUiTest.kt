package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftComposerSendKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The toolbar's "Send original" box (web ComposerOriginalVideoToggle, slock#19285). */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
// Real text widths: whether the box fits beside the tools depends on them.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w300dp-h852dp-xhdpi")
class ThreadComposerOriginalVideoUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun aNarrowComposerPutsTheBoxOnItsOwnLineAboveTheToolsAndATapTicksIt() =
        runRobolectricComposeUiTest {
            RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            var video by mutableStateOf<ThreadComposerOriginalVideo?>(ThreadComposerOriginalVideo(checked = false, totalBytes = 1_000L))
            val flips = mutableListOf<Boolean?>()
            setContent {
                RaftDesignSystemTheme {
                    val portal = remember { ThreadComposerSuggestionPortalState() }
                    val expand = remember { ThreadComposerExpandState() }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        CompositionLocalProvider(
                            LocalThreadComposerSuggestionPortal provides portal,
                            LocalThreadComposerExpandState provides expand,
                        ) {
                            ThreadComposerContent(
                                surface = ThreadComposerSurface(channelId = "c1"),
                                state = ThreadComposerUiState(instanceId = "original-video-test", originalVideo = video),
                                onEvent = { action, _, checked, _ ->
                                    if (action == ThreadComposerToggleOriginalVideoAction) {
                                        flips += checked
                                        video = video?.copy(checked = checked == true)
                                    }
                                },
                                onKeyboardHeightChange = {},
                                contentPaddingTop = 0.dp,
                                contentPaddingBottom = 0.dp,
                                composerSendKeyEnabled = false,
                                attachmentPreviewEnabled = true,
                                composerSendKey = RaftComposerSendKey.Enter,
                                hardwareKeyboardConnected = false,
                            )
                        }
                    }
                }
            }
            waitForIdle()

            val box = onNodeWithTag(ThreadComposerOriginalVideoToggleTestTag).assertIsDisplayed().assertIsOff()
            val asTask = onNodeWithTag("composer-as-task-toggle").getBoundsInRoot()
            assertTrue(box.getBoundsInRoot().bottom <= asTask.top, "its own line, above the tools")

            box.performClick()
            waitForIdle()
            assertEquals(listOf<Boolean?>(true), flips)
            box.assertIsOn()

            video = null
            waitForIdle()
            onNodeWithTag(ThreadComposerOriginalVideoToggleTestTag).assertDoesNotExist()
        }
}
