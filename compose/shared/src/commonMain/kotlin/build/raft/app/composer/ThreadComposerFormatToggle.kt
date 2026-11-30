package build.raft.app

import kotlin.concurrent.Volatile
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes

/*
 * Exact port of web `packages/web/src/features/composer/composerFormatToggle.ts` (botiverse/slock #17609 / #717):
 * inline format tools (bold, italic, strikethrough, inline code, link) toggle off where the text
 * already has the format and put it on where it does not, driven by the exact same message Markdown
 * AST ([parseComposerMessageMarkdownTree] / [threadComposerLiveMarkdownSpans]).
 */

private data class ComposerFormatSpan(
    val style: LiveMarkdownInlineStyle,
    val from: Int,
    val to: Int,
    val open: LiveMarkdownSourceRange,
    val close: LiveMarkdownSourceRange,
)

private data class ComposerFormatMap(
    val spans: List<ComposerFormatSpan>,
    val codeBlocks: List<LiveMarkdownSourceRange>,
    val atoms: List<LiveMarkdownSourceRange>,
    val tables: List<LiveMarkdownSourceRange>,
)

private data class ComposerTextEdit(
    val from: Int,
    val to: Int,
    val insert: String,
)

private const val FORMAT_MAP_CACHE_SIZE = 4

@Volatile
private var formatMapCache: List<Pair<String, ComposerFormatMap>> = emptyList()

private fun collectFormatSpans(
    raw: List<LiveMarkdownSpan>,
    out: MutableList<ComposerFormatSpan>,
) {
    for (span in raw) {
        if (span is LiveMarkdownSpan.Inline && span.marks.size == 2) {
            out +=
                ComposerFormatSpan(
                    style = span.style,
                    from = span.from,
                    to = span.to,
                    open = span.marks[0],
                    close = span.marks[1],
                )
        }
    }
}

private fun formatMapFor(value: String): ComposerFormatMap {
    val current = formatMapCache
    val hitIndex = current.indexOfFirst { it.first == value }
    if (hitIndex >= 0) {
        val hit = current[hitIndex].second
        if (hitIndex != current.lastIndex) {
            formatMapCache = current.filterIndexed { idx, _ -> idx != hitIndex } + (value to hit)
        }
        return hit
    }

    val tree = parseComposerMessageMarkdownTree(value)
    val spans = mutableListOf<ComposerFormatSpan>()
    val codeBlocks = mutableListOf<LiveMarkdownSourceRange>()
    val atoms = mutableListOf<LiveMarkdownSourceRange>()
    val tables = mutableListOf<LiveMarkdownSourceRange>()

    collectFormatSpans(threadComposerLiveMarkdownSpans(value, tree), spans)

    fun visit(node: ASTNode) {
        val from = node.startOffset.coerceIn(0, value.length)
        val to = node.endOffset.coerceIn(from, value.length)
        val range = LiveMarkdownSourceRange(from, to)
        when (node.type) {
            MarkdownElementTypes.CODE_FENCE,
            MarkdownElementTypes.CODE_BLOCK,
            GFMElementTypes.BLOCK_MATH -> codeBlocks += range
            GFMElementTypes.INLINE_MATH -> atoms += range
            GFMElementTypes.TABLE -> tables += range
            GFMTokenTypes.CELL -> {
                val cellRaw = mutableListOf<LiveMarkdownSpan>()
                collectComposerLiveMarkdownChildSpans(value, node, cellRaw)
                collectFormatSpans(cellRaw, spans)
            }
        }
        node.children.forEach(::visit)
    }
    visit(tree)

    spans.sortWith(compareBy<ComposerFormatSpan> { it.from }.thenByDescending { it.to })
    val computed = ComposerFormatMap(spans = spans, codeBlocks = codeBlocks, atoms = atoms, tables = tables)
    val updated = (formatMapCache.filterNot { it.first == value } + (value to computed)).takeLast(FORMAT_MAP_CACHE_SIZE)
    formatMapCache = updated
    return computed
}

