package com.tencent.kuiklybase.markdown.model

import build.raft.app.RaftCoreInternalApi

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

/** A source-accurate inline reference recognized by the Raft Markdown dialect. */
data class RaftMarkdownInlineRef(
    val sourceText: String,
    val startOffset: Int,
    val endOffset: Int,
)

/**
 * Raft's GFM extension for `@member`, `#channel`, `#channel:thread`,
 * `dm:@peer:thread`, numeric `#task`, and conversation-qualified task
 * (`#channel:#7`, `dm:@peer:#7`) and message (`#channel msg=id`,
 * `#channel:thread msg=id`, `dm:@peer msg=id`, `dm:@peer:thread msg=id`) references,
 * and an agent's Lounge (`lounge:@agent`, `lounge:@agent:thread`, `lounge:@agent:#7`,
 * `lounge:@agent msg=id`, `lounge:@agent:thread msg=id`).
 *
 * GFM parses first and therefore owns nesting. Raft recognition runs only on
 * source ranges not claimed by Markdown links/definitions, images, code,
 * math, autolinks, or HTML. The dialect does not need to duplicate Markdown
 * delimiter matching or maintain an exclusion scanner for each new construct.
 */
object RaftMarkdownDialect {
    /** Collects refs from the already-built Raft Markdown AST. */
    fun inlineRefs(tree: ASTNode, content: String): List<RaftMarkdownInlineRef> {
        val refs = mutableListOf<RaftMarkdownInlineRef>()
        tree.collectRaftMarkdownInlineRefs(content, refs)
        return refs
    }
}

private fun ASTNode.collectRaftMarkdownInlineRefs(
    content: String,
    result: MutableList<RaftMarkdownInlineRef>,
) {
    if (type in RaftMarkdownOwningTypes) {
        return
    }
    if (type == RaftMarkdownTokenTypes.REFERENCE) {
        result +=
            RaftMarkdownInlineRef(
                sourceText = content.substring(startOffset, endOffset),
                startOffset = startOffset,
                endOffset = endOffset,
            )
        return
    }
    children.forEach { child -> child.collectRaftMarkdownInlineRefs(content, result) }
}

private val RaftMarkdownOwningTypes: Set<IElementType> =
    setOf(
        MarkdownElementTypes.CODE_SPAN,
        MarkdownElementTypes.CODE_BLOCK,
        MarkdownElementTypes.CODE_FENCE,
        MarkdownElementTypes.HTML_BLOCK,
        MarkdownElementTypes.AUTOLINK,
        MarkdownElementTypes.LINK_DEFINITION,
        MarkdownElementTypes.INLINE_LINK,
        MarkdownElementTypes.SHORT_REFERENCE_LINK,
        MarkdownElementTypes.FULL_REFERENCE_LINK,
        MarkdownElementTypes.IMAGE,
        MarkdownTokenTypes.HTML_TAG,
        GFMTokenTypes.GFM_AUTOLINK,
        // Math is source, like code: an `@name` in a formula is not a mention
        // (web: raft-shared markdownStructure CODE_TYPES, slock #10813).
        GFMElementTypes.INLINE_MATH,
        GFMElementTypes.BLOCK_MATH,
    )

@RaftCoreInternalApi fun String.raftMarkdownSyntaxCandidateRanges(start: Int = 0, end: Int = length): List<IntRange> {
    val result = mutableListOf<IntRange>()
    var cursor = start.coerceAtLeast(0)
    val boundedEnd = end.coerceAtMost(length)
    while (cursor < boundedEnd) {
        val range = raftInlineRefRange(cursor, boundedEnd)?.takeIf { it.last < boundedEnd }
        // A `lounge:@…` token is claimed whole, ref or not (Web `createRaftMalformedLoungeRefRegex`):
        // nothing inside it (`@ops` of `lounge:@ops.x`, `#7` of `lounge:@ops:#7a`) is another ref. Like
        // the Web's, the token ends at its second `:` (`lounge:@ops:#7` of `lounge:@ops:#7:#8`).
        val loungeEnd = raftLoungeTokenEnd(cursor)
        if (range != null) {
            result += range
            cursor = maxOf(range.last + 1, loungeEnd)
        } else if (loungeEnd > cursor) {
            cursor = loungeEnd
        } else {
            // Another tracker's number after its word (`PR #58`, `Issue #55`, `PRs #57, #58`):
            // claim its `#N` numbers as plain text so they become neither task refs nor numeric
            // channel refs (Web `createRaftExternalTrackerNumberRegex`, slock #19258).
            val trackerEnd = raftExternalTrackerNumberEnd(cursor, boundedEnd)
            if (trackerEnd != null && trackerEnd > cursor) {
                cursor = trackerEnd
            } else {
                cursor++
            }
        }
    }
    return result
}

