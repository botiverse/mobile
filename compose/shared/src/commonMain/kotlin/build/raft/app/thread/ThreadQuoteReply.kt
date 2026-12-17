package build.raft.app.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.PendingComposerQuote
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.SharedThreadComposerDraftIntent
import build.raft.app.SharedThreadComposerDraftViewModel
import build.raft.app.ThreadComposerInsertQuoteRequest
import build.raft.app.ThreadComposerQuoteFeedback
import build.raft.app.ThreadComposerQuoteInsert
import build.raft.app.ThreadComposerQuoteMetaCache
import build.raft.app.base.BridgeModule
import build.raft.app.data.BareQuoteRefSegment
import build.raft.app.data.MAX_INLINE_QUOTES_PER_MESSAGE
import build.raft.app.data.MessageQuoteSegment
import build.raft.app.data.SharedResolvedQuotesStore
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.buildWholeMessageQuoteExcerpt
import build.raft.app.data.formatPlainBlockquote
import build.raft.app.data.hasSameConversationQuoteRef
import build.raft.app.data.isAttachmentsOnlyPlaceholder
import build.raft.app.data.isQuoteReplyMessageId
import build.raft.app.data.messageCardRevisionOf
import build.raft.app.data.parseMessageQuoteSegments
import build.raft.app.data.quoteBlockStatusFor
import build.raft.app.data.quoteChipExcerpt
import build.raft.app.data.serializeInlineQuoteReply
import build.raft.app.data.splitBareQuoteRefs
import build.raft.app.model.QuoteBlockStatus
import build.raft.app.model.QuoteBlockStatusKind
import build.raft.app.model.ResolvedInlineQuote
import build.raft.app.model.ServerId
import build.raft.app.origin
import build.raft.app.resolve
import build.raft.app.resources.*

/*
 * Quote replies in a message (botiverse/slock #15536 / #16027 / #16210):
 * - Each server-verified quote block renders as a one-line quote chip (avatar, semibold author,
 *   truncated excerpt; tapping jumps to the quoted message).
 * - Unverified/degraded blocks keep their excerpt as a plain Markdown blockquote without the
 *   `> msg=<id>` line.
 */

/**
 * Where a message that came without its resolved quotes (a live one) reads them: this viewer's
 * store, provided by the thread page. None (fixtures, previews): such quotes stay plain blockquotes.
 */
internal val LocalThreadResolvedQuotesStore = compositionLocalOf<SharedResolvedQuotesStore?> { null }

/**
 * Ambient quote-reply capabilities for a conversation page (avatar lookup, composer quote
 * insertion queue, feedback toasts, and jump callback). Kept in one object so
 * `SharedThreadRouteContentContent` stays well below its JVM bytecode ceiling.
 */
@Stable
internal class ThreadQuoteReplyHost(
    avatarLookup: ThreadQuoteChipAvatarLookup = ThreadQuoteChipAvatarLookup.Empty,
    onJumpToQuotedMessage: ((String) -> Unit)? = null,
    onFallbackPlainQuote: ((String) -> Unit)? = null,
    onQuoteFeedback: ((ThreadComposerQuoteFeedback) -> Unit)? = null,
    lookupMessageById: (String) -> RaftThreadMessageItem? = { null },
    loadedMessagesProvider: () -> List<RaftThreadMessageItem> = { emptyList() },
) {
    var avatarLookup by mutableStateOf(avatarLookup)
        private set
    var onJumpToQuotedMessage by mutableStateOf(onJumpToQuotedMessage)
        private set
    var pendingInsertRequest by mutableStateOf<ThreadComposerInsertQuoteRequest?>(null)
        private set

    private var onFallbackPlainQuoteFn: ((String) -> Unit)? = onFallbackPlainQuote
    private var onQuoteFeedbackFn: ((ThreadComposerQuoteFeedback) -> Unit)? = onQuoteFeedback
    private var lookupMessageByIdFn: (String) -> RaftThreadMessageItem? = lookupMessageById
    private var loadedMessagesFn: () -> List<RaftThreadMessageItem> = loadedMessagesProvider
    private var insertNonceCounter: Int = 0

    internal fun update(
        avatarLookup: ThreadQuoteChipAvatarLookup,
        onJumpToQuotedMessage: ((String) -> Unit)?,
        onFallbackPlainQuote: ((String) -> Unit)?,
        onQuoteFeedback: ((ThreadComposerQuoteFeedback) -> Unit)?,
        lookupMessageById: (String) -> RaftThreadMessageItem?,
        loadedMessagesProvider: () -> List<RaftThreadMessageItem>,
    ) {
        this.avatarLookup = avatarLookup
        this.onJumpToQuotedMessage = onJumpToQuotedMessage
        this.onFallbackPlainQuoteFn = onFallbackPlainQuote
        this.onQuoteFeedbackFn = onQuoteFeedback
        this.lookupMessageByIdFn = lookupMessageById
        this.loadedMessagesFn = loadedMessagesProvider
    }

    fun requestInsertQuote(insert: ThreadComposerQuoteInsert) {
        val quote = insert.quote
        if (quote != null && quote.excerpt.isNotBlank()) {
            ThreadComposerQuoteMetaCache.remember(quote)
            insertNonceCounter += 1
            pendingInsertRequest = ThreadComposerInsertQuoteRequest(nonce = insertNonceCounter, quote = quote)
        } else if (insert.fallbackMarkdown.isNotBlank()) {
            onFallbackPlainQuoteFn?.invoke(insert.fallbackMarkdown)
        }
    }

    fun consumeInsertRequest(request: ThreadComposerInsertQuoteRequest) {
        if (pendingInsertRequest?.nonce == request.nonce) {
            pendingInsertRequest = null
        }
    }

    fun reportFeedback(feedback: ThreadComposerQuoteFeedback) {
        onQuoteFeedbackFn?.invoke(feedback)
    }

    fun lookupMessage(messageId: String): RaftThreadMessageItem? = lookupMessageByIdFn(messageId)

    fun loadedMessages(): List<RaftThreadMessageItem> = loadedMessagesFn()
}

