package build.raft.app.voice

import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.raftSharedPreferenceStore
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Android `InputDevice` source masks mirrored in common code so button recognition and unit tests
 * stay platform-neutral.
 *
 * Note: `SOURCE_GAMEPAD` (`0x00000401`) and `SOURCE_DPAD` (`0x00000201`) share `SOURCE_CLASS_BUTTON`
 * (`0x00000001`) with `SOURCE_KEYBOARD` (`0x00000101`), so checks MUST test full mask equality
 * (`(sources and mask) == mask`) rather than `(sources and mask) != 0`.
 */
public const val ANDROID_INPUT_SOURCE_KEYBOARD: Int = 0x00000101
public const val ANDROID_INPUT_SOURCE_DPAD: Int = 0x00000201
public const val ANDROID_INPUT_SOURCE_GAMEPAD: Int = 0x00000401
public const val ANDROID_INPUT_SOURCE_JOYSTICK: Int = 0x01000010

/** Android `KeyEvent` key codes for default push-to-talk controller triggers. */
public const val ANDROID_KEYCODE_BUTTON_C: Int = 98
public const val ANDROID_KEYCODE_MEDIA_RECORD: Int = 130
public const val ANDROID_KEYCODE_BUTTON_2: Int = 189
public const val ANDROID_KEYCODE_VOICE_ASSIST: Int = 231

/** Standard Apple `GCInput*` names recognized by default on iOS controllers. */
public const val IOS_GC_INPUT_BUTTON_SHARE: String = "Button Share"
public const val IOS_GC_INPUT_BUTTON_OPTIONS: String = "Button Options"

private const val ANDROID_KEYCODE_PREFIX: String = "android:keycode:"
private const val IOS_GC_BUTTON_PREFIX: String = "ios:gc:"

/** Persisted preference keys inside the local `SharedPreferenceStore`. */
internal const val KEY_GAME_CONTROLLER_PTT_ENABLED: String = "voice_dictation:controller_ptt_enabled"
internal const val KEY_GAME_CONTROLLER_PTT_AUTO_SEND: String = "voice_dictation:controller_ptt_auto_send"
internal const val KEY_GAME_CONTROLLER_PTT_BUTTON_ID: String = "voice_dictation:controller_ptt_button_id"

/** Platform-neutral identifier for a game controller button trigger. */
public sealed interface GameControllerButtonId {
    /** Canonical persisted identifier, e.g. `"android:keycode:189"` or `"ios:gc:Button Share"`. */
    public val id: String

    /** Human-readable hardware button label for Settings UI. */
    public fun displayLabel(): String

    public data class AndroidKeyCode(val keyCode: Int) : GameControllerButtonId {
        override val id: String = "$ANDROID_KEYCODE_PREFIX$keyCode"

        override fun displayLabel(): String = androidKeyCodeDisplayLabel(keyCode)
    }

    public data class IosGcButton(val inputName: String) : GameControllerButtonId {
        public val normalizedName: String = inputName.trim()

        override val id: String = "$IOS_GC_BUTTON_PREFIX$normalizedName"

        override fun displayLabel(): String = iosGcButtonDisplayLabel(normalizedName)
    }
}

/** Parses a persisted [GameControllerButtonId.id] string, or returns `null` if blank or invalid. */
public fun parseGameControllerButtonId(raw: String?): GameControllerButtonId? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        trimmed.startsWith(ANDROID_KEYCODE_PREFIX) -> {
            val code = trimmed.removePrefix(ANDROID_KEYCODE_PREFIX).toIntOrNull() ?: return null
            if (code <= 0) null else GameControllerButtonId.AndroidKeyCode(code)
        }
        trimmed.startsWith(IOS_GC_BUTTON_PREFIX) -> {
            val name = trimmed.removePrefix(IOS_GC_BUTTON_PREFIX).trim()
            if (name.isEmpty()) null else GameControllerButtonId.IosGcButton(name)
        }
        else -> null
    }
}