/**
 * The ref starting at [start]. [messageRefs] false reads only its target: the `#channel` of a
 * `#channel msg=id` whose tail the lexer gave to something else.
 */
@RaftCoreInternalApi fun String.raftInlineRefRange(start: Int, boundedEnd: Int = length, messageRefs: Boolean = true): IntRange? {
    if (start >= length) return null
    // `lounge:@agent…` (Web `raftRefs.ts`: the lounge passes run before `dm:@` and mentions). A
    // backslash escapes only punctuation in Markdown, so `\lounge:@ops` is still the ref.
    if (isRaftLoungeTokenStart(start)) return raftLoungeRange(start, boundedEnd, messageRefs)
    if (this[start] != '#' && this[start] != '@' && !startsWith("dm:@", start, ignoreCase = true)) return null
    if (isRaftMarkdownEscaped(start)) return null
    return when {
        startsWith("dm:@", start, ignoreCase = true) -> raftDirectMessageRange(start, boundedEnd, messageRefs)
        this[start] == '@' -> if (isRaftMentionBoundary(start - 1)) raftMentionRange(start) else null
        else -> raftHashRange(start, boundedEnd, messageRefs)
    }
}

private fun String.raftDirectMessageRange(start: Int, boundedEnd: Int, messageRefs: Boolean): IntRange? {
    val peerStart = start + 4
    if (peerStart >= length || !this[peerStart].isRaftAsciiWordCharacter()) return null
    var peerEnd = peerStart + 1
    var count = 1
    while (peerEnd < length && count < 64 && this[peerEnd].isRaftDirectMessagePeerPart()) {
        peerEnd++
        count++
    }
    // `dm:@name~agent` / `dm:@name~human` pins the peer kind when a human and
    // an agent share a name (Web `RAFT_REF_DM_PEER_PATTERN`). `~` never occurs
    // in a name, so any other suffix is not a DM target: claim the whole
    // malformed token so the app layer renders it as plain text instead of
    // letting the `@name` inside it become a different target.
    if (peerEnd < length && this[peerEnd] == '~') {
        val kindEnd = raftDirectMessagePeerKindEnd(peerEnd)
        if (kindEnd == null) return raftMalformedDirectMessageKindRange(start, peerEnd)
        peerEnd = kindEnd
    }
    // A peer longer than the scan cap is not a DM target at all.
    if (peerEnd < length && (this[peerEnd].isRaftDirectMessagePeerPart() || this[peerEnd] == '~')) return null
    if (messageRefs) raftMessageRefTailEnd(peerEnd, boundedEnd)?.let { end -> return start until end }
    // `dm:@peer:#7` is a task in the DM (Web `createRaftDmTaskRefRegex`, run
    // before the DM thread and bare DM passes).
    raftTaskRefEnd(peerEnd)?.let { taskEnd -> return start until taskEnd }
    // `dm:@peer:short` is the DM thread form. Without a valid short id the
    // token is the plain DM form `dm:@peer` (Web `createRaftDmRefRegex`: the
    // thread pass runs first, then the DM pass claims the peer part only).
    if (peerEnd < length && this[peerEnd] == ':') {
        val shortStart = peerEnd + 1
        var shortEnd = shortStart
        while (shortEnd < length && shortEnd - shortStart < 8 && this[shortEnd].isRaftShortIdPart()) {
            shortEnd++
        }
        val shortLength = shortEnd - shortStart
        if (shortLength in 6..8 && (shortEnd >= length || !this[shortEnd].isRaftShortIdPart())) {
            if (messageRefs) raftMessageRefTailEnd(shortEnd, boundedEnd)?.let { end -> return start until end }
            return start until shortEnd
        }
    }
    return start until peerEnd
}

