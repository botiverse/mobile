package build.raft.app.voice

import build.raft.app.data.SharedPreferenceStore
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GameControllerPushToTalkTest {
    private class InMemoryPreferenceStore : SharedPreferenceStore {
        private val map = mutableMapOf<String, String>()

        override fun getString(key: String): String? = map[key]

        override fun putString(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    private class RecordingCallbacks : GameControllerPushToTalkCallbacks {
        val events = mutableListOf<String>()
        val boundButtons = mutableListOf<GameControllerButtonId>()

        override fun onStartDictation() {
            events.add("start")
        }

        override fun onStopDictationKeepDraft() {
            events.add("stop_keep_draft")
        }

        override fun onStopDictationAndAutoSend() {
            events.add("stop_auto_send")
        }

        override fun onCancelDictationNoSend() {
            events.add("cancel_no_send")
        }

        override fun onButtonBound(button: GameControllerButtonId) {
            boundButtons.add(button)
            events.add("bound:${button.id}")
        }
    }

    private class FakeComposerTarget(
        override val conversationKey: String,
        var eligible: Boolean = true,
    ) : GameControllerPushToTalkComposerTarget {
        val events = mutableListOf<String>()

        override fun canStartDictation(): Boolean = eligible

        override fun onStartDictation() {
            events.add("start")
        }

        override fun onStopDictationKeepDraft() {
            events.add("stop_keep_draft")
        }

        override fun onStopDictationAndAutoSend() {
            events.add("stop_auto_send")
        }

        override fun onCancelDictationNoSend() {
            events.add("cancel_no_send")
        }
    }

    @AfterTest
    fun tearDown() {
        GameControllerPushToTalkRuntime.resetForTests()
    }

    @Test
    fun androidDefaultMatchingRecognizesSwitch2CAndGamepadVoiceButtonsOnly() {
        // Switch 2 C button mapped by joycon2android (KEYCODE_BUTTON_2 = 189) and Capture/C (98).
        assertTrue(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_BUTTON_2, ANDROID_INPUT_SOURCE_GAMEPAD))
        assertTrue(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_BUTTON_2, ANDROID_INPUT_SOURCE_JOYSTICK))
        assertTrue(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_BUTTON_2, ANDROID_INPUT_SOURCE_DPAD))
        assertTrue(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_BUTTON_C, ANDROID_INPUT_SOURCE_GAMEPAD))
        assertTrue(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_BUTTON_C, ANDROID_INPUT_SOURCE_DPAD))

        // Voice assist (231) and Media Record (130) match on gamepad/joystick, not plain dpad/keyboard.
        assertTrue(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_VOICE_ASSIST, ANDROID_INPUT_SOURCE_GAMEPAD))
        assertTrue(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_MEDIA_RECORD, ANDROID_INPUT_SOURCE_JOYSTICK))
        assertFalse(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_VOICE_ASSIST, ANDROID_INPUT_SOURCE_DPAD))
        assertFalse(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_MEDIA_RECORD, ANDROID_INPUT_SOURCE_DPAD))

        // Ordinary keyboard source (0x101 shares bit 0x01 with SOURCE_GAMEPAD!) must NEVER match.
        assertFalse(isAndroidControllerSource(ANDROID_INPUT_SOURCE_KEYBOARD))
        assertFalse(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_BUTTON_2, ANDROID_INPUT_SOURCE_KEYBOARD))
        assertFalse(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_BUTTON_C, ANDROID_INPUT_SOURCE_KEYBOARD))
        assertFalse(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_VOICE_ASSIST, ANDROID_INPUT_SOURCE_KEYBOARD))
        assertFalse(matchesDefaultAndroidPttButton(ANDROID_KEYCODE_MEDIA_RECORD, ANDROID_INPUT_SOURCE_KEYBOARD))

        // Ordinary navigation / face buttons are ignored by default.
        assertFalse(matchesDefaultAndroidPttButton(96, ANDROID_INPUT_SOURCE_GAMEPAD)) // KEYCODE_BUTTON_A
        assertFalse(matchesDefaultAndroidPttButton(97, ANDROID_INPUT_SOURCE_GAMEPAD)) // KEYCODE_BUTTON_B
        assertFalse(matchesDefaultAndroidPttButton(99, ANDROID_INPUT_SOURCE_GAMEPAD)) // KEYCODE_BUTTON_X
        assertFalse(matchesDefaultAndroidPttButton(100, ANDROID_INPUT_SOURCE_GAMEPAD)) // KEYCODE_BUTTON_Y

        // Custom Android binding overrides default, and still rejects keyboard-only source.
        val customR1 = GameControllerButtonId.AndroidKeyCode(103)
        assertTrue(
            matchesGameControllerPttButton(
                button = customR1,
                customButton = customR1,
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
            ),
        )
        assertFalse(
            matchesGameControllerPttButton(
                button = GameControllerButtonId.AndroidKeyCode(ANDROID_KEYCODE_BUTTON_2),
                customButton = customR1,
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
            ),
        )
        assertFalse(
            matchesGameControllerPttButton(
                button = customR1,
                customButton = customR1,
                androidSources = ANDROID_INPUT_SOURCE_KEYBOARD,
            ),
        )
    }

    @Test
    fun iosDefaultMatchingRecognizesShareAndOptionsAndAllowsCustomOverride() {
        assertTrue(matchesDefaultIosPttButton("Button Share"))
        assertTrue(matchesDefaultIosPttButton("button share"))
        assertTrue(matchesDefaultIosPttButton(" Button Options "))

        // Ordinary navigation / action buttons are ignored by default.
        assertFalse(matchesDefaultIosPttButton("Button A"))
        assertFalse(matchesDefaultIosPttButton("Button B"))
        assertFalse(matchesDefaultIosPttButton("Button X"))
        assertFalse(matchesDefaultIosPttButton("Button Y"))
        assertFalse(matchesDefaultIosPttButton("Direction Pad"))
        assertFalse(matchesDefaultIosPttButton("Right Shoulder"))

        // Custom binding overrides default.
        val customRightShoulder = GameControllerButtonId.IosGcButton("Right Shoulder")
        assertTrue(
            matchesGameControllerPttButton(
                button = GameControllerButtonId.IosGcButton("Right Shoulder"),
                customButton = customRightShoulder,
            ),
        )
        assertFalse(
            matchesGameControllerPttButton(
                button = GameControllerButtonId.IosGcButton("Button Share"),
                customButton = customRightShoulder,
            ),
        )
    }

    @Test
    fun buttonIdParsingAndPreferencesRepositoryRoundTrip() {
        assertEquals(
            GameControllerButtonId.AndroidKeyCode(189),
            parseGameControllerButtonId("android:keycode:189"),
        )
        assertEquals(
            GameControllerButtonId.IosGcButton("Button Share"),
            parseGameControllerButtonId("ios:gc:Button Share"),
        )
        assertNull(parseGameControllerButtonId(null))
        assertNull(parseGameControllerButtonId(""))
        assertNull(parseGameControllerButtonId("android:keycode:0"))
        assertNull(parseGameControllerButtonId("android:keycode:abc"))
        assertNull(parseGameControllerButtonId("ios:gc:   "))
        assertNull(parseGameControllerButtonId("unknown:123"))

        val store = InMemoryPreferenceStore()
        val repo = KeyValueGameControllerPushToTalkSettingsRepository(store)

        // Defaults: enabled=true, autoSendOnRelease=true, customButtonId=null.
        assertEquals(
            GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true, customButtonId = null),
            repo.readSync(),
        )

        val saved =
            GameControllerPushToTalkPreferences(
                enabled = false,
                autoSendOnRelease = false,
                customButtonId = "android:keycode:189",
            )
        repo.saveSync(saved)
        assertEquals(saved, repo.readSync())
        assertEquals(GameControllerButtonId.AndroidKeyCode(189), repo.readSync().customButton)

        // Reset custom button back to default.
        repo.saveSync(saved.copy(enabled = true, customButtonId = null))
        assertNull(repo.readSync().customButtonId)
        assertNull(repo.readSync().customButton)
    }

    @Test
    fun normalPressAndReleaseRespectsAutoSendOnVsOffAndIgnoresKeyRepeats() {
        var prefs = GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true)
        val callbacks = RecordingCallbacks()
        val controller =
            GameControllerPushToTalkController(
                preferencesProvider = { prefs },
                canStartDictation = { true },
                currentConversationKey = { "conv-a" },
                isAppForeground = { true },
                callbacks = callbacks,
            )
        val switchC = GameControllerButtonId.AndroidKeyCode(ANDROID_KEYCODE_BUTTON_2)

        // Press starts dictation.
        assertTrue(
            controller.onButtonEvent(
                button = switchC,
                isPressed = true,
                controllerKey = "pad-1",
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
            ),
        )
        assertTrue(controller.state.value.holding)
        assertEquals(listOf("start"), callbacks.events)

        // Key repeats are consumed but do not re-trigger start.
        assertTrue(
            controller.onButtonEvent(
                button = switchC,
                isPressed = true,
                controllerKey = "pad-1",
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
                isRepeat = true,
            ),
        )
        assertEquals(listOf("start"), callbacks.events)

        // Release with autoSendOnRelease = true triggers stop + auto-send.
        assertTrue(
            controller.onButtonEvent(
                button = switchC,
                isPressed = false,
                controllerKey = "pad-1",
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
            ),
        )
        assertFalse(controller.state.value.holding)
        assertEquals(listOf("start", "stop_auto_send"), callbacks.events)

        // Switch to autoSendOnRelease = false -> keeps transcript in draft instead of sending.
        prefs = prefs.copy(autoSendOnRelease = false)
        assertTrue(
            controller.onButtonEvent(
                button = switchC,
                isPressed = true,
                controllerKey = "pad-1",
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
            ),
        )
        assertTrue(
            controller.onButtonEvent(
                button = switchC,
                isPressed = false,
                controllerKey = "pad-1",
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
            ),
        )
        assertEquals(listOf("start", "stop_auto_send", "start", "stop_keep_draft"), callbacks.events)
    }

    @Test
    fun safetyGuard1DisconnectWhileHoldingCancelsWithoutAutoSendAndLatchesRelease() {
        val callbacks = RecordingCallbacks()
        val controller =
            GameControllerPushToTalkController(
                preferencesProvider = { GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true) },
                canStartDictation = { true },
                currentConversationKey = { "conv-a" },
                isAppForeground = { true },
                callbacks = callbacks,
            )
        val shareButton = GameControllerButtonId.IosGcButton(IOS_GC_INPUT_BUTTON_SHARE)

        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(controller.state.value.holding)

        // Disconnecting an unrelated controller does NOT interrupt active hold.
        controller.onControllerDisconnected(controllerKey = "ios:gc:99")
        assertTrue(controller.state.value.holding)
        assertEquals(listOf("start"), callbacks.events)

        // Disconnecting the active controller cancels immediately, no auto-send, and latches release.
        controller.onControllerDisconnected(controllerKey = "ios:gc:1")
        assertFalse(controller.state.value.holding)
        assertTrue(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("start", "cancel_no_send"), callbacks.events)

        // A pressed event after reconnect is ignored while latched.
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:2"))
        assertFalse(controller.state.value.holding)
        assertEquals(listOf("start", "cancel_no_send"), callbacks.events)

        // Clean release clears the latch without triggering stop/send.
        assertTrue(controller.onButtonEvent(shareButton, isPressed = false, controllerKey = "ios:gc:2"))
        assertFalse(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("start", "cancel_no_send"), callbacks.events)

        // Next fresh false -> true press starts a new dictation cleanly.
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:2"))
        assertTrue(controller.state.value.holding)
        assertEquals(listOf("start", "cancel_no_send", "start"), callbacks.events)
    }

    @Test
    fun safetyGuard2BackgroundWhileHoldingCancelsWithoutAutoSendAndLatchesRelease() {
        var foreground = true
        val callbacks = RecordingCallbacks()
        val controller =
            GameControllerPushToTalkController(
                preferencesProvider = { GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true) },
                canStartDictation = { true },
                currentConversationKey = { "conv-a" },
                isAppForeground = { foreground },
                callbacks = callbacks,
            )
        val switchC = GameControllerButtonId.AndroidKeyCode(ANDROID_KEYCODE_BUTTON_2)

        assertTrue(
            controller.onButtonEvent(switchC, isPressed = true, controllerKey = "pad-1", androidSources = ANDROID_INPUT_SOURCE_GAMEPAD),
        )
        assertTrue(controller.state.value.holding)

        // App goes to background while button is held.
        foreground = false
        controller.onAppForegroundChanged(false)
        assertFalse(controller.state.value.holding)
        assertTrue(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("start", "cancel_no_send"), callbacks.events)

        // Returning to foreground does not clear latch until a clean release arrives.
        foreground = true
        controller.onAppForegroundChanged(true)
        assertTrue(
            controller.onButtonEvent(switchC, isPressed = true, controllerKey = "pad-1", androidSources = ANDROID_INPUT_SOURCE_GAMEPAD),
        )
        assertFalse(controller.state.value.holding)

        // Release clears latch without sending; next press works.
        assertTrue(
            controller.onButtonEvent(switchC, isPressed = false, controllerKey = "pad-1", androidSources = ANDROID_INPUT_SOURCE_GAMEPAD),
        )
        assertFalse(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("start", "cancel_no_send"), callbacks.events)

        assertTrue(
            controller.onButtonEvent(switchC, isPressed = true, controllerKey = "pad-1", androidSources = ANDROID_INPUT_SOURCE_GAMEPAD),
        )
        assertTrue(controller.state.value.holding)
        assertEquals(listOf("start", "cancel_no_send", "start"), callbacks.events)
    }

    @Test
    fun safetyGuard3ConversationSwitchWhileHoldingCancelsWithoutAutoSendAndLatchesRelease() {
        var conversation: String? = "conv-a"
        val callbacks = RecordingCallbacks()
        val controller =
            GameControllerPushToTalkController(
                preferencesProvider = { GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true) },
                canStartDictation = { conversation != null },
                currentConversationKey = { conversation },
                isAppForeground = { true },
                callbacks = callbacks,
            )
        val switchC = GameControllerButtonId.AndroidKeyCode(ANDROID_KEYCODE_BUTTON_C)

        assertTrue(
            controller.onButtonEvent(switchC, isPressed = true, controllerKey = "pad-1", androidSources = ANDROID_INPUT_SOURCE_GAMEPAD),
        )
        assertEquals("conv-a", controller.state.value.activeConversationKey)

        // Active conversation changes from A to B while holding.
        conversation = "conv-b"
        controller.onConversationChanged("conv-b")
        assertFalse(controller.state.value.holding)
        assertTrue(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("start", "cancel_no_send"), callbacks.events)

        // Releasing the old hold in conversation B must NEVER auto-send; it only clears the latch.
        assertTrue(
            controller.onButtonEvent(switchC, isPressed = false, controllerKey = "pad-1", androidSources = ANDROID_INPUT_SOURCE_GAMEPAD),
        )
        assertFalse(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("start", "cancel_no_send"), callbacks.events)

        // Fresh press in conversation B now dictates and sends cleanly.
        assertTrue(
            controller.onButtonEvent(switchC, isPressed = true, controllerKey = "pad-1", androidSources = ANDROID_INPUT_SOURCE_GAMEPAD),
        )
        assertEquals("conv-b", controller.state.value.activeConversationKey)
        assertTrue(
            controller.onButtonEvent(switchC, isPressed = false, controllerKey = "pad-1", androidSources = ANDROID_INPUT_SOURCE_GAMEPAD),
        )
        assertEquals(listOf("start", "cancel_no_send", "start", "stop_auto_send"), callbacks.events)
    }

    @Test
    fun initialHeldStateOnControllerAttachIsIgnoredUntilCleanRelease() {
        val callbacks = RecordingCallbacks()
        val controller =
            GameControllerPushToTalkController(
                preferencesProvider = { GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true) },
                canStartDictation = { true },
                currentConversationKey = { "conv-a" },
                isAppForeground = { true },
                callbacks = callbacks,
            )
        val shareButton = GameControllerButtonId.IosGcButton(IOS_GC_INPUT_BUTTON_SHARE)

        controller.onControllerAttached(
            controllerKey = "ios:gc:1",
            initiallyPressedButtons = setOf(shareButton),
        )
        assertTrue(controller.state.value.requireReleaseBeforeNextPress)
        assertTrue(callbacks.events.isEmpty())

        // Pressed event while latched does nothing.
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:1"))
        assertFalse(controller.state.value.holding)
        assertTrue(callbacks.events.isEmpty())

        // Clean release clears latch without sending.
        assertTrue(controller.onButtonEvent(shareButton, isPressed = false, controllerKey = "ios:gc:1"))
        assertFalse(controller.state.value.requireReleaseBeforeNextPress)
        assertTrue(callbacks.events.isEmpty())

        // Fresh press starts dictation.
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(controller.state.value.holding)
        assertEquals(listOf("start"), callbacks.events)
    }

    @Test
    fun bindModeCapturesControllerButtonWithoutTriggeringDictationAndIgnoresKeyboard() {
        var prefs = GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true)
        val callbacks = RecordingCallbacks()
        val controller =
            GameControllerPushToTalkController(
                preferencesProvider = { prefs },
                canStartDictation = { true },
                currentConversationKey = { "conv-a" },
                isAppForeground = { true },
                callbacks = callbacks,
            )

        controller.startBindMode()
        assertTrue(controller.state.value.bindModeActive)

        // Plain keyboard key is ignored and not consumed during bind mode.
        assertFalse(
            controller.onButtonEvent(
                button = GameControllerButtonId.AndroidKeyCode(66), // KEYCODE_ENTER
                isPressed = true,
                controllerKey = "kbd",
                androidSources = ANDROID_INPUT_SOURCE_KEYBOARD,
            ),
        )
        assertTrue(controller.state.value.bindModeActive)
        assertTrue(callbacks.events.isEmpty())

        // Gamepad L1 button press is captured and exits bind mode without starting dictation.
        val l1 = GameControllerButtonId.AndroidKeyCode(102)
        assertTrue(
            controller.onButtonEvent(
                button = l1,
                isPressed = true,
                controllerKey = "pad-1",
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
            ),
        )
        assertFalse(controller.state.value.bindModeActive)
        assertFalse(controller.state.value.holding)
        assertTrue(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf<GameControllerButtonId>(l1), callbacks.boundButtons)
        assertEquals(listOf("bound:android:keycode:102"), callbacks.events)

        // Update preferences with bound button; releasing L1 clears latch without sending.
        prefs = prefs.copy(customButtonId = l1.id)
        assertTrue(
            controller.onButtonEvent(
                button = l1,
                isPressed = false,
                controllerKey = "pad-1",
                androidSources = ANDROID_INPUT_SOURCE_GAMEPAD,
            ),
        )
        assertFalse(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("bound:android:keycode:102"), callbacks.events)
    }

    @Test
    fun runtimeRoutesEventsBetweenComposerTargetsAndPersistsBoundButton() {
        val store = InMemoryPreferenceStore()
        val repo = KeyValueGameControllerPushToTalkSettingsRepository(store)
        GameControllerPushToTalkRuntime.resetForTests(repository = repo, foregroundProvider = { true })

        val targetA = FakeComposerTarget("server1|chanA||inst1|1")
        val targetB = FakeComposerTarget("server1|chanB||inst2|2")
        GameControllerPushToTalkRuntime.registerComposerTarget(targetA)

        // Hold default Switch 2 C button in conversation A.
        assertTrue(
            GameControllerPushToTalkRuntime.onAndroidKeyEvent(
                keyCode = ANDROID_KEYCODE_BUTTON_2,
                sources = ANDROID_INPUT_SOURCE_GAMEPAD,
                isDown = true,
                repeatCount = 0,
                deviceId = 7,
            ),
        )
        assertEquals(listOf("start"), targetA.events)

        // Switch active composer to conversation B while still holding -> target A cancels without send.
        GameControllerPushToTalkRuntime.registerComposerTarget(targetB)
        assertEquals(listOf("start", "cancel_no_send"), targetA.events)
        assertTrue(targetB.events.isEmpty())

        // Release old hold -> clears latch, does NOT send on target B.
        assertTrue(
            GameControllerPushToTalkRuntime.onAndroidKeyEvent(
                keyCode = ANDROID_KEYCODE_BUTTON_2,
                sources = ANDROID_INPUT_SOURCE_GAMEPAD,
                isDown = false,
                repeatCount = 0,
                deviceId = 7,
            ),
        )
        assertTrue(targetB.events.isEmpty())

        // Bind a custom iOS button via bind mode and verify persistence.
        GameControllerPushToTalkRuntime.startBindMode()
        assertTrue(
            GameControllerPushToTalkRuntime.onIosButtonEvent(
                inputName = "Right Shoulder",
                isPressed = true,
                controllerKey = "ios:gc:1",
            ),
        )
        assertEquals("ios:gc:Right Shoulder", GameControllerPushToTalkRuntime.preferences.value.customButtonId)
        assertEquals("ios:gc:Right Shoulder", repo.readSync().customButtonId)

        // Release bound button to clear latch, then hold & release to dictate and auto-send on target B.
        assertTrue(
            GameControllerPushToTalkRuntime.onIosButtonEvent(
                inputName = "Right Shoulder",
                isPressed = false,
                controllerKey = "ios:gc:1",
            ),
        )
        assertTrue(
            GameControllerPushToTalkRuntime.onIosButtonEvent(
                inputName = "Right Shoulder",
                isPressed = true,
                controllerKey = "ios:gc:1",
            ),
        )
        assertTrue(
            GameControllerPushToTalkRuntime.onIosButtonEvent(
                inputName = "Right Shoulder",
                isPressed = false,
                controllerKey = "ios:gc:1",
            ),
        )
        assertEquals(listOf("start", "stop_auto_send"), targetB.events)
    }
}
