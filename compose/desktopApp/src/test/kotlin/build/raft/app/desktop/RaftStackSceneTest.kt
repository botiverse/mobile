package build.raft.app.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.nav.RaftPageStack
import build.raft.app.nav.RaftPageStackDisplay
import build.raft.app.nav.RaftStackSceneStrategy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.serialization.json.JsonObject

/**
 * The shared Navigation 3 stack scene the desktop host draws its back stack with: pages under the top one stay
 * composed (state kept, like an Activity under another) but are not shown; a popped page leaves
 * composition; pages see the host lifecycle (#3944: an unfocused window stays STARTED).
 */
@OptIn(ExperimentalTestApi::class)
class RaftStackSceneTest {
    private class Probe {
        val composed = mutableListOf<String>()
        val disposed = mutableListOf<String>()
        val instances = mutableMapOf<String, Any>()
        val lifecycles = mutableMapOf<String, Lifecycle>()
    }

    @Composable
    private fun Page(name: String, probe: Probe) {
        val instance = remember { Any() }
        probe.instances[name] = instance
        probe.lifecycles[name] = LocalLifecycleOwner.current.lifecycle
        DisposableEffect(Unit) {
            probe.composed += name
            onDispose { probe.disposed += name }
        }
        Box(Modifier.fillMaxSize().testTag(name))
    }

    @Composable
    private fun Display(backStack: MutableList<String>, probe: Probe) {
        val strategy = remember { RaftStackSceneStrategy<String>() }
        NavDisplay(
            backStack = backStack,
            onBack = { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) },
            sceneStrategies = listOf(strategy),
            entryProvider = { name -> NavEntry(name, contentKey = name) { Page(name, probe) } },
        )
    }

    @Test fun `push keeps the page below composed but hidden, pop shows it with its state`() = runComposeUiTest {
        val probe = Probe()
        val backStack = mutableStateListOf("shell")
        setContent { Display(backStack, probe) }
        onNodeWithTag("shell").assertIsDisplayed()
        val shellState = probe.instances.getValue("shell")

        runOnIdle { backStack += "thread" }
        onNodeWithTag("thread").assertIsDisplayed()
        onNodeWithTag("shell").assertIsNotDisplayed()
        assertEquals(listOf("shell", "thread"), probe.composed)
        assertEquals(emptyList(), probe.disposed)

        runOnIdle { backStack.removeAt(backStack.lastIndex) }
        onNodeWithTag("shell").assertIsDisplayed()
        // The shell was never recomposed from scratch; the popped page left composition.
        assertSame(shellState, probe.instances.getValue("shell"))
        assertEquals(listOf("shell", "thread"), probe.composed)
        assertEquals(listOf("thread"), probe.disposed)
    }

    @Test fun `display caps covered entries to CREATED and inactive while preserving unfocused STARTED on top`() = runComposeUiTest {
        val stack = RaftPageStack()
        val lifecycles = mutableMapOf<String, Lifecycle>()
        val activeStates = mutableMapOf<String, Boolean>()
        val hostOwner =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.STARTED }
                override val lifecycle: Lifecycle get() = registry
            }
        setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides hostOwner) {
                RaftPageStackDisplay(stack) { page ->
                    lifecycles[page.args.pageName] = LocalLifecycleOwner.current.lifecycle
                    activeStates[page.args.pageName] = LocalRaftPageActive.current
                    Box(Modifier.fillMaxSize().testTag(page.args.pageName))
                }
            }
        }
        onNodeWithTag(RaftDesktopPages.APP_SHELL).assertIsDisplayed()
        assertEquals(Lifecycle.State.STARTED, lifecycles.getValue(RaftDesktopPages.APP_SHELL).currentState)
        assertEquals(true, activeStates[RaftDesktopPages.APP_SHELL])

        runOnIdle { stack.open("thread", JsonObject(emptyMap()), from = stack.pages.first()) }
        onNodeWithTag("thread").assertIsDisplayed()
        assertEquals(Lifecycle.State.CREATED, lifecycles.getValue(RaftDesktopPages.APP_SHELL).currentState)
        assertEquals(false, activeStates[RaftDesktopPages.APP_SHELL])
        assertEquals(Lifecycle.State.STARTED, lifecycles.getValue("thread").currentState)
        assertEquals(true, activeStates["thread"])

        runOnIdle { hostOwner.registry.currentState = Lifecycle.State.RESUMED }
        runOnIdle {
            assertEquals(Lifecycle.State.CREATED, lifecycles.getValue(RaftDesktopPages.APP_SHELL).currentState)
            assertEquals(Lifecycle.State.RESUMED, lifecycles.getValue("thread").currentState)
        }

        runOnIdle { stack.back() }
        onNodeWithTag(RaftDesktopPages.APP_SHELL).assertIsDisplayed()
        assertEquals(Lifecycle.State.RESUMED, lifecycles.getValue(RaftDesktopPages.APP_SHELL).currentState)
        assertEquals(true, activeStates[RaftDesktopPages.APP_SHELL])
    }
}