private val RaftDirectMessagePeerKinds = listOf("agent", "human")

/** End offset after a valid `~agent` / `~human` suffix starting at [tildeIndex], or null. */
private fun String.raftDirectMessagePeerKindEnd(tildeIndex: Int): Int? {
    val kindStart = tildeIndex + 1
    val kind = RaftDirectMessagePeerKinds.firstOrNull { startsWith(it, kindStart) } ?: return null
    val kindEnd = kindStart + kind.length
    if (kindEnd < length && (this[kindEnd].isRaftDirectMessagePeerPart() || this[kindEnd] == '~')) return null
    return kindEnd
}

/**
 * `dm:@name~<unknown>[:short]`, mirroring Web `createRaftMalformedDmKindRefRegex`
 * (`dm:@[\w.-]+~[\w.~-]*(?::[\da-f]{6,8})?`).
 */
private fun String.raftMalformedDirectMessageKindRange(start: Int, tildeIndex: Int): IntRange {
    var end = tildeIndex + 1
    while (end < length && (this[end].isRaftDirectMessagePeerPart() || this[end] == '~')) end++
    if (end < length && this[end] == ':') {
        val shortStart = end + 1
        var shortEnd = shortStart
        while (shortEnd < length && shortEnd - shortStart < 8 && this[shortEnd].isRaftShortIdPart()) shortEnd++
        if (shortEnd - shortStart >= 6) end = shortEnd
    }
    return start until end
}

/** The address family of an agent's Lounge (Web `RAFT_LOUNGE_TARGET_PREFIX`), in any case. */
private const val RaftLoungeRefPrefix = "lounge:@"

private fun String.isRaftLoungeTokenStart(index: Int): Boolean =
    index < length && (this[index] == 'l' || this[index] == 'L') && startsWith(RaftLoungeRefPrefix, index, ignoreCase = true)

/**
 * The `lounge:@agent…` ref at [start], or the whole token as one plain-text claim when it is no ref.
 * Mirrors Web `raftRefs.ts` (slock #16279) in its pass order: the agent's name
 * (`[\p{L}\p{N}_-]+`) must end the token, so `lounge:@ops.x`, `lounge:@ops~agent` and a bare
 * `lounge:@` are no ref; then `lounge:@agent:#7` (`createRaftLoungeTaskRefRegex`), the thread
 * `lounge:@agent:<6-8 hex>` (`createRaftLoungeThreadRefRegex`), else `lounge:@agent`
 * (`createRaftLoungeRefRegex`). `lounge:@agent[:thread] msg=id` is a message, as `dm:@peer msg=id`
 * is here (the Web reads it as a whole target).
 */
private fun String.raftLoungeRange(start: Int, boundedEnd: Int, messageRefs: Boolean): IntRange {
    val nameStart = start + RaftLoungeRefPrefix.length
    var nameEnd = nameStart
    while (nameEnd < length && this[nameEnd].isRaftChannelPart()) nameEnd++
    if (nameEnd == nameStart || (nameEnd < length && (this[nameEnd] == '.' || this[nameEnd] == '~'))) {
        return start until raftLoungeTokenEnd(start)
    }
    if (messageRefs) raftMessageRefTailEnd(nameEnd, boundedEnd)?.let { end -> return start until end }
    raftTaskRefEnd(nameEnd)?.let { taskEnd -> return start until taskEnd }
    if (nameEnd < length && this[nameEnd] == ':') {
        val shortStart = nameEnd + 1
        var shortEnd = shortStart
        while (shortEnd < length && this[shortEnd].isRaftShortIdPart()) shortEnd++
        // The short id ends the token: no letter, digit, `_` or `-` may follow it.
        if (shortEnd - shortStart in 6..8 && (shortEnd >= length || !this[shortEnd].isRaftChannelPart())) {
            if (messageRefs) raftMessageRefTailEnd(shortEnd, boundedEnd)?.let { end -> return start until end }
            return start until shortEnd
        }
    }
    return start until nameEnd
}

