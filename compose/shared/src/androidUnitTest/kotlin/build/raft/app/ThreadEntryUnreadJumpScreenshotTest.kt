package build.raft.app

import android.os.Looper
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE
import build.raft.app.data.RAFT_APP_LOGIN_MMKV_NAMESPACE
import build.raft.app.data.RAFT_AUTH_SESSION_MMKV_NAMESPACE
import build.raft.app.data.RAFT_DEVICE_STATE_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PENDING_OUTBOX_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftThreadOutlineApi
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.ThreadOutlinePage
import build.raft.app.data.stringDescLocaleType
import build.raft.app.image.raftInstallImageLoader
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadHeaderMenuEventBus
import build.raft.app.thread.LocalThreadOutlineApi
import build.raft.app.thread.LocalThreadOutlineState
import build.raft.app.thread.LocalThreadReverseLayout
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadComposerDock
import build.raft.app.thread.ThreadEntryUnreadJumpDismissTestTag
import build.raft.app.thread.ThreadEntryUnreadJumpPillTestTag
import build.raft.app.thread.ThreadEntryUnreadLatch
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadJumpInputs
import build.raft.app.thread.ThreadLatestJumpOutcome
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadMessagesList
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.ThreadOutlineJumpAction
import build.raft.app.thread.ThreadOutlineRailTestTag
import build.raft.app.thread.ThreadPageHeader
import build.raft.app.thread.ThreadReplyPageTitle
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.app.thread.rememberThreadOutlineState
import build.raft.app.thread.toThreadOutlineItem
import build.raft.app.thread.toThreadReplyMetadataMap
import build.raft.app.thread.toThreadTimelineRenderConfig
import build.raft.app.thread.toThreadTimelineSlice
import java.io.File
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Floating `"↑ N unread"` entry-unread jump pill over a bottom-anchored [ThreadMessagesList]
 * (#proj-mobile:#646), unified with `raft-ui` `MessageListJumpControls` (top-centered split pill
 * with joined `✕` dismiss):
 *  - `thread.entry-unread-jump`: phone, light, `en`, `"↑ 12 unread"` + `✕` centered at the top;
 *  - `thread.entry-unread-jump.zh-CN.dark`: phone, dark, `zh-CN`, `"↑ 99+ 条未读"` + `✕` (`99+` cap);
 *  - `thread.entry-unread-jump.stacked-earliest-thread`: centered stack below `"↑ Earliest unread thread (2)"`;
 *  - `thread.entry-unread-jump.wide-outline-rail`: wide reply thread with the right-hand outline
 *    rail visible, centered in the message pane clear of the rail.
 *
 * Reports land in `build/reports/home-screenshots/`; verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThreadEntryUnreadJumpScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-entry-unread-jump-screenshot"
            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        PagerManager.register(livePager)
        previousLocale = StringDesc.localeType
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        raftInstallImageLoader()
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
    @Config(sdk = [34], qualifiers = "w390dp-h560dp-xxhdpi")
    fun phoneLightEn() {
        val payload = channelPayload(messages = englishChannelMessages())
        captureConversation(
            name = "thread.entry-unread-jump",
            locale = AppLocale.English,
            appearance = RaftAppAppearance.Light,
            payload = payload,
            composerPlaceholder = "Message #proj-mobile",
            jumpInputs =
                ThreadJumpInputs(
                    channelId = CHANNEL_ID,
                    entryUnreadLatch =
                        ThreadEntryUnreadLatch(
                            visitGeneration = 1L,
                            unreadCount = 12,
                            firstUnreadMessageId = "m-19",
                            serverMaxReadSeq = 18L,
                        ),
                ),
            verify = { root ->
                val pill = findNodeWithTag(root, ThreadEntryUnreadJumpPillTestTag)
                val dismiss = findNodeWithTag(root, ThreadEntryUnreadJumpDismissTestTag)
                val pillText = findNodeWithText(root, "12 unread")
                assertTrue(pill.boundsInRoot.width > 0f && pill.boundsInRoot.height > 0f)
                assertTrue(dismiss.boundsInRoot.width > 0f && dismiss.boundsInRoot.height > 0f)
                assertTrue(pillText.boundsInRoot.width > 0f)
                val groupCenter = (pill.boundsInRoot.left + dismiss.boundsInRoot.right) / 2f
                assertTrue(kotlin.math.abs(groupCenter - root.width / 2f) <= 6f, "Expected centered group ($groupCenter vs ${root.width / 2f})")
            },
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h560dp-xxhdpi")
    fun phoneDarkZhCnCapped() {
        val payload =
            channelPayload(
                messages = chineseTailMessages(),
                subtitle = "移动端发版与联调",
                canLoadMoreBefore = true,
            )
        captureConversation(
            name = "thread.entry-unread-jump.zh-CN.dark",
            locale = AppLocale.SimplifiedChinese,
            appearance = RaftAppAppearance.Dark,
            payload = payload,
            composerPlaceholder = "发消息给 #proj-mobile",
            jumpInputs =
                ThreadJumpInputs(
                    channelId = CHANNEL_ID,
                    entryUnreadLatch =
                        ThreadEntryUnreadLatch(
                            visitGeneration = 1L,
                            unreadCount = 128,
                            firstUnreadMessageId = "m-3",
                            serverMaxReadSeq = 2L,
                        ),
                ),
            verify = { root ->
                val pill = findNodeWithTag(root, ThreadEntryUnreadJumpPillTestTag)
                val dismiss = findNodeWithTag(root, ThreadEntryUnreadJumpDismissTestTag)
                val pillText = findNodeWithText(root, "99+ 条未读")
                assertTrue(pill.boundsInRoot.width > 0f && pill.boundsInRoot.height > 0f)
                assertTrue(dismiss.boundsInRoot.width > 0f && dismiss.boundsInRoot.height > 0f)
                assertTrue(pillText.boundsInRoot.width > 0f)
                val groupCenter = (pill.boundsInRoot.left + dismiss.boundsInRoot.right) / 2f
                assertTrue(kotlin.math.abs(groupCenter - root.width / 2f) <= 6f, "Expected centered group ($groupCenter vs ${root.width / 2f})")
            },
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h560dp-xxhdpi")
    fun stackedUnderEarliestUnreadThread() {
        val messages =
            englishChannelMessages().map { message ->
                when (message.id) {
                    "m-2" ->
                        message.copy(
                            threadChannelId = "thread-2",
                            replyCount = 4,
                            unreadReplyCount = 2,
                            isThreadFollowed = true,
                        )
                    "m-6" ->
                        message.copy(
                            threadChannelId = "thread-6",
                            replyCount = 3,
                            unreadReplyCount = 1,
                            isThreadFollowed = true,
                        )
                    else -> message
                }
            }
        val payload = channelPayload(messages = messages)
        captureConversation(
            name = "thread.entry-unread-jump.stacked-earliest-thread",
            locale = AppLocale.English,
            appearance = RaftAppAppearance.Light,
            payload = payload,
            composerPlaceholder = "Message #proj-mobile",
            jumpInputs =
                ThreadJumpInputs(
                    channelId = CHANNEL_ID,
                    unreadThreadPillEnabled = true,
                    entryUnreadLatch =
                        ThreadEntryUnreadLatch(
                            visitGeneration = 1L,
                            unreadCount = 12,
                            firstUnreadMessageId = "m-19",
                            serverMaxReadSeq = 18L,
                        ),
                ),
            verify = { root ->
                val earliestText = findNodeWithText(root, "Earliest unread thread (2)")
                val entryText = findNodeWithText(root, "12 unread")
                assertTrue(
                    entryText.boundsInRoot.top - earliestText.boundsInRoot.top >= 40f,
                    "Expected entry unread pill (${entryText.boundsInRoot}) stacked below earliest-unread-thread pill (${earliestText.boundsInRoot})",
                )
            },
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h400dp-mdpi")
    fun wideWithOutlineRail() {
        val origin =
            fixtureMessage(
                id = "origin-1",
                seq = 900L,
                author = "Ada",
                body = "Drop your final rollout checks for the latest-message open flow in this thread.",
            )
        val replies = englishReplyThreadMessages()
        val payload =
            RaftThreadScreenPayload(
                instanceId = "thread-entry-unread-wide",
                title = ThreadReplyPageTitle,
                subtitle = "#proj-mobile",
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                channelKind = "channel",
                sourceThreadId = REPLY_THREAD_ID,
                streamChannelId = REPLY_THREAD_ID,
                parentChannelId = CHANNEL_ID,
                parentMessageId = origin.id,
                showModeTabs = false,
                showMembersAction = false,
                showSettingsAction = false,
                showOpenInChannelAction = true,
                localOffsetMinutes = 8 * 60,
                todayEpochDay = SCREENSHOT_TODAY_EPOCH_DAY,
                nowEpochMillis = SCREENSHOT_NOW_EPOCH_MILLIS,
                originStatus = "loaded",
                originMessage = origin,
                messages = replies,
            )
        val outlineApi =
            object : RaftThreadOutlineApi {
                override suspend fun page(channelId: String, beforeSeq: Long?): ThreadOutlinePage {
                    val replyItems = replies.filter { it.authorKind == "human" }.reversed().map { it.toThreadOutlineItem() }
                    return ThreadOutlinePage(
                        items = replyItems + origin.toThreadOutlineItem(),
                        hasMore = false,
                    )
                }
            }
        captureConversation(
            name = "thread.entry-unread-jump.wide-outline-rail",
            locale = AppLocale.English,
            appearance = RaftAppAppearance.Light,
            payload = payload,
            headerDisplay =
                ThreadHeaderDisplayModel(
                    title = ThreadReplyPageTitle,
                    subtitle = "#proj-mobile",
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    channelKind = "channel",
                ),
            composerPlaceholder = "Reply in thread",
            outlineApi = outlineApi,
            pointerInput = RaftPointerInput.Fine,
            jumpInputs =
                ThreadJumpInputs(
                    channelId = REPLY_THREAD_ID,
                    entryUnreadLatch =
                        ThreadEntryUnreadLatch(
                            visitGeneration = 1L,
                            unreadCount = 12,
                            firstUnreadMessageId = "r-19",
                            serverMaxReadSeq = 18L,
                        ),
                ),
            verify = { root ->
                val pill = findNodeWithTag(root, ThreadEntryUnreadJumpPillTestTag)
                val dismiss = findNodeWithTag(root, ThreadEntryUnreadJumpDismissTestTag)
                val rail = findNodeWithTag(root, ThreadOutlineRailTestTag)
                assertTrue(
                    dismiss.boundsInRoot.right < rail.boundsInRoot.left,
                    "Expected entry unread pill group (${pill.boundsInRoot}..${dismiss.boundsInRoot}) to clear outline rail (${rail.boundsInRoot})",
                )
            },
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w390dp-h560dp-xxhdpi")
    fun unloadedTapShowsBusyLoadingAndDismissHidesPill() {
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        val payload = channelPayload(messages = chineseTailMessages(), canLoadMoreBefore = true)
        val jumpEvents = mutableListOf<Pair<String, String?>>()
        RaftRobolectricScreenshot.render(
            appearance = RaftAppAppearance.Light,
            activities = activities,
            interact = { composeRoot ->
                flushComposeLayout(composeRoot)
                val initialPill = findNodeWithTag(composeRoot, ThreadEntryUnreadJumpPillTestTag)
                assertNull(initialPill.config.getOrNull(SemanticsProperties.Disabled))
                findNodeWithText(composeRoot, "12 unread")

                val clickedJump = initialPill.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                assertTrue(clickedJump == true)
                flushComposeLayout(composeRoot)

                assertEquals(listOf<Pair<String, String?>>(ThreadOutlineJumpAction to "m-3"), jumpEvents)
                val busyPill = findNodeWithTag(composeRoot, ThreadEntryUnreadJumpPillTestTag)
                assertNotNull(busyPill.config.getOrNull(SemanticsProperties.Disabled))
                findNodeWithText(composeRoot, "Loading messages…")

                val dismiss = findNodeWithTag(composeRoot, ThreadEntryUnreadJumpDismissTestTag)
                val clickedDismiss = dismiss.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
                assertTrue(clickedDismiss == true)
                flushComposeLayout(composeRoot)

                val composeViewRoot = composeRoot as ViewRootForTest
                val remaining =
                    composeViewRoot.semanticsOwner
                        .getAllSemanticsNodes(mergingEnabled = false)
                        .any { node ->
                            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
                            tag == ThreadEntryUnreadJumpPillTestTag || tag == ThreadEntryUnreadJumpDismissTestTag
                        }
                assertTrue(!remaining)
            },
            content = {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadReverseLayout provides true,
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                    LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = VIEWER_USER_ID),
                    LocalThreadOutlineApi provides null,
                ) {
                    RaftDesignSystemTheme(forceDark = false, pointerInput = pointerInput) {
                        CompositionLocalProvider(LocalThreadOutlineState provides null) {
                            Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                                ThreadMessagesList(
                                    threadInstanceKey = payload.instanceId,
                                    routeActive = true,
                                    hostForeground = true,
                                    renderConfig = payload.toThreadTimelineRenderConfig(),
                                    messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                                    timelineSlice = payload.toThreadTimelineSlice(),
                                    replyMetadataByParentId = payload.toThreadReplyMetadataMap(),
                                    activeReplyDraftParentMessageIds = emptySet(),
                                    composerKeyboardInsetDp = 0f,
                                    linkedTasksProjection =
                                        ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()),
                                    highlightedMentions = emptySet(),
                                    jumpInputs =
                                        ThreadJumpInputs(
                                            channelId = CHANNEL_ID,
                                            entryUnreadLatch =
                                                ThreadEntryUnreadLatch(
                                                    visitGeneration = 1L,
                                                    unreadCount = 12,
                                                    firstUnreadMessageId = "m-3",
                                                    serverMaxReadSeq = 2L,
                                                ),
                                        ),
                                    onThreadEvent =
                                        ThreadEventHandler { action, itemId, _, _, _, _ ->
                                            jumpEvents += action to itemId
                                        },
                                    onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                    onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                    onOpenMember = {},
                                    onMentionAuthor = {},
                                    onOpenMarkdownTag = { _, _ -> },
                                    onOpenMarkdownUrl = {},
                                )
                            }
                        }
                    }
                }
            },
        ) { _, _ -> }
    }

    private fun captureConversation(
        name: String,
        locale: AppLocale,
        appearance: RaftAppAppearance,
        payload: RaftThreadScreenPayload,
        composerPlaceholder: String,
        jumpInputs: ThreadJumpInputs,
        headerDisplay: ThreadHeaderDisplayModel? = null,
        outlineApi: RaftThreadOutlineApi? = null,
        pointerInput: RaftPointerInput? = null,
        verify: (View) -> Unit,
    ) {
        StringDesc.localeType = locale.stringDescLocaleType
        var capturedRoot: View? = null
        RaftRobolectricScreenshot.render(
            appearance = appearance,
            activities = activities,
            interact = { composeRoot ->
                flushComposeLayout(composeRoot)
                capturedRoot = composeRoot
            },
            content = {
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(livePager),
                    LocalThreadReverseLayout provides true,
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                    LocalThreadActionCardSpecHost provides ThreadActionCardSpecHost(viewerUserId = VIEWER_USER_ID),
                    LocalThreadOutlineApi provides outlineApi,
                ) {
                    RaftDesignSystemTheme(forceDark = false, pointerInput = pointerInput) {
                        val outlineChannelId =
                            payload.sourceThreadId?.takeIf { payload.surfaceKind == RaftThreadSurfaceKind.ReplyThread }
                        val outlineState = rememberThreadOutlineState(outlineChannelId)
                        LaunchedEffect(outlineState) {
                            outlineState?.loadNewest()
                        }
                        CompositionLocalProvider(LocalThreadOutlineState provides outlineState) {
                            Column(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
                                if (headerDisplay != null) {
                                    ThreadPageHeader(
                                        payload = payload,
                                        headerDisplay = headerDisplay,
                                        originReplyCount = payload.messages.size,
                                        applyTopSafeArea = false,
                                        onBack = {},
                                        onOpenInChannel = {},
                                        onOpenMemberProfile = {},
                                        onOpenSearch = {},
                                        onShowMembers = {},
                                        onShowSettings = {},
                                    )
                                } else {
                                    ThreadPageHeader(
                                        payload = payload,
                                        applyTopSafeArea = false,
                                        onBack = {},
                                        onOpenInChannel = {},
                                        onOpenMemberProfile = {},
                                        onOpenSearch = {},
                                        onShowMembers = {},
                                        onShowSettings = {},
                                    )
                                }
                                Box(Modifier.weight(1f).fillMaxWidth().background(RaftColor.Canvas)) {
                                    ThreadMessagesList(
                                        threadInstanceKey = payload.instanceId,
                                        routeActive = true,
                                        hostForeground = true,
                                        renderConfig = payload.toThreadTimelineRenderConfig(),
                                        messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                                        timelineSlice = payload.toThreadTimelineSlice(),
                                        replyMetadataByParentId = payload.toThreadReplyMetadataMap(),
                                        activeReplyDraftParentMessageIds = emptySet(),
                                        composerKeyboardInsetDp = 0f,
                                        linkedTasksProjection =
                                            ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()),
                                        highlightedMentions = emptySet(),
                                        jumpInputs = jumpInputs,
                                        onThreadEvent = ThreadEventHandler { _, _, _, _, _, _ -> },
                                        onLoadNewer = { ThreadNewerPageLoadOutcome.Empty },
                                        onJumpToLatest = { ThreadLatestJumpOutcome.Landed },
                                        onOpenMember = {},
                                        onMentionAuthor = {},
                                        onOpenMarkdownTag = { _, _ -> },
                                        onOpenMarkdownUrl = {},
                                    )
                                }
                                ThreadComposerDock {
                                    ThreadComposerContent(
                                        payload =
                                            RaftThreadComposerPayload(
                                                instanceId = "${payload.instanceId}-composer",
                                                placeholder = composerPlaceholder,
                                            ),
                                        onEvent = { _, _, _, _ -> },
                                        attachmentPreviewEnabled = false,
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) { _, bitmap ->
            RaftRobolectricScreenshot.verifyOrRecord(name, bitmap, File(REPORT_DIR))
            val root = requireNotNull(capturedRoot) { "Expected settled compose root" }
            flushComposeLayout(root)
            verify(root)
        }
    }

    private object QuietEventBus : RaftEventBus {
        override fun observe(
            eventName: String,
            crossProcess: Boolean,
            listener: (JsonObject?) -> Unit,
        ) = RealtimeSubscription {}

        override fun post(
            eventName: String,
            eventData: JsonObject,
            crossProcess: Boolean,
            source: String,
        ) = Unit
    }

    private companion object {
        const val REPORT_DIR = "build/reports/home-screenshots"
        const val CHANNEL_ID = "channel-mobile"
        const val REPLY_THREAD_ID = "thread-release-1"
        const val VIEWER_USER_ID = "user-me"

        val SCREENSHOT_TODAY_EPOCH_DAY = raftEpochDayForDate(2026, 10, 30)
        const val SCREENSHOT_NOW_EPOCH_MILLIS = 1_793_325_600_000L
        const val BASE_MESSAGE_EPOCH_MILLIS = 1_793_322_000_000L

        fun channelPayload(
            messages: List<RaftThreadMessageItem>,
            subtitle: String = "Mobile client ship room",
            canLoadMoreBefore: Boolean = false,
        ) = RaftThreadScreenPayload(
            instanceId = "thread-entry-unread-channel",
            sourceThreadId = CHANNEL_ID,
            streamChannelId = CHANNEL_ID,
            title = "#proj-mobile",
            subtitle = subtitle,
            status = "content",
            surfaceKind = RaftThreadSurfaceKind.Channel,
            selectedTab = "chat",
            showSettingsAction = true,
            showMembersAction = true,
            membersCount = 8,
            showOpenInChannelAction = false,
            localOffsetMinutes = 8 * 60,
            todayEpochDay = SCREENSHOT_TODAY_EPOCH_DAY,
            nowEpochMillis = SCREENSHOT_NOW_EPOCH_MILLIS,
            canLoadMoreBefore = canLoadMoreBefore,
            canLoadMoreAfter = false,
            messages = messages,
        )

        fun fixtureMessage(
            id: String,
            seq: Long,
            author: String,
            body: String,
            own: Boolean = false,
            kind: String = "human",
        ): RaftThreadMessageItem {
            val minute = ((seq - 1L).coerceAtLeast(0L) % 50L + 5L).toInt()
            return RaftThreadMessageItem(
                id = id,
                authorId = if (own) VIEWER_USER_ID else "user-${author.lowercase()}",
                authorName = author,
                authorKind = kind,
                isOwn = own,
                avatarLabel = author.take(1),
                seq = seq,
                timestampLabel = "2026-10-30T01:${minute.toString().padStart(2, '0')}:00Z",
                createdAtEpochMillis = BASE_MESSAGE_EPOCH_MILLIS + seq * 60_000L,
                body = body,
            )
        }

        fun englishChannelMessages(): List<RaftThreadMessageItem> {
            val lines =
                listOf(
                    Triple("Ada", false, "Kicked off the release build on main.\nAndroid and iOS checks are queued."),
                    Triple("Grace", false, "Verified Home channel opens land cleanly at the bottom of the timeline."),
                    Triple("Lagoon", false, "Latched pre-read unread state before MarkVisibleRead clears the badge."),
                    Triple("Ada", false, "Checked short jumps: nearby unreads animate smoothly without snapping."),
                    Triple("Me", true, "Nice — far jumps over 15 items snap directly to the first unread row."),
                    Triple("Grace", false, "Tested the Activity tap flow too.\nOpening a conversation lands at the latest message."),
                )
            return (1..30).map { index ->
                val (author, own, sample) = lines[(index - 1) % lines.size]
                val kind = if (author == "Lagoon") "agent" else "human"
                val body =
                    when (index) {
                        27 -> "Verified the unread jump pill dismisses as soon as the first unread row enters view."
                        28 -> "Also confirmed switching channels resets the visit latch cleanly."
                        29 -> "Ready for visual review across light, dark, stacked, and wide layouts.\nAll unit tests are green."
                        30 -> "Captured the final checklist — drop a thumbs-up once the screenshots look good."
                        else -> sample
                    }
                fixtureMessage(
                    id = "m-$index",
                    seq = index.toLong(),
                    author = author,
                    body = body,
                    own = own,
                    kind = kind,
                )
            }
        }

        fun chineseTailMessages(): List<RaftThreadMessageItem> {
            val lines =
                listOf(
                    Triple("Ada", false, "已完成会话打开直达最新消息的联调。\n列表在首帧稳定锚定到底部。"),
                    Triple("Grace", false, "未读计数在自动标记已读前完成锁存，顶部居中跳转胶囊可以准确回跳。"),
                    Triple("Lagoon", false, "超过 99 条未读时统一显示为 99+，右侧带关闭按钮，点击跳转支持加载态。"),
                    Triple("Me", true, "深色模式下的对比度与边框层次也核对过了，视觉交互和现有跳转胶囊完全一致。"),
                )
            return (101..130).map { seq ->
                val (author, own, sample) = lines[(seq - 101) % lines.size]
                val kind = if (author == "Lagoon") "agent" else "human"
                val body =
                    when (seq) {
                        128 -> "向上滚动到首条未读消息进入可视区域时，悬浮跳转按钮会自动消失。"
                        129 -> "远距离跳转直接定位并高亮首条未读消息，避免长列表连续滚动闪烁。\n不想往上翻也可以点右侧关闭。"
                        130 -> "最新构建已打包完成，欢迎在深色模式下检查顶部居中未读胶囊样式。"
                        else -> sample
                    }
                fixtureMessage(
                    id = "m-$seq",
                    seq = seq.toLong(),
                    author = author,
                    body = body,
                    own = own,
                    kind = kind,
                )
            }
        }

        fun englishReplyThreadMessages(): List<RaftThreadMessageItem> {
            val lines =
                listOf(
                    Triple("Ada", false, "Checked wide tablet split view with the reply-thread outline rail active.\nRow text wraps clear of the 36dp rail inset."),
                    Triple("Grace", false, "Confirmed the top-centered unread jump pill shifts inward by the outline rail inset."),
                    Triple("Me", true, "Verified own-message ticks render darker on the outline rail beside the timeline."),
                    Triple("Ada", false, "Tested tapping the pill when the first unread reply sits twenty messages up."),
                )
            return (1..30).map { index ->
                val (author, own, sample) = lines[(index - 1) % lines.size]
                val body =
                    when (index) {
                        28 -> "Outline ticks track the visible reply range smoothly while scrolling.\nNo overlap with the top jump pill."
                        29 -> "Both the message body column and the floating pill respect reserveOutlineRailInset."
                        30 -> "Wide reply-thread layout looks crisp — ready to record the Roborazzi golden."
                        else -> sample
                    }
                fixtureMessage(
                    id = "r-$index",
                    seq = index.toLong(),
                    author = author,
                    body = body,
                    own = own,
                    kind = "human",
                )
            }
        }

        fun flushComposeLayout(root: View) {
            val composeRoot = root as ViewRootForTest
            repeat(5) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                composeRoot.measureAndLayoutForTest()
            }
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun findNodeWithTag(root: View, tag: String): SemanticsNode {
            val composeRoot = root as ViewRootForTest
            return composeRoot.semanticsOwner
                .getAllSemanticsNodes(mergingEnabled = false)
                .firstOrNull { node -> node.config.getOrNull(SemanticsProperties.TestTag) == tag }
                ?: composeRoot.semanticsOwner
                    .getAllSemanticsNodes(mergingEnabled = true)
                    .firstOrNull { node -> node.config.getOrNull(SemanticsProperties.TestTag) == tag }
                ?: error("Expected node with testTag '$tag' on captured frame")
        }

        fun findNodeWithText(root: View, expectedText: String): SemanticsNode {
            val composeRoot = root as ViewRootForTest
            return composeRoot.semanticsOwner
                .getAllSemanticsNodes(mergingEnabled = false)
                .firstOrNull { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == expectedText } == true
                }
                ?: composeRoot.semanticsOwner
                    .getAllSemanticsNodes(mergingEnabled = true)
                    .firstOrNull { node ->
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(expectedText) } == true
                    }
                ?: error("Expected node with text '$expectedText' on captured frame")
        }
    }
}