/** Sorted by position, an insertion before a deletion that starts at the same offset. */
private fun sortEdits(edits: List<ComposerTextEdit>): List<ComposerTextEdit> =
    edits.sortedWith(compareBy<ComposerTextEdit> { it.from }.thenBy { it.to - it.from })

/** Where [pos] before [edits] lands after them; at an insertion, before it ([assoc] < 0) or after it. */
private fun mapPos(edits: List<ComposerTextEdit>, pos: Int, assoc: Int): Int {
    var delta = 0
    for (edit in edits) {
        if (pos < edit.from) break
        if (edit.from == edit.to) {
            if (pos == edit.from && assoc < 0) break
            delta += edit.insert.length
            continue
        }
        if (pos < edit.to) {
            return edit.from + delta + if (assoc > 0 && pos > edit.from) edit.insert.length else 0
        }
        delta += edit.insert.length - (edit.to - edit.from)
    }
    return pos + delta
}

private fun toMarkdownEdit(
    value: String,
    edits: List<ComposerTextEdit>,
    selection: LiveMarkdownSourceRange,
    caret: Boolean,
): ThreadComposerMarkdownEdit? {
    if (edits.isEmpty()) return null
    val sorted = sortEdits(edits)
    val start = sorted.first().from
    val end = sorted.maxOf { it.to }
    val sb = StringBuilder()
    var at = start
    for (edit in sorted) {
        sb.append(value, at, edit.from)
        sb.append(edit.insert)
        at = edit.to
    }
    sb.append(value, at, end)
    val text = sb.toString()
    val nextValue = value.substring(0, start) + text + value.substring(end)
    val selectionStart = mapPos(sorted, selection.from, if (caret) -1 else 1)
    val selectionEnd = if (caret) selectionStart else maxOf(selectionStart, mapPos(sorted, selection.to, -1))
    return ThreadComposerMarkdownEdit(
        start = start,
        end = end,
        text = text,
        nextValue = nextValue,
        selectionStart = selectionStart,
        selectionEnd = selectionEnd,
    )
}

private fun isWordChar(char: Char?): Boolean = char != null && char.isLetterOrDigit()

/** The tool's marks for `[from, to)`: italic uses `*` where a letter or digit touches the outside of either mark. */
private fun marksFor(
    value: String,
    from: Int,
    to: Int,
    open: String,
    close: String,
): Pair<String, String> {
    if (!open.startsWith("_")) return open to close
    val beforeChar = value.getOrNull(from - 1)
    val afterChar = value.getOrNull(to)
    if (!isWordChar(beforeChar) && !isWordChar(afterChar)) return open to close
    return open.replace('_', '*') to close.replace('_', '*')
}

private val BLOCK_PREFIX_REGEX =
    Regex("^(?:[ \\t]*(?:>[ \\t]?|(?:[*+-]|\\d{1,9}[.)])[ \\t]+(?:\\[[ xX]][ \\t]+)?|#{1,6}[ \\t]+))*")

private val TABLE_DELIMITER_ROW_REGEX =
    Regex("^[ \\t]*\\|?(?:[ \\t]*:?-+:?[ \\t]*\\|?)+[ \\t]*$")

private val LINK_CLOSE_REGEX = Regex("^\\]\\([^\\s()]*\\)")

private fun hasUnescapedPipe(value: String, from: Int, to: Int): Boolean {
    for (i in from until to) {
        if (value[i] == '|' && (i == from || value[i - 1] != '\\')) return true
    }
    return false
}

