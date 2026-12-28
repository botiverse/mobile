package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlin.math.roundToInt
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.compat.ui.keyboardHeightChange
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE
import build.raft.app.data.RAFT_APP_LOGIN_MMKV_NAMESPACE
import build.raft.app.data.RAFT_AUTH_SESSION_MMKV_NAMESPACE
import build.raft.app.data.RAFT_DEVICE_STATE_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PENDING_OUTBOX_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.nav.LocalRaftStackPageInMotion
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadImeFrameRecompositionProbe
import build.raft.app.thread.LocalThreadMessagesListCompositionObserver
import build.raft.app.thread.LocalThreadReverseLayout
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadImeFrameRecompositionProbe
import build.raft.app.thread.ThreadLatestJumpOutcome
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadMessagesList
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.raftThreadComposerLiveKeyboardPadding
import build.raft.app.thread.threadComposerBottomPadding
import build.raft.app.thread.toThreadTimelineRenderConfig
import build.raft.app.thread.toThreadTimelineSlice
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression guards for `#proj-mobile:#460` PR 2 (eliminating per-frame Thread IME recompositions
 * and reversed-list parked-bottom layout churn):
 * 1. `Modifier.keyboardHeightChange` observes `snapshotFlow` inside `LaunchedEffect` with zero
 *    host recompositions across IME frames, ignores frames while covered, resets to `0f` when an
 *    active page becomes covered, and catches up when a covered page becomes active.
 * 2. A reversed `ThreadMessagesList` parked at the rendered bottom receiving live
 *    `composerKeyboardInsetDpState` frames alongside layout-phase viewport height shrinks does not
 *    recompose its host scope and emits zero `thread_composer_layout_decision` logs or pixel probe
 *    calls.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class ThreadImeAnimationRecompositionUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-ime-animation-recomposition"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        PagerManager.register(livePager)
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        build.raft.app.image.raftInstallImageLoader()
        listOf(
            RAFT_AUTH_SESSION_MMKV_NAMESPACE,
            RaftLocalPreferenceStore.KuiklyNamespace,
            RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE,
            RAFT_PENDING_OUTBOX_MMKV_NAMESPACE,
            RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE,
            RAFT_DEVICE_STATE_MMKV_NAMESPACE,
            RAFT_APP_LOGIN_MMKV_NAMESPACE,
            SharedApiEnvironmentStore.Namespace,
        ).forEach { namespace ->
            val store = InMemoryRaftKeyValueStore()
            RaftSharedKeyValueStoreProvider.installAppScopeFactory(namespace) { store }
        }
    }

    @AfterTest
    fun tearDown() {
        PagerManager.unregister(livePager)
        StringDesc.localeType = previousLocale
        RaftSharedStoreRegistry.clearForTests()
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
    }

    @Test
    fun keyboardHeightChangeTracksActiveFramesWithoutHostRecompositionAndHandlesActiveTransitions() =
        runRobolectricComposeUiTest {
            val hostIme = RaftHostImeInsets()
            var pageActive by mutableStateOf(true)
            var activeHostCompositions = 0
            var coveredHostCompositions = 0
            val activeReportedHeights = mutableListOf<Float>()
            val coveredReportedHeights = mutableListOf<Float>()

            setContent {
                CompositionLocalProvider(LocalRaftHostImeInsets provides hostIme) {
                    Column(Modifier.fillMaxWidth().height(600.dp)) {
                        CompositionLocalProvider(
                            LocalRaftPageActive provides pageActive,
                            LocalRaftStackPageInMotion provides false,
                        ) {
                            SideEffect { activeHostCompositions += 1 }
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(40.dp)
                                        .keyboardHeightChange { activeReportedHeights += it.height },
                            )
                        }
                        CompositionLocalProvider(
                            LocalRaftPageActive provides false,
                            LocalRaftStackPageInMotion provides false,
                        ) {
                            SideEffect { coveredHostCompositions += 1 }
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(40.dp)
                                        .keyboardHeightChange { coveredReportedHeights += it.height },
                            )
                        }
                    }
                }
            }
            waitForIdle()

            val initialActiveCompositions = activeHostCompositions
            val initialCoveredCompositions = coveredHostCompositions

            // Multi-frame open + close keyboard animation: zero host recompositions, zero covered callbacks.
            val framesPx = listOf(60, 140, 240, 320, 180, 0)
            for (imePx in framesPx) {
                runOnIdle { hostIme.imeBottomPx = imePx }
                waitForIdle()
            }
            assertTrue(activeReportedHeights.size >= framesPx.size, "Expected active keyboardHeightChange per frame")
            assertTrue(activeReportedHeights.any { it > 0f })
            assertEquals(0f, activeReportedHeights.last())
            assertEquals(initialActiveCompositions, activeHostCompositions)
            assertEquals(initialCoveredCompositions, coveredHostCompositions)
            assertTrue(coveredReportedHeights.isEmpty(), "Covered page must emit zero callbacks, got=$coveredReportedHeights")

            // Transition active -> covered while keyboard is open: resets to 0f.
            runOnIdle { hostIme.imeBottomPx = 320 }
            waitForIdle()
            assertTrue(activeReportedHeights.last() > 0f)
            runOnIdle { pageActive = false }
            waitForIdle()
            assertEquals(0f, activeReportedHeights.last())

            // Transition covered -> active while keyboard is still open: catches up immediately.
            runOnIdle { pageActive = true }
            waitForIdle()
            assertTrue(activeReportedHeights.last() > 0f)
        }

    @Test
    fun reversedThreadMessagesListSkipsHostRecompositionAndDecisionSpamAcrossImeFrames() =
        runRobolectricComposeUiTest {
            val keyboardInsetDpState = mutableStateOf(0f)
            val logs = CopyOnWriteArrayList<String>()
            val probe = ThreadImeFrameRecompositionProbe()
            var pixelProbeCalls = 0
            var hostCompositions = 0
            var internalListContentCompositions = 0
            val payload =
                RaftThreadScreenPayload(
                    instanceId = "thread-ime-recomp",
                    sourceThreadId = "channel-1",
                    streamChannelId = "channel-1",
                    title = "#perf-thread",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    messages =
                        (1..12).map { index ->
                            RaftThreadMessageItem(
                                id = "m$index",
                                authorId = "u1",
                                authorName = "Reef",
                                seq = index.toLong(),
                                timestampLabel = "2026-07-30T02:00:${(index % 60).toString().padStart(2, '0')}Z",
                                body = "Message body $index with multi-word content for reversed IME layout stability.",
                            )
                        },
                    canLoadMoreBefore = false,
                    canLoadMoreAfter = false,
                    canSend = true,
                )

            setContent {
                val renderConfig = remember(payload) { payload.toThreadTimelineRenderConfig() }
                val timelineSlice = remember(payload) { payload.toThreadTimelineSlice() }
                val liveViewportShrinkModifier =
                    remember(keyboardInsetDpState) {
                        Modifier.layout { measurable, constraints ->
                            val bottomPx = keyboardInsetDpState.value.dp.roundToPx().coerceAtLeast(0)
                            val placeable = measurable.measure(constraints.offset(vertical = -bottomPx))
                            layout(
                                constraints.constrainWidth(placeable.width),
                                constraints.constrainHeight(placeable.height + bottomPx),
                            ) {
                                placeable.placeRelative(0, 0)
                            }
                        }
                    }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadReverseLayout provides true,
                    LocalThreadMessagesListCompositionObserver provides { internalListContentCompositions += 1 },
                    LocalThreadImeFrameRecompositionProbe provides probe,
                ) {
                    RaftDesignSystemTheme {
                        SideEffect { hostCompositions += 1 }
                        Box(Modifier.fillMaxSize().then(liveViewportShrinkModifier)) {
                            ThreadMessagesList(
                                threadInstanceKey = "thread-ime-recomp",
                                routeActive = true,
                                hostForeground = true,
                                renderConfig = renderConfig,
                                messageBodyTextStyle = TextStyle.Default,
                                timelineSlice = timelineSlice,
                                replyMetadataByParentId = emptyMap(),
                                activeReplyDraftParentMessageIds = emptySet(),
                                composerKeyboardInsetDp = 0f,
                                composerKeyboardInsetDpState = keyboardInsetDpState,
                                linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()),
                                highlightedMentions = emptySet(),
                                onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                onOpenMember = {},
                                onMentionAuthor = {},
                                onOpenMarkdownTag = { _, _ -> },
                                onOpenMarkdownUrl = {},
                                diagnosticsLogger = { line -> logs += line },
                                onComposerPixelProbe = { _, _, _, _, _ ->
                                    pixelProbeCalls += 1
                                    null
                                },
                            )
                        }
                    }
                }
            }
            waitForIdle()
            mainClock.advanceTimeBy(1_500)
            waitForIdle()

            val compositionsBeforeIme = hostCompositions
            val internalListCompositionsBeforeIme = internalListContentCompositions
            assertTrue(internalListCompositionsBeforeIme > 0, "Expected ThreadMessagesListContent to compose before IME")
            probe.reset()
            logs.clear()

            // Drive 20 keyboard open + close inset frames while parked at the rendered bottom
            // (simultaneously shrinking/expanding the list viewport in the layout phase).
            val insetFrames = (1..10).map { it * 32f } + (9 downTo 0).map { it * 32f }
            for (insetDp in insetFrames) {
                runOnIdle { keyboardInsetDpState.value = insetDp }
                waitForIdle()
            }

            assertEquals(compositionsBeforeIme, hostCompositions, "Host scope must not recompose across keyboard inset frames")
            assertEquals(
                internalListCompositionsBeforeIme,
                internalListContentCompositions,
                "ThreadMessagesListContent itself must not recompose internally across keyboard viewport shrinks",
            )
            assertEquals(
                0,
                probe.composerInsetEffectRecompositions["thread-ime-recomp"] ?: 0,
                "ThreadComposerInsetBottomAnchorEffect must not recompose or churn LaunchedEffect across IME frames",
            )
            assertEquals(0, pixelProbeCalls, "Reversed parked-bottom IME animation must not invoke pixel probe")
            val decisionLogs = logs.filter { it.startsWith("thread_composer_layout_decision") }
            assertTrue(
                decisionLogs.isEmpty(),
                "Reversed parked-bottom IME animation must emit 0 layout decision logs, got ${decisionLogs.size}",
            )
        }

    @Test
    fun composerLiveKeyboardPaddingSkipsComposerSubtreeRemeasureAcross54ImeFrames() =
        runRobolectricComposeUiTest {
            val hostIme = RaftHostImeInsets()
            var draftHeightDp by mutableStateOf(64.dp)
            var composerChildMeasureCount = 0
            var composerChildMeasuredHeightPx = 0
            var composerBottomPx = -1
            var rootHeightPx = -1
            var densityPxPerDp = 2f

            setContent {
                densityPxPerDp = LocalDensity.current.density
                CompositionLocalProvider(LocalRaftHostImeInsets provides hostIme) {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { rootHeightPx = it.size.height },
                    ) {
                        Box(Modifier.weight(1f).fillMaxWidth())
                        Box(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .raftThreadComposerLiveKeyboardPadding(
                                        bottomSafeArea = 0.dp,
                                        keyboardInsetExcludesBottomSafeArea = true,
                                    ),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .layout { measurable, constraints ->
                                            composerChildMeasureCount += 1
                                            val placeable = measurable.measure(constraints)
                                            composerChildMeasuredHeightPx = placeable.height
                                            layout(placeable.width, placeable.height) {
                                                placeable.place(0, 0)
                                            }
                                        }
                                        .height(draftHeightDp)
                                        .onGloballyPositioned {
                                            composerBottomPx = (it.positionInRoot().y + it.size.height).roundToInt()
                                        },
                            )
                        }
                    }
                }
            }
            waitForIdle()

            fun expectedBottomPx(keyboardPx: Int): Int {
                val paddingPx =
                    (threadComposerBottomPadding(
                        keyboardInsetDp = keyboardPx / densityPxPerDp,
                        bottomSafeArea = 0.dp,
                        keyboardInsetExcludesBottomSafeArea = true,
                    ).value * densityPxPerDp).roundToInt()
                return rootHeightPx - paddingPx
            }

            val initialMeasureCount = composerChildMeasureCount
            assertTrue(initialMeasureCount > 0, "Expected initial composer measure")
            assertEquals(expectedBottomPx(0), composerBottomPx, "Composer resting position before IME")

            // Drive 54 frames: 27 opening (0 -> 600px) + 27 closing (600px -> 0).
            val peakKeyboardPx = 600
            val rising = (1..27).map { step -> (peakKeyboardPx * step) / 27 }
            val falling = (26 downTo 0).map { step -> (peakKeyboardPx * step) / 27 }
            var peakMeasuredBottomPx = -1
            for (imePx in rising + falling) {
                runOnIdle { hostIme.imeBottomPx = imePx }
                Snapshot.sendApplyNotifications()
                mainClock.advanceTimeByFrame()
                waitForIdle()
                if (imePx == peakKeyboardPx) {
                    peakMeasuredBottomPx = composerBottomPx
                }
            }

            assertEquals(
                expectedBottomPx(peakKeyboardPx),
                peakMeasuredBottomPx,
                "Composer must follow the live keyboard height at peak without re-measuring its subtree",
            )
            assertEquals(
                expectedBottomPx(0),
                composerBottomPx,
                "Composer must return to its resting bottom position after closing",
            )
            assertEquals(
                initialMeasureCount,
                composerChildMeasureCount,
                "Composer subtree must incur 0 redundant re-measures across 54 IME frames",
            )

            // Edge case: while keyboard is open, growing the draft past `wanted.maxHeight` must
            // trigger reclamping instead of leaking stale looser constraints.
            runOnIdle { hostIme.imeBottomPx = peakKeyboardPx }
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            waitForIdle()

            runOnIdle { draftHeightDp = 900.dp }
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            val maxAllowedWithKeyboardPx = rootHeightPx - (rootHeightPx - expectedBottomPx(peakKeyboardPx))
            assertTrue(
                composerChildMeasuredHeightPx <= maxAllowedWithKeyboardPx,
                "Tall draft ($composerChildMeasuredHeightPx px) must clamp within slot above keyboard ($maxAllowedWithKeyboardPx px)",
            )

            // Closing the keyboard after clamping must let the capped composer expand back to full slot height.
            runOnIdle { hostIme.imeBottomPx = 0 }
            Snapshot.sendApplyNotifications()
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertTrue(
                composerChildMeasuredHeightPx > maxAllowedWithKeyboardPx,
                "Previously capped composer must expand once the keyboard closes (got=$composerChildMeasuredHeightPx, capped=$maxAllowedWithKeyboardPx)",
            )
        }
}
