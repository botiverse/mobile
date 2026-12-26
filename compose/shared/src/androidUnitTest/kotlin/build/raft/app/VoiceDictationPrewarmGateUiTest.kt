@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftFeatureFlagsApi
import build.raft.app.data.SettingsFeedbackType
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.StoredAuthServer
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.VOICE_DICTATION_USED_STORAGE_KEY
import build.raft.app.data.VOICE_DICTATION_V1_FEATURE_FLAG_KEY
import build.raft.app.data.VoiceDictationSessionMode
import build.raft.app.data.VoiceDictationSessionSummary
import build.raft.app.data.VoiceDictationStopReason
import build.raft.app.data.VoiceDictationUsageMarkerRepository
import build.raft.app.data.VoiceDictationV2Permit
import build.raft.app.data.VoiceDictationV2PermitApi
import build.raft.app.data.VoiceDictationV2PermitOutcome
import build.raft.app.data.VoiceDictationV2Quota
import build.raft.app.data.VoiceDictationV2ServerFrame
import build.raft.app.data.VoiceDictationV2StreamConnection
import build.raft.app.data.VoiceDictationV2StreamConnector
import build.raft.app.data.VoiceDictationV2StreamEvent
import build.raft.app.data.buildVoiceDictationReusableScopeKey
import build.raft.app.data.stringDescLocaleType
import build.raft.app.format.RaftFormat
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.settings.SettingsHandsFeedbackComposer
import build.raft.app.settings.SettingsHandsFeedbackForm
import build.raft.app.settings.settingsFeedbackImageMaxBytes
import build.raft.app.settings.settingsHandsFeedbackCopy
import build.raft.app.thread.LocalThreadVoiceDictationHost
import build.raft.app.thread.ThreadVoiceDictationButtonTestTag
import build.raft.app.thread.ThreadVoiceDictationHost
import build.raft.app.thread.rememberComposerVoiceDictationHost
import build.raft.dictation.core.DICTATION_DEFAULT_SAMPLE_RATE_HZ
import build.raft.dictation.core.DICTATION_REUSABLE_WARM_MAX_AGE_MS
import build.raft.dictation.core.DictationAudioSource
import build.raft.dictation.core.DictationAudioStartResult
import build.raft.dictation.core.DictationReusablePool
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI tests verifying `#wg-live:#69` / `botiverse/slock#18599` parity:
 * passive reusable-permit prewarm on composer mount is narrowed to devices with
 * prior voice dictation usage, while first-time mic taps immediately mark usage and warm the
 * reusable permit + WebSocket in parallel with mic permission/start.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class VoiceDictationPrewarmGateUiTest {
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
    fun neverDictatedUserSkipsReusablePrewarmOnPassiveComposerOpen() =
        runRobolectricComposeUiTest {
            val serverId = "srv-prewarm-unused"
            val kvStore = ThreadSafeTestPreferenceStore()
            val usageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val permitApi = RecordingPermitApi()
            val streamConnector = RecordingStreamConnector()
            val audioSource = FakeAudioSource(preAuthorized = true)
            val session = sampleSession(serverId = serverId)

            setContent {
                HostShell {
                    val host =
                        rememberComposerVoiceDictationHost(
                            serverFeatureFlags = flags,
                            permitApi = permitApi,
                            active = true,
                            currentSession = session,
                            serverId = serverId,
                            prefetchIfUnresolved = true,
                            streamConnector = streamConnector,
                            audioSourceProvider = { audioSource },
                            usageMarker = usageMarker,
                        )
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ComposerSurface(instanceId = "prewarm-unused")
                    }
                }
            }

            waitUntil(timeoutMillis = 5_000L) {
                onAllNodesWithTag(ThreadVoiceDictationButtonTestTag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            onNodeWithContentDescription("Voice dictation").assertIsDisplayed().assertIsEnabled()
            waitForIdle()
            mainClock.advanceTimeBy(250L)
            waitForIdle()

            assertEquals(0, permitApi.reusableCalls.get(), "never-dictated mount must mint 0 reusable permits")
            assertEquals(0, permitApi.singleUseCalls.get(), "never-dictated mount must mint 0 single-use permits")
            assertEquals(0, streamConnector.connections.size, "never-dictated mount must open 0 warm WebSockets")
            assertFalse(usageMarker.hasUsedCached())
            assertNull(kvStore.getString(VOICE_DICTATION_USED_STORAGE_KEY))
        }

    @Test
    fun returningUserPrewarmsReusablePermitAndWarmStreamOnPassiveComposerOpen() =
        runRobolectricComposeUiTest {
            val serverId = "srv-prewarm-returning"
            val kvStore = ThreadSafeTestPreferenceStore(mapOf(VOICE_DICTATION_USED_STORAGE_KEY to "1"))
            val usageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val permitApi = RecordingPermitApi()
            val streamConnector = RecordingStreamConnector()
            val audioSource = FakeAudioSource(preAuthorized = true)
            val session = sampleSession(serverId = serverId)

            setContent {
                HostShell {
                    val host =
                        rememberComposerVoiceDictationHost(
                            serverFeatureFlags = flags,
                            permitApi = permitApi,
                            active = true,
                            currentSession = session,
                            serverId = serverId,
                            prefetchIfUnresolved = true,
                            streamConnector = streamConnector,
                            audioSourceProvider = { audioSource },
                            usageMarker = usageMarker,
                        )
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ComposerSurface(instanceId = "prewarm-returning")
                    }
                }
            }

            waitUntil(timeoutMillis = 5_000L) { streamConnector.connections.size == 1 }
            waitForIdle()

            assertEquals(1, permitApi.reusableCalls.get(), "returning user mount must mint 1 reusable permit")
            assertEquals(0, permitApi.singleUseCalls.get())
            assertEquals(1, streamConnector.connections.size, "returning user mount must open 1 warm WebSocket")
            assertTrue(usageMarker.hasUsedCached())
        }

    @Test
    fun firstTimeMicTapMarksUsagePrewarmsInParallelWithPermissionAndEnablesSubsequentPassivePrewarm() =
        runRobolectricComposeUiTest {
            val serverId = "srv-prewarm-first-tap"
            val kvStore = ThreadSafeTestPreferenceStore()
            val firstUsageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val permitApi = RecordingPermitApi()
            val streamConnector = RecordingStreamConnector()
            val permissionGate = CompletableDeferred<DictationAudioStartResult>()
            val gatedAudioSource = FakeAudioSource(preAuthorized = false, permissionGate = permissionGate)
            val session = sampleSession(serverId = serverId)

            var mountStage by mutableStateOf(1)
            val secondUsageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })

            setContent {
                HostShell {
                    if (mountStage == 1) {
                        val host =
                            rememberComposerVoiceDictationHost(
                                serverFeatureFlags = flags,
                                permitApi = permitApi,
                                active = true,
                                currentSession = session,
                                serverId = serverId,
                                prefetchIfUnresolved = true,
                                streamConnector = streamConnector,
                                audioSourceProvider = { gatedAudioSource },
                                usageMarker = firstUsageMarker,
                            )
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                            ComposerSurface(instanceId = "prewarm-first-mount")
                        }
                    } else {
                        val host =
                            rememberComposerVoiceDictationHost(
                                serverFeatureFlags = flags,
                                permitApi = permitApi,
                                active = true,
                                currentSession = session,
                                serverId = serverId,
                                prefetchIfUnresolved = true,
                                streamConnector = streamConnector,
                                audioSourceProvider = { FakeAudioSource(preAuthorized = true) },
                                usageMarker = secondUsageMarker,
                            )
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                            ComposerSurface(instanceId = "prewarm-second-mount")
                        }
                    }
                }
            }

            waitUntil(timeoutMillis = 5_000L) {
                onAllNodesWithTag(ThreadVoiceDictationButtonTestTag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            waitForIdle()
            mainClock.advanceTimeBy(200L)
            waitForIdle()

            // Before first tap: 0 permits, 0 warm sockets.
            assertEquals(0, permitApi.reusableCalls.get())
            assertEquals(0, streamConnector.connections.size)
            assertFalse(firstUsageMarker.hasUsedCached())

            // First-time mic tap while OS mic permission dialog is pending:
            // marks usage immediately and warms reusable permit + WS in parallel.
            onNodeWithContentDescription("Voice dictation").performClick()
            waitUntil(timeoutMillis = 5_000L) {
                permitApi.reusableCalls.get() == 1 &&
                    streamConnector.connections.size == 1 &&
                    kvStore.getString(VOICE_DICTATION_USED_STORAGE_KEY) == "1"
            }
            assertTrue(firstUsageMarker.hasUsedCached())
            assertEquals(0, permitApi.singleUseCalls.get())
            assertFalse(streamConnector.connections[0].startSent, "warm socket waits until permission grant")

            // Permission granted -> active session consumes the warm socket without extra permit
            // and schedules a standby warm refill (connections[1], idle).
            permissionGate.complete(DictationAudioStartResult.Started)
            waitUntil(timeoutMillis = 5_000L) {
                streamConnector.connections[0].startSent && streamConnector.connections.size == 2
            }
            assertEquals(1, permitApi.reusableCalls.get(), "must not mint a duplicate permit after permission grant")
            assertTrue(streamConnector.connections[0].startSent, "must reuse warm socket opened during permission prompt")
            assertFalse(streamConnector.connections[1].startSent, "standby refill socket stays idle")

            // Remount a fresh composer with a fresh repository backed by the same local KV store
            // (simulating next screen open / cold restart): passive prewarm now runs automatically.
            runOnIdle { mountStage = 2 }
            waitUntil(timeoutMillis = 5_000L) {
                permitApi.reusableCalls.get() == 2 && streamConnector.connections.size == 3
            }
            assertFalse(streamConnector.connections[2].startSent, "passive prewarm socket stays idle until mic tap")
            assertTrue(secondUsageMarker.hasUsedCached())
        }

    @Test
    fun hoverOrFocusInteractionPrewarmsWithoutPersistingUsageMarker() =
        runRobolectricComposeUiTest {
            val serverId = "srv-prewarm-hover"
            val kvStore = ThreadSafeTestPreferenceStore()
            val usageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val permitApi = RecordingPermitApi()
            val streamConnector = RecordingStreamConnector()
            val audioSource = FakeAudioSource(preAuthorized = true)
            val session = sampleSession(serverId = serverId)
            var capturedHost: ThreadVoiceDictationHost? = null

            setContent {
                HostShell {
                    val host =
                        rememberComposerVoiceDictationHost(
                            serverFeatureFlags = flags,
                            permitApi = permitApi,
                            active = true,
                            currentSession = session,
                            serverId = serverId,
                            prefetchIfUnresolved = true,
                            streamConnector = streamConnector,
                            audioSourceProvider = { audioSource },
                            usageMarker = usageMarker,
                        )
                    capturedHost = host
                    CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                        ComposerSurface(instanceId = "prewarm-hover")
                    }
                }
            }

            waitUntil(timeoutMillis = 5_000L) {
                onAllNodesWithTag(ThreadVoiceDictationButtonTestTag, useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            waitForIdle()
            assertEquals(0, permitApi.reusableCalls.get())
            assertEquals(0, streamConnector.connections.size)

            // Simulates mouse hover or keyboard focus on the enabled mic button.
            runOnIdle { assertNotNull(capturedHost).onMicPrewarmInteraction() }
            waitUntil(timeoutMillis = 5_000L) {
                permitApi.reusableCalls.get() == 1 && streamConnector.connections.size == 1
            }

            // Hover/focus prewarm must NOT persist prior-usage marker until dictation is initiated.
            assertFalse(usageMarker.hasUsedCached())
            assertNull(kvStore.getString(VOICE_DICTATION_USED_STORAGE_KEY))
        }

    @Test
    fun neverUsedDeviceSkipsPrewarmOnComposerFocusAndForegroundReturn() =
        runRobolectricComposeUiTest {
            val serverId = "srv-prewarm-never-focus-fg"
            val kvStore = ThreadSafeTestPreferenceStore()
            val usageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val permitApi = RecordingPermitApi()
            val streamConnector = RecordingStreamConnector()
            val audioSource = FakeAudioSource(preAuthorized = true)
            val session = sampleSession(serverId = serverId)
            val foregroundFlow = MutableStateFlow(true)
            val poolScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val reusablePool = DictationReusablePool(scope = poolScope)
            var focusManager: FocusManager? = null

            try {
                setContent {
                    HostShell {
                        focusManager = LocalFocusManager.current
                        val host =
                            rememberComposerVoiceDictationHost(
                                serverFeatureFlags = flags,
                                permitApi = permitApi,
                                active = true,
                                currentSession = session,
                                serverId = serverId,
                                prefetchIfUnresolved = true,
                                streamConnector = streamConnector,
                                audioSourceProvider = { audioSource },
                                usageMarker = usageMarker,
                                reusablePool = reusablePool,
                                appForegroundFlow = foregroundFlow,
                            )
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                            ComposerSurface(instanceId = "prewarm-never-focus-fg")
                        }
                    }
                }

                waitUntil(timeoutMillis = 5_000L) {
                    onAllNodesWithTag(ThreadVoiceDictationButtonTestTag, useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                waitForIdle()

                // Focusing the composer input on a never-used device must mint 0 permits and open 0 sockets.
                onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
                waitForIdle()
                onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
                mainClock.advanceTimeBy(250L)
                waitForIdle()

                assertEquals(0, permitApi.reusableCalls.get(), "never-used focus must mint 0 reusable permits")
                assertEquals(0, permitApi.singleUseCalls.get(), "never-used focus must mint 0 single-use permits")
                assertEquals(0, streamConnector.connections.size, "never-used focus must open 0 warm sockets")

                // Blur and focus again: still 0 permits and 0 sockets.
                runOnIdle { assertNotNull(focusManager).clearFocus(force = true) }
                waitForIdle()
                onNode(hasSetTextAction(), useUnmergedTree = true).assertIsNotFocused()
                onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
                waitForIdle()
                mainClock.advanceTimeBy(250L)
                waitForIdle()

                // App background -> foreground return on a never-used device: still 0 permits and 0 sockets.
                foregroundFlow.value = false
                waitForIdle()
                foregroundFlow.value = true
                waitForIdle()
                mainClock.advanceTimeBy(250L)
                waitForIdle()

                assertEquals(0, permitApi.reusableCalls.get(), "never-used foreground return must mint 0 reusable permits")
                assertEquals(0, permitApi.singleUseCalls.get(), "never-used foreground return must mint 0 single-use permits")
                assertEquals(0, streamConnector.connections.size, "never-used foreground return must open 0 warm sockets")
                assertFalse(usageMarker.hasUsedCached())
                assertNull(kvStore.getString(VOICE_DICTATION_USED_STORAGE_KEY))
            } finally {
                reusablePool.clearAll("test_cleanup")
                poolScope.cancel()
            }
        }

    @Test
    fun previouslyUsedDeviceFocusPrewarmsDedupesWhenReadyRePrewarmsAfter50sExpiryAndHasNoRenewalLoop() =
        runRobolectricComposeUiTest {
            val serverId = "srv-prewarm-focus-expiry"
            val kvStore = ThreadSafeTestPreferenceStore(mapOf(VOICE_DICTATION_USED_STORAGE_KEY to "1"))
            val usageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val fakeNowMs = AtomicLong(Clock.System.now().toEpochMilliseconds())
            val permitApi = RecordingPermitApi(nowMsProvider = { fakeNowMs.get() })
            val streamConnector = RecordingStreamConnector()
            val audioSource = FakeAudioSource(preAuthorized = true)
            val session = sampleSession(serverId = serverId)
            val scopeKey = buildVoiceDictationReusableScopeKey(serverId, session.user.id)
            val foregroundFlow = MutableStateFlow(true)
            val poolScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val reusablePool = DictationReusablePool(clock = { fakeNowMs.get() }, scope = poolScope)
            var focusManager: FocusManager? = null

            try {
                setContent {
                    HostShell {
                        focusManager = LocalFocusManager.current
                        val host =
                            rememberComposerVoiceDictationHost(
                                serverFeatureFlags = flags,
                                permitApi = permitApi,
                                active = true,
                                currentSession = session,
                                serverId = serverId,
                                prefetchIfUnresolved = true,
                                streamConnector = streamConnector,
                                audioSourceProvider = { audioSource },
                                usageMarker = usageMarker,
                                reusablePool = reusablePool,
                                appForegroundFlow = foregroundFlow,
                            )
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                            ComposerSurface(instanceId = "prewarm-focus-expiry")
                        }
                    }
                }

                // Initial passive mount prewarms once for previously-used devices.
                waitUntil(timeoutMillis = 5_000L) {
                    streamConnector.connections.size == 1 && reusablePool.hasWarmStream(scopeKey)
                }
                assertEquals(1, permitApi.reusableCalls.get())
                assertFalse(streamConnector.connections[0].startSent, "warm WS must never send start before mic press")

                // Focusing composer while a valid warm stream is already ready must be deduped (0 new sockets).
                onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
                waitForIdle()
                onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
                mainClock.advanceTimeBy(250L)
                waitForIdle()
                assertEquals(1, permitApi.reusableCalls.get(), "focus with ready warm stream must not mint again")
                assertEquals(1, streamConnector.connections.size, "focus with ready warm stream must not open duplicate WS")

                // While focus stays held past 50 s idle expiry, NO renewal timer/loop may fire.
                fakeNowMs.addAndGet(DICTATION_REUSABLE_WARM_MAX_AGE_MS + 1L)
                assertFalse(reusablePool.hasWarmStream(scopeKey), "warm stream must expire after 50 s")
                mainClock.advanceTimeBy(5_000L)
                waitForIdle()
                onNode(hasSetTextAction(), useUnmergedTree = true).assertIsFocused()
                assertEquals(1, streamConnector.connections.size, "held focus must not run a renewal loop")
                assertEquals(1, permitApi.reusableCalls.get())

                // Blur and focus again after 50 s expiry: re-prewarms 1 fresh Raft-only WS reusing cached 1h permit.
                runOnIdle { assertNotNull(focusManager).clearFocus(force = true) }
                waitForIdle()
                onNode(hasSetTextAction(), useUnmergedTree = true).assertIsNotFocused()

                onNode(hasSetTextAction(), useUnmergedTree = true).performClick()
                waitUntil(timeoutMillis = 5_000L) {
                    streamConnector.connections.size == 2 && reusablePool.hasWarmStream(scopeKey)
                }
                waitForIdle()
                assertEquals(1, permitApi.reusableCalls.get(), "re-prewarm after 50 s reuses cached 1h permit")
                assertFalse(streamConnector.connections[1].startSent, "re-prewarmed WS must stay idle until mic press")
                waitUntil(timeoutMillis = 5_000L) { streamConnector.connections[0].closed }
            } finally {
                reusablePool.clearAll("test_cleanup")
                poolScope.cancel()
            }
        }

    @Test
    fun previouslyUsedDeviceBackgroundClosesWarmSocketAndForegroundReturnPrewarmsOnce() =
        runRobolectricComposeUiTest {
            val serverId = "srv-prewarm-fg-return"
            val kvStore = ThreadSafeTestPreferenceStore(mapOf(VOICE_DICTATION_USED_STORAGE_KEY to "1"))
            val usageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val permitApi = RecordingPermitApi()
            val streamConnector = RecordingStreamConnector()
            val audioSource = FakeAudioSource(preAuthorized = true)
            val session = sampleSession(serverId = serverId)
            val scopeKey = buildVoiceDictationReusableScopeKey(serverId, session.user.id)
            val foregroundFlow = MutableStateFlow(true)
            val poolScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val reusablePool = DictationReusablePool(scope = poolScope)

            try {
                setContent {
                    HostShell {
                        val host =
                            rememberComposerVoiceDictationHost(
                                serverFeatureFlags = flags,
                                permitApi = permitApi,
                                active = true,
                                currentSession = session,
                                serverId = serverId,
                                prefetchIfUnresolved = true,
                                streamConnector = streamConnector,
                                audioSourceProvider = { audioSource },
                                usageMarker = usageMarker,
                                reusablePool = reusablePool,
                                appForegroundFlow = foregroundFlow,
                            )
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                            ComposerSurface(instanceId = "prewarm-fg-return")
                        }
                    }
                }

                waitUntil(timeoutMillis = 5_000L) {
                    streamConnector.connections.size == 1 && reusablePool.hasWarmStream(scopeKey)
                }
                assertEquals(1, permitApi.reusableCalls.get())
                assertFalse(streamConnector.connections[0].startSent)

                // Moving to background closes idle warm sockets while preserving the cached 1h permit.
                foregroundFlow.value = false
                waitUntil(timeoutMillis = 5_000L) { streamConnector.connections[0].closed }
                assertFalse(reusablePool.hasWarmStream(scopeKey))
                assertTrue(reusablePool.hasCachedPermit(scopeKey))

                // Returning to foreground prewarms 1 fresh Raft-only WS using the cached 1h permit.
                foregroundFlow.value = true
                waitUntil(timeoutMillis = 5_000L) {
                    streamConnector.connections.size == 2 && reusablePool.hasWarmStream(scopeKey)
                }
                waitForIdle()
                assertEquals(1, permitApi.reusableCalls.get(), "foreground return reuses cached 1h permit")
                assertFalse(streamConnector.connections[1].startSent, "foreground warm WS must never start Soniox early")
            } finally {
                reusablePool.clearAll("test_cleanup")
                poolScope.cancel()
            }
        }

    @Test
    fun foregroundReturnSkipsPrewarmWhenHostInactiveUneditableOrRecording() =
        runRobolectricComposeUiTest {
            val serverId = "srv-prewarm-fg-skip"
            val kvStore = ThreadSafeTestPreferenceStore(mapOf(VOICE_DICTATION_USED_STORAGE_KEY to "1"))
            val usageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val permitApi = RecordingPermitApi()
            val streamConnector = RecordingStreamConnector()
            val audioSource = FakeAudioSource(preAuthorized = true)
            val session = sampleSession(serverId = serverId)
            val scopeKey = buildVoiceDictationReusableScopeKey(serverId, session.user.id)
            val foregroundFlow = MutableStateFlow(true)
            val poolScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val reusablePool = DictationReusablePool(scope = poolScope)
            var activeState by mutableStateOf(true)
            var editableState by mutableStateOf(true)
            var capturedHost: ThreadVoiceDictationHost? = null

            try {
                setContent {
                    HostShell {
                        val host =
                            rememberComposerVoiceDictationHost(
                                serverFeatureFlags = flags,
                                permitApi = permitApi,
                                active = activeState,
                                currentSession = session,
                                serverId = serverId,
                                surfaceEditable = editableState,
                                prefetchIfUnresolved = true,
                                streamConnector = streamConnector,
                                audioSourceProvider = { audioSource },
                                usageMarker = usageMarker,
                                reusablePool = reusablePool,
                                appForegroundFlow = foregroundFlow,
                            )
                        capturedHost = host
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                            ComposerSurface(instanceId = "prewarm-fg-skip")
                        }
                    }
                }

                waitUntil(timeoutMillis = 5_000L) {
                    streamConnector.connections.size == 1 && reusablePool.hasWarmStream(scopeKey)
                }

                // 1. Inactive composer host skips foreground-return prewarm.
                foregroundFlow.value = false
                waitUntil(timeoutMillis = 5_000L) { streamConnector.connections[0].closed }
                runOnIdle { activeState = false }
                waitForIdle()
                foregroundFlow.value = true
                waitForIdle()
                mainClock.advanceTimeBy(250L)
                waitForIdle()
                assertEquals(1, streamConnector.connections.size, "inactive host must skip foreground prewarm")

                // 2. Non-editable surface skips foreground-return prewarm.
                runOnIdle {
                    editableState = false
                    activeState = true
                }
                waitForIdle()
                foregroundFlow.value = false
                waitForIdle()
                foregroundFlow.value = true
                waitForIdle()
                mainClock.advanceTimeBy(250L)
                waitForIdle()
                assertEquals(1, streamConnector.connections.size, "non-editable surface must skip foreground prewarm")

                // 3. Backgrounding an active recording gracefully stops it (`app_background`, #wg-live:#95)
                // and closes the idle standby refill socket (connections[2]); returning to foreground then
                // prewarms one fresh standby warm socket for the next tap.
                runOnIdle { editableState = true }
                waitUntil(timeoutMillis = 5_000L) {
                    streamConnector.connections.size == 2 && reusablePool.hasWarmStream(scopeKey)
                }
                onNodeWithContentDescription("Voice dictation").performClick()
                waitUntil(timeoutMillis = 5_000L) {
                    assertNotNull(capturedHost).controller.state.value.isActive &&
                        streamConnector.connections[1].startSent &&
                        streamConnector.connections.size == 3
                }
                streamConnector.connections[1].pushFrame(VoiceDictationV2ServerFrame.Ready)
                foregroundFlow.value = false
                waitUntil(timeoutMillis = 5_000L) {
                    !assertNotNull(capturedHost).controller.state.value.isActive &&
                        streamConnector.connections[1].stopSent &&
                        streamConnector.connections[2].closed
                }
                streamConnector.connections[1].pushFrame(VoiceDictationV2ServerFrame.Done)

                foregroundFlow.value = true
                waitUntil(timeoutMillis = 5_000L) {
                    streamConnector.connections.size == 4 && reusablePool.hasWarmStream(scopeKey)
                }
                waitForIdle()
                assertFalse(streamConnector.connections[3].startSent)
            } finally {
                capturedHost?.controller?.cancel()
                reusablePool.clearAll("test_cleanup")
                poolScope.cancel()
            }
        }

    @Test
    fun backgroundingActiveDictationGracefullyStopsWithAppBackgroundPreservesTextAndEmitsTelemetry() =
        runRobolectricComposeUiTest {
            val serverId = "srv-bg-autostop"
            val kvStore = ThreadSafeTestPreferenceStore(mapOf(VOICE_DICTATION_USED_STORAGE_KEY to "1"))
            val usageMarker = VoiceDictationUsageMarkerRepository(storeProvider = { kvStore })
            val flags = SharedServerFeatureFlags(api = FakeFlagsApi(dictationEnabled = true))
            val permitApi = RecordingPermitApi()
            val streamConnector = RecordingStreamConnector()
            val audioSource = FakeAudioSource(preAuthorized = true)
            val session = sampleSession(serverId = serverId)
            val scopeKey = buildVoiceDictationReusableScopeKey(serverId, session.user.id)
            val foregroundFlow = MutableStateFlow(true)
            val poolScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val reusablePool = DictationReusablePool(scope = poolScope)
            val telemetry = CopyOnWriteArrayList<VoiceDictationSessionSummary>()
            var capturedHost: ThreadVoiceDictationHost? = null

            try {
                setContent {
                    HostShell {
                        val host =
                            rememberComposerVoiceDictationHost(
                                serverFeatureFlags = flags,
                                permitApi = permitApi,
                                active = true,
                                currentSession = session,
                                serverId = serverId,
                                prefetchIfUnresolved = true,
                                streamConnector = streamConnector,
                                audioSourceProvider = { audioSource },
                                onSessionTelemetry = { _, summary -> telemetry.add(summary) },
                                usageMarker = usageMarker,
                                reusablePool = reusablePool,
                                appForegroundFlow = foregroundFlow,
                            )
                        capturedHost = host
                        CompositionLocalProvider(LocalThreadVoiceDictationHost provides host) {
                            ComposerSurface(instanceId = "bg-autostop")
                        }
                    }
                }

                waitUntil(timeoutMillis = 5_000L) {
                    streamConnector.connections.size == 1 && reusablePool.hasWarmStream(scopeKey)
                }

                // Start tap dictation and stream partial transcript before app moves to background.
                onNodeWithContentDescription("Voice dictation").performClick()
                waitUntil(timeoutMillis = 5_000L) {
                    assertNotNull(capturedHost).controller.state.value.isActive &&
                        streamConnector.connections[0].startSent &&
                        streamConnector.connections.size == 2
                }
                streamConnector.connections[0].pushFrame(VoiceDictationV2ServerFrame.Ready)
                streamConnector.connections[0].pushFrame(
                    VoiceDictationV2ServerFrame.Text(
                        text = "draft saved before background",
                        stableLen = 29,
                        refined = false,
                    ),
                )
                waitUntil(timeoutMillis = 5_000L) {
                    assertNotNull(capturedHost).controller.state.value.lastUpdate?.composerText ==
                        "draft saved before background"
                }

                // Moving to background gracefully stops the active session and closes the standby warm socket.
                foregroundFlow.value = false
                waitUntil(timeoutMillis = 5_000L) {
                    !assertNotNull(capturedHost).controller.state.value.isActive &&
                        streamConnector.connections[0].stopSent &&
                        streamConnector.connections[1].closed &&
                        audioSource.stopCalls.get() >= 1
                }

                // Server finishes draining -> existing text stays intact and telemetry records app_background.
                streamConnector.connections[0].pushFrame(
                    VoiceDictationV2ServerFrame.Text(
                        text = "Draft saved before background.",
                        stableLen = 30,
                        refined = true,
                    ),
                )
                streamConnector.connections[0].pushFrame(VoiceDictationV2ServerFrame.Done)
                waitUntil(timeoutMillis = 5_000L) { telemetry.size == 1 }

                assertEquals(VoiceDictationStopReason.AppBackground, telemetry.single().stoppedBy)
                assertNull(telemetry.single().errorCode)
                assertEquals(
                    "Draft saved before background.",
                    assertNotNull(capturedHost).controller.state.value.lastUpdate?.composerText,
                )
            } finally {
                capturedHost?.controller?.cancel()
                reusablePool.clearAll("test_cleanup")
                poolScope.cancel()
            }
        }

    @Composable
    private fun HostShell(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme { content() }
        }
    }

    @Composable
    private fun ComposerSurface(instanceId: String) {
        val copy = settingsHandsFeedbackCopy(RaftFormat.byteLimit(settingsFeedbackImageMaxBytes()))
        val editorOwner = remember(instanceId) { ThreadComposerEditorOwner(seedText = "", seedAsTask = false) }
        SettingsHandsFeedbackForm(
            copy = copy,
            type = SettingsFeedbackType.Idea,
            onTypeChange = {},
            enabled = true,
            notice = null,
            onRetry = {},
            onCopyResult = {},
            bottomContentPadding = 16.dp,
        ) {
            SettingsHandsFeedbackComposer(
                instanceId = instanceId,
                editorOwner = editorOwner,
                placeholder = copy.placeholder,
                enabled = true,
                submitting = false,
                attachmentActionsEnabled = true,
                attachments = emptyList(),
                composerSendKeyEnabled = false,
                onEvent = { _, _, _ -> },
            )
        }
    }

    private fun sampleSession(serverId: String): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-prewarm-1", email = "user@example.com"),
            accessToken = "access-token",
            refreshToken = "refresh-token",
            selectedServerId = serverId,
            servers = listOf(StoredAuthServer(id = serverId, name = "Test Server", role = "member")),
        )

    private fun sampleReusablePermit(nowMs: Long = Clock.System.now().toEpochMilliseconds()): VoiceDictationV2Permit {
        return VoiceDictationV2Permit(
            permit = "hv2.kid.reusable_prewarm_body.sig",
            url = "wss://live.holt.botiverse.build/v1/stream",
            expiresAtIso = "2099-01-01T00:00:00Z",
            expiresAtEpochMs = nowMs + 3_600_000L,
            maxDurationSeconds = 600,
            quota =
                VoiceDictationV2Quota(
                    usedSeconds = 0,
                    limitSeconds = 7_200,
                    remainingSeconds = 7_200,
                    resetsAtIso = "2099-01-02T00:00:00Z",
                    resetsAtEpochMs = nowMs + 86_400_000L,
                ),
            reusable = true,
            ttlMs = 3_600_000L,
        )
    }

    private class FakeFlagsApi(
        private val dictationEnabled: Boolean,
    ) : RaftFeatureFlagsApi {
        override suspend fun evaluate(serverId: ServerId, keys: List<String>): HomeNetworkResponse =
            HomeNetworkResponse(
                code = 200,
                bodyText =
                    """{"evaluations":[""" +
                        """{"key":"$VOICE_DICTATION_V1_FEATURE_FLAG_KEY","enabled":$dictationEnabled,"reason":"rule"}""" +
                        """]}""",
            )
    }

    private class ThreadSafeTestPreferenceStore(
        initial: Map<String, String> = emptyMap(),
    ) : SharedPreferenceStore {
        private val values = LinkedHashMap(initial)

        @Synchronized
        override fun getString(key: String): String? = values[key]

        @Synchronized
        override fun putString(key: String, value: String?) {
            if (value == null) {
                values.remove(key)
            } else {
                values[key] = value
            }
        }
    }

    private inner class RecordingPermitApi(
        private val nowMsProvider: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    ) : VoiceDictationV2PermitApi {
        val singleUseCalls = AtomicInteger(0)
        val reusableCalls = AtomicInteger(0)

        override suspend fun requestPermit(
            serverId: String,
            language: String?,
            channelId: String?,
        ): VoiceDictationV2PermitOutcome {
            singleUseCalls.incrementAndGet()
            return VoiceDictationV2PermitOutcome.Issued(
                sampleReusablePermit(nowMs = nowMsProvider()).copy(reusable = false, ttlMs = null),
            )
        }

        override suspend fun requestReusablePermit(serverId: String): VoiceDictationV2PermitOutcome {
            reusableCalls.incrementAndGet()
            return VoiceDictationV2PermitOutcome.Issued(sampleReusablePermit(nowMs = nowMsProvider()))
        }
    }

    private class RecordingStreamConnector : VoiceDictationV2StreamConnector {
        val connections = CopyOnWriteArrayList<FakeStreamConnection>()

        override suspend fun connect(url: String, permit: String): VoiceDictationV2StreamConnection =
            FakeStreamConnection().also { connections.add(it) }
    }

    private class FakeStreamConnection : VoiceDictationV2StreamConnection {
        private val channel = Channel<VoiceDictationV2StreamEvent>(Channel.UNLIMITED)

        @Volatile
        var startSent: Boolean = false

        @Volatile
        var stopSent: Boolean = false

        @Volatile
        var closed: Boolean = false

        override val events: Flow<VoiceDictationV2StreamEvent> = channel.receiveAsFlow()

        fun pushFrame(frame: VoiceDictationV2ServerFrame) {
            channel.trySend(VoiceDictationV2StreamEvent.Frame(frame))
        }

        override suspend fun sendStart(
            sampleRateHz: Int,
            mode: VoiceDictationSessionMode,
        ): Boolean {
            startSent = true
            return true
        }

        override suspend fun sendRawStart(frameJson: String): Boolean {
            startSent = true
            return true
        }

        override suspend fun sendAudio(pcm16LeMonoBytes: ByteArray): Boolean = true

        override suspend fun sendStop(): Boolean {
            stopSent = true
            return true
        }

        override suspend fun close(code: Int, reason: String) {
            closed = true
            channel.close()
        }
    }

    private class FakeAudioSource(
        private val preAuthorized: Boolean,
        private val permissionGate: CompletableDeferred<DictationAudioStartResult>? = null,
    ) : DictationAudioSource {
        val stopCalls = AtomicInteger(0)

        override val sampleRateHz: Int = DICTATION_DEFAULT_SAMPLE_RATE_HZ

        override fun hasPermission(): Boolean = preAuthorized

        override suspend fun start(onChunk: (pcm16: ByteArray, level: Float?) -> Unit): DictationAudioStartResult =
            permissionGate?.await() ?: DictationAudioStartResult.Started

        override suspend fun stop() {
            stopCalls.incrementAndGet()
        }
    }
}
