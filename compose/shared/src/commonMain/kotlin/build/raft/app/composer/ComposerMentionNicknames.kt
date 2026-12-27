package build.raft.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.data.ThreadSendMessageMention
import build.raft.app.data.normalizeRaftUnicodeNfc
import build.raft.designsystem.tokens.RaftRadius
import kotlin.concurrent.Volatile

/**
 * Mentions by nickname (`#proj-mobile:#755`, botiverse/slock `#19931`, `mention_nicknames_v0`):
 * - Duplicate-nickname disambiguation (`mentionNamesakeHandles`) shared by sent messages and the
 *   composer so both render `@<nickname>` plus monospace `0.8125x` regular 70%-opacity `<handle>`
 *   for namesakes.
 * - Composer handle ownership & prose-only longest-match range rules (`composerHandleOwners`,
 *   `composerMentionPlaces`, `composerWrittenMentionHandles`, `composerMentionsWritten`).
 * - Atomic Backspace, cut/paste & undo/IME-commit mention restoration (`ComposerMentionEditTracker`).
 * - OutputTransformation renderer (`ThreadComposerMentionNicknamesController`) for phones, tablets,
 *   and collapsed desktop composers (and shared with `ThreadComposerLiveMarkdownController` when
 *   expanded live Markdown is active).
 *
 * The underlying `TextFieldState` text stays `@handle` at all times so drafts, clipboard copy/cut,
 * and sent wire payloads keep exact `@handle` bytes.
 */

internal const val MentionNamesakeHandleFontScale: Float = 0.8125f
internal const val MentionNamesakeHandleAlpha: Float = 0.7f

internal fun mentionIdentity(type: String, id: String): String = "$type:$id"

internal fun mentionIdentity(mention: ThreadSendMessageMention): String =
    mentionIdentity(mention.type, mention.id)

@Immutable
internal data class MentionNamesakeCandidate(
    val type: String,
    val id: String,
    val handle: String,
    val displayName: String?,
    val isListed: Boolean = true,
)

/**
 * Exact port of web `mentionNamesakeHandles` (`packages/web/src/components/message/mentionLabel.ts`):
 * returns `mentionIdentity -> handle` for everyone whose trimmed, NFC-normalized nickname
 * (case-sensitive exact match, falling back to handle when displayName is blank) is shared by
 * another listed member in the server/channel.
 *
 * A deleted or unlisted agent (`isListed == false`) never makes anyone else a namesake, while its
 * own old mentions still receive its handle when a listed member shares its nickname.
 * External Slack/Feishu members (`type == "external"`) are excluded.
 */
internal fun mentionNamesakeHandles(
    candidates: List<MentionNamesakeCandidate>,
): Map<String, String> {
    if (candidates.isEmpty()) return emptyMap()
    val effectiveByIdentity = LinkedHashMap<String, MentionNamesakeCandidate>(candidates.size)
    for (candidate in candidates) {
        if (candidate.type == ComposerStructuredMentionExternalType) continue
        val cleanHandle = candidate.handle.trim().removePrefix("@").trim()
        val cleanId = candidate.id.trim()
        if (cleanHandle.isEmpty() || cleanId.isEmpty()) continue
        val key = mentionIdentity(candidate.type, cleanId)
        val existing = effectiveByIdentity[key]
        if (existing == null) {
            effectiveByIdentity[key] = candidate.copy(id = cleanId, handle = cleanHandle)
        } else if (!existing.isListed && candidate.isListed) {
            effectiveByIdentity[key] = existing.copy(isListed = true)
        }
    }
    if (effectiveByIdentity.size < 2) return emptyMap()

    fun normalizedNickname(candidate: MentionNamesakeCandidate): String {
        val raw = candidate.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: candidate.handle
        return normalizeRaftUnicodeNfc(raw)
    }

    val holders = HashMap<String, MutableSet<String>>(effectiveByIdentity.size)
    for ((identity, candidate) in effectiveByIdentity) {
        if (!candidate.isListed) continue
        val nickname = normalizedNickname(candidate)
        if (nickname.isEmpty()) continue
        holders.getOrPut(nickname) { HashSet(2) }.add(identity)
    }

    val handles = HashMap<String, String>()
    for ((identity, candidate) in effectiveByIdentity) {
        val nickname = normalizedNickname(candidate)
        val sharing = holders[nickname] ?: continue
        val minOthers = if (identity in sharing) 1 else 0
        if (sharing.size > minOthers) {
            handles[identity] = candidate.handle
        }
    }
    return handles
}

@Immutable
internal data class ComposerMentionCandidate(
    val type: String,
    val id: String,
    val name: String,
    val displayName: String?,
)

@Immutable
internal data class ComposerMentionUnit(
    val type: String,
    val id: String,
    val name: String,
    /** Visible label: `@<nickname>` (or `@<handle>` when nickname is absent). */
    val label: String,
    /** Handle appended after [label] when another listed member shares the nickname; null otherwise. */
    val handle: String?,
) {
    val renderedText: String
        get() = if (handle.isNullOrBlank()) label else "$label $handle"
}

@Immutable
internal data class ComposerMentionPlace(
    val name: String,
    val from: Int,
    val to: Int,
)

internal enum class ComposerWrittenMentionHow {
    Typed,
    Pasted,
    Restored,
}

internal data class ComposerWrittenMentions(
    val how: ComposerWrittenMentionHow,
    val handles: List<String> = emptyList(),
    val mentions: List<ThreadSendMessageMention> = emptyList(),
)

/**
 * Exact port of web `handleOwners` (`packages/web/src/features/composer/composerMentionRules.ts`):
 * maps each known handle to the unique mentionable [ThreadSendMessageMention] it names, or `null`
 * when:
 * - two people/agents share the handle;
 * - the handle belongs only to a linked Slack/Feishu external member (picker-only);
 * - the owner cannot be mentioned here (e.g. outside a private channel or current user excluded).
 */
internal fun composerHandleOwners(
    candidates: List<ComposerMentionCandidate>,
    others: List<ThreadSendMessageMention>,
): Map<String, ThreadSendMessageMention?> {
    val people = LinkedHashMap<String, MutableSet<String>>()
    fun addPerson(type: String, id: String, name: String) {
        val cleanName = name.trim().removePrefix("@").trim()
        val cleanId = id.trim()
        if (cleanName.isEmpty() || cleanId.isEmpty()) return
        people.getOrPut(cleanName) { HashSet(2) }.add(mentionIdentity(type, cleanId))
    }

    val mentionable = LinkedHashMap<String, ThreadSendMessageMention>()
    for (candidate in candidates) {
        if (candidate.type == ComposerStructuredMentionExternalType) continue
        val cleanName = candidate.name.trim().removePrefix("@").trim()
        val cleanId = candidate.id.trim()
        if (cleanName.isEmpty() || cleanId.isEmpty()) continue
        addPerson(candidate.type, cleanId, cleanName)
        mentionable[cleanName] = ThreadSendMessageMention(type = candidate.type, id = cleanId, name = cleanName)
    }
    for (other in others) {
        if (other.type == ComposerStructuredMentionExternalType) continue
        addPerson(other.type, other.id, other.name)
    }

    val owners = LinkedHashMap<String, ThreadSendMessageMention?>()
    for ((name, holders) in people) {
        owners[name] = if (holders.size == 1) mentionable[name] else null
    }
    for (candidate in candidates) {
        if (candidate.type == ComposerStructuredMentionExternalType) {
            val cleanName = candidate.name.trim().removePrefix("@").trim()
            if (cleanName.isNotEmpty() && !owners.containsKey(cleanName)) {
                owners[cleanName] = null
            }
        }
    }
    return owners
}

/**
 * Resolves a pasted `@handle` when a CJK particle is stuck right onto a non-CJK handle (e.g.
 * `@ops的` -> `ops`), matching `resolveRaftMentionHandle` in `botiverse/slock`.
 * Never splits inside one script (e.g. `@小林子` never degrades to `小林`), and prefers an exact
 * known handle (`ops君`) over stripping.
 */
internal fun resolvePastedMentionHandle(
    written: String,
    isKnownHandle: (String) -> Boolean,
): String? {
    if (written.isEmpty()) return null
    if (isKnownHandle(written)) return written
    // Only split at the first CJK suffix transition after a non-CJK prefix.
    var index = 0
    var sawNonCjk = false
    while (index < written.length) {
        val cp = written.raftCodePointAtCompat(index)
        if (cp.isMentionCjkSuffixStart()) {
            if (!sawNonCjk) return null
            val prefix = written.substring(0, index)
            return prefix.takeIf { it.isNotEmpty() && isKnownHandle(it) }
        }
        sawNonCjk = true
        index += if (cp > 0xFFFF) 2 else 1
    }
    return null
}

/**
 * Exact port of web `mentionsWritten` (`composerMentionRules.ts`).
 * Restored mentions keep their exact person while still in [candidates]. Written handles resolve
 * via [owners] (using [resolvePastedMentionHandle] for [ComposerWrittenMentionHow.Pasted]).
 */
internal fun composerMentionsWritten(
    written: ComposerWrittenMentions,
    owners: Map<String, ThreadSendMessageMention?>,
    candidates: List<ComposerMentionCandidate>,
): List<ThreadSendMessageMention> {
    val currentIdentities = candidates.mapTo(HashSet(candidates.size)) { mentionIdentity(it.type, it.id) }
    val found = ArrayList<ThreadSendMessageMention>()
    for (mention in written.mentions) {
        if (mentionIdentity(mention) in currentIdentities) {
            found += mention
        }
    }
    for (rawHandle in written.handles) {
        val handle =
            if (written.how == ComposerWrittenMentionHow.Pasted) {
                resolvePastedMentionHandle(rawHandle) { owners.containsKey(it) }
            } else {
                rawHandle
            }
        val owner = if (handle != null) owners[handle] else null
        if (owner != null) {
            found += owner
        }
    }
    if (found.isEmpty()) return emptyList()
    val seenNames = HashSet<String>(found.size)
    return found.filter { seenNames.add(it.name) }
}

