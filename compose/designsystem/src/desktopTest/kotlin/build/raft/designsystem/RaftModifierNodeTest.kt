package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.LocalRaftCopyHandler
import build.raft.designsystem.components.RaftCopyHandler
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.components.raftCoverStateOverlay
import build.raft.designsystem.components.raftCoverStateOverlayBehind
import build.raft.designsystem.haptics.RaftHapticRole
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftStrings
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * `raftClickable`, `raftCopyable` and the cover overlays are Modifier.Node elements, not `composed`
 * (#proj-mobile:#547): the same arguments give an equal modifier, so a recomposition that passes
 * them again leaves the nodes (and a press in progress) alone, and changing one still updates.
 */
@OptIn(ExperimentalTestApi::class)
class RaftModifierNodeTest {
    private val onClick: () -> Unit = {}
    private val onLongClick: () -> Unit = {}

    @Test
    fun raftClickableIsEqualForTheSameArguments() {
        fun make(enabled: Boolean = true, tier: RaftHoverTier = RaftHoverTier.Medium) =
            Modifier.raftClickable(
                onClick = onClick,
                enabled = enabled,
                shape = CircleShape,
                tier = tier,
                onLongClick = onLongClick,
                haptic = RaftHapticRole.Success,
            )
        assertEquals(make(), make())
        assertEquals(make().hashCode(), make().hashCode())
        assertNotEquals(make(), make(enabled = false))
        assertNotEquals(make(), make(tier = RaftHoverTier.Subtle))
        assertNotEquals(make(), Modifier.raftClickable(onClick = {}, shape = CircleShape))
        assertNotEquals(
            Modifier.raftClickable(onClick = onClick),
            Modifier.raftClickable(onClick = onClick, touchTargetOptOut = "dense grid"),
        )
    }

    @Test
    fun raftCopyableAndCoverOverlaysAreEqualForTheSameArguments() {
        assertEquals(Modifier.raftCopyable("ada"), Modifier.raftCopyable("ada"))
        assertEquals(Modifier.raftCopyable("ada", onClick = onClick), Modifier.raftCopyable("ada", onClick = onClick))
        assertNotEquals(Modifier.raftCopyable("ada"), Modifier.raftCopyable("bob"))
        assertEquals(Modifier.raftCoverStateOverlay(CircleShape), Modifier.raftCoverStateOverlay(CircleShape))
        assertNotEquals<Modifier>(Modifier.raftCoverStateOverlay(), Modifier.raftCoverStateOverlayBehind())
    }

    @Test
    fun aLongPressHandlerAddedAndRemovedKeepsTheTap() =
        runComposeUiTest {
            var clicks = 0
            var longClicks = 0
            var withLongPress by mutableStateOf(false)
            setContent {
                RaftTheme {
                    Box(
                        Modifier.testTag("target")
                            .size(120.dp, 40.dp)
                            .raftClickable(
                                onClick = { clicks++ },
                                onLongClick = if (withLongPress) ({ longClicks++ }) else null,
                                haptic = RaftHapticRole.Success,
                            ),
                    )
                }
            }
            val target = onNodeWithTag("target")
            target.performTouchInput { click() }
            waitForIdle()
            assertEquals(1, clicks)

            withLongPress = true
            waitForIdle()
            target.performTouchInput { longClick() }
            waitForIdle()
            assertEquals(1, longClicks, "the long press reaches the handler added later")
            target.performTouchInput { click() }
            waitForIdle()
            assertEquals(2, clicks)

            withLongPress = false
            waitForIdle()
            target.performTouchInput { click() }
            waitForIdle()
            assertEquals(3, clicks, "a tap still taps after the long press goes")
        }

    /** Clicks from a finger tap [aboveDp] above a 24dp raftClickable, at its centre line. */
    private fun tapAboveSmallClickable(aboveDp: Float, enabled: Boolean = true): Int {
        var clicks = 0
        var box = Rect.Zero
        runComposeUiTest {
            setContent {
                RaftTheme(appearance = RaftAppearance.Light, systemDark = false, pointerInput = RaftPointerInput.Touch) {
                    Box(Modifier.padding(60.dp)) {
                        Box(
                            Modifier.onGloballyPositioned { box = it.boundsInRoot() }
                                .size(24.dp)
                                .raftClickable(onClick = { clicks++ }, enabled = enabled, shape = CircleShape),
                        )
                    }
                }
            }
            waitForIdle()
            onRoot().performTouchInput { click(Offset(box.center.x, box.top - with(density) { aboveDp.dp.toPx() })) }
            waitForIdle()
        }
        return clicks
    }

    @Test
    fun theNodeRaftClickableTakesTouchesUpTo44dpOnce() {
        // (44 - 24) / 2 = 10dp of ring above the box: 9dp in clicks once, 30dp out does not.
        assertEquals(1, tapAboveSmallClickable(9f), "a tap in the 44dp ring clicks once")
        assertEquals(0, tapAboveSmallClickable(30f), "a tap past the ring does not click")
        assertEquals(0, tapAboveSmallClickable(9f, enabled = false), "a disabled element takes no tap")
    }

    @Test
    fun aCopyableLinkLabelsItsLongPressWithTheProvidedStrings() =
        runComposeUiTest {
            val copied = mutableListOf<String>()
            var opens = 0
            var strings by mutableStateOf(RaftStrings(copy = "Kopieren"))
            setContent {
                RaftTheme {
                    CompositionLocalProvider(
                        LocalRaftCopyHandler provides RaftCopyHandler { copied += it },
                        LocalRaftStrings provides strings,
                    ) {
                        Box(Modifier.testTag("value").size(120.dp, 40.dp).raftCopyable("mac-studio-2", onClick = { opens++ }))
                    }
                }
            }
            val value = onNodeWithTag("value")
            assertEquals("Kopieren", value.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)

            strings = RaftStrings(copy = "Copier")
            waitForIdle()
            assertEquals("Copier", value.fetchSemanticsNode().config[SemanticsActions.CustomActions].single().label)
            // The long-press label follows one pass later (the static strings update no element).
            waitForIdle()
            assertEquals("Copier", value.fetchSemanticsNode().config[SemanticsActions.OnLongClick].label)

            value.performTouchInput { click() }
            waitForIdle()
            assertEquals(1, opens)
            value.performTouchInput { longClick() }
            waitForIdle()
            assertEquals(listOf("mac-studio-2"), copied)
            assertEquals(1, opens, "a long press copies and does not open")
        }
}
