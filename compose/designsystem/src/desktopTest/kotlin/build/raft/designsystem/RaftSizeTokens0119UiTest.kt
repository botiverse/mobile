package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftFitToolbar
import build.raft.designsystem.components.RaftFitToolbarChoice
import build.raft.designsystem.components.RaftFitToolbarOption
import build.raft.designsystem.components.RaftFitToolbarPrimary
import build.raft.designsystem.components.RaftFitToolbarView
import build.raft.designsystem.components.RaftFitToolbarViewOption
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.RaftPickerTriggerSize
import build.raft.designsystem.components.RaftTaskStatus
import build.raft.designsystem.components.RaftTaskStatusBadge
import build.raft.designsystem.components.RaftTaskStatusBadgeSize
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rendered-layout verification of raft-ui 0.117.0..0.119.1 size tokens (#proj-mobile:#620):
 * - [RaftFitToolbar] heights across Touch (49 / 89), Wide+Fine desktop (44 / 86), and
 *   Compact+Fine narrow mouse windows (49 / 89);
 * - [RaftListRow] Default touch floor (56dp) vs fine no-floor + 8dp vertical inset;
 * - Compact chips & badges ([RaftBadge], [RaftTaskStatusBadge], [RaftPickerTriggerButton] Chip,
 *   [RaftButton] Compact): 22dp on touch, 20dp on wide desktop.
 */
@OptIn(ExperimentalTestApi::class)
class RaftSizeTokens0119UiTest {
    @Test
    fun fitToolbarMeasuredHeightsMatchTouchDesktopAndNarrowMouseTokens() =
        runComposeUiTest {
            setContent {
                Column {
                    // Phone / Touch: 1-line 49dp, 2-line 89dp.
                    RaftTheme(appearance = RaftAppearance.Light, systemDark = false, scale = RaftScale.Compact, pointerInput = RaftPointerInput.Touch) {
                        Box(Modifier.width(700.dp).testTag("toolbar-touch-1")) {
                            SampleTasksToolbar(wrap = false)
                        }
                        Box(Modifier.width(240.dp).testTag("toolbar-touch-2")) {
                            SampleTasksToolbar(wrap = true)
                        }
                    }
                    // Desktop (Wide + Fine): 1-line 44dp, 2-line 86dp.
                    RaftTheme(appearance = RaftAppearance.Light, systemDark = false, scale = RaftScale.Wide, pointerInput = RaftPointerInput.Fine) {
                        Box(Modifier.width(900.dp).testTag("toolbar-desktop-1")) {
                            SampleTasksToolbar(wrap = false)
                        }
                        Box(Modifier.width(240.dp).testTag("toolbar-desktop-2")) {
                            SampleTasksToolbar(wrap = true)
                        }
                    }
                    // Narrow mouse window (Compact + Fine): uses 32dp small controls & 8dp air -> 49dp / 89dp.
                    RaftTheme(appearance = RaftAppearance.Light, systemDark = false, scale = RaftScale.Compact, pointerInput = RaftPointerInput.Fine) {
                        Box(Modifier.width(700.dp).testTag("toolbar-narrow-fine-1")) {
                            SampleTasksToolbar(wrap = false)
                        }
                        Box(Modifier.width(240.dp).testTag("toolbar-narrow-fine-2")) {
                            SampleTasksToolbar(wrap = true)
                        }
                    }
                }
            }
            waitForIdle()
            assertDpEquals(49.dp, onNodeWithTag("toolbar-touch-1").getUnclippedBoundsInRoot().height, "touch 1-line")
            assertDpEquals(89.dp, onNodeWithTag("toolbar-touch-2").getUnclippedBoundsInRoot().height, "touch 2-line")
            assertDpEquals(44.dp, onNodeWithTag("toolbar-desktop-1").getUnclippedBoundsInRoot().height, "desktop 1-line")
            assertDpEquals(86.dp, onNodeWithTag("toolbar-desktop-2").getUnclippedBoundsInRoot().height, "desktop 2-line")
            assertDpEquals(49.dp, onNodeWithTag("toolbar-narrow-fine-1").getUnclippedBoundsInRoot().height, "narrow fine 1-line")
            assertDpEquals(89.dp, onNodeWithTag("toolbar-narrow-fine-2").getUnclippedBoundsInRoot().height, "narrow fine 2-line")
        }

    @Test
    fun compactChipsAndListRowDefaultMeasure22Vs20And56VsNoFloor() =
        runComposeUiTest {
            setContent {
                Column {
                    RaftTheme(appearance = RaftAppearance.Light, systemDark = false, scale = RaftScale.Compact, pointerInput = RaftPointerInput.Touch) {
                        RaftBadge("Soft", appearance = RaftBadgeAppearance.Soft, modifier = Modifier.testTag("badge-touch"))
                        RaftTaskStatusBadge(RaftTaskStatus.InProgress, "In progress", size = RaftTaskStatusBadgeSize.Md, modifier = Modifier.testTag("status-touch"))
                        RaftPickerTriggerButton("@Reef", onClick = {}, size = RaftPickerTriggerSize.Chip, modifier = Modifier.testTag("picker-chip-touch"))
                        RaftButton("Compact", onClick = {}, size = RaftButtonSize.Compact, modifier = Modifier.testTag("button-compact-touch"))
                        Box(Modifier.width(360.dp)) {
                            RaftListRow(title = "Channel", variant = RaftListRowVariant.Default, onClick = {}, modifier = Modifier.testTag("row-touch"))
                        }
                    }
                    RaftTheme(appearance = RaftAppearance.Light, systemDark = false, scale = RaftScale.Wide, pointerInput = RaftPointerInput.Fine) {
                        RaftBadge("Soft", appearance = RaftBadgeAppearance.Soft, modifier = Modifier.testTag("badge-desktop"))
                        RaftTaskStatusBadge(RaftTaskStatus.InProgress, "In progress", size = RaftTaskStatusBadgeSize.Md, modifier = Modifier.testTag("status-desktop"))
                        RaftPickerTriggerButton("@Reef", onClick = {}, size = RaftPickerTriggerSize.Chip, modifier = Modifier.testTag("picker-chip-desktop"))
                        RaftButton("Compact", onClick = {}, size = RaftButtonSize.Compact, modifier = Modifier.testTag("button-compact-desktop"))
                        Box(Modifier.width(360.dp)) {
                            RaftListRow(title = "Channel", variant = RaftListRowVariant.Default, onClick = {}, modifier = Modifier.testTag("row-desktop"))
                        }
                    }
                }
            }
            waitForIdle()
            assertDpEquals(22.dp, onNodeWithTag("badge-touch").getUnclippedBoundsInRoot().height, "badge touch")
            assertDpEquals(20.dp, onNodeWithTag("badge-desktop").getUnclippedBoundsInRoot().height, "badge desktop")
            assertDpEquals(22.dp, onNodeWithTag("status-touch").getUnclippedBoundsInRoot().height, "status touch")
            assertDpEquals(20.dp, onNodeWithTag("status-desktop").getUnclippedBoundsInRoot().height, "status desktop")
            assertDpEquals(22.dp, onNodeWithTag("picker-chip-touch").getUnclippedBoundsInRoot().height, "picker chip touch")
            assertDpEquals(20.dp, onNodeWithTag("picker-chip-desktop").getUnclippedBoundsInRoot().height, "picker chip desktop")
            assertDpEquals(22.dp, onNodeWithTag("button-compact-touch").getUnclippedBoundsInRoot().height, "compact button touch")
            assertDpEquals(20.dp, onNodeWithTag("button-compact-desktop").getUnclippedBoundsInRoot().height, "compact button desktop")

            val touchRowHeight = onNodeWithTag("row-touch").getUnclippedBoundsInRoot().height
            val desktopRowHeight = onNodeWithTag("row-desktop").getUnclippedBoundsInRoot().height
            assertDpEquals(56.dp, touchRowHeight, "touch default list row hits 56dp floor")
            assertTrue(desktopRowHeight < 50.dp, "desktop default list row drops the 64dp floor (got $desktopRowHeight)")
        }

    @androidx.compose.runtime.Composable
    private fun SampleTasksToolbar(wrap: Boolean) {
        RaftFitToolbar(
            filters =
                listOf(
                    RaftFitToolbarChoice(
                        text = "Status",
                        icon = { Spacer(Modifier.size(14.dp)) },
                        options = listOf(RaftFitToolbarOption("all", "All")),
                        selectedKey = "all",
                        onSelect = {},
                    ),
                    RaftFitToolbarChoice(
                        text = "Assignee",
                        icon = { Spacer(Modifier.size(14.dp)) },
                        options = listOf(RaftFitToolbarOption("any", "Anyone")),
                        selectedKey = "any",
                        onSelect = {},
                    ),
                ),
            view =
                RaftFitToolbarView(
                    options =
                        listOf(
                            RaftFitToolbarViewOption("board", "Board") { Spacer(Modifier.size(14.dp)) },
                            RaftFitToolbarViewOption("list", "List") { Spacer(Modifier.size(14.dp)) },
                        ),
                    selectedKey = "board",
                    onSelect = {},
                    label = "View as",
                ),
            primary = RaftFitToolbarPrimary(text = "New task", onClick = {}),
            wrap = wrap,
        )
    }

    private fun assertDpEquals(expected: Dp, actual: Dp, label: String) {
        assertEquals(expected.value, actual.value, absoluteTolerance = 1f, message = "$label: expected $expected, got $actual")
    }
}
