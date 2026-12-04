package build.raft.designsystem.components

import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.geometry.Offset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class RaftDirectInteractionSourceTest {
    @Test
    fun tryEmitAndEmitDeliverSynchronouslyWithoutAllocatingBackingFlow() = runTest {
        val source = RaftDirectInteractionSource()
        val received = mutableListOf<Interaction>()
        val unsubscribe = source.addListener { received += it }

        val press = PressInteraction.Press(Offset.Zero)
        val release = PressInteraction.Release(press)
        val focus = FocusInteraction.Focus()

        assertTrue(source.tryEmit(press))
        source.emit(release)
        assertTrue(source.tryEmit(focus))

        assertEquals(listOf<Interaction>(press, release, focus), received)
        assertFalse(source.hasBackingFlow, "direct listener fast path must not allocate MutableSharedFlow")

        // Unsubscribe is idempotent and stops further delivery.
        unsubscribe()
        unsubscribe()
        assertTrue(source.tryEmit(FocusInteraction.Unfocus(focus)))
        assertEquals(3, received.size)
        assertFalse(source.hasBackingFlow)
    }

    @Test
    fun reentrantUnsubscribeDuringDispatchDoesNotThrow() {
        val source = RaftDirectInteractionSource()
        val seen = mutableListOf<String>()
        lateinit var unsubscribeFirst: () -> Unit
        unsubscribeFirst =
            source.addListener {
                seen += "first"
                unsubscribeFirst()
            }
        val unsubscribeSecond =
            source.addListener {
                seen += "second"
            }

        val press = PressInteraction.Press(Offset.Zero)
        source.tryEmit(press)
        source.tryEmit(PressInteraction.Release(press))

        assertEquals(listOf("first", "second", "second"), seen)
        unsubscribeSecond()
    }

    @Test
    fun accessingInteractionsLazilyAllocatesBackingFlowAndForwardsEmissions() = runTest {
        val source = RaftDirectInteractionSource()
        assertFalse(source.hasBackingFlow)

        val direct = mutableListOf<Interaction>()
        val collected = mutableListOf<Interaction>()
        val unsubscribe = source.addListener { direct += it }

        val job =
            launch(UnconfinedTestDispatcher(testScheduler)) {
                source.interactions.collect { collected += it }
            }
        assertTrue(source.hasBackingFlow)

        val press = PressInteraction.Press(Offset.Zero)
        val release = PressInteraction.Release(press)
        assertTrue(source.tryEmit(press))
        source.emit(release)

        assertEquals(listOf<Interaction>(press, release), direct)
        assertEquals(listOf<Interaction>(press, release), collected)

        job.cancel()
        unsubscribe()
    }
}
