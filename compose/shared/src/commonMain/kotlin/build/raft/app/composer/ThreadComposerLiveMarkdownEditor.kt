package build.raft.app

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import kotlin.concurrent.Volatile

internal const val ThreadComposerLiveMarkdownActiveTestTag = "composer-live-markdown-active"

/** Optional test-only override for [raftPlatformHasFinePointer] when exercising fine-pointer behavior in unit tests. */
internal val LocalThreadComposerLiveMarkdownFinePointerOverride =
    staticCompositionLocalOf<Boolean?> { null }

/**
 * Exact decision gate matching web `useComposerLiveMarkdown.ts` (`slock#17243`):
 * live Markdown runs only when the composer is expanded, the host has a fine pointer (desktop;
 * phones/touch devices keep the plain field until touch IME testing passes — Tenny's condition 6),
 * there are no quote-reply segments, and the field is not plain text.
 */
internal fun threadComposerLiveMarkdownActive(
    expanded: Boolean,
    finePointer: Boolean,
    segmented: Boolean,
    plainText: Boolean,
): Boolean = expanded && finePointer && !segmented && !plainText

internal data class LiveMarkdownEditorTheme(
    val inkColor: Color,
    val linkColor: Color,
    val inlineCodeBackground: Color,
    val codeBlockBackground: Color,
    val quoteTextColor: Color,
    val listMarkerColor: Color,
    val syntaxDimColor: Color,
    val mentionColor: Color,
    val mentionUnitBackground: Color = inlineCodeBackground,
    val monoFontFamily: FontFamily,
    val bodyFontSizeSp: Float,
) {
    val codeFontSize: TextUnit get() = (bodyFontSizeSp * 0.875f).sp
    val mentionHandleFontSize: TextUnit get() = (bodyFontSizeSp * MentionNamesakeHandleFontScale).sp

    fun headingFontSize(depth: Int): TextUnit =
        when (depth) {
            1 -> (bodyFontSizeSp * 1.286f).sp
            2 -> (bodyFontSizeSp * 1.143f).sp
            3 -> (bodyFontSizeSp * 1.071f).sp
            else -> bodyFontSizeSp.sp
        }
}

@Composable
internal fun rememberLiveMarkdownEditorTheme(): LiveMarkdownEditorTheme {
    val ink = RaftColor.TextBlack
    val link = RaftAppThemeState.colors.foregroundLink
    val fillMuted = RaftColor.FillMuted
    val fillMedium = RaftAppThemeState.colors.fillMedium
    val textMuted = RaftColor.TextMuted
    val mono = raftMonoFamilyForWeight(FontWeight.Normal)
    val bodySp = RaftType.Input.fontSize.let { if (it.isSp) it.value else 15f }
    return remember(ink, link, fillMuted, fillMedium, textMuted, mono, bodySp) {
        LiveMarkdownEditorTheme(
            inkColor = ink,
            linkColor = link,
            inlineCodeBackground = fillMuted,
            codeBlockBackground = fillMuted,
            quoteTextColor = textMuted,
            listMarkerColor = textMuted,
            syntaxDimColor = ink.copy(alpha = 0.5f),
            mentionColor = ink,
            mentionUnitBackground = fillMedium,
            monoFontFamily = mono,
            bodyFontSizeSp = bodySp,
        )
    }
}

internal data class LiveMarkdownReplacement(
    val from: Int,
    val to: Int,
    val replacement: String,
)

internal data class LiveMarkdownStyledSpan(
    val start: Int,
    val end: Int,
    val style: SpanStyle,
)

internal data class LiveMarkdownParagraphSpan(
    val start: Int,
    val end: Int,
    val style: ParagraphStyle,
)

