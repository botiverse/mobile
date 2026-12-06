package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftFitToolbar
import build.raft.designsystem.components.RaftFitToolbarChoice
import build.raft.designsystem.components.RaftFitToolbarOption
import build.raft.designsystem.components.RaftFitToolbarPrimary
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * RaftFitToolbar composes a part's given-way form to measure it only once a step needs it
 * (#proj-mobile:#269, app_shell → settings_computers): while the filters' words fit, their
 * icons-only form is never composed; once the toolbar narrows it is.
 */
@OptIn(ExperimentalTestApi::class)
class RaftFitToolbarMeasureFormsTest {
    @Test
    fun theIconFormIsComposedOnlyOnceTheToolbarGivesWay() =
        runComposeUiTest {
            var width by mutableStateOf(1024.dp)
            val composed = mutableListOf<Pair<Boolean, Boolean>>()
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false) {
                    Box(Modifier.width(width)) {
                        RaftFitToolbar(
                            filters = listOf(counted("status", "Status", composed), counted("kind", "Kind", composed)),
                            primary = RaftFitToolbarPrimary(text = "Add computer", onClick = {}),
                        )
                    }
                }
            }
            waitForIdle()
            assertTrue(composed.isNotEmpty(), "the filters are composed")
            assertTrue(composed.none { (iconsOnly, _) -> iconsOnly }, "no icons-only form while the words fit: $composed")
            // Two filters, each measured once in its full form and shown once (the shown one with its popup).
            assertEquals(setOf(false to false, false to true), composed.toSet())

            while (width > 80.dp && composed.none { (iconsOnly, _) -> iconsOnly }) {
                width -= 8.dp
                waitForIdle()
            }
            assertTrue(composed.any { (iconsOnly, withPopup) -> iconsOnly && !withPopup }, "the icons-only form is measured once it may be needed")
        }

    private fun counted(tag: String, name: String, composed: MutableList<Pair<Boolean, Boolean>>) =
        RaftFitToolbarChoice(
            text = name,
            icon = { Dot() },
            options = listOf(RaftFitToolbarOption("any", "Any")),
            selectedKey = "any",
            onSelect = {},
            testTag = tag,
            custom = { iconsOnly, _, withPopup ->
                SideEffect { composed += iconsOnly to withPopup }
                Spacer(Modifier.size(width = if (iconsOnly) 32.dp else 96.dp, height = 32.dp))
            },
        )

    @Composable
    private fun Dot() {
        Spacer(Modifier.size(14.dp))
    }
}