/** True when [sources] includes `InputDevice.SOURCE_GAMEPAD` or `InputDevice.SOURCE_JOYSTICK`. */
public fun isAndroidGamepadOrJoystickSource(sources: Int): Boolean =
    (sources and ANDROID_INPUT_SOURCE_GAMEPAD) == ANDROID_INPUT_SOURCE_GAMEPAD ||
        (sources and ANDROID_INPUT_SOURCE_JOYSTICK) == ANDROID_INPUT_SOURCE_JOYSTICK

/** True when [sources] indicates a game controller (`SOURCE_GAMEPAD`, `SOURCE_JOYSTICK`, or `SOURCE_DPAD`). */
public fun isAndroidControllerSource(sources: Int): Boolean =
    isAndroidGamepadOrJoystickSource(sources) ||
        (sources and ANDROID_INPUT_SOURCE_DPAD) == ANDROID_INPUT_SOURCE_DPAD

/**
 * Smart default Android push-to-talk trigger matching:
 * - `KEYCODE_BUTTON_2` (189 — Evdev `BTN_1`, which `joycon2android` maps Switch 2 C/Chat to)
 * - `KEYCODE_BUTTON_C` (98 — Evdev `BTN_C`, Switch Capture / generic C button)
 * - `KEYCODE_VOICE_ASSIST` (231) / `KEYCODE_MEDIA_RECORD` (130) when from `SOURCE_GAMEPAD` / `SOURCE_JOYSTICK`
 */
public fun matchesDefaultAndroidPttButton(keyCode: Int, sources: Int): Boolean {
    if (!isAndroidControllerSource(sources)) return false
    return when (keyCode) {
        ANDROID_KEYCODE_BUTTON_2,
        ANDROID_KEYCODE_BUTTON_C,
        -> true
        ANDROID_KEYCODE_VOICE_ASSIST,
        ANDROID_KEYCODE_MEDIA_RECORD,
        -> isAndroidGamepadOrJoystickSource(sources)
        else -> false
    }
}

/**
 * Smart default iOS push-to-talk trigger matching:
 * - Dedicated Share / Capture / Chat button (`GCInputButtonShare` / `"Button Share"`)
 * - Dedicated Options button (`GCInputButtonOptions` / `"Button Options"`)
 *
 * Ordinary navigation buttons (A/B/X/Y/D-pad/shoulders/triggers/menu) are ignored by default
 * unless the user explicitly binds one via Settings.
 */
public fun matchesDefaultIosPttButton(inputName: String): Boolean {
    val normalized = inputName.trim()
    return normalized.equals(IOS_GC_INPUT_BUTTON_SHARE, ignoreCase = true) ||
        normalized.equals(IOS_GC_INPUT_BUTTON_OPTIONS, ignoreCase = true)
}

/**
 * Resolves whether [button] matches the active push-to-talk trigger given [customButton] (or smart
 * defaults when `null`). Android events always require a controller [androidSources] mask.
 */
public fun matchesGameControllerPttButton(
    button: GameControllerButtonId,
    customButton: GameControllerButtonId?,
    androidSources: Int? = null,
): Boolean =
    when (button) {
        is GameControllerButtonId.AndroidKeyCode -> {
            val sources = androidSources ?: 0
            if (!isAndroidControllerSource(sources)) {
                false
            } else if (customButton != null) {
                customButton is GameControllerButtonId.AndroidKeyCode && customButton.keyCode == button.keyCode
            } else {
                matchesDefaultAndroidPttButton(keyCode = button.keyCode, sources = sources)
            }
        }
        is GameControllerButtonId.IosGcButton -> {
            if (customButton != null) {
                customButton is GameControllerButtonId.IosGcButton &&
                    customButton.normalizedName.equals(button.normalizedName, ignoreCase = true)
            } else {
                matchesDefaultIosPttButton(button.normalizedName)
            }
        }
    }

