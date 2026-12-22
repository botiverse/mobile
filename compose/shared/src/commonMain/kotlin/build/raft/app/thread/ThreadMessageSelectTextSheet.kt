package build.raft.app.thread

import build.raft.app.resources.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftNativeSelectableText
import build.raft.app.RaftNativeTextSelection
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.stripQuoteReplyRefsForPreview
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftSegment
import build.raft.designsystem.components.RaftSegmentedControl
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.components.RaftSheetSurface
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * "Select Text" from the long-press menu (web: botiverse/slock #11467, MessageSelectTextDrawer):
 * a bottom sheet holding the message text (defaulting to clean Plain Text with Markdown syntax
 * stripped, with a compact Plain text / Markdown toggle), nothing selected, with the system's
 * long-press selection and handles, so part of it can be copied or quoted. Copy and Quote take
 * the selection made in the sheet, or the whole message when nothing is selected.
 */

internal enum class ThreadSelectTextMode {
    PlainText,
    Markdown,
}

internal const val ThreadSelectTextModeToggleTag = "thread_select_text_mode_toggle"
internal const val ThreadSelectTextModePlainTag = "thread_select_text_mode_plain"
internal const val ThreadSelectTextModeMarkdownTag = "thread_select_text_mode_markdown"

private val FenceOpenRegex = Regex("^\\s{0,3}(`{3,}|~{3,})(.*)$")
private val HeadingRegex = Regex("^#{1,6}\\s+(.*)$")
private val TrailingHeadingHashesRegex = Regex("\\s+#+\\s*$")
private val BlockquotePrefixRegex = Regex("^\\s*> ?")
private val TaskListRegex = Regex("^(\\s*)[-*+]\\s+\\[([ xX])\\]\\s+(.*)$")
private val UnorderedListRegex = Regex("^(\\s*)[-*+]\\s+(.*)$")
private val OrderedListRegex = Regex("^(\\s*\\d+\\.)\\s+(.*)$")
private val HorizontalRuleRegex = Regex("^\\s{0,3}([-*_])(?:\\s*\\1){2,}\\s*$")
private const val MarkdownEscapableChars = "\\`*_{}[]()#+-.!~|<>"

/**
 * Strips quote-reply metadata (`> msg=<id>`) and Markdown syntax from [markdown] to produce clean
 * selectable plain text, while preserving code block/inline code contents verbatim, Raft refs
 * (`@user`, `#channel`, `#wg-live:#71`), bare URLs, CJK text, `snake_case` identifiers, and clean
 * paragraph spacing.
 */
internal fun threadSelectTextPlainText(markdown: String): String {
    if (markdown.isEmpty()) return ""
    val normalized =
        stripQuoteReplyRefsForPreview(markdown)
            .replace("\r\n", "\n")
            .replace('\r', '\n')
    val lines = normalized.split('\n')
    val output = ArrayList<String>(lines.size)
    var activeFenceChar: Char? = null
    var activeFenceLen = 0
    var activeFenceQuoteDepth = 0
    var consecutiveBlankLines = 0
    var skippedSeparatorOrFence = false

    fun emitLine(line: String, verbatim: Boolean) {
        if (!verbatim && line.isBlank()) {
            if (output.isEmpty() && skippedSeparatorOrFence) return
            if (consecutiveBlankLines >= 1) return
            output += ""
            consecutiveBlankLines++
        } else {
            output += line
            consecutiveBlankLines = if (line.isBlank()) consecutiveBlankLines + 1 else 0
            skippedSeparatorOrFence = false
        }
    }

    for (rawLine in lines) {
        val fenceChar = activeFenceChar
        if (fenceChar != null) {
            val innerLine =
                if (activeFenceQuoteDepth > 0) {
                    stripBlockquoteMarkers(rawLine, maxDepth = activeFenceQuoteDepth).first
                } else {
                    rawLine
                }
            if (isFenceClose(innerLine, fenceChar, activeFenceLen)) {
                activeFenceChar = null
                activeFenceLen = 0
                activeFenceQuoteDepth = 0
                skippedSeparatorOrFence = true
            } else {
                emitLine(innerLine, verbatim = true)
            }
            continue
        }

        val (unquoted, quoteDepth) = stripBlockquoteMarkers(rawLine)

        val fenceOpen = matchFenceOpen(unquoted)
        if (fenceOpen != null) {
            activeFenceChar = fenceOpen.first
            activeFenceLen = fenceOpen.second
            activeFenceQuoteDepth = quoteDepth
            skippedSeparatorOrFence = true
            continue
        }

        if (HorizontalRuleRegex.matches(unquoted)) {
            skippedSeparatorOrFence = true
            continue
        }

        if (unquoted.isBlank()) {
            emitLine("", verbatim = false)
            continue
        }

        val heading = HeadingRegex.matchEntire(unquoted)
        if (heading != null) {
            val headingContent = heading.groupValues[1].replace(TrailingHeadingHashesRegex, "").trimEnd()
            emitLine(stripInlineMarkdown(headingContent), verbatim = false)
            continue
        }

        val taskItem = TaskListRegex.matchEntire(unquoted)
        if (taskItem != null) {
            val indent = taskItem.groupValues[1]
            val checked = taskItem.groupValues[2].equals("x", ignoreCase = true)
            val marker = if (checked) "☑ " else "☐ "
            emitLine(indent + marker + stripInlineMarkdown(taskItem.groupValues[3]), verbatim = false)
            continue
        }

        val unordered = UnorderedListRegex.matchEntire(unquoted)
        if (unordered != null) {
            val indent = unordered.groupValues[1]
            emitLine("$indent• ${stripInlineMarkdown(unordered.groupValues[2])}", verbatim = false)
            continue
        }

        val ordered = OrderedListRegex.matchEntire(unquoted)
        if (ordered != null) {
            val prefix = ordered.groupValues[1]
            emitLine("$prefix ${stripInlineMarkdown(ordered.groupValues[2])}", verbatim = false)
            continue
        }

        emitLine(stripInlineMarkdown(unquoted), verbatim = false)
    }

    while (output.isNotEmpty() && output.last().isEmpty() && lines.last().isNotBlank()) {
        output.removeAt(output.lastIndex)
    }

    return output.joinToString("\n")
}

private fun stripBlockquoteMarkers(line: String, maxDepth: Int = Int.MAX_VALUE): Pair<String, Int> {
    var current = line
    var depth = 0
    while (depth < maxDepth) {
        val match = BlockquotePrefixRegex.find(current) ?: break
        current = current.substring(match.range.last + 1)
        depth++
    }
    return current to depth
}

private fun matchFenceOpen(line: String): Pair<Char, Int>? {
    val match = FenceOpenRegex.matchEntire(line) ?: return null
    val marker = match.groupValues[1]
    val info = match.groupValues[2]
    val fenceChar = marker[0]
    if (fenceChar == '`' && '`' in info) return null
    return fenceChar to marker.length
}

private fun isFenceClose(line: String, fenceChar: Char, fenceLen: Int): Boolean {
    val trimmedStart = line.trimStart { it == ' ' }
    val leadingSpaces = line.length - trimmedStart.length
    if (leadingSpaces > 3) return false
    var count = 0
    while (count < trimmedStart.length && trimmedStart[count] == fenceChar) {
        count++
    }
    if (count < fenceLen) return false
    for (idx in count until trimmedStart.length) {
        if (!trimmedStart[idx].isWhitespace()) return false
    }
    return true
}

private fun Char.isAsciiAlnum(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

private data class ParsedBracketLink(val label: String, val endIndex: Int)

private sealed interface InlineMarkdownToken {
    data class Literal(val text: String) : InlineMarkdownToken

    class Delimiter(
        val char: Char,
        var count: Int,
        var canOpen: Boolean,
        var canClose: Boolean,
    ) : InlineMarkdownToken
}

private fun stripInlineMarkdown(text: String): String {
    if (text.isEmpty()) return ""
    val tokens = ArrayList<InlineMarkdownToken>()
    val literal = StringBuilder()
    fun flushLiteral() {
        if (literal.isNotEmpty()) {
            tokens += InlineMarkdownToken.Literal(literal.toString())
            literal.clear()
        }
    }

    var i = 0
    val n = text.length
    while (i < n) {
        val ch = text[i]

        if (ch == '\\' && i + 1 < n && text[i + 1] in MarkdownEscapableChars) {
            literal.append(text[i + 1])
            i += 2
            continue
        }

        if (ch == '`') {
            var ticks = 0
            while (i + ticks < n && text[i + ticks] == '`') ticks++
            val closeStart = findClosingBackticks(text, start = i + ticks, tickCount = ticks)
            if (closeStart >= 0) {
                var inner = text.substring(i + ticks, closeStart)
                if (inner.length >= 2 && inner.startsWith(' ') && inner.endsWith(' ') && inner.any { it != ' ' }) {
                    inner = inner.substring(1, inner.length - 1)
                }
                literal.append(inner)
                i = closeStart + ticks
            } else {
                literal.append(text.substring(i, i + ticks))
                i += ticks
            }
            continue
        }

        if ((ch == 'h' || ch == 'H') &&
            (text.startsWith("https://", startIndex = i, ignoreCase = true) ||
                text.startsWith("http://", startIndex = i, ignoreCase = true))
        ) {
            var end = i
            while (end < n && !text[end].isWhitespace() && text[end] != '<' && text[end] != '>') {
                end++
            }
            literal.append(text.substring(i, end))
            i = end
            continue
        }

        if (ch == '!' && i + 1 < n && text[i + 1] == '[') {
            val parsed = parseBracketLink(text, startBracket = i + 1)
            if (parsed != null) {
                val alt = stripInlineMarkdown(parsed.label).trim()
                if (alt.isNotEmpty()) literal.append(alt)
                i = parsed.endIndex
                continue
            }
        }

        if (ch == '[') {
            val parsed = parseBracketLink(text, startBracket = i)
            if (parsed != null) {
                literal.append(stripInlineMarkdown(parsed.label))
                i = parsed.endIndex
                continue
            }
        }

        if (ch == '*' || ch == '_' || ch == '~') {
            var runLen = 0
            while (i + runLen < n && text[i + runLen] == ch) runLen++
            val prev = if (i > 0) text[i - 1] else null
            val next = if (i + runLen < n) text[i + runLen] else null
            val leftFlanking = next != null && !next.isWhitespace()
            val rightFlanking = prev != null && !prev.isWhitespace()
            val canOpen: Boolean
            val canClose: Boolean
            when (ch) {
                '~' -> {
                    canOpen = runLen == 2 && leftFlanking
                    canClose = runLen == 2 && rightFlanking
                }
                '_' -> {
                    val prevAlnum = prev != null && prev.isAsciiAlnum()
                    val nextAlnum = next != null && next.isAsciiAlnum()
                    canOpen = leftFlanking && !prevAlnum
                    canClose = rightFlanking && !nextAlnum
                }
                else -> {
                    canOpen = leftFlanking
                    canClose = rightFlanking
                }
            }
            if (canOpen || canClose) {
                flushLiteral()
                tokens += InlineMarkdownToken.Delimiter(ch, runLen, canOpen, canClose)
            } else {
                literal.append(text.substring(i, i + runLen))
            }
            i += runLen
            continue
        }

        literal.append(ch)
        i++
    }
    flushLiteral()

    for (closerIndex in tokens.indices) {
        val closer = tokens[closerIndex] as? InlineMarkdownToken.Delimiter ?: continue
        while (closer.canClose && closer.count > 0) {
            var openerIndex = -1
            for (candidate in closerIndex - 1 downTo 0) {
                val opener = tokens[candidate] as? InlineMarkdownToken.Delimiter ?: continue
                if (opener.char != closer.char || !opener.canOpen || opener.count <= 0) continue
                if (closer.char == '~' && (opener.count != 2 || closer.count != 2)) continue
                openerIndex = candidate
                break
            }
            if (openerIndex < 0) break
            val opener = tokens[openerIndex] as InlineMarkdownToken.Delimiter
            val use = if (opener.count >= 2 && closer.count >= 2) 2 else 1
            opener.count -= use
            closer.count -= use
            for (mid in openerIndex + 1 until closerIndex) {
                val inner = tokens[mid] as? InlineMarkdownToken.Delimiter ?: continue
                inner.canOpen = false
                inner.canClose = false
            }
        }
    }

    val out = StringBuilder(text.length)
    for (token in tokens) {
        when (token) {
            is InlineMarkdownToken.Literal -> out.append(token.text)
            is InlineMarkdownToken.Delimiter -> repeat(token.count) { out.append(token.char) }
        }
    }
    return out.toString()
}

private fun findClosingBackticks(text: String, start: Int, tickCount: Int): Int {
    var j = start
    val n = text.length
    while (j < n) {
        if (text[j] == '`') {
            var count = 0
            while (j + count < n && text[j + count] == '`') count++
            if (count == tickCount) return j
            j += count
        } else {
            j++
        }
    }
    return -1
}

private fun parseBracketLink(text: String, startBracket: Int): ParsedBracketLink? {
    val n = text.length
    var j = startBracket + 1
    var bracketDepth = 1
    while (j < n && bracketDepth > 0) {
        when (text[j]) {
            '\\' -> j += if (j + 1 < n) 2 else 1
            '`' -> {
                var ticks = 0
                while (j + ticks < n && text[j + ticks] == '`') ticks++
                val close = findClosingBackticks(text, j + ticks, ticks)
                j = if (close >= 0) close + ticks else j + ticks
            }
            '[' -> {
                bracketDepth++
                j++
            }
            ']' -> {
                bracketDepth--
                if (bracketDepth > 0) j++
            }
            else -> j++
        }
    }
    if (bracketDepth != 0) return null
    val closeBracket = j
    if (closeBracket + 1 >= n || text[closeBracket + 1] != '(') return null
    var k = closeBracket + 2
    var parenDepth = 1
    while (k < n && parenDepth > 0) {
        when (text[k]) {
            '\\' -> k += if (k + 1 < n) 2 else 1
            '(' -> {
                parenDepth++
                k++
            }
            ')' -> {
                parenDepth--
                if (parenDepth > 0) k++
            }
            else -> k++
        }
    }
    if (parenDepth != 0) return null
    return ParsedBracketLink(
        label = text.substring(startBracket + 1, closeBracket),
        endIndex = k + 1,
    )
}

/**
 * What the sheet shows, and Copy copies with nothing selected:
 * - [ThreadSelectTextMode.PlainText] (default): clean plain text via [threadSelectTextPlainText].
 * - [ThreadSelectTextMode.Markdown]: raw Markdown with quote-reply `> msg=<id>` lines removed via
 *   [stripQuoteReplyRefsForPreview] (web MessageSelectTextDrawer `displayText`, botiverse/slock #16158).
 */
internal fun threadSelectTextSheetText(
    markdown: String,
    mode: ThreadSelectTextMode = ThreadSelectTextMode.PlainText,
): String =
    when (mode) {
        ThreadSelectTextMode.PlainText -> threadSelectTextPlainText(markdown)
        ThreadSelectTextMode.Markdown -> stripQuoteReplyRefsForPreview(markdown)
    }

/** The text Copy copies: the selection in the sheet, else the whole message in the active [mode]. */
internal fun threadSelectTextSheetSource(
    selectedText: String,
    markdown: String,
    mode: ThreadSelectTextMode = ThreadSelectTextMode.PlainText,
): String = selectedText.takeIf { it.isNotBlank() } ?: threadSelectTextSheetText(markdown, mode)

/**
 * Quote's Markdown: with [quoteMessageId] (a sent message's), a quote reply of it (web
 * MessageSelectTextDrawer with its `messageId`): the selection, or with nothing selected the
 * message's opening line ([threadWholeMessageQuote], read from the Markdown as written, as the web's
 * `buildWholeMessageQuoteExcerpt(markdown)`). Without one, the plain blockquote (`> ` on every line)
 * the other quotes use.
 */
internal fun threadSelectTextSheetQuote(
    selectedText: String,
    markdown: String,
    quoteMessageId: String? = null,
    mode: ThreadSelectTextMode = ThreadSelectTextMode.Markdown,
): String =
    when {
        quoteMessageId == null -> formatThreadMessageQuote(threadSelectTextSheetSource(selectedText, markdown, mode))
        selectedText.isNotBlank() -> threadSelectionQuote(selectedText, quoteMessageId)
        else -> threadWholeMessageQuote(markdown, quoteMessageId) ?: formatThreadMessageQuote(threadSelectTextSheetText(markdown, mode))
    }

/**
 * The composer a quote lands in. On mobile each page has one composer and every message in its
 * list belongs to that page's conversation: a channel (or DM) message quotes into the channel
 * composer, a message in a reply thread (its parent included) into that thread's composer.
 * [None]: the page shows no composer (not joined, read-only, a locked joint channel), so the
 * sheet offers Copy only.
 */
internal enum class ThreadSelectTextQuoteTarget {
    ChannelComposer,
    ThreadComposer,
    None
}

internal fun threadSelectTextQuoteTarget(
    surfaceKind: String,
    composerAvailable: Boolean,
): ThreadSelectTextQuoteTarget =
    when {
        !composerAvailable -> ThreadSelectTextQuoteTarget.None
        surfaceKind == RaftThreadSurfaceKind.ReplyThread -> ThreadSelectTextQuoteTarget.ThreadComposer
        else -> ThreadSelectTextQuoteTarget.ChannelComposer
    }

/**
 * The selection a footer button acts on. It is read when the finger goes down on the footer
 * (a tap elsewhere may collapse the selection before the click lands) and dropped when that
 * gesture ends, so a press that slid off a button and never clicked cannot leave a stale
 * selection for a later click (Kirby's web fix). A click with no press in flight (a screen
 * reader's) reads the live selection.
 */
internal class ThreadSelectTextPressSelection {
    private var atPress: String? = null

    fun onPress(selectedText: String) {
        atPress = selectedText
    }

    fun onGestureEnd() {
        atPress = null
    }

    fun take(live: () -> String): String {
        val selected = atPress ?: live()
        atPress = null
        return selected
    }
}

/** Snapshots [selection] for [press] before the buttons see the down; clears it after they saw the up. */
private fun Modifier.threadSelectTextPressSnapshot(
    press: ThreadSelectTextPressSelection,
    selection: RaftNativeTextSelection,
): Modifier =
    pointerInput(press, selection) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            press.onPress(selection.selectedText())
            do {
                // Final pass: the button's click (Main pass, on the up) has already run.
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
            press.onGestureEnd()
        }
    }

/**
 * Touch long-press trigger that opens a Select Text sheet on non-message surfaces (task hand-off
 * cards, task conversation title/description) without consuming short taps (links, mentions) or
 * drags/scrolls (mirrors `RaftMarkdownLinkLongPress`). Passes [onLongPress] as the [pointerInput]
 * key, so callers should remember it alongside the state it mutates.
 */
internal fun Modifier.threadLongPressToSelectText(
    enabled: Boolean,
    onLongPress: () -> Unit,
): Modifier {
    if (!enabled) return this
    return pointerInput(onLongPress) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // Leave mouse interactions to pointer selection and clicks.
            if (down.type == PointerType.Mouse) return@awaitEachGesture
            val touchSlop = viewConfiguration.touchSlop
            // Non-null: the press became a tap, drag past touchSlop, or multi-touch before timeout.
            val endedEarly =
                withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    var ended = false
                    while (!ended) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        ended =
                            event.changes.size > 1 ||
                                change == null ||
                                !change.pressed ||
                                (change.position - down.position).getDistance() > touchSlop
                    }
                    true
                }
            if (endedEarly != null) return@awaitEachGesture
            onLongPress()
            // Consume on Initial until pointer release so lifting the finger never clicks a link underneath.
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
                if (event.changes.none { it.pressed }) break
            }
        }
    }
}