private val MentionConversationRefPrefixRegex = Regex("(?:^|[^\\p{L}\\p{N}_-])(?:dm|lounge):$", RegexOption.IGNORE_CASE)
private val MentionMarkdownLinkRegex = Regex("""\[[^\]\n]*\]\([^)\n]*\)""")
private val MentionEscapedUserRefRegex = Regex("""\\<@[^>\s]+>""")
private val MentionBareUrlRegex = Regex("""https?://[^\s<>]+""")

private fun namesMentionConversation(source: String, at: Int): Boolean {
    if (at <= 0) return false
    val start = (at - 8).coerceAtLeast(0)
    return MentionConversationRefPrefixRegex.containsMatchIn(source.substring(start, at))
}

private fun isInMentionEmailAddress(source: String, from: Int, to: Int): Boolean {
    if (from <= 0 || to + 1 >= source.length) return false
    val prev = source[from - 1]
    val prevIsWord = prev.isLetterOrDigit() || prev == '_'
    if (!prevIsWord) return false
    if (source[to] != '.') return false
    val afterDot = source[to + 1]
    return afterDot in 'a'..'z' || afterDot in 'A'..'Z' || afterDot in '0'..'9'
}

/**
 * Returns a string of the exact same length as [source] where non-prose regions (block quotes,
 * fenced code blocks, inline code spans, markdown links, escaped user refs, bare URLs) are masked
 * with spaces so offsets map 1:1 to [source].
 */
internal fun maskNonProseForMentionPlaces(source: String): String {
    if (source.isEmpty()) return source
    val chars = source.toCharArray()

    // 1. Mask block-quote lines & fenced code blocks line-by-line preserving exact offsets & newlines.
    var lineStart = 0
    var fenceChar: Char? = null
    var fenceLen = 0
    while (lineStart <= chars.size) {
        var lineEnd = lineStart
        while (lineEnd < chars.size && chars[lineEnd] != '\n') lineEnd++
        val line = source.substring(lineStart, lineEnd)
        val trimmedStart = line.trimStart()
        val isQuoted = trimmedStart.startsWith(">")
        if (fenceChar == null) {
            val openerChar =
                when {
                    trimmedStart.startsWith("```") -> '`'
                    trimmedStart.startsWith("~~~") -> '~'
                    else -> null
                }
            if (openerChar != null) {
                fenceChar = openerChar
                fenceLen = trimmedStart.takeWhile { it == openerChar }.length
                for (i in lineStart until lineEnd) chars[i] = ' '
            } else if (isQuoted) {
                for (i in lineStart until lineEnd) chars[i] = ' '
            } else {
                // Mask inline code spans on this line.
                var idx = lineStart
                while (idx < lineEnd) {
                    if (chars[idx] != '`') {
                        idx++
                        continue
                    }
                    var run = 0
                    while (idx + run < lineEnd && chars[idx + run] == '`') run++
                    var search = idx + run
                    var closeStart = -1
                    while (search <= lineEnd - run) {
                        var matched = true
                        for (k in 0 until run) {
                            if (chars[search + k] != '`') {
                                matched = false
                                break
                            }
                        }
                        if (matched) {
                            val beforeOk = search == idx + run || chars[search - 1] != '`'
                            val afterOk = search + run == lineEnd || chars[search + run] != '`'
                            if (beforeOk && afterOk) {
                                closeStart = search
                                break
                            }
                        }
                        search++
                    }
                    if (closeStart >= 0) {
                        for (i in idx until (closeStart + run)) chars[i] = ' '
                        idx = closeStart + run
                    } else {
                        idx += run
                    }
                }
            }
        } else {
            for (i in lineStart until lineEnd) chars[i] = ' '
            val closingRun = trimmedStart.takeWhile { it == fenceChar }.length
            if (closingRun >= fenceLen && trimmedStart.substring(closingRun).isBlank()) {
                fenceChar = null
                fenceLen = 0
            }
        }
        if (lineEnd >= chars.size) break
        lineStart = lineEnd + 1
    }

    // 2. Mask markdown links, escaped `<@...>`, and bare URLs with equal-length spaces.
    val step1 = chars.concatToString()
    fun maskMatches(regex: Regex) {
        for (m in regex.findAll(step1)) {
            for (i in m.range) {
                if (chars[i] != '\n') chars[i] = ' '
            }
        }
    }
    maskMatches(MentionMarkdownLinkRegex)
    maskMatches(MentionEscapedUserRefRegex)
    maskMatches(MentionBareUrlRegex)
    return chars.concatToString()
}

private fun String.isValidMentionHandleName(): Boolean {
    if (isEmpty()) return false
    var ok = true
    forEachRaftCodePoint { if (!it.isRaftHandleCodePoint()) ok = false }
    return ok
}

private fun Int.isMentionCjkSuffixStart(): Boolean =
    this in 0x2E80..0x2FDF || this == 0x3005 || this == 0x3007 || this in 0x3021..0x3029 || this in 0x3038..0x303B ||
        this in 0x3400..0x4DBF || this in 0x4E00..0x9FFF || this in 0xF900..0xFAFF || this in 0x20000..0x323AF ||
        this in 0x3041..0x309F || this in 0x30A0..0x30FF || this in 0x31F0..0x31FF || this in 0xFF66..0xFF9F ||
        this in 0x1100..0x11FF || this in 0x3130..0x318F || this in 0xA960..0xA97F || this in 0xAC00..0xD7FF ||
        this in 0xFFA0..0xFFDC

private fun normalizedActiveComposingRange(sourceLength: Int, composingRange: TextRange?): TextRange? {
    val raw = composingRange ?: return null
    if (raw.collapsed) return null
    val start = raw.min.coerceIn(0, sourceLength)
    val end = raw.max.coerceIn(start, sourceLength)
    return if (start < end) TextRange(start, end) else null
}

private fun findProseHandleRanges(
    maskedProse: String,
    handle: String,
    activeComposing: TextRange? = null,
): List<IntRange> {
    if (!handle.isValidMentionHandleName()) return emptyList()
    val token = "@$handle"
    val ranges = ArrayList<IntRange>()
    var from = 0
    while (true) {
        val at = maskedProse.indexOf(token, from)
        if (at < 0) break
        val end = at + token.length
        // Treat the start of an active uncommitted IME composition immediately following `@handle`
        // (e.g. Pinyin `ni hao` typed directly after deleting the trailing space) as a valid right
        // boundary so the mention unit stays intact and never collapses visual length mid-composition.
        val rightBoundaryOk =
            end >= maskedProse.length ||
                (activeComposing != null && end == activeComposing.min) ||
                maskedProse.raftCodePointAtCompat(end).let { cp ->
                    !cp.isRaftHandleCodePoint() || cp.isMentionCjkSuffixStart()
                }
        if (rightBoundaryOk) {
            ranges += at until end
        }
        from = at + 1
    }
    return ranges
}

/**
 * Exact port of web `mentionPlaces` (`composerMentionRules.ts`):
 * where the mentions [names] stand in [source], sorted by offset.
 * - Longest handle wins at each position (considering both [names] and [allHandles]).
 * - Excludes email addresses (`ops@acme.com`), conversation refs (`dm:@name`, `lounge:@name`),
 *   quotes, code blocks, inline code, markdown links, and bare URLs.
 * - When [composingRange] is an active non-collapsed IME composition starting right at the end of
 *   an already-selected mention, that boundary stays valid and longer handles reaching into the
 *   uncommitted composition cannot shadow the existing mention.
 */
internal fun composerMentionPlaces(
    source: String,
    names: Collection<String>,
    allHandles: Collection<String> = emptyList(),
    composingRange: TextRange? = null,
): List<ComposerMentionPlace> {
    if (names.isEmpty() || !source.contains('@')) return emptyList()
    val uniqueNames = names.mapNotNull { it.trim().removePrefix("@").takeIf { n -> n.isNotEmpty() } }.distinct()
    if (uniqueNames.isEmpty()) return emptyList()

    val activeComp = normalizedActiveComposingRange(source.length, composingRange)
    val masked = maskNonProseForMentionPlaces(source)
    val longer = LinkedHashSet<String>()
    for (handle in uniqueNames) {
        for (other in uniqueNames) {
            if (other.length > handle.length && other.startsWith(handle)) longer.add(other)
        }
    }
    for (raw in allHandles) {
        val handle = raw.trim().removePrefix("@")
        if (handle.isEmpty()) continue
        if (uniqueNames.any { name -> handle.length > name.length && handle.startsWith(name) }) {
            longer.add(handle)
        }
    }

    val rangesByHandle = HashMap<String, List<IntRange>>(uniqueNames.size + longer.size)
    for (name in uniqueNames) {
        rangesByHandle.getOrPut(name) { findProseHandleRanges(masked, name, activeComp) }
    }
    for (handle in longer) {
        rangesByHandle.getOrPut(handle) { findProseHandleRanges(masked, handle, activeComp) }
    }

    val startsEndingAtComposing =
        if (activeComp == null) {
            emptySet()
        } else {
            buildSet {
                for (n in uniqueNames) {
                    for (r in rangesByHandle[n].orEmpty()) {
                        if (r.last + 1 == activeComp.min) add(r.first)
                    }
                }
            }
        }

    val places = ArrayList<ComposerMentionPlace>()
    for (name in uniqueNames) {
        val takenStarts = HashSet<Int>()
        for (handle in longer) {
            if (handle.length > name.length && handle.startsWith(name)) {
                for (range in rangesByHandle[handle].orEmpty()) {
                    // Uncommitted IME composition characters right after `@name` must not forge a
                    // longer `@name<preedit>` handle that shadows `@name` mid-composition.
                    val overlapsComposing =
                        activeComp != null && range.first < activeComp.max && (range.last + 1) > activeComp.min
                    if (!overlapsComposing) {
                        takenStarts.add(range.first)
                    }
                }
            }
        }
        for (range in rangesByHandle[name].orEmpty()) {
            val from = range.first
            val to = range.last + 1
            // When another selected handle cleanly ends right at `activeComp.min`, do not also
            // emit a longer handle forged by uncommitted preedit extending past `activeComp.min`,
            // while still preserving intact handles under an IME in-word composing region.
            if (activeComp != null && from in startsEndingAtComposing && to > activeComp.min) continue
            if (from in takenStarts) continue
            if (namesMentionConversation(source, from) || isInMentionEmailAddress(source, from, to)) continue
            places += ComposerMentionPlace(name = name, from = from, to = to)
        }
    }
    places.sortBy { it.from }
    return places
}