/**
 * End of the `lounge:@…` token at [start] (Web `createRaftMalformedLoungeRefRegex`,
 * `lounge:@[\p{L}\p{N}_.~-]*(?::[\p{L}\p{N}_#-]*)?`), or [start] when none starts there. All of it
 * is the Lounge ref's or plain text: it never degrades into a link to someone else (`@ops`).
 */
private fun String.raftLoungeTokenEnd(start: Int): Int {
    if (!isRaftLoungeTokenStart(start)) return start
    var end = start + RaftLoungeRefPrefix.length
    while (end < length && (this[end].isRaftChannelPart() || this[end] == '.' || this[end] == '~')) end++
    if (end < length && this[end] == ':') {
        end++
        while (end < length && (this[end].isRaftChannelPart() || this[end] == '#')) end++
    }
    return end
}

private fun String.raftMentionRange(start: Int): IntRange? {
    val nameStart = start + 1
    if (nameStart >= length || !this[nameStart].isLetterOrDigit()) return null
    var end = nameStart + 1
    var count = 1
    while (end < length && count < 64 && this[end].isRaftMentionPart()) {
        end++
        count++
    }
    // `.` is legal inside a Raft handle, but sentence punctuation is not part
    // of the mention. Keep internal dots and return trailing dots to Markdown
    // text, matching Web/GFM trailing-punctuation behavior.
    while (end > nameStart && this[end - 1] == '.') end--
    return start until end
}

private fun String.raftHashRange(start: Int, boundedEnd: Int, messageRefs: Boolean): IntRange? {
    val valueStart = start + 1
    if (valueStart >= length) return null
    if (messageRefs) raftChannelMessageRefEnd(valueStart, boundedEnd)?.let { end -> return start until end }
    if (this[valueStart].isDigit()) {
        var end = valueStart + 1
        while (end < length && this[end].isDigit()) end++
        raftTaskRefEnd(end)?.let { taskEnd -> return start until taskEnd }
        raftChannelThreadShortIdEnd(end)?.let { threadEnd -> return start until threadEnd }
        if (!isRaftTaskRefBoundary(start - 1)) return null
        if (end < length && this[end].isRaftAsciiWordCharacter()) return null
        return start until end
    }
    if (!this[valueStart].isLetter()) return null

    var nameEnd = valueStart + 1
    var count = 1
    while (nameEnd < length && count < 64 && this[nameEnd].isRaftChannelPart()) {
        nameEnd++
        count++
    }
    // `#channel:#7` is a task of that channel (Web `createRaftChannelTaskRefRegex`,
    // run before the channel and bare task passes). A `:#` that does not end in a
    // well-formed task number leaves `#channel` as a channel ref, as on the Web.
    raftTaskRefEnd(nameEnd)?.let { taskEnd -> return start until taskEnd }
    if (startsWith(RaftTaskRefSeparator, nameEnd)) return start until nameEnd
    val shortStart = nameEnd + 1
    if (nameEnd < length && this[nameEnd] == ':' && shortStart < length) {
        if (this[shortStart].isWhitespace()) return start until nameEnd
        var shortEnd = shortStart
        while (shortEnd < length && shortEnd - shortStart < 8 && this[shortEnd].isRaftShortIdPart()) {
            shortEnd++
        }
        val shortLength = shortEnd - shortStart
        if (shortLength in 6..8 && (shortEnd >= length || !this[shortEnd].isRaftShortIdPart())) {
            return start until shortEnd
        }
        return null
    }
    return start until nameEnd
}

/**
 * End offset of `name[:short] msg=id` with the name at [nameStart], or null (Web
 * `createRaftMessageRefRegex`). It runs before every other `#` form, as the Web's message pass
 * does, so the whole token is claimed even when the name reads as a number or a short id.
 */
private fun String.raftChannelMessageRefEnd(nameStart: Int, boundedEnd: Int): Int? {
    var nameEnd = nameStart
    while (nameEnd < boundedEnd && this[nameEnd].isRaftChannelPart()) nameEnd++
    if (nameEnd == nameStart || nameEnd >= boundedEnd) return null
    if (this[nameEnd] != ':') return raftMessageRefTailEnd(nameEnd, boundedEnd)
    val shortStart = nameEnd + 1
    var shortEnd = shortStart
    while (shortEnd < boundedEnd && shortEnd - shortStart < 8 && this[shortEnd].isRaftShortIdPart()) shortEnd++
    if (shortEnd - shortStart < 6) return null
    return raftMessageRefTailEnd(shortEnd, boundedEnd)
}

