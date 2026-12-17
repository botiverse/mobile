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

/**
 * Whether an iOS `GCControllerButtonInput` with [inputNames] should request
 * `GCSystemGestureStateDisabled` so holding it for push-to-talk (or capturing it in Bind Mode)
 * does not trigger iOS system gestures such as screenshot or screen recording on `Button Share`.
 */
public fun shouldDisableIosSystemGestureForButton(
    inputNames: Collection<String>,
    preferences: GameControllerPushToTalkPreferences,
    bindModeActive: Boolean,
): Boolean {
    if (!preferences.enabled) return false
    if (bindModeActive) return true
    val custom = preferences.customButton
    return inputNames.any { rawName ->
        val normalized = rawName.trim()
        normalized.isNotEmpty() &&
            matchesGameControllerPttButton(
                button = GameControllerButtonId.IosGcButton(normalized),
                customButton = custom,
            )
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
    val hasConnectedController: Boolean = false,
    val holding: Boolean = false,
    val pendingReleaseFlush: Boolean = false,
    val activeButton: GameControllerButtonId? = null,
    val activeControllerKey: String? = null,
    val activeConversationKey: String? = null,
    val requireReleaseBeforeNextPress: Boolean = false,
    val bindModeActive: Boolean = false,
) {
    /** True while the controller owns either an active hold or its own pending post-release flush. */
    public val controllerOwnsSession: Boolean
        get() = holding || pendingReleaseFlush
}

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

    public fun setHasConnectedController(connected: Boolean) {
        val current = stateFlow.value
        val cancelBind = !connected && current.bindModeActive
        if (current.hasConnectedController == connected && !cancelBind) return
        stateFlow.value =
            current.copy(
                hasConnectedController = connected,
                bindModeActive = if (cancelBind) false else current.bindModeActive,
            )
    }

    public fun startBindMode() {
        val current = stateFlow.value
        if (current.controllerOwnsSession) {
            cancelOwnedSessionIfNeeded(latchRelease = current.holding)
        }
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
            if (current.controllerOwnsSession) {
                cancelOwnedSessionIfNeeded(latchRelease = current.holding && isPressed)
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
                pendingReleaseFlush = false,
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

        if (!pressStillValid) {
            stateFlow.value =
                current.copy(
                    holding = false,
                    pendingReleaseFlush = false,
                    activeButton = null,
                    activeControllerKey = null,
                    activeConversationKey = null,
                    requireReleaseBeforeNextPress = false,
                )
            callbacks.onCancelDictationNoSend()
            return true
        }

        val prefs = preferencesProvider()
        if (prefs.autoSendOnRelease) {
            stateFlow.value =
                current.copy(
                    holding = false,
                    pendingReleaseFlush = true,
                    activeButton = null,
                    activeControllerKey = current.activeControllerKey,
                    activeConversationKey = activeConversation,
                    requireReleaseBeforeNextPress = false,
                )
            callbacks.onStopDictationAndAutoSend()
        } else {
            stateFlow.value =
                current.copy(
                    holding = false,
                    pendingReleaseFlush = false,
                    activeButton = null,
                    activeControllerKey = null,
                    activeConversationKey = null,
                    requireReleaseBeforeNextPress = false,
                )
            callbacks.onStopDictationKeepDraft()
        }
        return true
    }

    /**
     * Marks a controller-initiated post-release submit flush as settled (sent, dropped, or
     * cancelled) so subsequent backgrounding/conversation switches will never touch an unrelated
     * dictation session.
     */
    public fun onReleaseFlushFinished(conversationKey: String? = null) {
        val current = stateFlow.value
        if (!current.pendingReleaseFlush) return
        if (conversationKey != null && current.activeConversationKey != null && current.activeConversationKey != conversationKey) {
            return
        }
        stateFlow.value =
            current.copy(
                pendingReleaseFlush = false,
                activeControllerKey = if (current.holding) current.activeControllerKey else null,
                activeConversationKey = if (current.holding) current.activeConversationKey else null,
            )
    }

    /** Safety Guard 1: controller disconnected while owning a hold or release flush -> cancel without auto-send. */
    public fun onControllerDisconnected(controllerKey: String? = null) {
        val current = stateFlow.value
        if (current.bindModeActive && (controllerKey == null || !current.hasConnectedController)) {
            stateFlow.value = current.copy(bindModeActive = false)
        }
        val latest = stateFlow.value
        if (!latest.controllerOwnsSession) return
        if (controllerKey != null && latest.activeControllerKey != null && latest.activeControllerKey != controllerKey) {
            return
        }
        invalidateOwnedSessionAndCancel(latchRelease = latest.holding)
    }

    /** Safety Guard 2: app backgrounded while owning a hold or release flush -> cancel without auto-send. */
    public fun onAppForegroundChanged(foreground: Boolean) {
        if (foreground) return
        val current = stateFlow.value
        if (current.bindModeActive) {
            stateFlow.value = current.copy(bindModeActive = false)
        }
        val latest = stateFlow.value
        if (latest.controllerOwnsSession) {
            invalidateOwnedSessionAndCancel(latchRelease = latest.holding)
        }
    }

    /** Safety Guard 3: active conversation / thread changed while owning a hold or release flush -> cancel without auto-send. */
    public fun onConversationChanged(conversationKey: String?) {
        val previous = trackedConversationKey
        trackedConversationKey = conversationKey
        if (previous == conversationKey) return
        val current = stateFlow.value
        if (current.controllerOwnsSession && current.activeConversationKey != conversationKey) {
            invalidateOwnedSessionAndCancel(latchRelease = current.holding)
        }
    }

    /** Called when preferences change (e.g., user disables controller PTT). */
    public fun onPreferencesChanged(preferences: GameControllerPushToTalkPreferences) {
        val current = stateFlow.value
        if (!preferences.enabled && current.controllerOwnsSession) {
            invalidateOwnedSessionAndCancel(latchRelease = current.holding)
        }
    }

    internal fun reset() {
        trackedConversationKey = currentConversationKey()
        stateFlow.value = GameControllerPushToTalkState()
    }

    private fun cancelOwnedSessionIfNeeded(latchRelease: Boolean) {
        if (!stateFlow.value.controllerOwnsSession) return
        invalidateOwnedSessionAndCancel(latchRelease = latchRelease)
    }

    private fun invalidateOwnedSessionAndCancel(latchRelease: Boolean) {
        stateFlow.value =
            stateFlow.value.copy(
                holding = false,
                pendingReleaseFlush = false,
                activeButton = null,
                activeControllerKey = null,
                activeConversationKey = null,
                requireReleaseBeforeNextPress = latchRelease || stateFlow.value.requireReleaseBeforeNextPress,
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
    private data class RegisteredComposerTarget(
        val target: GameControllerPushToTalkComposerTarget,
        val registeredSeq: Long,
        var isFocused: Boolean,
        var lastFocusedSeq: Long,
    )

    @Volatile
    private var loaded: Boolean = false

    private var repositoryOverride: GameControllerPushToTalkSettingsRepository? = null
    private var foregroundOverride: (() -> Boolean)? = null
    private var platformConfigObserver: ((GameControllerPushToTalkPreferences, Boolean) -> Unit)? = null
    private var activeTarget: GameControllerPushToTalkComposerTarget? = null
    private val registeredTargets: MutableList<RegisteredComposerTarget> = mutableListOf()
    private var composerRegistrationSeq: Long = 0L
    private var composerFocusSeq: Long = 0L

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

    /**
     * Registers a lightweight platform observer notified whenever preferences or Bind Mode change
     * (used on iOS to keep `GCControllerButtonInput.preferredSystemGestureState` in sync).
     */
    internal fun setPlatformConfigObserver(
        observer: ((preferences: GameControllerPushToTalkPreferences, bindModeActive: Boolean) -> Unit)?,
    ) {
        platformConfigObserver = observer
        observer?.invoke(preferencesFlow.value, controller.state.value.bindModeActive)
    }

    /** Idempotently loads saved preferences from the local store once stores are ready. */
    public fun ensureLoaded() {
        if (loaded) return
        val stored = runCatching { repository().readSync() }.getOrNull() ?: return
        loaded = true
        preferencesFlow.value = stored
        notifyPlatformConfigObserver()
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

    public fun setHasConnectedController(connected: Boolean) {
        val wasBindMode = controller.state.value.bindModeActive
        controller.setHasConnectedController(connected)
        if (wasBindMode != controller.state.value.bindModeActive) {
            notifyPlatformConfigObserver()
        }
    }

    public fun startBindMode() {
        ensureLoaded()
        val wasBindMode = controller.state.value.bindModeActive
        controller.startBindMode()
        if (wasBindMode != controller.state.value.bindModeActive) {
            notifyPlatformConfigObserver()
        }
    }

    public fun cancelBindMode() {
        val wasBindMode = controller.state.value.bindModeActive
        controller.cancelBindMode()
        if (wasBindMode != controller.state.value.bindModeActive) {
            notifyPlatformConfigObserver()
        }
    }

    public fun registerComposerTarget(
        target: GameControllerPushToTalkComposerTarget,
        isFocused: Boolean = false,
    ) {
        val existing = registeredTargets.firstOrNull { it.target === target }
        if (existing != null) {
            updateComposerTargetFocus(target, isFocused)
            return
        }
        val regSeq = ++composerRegistrationSeq
        val focusSeq = if (isFocused) ++composerFocusSeq else 0L
        registeredTargets.add(
            RegisteredComposerTarget(
                target = target,
                registeredSeq = regSeq,
                isFocused = isFocused,
                lastFocusedSeq = focusSeq,
            ),
        )
        syncActiveTarget()
    }

    public fun updateComposerTargetFocus(
        target: GameControllerPushToTalkComposerTarget,
        isFocused: Boolean,
    ) {
        val entry = registeredTargets.firstOrNull { it.target === target } ?: return
        if (entry.isFocused == isFocused) return
        entry.isFocused = isFocused
        if (isFocused) {
            entry.lastFocusedSeq = ++composerFocusSeq
        }
        syncActiveTarget()
    }

    public fun unregisterComposerTarget(target: GameControllerPushToTalkComposerTarget) {
        val removed = registeredTargets.removeAll { it.target === target }
        if (!removed) return
        syncActiveTarget()
    }

    public fun onReleaseFlushFinished(target: GameControllerPushToTalkComposerTarget) {
        controller.onReleaseFlushFinished(conversationKey = target.conversationKey)
    }

    public fun onAndroidKeyEvent(
        keyCode: Int,
        sources: Int,
        isDown: Boolean,
        repeatCount: Int,
        deviceId: Int,
    ): Boolean {
        if (keyCode <= 0) return false
        val wasBindMode = controller.state.value.bindModeActive
        val consumed =
            controller.onButtonEvent(
                button = GameControllerButtonId.AndroidKeyCode(keyCode),
                isPressed = isDown,
                controllerKey = androidGameControllerKey(deviceId),
                androidSources = sources,
                isRepeat = repeatCount > 0,
            )
        if (wasBindMode != controller.state.value.bindModeActive) {
            notifyPlatformConfigObserver()
        }
        return consumed
    }

    public fun onIosButtonEvent(
        inputName: String,
        isPressed: Boolean,
        controllerKey: String,
    ): Boolean {
        val normalized = inputName.trim()
        if (normalized.isEmpty()) return false
        val wasBindMode = controller.state.value.bindModeActive
        val consumed =
            controller.onButtonEvent(
                button = GameControllerButtonId.IosGcButton(normalized),
                isPressed = isPressed,
                controllerKey = controllerKey,
            )
        if (wasBindMode != controller.state.value.bindModeActive) {
            notifyPlatformConfigObserver()
        }
        return consumed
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
        val wasBindMode = controller.state.value.bindModeActive
        controller.onControllerDisconnected(controllerKey)
        if (wasBindMode != controller.state.value.bindModeActive) {
            notifyPlatformConfigObserver()
        }
    }

    public fun onAppForegroundChanged(foreground: Boolean) {
        val wasBindMode = controller.state.value.bindModeActive
        controller.onAppForegroundChanged(foreground)
        if (wasBindMode != controller.state.value.bindModeActive) {
            notifyPlatformConfigObserver()
        }
    }

    private fun resolveActiveTarget(): GameControllerPushToTalkComposerTarget? =
        registeredTargets
            .maxWithOrNull(
                compareBy<RegisteredComposerTarget>(
                    { it.isFocused },
                    { it.lastFocusedSeq },
                    { it.registeredSeq },
                ),
            )?.target

    private fun syncActiveTarget() {
        val previous = activeTarget
        val next = resolveActiveTarget()
        if (previous === next) {
            if (next != null) {
                controller.onConversationChanged(next.conversationKey)
            }
            return
        }
        if (previous != null) {
            // Cancel any controller-owned hold/flush on the outgoing target before switching
            // activeTarget so the previous composer receives Safety Guard 3 cancellation cleanly.
            controller.onConversationChanged(next?.conversationKey)
        }
        activeTarget = next
        controller.onConversationChanged(next?.conversationKey)
    }

    private fun updatePreferences(next: GameControllerPushToTalkPreferences) {
        loaded = true
        preferencesFlow.value = next
        runCatching { repository().saveSync(next) }
        controller.onPreferencesChanged(next)
        notifyPlatformConfigObserver()
    }

    private fun notifyPlatformConfigObserver() {
        platformConfigObserver?.invoke(preferencesFlow.value, controller.state.value.bindModeActive)
    }

    internal fun resetForTests(
        repository: GameControllerPushToTalkSettingsRepository? = null,
        foregroundProvider: (() -> Boolean)? = null,
    ) {
        registeredTargets.clear()
        composerRegistrationSeq = 0L
        composerFocusSeq = 0L
        activeTarget = null
        platformConfigObserver = null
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
