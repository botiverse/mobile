package build.raft.app.thread

import com.tencent.kuiklybase.markdown.utils.isCjkScript

/**
 * #proj-mobile:#743: a cut Activity preview as Markdown that renders like the message it was cut from.
 * The server cuts the raw text at a fixed length, so the cut may fall inside bold, code, a link or a
 * table row. What the cut left open is closed, and what can no longer be told is dropped: half a link
 * keeps its words, half a table row goes. The "…" of the cut stays at the end of what is shown.
 */
internal fun activityCutPreviewMarkdown(preview: String): String {
    val cut = preview.trimEnd()
    val ellipsis = if (cut.endsWith(CutEllipsis)) CutEllipsis else ""
    val text = cut.removeSuffix(CutEllipsis).withoutBrokenEnd()
    return closedCutMarkdown(text, ellipsis).ifEmpty { text + ellipsis }
}

/**
 * The @mention or #reference the cut may have gone through ("@ali" of "@alice"), without its sign; null
 * when the preview ends in none. It may name someone else, so it is not shown as a reference.
 */
internal fun activityCutPreviewCutReference(preview: String): String? {
    val cut = preview.trimEnd()
    if (!cut.endsWith(CutEllipsis)) return null
    val last = cut.removeSuffix(CutEllipsis).takeLastWhile { !it.isWhitespace() }
    val sign = last.indexOfFirst { it == '@' || it == '#' }
    return if (sign < 0) null else last.substring(sign + 1).takeIf(String::isNotEmpty)
}

private const val CutEllipsis = "…"

/** Without a trailing half of a surrogate pair, a dangling joiner or backslash, and trailing space. */
private fun String.withoutBrokenEnd(): String {
    var text = this
    if (text.isNotEmpty() && text.last().isHighSurrogate()) text = text.dropLast(1)
    text = text.trimEnd { it.isWhitespace() || it == '\u200D' }
    if (text.takeLastWhile { it == '\\' }.length % 2 == 1) text = text.dropLast(1).trimEnd()
    return text
}

private fun closedCutMarkdown(text: String, ellipsis: String): String {
    if (text.isEmpty()) return ""
    val lines = text.split('\n')
    val fences = scanFences(lines)
    val open = fences.open
    if (open != null) {
        // The cut fell in the fence's own opening line: there is no code yet.
        if (open.line == lines.lastIndex) return closedCutMarkdown(lines.beforeLast(), ellipsis)
        val body = lines.last().trimStart { it.isWhitespace() || it == '>' }
        val halfClosing = body.isNotEmpty() && body.length < open.marker.length && body.all { it == open.marker[0] }
        return if (halfClosing) {
            lines.beforeLast() + "\n" + open.closingLine + ownParagraph(ellipsis)
        } else {
            text + ellipsis + "\n" + open.closingLine
        }
    }
    if (lines.lastIndex in fences.fencedLines) return text + ownParagraph(ellipsis)
    if (HorizontalRule.matches(lines.last()) && (lines.size == 1 || lines[lines.lastIndex - 1].isBlank())) {
        return text + ownParagraph(ellipsis)
    }
    if (MarkerOnlyLine.matches(lines.last())) return closedCutMarkdown(lines.beforeLast(), ellipsis)

    // The lines of the last block: after the last blank line or code block.
    var blockStart = lines.size
    while (blockStart > 0 && lines[blockStart - 1].isNotBlank() && blockStart - 1 !in fences.fencedLines) blockStart--
    val block = lines.subList(blockStart, lines.size)
    val table = closedTable(block, textBefore = lines.subList(0, blockStart).any(String::isNotBlank))
    if (table != null) {
        val shown = (lines.subList(0, blockStart) + table.lines).joinToString("\n").trimEnd()
        return if (table.endsInTable) shown + ownParagraph(ellipsis) else closedCutMarkdown(shown, ellipsis)
    }
    // Indented code: its characters are shown as they are.
    if (block.first().isIndentedCode() && lines.subList(0, blockStart).none { ListItemStart.containsMatchIn(it) }) {
        return text + ellipsis
    }
    val inlineStart = (block.lastIndex downTo 1).firstOrNull { BlockStart.containsMatchIn(block[it]) || HeadingStart.containsMatchIn(block[it - 1]) } ?: 0
    val before = (lines.subList(0, blockStart) + block.subList(0, inlineStart)).joinToString("\n")
    val inline = closedInline(block.subList(inlineStart, block.size).joinToString("\n"))
    val inlineText = inline.text
    if (inlineText.isBlank() || MarkerOnlyLine.matches(inlineText.substringAfterLast('\n'))) {
        val left = joinLines(before, inlineText.substringBeforeLast('\n', missingDelimiterValue = ""))
        return closedCutMarkdown(left, ellipsis)
    }
    return joinLines(before, inlineText + ellipsis + inline.closers)
}