/**
 * End offset of the `\s+msg=<id>` tail at [targetEnd], or null. The id is Web
 * `RAFT_REF_MESSAGE_ID_PATTERN` (`[A-Za-z0-9][A-Za-z0-9-]{1,63}`), which has no right boundary:
 * `msg=abc_d` is the id `abc` followed by text. The whitespace may hold a soft line break (the Web
 * matches inside one text node), but neither a hard break nor a blank line, which end that node.
 */
private fun String.raftMessageRefTailEnd(targetEnd: Int, boundedEnd: Int): Int? {
    var keyStart = targetEnd
    var lineBreaks = 0
    var spacesBeforeBreak = 0
    var spaces = 0
    while (keyStart < boundedEnd && this[keyStart].isWhitespace()) {
        when (this[keyStart]) {
            '\n' -> {
                lineBreaks++
                spacesBeforeBreak = spaces
            }
            ' ' -> spaces++
            '\r' -> Unit
            else -> spaces = 0
        }
        keyStart++
    }
    if (keyStart == targetEnd || lineBreaks > 1 || spacesBeforeBreak >= 2) return null
    if (!startsWith(RaftMessageRefKey, keyStart, ignoreCase = true)) return null
    val idStart = keyStart + RaftMessageRefKey.length
    if (idStart >= boundedEnd || !this[idStart].isRaftMessageIdStart()) return null
    var idEnd = idStart + 1
    while (idEnd < boundedEnd && idEnd - idStart < RaftMessageIdMaxLength && this[idEnd].isRaftMessageIdPart()) idEnd++
    return idEnd.takeIf { it - idStart >= 2 }
}

private const val RaftMessageRefKey = "msg="
private const val RaftMessageIdMaxLength = 64

/**
 * The task ref separator (Web `RAFT_TASK_REF_SEPARATOR`): a task ref is its
 * conversation, `:#`, then the task number (`#proj:#7`, `dm:@peer:#7`).
 */
@RaftCoreInternalApi const val RaftTaskRefSeparator = ":#"

/**
 * End offset of a `:#N` task-ref tail starting at [separatorIndex], or null.
 * Mirrors Web `RAFT_REF_TASK_NUMBER_PATTERN` (`[1-9]\d*`) and
 * `RAFT_TASK_REF_END_PATTERN`: the number must end the token, so no letter,
 * digit, `_`, `/`, `-` or a second separator may follow (`#proj:#7a`,
 * `#proj:#7/x` and `#proj:#7:#8` are not task refs).
 */
private fun String.raftTaskRefEnd(separatorIndex: Int): Int? {
    if (!startsWith(RaftTaskRefSeparator, separatorIndex)) return null
    val numberStart = separatorIndex + RaftTaskRefSeparator.length
    if (numberStart >= length || this[numberStart] !in '1'..'9') return null
    var end = numberStart + 1
    while (end < length && this[end].isDigit()) end++
    if (end < length && (this[end].isLetterOrDigit() || this[end] == '_' || this[end] == '/' || this[end] == '-')) return null
    if (startsWith(RaftTaskRefSeparator, end)) return null
    return end
}

// Left boundaries follow Web `raftRefs.ts`, per ref kind:
// - `#channel`, `#channel:short` and `dm:@peer` have none
//   (`createRaftChannelRefRegex` is a bare `#name`), so `去#proj` and `a#b`
//   are channel candidates; only a known channel becomes a chip.
// - `@name` needs a non letter/digit/`_`/`-` before it
//   (`createRaftUserRefRegex`), which keeps `alice@example.com` plain.
// - `#12` needs a non ASCII-word, non-`/` character before it and an ASCII
//   word boundary after it (`createRaftBareTaskRefRegex`, `\w`/`\b` are
//   ASCII), so `去#12` and `#12，` are tasks but `word#2` and `path/#9` are not.
private fun String.isRaftMentionBoundary(index: Int): Boolean =
    index < 0 || !(this[index].isLetterOrDigit() || this[index] == '_' || this[index] == '-')