internal val LocalThreadQuoteReplyHost = compositionLocalOf { ThreadQuoteReplyHost() }

/**
 * Builds and keeps [ThreadQuoteReplyHost] in sync for a live thread page. Extracted outside
 * `SharedThreadRouteContentContent` to keep its bytecode size well below the JVM budget.
 */
@Composable
internal fun rememberThreadQuoteReplyHost(
    serverId: String?,
    renderedThread: RaftThreadScreenPayload,
    timelineMessages: List<RaftThreadMessageItem>,
    serverMembersStore: SharedServerMembersStore?,
    currentSession: StoredAuthSession?,
    memberAvatarResolver: RaftMemberAvatarResolver,
    composerDraftViewModel: SharedThreadComposerDraftViewModel,
    threadViewModel: SharedThreadViewModel,
    bridge: BridgeModule,
    originMessage: RaftThreadMessageItem? = renderedThread.originMessage,
): ThreadQuoteReplyHost {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotBlank() }?.let(::ServerId)
    val duplicateToastLabel = stringResource(Res.string.thread_quote_reply_duplicate)
    val limitToastLabel = stringResource(Res.string.thread_quote_reply_limit_reached, MAX_INLINE_QUOTES_PER_MESSAGE)
    val currentDuplicateLabel by rememberUpdatedState(duplicateToastLabel)
    val currentLimitLabel by rememberUpdatedState(limitToastLabel)

    val loadedMessages =
        remember(timelineMessages, originMessage) {
            if (originMessage != null && timelineMessages.none { it.id == originMessage.id }) {
                listOf(originMessage) + timelineMessages
            } else {
                timelineMessages
            }
        }
    val serverMembers =
        remember(serverMembersStore, cleanServerId, loadedMessages.size) {
            if (serverMembersStore != null && cleanServerId != null) {
                serverMembersStore.currentServerMembers(cleanServerId)
            } else {
                emptyList()
            }
        }
    val currentUser = currentSession?.user
    val avatarLookup =
        remember(loadedMessages, serverMembers, currentUser, memberAvatarResolver) {
            ThreadQuoteChipAvatarLookup { messageId, authorName, authorType ->
                resolveQuoteAuthorAvatar(
                    messageId = messageId,
                    authorName = authorName,
                    authorType = authorType,
                    loadedMessages = loadedMessages,
                    members = serverMembers,
                    currentUser = currentUser,
                    memberAvatarResolver = memberAvatarResolver,
                )
            }
        }
    val jumpToQuoted =
        remember(threadViewModel) {
            { quotedMessageId: String ->
                threadViewModel.dispatch(
                    SharedThreadIntent.JumpToMessage(
                        messageId = quotedMessageId,
                        switchToTab = RaftThreadTab.Chat.wireValue,
                        unreadThreadPill = false,
                    )
                )
            }
        }
    val fallbackPlainQuote =
        remember(composerDraftViewModel) {
            { markdown: String ->
                composerDraftViewModel.dispatch(SharedThreadComposerDraftIntent.AppendQuote(markdown))
            }
        }
    val reportFeedback =
        remember(bridge) {
            { feedback: ThreadComposerQuoteFeedback ->
                when (feedback) {
                    ThreadComposerQuoteFeedback.Duplicate -> bridge.toast(currentDuplicateLabel)
                    is ThreadComposerQuoteFeedback.LimitReached -> bridge.toast(currentLimitLabel)
                }
            }
        }
    val host = remember { ThreadQuoteReplyHost() }
    host.update(
        avatarLookup = avatarLookup,
        onJumpToQuotedMessage = jumpToQuoted,
        onFallbackPlainQuote = fallbackPlainQuote,
        onQuoteFeedback = reportFeedback,
        lookupMessageById = { id -> loadedMessages.firstOrNull { it.id == id } },
        loadedMessagesProvider = { loadedMessages },
    )
    return host
}