internal data class LiveMarkdownRenderPlan(
    val replacements: List<LiveMarkdownReplacement>,
    val spanStyles: List<LiveMarkdownStyledSpan>,
    val paragraphStyles: List<LiveMarkdownParagraphSpan>,
    val outputLength: Int,
    /** Output-space `[start, end)` ranges of rendered mention units for rounded-pill drawing. */
    val mentionUnitRanges: List<TextRange> = emptyList(),
) {
    fun applyToString(source: String): String {
        if (replacements.isEmpty()) return source
        val out = StringBuilder(outputLength.coerceAtLeast(0))
        var cursor = 0
        for (r in replacements) {
            val from = r.from.coerceIn(cursor, source.length)
            val to = r.to.coerceIn(from, source.length)
            if (from > cursor) out.append(source, cursor, from)
            out.append(r.replacement)
            cursor = to
        }
        if (cursor < source.length) out.append(source, cursor, source.length)
        return out.toString()
    }
}

/**
 * Pure render planner implementing Kirby's caret-reveal rules (`slock#17243`, `liveMarkdownEditor.ts`):
 * - Inline marks (`**`, `_`, `~~`, `` ` ``, `[`/`](url)`): reveal dimmed while caret touches the
 *   span and the field is focused; otherwise hidden.
 * - Headings (`# `) and block quotes (`> `): reveal dimmed while caret is on the line and the field
 *   is focused; otherwise hidden.
 * - List markers (`- `, `1. `, etc.): always rendered as bullet `• ` or renderer-computed `<n>. `.
 * - Fenced code blocks: monospace + muted surface tint, fence lines dimmed.
 * - Picked mentions: bold ink.
 * - When blurred (`focused == false`): every hideable mark hides.
 * - During IME composition (`composingRange != null`): never hide or replace any range touching the
 *   composing span so IME candidate tracking and cursor placement stay untouched.
 */