private fun List<String>.beforeLast(): String = dropLast(1).joinToString("\n").trimEnd()

private fun joinLines(before: String, after: String): String =
    when {
        before.isEmpty() -> after
        after.isEmpty() -> before.trimEnd()
        else -> before + "\n" + after
    }

private fun ownParagraph(ellipsis: String): String = if (ellipsis.isEmpty()) "" else "\n\n$ellipsis"

private const val BlockPrefix = """(?:\s|>|[-*+]\s|\d{1,9}[.)]\s)*"""
private val FenceOpening = Regex("""^($BlockPrefix)(`{3,}(?=[^`]*$)|~{3,})""")
private val HorizontalRule = Regex("""^\s{0,3}(?:(?:-\s*){3,}|(?:\*\s*){3,}|(?:_\s*){3,})$""")
private val HeadingStart = Regex("""^\s{0,3}(?:>\s*)*#{1,6}\s""")
private val ListItemStart = Regex("""^\s*(?:>\s*)*(?:[-*+]|\d{1,9}[.)])\s""")
private val BlockStart = Regex("""^\s*(?:>\s*)*(?:#{1,6}|[-*+]|\d{1,9}[.)])\s""")

/** A line of only a block's marker (`-`, `##`, `1.`, `>`, `- [ ]`) or half an underline or rule (`--`, `==`). */
private val MarkerOnlyLine =
    Regex("""^\s*(?:>\s*)*(?:#{1,6}|[-*+]|\d{1,3}[.)]|[-*+]\s+\[[ xX]?\]?|-+|=+|\*+|_+|~+|>)?\s*$""")

private fun String.isIndentedCode(): Boolean = startsWith("    ") || startsWith("\t")

private class OpenFence(val line: Int, val marker: String, val closingLine: String)

private class FenceScan(val open: OpenFence?, val fencedLines: Set<Int>)

private fun scanFences(lines: List<String>): FenceScan {
    var open: OpenFence? = null
    val fencedLines = mutableSetOf<Int>()
    lines.forEachIndexed { index, line ->
        val fence = open
        if (fence == null) {
            val opening = FenceOpening.find(line) ?: return@forEachIndexed
            val marker = opening.groupValues[2]
            // The closing line sits where the opening one does: in the same quote, under the same list item.
            val indent = opening.groupValues[1].map { if (it == '>') '>' else ' ' }.joinToString("")
            open = OpenFence(index, marker, indent + marker)
            fencedLines += index
        } else {
            fencedLines += index
            val body = line.trim { it.isWhitespace() || it == '>' }
            if (body.length >= fence.marker.length && body.all { it == fence.marker[0] }) open = null
        }
    }
    return FenceScan(open, fencedLines)
}

private class ClosedTable(val lines: List<String>, val endsInTable: Boolean)

private val TableDelimiterCell = Regex("""^\s*:?-+:?\s*$""")

/** [block] with the table it ends in made whole; null when it ends in no table. */
private fun closedTable(block: List<String>, textBefore: Boolean): ClosedTable? {
    val delimiterIndex =
        (1..block.lastIndex).firstOrNull { index ->
            val cells = tableCells(block[index])
            '|' in block[index] && cells.all(TableDelimiterCell::matches) && cells.size == tableCells(block[index - 1]).size
        }
    val last = block.last()
    if (delimiterIndex != null) {
        if (delimiterIndex == block.lastIndex) return ClosedTable(block, endsInTable = true)
        val columns = tableCells(block[delimiterIndex]).size
        val closesRows = block[delimiterIndex].trimEnd().endsWith('|')
        val whole = closesRows && last.endsWith('|') && !last.endsWith("\\|") && tableCells(last).size >= columns
        return ClosedTable(if (whole) block else block.dropLast(1), endsInTable = true)
    }
    if (block.size > 1 && '|' in block[block.lastIndex - 1]) {
        // The header is whole, its delimiter row is not: the row is made up for it.
        val header = block[block.lastIndex - 1]
        val halfDelimiter = '|' in last && last.all { it == '|' || it == '-' || it == ':' || it.isWhitespace() }
        if (halfDelimiter && (header.trimStart().startsWith('|') || '-' in last)) {
            val delimiter = tableCells(header).joinToString(separator = " | ", prefix = "| ", postfix = " |") { "---" }
            return ClosedTable(block.dropLast(1) + delimiter, endsInTable = true)
        }
    }
    // Half a header row, under other text.
    val underTable = block.size > 1 && block[block.lastIndex - 1].trimStart().startsWith('|')
    if (last.trimStart().startsWith('|') && !underTable && (block.size > 1 || textBefore)) {
        return ClosedTable(block.dropLast(1), endsInTable = false)
    }
    return null
}