/** One piece of a quote reply's body, in order. */
internal sealed interface ThreadQuoteReplyBlock {
    /** Markdown drawn as the message body is: text, and degraded quotes without a status as plain blockquotes. */
    data class Markdown(val markdown: String) : ThreadQuoteReplyBlock

    /** A verified quote: rendered as a one-line quote chip; [passageEdited] replaces the excerpt with the edited note. */
    data class Card(
        val blockIndex: Int,
        val excerpt: String,
        val quote: ResolvedInlineQuote,
        val passageEdited: Boolean = false,
    ) : ThreadQuoteReplyBlock

    /** A quote whose ref could not be resolved or exceeded the card cap: rendered as a plain blockquote isolated from chat code-block folding. */
    data class DegradedQuote(
        val blockIndex: Int,
        val markdown: String,
    ) : ThreadQuoteReplyBlock

    /**
     * A quote whose original message cannot be shown (`deleted`/`hidden`, `unavailable`, `edited`
     * without resolved metadata, or a bare `> msg=<id>` blockquote): one muted non-clickable line,
     * or an empty box while [waiting] on `/resolved-quotes`.
     */
    data class Status(
        val key: String,
        val testTag: String,
        val status: QuoteBlockStatusKind,
        val waiting: Boolean = false,
    ) : ThreadQuoteReplyBlock
}

/** Parsed segments with bare `> msg=<id>` blockquotes split out of text runs (web `QuoteReplyBlocks.tsx`). */
internal sealed interface ThreadQuoteRenderSegment {
    data class Text(val text: String) : ThreadQuoteRenderSegment

    data class QuoteBlock(val block: MessageQuoteSegment.QuoteBlock) : ThreadQuoteRenderSegment

    data class BareRef(val refId: String) : ThreadQuoteRenderSegment
}

internal fun parseThreadQuoteRenderSegments(content: String): List<ThreadQuoteRenderSegment> {
    if (!hasSameConversationQuoteRef(content)) {
        return if (content.isNotEmpty()) listOf(ThreadQuoteRenderSegment.Text(content)) else emptyList()
    }
    return parseMessageQuoteSegments(content).flatMap { segment ->
        when (segment) {
            is MessageQuoteSegment.QuoteBlock -> listOf(ThreadQuoteRenderSegment.QuoteBlock(segment))
            is MessageQuoteSegment.Text ->
                splitBareQuoteRefs(segment.text).map { piece ->
                    when (piece) {
                        is BareQuoteRefSegment.Text -> ThreadQuoteRenderSegment.Text(piece.text)
                        is BareQuoteRefSegment.BareRef -> ThreadQuoteRenderSegment.BareRef(piece.refId)
                    }
                }
        }
    }
}

/**
 * web QuoteReplyBlocks (botiverse/slock #16210 / #18101 / #18122): the body's pieces.
 * - Bare `> msg=<id>` blockquotes render as non-clickable unavailable status lines.
 * - Quote blocks with `deleted` (`hidden`) or `unavailable` status (explicit or placeholder) render
 *   as non-clickable muted status lines (or an empty loading box when [hydrationPending] for an
 *   unresolved broadcast placeholder).
 * - Verified quote blocks (within [MAX_INLINE_QUOTES_PER_MESSAGE]) render as quote chips, with
 *   [ThreadQuoteReplyBlock.Card.passageEdited] set when the quoted passage was edited out.
 * - Unresolved `edited` quote blocks render as a muted status line; other unverified blocks stay
 *   plain blockquotes without `msg=<id>`.
 */