private fun selectionPieces(
    value: String,
    start: Int,
    end: Int,
    map: ComposerFormatMap,
): List<LiveMarkdownSourceRange> {
    val pieces = mutableListOf<LiveMarkdownSourceRange>()
    val firstLine = if (start <= 0) 0 else value.lastIndexOf('\n', start - 1) + 1
    val nextNl = value.indexOf('\n', start)
    val oneLine = nextNl < 0 || nextNl >= end
    var lineStart = firstLine
    while (lineStart <= end) {
        val newline = value.indexOf('\n', lineStart)
        val lineEnd = if (newline < 0) value.length else newline
        val inCode = map.codeBlocks.any { block -> block.from <= lineEnd && block.to >= lineStart }
        val inTable = map.tables.any { table -> table.from <= lineEnd && table.to >= lineStart }
        val lineText = value.substring(lineStart, lineEnd)
        val delimiterRow = inTable && TABLE_DELIMITER_ROW_REGEX.matches(lineText)
        if (!inCode && !delimiterRow && (!inTable || oneLine)) {
            val prefixLen = if (inTable) 0 else BLOCK_PREFIX_REGEX.find(lineText)?.value?.length ?: 0
            var from = maxOf(start, lineStart + prefixLen)
            var to = minOf(end, lineEnd)
            while (from < to && value[from].isWhitespace()) from++
            while (to > from && value[to - 1].isWhitespace()) to--
            if (from < to && !(inTable && hasUnescapedPipe(value, from, to))) {
                pieces += LiveMarkdownSourceRange(from, to)
            }
        }
        if (newline < 0) break
        lineStart = newline + 1
    }
    return pieces
}

private fun containsRange(outerFrom: Int, outerTo: Int, innerFrom: Int, innerTo: Int): Boolean =
    outerFrom <= innerFrom && innerTo <= outerTo

private fun containsRange(outer: LiveMarkdownSourceRange, inner: LiveMarkdownSourceRange): Boolean =
    outer.from <= inner.from && inner.to <= outer.to

private fun insideInner(span: ComposerFormatSpan, from: Int, to: Int): Boolean =
    span.open.to <= from && to <= span.close.from

private fun widen(
    range: LiveMarkdownSourceRange,
    map: ComposerFormatMap,
    style: LiveMarkdownInlineStyle,
    except: ComposerFormatSpan? = null,
): LiveMarkdownSourceRange {
    var from = range.from
    var to = range.to
    val withinFrom = except?.open?.to
    val withinTo = except?.close?.from
    var changed = true
    while (changed) {
        changed = false
        for (atom in map.atoms) {
            if (atom.to <= from || atom.from >= to || containsRange(from, to, atom.from, atom.to)) continue
            from = minOf(from, atom.from)
            to = maxOf(to, atom.to)
            changed = true
        }
        for (span in map.spans) {
            if (span === except || span.to <= from || span.from >= to || containsRange(from, to, span.from, span.to)) continue
            val enclosing = containsRange(span.from, span.to, from, to)
            val nested = withinFrom != null && withinTo != null && containsRange(withinFrom, withinTo, span.from, span.to)
            if (enclosing && !nested && insideInner(span, from, to) && !(span.style == LiveMarkdownInlineStyle.InlineCode && style != LiveMarkdownInlineStyle.InlineCode)) {
                continue
            }
            from = minOf(from, span.from)
            to = maxOf(to, span.to)
            changed = true
        }
    }
    return LiveMarkdownSourceRange(from, to)
}

private fun outermost(
    spans: List<ComposerFormatSpan>,
    style: LiveMarkdownInlineStyle,
    range: LiveMarkdownSourceRange,
): ComposerFormatSpan? {
    var found: ComposerFormatSpan? = null
    for (span in spans) {
        if (span.style == style && containsRange(span.from, span.to, range.from, range.to)) {
            if (found == null || containsRange(span.from, span.to, found.from, found.to)) {
                found = span
            }
        }
    }
    return found
}

private fun innermostAround(
    spans: List<ComposerFormatSpan>,
    style: LiveMarkdownInlineStyle,
    caret: Int,
): ComposerFormatSpan? {
    var found: ComposerFormatSpan? = null
    for (span in spans) {
        if (span.style == style && span.from < caret && caret < span.to) {
            if (found == null || containsRange(found.from, found.to, span.from, span.to)) {
                found = span
            }
        }
    }
    return found
}

private fun mergeRanges(ranges: List<LiveMarkdownSourceRange>): List<LiveMarkdownSourceRange> {
    if (ranges.size <= 1) return ranges
    val sorted = ranges.sortedBy { it.from }
    val merged = mutableListOf<LiveMarkdownSourceRange>()
    for (range in sorted) {
        val last = merged.lastOrNull()
        if (last != null && range.from <= last.to) {
            merged[merged.lastIndex] = LiveMarkdownSourceRange(last.from, maxOf(last.to, range.to))
        } else {
            merged += range
        }
    }
    return merged
}