private fun androidKeyCodeDisplayLabel(keyCode: Int): String =
    when (keyCode) {
        96 -> "Button A"
        97 -> "Button B"
        ANDROID_KEYCODE_BUTTON_C -> "Button C"
        99 -> "Button X"
        100 -> "Button Y"
        101 -> "Button Z"
        102 -> "L1"
        103 -> "R1"
        104 -> "L2"
        105 -> "R2"
        106 -> "Thumb L"
        107 -> "Thumb R"
        108 -> "Start"
        109 -> "Select"
        110 -> "Mode"
        ANDROID_KEYCODE_MEDIA_RECORD -> "Media Record"
        ANDROID_KEYCODE_BUTTON_2 -> "Button 2 (C)"
        ANDROID_KEYCODE_VOICE_ASSIST -> "Voice Assist"
        in 188..203 -> "Button ${keyCode - 187}"
        else -> "Key #$keyCode"
    }

private fun iosGcButtonDisplayLabel(inputName: String): String =
    when {
        inputName.equals(IOS_GC_INPUT_BUTTON_SHARE, ignoreCase = true) -> "Share"
        inputName.equals(IOS_GC_INPUT_BUTTON_OPTIONS, ignoreCase = true) -> "Options"
        inputName.equals("Button Menu", ignoreCase = true) -> "Menu"
        inputName.equals("Button Home", ignoreCase = true) -> "Home"
        inputName.isNotBlank() -> inputName
        else -> "Controller Button"
    }

/** User preferences for OS game controller push-to-talk voice dictation. */
public data class GameControllerPushToTalkPreferences(
    val enabled: Boolean = true,
    val autoSendOnRelease: Boolean = true,
    val customButtonId: String? = null,
) {
    public val customButton: GameControllerButtonId?
        get() = parseGameControllerButtonId(customButtonId)
}

/** Persistence abstraction for [GameControllerPushToTalkPreferences]. */
public interface GameControllerPushToTalkSettingsRepository {
    public fun readSync(): GameControllerPushToTalkPreferences

    public fun saveSync(preferences: GameControllerPushToTalkPreferences)
}

/** Local [SharedPreferenceStore]-backed persistence for controller push-to-talk settings. */
public class KeyValueGameControllerPushToTalkSettingsRepository(
    private val store: SharedPreferenceStore,
) : GameControllerPushToTalkSettingsRepository {
    override fun readSync(): GameControllerPushToTalkPreferences {
        val enabled = parseStoredBoolean(store.getString(KEY_GAME_CONTROLLER_PTT_ENABLED), default = true)
        val autoSend = parseStoredBoolean(store.getString(KEY_GAME_CONTROLLER_PTT_AUTO_SEND), default = true)
        val customButtonId = parseGameControllerButtonId(store.getString(KEY_GAME_CONTROLLER_PTT_BUTTON_ID))?.id
        return GameControllerPushToTalkPreferences(
            enabled = enabled,
            autoSendOnRelease = autoSend,
            customButtonId = customButtonId,
        )
    }

    override fun saveSync(preferences: GameControllerPushToTalkPreferences) {
        store.putString(KEY_GAME_CONTROLLER_PTT_ENABLED, preferences.enabled.toString())
        store.putString(KEY_GAME_CONTROLLER_PTT_AUTO_SEND, preferences.autoSendOnRelease.toString())
        store.putString(
            KEY_GAME_CONTROLLER_PTT_BUTTON_ID,
            parseGameControllerButtonId(preferences.customButtonId)?.id,
        )
    }

    private fun parseStoredBoolean(raw: String?, default: Boolean): Boolean =
        when (raw?.trim()?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> default
        }
}

/** Observable state of [GameControllerPushToTalkController]. */
public data class GameControllerPushToTalkState(
    val holding: Boolean = false,
    val activeButton: GameControllerButtonId? = null,
    val activeControllerKey: String? = null,
    val activeConversationKey: String? = null,
    val requireReleaseBeforeNextPress: Boolean = false,
    val bindModeActive: Boolean = false,
)

/** Side-effect callbacks invoked by [GameControllerPushToTalkController]. */
public interface GameControllerPushToTalkCallbacks {
    public fun onStartDictation()