internal fun threadQuoteReplyBlocks(
    segments: List<MessageQuoteSegment>,
    resolvedQuotes: Map<String, ResolvedInlineQuote>,
    hasAttachments: Boolean = false,
    quoteStatuses: Map<String, QuoteBlockStatus>? = null,
    hydrationPending: Boolean = false,
): List<ThreadQuoteReplyBlock> {
    val expanded =
        segments.flatMap { segment ->
            when (segment) {
                is MessageQuoteSegment.QuoteBlock -> listOf(ThreadQuoteRenderSegment.QuoteBlock(segment))
                is MessageQuoteSegment.Text ->
                    splitBareQuoteRefs(segment.text).map { piece ->
                        when (piece) {
                            is BareQuoteRefSegment.Text -> ThreadQuoteRenderSegment.Text(piece.text)
                            is BareQuoteRefSegment.BareRef -> ThreadQuoteRenderSegment.BareRef(piece.refId)
                        }
                    }
            }
        }
    return threadQuoteReplyBlocksFromRenderSegments(
        segments = expanded,
        resolvedQuotes = resolvedQuotes,
        quoteStatuses = quoteStatuses,
        hydrationPending = hydrationPending,
        hasAttachments = hasAttachments,
    )
}

internal fun threadQuoteReplyBlocksFromRenderSegments(
    segments: List<ThreadQuoteRenderSegment>,
    resolvedQuotes: Map<String, ResolvedInlineQuote>,
    quoteStatuses: Map<String, QuoteBlockStatus>? = null,
    hydrationPending: Boolean = false,
    hasAttachments: Boolean = false,
    isolateDegradedQuotes: Boolean = false,
): List<ThreadQuoteReplyBlock> {
    val blocks = mutableListOf<ThreadQuoteReplyBlock>()
    val markdown = mutableListOf<String>()
    fun flushMarkdown() {
        if (markdown.isEmpty()) return
        blocks += ThreadQuoteReplyBlock.Markdown(markdown.joinToString("\n\n"))
        markdown.clear()
    }
    segments.forEachIndexed { index, segment ->
        when (segment) {
            is ThreadQuoteRenderSegment.Text -> {
                // web QuoteReplyBlocks `hasAttachments` (botiverse/slock #17700): a quote sent with
                // files and no words stores the quotes plus the attachments-only placeholder; that
                // last text is not drawn.
                val placeholderTail =
                    hasAttachments && index == segments.lastIndex && isAttachmentsOnlyPlaceholder(segment.text)
                if (segment.text.isNotBlank() && !placeholderTail) markdown += segment.text
            }
            is ThreadQuoteRenderSegment.BareRef -> {
                flushMarkdown()
                blocks +=
                    ThreadQuoteReplyBlock.Status(
                        key = "bare-$index",
                        testTag = threadQuoteReplyBareStatusTestTag(index),
                        status = QuoteBlockStatusKind.Unavailable,
                        waiting = false,
                    )
            }
            is ThreadQuoteRenderSegment.QuoteBlock -> {
                val block = segment.block
                val status = quoteBlockStatusFor(quoteStatuses, block.blockIndex, block.refId, block.excerpt)
                if (status == QuoteBlockStatusKind.Deleted || status == QuoteBlockStatusKind.Unavailable) {
                    val hasExplicitStatus = quoteStatuses?.containsKey(block.blockIndex.toString()) == true
                    val waiting = status == QuoteBlockStatusKind.Unavailable && hydrationPending && !hasExplicitStatus
                    flushMarkdown()
                    blocks +=
                        ThreadQuoteReplyBlock.Status(
                            key = "status-${block.blockIndex}",
                            testTag = threadQuoteReplyStatusTestTag(block.blockIndex),
                            status = status,
                            waiting = waiting,
                        )
                } else {
                    val quote =
                        resolvedQuotes[block.blockIndex.toString()]
                            ?.takeIf { block.blockIndex < MAX_INLINE_QUOTES_PER_MESSAGE }
                    if (quote != null) {
                        flushMarkdown()
                        blocks +=
                            ThreadQuoteReplyBlock.Card(
                                blockIndex = block.blockIndex,
                                excerpt = block.excerpt,
                                quote = quote,
                                passageEdited = status == QuoteBlockStatusKind.Edited,
                            )
                    } else if (status == QuoteBlockStatusKind.Edited) {
                        flushMarkdown()
                        blocks +=
                            ThreadQuoteReplyBlock.Status(
                                key = "status-${block.blockIndex}",
                                testTag = threadQuoteReplyStatusTestTag(block.blockIndex),
                                status = QuoteBlockStatusKind.Edited,
                                waiting = false,
                            )
                    } else if (isolateDegradedQuotes) {
                        flushMarkdown()
                        blocks +=
                            ThreadQuoteReplyBlock.DegradedQuote(
                                blockIndex = block.blockIndex,
                                markdown = formatPlainBlockquote(block.excerpt),
                            )
                    } else {
                        markdown += formatPlainBlockquote(block.excerpt)
                    }
                }
            }
        }
    }
    flushMarkdown()
    return blocks
}