private fun String.isRaftTaskRefBoundary(index: Int): Boolean =
    index < 0 || !(this[index].isRaftAsciiWordCharacter() || this[index] == '/')

private fun String.isRaftMarkdownEscaped(index: Int): Boolean {
    var slashCount = 0
    var cursor = index - 1
    while (cursor >= 0 && this[cursor] == '\\') {
        slashCount++
        cursor--
    }
    return slashCount % 2 == 1
}

private fun String.raftChannelThreadShortIdEnd(colonIndex: Int): Int? {
    if (colonIndex >= length || this[colonIndex] != ':') return null
    val shortStart = colonIndex + 1
    if (shortStart >= length || this[shortStart].isWhitespace()) return null
    var shortEnd = shortStart
    while (shortEnd < length && shortEnd - shortStart < 8 && this[shortEnd].isRaftShortIdPart()) {
        shortEnd++
    }
    val shortLength = shortEnd - shortStart
    return shortEnd.takeIf { shortLength in 6..8 && (shortEnd >= length || !this[shortEnd].isRaftShortIdPart()) }
}

/**
 * End offset of an external tracker number run starting at [start] (`PR #58`, `PR#58`, `issue: #55`,
 * `pull request #3`, `PRs #57, #58 and #59`), or null. Mirrors Web
 * `createRaftExternalTrackerNumberRegex` (slock #19258): whole word, case-insensitive, optional
 * `:` and spaces/tabs (no line breaks; linear on hostile whitespace), excluding `bug`/`ticket`, and
 * leaving channel-name tails (`PR #58-plans`) and higher-precedence refs (`#58:abcd1234`,
 * `#58:#7`, `#58 msg=id`) untouched.
 */
private fun String.raftExternalTrackerNumberEnd(start: Int, boundedEnd: Int): Int? {
    if (start >= boundedEnd) return null
    if (!isRaftExternalTrackerLeftBoundary(start - 1)) return null
    val wordEnd = raftExternalTrackerWordEnd(start, boundedEnd) ?: return null
    var pos = skipHorizontalSpaces(wordEnd, boundedEnd)
    if (pos < boundedEnd && this[pos] == ':') {
        pos = skipHorizontalSpaces(pos + 1, boundedEnd)
    }
    var lastNumberEnd = raftExternalTrackerNumberTokenEnd(pos, boundedEnd) ?: return null
    while (lastNumberEnd < boundedEnd) {
        val nextPos = raftExternalTrackerListSeparatorEnd(lastNumberEnd, boundedEnd) ?: break
        val nextNumberEnd = raftExternalTrackerNumberTokenEnd(nextPos, boundedEnd) ?: break
        lastNumberEnd = nextNumberEnd
    }
    return lastNumberEnd
}

private fun String.isRaftExternalTrackerLeftBoundary(index: Int): Boolean =
    index < 0 || (!this[index].isRaftAsciiWordOrDigit() && this[index] != '#' && this[index] != '@' && this[index] != '-')

private fun String.raftExternalTrackerWordEnd(start: Int, boundedEnd: Int): Int? =
    when (this[start]) {
        'p', 'P' -> {
            if (matchesKeywordAt(start, boundedEnd, "pull")) {
                val afterPull = start + 4
                var wsEnd = afterPull
                while (wsEnd < boundedEnd && this[wsEnd].isWhitespace()) wsEnd++
                if (wsEnd > afterPull) {
                    if (matchesKeywordAt(wsEnd, boundedEnd, "requests")) return wsEnd + 8
                    if (matchesKeywordAt(wsEnd, boundedEnd, "request")) return wsEnd + 7
                }
                if (afterPull < boundedEnd && (this[afterPull] == 's' || this[afterPull] == 'S')) {
                    afterPull + 1
                } else {
                    afterPull
                }
            } else if (matchesKeywordAt(start, boundedEnd, "prs")) {
                start + 3
            } else if (matchesKeywordAt(start, boundedEnd, "pr")) {
                start + 2
            } else {
                null
            }
        }
        'm', 'M' ->
            when {
                matchesKeywordAt(start, boundedEnd, "mrs") -> start + 3
                matchesKeywordAt(start, boundedEnd, "mr") -> start + 2
                else -> null
            }
        'i', 'I' ->
            when {
                matchesKeywordAt(start, boundedEnd, "issues") -> start + 6
                matchesKeywordAt(start, boundedEnd, "issue") -> start + 5
                else -> null
            }
        'g', 'G' -> if (matchesKeywordAt(start, boundedEnd, "gh")) start + 2 else null
        else -> null
    }