    public fun onStopDictationKeepDraft()

    public fun onStopDictationAndAutoSend()

    public fun onCancelDictationNoSend()

    public fun onButtonBound(button: GameControllerButtonId)
}

/**
 * Pure, platform-neutral hold-to-talk safety state machine for OS game controller events.
 *
 * Enforces all three safety guards and release-latch invariants:
 * 1. Controller disconnect while holding -> immediately cancel dictation, DO NOT auto-send, latch
 *    [GameControllerPushToTalkState.requireReleaseBeforeNextPress].
 * 2. App goes to background while holding -> immediately cancel dictation, DO NOT auto-send, latch
 *    [GameControllerPushToTalkState.requireReleaseBeforeNextPress].
 * 3. Active conversation / thread changes while holding -> immediately cancel dictation, DO NOT
 *    auto-send (preventing voice from conversation A from sending to conversation B), latch
 *    [GameControllerPushToTalkState.requireReleaseBeforeNextPress].
 * 4. Release latch -> whenever `requireReleaseBeforeNextPress == true` (including when a controller
 *    attaches with the trigger button already held), ignore `isPressed = true` until a clean
 *    `isPressed = false` arrives; only a fresh `false -> true` edge starts dictation.
 * 5. Bind mode -> captures the next controller button press into custom preferences without
 *    starting dictation.
 */