/** web QuoteReplyPreview `my-1.5`: the space between a quote chip and the text around it. */
private val ThreadQuoteReplyBlockGap = 6.dp

internal fun threadQuoteReplyCardTestTag(blockIndex: Int): String = "thread_quote_reply_card_$blockIndex"

/**
 * A message body with its quote replies (web QuoteReplyBlocks, slock #18101 / #18122). [markdown]
 * draws a piece of Markdown as the message body does; when a body has no same-conversation quote
 * ref, it is drawn by [markdown] whole with zero extra work. [resolvedQuotes] / [quoteStatuses]:
 * the message's own ([RaftThreadMessageItem.resolvedQuotes], [RaftThreadMessageItem.quoteStatuses]);
 * a hydrated or refreshed answer in [LocalThreadResolvedQuotesStore] supersedes them.
 * [sourceBody]: the untranslated server content used as the store lookup key (defaults to [body]).
 * [onJumpToQuotedMessage] gets the quoted message's id; null leaves the chips non-interactive (a
 * share image, a preview).
 */
@Composable
internal fun ThreadQuoteReplyBody(
    messageId: String,
    body: String,
    resolvedQuotes: Map<String, ResolvedInlineQuote>?,
    onJumpToQuotedMessage: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    alignEnd: Boolean = false,
    /** The message has attachments: a last text that is only the attachments-only placeholder is not drawn. */
    hasAttachments: Boolean = false,
    quoteStatuses: Map<String, QuoteBlockStatus>? = null,
    sourceBody: String = body,
    avatarLookup: ThreadQuoteChipAvatarLookup = LocalThreadQuoteReplyHost.current.avatarLookup,
    markdown: @Composable (String) -> Unit,
) {
    val mayHaveQuote =
        remember(body, sourceBody) {
            hasSameConversationQuoteRef(sourceBody) || (body != sourceBody && hasSameConversationQuoteRef(body))
        }
    if (!mayHaveQuote) {
        markdown(body)
        return
    }
    val hydration =
        rememberThreadQuoteHydration(
            messageId = messageId,
            sourceBody = sourceBody,
            messageResolvedQuotes = resolvedQuotes,
            messageQuoteStatuses = quoteStatuses,
        )
    val effectiveBody =
        if (body == sourceBody && hydration.content != null) {
            hydration.content
        } else {
            body
        }
    val segments = remember(effectiveBody) { parseThreadQuoteRenderSegments(effectiveBody) }
    if (segments.none { it is ThreadQuoteRenderSegment.QuoteBlock || it is ThreadQuoteRenderSegment.BareRef }) {
        markdown(effectiveBody)
        return
    }
    val isolateDegradedQuotes = LocalRaftCodeBlockCollapseHost.current != null
    val blocks =
        remember(segments, hydration.resolvedQuotes, hydration.quoteStatuses, hydration.pending, hasAttachments, isolateDegradedQuotes) {
            threadQuoteReplyBlocksFromRenderSegments(
                segments = segments,
                resolvedQuotes = hydration.resolvedQuotes,
                quoteStatuses = hydration.quoteStatuses,
                hydrationPending = hydration.pending,
                hasAttachments = hasAttachments,
                isolateDegradedQuotes = isolateDegradedQuotes,
            )
        }
    val only = blocks.singleOrNull()
    if (only is ThreadQuoteReplyBlock.Markdown) {
        // No quote resolved and no status line: the body as one piece of Markdown, its quotes plain.
        markdown(only.markdown)
        return
    }
    if (only is ThreadQuoteReplyBlock.DegradedQuote) {
        CompositionLocalProvider(LocalRaftCodeBlockCollapseHost provides null) {
            markdown(only.markdown)
        }
        return
    }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(ThreadQuoteReplyBlockGap),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        blocks.forEachIndexed { index, block ->
            when (block) {
                is ThreadQuoteReplyBlock.Markdown ->
                    key("markdown", index) {
                        RaftCodeBlockCollapseScopedHost(prefix = "seg$index") {
                            markdown(block.markdown)
                        }
                    }
                is ThreadQuoteReplyBlock.DegradedQuote ->
                    key("quote-degraded", block.blockIndex) {
                        CompositionLocalProvider(LocalRaftCodeBlockCollapseHost provides null) {
                            markdown(block.markdown)
                        }
                    }
                is ThreadQuoteReplyBlock.Card ->
                    key("quote", block.blockIndex) {
                        CompositionLocalProvider(LocalRaftCodeBlockCollapseHost provides null) {
                            ThreadQuoteReplyChip(
                                block = block,
                                avatarLookup = avatarLookup,
                                onJump = onJumpToQuotedMessage,
                            )
                        }
                    }
                is ThreadQuoteReplyBlock.Status ->
                    key("quote-status", block.key) {
                        CompositionLocalProvider(LocalRaftCodeBlockCollapseHost provides null) {
                            val statusText =
                                if (block.waiting) {
                                    null
                                } else {
                                    when (block.status) {
                                        QuoteBlockStatusKind.Deleted -> stringResource(Res.string.thread_quote_reply_deleted)
                                        QuoteBlockStatusKind.Unavailable -> stringResource(Res.string.thread_quote_reply_cant_view)
                                        QuoteBlockStatusKind.Edited -> stringResource(Res.string.thread_quote_reply_passage_edited)
                                    }
                                }
                            ThreadQuoteStatusLine(
                                text = statusText,
                                modifier = Modifier.testTag(block.testTag),
                            )
                        }
                    }
            }
        }
    }
}

