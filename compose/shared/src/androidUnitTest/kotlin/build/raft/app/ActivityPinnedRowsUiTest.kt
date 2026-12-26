@file:OptIn(build.raft.app.RaftCoreInternalApi::class, androidx.compose.ui.test.ExperimentalTestApi::class)

package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActivityPinPlace
import build.raft.app.data.AppLocale
import build.raft.app.data.ChannelLoungeAgent
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.LatestMessagePreviousReply
import build.raft.app.data.LatestMessageReplies
import build.raft.app.data.LatestMessageReplierRef
import build.raft.app.data.LatestMessageReplierType
import build.raft.app.data.LatestMessageReplySummary
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.activityPinPlaceholderItem
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.math.roundToInt
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Robolectric Compose UI tests for `#triage:#1033` (`botiverse/slock#20217`,
 * `botiverse/raft-design#1745`):
 * - Pinned rows reuse the exact ordinary Activity row layout and height (no compact row).
 * - Earlier-day pinned rows (and reply tiers inside them) show short dates at rest ("Nov 4",
 *   "2025-10-21", localized across locales) even under a fine pointer, while `< 1h` stays minutes
 *   and today stays hours, with spoken words preserved in `contentDescription`.
 * - Placeholder pins (channel, DM, thread, task, object) show name, marks, and place (for
 *   threads/tasks without trailing middot), with zero timestamp and zero message/fallback text.
 * - Hovering a pinned row under a fine pointer reveals only Done, never a Pin button.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h600dp-xhdpi")
class ActivityPinnedRowsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    // 2026-11-05T12:00:00Z (Thursday).
    private val fixedNow = parseRaftTimestampEpochMillisOrNull("2026-11-05T12:00:00Z", localOffsetMinutes = 0)!!
    private val fixedTimeContext = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = fixedNow, timeFormat = "24h")

    @BeforeTest
    fun setEnglishLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun pinnedRowMatchesRegularRowHeightAndContentAndShowsOnlyDoneOnFineHover() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val item =
            InboxItem(
                key = "channel:launch",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("launch"),
                channelName = "launch",
                unreadCount = 2,
                lastMessageSenderName = "Lagoon",
                lastMessageSenderKind = MemberKind.Agent,
                lastMessagePreview = "Staging check is green.",
                lastMessageAt = "2026-11-05T11:45:00Z",
            )
        var regularHeightDp = -1
        var pinnedHeightDp = -1
        setContent {
            val density = LocalDensity.current.density
            RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact, pointerInput = RaftPointerInput.Fine) {
                Column(Modifier.width(390.dp)) {
                    Box(Modifier.onSizeChanged { regularHeightDp = (it.height / density).roundToInt() }) {
                        ActivityConversationListRow(
                            item = item,
                            model = item.activityConversationRowModel(ActivityConversationListContext(), InboxFilter.All),
                            divider = false,
                            selected = false,
                            timeContext = fixedTimeContext,
                            agentStatusResolver = EmptyRaftAgentStatusResolver,
                            canMarkDone = true,
                            openGestureKey = "regular:${item.key}",
                            captureMenuAnchor = false,
                            onOpen = {},
                            onOpenMenu = {},
                            onRowDone = {},
                        )
                    }
                    Box(Modifier.onSizeChanged { pinnedHeightDp = (it.height / density).roundToInt() }) {
                        ActivityConversationListRow(
                            item = item,
                            model = item.activityConversationRowModel(ActivityConversationListContext(), InboxFilter.All),
                            divider = false,
                            selected = false,
                            timeContext = fixedTimeContext,
                            agentStatusResolver = EmptyRaftAgentStatusResolver,
                            canMarkDone = true,
                            openGestureKey = "pinned:${item.key}",
                            captureMenuAnchor = false,
                            onOpen = {},
                            onOpenMenu = {},
                            onRowDone = {},
                            dated = true,
                        )
                    }
                    // Hovering a pinned row under a fine pointer reveals only Done, never a Pin button.
                    ActivityConversationListRow(
                        item = item,
                        model = item.activityConversationRowModel(ActivityConversationListContext(), InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "pinned-hover:${item.key}",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        onRowDone = {},
                        hoverPreview = true,
                        dated = true,
                    )
                }
            }
        }
        waitForIdle()
        assertEquals(regularHeightDp, pinnedHeightDp, "pinned row must match regular row height")
        onAllNodesWithTag(ActivityRowDoneTag, useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithTag(ActivityConversationTimeTag, useUnmergedTree = true).assertCountEquals(3)
        onAllNodesWithText("Staging check is green.", substring = true, useUnmergedTree = true).assertCountEquals(3)
    }

    @Test
    fun datedPinnedRowShowsShortDateAtRestAndReplyTiersFollowDatedRule() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val replies =
            LatestMessageReplies(
                parentMessageId = MessageId("m-older"),
                threadChannelId = ChannelId("th-older"),
                count = 2,
                repliers = listOf(LatestMessageReplierRef("u-1", LatestMessageReplierType.User)),
                previous =
                    LatestMessagePreviousReply(
                        reply =
                            LatestMessageReplySummary(
                                messageId = MessageId("r-old-year"),
                                senderType = LatestMessageReplierType.User,
                                senderId = "u-1",
                                senderName = "Kirby",
                                preview = "archived note",
                                createdAt = "2025-10-21T09:05:00Z",
                            ),
                        unread = false,
                    ),
                latest =
                    LatestMessageReplySummary(
                        messageId = MessageId("r-yesterday"),
                        senderType = LatestMessageReplierType.User,
                        senderId = "u-2",
                        senderName = "Maya",
                        preview = "ready now",
                        createdAt = "2026-11-04T17:20:00Z",
                    ),
                unread = false,
            )
        val olderPinned =
            InboxItem(
                key = "channel:older",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("older"),
                channelName = "older",
                unreadCount = 0,
                lastMessageId = MessageId("m-older"),
                lastMessageSenderName = "Volta",
                lastMessageSenderKind = MemberKind.Agent,
                lastMessagePreview = "Build shipped.",
                lastMessageAt = "2026-11-04T17:20:00Z",
                latestMessageReplies = replies,
            )
        val regularOlder = olderPinned.copy(key = "channel:regular-older", latestMessageReplies = null)
        val recentAcrossMidnight =
            InboxItem(
                key = "channel:midnight",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("midnight"),
                channelName = "midnight",
                lastMessageSenderName = "Otto",
                lastMessageSenderKind = MemberKind.Agent,
                lastMessagePreview = "Just landed.",
                lastMessageAt = "2026-11-04T23:58:00Z",
            )
        val todayHoursPinned =
            InboxItem(
                key = "channel:today-hours",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("today-hours"),
                channelName = "today-hours",
                lastMessageSenderName = "Otto",
                lastMessageSenderKind = MemberKind.Agent,
                lastMessagePreview = "Earlier today.",
                lastMessageAt = "2026-11-05T10:00:00Z",
            )
        val midnightContext =
            RaftTimeContext(
                localOffsetMinutes = 0,
                nowEpochMillis = parseRaftTimestampEpochMillisOrNull("2026-11-05T00:04:00Z", localOffsetMinutes = 0)!!,
                timeFormat = "24h",
            )
        val context = ActivityConversationListContext(activityReplyLineEnabled = true)
        setContent {
            RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact, pointerInput = RaftPointerInput.Fine) {
                Column(Modifier.width(390.dp)) {
                    ActivityConversationListRow(
                        item = olderPinned,
                        model = olderPinned.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "pinned:older",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        dated = true,
                        modifier = Modifier.testTag("row-pinned-older"),
                    )
                    ActivityConversationListRow(
                        item = regularOlder,
                        model = regularOlder.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "regular:older",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        dated = false,
                        modifier = Modifier.testTag("row-regular-older"),
                    )
                    ActivityConversationListRow(
                        item = recentAcrossMidnight,
                        model = recentAcrossMidnight.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = midnightContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "pinned:midnight",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        dated = true,
                        modifier = Modifier.testTag("row-pinned-midnight"),
                    )
                    ActivityConversationListRow(
                        item = todayHoursPinned,
                        model = todayHoursPinned.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "pinned:today-hours",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        dated = true,
                        modifier = Modifier.testTag("row-pinned-today-hours"),
                    )
                }
            }
        }
        waitForIdle()
        val timestamps = onAllNodesWithTag(ActivityConversationTimeTag, useUnmergedTree = true)
        timestamps.assertCountEquals(4)
        // Pinned older row: short date visible at rest even under fine pointer, spoken words unchanged.
        timestamps[0]
            .assert(SemanticsMatcher.expectValue(ActivityConversationTimeShownKey, "Nov 4"))
            .assert(SemanticsMatcher.expectValue(ActivityConversationTimeVisibleKey, true))
            .assertContentDescriptionEquals("yesterday at 17:20")
        // Regular older row: clock hidden at rest under fine pointer.
        timestamps[1]
            .assert(SemanticsMatcher.expectValue(ActivityConversationTimeShownKey, "17:20"))
            .assert(SemanticsMatcher.expectValue(ActivityConversationTimeVisibleKey, false))
        // Pinned row under 1 hour old (even across midnight): stays relative minutes.
        timestamps[2]
            .assert(SemanticsMatcher.expectValue(ActivityConversationTimeShownKey, "6m"))
            .assert(SemanticsMatcher.expectValue(ActivityConversationTimeVisibleKey, true))
        // Pinned row from earlier today (>= 1h): stays relative hours.
        timestamps[3]
            .assert(SemanticsMatcher.expectValue(ActivityConversationTimeShownKey, "2h"))
            .assert(SemanticsMatcher.expectValue(ActivityConversationTimeVisibleKey, true))

        // Reply tiers inside the pinned row follow dated = true (earlier year ISO, same year short date).
        val replyTimes = onAllNodesWithTag(ActivityReplyTierTimeTag, useUnmergedTree = true)
        replyTimes.assertCountEquals(2)
        replyTimes[0].assert(SemanticsMatcher.expectValue(ActivityReplyTierTimeShownKey, "2025-10-21"))
        replyTimes[1]
            .assert(SemanticsMatcher.expectValue(ActivityReplyTierTimeShownKey, "Nov 4"))
            .assertContentDescriptionEquals("yesterday at 17:20")
    }

    @Test
    fun datedPinnedRowShortDateLocalizesInChineseAndJapanese() {
        val olderPinned =
            InboxItem(
                key = "channel:older",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("older"),
                channelName = "older",
                lastMessageSenderName = "Volta",
                lastMessageSenderKind = MemberKind.Agent,
                lastMessagePreview = "Build shipped.",
                lastMessageAt = "2026-11-04T17:20:00Z",
            )
        listOf(
            AppLocale.SimplifiedChinese to "11月4日",
            AppLocale.Japanese to "11月4日",
        ).forEach { (locale, expected) ->
            runRobolectricComposeUiTest {
                RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
                StringDesc.localeType = locale.stringDescLocaleType
                setContent {
                    RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact) {
                        Box(Modifier.width(390.dp)) {
                            ActivityConversationListRow(
                                item = olderPinned,
                                model = olderPinned.activityConversationRowModel(ActivityConversationListContext(), InboxFilter.All),
                                divider = false,
                                selected = false,
                                timeContext = fixedTimeContext,
                                agentStatusResolver = EmptyRaftAgentStatusResolver,
                                canMarkDone = true,
                                openGestureKey = "pinned:locale",
                                captureMenuAnchor = false,
                                onOpen = {},
                                onOpenMenu = {},
                                dated = true,
                            )
                        }
                    }
                }
                waitForIdle()
                onNodeWithTag(ActivityConversationTimeTag, useUnmergedTree = true)
                    .assert(SemanticsMatcher.expectValue(ActivityConversationTimeShownKey, expected))
            }
        }
    }

    @Test
    fun placeholderPinsOmitTimestampAndMessageLineAcrossAllKinds() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val channelPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "channel",
                        channelId = "ch-quiet",
                        channelName = "quiet-room",
                        channelType = "channel",
                    )
                )
            )
        val taskPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "task",
                        threadChannelId = "th-task-1",
                        parentChannelId = "ch-launch",
                        parentChannelName = "launch",
                        parentChannelType = "channel",
                        title = "Ship Activity Pins",
                        taskId = "task-78",
                        taskNumber = 78,
                        taskStatus = "in_progress",
                    )
                )
            )
        val threadPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "thread",
                        threadChannelId = "th-quiet-1",
                        parentChannelId = "ch-customers",
                        parentChannelName = "customers",
                        parentChannelType = "channel",
                        title = "Bluebird renewal",
                    )
                )
            )
        val objectPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "object",
                        objectKind = "artifact",
                        objectId = "art-quiet",
                        summary =
                            buildJsonObject {
                                put("id", "art-quiet")
                                put("url", "https://raft.build/a/art-quiet")
                                put("title", "Q4 Launch Plan")
                                put("kind", "markdown")
                                put("version", 2)
                                put("pinned", false)
                                put("latestVersion", 2)
                                put(
                                    "author",
                                    buildJsonObject {
                                        put("type", "user")
                                        put("id", "user-1")
                                        put("name", "kirby")
                                        put("displayName", "Kirby")
                                    },
                                )
                                put("createdAt", "2026-10-01T00:00:00Z")
                                put("updatedAt", "2026-10-02T00:00:00Z")
                                put("commentCount", 0)
                                put(
                                    "home",
                                    buildJsonObject {
                                        put("kind", "server")
                                        put("label", "Raft")
                                    },
                                )
                            },
                    )
                )
            )
        val untitledObjectPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "object",
                        objectKind = "artifact",
                        objectId = "art-untitled",
                        summary = null,
                    )
                )
            )
        val context = ActivityConversationListContext(mutedChannelIds = setOf("ch-quiet"))
        setContent {
            RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact) {
                Column(Modifier.width(390.dp)) {
                    listOf(
                        channelPlaceholder,
                        taskPlaceholder,
                        threadPlaceholder,
                        objectPlaceholder,
                        untitledObjectPlaceholder,
                    ).forEach { item ->
                        ActivityConversationListRow(
                            item = item,
                            model = item.activityConversationRowModel(context, InboxFilter.All),
                            divider = false,
                            selected = false,
                            timeContext = fixedTimeContext,
                            agentStatusResolver = EmptyRaftAgentStatusResolver,
                            canMarkDone = true,
                            openGestureKey = "pinned:${item.key}",
                            captureMenuAnchor = false,
                            onOpen = {},
                            onOpenMenu = {},
                            dated = true,
                            placeholder = true,
                        )
                    }
                }
            }
        }
        waitForIdle()
        // Zero timestamps across all 5 placeholder pins.
        onAllNodesWithTag(ActivityConversationTimeTag, useUnmergedTree = true).assertCountEquals(0)
        // Names shown for all 5.
        onNodeWithText("quiet-room", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Ship Activity Pins", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Bluebird renewal", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Q4 Launch Plan", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Untitled Artifact", useUnmergedTree = true).assertIsDisplayed()
        // Thread & task placeholders show place without trailing middot.
        onNodeWithText("#launch:#78", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("#customers", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("#customers ·", substring = true, useUnmergedTree = true).assertDoesNotExist()
        // Never fabricate fallback / deleted-message / synthetic object event text.
        onNodeWithText("Conversation update", substring = true, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Thread update", substring = true, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("You deleted this message", substring = true, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("updated it", substring = true, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("published", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun dmDmThreadLoungeAndWideTaskPlaceholderPinsKeepSemanticsAndStatusWords() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val dmPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "dm",
                        channelId = "dm-alice",
                        channelName = "alice",
                        channelType = "dm",
                    )
                )
            )
        val dmThreadPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "thread",
                        threadChannelId = "th-dm-alice",
                        parentChannelId = "dm-alice",
                        parentChannelName = "alice",
                        parentChannelType = "dm",
                        title = "Private follow-up",
                    )
                )
            )
        val loungeChannelPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "channel",
                        channelId = "ch-lounge-scout",
                        channelName = "_lounge-scout",
                        channelType = "channel",
                        loungeAgent = ChannelLoungeAgent(id = "agent-scout", name = "Scout", displayName = "Scout"),
                    )
                )
            )
        val wideTaskPlaceholder =
            assertNotNull(
                activityPinPlaceholderItem(
                    ActivityPinPlace(
                        kind = "task",
                        threadChannelId = "th-wide-task",
                        parentChannelId = "ch-ops",
                        parentChannelName = "ops",
                        parentChannelType = "channel",
                        title = "Keep status words on wide placeholder",
                        taskId = "task-7",
                        taskNumber = 7,
                        taskStatus = "in_progress",
                    )
                )
            )
        val context =
            ActivityConversationListContext(
                dmPeersByChannelId =
                    mapOf(
                        "dm-alice" to
                            ActivityConversationDmPeer(
                                peerId = "user-alice",
                                peerIsAgent = false,
                                avatarWireValue = null,
                                displayName = "Alice",
                                activityMuted = false,
                            )
                    ),
            )
        setContent {
            RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Wide, pointerInput = RaftPointerInput.Fine) {
                Column(Modifier.width(340.dp)) {
                    ActivityConversationListRow(
                        item = dmPlaceholder,
                        model = dmPlaceholder.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "pinned:dm",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        dated = true,
                        placeholder = true,
                    )
                    ActivityConversationListRow(
                        item = dmThreadPlaceholder,
                        model = dmThreadPlaceholder.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "pinned:dm-thread",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        dated = true,
                        placeholder = true,
                        modifier = Modifier.testTag("row-dm-thread-placeholder"),
                    )
                    ActivityConversationListRow(
                        item = loungeChannelPlaceholder,
                        model = loungeChannelPlaceholder.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "pinned:lounge",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        dated = true,
                        placeholder = true,
                    )
                    ActivityConversationListRow(
                        item = wideTaskPlaceholder,
                        model = wideTaskPlaceholder.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = "pinned:wide-task",
                        captureMenuAnchor = false,
                        onOpen = {},
                        onOpenMenu = {},
                        dated = true,
                        placeholder = true,
                    )
                }
            }
        }
        waitForIdle()
        onAllNodesWithTag(ActivityConversationTimeTag, useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText("Alice", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Private follow-up", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Scout's Lounge", useUnmergedTree = true).assertIsDisplayed()
        // Wide task placeholder keeps its status badge words instead of collapsing to a pixel.
        onNodeWithText("#ops:#7", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("In progress", useUnmergedTree = true).assertIsDisplayed()
        // DM-thread placeholder keeps both title and "@Alice" in merged text semantics (not shadowing title via contentDescription).
        val dmThreadMergedNode = onNodeWithText("Private follow-up").fetchSemanticsNode()
        val mergedTexts = dmThreadMergedNode.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        val mergedDescriptions = dmThreadMergedNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertTrue("Private follow-up" in mergedTexts, "title must stay in merged Text ($mergedTexts)")
        assertTrue("@Alice" in mergedTexts, "DM peer must stay in merged Text ($mergedTexts)")
        assertFalse("@Alice" in mergedDescriptions, "DM peer must not shadow title in ContentDescription ($mergedDescriptions)")
    }
}