/**
 * Exact port of web `writtenHandles` (`composerMentionRules.ts`):
 * extracts all `@handle` tokens written in prose within [source] (optionally restricted to [within]),
 * excluding email addresses and `dm:@` / `lounge:@` conversation refs.
 */
internal fun composerWrittenMentionHandles(
    source: String,
    within: IntRange? = null,
): List<String> {
    if (!source.contains('@')) return emptyList()
    val masked = maskNonProseForMentionPlaces(source)
    val result = ArrayList<String>()
    var i = 0
    while (i < masked.length) {
        if (masked[i] != '@') {
            i++
            continue
        }
        val start = i
        var cursor = i + 1
        while (cursor < masked.length) {
            val cp = masked.raftCodePointAtCompat(cursor)
            if (!cp.isRaftHandleCodePoint()) break
            cursor += if (cp > 0xFFFF) 2 else 1
        }
        val end = cursor
        if (end > start + 1) {
            val inBounds = within == null || (start >= within.first && end <= within.last + 1)
            if (inBounds && !namesMentionConversation(source, start) && !isInMentionEmailAddress(source, start, end)) {
                val handle = source.substring(start + 1, end)
                if (handle.length <= 128) {
                    result += handle
                }
            }
        }
        i = if (end > start + 1) end else start + 1
    }
    return result
}

/**
 * Returns the `@` offset of a `@handle` ending at [caret] on the same line, or `null`.
 */
internal fun composerTypedHandleStart(source: String, caret: Int): Int? {
    val pos = caret.coerceIn(0, source.length)
    var cursor = pos
    while (cursor > 0) {
        val ch = source[cursor - 1]
        if (ch == '\n' || ch == '\r') return null
        if (ch == '@') return cursor - 1
        val prevIndex = if (cursor >= 2 && ch.isLowSurrogate() && source[cursor - 2].isHighSurrogate()) cursor - 2 else cursor - 1
        val cp = source.raftCodePointAtCompat(prevIndex)
        if (!cp.isRaftHandleCodePoint()) return null
        cursor = prevIndex
    }
    return null
}

/**
 * Builds the `handle -> ComposerMentionUnit` map for currently selected mentions.
 */
internal fun buildComposerMentionUnits(
    selectedMentions: List<ThreadSendMessageMention>,
    candidates: List<ComposerMentionCandidate>,
    namesakeCandidates: List<MentionNamesakeCandidate>,
): Map<String, ComposerMentionUnit> {
    if (selectedMentions.isEmpty()) return emptyMap()
    val namesakes = mentionNamesakeHandles(namesakeCandidates)
    val nicknamesByIdentity = HashMap<String, String?>(namesakeCandidates.size + candidates.size)
    for (candidate in namesakeCandidates) {
        val key = mentionIdentity(candidate.type, candidate.id)
        if (!nicknamesByIdentity.containsKey(key) || !candidate.displayName.isNullOrBlank()) {
            nicknamesByIdentity[key] = candidate.displayName
        }
    }
    for (candidate in candidates) {
        val key = mentionIdentity(candidate.type, candidate.id)
        if (!nicknamesByIdentity.containsKey(key) || nicknamesByIdentity[key].isNullOrBlank()) {
            nicknamesByIdentity[key] = candidate.displayName
        }
    }
    val units = LinkedHashMap<String, ComposerMentionUnit>(selectedMentions.size)
    for (mention in selectedMentions) {
        val identity = mentionIdentity(mention)
        val nickname = nicknamesByIdentity[identity]
        units[mention.name] =
            ComposerMentionUnit(
                type = mention.type,
                id = mention.id,
                name = mention.name,
                label = mentionVisibleLabel(mention.name, nickname),
                handle = namesakes[identity],
            )
    }
    return units
}

/**
 * Resolves the finished mention units that should be visually drawn for [source].
 * Skips any mention where:
 * - the caret is strictly inside `(from, to)` (editing mid-token),
 * - the user is still typing that handle (`activeTypedHandleStart == from && caret == to`), or
 * - the mention overlaps an active IME [composingRange].
 */
internal fun composerDrawableMentionOccurrences(
    source: String,
    mentionUnits: Map<String, ComposerMentionUnit>,
    allHandles: Collection<String>,
    selection: TextRange,
    composingRange: TextRange?,
    activeTypedHandleStart: Int?,
): List<Pair<ComposerMentionPlace, ComposerMentionUnit>> {
    if (source.isEmpty() || mentionUnits.isEmpty()) return emptyList()
    val activeComp = normalizedActiveComposingRange(source.length, composingRange)
    val places = composerMentionPlaces(source, mentionUnits.keys, allHandles, activeComp)
    if (places.isEmpty()) return emptyList()
    val caretCollapsed = selection.collapsed
    val caret = selection.start.coerceIn(0, source.length)
    val out = ArrayList<Pair<ComposerMentionPlace, ComposerMentionUnit>>(places.size)
    for (place in places) {
        val unit = mentionUnits[place.name] ?: continue
        if (source.regionMatches(place.from, "@${place.name}", 0, place.name.length + 1).not()) continue
        if (activeComp != null && place.from < activeComp.max && place.to > activeComp.min) continue
        if (caretCollapsed && ((caret > place.from && caret < place.to) || (activeTypedHandleStart == place.from && caret == place.to))) {
            continue
        }
        out += place to unit
    }
    return out
}

/**
 * True when the collapsed caret stands immediately after a drawn mention unit (`@rose|`),
 * so `@` autocomplete must NOT pop open (e.g. right after Backspace deletes the trailing space).
 */
internal fun composerCaretAfterMentionUnit(
    source: String,
    selection: TextRange,
    mentionUnits: Map<String, ComposerMentionUnit>,
    allHandles: Collection<String>,
    composingRange: TextRange?,
    activeTypedHandleStart: Int?,
): Boolean {
    if (!selection.collapsed || mentionUnits.isEmpty()) return false
    val caret = selection.start.coerceIn(0, source.length)
    return composerDrawableMentionOccurrences(
        source = source,
        mentionUnits = mentionUnits,
        allHandles = allHandles,
        selection = selection,
        composingRange = composingRange,
        activeTypedHandleStart = activeTypedHandleStart,
    ).any { (place, _) -> place.to == caret }
}

/**
 * True when [trigger] is a `@` member suggestion trigger whose `@` at [trigger.triggerStart]
 * belongs to an already-drawn mention unit ending at or before the caret (e.g. `@rose|`,
 * `@rose你好|`, or `@rose` followed by active IME composition), so `@` autocomplete must stay
 * closed instead of popping "No matching members".
 */
internal fun composerSuggestionTriggerOwnedByMentionUnit(
    source: String,
    selection: TextRange,
    trigger: RaftComposerSuggestionTrigger,
    mentionUnits: Map<String, ComposerMentionUnit>,
    allHandles: Collection<String>,
    composingRange: TextRange?,
    activeTypedHandleStart: Int?,
): Boolean {
    if (trigger !is RaftComposerSuggestionTrigger.MemberTrigger || mentionUnits.isEmpty()) return false
    val safeStart = minOf(selection.start, selection.end).coerceIn(0, source.length)
    return composerDrawableMentionOccurrences(
        source = source,
        mentionUnits = mentionUnits,
        allHandles = allHandles,
        selection = selection,
        composingRange = composingRange,
        activeTypedHandleStart = activeTypedHandleStart,
    ).any { (place, _) -> place.from == trigger.triggerStart && safeStart >= place.to }
}

/**
 * Maps raw [rawSelection] in [rawSource] to visual coordinates after applying [replacements]
 * (`rawStart until rawEnd` -> `rendered`), matching `OffsetMappingCalculator` for positions
 * outside replacements.
 */
internal fun computeComposerVisualSelectionFromReplacements(
    rawSource: String,
    rawSelection: TextRange,
    replacements: List<ComposerCopyReplacement>,
): TextRange {
    val rawStart = rawSelection.start.coerceIn(0, rawSource.length)
    val rawEnd = rawSelection.end.coerceIn(0, rawSource.length)
    if (replacements.isEmpty()) return TextRange(rawStart, rawEnd)
    fun mapOffset(rawOffset: Int, snapToReplacementStart: Boolean): Int {
        var delta = 0
        for (replacement in replacements) {
            if (rawOffset <= replacement.rawFrom) break
            val renderedLen = replacement.visualText.length
            val origLen = replacement.rawTo - replacement.rawFrom
            if (rawOffset >= replacement.rawTo) {
                delta += renderedLen - origLen
            } else {
                // Inside a replaced span: match Compose's mapToTransformed expansion
                // (start -> replacement start under WedgeAffinity.Start; end -> replacement end).
                return if (snapToReplacementStart) {
                    replacement.rawFrom + delta
                } else {
                    replacement.rawFrom + delta + renderedLen
                }
            }
        }
        return rawOffset + delta
    }
    if (rawStart == rawEnd) {
        val mapped = mapOffset(rawStart, snapToReplacementStart = false)
        return TextRange(mapped, mapped)
    }
    val rawMin = minOf(rawStart, rawEnd)
    val rawMax = maxOf(rawStart, rawEnd)
    val visMin = mapOffset(rawMin, snapToReplacementStart = true)
    val visMax = mapOffset(rawMax, snapToReplacementStart = false)
    return if (rawStart <= rawEnd) TextRange(visMin, visMax) else TextRange(visMax, visMin)
}