private fun removeEdits(
    value: String,
    span: ComposerFormatSpan,
    pieces: List<LiveMarkdownSourceRange>,
    kept: MutableList<LiveMarkdownSourceRange>? = null,
): List<ComposerTextEdit> {
    val edits =
        mutableListOf(
            ComposerTextEdit(span.open.from, span.open.to, ""),
            ComposerTextEdit(span.close.from, span.close.to, ""),
        )
    if (span.style == LiveMarkdownInlineStyle.Link) return edits
    val open = value.substring(span.open.from, span.open.to)
    val close = value.substring(span.close.from, span.close.to)
    var keptFrom = span.open.to

    fun keep(from: Int, to: Int) {
        var start = from
        var end = to
        while (start < end && value[start].isWhitespace()) start++
        while (end > start && value[end - 1].isWhitespace()) end--
        if (start >= end) return
        val before = if (start == span.open.to) span.from else start
        val after = if (end == span.close.from) span.to else end
        val (o, c) = marksFor(value, before, after, open, close)
        edits += ComposerTextEdit(start, start, o)
        edits += ComposerTextEdit(end, end, c)
        kept?.add(LiveMarkdownSourceRange(start, end))
    }

    for (piece in pieces) {
        keep(keptFrom, piece.from)
        keptFrom = piece.to
    }
    keep(keptFrom, span.close.from)
    return edits
}

private fun emptyPair(
    value: String,
    caret: Int,
    tool: ThreadComposerInlineFormatTool,
): LiveMarkdownSourceRange? {
    if (tool == ThreadComposerInlineFormatTool.Link) {
        if (value.getOrNull(caret - 1) != '[') return null
        val close = LINK_CLOSE_REGEX.find(value.substring(caret))?.value ?: return null
        return LiveMarkdownSourceRange(caret - 1, caret + close.length)
    }
    val candidates =
        when (tool) {
            ThreadComposerInlineFormatTool.Italic -> listOf("_", "*")
            ThreadComposerInlineFormatTool.Bold -> listOf("**", "__")
            else -> listOf(tool.wrap.before)
        }
    for (mark in candidates) {
        val from = caret - mark.length
        val to = caret + tool.wrap.after.length
        if (from < 0 || to > value.length) continue
        if (value.substring(from, caret) != mark || value.substring(caret, to) != mark) continue
        // `**|**` is bold's pair, not italic's; `**ab*|***` is italic's (written at the end of bold text).
        if (tool == ThreadComposerInlineFormatTool.Italic &&
            value.getOrNull(from - 1)?.toString() == mark &&
            value.getOrNull(to)?.toString() == mark
        ) {
            continue
        }
        return LiveMarkdownSourceRange(from, to)
    }
    return null
}

private fun atomAround(
    map: ComposerFormatMap,
    style: LiveMarkdownInlineStyle,
    caret: Int,
): LiveMarkdownSourceRange? {
    val code =
        if (style == LiveMarkdownInlineStyle.InlineCode) null
        else innermostAround(map.spans, LiveMarkdownInlineStyle.InlineCode, caret)
    return if (code != null) {
        LiveMarkdownSourceRange(code.from, code.to)
    } else {
        map.atoms.firstOrNull { atom -> atom.from < caret && caret < atom.to }
    }
}

private sealed interface ComposerFormatPlan {
    data class Pair(val edits: List<ComposerTextEdit>, val caret: Int) : ComposerFormatPlan
    data class Move(val caret: Int, val inside: Boolean) : ComposerFormatPlan
    data class Remove(
        val edits: List<ComposerTextEdit>,
        val selection: LiveMarkdownSourceRange,
        val caret: Boolean,
        val removed: List<LiveMarkdownSourceRange>,
        val kept: List<LiveMarkdownSourceRange>,
    ) : ComposerFormatPlan

    data class Apply(
        val edits: List<ComposerTextEdit>,
        val selection: LiveMarkdownSourceRange,
        val caret: Boolean,
        val targets: List<LiveMarkdownSourceRange>,
    ) : ComposerFormatPlan

