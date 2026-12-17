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
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActivityLatestRepliesState
import build.raft.app.data.AppLocale
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.LatestMessagePreviousReply
import build.raft.app.data.LatestMessageReplies
import build.raft.app.data.LatestMessageReplierRef
import build.raft.app.data.LatestMessageReplierType
import build.raft.app.data.LatestMessageReplySummary
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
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
 * Robolectric Compose UI tests for `activity_reply_tiers_v0` (`#wg-mobile-sync:#561`,
 * `#proj-workspace:#528`, `botiverse/slock#19414`/`#19417`):
 * - `line=OFF, tiers=ON` hides both line and tiers and keeps exact 56dp 2-line wide row height.
 * - `line=ON, tiers=OFF` renders `ActivityReplyLine` and never `ActivityReplyTiers`.
 * - `line=ON, tiers=ON` renders optional `"N earlier replies"`, `previous` tier above `latest`,
 *   independent unread styling per tier, per-tier timestamps with spoken words in `contentDescription`,
 *   retracted/deleted-for-me/attachment-only states, narrow <380dp 1-line clamping, and 8-locale
 *   + Russian CLDR plural forms.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h600dp-xhdpi")
class ActivityReplyTiersUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val fixedNow = parseRaftTimestampEpochMillisOrNull("2026-07-01T00:10:00.000Z", localOffsetMinutes = 0)!!
    private val fixedTimeContext = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = fixedNow)

    @BeforeTest
    fun setEnglishLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    private fun summary(
        id: String,
        senderName: String?,
        preview: String,
        createdAt: String,
        retracted: Boolean = false,
        senderId: String = "user-$id",
        senderType: LatestMessageReplierType = LatestMessageReplierType.User,
    ): LatestMessageReplySummary =
        LatestMessageReplySummary(
            messageId = MessageId(id),
            senderType = senderType,
            senderId = senderId,
            senderName = senderName,
            preview = preview,
            createdAt = createdAt,
            retracted = retracted,
        )

    private fun tieredReplies(
        count: Int = 5,
        previous: LatestMessagePreviousReply? =
            LatestMessagePreviousReply(
                reply = summary(id = "r4", senderName = "Kirby", preview = "checked the guide", createdAt = "2026-07-01T00:01:00.000Z"),
                unread = false,
            ),
        latest: LatestMessageReplySummary =
            summary(id = "r5", senderName = "Ray", preview = "looks **clean**", createdAt = "2026-07-01T00:08:00.000Z"),
        latestUnread: Boolean = true,
    ): LatestMessageReplies =
        LatestMessageReplies(
            parentMessageId = MessageId("m1"),
            threadChannelId = ChannelId("thread-m1"),
            count = count,
            repliers =
                listOf(
                    LatestMessageReplierRef(latest.senderId, latest.senderType),
                ),
            latest = latest,
            unread = latestUnread,
            previous = previous,
        )

    private fun channelItem(
        latestMessageReplies: LatestMessageReplies? = tieredReplies(),
        lastMessagePreview: String = "Ready for today's launch check",
    ): InboxItem =
        InboxItem(
            key = "channel:launch",
            kind = InboxItemKind.Channel,
            channelId = ChannelId("launch"),
            channelName = "launch",
            unreadCount = 1,
            lastMessageId = MessageId("m1"),
            lastMessageSenderName = "Lagoon",
            lastMessageSenderKind = MemberKind.Agent,
            lastMessagePreview = lastMessagePreview,
            lastMessageAt = "2026-07-01T00:00:00.000Z",
            latestMessageReplies = latestMessageReplies,
        )

    private fun ComposeUiTest.renderRow(
        item: InboxItem,
        context: ActivityConversationListContext,
        scale: RaftScale = RaftScale.Compact,
        width: Dp = 390.dp,
        timeContext: RaftTimeContext? = fixedTimeContext,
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
                        timeContext = timeContext,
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
    fun lineOffWithTiersOnHidesBothAndKeepsLegacyHeightAndLineOnlyRendersReplyLine() {
        runRobolectricComposeUiTest {
            var heightDp = -1
            renderRow(
                item = channelItem(),
                context =
                    ActivityConversationListContext(
                        activityReplyLineEnabled = false,
                        activityReplyTiersEnabled = true,
                    ),
                scale = RaftScale.Wide,
                width = 380.dp,
                onMeasuredHeightDp = { heightDp = it },
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(ActivityReplyTiersTag, useUnmergedTree = true).assertDoesNotExist()
            assertEquals(56, heightDp)
        }

        runRobolectricComposeUiTest {
            renderRow(
                item = channelItem(),
                context =
                    ActivityConversationListContext(
                        activityReplyLineEnabled = true,
                        activityReplyTiersEnabled = false,
                    ),
            )
            onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag(ActivityReplyTiersTag, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun tiersRenderEarlierCountTwoTiersIndependentUnreadAndSpokenTimestamps() = runRobolectricComposeUiTest {
        renderRow(
            item = channelItem(),
            context =
                ActivityConversationListContext(
                    activityReplyLineEnabled = true,
                    activityReplyTiersEnabled = true,
                ),
        )
        onNodeWithTag(ActivityReplyLineTag, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(ActivityReplyTiersTag, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(ActivityReplyTiersUnreadKey, true))
            .assert(SemanticsMatcher.expectValue(ActivityReplyTiersMoreTextKey, "3 earlier replies"))
        onNodeWithTag(ActivityReplyTiersMoreTag, useUnmergedTree = true).assertIsDisplayed()

        val tiers = onAllNodesWithTag(ActivityReplyTierTag, useUnmergedTree = true)
        tiers.assertCountEquals(2)
        // Previous tier (top) is read; latest tier (bottom) is unread.
        tiers[0]
            .assert(SemanticsMatcher.expectValue(ActivityReplyTierUnreadKey, false))
            .assert(SemanticsMatcher.expectValue(ActivityReplyTierTextKey, "Kirby: checked the guide"))
        tiers[1]
            .assert(SemanticsMatcher.expectValue(ActivityReplyTierUnreadKey, true))
            .assert(SemanticsMatcher.expectValue(ActivityReplyTierTextKey, "Ray: looks clean"))

        val times = onAllNodesWithTag(ActivityReplyTierTimeTag, useUnmergedTree = true)
        times.assertCountEquals(2)
        times[0]
            .assert(SemanticsMatcher.expectValue(ActivityReplyTierTimeShownKey, "9m"))
            .assertContentDescriptionEquals("9 minutes ago")
        times[1]
            .assert(SemanticsMatcher.expectValue(ActivityReplyTierTimeShownKey, "2m"))
            .assertContentDescriptionEquals("2 minutes ago")
    }

    @Test
    fun edgeCountsCappedMutedSeenAndPreviousSpecialStatesRenderCorrectly() {
        // 1 reply -> 1 tier, no "earlier replies" node.
        runRobolectricComposeUiTest {
            renderRow(
                item = channelItem(latestMessageReplies = tieredReplies(count = 1, previous = null)),
                context = ActivityConversationListContext(activityReplyLineEnabled = true, activityReplyTiersEnabled = true),
            )
            onNodeWithTag(ActivityReplyTiersMoreTag, useUnmergedTree = true).assertDoesNotExist()
            onAllNodesWithTag(ActivityReplyTierTag, useUnmergedTree = true).assertCountEquals(1)
        }

        // 2 replies with previous -> 2 tiers, no "earlier replies" node.
        runRobolectricComposeUiTest {
            renderRow(
                item = channelItem(latestMessageReplies = tieredReplies(count = 2)),
                context = ActivityConversationListContext(activityReplyLineEnabled = true, activityReplyTiersEnabled = true),
            )
            onNodeWithTag(ActivityReplyTiersMoreTag, useUnmergedTree = true).assertDoesNotExist()
            onAllNodesWithTag(ActivityReplyTierTag, useUnmergedTree = true).assertCountEquals(2)
        }

        // Cap 1000 with previous -> "998+ earlier replies"; muted suppresses unread on both tiers.
        runRobolectricComposeUiTest {
            val bothUnread =
                tieredReplies(
                    count = 1000,
                    previous =
                        LatestMessagePreviousReply(
                            reply = summary(id = "r4", senderName = "Kirby", preview = "", createdAt = "2026-07-01T00:01:00.000Z", retracted = true),
                            unread = true,
                        ),
                    latest = summary(id = "r5", senderName = "Ray", preview = "", createdAt = "2026-07-01T00:08:00.000Z", retracted = false),
                    latestUnread = true,
                )
            renderRow(
                item = channelItem(latestMessageReplies = bothUnread),
                context =
                    ActivityConversationListContext(
                        activityReplyLineEnabled = true,
                        activityReplyTiersEnabled = true,
                        mutedChannelIds = setOf("launch"),
                    ),
            )
            onNodeWithTag(ActivityReplyTiersTag, useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(ActivityReplyTiersUnreadKey, false))
                .assert(SemanticsMatcher.expectValue(ActivityReplyTiersMoreTextKey, "998+ earlier replies"))
            val tiers = onAllNodesWithTag(ActivityReplyTierTag, useUnmergedTree = true)
            tiers[0]
                .assert(SemanticsMatcher.expectValue(ActivityReplyTierUnreadKey, false))
                .assert(SemanticsMatcher.expectValue(ActivityReplyTierTextKey, "Kirby: This message was retracted."))
            // Attachment-only latest omits trailing colon.
            tiers[1]
                .assert(SemanticsMatcher.expectValue(ActivityReplyTierUnreadKey, false))
                .assert(SemanticsMatcher.expectValue(ActivityReplyTierTextKey, "Ray"))
        }

        // Cap 1000 without previous -> "999+ earlier replies".
        runRobolectricComposeUiTest {
            renderRow(
                item = channelItem(latestMessageReplies = tieredReplies(count = 1000, previous = null)),
                context =
                    ActivityConversationListContext(
                        activityReplyLineEnabled = true,
                        activityReplyTiersEnabled = true,
                    ),
            )
            onNodeWithTag(ActivityReplyTiersTag, useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(ActivityReplyTiersMoreTextKey, "999+ earlier replies"))
        }

        // Deleted-for-me on previous hides sender and renders hidden placeholder only.
        runRobolectricComposeUiTest {
            val hiddenState =
                ActivityLatestRepliesState()
                    .applyMessageHiddenForMe(MessageId("r4"))
                    .markSeen(MessageId("m1"), "2026-07-01T00:08:00.000Z")
            renderRow(
                item = channelItem(),
                context =
                    ActivityConversationListContext(
                        activityReplyLineEnabled = true,
                        activityReplyTiersEnabled = true,
                        latestRepliesState = hiddenState,
                    ),
            )
            onNodeWithTag(ActivityReplyTiersTag, useUnmergedTree = true)
                .assert(SemanticsMatcher.expectValue(ActivityReplyTiersUnreadKey, false))
            val tiers = onAllNodesWithTag(ActivityReplyTierTag, useUnmergedTree = true)
            tiers[0].assert(SemanticsMatcher.expectValue(ActivityReplyTierTextKey, "You deleted this message (only for you)"))
            tiers[1].assert(SemanticsMatcher.expectValue(ActivityReplyTierUnreadKey, false))
        }
    }

    @Test
    fun narrowWideListClampsBothTiersToSingleLine() = runRobolectricComposeUiTest {
        val longPrev =
            "Earlier reply text that is intentionally very long so it would wrap across multiple lines unless clamped to a single line."
        val longLatest =
            "Latest reply text that is also intentionally very long so it would wrap across multiple lines unless clamped to a single line."
        renderRow(
            item =
                channelItem(
                    lastMessagePreview = "Parent message long enough to wrap onto two lines in a narrow 320dp Activity list.",
                    latestMessageReplies =
                        tieredReplies(
                            previous =
                                LatestMessagePreviousReply(
                                    reply = summary(id = "r4", senderName = "Kirby", preview = longPrev, createdAt = "2026-07-01T00:01:00.000Z"),
                                    unread = false,
                                ),
                            latest = summary(id = "r5", senderName = "Ray", preview = longLatest, createdAt = "2026-07-01T00:08:00.000Z"),
                        ),
                ),
            context = ActivityConversationListContext(activityReplyLineEnabled = true, activityReplyTiersEnabled = true),
            scale = RaftScale.Wide,
            width = 320.dp,
        )
        val tiers = onAllNodesWithTag(ActivityReplyTierTag, useUnmergedTree = true)
        tiers.assertCountEquals(2)
        tiers[0].assert(SemanticsMatcher.expectValue(ActivityReplyTierLineCountKey, 1))
        tiers[1].assert(SemanticsMatcher.expectValue(ActivityReplyTierLineCountKey, 1))
    }

    @Test
    fun allEightLocalesAndRussianPluralsRenderExpectedEarlierRepliesCopy() {
        val localeCases =
            listOf(
                Triple(AppLocale.English, 3, "1 earlier reply"),
                Triple(AppLocale.English, 5, "3 earlier replies"),
                Triple(AppLocale.English, 1000, "998+ earlier replies"),
                Triple(AppLocale.Spanish, 3, "1 respuesta más"),
                Triple(AppLocale.Spanish, 5, "3 respuestas más"),
                Triple(AppLocale.Spanish, 1000, "998+ respuestas más"),
                Triple(AppLocale.Japanese, 5, "ほか 3 件の返信"),
                Triple(AppLocale.Japanese, 1000, "ほか 998+ 件の返信"),
                Triple(AppLocale.Korean, 5, "답글 3개 더 있음"),
                Triple(AppLocale.Korean, 1000, "답글 998+개 더 있음"),
                Triple(AppLocale.BrazilianPortuguese, 3, "mais 1 resposta"),
                Triple(AppLocale.BrazilianPortuguese, 5, "mais 3 respostas"),
                Triple(AppLocale.BrazilianPortuguese, 1000, "mais 998+ respostas"),
                Triple(AppLocale.Russian, 3, "ещё 1 ответ"),
                Triple(AppLocale.Russian, 5, "ещё 3 ответа"),
                Triple(AppLocale.Russian, 7, "ещё 5 ответов"),
                Triple(AppLocale.Russian, 23, "ещё 21 ответ"),
                Triple(AppLocale.Russian, 1000, "ещё 998+ ответов"),
                Triple(AppLocale.SimplifiedChinese, 5, "还有 3 条回复"),
                Triple(AppLocale.SimplifiedChinese, 1000, "还有 998+ 条回复"),
                Triple(AppLocale.TraditionalChinese, 5, "還有 3 則回覆"),
                Triple(AppLocale.TraditionalChinese, 1000, "還有 998+ 則回覆"),
            )
        localeCases.forEach { (locale, totalCount, expectedMore) ->
            runRobolectricComposeUiTest {
                StringDesc.localeType = locale.stringDescLocaleType
                renderRow(
                    item = channelItem(latestMessageReplies = tieredReplies(count = totalCount)),
                    context = ActivityConversationListContext(activityReplyLineEnabled = true, activityReplyTiersEnabled = true),
                )
                onNodeWithTag(ActivityReplyTiersTag, useUnmergedTree = true)
                    .assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(ActivityReplyTiersMoreTextKey, expectedMore))
            }
        }
    }
}
