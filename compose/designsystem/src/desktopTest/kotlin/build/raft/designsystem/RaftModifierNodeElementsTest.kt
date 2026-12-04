package build.raft.designsystem

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import build.raft.designsystem.components.LocalRaftToastAvoidanceActive
import build.raft.designsystem.components.LocalRaftToastHostState
import build.raft.designsystem.components.RaftToastHostState
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftScrollbarTrigger
import build.raft.designsystem.components.raftConsumeSafeAreaHorizontal
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftScrollbar
import build.raft.designsystem.components.raftToastAvoid
import build.raft.designsystem.theme.RaftThemeDecorSlot
import build.raft.designsystem.theme.raftThemeDecor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * The theme decor, safe-area, scrollbar and toast-avoid modifiers are Modifier.Node elements, not
 * `composed` (#proj-mobile:#547): the same arguments compare equal, so a recomposition that passes
 * them again leaves their nodes alone; a changed argument still updates.
 */
@OptIn(ExperimentalTestApi::class)
class RaftModifierNodeElementsTest {
    @Test
    fun themeDecorIsEqualForTheSameArguments() {
        assertEquals(Modifier.raftThemeDecor(RaftThemeDecorSlot.Top), Modifier.raftThemeDecor(RaftThemeDecorSlot.Top))
        assertEquals(Modifier.raftThemeDecor(RaftThemeDecorSlot.Rail, 400.dp), Modifier.raftThemeDecor(RaftThemeDecorSlot.Rail, 400.dp))
        assertNotEquals(Modifier.raftThemeDecor(RaftThemeDecorSlot.Top), Modifier.raftThemeDecor(RaftThemeDecorSlot.Rail))
    }

    @Test
    fun safeAreaIsEqualForTheSameSides() {
        assertEquals(Modifier.raftSafeAreaHorizontalPadding(), Modifier.raftSafeAreaHorizontalPadding())
        assertEquals(Modifier.raftConsumeSafeAreaHorizontal(WindowInsetsSides.Start), Modifier.raftConsumeSafeAreaHorizontal(WindowInsetsSides.Start))
        assertNotEquals(Modifier.raftSafeAreaHorizontalPadding(), Modifier.raftConsumeSafeAreaHorizontal())
        assertNotEquals(Modifier.raftSafeAreaHorizontalPadding(WindowInsetsSides.Start), Modifier.raftSafeAreaHorizontalPadding(WindowInsetsSides.End))
    }

    @Test
    fun scrollbarIsEqualForTheSameStateAndOptions() {
        val scroll = ScrollState(0)
        val lazy = LazyListState()
        assertEquals(Modifier.raftScrollbar(scroll), Modifier.raftScrollbar(scroll))
        assertEquals(Modifier.raftScrollbar(lazy, railTop = 8.dp), Modifier.raftScrollbar(lazy, railTop = 8.dp))
        assertNotEquals(Modifier.raftScrollbar(scroll), Modifier.raftScrollbar(ScrollState(0)))
        assertNotEquals(Modifier.raftScrollbar(lazy), Modifier.raftScrollbar(lazy, trigger = RaftScrollbarTrigger.Scroll))
    }

    @Test
    fun toastAvoidIsEqualForTheSameArguments() {
        val keyboard: () -> Float = { 12f }
        assertEquals(Modifier.raftToastAvoid(), Modifier.raftToastAvoid())
        assertEquals(Modifier.raftToastAvoid(keyboardPx = keyboard), Modifier.raftToastAvoid(keyboardPx = keyboard))
        assertNotEquals(Modifier.raftToastAvoid(), Modifier.raftToastAvoid(enabled = false))
    }

    @Test
    fun toastAvoidRegistersWhilePlacedAndActive() =
        runComposeUiTest {
            val host = RaftToastHostState()
            var active by mutableStateOf(true)
            var shown by mutableStateOf(true)
            var enabled by mutableStateOf(true)
            setContent {
                CompositionLocalProvider(LocalRaftToastHostState provides host, LocalRaftToastAvoidanceActive provides active) {
                    Column {
                        Box(Modifier.size(100.dp, 200.dp))
                        if (shown) Box(Modifier.size(100.dp, 40.dp).raftToastAvoid(enabled = enabled))
                    }
                }
            }
            waitForIdle()
            assertEquals(1, host.avoidances.size, "a placed bar registers")

            active = false
            waitForIdle()
            assertEquals(0, host.avoidances.size, "inactive (a page under the top one) unregisters")
            active = true
            waitForIdle()
            assertEquals(1, host.avoidances.size, "active again registers again")

            enabled = false
            waitForIdle()
            assertEquals(0, host.avoidances.size, "disabled unregisters")
            enabled = true
            waitForIdle()
            assertEquals(1, host.avoidances.size)

            shown = false
            waitForIdle()
            assertEquals(0, host.avoidances.size, "leaving the tree unregisters")
        }
}