/**
 * Compact header row above the selectable text: optional sender/time byline on the left,
 * Plain text / Markdown segmented toggle on the right.
 */
@Composable
internal fun ThreadSelectTextHeaderRow(
    byline: String,
    bylineColor: Color,
    mode: ThreadSelectTextMode,
    onModeChange: (ThreadSelectTextMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val typography = RaftTheme.typography
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (byline.isNotEmpty()) {
            RaftText(
                text = byline,
                modifier = Modifier.weight(1f),
                style = typography.footnote,
                color = bylineColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        RaftSegmentedControl(
            modifier = Modifier.testTag(ThreadSelectTextModeToggleTag),
        ) {
            RaftSegment(
                text = stringResource(Res.string.thread_select_text_mode_plain),
                selected = mode == ThreadSelectTextMode.PlainText,
                onClick = { onModeChange(ThreadSelectTextMode.PlainText) },
                modifier = Modifier.testTag(ThreadSelectTextModePlainTag),
            )
            RaftSegment(
                text = stringResource(Res.string.thread_select_text_mode_markdown),
                selected = mode == ThreadSelectTextMode.Markdown,
                onClick = { onModeChange(ThreadSelectTextMode.Markdown) },
                modifier = Modifier.testTag(ThreadSelectTextModeMarkdownTag),
            )
        }
    }
}

/**
 * The sheet in its window. [onCopy] gets the text to copy (the sheet stays open); [onQuote] gets
 * the Markdown quote, and the caller closes the sheet before inserting it, so the composer can
 * take focus. A null [onQuote] (no composer on this page) leaves Copy alone. [quoteMessageId]: the
 * message a quote replies to ([threadSelectTextSheetQuote]); null quotes plain text.
 */
@Composable
internal fun ThreadMessageSelectTextSheet(
    markdown: String,
    senderName: String,
    timeLabel: String,
    textStyle: TextStyle,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onQuote: ((String) -> Unit)?,
    quoteMessageId: String? = null,
    onQuoteSelection: ((String) -> Unit)? = null,
) {
    RaftDesignSystemTheme {
        ThreadMessageSelectTextSheetContent(
            markdown = markdown,
            senderName = senderName,
            timeLabel = timeLabel,
            textStyle = textStyle,
            onDismiss = onDismiss,
            onCopy = onCopy,
            onQuote = onQuote,
            inWindow = true,
            quoteMessageId = quoteMessageId,
            onQuoteSelection = onQuoteSelection,
        )
    }
}

/** The sheet; [inWindow] false draws the surface alone (fixtures), bounded by [modifier]. */
@Composable
internal fun ThreadMessageSelectTextSheetContent(
    markdown: String,
    senderName: String,
    timeLabel: String,
    textStyle: TextStyle,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onQuote: ((String) -> Unit)?,
    inWindow: Boolean,
    modifier: Modifier = Modifier,
    quoteMessageId: String? = null,
    onQuoteSelection: ((String) -> Unit)? = null,
) {
    var mode by remember(markdown) { mutableStateOf(ThreadSelectTextMode.PlainText) }
    val selection = remember(markdown, mode) { RaftNativeTextSelection() }
    val press = remember(markdown, mode) { ThreadSelectTextPressSelection() }
    val shownText = remember(markdown, mode) { threadSelectTextSheetText(markdown, mode) }
    val title = stringResource(Res.string.thread_action_select_text)
    val hint = stringResource(Res.string.thread_select_text_hint)
    val colors = RaftTheme.colors
    val body: @Composable ColumnScope.() -> Unit = {
        val byline = listOf(senderName, timeLabel).filter { it.isNotBlank() }.joinToString(" · ")
        ThreadSelectTextHeaderRow(
            byline = byline,
            bylineColor = colors.foreground,
            mode = mode,
            onModeChange = { mode = it },
        )
        key(mode) {
            RaftNativeSelectableText(
                text = shownText,
                // The message body's size and face (the reader's text-size setting), in the theme's ink.
                style = textStyle.copy(color = colors.foreground),
                // #proj-mobile:#731: the text view owns the scroll, up to the room the sheet has left
                // under the header row, so its handles autoscroll it at its edges; the header and the
                // Copy / Quote row stay put.
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .testTag("thread_message_selection_text"),
                selection = selection,
                scrollsItself = true,
            )
        }
    }
    val actions: @Composable RowScope.() -> Unit = {
        RaftButton(
            text = stringResource(Res.string.common_copy),
            onClick = { onCopy(threadSelectTextSheetSource(press.take(selection::selectedText), markdown, mode)) },
            modifier = Modifier.weight(1f).threadSelectTextPressSnapshot(press, selection),
            size = RaftButtonSize.Lg,
            leadingIcon = { RaftSlotIcon(RaftLucideIconName.Copy) },
        )
        if (onQuoteSelection != null || onQuote != null) {
            RaftButton(
                text = stringResource(Res.string.thread_action_quote),
                onClick = {
                    val picked = press.take(selection::selectedText)
                    if (onQuoteSelection != null) {
                        onQuoteSelection(picked)
                    } else {
                        onQuote?.invoke(threadSelectTextSheetQuote(picked, markdown, quoteMessageId))
                    }
                },
                modifier = Modifier.weight(1f).threadSelectTextPressSnapshot(press, selection),
                size = RaftButtonSize.Lg,
                leadingIcon = { RaftSlotIcon(RaftLucideIconName.TextQuote) },
            )
        }
    }
    if (inWindow) {
        RaftSheet(
            onDismissRequest = onDismiss,
            title = title,
            modifier = modifier,
            description = hint,
            showClose = true,
            closeLabel = stringResource(Res.string.common_close),
            rowActions = actions,
            contentScrolls = false,
            content = body,
        )
    } else {
        RaftSheetSurface(
            title = title,
            modifier = modifier,
            description = hint,
            onClose = onDismiss,
            closeLabel = stringResource(Res.string.common_close),
            rowActions = actions,
            contentScrolls = false,
            content = body,
        )
    }
}