public class GameControllerPushToTalkController(
    private val preferencesProvider: () -> GameControllerPushToTalkPreferences,
    private val canStartDictation: () -> Boolean,
    private val currentConversationKey: () -> String?,
    private val isAppForeground: () -> Boolean,
    private val callbacks: GameControllerPushToTalkCallbacks,
) {
    private val stateFlow = MutableStateFlow(GameControllerPushToTalkState())
    public val state: StateFlow<GameControllerPushToTalkState> = stateFlow.asStateFlow()

    private var trackedConversationKey: String? = currentConversationKey()

    public fun startBindMode() {
        cancelActiveHoldIfNeeded(latchRelease = true)
        stateFlow.value = stateFlow.value.copy(bindModeActive = true)
    }

    public fun cancelBindMode() {
        if (stateFlow.value.bindModeActive) {
            stateFlow.value = stateFlow.value.copy(bindModeActive = false)
        }
    }

    /**
     * Called when a controller connects or is discovered at attach time. If the active PTT button
     * is already held down at attach time, latches [GameControllerPushToTalkState.requireReleaseBeforeNextPress]
     * so dictation does not start until the user releases and presses cleanly.
     */
    public fun onControllerAttached(
        controllerKey: String,
        initiallyPressedButtons: Set<GameControllerButtonId>,
        androidSources: Int? = null,
    ) {
        if (initiallyPressedButtons.isEmpty()) return
        val prefs = preferencesProvider()
        if (!prefs.enabled) return
        val anyTriggerHeld =
            initiallyPressedButtons.any { button ->
                matchesGameControllerPttButton(
                    button = button,
                    customButton = prefs.customButton,
                    androidSources = androidSources,
                )
            }
        if (anyTriggerHeld) {
            stateFlow.value = stateFlow.value.copy(requireReleaseBeforeNextPress = true)
        }
    }

    /**
     * Processes one controller button transition.
     *
     * @return `true` when Raft consumed the event (active PTT trigger or Settings Bind Mode);
     *   `false` for all other buttons so normal navigation/input is undisturbed.
     */
    public fun onButtonEvent(
        button: GameControllerButtonId,
        isPressed: Boolean,
        controllerKey: String,
        androidSources: Int? = null,
        isRepeat: Boolean = false,
    ): Boolean {
        val current = stateFlow.value

        // Bind Mode takes priority over dictation and only accepts real controller buttons.
        if (current.bindModeActive) {
            if (button is GameControllerButtonId.AndroidKeyCode && !isAndroidControllerSource(androidSources ?: 0)) {
                return false
            }
            if (isRepeat) return true
            if (isPressed) {
                stateFlow.value =
                    current.copy(
                        bindModeActive = false,
                        requireReleaseBeforeNextPress = true,
                    )
                callbacks.onButtonBound(button)
            } else {
                stateFlow.value = current.copy(requireReleaseBeforeNextPress = false)
            }
            return true
        }

        val prefs = preferencesProvider()
        if (!prefs.enabled) {
            if (current.holding) {
                cancelActiveHoldIfNeeded(latchRelease = isPressed)
            }
            return false
        }

        val matchesTrigger =
            matchesGameControllerPttButton(
                button = button,
                customButton = prefs.customButton,
                androidSources = androidSources,
            )
        if (!matchesTrigger) {
            return false
        }

        // Ignore key repeats on Android while still consuming them so held triggers don't leak.
        if (isRepeat) {
            return true
        }

        if (!isPressed) {
            return handleTriggerRelease(current, button)
        }

        return handleTriggerPress(current, button, controllerKey)
    }

    private fun handleTriggerPress(
        current: GameControllerPushToTalkState,
        button: GameControllerButtonId,
        controllerKey: String,
    ): Boolean {
        if (current.requireReleaseBeforeNextPress) {
            return true
        }
        if (current.holding) {
            return true
        }
        val conversationKey = currentConversationKey()
        if (!isAppForeground() || conversationKey == null || !canStartDictation()) {
            return false
        }
        trackedConversationKey = conversationKey
        stateFlow.value =
            current.copy(
                holding = true,
                activeButton = button,
                activeControllerKey = controllerKey,
                activeConversationKey = conversationKey,
                requireReleaseBeforeNextPress = false,
            )
        callbacks.onStartDictation()
        return true
    }

    private fun handleTriggerRelease(
        current: GameControllerPushToTalkState,
        button: GameControllerButtonId,
    ): Boolean {
        if (!current.holding) {
            if (current.requireReleaseBeforeNextPress) {
                stateFlow.value = current.copy(requireReleaseBeforeNextPress = false)
                return true
            }
            return currentConversationKey() != null && canStartDictation()
        }

        if (current.activeButton != null && current.activeButton != button) {
            return true
        }

        val activeConversation = current.activeConversationKey
        val nowConversation = currentConversationKey()
        val pressStillValid =
            isAppForeground() &&
                activeConversation != null &&
                activeConversation == nowConversation

        stateFlow.value =
            current.copy(
                holding = false,
                activeButton = null,
                activeControllerKey = null,
                activeConversationKey = null,
                requireReleaseBeforeNextPress = false,
            )

        if (!pressStillValid) {
            callbacks.onCancelDictationNoSend()
            return true
        }

        val prefs = preferencesProvider()
        if (prefs.autoSendOnRelease) {
            callbacks.onStopDictationAndAutoSend()
        } else {
            callbacks.onStopDictationKeepDraft()
        }
        return true
    }

    /** Safety Guard 1: controller disconnected while holding -> cancel without auto-send and latch release. */
    public fun onControllerDisconnected(controllerKey: String? = null) {
        val current = stateFlow.value
        if (!current.holding) return
        if (controllerKey != null && current.activeControllerKey != null && current.activeControllerKey != controllerKey) {
            return
        }
        invalidateHoldAndCancel()
    }

    /** Safety Guard 2: app backgrounded while holding -> cancel without auto-send and latch release. */
    public fun onAppForegroundChanged(foreground: Boolean) {
        if (foreground) return
        val current = stateFlow.value
        if (current.bindModeActive) {
            stateFlow.value = current.copy(bindModeActive = false)
        }
        if (stateFlow.value.holding) {
            invalidateHoldAndCancel()
        } else {
            // Also abort any in-flight release submit-flush so backgrounding never auto-sends.
            callbacks.onCancelDictationNoSend()
        }
    }

    /** Safety Guard 3: active conversation / thread changed while holding -> cancel without auto-send and latch release. */
    public fun onConversationChanged(conversationKey: String?) {
        val previous = trackedConversationKey
        trackedConversationKey = conversationKey
        if (previous == conversationKey) return
        val current = stateFlow.value
        if (current.holding && current.activeConversationKey != conversationKey) {
            invalidateHoldAndCancel()
        } else if (previous != null) {
            // Abort any pending submit-flush from the previous conversation.
            callbacks.onCancelDictationNoSend()
        }
    }

    /** Called when preferences change (e.g., user disables controller PTT). */
    public fun onPreferencesChanged(preferences: GameControllerPushToTalkPreferences) {
        if (!preferences.enabled && stateFlow.value.holding) {
            invalidateHoldAndCancel()
        }
    }

    internal fun reset() {
        trackedConversationKey = currentConversationKey()
        stateFlow.value = GameControllerPushToTalkState()
    }

    private fun cancelActiveHoldIfNeeded(latchRelease: Boolean) {
        if (!stateFlow.value.holding) return
        stateFlow.value =
            stateFlow.value.copy(
                holding = false,
                activeButton = null,
                activeControllerKey = null,
                activeConversationKey = null,
                requireReleaseBeforeNextPress = latchRelease,
            )
        callbacks.onCancelDictationNoSend()
    }

    private fun invalidateHoldAndCancel() {
        stateFlow.value =
            stateFlow.value.copy(
                holding = false,
                activeButton = null,
                activeControllerKey = null,
                activeConversationKey = null,
                requireReleaseBeforeNextPress = true,
            )
        callbacks.onCancelDictationNoSend()
    }
}