    data object Insert : ComposerFormatPlan
    data object Nothing : ComposerFormatPlan
}

private fun plan(
    value: String,
    start: Int,
    end: Int,
    tool: ThreadComposerInlineFormatTool,
    whole: Boolean = false,
    star: Boolean = false,
): ComposerFormatPlan {
    val map = formatMapFor(value)
    val style = tool.style
    val spans = map.spans
    val caret = start == end
    var pieces: List<LiveMarkdownSourceRange>
    if (caret) {
        val pair = emptyPair(value, start, tool)
        if (pair != null) {
            return ComposerFormatPlan.Pair(
                edits = listOf(ComposerTextEdit(pair.from, pair.to, "")),
                caret = pair.from,
            )
        }
        val ofStyle = spans.filter { it.style == style }
        ofStyle.firstOrNull { it.close.from == start }?.let { ending ->
            return ComposerFormatPlan.Move(caret = ending.to, inside = true)
        }
        ofStyle.firstOrNull { it.open.to == start }?.let { starting ->
            return ComposerFormatPlan.Move(caret = starting.from, inside = true)
        }
        ofStyle.firstOrNull { it.to == start }?.let { after ->
            return ComposerFormatPlan.Move(caret = after.close.from, inside = false)
        }
        ofStyle.firstOrNull { it.from == start }?.let { before ->
            return ComposerFormatPlan.Move(caret = before.open.to, inside = false)
        }
        val atom = atomAround(map, style, start)
        if (atom == null) {
            val around = innermostAround(spans, style, start) ?: return ComposerFormatPlan.Insert
            val removed = listOf(LiveMarkdownSourceRange(around.open.to, around.close.from))
            return ComposerFormatPlan.Remove(
                edits = removeEdits(value, around, removed),
                selection = LiveMarkdownSourceRange(start, start),
                caret = true,
                removed = removed,
                kept = emptyList(),
            )
        }
        pieces = listOf(atom)
    } else {
        pieces = selectionPieces(value, start, end, map)
        val joins =
            '\n' !in value.substring(start, end) &&
                spans.any { it.style == style && it.to == start } &&
                spans.any { it.style == style && it.from == end }
        if (pieces.isEmpty() && joins) {
            pieces = listOf(LiveMarkdownSourceRange(start, end))
        }
        if (pieces.isEmpty()) return ComposerFormatPlan.Nothing
    }

    pieces = mergeRanges(pieces.map { widen(it, map, style) })
    val caretAt = if (caret) LiveMarkdownSourceRange(start, start) else null

    fun core(piece: LiveMarkdownSourceRange): LiveMarkdownSourceRange {
        var range = piece
        while (true) {
            val span = spans.firstOrNull { it.style != style && it.from == range.from && it.to == range.to } ?: break
            range = LiveMarkdownSourceRange(span.open.to, span.close.from)
        }
        return range
    }

    val owners = pieces.map { piece -> outermost(spans, style, piece) ?: outermost(spans, style, core(piece)) }
    if (owners.all { it != null }) {
        val resolvedOwners = owners.map { it!! }
        pieces = pieces.mapIndexed { idx, piece ->
            val owner = resolvedOwners[idx]
            if (containsRange(owner.from, owner.to, piece.from, piece.to)) piece else core(piece)
        }
        val edits = mutableListOf<ComposerTextEdit>()
        val removed = mutableListOf<LiveMarkdownSourceRange>()
        val kept = mutableListOf<LiveMarkdownSourceRange>()
        for (span in LinkedHashSet(resolvedOwners)) {
            val inner = LiveMarkdownSourceRange(span.open.to, span.close.from)
            val own =
                if (whole) {
                    listOf(inner)
                } else {
                    mergeRanges(
                        pieces
                            .filterIndexed { idx, _ -> resolvedOwners[idx] === span }
                            .map { piece ->
                                widen(
                                    LiveMarkdownSourceRange(maxOf(piece.from, inner.from), minOf(piece.to, inner.to)),
                                    map,
                                    style,
                                    except = span,
                                )
                            },
                    )
                }
            removed += own
            edits += removeEdits(value, span, own, kept)
        }
        val selection = caretAt ?: LiveMarkdownSourceRange(pieces.first().from, pieces.last().to)
        return ComposerFormatPlan.Remove(edits = edits, selection = selection, caret = caret, removed = removed, kept = kept)
    }

    val targets =
        mergeRanges(
            pieces.filterIndexed { idx, _ -> owners[idx] == null }.map { piece ->
                var from = piece.from
                var to = piece.to
                var changed = true
                while (changed) {
                    changed = false
                    for (span in spans) {
                        if (span.style != style || (span.to != from && span.from != to)) continue
                        from = minOf(from, span.from)
                        to = maxOf(to, span.to)
                        changed = true
                    }
                }
                LiveMarkdownSourceRange(from, to)
            },
        )
    val edits = mutableListOf<ComposerTextEdit>()
    for (target in targets) {
        val absorbed = spans.filter { it.style == style && containsRange(target.from, target.to, it.from, it.to) }
        var open = tool.wrap.before
        var close = tool.wrap.after
        val firstLink = absorbed.firstOrNull()
        if (style == LiveMarkdownInlineStyle.Link && firstLink != null) {
            close = value.substring(firstLink.close.from, firstLink.close.to)
        }
        for (span in absorbed) {
            edits += ComposerTextEdit(span.open.from, span.open.to, "")
            edits += ComposerTextEdit(span.close.from, span.close.to, "")
        }
        val (resolvedOpen, resolvedClose) =
            if (star && style == LiveMarkdownInlineStyle.Emphasis) {
                "*" to "*"
            } else {
                marksFor(value, target.from, target.to, open, close)
            }
        edits += ComposerTextEdit(target.from, target.from, resolvedOpen)
        edits += ComposerTextEdit(target.to, target.to, resolvedClose)
    }
    val selection =
        caretAt ?: LiveMarkdownSourceRange(
            minOf(pieces.first().from, targets.first().from),
            maxOf(pieces.last().to, targets.last().to),
        )
    return ComposerFormatPlan.Apply(edits = edits, selection = selection, caret = caret, targets = targets)
}

