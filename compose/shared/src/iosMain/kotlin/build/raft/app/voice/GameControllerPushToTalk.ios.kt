package build.raft.app.voice

import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSThread
import platform.GameController.GCController
import platform.GameController.GCControllerButtonInput
import platform.GameController.GCControllerDidConnectNotification
import platform.GameController.GCControllerDidDisconnectNotification
import platform.GameController.GCSystemGestureStateDisabled
import platform.GameController.GCSystemGestureStateEnabled
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

internal actual fun raftPlatformSupportsGameControllerPushToTalk(): Boolean = true

/**
 * iOS `GameController.framework` observer for OS game controller push-to-talk:
 * - Follows `GCControllerDidConnectNotification` and `GCControllerDidDisconnectNotification` on the
 *   main queue (same lightweight notification pattern as `RaftIosHardwareKeyboardState`).
 * - Attaches `pressedChangedHandler` on each connected controller's `physicalInputProfile.buttons`
 *   only while a controller is actually connected — zero polling, zero overhead without a controller,
 *   and zero `CoreBluetooth` usage or permissions.
 * - Sets `preferredSystemGestureState = GCSystemGestureStateDisabled` on active PTT trigger button(s)
 *   (such as `Button Share`, which otherwise triggers iOS screenshot / screen recording) whenever PTT
 *   is enabled (or during Bind Mode), and restores `GCSystemGestureStateEnabled` on non-trigger
 *   buttons, when disabled/rebound/reset, or on controller detach.
 * - Reports initially held buttons on connect so a held trigger is latched until cleanly released.
 * - Emits disconnect (Safety Guard 1) and background/resign-active (Safety Guard 2) cancellations.
 */
internal object RaftIosGameControllerPushToTalkObserver {
    private class TrackedButton(
        val button: GCControllerButtonInput,
        val aliases: List<String>,
    )

    private class AttachedController(
        val controller: GCController,
        val controllerKey: String,
        val buttons: List<TrackedButton>,
    )

    private var installed: Boolean = false
    private var nextControllerSeq: Long = 0L
    private val attached: MutableList<AttachedController> = mutableListOf()