/** Active composer target that executes dictation actions on behalf of [GameControllerPushToTalkRuntime]. */
public interface GameControllerPushToTalkComposerTarget {
    public val conversationKey: String

    public fun canStartDictation(): Boolean

    public fun onStartDictation()

    public fun onStopDictationKeepDraft()

    public fun onStopDictationAndAutoSend()

    public fun onCancelDictationNoSend()
}

/**
 * Process-wide coordinator bridging platform controller observers (Android `RaftCmpActivity` +
 * `InputManager`, iOS `GCController`) with Settings preferences/Bind Mode and the active composer.
 */
public object GameControllerPushToTalkRuntime {
    @Volatile
    private var loaded: Boolean = false

    private var repositoryOverride: GameControllerPushToTalkSettingsRepository? = null
    private var foregroundOverride: (() -> Boolean)? = null
    private var activeTarget: GameControllerPushToTalkComposerTarget? = null

    private val preferencesFlow = MutableStateFlow(GameControllerPushToTalkPreferences())
    public val preferences: StateFlow<GameControllerPushToTalkPreferences> = preferencesFlow.asStateFlow()

    private val controller: GameControllerPushToTalkController =
        GameControllerPushToTalkController(
            preferencesProvider = {
                ensureLoaded()
                preferencesFlow.value
            },
            canStartDictation = { activeTarget?.canStartDictation() == true },
            currentConversationKey = { activeTarget?.conversationKey },
            isAppForeground = { foregroundOverride?.invoke() ?: RaftProcessForegroundGate.foreground.value },
            callbacks =
                object : GameControllerPushToTalkCallbacks {
                    override fun onStartDictation() {
                        activeTarget?.onStartDictation()
                    }

                    override fun onStopDictationKeepDraft() {
                        activeTarget?.onStopDictationKeepDraft()
                    }

                    override fun onStopDictationAndAutoSend() {
                        activeTarget?.onStopDictationAndAutoSend()
                    }

                    override fun onCancelDictationNoSend() {
                        activeTarget?.onCancelDictationNoSend()
                    }

                    override fun onButtonBound(button: GameControllerButtonId) {
                        setCustomButton(button)
                    }
                },
        )

    public val state: StateFlow<GameControllerPushToTalkState> = controller.state

    private fun repository(): GameControllerPushToTalkSettingsRepository =
        repositoryOverride ?: KeyValueGameControllerPushToTalkSettingsRepository(raftSharedPreferenceStore())

    /** Idempotently loads saved preferences from the local store once stores are ready. */
    public fun ensureLoaded() {
        if (loaded) return
        val stored = runCatching { repository().readSync() }.getOrNull() ?: return
        loaded = true
        preferencesFlow.value = stored
    }