private fun tableCells(row: String): List<String> {
    val cells = mutableListOf(StringBuilder())
    val line = row.trim()
    var index = 0
    while (index < line.length) {
        val char = line[index]
        when {
            char == '\\' && index + 1 < line.length -> {
                cells.last().append(char).append(line[index + 1])
                index++
            }
            char == '|' -> cells += StringBuilder()
            else -> cells.last().append(char)
        }
        index++
    }
    if (line.startsWith('|')) cells.removeAt(0)
    if (cells.size > 1 && line.endsWith('|') && cells.last().isEmpty()) cells.removeAt(cells.lastIndex)
    return cells.map(StringBuilder::toString)
}

private class ClosedInline(val text: String, val closers: String)

private class OpenDelimiter(val char: Char, var length: Int)

private sealed interface InlineScan {
    /** The text with what the cut broke taken out; it is read again from its start. */
    class Repaired(val text: String) : InlineScan

    class Done(val closers: String) : InlineScan
}

private fun closedInline(source: String): ClosedInline {
    var text = source
    // Each repair makes the text shorter, so this ends.
    while (true) {
        when (val scan = scanInline(text)) {
            is InlineScan.Repaired -> text = scan.text.trimEnd()
            is InlineScan.Done -> return ClosedInline(text, scan.closers)
        }
    }
}

private fun scanInline(text: String): InlineScan {
    val open = mutableListOf<OpenDelimiter>()
    var codeCloser = ""
    // A list item's `*` is its bullet, not emphasis.
    var index = BlockStart.find(text)?.value?.length ?: 0
    while (index < text.length) {
        val char = text[index]
        when {
            char == '\\' -> index += 2
            char == '`' -> {
                val length = text.runLength(index)
                val end = text.closingBackticks(index + length, length)
                when {
                    end >= 0 -> index = end
                    index + length == text.length -> return InlineScan.Repaired(text.substring(0, index))
                    // Half of a longer closing run.
                    text.endsWith('`') -> return InlineScan.Repaired(text.trimEnd('`'))
                    else -> {
                        codeCloser = "`".repeat(length)
                        index = text.length
                    }
                }
            }
            char == '[' -> {
                val image = index > 0 && text[index - 1] == '!' && !text.isEscaped(index - 1)
                val labelEnd = text.closingBracket(index, '[', ']')
                when {
                    labelEnd < 0 ->
                        return InlineScan.Repaired(
                            if (image) text.substring(0, index - 1) else text.removeRange(index, index + 1)
                        )
                    text.getOrNull(labelEnd + 1) == '(' -> {
                        val targetEnd = text.closingBracket(labelEnd + 1, '(', ')')
                        when {
                            targetEnd >= 0 -> index = targetEnd + 1
                            image -> return InlineScan.Repaired(text.substring(0, index - 1))
                            else ->
                                return InlineScan.Repaired(text.substring(0, index) + text.substring(index + 1, labelEnd))
                        }
                    }
                    else -> index++
                }
            }
            char == '<' && text.startsWith("http", index + 1) -> {
                val end = (index until text.length).firstOrNull { text[it] == '>' || text[it].isWhitespace() }
                when {
                    end == null -> return InlineScan.Repaired(text.removeRange(index, index + 1))
                    else -> index = end + 1
                }
            }
            text.startsWith("https://", index) || text.startsWith("http://", index) ->
                while (index < text.length && !text[index].isWhitespace() && text[index] !in UrlEnd) index++
            char == '*' || char == '_' || char == '~' -> {
                val length = text.runLength(index)
                if (index + length == text.length) {
                    // A run the text ends in stays only where it closes what is open.
                    return if (text.closesOpen(open, index, length)) {
                        InlineScan.Done(open.dropClosed(char, length).closers())
                    } else {
                        InlineScan.Repaired(text.substring(0, index))
                    }
                }
                open.take(text, index, length)
                index += length
            }
            else -> index++
        }
    }
    return InlineScan.Done(codeCloser + open.closers())
}