private fun isCjkChar(c: Char): Boolean =
    c in '\u4E00'..'\u9FFF' ||
        c in '\u3400'..'\u4DBF' ||
        c in '\uF900'..'\uFAFF' ||
        c in '\u3040'..'\u309F' ||
        c in '\u30A0'..'\u30FF' ||
        c in '\u31F0'..'\u31FF' ||
        c in '\uAC00'..'\uD7AF' ||
        c in '\u1100'..'\u11FF' ||
        c in '\u3130'..'\u318F'

private fun stopsWord(c: Char?): Boolean = c == null || c.isWhitespace() || isCjkChar(c)

private fun rendersAs(
    edits: List<ComposerTextEdit>,
    edit: ThreadComposerMarkdownEdit,
    style: LiveMarkdownInlineStyle,
    formatted: List<LiveMarkdownSourceRange>,
    plain: List<LiveMarkdownSourceRange> = emptyList(),
): Boolean {
    val sorted = sortEdits(edits)
    val spans = formatMapFor(edit.nextValue).spans.filter { it.style == style }
    fun mapped(range: LiveMarkdownSourceRange): LiveMarkdownSourceRange =
        LiveMarkdownSourceRange(mapPos(sorted, range.from, 1), mapPos(sorted, range.to, -1))
    val formattedOk =
        formatted.all { range ->
            val m = mapped(range)
            spans.any { span -> span.open.to == m.from && span.close.from == m.to }
        }
    if (!formattedOk) return false
    return plain.all { range ->
        val m = mapped(range)
        spans.none { span -> span.from < m.to && m.from < span.to }
    }
}

private data class PlannedEdit(
    val edit: ThreadComposerMarkdownEdit?,
    val renders: Boolean,
)

