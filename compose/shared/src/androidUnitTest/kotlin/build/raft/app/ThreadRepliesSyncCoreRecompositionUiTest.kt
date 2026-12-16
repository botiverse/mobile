package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AppLocale
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RAFT_ACTIVITY_UNREAD_MMKV_NAMESPACE
import build.raft.app.data.RAFT_APP_LOGIN_MMKV_NAMESPACE
import build.raft.app.data.RAFT_AUTH_SESSION_MMKV_NAMESPACE
import build.raft.app.data.RAFT_DEVICE_STATE_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PENDING_OUTBOX_MMKV_NAMESPACE
import build.raft.app.data.RAFT_PUSH_REGISTRATION_MMKV_NAMESPACE
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftLocalPreferenceStore
import build.raft.app.data.RaftSharedKeyValueStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.stringDescLocaleType
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadImeFrameRecompositionProbe
import build.raft.app.thread.LocalThreadReverseLayout
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadComposerRestingHeight
import build.raft.app.thread.ThreadEventHandler
import build.raft.app.thread.ThreadImeFrameRecompositionProbe
import build.raft.app.thread.ThreadLatestJumpOutcome
import build.raft.app.thread.ThreadLinkedTasksProjection
import build.raft.app.thread.ThreadMessagesList
import build.raft.app.thread.ThreadNewerPageLoadOutcome
import build.raft.app.thread.ThreadReplyMetadata
import build.raft.app.thread.toThreadTimelineRenderConfig
import build.raft.app.thread.toThreadTimelineSlice
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftTheme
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
 * `#raft-architecture:#87` Step 2 recomposition isolation regression test:
 * when `timelineSlice` strips `inlineReplies` and reply previews live in normalized
 * `replyMetadataByParentId`, updating parent A's reply preview (even with a brand-new reply
 * sender joining `inlineReplyParticipantsById`) renders parent A's updated preview while causing
 * strictly `0` recompositions of untouched parent B's `ThreadMessageCardContent` on both Touch
 * and Fine pointer modes.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w393dp-h852dp-xxhdpi")
class ThreadRepliesSyncCoreRecompositionUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-replies-sync-core-recomposition-gate"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        PagerManager.register(livePager)
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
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
        ThreadComposerRestingHeight.clearForTest()
        RaftSharedStoreRegistry.clearForTests()
        RaftSharedKeyValueStoreProvider.clearAppScopeFactoryForTests()
    }

    @Test
    fun updatingParentASyncCoreReplyPreviewNeverRecomposesParentBOnTouch() =
        assertSingleParentReplyUpdateIsolatesSibling(RaftPointerInput.Touch)

    @Test
    fun updatingParentASyncCoreReplyPreviewNeverRecomposesParentBOnFine() =
        assertSingleParentReplyUpdateIsolatesSibling(RaftPointerInput.Fine)

    private fun assertSingleParentReplyUpdateIsolatesSibling(pointerInput: RaftPointerInput) =
        runRobolectricComposeUiTest {
            val probe = ThreadImeFrameRecompositionProbe()
            val parentA =
                RaftThreadMessageItem(
                    id = "parent-A",
                    authorId = "u1",
                    authorName = "Alice",
                    seq = 1L,
                    timestampLabel = "2026-12-16T09:00:00Z",
                    body = "Parent message A",
                )
            val parentB =
                RaftThreadMessageItem(
                    id = "parent-B",
                    authorId = "u2",
                    authorName = "Bob",
                    seq = 2L,
                    timestampLabel = "2026-12-16T09:01:00Z",
                    body = "Parent message B",
                )
            val payload =
                RaftThreadScreenPayload(
                    instanceId = "sync-core-recomp-${pointerInput.name}",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = "ch-recomp",
                    streamChannelId = "ch-recomp",
                    status = "content",
                    title = "sync-core-recomp",
                    joined = true,
                    canSend = true,
                    messages = listOf(parentA, parentB),
                )
            val stableMetaB =
                ThreadReplyMetadata(
                    parentMessageId = "parent-B",
                    threadChannelId = "thread-B",
                    replyCount = 1,
                    unreadReplyCount = 0,
                    firstUnreadReplyMessageId = null,
                    isThreadFollowed = false,
                    inlineReplies =
                        initialThreadRepliesReadModel(
                            replies =
                                listOf(
                                    ReplyPreview(
                                        messageId = "r-b-1",
                                        seq = 1L,
                                        content = "existing reply on B",
                                        senderId = "u-b",
                                        senderType = "human",
                                        senderName = "Bob Reply",
                                        senderAvatarUrl = null,
                                        createdAt = "2026-12-16T09:02:00Z",
                                    ),
                                ),
                            replyCount = 1,
                            limit = InlineThreadReplyPreviewLimit,
                        ),
                )
            val initialMetaA =
                ThreadReplyMetadata(
                    parentMessageId = "parent-A",
                    threadChannelId = "thread-A",
                    replyCount = 0,
                    unreadReplyCount = 0,
                    firstUnreadReplyMessageId = null,
                    isThreadFollowed = false,
                    inlineReplies = null,
                )
            var replyMetadataByParentId by mutableStateOf(
                mapOf(
                    "parent-A" to initialMetaA,
                    "parent-B" to stableMetaB,
                ),
            )
            var participantsById by mutableStateOf(
                mapOf("u-b" to RaftThreadMemberItem(id = "u-b", displayName = "Bob Reply")),
            )

            setContent {
                val activity = remember(livePager) { RaftPageActivity(livePager) }
                val renderConfig = remember(payload) { payload.toThreadTimelineRenderConfig() }
                val timelineSlice = remember(payload) { payload.toThreadTimelineSlice(stripInlineReplies = true) }
                val linkedTasksProjection = remember { ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap()) }
                val stableHandler = remember { ThreadEventHandler { _, _, _, _, _, _ -> } }
                val stableOnLoadNewer: suspend () -> ThreadNewerPageLoadOutcome =
                    remember { { ThreadNewerPageLoadOutcome.Empty } }
                val stableOnJumpToLatest: suspend () -> ThreadLatestJumpOutcome =
                    remember { { ThreadLatestJumpOutcome.Landed } }
                CompositionLocalProvider(
                    LocalActivity provides activity,
                    LocalThreadReverseLayout provides true,
                    LocalThreadImeFrameRecompositionProbe provides probe,
                ) {
                    RaftTheme(appearance = RaftAppearance.Light, pointerInput = pointerInput) {
                        Box(Modifier.fillMaxSize()) {
                            ThreadMessagesList(
                                threadInstanceKey = payload.instanceId,
                                routeActive = true,
                                hostForeground = true,
                                renderConfig = renderConfig,
                                messageBodyTextStyle = TextStyle.Default,
                                timelineSlice = timelineSlice,
                                replyMetadataByParentId = replyMetadataByParentId,
                                inlineReplyParticipantsById = participantsById,
                                activeReplyDraftParentMessageIds = emptySet(),
                                composerKeyboardInsetDp = 0f,
                                linkedTasksProjection = linkedTasksProjection,
                                highlightedMentions = emptySet(),
                                onThreadEvent = stableHandler,
                                onLoadNewer = stableOnLoadNewer,
                                onJumpToLatest = stableOnJumpToLatest,
                                onOpenMember = {},
                                onMentionAuthor = {},
                                onOpenMarkdownTag = { _, _ -> },
                                onOpenMarkdownUrl = {},
                            )
                        }
                    }
                }
            }
            waitForIdle()
            mainClock.advanceTimeBy(1_000)
            waitForIdle()

            assertTrue((probe.messageCardRecompositions["parent-A"] ?: 0) >= 1)
            assertTrue((probe.messageCardRecompositions["parent-B"] ?: 0) >= 1)
            onNodeWithText("existing reply on B", substring = true).assertIsDisplayed()

            probe.reset()

            // Update ONLY parent-A's reply metadata AND introduce a brand-new sender to page-wide participantsById;
            // parent-B keeps its exact ThreadReplyMetadata reference (===) and timelineSlice is untouched.
            runOnIdle {
                val updatedMetaA =
                    ThreadReplyMetadata(
                        parentMessageId = "parent-A",
                        threadChannelId = "thread-A",
                        replyCount = 1,
                        unreadReplyCount = 0,
                        firstUnreadReplyMessageId = null,
                        isThreadFollowed = false,
                        inlineReplies =
                            initialThreadRepliesReadModel(
                                replies =
                                    listOf(
                                        ReplyPreview(
                                            messageId = "r-a-1",
                                            seq = 1L,
                                            content = "fresh sync core reply on A",
                                            senderId = "u-new-a",
                                            senderType = "human",
                                            senderName = "New Replier",
                                            senderAvatarUrl = null,
                                            createdAt = "2026-12-16T09:05:00Z",
                                        ),
                                    ),
                                replyCount = 1,
                                limit = InlineThreadReplyPreviewLimit,
                            ),
                    )
                participantsById =
                    participantsById + ("u-new-a" to RaftThreadMemberItem(id = "u-new-a", displayName = "New Replier"))
                replyMetadataByParentId =
                    mapOf(
                        "parent-A" to updatedMetaA,
                        "parent-B" to stableMetaB,
                    )
            }
            waitForIdle()

            onNodeWithText("fresh sync core reply on A", substring = true).assertIsDisplayed()
            assertTrue(
                (probe.messageCardRecompositions["parent-A"] ?: 0) >= 1,
                "parent-A must recompose to display its new reply preview ($pointerInput)",
            )
            assertEquals(
                0,
                probe.messageCardRecompositions["parent-B"] ?: 0,
                "untouched parent-B must have 0 ThreadMessageCardContent recompositions ($pointerInput), got=${probe.messageCardRecompositions}",
            )

            probe.reset()

            // Second update: live edit on parent-A's reply preview.
            runOnIdle {
                val editedMetaA =
                    ThreadReplyMetadata(
                        parentMessageId = "parent-A",
                        threadChannelId = "thread-A",
                        replyCount = 1,
                        unreadReplyCount = 0,
                        firstUnreadReplyMessageId = null,
                        isThreadFollowed = false,
                        inlineReplies =
                            initialThreadRepliesReadModel(
                                replies =
                                    listOf(
                                        ReplyPreview(
                                            messageId = "r-a-1",
                                            seq = 1L,
                                            content = "edited sync core reply on A",
                                            senderId = "u-new-a",
                                            senderType = "human",
                                            senderName = "New Replier",
                                            senderAvatarUrl = null,
                                            createdAt = "2026-12-16T09:05:00Z",
                                            updatedAt = "2026-12-16T09:06:00Z",
                                        ),
                                    ),
                                replyCount = 1,
                                limit = InlineThreadReplyPreviewLimit,
                            ),
                    )
                replyMetadataByParentId =
                    mapOf(
                        "parent-A" to editedMetaA,
                        "parent-B" to stableMetaB,
                    )
            }
            waitForIdle()

            onNodeWithText("edited sync core reply on A", substring = true).assertIsDisplayed()
            assertEquals(
                0,
                probe.messageCardRecompositions["parent-B"] ?: 0,
                "untouched parent-B must keep 0 recompositions across parent-A reply edits ($pointerInput), got=${probe.messageCardRecompositions}",
            )
        }
}
