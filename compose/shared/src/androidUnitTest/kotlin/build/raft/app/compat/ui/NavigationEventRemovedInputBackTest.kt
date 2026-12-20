package build.raft.app.compat.ui

import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.OnBackInvokedDefaultInput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #proj-mobile-release:#77: a Popup (dropdown) window closes while a predictive back gesture is
 * starting. Its OnBackInvokedInput is removed from its NavigationEventDispatcher and its window
 * callback unregistered, but the system had already picked that callback and still delivers
 * onBackStarted / onBackProgressed to it. androidx.navigationevent 1.1.x threw
 * "This input is not added to any dispatcher." there; the app pins 1.2.0, which ignores them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavigationEventRemovedInputBackTest {
    /** Stands in for the popup window's android.window.OnBackInvokedDispatcher. */
    private class RecordingWindowDispatcher : OnBackInvokedDispatcher {
        val registered = mutableListOf<OnBackInvokedCallback>()
        var lastRegistered: OnBackInvokedCallback? = null

        override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
            registered += callback
            lastRegistered = callback
        }

        override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) {
            registered -= callback
        }
    }

    private class RecordingHandler :
        NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, isBackEnabled = true) {
        val events = mutableListOf<String>()

        override fun onBackStarted(event: NavigationEvent) {
            events += "started"
        }

        override fun onBackProgressed(event: NavigationEvent) {
            events += "progressed"
        }

        override fun onBackCancelled() {
            events += "cancelled"
        }

        override fun onBackCompleted() {
            events += "completed"
        }
    }

    @Test
    fun backGestureDeliveredToARemovedPopupInputDoesNotCrash() {
        val window = RecordingWindowDispatcher()
        val handler = RecordingHandler()
        val dispatcher = NavigationEventDispatcher()
        dispatcher.addHandler(handler)
        val input = OnBackInvokedDefaultInput(window)
        dispatcher.addInput(input)

        val callback = assertNotNull(window.lastRegistered) as OnBackAnimationCallback
        // Wiring check while the input is attached: the gesture reaches the handler.
        callback.onBackStarted(backEvent(progress = 0f))
        callback.onBackProgressed(backEvent(progress = 0.2f))
        callback.onBackCancelled()
        assertEquals(listOf("started", "progressed", "cancelled"), handler.events)
        handler.events.clear()

        // The popup closes: its input is removed and the window callback unregistered.
        dispatcher.removeInput(input)
        assertTrue(window.registered.isEmpty())

        // The system still delivers the gesture it had already routed to that callback, in the
        // order WindowOnBackInvokedDispatcher uses (progress animator first, then started).
        callback.onBackProgressed(backEvent(progress = 0f))
        callback.onBackStarted(backEvent(progress = 0f))
        callback.onBackProgressed(backEvent(progress = 0.5f))
        callback.onBackInvoked()
        callback.onBackCancelled()

        assertEquals(emptyList<String>(), handler.events)
    }

    private fun backEvent(progress: Float) =
        BackEvent(/* touchX = */ 0f, /* touchY = */ 400f, progress, BackEvent.EDGE_LEFT)
}