private fun String.raftExternalTrackerNumberTokenEnd(hashIndex: Int, boundedEnd: Int): Int? {
    if (hashIndex >= boundedEnd || this[hashIndex] != '#') return null
    val digitStart = hashIndex + 1
    if (digitStart >= boundedEnd || this[digitStart] !in '1'..'9') return null
    var end = digitStart + 1
    while (end < boundedEnd && this[end] in '0'..'9') end++
    // `PR #58-plans` names channel `#58-plans`, not a tracker number.
    if (end < length && this[end].isRaftChannelPart()) return null
    // Higher-precedence refs (`#58 msg=id`, `#58:#7`, `#58:abcd1234`) stay refs, as on Web.
    if (raftChannelMessageRefEnd(digitStart, boundedEnd) != null) return null
    if (raftTaskRefEnd(end) != null) return null
    if (raftChannelThreadShortIdEnd(end) != null) return null
    return end
}

private fun String.raftExternalTrackerListSeparatorEnd(start: Int, boundedEnd: Int): Int? {
    val afterLeadingSpace = skipHorizontalSpaces(start, boundedEnd)
    if (afterLeadingSpace < boundedEnd && this[afterLeadingSpace] == ',') {
        val afterCommaSpace = skipHorizontalSpaces(afterLeadingSpace + 1, boundedEnd)
        val afterConj = matchExternalTrackerListConjunction(afterCommaSpace, boundedEnd, allowAmpersand = false)
        if (afterConj != null) {
            val afterConjSpace = skipHorizontalSpaces(afterConj, boundedEnd)
            if (afterConjSpace > afterConj) return afterConjSpace
        }
        return afterCommaSpace
    }
    if (afterLeadingSpace > start) {
        val afterConj = matchExternalTrackerListConjunction(afterLeadingSpace, boundedEnd, allowAmpersand = true) ?: return null
        val afterConjSpace = skipHorizontalSpaces(afterConj, boundedEnd)
        if (afterConjSpace > afterConj) return afterConjSpace
    }
    return null
}

private fun String.matchExternalTrackerListConjunction(start: Int, boundedEnd: Int, allowAmpersand: Boolean): Int? =
    when {
        matchesKeywordAt(start, boundedEnd, "and") -> start + 3
        matchesKeywordAt(start, boundedEnd, "or") -> start + 2
        allowAmpersand && start < boundedEnd && this[start] == '&' -> start + 1
        else -> null
    }

private fun String.skipHorizontalSpaces(start: Int, boundedEnd: Int): Int {
    var pos = start
    while (pos < boundedEnd && (this[pos] == ' ' || this[pos] == '\t')) pos++
    return pos
}

private fun String.matchesKeywordAt(start: Int, boundedEnd: Int, keyword: String): Boolean =
    start + keyword.length <= boundedEnd && startsWith(keyword, start, ignoreCase = true)

private fun Char.isRaftAsciiWordOrDigit(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '_'

private fun Char.isRaftMentionPart(): Boolean = isLetterOrDigit() || this == '_' || this == '.' || this == '-'
private fun Char.isRaftDirectMessagePeerPart(): Boolean = isRaftAsciiWordCharacter() || this == '.' || this == '-'
private fun Char.isRaftAsciiWordCharacter(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || isDigit() || this == '_'
private fun Char.isRaftChannelPart(): Boolean = isLetterOrDigit() || this == '_' || this == '-'
private fun Char.isRaftMessageIdStart(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
private fun Char.isRaftMessageIdPart(): Boolean = isRaftMessageIdStart() || this == '-'
private fun Char.isRaftShortIdPart(): Boolean = isDigit() || this in 'a'..'f' || this in 'A'..'F'
