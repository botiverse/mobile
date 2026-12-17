package build.raft.app.voice

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

internal actual fun raftPlatformSupportsGameControllerPushToTalk(): Boolean = true

/**
 * Android OS game controller host bridge:
 * - Intercepts gamepad/joystick/d-pad `KeyEvent` presses/releases from `RaftCmpActivity.dispatchKeyEvent`
 *   and consumes only active push-to-talk triggers (or any controller button during Settings Bind Mode).
 * - Observes `InputManager.InputDeviceListener.onInputDeviceRemoved` while at least one host Activity
 *   is started so controller disconnects immediately cancel dictation without auto-send (Safety Guard 1).
 *
 * Uses zero Bluetooth APIs, zero Bluetooth permissions, and zero polling.
 */
public object AndroidGameControllerPushToTalkHost {
    private var startedHostCount: Int = 0
    private var registeredInputManager: InputManager? = null

    private val deviceListener: InputManager.InputDeviceListener =
        object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = Unit

            override fun onInputDeviceChanged(deviceId: Int) = Unit

            override fun onInputDeviceRemoved(deviceId: Int) {
                GameControllerPushToTalkRuntime.onControllerDisconnected(
                    controllerKey = androidGameControllerKey(deviceId),
                )
            }
        }

    /** Called on the main thread from `RaftCmpActivity.onStart`. */
    public fun onHostStarted(context: Context) {
        startedHostCount += 1
        if (startedHostCount == 1) {
            GameControllerPushToTalkRuntime.ensureLoaded()
            val manager = context.applicationContext.getSystemService(Context.INPUT_SERVICE) as? InputManager
            if (manager != null) {
                runCatching {
                    manager.registerInputDeviceListener(deviceListener, Handler(Looper.getMainLooper()))
                    registeredInputManager = manager
                }
            }
        }
    }

    /** Called on the main thread from `RaftCmpActivity.onStop`. */
    public fun onHostStopped(context: Context) {
        if (startedHostCount > 0) {
            startedHostCount -= 1
        }
        if (startedHostCount == 0) {
            val manager = registeredInputManager
            registeredInputManager = null
            if (manager != null) {
                runCatching { manager.unregisterInputDeviceListener(deviceListener) }
            }
            GameControllerPushToTalkRuntime.onAppForegroundChanged(false)
        }
    }

    /**
     * Called on the main thread from `RaftCmpActivity.dispatchKeyEvent`.
     * Returns `true` only when Raft consumed the event for push-to-talk or Settings Bind Mode.
     */
    public fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) {
            return false
        }
        val sources = if (event.source != 0) event.source else (event.device?.sources ?: 0)
        return GameControllerPushToTalkRuntime.onAndroidKeyEvent(
            keyCode = event.keyCode,
            sources = sources,
            isDown = action == KeyEvent.ACTION_DOWN,
            repeatCount = event.repeatCount,
            deviceId = event.deviceId,
        )
    }
}