    /** Idempotent. Main thread only (`RaftIosHostHooks.install`). */
    fun install() {
        if (installed) return
        installed = true
        GameControllerPushToTalkRuntime.ensureLoaded()
        GameControllerPushToTalkRuntime.setPlatformConfigObserver { _, _ ->
            if (NSThread.isMainThread) {
                syncAllSystemGestureStates()
            } else {
                dispatch_async(dispatch_get_main_queue()) {
                    syncAllSystemGestureStates()
                }
            }
        }

        val center = NSNotificationCenter.defaultCenter
        center.addObserverForName(
            name = GCControllerDidConnectNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { notification: NSNotification? ->
            val controller = notification?.`object` as? GCController
            if (controller != null) {
                attachController(controller)
            } else {
                syncAlreadyConnectedControllers()
            }
        }
        center.addObserverForName(
            name = GCControllerDidDisconnectNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { notification: NSNotification? ->
            val controller = notification?.`object` as? GCController
            if (controller != null) {
                detachController(controller)
            } else {
                syncAlreadyConnectedControllers()
                GameControllerPushToTalkRuntime.onControllerDisconnected(null)
            }
        }
        listOf(
            UIApplicationWillResignActiveNotification,
            UIApplicationDidEnterBackgroundNotification,
        ).forEach { name ->
            center.addObserverForName(
                name = name,
                `object` = null,
                queue = NSOperationQueue.mainQueue,
            ) { _ ->
                GameControllerPushToTalkRuntime.onAppForegroundChanged(false)
            }
        }
        center.addObserverForName(
            name = UIApplicationDidBecomeActiveNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ ->
            syncAlreadyConnectedControllers()
            GameControllerPushToTalkRuntime.onAppForegroundChanged(true)
        }

        syncAlreadyConnectedControllers()
    }

    private fun syncAlreadyConnectedControllers() {
        val current = GCController.controllers().filterIsInstance<GCController>()
        attached
            .filter { entry -> current.none { it === entry.controller } }
            .forEach { stale -> detachController(stale.controller) }
        current.forEach(::attachController)
        syncConnectedControllerState()
    }

    private fun syncConnectedControllerState() {
        GameControllerPushToTalkRuntime.setHasConnectedController(attached.isNotEmpty())
    }

    private fun attachController(controller: GCController) {
        if (attached.any { it.controller === controller }) return

        controller.handlerQueue = dispatch_get_main_queue()
        val controllerKey = "ios:gc:${++nextControllerSeq}"

        // Deduplicate alias keys that map to the same GCControllerButtonInput instance so each
        // physical button installs exactly one handler and prefers canonical default PTT names.
        val aliasesByButton = mutableListOf<Pair<GCControllerButtonInput, MutableList<String>>>()
        controller.physicalInputProfile.buttons.forEach { (rawKey, rawValue) ->
            val inputName = (rawKey as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
            val button = rawValue as? GCControllerButtonInput ?: return@forEach
            val existing = aliasesByButton.firstOrNull { it.first === button }
            if (existing != null) {
                existing.second.add(inputName)
            } else {
                aliasesByButton.add(button to mutableListOf(inputName))
            }
        }

        val initiallyPressed = mutableSetOf<GameControllerButtonId>()
        val trackedButtons = mutableListOf<TrackedButton>()

        aliasesByButton.forEach { (button, names) ->
            val canonicalName =
                names.firstOrNull(::matchesDefaultIosPttButton)
                    ?: names.first()
            if (button.pressed) {
                initiallyPressed.add(GameControllerButtonId.IosGcButton(canonicalName))
            }
            button.pressedChangedHandler = { _, _, pressed ->
                GameControllerPushToTalkRuntime.onIosButtonEvent(
                    inputName = canonicalName,
                    isPressed = pressed,
                    controllerKey = controllerKey,
                )
            }
            trackedButtons.add(TrackedButton(button = button, aliases = names.toList()))
        }

        val entry =
            AttachedController(
                controller = controller,
                controllerKey = controllerKey,
                buttons = trackedButtons,
            )
        attached.add(entry)
        syncConnectedControllerState()
        syncSystemGestureStates(
            entry = entry,
            preferences = GameControllerPushToTalkRuntime.preferences.value,
            bindModeActive = GameControllerPushToTalkRuntime.state.value.bindModeActive,
        )
        if (initiallyPressed.isNotEmpty()) {
            GameControllerPushToTalkRuntime.onControllerAttached(
                controllerKey = controllerKey,
                initiallyPressedButtons = initiallyPressed,
            )
        }
    }

    private fun detachController(controller: GCController) {
        val index = attached.indexOfFirst { it.controller === controller }
        if (index < 0) {
            syncConnectedControllerState()
            GameControllerPushToTalkRuntime.onControllerDisconnected(null)
            return
        }
        val entry = attached.removeAt(index)
        entry.buttons.forEach { tracked ->
            tracked.button.preferredSystemGestureState = GCSystemGestureStateEnabled
            tracked.button.pressedChangedHandler = null
        }
        syncConnectedControllerState()
        GameControllerPushToTalkRuntime.onControllerDisconnected(entry.controllerKey)
    }

    private fun syncAllSystemGestureStates() {
        if (attached.isEmpty()) return
        val preferences = GameControllerPushToTalkRuntime.preferences.value
        val bindModeActive = GameControllerPushToTalkRuntime.state.value.bindModeActive
        attached.forEach { entry ->
            syncSystemGestureStates(
                entry = entry,
                preferences = preferences,
                bindModeActive = bindModeActive,
            )
        }
    }

    private fun syncSystemGestureStates(
        entry: AttachedController,
        preferences: GameControllerPushToTalkPreferences,
        bindModeActive: Boolean,
    ) {
        entry.buttons.forEach { tracked ->
            val disableSystemGesture =
                shouldDisableIosSystemGestureForButton(
                    inputNames = tracked.aliases,
                    preferences = preferences,
                    bindModeActive = bindModeActive,
                )
            tracked.button.preferredSystemGestureState =
                if (disableSystemGesture) {
                    GCSystemGestureStateDisabled
                } else {
                    GCSystemGestureStateEnabled
                }
        }
    }
}