private const val UrlEnd = "*~<>)]"

private fun List<OpenDelimiter>.closers(): String =
    asReversed().joinToString("") { it.char.toString().repeat(it.length) }

private fun String.closesOpen(open: List<OpenDelimiter>, at: Int, length: Int): Boolean {
    if (at == 0 || this[at - 1].isWhitespace()) return false
    var left = length
    for (delimiter in open.asReversed()) {
        if (left <= 0 || delimiter.char != this[at]) break
        left -= delimiter.length
    }
    return left == 0
}

private fun List<OpenDelimiter>.dropClosed(char: Char, length: Int): List<OpenDelimiter> {
    var left = length
    return asReversed().dropWhile { delimiter ->
        (left > 0 && delimiter.char == char).also { if (it) left -= delimiter.length }
    }.asReversed()
}

/** CommonMark's delimiter run at [at], with the CJK exemption the renderer has: closes, then opens. */
private fun MutableList<OpenDelimiter>.take(text: String, at: Int, length: Int) {
    val char = text[at]
    if (char == '~' && length != 2) return
    val before = text.getOrNull(at - 1)
    val after = text.getOrNull(at + length)
    val spaceBefore = before == null || before.isWhitespace()
    val spaceAfter = after == null || after.isWhitespace()
    val punctuationBefore = before != null && before.isMarkdownPunctuation()
    val punctuationAfter = after != null && after.isMarkdownPunctuation()
    val cjkBefore = char != '_' && before != null && before.isCjkScript()
    val cjkAfter = char != '_' && after != null && after.isCjkScript()
    val leftFlanking = !spaceAfter && (!punctuationAfter || spaceBefore || punctuationBefore || cjkBefore)
    val rightFlanking = !spaceBefore && (!punctuationBefore || spaceAfter || punctuationAfter || cjkAfter)
    val canOpen = leftFlanking && (char != '_' || !rightFlanking || punctuationBefore)
    val canClose = rightFlanking && (char != '_' || !leftFlanking || punctuationAfter)
    var left = length
    while (canClose && left > 0) {
        val opener = indexOfLast { it.char == char }
        if (opener < 0) break
        while (lastIndex > opener) removeAt(lastIndex)
        val used = minOf(left, this[opener].length, 2)
        left -= used
        this[opener].length -= used
        if (this[opener].length == 0) removeAt(opener)
    }
    // A lone star between letters or digits ("5*3") is far more often the character itself.
    val multiplies = char == '*' && length == 1 && before != null && before.isLetterOrDigit() && !before.isCjkScript()
    if (left > 0 && canOpen && !multiplies) add(OpenDelimiter(char, left))
}

private fun Char.isMarkdownPunctuation(): Boolean = !isLetterOrDigit() && !isWhitespace() && !isSurrogate()

private fun String.runLength(at: Int): Int {
    var end = at
    while (end < length && this[end] == this[at]) end++
    return end - at
}

private fun String.closingBackticks(from: Int, length: Int): Int {
    var index = from
    while (index < this.length) {
        if (this[index] == '`') {
            val run = runLength(index)
            if (run == length) return index + run
            index += run
        } else {
            index++
        }
    }
    return -1
}

/** The index of the [closing] that matches the [opening] at [at]; -1 when the text ends before it. */
private fun String.closingBracket(at: Int, opening: Char, closing: Char): Int {
    var depth = 0
    var index = at
    while (index < length) {
        when (this[index]) {
            '\\' -> index++
            opening -> depth++
            closing -> if (--depth == 0) return index
        }
        index++
    }
    return -1
}

private fun String.isEscaped(at: Int): Boolean {
    var slashes = 0
    while (at - slashes > 0 && this[at - slashes - 1] == '\\') slashes++
    return slashes % 2 == 1
}
