package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftDialogSheetBodyLink
import build.raft.designsystem.components.RaftDialogSheetCenteredSurface
import build.raft.designsystem.components.RaftDialogSheetFooterLinkChevronTag
import build.raft.designsystem.components.RaftDialogSheetFooterLinkOrTag
import build.raft.designsystem.components.RaftDialogSheetLink
import build.raft.designsystem.components.RaftDialogSheetSurface
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftStrings
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phone sheet "go somewhere else" footer navigation row (`footerLink`, raft-design #1645 /
 * slock #18700) vs plain secondary body action button ([RaftDialogSheetBodyLink]) and centred
 * dialog muted footer link ([RaftDialogSheetCenteredSurface]).
 */
@OptIn(ExperimentalTestApi::class)
class RaftDialogSheetFooterLinkTest {
    @Test
    fun phoneSheetFooterLinkRendersOrSeparatorLeadingIconLeftAlignedLabelAndTrailingChevron() =
        runComposeUiTest {
            var clicks = 0
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    Box(Modifier.width(360.dp)) {
                        RaftDialogSheetSurface(
                            title = "Invite people",
                            commitLabel = "Next",
                            onCommit = {},
                            onClose = {},
                            footerLink =
                                RaftDialogSheetLink(
                                    label = "Connect your other servers",
                                    onClick = { clicks++ },
                                    testTag = "connect-servers",
                                    icon = {
                                        RaftGlyphIcon(
                                            RaftGlyph.Cpu,
                                            modifier = Modifier.testTag("leading-icon"),
                                            size = 16.dp,
                                        )
                                    },
                                ),
                        ) {}
                    }
                }
            }
            val orBounds = onNodeWithTag(RaftDialogSheetFooterLinkOrTag).getBoundsInRoot()
            val rowBounds = onNodeWithTag("connect-servers").getBoundsInRoot()
            val iconBounds = onNodeWithTag("leading-icon", useUnmergedTree = true).getBoundsInRoot()
            val labelBounds = onNodeWithText("Connect your other servers", useUnmergedTree = true).getBoundsInRoot()
            val chevronBounds = onNodeWithTag(RaftDialogSheetFooterLinkChevronTag, useUnmergedTree = true).getBoundsInRoot()

            onNodeWithText("or").assertExists()
            assertTrue(orBounds.bottom <= rowBounds.top, "the 'or' separator sits above the navigation row")
            assertTrue(iconBounds.right <= labelBounds.left, "the leading icon sits before the label")
            val rowMid = (rowBounds.left + rowBounds.right) / 2
            assertTrue(labelBounds.left < rowMid, "the label is left-aligned")
            assertTrue(labelBounds.right <= chevronBounds.left, "the trailing chevron sits after the label")
            assertTrue(chevronBounds.left > rowMid, "the trailing chevron sits at the end of the row")

            onNodeWithTag("connect-servers").performClick()
            assertEquals(1, clicks)
        }

    @Test
    fun phoneSheetFooterLinkUsesLocalizedOrAndRespectsDividerLabelOverride() =
        runComposeUiTest {
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    CompositionLocalProvider(LocalRaftStrings provides RaftStrings(dialogSheetOr = "或者")) {
                        Box(Modifier.width(360.dp)) {
                            RaftDialogSheetSurface(
                                title = "Invite people",
                                commitLabel = "Next",
                                onCommit = {},
                                onClose = {},
                                footerLink =
                                    RaftDialogSheetLink(
                                        label = "连接你的其他服务器",
                                        onClick = {},
                                        testTag = "connect-servers",
                                    ),
                            ) {}
                        }
                    }
                }
            }
            onNodeWithText("或者").assertExists()
            onNodeWithTag(RaftDialogSheetFooterLinkOrTag).assertExists()
        }

    @Test
    fun phoneSheetFooterLinkDividerLabelOverridesLocalRaftStrings() =
        runComposeUiTest {
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    CompositionLocalProvider(LocalRaftStrings provides RaftStrings(dialogSheetOr = "或者")) {
                        Box(Modifier.width(360.dp)) {
                            RaftDialogSheetSurface(
                                title = "Invite people",
                                commitLabel = "Next",
                                onCommit = {},
                                onClose = {},
                                footerLink =
                                    RaftDialogSheetLink(
                                        label = "Switch flow",
                                        onClick = {},
                                        dividerLabel = "Alternatively",
                                    ),
                            ) {}
                        }
                    }
                }
            }
            onNodeWithText("Alternatively").assertExists()
            onNodeWithText("或者").assertDoesNotExist()
        }

    @Test
    fun phoneSheetFooterLinkDisabledBlocksClicks() =
        runComposeUiTest {
            var clicks = 0
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    Box(Modifier.width(360.dp)) {
                        RaftDialogSheetSurface(
                            title = "Invite people",
                            commitLabel = "Next",
                            onCommit = {},
                            onClose = {},
                            footerLink =
                                RaftDialogSheetLink(
                                    label = "Connect your other servers",
                                    onClick = { clicks++ },
                                    enabled = false,
                                    testTag = "connect-servers",
                                ),
                        ) {}
                    }
                }
            }
            onNodeWithTag("connect-servers").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled))
            onNodeWithTag("connect-servers").performClick()
            assertEquals(0, clicks)
        }

    @Test
    fun bodyLinkStaysPlainActionButtonWithoutOrSeparatorOrChevron() =
        runComposeUiTest {
            var clicks = 0
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    Box(Modifier.width(360.dp)) {
                        RaftDialogSheetSurface(
                            title = "Confirm migration",
                            commitLabel = "Confirm",
                            onCommit = {},
                            onClose = {},
                        ) {
                            RaftDialogSheetBodyLink(
                                RaftDialogSheetLink(
                                    label = "Withdraw",
                                    onClick = { clicks++ },
                                    testTag = "withdraw",
                                ),
                            )
                        }
                    }
                }
            }
            onNodeWithTag(RaftDialogSheetFooterLinkOrTag).assertDoesNotExist()
            onNodeWithTag(RaftDialogSheetFooterLinkChevronTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("withdraw").performClick()
            assertEquals(1, clicks)
        }

    @Test
    fun centeredDialogFooterLinkStaysMutedTextLinkWithoutOrSeparatorOrChevron() =
        runComposeUiTest {
            var clicks = 0
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    RaftDialogSheetCenteredSurface(
                        title = "Invite people",
                        commitLabel = "Next",
                        onCommit = {},
                        onClose = {},
                        modifier = Modifier.width(448.dp),
                        footerLink =
                            RaftDialogSheetLink(
                                label = "Connect your other servers",
                                onClick = { clicks++ },
                                testTag = "connect-servers",
                                icon = {
                                    RaftGlyphIcon(
                                        RaftGlyph.Cpu,
                                        modifier = Modifier.testTag("leading-icon"),
                                        size = 16.dp,
                                    )
                                },
                            ),
                    ) {}
                }
            }
            onNodeWithTag(RaftDialogSheetFooterLinkOrTag).assertDoesNotExist()
            onNodeWithTag(RaftDialogSheetFooterLinkChevronTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("leading-icon", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("connect-servers").performClick()
            assertEquals(1, clicks)
        }
}