internal fun buildLiveMarkdownRenderPlan(
    source: String,
    spans: List<LiveMarkdownSpan>,
    selection: TextRange,
    focused: Boolean,
    mentionRanges: List<LiveMarkdownSourceRange>,
    composingRange: TextRange?,
    theme: LiveMarkdownEditorTheme,
    mentionUnits: Map<String, ComposerMentionUnit>? = null,
    allMentionHandles: Collection<String> = emptyList(),
    activeTypedMentionStart: Int? = null,
): LiveMarkdownRenderPlan {
    if (source.isEmpty()) {
        return LiveMarkdownRenderPlan(emptyList(), emptyList(), emptyList(), 0)
    }
    val selMin = selection.min.coerceIn(0, source.length)
    val selMax = selection.max.coerceIn(selMin, source.length)

    fun touchesSelection(from: Int, to: Int): Boolean =
        focused && selMin <= to && selMax >= from

    fun selectionOnLines(from: Int, to: Int): Boolean {
        if (!focused) return false
        val firstLineStart = liveMarkdownLineStart(source, from)
        val lastLineEnd = liveMarkdownLineEnd(source, to)
        return selMin <= lastLineEnd && selMax >= firstLineStart
    }

    fun overlapsComposing(range: LiveMarkdownSourceRange): Boolean {
        val comp = composingRange ?: return false
        return range.from <= comp.max && range.to >= comp.min
    }

    val candidateReplacements = mutableListOf<LiveMarkdownReplacement>()
    val revealedMarkRanges = mutableListOf<LiveMarkdownSourceRange>()
    val listMarkerRanges = mutableListOf<LiveMarkdownSourceRange>()
    val quoteLineStarts = mutableSetOf<Int>()

    for (span in spans) {
        when (span) {
            is LiveMarkdownSpan.Inline -> {
                val reveal = touchesSelection(span.from, span.to)
                for (mark in span.marks) {
                    if (mark.isEmpty || mark.from < 0 || mark.to > source.length) continue
                    if (reveal || overlapsComposing(mark)) {
                        revealedMarkRanges += mark
                    } else {
                        candidateReplacements += LiveMarkdownReplacement(mark.from, mark.to, "")
                    }
                }
            }
            is LiveMarkdownSpan.Heading -> {
                val reveal = selectionOnLines(span.from, span.to)
                val mark = span.mark
                if (!mark.isEmpty && mark.from >= 0 && mark.to <= source.length) {
                    if (reveal || overlapsComposing(mark)) {
                        revealedMarkRanges += mark
                    } else {
                        candidateReplacements += LiveMarkdownReplacement(mark.from, mark.to, "")
                    }
                }
            }
            is LiveMarkdownSpan.QuoteLine -> {
                quoteLineStarts += span.from
                val reveal = selectionOnLines(span.from, span.to)
                val mark = span.mark
                if (!mark.isEmpty && mark.from >= 0 && mark.to <= source.length) {
                    if (reveal || overlapsComposing(mark)) {
                        revealedMarkRanges += mark
                    } else {
                        candidateReplacements += LiveMarkdownReplacement(mark.from, mark.to, "")
                    }
                }
            }
            is LiveMarkdownSpan.ListMarker -> {
                val mark = span.mark
                if (!mark.isEmpty && mark.from >= 0 && mark.to <= source.length && !overlapsComposing(mark)) {
                    val rendered = if (span.ordered) "${span.number}. " else "• "
                    candidateReplacements += LiveMarkdownReplacement(mark.from, mark.to, rendered)
                    listMarkerRanges += mark
                }
            }
            is LiveMarkdownSpan.CodeBlock -> {
                for (fence in span.fences) {
                    if (!fence.isEmpty && fence.from >= 0 && fence.to <= source.length) {
                        revealedMarkRanges += fence
                    }
                }
            }
        }
    }

    val drawableMentionUnits: List<Pair<ComposerMentionPlace, ComposerMentionUnit>> =
        if (!mentionUnits.isNullOrEmpty()) {
            composerDrawableMentionOccurrences(
                source = source,
                mentionUnits = mentionUnits,
                allHandles = allMentionHandles,
                selection = selection,
                composingRange = composingRange,
                activeTypedHandleStart = activeTypedMentionStart,
            )
        } else {
            emptyList()
        }
    for ((place, unit) in drawableMentionUnits) {
        candidateReplacements += LiveMarkdownReplacement(place.from, place.to, unit.renderedText)
    }

    // Deduplicate and sort replacements strictly disjoint so offset mapping is bijective and safe.
    candidateReplacements.sortWith(compareBy<LiveMarkdownReplacement> { it.from }.thenBy { it.to })
    val replacements = mutableListOf<LiveMarkdownReplacement>()
    var prevEnd = -1
    for (r in candidateReplacements) {
        if (r.from < 0 || r.to > source.length || r.from >= r.to) continue
        if (r.from < prevEnd) continue
        replacements += r
        prevEnd = r.to
    }

    val outputLength =
        (source.length + replacements.sumOf { it.replacement.length - (it.to - it.from) }).coerceAtLeast(0)

    fun mapOffset(sourcePos: Int, isEnd: Boolean): Int {
        val pos = sourcePos.coerceIn(0, source.length)
        var delta = 0
        for (r in replacements) {
            if (pos < r.from) break
            if (pos == r.from) {
                // Start at a replaced boundary lands at the start of the replacement; end stays before it.
                return (pos + delta).coerceIn(0, outputLength)
            }
            if (pos >= r.to) {
                delta += r.replacement.length - (r.to - r.from)
            } else {
                // Strictly inside a replaced range.
                val mapped = r.from + delta + if (isEnd) r.replacement.length else 0
                return mapped.coerceIn(0, outputLength)
            }
        }
        return (pos + delta).coerceIn(0, outputLength)
    }

    val spanStyles = mutableListOf<LiveMarkdownStyledSpan>()
    fun addSpan(from: Int, to: Int, style: SpanStyle) {
        val start = mapOffset(from, isEnd = false)
        val end = mapOffset(to, isEnd = true)
        if (start in 0 until end && end <= outputLength) {
            spanStyles += LiveMarkdownStyledSpan(start, end, style)
        }
    }

    for (span in spans) {
        when (span) {
            is LiveMarkdownSpan.Inline -> {
                val style =
                    when (span.style) {
                        LiveMarkdownInlineStyle.Strong -> SpanStyle(fontWeight = FontWeight.Bold)
                        LiveMarkdownInlineStyle.Emphasis -> SpanStyle(fontStyle = FontStyle.Italic)
                        LiveMarkdownInlineStyle.Delete -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                        LiveMarkdownInlineStyle.InlineCode ->
                            SpanStyle(
                                fontFamily = theme.monoFontFamily,
                                fontSize = theme.codeFontSize,
                                background = theme.inlineCodeBackground,
                            )
                        LiveMarkdownInlineStyle.Link ->
                            SpanStyle(
                                color = theme.linkColor,
                                textDecoration = TextDecoration.Underline,
                            )
                    }
                addSpan(span.from, span.to, style)
            }
            is LiveMarkdownSpan.Heading -> {
                addSpan(
                    span.from,
                    span.to,
                    SpanStyle(
                        fontWeight = FontWeight.Bold,
                        fontSize = theme.headingFontSize(span.depth),
                    ),
                )
            }
            is LiveMarkdownSpan.QuoteLine -> {
                addSpan(span.from, span.to, SpanStyle(color = theme.quoteTextColor))
            }
            is LiveMarkdownSpan.ListMarker -> Unit
            is LiveMarkdownSpan.CodeBlock -> {
                addSpan(
                    span.from,
                    span.to,
                    SpanStyle(
                        fontFamily = theme.monoFontFamily,
                        fontSize = theme.codeFontSize,
                        background = theme.codeBlockBackground,
                    ),
                )
            }
        }
    }

    // List markers get muted ink on their rendered `"• "` / `"1. "` range.
    val listMarkerStyle = SpanStyle(color = theme.listMarkerColor)
    for (mark in listMarkerRanges) {
        addSpan(mark.from, mark.to, listMarkerStyle)
    }

    // Revealed syntax marks and code fences get dimmed ink.
    val syntaxStyle = SpanStyle(color = theme.syntaxDimColor)
    for (mark in revealedMarkRanges) {
        addSpan(mark.from, mark.to, syntaxStyle)
    }

    // Picked mentions: when mention_nicknames_v0 units are active, record their output ranges for
    // rounded-sticker pill background drawing (`composerMentionPillBackground`) and apply bold
    // nickname + optional monospace namesake handle spans without square `SpanStyle.background`.
    val mentionUnitRanges = ArrayList<TextRange>(drawableMentionUnits.size)
    if (drawableMentionUnits.isNotEmpty()) {
        val chipStyle =
            SpanStyle(
                fontWeight = FontWeight.Bold,
                color = theme.mentionColor,
            )
        val handleStyle =
            SpanStyle(
                fontFamily = theme.monoFontFamily,
                fontSize = theme.mentionHandleFontSize,
                fontWeight = FontWeight.Normal,
                color = theme.mentionColor.copy(alpha = MentionNamesakeHandleAlpha),
            )
        for ((place, unit) in drawableMentionUnits) {
            val start = mapOffset(place.from, isEnd = false)
            val end = mapOffset(place.to, isEnd = true).coerceIn(start, outputLength)
            if (start < end) {
                mentionUnitRanges += TextRange(start, end)
                spanStyles += LiveMarkdownStyledSpan(start, end, chipStyle)
                if (!unit.handle.isNullOrBlank()) {
                    val handleStart = (start + unit.label.length).coerceIn(start, end)
                    if (handleStart < end) {
                        spanStyles += LiveMarkdownStyledSpan(handleStart, end, handleStyle)
                    }
                }
            }
        }
    } else {
        val mentionStyle = SpanStyle(fontWeight = FontWeight.Bold, color = theme.mentionColor)
        for (range in mentionRanges) {
            addSpan(range.from, range.to, mentionStyle)
        }
    }

    // Disjoint per-line ParagraphStyles for quote indentation (Compose forbids overlapping ParagraphStyles).
    val paragraphStyles = mutableListOf<LiveMarkdownParagraphSpan>()
    if (quoteLineStarts.isNotEmpty()) {
        val quoteIndent = ParagraphStyle(textIndent = TextIndent(firstLine = 10.sp, restLine = 10.sp))
        var prevParaEnd = -1
        for (lineStart in quoteLineStarts.sorted()) {
            val lineEnd = liveMarkdownLineEnd(source, lineStart)
            val mappedStart = mapOffset(lineStart, isEnd = false)
            val mappedEnd = mapOffset(lineEnd, isEnd = true)
            if (mappedStart in 0 until mappedEnd && mappedEnd <= outputLength && mappedStart >= prevParaEnd) {
                paragraphStyles += LiveMarkdownParagraphSpan(mappedStart, mappedEnd, quoteIndent)
                prevParaEnd = mappedEnd
            }
        }
    }

    return LiveMarkdownRenderPlan(
        replacements = replacements,
        spanStyles = spanStyles,
        paragraphStyles = paragraphStyles,
        outputLength = outputLength,
        mentionUnitRanges = mentionUnitRanges,
    )
}