private data class ThreadQuoteHydration(
    val resolvedQuotes: Map<String, ResolvedInlineQuote>,
    val quoteStatuses: Map<String, QuoteBlockStatus>?,
    val content: String?,
    val pending: Boolean,
)

/**
 * The quotes and statuses of a message: its own when it came with them, superseded by any hydrated
 * or live-refreshed answer in [LocalThreadResolvedQuotesStore] (`GET /messages/:id/resolved-quotes`).
 */
@Composable
private fun rememberThreadQuoteHydration(
    messageId: String,
    sourceBody: String,
    messageResolvedQuotes: Map<String, ResolvedInlineQuote>?,
    messageQuoteStatuses: Map<String, QuoteBlockStatus>?,
): ThreadQuoteHydration {
    val store = LocalThreadResolvedQuotesStore.current
    val serverId = LocalThreadViewerServerId.current?.takeIf { it.isNotBlank() }
    val validMessageId = isQuoteReplyMessageId(messageId)
    val needsInitialHydration = messageResolvedQuotes == null && store != null && serverId != null && validMessageId
    val snapshot =
        if (store != null && serverId != null && validMessageId) {
            val flow = remember(store, serverId, messageId, sourceBody) { store.hydrationFlow(serverId, messageId, sourceBody) }
            val collected by flow.collectAsState(initial = store.hydrationFor(serverId, messageId, sourceBody))
            LaunchedEffect(store, serverId, messageId, sourceBody, needsInitialHydration) {
                if (needsInitialHydration) store.request(serverId, messageId, sourceBody)
            }
            collected
        } else {
            null
        }
    val payload = snapshot?.payload
    val effectiveResolvedQuotes = payload?.resolvedQuotes ?: messageResolvedQuotes.orEmpty()
    val effectiveQuoteStatuses = payload?.quoteStatuses ?: messageQuoteStatuses
    val effectiveContent = payload?.content
    val pending =
        when {
            snapshot == null -> false
            snapshot.pending -> true
            needsInitialHydration && payload == null && !snapshot.failed -> true
            else -> false
        }
    return ThreadQuoteHydration(
        resolvedQuotes = effectiveResolvedQuotes,
        quoteStatuses = effectiveQuoteStatuses,
        content = effectiveContent,
        pending = pending,
    )
}

/**
 * web QuoteReplyPreview (botiverse/slock #16210 / #18122): a server-verified quote in a message
 * body, as the same one-line quote chip the composer shows (avatar, semibold author, truncated
 * excerpt, without ×). Pressing jumps to the quoted message; read-only when [onJump] is null.
 * When [ThreadQuoteReplyBlock.Card.passageEdited] is true, shows the localized edited note without
 * leading ellipsis while keeping author and jump.
 */
