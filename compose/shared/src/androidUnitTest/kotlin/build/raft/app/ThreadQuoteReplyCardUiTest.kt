package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.module.IModuleCreator
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftResolvedQuotesApi
import build.raft.app.data.SharedResolvedQuotesStore
import build.raft.app.model.QuoteBlockStatus
import build.raft.app.model.QuoteBlockStatusKind
import build.raft.app.model.ResolvedInlineQuote
import build.raft.app.thread.LocalThreadQuoteReplyHost
import build.raft.app.thread.LocalThreadResolvedQuotesStore
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.QuoteChipAuthorAvatar
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadQuoteChipAvatarLookup
import build.raft.app.thread.ThreadQuoteReplyHost
import build.raft.app.thread.quoteChipAvatarTestTag
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.app.thread.threadQuoteReplyBareStatusTestTag
import build.raft.app.thread.threadQuoteReplyCardTestTag
import build.raft.app.thread.threadQuoteReplyChipTestTag
import build.raft.app.thread.threadQuoteReplyStatusTestTag
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Quote replies in a message row (botiverse/slock #16210):
 * - Verified quotes render as one-line chips (avatar when unambiguous, author, single-line excerpt
 *   prefixed with `…` only for partial quotes) and tap jumps to the quoted message.
 * - Unverified quotes stay plain blockquotes without the `> msg=<id>` line.
 * - Plain messages (including ordinary blockquotes without a `> msg=<id>` ref) pass through as
 *   plain Markdown without rendering a quote chip.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadQuoteReplyCardUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    // Fenced code blocks in Markdown look up BridgeModule via PagerManager for the copy button.
    private val livePager =
        object : Pager() {}.apply {
            pagerId = "thread-quote-reply-card-ui-test"
            pageData = PageData(JSONObject())
            registerModule(BridgeModule.MODULE_NAME, IModuleCreator { BridgeModule() })
        }

    @BeforeTest
    fun registerPager() = PagerManager.register(livePager)

    @AfterTest
    fun unregisterPager() = PagerManager.unregister(livePager)

    private fun reply(
        resolvedQuotes: Map<String, ResolvedInlineQuote>?,
        quoteStatuses: Map<String, QuoteBlockStatus>? = null,
        body: String = "> $Excerpt\n> msg=54a733de\n\nAgreed on that one.",
    ) =
        RaftThreadMessageItem(
            id = "91c2b8aa-2222-4222-8222-222222222222",
            authorId = "user-bob",
            authorName = "Bob",
            authorKind = "human",
            avatarLabel = "B",
            timestampLabel = "2026-11-22T08:01:00Z",
            body = body,
            resolvedQuotes = resolvedQuotes,
            quoteStatuses = quoteStatuses,
        )

    private fun ComposeUiTest.showRow(
        message: RaftThreadMessageItem,
        avatarLookup: ThreadQuoteChipAvatarLookup = ThreadQuoteChipAvatarLookup.Empty,
        onJump: (String) -> Unit = {},
        forceDark: Boolean = false,
        resolvedQuotesStore: SharedResolvedQuotesStore? = null,
        viewerServerId: String? = null,
    ) {
        // Compose string resources read the app context through the shared SQLDelight holder.
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        setContent {
            val host =
                remember(avatarLookup, onJump) {
                    ThreadQuoteReplyHost(
                        avatarLookup = avatarLookup,
                        onJumpToQuotedMessage = onJump,
                    )
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(livePager),
                LocalThreadQuoteReplyHost provides host,
                LocalThreadResolvedQuotesStore provides resolvedQuotesStore,
                LocalThreadViewerServerId provides viewerServerId,
            ) {
                RaftDesignSystemTheme(forceDark = forceDark) {
                    Column(Modifier.width(390.dp)) {
                        ThreadMessageCard(
                            message = message,
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            timestampLabel = "8:01 AM",
                            onShowActions = {},
                            onOpenMember = {},
                            onOpenThread = {},
                            onOpenTask = {},
                            onOpenTaskStatusMenu = {},
                            onToggleReaction = {},
                            onOpenAttachment = {},
                            onOpenMarkdownTag = { _, _ -> },
                            onOpenMarkdownUrl = {},
                            onJumpToQuotedMessage = onJump,
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    /** Every text the row shows, as screen readers and finders read it. */
    private fun ComposeUiTest.shownTexts(): List<String> =
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun ComposeUiTest.chipShown(): Boolean =
        onAllNodes(hasTestTag(threadQuoteReplyCardTestTag(0)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.avatarShown(): Boolean =
        onAllNodes(hasTestTag(quoteChipAvatarTestTag()), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.assertStatusNotClickable(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).assertExists()
        onNode(hasTestTag(tag) and hasClickAction(), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aVerifiedPartialQuoteRendersOneLineChipWithAvatarEllipsisAndJump() =
        runRobolectricComposeUiTest {
            val jumps = mutableListOf<String>()
            val quote =
                ResolvedInlineQuote(
                    messageId = QuotedId,
                    shortId = "54a733de",
                    authorName = "Alice",
                    authorType = "user",
                    createdAt = "2026-11-22T08:00:00.000Z",
                    isPartial = true,
                )
            val lookup =
                ThreadQuoteChipAvatarLookup { _, author, _ ->
                    QuoteChipAuthorAvatar(kind = RaftAvatarKind.Human, avatarWireValue = null, label = author)
                }
            showRow(reply(mapOf("0" to quote)), avatarLookup = lookup, onJump = { jumps += it })

            val texts = shownTexts()
            assertTrue(chipShown(), "a quote chip")
            assertTrue(avatarShown(), "known author draws the 14dp avatar")
            assertTrue(texts.any { it == "Alice" }, "the chip names the quoted message's author: $texts")
            assertTrue(texts.any { it == "…$Excerpt" }, "partial excerpt starts with ellipsis: $texts")
            assertTrue(texts.any { "Agreed on that one." in it }, "the reply follows the chip: $texts")
            assertTrue(texts.none { "msg=" in it }, "no msg= line: $texts")

            onNodeWithTag(threadQuoteReplyChipTestTag(0), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf(QuotedId), jumps)
        }

    @Test
    fun wholeMessageQuoteOmitsEllipsisAndUnknownAuthorOmitsAvatar() =
        runRobolectricComposeUiTest {
            val quote =
                ResolvedInlineQuote(
                    messageId = QuotedId,
                    shortId = "54a733de",
                    authorName = "Alice",
                    authorType = "user",
                    createdAt = "2026-11-22T08:00:00.000Z",
                    isPartial = false,
                )
            showRow(reply(mapOf("0" to quote)), avatarLookup = ThreadQuoteChipAvatarLookup.Empty)

            val texts = shownTexts()
            assertTrue(chipShown(), "a quote chip")
            assertFalse(avatarShown(), "uncertain author omits avatar")
            assertTrue(texts.any { it == Excerpt }, "whole quote keeps excerpt without leading ellipsis: $texts")
        }

    @Test
    fun unverifiedQuoteStaysPlainBlockquoteWithoutRefLine() =
        runRobolectricComposeUiTest {
            showRow(reply(emptyMap()))
            val unverifiedTexts = shownTexts()
            assertFalse(chipShown(), "unverified quote must not render a chip")
            assertTrue(unverifiedTexts.any { Excerpt in it }, "keeps excerpt as plain quote: $unverifiedTexts")
            assertTrue(unverifiedTexts.none { "msg=" in it }, "unverified quote strips msg= line: $unverifiedTexts")
        }

    @Test
    fun plainMessagePassesThroughWithoutQuoteChip() =
        runRobolectricComposeUiTest {
            val plain =
                reply(emptyMap()).copy(
                    body = "> Plain blockquote without ref\n\nOrdinary follow-up text.",
                )
            showRow(plain)
            val texts = shownTexts()
            assertFalse(chipShown(), "plain message must not render a quote chip")
            assertTrue(texts.any { "Plain blockquote without ref" in it }, "keeps plain blockquote: $texts")
            assertTrue(texts.any { "Ordinary follow-up text." in it }, "keeps message text: $texts")
        }

    @Test
    fun quoteStatusesRenderLocalizedLinesSuppressClickAndKeepEditedJumpLight() =
        verifyQuoteStatusesRender(forceDark = false)

    @Test
    fun quoteStatusesRenderLocalizedLinesSuppressClickAndKeepEditedJumpDark() =
        verifyQuoteStatusesRender(forceDark = true)

    private fun verifyQuoteStatusesRender(forceDark: Boolean) =
        runRobolectricComposeUiTest {
            val jumps = mutableListOf<String>()
            val editedQuote =
                ResolvedInlineQuote(
                    messageId = QuotedId2,
                    shortId = "99bbccdd",
                    authorName = "Sage",
                    authorType = "agent",
                    createdAt = "2026-11-22T08:00:00.000Z",
                    isPartial = true,
                )
            val body =
                listOf(
                    "> (quoted message deleted)",
                    "> msg=54a733de",
                    "",
                    "> (quoted text was edited)",
                    "> msg=99bbccdd",
                    "",
                    "> (quoted message unavailable)",
                    "> msg=0badc0de",
                    "",
                    "> (quoted message deleted)",
                    "> msg=7c3a2e5f",
                    "",
                    "> a status naming another message",
                    "> msg=1234abcd",
                    "",
                    "> msg=feedface",
                    "",
                    "```",
                    "> msg=c0ffee00",
                    "```",
                    "",
                    "My reply.",
                ).joinToString("\n")
            val statuses =
                mapOf(
                    "0" to QuoteBlockStatus(0, "54a733de", QuoteBlockStatusKind.Deleted),
                    "1" to QuoteBlockStatus(1, "99bbccdd", QuoteBlockStatusKind.Edited),
                    "2" to QuoteBlockStatus(2, "0badc0de", QuoteBlockStatusKind.Unavailable),
                    // Server `hidden` maps to Deleted during decode and renders identically.
                    "3" to QuoteBlockStatus(3, "7c3a2e5f", QuoteBlockStatusKind.Deleted),
                    "4" to QuoteBlockStatus(4, "ffff0000", QuoteBlockStatusKind.Deleted),
                )
            showRow(
                message = reply(resolvedQuotes = mapOf("1" to editedQuote), quoteStatuses = statuses, body = body),
                onJump = { jumps += it },
                forceDark = forceDark,
            )

            val texts = shownTexts()
            assertTrue(texts.any { it == "This message was deleted" }, "deleted status line (dark=$forceDark): $texts")
            assertTrue(texts.any { it == "You can't view this message" }, "unavailable status line (dark=$forceDark): $texts")
            assertTrue(texts.any { it == "Sage" }, "edited quote keeps author (dark=$forceDark): $texts")
            assertTrue(texts.any { it == "The quoted text was edited" }, "edited quote shows edited note without ellipsis (dark=$forceDark): $texts")
            assertTrue(texts.none { it == "…The quoted text was edited" }, "edited note has no leading ellipsis: $texts")
            assertTrue(texts.none { "(quoted" in it }, "raw server placeholders must never render: $texts")
            assertTrue(texts.none { "msg=feedface" in it }, "bare msg= ref must never render: $texts")
            assertTrue(texts.none { "a status naming another message" in it }, "mismatched status hides excerpt: $texts")
            assertTrue(texts.any { "msg=c0ffee00" in it }, "fenced code stays verbatim: $texts")
            assertTrue(texts.any { "My reply." in it }, "reply body renders: $texts")

            // Deleted, hidden, unavailable, mismatched, and bare-ref status lines are NOT clickable.
            for (tag in listOf(
                threadQuoteReplyStatusTestTag(0),
                threadQuoteReplyStatusTestTag(2),
                threadQuoteReplyStatusTestTag(3),
                threadQuoteReplyStatusTestTag(4),
                threadQuoteReplyBareStatusTestTag(5),
            )) {
                assertStatusNotClickable(tag)
            }

            // Edited quote chip still jumps to the quoted message.
            onNodeWithTag(threadQuoteReplyChipTestTag(1), useUnmergedTree = true).performClick()
            waitForIdle()
            assertEquals(listOf(QuotedId2), jumps)
        }

    @Test
    fun deletedPlaceholderWithoutStatusesStillSuppressesRawPlaceholderAndMsgRef() =
        runRobolectricComposeUiTest {
            val jumps = mutableListOf<String>()
            showRow(
                message =
                    reply(
                        resolvedQuotes = null,
                        quoteStatuses = null,
                        body = "> (quoted message deleted)\n> msg=12345678\n\nAfter the quote.",
                    ),
                onJump = { jumps += it },
            )
            val texts = shownTexts()
            assertTrue(texts.any { it == "This message was deleted" }, "$texts")
            assertTrue(texts.none { "(quoted message deleted)" in it }, "$texts")
            assertTrue(texts.none { "msg=12345678" in it }, "$texts")
            assertTrue(texts.any { "After the quote." in it }, "$texts")
            assertStatusNotClickable(threadQuoteReplyStatusTestTag(0))
        }

    @Test
    fun liveBroadcastHoldsEmptyBoxThenHydratesChipAndSwitchesToDeletedOnLiveRefresh() =
        runRobolectricComposeUiTest {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val gates = ArrayDeque<CompletableDeferred<HomeNetworkResponse>>()
                val api =
                    object : RaftResolvedQuotesApi {
                        override suspend fun resolvedQuotes(serverId: String, messageId: String): HomeNetworkResponse {
                            val gate = CompletableDeferred<HomeNetworkResponse>()
                            gates.addLast(gate)
                            return gate.await()
                        }
                    }
                val store = SharedResolvedQuotesStore(api = api, scope = scope)
                val broadcastBody = "> (quoted message unavailable)\n> msg=54a733de\n\nLive reply."
                val jumps = mutableListOf<String>()

                showRow(
                    message = reply(resolvedQuotes = null, quoteStatuses = null, body = broadcastBody),
                    onJump = { jumps += it },
                    resolvedQuotesStore = store,
                    viewerServerId = "server-1",
                )

                // While /resolved-quotes is in flight, hold an empty status frame (not "You can't view this message").
                assertStatusNotClickable(threadQuoteReplyStatusTestTag(0))
                val waitingTexts = shownTexts()
                assertTrue(waitingTexts.none { "You can't view this message" in it }, "waiting frame shows no error copy: $waitingTexts")
                assertTrue(waitingTexts.none { "(quoted" in it }, "waiting frame never shows raw placeholder: $waitingTexts")
                assertEquals(1, gates.size)

                // Answer 1: quote resolves with its real excerpt and author.
                gates.removeFirst().complete(
                    HomeNetworkResponse(
                        200,
                        """{"resolvedQuotes":{"0":{"messageId":"$QuotedId","shortId":"54a733de","author":{"name":"Alice","type":"user"},"createdAt":"2026-11-22T08:00:00.000Z","isPartial":false}},""" +
                            """"quoteStatuses":{},"content":"> $Excerpt\n> msg=54a733de\n\nLive reply."}""",
                    )
                )
                waitForIdle()
                assertTrue(chipShown(), "hydrated reply renders real quote chip")
                val hydratedTexts = shownTexts()
                assertTrue(hydratedTexts.any { it == "Alice" }, "$hydratedTexts")
                assertTrue(hydratedTexts.any { it == Excerpt }, "$hydratedTexts")

                // Live delete of the quoted message refreshes the reply into "This message was deleted".
                store.refreshQuotesOfChangedMessage(
                    serverId = "server-1",
                    changedMessageId = QuotedId,
                    loadedMessages = listOf("91c2b8aa-2222-4222-8222-222222222222" to broadcastBody),
                )
                waitForIdle()
                assertEquals(1, gates.size)
                gates.removeFirst().complete(
                    HomeNetworkResponse(
                        200,
                        """{"resolvedQuotes":{},"quoteStatuses":{"0":{"index":0,"msgId":"54a733de","status":"deleted"}},"content":"> (quoted message deleted)\n> msg=54a733de\n\nLive reply."}""",
                    )
                )
                waitForIdle()
                assertFalse(chipShown(), "deleted quote replaces interactive chip")
                assertStatusNotClickable(threadQuoteReplyStatusTestTag(0))
                val deletedTexts = shownTexts()
                assertTrue(deletedTexts.any { it == "This message was deleted" }, "$deletedTexts")
                assertTrue(deletedTexts.none { it == "Alice" }, "deleted status omits author: $deletedTexts")
                assertTrue(deletedTexts.none { Excerpt in it }, "deleted status omits excerpt: $deletedTexts")
            } finally {
                scope.cancel()
            }
        }

    private companion object {
        const val QuotedId = "54a733de-0001-4000-8000-000000000001"
        const val QuotedId2 = "99bbccdd-0002-4000-8000-000000000002"
        const val Excerpt = "keep quote replies in the same conversation"
    }
}
