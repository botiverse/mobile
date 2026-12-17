package build.raft.app.voice

import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.VoiceDictationV2Phase
import build.raft.app.data.VoiceDictationV2State
import build.raft.app.settings.shouldShowGameControllerPushToTalkSettings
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

    @Test
    fun nonControllerDictationSurvivesBackgroundConversationSwitchAndDisconnect() {
        var prefs = GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true)
        var conversation: String? = "conv-a"
        var foreground = true
        val callbacks = RecordingCallbacks()
        val controller =
            GameControllerPushToTalkController(
                preferencesProvider = { prefs },
                canStartDictation = { conversation != null },
                currentConversationKey = { conversation },
                isAppForeground = { foreground },
                callbacks = callbacks,
            )

        // Mic-button dictation active with NO controller hold or pending flush:
        // Control Center / notification banner / mic permission alert (resign-active) or Android
        // attachment picker (onHostStopped) must NEVER cancel non-controller dictation.
        assertFalse(controller.state.value.controllerOwnsSession)
        foreground = false
        controller.onAppForegroundChanged(false)
        foreground = true
        controller.onAppForegroundChanged(true)

        // Switching conversations or disconnecting a controller must also NEVER cancel mic-button dictation.
        conversation = "conv-b"
        controller.onConversationChanged("conv-b")
        controller.onControllerDisconnected("ios:gc:1")
        controller.onControllerDisconnected(null)
        assertTrue(callbacks.events.isEmpty())

        // Backgrounding while Bind Mode is active (no controller hold) exits Bind Mode without cancelling dictation.
        controller.startBindMode()
        assertTrue(controller.state.value.bindModeActive)
        foreground = false
        controller.onAppForegroundChanged(false)
        assertFalse(controller.state.value.bindModeActive)
        assertTrue(callbacks.events.isEmpty())
        foreground = true
        controller.onAppForegroundChanged(true)

        // After a controller dictation with auto-send ON settles, ownership clears and later
        // mic-button dictation again survives all three guards.
        val shareButton = GameControllerButtonId.IosGcButton(IOS_GC_INPUT_BUTTON_SHARE)
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(controller.state.value.controllerOwnsSession)
        assertTrue(controller.onButtonEvent(shareButton, isPressed = false, controllerKey = "ios:gc:1"))
        assertTrue(controller.state.value.pendingReleaseFlush)
        assertTrue(controller.state.value.controllerOwnsSession)

        controller.onReleaseFlushFinished("conv-b")
        assertFalse(controller.state.value.pendingReleaseFlush)
        assertFalse(controller.state.value.controllerOwnsSession)

        foreground = false
        controller.onAppForegroundChanged(false)
        foreground = true
        conversation = "conv-c"
        controller.onConversationChanged("conv-c")
        controller.onControllerDisconnected("ios:gc:1")
        assertEquals(listOf("start", "stop_auto_send"), callbacks.events)

        // After a controller dictation with auto-send OFF (keep draft), ownership clears immediately
        // on release and later mic-button dictation survives all three guards.
        prefs = prefs.copy(autoSendOnRelease = false)
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(controller.onButtonEvent(shareButton, isPressed = false, controllerKey = "ios:gc:1"))
        assertFalse(controller.state.value.controllerOwnsSession)

        foreground = false
        controller.onAppForegroundChanged(false)
        foreground = true
        conversation = "conv-d"
        controller.onConversationChanged("conv-d")
        controller.onControllerDisconnected("ios:gc:1")
        assertEquals(listOf("start", "stop_auto_send", "start", "stop_keep_draft"), callbacks.events)
    }

    @Test
    fun controllerPendingReleaseFlushIsCancelledByAllThreeGuardsWithoutLatchingRelease() {
        var conversation: String? = "conv-a"
        var foreground = true
        val callbacks = RecordingCallbacks()
        val controller =
            GameControllerPushToTalkController(
                preferencesProvider = { GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true) },
                canStartDictation = { conversation != null },
                currentConversationKey = { conversation },
                isAppForeground = { foreground },
                callbacks = callbacks,
            )
        val shareButton = GameControllerButtonId.IosGcButton(IOS_GC_INPUT_BUTTON_SHARE)

        // Guard 1: disconnect during pending post-release flush cancels without auto-send.
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(controller.onButtonEvent(shareButton, isPressed = false, controllerKey = "ios:gc:1"))
        assertFalse(controller.state.value.holding)
        assertTrue(controller.state.value.pendingReleaseFlush)

        // Unrelated controller disconnect and mismatched conversation finish do NOT disturb active flush.
        controller.onControllerDisconnected("ios:gc:99")
        controller.onReleaseFlushFinished("conv-other")
        assertTrue(controller.state.value.pendingReleaseFlush)
        assertEquals(listOf("start", "stop_auto_send"), callbacks.events)

        controller.onControllerDisconnected("ios:gc:1")
        assertFalse(controller.state.value.pendingReleaseFlush)
        assertFalse(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("start", "stop_auto_send", "cancel_no_send"), callbacks.events)

        // Guard 2: backgrounding during pending post-release flush cancels without auto-send and
        // does not falsely latch release since the button was already released.
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:2"))
        assertTrue(controller.onButtonEvent(shareButton, isPressed = false, controllerKey = "ios:gc:2"))
        assertTrue(controller.state.value.pendingReleaseFlush)

        foreground = false
        controller.onAppForegroundChanged(false)
        assertFalse(controller.state.value.pendingReleaseFlush)
        assertFalse(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(listOf("start", "stop_auto_send", "cancel_no_send", "start", "stop_auto_send", "cancel_no_send"), callbacks.events)

        // Guard 3: conversation switch during pending post-release flush cancels without auto-send.
        foreground = true
        controller.onAppForegroundChanged(true)
        assertTrue(controller.onButtonEvent(shareButton, isPressed = true, controllerKey = "ios:gc:2"))
        assertTrue(controller.onButtonEvent(shareButton, isPressed = false, controllerKey = "ios:gc:2"))
        assertTrue(controller.state.value.pendingReleaseFlush)

        conversation = "conv-b"
        controller.onConversationChanged("conv-b")
        assertFalse(controller.state.value.pendingReleaseFlush)
        assertFalse(controller.state.value.requireReleaseBeforeNextPress)
        assertEquals(
            listOf(
                "start",
                "stop_auto_send",
                "cancel_no_send",
                "start",
                "stop_auto_send",
                "cancel_no_send",
                "start",
                "stop_auto_send",
                "cancel_no_send",
            ),
            callbacks.events,
        )
    }

    @Test
    fun runtimeDoesNotCancelNonControllerDictationAcrossGuardsAndTracksFlushCompletion() {
        val store = InMemoryPreferenceStore()
        val repo = KeyValueGameControllerPushToTalkSettingsRepository(store)
        var foreground = true
        GameControllerPushToTalkRuntime.resetForTests(
            repository = repo,
            foregroundProvider = { foreground },
        )

        val targetA = FakeComposerTarget("server1|chanA||inst1|1")
        val targetB = FakeComposerTarget("server1|chanB||inst2|2")
        GameControllerPushToTalkRuntime.registerComposerTarget(targetA, isFocused = true)

        // No controller session active: guards must not emit cancel_no_send on targetA or targetB.
        foreground = false
        GameControllerPushToTalkRuntime.onAppForegroundChanged(false)
        foreground = true
        GameControllerPushToTalkRuntime.onAppForegroundChanged(true)
        GameControllerPushToTalkRuntime.onControllerDisconnected(null)
        GameControllerPushToTalkRuntime.registerComposerTarget(targetB, isFocused = true)
        assertTrue(targetA.events.isEmpty())
        assertTrue(targetB.events.isEmpty())

        // Controller starts & releases on targetB -> pending release flush IS cancelled on background.
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1"))
        assertTrue(GameControllerPushToTalkRuntime.state.value.pendingReleaseFlush)
        foreground = false
        GameControllerPushToTalkRuntime.onAppForegroundChanged(false)
        assertEquals(listOf("start", "stop_auto_send", "cancel_no_send"), targetB.events)
        assertFalse(GameControllerPushToTalkRuntime.state.value.pendingReleaseFlush)

        // Once a release flush settles cleanly, subsequent guards emit zero cancellations.
        foreground = true
        GameControllerPushToTalkRuntime.onAppForegroundChanged(true)
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1"))
        GameControllerPushToTalkRuntime.onReleaseFlushFinished(targetB)
        assertFalse(GameControllerPushToTalkRuntime.state.value.pendingReleaseFlush)

        foreground = false
        GameControllerPushToTalkRuntime.onAppForegroundChanged(false)
        GameControllerPushToTalkRuntime.onControllerDisconnected("ios:gc:1")
        GameControllerPushToTalkRuntime.unregisterComposerTarget(targetB)
        assertEquals(listOf("start", "stop_auto_send", "cancel_no_send", "start", "stop_auto_send"), targetB.events)
    }

    @Test
    fun iosSystemGestureSuppressionTracksActiveTriggerBindModeAndPreferencesChanges() {
        val defaultPrefs = GameControllerPushToTalkPreferences(enabled = true, autoSendOnRelease = true, customButtonId = null)
        assertTrue(shouldDisableIosSystemGestureForButton(listOf("Button Share"), defaultPrefs, bindModeActive = false))
        assertTrue(shouldDisableIosSystemGestureForButton(listOf("Capture", "Button Share"), defaultPrefs, bindModeActive = false))
        assertTrue(shouldDisableIosSystemGestureForButton(listOf("Button Options"), defaultPrefs, bindModeActive = false))
        assertFalse(shouldDisableIosSystemGestureForButton(listOf("Button A"), defaultPrefs, bindModeActive = false))
        assertFalse(shouldDisableIosSystemGestureForButton(listOf("Right Shoulder"), defaultPrefs, bindModeActive = false))
        assertFalse(shouldDisableIosSystemGestureForButton(listOf("Button Home"), defaultPrefs, bindModeActive = false))

        // Disabled -> every button restores to system gesture enabled, even if bindModeActive were true.
        val disabledPrefs = defaultPrefs.copy(enabled = false)
        assertFalse(shouldDisableIosSystemGestureForButton(listOf("Button Share"), disabledPrefs, bindModeActive = false))
        assertFalse(shouldDisableIosSystemGestureForButton(listOf("Button Options"), disabledPrefs, bindModeActive = false))
        assertFalse(shouldDisableIosSystemGestureForButton(listOf("Button Share"), disabledPrefs, bindModeActive = true))

        // Custom trigger -> disables system gesture on custom button and restores Button Share / Options.
        val customPrefs = defaultPrefs.copy(customButtonId = "ios:gc:Right Shoulder")
        assertTrue(shouldDisableIosSystemGestureForButton(listOf("Right Shoulder"), customPrefs, bindModeActive = false))
        assertFalse(shouldDisableIosSystemGestureForButton(listOf("Button Share"), customPrefs, bindModeActive = false))
        assertFalse(shouldDisableIosSystemGestureForButton(listOf("Button Options"), customPrefs, bindModeActive = false))

        // Bind Mode active while enabled -> suppresses system gestures on all buttons so binding Share won't screenshot.
        assertTrue(shouldDisableIosSystemGestureForButton(listOf("Button Share"), customPrefs, bindModeActive = true))
        assertTrue(shouldDisableIosSystemGestureForButton(listOf("Button A"), customPrefs, bindModeActive = true))

        // Runtime platform config observer receives immediate notifications on all config/bind changes.
        val store = InMemoryPreferenceStore()
        val repo = KeyValueGameControllerPushToTalkSettingsRepository(store)
        GameControllerPushToTalkRuntime.resetForTests(repository = repo, foregroundProvider = { true })
        val observed = mutableListOf<Pair<GameControllerPushToTalkPreferences, Boolean>>()
        GameControllerPushToTalkRuntime.setPlatformConfigObserver { prefs, bindActive ->
            observed.add(prefs to bindActive)
        }
        assertEquals(1, observed.size)
        assertEquals(defaultPrefs to false, observed.last())

        GameControllerPushToTalkRuntime.startBindMode()
        assertEquals(defaultPrefs to true, observed.last())

        GameControllerPushToTalkRuntime.onAppForegroundChanged(false)
        assertEquals(defaultPrefs to false, observed.last())

        GameControllerPushToTalkRuntime.setCustomButton(GameControllerButtonId.IosGcButton("Right Shoulder"))
        assertEquals("ios:gc:Right Shoulder", observed.last().first.customButtonId)
        assertFalse(observed.last().second)

        GameControllerPushToTalkRuntime.setEnabled(false)
        assertFalse(observed.last().first.enabled)

        GameControllerPushToTalkRuntime.setEnabled(true)
        GameControllerPushToTalkRuntime.resetCustomButton()
        assertTrue(observed.last().first.enabled)
        assertNull(observed.last().first.customButtonId)
    }

    @Test
    fun focusedComposerWinsInSplitViewAndUnmountingFallsBackCleanly() {
        val store = InMemoryPreferenceStore()
        val repo = KeyValueGameControllerPushToTalkSettingsRepository(store)
        GameControllerPushToTalkRuntime.resetForTests(repository = repo, foregroundProvider = { true })

        val mainTarget = FakeComposerTarget("server1|chanMain||main|1")
        val threadTarget = FakeComposerTarget("server1|chanMain|thread42|thread|2")

        // Main channel composer mounts focused; thread pane composer mounts unfocused afterward.
        GameControllerPushToTalkRuntime.registerComposerTarget(mainTarget, isFocused = true)
        GameControllerPushToTalkRuntime.registerComposerTarget(threadTarget, isFocused = false)

        // Focused main composer must win over the later-mounted unfocused thread composer.
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1"))
        GameControllerPushToTalkRuntime.onReleaseFlushFinished(mainTarget)
        assertEquals(listOf("start", "stop_auto_send"), mainTarget.events)
        assertTrue(threadTarget.events.isEmpty())

        // Switching focus to thread pane routes subsequent presses to threadTarget.
        GameControllerPushToTalkRuntime.updateComposerTargetFocus(mainTarget, isFocused = false)
        GameControllerPushToTalkRuntime.updateComposerTargetFocus(threadTarget, isFocused = true)
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1"))
        GameControllerPushToTalkRuntime.onReleaseFlushFinished(threadTarget)
        assertEquals(listOf("start", "stop_auto_send"), threadTarget.events)
        assertEquals(listOf("start", "stop_auto_send"), mainTarget.events)

        // Blurring threadTarget (e.g. dismissing keyboard) keeps most-recently-focused threadTarget active.
        GameControllerPushToTalkRuntime.updateComposerTargetFocus(threadTarget, isFocused = false)
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        assertEquals(listOf("start", "stop_auto_send", "start"), threadTarget.events)

        // Focusing mainTarget while threadTarget is holding cancels threadTarget without auto-send and latches release.
        GameControllerPushToTalkRuntime.updateComposerTargetFocus(mainTarget, isFocused = true)
        assertEquals(listOf("start", "stop_auto_send", "start", "cancel_no_send"), threadTarget.events)
        assertEquals(listOf("start", "stop_auto_send"), mainTarget.events)
        assertTrue(GameControllerPushToTalkRuntime.state.value.requireReleaseBeforeNextPress)

        // Release clears latch without sending on mainTarget.
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1"))
        assertEquals(listOf("start", "stop_auto_send"), mainTarget.events)

        // Unmounting mainTarget cleanly falls back to the remaining mounted threadTarget.
        GameControllerPushToTalkRuntime.unregisterComposerTarget(mainTarget)
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1"))
        assertEquals(listOf("start", "stop_auto_send", "start", "cancel_no_send", "start", "stop_auto_send"), threadTarget.events)
    }

    @Test
    fun settingsVisibilityRequiresConnectedControllerOrCustomizedPreferencesOnSupportedPlatforms() {
        val defaultPrefs = GameControllerPushToTalkPreferences()

        // 1. Disconnected with untouched default prefs -> hidden (zero clutter for users without a controller).
        assertFalse(
            shouldShowGameControllerPushToTalkSettings(
                platformSupported = true,
                hasConnectedController = false,
                preferences = defaultPrefs,
            ),
        )

        // 2. Connected controller -> immediately visible even on default prefs.
        assertTrue(
            shouldShowGameControllerPushToTalkSettings(
                platformSupported = true,
                hasConnectedController = true,
                preferences = defaultPrefs,
            ),
        )

        // 3. Disconnected after customizing any setting -> stays visible so user can re-enable/reset.
        assertTrue(
            shouldShowGameControllerPushToTalkSettings(
                platformSupported = true,
                hasConnectedController = false,
                preferences = defaultPrefs.copy(enabled = false),
            ),
        )
        assertTrue(
            shouldShowGameControllerPushToTalkSettings(
                platformSupported = true,
                hasConnectedController = false,
                preferences = defaultPrefs.copy(autoSendOnRelease = false),
            ),
        )
        assertTrue(
            shouldShowGameControllerPushToTalkSettings(
                platformSupported = true,
                hasConnectedController = false,
                preferences = defaultPrefs.copy(customButtonId = "android:keycode:102"),
            ),
        )

        // 4. Unsupported platforms -> always hidden regardless of connection or customized preferences.
        assertFalse(
            shouldShowGameControllerPushToTalkSettings(
                platformSupported = false,
                hasConnectedController = true,
                preferences = defaultPrefs,
            ),
        )
        assertFalse(
            shouldShowGameControllerPushToTalkSettings(
                platformSupported = false,
                hasConnectedController = false,
                preferences = defaultPrefs.copy(enabled = false, autoSendOnRelease = false, customButtonId = "ios:gc:Right Shoulder"),
            ),
        )
    }

    @Test
    fun runtimeTracksConnectedControllerStateAndExcludesKeyboardOrBareDpadSources() {
        val store = InMemoryPreferenceStore()
        val repo = KeyValueGameControllerPushToTalkSettingsRepository(store)
        GameControllerPushToTalkRuntime.resetForTests(repository = repo, foregroundProvider = { true })

        assertFalse(GameControllerPushToTalkRuntime.state.value.hasConnectedController)

        GameControllerPushToTalkRuntime.setHasConnectedController(true)
        assertTrue(GameControllerPushToTalkRuntime.state.value.hasConnectedController)

        // Transitioning hasConnectedController to false cancels active Bind Mode so it never stays stuck.
        GameControllerPushToTalkRuntime.startBindMode()
        assertTrue(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        GameControllerPushToTalkRuntime.setHasConnectedController(false)
        assertFalse(GameControllerPushToTalkRuntime.state.value.hasConnectedController)
        assertFalse(GameControllerPushToTalkRuntime.state.value.bindModeActive)

        // Connecting a controller while Bind Mode is already active keeps Bind Mode open.
        GameControllerPushToTalkRuntime.startBindMode()
        assertTrue(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        GameControllerPushToTalkRuntime.setHasConnectedController(true)
        assertTrue(GameControllerPushToTalkRuntime.state.value.hasConnectedController)
        assertTrue(GameControllerPushToTalkRuntime.state.value.bindModeActive)

        GameControllerPushToTalkRuntime.resetForTests(repository = repo, foregroundProvider = { true })
        assertFalse(GameControllerPushToTalkRuntime.state.value.hasConnectedController)

        // Android gamepad/joystick source detection excludes plain keyboards and bare D-pad remotes.
        assertTrue(isAndroidGamepadOrJoystickSource(ANDROID_INPUT_SOURCE_GAMEPAD))
        assertTrue(isAndroidGamepadOrJoystickSource(ANDROID_INPUT_SOURCE_JOYSTICK))
        assertTrue(isAndroidGamepadOrJoystickSource(ANDROID_INPUT_SOURCE_GAMEPAD or ANDROID_INPUT_SOURCE_DPAD))
        assertFalse(isAndroidGamepadOrJoystickSource(ANDROID_INPUT_SOURCE_KEYBOARD))
        assertFalse(isAndroidGamepadOrJoystickSource(ANDROID_INPUT_SOURCE_DPAD))
    }

    @Test
    fun controllerDisconnectCancelsActiveBindModeAndNotifiesPlatformObserver() {
        val store = InMemoryPreferenceStore()
        val repo = KeyValueGameControllerPushToTalkSettingsRepository(store)
        GameControllerPushToTalkRuntime.resetForTests(repository = repo, foregroundProvider = { true })

        val observedBindStates = mutableListOf<Boolean>()
        GameControllerPushToTalkRuntime.setPlatformConfigObserver { _, bindModeActive ->
            observedBindStates.add(bindModeActive)
        }
        assertEquals(listOf(false), observedBindStates)

        // 1. Disconnecting the last controller (`hasConnectedController` -> false) cancels Bind Mode and notifies observer.
        GameControllerPushToTalkRuntime.setHasConnectedController(true)
        GameControllerPushToTalkRuntime.startBindMode()
        assertTrue(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        assertEquals(listOf(false, true), observedBindStates)

        // Single-controller disconnect while another controller stays connected keeps Bind Mode active.
        GameControllerPushToTalkRuntime.onControllerDisconnected("ios:gc:1")
        assertTrue(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        assertEquals(listOf(false, true), observedBindStates)

        // When no controller remains connected, setHasConnectedController(false) cancels Bind Mode and notifies observer.
        GameControllerPushToTalkRuntime.setHasConnectedController(false)
        assertFalse(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        assertEquals(listOf(false, true, false), observedBindStates)

        // 2. Wildcard disconnect (`onControllerDisconnected(null)`) also cancels active Bind Mode and notifies observer.
        GameControllerPushToTalkRuntime.setHasConnectedController(true)
        GameControllerPushToTalkRuntime.startBindMode()
        assertTrue(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        GameControllerPushToTalkRuntime.onControllerDisconnected(null)
        assertFalse(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        assertEquals(listOf(false, true, false, true, false), observedBindStates)

        // 3. Keyed disconnect when no controller is marked connected also cancels active Bind Mode.
        GameControllerPushToTalkRuntime.setHasConnectedController(false)
        GameControllerPushToTalkRuntime.startBindMode()
        assertTrue(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        GameControllerPushToTalkRuntime.onControllerDisconnected("android:device:7")
        assertFalse(GameControllerPushToTalkRuntime.state.value.bindModeActive)
        assertEquals(listOf(false, true, false, true, false, true, false), observedBindStates)
    }

    @Test
    fun activeMicButtonDictationIsNeverAdoptedOrHijackedByControllerTrigger() {
        val idle = VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle)
        val idleDraining = VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle, hasBackgroundDrain = true)
        val connecting = VoiceDictationV2State(phase = VoiceDictationV2Phase.Connecting)
        val listening = VoiceDictationV2State(phase = VoiceDictationV2Phase.Listening)
        val awaitingFlush = VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle, awaitingSubmitFinal = true)

        assertTrue(canStartControllerPushToTalkDictation(hostActive = true, canShow = true, controllerOwnsSession = false, dictationState = idle))
        assertTrue(canStartControllerPushToTalkDictation(hostActive = true, canShow = true, controllerOwnsSession = false, dictationState = idleDraining))
        assertFalse(canStartControllerPushToTalkDictation(hostActive = false, canShow = true, controllerOwnsSession = false, dictationState = idle))
        assertFalse(canStartControllerPushToTalkDictation(hostActive = true, canShow = false, controllerOwnsSession = false, dictationState = idle))
        assertFalse(canStartControllerPushToTalkDictation(hostActive = true, canShow = true, controllerOwnsSession = false, dictationState = connecting))
        assertFalse(canStartControllerPushToTalkDictation(hostActive = true, canShow = true, controllerOwnsSession = false, dictationState = listening))
        assertFalse(canStartControllerPushToTalkDictation(hostActive = true, canShow = true, controllerOwnsSession = false, dictationState = awaitingFlush))
        assertTrue(canStartControllerPushToTalkDictation(hostActive = true, canShow = true, controllerOwnsSession = true, dictationState = listening))
        assertTrue(canStartControllerPushToTalkDictation(hostActive = true, canShow = true, controllerOwnsSession = true, dictationState = awaitingFlush))

        // End-to-end runtime check: pressing & releasing the controller trigger while mic-button
        // dictation is active must never start, stop, cancel, or auto-send that session.
        val store = InMemoryPreferenceStore()
        val repo = KeyValueGameControllerPushToTalkSettingsRepository(store)
        GameControllerPushToTalkRuntime.resetForTests(repository = repo, foregroundProvider = { true })

        var dictationState = listening
        val events = mutableListOf<String>()
        val target =
            object : GameControllerPushToTalkComposerTarget {
                override val conversationKey: String = "server1|chanA||inst1|1"

                override fun canStartDictation(): Boolean =
                    canStartControllerPushToTalkDictation(
                        hostActive = true,
                        canShow = true,
                        controllerOwnsSession = false,
                        dictationState = dictationState,
                    )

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
        GameControllerPushToTalkRuntime.registerComposerTarget(target, isFocused = true)

        // While mic-button dictation is Listening: press and release do nothing.
        assertFalse(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        assertFalse(GameControllerPushToTalkRuntime.state.value.holding)
        assertFalse(GameControllerPushToTalkRuntime.state.value.controllerOwnsSession)
        assertFalse(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1"))
        assertTrue(events.isEmpty())

        // Even if mic-button dictation finishes between press and release, the unowned release never sends.
        dictationState = connecting
        assertFalse(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        dictationState = idle
        GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1")
        assertTrue(events.isEmpty())

        // Once mic-button dictation is Idle, a fresh controller press & release works cleanly.
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = true, controllerKey = "ios:gc:1"))
        assertTrue(GameControllerPushToTalkRuntime.state.value.holding)
        assertTrue(GameControllerPushToTalkRuntime.onIosButtonEvent(IOS_GC_INPUT_BUTTON_SHARE, isPressed = false, controllerKey = "ios:gc:1"))
        assertEquals(listOf("start", "stop_auto_send"), events)
    }
}