@Composable
private fun ThreadQuoteReplyChip(
    block: ThreadQuoteReplyBlock.Card,
    avatarLookup: ThreadQuoteChipAvatarLookup,
    onJump: ((String) -> Unit)?,
) {
    val quote = block.quote
    val authorName = quote.authorName.ifBlank { stringResource(Res.string.thread_comments_unknown_author) }
    val chipExcerpt =
        if (block.passageEdited) {
            stringResource(Res.string.thread_quote_reply_passage_edited)
        } else {
            quoteChipExcerpt(block.excerpt, quote.isPartial)
                .ifBlank { stringResource(Res.string.thread_quote_reply_empty_excerpt) }
        }
    val groupLabel = stringResource(Res.string.thread_quote_reply_chip_group, authorName, chipExcerpt.take(120))
    val jumpLabel =
        if (onJump != null) {
            stringResource(Res.string.thread_quote_reply_chip_jump, authorName, chipExcerpt.take(120))
        } else {
            null
        }
    val avatar =
        remember(avatarLookup, quote.messageId, authorName, quote.authorType) {
            avatarLookup.resolve(quote.messageId, authorName, quote.authorType)
        }
    ThreadQuoteChipFrame(
        authorName = authorName,
        excerpt = chipExcerpt,
        avatar = avatar,
        chipLabel = groupLabel,
        modifier = Modifier.testTag(threadQuoteReplyCardTestTag(block.blockIndex)),
        mainModifier = Modifier.testTag(threadQuoteReplyChipTestTag(block.blockIndex)),
        onJump = if (onJump != null) ({ onJump(quote.messageId) }) else null,
        jumpLabel = jumpLabel,
    )
}

/** Wire authorType (`"user" | "agent" | "external_projection" | "system"`) for [PendingComposerQuote]. */
internal fun RaftThreadMessageItem.quoteReplyAuthorType(): String =
    when {
        authorKind.equals("agent", ignoreCase = true) -> "agent"
        externalAuthor != null -> "external_projection"
        authorKind.equals("human", ignoreCase = true) || authorKind.equals("user", ignoreCase = true) -> "user"
        else -> "system"
    }

/**
 * web MessageItem `canQuoteThisMessage`: a sent chat message with words of its own, not a system
 * message, an action or message card, a forward, a retracted message or a cut Activity preview.
 */
internal fun RaftThreadMessageItem.canQuoteReply(): Boolean =
    isQuoteReplyMessageId(id) &&
        isForwardableOrdinaryChatMessage() &&
        !hasLocalSendState() &&
        !isRetracted &&
        !hasActivityCutBody() &&
        messageCardRevisionOf(metadata) == null &&
        !isVoiceCallRecordMessage() &&
        body.isNotBlank()

/**
 * The message's Markdown as this reader sees it (web `readerMessageContent`, botiverse/slock #19396):
 * a live room broadcast's `message.body` carries the server's neutral placeholder where each quote's
 * words go until this reader's `/resolved-quotes` answer lands in [resolvedQuotesStore]. Falls back
 * to [body] when no hydrated projection exists for this reader/server/body.
 */
internal fun resolveHydratedMessageBody(
    messageId: String,
    body: String,
    resolvedQuotesStore: SharedResolvedQuotesStore?,
    serverId: String?,
): String {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return body
    if (resolvedQuotesStore == null || !isQuoteReplyMessageId(messageId) || !hasSameConversationQuoteRef(body)) {
        return body
    }
    return resolvedQuotesStore.hydrationFor(cleanServerId, messageId, body).payload?.content ?: body
}

internal fun resolveHydratedMessageBody(
    message: RaftThreadMessageItem,
    resolvedQuotesStore: SharedResolvedQuotesStore?,
    serverId: String?,
): String = resolveHydratedMessageBody(message.id, message.body, resolvedQuotesStore, serverId)

/**
 * Reactively observes this reader's hydrated Markdown for [message] from
 * [LocalThreadResolvedQuotesStore] (web `useHydratedQuoteContent(message.id) ?? message.content`,
 * botiverse/slock #19396). Messages without a same-conversation quote ref skip flow collection.
 */
