package build.raft.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.designsystem.components.RaftMobileNavDefaults
import build.raft.designsystem.components.RaftMobileNavItem
import build.raft.designsystem.components.RaftMobileNavLabelFit
import build.raft.designsystem.components.RaftMobileNavServerPopoverItem
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import build.raft.designsystem.components.raftMobileNavLabelFit
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Android's 6-slot bar (#proj-mobile:#465, Kirby): [raftMobileNavLabelFit] gives the whole row
 * one label size, the largest of 10 / 9.5 / 9sp at which its longest label fits, else icon-only;
 * and a tab with `showLabel = false` still names itself.
 */
@OptIn(ExperimentalTestApi::class)
class RaftMobileNavLabelFitTest {
    private class Measure(val measurer: TextMeasurer, val density: Density, val base: TextStyle) {
        private val padding = with(density) { RaftMobileNavDefaults.LabelPadding.roundToPx() * 2 }

        /** [label]'s width in px at [size] as the bar draws it (bold, as when selected). */
        fun width(label: String, size: Float): Int {
            val fontScale = density.fontScale.coerceAtLeast(1f)
            val style =
                base.copy(
                    fontSize = size.sp / fontScale,
                    lineHeight = RaftMobileNavDefaults.LabelLineHeight / fontScale,
                    fontWeight = FontWeight.Bold,
                )
            return measurer.measure(label, style, overflow = TextOverflow.Clip, softWrap = false, maxLines = 1, density = density).size.width
        }

        /** The cell whose label room is exactly [room] px. */
        fun cell(room: Int): Dp = ((room + padding + 0.25f) / density.density).dp

        fun fit(labels: List<String>, cell: Dp) = raftMobileNavLabelFit(measurer, labels, cell, density, base)
    }

    private fun measure(fontScale: Float = 1f, check: (Measure) -> Unit) =
        runComposeUiTest {
            var m: Measure? = null
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(2f, fontScale)) {
                    RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                        m = Measure(rememberTextMeasurer(), LocalDensity.current, RaftTheme.typography.label)
                    }
                }
            }
            waitForIdle()
            check(m!!)
        }

    private val longest = "Notifications"
    private val row = listOf("Home", "Activity", longest, "Tasks", "Search")

    @Test
    fun theRowTakesTenWhenTheLongestLabelFitsAtTen() =
        measure { m ->
            assertEquals(RaftMobileNavLabelFit.Text(10.sp), m.fit(row, m.cell(m.width(longest, 10f))))
            assertEquals(RaftMobileNavLabelFit.Text(10.sp), m.fit(row, 120.dp))
        }

    @Test
    fun theRowStepsDownTogetherToTheSizeTheLongestLabelFitsAt() =
        measure { m ->
            assertTrue(m.width(longest, 10f) > m.width(longest, 9.5f) && m.width(longest, 9.5f) > m.width(longest, 9f))
            assertEquals(RaftMobileNavLabelFit.Text(9.5.sp), m.fit(row, m.cell(m.width(longest, 9.5f))))
            assertEquals(RaftMobileNavLabelFit.Text(9.sp), m.fit(row, m.cell(m.width(longest, 9f))))
            // "Home" alone would fit at 10 in that cell: the row still takes the longest label's size.
            assertTrue(m.width("Home", 10f) <= m.width(longest, 9f))
            assertEquals(RaftMobileNavLabelFit.Text(9.sp), m.fit(row, m.cell(m.width(longest, 9f))))
        }

    @Test
    fun theRowIsIconOnlyWhenTheLongestLabelDoesNotFitAtNine() =
        measure { m ->
            val fit = m.fit(row, m.cell(m.width(longest, 9f) - 1))
            assertEquals(RaftMobileNavLabelFit.IconOnly, fit)
            assertEquals(false, fit.showLabel)
            // One label too long makes the whole row icon-only, never just that tab.
            assertEquals(RaftMobileNavLabelFit.Text(10.sp), m.fit(row - longest, m.cell(m.width(longest, 9f) - 1)))
        }

    /** The label keeps its size at any font scale, so the fit does not change with it either. */
    @Test
    fun theFitIgnoresTheSystemFontScaleLikeTheLabel() {
        val cells = mutableListOf<Dp>()
        val atOne = mutableListOf<RaftMobileNavLabelFit>()
        measure { m ->
            // Between the steps, clear of rounding at either scale.
            val (w10, w95, w9) = listOf(10f, 9.5f, 9f).map { m.width(longest, it) }
            listOf(w10 + 3, (w10 + w95) / 2, (w95 + w9) / 2, w9 - 2).forEach { cells += m.cell(it) }
            cells.forEach { atOne += m.fit(row, it) }
            assertEquals(
                listOf(RaftMobileNavLabelFit.Text(10.sp), RaftMobileNavLabelFit.Text(9.5.sp), RaftMobileNavLabelFit.Text(9.sp), RaftMobileNavLabelFit.IconOnly),
                atOne,
            )
        }
        measure(fontScale = 1.3f) { m -> assertEquals(atOne, cells.map { m.fit(row, it) }) }
    }

    @Test
    fun aTabWithoutItsLabelIsStillNamed() =
        runComposeUiTest {
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    Row(Modifier.width(88.dp)) {
                        RaftMobileNavItem(
                            label = "Activity",
                            selected = false,
                            onClick = {},
                            icon = { ink -> Box(Modifier.size(RaftMobileNavDefaults.IconSize).background(ink)) },
                            modifier = Modifier.weight(1f).testTag("tab"),
                            attention = true,
                            attentionDescription = "Unread",
                            showLabel = false,
                        )
                        RaftMobileNavServerPopoverItem(
                            label = "Botiverse",
                            state = RaftMobileNavServerPopoverState(),
                            avatar = { size -> Box(Modifier.size(size).background(Color.Black)) },
                            modifier = Modifier.weight(1f).testTag("server"),
                            contentDescription = "Current server: Botiverse",
                            showLabel = false,
                        )
                    }
                }
            }
            onAllNodesWithText("Activity").assertCountEquals(0)
            onAllNodesWithText("Botiverse").assertCountEquals(0)
            onNodeWithTag("tab").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Activity", "Unread")))
            onNodeWithTag("server").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Current server: Botiverse")))
        }
}