/**
 * Maps raw [rawSelection] in [rawSource] to visual coordinates after applying [occurrences]
 * (`place.from until place.to` -> `unit.renderedText`), matching `OffsetMappingCalculator` for
 * positions outside mention replacements.
 */
internal fun computeComposerVisualSelection(
    rawSource: String,
    rawSelection: TextRange,
    occurrences: List<Pair<ComposerMentionPlace, ComposerMentionUnit>>,
): TextRange {
    if (occurrences.isEmpty()) {
        return TextRange(
            rawSelection.start.coerceIn(0, rawSource.length),
            rawSelection.end.coerceIn(0, rawSource.length),
        )
    }
    return computeComposerVisualSelectionFromReplacements(
        rawSource = rawSource,
        rawSelection = rawSelection,
        replacements =
            occurrences.map { (place, unit) ->
                ComposerCopyReplacement(place.from, place.to, unit.renderedText)
            },
    )
}

/**
 * Single-Backspace atomic mention deletion check for both hardware keyboard (`onPreviewKeyEvent`)
 * and mobile touch IME (`InputTransformation`).
 */
internal fun composerMentionAtomicBackspaceRange(
    source: String,
    selection: TextRange,
    mentionUnits: Map<String, ComposerMentionUnit>,
    allHandles: Collection<String>,
    composingRange: TextRange?,
    activeTypedHandleStart: Int?,
): IntRange? {
    if (!selection.collapsed || composingRange != null || mentionUnits.isEmpty()) return null
    val caret = selection.start.coerceIn(0, source.length)
    val hit =
        composerDrawableMentionOccurrences(
            source = source,
            mentionUnits = mentionUnits,
            allHandles = allHandles,
            selection = selection,
            composingRange = null,
            activeTypedHandleStart = activeTypedHandleStart,
        ).firstOrNull { (place, _) -> place.to == caret && place.from < place.to }
            ?: return null
    return hit.first.from until hit.first.to
}

internal data class ComposerMentionAtomicBackspaceExpansion(
    val deleteStart: Int,
    val deleteEnd: Int,
)

private fun isSingleCodePointRange(source: String, start: Int, end: Int): Boolean {
    val len = end - start
    if (len == 1) return true
    return len == 2 &&
        start >= 0 &&
        end <= source.length &&
        source[start].isHighSurrogate() &&
        source[start + 1].isLowSurrogate()
}

/**
 * Pure state machine backing [composerMentionAtomicBackspaceInputTransformation].
 *
 * Handles both:
 * - Single-step collapsed backward deletes (Android touch IME / direct `deleteSurroundingText`),
 *   where `origSelection` is collapsed at `caret` and `[caret - deletedLen, caret)` is removed.
 * - Two-step select-then-delete Backspace used by iOS UIKit touch keyboards in Compose
 *   Multiplatform (step 1: selection-only edit `caret..caret -> (caret - k)..caret`; step 2:
 *   pure deletion of that selection `(caret - k)..caret -> (caret - k)..(caret - k)`), plus
 *   direct single-code-point tail deletion even when step 1 bypassed `InputTransformation`.
 */
internal class ComposerMentionAtomicBackspaceState {
    private var pendingBackwardSelectText: String? = null
    private var pendingBackwardSelectMin: Int = -1
    private var pendingBackwardSelectMax: Int = -1

    fun reset() {
        pendingBackwardSelectText = null
        pendingBackwardSelectMin = -1
        pendingBackwardSelectMax = -1
    }

    fun resolveExpansion(
        origText: String,
        newText: String,
        origSelection: TextRange,
        newSelection: TextRange,
        mentionUnits: Map<String, ComposerMentionUnit>,
        allHandles: Collection<String>,
        activeTypedHandleStart: Int?,
    ): ComposerMentionAtomicBackspaceExpansion? {
        val prevPendingText = pendingBackwardSelectText
        val prevPendingMin = pendingBackwardSelectMin
        val prevPendingMax = pendingBackwardSelectMax
        reset()

        if (origText == newText) {
            if (origSelection.collapsed && !newSelection.collapsed) {
                val origCaret = origSelection.start.coerceIn(0, origText.length)
                val nextMin = newSelection.min.coerceIn(0, origText.length)
                val nextMax = newSelection.max.coerceIn(0, origText.length)
                if (nextMax == origCaret && nextMin < nextMax) {
                    pendingBackwardSelectText = origText
                    pendingBackwardSelectMin = nextMin
                    pendingBackwardSelectMax = nextMax
                }
            }
            return null
        }

        val deletedLen = origText.length - newText.length
        if (deletedLen <= 0) return null

        val deletedStart: Int
        val deletedEnd: Int
        if (origSelection.collapsed) {
            val caret = origSelection.start.coerceIn(0, origText.length)
            if (deletedLen > caret) return null
            deletedStart = caret - deletedLen
            deletedEnd = caret
        } else {
            val selMin = origSelection.min.coerceIn(0, origText.length)
            val selMax = origSelection.max.coerceIn(0, origText.length)
            val selLen = selMax - selMin
            if (deletedLen != selLen) return null
            if (!newSelection.collapsed || newSelection.start.coerceIn(0, newText.length) != selMin) {
                return null
            }
            val matchesPendingStep1 =
                prevPendingText == origText &&
                    prevPendingMin == selMin &&
                    prevPendingMax == selMax
            if (!matchesPendingStep1 && !isSingleCodePointRange(origText, selMin, selMax)) {
                return null
            }
            deletedStart = selMin
            deletedEnd = selMax
        }

        // Confirm the edit was strictly a pure deletion of [deletedStart, deletedEnd).
        if (!origText.regionMatches(0, newText, 0, deletedStart)) return null
        if (!origText.regionMatches(deletedEnd, newText, deletedStart, origText.length - deletedEnd)) {
            return null
        }

        val range =
            composerMentionAtomicBackspaceRange(
                source = origText,
                selection = TextRange(deletedEnd),
                mentionUnits = mentionUnits,
                allHandles = allHandles,
                composingRange = null,
                activeTypedHandleStart = activeTypedHandleStart,
            ) ?: return null

        // Only expand when the IME deleted a strict trailing slice inside the mention unit
        // (e.g. 1 char or surrogate pair); if the IME or a whole-mention Cut already deleted
        // up to or past range.first, leave it alone.
        if (range.first < deletedStart && deletedStart <= newText.length) {
            return ComposerMentionAtomicBackspaceExpansion(
                deleteStart = range.first,
                deleteEnd = deletedStart,
            )
        }
        return null
    }
}

/**
 * Mobile touch-keyboard atomic Backspace [InputTransformation]: when the IME deletes backward
 * from the end of a finished mention unit (`[unit.from, unit.to)`) with no active composition,
 * expand the deletion to remove the whole `@handle` unit atomically.
 */
internal fun composerMentionAtomicBackspaceInputTransformation(
    enabled: () -> Boolean,
    isComposing: () -> Boolean,
    mentionUnits: () -> Map<String, ComposerMentionUnit>,
    allHandles: () -> Set<String>,
    activeTypedHandleStart: () -> Int?,
): InputTransformation {
    val state = ComposerMentionAtomicBackspaceState()
    return InputTransformation {
        if (!enabled() || isComposing()) {
            state.reset()
            return@InputTransformation
        }
        val expansion =
            state.resolveExpansion(
                origText = originalText.toString(),
                newText = asCharSequence().toString(),
                origSelection = originalSelection,
                newSelection = selection,
                mentionUnits = mentionUnits(),
                allHandles = allHandles(),
                activeTypedHandleStart = activeTypedHandleStart(),
            ) ?: return@InputTransformation
        if (expansion.deleteStart < expansion.deleteEnd && expansion.deleteEnd <= length) {
            replace(expansion.deleteStart, expansion.deleteEnd, "")
            selection = TextRange(expansion.deleteStart.coerceIn(0, length))
        }
    }
}

internal data class ComposerMentionUnitStyle(
    val textColor: Color,
    val chipBackground: Color,
    val monoFontFamily: FontFamily,
    val bodyFontSizeSp: Float,
) {
    val handleFontSize: TextUnit get() = (bodyFontSizeSp * MentionNamesakeHandleFontScale).sp
    val handleColor: Color get() = textColor.copy(alpha = MentionNamesakeHandleAlpha)
}

/**
 * Snapshot of transformed visual mention ranges produced by an [OutputTransformation] pass, paired
 * with the exact transformed text so [composerMentionPillBackground] never paints against a stale
 * [TextLayoutResult] during fast typing, IME commits, or deletions.
 */
@Immutable
internal data class ComposerRenderedMentionSnapshot(
    val renderedText: String,
    val ranges: List<TextRange>,
) {
    companion object {
        val Empty = ComposerRenderedMentionSnapshot(renderedText = "", ranges = emptyList())
    }
}

// Subtle horizontal breathing room on mention pills without reserving extra advance width;
// 1.5dp stays narrower than half a space (~1.8-2.2dp on 14-16sp) so adjacent mentions stay distinct.
internal val ComposerMentionPillHorizontalOutset: Dp = 1.5.dp

// Insets pill top/bottom 1dp inside the line box (matching raft-ui `py-px` / lineHeight - 2dp)
// so consecutive wrapped lines never visually merge or clip against the text viewport edge.
internal val ComposerMentionPillVerticalInset: Dp = 1.dp

/**
 * One rounded-sticker pill rectangle in viewport pixel coordinates (already scroll-translated)
 * for a single wrapped line segment of a rendered composer mention unit (`box-decoration-clone`).
 */