@Composable
internal fun rememberHydratedMessageBody(
    message: RaftThreadMessageItem,
    serverIdOverride: String? = null,
): String {
    val store = LocalThreadResolvedQuotesStore.current
    val serverId = (serverIdOverride ?: LocalThreadViewerServerId.current)?.trim()?.takeIf { it.isNotEmpty() }
    val mayHaveQuote = remember(message.body) { hasSameConversationQuoteRef(message.body) }
    if (store == null || serverId == null || !mayHaveQuote || !isQuoteReplyMessageId(message.id)) {
        return message.body
    }
    val flow = remember(store, serverId, message.id, message.body) { store.hydrationFlow(serverId, message.id, message.body) }
    val snapshot by flow.collectAsState(initial = store.hydrationFor(serverId, message.id, message.body))
    return snapshot.payload?.content ?: message.body
}

/**
 * The message menu's Quote (web `handleQuoteWholeMessage`): the message's opening line as a quote
 * reply of it, for the composer; null when the message can't be quoted.
 */
internal fun threadMessageMenuQuote(
    message: RaftThreadMessageItem,
    resolvedBody: String = message.body,
): String? =
    if (message.canQuoteReply()) threadWholeMessageQuote(resolvedBody, message.id) else null

/** Structured whole-message quote for the multi-quote composer; null when the message can't be quoted. */
internal fun threadMessageMenuPendingQuote(
    message: RaftThreadMessageItem,
    authorName: String = message.authorName,
    resolvedBody: String = message.body,
): PendingComposerQuote? {
    if (!message.canQuoteReply()) return null
    val excerpt = buildWholeMessageQuoteExcerpt(resolvedBody).excerpt
    if (excerpt.isBlank()) return null
    return PendingComposerQuote(
        messageId = message.id,
        authorName = authorName.ifBlank { message.authorName },
        authorType = message.quoteReplyAuthorType(),
        excerpt = excerpt,
        isPartial = false,
        createdAt = message.timestampLabel,
    )
}

/** Structured quote insert for a text selection (or whole message when [selectedText] is blank). */
internal fun threadSelectionQuoteInsert(
    selectedText: String,
    markdown: String,
    message: RaftThreadMessageItem?,
    authorName: String? = null,
    isPartialOverride: Boolean? = null,
): ThreadComposerQuoteInsert {
    val cleanSelection = selectedText.trim()
    val fallbackSource = cleanSelection.ifBlank { threadSelectTextSheetText(markdown, ThreadSelectTextMode.Markdown) }
    val fallbackMarkdown = formatThreadMessageQuote(fallbackSource)
    if (message == null || !message.canQuoteReply()) {
        return ThreadComposerQuoteInsert(quote = null, fallbackMarkdown = fallbackMarkdown)
    }
    val isPartial = isPartialOverride ?: cleanSelection.isNotEmpty()
    val excerpt =
        if (isPartial) {
            cleanSelection
        } else {
            buildWholeMessageQuoteExcerpt(markdown).excerpt.ifBlank { cleanSelection }
        }
    if (excerpt.isBlank()) {
        return ThreadComposerQuoteInsert(quote = null, fallbackMarkdown = fallbackMarkdown)
    }
    return ThreadComposerQuoteInsert(
        quote =
            PendingComposerQuote(
                messageId = message.id,
                authorName = authorName?.takeIf(String::isNotBlank) ?: message.authorName,
                authorType = message.quoteReplyAuthorType(),
                excerpt = excerpt,
                isPartial = isPartial,
                createdAt = message.timestampLabel,
            ),
        fallbackMarkdown = fallbackMarkdown,
    )
}

/** A whole message quoted (web `buildWholeMessageQuoteExcerpt`): its first line, cut at 120; null when nothing is left. */
internal fun threadWholeMessageQuote(body: String, messageId: String): String? {
    if (!isQuoteReplyMessageId(messageId)) return null
    val excerpt = buildWholeMessageQuoteExcerpt(body).excerpt
    return if (excerpt.isBlank()) null else serializeInlineQuoteReply(excerpt, messageId, "")
}

/**
 * A picked passage quoted (web selection quote with its source message): a quote reply of
 * [messageId], or the plain `> ` blockquote when there is no server message to point at (a send
 * still on its way).
 */
internal fun threadSelectionQuote(text: String, messageId: String?): String =
    if (messageId != null && isQuoteReplyMessageId(messageId) && text.isNotBlank()) {
        serializeInlineQuoteReply(text, messageId, "")
    } else {
        formatThreadMessageQuote(text)
    }
