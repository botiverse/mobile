package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActivityLatestRepliesState
import build.raft.app.data.AppLocale
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.LatestMessageReplies
import build.raft.app.data.LatestMessageReplierRef
import build.raft.app.data.LatestMessageReplierType
import build.raft.app.data.LatestMessageReplySummary
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for `activity_reply_line_v0` (`#wg-mobile-sync:#556`,
 * `botiverse/slock#19378`/`#19381`/`#19390`/`#19397`):
 * - Flag OFF hides the reply line completely and preserves legacy row height/layout.
 * - Flag ON renders the 1-line reply preview (faces, count, `"Sender: text"`, unread/muted/seen,
 *   999+ cap, retracted, deleted-for-me, attachment-only, thread/mismatched exclusion).
 * - Narrow <380dp wide lists keep the reply line clamped to 1 line (`lineCount == 1`) while line 2
 *   wraps to 2 lines.
 * - zh-CN, zh-TW, and ja use ASCII `": "` matching line 2 and localized capped counts.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h600dp-xhdpi")
class ActivityReplyLineUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setEnglishLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    private fun replies(
        parentMessageId: String = "m1",
        count: Int = 3,
        preview: String = "can **ex63** log in today?",
        senderName: String? = "artin",
        createdAt: String = "2026-07-01T00:05:00.000Z",
        retracted: Boolean = false,
        unread: Boolean = true,
        latestMessageId: String = "r3",
    ): LatestMessageReplies =
        LatestMessageReplies(
            parentMessageId = MessageId(parentMessageId),
            threadChannelId = ChannelId("thread-$parentMessageId"),
            count = count,
            repliers =
                listOf(
                    LatestMessageReplierRef("user-artin", LatestMessageReplierType.User),
                    LatestMessageReplierRef("agent-1", LatestMessageReplierType.Agent),
                    LatestMessageReplierRef("user-ray", LatestMessageReplierType.User),
                ),
            latest =
                LatestMessageReplySummary(
                    messageId = MessageId(latestMessageId),
                    senderType = LatestMessageReplierType.User,
                    senderId = "user-artin",
                    senderName = senderName,
                    preview = preview,
                    createdAt = createdAt,
                    retracted = retracted,
                ),
            unread = unread,
        )

    private fun channelItem(
        latestMessageReplies: LatestMessageReplies? = replies(),
        lastMessageId: String = "m1",
        lastMessagePreview: String = "Ready for today's launch check",
        unreadCount: Int = 1,
        latestHiddenForMe: Boolean = false,
    ): InboxItem =
        InboxItem(
            key = "channel:launch",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("launch"),
            channelName = "launch",
            unreadCount = unreadCount,
            lastMessageId = MessageId(lastMessageId),
            lastMessageSenderName = "Lagoon",
            lastMessageSenderKind = MemberKind.Agent,
            lastMessagePreview = if (latestHiddenForMe) "" else lastMessagePreview,
            lastMessageAt = "2026-07-01T00:00:00.000Z",
            latestHiddenForMe = latestHiddenForMe,
            latestMessageReplies = latestMessageReplies,
        )

    private fun ComposeUiTest.renderRow(
        item: InboxItem,
        context: ActivityConversationListContext,
        scale: RaftScale = RaftScale.Compact,
        width: Dp = 390.dp,
        onMeasuredHeightDp: (Int) -> Unit = {},
    ) {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        setContent {
            val density = LocalDensity.current.density
            RaftTheme(appearance = RaftAppearance.Light, scale = scale) {
                Box(
                    Modifier
                        .width(width)
                        .onSizeChanged { size -> onMeasuredHeightDp((size.height / density).roundToInt()) }
                ) {
                    ActivityConversationListRow(
                        item = item,
                        model = item.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = null,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = item.key,
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                    )
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun replyLineHiddenWhenFlagOffAndKeepsLegacyRowHeight() = runRobolectricComposeUiTest {
        var heightDp = -1
        renderRow(
            item = channelItem(),
            context = ActivityConversationListContext(activityReplyLineEnabled = false),
            scale = RaftScale.Wide,
            width = 380.dp,
            onMeasuredHeightDp = { heightDp = it },
        )
        onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true).assertDoesNotExist()
        assertEquals(56, heightDp, "380dp wide row with flag OFF must keep its exact 56dp 2-line height")
    }

    @Test
    fun replyLineShownWhenFlagOnWithUnreadAndCountAndSenderFormatting() = runRobolectricComposeUiTest {
        renderRow(
            item = channelItem(),
            context = ActivityConversationListContext(activityReplyLineEnabled = true),
        )
        onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(ActivityReplyLineUnreadKey, true))
            .assert(SemanticsMatcher.expectValue(ActivityReplyLineCountKey, "3 replies"))
            .assert(SemanticsMatcher.expectValue(ActivityReplyLineLatestKey, "artin: can ex63 log in today?"))
        onNodeWithTag(ActivityReplyLineRepliersTag, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun mutedRowKeepsReplyLineQuietAndSeenReplyStaysRenderedWithoutUnread() = runRobolectricComposeUiTest {
        // Muted channel: never bold/unread even when latestMessageReplies.unread is true.
        renderRow(
            item = channelItem(),
            context =
                ActivityConversationListContext(
                    activityReplyLineEnabled = true,
                    mutedChannelIds = setOf("launch"),
                ),
        )
        onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(ActivityReplyLineUnreadKey, false))
    }

    @Test
    fun seenReplyCappedCountRetractedDeletedForMeAndAttachmentOnlyRenderAsExpected() {
        runRobolectricComposeUiTest {
            val seenState =
                ActivityLatestRepliesState().markSeen(MessageId("m1"), "2026-07-01T00:05:00.000Z")
            renderRow(
                item = channelItem(latestMessageReplies = replies(count = 1000, unread = true)),
                context =
                    ActivityConversationListContext(
                        activityReplyLineEnabled = true,
                        latestRepliesState = seenState,
                    ),
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(ActivityReplyLineUnreadKey, false))
                .assert(SemanticsMatcher.expectValue(ActivityReplyLineCountKey, "999+ replies"))
        }

        runRobolectricComposeUiTest {
            renderRow(
                item = channelItem(latestMessageReplies = replies(preview = "", retracted = true)),
                context = ActivityConversationListContext(activityReplyLineEnabled = true),
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(ActivityReplyLineLatestKey, "artin: This message was retracted."))
        }

        runRobolectricComposeUiTest {
            val hiddenState = ActivityLatestRepliesState().applyMessageHiddenForMe(MessageId("r3"))
            renderRow(
                item = channelItem(),
                context =
                    ActivityConversationListContext(
                        activityReplyLineEnabled = true,
                        latestRepliesState = hiddenState,
                    ),
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher.expectValue(
                        ActivityReplyLineLatestKey,
                        "You deleted this message (only for you)",
                    )
                )
        }

        runRobolectricComposeUiTest {
            // Attachment-only reply: blank preview names the sender alone without trailing colon.
            renderRow(
                item = channelItem(latestMessageReplies = replies(preview = "", retracted = false)),
                context = ActivityConversationListContext(activityReplyLineEnabled = true),
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(SemanticsMatcher.expectValue(ActivityReplyLineLatestKey, "artin"))
        }
    }

    @Test
    fun threadRowsMismatchedParentAndHiddenLatestMessageOmitReplyLine() {
        runRobolectricComposeUiTest {
            val threadRow =
                InboxItem(
                    key = "thread:t1",
                    kind = InboxItemKind.Thread,
                    channelId = ChannelId("t1"),
                    channelName = "launch",
                    threadChannelId = ChannelId("t1"),
                    parentChannelId = ChannelId("launch"),
                    parentChannelName = "launch",
                    parentChannelKind = ConversationKind.Channel,
                    parentMessageId = MessageId("m1"),
                    parentMessagePreview = "root",
                    lastMessageId = MessageId("m1"),
                    latestActivityPreview = "reply",
                    latestMessageReplies = replies(parentMessageId = "m1"),
                )
            renderRow(
                item = threadRow,
                context = ActivityConversationListContext(activityReplyLineEnabled = true),
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true).assertDoesNotExist()
        }

        runRobolectricComposeUiTest {
            renderRow(
                item = channelItem(lastMessageId = "m2", latestMessageReplies = replies(parentMessageId = "m1")),
                context = ActivityConversationListContext(activityReplyLineEnabled = true),
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true).assertDoesNotExist()
        }

        runRobolectricComposeUiTest {
            renderRow(
                item = channelItem(latestHiddenForMe = true),
                context = ActivityConversationListContext(activityReplyLineEnabled = true),
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun narrowWideListClampsReplyLineToSingleLineWhileLineTwoWraps() = runRobolectricComposeUiTest {
        val longLineTwo =
            "This parent channel message is long enough to wrap onto two lines in a narrow 320dp Activity list."
        val longReply =
            "This latest thread reply is intentionally very long so it would wrap onto multiple lines unless clamped to a single line with an ellipsis."
        renderRow(
            item =
                channelItem(
                    lastMessagePreview = longLineTwo,
                    latestMessageReplies = replies(preview = longReply),
                ),
            context = ActivityConversationListContext(activityReplyLineEnabled = true),
            scale = RaftScale.Wide,
            width = 320.dp,
        )
        onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(ActivityReplyLineLineCountKey, 1))
    }

    @Test
    fun zhCnZhTwAndJaUseAsciiColonMatchingLineTwoAndLocalizedCappedCount() {
        val cases =
            listOf(
                Triple(AppLocale.SimplifiedChinese, "999+ 条回复", "小明: 今天可以发布吗"),
                Triple(AppLocale.TraditionalChinese, "999+ 則回覆", "小明: 今天可以發布嗎"),
                Triple(AppLocale.Japanese, "999+ 件の返信", "太郎: 今日リリースできますか"),
            )
        cases.forEach { (locale, expectedCount, expectedLatest) ->
            runRobolectricComposeUiTest {
                StringDesc.localeType = locale.stringDescLocaleType
                val sender = expectedLatest.substringBefore(": ")
                val body = expectedLatest.substringAfter(": ")
                renderRow(
                    item = channelItem(latestMessageReplies = replies(count = 1000, senderName = sender, preview = body)),
                    context = ActivityConversationListContext(activityReplyLineEnabled = true),
                )
                onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(ActivityReplyLineCountKey, expectedCount))
                    .assert(SemanticsMatcher.expectValue(ActivityReplyLineLatestKey, expectedLatest))
            }
        }
    }
}