@Immutable
internal data class ComposerMentionPillRect(
    val lineIndex: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * Minimal layout-metrics adapter around [TextLayoutResult] so composer mention pill geometry,
 * wrapping, RTL bounds, scroll translation, and stale-layout guards are unit-tested in `commonTest`.
 */
internal interface ComposerMentionTextLayoutMetrics {
    val text: CharSequence
    val lineCount: Int
    val layoutWidth: Float

    fun lineForOffset(offset: Int): Int

    fun lineStart(lineIndex: Int): Int

    fun lineVisibleEnd(lineIndex: Int): Int

    fun lineTop(lineIndex: Int): Float

    fun lineBottom(lineIndex: Int): Float

    fun charLeft(offset: Int): Float

    fun charRight(offset: Int): Float

    fun horizontalPosition(offset: Int, usePrimaryDirection: Boolean): Float
}

private class ComposeMentionTextLayoutMetrics(
    private val layout: TextLayoutResult,
) : ComposerMentionTextLayoutMetrics {
    override val text: CharSequence
        get() = layout.layoutInput.text

    override val lineCount: Int
        get() = layout.lineCount

    override val layoutWidth: Float
        get() = layout.size.width.toFloat()

    override fun lineForOffset(offset: Int): Int = layout.getLineForOffset(offset)

    override fun lineStart(lineIndex: Int): Int = layout.getLineStart(lineIndex)

    override fun lineVisibleEnd(lineIndex: Int): Int = layout.getLineEnd(lineIndex, visibleEnd = true)

    override fun lineTop(lineIndex: Int): Float = layout.getLineTop(lineIndex)

    override fun lineBottom(lineIndex: Int): Float = layout.getLineBottom(lineIndex)

    override fun charLeft(offset: Int): Float = layout.getBoundingBox(offset).left

    override fun charRight(offset: Int): Float = layout.getBoundingBox(offset).right

    override fun horizontalPosition(offset: Int, usePrimaryDirection: Boolean): Float =
        layout.getHorizontalPosition(offset, usePrimaryDirection)
}

internal fun composerRenderedTextMatches(a: CharSequence, b: CharSequence): Boolean {
    if (a.length != b.length) return false
    for (i in 0 until a.length) {
        if (a[i] != b[i]) return false
    }
    return true
}

/**
 * Computes the translation offset from `TextLayoutResult`'s unscrolled text-layout space into the
 * visible `innerTextField()` viewport space for [ScrollState.value].
 */
internal fun computeComposerMentionScrollOffset(
    scrollValuePx: Float,
    singleLine: Boolean,
    isRtl: Boolean,
    viewportWidth: Float,
    layoutWidth: Float,
): Offset {
    val scrollX =
        if (singleLine) {
            if (isRtl) {
                viewportWidth - layoutWidth + scrollValuePx
            } else {
                -scrollValuePx
            }
        } else {
            0f
        }
    val scrollY = if (singleLine) 0f else -scrollValuePx
    return Offset(scrollX, scrollY)
}

/**
 * Computes per-line rounded pill rectangles in visible viewport pixel coordinates for every
 * rendered mention unit in [snapshot].
 *
 * - Guards against stale/mismatched [TextLayoutResult] text or out-of-bounds ranges (never throws).
 * - Splits wrapped mentions per visual line (`box-decoration-clone`) and trims leading/trailing
 *   whitespace on each line fragment so wrapped spaces never paint stray slivers.
 * - Unions per-character glyph bounds (normalizing reversed `left > right` bounds) with a safe
 *   `horizontalPosition` fallback for degenerate zero-width boxes (LTR, RTL, BiDi, emoji).
 * - Applies subtle horizontal outset clamped within unscrolled line bounds so rounded corners at
 *   line start/end stay intact, vertical inset inside `[lineTop, lineBottom]`, scroll translation,
 *   and viewport culling for completely off-screen rects.
 */
internal fun computeComposerMentionPillRects(
    snapshot: ComposerRenderedMentionSnapshot,
    metrics: ComposerMentionTextLayoutMetrics,
    horizontalOutsetPx: Float,
    verticalInsetPx: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    scrollOffsetX: Float = 0f,
    scrollOffsetY: Float = 0f,
    singleLine: Boolean = false,
): List<ComposerMentionPillRect> {
    if (snapshot.ranges.isEmpty() || metrics.lineCount <= 0) return emptyList()
    val layoutText = metrics.text
    if (layoutText.isEmpty() || !composerRenderedTextMatches(layoutText, snapshot.renderedText)) {
        return emptyList()
    }
    val textLength = layoutText.length
    val maxUnscrolledRight =
        when {
            singleLine -> maxOf(metrics.layoutWidth, viewportWidth)
            viewportWidth > 0f -> viewportWidth
            else -> metrics.layoutWidth
        }
    val outsetX = horizontalOutsetPx.coerceAtLeast(0f)
    val insetY = verticalInsetPx.coerceAtLeast(0f)
    val rects = ArrayList<ComposerMentionPillRect>(snapshot.ranges.size)

    for (range in snapshot.ranges) {
        val rangeStart = range.min
        val rangeEnd = range.max
        if (rangeStart < 0 || rangeEnd > textLength || rangeStart >= rangeEnd) continue

        val firstLine = metrics.lineForOffset(rangeStart).coerceIn(0, metrics.lineCount - 1)
        val lastLine = metrics.lineForOffset(rangeEnd - 1).coerceIn(firstLine, metrics.lineCount - 1)

        for (line in firstLine..lastLine) {
            val lineStart = metrics.lineStart(line).coerceIn(0, textLength)
            val lineEnd = metrics.lineVisibleEnd(line).coerceIn(lineStart, textLength)
            var segStart = maxOf(rangeStart, lineStart)
            var segEnd = minOf(rangeEnd, lineEnd)
            while (segStart < segEnd && layoutText[segStart].isWhitespace()) segStart += 1
            while (segEnd > segStart && layoutText[segEnd - 1].isWhitespace()) segEnd -= 1
            if (segStart >= segEnd) continue

            var minLeft = Float.POSITIVE_INFINITY
            var maxRight = Float.NEGATIVE_INFINITY
            for (offset in segStart until segEnd) {
                val rawLeft = metrics.charLeft(offset)
                val rawRight = metrics.charRight(offset)
                if (rawLeft.isFinite() && rawRight.isFinite()) {
                    val lo = minOf(rawLeft, rawRight)
                    val hi = maxOf(rawLeft, rawRight)
                    if (hi > lo) {
                        if (lo < minLeft) minLeft = lo
                        if (hi > maxRight) maxRight = hi
                    }
                }
            }
            if (!minLeft.isFinite() || !maxRight.isFinite() || maxRight <= minLeft) {
                val p1 = metrics.horizontalPosition(segStart, usePrimaryDirection = true)
                val p2 = metrics.horizontalPosition(segEnd, usePrimaryDirection = true)
                if (p1.isFinite() && p2.isFinite()) {
                    minLeft = minOf(p1, p2)
                    maxRight = maxOf(p1, p2)
                }
            }
            if (!minLeft.isFinite() || !maxRight.isFinite() || maxRight <= minLeft) continue

            val rawLeft = (minLeft - outsetX).coerceAtLeast(0f)
            val rawRight =
                if (maxUnscrolledRight > 0f) {
                    (maxRight + outsetX).coerceAtMost(maxUnscrolledRight)
                } else {
                    maxRight + outsetX
                }
            if (rawRight <= rawLeft) continue

            val lineTop = metrics.lineTop(line)
            val lineBottom = metrics.lineBottom(line)
            if (!lineTop.isFinite() || !lineBottom.isFinite() || lineBottom <= lineTop) continue
            val effectiveInsetY = insetY.coerceIn(0f, ((lineBottom - lineTop) / 4f).coerceAtLeast(0f))
            val rawTop = lineTop + effectiveInsetY
            val rawBottom = lineBottom - effectiveInsetY
            if (rawBottom <= rawTop) continue

            val left = rawLeft + scrollOffsetX
            val right = rawRight + scrollOffsetX
            val top = rawTop + scrollOffsetY
            val bottom = rawBottom + scrollOffsetY

            if (viewportHeight > 0f && (bottom <= 0f || top >= viewportHeight)) continue
            if (viewportWidth > 0f && (right <= 0f || left >= viewportWidth)) continue

            rects +=
                ComposerMentionPillRect(
                    lineIndex = line,
                    left = left,
                    top = top,
                    right = right,
                    bottom = bottom,
                )
        }
    }
    return rects
}

/**
 * Draws rounded-sticker (`RaftRadius.Sticker`, 4dp) backgrounds behind rendered composer mention
 * units inside `BasicTextField`'s `innerTextFieldModifier` wrapper, matching web `rounded-sticker`
 * + `box-decoration-clone` while staying locked to [scrollState] and clipped to the text viewport.
 */
internal fun Modifier.composerMentionPillBackground(
    enabled: Boolean,
    renderedMentionsProvider: () -> ComposerRenderedMentionSnapshot,
    layoutResultProvider: () -> TextLayoutResult?,
    scrollState: ScrollState,
    chipBackground: Color,
    cornerRadius: Dp = RaftRadius.Sticker,
    horizontalOutset: Dp = ComposerMentionPillHorizontalOutset,
    verticalInset: Dp = ComposerMentionPillVerticalInset,
    singleLine: Boolean = false,
): Modifier {
    if (!enabled || !chipBackground.isSpecified || chipBackground.alpha <= 0f) return this
    return drawBehind {
        val snapshot = renderedMentionsProvider()
        if (snapshot.ranges.isEmpty()) return@drawBehind
        val layout = layoutResultProvider() ?: return@drawBehind
        val metrics = ComposeMentionTextLayoutMetrics(layout)
        val scrollOffset =
            computeComposerMentionScrollOffset(
                scrollValuePx = scrollState.value.toFloat(),
                singleLine = singleLine,
                isRtl = layoutDirection == LayoutDirection.Rtl,
                viewportWidth = size.width,
                layoutWidth = metrics.layoutWidth,
            )
        val rects =
            computeComposerMentionPillRects(
                snapshot = snapshot,
                metrics = metrics,
                horizontalOutsetPx = horizontalOutset.toPx(),
                verticalInsetPx = verticalInset.toPx(),
                viewportWidth = size.width,
                viewportHeight = size.height,
                scrollOffsetX = scrollOffset.x,
                scrollOffsetY = scrollOffset.y,
                singleLine = singleLine,
            )
        if (rects.isEmpty()) return@drawBehind
        val radiusPx = cornerRadius.toPx().coerceAtLeast(0f)
        clipRect {
            for (rect in rects) {
                val width = rect.right - rect.left
                val height = rect.bottom - rect.top
                if (width <= 0f || height <= 0f) continue
                val clampedRadius = radiusPx.coerceAtMost(minOf(width, height) / 2f)
                drawRoundRect(
                    color = chipBackground,
                    topLeft = Offset(rect.left, rect.top),
                    size = Size(width, height),
                    cornerRadius = CornerRadius(clampedRadius, clampedRadius),
                )
            }
        }
    }
}

internal data class ComposerCopyReplacement(
    val rawFrom: Int,
    val rawTo: Int,
    val visualText: String,
)

internal data class ComposerRawCopyMapping(
    val expectedVisualText: String,
    val rawText: String,
)

/**
 * Computes candidate `(expectedVisualText, rawText)` pairs for [rawSelection] under [replacements]
 * so clipboard Copy/Cut writes the raw `@handle` backing text instead of `OutputTransformation`'s
 * rendered nickname text (`#proj-mobile:#770`).
 *
 * When a selection boundary falls strictly inside a replacement `(rawFrom, rawTo)`, Compose's
 * `TransformedTextFieldState.mapToTransformed` snaps that boundary to either `visStart`
 * (`WedgeAffinity.Start`) or `visEnd` (`WedgeAffinity.End`), depending on internal wedge affinity.
 * Emitting candidates for both boundary choices (at most 4 when both endpoints straddle
 * replacements; 1 in the common case) keeps the copied raw `@handle` text aligned with the exact
 * visual slice Compose selected without tearing handles or going out of bounds.
 */
internal fun computeComposerRawCopyMappings(
    rawSource: String,
    rawSelection: TextRange,
    replacements: List<ComposerCopyReplacement>,
): List<ComposerRawCopyMapping> {
    if (rawSource.isEmpty() || rawSelection.collapsed || replacements.isEmpty()) return emptyList()
    val selMin = rawSelection.min.coerceIn(0, rawSource.length)
    val selMax = rawSelection.max.coerceIn(selMin, rawSource.length)
    if (selMin >= selMax) return emptyList()

    val ordered =
        if (replacements.size <= 1) {
            replacements
        } else {
            replacements.sortedWith(compareBy<ComposerCopyReplacement> { it.rawFrom }.thenBy { it.rawTo })
        }
    val valid = ArrayList<ComposerCopyReplacement>(ordered.size)
    var prevEnd = -1
    for (r in ordered) {
        if (r.rawFrom < 0 || r.rawTo > rawSource.length || r.rawFrom >= r.rawTo) continue
        if (r.rawFrom < prevEnd) continue
        valid += r
        prevEnd = r.rawTo
    }
    if (valid.isEmpty()) return emptyList()

    val startOptions = ArrayList<Int>(2)
    val endOptions = ArrayList<Int>(2)
    val straddlingStart = valid.firstOrNull { it.rawFrom < selMin && selMin < it.rawTo }
    if (straddlingStart != null) {
        startOptions += straddlingStart.rawFrom
        startOptions += straddlingStart.rawTo
    } else {
        startOptions += selMin
    }
    val straddlingEnd = valid.firstOrNull { it.rawFrom < selMax && selMax < it.rawTo }
    if (straddlingEnd != null) {
        endOptions += straddlingEnd.rawTo
        endOptions += straddlingEnd.rawFrom
    } else {
        endOptions += selMax
    }

    val mappings = ArrayList<ComposerRawCopyMapping>(startOptions.size * endOptions.size)
    for (rawStart in startOptions) {
        for (rawEnd in endOptions) {
            if (rawStart >= rawEnd) continue
            val rawSelected = rawSource.substring(rawStart, rawEnd)
            val visualBuilder = StringBuilder(rawSelected.length)
            var cursor = rawStart
            var anyReplacementApplied = false
            for (r in valid) {
                if (r.rawTo <= rawStart) continue
                if (r.rawFrom >= rawEnd) break
                if (r.rawFrom > cursor) {
                    visualBuilder.append(rawSource, cursor, r.rawFrom)
                }
                visualBuilder.append(r.visualText)
                cursor = r.rawTo
                anyReplacementApplied = true
            }
            if (!anyReplacementApplied) continue
            if (cursor < rawEnd) {
                visualBuilder.append(rawSource, cursor, rawEnd)
            }
            val expectedVisual = visualBuilder.toString()
            if (expectedVisual.isNotEmpty() && expectedVisual != rawSelected) {
                val candidate = ComposerRawCopyMapping(expectedVisualText = expectedVisual, rawText = rawSelected)
                if (candidate !in mappings) {
                    mappings += candidate
                }
            }
        }
    }
    return mappings
}

internal fun computeComposerRawCopyMapping(
    rawSource: String,
    rawSelection: TextRange,
    replacements: List<ComposerCopyReplacement>,
): ComposerRawCopyMapping? = computeComposerRawCopyMappings(rawSource, rawSelection, replacements).firstOrNull()

/**
 * Tracks the latest non-collapsed visual-to-raw selection mapping produced by the composer's
 * [OutputTransformation] so outgoing clipboard writes from `BasicTextField` Copy/Cut carry raw
 * `@handle` text instead of rendered nickname labels (`#proj-mobile:#770`).
 *
 * Compose's `TextFieldSelectionState.copy(cancelSelection = true)` collapses selection and `cut()`
 * deletes the selected text from `TextFieldState` *before* calling `Clipboard.setClipEntry(...)`.
 * We therefore record the mapping whenever `originalSelection` is non-collapsed, preserve it across
 * any subsequent collapsed pass until consumed, and only rewrite outgoing clipboard text when it
 * matches a recorded [ComposerRawCopyMapping.expectedVisualText] exactly.
 */
internal class ComposerRawCopySelectionTracker {
    @Volatile
    private var lastMappings: List<ComposerRawCopyMapping> = emptyList()

    fun clear() {
        lastMappings = emptyList()
    }

    fun onOutputTransform(
        rawSource: String,
        rawSelection: TextRange,
        replacements: List<ComposerCopyReplacement>,
    ) {
        if (rawSelection.collapsed) return
        lastMappings = computeComposerRawCopyMappings(rawSource, rawSelection, replacements)
    }

    fun resolveCopiedPlainText(
        copiedText: String,
        selectionCollapsed: Boolean,
    ): String {
        val mappings = lastMappings
        if (mappings.isEmpty()) return copiedText
        if (selectionCollapsed) {
            lastMappings = emptyList()
        }
        return mappings.firstOrNull { it.expectedVisualText == copiedText }?.rawText ?: copiedText
    }
}

/**
 * Standalone [OutputTransformation] controller for phone / tablet / collapsed desktop composers
 * when `mention_nicknames_v0` is ON (and expanded live Markdown is not active). Owns one stable
 * [OutputTransformation] instance so updating mention state never recreates `TextFieldState`.
 */
@Stable
internal class ThreadComposerMentionNicknamesController(
    initialStyle: ComposerMentionUnitStyle,
    private val composingRangeProvider: (() -> TextRange?)? = null,
    private val currentRawTextProvider: (() -> String)? = null,
    private val currentRawSelectionProvider: (() -> TextRange)? = null,
) {
    var enabled: Boolean by mutableStateOf(false)
    var composingRange: TextRange? by mutableStateOf(null)
    var mentionUnits: Map<String, ComposerMentionUnit> by mutableStateOf(emptyMap())
    private var optimisticUnits: Map<String, ComposerMentionUnit> by mutableStateOf(emptyMap())
    private var optimisticExpectedText: Map<String, String> = emptyMap()
    var allHandles: Set<String> by mutableStateOf(emptySet())
    var activeTypedHandleStart: Int? by mutableStateOf(null)
    var style: ComposerMentionUnitStyle by mutableStateOf(initialStyle)
    var rawCopyTracker: ComposerRawCopySelectionTracker? = null

    @Volatile
    private var lastRenderedMentions: ComposerRenderedMentionSnapshot = ComposerRenderedMentionSnapshot.Empty

    @Volatile
    internal var lastAppliedTransformState: ComposerAppliedTransformState? = null
        private set

    internal val renderedMentionRanges: List<TextRange>
        get() = lastRenderedMentions.ranges

    /**
     * Synchronously primes a picked mention unit before `applyProgrammaticText` mutates
     * `TextFieldState`, so `TransformedTextFieldState.collectImeNotifications` reports the final
     * visual selection to Android IMM on the very first notification (preventing a stale raw caret
     * offset that would cause inline Pinyin IMEs to abort/commit their first letter).
     */
    internal fun addOptimisticMentionUnit(
        unit: ComposerMentionUnit,
        expectedText: String? = null,
    ) {
        if (mentionUnits[unit.name] == unit && optimisticUnits[unit.name] == null) return
        if (optimisticUnits[unit.name] != unit) {
            optimisticUnits = optimisticUnits + (unit.name to unit)
        }
        if (expectedText != null) {
            optimisticExpectedText = optimisticExpectedText + (unit.name to expectedText)
        }
    }

    internal fun removeOptimisticMentionUnit(name: String) {
        if (name in optimisticUnits) {
            optimisticUnits = optimisticUnits - name
        }
        if (name in optimisticExpectedText) {
            optimisticExpectedText = optimisticExpectedText - name
        }
    }

    internal fun clearOptimisticMentionUnits() {
        if (optimisticUnits.isNotEmpty()) {
            optimisticUnits = emptyMap()
        }
        if (optimisticExpectedText.isNotEmpty()) {
            optimisticExpectedText = emptyMap()
        }
    }

    internal fun syncMentionUnits(
        units: Map<String, ComposerMentionUnit>,
        sourceText: String? = null,
        handlesForPlaces: Set<String> = allHandles,
        authoritativeSeedText: String? = null,
    ) {
        if (mentionUnits != units) {
            mentionUnits = units
        }
        if (optimisticUnits.isNotEmpty()) {
            val activeComp = activeComposingRange()
            val remaining = LinkedHashMap<String, ComposerMentionUnit>()
            for ((key, optUnit) in optimisticUnits) {
                val confirmed = units[key] == optUnit
                val storeSettledPick =
                    authoritativeSeedText != null && optimisticExpectedText[key] == authoritativeSeedText
                val stillValidInText =
                    sourceText == null ||
                        composerMentionPlaces(sourceText, listOf(key), handlesForPlaces, activeComp).isNotEmpty()
                if (!confirmed && !storeSettledPick && stillValidInText) {
                    remaining[key] = optUnit
                }
            }
            if (remaining.size != optimisticUnits.size) {
                optimisticUnits = remaining
                optimisticExpectedText = optimisticExpectedText.filterKeys { it in remaining }
            }
        }
    }

    internal fun effectiveMentionUnits(
        authoritative: Map<String, ComposerMentionUnit> = mentionUnits,
    ): Map<String, ComposerMentionUnit> {
        val optimistic = optimisticUnits
        return when {
            optimistic.isEmpty() -> authoritative
            authoritative.isEmpty() -> optimistic
            else -> authoritative + optimistic
        }
    }

    internal fun activeComposingRange(): TextRange? =
        (if (composingRangeProvider != null) composingRangeProvider.invoke() else composingRange)
            ?.takeIf { !it.collapsed }

    internal fun readRenderedMentionSnapshot(): ComposerRenderedMentionSnapshot {
        // Subscribe the draw phase to mention-unit state so toggles invalidate draw even if
        // transformed text length stays unchanged (e.g. nickname == handle).
        if (!enabled || effectiveMentionUnits().isEmpty()) return ComposerRenderedMentionSnapshot.Empty
        @Suppress("UNUSED_VARIABLE")
        val activeComposing = activeComposingRange()
        @Suppress("UNUSED_VARIABLE")
        val activeTyped = activeTypedHandleStart
        return lastRenderedMentions
    }

    val outputTransformation: OutputTransformation = OutputTransformation {
        applyToBuffer(this)
    }

    internal fun applyToBuffer(buffer: TextFieldBuffer) {
        val source = buffer.asCharSequence().toString()
        val isCurrentFieldValue =
            currentRawTextProvider == null ||
                (source == currentRawTextProvider.invoke() &&
                    (currentRawSelectionProvider == null || buffer.originalSelection == currentRawSelectionProvider.invoke()))
        if (!enabled) {
            if (isCurrentFieldValue) {
                lastRenderedMentions = ComposerRenderedMentionSnapshot.Empty
                lastAppliedTransformState =
                    ComposerAppliedTransformState(source, buffer.originalSelection, buffer.originalSelection)
                rawCopyTracker?.clear()
            }
            return
        }
        val units = effectiveMentionUnits()
        if (units.isEmpty() || source.isEmpty() || !source.contains('@')) {
            if (isCurrentFieldValue) {
                lastRenderedMentions = ComposerRenderedMentionSnapshot.Empty
                lastAppliedTransformState =
                    ComposerAppliedTransformState(source, buffer.originalSelection, buffer.originalSelection)
                rawCopyTracker?.onOutputTransform(
                    rawSource = source,
                    rawSelection = buffer.originalSelection,
                    replacements = emptyList(),
                )
            }
            return
        }
        val activeComposing = activeComposingRange()
        val occurrences =
            composerDrawableMentionOccurrences(
                source = source,
                mentionUnits = units,
                allHandles = allHandles,
                selection = buffer.originalSelection,
                composingRange = activeComposing,
                activeTypedHandleStart = activeTypedHandleStart,
            )
        if (occurrences.isEmpty()) {
            if (isCurrentFieldValue) {
                lastRenderedMentions = ComposerRenderedMentionSnapshot.Empty
                lastAppliedTransformState =
                    ComposerAppliedTransformState(source, buffer.originalSelection, buffer.originalSelection)
                rawCopyTracker?.onOutputTransform(
                    rawSource = source,
                    rawSelection = buffer.originalSelection,
                    replacements = emptyList(),
                )
            }
            return
        }
        val replacements =
            occurrences.map { (place, unit) ->
                ComposerCopyReplacement(place.from, place.to, unit.renderedText)
            }
        if (isCurrentFieldValue) {
            rawCopyTracker?.onOutputTransform(
                rawSource = source,
                rawSelection = buffer.originalSelection,
                replacements = replacements,
            )
            lastAppliedTransformState =
                ComposerAppliedTransformState(
                    rawText = source,
                    rawSelection = buffer.originalSelection,
                    visualSelection =
                        computeComposerVisualSelectionFromReplacements(
                            rawSource = source,
                            rawSelection = buffer.originalSelection,
                            replacements = replacements,
                        ),
                )
        }

        val currentStyle = style
        // Rounded-sticker pill background is painted behind text via `composerMentionPillBackground`
        // rather than square `SpanStyle(background = ...)`.
        val chipBaseStyle =
            SpanStyle(
                fontWeight = FontWeight.Bold,
                color = currentStyle.textColor,
            )
        val handleSubStyle =
            SpanStyle(
                fontFamily = currentStyle.monoFontFamily,
                fontSize = currentStyle.handleFontSize,
                fontWeight = FontWeight.Normal,
                color = currentStyle.handleColor,
            )

        // Apply text replacements right-to-left so earlier offsets stay valid.
        for (i in occurrences.lastIndex downTo 0) {
            val (place, unit) = occurrences[i]
            if (place.from in 0 until place.to && place.to <= buffer.length) {
                buffer.replace(place.from, place.to, unit.renderedText)
            }
        }

        // Compute final mapped ranges left-to-right and apply chip + namesake handle styles.
        val finalLength = buffer.length
        val renderedRanges = ArrayList<TextRange>(occurrences.size)
        var delta = 0
        for ((place, unit) in occurrences) {
            val rendered = unit.renderedText
            val start = (place.from + delta).coerceIn(0, finalLength)
            val end = (start + rendered.length).coerceIn(start, finalLength)
            if (start < end) {
                renderedRanges += TextRange(start, end)
                buffer.addStyle(chipBaseStyle, start, end)
                if (!unit.handle.isNullOrBlank()) {
                    val handleStart = (start + unit.label.length).coerceIn(start, end)
                    if (handleStart < end) {
                        buffer.addStyle(handleSubStyle, handleStart, end)
                    }
                }
            }
            delta += rendered.length - (place.to - place.from)
        }
        if (isCurrentFieldValue) {
            lastRenderedMentions =
                if (renderedRanges.isEmpty()) {
                    ComposerRenderedMentionSnapshot.Empty
                } else {
                    ComposerRenderedMentionSnapshot(
                        renderedText = buffer.asCharSequence().toString(),
                        ranges = renderedRanges,
                    )
                }
        }
    }
}

/**
 * Pure per-draft tracker of typed/pasted/cut/changed/undone mentions, mirroring
 * `liveMarkdownMentionUnits.ts` (`typedHandleField`, `changedMentionsField`, `cutField`,
 * `restoreMention`) for Compose `TextFieldState`.
 */
internal class ComposerMentionEditTracker {
    private data class PlacedMention(
        val from: Int,
        val mention: ThreadSendMessageMention,
    )

    private data class CutSnapshot(
        val text: String,
        val mentions: List<PlacedMention>,
    )

    var activeTypedHandleStart: Int? by mutableStateOf(null)
        private set

    private val changedMentions = ArrayList<PlacedMention>()
    private val composingBorderMentions = ArrayList<PlacedMention>()
    private val lostHistory = ArrayList<PlacedMention>()
    private var cutSnapshot: CutSnapshot? = null

    fun clearActiveTypedHandle() {
        activeTypedHandleStart = null
    }

    fun forgetDraftState() {
        activeTypedHandleStart = null
        changedMentions.clear()
        composingBorderMentions.clear()
        lostHistory.clear()
        cutSnapshot = null
    }

    fun onSelectionChanged(text: String, selection: TextRange) {
        val prev = activeTypedHandleStart ?: return
        if (!selection.collapsed) {
            activeTypedHandleStart = null
            return
        }
        val start = composerTypedHandleStart(text, selection.start)
        if (start != prev) {
            activeTypedHandleStart = null
        }
    }

    /**
     * Records mentions lost when IME composition ends without modifying raw text (e.g. committing
     * raw Latin letters directly onto `@handle`), so immediately backspacing those letters can
     * restore the lost mention cleanly.
     */
    fun onCompositionEnded(
        text: String,
        selection: TextRange,
        previousMentions: List<ThreadSendMessageMention>,
        allHandles: Set<String>,
        previousComposition: TextRange?,
    ) {
        if (previousMentions.isNotEmpty() && previousComposition != null && !previousComposition.collapsed) {
            val prevNames = previousMentions.map { it.name }
            val prevByName = previousMentions.associateBy { it.name }
            val beforePlaced =
                composerMentionPlaces(text, prevNames, allHandles, previousComposition)
                    .mapNotNull { place -> prevByName[place.name]?.let { PlacedMention(place.from, it) } }
            if (beforePlaced.isNotEmpty()) {
                val afterPlaces = composerMentionPlaces(text, prevNames, allHandles, null)
                for (placed in beforePlaced) {
                    val stillThere = afterPlaces.any { it.from == placed.from && it.name == placed.mention.name }
                    if (!stillThere) {
                        if (placed !in changedMentions) {
                            changedMentions.add(placed)
                        }
                        if (placed !in lostHistory) {
                            lostHistory.add(placed)
                        }
                    }
                }
            }
        }
        composingBorderMentions.clear()
        onSelectionChanged(text, selection)
    }

    /**
     * Analyzes one user edit from [previousText] -> [nextText] and returns any newly completed,
     * pasted, or restored mentions to reconcile into `structuredMentions`.
     */
    fun onUserEdit(
        previousText: String,
        nextText: String,
        nextSelection: TextRange,
        nextComposition: TextRange?,
        previousMentions: List<ThreadSendMessageMention>,
        allHandles: Set<String>,
        previousComposition: TextRange? = null,
    ): ComposerWrittenMentions? {
        if (previousText == nextText) {
            onSelectionChanged(nextText, nextSelection)
            return null
        }

        // Compute minimal changed diff [prefixLen, prevEnd) -> [prefixLen, nextEnd).
        var prefixLen = 0
        val minLen = minOf(previousText.length, nextText.length)
        while (prefixLen < minLen && previousText[prefixLen] == nextText[prefixLen]) {
            prefixLen++
        }
        var prevEnd = previousText.length
        var nextEnd = nextText.length
        while (prevEnd > prefixLen && nextEnd > prefixLen && previousText[prevEnd - 1] == nextText[nextEnd - 1]) {
            prevEnd--
            nextEnd--
        }

        val deletedLen = prevEnd - prefixLen
        val insertedText = nextText.substring(prefixLen, nextEnd)
        val deletedText = previousText.substring(prefixLen, prevEnd)
        val delta = insertedText.length - deletedLen

        // Map previously placed mentions across the diff.
        val prevNames = previousMentions.map { it.name }
        val prevByName = previousMentions.associateBy { it.name }
        val beforePlaced =
            composerMentionPlaces(previousText, prevNames, allHandles, previousComposition)
                .mapNotNull { place -> prevByName[place.name]?.let { PlacedMention(place.from, it) } }

        fun mapPos(pos: Int): Int? =
            when {
                pos < prefixLen -> pos
                pos >= prevEnd -> pos + delta
                else -> null
            }

        // Update activeTypedHandleStart.
        val nextStart = if (nextSelection.collapsed) composerTypedHandleStart(nextText, nextSelection.start) else null
        val prevTyped = activeTypedHandleStart
        activeTypedHandleStart =
            when {
                nextStart == null -> null
                prevTyped != null && mapPos(prevTyped) == nextStart -> nextStart
                insertedText.length == 1 && deletedLen == 0 && !insertedText[0].isWhitespace() -> {
                    val wasExisting = beforePlaced.any { it.from == nextStart }
                    if (wasExisting) null else nextStart
                }
                else -> null
            }

        // Detect mentions that were present before the edit and lost by it.
        val afterPlacesForBefore =
            if (beforePlaced.isEmpty()) emptyList() else composerMentionPlaces(nextText, prevNames, allHandles, nextComposition)
        val lostNow = ArrayList<PlacedMention>()
        for (placed in beforePlaced) {
            val mapped = mapPos(placed.from)
            val stillPresent =
                mapped != null &&
                    afterPlacesForBefore.any { it.from == mapped && it.name == placed.mention.name }
            if (!stillPresent) {
                lostNow += placed
            }
        }

        // Remember cut/deleted chunks containing mentions for paste / Undo restoration.
        if (deletedLen > 1 && insertedText.isEmpty() && lostNow.isNotEmpty()) {
            val inside =
                lostNow.filter { placed ->
                    placed.from >= prefixLen && placed.from + placed.mention.name.length < prevEnd
                }
            if (inside.isNotEmpty()) {
                cutSnapshot =
                    CutSnapshot(
                        text = deletedText,
                        mentions = inside.map { it.copy(from = it.from - prefixLen) },
                    )
            }
        }
        if (lostNow.isNotEmpty()) {
            for (lost in lostNow) {
                lostHistory.removeAll { it.from == lost.from && it.mention.name == lost.mention.name }
                lostHistory += lost
            }
            if (lostHistory.size > 32) {
                lostHistory.subList(0, lostHistory.size - 32).clear()
            }
        }

        // Track mentions disrupted by appending letters right after them (e.g. `@rose` -> `@rosed` -> `@rose的`),
        // while their `@` still stands.
        val nextChanged = ArrayList<PlacedMention>()
        for (existing in changedMentions) {
            val mapped = mapPos(existing.from) ?: continue
            val rewritesHandle = prefixLen <= existing.from + existing.mention.name.length && prevEnd > existing.from
            if (!rewritesHandle || deletedLen > 0) {
                nextChanged += existing.copy(from = mapped)
            }
        }
        if (insertedText.isNotEmpty()) {
            for (lost in lostNow) {
                val mapped = mapPos(lost.from)
                if (mapped != null) {
                    nextChanged += lost.copy(from = mapped)
                }
            }
        }

        // Defense-in-depth: also remember mentions kept alive by an active IME composition
        // right at their right edge (`@rose` + composing `de`) so if a caller dropped the
        // structured mention mid-composition, committing CJK (`@rose的`) still restores it.
        val activeNextComp = normalizedActiveComposingRange(nextText.length, nextComposition)
        val nextComposingBorder = ArrayList<PlacedMention>()
        for (existing in composingBorderMentions) {
            val mapped = mapPos(existing.from) ?: continue
            val rewritesHandle = prefixLen <= existing.from + existing.mention.name.length && prevEnd > existing.from
            if (!rewritesHandle || deletedLen > 0) {
                nextComposingBorder += existing.copy(from = mapped)
            }
        }
        if (activeNextComp != null) {
            for (placed in beforePlaced) {
                val mapped = mapPos(placed.from) ?: continue
                if (mapped + placed.mention.name.length + 1 == activeNextComp.min) {
                    nextComposingBorder += placed.copy(from = mapped)
                }
            }
        }

        // Check whether any changed or lost-history mentions just became valid again in nextText.
        val restoredCandidates = ArrayList<PlacedMention>()
        restoredCandidates += nextChanged
        if (activeNextComp == null) {
            val prevIds = previousMentions.mapTo(HashSet(previousMentions.size)) { mentionIdentity(it.type, it.id) }
            for (placed in nextComposingBorder) {
                if (mentionIdentity(placed.mention.type, placed.mention.id) !in prevIds) {
                    restoredCandidates += placed
                }
            }
            composingBorderMentions.clear()
        } else {
            composingBorderMentions.clear()
            composingBorderMentions.addAll(nextComposingBorder.distinct())
        }
        val isPasteLike = insertedText.length > 1 && nextComposition == null
        val isSingleSpaceOrNewline = insertedText.isNotEmpty() && insertedText[0].isWhitespace()
        val cut = if (isPasteLike) cutSnapshot else null
        if (cut != null && cut.text == insertedText) {
            for (placed in cut.mentions) {
                restoredCandidates += placed.copy(from = prefixLen + placed.from)
            }
        }
        if (insertedText.isNotEmpty() && insertedText.contains('@')) {
            for (lost in lostHistory) {
                if (lost.from >= prefixLen && lost.from + lost.mention.name.length < nextEnd) {
                    restoredCandidates += lost
                }
            }
        }

        val restoredMentions = ArrayList<ThreadSendMessageMention>()
        if (restoredCandidates.isNotEmpty()) {
            val candidateNames = restoredCandidates.map { it.mention.name }.distinct()
            val validNow = composerMentionPlaces(nextText, candidateNames, allHandles, nextComposition)
            val restoredPlaced = HashSet<PlacedMention>()
            for (placed in restoredCandidates) {
                if (validNow.any { it.from == placed.from && it.name == placed.mention.name }) {
                    restoredMentions += placed.mention
                    restoredPlaced += placed
                }
            }
            nextChanged.removeAll(restoredPlaced)
        }
        changedMentions.clear()
        changedMentions.addAll(nextChanged.distinct())

        // Extract typed or pasted `@handle` tokens.
        val handles = ArrayList<String>()
        var how = ComposerWrittenMentionHow.Restored
        if (isPasteLike) {
            how = ComposerWrittenMentionHow.Pasted
            if (insertedText.contains('@')) {
                handles += composerWrittenMentionHandles(nextText, prefixLen until nextEnd)
            }
        } else if (deletedLen == 0 && isSingleSpaceOrNewline) {
            how = ComposerWrittenMentionHow.Typed
            val start = composerTypedHandleStart(nextText, prefixLen)
            if (start != null && start < prefixLen - 1) {
                handles += composerWrittenMentionHandles(nextText, start until prefixLen)
            }
        } else if (restoredMentions.isNotEmpty()) {
            how = ComposerWrittenMentionHow.Restored
        }

        if (handles.isEmpty() && restoredMentions.isEmpty()) return null
        return ComposerWrittenMentions(
            how = how,
            handles = handles.distinct(),
            mentions = restoredMentions.distinctBy { it.name },
        )
    }
}

@Immutable
internal data class ThreadComposerMentionNicknamesConfig(
    val units: Map<String, ComposerMentionUnit>,
    val allHandles: Set<String>,
    val owners: Map<String, ThreadSendMessageMention?>,
    val candidates: List<ComposerMentionCandidate>,
    val rosterPending: Boolean,
    val namesakeCandidates: List<MentionNamesakeCandidate> = emptyList(),
) {
    fun unitFor(mention: ThreadSendMessageMention): ComposerMentionUnit? =
        buildComposerMentionUnits(listOf(mention), candidates, namesakeCandidates)[mention.name]
}