    public fun setEnabled(enabled: Boolean) {
        ensureLoaded()
        updatePreferences(preferencesFlow.value.copy(enabled = enabled))
    }

    public fun setAutoSendOnRelease(autoSendOnRelease: Boolean) {
        ensureLoaded()
        updatePreferences(preferencesFlow.value.copy(autoSendOnRelease = autoSendOnRelease))
    }

    public fun setCustomButton(button: GameControllerButtonId?) {
        ensureLoaded()
        updatePreferences(preferencesFlow.value.copy(customButtonId = button?.id))
    }

    public fun resetCustomButton() {
        setCustomButton(null)
    }

    public fun startBindMode() {
        ensureLoaded()
        controller.startBindMode()
    }

    public fun cancelBindMode() {
        controller.cancelBindMode()
    }

    public fun registerComposerTarget(target: GameControllerPushToTalkComposerTarget) {
        val previous = activeTarget
        if (previous != null && previous !== target && previous.conversationKey != target.conversationKey) {
            // Cancel on the outgoing target before switching activeTarget so the previous composer
            // receives Safety Guard 3 cancellation cleanly.
            controller.onConversationChanged(target.conversationKey)
        }
        activeTarget = target
        controller.onConversationChanged(target.conversationKey)
    }

    public fun unregisterComposerTarget(target: GameControllerPushToTalkComposerTarget) {
        if (activeTarget !== target) return
        controller.onConversationChanged(null)
        activeTarget = null
    }

    public fun onAndroidKeyEvent(
        keyCode: Int,
        sources: Int,
        isDown: Boolean,
        repeatCount: Int,
        deviceId: Int,
    ): Boolean {
        if (keyCode <= 0) return false
        return controller.onButtonEvent(
            button = GameControllerButtonId.AndroidKeyCode(keyCode),
            isPressed = isDown,
            controllerKey = androidGameControllerKey(deviceId),
            androidSources = sources,
            isRepeat = repeatCount > 0,
        )
    }

    public fun onIosButtonEvent(
        inputName: String,
        isPressed: Boolean,
        controllerKey: String,
    ): Boolean {
        val normalized = inputName.trim()
        if (normalized.isEmpty()) return false
        return controller.onButtonEvent(
            button = GameControllerButtonId.IosGcButton(normalized),
            isPressed = isPressed,
            controllerKey = controllerKey,
        )
    }

    public fun onControllerAttached(
        controllerKey: String,
        initiallyPressedButtons: Set<GameControllerButtonId>,
        androidSources: Int? = null,
    ) {
        controller.onControllerAttached(
            controllerKey = controllerKey,
            initiallyPressedButtons = initiallyPressedButtons,
            androidSources = androidSources,
        )
    }

    public fun onControllerDisconnected(controllerKey: String? = null) {
        controller.onControllerDisconnected(controllerKey)
    }

    public fun onAppForegroundChanged(foreground: Boolean) {
        controller.onAppForegroundChanged(foreground)
    }

    private fun updatePreferences(next: GameControllerPushToTalkPreferences) {
        loaded = true
        preferencesFlow.value = next
        runCatching { repository().saveSync(next) }
        controller.onPreferencesChanged(next)
    }

    internal fun resetForTests(
        repository: GameControllerPushToTalkSettingsRepository? = null,
        foregroundProvider: (() -> Boolean)? = null,
    ) {
        activeTarget = null
        repositoryOverride = repository
        foregroundOverride = foregroundProvider
        loaded = false
        preferencesFlow.value = repository?.readSync() ?: GameControllerPushToTalkPreferences()
        if (repository != null) loaded = true
        controller.reset()
    }
}

public fun androidGameControllerKey(deviceId: Int): String = "android:device:$deviceId"

/** Whether this platform supports OS game controller push-to-talk (Android & iOS). */
internal expect fun raftPlatformSupportsGameControllerPushToTalk(): Boolean
