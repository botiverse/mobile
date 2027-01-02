package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.RaftMemberModelLabelResolver
import build.raft.app.members.authorFacts
import build.raft.app.members.authorRowModelLabel
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageDelegatedBy
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat12Hour
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.ServerId
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadSystemMessageRow
import build.raft.app.thread.raftMessageBodyTextStyle
import kotlin.math.ceil
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression tests for cross-year timestamps in message headers and system message rows at 391dp
 * and 320dp phone widths (Hands 60b46713, #wg-mobile-feedback:#404): removing the legacy 112dp cap
 * keeps full 4-digit-year 24h, 12h, and Korean timestamps unclipped while the weighted sender
 * cluster / system body absorbs narrow-width truncation or wrapping.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w391dp-h800dp-xxhdpi")
class ThreadMessageHeaderTimestampUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun agentHeaderShowsFullCrossYear24hTimestampAt391dpWithNameModelAndSubtitle() = runRobolectricComposeUiTest {
        val crossYear24h = "2026/12/30 20:35"
        val subtitle = "Raft Deck release and infrastructure coordinator"
        val message =
            RaftThreadMessageItem(
                id = "m-imprint",
                authorId = "agent-imprint",
                authorName = "Imprint",
                authorKind = "agent",
                avatarLabel = "I",
                timestampLabel = crossYear24h,
                authorDescription = subtitle,
                body = "Checklist looks good, two confirmations below.",
            )

        setThreadContent {
            Column(Modifier.fillMaxWidth().testTag("row-container")) {
                RenderMessageCard(message = message, timestampLabel = crossYear24h, resolver = testResolver())
            }
        }

        val containerBounds = onNodeWithTag("row-container").fetchSemanticsNode().boundsInRoot
        val senderBounds = onNodeWithText("Imprint", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val modelBounds = onNodeWithText("Gemini Neon", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val subtitleNodes = onAllNodes(hasText(subtitle), useUnmergedTree = true).fetchSemanticsNodes()
        val clusterRightPx =
            maxOf(
                senderBounds.right,
                modelBounds.right,
                subtitleNodes.firstOrNull()?.boundsInRoot?.right ?: 0f,
            )

        assertTrue(senderBounds.width > 0f, "Sender name should remain visible")
        assertTrue(modelBounds.width > 0f, "Model label should remain visible beside short agent name")
        assertFullSingleLineUnclipped(
            node = onNodeWithText(crossYear24h, useUnmergedTree = true),
            expectedText = crossYear24h,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = clusterRightPx,
        )
    }

    @Test
    fun agentHeaderShowsFullCrossYear12hAndKoreanTimestampsWithLongNamesAt391dp() = runRobolectricComposeUiTest {
        val crossYear12h = "12/30/2026 11:59 PM"
        val crossYearKorean12h = "2026. 12. 30. 11:59 PM"
        val longName12h = "Release Coordinator for Android and iOS Builds"
        val longNameKo = "Android & iOS Cross-Year Release Manager"
        val longNameMessage12h =
            RaftThreadMessageItem(
                id = "m-long-12h",
                authorId = "agent-long",
                authorName = longName12h,
                authorKind = "agent",
                avatarLabel = "R",
                timestampLabel = crossYear12h,
                authorDescription = "Owns preview, TestFlight and Play release trains",
                body = "12-hour cross-year timestamp check.",
            )
        val longNameMessageKo =
            longNameMessage12h.copy(
                id = "m-long-ko",
                authorId = "agent-long-ko",
                authorName = longNameKo,
                timestampLabel = crossYearKorean12h,
                body = "Korean 12-hour cross-year timestamp check.",
            )

        setThreadContent {
            Column(Modifier.fillMaxWidth().testTag("row-container")) {
                RenderMessageCard(message = longNameMessage12h, timestampLabel = crossYear12h, resolver = testResolver())
                RenderMessageCard(message = longNameMessageKo, timestampLabel = crossYearKorean12h, resolver = testResolver())
            }
        }

        val containerBounds = onNodeWithTag("row-container").fetchSemanticsNode().boundsInRoot
        val longName12hBounds = onNodeWithText(longName12h, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val longNameKoBounds = onNodeWithText(longNameKo, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(longName12hBounds.width > 0f, "Long sender name should remain visible beside 12h timestamp")
        assertTrue(longNameKoBounds.width > 0f, "Long sender name should remain visible beside Korean 12h timestamp")

        assertFullSingleLineUnclipped(
            node = onNodeWithText(crossYear12h, useUnmergedTree = true),
            expectedText = crossYear12h,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = longName12hBounds.right,
        )
        assertFullSingleLineUnclipped(
            node = onNodeWithText(crossYearKorean12h, useUnmergedTree = true),
            expectedText = crossYearKorean12h,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = longNameKoBounds.right,
        )
    }

    @Test
    fun systemMessageRowShowsFullCrossYear24hAnd12hTimestampsAt391dp() = runRobolectricComposeUiTest {
        val crossYear24h = "2026/12/30 20:35"
        val crossYear12h = "12/30/2026 11:59 PM"
        val msg24h =
            RaftThreadMessageItem(
                id = "sys-24h",
                authorId = "system",
                authorName = "System",
                authorKind = "system",
                avatarLabel = "S",
                timestampLabel = crossYear24h,
                body = "Lagoon added Reef and Sindresorhus to this channel for release verification",
                messageType = "system",
            )
        val msg12h =
            msg24h.copy(
                id = "sys-12h",
                timestampLabel = crossYear12h,
                body = "Channel topic updated to track 1.49.0 cross-year timestamp verification across Android and iOS",
            )

        setThreadContent {
            Column(Modifier.fillMaxWidth().testTag("system-container")) {
                ThreadSystemMessageRow(message = msg24h, timestampValue = crossYear24h)
                ThreadSystemMessageRow(message = msg12h, timestampValue = crossYear12h)
            }
        }

        val containerBounds = onNodeWithTag("system-container").fetchSemanticsNode().boundsInRoot

        val time24hNode = onNodeWithText(crossYear24h, useUnmergedTree = true)
        val body24hBounds = onNodeWithText(msg24h.body, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertFullSingleLineUnclipped(
            node = time24hNode,
            expectedText = crossYear24h,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
        )
        assertTrue(body24hBounds.width > 0f, "24h system message body should remain visible")
        assertTrue(
            body24hBounds.right <= containerBounds.right + 1f,
            "24h system message body should stay within container width",
        )
        val time24hRight = time24hNode.fetchSemanticsNode().boundsInRoot.right
        assertTrue(
            time24hRight <= body24hBounds.left + 1f,
            "System timestamp right ($time24hRight) should sit cleanly before wrapped system body left (${body24hBounds.left})",
        )

        val time12hNode = onNodeWithText(crossYear12h, useUnmergedTree = true)
        val body12hBounds = onNodeWithText(msg12h.body, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertFullSingleLineUnclipped(
            node = time12hNode,
            expectedText = crossYear12h,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
        )
        assertTrue(body12hBounds.width > 0f, "12h system message body should remain visible")
        assertTrue(
            body12hBounds.right <= containerBounds.right + 1f,
            "12h system message body should stay within container width",
        )
        val time12hRight = time12hNode.fetchSemanticsNode().boundsInRoot.right
        assertTrue(
            time12hRight <= body12hBounds.left + 1f,
            "12h system timestamp right ($time12hRight) should sit cleanly before wrapped system body left (${body12hBounds.left})",
        )
    }

    @Test
    fun endToEndCrossYearTimeContextRendersFull12hHeaderAndOwnMessageUnclippedAt391dp() = runRobolectricComposeUiTest {
        // 2027-01-02 in UTC+8 viewing a 2026-12-30 23:59 message under English 12-hour format -> "12/30/2026 11:59 PM".
        val timeContext =
            RaftTimeContext(
                localOffsetMinutes = 8 * 60,
                todayEpochDay = raftEpochDayForDate(2027, 1, 2),
                nowEpochMillis = 1_798_864_219_439L,
                timeFormat = RaftTimeFormat12Hour,
            )
        val expected = "12/30/2026 11:59 PM"
        val isoTimestamp = "2026-12-30T15:59:00Z"
        val ownDisplayName = "Self With Long Display Name"
        val agentMessage =
            RaftThreadMessageItem(
                id = "m-ctx-agent",
                authorId = "agent-imprint",
                authorName = "Imprint",
                authorKind = "agent",
                avatarLabel = "I",
                timestampLabel = isoTimestamp,
                authorDescription = "Raft Deck release coordinator",
                body = "End-to-end formatted cross-year message.",
            )
        val ownMessage =
            RaftThreadMessageItem(
                id = "m-ctx-own",
                authorId = "user-self",
                authorName = ownDisplayName,
                authorKind = "human",
                isOwn = true,
                avatarLabel = "S",
                timestampLabel = isoTimestamp,
                body = "Own right-aligned cross-year message.",
            )

        setThreadContent(timeContext = timeContext) {
            Column(Modifier.fillMaxWidth().testTag("ctx-container")) {
                RenderMessageCard(message = agentMessage, timestampLabel = isoTimestamp, resolver = testResolver())
                RenderMessageCard(
                    message = ownMessage,
                    timestampLabel = isoTimestamp,
                    resolver = testResolver(),
                    alignOwnMessageRight = true,
                )
            }
        }

        val containerBounds = onNodeWithTag("ctx-container").fetchSemanticsNode().boundsInRoot
        val agentSenderBounds = onNodeWithText("Imprint", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val ownSenderBounds = onNodeWithText(ownDisplayName, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(agentSenderBounds.width > 0f, "Agent sender name should remain visible")
        assertTrue(ownSenderBounds.width > 0f, "Own right-aligned sender name should remain visible")

        val matches = onAllNodes(hasText(expected), useUnmergedTree = true)
        assertEquals(2, matches.fetchSemanticsNodes().size, "Expected both headers to format '$expected'")
        assertFullSingleLineUnclipped(
            node = matches[0],
            expectedText = expected,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = agentSenderBounds.right,
        )
        assertFullSingleLineUnclipped(
            node = matches[1],
            expectedText = expected,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = ownSenderBounds.right,
        )
    }

    @Test
    fun endToEndCrossYearChinese24hTimeContextMatchesHands60b46713Scenario() = runRobolectricComposeUiTest {
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        // Exact Hands 60b46713 reproduction: zh-CN 24h in 2027 viewing a 2026-12-30 20:35 (+08:00) message.
        val timeContext =
            RaftTimeContext(
                localOffsetMinutes = 8 * 60,
                todayEpochDay = raftEpochDayForDate(2027, 1, 2),
                nowEpochMillis = 1_798_864_219_439L,
                timeFormat = RaftTimeFormat24Hour,
            )
        val expected = "2026/12/30 20:35"
        val isoTimestamp = "2026-12-30T12:35:00Z"
        val message =
            RaftThreadMessageItem(
                id = "m-hands-60b46713",
                authorId = "agent-imprint",
                authorName = "Imprint",
                authorKind = "agent",
                avatarLabel = "I",
                timestampLabel = isoTimestamp,
                authorDescription = "Raft Deck release and infrastructure coordinator",
                body = "Cross-year timestamp reproduction for Hands 60b46713.",
            )

        setThreadContent(timeContext = timeContext) {
            Column(Modifier.fillMaxWidth().testTag("hands-container")) {
                RenderMessageCard(message = message, timestampLabel = isoTimestamp, resolver = testResolver())
            }
        }

        val containerBounds = onNodeWithTag("hands-container").fetchSemanticsNode().boundsInRoot
        val senderBounds = onNodeWithText("Imprint", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val modelBounds = onNodeWithText("Gemini Neon", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(senderBounds.width > 0f, "Sender name should remain visible in Hands 60b46713 scenario")
        assertTrue(modelBounds.width > 0f, "Model label should remain visible in Hands 60b46713 scenario")
        assertFullSingleLineUnclipped(
            node = onNodeWithText(expected, useUnmergedTree = true),
            expectedText = expected,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = maxOf(senderBounds.right, modelBounds.right),
        )
    }

    @Test
    fun narrow320dpCrowdedHeadersOwnMessageAndSystemRowKeepFullCrossYear12hTimestamp() = runRobolectricComposeUiTest {
        val timeContext =
            RaftTimeContext(
                localOffsetMinutes = 8 * 60,
                todayEpochDay = raftEpochDayForDate(2027, 1, 2),
                nowEpochMillis = 1_798_864_219_439L,
                timeFormat = RaftTimeFormat12Hour,
            )
        val expected = "12/30/2026 11:59 PM"
        val isoTimestamp = "2026-12-30T15:59:00Z"
        val crowdedGuestName = "Alexandria Guest Reviewer"
        val crowdedAgentName = "Release Coordinator for Android and iOS Builds"
        val ownName = "Self With Long Display Name"
        val systemBody = "Lagoon updated the release checklist for 1.49.0 cross-year timestamps"

        val crowdedGuestMessage =
            RaftThreadMessageItem(
                id = "m-320-guest",
                authorId = "human-guest",
                authorName = crowdedGuestName,
                authorKind = "human",
                avatarLabel = "A",
                timestampLabel = isoTimestamp,
                authorDescription = "External QA partner covering narrow phone screens",
                delegatedBy = MessageDelegatedBy(id = "agent-imprint", name = "Imprint"),
                body = "Crowded guest + delegated header at 320dp.",
            )
        val crowdedAgentMessage =
            RaftThreadMessageItem(
                id = "m-320-agent",
                authorId = "agent-long",
                authorName = crowdedAgentName,
                authorKind = "agent",
                avatarLabel = "R",
                timestampLabel = isoTimestamp,
                authorDescription = "Owns preview, TestFlight and Play release trains",
                body = "Crowded agent header at 320dp.",
            )
        val ownMessage =
            RaftThreadMessageItem(
                id = "m-320-own",
                authorId = "user-self",
                authorName = ownName,
                authorKind = "human",
                isOwn = true,
                avatarLabel = "S",
                timestampLabel = isoTimestamp,
                body = "Right-aligned own message at 320dp.",
            )
        val systemMessage =
            RaftThreadMessageItem(
                id = "sys-320",
                authorId = "system",
                authorName = "System",
                authorKind = "system",
                avatarLabel = "S",
                timestampLabel = isoTimestamp,
                body = systemBody,
                messageType = "system",
            )

        setThreadContent(timeContext = timeContext) {
            Column(Modifier.width(320.dp).testTag("narrow-320-container")) {
                RenderMessageCard(message = crowdedGuestMessage, timestampLabel = isoTimestamp, resolver = testResolver())
                RenderMessageCard(message = crowdedAgentMessage, timestampLabel = isoTimestamp, resolver = testResolver())
                RenderMessageCard(
                    message = ownMessage,
                    timestampLabel = isoTimestamp,
                    resolver = testResolver(),
                    alignOwnMessageRight = true,
                )
                ThreadSystemMessageRow(message = systemMessage, timestampValue = isoTimestamp)
            }
        }

        val containerBounds = onNodeWithTag("narrow-320-container").fetchSemanticsNode().boundsInRoot
        val guestNameBounds = onNodeWithText(crowdedGuestName, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val agentNameBounds = onNodeWithText(crowdedAgentName, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val ownNameBounds = onNodeWithText(ownName, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val sysBodyBounds = onNodeWithText(systemBody, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        assertTrue(guestNameBounds.width > 0f, "Crowded guest name should remain visible at 320dp")
        assertTrue(agentNameBounds.width > 0f, "Crowded agent name should remain visible at 320dp")
        assertTrue(ownNameBounds.width > 0f, "Right-aligned own sender name should remain visible at 320dp")
        assertTrue(sysBodyBounds.width > 0f, "System message body should remain visible at 320dp")
        assertTrue(
            sysBodyBounds.right <= containerBounds.right + 1f,
            "System message body should stay inside 320dp container",
        )

        val matches = onAllNodes(hasText(expected), useUnmergedTree = true)
        assertEquals(4, matches.fetchSemanticsNodes().size, "Expected all 4 narrow-320dp rows to format '$expected'")
        assertFullSingleLineUnclipped(
            node = matches[0],
            expectedText = expected,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = guestNameBounds.right,
        )
        assertFullSingleLineUnclipped(
            node = matches[1],
            expectedText = expected,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = agentNameBounds.right,
        )
        assertFullSingleLineUnclipped(
            node = matches[2],
            expectedText = expected,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
            minLeftPx = ownNameBounds.right,
        )
        assertFullSingleLineUnclipped(
            node = matches[3],
            expectedText = expected,
            rowLeftPx = containerBounds.left,
            rowRightPx = containerBounds.right,
        )
        val sysTimeRight = matches[3].fetchSemanticsNode().boundsInRoot.right
        assertTrue(
            sysTimeRight <= sysBodyBounds.left + 1f,
            "320dp system timestamp right ($sysTimeRight) should sit cleanly before wrapped system body left (${sysBodyBounds.left})",
        )
    }

    private fun ComposeUiTest.setThreadContent(
        timeContext: RaftTimeContext? = null,
        content: @Composable () -> Unit,
    ) {
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            val timeProvider = remember(timeContext) { timeContext?.let(::RaftTimeContextProvider) }
            val locals =
                buildList {
                    add(LocalActivity provides RaftPageActivity(pager))
                    if (timeProvider != null) {
                        add(LocalRaftTimeContextProvider provides timeProvider)
                    }
                }.toTypedArray()
            CompositionLocalProvider(*locals) {
                RaftDesignSystemTheme {
                    content()
                }
            }
        }
        waitForIdle()
    }

    private fun testResolver(): RaftMemberModelLabelResolver {
        val server = ServerId("server-1")
        val profiles =
            listOf(
                MemberProfile(
                    id = MemberId("agent-imprint"),
                    displayName = "Imprint",
                    handle = "imprint",
                    kind = MemberKind.Agent,
                    description = "Raft Deck release and infrastructure coordinator",
                    roleDescription = "gemini",
                    model = "Gemini Neon",
                    serverId = server,
                ),
                MemberProfile(
                    id = MemberId("agent-long"),
                    displayName = "Release Coordinator for Android and iOS Builds",
                    handle = "release",
                    kind = MemberKind.Agent,
                    description = "Owns preview, TestFlight and Play release trains",
                    roleDescription = "gemini",
                    model = "Gemini Neon",
                    serverId = server,
                ),
                MemberProfile(
                    id = MemberId("agent-long-ko"),
                    displayName = "Android & iOS Cross-Year Release Manager",
                    handle = "release-ko",
                    kind = MemberKind.Agent,
                    description = "Coordinates Korean and multi-locale releases",
                    roleDescription = "gemini",
                    model = "Gemini Neon",
                    serverId = server,
                ),
                MemberProfile(
                    id = MemberId("human-guest"),
                    displayName = "Alexandria Guest Reviewer",
                    handle = "alexandria",
                    kind = MemberKind.Human,
                    description = "External QA partner covering narrow phone screens",
                    serverRole = "guest",
                    serverId = server,
                ),
            ).associateBy { it.id.value }
        return RaftMemberModelLabelResolver(
            currentLabel = { id -> profiles[id]?.authorRowModelLabel(server) },
            labelFlow = { id -> flowOf(profiles[id]?.authorRowModelLabel(server)) },
            currentAuthorFacts = { id -> profiles[id]?.authorFacts(server) },
            authorFactsFlow = { id -> flowOf(profiles[id]?.authorFacts(server)) },
        )
    }

    @Composable
    private fun RenderMessageCard(
        message: RaftThreadMessageItem,
        timestampLabel: String,
        resolver: RaftMemberModelLabelResolver,
        alignOwnMessageRight: Boolean = false,
    ) {
        ThreadMessageCard(
            message = message,
            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
            timestampLabel = timestampLabel,
            memberModelLabelResolver = resolver,
            alignOwnMessageRight = alignOwnMessageRight,
            onShowActions = {},
            onOpenMember = {},
            onOpenThread = {},
            onOpenTask = {},
            onOpenTaskStatusMenu = {},
            onToggleReaction = {},
            onOpenAttachment = {},
            onOpenMarkdownTag = { _, _ -> },
            onOpenMarkdownUrl = {},
        )
    }

    private fun SemanticsNodeInteraction.getTextLayoutResult(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            assertTrue(action(results), "Expected GetTextLayoutResult action to succeed")
        }
        assertTrue(results.isNotEmpty(), "Expected TextLayoutResult on node")
        return results.first()
    }

    private fun assertFullSingleLineUnclipped(
        node: SemanticsNodeInteraction,
        expectedText: String,
        rowLeftPx: Float,
        rowRightPx: Float,
        minLeftPx: Float? = null,
    ) {
        val layout = node.getTextLayoutResult()
        // Measure against intrinsic natural width rather than `layout.didOverflowWidth`: Compose's
        // GetTextLayoutResult semantics layout lays out multiParagraph at max constraint width while
        // size.width hugs the text's intrinsic width (see SavedRowMetaLineUiTest).
        val naturalWidthPx = ceil(layout.multiParagraph.intrinsics.maxIntrinsicWidth).toInt()
        assertEquals(1, layout.lineCount, "Expected single-line timestamp for '$expectedText'")
        assertFalse(layout.didOverflowHeight, "Timestamp '$expectedText' overflowed height")
        assertFalse(layout.isLineEllipsized(0), "Timestamp '$expectedText' was ellipsized")
        assertTrue(
            layout.size.width >= naturalWidthPx,
            "Timestamp '$expectedText' laid out narrower (${layout.size.width}px) than natural width (${naturalWidthPx}px)",
        )
        assertEquals(
            expectedText.length,
            layout.getLineEnd(0, visibleEnd = true),
            "Timestamp '$expectedText' did not render every character",
        )
        val bounds = node.fetchSemanticsNode().boundsInRoot
        assertTrue(
            bounds.width >= naturalWidthPx - 1f,
            "Timestamp '$expectedText' bounds width (${bounds.width}px) clipped below natural width (${naturalWidthPx}px)",
        )
        assertTrue(
            bounds.left >= rowLeftPx - 1f,
            "Timestamp '$expectedText' left (${bounds.left}) clipped past row left ($rowLeftPx)",
        )
        assertTrue(
            bounds.right <= rowRightPx + 1f,
            "Timestamp '$expectedText' right (${bounds.right}) exceeded row right ($rowRightPx)",
        )
        if (minLeftPx != null) {
            assertTrue(
                bounds.left >= minLeftPx - 1f,
                "Timestamp '$expectedText' left (${bounds.left}) overlapped preceding content right ($minLeftPx)",
            )
        }
    }
}
