package build.raft.app.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPanelBackHeader
import build.raft.app.RaftTopPageHeader
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.shell.RaftPaneContextColumnHead
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies [LocalRaftPaneContext] top-bar chrome behavior in real compositions for
 * [RaftTopPageHeader], [RaftPanelBackHeader], and [RaftPaneContextColumnHead] (#proj-mobile:#774 PR 2).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h844dp-xxhdpi")
class RaftPaneContextHeaderUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun supportingDepthOneShowsCloseOnlyAndDepthTwoShowsBackAndClose() =
        runRobolectricComposeUiTest {
            var backs = 0
            var closes = 0
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = 1,
                                topBarCleared = true,
                                onNavigateBack = { fail("depth 1 supporting pane has no back") },
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftTopPageHeader(title = "Channel details", onBack = { backs += 1 })
                    }
                }
            }
            onNodeWithText("Channel details").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(0 to 1, backs to closes) }
        }

    @Test
    fun supportingDepthTwoShowsLeadingBackAndTrailingClose() =
        runRobolectricComposeUiTest {
            var backs = 0
            var closes = 0
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = 2,
                                topBarCleared = true,
                                onNavigateBack = { backs += 1 },
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftPanelBackHeader(
                            title = "Members",
                            subtitle = null,
                            onBack = { backs += 1 },
                        )
                    }
                }
            }
            onNodeWithText("Members").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1 to 0, backs to closes) }
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1 to 1, backs to closes) }
        }

    @Test
    fun detailSubStackRootHidesBothBackAndClose() =
        runRobolectricComposeUiTest {
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.DetailSubStack,
                                depth = 1,
                                topBarCleared = true,
                                onNavigateBack = { fail("detail root has no back") },
                                onClosePane = { fail("detail pane cannot be closed") },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftTopPageHeader(title = "Feedback", onBack = { fail("detail root has no back") })
                    }
                }
            }
            onNodeWithText("Feedback").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertDoesNotExist()
        }

    @Test
    fun detailSubStackChildShowsOnlyBackAndNeverClose() =
        runRobolectricComposeUiTest {
            var backs = 0
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.DetailSubStack,
                                depth = 2,
                                topBarCleared = true,
                                onNavigateBack = { backs += 1 },
                                onClosePane = { fail("detail pane cannot be closed") },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftTopPageHeader(title = "Submit feedback", onBack = { backs += 1 })
                    }
                }
            }
            onNodeWithText("Submit feedback").assertIsDisplayed()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1, backs) }
        }

    @Test
    fun columnHeadPlacesBackInsideLeadSlotAlongsideCollapseChevron() =
        runRobolectricComposeUiTest {
            var collapses = 0
            var backs = 0
            var closes = 0
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = 2,
                                topBarCleared = true,
                                onNavigateBack = { backs += 1 },
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftPaneContextColumnHead(
                            title = "Members",
                            cellId = "details",
                            closeLabel = "Close Details",
                            collapseLead = {
                                RaftIconButton(
                                    onClick = { collapses += 1 },
                                    tooltip = "Collapse Details",
                                    variant = RaftButtonVariant.Ghost,
                                    size = RaftIconButtonSize.Lg,
                                    modifier = Modifier.testTag("testCollapseLead"),
                                ) {
                                    RaftSlotIcon(RaftLucideIconName.ChevronDown)
                                }
                            },
                        )
                    }
                }
            }
            onNodeWithText("Members").assertIsDisplayed()
            onNodeWithTag("testCollapseLead").assertIsDisplayed().performClick()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            onNodeWithContentDescription("Close Details").assertIsDisplayed().performClick()
            runOnIdle {
                assertEquals(1, collapses)
                assertEquals(1, backs)
                assertEquals(1, closes)
            }
        }
}

@Composable
private fun Host(content: @Composable () -> Unit) {
    val pager =
        remember {
            object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
        }
    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
        RaftDesignSystemTheme { content() }
    }
}
