package build.raft.app.voice

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent

internal actual fun raftPlatformSupportsGameControllerPushToTalk(): Boolean = true

/**
 * True when [device] is a physical game controller (`SOURCE_GAMEPAD` or `SOURCE_JOYSTICK`).
 *
 * Excludes virtual devices and bare `SOURCE_DPAD` devices so ordinary hardware keyboards and
 * TV remotes do not falsely surface the game controller settings card.
 */
internal fun isGameControllerInputDevice(device: InputDevice?): Boolean {
    if (device == null || device.isVirtual) return false
    val sources = device.sources
    return (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
        (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
}

/**
 * Android OS game controller host bridge:
 * - Intercepts gamepad/joystick/d-pad `KeyEvent` presses/releases from `RaftCmpActivity.dispatchKeyEvent`
 *   and consumes only active push-to-talk triggers (or any controller button during Settings Bind Mode).
 * - Observes `InputManager.InputDeviceListener` while at least one host Activity is started so live
 *   controller connection state stays up to date and disconnects immediately cancel dictation without
 *   auto-send (Safety Guard 1).
 *
 * Uses zero Bluetooth APIs, zero Bluetooth permissions, and zero polling.
 */
public object AndroidGameControllerPushToTalkHost {
    private var startedHostCount: Int = 0
    private var registeredInputManager: InputManager? = null

    private val deviceListener: InputManager.InputDeviceListener =
        object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) {
                syncConnectedControllers(registeredInputManager)
            }

            override fun onInputDeviceChanged(deviceId: Int) {
                syncConnectedControllers(registeredInputManager)
            }

            override fun onInputDeviceRemoved(deviceId: Int) {
                syncConnectedControllers(registeredInputManager)
                GameControllerPushToTalkRuntime.onControllerDisconnected(
                    controllerKey = androidGameControllerKey(deviceId),
                )
            }
        }

    /** Called on the main thread from `RaftCmpActivity.onStart`. */
    public fun onHostStarted(context: Context) {
        startedHostCount += 1
        val manager =
            registeredInputManager
                ?: (context.applicationContext.getSystemService(Context.INPUT_SERVICE) as? InputManager)
        if (startedHostCount == 1) {
            GameControllerPushToTalkRuntime.ensureLoaded()
            if (manager != null) {
                runCatching {
                    manager.registerInputDeviceListener(deviceListener, Handler(Looper.getMainLooper()))
                    registeredInputManager = manager
                }
            }
        }
        syncConnectedControllers(manager)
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
        val device = event.device
        val sources = if (event.source != 0) event.source else (device?.sources ?: 0)
        val isRealGamepadOrJoystick =
            isGameControllerInputDevice(device) ||
                ((device == null || !device.isVirtual) && isAndroidGamepadOrJoystickSource(sources))
        if (isRealGamepadOrJoystick) {
            GameControllerPushToTalkRuntime.setHasConnectedController(true)
        }
        return GameControllerPushToTalkRuntime.onAndroidKeyEvent(
            keyCode = event.keyCode,
            sources = sources,
            isDown = action == KeyEvent.ACTION_DOWN,
            repeatCount = event.repeatCount,
            deviceId = event.deviceId,
        )
    }

    private fun syncConnectedControllers(manager: InputManager?) {
        if (manager == null) return
        val hasController =
            runCatching {
                manager.inputDeviceIds.any { deviceId ->
                    isGameControllerInputDevice(manager.getInputDevice(deviceId))
                }
            }.getOrDefault(false)
        GameControllerPushToTalkRuntime.setHasConnectedController(hasController)
    }
}
