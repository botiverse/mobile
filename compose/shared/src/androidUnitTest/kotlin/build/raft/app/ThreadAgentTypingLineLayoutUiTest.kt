package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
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
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadAgentStatusChips
import build.raft.app.thread.LocalThreadAgentTyping
import build.raft.app.thread.LocalThreadReverseLayout
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadAgentStatusRowHeight
import build.raft.app.thread.ThreadAgentTypingLineHeight
import build.raft.app.thread.ThreadAgentTypingUi
import build.raft.app.thread.ThreadComposerDock
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadLatestJumpOutcome
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadMessagesList
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.ThreadTypingAgent
import build.raft.app.thread.key
import build.raft.app.thread.threadBottomSpacerAndAnchorTrailingHeight
import build.raft.app.thread.toThreadTimelineRenderConfig
import build.raft.app.thread.toThreadTimelineSlice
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
 * The line above the composer ("Niko is typing…", "1 agent working here") floats over the list's
 * end, and the end makes room for it only while it shows (web AgentTypingLine and
 * AgentTypingListEnd, #proj-mobile:#271): while nobody types or works, the list ends as on the web,
 * with nothing reserved under the newest message.
 *
 * Composes the production [ThreadMessagesList] bottom-up, the way
 * [ThreadMessageMenuSurvivesPayloadUpdateUiTest] does, and shows and hides the line as the typing
 * store would. Each change is checked in the very frame that lays it out, so no frame shows the
 * line over the newest message or a reader's rows out of place, and again once every effect ran:
 * - a reader at the newest message stays at the bottom: the newest message rises by the line's
 *   slot, clear of the line, and comes back down when the line goes. Both ways the app parks there:
 *   following the latest message, and opened on that message (Inbox, Activity: an anchored
 *   viewport, where the line once covered the newest message's last line, Android 1.27.0,
 *   #proj-mobile #227);
 * - a reader scrolled up into the history keeps their place: the first message on screen, its
 *   offset and every other message on screen stay where they are.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h700dp")
class ThreadAgentTypingLineLayoutUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-agent-typing-line-layout"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        PagerManager.register(livePager)
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        // As ThreadBackToBottomJumpUiTest: the list reads the shared stores.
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

    private class Harness(payload: RaftThreadScreenPayload) {
        var payload by mutableStateOf(payload)

        /** What `rememberThreadAgentTyping` gives the page: null until somebody types or works here. */
        var typing by mutableStateOf<ThreadAgentTypingUi?>(null)

        /** agent_status_chips_v0 for this server. */
        var chips by mutableStateOf(false)

        /** Whether to mount a real ThreadComposerDock + floating mention card beneath the list. */
        var mountComposerDock by mutableStateOf(false)

        /** Whether the floating external mention card is currently shown above the composer. */
        var showMentionCard by mutableStateOf(false)

        val floatStack = ThreadComposerFloatStack()
        val log = java.util.concurrent.CopyOnWriteArrayList<String>()
    }

    private fun ComposeUiTest.host(harness: Harness) {
        setContent {
            val portal = remember { ThreadComposerSuggestionPortalState() }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(livePager),
                // As production: the thread list is always bottom-up (ThreadPage threadReverseLayoutEnabled).
                LocalThreadReverseLayout provides true,
                LocalThreadAgentTyping provides harness.typing,
                LocalThreadAgentStatusChips provides harness.chips,
                LocalThreadComposerFloatStack provides harness.floatStack,
                LocalThreadComposerSuggestionPortal provides portal,
            ) {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            val payload = harness.payload
                            ThreadMessagesList(
                                threadInstanceKey = payload.instanceId,
                                routeActive = true,
                                hostForeground = true,
                                renderConfig = payload.toThreadTimelineRenderConfig(),
                                messageBodyTextStyle = TextStyle.Default,
                                timelineSlice = payload.toThreadTimelineSlice(),
                                replyMetadataByParentId = emptyMap(),
                                activeReplyDraftParentMessageIds = emptySet(),
                                composerKeyboardInsetDp = 0f,
                                linkedTasksProjection = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()),
                                highlightedMentions = emptySet(),
                                onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                onOpenMember = {},
                                onMentionAuthor = {},
                                onOpenMarkdownTag = { _, _ -> },
                                onOpenMarkdownUrl = {},
                                diagnosticsLogger = { line -> harness.log += line },
                            )
                        }
                        if (harness.mountComposerDock) {
                            ThreadComposerDock {
                                ThreadComposerContent(
                                    payload =
                                        RaftThreadComposerPayload(
                                            instanceId = "float-clearance",
                                            placeholder = "Message #general",
                                            pendingMentionActions =
                                                if (harness.showMentionCard) listOf(voltaNotInChannel) else emptyList(),
                                        ),
                                    onEvent = { _, _, _, _ -> },
                                    contentPaddingTop = 0.dp,
                                    contentPaddingBottom = 0.dp,
                                    attachmentPreviewEnabled = false,
                                )
                            }
                        }
                    }
                    if (harness.mountComposerDock) {
                        ThreadComposerSuggestionPortalHost(portal)
                    }
                }
            }
        }
        settle()
    }

    /** Lets every effect run: the viewport's commands, the reading anchor, the bottom anchors. */
    private fun ComposeUiTest.settle() {
        mainClock.autoAdvance = true
        waitForIdle()
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
    }

    /** Applies [change] and lets exactly one frame lay it out: what the reader sees first. */
    private fun ComposeUiTest.oneFrame(change: () -> Unit) {
        mainClock.autoAdvance = false
        runOnIdle(change)
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeByFrame()
        waitForIdle()
    }

    /** The newest message's text on screen (its row's node where the row merges its text), or null. */
    private fun ComposeUiTest.newestMessage(): Rect? =
        onAllNodesWithText(NewestBody, substring = true).fetchSemanticsNodes()
            .map { it.boundsInRoot }
            .filter { it.height > 0f }
            .maxByOrNull { it.bottom }

    /** The line's box: its live region fills it and is named by the typing sentence. */
    private fun ComposeUiTest.line(): Rect? =
        onAllNodes(hasContentDescription(TypingSentence)).fetchSemanticsNodes().map { it.boundsInRoot }.maxByOrNull { it.height }

    /** The status chip row box (`agent-status-row`). */
    private fun ComposeUiTest.chipRow(): Rect? =
        onAllNodes(hasTestTag("agent-status-row")).fetchSemanticsNodes().map { it.boundsInRoot }.maxByOrNull { it.height }

    /** The floating external mention card box. */
    private fun ComposeUiTest.mentionCard(): Rect? =
        onAllNodes(hasTestTag(ThreadComposerFloatingMentionCardTestTag)).fetchSemanticsNodes().map { it.boundsInRoot }.maxByOrNull { it.height }

    /** Every earlier message on screen, by its body, and where it is. */
    private fun ComposeUiTest.messagesOnScreen(): Map<String, Rect> =
        onAllNodesWithText(EarlierBody, substring = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0f }
            .associate { node ->
                val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                (texts.firstOrNull { EarlierBody in it } ?: texts.joinToString("|")) to node.boundsInRoot
            }

    private fun ComposeUiTest.state(harness: Harness): String =
        "page=${onRoot().fetchSemanticsNode().boundsInRoot} line=${line()} newest=${newestMessage()} " +
            "log=${harness.log.filter { "anchor" in it || "typing_line_end" in it || "viewport_intent" in it }.takeLast(8)}"

    private fun Rect.sameAs(other: Rect): Boolean =
        kotlin.math.abs(top - other.top) <= 0.5f && kotlin.math.abs(bottom - other.bottom) <= 0.5f

    /** How far the list's end grows while a line of [lineHeight] shows: the line's slot, in pixels. */
    private fun ComposeUiTest.slotPx(lineHeight: Dp = ThreadAgentTypingLineHeight): Float {
        val shown = with(density) { threadBottomSpacerAndAnchorTrailingHeight(typingLineShown = true, lineHeight = lineHeight).roundToPx() }
        val idle = with(density) { threadBottomSpacerAndAnchorTrailingHeight(typingLineShown = false).roundToPx() }
        return (shown - idle).toFloat()
    }

    /**
     * The newest message's row ends where the list's end starts, which is the list's own end and
     * the room above the line (the shown end minus the line): its text ends at least that far
     * above the line.
     */
    private fun ComposeUiTest.clearOfTheLine(newest: Rect, line: Rect, lineHeight: Dp = ThreadAgentTypingLineHeight): Boolean =
        line.top - newest.bottom >=
            (threadBottomSpacerAndAnchorTrailingHeight(typingLineShown = true, lineHeight = lineHeight) - lineHeight).value *
            density.density - 0.5f

    private fun ComposeUiTest.assertTheReaderAtTheNewestMessageStaysAtTheBottom(focusNewest: Boolean) {
        val harness = Harness(threadPayload(focusedMessageId = NewestId.takeIf { focusNewest }))
        host(harness)
        val opened = newestMessage() ?: error("the page did not open at the newest message: ${state(harness)}")
        assertTrue(line() == null, "the line shows before anybody types: ${state(harness)}")
        val risen = opened.translate(0f, -slotPx())

        // Somebody starts typing, as the typing store reports it. In the frame the line shows, the
        // list's end has grown by the line's slot and the newest message has risen with it.
        oneFrame { harness.typing = nikoTyping() }
        val lineBox = line() ?: error("the line did not show: ${state(harness)}")
        val withLine = newestMessage() ?: error("the newest message left the screen when the line showed: ${state(harness)}")
        // The report: the newest message's last line under the line.
        assertTrue(clearOfTheLine(withLine, lineBox), "the line covers the newest message: ${state(harness)}")
        assertTrue(withLine.sameAs(risen), "the newest message did not rise by the line's slot: was $opened ${state(harness)}")
        // Nothing puts it back once the effects have run (the reading anchor, the bottom anchors).
        settle()
        val settledWithLine = newestMessage() ?: error("the newest message left the screen: ${state(harness)}")
        assertTrue(settledWithLine.sameAs(risen), "the newest message moved after the line showed: was $risen ${state(harness)}")

        // Nobody types any more: in the frame the line goes, the newest message is back where it opened.
        oneFrame { harness.typing = null }
        assertTrue(line() == null, "the line still shows after typing ended: ${state(harness)}")
        val withoutLine = newestMessage() ?: error("the newest message left the screen when the line hid: ${state(harness)}")
        assertTrue(withoutLine.sameAs(opened), "the newest message did not come back down: was $opened ${state(harness)}")
        settle()
        val settledWithoutLine = newestMessage() ?: error("the newest message left the screen: ${state(harness)}")
        assertTrue(settledWithoutLine.sameAs(opened), "the newest message moved after the line hid: was $opened ${state(harness)}")
    }

    /** Opened at the bottom: the viewport follows the latest message. */
    @Test
    fun followingTheLatestMessageTheListFollowsTheLine() =
        runRobolectricComposeUiTest { assertTheReaderAtTheNewestMessageStaysAtTheBottom(focusNewest = false) }

    /**
     * Opened on the newest message (Inbox, Activity): the viewport is anchored on it, at the list's
     * end. The line coming makes it follow the end, rather than the reading anchor holding the newest
     * message under the line.
     */
    @Test
    fun openedOnTheNewestMessageTheListFollowsTheLine() =
        runRobolectricComposeUiTest { assertTheReaderAtTheNewestMessageStaysAtTheBottom(focusNewest = true) }

    /** Scrolled up by the reader's own drag: no message on screen moves as the line comes and goes. */
    @Test
    fun aReaderScrolledUpKeepsTheirPlaceAsTheLineComesAndGoes() =
        runRobolectricComposeUiTest {
            val harness = Harness(threadPayload(focusedMessageId = null))
            host(harness)
            // Bottom-up list: dragging down goes back into the history. A slow drag, as
            // MembersAgentActivityLogTailUiTest: a screen up, no fling to the very top.
            onRoot().performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 10f, durationMillis = 1_000) }
            settle()
            assertTrue(newestMessage() == null, "the drag did not leave the newest message: ${state(harness)}")
            val reading = messagesOnScreen()
            assertTrue(reading.isNotEmpty(), "no message on screen after the drag: ${state(harness)}")
            val first = reading.entries.minBy { it.value.top }

            fun assertInPlace(moment: String) {
                val now = messagesOnScreen()
                assertTrue(now[first.key]?.sameAs(first.value) == true, "the first message on screen moved $moment: was ${first.value}, now ${now[first.key]} ${state(harness)}")
                assertEquals(reading.keys, now.keys, "the messages on screen changed $moment: ${state(harness)}")
                reading.forEach { (text, was) ->
                    assertTrue(now.getValue(text).sameAs(was), "\"$text\" moved $moment: was $was, now ${now[text]} ${state(harness)}")
                }
            }

            oneFrame { harness.typing = nikoTyping() }
            assertTrue(line() != null, "the line did not show: ${state(harness)}")
            assertInPlace("in the frame the line showed")
            settle()
            assertInPlace("after the line showed")

            oneFrame { harness.typing = null }
            assertTrue(line() == null, "the line still shows after typing ended: ${state(harness)}")
            assertInPlace("in the frame the line hid")
            settle()
            assertInPlace("after the line hid")
        }

    /**
     * Option A (`dm:@artin:#234`) under `agent_status_chips_v0`:
     * - Idle conversations keep the exact same 16dp bottom padding as flag-OFF (zero permanent gap).
     * - While working chips show, the list's end dynamically grows by the chip row's slot so the
     *   newest message rests cleanly above the chips (`chipRow.top >= newest.bottom`).
     * - Changing the working agent count while the chip row stays visible moves nothing (0 px).
     * - When chips clear, the newest message returns cleanly to the idle 16dp position.
     */
    private fun ComposeUiTest.assertChipsFollowOptionAAtBottom(focusNewest: Boolean) {
        val harness = Harness(threadPayload(focusedMessageId = NewestId.takeIf { focusNewest }))
        host(harness)
        val flagOffIdle = newestMessage() ?: error("the page did not open at the newest message: ${state(harness)}")

        oneFrame { harness.chips = true }
        val opened = newestMessage() ?: error("the newest message left the screen when chips flag enabled: ${state(harness)}")
        assertTrue(opened.sameAs(flagOffIdle), "enabling agent_status_chips_v0 added extra idle bottom padding: flagOff=$flagOffIdle flagOn=$opened ${state(harness)}")
        assertTrue(chipRow() == null, "the chips show before anybody works: ${state(harness)}")
        val risen = opened.translate(0f, -slotPx(ThreadAgentStatusRowHeight))

        oneFrame { harness.typing = nikoWorking() }
        val chipBox = chipRow() ?: error("the chips did not show: ${state(harness)}")
        val withChips = newestMessage() ?: error("the newest message left the screen when the chips showed: ${state(harness)}")
        assertTrue(clearOfTheLine(withChips, chipBox, ThreadAgentStatusRowHeight), "the chips cover the newest message: chip=$chipBox newest=$withChips ${state(harness)}")
        assertTrue(withChips.sameAs(risen), "the newest message did not rise by the chip row's slot: was $opened expected $risen actual $withChips ${state(harness)}")
        settle()
        assertTrue(newestMessage()?.sameAs(risen) == true, "the newest message moved after the chips showed: was $risen ${state(harness)}")

        // Working agent count changes while chip row stays 32dp -> 0 px movement.
        oneFrame { harness.typing = twoAgentsWorking() }
        val afterSecondAgent = newestMessage() ?: error("the newest message left the screen when agent count changed: ${state(harness)}")
        assertTrue(afterSecondAgent.sameAs(risen), "changing working agent count moved the list: was $risen now $afterSecondAgent ${state(harness)}")
        settle()
        assertTrue(newestMessage()?.sameAs(risen) == true, "changing working agent count moved the list after settle: was $risen ${state(harness)}")

        oneFrame { harness.typing = null }
        assertTrue(chipRow() == null, "the chips still show: ${state(harness)}")
        val withoutChips = newestMessage() ?: error("the newest message left the screen when the chips hid: ${state(harness)}")
        assertTrue(withoutChips.sameAs(opened), "the newest message did not return to idle 16dp: was $opened now $withoutChips ${state(harness)}")
        settle()
        assertTrue(newestMessage()?.sameAs(opened) == true, "the newest message moved after the chips hid: was $opened ${state(harness)}")
    }

    @Test
    fun followingTheLatestMessageClearsAboveStatusChipsAndReturnsToIdle16dp() =
        runRobolectricComposeUiTest { assertChipsFollowOptionAAtBottom(focusNewest = false) }

    @Test
    fun openedOnTheNewestMessageClearsAboveStatusChipsAndReturnsToIdle16dp() =
        runRobolectricComposeUiTest { assertChipsFollowOptionAAtBottom(focusNewest = true) }

    @Test
    fun openingChannelWithActiveStatusChipsPlacesNewestMessageAboveChips() =
        runRobolectricComposeUiTest {
            val harness =
                Harness(threadPayload(focusedMessageId = null)).apply {
                    chips = true
                    typing = nikoWorking()
                }
            host(harness)
            val chipBox = chipRow() ?: error("the chips did not show on open: ${state(harness)}")
            val newest = newestMessage() ?: error("the newest message did not show on open: ${state(harness)}")
            assertTrue(
                clearOfTheLine(newest, chipBox, ThreadAgentStatusRowHeight),
                "opening channel with active chips covered newest message: chip=$chipBox newest=$newest ${state(harness)}",
            )
        }

    @Test
    fun aReaderScrolledUpIntoHistoryKeepsZeroJumpWhenStatusChipsAppearAndDisappear() =
        runRobolectricComposeUiTest {
            val harness = Harness(threadPayload(focusedMessageId = null)).apply { chips = true }
            host(harness)
            onRoot().performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 10f, durationMillis = 1_000) }
            settle()
            assertTrue(newestMessage() == null, "the drag did not leave the newest message: ${state(harness)}")
            val reading = messagesOnScreen()
            assertTrue(reading.isNotEmpty(), "no message on screen after the drag: ${state(harness)}")

            fun assertInPlace(moment: String) {
                val now = messagesOnScreen()
                assertEquals(reading.keys, now.keys, "the messages on screen changed $moment: ${state(harness)}")
                reading.forEach { (text, was) ->
                    assertTrue(now.getValue(text).sameAs(was), "\"$text\" moved $moment: was $was, now ${now[text]} ${state(harness)}")
                }
            }

            oneFrame { harness.typing = nikoWorking() }
            assertTrue(chipRow() != null, "the chips did not show: ${state(harness)}")
            assertInPlace("in the frame the chips showed")
            settle()
            assertInPlace("after the chips showed")

            oneFrame { harness.typing = null }
            assertTrue(chipRow() == null, "the chips still show: ${state(harness)}")
            assertInPlace("in the frame the chips hid")
            settle()
            assertInPlace("after the chips hid")
        }

    /**
     * Subtle trap: scrolled slightly up so the bottom spacer item (raw index 0) is STILL partially
     * visible (`rawFirstIndex == 0 && rawFirstOffset > 24px`). Shrinking and re-growing the active
     * status row's bottom spacer (StatusChips 54dp <-> TypingLine 46dp) compensates `rawFirstOffset`
     * by `+deltaPx`, keeping every visible message at 0 px, and showing/hiding the mention card
     * changes nothing (0 px).
     */
    @Test
    fun aReaderScrolledSlightlyOverlappingBottomSpacerKeepsZeroJumpWhenOverlayChanges() =
        runRobolectricComposeUiTest {
            val harness =
                Harness(threadPayload(focusedMessageId = null)).apply {
                    chips = true
                    typing = nikoWorking()
                    mountComposerDock = true
                }
            host(harness)
            assertTrue(chipRow() != null, "expected status chips: ${state(harness)}")
            val beforeDragNewest = newestMessage() ?: error("newest message missing: ${state(harness)}")

            // Drag down 48dp (after touch slop, lands ~40dp: < 54dp StatusChips spacer so raw
            // index 0 stays partially visible, and > 24px + 8dp so even after shrinking to the
            // 46dp TypingLine spacer the compensated offset remains > 24px tolerance and never
            // snaps back to bottom).
            onRoot().performTouchInput {
                swipeDown(startY = centerY, endY = centerY + 48.dp.toPx(), durationMillis = 800)
            }
            settle()
            val afterDragNewest = newestMessage() ?: error("small drag moved newest message off screen: ${state(harness)}")
            assertTrue(afterDragNewest.bottom > beforeDragNewest.bottom + 24f, "small drag did not move past end tolerance: before=$beforeDragNewest after=$afterDragNewest")
            val reading = messagesOnScreen()
            assertTrue(reading.isNotEmpty(), "no earlier messages on screen after small drag")

            fun assertStationary(moment: String) {
                val nowNewest = newestMessage() ?: error("newest message disappeared $moment")
                assertTrue(nowNewest.sameAs(afterDragNewest), "newest message jumped $moment: was $afterDragNewest now $nowNewest ${state(harness)}")
                val now = messagesOnScreen()
                reading.forEach { (text, was) ->
                    assertTrue(now[text]?.sameAs(was) == true, "\"$text\" jumped $moment: was $was now ${now[text]} ${state(harness)}")
                }
            }

            // Show and dismiss MentionCard while overlapping StatusChips spacer: 0 px movement.
            runOnIdle { harness.showMentionCard = true }
            settle()
            assertTrue(chipRow() == null && mentionCard() != null, "expected mention card covering chips")
            assertStationary("after showing mention card while overlapping bottom spacer")

            runOnIdle { harness.showMentionCard = false }
            settle()
            assertTrue(chipRow() != null && mentionCard() == null, "expected chips back after dismissing mention card")
            assertStationary("after dismissing mention card while overlapping bottom spacer")

            // Shrink StatusChips (54dp spacer) -> TypingLine (46dp spacer): offset compensates by -8dp -> 0 px movement.
            runOnIdle { harness.typing = nikoTyping() }
            settle()
            assertTrue(chipRow() == null && line() != null, "expected typing line after switching from channel working")
            assertStationary("after shrinking status chips to typing line while overlapping bottom spacer")

            // Re-grow TypingLine (46dp spacer) -> StatusChips (54dp spacer): offset compensates by +8dp -> 0 px movement.
            runOnIdle { harness.typing = nikoWorking() }
            settle()
            assertTrue(chipRow() != null, "expected status chips again")
            assertStationary("after growing typing line back to status chips while overlapping bottom spacer")
        }

    /**
     * ExternalMentionCard as a pure floating overlay (#proj-mobile:#665):
     * - Idle = exact 16dp.
     * - Mention card alone adds 0dp list bottom clearance and does NOT shift the list (floats over last message).
     * - StatusChips active -> Option A clearance keeps newest message above chips.
     * - Showing MentionCard while StatusChips is active hides the chips ("only the mention card"),
     *   keeps the status row's Option A clearance with 0 px list jump, and pins the card directly
     *   6dp above the composer.
     * - Dismissing MentionCard restores StatusChips cleanly in its Option A slot with 0 px list jump.
     * - Scrolled up reading history -> showing/hiding mention card & status chips moves visible messages 0 px.
     */
    @Test
    fun externalMentionCardFloatsOverListAndStatusRowWithoutShiftingList() =
        runRobolectricComposeUiTest {
            val harness =
                Harness(threadPayload(focusedMessageId = null)).apply {
                    chips = true
                    mountComposerDock = true
                }
            host(harness)
            val idleNewest = newestMessage() ?: error("the page did not open at newest message: ${state(harness)}")
            assertTrue(mentionCard() == null && chipRow() == null, "unexpected overlay at rest")

            // 1. ExternalMentionCard alone: adds zero list clearance and does NOT shift the newest message.
            runOnIdle { harness.showMentionCard = true }
            settle()
            val cardAlone = mentionCard() ?: error("mention card did not appear")
            val newestWithCardAlone = newestMessage() ?: error("newest message missing with mention card alone")
            assertTrue(
                newestWithCardAlone.sameAs(idleNewest),
                "mention card alone shifted the list: idle=$idleNewest now=$newestWithCardAlone",
            )
            assertTrue(
                cardAlone.top < newestWithCardAlone.bottom,
                "mention card alone did not float over the last message: card=$cardAlone newest=$newestWithCardAlone",
            )

            // Dismissing MentionCard alone keeps the exact idle 16dp position (0 px jump).
            runOnIdle { harness.showMentionCard = false }
            settle()
            assertTrue(mentionCard() == null, "mention card still shown after dismiss")
            val backToIdleAfterCard = newestMessage() ?: error("newest message missing after dismissing mention card")
            assertTrue(
                backToIdleAfterCard.sameAs(idleNewest),
                "dismissing mention card alone shifted the list: idle=$idleNewest now=$backToIdleAfterCard",
            )

            // 2. Activate StatusChips: list reserves Option A clearance so newest message rests cleanly above chips.
            runOnIdle { harness.typing = nikoWorking() }
            settle()
            val chipBox = chipRow() ?: error("status chips did not appear")
            val newestAboveChips = newestMessage() ?: error("newest message missing with status chips")
            assertTrue(
                clearOfTheLine(newestAboveChips, chipBox, ThreadAgentStatusRowHeight),
                "status chips covered newest message: chips=$chipBox newest=$newestAboveChips",
            )
            assertTrue(newestAboveChips.bottom < idleNewest.bottom, "newest message did not rise for status chips")

            // 3. Show MentionCard while StatusChips is active:
            //    - StatusChips is hidden ("only the mention card" visible);
            //    - Card stays pinned at the exact same composer-edge height as when shown alone;
            //    - List keeps StatusChips' Option A clearance with 0 px jump!
            runOnIdle { harness.showMentionCard = true }
            settle()
            assertTrue(chipRow() == null, "status chips stayed visible while mention card was shown")
            val cardOverChips = mentionCard() ?: error("mention card did not appear over status chips")
            val newestWithCardOverChips = newestMessage() ?: error("newest message missing with card over chips")
            assertTrue(
                kotlin.math.abs(cardOverChips.bottom - cardAlone.bottom) <= 0.5f,
                "mention card lifted instead of staying pinned directly above composer: alone=$cardAlone overChips=$cardOverChips",
            )
            assertTrue(
                newestWithCardOverChips.sameAs(newestAboveChips),
                "showing mention card over active status row shifted the list: before=$newestAboveChips now=$newestWithCardOverChips",
            )

            // 4. Dismiss MentionCard while StatusChips stays active:
            //    - StatusChips reappears immediately in its Option A slot with 0 px jump.
            runOnIdle { harness.showMentionCard = false }
            settle()
            assertTrue(mentionCard() == null, "mention card still shown after dismiss")
            val chipAfterDismiss = chipRow() ?: error("status chips did not reappear after dismissing mention card")
            val newestAfterDismiss = newestMessage() ?: error("newest message missing after dismissing mention card")
            assertTrue(
                newestAfterDismiss.sameAs(newestAboveChips),
                "dismissing mention card over active status row shifted the list: before=$newestAboveChips now=$newestAfterDismiss",
            )
            assertTrue(
                clearOfTheLine(newestAfterDismiss, chipAfterDismiss, ThreadAgentStatusRowHeight),
                "status chips covered newest message after mention card dismissed: chips=$chipAfterDismiss newest=$newestAfterDismiss",
            )

            // 5. Clear StatusChips: returns to exact idle 16dp position.
            runOnIdle { harness.typing = null }
            settle()
            val backToIdle = newestMessage() ?: error("newest message missing after clearing all overlays")
            assertTrue(backToIdle.sameAs(idleNewest), "did not return to idle 16dp: idle=$idleNewest now=$backToIdle")

            // 6. Scrolled up reading history: showing & hiding mention card + chips moves historical messages 0 px.
            onRoot().performTouchInput { swipeDown(startY = top + 10f, endY = bottom - 120.dp.toPx(), durationMillis = 1_000) }
            settle()
            assertTrue(newestMessage() == null, "drag did not leave newest message")
            val reading = messagesOnScreen()
            assertTrue(reading.isNotEmpty(), "no messages on screen after drag")

            fun assertHistoryInPlace(moment: String) {
                val now = messagesOnScreen()
                assertEquals(reading.keys, now.keys, "messages on screen changed $moment")
                reading.forEach { (text, was) ->
                    assertTrue(now.getValue(text).sameAs(was), "\"$text\" moved $moment: was $was now ${now[text]}")
                }
            }

            runOnIdle { harness.showMentionCard = true }
            settle()
            assertTrue(mentionCard() != null, "mention card did not appear while reading history")
            assertHistoryInPlace("when mention card appeared")

            runOnIdle { harness.typing = nikoWorking() }
            settle()
            assertTrue(chipRow() == null && mentionCard() != null, "status chips should stay hidden under mention card while reading history")
            assertHistoryInPlace("when status chips activated under mention card")

            runOnIdle { harness.showMentionCard = false }
            settle()
            assertTrue(chipRow() != null && mentionCard() == null, "status chips should appear after mention card dismissed while reading history")
            assertHistoryInPlace("when mention card dismissed over status chips")

            runOnIdle { harness.typing = null }
            settle()
            assertTrue(chipRow() == null && mentionCard() == null, "overlays did not clear while reading history")
            assertHistoryInPlace("when all overlays cleared")
        }

    private companion object {
        const val NewestId = "m70"
        const val NewestBody = "The newest message ends here"
        const val EarlierBody = "An earlier message"

        /** thread_agent_typing_one. */
        const val TypingSentence = "Niko is typing…"

        fun nikoTyping() = ThreadAgentTypingUi(serverId = "srv-1", agents = listOf(ThreadTypingAgent("agent-niko", "Niko", null)))

        /** Niko types in a channel, where the line says who works here: the chips' working chip. */
        fun nikoWorking() =
            ThreadAgentTypingUi(
                serverId = "srv-1",
                agents = listOf(ThreadTypingAgent("agent-niko", "Niko", null)),
                working = emptyList(),
                workingNow =
                    RaftWorkingNowSource(
                        serverId = "srv-1",
                        items = kotlinx.coroutines.flow.MutableStateFlow(emptyList()),
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        subscriptions = null,
                        onOpenAgent = {},
                    ),
            )

        /** Two agents working in the same channel (chip row stays 32dp tall -> 0 px list movement). */
        fun twoAgentsWorking() =
            ThreadAgentTypingUi(
                serverId = "srv-1",
                agents =
                    listOf(
                        ThreadTypingAgent("agent-niko", "Niko", null),
                        ThreadTypingAgent("agent-kirby", "Kirby", null),
                    ),
                working = emptyList(),
                workingNow =
                    RaftWorkingNowSource(
                        serverId = "srv-1",
                        items = kotlinx.coroutines.flow.MutableStateFlow(emptyList()),
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        subscriptions = null,
                        onOpenAgent = {},
                    ),
            )

        val voltaNotInChannel =
            RaftPendingMentionActionItem(
                resolutionId = "res-volta",
                channelName = "proj-security",
                targetType = "agent",
                targetHandle = "Volta",
                availableActions = listOf("add", "notify_only"),
            )

        fun message(seq: Int, body: String) =
            RaftThreadMessageItem(
                id = "m$seq",
                authorId = "u1",
                authorName = "Artin",
                seq = seq.toLong(),
                body = body,
                timestampLabel =
                    "2026-07-30T02:${(seq / 60).toString().padStart(2, '0')}:${(seq % 60).toString().padStart(2, '0')}Z",
            )

        /** Many more messages than fit the window, so the list really scrolls and a drag leaves its end. */
        fun threadPayload(focusedMessageId: String?) =
            RaftThreadScreenPayload(
                instanceId = "thread-typing-line-${focusedMessageId ?: "bottom"}",
                sourceThreadId = "channel-1",
                streamChannelId = "channel-1",
                status = "content",
                messages = (10..69).map { message(it, "$EarlierBody $it") } + message(70, NewestBody),
                canLoadMoreBefore = false,
                canLoadMoreAfter = false,
                focusedMessageId = focusedMessageId,
                focusedMessageRequestNonce = if (focusedMessageId != null) 1 else 0,
                canSend = true,
            )
    }
}