/**
 * Stable, stateful live Markdown controller that owns one [OutputTransformation] instance so
 * toggling focus, moving the caret, or ending IME composition updates visual decorations in place
 * without ever recreating `TextFieldState` or interrupting native input sessions.
 */
@Stable
internal class ThreadComposerLiveMarkdownController(
    initialTheme: LiveMarkdownEditorTheme,
    private val composingRangeProvider: (() -> TextRange?)? = null,
    private val currentRawTextProvider: (() -> String)? = null,
    private val currentRawSelectionProvider: (() -> TextRange)? = null,
) {
    var focused: Boolean by mutableStateOf(false)
    var composingRange: TextRange? by mutableStateOf(null)
    var mentionNames: List<String> by mutableStateOf(emptyList())
    var mentionUnits: Map<String, ComposerMentionUnit>? by mutableStateOf(null)
    private var optimisticUnits: Map<String, ComposerMentionUnit> by mutableStateOf(emptyMap())
    private var optimisticExpectedText: Map<String, String> = emptyMap()
    var allMentionHandles: Set<String> by mutableStateOf(emptySet())
    var activeTypedMentionStart: Int? by mutableStateOf(null)
    var theme: LiveMarkdownEditorTheme by mutableStateOf(initialTheme)
    var rawCopyTracker: ComposerRawCopySelectionTracker? = null

    @Volatile
    private var lastRenderedMentions: ComposerRenderedMentionSnapshot = ComposerRenderedMentionSnapshot.Empty

    @Volatile
    internal var lastAppliedTransformState: ComposerAppliedTransformState? = null
        private set

    internal val renderedMentionRanges: List<TextRange>
        get() = lastRenderedMentions.ranges

    internal fun addOptimisticMentionUnit(
        unit: ComposerMentionUnit,
        expectedText: String? = null,
    ) {
        if (mentionUnits?.get(unit.name) == unit && optimisticUnits[unit.name] == null) return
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
        units: Map<String, ComposerMentionUnit>?,
        sourceText: String? = null,
        handlesForPlaces: Set<String> = allMentionHandles,
        authoritativeSeedText: String? = null,
    ) {
        if (mentionUnits != units) {
            mentionUnits = units
        }
        if (optimisticUnits.isNotEmpty()) {
            if (units == null) {
                clearOptimisticMentionUnits()
                return
            }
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
        authoritative: Map<String, ComposerMentionUnit>? = mentionUnits,
    ): Map<String, ComposerMentionUnit>? {
        if (authoritative == null) return null
        val optimistic = optimisticUnits
        return when {
            optimistic.isEmpty() -> authoritative
            authoritative.isEmpty() -> optimistic
            else -> authoritative + optimistic
        }
    }

    internal fun computeVisualSelection(
        source: String,
        selection: TextRange,
        isFocused: Boolean,
        mentionNames: List<String>,
        mentionUnits: Map<String, ComposerMentionUnit>?,
        allHandles: Set<String>,
        activeComposing: TextRange?,
        activeTypedStart: Int?,
        editorTheme: LiveMarkdownEditorTheme,
    ): TextRange {
        if (source.isEmpty()) return TextRange.Zero
        val spans =
            when {
                source == cachedSource -> cachedSpans
                activeComposing != null -> {
                    val cutoff = activeComposing.min.coerceIn(0, source.length)
                    cachedSpans.filter { it.to <= cutoff }
                }
                else -> threadComposerLiveMarkdownSpans(source)
            }
        val mentionRanges =
            if (activeComposing != null || mentionUnits != null) {
                emptyList()
            } else {
                composerStructuredMentionRanges(source, mentionNames)
            }
        val plan =
            buildLiveMarkdownRenderPlan(
                source = source,
                spans = spans,
                selection = selection,
                focused = isFocused,
                mentionRanges = mentionRanges,
                composingRange = activeComposing,
                theme = editorTheme,
                mentionUnits = mentionUnits,
                allMentionHandles = allHandles,
                activeTypedMentionStart = activeTypedStart,
            )
        return computeComposerVisualSelectionFromReplacements(
            rawSource = source,
            rawSelection = selection,
            replacements =
                plan.replacements.map { r ->
                    ComposerCopyReplacement(r.from, r.to, r.replacement)
                },
        )
    }

    internal fun activeComposingRange(): TextRange? =
        (if (composingRangeProvider != null) composingRangeProvider.invoke() else composingRange)
            ?.takeIf { !it.collapsed }

    internal fun readRenderedMentionSnapshot(): ComposerRenderedMentionSnapshot {
        // Subscribe the draw phase to controller state so mention-unit toggles invalidate draw
        // even when transformed text/layout stays unchanged.
        val units = effectiveMentionUnits()
        if (units.isNullOrEmpty()) return ComposerRenderedMentionSnapshot.Empty
        @Suppress("UNUSED_VARIABLE")
        val isFocused = focused
        @Suppress("UNUSED_VARIABLE")
        val activeComposing = activeComposingRange()
        @Suppress("UNUSED_VARIABLE")
        val activeTyped = activeTypedMentionStart
        return lastRenderedMentions
    }

    private var cachedSource: String? = null
    private var cachedSpans: List<LiveMarkdownSpan> = emptyList()

    val outputTransformation: OutputTransformation = OutputTransformation {
        applyToBuffer(this)
    }

    internal fun spansForTransformation(source: String, activeComposing: TextRange?): List<LiveMarkdownSpan> {
        if (activeComposing != null) {
            // Tenny condition 1 (IME freeze): never re-parse while an input method is composing.
            // Keep pre-composition spans that lie strictly ahead of the composing span so earlier
            // paragraphs stay stable and the composing region is completely untouched.
            if (cachedSource == source) return cachedSpans
            val cutoff = activeComposing.min.coerceIn(0, source.length)
            return cachedSpans.filter { it.to <= cutoff }
        }
        if (cachedSource == source) return cachedSpans
        val parsed = threadComposerLiveMarkdownSpans(source)
        cachedSource = source
        cachedSpans = parsed
        return parsed
    }

    internal fun applyToBuffer(buffer: TextFieldBuffer) {
        val currentFocused = focused
        val activeComposing = activeComposingRange()
        val currentMentions = mentionNames
        val currentUnits = effectiveMentionUnits()
        val currentAllHandles = allMentionHandles
        val currentTypedStart = activeTypedMentionStart
        val currentTheme = theme

        val source = buffer.asCharSequence().toString()
        val isCurrentFieldValue =
            currentRawTextProvider == null ||
                (source == currentRawTextProvider.invoke() &&
                    (currentRawSelectionProvider == null || buffer.originalSelection == currentRawSelectionProvider.invoke()))
        if (source.isEmpty()) {
            if (isCurrentFieldValue) {
                lastRenderedMentions = ComposerRenderedMentionSnapshot.Empty
                lastAppliedTransformState =
                    ComposerAppliedTransformState(source, buffer.originalSelection, buffer.originalSelection)
                if (currentUnits != null) {
                    rawCopyTracker?.onOutputTransform(
                        rawSource = source,
                        rawSelection = buffer.originalSelection,
                        replacements = emptyList(),
                    )
                } else {
                    rawCopyTracker?.clear()
                }
            }
            return
        }

        val spans = spansForTransformation(source, activeComposing)
        val mentionRanges =
            if (activeComposing != null || currentUnits != null) {
                emptyList()
            } else {
                composerStructuredMentionRanges(source, currentMentions)
            }

        val plan =
            buildLiveMarkdownRenderPlan(
                source = source,
                spans = spans,
                selection = buffer.originalSelection,
                focused = currentFocused,
                mentionRanges = mentionRanges,
                composingRange = activeComposing,
                theme = currentTheme,
                mentionUnits = currentUnits,
                allMentionHandles = currentAllHandles,
                activeTypedMentionStart = currentTypedStart,
            )

        val copyReplacements =
            plan.replacements.map { r ->
                ComposerCopyReplacement(r.from, r.to, r.replacement)
            }
        if (isCurrentFieldValue) {
            lastAppliedTransformState =
                ComposerAppliedTransformState(
                    rawText = source,
                    rawSelection = buffer.originalSelection,
                    visualSelection =
                        computeComposerVisualSelectionFromReplacements(
                            rawSource = source,
                            rawSelection = buffer.originalSelection,
                            replacements = copyReplacements,
                        ),
                )
            if (currentUnits != null) {
                rawCopyTracker?.onOutputTransform(
                    rawSource = source,
                    rawSelection = buffer.originalSelection,
                    replacements = copyReplacements,
                )
            } else {
                rawCopyTracker?.clear()
            }
        }

        // Apply text replacements right-to-left so earlier indices stay valid.
        for (i in plan.replacements.lastIndex downTo 0) {
            val r = plan.replacements[i]
            if (r.from in 0 until r.to && r.to <= buffer.length) {
                buffer.replace(r.from, r.to, r.replacement)
            }
        }
        // Apply styles strictly after all text replacements (TextFieldBuffer.addStyle contract).
        val finalLength = buffer.length
        if (isCurrentFieldValue) {
            lastRenderedMentions =
                if (plan.mentionUnitRanges.isEmpty()) {
                    ComposerRenderedMentionSnapshot.Empty
                } else {
                    ComposerRenderedMentionSnapshot(
                        renderedText = buffer.asCharSequence().toString(),
                        ranges = plan.mentionUnitRanges,
                    )
                }
        }
        for (span in plan.spanStyles) {
            if (span.start in 0 until span.end && span.end <= finalLength) {
                buffer.addStyle(span.style, span.start, span.end)
            }
        }
        for (para in plan.paragraphStyles) {
            if (para.start in 0 until para.end && para.end <= finalLength) {
                buffer.addStyle(para.style, para.start, para.end)
            }
        }
    }
}

/** One keyboard edit made by live Markdown list / atomic-mention handlers. */
internal data class ThreadComposerLiveMarkdownKeyEdit(
    val replaceStart: Int,
    val replaceEnd: Int,
    val insert: String,
    val nextCaret: Int,
)

private val LIVE_MARKDOWN_LIST_LINE_REGEX = Regex("^([ \\t]*)([*+-]|(\\d{1,9})([.)]))([ \\t]+)(.*)$")

/**
 * Enter in a list item (Kirby, `liveMarkdownEditor.ts` `continueList`):
 * - Non-empty item: inserts a new item of the same list (incremented number for ordered lists).
 * - Empty item: clears the list line back to a plain paragraph.
 * Verified against [threadComposerLiveMarkdownSpans] so `- ` inside a code fence is ignored.
 */
internal fun threadComposerLiveMarkdownContinueList(
    source: String,
    selection: TextRange,
    spans: List<LiveMarkdownSpan> = threadComposerLiveMarkdownSpans(source),
): ThreadComposerLiveMarkdownKeyEdit? {
    if (!selection.collapsed) return null
    val caret = selection.start.coerceIn(0, source.length)
    val lineStart = liveMarkdownLineStart(source, caret)
    val lineEnd = liveMarkdownLineEnd(source, caret)
    val line = source.substring(lineStart, lineEnd)
    val match = LIVE_MARKDOWN_LIST_LINE_REGEX.matchEntire(line) ?: return null
    val indent = match.groupValues[1]
    val bullet = match.groupValues[2]
    val numberStr = match.groupValues[3]
    val delimiter = match.groupValues[4]
    val rest = match.groupValues[6]
    val markerStart = lineStart + indent.length
    if (spans.none { it is LiveMarkdownSpan.ListMarker && it.mark.from == markerStart }) return null
    val markerEnd = lineEnd - rest.length
    if (caret < markerEnd) return null
    if (rest.trim().isEmpty()) {
        return ThreadComposerLiveMarkdownKeyEdit(
            replaceStart = lineStart,
            replaceEnd = lineEnd,
            insert = "",
            nextCaret = lineStart,
        )
    }
    val nextMarker =
        if (numberStr.isNotEmpty()) {
            val nextNum = (numberStr.toLongOrNull() ?: 1L) + 1L
            "$nextNum$delimiter"
        } else {
            bullet
        }
    val insertion = "\n$indent$nextMarker "
    return ThreadComposerLiveMarkdownKeyEdit(
        replaceStart = caret,
        replaceEnd = caret,
        insert = insertion,
        nextCaret = caret + insertion.length,
    )
}

/**
 * Backspace immediately after a list item's marker (Kirby, `liveMarkdownEditor.ts` `exitListAtStart`):
 * removes the marker and turns the line back into a plain paragraph.
 */
internal fun threadComposerLiveMarkdownExitListOnBackspace(
    source: String,
    selection: TextRange,
    spans: List<LiveMarkdownSpan> = threadComposerLiveMarkdownSpans(source),
): ThreadComposerLiveMarkdownKeyEdit? {
    if (!selection.collapsed) return null
    val caret = selection.start.coerceIn(0, source.length)
    val lineStart = liveMarkdownLineStart(source, caret)
    val lineEnd = liveMarkdownLineEnd(source, caret)
    val line = source.substring(lineStart, lineEnd)
    val match = LIVE_MARKDOWN_LIST_LINE_REGEX.matchEntire(line) ?: return null
    val indent = match.groupValues[1]
    val rest = match.groupValues[6]
    val markerStart = lineStart + indent.length
    val markerEnd = lineEnd - rest.length
    if (caret != markerEnd) return null
    if (spans.none { it is LiveMarkdownSpan.ListMarker && it.mark.from == markerStart }) return null
    return ThreadComposerLiveMarkdownKeyEdit(
        replaceStart = markerStart,
        replaceEnd = markerEnd,
        insert = "",
        nextCaret = markerStart,
    )
}

/**
 * Backspace immediately after a picked structured mention `@handle` deletes the entire mention
 * atomically (Kirby, `liveMarkdownEditor.ts` atomic mention ranges).
 */
internal fun threadComposerLiveMarkdownDeleteMentionOnBackspace(
    source: String,
    selection: TextRange,
    mentionNames: Collection<String>,
): ThreadComposerLiveMarkdownKeyEdit? {
    if (!selection.collapsed || mentionNames.isEmpty()) return null
    val caret = selection.start.coerceIn(0, source.length)
    val match =
        composerStructuredMentionRanges(source, mentionNames)
            .firstOrNull { it.to == caret && it.from < it.to }
            ?: return null
    return ThreadComposerLiveMarkdownKeyEdit(
        replaceStart = match.from,
        replaceEnd = match.to,
        insert = "",
        nextCaret = match.from,
    )
}

/**
 * Wires Kirby's live-Markdown list continuation (Enter) and list/mention Backspace edits onto the
 * expanded composer. Runs only when [active], no IME composition is open, no modifier key is held,
 * and the suggestion popover is closed.
 */
internal fun Modifier.threadComposerLiveMarkdownKeys(
    active: Boolean,
    fieldState: TextFieldState,
    suggestionsOpen: Boolean,
    mentionNames: () -> List<String>,
): Modifier =
    if (!active) {
        this
    } else {
        onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            if (suggestionsOpen || fieldState.composition != null) return@onPreviewKeyEvent false
            if (event.isAltPressed || event.isCtrlPressed || event.isMetaPressed || event.isShiftPressed) {
                return@onPreviewKeyEvent false
            }
            val source = fieldState.text.toString()
            val sel = fieldState.selection
            val edit =
                when (event.key) {
                    Key.Enter, Key.NumPadEnter -> threadComposerLiveMarkdownContinueList(source, sel)
                    Key.Backspace ->
                        threadComposerLiveMarkdownExitListOnBackspace(source, sel)
                            ?: threadComposerLiveMarkdownDeleteMentionOnBackspace(source, sel, mentionNames())
                    else -> null
                } ?: return@onPreviewKeyEvent false
            fieldState.edit {
                replace(edit.replaceStart, edit.replaceEnd, edit.insert)
                selection = TextRange(edit.nextCaret.coerceIn(0, length))
            }
            true
        }
    }