private fun planEdit(
    value: String,
    start: Int,
    end: Int,
    tool: ThreadComposerInlineFormatTool,
    whole: Boolean = false,
    star: Boolean = false,
): PlannedEdit =
    when (val result = plan(value, start, end, tool, whole = whole, star = star)) {
        is ComposerFormatPlan.Pair ->
            PlannedEdit(
                edit = toMarkdownEdit(value, result.edits, LiveMarkdownSourceRange(result.caret, result.caret), caret = true),
                renders = true,
            )
        is ComposerFormatPlan.Move ->
            PlannedEdit(
                edit =
                    ThreadComposerMarkdownEdit(
                        start = result.caret,
                        end = result.caret,
                        text = "",
                        nextValue = value,
                        selectionStart = result.caret,
                        selectionEnd = result.caret,
                    ),
                renders = true,
            )
        is ComposerFormatPlan.Remove -> {
            val edit = toMarkdownEdit(value, result.edits, result.selection, caret = result.caret)
            PlannedEdit(
                edit = edit,
                renders = edit == null || rendersAs(result.edits, edit, tool.style, result.kept, result.removed),
            )
        }
        is ComposerFormatPlan.Apply -> {
            val edit = toMarkdownEdit(value, result.edits, result.selection, caret = result.caret)
            PlannedEdit(
                edit = edit,
                renders = edit == null || rendersAs(result.edits, edit, tool.style, result.targets),
            )
        }
        ComposerFormatPlan.Insert -> {
            val (open, close) = marksFor(value, start, start, tool.wrap.before, tool.wrap.after)
            val inserted = open + close
            PlannedEdit(
                edit =
                    ThreadComposerMarkdownEdit(
                        start = start,
                        end = end,
                        text = inserted,
                        nextValue = value.substring(0, start) + inserted + value.substring(end),
                        selectionStart = start + open.length,
                        selectionEnd = start + open.length,
                    ),
                renders = true,
            )
        }
        ComposerFormatPlan.Nothing -> PlannedEdit(edit = null, renders = true)
    }

/**
 * What toggling [tool] does to [value] with selection [start]..[end] (exact port of web
 * `composerFormatToggleEdit`, botiverse/slock #17609); `null` when nothing changes. An edit with
 * `start == end && text.isEmpty()` only moves the caret.
 */
internal fun threadComposerFormatToggleEdit(
    value: String,
    start: Int,
    end: Int,
    tool: ThreadComposerInlineFormatTool,
): ThreadComposerMarkdownEdit? {
    val selStart = minOf(start, end).coerceIn(0, value.length)
    val selEnd = maxOf(start, end).coerceIn(selStart, value.length)
    val first = planEdit(value, selStart, selEnd, tool)
    if (first.renders) return first.edit
    val initialPlan = plan(value, selStart, selEnd, tool)
    if (initialPlan is ComposerFormatPlan.Remove) {
        val whole = planEdit(value, selStart, selEnd, tool, whole = true)
        return if (whole.renders) whole.edit else null
    }
    if (tool == ThreadComposerInlineFormatTool.Italic) {
        val star = planEdit(value, selStart, selEnd, tool, star = true)
        if (star.renders) return star.edit
    }
    var from = selStart
    var to = selEnd
    while (!stopsWord(value.getOrNull(from - 1))) from--
    while (!stopsWord(value.getOrNull(to))) to++
    if (from == selStart && to == selEnd) return null
    val second = planEdit(value, from, to, tool)
    return if (second.renders) second.edit else null
}

/** Inline format tools active at [start]..[end] in [value] (pressed on the format bar). */
internal fun threadComposerActiveFormats(
    value: String,
    start: Int,
    end: Int,
): Set<ThreadComposerInlineFormatTool> {
    val selStart = minOf(start, end).coerceIn(0, value.length)
    val selEnd = maxOf(start, end).coerceIn(selStart, value.length)
    val active = mutableSetOf<ThreadComposerInlineFormatTool>()
    for (tool in ThreadComposerInlineFormatTool.entries) {
        val result = plan(value, selStart, selEnd, tool)
        if (result is ComposerFormatPlan.Pair ||
            result is ComposerFormatPlan.Remove ||
            (result is ComposerFormatPlan.Move && result.inside)
        ) {
            active += tool
        }
    }
    return active
}
