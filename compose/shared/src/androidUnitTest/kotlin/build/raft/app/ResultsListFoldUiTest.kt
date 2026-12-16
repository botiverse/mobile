package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.RaftListPaneKind
import build.raft.app.shell.LocalRaftResultsListFoldBack
import build.raft.app.shell.RaftAdaptiveListDetailSplit
import build.raft.app.shell.RaftListPaneWidths
import build.raft.app.shell.raftResultsListFallbackRowMinDp
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * `#proj-mobile:#698` / `rd#1684` / `slock#19288`: Activity / Search results list folding on
 * iPad Mini portrait (744×1133 touch) and narrow fine-pointer Artifact (800×600).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResultsListFoldUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    @Config(sdk = [34], qualifiers = "w744dp-h1133dp-mdpi")
    fun ipadMiniPortraitTouchFoldsActivityListOnSelectionAndRestoresViaBackWithoutSavingPreference() =
        runRobolectricComposeUiTest {
            val kv = InMemoryRaftKeyValueStore()
            val widths = RaftListPaneWidths(KeyValueChatLayoutPreferenceStore(kv))
            var selected by mutableStateOf(false)
            var foldedReported by mutableStateOf(false)
            var detailWidthDp = 0f
            var backActionSeen: (() -> Unit)? = null

            setContent {
                Host(pointerInput = RaftPointerInput.Touch) {
                    RaftAdaptiveListDetailSplit(
                        kind = RaftListPaneKind.List,
                        widths = widths,
                        dualPane = true,
                        active = true,
                        hasSelection = selected,
                        detailBottomInset = 0.dp,
                        resultsListFold = true,
                        detailMainMinDp = raftResultsListFallbackRowMinDp(isArtifactDetail = false),
                        onResultsListFoldedChange = { foldedReported = it },
                        onFoldBack = { selected = false },
                        listPane = {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .testTag("results-list-row")
                                    .raftClickable(onClick = { selected = true })
                            ) {
                                RaftText("Activity Row")
                            }
                        },
                        detailPane = { modifier ->
                            val density = LocalDensity.current
                            val foldBack = LocalRaftResultsListFoldBack.current
                            backActionSeen = foldBack
                            Box(
                                modifier
                                    .testTag("results-detail-pane")
                                    .onSizeChanged { detailWidthDp = with(density) { it.width.toDp().value } }
                            ) {
                                if (foldBack != null) {
                                    Box(Modifier.testTag("results-fold-back").raftClickable(onClick = foldBack)) {
                                        RaftText("Back")
                                    }
                                }
                            }
                        },
                    )
                }
            }

            waitForIdle()
            assertFalse(foldedReported, "Nothing open: list stays visible")
            onNodeWithTag("results-list-row").assertExists().performClick()
            waitForIdle()

            assertTrue(foldedReported, "iPad Mini portrait touch must fold Activity list when an item opens")
            assertNotNull(backActionSeen, "Opened item head must receive Back when list is folded")
            assertTrue(detailWidthDp >= 740f, "Detail pane should span full width (was ${detailWidthDp}dp)")
            assertNull(kv.getString("mobile:activity_list_hidden"), "Fold is layout state, never saved")

            onNodeWithTag("results-fold-back").assertExists().performClick()
            waitForIdle()
            assertFalse(selected)
            assertFalse(foldedReported, "Returning via Back must unfold the Activity list immediately")
            onNodeWithTag("results-list-row").assertExists()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w790dp-h600dp-mdpi")
    fun finePointerNarrowWindowFoldsForDirectArtifact480ButKeepsListForThread360() =
        runRobolectricComposeUiTest {
            val widths = RaftListPaneWidths(KeyValueChatLayoutPreferenceStore(InMemoryRaftKeyValueStore()))
            var isArtifact by mutableStateOf(true)
            var foldedReported by mutableStateOf(false)

            setContent {
                Host(pointerInput = RaftPointerInput.Fine) {
                    RaftAdaptiveListDetailSplit(
                        kind = RaftListPaneKind.List,
                        widths = widths,
                        dualPane = true,
                        active = true,
                        hasSelection = true,
                        detailBottomInset = 0.dp,
                        resultsListFold = true,
                        detailMainMinDp = raftResultsListFallbackRowMinDp(isArtifactDetail = isArtifact),
                        onResultsListFoldedChange = { foldedReported = it },
                        onFoldBack = {},
                        listPane = { Box(Modifier.fillMaxSize().testTag("results-list-pane")) },
                        detailPane = { modifier -> Box(modifier.testTag("results-detail-pane")) },
                    )
                }
            }

            waitForIdle()
            // 790 - 1 (divider) = 789; 789 - 320 = 469 < 480 (Artifact min) -> folds.
            assertTrue(foldedReported, "790dp fine-pointer window must fold list for a direct Artifact (480dp min)")

            isArtifact = false
            waitForIdle()
            // 789 - 320 = 469 >= 360 (Thread/Task min) -> stands side-by-side.
            assertFalse(foldedReported, "790dp fine-pointer window keeps list beside a thread/task (360dp min)")
        }

    @Composable
    private fun Host(
        pointerInput: RaftPointerInput,
        content: @Composable () -> Unit,
    ) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftTheme(
                appearance = RaftAppearance.Light,
                scale = RaftScale.Wide,
                pointerInput = pointerInput,
                content = content,
            )
        }
    }
}
