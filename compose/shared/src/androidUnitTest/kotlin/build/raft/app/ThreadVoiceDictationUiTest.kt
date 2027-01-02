@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.test.click
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.designsystem.focus.RaftFocusCoordinator
import build.raft.designsystem.focus.RaftFocusRegion
import build.raft.designsystem.focus.RaftFocusRegionHost
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftVoiceDictationAudioRecorder
import build.raft.app.data.VoiceDictationAudioStartResult
import build.raft.app.data.VoiceDictationDurationCapReason
import build.raft.app.data.VoiceDictationDurationWarning
import build.raft.app.data.VoiceDictationFallbackRetryState
import build.raft.app.data.VoiceDictationGestureMode
import build.raft.app.data.VoiceDictationQuotaWarningLevel
import build.raft.app.data.VOICE_DICTATION_CLOSE_REASON_SUBMIT
import build.raft.app.data.VOICE_DICTATION_DEFAULT_STOP_POST_ROLL_MS
import build.raft.app.data.VOICE_DICTATION_HOLD_THRESHOLD_MS
import build.raft.app.data.VOICE_DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS
import build.raft.app.data.VoiceDictationSessionMode
import build.raft.app.data.VoiceDictationTextRange
import build.raft.app.data.VoiceDictationV2Controller
import build.raft.app.data.VoiceDictationV2Error
import build.raft.app.data.VoiceDictationV2ErrorCode
import build.raft.app.data.VoiceDictationV2Permit
import build.raft.app.data.VoiceDictationV2PermitApi
import build.raft.app.data.VoiceDictationV2PermitFailure
import build.raft.app.data.VoiceDictationV2PermitOutcome
import build.raft.app.data.VoiceDictationV2Phase
import build.raft.app.data.VoiceDictationV2Quota
import build.raft.app.data.VoiceDictationV2ServerFrame
import build.raft.app.data.VoiceDictationV2State
import build.raft.app.data.VoiceDictationV2StreamConnection
import build.raft.app.data.VoiceDictationV2StreamConnector
import build.raft.app.data.VoiceDictationV2StreamEvent
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.*
import build.raft.app.thread.LocalThreadQuoteReplyHost
import build.raft.app.thread.LocalThreadVoiceDictationHost
import build.raft.app.thread.ThreadQuoteReplyHost
import build.raft.app.thread.ThreadVoiceDictationButton
import build.raft.app.thread.ThreadVoiceDictationButtonTestTag
import build.raft.app.thread.ThreadVoiceDictationDurationAnnouncementTestTag
import build.raft.app.thread.ThreadVoiceDictationDurationWarningTestTag
import build.raft.app.thread.ThreadVoiceDictationErrorTestTag
import build.raft.app.thread.ThreadVoiceDictationHaloTestTag
import build.raft.app.thread.ThreadVoiceDictationHoldPillTestTag
import build.raft.app.thread.ThreadVoiceDictationHost
import build.raft.app.thread.ThreadVoiceDictationLowQuotaDismissState
import build.raft.app.thread.ThreadVoiceDictationNotice
import build.raft.app.thread.ThreadVoiceDictationNoticeSlot
import build.raft.app.thread.ThreadVoiceDictationSpinnerRingTestTag
import build.raft.app.thread.ThreadVoiceDictationToolbarButton
import build.raft.app.thread.VoiceDictationDurationAnnouncementTracker
import build.raft.app.thread.VoiceDictationProvisionalRangeSemanticsKey
import build.raft.app.thread.VoiceDictationSpinnerRingAnimatedSemanticsKey
import build.raft.app.thread.canShowComposerVoiceDictation
import build.raft.app.thread.formatVoiceDictationClock
import build.raft.app.thread.isVoiceDictationV2QuotaLow
import build.raft.app.thread.voiceDictationErrorBannerStatus
import build.raft.app.thread.voiceDictationHaloAlpha
import build.raft.app.thread.voiceDictationHaloScale
import build.raft.app.thread.voiceDictationLowQuotaRemainingMinutes
import build.raft.designsystem.components.RaftBannerStatus
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowViewRootImpl

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ThreadVoiceDictationUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun gatingMatrixHidesMicForFlagOffGuestReadOnlyOrMissingRecorder() =
        runRobolectricComposeUiTest {
            assertFalse(canShowComposerVoiceDictation(flagEnabled = false, viewerIsGuest = false, recorderAvailable = true, composerEditable = true))
            assertFalse(canShowComposerVoiceDictation(flagEnabled = true, viewerIsGuest = true, recorderAvailable = true, composerEditable = true))
            assertFalse(canShowComposerVoiceDictation(flagEnabled = true, viewerIsGuest = false, recorderAvailable = false, composerEditable = true))
            assertFalse(canShowComposerVoiceDictation(flagEnabled = true, viewerIsGuest = false, recorderAvailable = true, composerEditable = false))
            assertTrue(canShowComposerVoiceDictation(flagEnabled = true, viewerIsGuest = false, recorderAvailable = true, composerEditable = true))

            setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = FakeStreamConnector(FakeStreamConnection()),
                        scope = scope,
                        audioRecorderProvider = { FakeRecorder() },
                    )
                }
                val hiddenFlagHost = remember {
                    ThreadVoiceDictationHost(
                        flagEnabled = false,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides hiddenFlagHost) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-1"),
                            state = ThreadComposerUiState(instanceId = "voice-gate-off", enabled = true),
                            onEvent = { _, _, _, _ -> },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            onNodeWithTag(ThreadVoiceDictationButtonTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    @Config(sdk = [34], qualifiers = "w900dp-h700dp-xxhdpi-keysexposed-qwerty")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun splitPaneUsesTighterGapsBeforeFoldingAndKeepsMicAndSend() =
        runRobolectricComposeUiTest {
            val pane = androidx.compose.runtime.mutableStateOf(320.dp)
            var sends = 0
            setContent {
                val scope = rememberCoroutineScope()
                val host = remember {
                    ThreadVoiceDictationHost(
                        flagEnabled = true, viewerIsGuest = false, recorderAvailable = true,
                        serverId = "srv-1", channelId = "pane", threadId = null, languageHint = "en",
                        controller = VoiceDictationV2Controller(
                            permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                            streamConnector = FakeStreamConnector(FakeStreamConnection()),
                            scope = scope,
                            audioRecorderProvider = { FakeRecorder() },
                        ),
                    )
                }
                val expand = remember { ThreadComposerExpandState() }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(
                        LocalThreadVoiceDictationHost provides host,
                        LocalThreadComposerExpandState provides expand,
                    ) {
                        Box(Modifier.requiredWidth(pane.value)) {
                            ThreadComposerContent(
                                surface = ThreadComposerSurface(channelId = "pane"),
                                state = ThreadComposerUiState(instanceId = "split-pane", seedText = "Hello"),
                                onEvent = { action, _, _, _ -> if (action == "send") sends++ },
                                hardwareKeyboardConnected = true,
                                attachmentPreviewEnabled = true,
                            )
                        }
                    }
                }
            }
            onNodeWithContentDescription("Attach file").assertIsDisplayed()
            onNodeWithText("As task").assertIsDisplayed()
            onNodeWithContentDescription("Expand").assertIsDisplayed()
            onNodeWithContentDescription("Voice dictation").assertIsDisplayed()
            onNodeWithContentDescription("Send").assertIsDisplayed()
            runOnIdle { pane.value = 260.dp }
            waitForIdle()
            onNodeWithContentDescription("Add").assertIsDisplayed()
            onNodeWithContentDescription("Attach file").assertIsDisplayed()
            runOnIdle { pane.value = 180.dp }
            waitForIdle()
            onNodeWithContentDescription("Add").assertIsDisplayed()
            onNodeWithContentDescription("Add image").assertIsDisplayed()
            check(
                onNodeWithContentDescription("Add image").fetchSemanticsNode().boundsInRoot.right <=
                    onNodeWithContentDescription("Add").fetchSemanticsNode().boundsInRoot.left
            )
            onNodeWithContentDescription("Voice dictation").assertIsDisplayed()
            onNodeWithContentDescription("Send").assertIsDisplayed().performTouchInput { click() }
            waitForIdle()
            assertEquals(1, sends)
        }

    @Test
    fun guestAndReadOnlyHideMicWhileEligibleMemberShowsMic() =
        runRobolectricComposeUiTest {
            setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = FakeStreamConnector(FakeStreamConnection()),
                        scope = scope,
                        audioRecorderProvider = { FakeRecorder() },
                    )
                }
                val guestHost = remember {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = true,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                val eligibleHost = remember {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides guestHost) {
                            ThreadVoiceDictationToolbarButton(
                                host = guestHost,
                                composerEditable = true,
                                onStart = {},
                            )
                        }
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides eligibleHost) {
                            ThreadVoiceDictationToolbarButton(
                                host = eligibleHost,
                                composerEditable = false,
                                onStart = {},
                            )
                        }
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides eligibleHost) {
                            ThreadComposerContent(
                                surface = ThreadComposerSurface(channelId = "chan-2"),
                                state = ThreadComposerUiState(instanceId = "voice-gate-on", enabled = true),
                                onEvent = { _, _, _, _ -> },
                                contentPaddingTop = 0.dp,
                                contentPaddingBottom = 0.dp,
                                attachmentPreviewEnabled = false,
                            )
                        }
                    }
                }
            }

            onNodeWithTag(ThreadVoiceDictationButtonTestTag, useUnmergedTree = true).assertExists()
            onNodeWithContentDescription("Voice dictation").assertIsDisplayed().assertIsEnabled()
        }

    @Test
    fun tapMicStartsZeroWaitUpdatesComposerAndNonBlockingStopDrainsInBackground() =
        runRobolectricComposeUiTest {
            val recorderGate = CompletableDeferred<VoiceDictationAudioStartResult>()
            val permitGate = CompletableDeferred<VoiceDictationV2PermitOutcome>()
            val recorder = FakeRecorder(startGate = recorderGate)
            val connection = FakeStreamConnection()
            val changedTexts = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { permitGate.await() },
                        streamConnector = FakeStreamConnector(connection),
                        scope = scope,
                        audioRecorderProvider = { recorder },
                    ).also { controllerRef = it }
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-live"),
                            state =
                                ThreadComposerUiState(
                                    instanceId = "voice-live-flow",
                                    seedText = "Ship",
                                    enabled = true,
                                ),
                            onEvent = { action, value, _, _ ->
                                if (action == "change" && value != null) {
                                    changedTexts += value
                                }
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            // Idle -> tap mic -> Connecting (starting) shows neutral spinner ring, no halo
            onNodeWithContentDescription("Voice dictation").assertIsDisplayed().performClick()
            waitForIdle()

            val controller = assertNotNull(controllerRef)
            assertEquals(VoiceDictationV2Phase.Connecting, controller.state.value.phase)
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Stop dictation")
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Starting microphone…"))

            // Mic starts -> IMMEDIATELY Listening (zero-wait, before permit/ready!) with halo & no spinner ring
            recorderGate.complete(VoiceDictationAudioStartResult.Started)
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Listening, controller.state.value.phase)
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()
            recorder.emitAudioLevel(0.65f)
            waitForIdle()
            assertEquals(0.65f, controller.state.value.audioLevel)

            // Permit resolves & server sends `ready` + live transcript snapshot
            permitGate.complete(VoiceDictationV2PermitOutcome.Issued(samplePermit()))
            connection.emitFrame(VoiceDictationV2ServerFrame.Ready)
            connection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "it today", stableLen = 2, refined = false))
            waitForIdle()
            assertEquals("Ship it today", changedTexts.lastOrNull())

            // Tap stop -> non-blocking finishing ring while composing underline is active in background
            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Idle, controller.state.value.phase)
            assertTrue(controller.state.value.hasBackgroundDrain)
            assertTrue(controller.state.value.isFinishing)
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Voice dictation")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Finishing dictation…"))

            // Post-roll (300 ms) finishes in background before stopping the recorder and sending WS `stop`
            mainClock.advanceTimeBy(VOICE_DICTATION_DEFAULT_STOP_POST_ROLL_MS + 32L)
            waitForIdle()
            assertTrue(connection.stopSent)
            assertTrue(recorder.stopCount >= 1)

            // Final refined `text` + `done` still apply silently in background and clear finishing ring
            connection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "it today.", stableLen = 9, refined = true))
            connection.emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()

            assertEquals("Ship it today.", changedTexts.lastOrNull())
            assertEquals(VoiceDictationV2Phase.Idle, controller.state.value.phase)
            assertFalse(controller.state.value.hasBackgroundDrain)
            assertFalse(controller.state.value.isFinishing)
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Voice dictation").assertIsDisplayed()
        }

    @Test
    fun editingComposerAfterStopIgnoresLateBackgroundRefinedFrames() =
        runRobolectricComposeUiTest {
            val recorder = FakeRecorder()
            val connection = FakeStreamConnection()
            val changedTexts = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = FakeStreamConnector(connection),
                        scope = scope,
                        audioRecorderProvider = { recorder },
                    ).also { controllerRef = it }
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-edit"),
                            state = ThreadComposerUiState(instanceId = "voice-post-stop-edit", enabled = true),
                            onEvent = { action, value, _, _ ->
                                if (action == "change" && value != null) {
                                    changedTexts += value
                                }
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            onNodeWithContentDescription("Voice dictation").performClick()
            connection.emitFrame(VoiceDictationV2ServerFrame.Ready)
            connection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "hello", stableLen = 5, refined = false))
            waitForIdle()
            assertEquals("hello", changedTexts.lastOrNull())

            // Non-blocking stop -> Idle with background drain active
            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Idle, assertNotNull(controllerRef).state.value.phase)
            assertTrue(assertNotNull(controllerRef).state.value.hasBackgroundDrain)

            // User edits composer immediately while background drain is still open
            onNode(hasSetTextAction()).performTextInput(" world")
            waitForIdle()
            assertEquals("hello world", changedTexts.lastOrNull())

            // Late refined snapshot must be ignored and never overwrite user edit
            connection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "OVERWRITTEN TEXT", stableLen = 16, refined = true))
            connection.emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()

            assertEquals("hello world", changedTexts.lastOrNull())
            assertFalse(assertNotNull(controllerRef).state.value.hasBackgroundDrain)
        }

    @Test
    fun stopThenSendDispatchesVisibleTextImmediatelyAndCancelsBackgroundRefine() =
        runRobolectricComposeUiTest {
            val recorder = FakeRecorder()
            val connection = FakeStreamConnection()
            val sentMessages = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val scope = rememberCoroutineScope()
                var commandNonce by remember { mutableStateOf(0) }
                var clearCommand by remember { mutableStateOf<ThreadComposerEditorCommand?>(null) }
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = FakeStreamConnector(connection),
                        scope = scope,
                        audioRecorderProvider = { recorder },
                    ).also { controllerRef = it }
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-send-wait"),
                            state =
                                ThreadComposerUiState(
                                    instanceId = "voice-send-wait",
                                    enabled = true,
                                    editorCommand = clearCommand,
                                ),
                            onEvent = { action, value, _, _ ->
                                if (action == "send" && value != null) {
                                    sentMessages += value
                                    commandNonce += 1
                                    clearCommand =
                                        ThreadComposerEditorCommand(
                                            id = commandNonce,
                                            kind = ThreadComposerEditorCommandKind.Clear,
                                            expectedText = value,
                                        )
                                }
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            val hasComposingRange = SemanticsMatcher.keyIsDefined(VoiceDictationProvisionalRangeSemanticsKey)
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            assertEquals(VoiceDictationSessionMode.Tap, connection.lastStartMode)
            connection.emitFrame(VoiceDictationV2ServerFrame.Ready)
            connection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "Please ship", stableLen = 0, refined = false))
            waitForIdle()
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(0, 11)))

            // Stop -> non-blocking idle with background drain active and composing underline retained
            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            val controller = assertNotNull(controllerRef)
            assertEquals(VoiceDictationV2Phase.Idle, controller.state.value.phase)
            assertTrue(controller.state.value.hasBackgroundDrain)
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(0, 11)))

            // Tap Send while refining in background: WYSIWYG immediate send (0 ms wait), clears underline,
            // stops post-roll mic immediately, closes socket, and ignores late refined frame.
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf("Please ship"), sentMessages)
            assertFalse(controller.state.value.awaitingSubmitFinal)
            assertFalse(controller.state.value.hasBackgroundDrain)
            assertNull(controller.state.value.provisionalRange)
            assertTrue(recorder.stopCount >= 1)
            assertTrue(connection.closed)
            assertEquals(VOICE_DICTATION_CLOSE_REASON_SUBMIT, connection.closeReason)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Loading").assertDoesNotExist()

            // Late refined snapshot after WYSIWYG submit must never repopulate the cleared composer.
            connection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "Please ship it.", stableLen = 15, refined = true))
            waitForIdle()
            onNodeWithText("Please ship it.").assertDoesNotExist()
        }

    @Test
    fun tappingSendWhileActivelyListeningStopsDictationImmediatelyAndRejectsLateFrames() =
        runRobolectricComposeUiTest {
            val recorder = FakeRecorder()
            val firstConnection = FakeStreamConnection()
            val secondConnection = FakeStreamConnection()
            var connectIndex = 0
            val streamConnector =
                object : VoiceDictationV2StreamConnector {
                    override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection =
                        if (connectIndex++ == 0) firstConnection else secondConnection
                }
            val sentMessages = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null
            var fakeNowMs = 1_700_000_000_000L
            var pendingAttachments by mutableStateOf<List<RaftPendingAttachmentItem>>(emptyList())

            setContent {
                val scope = rememberCoroutineScope()
                var commandNonce by remember { mutableStateOf(0) }
                var clearCommand by remember { mutableStateOf<ThreadComposerEditorCommand?>(null) }
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = streamConnector,
                        scope = scope,
                        audioRecorderProvider = { recorder },
                        nowMillis = { fakeNowMs },
                    ).also { controllerRef = it }
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-send-active"),
                            state =
                                ThreadComposerUiState(
                                    instanceId = "voice-send-active",
                                    enabled = true,
                                    editorCommand = clearCommand,
                                    pendingAttachments = pendingAttachments,
                                ),
                            onEvent = { action, value, _, _ ->
                                if (action == "send" && value != null) {
                                    sentMessages += value
                                    pendingAttachments = emptyList()
                                    commandNonce += 1
                                    clearCommand =
                                        ThreadComposerEditorCommand(
                                            id = commandNonce,
                                            kind = ThreadComposerEditorCommandKind.Clear,
                                            expectedText = value,
                                        )
                                }
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            val hasComposingRange = SemanticsMatcher.keyIsDefined(VoiceDictationProvisionalRangeSemanticsKey)
            onNodeWithContentDescription("Voice dictation").performClick()
            firstConnection.emitFrame(VoiceDictationV2ServerFrame.Ready)
            waitForIdle()

            val controller = assertNotNull(controllerRef)
            assertEquals(VoiceDictationV2Phase.Listening, controller.state.value.phase)
            // Composer is empty (0 chars, 0 attachments): Send stays disabled and never sends an empty message.
            onNodeWithContentDescription("Send").assertIsNotEnabled()
            assertTrue(sentMessages.isEmpty())

            // Settled text (stableLen == text.length, > 600 ms idle, no recent speech):
            // tapping Send while mic is still live dispatches visible text IMMEDIATELY (0 ms wait,
            // zero spinner), stops mic (0 ms post-roll), closes WS with `submit`, and drops late frames.
            firstConnection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "Testing one two", stableLen = 15, refined = false))
            waitForIdle()
            fakeNowMs += 700L

            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf("Testing one two"), sentMessages)
            assertEquals(VoiceDictationV2Phase.Idle, controller.state.value.phase)
            assertFalse(controller.state.value.hasBackgroundDrain)
            assertFalse(controller.state.value.awaitingSubmitFinal)
            assertNull(controller.state.value.provisionalRange)
            assertTrue(recorder.stopCount >= 1)
            assertTrue(firstConnection.closed)
            assertEquals(VOICE_DICTATION_CLOSE_REASON_SUBMIT, firstConnection.closeReason)
            assertFalse(firstConnection.stopSent)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Finishing dictation…").assertDoesNotExist()
            onNodeWithContentDescription("Loading").assertDoesNotExist()
            onNodeWithText("Testing one two").assertDoesNotExist()

            // Any late server frame after Send must never repopulate the cleared composer.
            firstConnection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "Testing one two three.", stableLen = 22, refined = false))
            firstConnection.emitFrame(VoiceDictationV2ServerFrame.Text(text = "Testing one two three. Late tail.", stableLen = 33, refined = true))
            waitForIdle()
            onNodeWithText("Testing one two three.").assertDoesNotExist()
            onNodeWithText("Testing one two three. Late tail.").assertDoesNotExist()

            // Attachment-only Send while mic is live (0 chars + 1 attachment) also sends immediately
            // with 0 ms wait and stops the mic cleanly.
            runOnIdle {
                pendingAttachments =
                    listOf(
                        RaftPendingAttachmentItem(
                            id = "att-live-1",
                            fileName = "note.pdf",
                            mimeType = "application/pdf",
                            sizeBytes = 1_024L,
                        ),
                    )
            }
            waitForIdle()
            onNodeWithContentDescription("Voice dictation").performClick()
            secondConnection.emitFrame(VoiceDictationV2ServerFrame.Ready)
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Listening, controller.state.value.phase)

            val stopsBeforeAttachmentSend = recorder.stopCount
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf("Testing one two", ""), sentMessages)
            assertEquals(VoiceDictationV2Phase.Idle, controller.state.value.phase)
            assertFalse(controller.state.value.awaitingSubmitFinal)
            assertFalse(controller.state.value.hasBackgroundDrain)
            assertTrue(recorder.stopCount > stopsBeforeAttachmentSend)
            assertTrue(secondConnection.closed)
            assertEquals(VOICE_DICTATION_CLOSE_REASON_SUBMIT, secondConnection.closeReason)
            onNodeWithContentDescription("Loading").assertDoesNotExist()
        }

    @Test
    fun micPermissionDeniedRendersLocalizedNoticeAndCanBeDismissed() =
        runRobolectricComposeUiTest {
            val deniedRecorder = FakeRecorder(startResult = VoiceDictationAudioStartResult.PermissionDenied)

            setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = FakeStreamConnector(FakeStreamConnection()),
                        scope = scope,
                        audioRecorderProvider = { deniedRecorder },
                    )
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-perm"),
                            state = ThreadComposerUiState(instanceId = "voice-perm-denied", enabled = true),
                            onEvent = { _, _, _, _ -> },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()

            onNodeWithTag(ThreadVoiceDictationErrorTestTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText(
                "Raft can't use your microphone. Allow microphone access in your device settings, then try again.",
            ).assertIsDisplayed()

            onNodeWithContentDescription("Dismiss dictation notice").performClick()
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationErrorTestTag, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun quotaExceededBusyUnavailableAndSessionLimitRenderKirbyCopyIntentsAndTraceIds() =
        runRobolectricComposeUiTest {
            assertEquals(
                RaftBannerStatus.Info,
                voiceDictationErrorBannerStatus(VoiceDictationV2Error.StreamError(VoiceDictationV2ErrorCode.SessionLimitReached)),
            )
            assertEquals(
                RaftBannerStatus.Warning,
                voiceDictationErrorBannerStatus(VoiceDictationV2Error.StreamError(VoiceDictationV2ErrorCode.Busy)),
            )
            assertEquals(
                RaftBannerStatus.Warning,
                voiceDictationErrorBannerStatus(VoiceDictationV2Error.StreamError(VoiceDictationV2ErrorCode.QuotaExceeded)),
            )
            assertEquals(
                RaftBannerStatus.Warning,
                voiceDictationErrorBannerStatus(VoiceDictationV2Error.PermitRefused(VoiceDictationV2PermitFailure.QuotaExceeded())),
            )

            val utcTodayContext =
                RaftTimeContext(
                    localOffsetMinutes = 0,
                    todayEpochDay = raftEpochDayForDate(2026, 11, 26),
                    timeFormat = RaftTimeFormat24Hour,
                )
            val timeProvider = RaftTimeContextProvider(utcTodayContext)

            setContent {
                val scope = rememberCoroutineScope()
                val quotaController = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi {
                            VoiceDictationV2PermitOutcome.Refused(
                                VoiceDictationV2PermitFailure.QuotaExceeded(
                                    usedSeconds = 7_200,
                                    limitSeconds = 7_200,
                                    resetsAtIso = "2026-11-27T00:00:00Z",
                                    traceId = "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6",
                                ),
                            )
                        },
                        streamConnector = FakeStreamConnector(FakeStreamConnection()),
                        scope = scope,
                        audioRecorderProvider = { FakeRecorder() },
                    )
                }
                val unavailableController = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi {
                            VoiceDictationV2PermitOutcome.Refused(
                                VoiceDictationV2PermitFailure.Unavailable(
                                    traceId = "11223344556677889900aabbccddeeff",
                                ),
                            )
                        },
                        streamConnector = FakeStreamConnector(FakeStreamConnection()),
                        scope = scope,
                        audioRecorderProvider = { FakeRecorder() },
                    )
                }
                val busyConnection = remember { FakeStreamConnection() }
                val busyController = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = FakeStreamConnector(busyConnection),
                        scope = scope,
                        audioRecorderProvider = { FakeRecorder() },
                    )
                }
                val sessionLimitConnection = remember { FakeStreamConnection() }
                val sessionLimitController = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = FakeStreamConnector(sessionLimitConnection),
                        scope = scope,
                        audioRecorderProvider = { FakeRecorder() },
                    )
                }

                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalRaftTimeContextProvider provides timeProvider) {
                        Column(Modifier.fillMaxWidth()) {
                            ThreadVoiceDictationNoticeSlot(
                                host =
                                    ThreadVoiceDictationHost(
                                        flagEnabled = true,
                                        viewerIsGuest = false,
                                        recorderAvailable = true,
                                        serverId = "srv-1",
                                        channelId = null,
                                        threadId = null,
                                        languageHint = "en",
                                        controller = quotaController,
                                    ),
                                composerEditable = true,
                            )
                            ThreadVoiceDictationNoticeSlot(
                                host =
                                    ThreadVoiceDictationHost(
                                        flagEnabled = true,
                                        viewerIsGuest = false,
                                        recorderAvailable = true,
                                        serverId = "srv-1",
                                        channelId = null,
                                        threadId = null,
                                        languageHint = "en",
                                        controller = unavailableController,
                                    ),
                                composerEditable = true,
                            )
                            ThreadVoiceDictationNoticeSlot(
                                host =
                                    ThreadVoiceDictationHost(
                                        flagEnabled = true,
                                        viewerIsGuest = false,
                                        recorderAvailable = true,
                                        serverId = "srv-1",
                                        channelId = null,
                                        threadId = null,
                                        languageHint = "en",
                                        controller = busyController,
                                    ),
                                composerEditable = true,
                            )
                            ThreadVoiceDictationNoticeSlot(
                                host =
                                    ThreadVoiceDictationHost(
                                        flagEnabled = true,
                                        viewerIsGuest = false,
                                        recorderAvailable = true,
                                        serverId = "srv-1",
                                        channelId = null,
                                        threadId = null,
                                        languageHint = "en",
                                        controller = sessionLimitController,
                                    ),
                                composerEditable = true,
                            )
                        }
                    }
                }

                LaunchedEffect(Unit) {
                    quotaController.start(serverId = "srv-1", onComposerUpdate = {})
                    unavailableController.start(serverId = "srv-1", onComposerUpdate = {})
                    busyController.start(serverId = "srv-1", onComposerUpdate = {})
                    busyConnection.emitFrame(VoiceDictationV2ServerFrame.Ready)
                    busyConnection.emitFrame(VoiceDictationV2ServerFrame.Error(code = VoiceDictationV2ErrorCode.Busy))
                    sessionLimitController.start(serverId = "srv-1", onComposerUpdate = {})
                    sessionLimitConnection.emitFrame(VoiceDictationV2ServerFrame.Ready)
                    sessionLimitConnection.emitFrame(
                        VoiceDictationV2ServerFrame.Error(code = VoiceDictationV2ErrorCode.SessionLimitReached),
                    )
                }
            }

            waitForIdle()

            onNodeWithText("Today's voice dictation limit is reached. Back tomorrow at 00:00.")
                .assertIsDisplayed()
            onNodeWithText("Voice dictation isn't available right now. Try again in a moment.")
                .assertIsDisplayed()
            onNodeWithText("Voice dictation is busy right now. Try again in a moment.")
                .assertIsDisplayed()
            onNodeWithText("This dictation hit its length limit. Everything you said is kept — tap the mic to continue.")
                .assertIsDisplayed()
            onNodeWithText(raftShortTraceId("a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6")).assertIsDisplayed()
            onNodeWithText(raftShortTraceId("11223344556677889900aabbccddeeff")).assertIsDisplayed()
        }

    @Test
    fun quotaExceededDisablesMicEvenAfterDismissWhileSessionLimitAndBusyKeepMicEnabled() =
        runRobolectricComposeUiTest {
            val beforeResetMs = 1_795_700_000_000L // 2026-11-26 before 2026-11-27T00:00:00Z
            val utcTodayContext =
                RaftTimeContext(
                    localOffsetMinutes = 0,
                    todayEpochDay = raftEpochDayForDate(2026, 11, 26),
                    timeFormat = RaftTimeFormat24Hour,
                )
            val timeProvider = RaftTimeContextProvider(utcTodayContext)

            setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi {
                            VoiceDictationV2PermitOutcome.Refused(
                                VoiceDictationV2PermitFailure.QuotaExceeded(
                                    usedSeconds = 7_200,
                                    limitSeconds = 7_200,
                                    resetsAtIso = "2026-11-27T00:00:00Z",
                                ),
                            )
                        },
                        streamConnector = FakeStreamConnector(FakeStreamConnection()),
                        scope = scope,
                        audioRecorderProvider = { FakeRecorder() },
                        nowMillis = { beforeResetMs },
                    )
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(
                        LocalRaftTimeContextProvider provides timeProvider,
                        LocalThreadVoiceDictationHost provides host,
                    ) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-quota-lock"),
                            state = ThreadComposerUiState(instanceId = "voice-quota-lock", enabled = true),
                            onEvent = { _, _, _, _ -> },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            // Initially enabled -> tap triggers QuotaExceeded -> error banner shown + Mic disabled with reset hint
            onNodeWithTag(ThreadVoiceDictationButtonTestTag).assertIsEnabled().performClick()
            waitForIdle()
            onNodeWithText("Today's voice dictation limit is reached. Back tomorrow at 00:00.").assertIsDisplayed()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assertIsNotEnabled()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Back tomorrow at 00:00."))

            // Dismissing error banner keeps Mic disabled with reset-time hint!
            onNodeWithContentDescription("Dismiss dictation notice").performClick()
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationErrorTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assertIsNotEnabled()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Back tomorrow at 00:00."))
        }

    @Test
    fun lowQuotaBannerFormatsRoundedMinutesUnderMinuteAndSuppressesDegradedFailOpen() =
        runRobolectricComposeUiTest {
            // Pure helper assertions driven strictly by server-authoritative `quotaWarning`
            val degradedQuota =
                VoiceDictationV2Quota(
                    usedSeconds = 0,
                    limitSeconds = 7_200,
                    remainingSeconds = 180,
                    resetsAtIso = "2026-11-27T00:00:00Z",
                )
            assertFalse(isVoiceDictationV2QuotaLow(degradedQuota, quotaWarning = VoiceDictationQuotaWarningLevel.None))
            assertFalse(
                isVoiceDictationV2QuotaLow(
                    VoiceDictationV2Quota(usedSeconds = 7_200, limitSeconds = 7_200, remainingSeconds = 0, resetsAtIso = "2026-11-27T00:00:00Z"),
                    quotaWarning = VoiceDictationQuotaWarningLevel.Critical,
                ),
            )
            assertTrue(
                isVoiceDictationV2QuotaLow(
                    VoiceDictationV2Quota(usedSeconds = 6_900, limitSeconds = 7_200, remainingSeconds = 300, resetsAtIso = "2026-11-27T00:00:00Z"),
                    quotaWarning = VoiceDictationQuotaWarningLevel.Low,
                ),
            )
            assertTrue(
                isVoiceDictationV2QuotaLow(
                    VoiceDictationV2Quota(usedSeconds = 7_100, limitSeconds = 7_200, remainingSeconds = 100, resetsAtIso = "2026-11-27T00:00:00Z"),
                    quotaWarning = VoiceDictationQuotaWarningLevel.Critical,
                ),
            )
            assertNull(voiceDictationLowQuotaRemainingMinutes(45))
            assertEquals(1, voiceDictationLowQuotaRemainingMinutes(60))
            assertEquals(1, voiceDictationLowQuotaRemainingMinutes(89))
            assertEquals(2, voiceDictationLowQuotaRemainingMinutes(90))
            assertEquals(5, voiceDictationLowQuotaRemainingMinutes(300))

            val utcTodayContext =
                RaftTimeContext(
                    localOffsetMinutes = 0,
                    todayEpochDay = raftEpochDayForDate(2026, 11, 26),
                    timeFormat = RaftTimeFormat24Hour,
                )
            val timeProvider = RaftTimeContextProvider(utcTodayContext)

            setContent {
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalRaftTimeContextProvider provides timeProvider) {
                        Column(Modifier.fillMaxWidth()) {
                            ThreadVoiceDictationNotice(
                                error = null,
                                quota = VoiceDictationV2Quota(6_900, 7_200, 300, "2026-11-27T00:00:00Z"),
                                showLowQuota = true,
                                onDismissError = {},
                                onDismissLowQuota = {},
                            )
                            ThreadVoiceDictationNotice(
                                error = null,
                                quota = VoiceDictationV2Quota(7_140, 7_200, 60, "2026-11-27T00:00:00Z"),
                                showLowQuota = true,
                                onDismissError = {},
                                onDismissLowQuota = {},
                            )
                            ThreadVoiceDictationNotice(
                                error = null,
                                quota = VoiceDictationV2Quota(7_155, 7_200, 45, "2026-11-27T00:00:00Z"),
                                showLowQuota = true,
                                onDismissError = {},
                                onDismissLowQuota = {},
                            )
                            ThreadVoiceDictationNotice(
                                error = null,
                                quota = degradedQuota,
                                showLowQuota = isVoiceDictationV2QuotaLow(degradedQuota, quotaWarning = VoiceDictationQuotaWarningLevel.None),
                                onDismissError = {},
                                onDismissLowQuota = {},
                            )
                        }
                    }
                }
            }

            waitForIdle()
            onNodeWithText("About 5 minutes of voice dictation left today. Back tomorrow at 00:00.").assertIsDisplayed()
            onNodeWithText("About 1 minute of voice dictation left today. Back tomorrow at 00:00.").assertIsDisplayed()
            onNodeWithText("Less than 1 minute of voice dictation left today. Back tomorrow at 00:00.").assertIsDisplayed()
            onNodeWithText("About 3 minutes of voice dictation left today. Back tomorrow at 00:00.").assertDoesNotExist()
        }

    @Test
    fun lowQuotaDismissStateEscalatesLowToCriticalAndIsolatesByServerAndResetDay() {
        val dismissState = ThreadVoiceDictationLowQuotaDismissState()
        val resetDay1 = "2026-11-27T00:00:00Z"
        val resetDay2 = "2026-11-28T00:00:00Z"

        val noneState =
            VoiceDictationV2State(
                quota = VoiceDictationV2Quota(0, 7_200, 180, resetDay1),
                quotaWarning = VoiceDictationQuotaWarningLevel.None,
            )
        assertFalse(dismissState.shouldShowLowQuota(noneState, serverId = "srv-1"))

        val lowState =
            VoiceDictationV2State(
                quota = VoiceDictationV2Quota(6_800, 7_200, 400, resetDay1),
                quotaWarning = VoiceDictationQuotaWarningLevel.Low,
            )
        assertTrue(dismissState.shouldShowLowQuota(lowState, serverId = "srv-1"))
        dismissState.dismiss(lowState, serverId = "srv-1")
        assertFalse(dismissState.shouldShowLowQuota(lowState, serverId = "srv-1"))
        // Still hidden at Low on same server + same reset day even if remaining drops slightly.
        val lowLowerState = lowState.copy(quota = VoiceDictationV2Quota(6_900, 7_200, 300, resetDay1))
        assertFalse(dismissState.shouldShowLowQuota(lowLowerState, serverId = "srv-1"))

        // Escalating Low -> Critical re-displays immediately.
        val criticalState =
            VoiceDictationV2State(
                quota = VoiceDictationV2Quota(7_110, 7_200, 90, resetDay1),
                quotaWarning = VoiceDictationQuotaWarningLevel.Critical,
            )
        assertTrue(dismissState.shouldShowLowQuota(criticalState, serverId = "srv-1"))
        dismissState.dismiss(criticalState, serverId = "srv-1")
        assertFalse(dismissState.shouldShowLowQuota(criticalState, serverId = "srv-1"))

        // Further Critical remaining drop re-displays again.
        val criticalLowerState = criticalState.copy(quota = VoiceDictationV2Quota(7_150, 7_200, 50, resetDay1))
        assertTrue(dismissState.shouldShowLowQuota(criticalLowerState, serverId = "srv-1"))

        // Different server is isolated even on the same reset day and Low level.
        assertTrue(dismissState.shouldShowLowQuota(lowState, serverId = "srv-2"))

        // New UTC reset day re-displays even on the same server and Low level.
        val nextDayLowState = lowState.copy(quota = VoiceDictationV2Quota(6_800, 7_200, 400, resetDay2))
        assertTrue(dismissState.shouldShowLowQuota(nextDayLowState, serverId = "srv-1"))
    }

    @Test
    fun holdToTalkPillRendersOnlyWhileHoldingAndReducedMotionHaloUsesFixedValues() =
        runRobolectricComposeUiTest {
            assertEquals("0:00", formatVoiceDictationClock(0L))
            assertEquals("0:04", formatVoiceDictationClock(4_900L))
            assertEquals("1:23", formatVoiceDictationClock(83_000L))
            assertEquals(32f / 28f, voiceDictationHaloScale(0f, reducedMotion = false), 0.001f)
            assertEquals(44f / 28f, voiceDictationHaloScale(1f, reducedMotion = false), 0.001f)
            assertEquals(34f / 28f, voiceDictationHaloScale(0.9f, reducedMotion = true), 0.001f)
            assertEquals(0.35f, voiceDictationHaloAlpha(0.9f, reducedMotion = true))

            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        ThreadVoiceDictationButton(
                            state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Listening, audioLevel = 0.4f),
                            enabled = true,
                            onStart = {},
                            onStop = {},
                            gestureModeOverride = VoiceDictationGestureMode.Holding,
                            elapsedMsOverride = 4_200L,
                        )
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationHoldPillTestTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("Release to stop").assertIsDisplayed()
            onNodeWithText("0:04").assertIsDisplayed()
        }

    @Test
    fun lockedModeNeverRendersHoldToTalkPillAndSessionLimitKeepsMicEnabled() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        ThreadVoiceDictationButton(
                            state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Listening),
                            enabled = true,
                            onStart = {},
                            onStop = {},
                            gestureModeOverride = VoiceDictationGestureMode.Locked,
                        )
                        ThreadVoiceDictationButton(
                            state =
                                VoiceDictationV2State(
                                    phase = VoiceDictationV2Phase.Idle,
                                    error = VoiceDictationV2Error.StreamError(VoiceDictationV2ErrorCode.SessionLimitReached),
                                ),
                            enabled = true,
                            onStart = {},
                            onStop = {},
                        )
                    }
                }
            }

            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationHoldPillTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithContentDescription("Voice dictation").assertIsDisplayed().assertIsEnabled()
        }

    @Test
    fun allEightLocalesResolveVoiceDictationStringsCleanly() {
        val allLocales =
            listOf(
                AppLocale.English,
                AppLocale.SimplifiedChinese,
                AppLocale.TraditionalChinese,
                AppLocale.Japanese,
                AppLocale.Korean,
                AppLocale.Spanish,
                AppLocale.BrazilianPortuguese,
                AppLocale.Russian,
            )
        val plainKeys =
            listOf(
                Res.string.thread_voice_dictation_start,
                Res.string.thread_voice_dictation_stop,
                Res.string.thread_voice_dictation_connecting,
                Res.string.thread_voice_dictation_listening,
                Res.string.thread_voice_dictation_finishing,
                Res.string.thread_voice_dictation_release_to_stop,
                Res.string.thread_voice_dictation_dismiss_notice,
                Res.string.thread_voice_dictation_low_quota_under_minute_no_reset,
                Res.string.thread_voice_dictation_quota_exhausted_tooltip_no_reset,
                Res.string.thread_voice_dictation_error_mic_permission,
                Res.string.thread_voice_dictation_error_mic_none,
                Res.string.thread_voice_dictation_error_mic_silent,
                Res.string.thread_voice_dictation_error_quota_exceeded_no_reset,
                Res.string.thread_voice_dictation_error_rate_limited_no_seconds,
                Res.string.thread_voice_dictation_error_busy,
                Res.string.thread_voice_dictation_error_unavailable,
                Res.string.thread_voice_dictation_error_disabled,
                Res.string.thread_voice_dictation_error_session_limit,
                Res.string.thread_voice_dictation_error_connection_lost,
                Res.string.thread_voice_dictation_error_network,
                Res.string.thread_voice_dictation_error_failed,
            )
        val timeFormattedKeys =
            listOf(
                Res.string.thread_voice_dictation_low_quota_under_minute,
                Res.string.thread_voice_dictation_low_quota_under_minute_tomorrow,
                Res.string.thread_voice_dictation_quota_exhausted_tooltip,
                Res.string.thread_voice_dictation_quota_exhausted_tooltip_tomorrow,
                Res.string.thread_voice_dictation_error_quota_exceeded,
                Res.string.thread_voice_dictation_error_quota_exceeded_tomorrow,
            )
        val minuteOnlyKeys =
            listOf(
                Res.string.thread_voice_dictation_low_quota_no_reset_one to 1,
                Res.string.thread_voice_dictation_low_quota_no_reset_other to 5,
            )
        val minuteAndTimeKeys =
            listOf(
                Res.string.thread_voice_dictation_low_quota_one to 1,
                Res.string.thread_voice_dictation_low_quota_other to 5,
                Res.string.thread_voice_dictation_low_quota_tomorrow_one to 1,
                Res.string.thread_voice_dictation_low_quota_tomorrow_other to 5,
            )

        for (locale in allLocales) {
            StringDesc.localeType = locale.stringDescLocaleType
            for (res in plainKeys) {
                val resolved = res.desc().resolve()
                assertTrue(resolved.isNotBlank(), "blank string for ${locale.languageTag}")
                assertFalse('%' in resolved, "unexpected placeholder in ${locale.languageTag}: $resolved")
            }
            for (res in timeFormattedKeys) {
                val resolved = res.format("08:00").resolve()
                assertTrue("08:00" in resolved, "missing time arg in ${locale.languageTag}: $resolved")
                assertFalse('%' in resolved, "unsubstituted placeholder in ${locale.languageTag}: $resolved")
            }
            for ((res, mins) in minuteOnlyKeys) {
                val resolved = res.format(mins).resolve()
                assertTrue(mins.toString() in resolved, "missing minutes arg in ${locale.languageTag}: $resolved")
                assertFalse('%' in resolved, "unsubstituted placeholder in ${locale.languageTag}: $resolved")
            }
            for ((res, mins) in minuteAndTimeKeys) {
                val resolved = res.format(mins, "08:00").resolve()
                assertTrue(mins.toString() in resolved, "missing minutes arg in ${locale.languageTag}: $resolved")
                assertTrue("08:00" in resolved, "missing time arg in ${locale.languageTag}: $resolved")
                assertFalse('%' in resolved, "unsubstituted placeholder in ${locale.languageTag}: $resolved")
            }
            val rateLimited = Res.string.thread_voice_dictation_error_rate_limited.format(30).resolve()
            assertTrue("30" in rateLimited, "missing seconds arg in ${locale.languageTag}: $rateLimited")
            assertFalse('%' in rateLimited, "unsubstituted placeholder in ${locale.languageTag}: $rateLimited")
            for ((res, secs) in listOf(
                Res.string.thread_voice_dictation_duration_countdown_session_one to 1,
                Res.string.thread_voice_dictation_duration_countdown_session_other to 45,
                Res.string.thread_voice_dictation_duration_countdown_quota_one to 1,
                Res.string.thread_voice_dictation_duration_countdown_quota_other to 10,
            )) {
                val resolved = res.format(secs).resolve()
                assertTrue(secs.toString() in resolved, "missing seconds arg in ${locale.languageTag}: $resolved")
                assertFalse('%' in resolved, "unsubstituted placeholder in ${locale.languageTag}: $resolved")
            }
        }

        // Spot-check exact Kirby English & zh-CN copy parity.
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        assertEquals("Voice dictation", Res.string.thread_voice_dictation_start.desc().resolve())
        assertEquals("Starting microphone…", Res.string.thread_voice_dictation_connecting.desc().resolve())
        assertEquals("Finishing dictation…", Res.string.thread_voice_dictation_finishing.desc().resolve())
        assertEquals("Release to stop", Res.string.thread_voice_dictation_release_to_stop.desc().resolve())
        assertEquals(
            "This dictation hit its length limit. Everything you said is kept — tap the mic to continue.",
            Res.string.thread_voice_dictation_error_session_limit.desc().resolve(),
        )
        assertEquals(
            "Voice dictation is busy right now. Try again in a moment.",
            Res.string.thread_voice_dictation_error_busy.desc().resolve(),
        )
        assertEquals(
            "Network error. Try again in a moment.",
            Res.string.thread_voice_dictation_error_network.desc().resolve(),
        )
        assertEquals(
            "Today's voice dictation limit is reached. Back at 08:00.",
            Res.string.thread_voice_dictation_error_quota_exceeded.format("08:00").resolve(),
        )
        assertEquals(
            "No sound from your microphone, so dictation stopped. Check that it isn't muted, or try another input device.",
            Res.string.thread_voice_dictation_error_mic_silent.desc().resolve(),
        )
        assertEquals(
            "60 seconds left in this recording",
            Res.string.thread_voice_dictation_duration_countdown_session_other.format(60).resolve(),
        )
        assertEquals(
            "1 second left in this recording",
            Res.string.thread_voice_dictation_duration_countdown_session_one.format(1).resolve(),
        )
        assertEquals(
            "10 seconds of dictation left today",
            Res.string.thread_voice_dictation_duration_countdown_quota_other.format(10).resolve(),
        )
        assertEquals(
            "1 second of dictation left today",
            Res.string.thread_voice_dictation_duration_countdown_quota_one.format(1).resolve(),
        )

        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        assertEquals("语音输入", Res.string.thread_voice_dictation_start.desc().resolve())
        assertEquals("停止语音输入", Res.string.thread_voice_dictation_stop.desc().resolve())
        assertEquals("正在开启麦克风…", Res.string.thread_voice_dictation_connecting.desc().resolve())
        assertEquals("正在语音输入", Res.string.thread_voice_dictation_listening.desc().resolve())
        assertEquals("正在整理…", Res.string.thread_voice_dictation_finishing.desc().resolve())
        assertEquals("松手结束", Res.string.thread_voice_dictation_release_to_stop.desc().resolve())
        assertEquals(
            "这次语音输入到上限了，说过的话都在，点麦克风继续。",
            Res.string.thread_voice_dictation_error_session_limit.desc().resolve(),
        )
        assertEquals(
            "语音输入现在有点忙，请稍后再试。",
            Res.string.thread_voice_dictation_error_busy.desc().resolve(),
        )
        assertEquals(
            "今天的语音输入额度已用完，08:00 恢复。",
            Res.string.thread_voice_dictation_error_quota_exceeded.format("08:00").resolve(),
        )
        assertEquals(
            "今天的语音输入还剩约 5 分钟，08:00 恢复。",
            Res.string.thread_voice_dictation_low_quota_other.format(5, "08:00").resolve(),
        )
        assertEquals(
            "今天的语音输入还剩不到 1 分钟，08:00 恢复。",
            Res.string.thread_voice_dictation_low_quota_under_minute.format("08:00").resolve(),
        )
        assertEquals(
            "网络异常，请稍后重试。",
            Res.string.thread_voice_dictation_error_network.desc().resolve(),
        )
        assertEquals(
            "没有收到声音，听写已停止。请检查麦克风是否静音，或换一个输入设备。",
            Res.string.thread_voice_dictation_error_mic_silent.desc().resolve(),
        )
        assertEquals(
            "本次听写还剩 60 秒",
            Res.string.thread_voice_dictation_duration_countdown_session_other.format(60).resolve(),
        )
        assertEquals(
            "今日听写额度还剩 10 秒",
            Res.string.thread_voice_dictation_duration_countdown_quota_other.format(10).resolve(),
        )
    }

    @Test
    fun networkFailureNoticeDistinguishesNetworkErrorsFromOtherFailuresAndRespectsFallbackUploading() =
        runRobolectricComposeUiTest {
            StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
            setContent {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxWidth()) {
                        ThreadVoiceDictationNotice(
                            error =
                                VoiceDictationV2Error.PermitRefused(
                                    VoiceDictationV2PermitFailure.Failed(code = "voice_dictation_network_error", statusCode = 0),
                                ),
                            quota = null,
                            showLowQuota = false,
                            onDismissError = {},
                            onDismissLowQuota = {},
                        )
                        ThreadVoiceDictationNotice(
                            error =
                                VoiceDictationV2Error.PermitRefused(
                                    VoiceDictationV2PermitFailure.Failed(code = "internal_error", statusCode = 500),
                                ),
                            quota = null,
                            showLowQuota = false,
                            onDismissError = {},
                            onDismissLowQuota = {},
                        )
                        ThreadVoiceDictationNotice(
                            error = VoiceDictationV2Error.ConnectionLost(reason = "socket closed", isNetworkFailure = true),
                            quota = null,
                            showLowQuota = false,
                            onDismissError = {},
                            onDismissLowQuota = {},
                        )
                        ThreadVoiceDictationNotice(
                            error = VoiceDictationV2Error.ConnectionLost(reason = "fallback_failed", isNetworkFailure = false),
                            quota = null,
                            showLowQuota = false,
                            onDismissError = {},
                            onDismissLowQuota = {},
                        )
                        ThreadVoiceDictationNotice(
                            error = null,
                            quota = null,
                            showLowQuota = false,
                            onDismissError = {},
                            onDismissLowQuota = {},
                            fallbackUploading = true,
                            fallbackRetry = VoiceDictationFallbackRetryState(expiresAtEpochMs = 1_800_000_000_000L, networkFailure = true),
                        )
                        ThreadVoiceDictationNotice(
                            error = null,
                            quota = null,
                            showLowQuota = false,
                            onDismissError = {},
                            onDismissLowQuota = {},
                            fallbackRetry = VoiceDictationFallbackRetryState(expiresAtEpochMs = 1_800_000_000_000L, networkFailure = true),
                        )
                        ThreadVoiceDictationNotice(
                            error = null,
                            quota = null,
                            showLowQuota = false,
                            onDismissError = {},
                            onDismissLowQuota = {},
                            fallbackRetry = VoiceDictationFallbackRetryState(expiresAtEpochMs = 1_800_000_000_000L, networkFailure = false),
                        )
                    }
                }
            }

            waitForIdle()
            // 3 network-failure notices: permit network error, WS ConnectionLost(isNetworkFailure=true), and fallback retry(networkFailure=true).
            onAllNodesWithText("网络异常，请稍后重试。").assertCountEquals(3)
            // Non-network permit 500 keeps original failed copy.
            onNodeWithText("语音输入未能启动，请重试。").assertIsDisplayed()
            // Non-network ConnectionLost (e.g. 504 fallback_failed) keeps connection_lost copy.
            onNodeWithText("语音识别连接已断开，已识别的文字已保留，可以重试。").assertIsDisplayed()
            // Uploading hides the retry/network error banner and shows transcribing state.
            onNodeWithText("正在转写录音…").assertIsDisplayed()
            // Non-network fallback retry keeps original fallback_failed copy.
            onNodeWithText("录音未能转写，已识别的文字已保留。").assertIsDisplayed()
        }

    @Test
    fun durationAnnouncementTrackerAnnouncesOnlyAtAppearanceAndTenSeconds() {
        val tracker = VoiceDictationDurationAnnouncementTracker()
        assertEquals(
            "60 seconds left in this recording",
            tracker.update(
                VoiceDictationDurationWarning(60, 600, VoiceDictationDurationCapReason.SessionLimit),
                "60 seconds left in this recording",
            ),
        )
        // Intermediate ticks stay silent (unchanged announcement string).
        assertEquals(
            "60 seconds left in this recording",
            tracker.update(
                VoiceDictationDurationWarning(59, 600, VoiceDictationDurationCapReason.SessionLimit),
                "59 seconds left in this recording",
            ),
        )
        assertEquals(
            "60 seconds left in this recording",
            tracker.update(
                VoiceDictationDurationWarning(11, 600, VoiceDictationDurationCapReason.SessionLimit),
                "11 seconds left in this recording",
            ),
        )
        // Announces once more at 10 s, then stays silent through 1 s.
        assertEquals(
            "10 seconds left in this recording",
            tracker.update(
                VoiceDictationDurationWarning(10, 600, VoiceDictationDurationCapReason.SessionLimit),
                "10 seconds left in this recording",
            ),
        )
        assertEquals(
            "10 seconds left in this recording",
            tracker.update(
                VoiceDictationDurationWarning(1, 600, VoiceDictationDurationCapReason.SessionLimit),
                "1 second left in this recording",
            ),
        )
        // Clearing resets tracker for next session.
        assertEquals("", tracker.update(null, null))
        assertEquals(
            "45 seconds of dictation left today",
            tracker.update(
                VoiceDictationDurationWarning(45, 45, VoiceDictationDurationCapReason.Quota),
                "45 seconds of dictation left today",
            ),
        )
    }

    @Test
    fun deadMicAndFinal60sDurationCountdownRenderWithExpectedPrecedenceAndDismissibility() =
        runRobolectricComposeUiTest {
            var currentError by mutableStateOf<VoiceDictationV2Error?>(null)
            var currentDurationWarning by mutableStateOf<VoiceDictationDurationWarning?>(
                VoiceDictationDurationWarning(
                    remainingSeconds = 60,
                    maxDurationSeconds = 600,
                    capReason = VoiceDictationDurationCapReason.SessionLimit,
                ),
            )
            var dismissClicks = 0

            setContent {
                RaftDesignSystemTheme {
                    ThreadVoiceDictationNotice(
                        error = currentError,
                        quota = VoiceDictationV2Quota(7_100, 7_200, 100, "2026-11-27T00:00:00Z"),
                        showLowQuota = true,
                        durationWarning = currentDurationWarning,
                        onDismissError = {
                            dismissClicks += 1
                            currentError = null
                        },
                        onDismissLowQuota = {},
                    )
                }
            }

            waitForIdle()
            // Countdown takes precedence over lowQuota, is non-dismissible (no close button), and shows polite milestone node.
            onNodeWithTag(ThreadVoiceDictationDurationWarningTestTag).assertIsDisplayed()
            onNodeWithText("60 seconds left in this recording").assertIsDisplayed()
            onNodeWithContentDescription("Dismiss dictation notice").assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationDurationAnnouncementTestTag, useUnmergedTree = true).assertExists()

            // Singular 1 second formatting + quota cap copy.
            runOnIdle {
                currentDurationWarning =
                    VoiceDictationDurationWarning(
                        remainingSeconds = 1,
                        maxDurationSeconds = 45,
                        capReason = VoiceDictationDurationCapReason.Quota,
                    )
            }
            waitForIdle()
            onNodeWithText("1 second of dictation left today").assertIsDisplayed()

            // Dead-mic error overrides countdown and renders dismissible Warning banner.
            runOnIdle {
                currentError = VoiceDictationV2Error.MicrophoneSilent
            }
            waitForIdle()
            assertEquals(RaftBannerStatus.Warning, voiceDictationErrorBannerStatus(VoiceDictationV2Error.MicrophoneSilent))
            onNodeWithTag(ThreadVoiceDictationErrorTestTag).assertIsDisplayed()
            onNodeWithTag(ThreadVoiceDictationDurationWarningTestTag).assertDoesNotExist()
            onNodeWithText("No sound from your microphone, so dictation stopped. Check that it isn't muted, or try another input device.")
                .assertIsDisplayed()
            onNodeWithContentDescription("Dismiss dictation notice").performClick()
            waitForIdle()
            assertEquals(1, dismissClicks)
            onNodeWithTag(ThreadVoiceDictationErrorTestTag).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationDurationWarningTestTag).assertIsDisplayed()
        }

    @Test
    fun composingUnderlineActivatesStrictlyOnUncommittedPartialAndClearsOnFinalCancelAndUserEdit() =
        runRobolectricComposeUiTest {
            val connections = listOf(FakeStreamConnection(), FakeStreamConnection())
            var connectIndex = 0
            val recorder = FakeRecorder()
            val changedTexts = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector =
                            object : VoiceDictationV2StreamConnector {
                                override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection =
                                    connections[connectIndex++]
                            },
                        scope = scope,
                        audioRecorderProvider = { recorder },
                    ).also { controllerRef = it }
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "en",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-composing"),
                            state =
                                ThreadComposerUiState(
                                    instanceId = "voice-composing-plain",
                                    seedText = "Ship",
                                    enabled = true,
                                ),
                            onEvent = { action, value, _, _ ->
                                if (action == "change" && value != null) {
                                    changedTexts += value
                                }
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            val hasComposingRange = SemanticsMatcher.keyIsDefined(VoiceDictationProvisionalRangeSemanticsKey)

            // Idle -> zero composing visual state.
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()

            // Start session 1 -> partial arrives: underline covers ONLY "today" (8..13), NOT "Ship", "it", or joining space.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            val conn1 = connections[0]
            conn1.emitFrame(VoiceDictationV2ServerFrame.Ready)
            conn1.emitFrame(VoiceDictationV2ServerFrame.Text(text = "it today", stableLen = 2, refined = false))
            waitForIdle()

            val controller = assertNotNull(controllerRef)
            assertEquals("Ship it today", changedTexts.lastOrNull())
            assertEquals(VoiceDictationTextRange(7, 13), controller.state.value.provisionalRange)
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(8, 13)))

            // Identical text finalized -> composing visual state clears immediately.
            conn1.emitFrame(VoiceDictationV2ServerFrame.Text(text = "it today", stableLen = 8, refined = false))
            waitForIdle()
            assertNull(controller.state.value.provisionalRange)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()

            // Utterance 2 partial -> underline covers ONLY utterance 2 ("please", 14..20), NOT utterance 1.
            conn1.emitFrame(VoiceDictationV2ServerFrame.Text(text = "it today please", stableLen = 8, refined = false))
            waitForIdle()
            assertEquals("Ship it today please", changedTexts.lastOrNull())
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(14, 20)))

            // Escape cancel (discardProvisional = true) -> strips uncommitted " please" and clears composing state.
            controller.cancel(discardProvisional = true)
            waitForIdle()
            assertEquals("Ship it today", changedTexts.lastOrNull())
            assertNull(controller.state.value.provisionalRange)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()

            // Session 2 -> partial arrives, then manual edit inside span detaches & clears composing state
            // while still appending newly spoken words (#triage:#1047); post-stop edit latches & ignores late frames.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            val conn2 = connections[1]
            conn2.emitFrame(VoiceDictationV2ServerFrame.Ready)
            conn2.emitFrame(VoiceDictationV2ServerFrame.Text(text = "now", stableLen = 0, refined = false))
            waitForIdle()
            assertEquals("Ship it today now", changedTexts.lastOrNull())
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(14, 17)))

            onNode(hasSetTextAction()).performTextReplacement("Ship it today later")
            waitForIdle()
            assertEquals("Ship it today later", changedTexts.lastOrNull())
            assertNull(controller.state.value.provisionalRange)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()

            // Newly spoken words after mid-recording edit append cleanly without overwriting "later".
            conn2.emitFrame(VoiceDictationV2ServerFrame.Text(text = "now please", stableLen = 4, refined = false))
            waitForIdle()
            assertEquals("Ship it today later please", changedTexts.lastOrNull())
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(20, 26)))

            // Post-stop manual edit latches and ignores subsequent late frames without restoring composing state.
            controller.stop()
            waitForIdle()
            onNode(hasSetTextAction()).performTextInput("!")
            waitForIdle()
            assertEquals("Ship it today later please!", changedTexts.lastOrNull())
            assertNull(controller.state.value.provisionalRange)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()

            conn2.emitFrame(VoiceDictationV2ServerFrame.Text(text = "now please overwritten", stableLen = 4, refined = false))
            waitForIdle()
            assertEquals("Ship it today later please!", changedTexts.lastOrNull())
            assertNull(controller.state.value.provisionalRange)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun composingUnderlineRetainsPostStopUntilRefinedOrEditedAndWorksInCjkAndSegmentedQuoteComposer() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                val quote =
                    PendingComposerQuote(
                        messageId = "22222222-2222-4222-8222-222222222222",
                        authorName = "Alice",
                        authorType = "user",
                        excerpt = "quoted line",
                        isPartial = true,
                        createdAt = "2026-11-26T08:00:00.000Z",
                    )
                ThreadComposerQuoteMetaCache.remember(quote)

                val cjkConn = FakeStreamConnection()
                val quoteConn = FakeStreamConnection()
                val quoteHost = ThreadQuoteReplyHost()
                val quoteChanges = mutableListOf<String>()
                var cjkControllerRef: VoiceDictationV2Controller? = null
                var quoteControllerRef: VoiceDictationV2Controller? = null

                setContent {
                    val scope = rememberCoroutineScope()
                    val cjkController = remember {
                        VoiceDictationV2Controller(
                            permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                            streamConnector = FakeStreamConnector(cjkConn),
                            scope = scope,
                            audioRecorderProvider = { FakeRecorder() },
                        ).also { cjkControllerRef = it }
                    }
                    val cjkHost = remember(cjkController) {
                        ThreadVoiceDictationHost(
                            flagEnabled = true,
                            viewerIsGuest = false,
                            recorderAvailable = true,
                            serverId = "srv-1",
                            channelId = "550e8400-e29b-41d4-a716-446655440000",
                            threadId = null,
                            languageHint = "zh",
                            controller = cjkController,
                        )
                    }
                    val quoteDictationController = remember {
                        VoiceDictationV2Controller(
                            permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                            streamConnector = FakeStreamConnector(quoteConn),
                            scope = scope,
                            audioRecorderProvider = { FakeRecorder() },
                        ).also { quoteControllerRef = it }
                    }
                    val quoteDictationHost = remember(quoteDictationController) {
                        ThreadVoiceDictationHost(
                            flagEnabled = true,
                            viewerIsGuest = false,
                            recorderAvailable = true,
                            serverId = "srv-1",
                            channelId = "550e8400-e29b-41d4-a716-446655440000",
                            threadId = null,
                            languageHint = "zh",
                            controller = quoteDictationController,
                        )
                    }
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            CompositionLocalProvider(LocalThreadVoiceDictationHost provides cjkHost) {
                                ThreadComposerContent(
                                    surface = ThreadComposerSurface(channelId = "chan-cjk"),
                                    state =
                                        ThreadComposerUiState(
                                            instanceId = "voice-composing-cjk",
                                            seedText = "已有内容",
                                            enabled = true,
                                        ),
                                    onEvent = { _, _, _, _ -> },
                                    contentPaddingTop = 0.dp,
                                    contentPaddingBottom = 0.dp,
                                    attachmentPreviewEnabled = false,
                                )
                            }
                            CompositionLocalProvider(
                                LocalThreadQuoteReplyHost provides quoteHost,
                                LocalThreadVoiceDictationHost provides quoteDictationHost,
                            ) {
                                ThreadComposerContent(
                                    surface = ThreadComposerSurface(channelId = "chan-quote"),
                                    state = ThreadComposerUiState(instanceId = "voice-composing-quote", enabled = true),
                                    onEvent = { action, value, _, _ ->
                                        if (action == "change" && value != null) {
                                            quoteChanges += value
                                        }
                                    },
                                    contentPaddingTop = 0.dp,
                                    contentPaddingBottom = 0.dp,
                                    attachmentPreviewEnabled = false,
                                )
                            }
                        }
                    }
                }

                val hasComposingRange = SemanticsMatcher.keyIsDefined(VoiceDictationProvisionalRangeSemanticsKey)
                onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()

                // 1) CJK partial -> composing underline covers strictly "正在说话" (4..8), REMAINS visible
                //    after Stop while phase is Idle and background refinement runs, updates on intermediate
                //    post-stop partial, and clears once refined settles.
                onAllNodesWithContentDescription("Voice dictation")[0].performClick()
                waitForIdle()
                cjkConn.emitFrame(VoiceDictationV2ServerFrame.Ready)
                cjkConn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在说话", stableLen = 0, refined = false))
                waitForIdle()

                onNode(hasComposingRange, useUnmergedTree = true)
                    .assertExists()
                    .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(4, 8)))

                onNodeWithContentDescription("Stop dictation").performClick()
                waitForIdle()
                assertEquals(VoiceDictationV2Phase.Idle, assertNotNull(cjkControllerRef).state.value.phase)
                assertTrue(assertNotNull(cjkControllerRef).state.value.hasBackgroundDrain)
                assertEquals(VoiceDictationTextRange(4, 8), assertNotNull(cjkControllerRef).state.value.provisionalRange)
                onNode(hasComposingRange, useUnmergedTree = true)
                    .assertExists()
                    .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(4, 8)))

                // Post-stop intermediate partial updates both draft text and retained composing underline.
                cjkConn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在说话呢", stableLen = 0, refined = false))
                waitForIdle()
                onNode(hasComposingRange, useUnmergedTree = true)
                    .assertExists()
                    .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(4, 9)))

                // Final refined snapshot settles (stableLen == text.length) and clears composing underline.
                cjkConn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在说话呢。", stableLen = 6, refined = true))
                cjkConn.emitFrame(VoiceDictationV2ServerFrame.Done)
                waitForIdle()
                assertNull(assertNotNull(cjkControllerRef).state.value.provisionalRange)
                onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()

                // 2) Segmented quote composer: insert quote chip, dictate into active block, verify composing state.
                quoteHost.requestInsertQuote(
                    ThreadComposerQuoteInsert(quote = quote, fallbackMarkdown = "> ${quote.excerpt}"),
                )
                waitForIdle()
                onAllNodesWithContentDescription("Voice dictation")[1].performClick()
                waitForIdle()
                quoteConn.emitFrame(VoiceDictationV2ServerFrame.Ready)
                quoteConn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "引用回复中", stableLen = 0, refined = false))
                waitForIdle()

                assertTrue(quoteChanges.lastOrNull()?.endsWith("引用回复中") == true)
                onNode(hasComposingRange, useUnmergedTree = true)
                    .assertExists()
                    .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(0, 5)))

                quoteConn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "引用回复完成。", stableLen = 7, refined = true))
                waitForIdle()
                assertNull(assertNotNull(quoteControllerRef).state.value.provisionalRange)
                onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
                assertTrue(quoteChanges.lastOrNull()?.endsWith("引用回复完成。") == true)
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    @Test
    fun pressingAndHoldingMicFromUnfocusedComposerAutoFocusesWithoutOpeningSoftKeyboard() =
        runRobolectricComposeUiTest {
            val conn = FakeStreamConnection()
            val keyboard = RecordingSoftwareKeyboardController()
            val coordinator = RaftFocusCoordinator()
            var hostComposeView: View? = null
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val view = LocalView.current
                SideEffect { hostComposeView = view }
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector = FakeStreamConnector(conn),
                        scope = scope,
                        audioRecorderProvider = { FakeRecorder() },
                    ).also { controllerRef = it }
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "zh",
                        controller = controller,
                    )
                }
                RaftTheme(appearance = RaftAppearance.Light) {
                    val portal = remember { ThreadComposerSuggestionPortalState() }
                    CompositionLocalProvider(
                        LocalSoftwareKeyboardController provides keyboard,
                        LocalThreadComposerSuggestionPortal provides portal,
                        LocalThreadVoiceDictationHost provides host,
                    ) {
                        RaftWindowFocusScope(coordinator = coordinator) {
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.size(1.dp).focusable())
                                RaftFocusRegionHost(RaftFocusRegion.Conversation) {
                                    val focusOnOpen =
                                        rememberComposerFocusOnOpen(
                                            policy = false,
                                            shown = true,
                                            yieldsToSideThread = false,
                                            opensOnMessage = true,
                                        )
                                    ThreadComposerContent(
                                        surface = ThreadComposerSurface(channelId = "chan-autofocus-plain"),
                                        state = ThreadComposerUiState(instanceId = "voice-autofocus-plain", enabled = true),
                                        onEvent = { _, _, _, _ -> },
                                        contentPaddingTop = 0.dp,
                                        contentPaddingBottom = 0.dp,
                                        attachmentPreviewEnabled = false,
                                        autofocusOnOpen = focusOnOpen,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            waitForIdle()
            val composeRoot = checkNotNull(hostComposeView)
            runOnIdle { dispatchWindowFocus(composeRoot, true) }
            waitForIdle()

            // Composer starts unfocused with no soft keyboard or input session.
            onNode(hasSetTextAction()).assertIsNotFocused()
            assertFalse(coordinator.anyComposerFocused)
            assertFalse(composeRoot.onCheckIsTextEditor())
            assertEquals(0, keyboard.shown)

            // Press and hold the Mic button: Option A holds ONLY v2 start until the 350 ms threshold elapses.
            onNodeWithTag(ThreadVoiceDictationButtonTestTag).performTouchInput { down(center) }
            mainClock.advanceTimeBy(120L)
            waitForIdle()
            assertFalse(conn.startSent, "v2 start must wait while hold gesture is unsettled")

            mainClock.advanceTimeBy(VOICE_DICTATION_HOLD_THRESHOLD_MS)
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertTrue(conn.startSent)
            assertEquals(VoiceDictationSessionMode.Hold, conn.lastStartMode)

            // Composer automatically gains focus (blinking caret active) while keeping the soft
            // keyboard closed so the held mic button never shifts upward under the user's thumb.
            onNode(hasSetTextAction()).assertIsFocused()
            assertTrue(coordinator.anyComposerFocused)
            assertEquals(0, keyboard.shown)
            assertFalse(composeRoot.onCheckIsTextEditor(), "touch press-and-hold must not open soft keyboard")
            assertNull(composeRoot.onCreateInputConnection(EditorInfo()))
            onNodeWithTag(ThreadVoiceDictationHoldPillTestTag, useUnmergedTree = true).assertIsDisplayed()

            // Streaming partial renders composing dotted underline while focused and held.
            val hasComposingRange = SemanticsMatcher.keyIsDefined(VoiceDictationProvisionalRangeSemanticsKey)
            conn.emitFrame(VoiceDictationV2ServerFrame.Ready)
            conn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在听", stableLen = 0, refined = false))
            waitForIdle()
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(0, 3)))

            // Releasing the hold returns mic to Idle immediately while RETAINING composing underline
            // during background refine, keeping composer focused and never popping IME.
            onNodeWithTag(ThreadVoiceDictationButtonTestTag).performTouchInput { up() }
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Idle, assertNotNull(controllerRef).state.value.phase)
            assertTrue(assertNotNull(controllerRef).state.value.hasBackgroundDrain)
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(0, 3)))
            onNode(hasSetTextAction()).assertIsFocused()
            assertEquals(0, keyboard.shown)

            // Settled refined snapshot clears the composing underline cleanly.
            conn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在听。", stableLen = 4, refined = true))
            conn.emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()
            assertNull(assertNotNull(controllerRef).state.value.provisionalRange)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun optionAShortTouchTapAndPressHoldSendExactStartModeFlushPreStartPcmAndClearPostStopUnderlineOnEdit() =
        runRobolectricComposeUiTest {
            val connections = listOf(FakeStreamConnection(), FakeStreamConnection())
            var connectIndex = 0
            val recorder = FakeRecorder()
            val changedTexts = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val scope = rememberCoroutineScope()
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector =
                            object : VoiceDictationV2StreamConnector {
                                override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection =
                                    connections[connectIndex++]
                            },
                        scope = scope,
                        audioRecorderProvider = { recorder },
                        stopPostRollMs = 0L,
                    ).also { controllerRef = it }
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "zh",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-option-a"),
                            state = ThreadComposerUiState(instanceId = "voice-option-a-ui", enabled = true),
                            onEvent = { action, value, _, _ ->
                                if (action == "change" && value != null) {
                                    changedTexts += value
                                }
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            val hasComposingRange = SemanticsMatcher.keyIsDefined(VoiceDictationProvisionalRangeSemanticsKey)

            // 1) Short touch press (< 350 ms): start frame holds until release, then settles to "tap"
            //    and stays locked in Listening.
            onNodeWithTag(ThreadVoiceDictationButtonTestTag).performTouchInput { down(center) }
            mainClock.advanceTimeBy(100L)
            waitForIdle()
            val tapConn = connections[0]
            assertFalse(tapConn.startSent, "start must wait until short tap releases")
            val tapOpeningPcm = byteArrayOf(11, 12, 13)
            recorder.emitChunk(tapOpeningPcm)

            onNodeWithTag(ThreadVoiceDictationButtonTestTag).performTouchInput { up() }
            waitForIdle()
            assertTrue(tapConn.startSent)
            assertEquals(VoiceDictationSessionMode.Tap, tapConn.lastStartMode)
            assertEquals(VoiceDictationV2Phase.Listening, assertNotNull(controllerRef).state.value.phase)

            tapConn.emitFrame(VoiceDictationV2ServerFrame.Ready)
            waitForIdle()
            assertEquals(1, tapConn.sentAudio.size)
            assertContentEquals(tapOpeningPcm, tapConn.sentAudio.single())
            tapConn.emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()

            // 2) Press-and-hold (>= 350 ms): captures opening PCM before start, sends "hold" at 350 ms,
            //    flushes buffered PCM on ready, keeps underline after release, and clears immediately on user edit.
            onNodeWithTag(ThreadVoiceDictationButtonTestTag).performTouchInput { down(center) }
            mainClock.advanceTimeBy(150L)
            waitForIdle()
            val holdConn = connections[1]
            assertFalse(holdConn.startSent)
            val holdOpeningPcm = byteArrayOf(21, 22, 23)
            recorder.emitChunk(holdOpeningPcm)

            mainClock.advanceTimeBy(VOICE_DICTATION_HOLD_THRESHOLD_MS)
            repeat(4) { mainClock.advanceTimeByFrame() }
            waitForIdle()
            assertTrue(holdConn.startSent)
            assertEquals(VoiceDictationSessionMode.Hold, holdConn.lastStartMode)

            holdConn.emitFrame(VoiceDictationV2ServerFrame.Ready)
            holdConn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "明天开会", stableLen = 0, refined = false))
            waitForIdle()
            assertEquals(1, holdConn.sentAudio.size)
            assertContentEquals(holdOpeningPcm, holdConn.sentAudio.single())
            assertEquals("明天开会", changedTexts.lastOrNull())

            onNodeWithTag(ThreadVoiceDictationButtonTestTag).performTouchInput { up() }
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Idle, assertNotNull(controllerRef).state.value.phase)
            onNode(hasComposingRange, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(0, 4)))

            // User edits text while background refine is pending -> underline clears immediately.
            onNode(hasSetTextAction()).performTextInput("！")
            waitForIdle()
            assertEquals("明天开会！", changedTexts.lastOrNull())
            assertNull(assertNotNull(controllerRef).state.value.provisionalRange)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            holdConn.emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()
        }

    @Test
    fun startingDictationFromUnfocusedSegmentedQuoteComposerAutoFocusesWithoutOpeningSoftKeyboard() =
        runRobolectricComposeUiTest {
            ThreadComposerQuoteMetaCache.clear()
            try {
                val quote =
                    PendingComposerQuote(
                        messageId = "33333333-3333-4333-8333-333333333333",
                        authorName = "Bob",
                        authorType = "user",
                        excerpt = "original message",
                        isPartial = true,
                        createdAt = "2026-11-26T08:00:00.000Z",
                    )
                ThreadComposerQuoteMetaCache.remember(quote)
                val segmentedSeed =
                    serializeComposerBlocks(
                        listOf(
                            ComposerBlock.Quote(id = "q-1", quote = quote),
                            ComposerBlock.Text(id = "t-1", text = "已有"),
                        ),
                    )

                // Unit-verify focusedTextBlockId tracking and selection-range preservation on requestFocusBlock.
                val unitQuoteController =
                    ThreadComposerQuoteController(
                        initialDraft = segmentedSeed,
                        resolveQuoteMeta = { _, _ -> quote },
                    )
                val unitBlockId = assertNotNull(unitQuoteController.activeTextBlockOrNull()).id
                assertNull(unitQuoteController.focusedTextBlockId)
                unitQuoteController.requestFocusBlock(
                    blockId = unitBlockId,
                    offset = 0,
                    raiseKeyboard = false,
                    selectionEnd = 2,
                )
                assertEquals(TextRange(0, 2), unitQuoteController.activeTextFieldState()?.selection)
                assertEquals(false, unitQuoteController.pendingFocusRequest?.raiseKeyboard)
                unitQuoteController.onTextBlockFocus(unitBlockId)
                assertEquals(unitBlockId, unitQuoteController.focusedTextBlockId)
                unitQuoteController.onTextBlockBlur(unitBlockId)
                assertNull(unitQuoteController.focusedTextBlockId)

                val conn = FakeStreamConnection()
                val keyboard = RecordingSoftwareKeyboardController()
                val coordinator = RaftFocusCoordinator()
                var hostComposeView: View? = null

                setContent {
                    val view = LocalView.current
                    SideEffect { hostComposeView = view }
                    val scope = rememberCoroutineScope()
                    val controller = remember {
                        VoiceDictationV2Controller(
                            permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                            streamConnector = FakeStreamConnector(conn),
                            scope = scope,
                            audioRecorderProvider = { FakeRecorder() },
                        )
                    }
                    val host = remember(controller) {
                        ThreadVoiceDictationHost(
                            flagEnabled = true,
                            viewerIsGuest = false,
                            recorderAvailable = true,
                            serverId = "srv-1",
                            channelId = "550e8400-e29b-41d4-a716-446655440000",
                            threadId = null,
                            languageHint = "zh",
                            controller = controller,
                        )
                    }
                    RaftTheme(appearance = RaftAppearance.Light) {
                        val portal = remember { ThreadComposerSuggestionPortalState() }
                        CompositionLocalProvider(
                            LocalSoftwareKeyboardController provides keyboard,
                            LocalThreadComposerSuggestionPortal provides portal,
                            LocalThreadVoiceDictationHost provides host,
                        ) {
                            RaftWindowFocusScope(coordinator = coordinator) {
                                Column(Modifier.fillMaxSize()) {
                                    Box(Modifier.size(1.dp).focusable())
                                    RaftFocusRegionHost(RaftFocusRegion.Conversation) {
                                        ThreadComposerContent(
                                            surface = ThreadComposerSurface(channelId = "chan-autofocus-quote"),
                                            state =
                                                ThreadComposerUiState(
                                                    instanceId = "voice-autofocus-quote",
                                                    seedText = segmentedSeed,
                                                    enabled = true,
                                                ),
                                            onEvent = { _, _, _, _ -> },
                                            contentPaddingTop = 0.dp,
                                            contentPaddingBottom = 0.dp,
                                            attachmentPreviewEnabled = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                waitForIdle()
                val composeRoot = checkNotNull(hostComposeView)
                runOnIdle { dispatchWindowFocus(composeRoot, true) }
                waitForIdle()

                onNode(hasSetTextAction()).assertIsNotFocused()
                assertEquals(0, keyboard.shown)
                assertFalse(composeRoot.onCheckIsTextEditor())

                // Starting dictation focuses the active segmented quote text block without raising IME.
                onNodeWithTag(ThreadVoiceDictationButtonTestTag).performClick()
                repeat(4) { mainClock.advanceTimeByFrame() }
                waitForIdle()

                onNode(hasSetTextAction()).assertIsFocused()
                assertEquals(0, keyboard.shown)
                assertFalse(composeRoot.onCheckIsTextEditor())

                val hasComposingRange = SemanticsMatcher.keyIsDefined(VoiceDictationProvisionalRangeSemanticsKey)
                conn.emitFrame(VoiceDictationV2ServerFrame.Ready)
                conn.emitFrame(VoiceDictationV2ServerFrame.Text(text = "补一句", stableLen = 0, refined = false))
                waitForIdle()
                onNode(hasComposingRange, useUnmergedTree = true)
                    .assertExists()
                    .assert(SemanticsMatcher.expectValue(VoiceDictationProvisionalRangeSemanticsKey, TextRange(2, 5)))
            } finally {
                ThreadComposerQuoteMetaCache.clear()
            }
        }

    @Test
    fun startingAndFinishingShareNeutralSpinnerRingWithDistinctAccessibilityAndReducedMotionStaticRing() =
        runRobolectricComposeUiTest {
            var currentState by mutableStateOf(VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle))
            var gestureOverride by mutableStateOf<VoiceDictationGestureMode?>(null)
            var reducedMotion by mutableStateOf(false)

            setContent {
                RaftDesignSystemTheme {
                    ThreadVoiceDictationButton(
                        state = currentState,
                        enabled = true,
                        onStart = {},
                        onStop = {},
                        gestureModeOverride = gestureOverride,
                        reducedMotionOverride = reducedMotion,
                    )
                }
            }

            // 1) Idle: neither spinner ring nor recording halo.
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assertIsEnabled()
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))

            // 2) Starting (Connecting): rotating neutral spinner ring, NO halo, NO hold pill even if held, "Starting microphone".
            runOnIdle {
                currentState = VoiceDictationV2State(phase = VoiceDictationV2Phase.Connecting, audioLevel = 0.8f)
                gestureOverride = VoiceDictationGestureMode.Holding
            }
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationSpinnerRingAnimatedSemanticsKey, true))
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationHoldPillTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Starting microphone…"))

            // Reduced motion freezes the starting spinner ring static (no rotation).
            runOnIdle { reducedMotion = true }
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationSpinnerRingAnimatedSemanticsKey, false))
            runOnIdle { reducedMotion = false }
            waitForIdle()

            // 3) Listening: active yellow fill + halo + hold pill appear ONLY once truly Listening; spinner ring gone.
            runOnIdle {
                currentState = VoiceDictationV2State(phase = VoiceDictationV2Phase.Listening, audioLevel = 0.5f)
            }
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationHoldPillTestTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()

            // 4) Finishing (Idle + background drain + active provisional range): same neutral spinner ring,
            //    NO halo, NO hold pill, button enabled, "Finishing dictation".
            runOnIdle {
                gestureOverride = null
                currentState =
                    VoiceDictationV2State(
                        phase = VoiceDictationV2Phase.Idle,
                        hasBackgroundDrain = true,
                        provisionalRange = VoiceDictationTextRange(0, 5),
                    )
            }
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationSpinnerRingAnimatedSemanticsKey, true))
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationHoldPillTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assertIsEnabled()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Finishing dictation…"))

            // Reduced motion freezes the finishing spinner ring static too.
            runOnIdle { reducedMotion = true }
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true)
                .assertExists()
                .assert(SemanticsMatcher.expectValue(VoiceDictationSpinnerRingAnimatedSemanticsKey, false))

            // 5) Returning to Idle clears spinner ring and stateDescription.
            runOnIdle {
                currentState = VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle)
            }
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        }

    @Test
    fun finishingRingWaitsForDoneAcrossRefineAndExitsImmediatelyOnEditSendAndRestart() =
        runRobolectricComposeUiTest {
            val connections = List(6) { FakeStreamConnection() }
            var connectIndex = 0
            val restartRecorderGate = CompletableDeferred<VoiceDictationAudioStartResult>()
            var recorderStartCalls = 0
            val recorder =
                object : RaftVoiceDictationAudioRecorder {
                    override suspend fun start(
                        onPcmChunk: (ByteArray) -> Unit,
                        onAudioLevel: (Float) -> Unit,
                    ): VoiceDictationAudioStartResult {
                        val call = ++recorderStartCalls
                        return if (call == 6) {
                            restartRecorderGate.await()
                        } else {
                            VoiceDictationAudioStartResult.Started
                        }
                    }

                    override suspend fun stop() = Unit
                }
            val changedTexts = mutableListOf<String>()
            val sentMessages = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val scope = rememberCoroutineScope()
                var commandNonce by remember { mutableStateOf(0) }
                var clearCommand by remember { mutableStateOf<ThreadComposerEditorCommand?>(null) }
                val controller = remember {
                    VoiceDictationV2Controller(
                        permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                        streamConnector =
                            object : VoiceDictationV2StreamConnector {
                                override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection =
                                    connections[connectIndex++]
                            },
                        scope = scope,
                        audioRecorderProvider = { recorder },
                        stopPostRollMs = 0L,
                    ).also { controllerRef = it }
                }
                val host = remember(controller) {
                    ThreadVoiceDictationHost(
                        flagEnabled = true,
                        viewerIsGuest = false,
                        recorderAvailable = true,
                        serverId = "srv-1",
                        channelId = "550e8400-e29b-41d4-a716-446655440000",
                        threadId = null,
                        languageHint = "zh",
                        controller = controller,
                    )
                }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-finishing-sync"),
                            state =
                                ThreadComposerUiState(
                                    instanceId = "voice-finishing-sync",
                                    enabled = true,
                                    editorCommand = clearCommand,
                                ),
                            onEvent = { action, value, _, _ ->
                                when (action) {
                                    "change" -> if (value != null) changedTexts += value
                                    "send" ->
                                        if (value != null) {
                                            sentMessages += value
                                            commandNonce += 1
                                            clearCommand =
                                                ThreadComposerEditorCommand(
                                                    id = commandNonce,
                                                    kind = ThreadComposerEditorCommandKind.Clear,
                                                    expectedText = value,
                                                )
                                        }
                                }
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            val hasComposingRange = SemanticsMatcher.keyIsDefined(VoiceDictationProvisionalRangeSemanticsKey)
            val controller = assertNotNull(controllerRef)

            // A) Final refined text arrives BEFORE `done`: composing underline clears immediately while
            //    finishing ring stays active across trailing utterances until `done` arrives (`slock#20444`).
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[0].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[0].emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在说话", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            assertTrue(controller.state.value.hasBackgroundDrain)
            assertTrue(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Finishing dictation…"))

            // Settled refined snapshot lands before `done`: underline clears immediately while finishing ring waits for `done`.
            connections[0].emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在说话。", stableLen = 5, refined = true))
            waitForIdle()
            assertTrue(controller.state.value.hasBackgroundDrain)
            assertTrue(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Finishing dictation…"))

            // Trailing sentence arrives during drain: underline returns on the new words, then clears on settle,
            // and `done` finally exits the finishing spinner ring.
            connections[0].emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在说话。补充一句", stableLen = 5, refined = false))
            waitForIdle()
            assertTrue(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()

            connections[0].emitFrame(VoiceDictationV2ServerFrame.Text(text = "正在说话。补充一句。", stableLen = 10, refined = true))
            waitForIdle()
            assertTrue(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()

            connections[0].emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()
            assertFalse(controller.state.value.hasBackgroundDrain)
            assertFalse(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()

            // B) Typing/editing during finishing stays completely unblocked and clears ring + underline together.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[1].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[1].emitFrame(VoiceDictationV2ServerFrame.Text(text = "第二句", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            onNode(hasComposingRange, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()

            onNode(hasSetTextAction()).performTextInput("手动补字")
            waitForIdle()
            assertFalse(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()
            connections[1].emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()

            // B2) Typing after an intermediate settled snapshot (underline already cleared, spinner ring still active)
            //     also clears the finishing spinner ring immediately.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[2].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[2].emitFrame(VoiceDictationV2ServerFrame.Text(text = "中间句", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            connections[2].emitFrame(VoiceDictationV2ServerFrame.Text(text = "中间句。", stableLen = 4, refined = true))
            waitForIdle()
            assertTrue(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()

            onNode(hasSetTextAction()).performTextInput("继续改")
            waitForIdle()
            assertFalse(controller.state.value.isFinishing)
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()
            connections[2].emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()

            // C) Send during finishing stays unblocked and clears ring + underline immediately.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[3].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[3].emitFrame(VoiceDictationV2ServerFrame.Text(text = "直接发", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            onNode(hasComposingRange, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()

            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(1, sentMessages.size)
            assertFalse(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()

            // D) Tapping mic during finishing immediately ends finishing, preserves existing text, drops
            //    late finalization, clears underline, and starts a new recording (#6346).
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[4].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[4].emitFrame(VoiceDictationV2ServerFrame.Text(text = "保留原文", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Stop dictation").performClick()
            waitForIdle()
            onNode(hasComposingRange, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Finishing dictation…"))

            // Tap mic while finishing -> immediately drops finishing & starts new session (held in Connecting).
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Connecting, controller.state.value.phase)
            assertFalse(controller.state.value.isFinishing)
            onNode(hasComposingRange, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationButtonTestTag)
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Starting microphone…"))

            // Late refined frame from the ended session is ignored and existing text is preserved.
            connections[4].emitFrame(VoiceDictationV2ServerFrame.Text(text = "被丢弃的迟到定稿", stableLen = 8, refined = true))
            waitForIdle()
            assertEquals("保留原文", changedTexts.lastOrNull())

            // New mic opens -> transitions cleanly to Listening with active halo and no spinner ring.
            restartRecorderGate.complete(VoiceDictationAudioStartResult.Started)
            waitForIdle()
            assertEquals(VoiceDictationV2Phase.Listening, controller.state.value.phase)
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertExists()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertDoesNotExist()
            controller.cancel()
            waitForIdle()
        }

    private fun dispatchWindowFocus(composeRoot: View, hasFocus: Boolean) {
        val viewRoot = checkNotNull(composeRoot.rootView.parent) { "composeRoot must be attached to a ViewRootImpl" }
        Shadow.extract<ShadowViewRootImpl>(viewRoot).callWindowFocusChanged(hasFocus)
    }

    private class RecordingSoftwareKeyboardController : SoftwareKeyboardController {
        var shown = 0
        var hidden = 0

        override fun show() {
            shown += 1
        }

        override fun hide() {
            hidden += 1
        }
    }

    @Test
    fun shortWaitSubmitFlushShowsFinishingSpinnerReceivesTailWordsAndRespectsCeilingAndCancels() =
        runRobolectricComposeUiTest {
            val recorder = FakeRecorder()
            val connections = List(5) { FakeStreamConnection() }
            var connectIndex = 0
            val streamConnector =
                object : VoiceDictationV2StreamConnector {
                    override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection =
                        connections[connectIndex++]
                }
            val sentMessages = mutableListOf<String>()
            var controllerRef: VoiceDictationV2Controller? = null

            setContent {
                val scope = rememberCoroutineScope()
                var commandNonce by remember { mutableStateOf(0) }
                var clearCommand by remember { mutableStateOf<ThreadComposerEditorCommand?>(null) }
                val controller =
                    remember {
                        VoiceDictationV2Controller(
                            permitApi = FakePermitApi { VoiceDictationV2PermitOutcome.Issued(samplePermit()) },
                            streamConnector = streamConnector,
                            scope = scope,
                            audioRecorderProvider = { recorder },
                        ).also { controllerRef = it }
                    }
                val host =
                    remember(controller) {
                        ThreadVoiceDictationHost(
                            flagEnabled = true,
                            viewerIsGuest = false,
                            recorderAvailable = true,
                            serverId = "srv-1",
                            channelId = "550e8400-e29b-41d4-a716-446655440000",
                            threadId = null,
                            languageHint = "en",
                            controller = controller,
                        )
                    }
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ThreadComposerContent(
                            surface = ThreadComposerSurface(channelId = "chan-submit-flush"),
                            state =
                                ThreadComposerUiState(
                                    instanceId = "voice-submit-flush",
                                    enabled = true,
                                    editorCommand = clearCommand,
                                ),
                            onEvent = { action, value, _, _ ->
                                if (action == "send" && value != null) {
                                    sentMessages += value
                                    commandNonce += 1
                                    clearCommand =
                                        ThreadComposerEditorCommand(
                                            id = commandNonce,
                                            kind = ThreadComposerEditorCommandKind.Clear,
                                            expectedText = value,
                                        )
                                }
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = 0.dp,
                            attachmentPreviewEnabled = false,
                        )
                    }
                }
            }

            val controller = assertNotNull(controllerRef)

            // 1. In-flight short-wait flush: Send shows "Finishing dictation…" spinner (disabled),
            //    mic exits Listening halo into neutral finishing spinner ring, tail words land,
            //    and Done releases Send immediately with the latest composer text.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[0].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[0].emitFrame(VoiceDictationV2ServerFrame.Text(text = "Please ship", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertExists()

            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertTrue(sentMessages.isEmpty(), "in-flight Send must wait for short flush")
            assertEquals(VoiceDictationV2Phase.Idle, controller.state.value.phase)
            assertTrue(controller.state.value.awaitingSubmitFinal)
            assertTrue(controller.state.value.isFinishing)
            assertTrue(connections[0].stopSent)
            assertTrue(recorder.stopCount >= 1)
            onNodeWithTag(ThreadVoiceDictationHaloTestTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ThreadVoiceDictationSpinnerRingTestTag, useUnmergedTree = true).assertExists()
            onNodeWithContentDescription("Finishing dictation…").assertExists().assertIsNotEnabled()
            onNodeWithContentDescription("Send").assertDoesNotExist()

            // Duplicate tap while pending is ignored; tail words + Done dispatch latest text once.
            onNodeWithContentDescription("Finishing dictation…").performClick()
            waitForIdle()
            connections[0].emitFrame(VoiceDictationV2ServerFrame.Text(text = "Please ship tonight", stableLen = 19, refined = true))
            connections[0].emitFrame(VoiceDictationV2ServerFrame.Done)
            waitForIdle()

            assertEquals(listOf("Please ship tonight"), sentMessages)
            assertFalse(controller.state.value.awaitingSubmitFinal)
            onNodeWithContentDescription("Finishing dictation…").assertDoesNotExist()
            onNodeWithContentDescription("Send").assertExists()

            // 2. Esc during short-wait cancels submit and preserves text safely in composer.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[1].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[1].emitFrame(VoiceDictationV2ServerFrame.Text(text = "Keep via esc", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertTrue(controller.state.value.awaitingSubmitFinal)

            onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
            assertFalse(controller.state.value.awaitingSubmitFinal)
            assertEquals(listOf("Please ship tonight"), sentMessages)
            onNodeWithText("Keep via esc").assertExists()

            // 3. Manual edit during short-wait cancels submit and preserves user edit.
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(listOf("Please ship tonight", "Keep via esc"), sentMessages)

            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[2].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[2].emitFrame(VoiceDictationV2ServerFrame.Text(text = "Edit me", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertTrue(controller.state.value.awaitingSubmitFinal)

            onNode(hasSetTextAction()).performTextInput(" now")
            waitForIdle()
            assertFalse(controller.state.value.awaitingSubmitFinal)
            assertEquals(2, sentMessages.size)
            onNodeWithText("Edit me now").assertExists()

            // 4. Tapping mic again during short-wait cancels submit without losing text and starts a new session.
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertEquals(3, sentMessages.size)

            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            connections[3].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[3].emitFrame(VoiceDictationV2ServerFrame.Text(text = "Mic retap", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertTrue(controller.state.value.awaitingSubmitFinal)

            onNodeWithContentDescription("Voice dictation").performClick()
            waitForIdle()
            assertFalse(controller.state.value.awaitingSubmitFinal)
            assertEquals(3, sentMessages.size)
            assertEquals(VoiceDictationV2Phase.Listening, controller.state.value.phase)
            onNodeWithText("Mic retap").assertExists()

            // 5. Hard 700 ms ceiling releases Send with currently visible text and zero error banner.
            connections[4].emitFrame(VoiceDictationV2ServerFrame.Ready)
            connections[4].emitFrame(VoiceDictationV2ServerFrame.Text(text = "more", stableLen = 0, refined = false))
            waitForIdle()
            onNodeWithContentDescription("Send").assertIsEnabled().performClick()
            waitForIdle()
            assertTrue(controller.state.value.awaitingSubmitFinal)

            mainClock.advanceTimeBy(VOICE_DICTATION_SUBMIT_FLUSH_MAX_WAIT_MS + 32L)
            waitForIdle()
            assertFalse(controller.state.value.awaitingSubmitFinal)
            assertNull(controller.state.value.error)
            onNodeWithTag(ThreadVoiceDictationErrorTestTag, useUnmergedTree = true).assertDoesNotExist()
            assertEquals(4, sentMessages.size)
            assertEquals("Mic retap more", sentMessages.last())
        }

    private fun samplePermit(): VoiceDictationV2Permit =
        VoiceDictationV2Permit(
            permit = "hv2.kid.body.sig",
            url = "wss://live.holt.botiverse.build/v1/stream",
            expiresAtIso = "2026-11-26T20:01:00Z",
            expiresAtEpochMs = 1_795_723_260_000L,
            maxDurationSeconds = 600,
            quota =
                VoiceDictationV2Quota(
                    usedSeconds = 60,
                    limitSeconds = 7_200,
                    remainingSeconds = 7_140,
                    resetsAtIso = "2026-11-27T00:00:00Z",
                    resetsAtEpochMs = 1_795_737_600_000L,
                ),
        )

    private class FakePermitApi(
        private val handler: suspend () -> VoiceDictationV2PermitOutcome,
    ) : VoiceDictationV2PermitApi {
        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome = handler()
    }

    private class FakeStreamConnector(
        private val connection: FakeStreamConnection,
    ) : VoiceDictationV2StreamConnector {
        override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection = connection
    }

    private class FakeStreamConnection : VoiceDictationV2StreamConnection {
        private val channel = Channel<VoiceDictationV2StreamEvent>(Channel.UNLIMITED)
        var startSent = false
        var lastStartMode: VoiceDictationSessionMode? = null
        val sentAudio = mutableListOf<ByteArray>()
        var stopSent = false
        var closed = false
        var closeReason: String? = null

        override val events: Flow<VoiceDictationV2StreamEvent> = channel.receiveAsFlow()

        override suspend fun sendStart(
            sampleRateHz: Int,
            mode: VoiceDictationSessionMode,
        ): Boolean {
            startSent = true
            lastStartMode = mode
            return true
        }

        override suspend fun sendAudio(pcm16LeMonoBytes: ByteArray): Boolean {
            sentAudio += pcm16LeMonoBytes.copyOf()
            return true
        }

        override suspend fun sendStop(): Boolean {
            stopSent = true
            return true
        }

        override suspend fun close(code: Int, reason: String) {
            closed = true
            closeReason = reason
            channel.close()
        }

        fun emitFrame(frame: VoiceDictationV2ServerFrame) {
            channel.trySend(VoiceDictationV2StreamEvent.Frame(frame))
        }
    }

    private class FakeRecorder(
        private val startResult: VoiceDictationAudioStartResult = VoiceDictationAudioStartResult.Started,
        private val startGate: CompletableDeferred<VoiceDictationAudioStartResult>? = null,
    ) : RaftVoiceDictationAudioRecorder {
        private var chunkCallback: ((ByteArray) -> Unit)? = null
        private var audioLevelCallback: ((Float) -> Unit)? = null
        var stopCount = 0

        override suspend fun start(
            onPcmChunk: (ByteArray) -> Unit,
            onAudioLevel: (Float) -> Unit,
        ): VoiceDictationAudioStartResult {
            val resolved = startGate?.await() ?: startResult
            if (resolved is VoiceDictationAudioStartResult.Started) {
                chunkCallback = onPcmChunk
                audioLevelCallback = onAudioLevel
            }
            return resolved
        }

        override suspend fun stop() {
            stopCount += 1
            chunkCallback = null
            audioLevelCallback = null
        }

        fun emitChunk(bytes: ByteArray) {
            chunkCallback?.invoke(bytes)
        }

        fun emitAudioLevel(level: Float) {
            audioLevelCallback?.invoke(level)
        }
    }
}
