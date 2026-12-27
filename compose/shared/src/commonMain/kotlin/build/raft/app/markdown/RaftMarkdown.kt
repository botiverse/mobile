package build.raft.app.markdown

import androidx.compose.runtime.Immutable
import build.raft.app.settings.homeSearchHighlightRanges

import build.raft.designsystem.text.LocalRaftTextAutospace
import build.raft.designsystem.text.RaftTextAutospace
import build.raft.designsystem.text.prewarm
import build.raft.designsystem.text.raftAutospaceBaseEm
import build.raft.designsystem.text.raftAutospacedOrNull
import build.raft.designsystem.text.withRaftAutospace
import build.raft.app.links.ParsedRaftPermalink
import build.raft.app.links.planRaftBlockCards
import build.raft.app.links.toParsedRaftPermalink
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownFitWidth
import build.raft.designsystem.gesture.raftKeepsHorizontalDrags
import build.raft.designsystem.gesture.rememberRaftBackSwipeScroll
import build.raft.app.resources.*
import build.raft.app.components.RaftIconSpinner
import build.raft.app.RaftTextSize
import build.raft.app.RaftColor
import build.raft.app.raftLogWarn
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftAppRadius
import build.raft.app.RaftAppThemeState
import com.tencent.kuiklybase.markdown.compose.elements.material.MarkdownBasicText
import build.raft.app.raftArgbHex
import build.raft.app.raftMultiWeightFontFamily
import build.raft.app.raftPlatformIsAndroid
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.runtime.Stable
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Constraints
import build.raft.app.thread.LocalRaftCodeBlockCollapseHost
import build.raft.app.thread.LocalThreadMessageRowStrings
import build.raft.app.thread.RaftCodeBlockCollapseHost
import build.raft.app.thread.RaftLongMessageBodyLayoutState
import build.raft.app.thread.RaftLongMessageCollapseFadeDp
import build.raft.app.thread.RaftLongMessageCollapseMinHiddenDp
import build.raft.app.thread.RaftLongMessageCollapseShortFadeDp
import build.raft.app.thread.RaftLongMessageCollapseShortFadeMinHeightDp
import build.raft.app.thread.RaftLongMessageCollapseToggleRowDp
import build.raft.app.thread.raftCodeBlockCollapseKey
import build.raft.app.thread.raftCodeBlockSourceLineCount
import build.raft.app.thread.raftCodeBlockStickyTargetKey
import build.raft.app.thread.raftLongMessageFadeHeightPx
import build.raft.app.thread.threadMessageInlineControl
import build.raft.designsystem.components.RaftTextLink
import androidx.compose.foundation.shape.RoundedCornerShape
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.TaskStatus
import build.raft.app.RaftAppSpacing
import build.raft.app.MentionNamesakeHandleAlpha
import build.raft.app.MentionNamesakeHandleFontScale
import build.raft.app.members.LocalRaftExternalMentionPinRegistry
import build.raft.app.members.RaftExternalMentionPinRegistry
import build.raft.app.members.RaftMarkdownExternalMentionAnnotationTag
import build.raft.app.members.RaftMarkdownMentionAnnotationTag
import build.raft.app.members.RaftMarkdownMentionPreviewCardHost
import build.raft.app.members.encodeRaftExternalMentionAnnotation
import build.raft.app.members.rememberRaftMarkdownMentionPreviewCards
import com.tencent.kuiklybase.markdown.utils.EntityConverter
import build.raft.app.RaftType
import build.raft.app.withRaftUserContentLocale
import build.raft.app.ReplyCacheProvenance
import build.raft.app.data.THREAD_MARKDOWN_SINGLE_PARAGRAPH_LIGHT_FEATURE_FLAG_KEY
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.components.RaftCheckMarker
import build.raft.app.components.RaftCheckMarkerTone
import build.raft.app.raftFontFamilyForWeight
import build.raft.app.raftSpanStyleForWeight
import build.raft.app.raftMonoFamilyForWeight
import build.raft.app.withResolvedRaftFontFamily
import build.raft.app.withRaftFontWeight
import kotlin.concurrent.Volatile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import build.raft.app.base.Utils
import build.raft.designsystem.tokens.RaftOpacity
import build.raft.designsystem.tokens.RaftUiComponentTokens
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Text as KuiklyText
import androidx.compose.ui.Alignment
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onSizeChanged
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.designsystem.theme.RaftTheme
import build.raft.app.compat.pager.Pager
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.lerp
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.raftPointerHoverPosition
import build.raft.designsystem.text.forCjkLineBox
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.tencent.kuiklybase.markdown.annotator.LocalUriHandler
import com.tencent.kuiklybase.markdown.annotator.UriHandler
import com.tencent.kuiklybase.markdown.compose.Markdown
import com.tencent.kuiklybase.markdown.compose.LocalImageLinkHandler
import com.tencent.kuiklybase.markdown.compose.LocalImageTransformer
import com.tencent.kuiklybase.markdown.compose.LocalMarkdownAnimations
import com.tencent.kuiklybase.markdown.compose.LocalMarkdownAnnotator
import com.tencent.kuiklybase.markdown.compose.LocalMarkdownColors
import com.tencent.kuiklybase.markdown.compose.LocalMarkdownExtendedSpans
import com.tencent.kuiklybase.markdown.compose.LocalMarkdownTypography
import com.tencent.kuiklybase.markdown.compose.LocalReferenceLinkHandler
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownRenderTiming
import com.tencent.kuiklybase.markdown.compose.LocalTextProvider
import com.tencent.kuiklybase.markdown.compose.RaftMarkdownVendorTraceThresholdUs
import com.tencent.kuiklybase.markdown.compose.raftMarkdownLogSubTrace
import com.tencent.kuiklybase.markdown.compose.raftMarkdownMonotonicNanosSince
import com.tencent.kuiklybase.markdown.compose.raftMarkdownRenderTimingOrNull
import com.tencent.kuiklybase.markdown.compose.components.markdownComponents
import com.tencent.kuiklybase.markdown.model.DefaultMarkdownAnimation
import com.tencent.kuiklybase.markdown.model.DefaultMarkdownColors
import com.tencent.kuiklybase.markdown.model.DefaultMarkdownExtendedSpans
import com.tencent.kuiklybase.markdown.model.DefaultMarkdownTypography
import com.tencent.kuiklybase.markdown.model.ImageLinkHandlerImpl
import com.tencent.kuiklybase.markdown.model.MarkdownAnnotator
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownAnnotationRevision
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownTableCellPadding
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownTableClosedGrid
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownParagraphFillWidth
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownAfterListParagraph
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownBlockMargins
import com.tencent.kuiklybase.markdown.compose.RaftMarkdownBlockMargin
import com.tencent.kuiklybase.markdown.compose.LocalRaftMarkdownRowRenderCostSink
import com.tencent.kuiklybase.markdown.compose.RaftMarkdownNodeTrace
import com.tencent.kuiklybase.markdown.compose.RaftMarkdownNodeTraceSink
import com.tencent.kuiklybase.markdown.compose.RaftMarkdownSubTrace
import com.tencent.kuiklybase.markdown.model.MarkdownParserContent
import com.tencent.kuiklybase.markdown.model.NoOpImageTransformerImpl
import com.tencent.kuiklybase.markdown.model.RaftMarkdownTokenTypes
import com.tencent.kuiklybase.markdown.model.ReferenceLinkHandlerImpl
import com.tencent.kuiklybase.markdown.model.TextProvider
import com.tencent.kuiklybase.markdown.model.markdownAnnotator
import com.tencent.kuiklybase.markdown.model.markdownAnnotatorConfig
import com.tencent.kuiklybase.markdown.model.parseMarkdownInlineSyntax
import com.tencent.kuiklybase.markdown.model.parseMarkdownTopLevelNodes
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownCode
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownCodeBlock
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownCodeFence
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownHeader
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownTable
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownParagraph
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownBlockQuote
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownListIndentEm
import com.tencent.kuiklybase.markdown.compose.elements.MarkdownListItems
import com.tencent.kuiklybase.markdown.compose.elements.listDepth
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.widthIn
import org.intellij.markdown.ast.findChildOfType
import com.tencent.kuiklybase.markdown.compose.components.MarkdownComponentModel
import com.tencent.kuiklybase.markdown.model.MarkdownDimens
import com.tencent.kuiklybase.markdown.model.markdownPadding
import com.tencent.kuiklybase.markdown.model.prepareMarkdownContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import org.intellij.markdown.MarkdownElementTypes
import com.tencent.kuiklybase.markdown.model.RaftGFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.IElementType
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import kotlin.time.TimeSource

data class ThreadMarkdownTag(
    val label: String,
    val kind: ThreadMarkdownTagKind,
    val channelName: String? = null,
    val threadShortId: String? = null,
    val directMessagePeerName: String? = null,
    /**
     * `lounge:@agent…` (slock #16279): the agent whose Lounge the ref names, as written. Set on
     * [ThreadMarkdownTagKind.Lounge] / [ThreadMarkdownTagKind.LoungeThread], and on a task or message
     * in a Lounge.
     */
    val loungeAgentName: String? = null,
    /**
     * Slack-bridge external mention span projection id (slock #17299): set on
     * [ThreadMarkdownTagKind.ExternalMention] chips.
     */
    val externalProjectionId: String? = null
)

internal typealias RaftMessagePermalinkLabelResolver =
    (ParsedRaftPermalink) -> String?

internal val LocalRaftMessagePermalinkLabelResolver =
    compositionLocalOf<RaftMessagePermalinkLabelResolver> { { null } }

/**
 * The permalink of this message whose quoted message could not be read (web `unavailableQuotedPermalinkUrl`):
 * its chip says "Unavailable linked message" and opens nothing, and the message shows no quote card.
 */
internal val LocalRaftUnavailableQuotedPermalink = compositionLocalOf<ParsedRaftPermalink?> { null }

/**
 * Search in this thread's words in this body (web `threadSearchHighlightQuery`, the open match
 * only): every case-insensitive hit is marked with the DS search hit (`sticker-ink` on `you`,
 * web `MessageTextMark`). Null: no marks. Code blocks draw their own text and stay unmarked, as
 * on the web.
 */
internal val LocalRaftMarkdownFindQuery = compositionLocalOf<String?> { null }

/**
 * Opened-message search highlight (web `searchHitQuery` + `searchHitMatched`, botiverse/slock#20169):
 * marks whitespace-separated [searchQuery] tokens and server-returned [matchedTerms] (or a single
 * [literalQuery] for in-thread find) case-insensitively with the DS search hit style.
 */
@Immutable
internal data class RaftMarkdownHighlightSpec(
    val literalQuery: String? = null,
    val searchQuery: String? = null,
    val matchedTerms: List<String> = emptyList(),
)

internal val LocalRaftMarkdownHighlightSpec = compositionLocalOf<RaftMarkdownHighlightSpec?> { null }

/** [query]'s hits in this text marked ([LocalRaftMarkdownFindQuery]); the text as is without one. */
internal fun AnnotatedString.withRaftMarkdownFindMarks(query: String?): AnnotatedString =
    withRaftMarkdownHighlightMarks(findQuery = query, highlightSpec = null)

/** Hits from [findQuery] (literal in-thread find) or [highlightSpec] (global search query + `matched`) marked. */
internal fun AnnotatedString.withRaftMarkdownHighlightMarks(
    findQuery: String?,
    highlightSpec: RaftMarkdownHighlightSpec?,
): AnnotatedString {
    val ranges = raftMarkdownHighlightRanges(text, findQuery, highlightSpec)
    if (ranges.isEmpty()) return this
    val mark = SpanStyle(color = RaftColor.StickerInk, background = RaftColor.You)
    return AnnotatedString.Builder(this)
        .apply { ranges.forEach { range -> addStyle(mark, range.first, range.last + 1) } }
        .toAnnotatedString()
}

/** Combined highlight ranges for a message body: literal in-thread find takes precedence over global search hit marks. */
internal fun raftMarkdownHighlightRanges(
    text: String,
    findQuery: String?,
    highlightSpec: RaftMarkdownHighlightSpec?,
): List<IntRange> {
    if (!findQuery.isNullOrBlank()) return raftMarkdownFindRanges(text, findQuery)
    val spec = highlightSpec ?: return emptyList()
    if (!spec.literalQuery.isNullOrBlank()) return raftMarkdownFindRanges(text, spec.literalQuery)
    if (spec.searchQuery.isNullOrBlank() && spec.matchedTerms.isEmpty()) return emptyList()
    return homeSearchHighlightRanges(text, spec.searchQuery.orEmpty(), matchedTerms = spec.matchedTerms)
}

/** The hits of [query] (trimmed, any case) in [text], left to right, never overlapping. */
internal fun raftMarkdownFindRanges(text: String, query: String?): List<IntRange> {
    val needle = query?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    val ranges = mutableListOf<IntRange>()
    var from = 0
    while (from <= text.length - needle.length) {
        val at = text.indexOf(needle, from, ignoreCase = true)
        if (at < 0) break
        ranges += at until at + needle.length
        from = at + needle.length
    }
    return ranges
}

/** Same message: the web compares the links' identity, not their spelling. */
private fun ParsedRaftPermalink.sameMessageAs(other: ParsedRaftPermalink): Boolean =
    serverSlug == other.serverSlug &&
        routeKind == other.routeKind &&
        channelId == other.channelId &&
        threadParentMessageId == other.threadParentMessageId &&
        messageId == other.messageId

internal data class RaftMarkdownRenderConfig(
    val renderMessagePermalinksAsTag: Boolean = false,
    // #367 light path (diagnostic override, default OFF): single-paragraph
    // text-only bodies may skip the MarkdownSuccess scaffold — see
    // raftMarkdownSingleParagraphLightNodeOrNull.
    val singleParagraphLightPath: Boolean = false,
)

internal val LocalRaftMarkdownRenderConfig =
    compositionLocalOf { RaftMarkdownRenderConfig() }

enum class ThreadMarkdownTagKind {
    ChannelThread,
    DirectMessageThread,
    DirectMessage,
    Channel,
    Task,
    Message,
    UserMention,
    /** Slack-bridged external member picked in Slack (`externalMentionSpans`, slock #17299). */
    ExternalMention,
    /** `lounge:@agent`: the agent's Lounge. */
    Lounge,
    /** `lounge:@agent:<short id>`: a thread in the agent's Lounge. */
    LoungeThread
}

data class ThreadInlineTagMatch(
    val id: String,
    val tag: ThreadMarkdownTag,
    val range: IntRange
)

data class ThreadInlineCodeMatch(
    val id: String,
    val code: String,
    val range: IntRange
)

internal enum class MarkdownInlineTokenKind {
    ChannelThread,
    DirectMessageThread,
    DirectMessage,
    Channel,
    Task,
    Message,
    UserMention,
    ExternalMention,
    Lounge,
    LoungeThread
}

internal data class MarkdownInlineToken(
    val id: String,
    val kind: MarkdownInlineTokenKind,
    val range: IntRange,
    val label: String,
    // Presentation-only. Click identity remains the source tag below.
    val resolvedLabel: String? = null,
    val tag: ThreadMarkdownTag? = null,
    val highlighted: Boolean = false
)

internal data class MarkdownInlineTokenPlan(
    val content: String,
    val tokens: List<MarkdownInlineToken>,
    private val inlineCodeMatches: List<ThreadInlineCodeMatch> = emptyList()
) {
    private val tagTokensByStart: List<MarkdownInlineToken> =
        tokens.filter { it.tag != null }.sortedBy { it.range.first }

    val signature: String =
        tokens.joinToString(separator = "|") { token ->
            "${token.id}:${token.kind}:${token.range.first}-${token.range.last}:" +
                "${token.label}:${token.resolvedLabel.orEmpty()}:${token.highlighted}"
        }

    fun tagTokens(): List<MarkdownInlineToken> =
        tagTokensByStart

    fun tagTokensInRange(start: Int, endExclusive: Int): List<MarkdownInlineToken> {
        if (tagTokensByStart.isEmpty()) return emptyList()
        var low = 0
        var high = tagTokensByStart.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (tagTokensByStart[mid].range.first < start) {
                low = mid + 1
            } else {
                high = mid
            }
        }

        var index = low
        var result: MutableList<MarkdownInlineToken>? = null
        while (index < tagTokensByStart.size) {
            val token = tagTokensByStart[index]
            if (token.range.first >= endExclusive) break
            if (token.range.last < endExclusive) {
                val values = result ?: mutableListOf<MarkdownInlineToken>().also { result = it }
                values += token
            }
            index++
        }
        return result ?: emptyList()
    }

    fun tagTokensStartingInRange(start: Int, endExclusive: Int): List<MarkdownInlineToken> {
        if (tagTokensByStart.isEmpty()) return emptyList()
        var low = 0
        var high = tagTokensByStart.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (tagTokensByStart[mid].range.first < start) {
                low = mid + 1
            } else {
                high = mid
            }
        }

        var index = low
        var result: MutableList<MarkdownInlineToken>? = null
        while (index < tagTokensByStart.size) {
            val token = tagTokensByStart[index]
            if (token.range.first >= endExclusive) break
            val values = result ?: mutableListOf<MarkdownInlineToken>().also { result = it }
            values += token
            index++
        }
        return result ?: emptyList()
    }

    fun inlineCodeMatchCount(): Int =
        inlineCodeMatches.size

    internal fun inlineCodeMatchesForRichText(): List<ThreadInlineCodeMatch> =
        inlineCodeMatches
}

private data class MarkdownInlineSyntaxCacheKey(
    val content: String,
    val inlineContentScope: String?,
    val baseOffset: Int,
    val rawBody: String = "",
    val externalMentionSpans: List<ExternalMentionSpan> = emptyList(),
)

private data class MarkdownInlineTokenState(
    val valid: Boolean,
    val highlighted: Boolean,
    val resolvedLabel: String?,
    val resolvedTagLabel: String? = null,
)

private fun Int.isMarkdownMentionCjkSuffixStart(): Boolean =
    this in 0x2E80..0x2FDF || this == 0x3005 || this == 0x3007 || this in 0x3021..0x3029 || this in 0x3038..0x303B ||
        this in 0x3400..0x4DBF || this in 0x4E00..0x9FFF || this in 0xF900..0xFAFF || this in 0x20000..0x323AF ||
        this in 0x3041..0x309F || this in 0x30A0..0x30FF || this in 0x31F0..0x31FF || this in 0xFF66..0xFF9F ||
        this in 0x1100..0x11FF || this in 0x3130..0x318F || this in 0xA960..0xA97F || this in 0xAC00..0xD7FF ||
        this in 0xFFA0..0xFFDC

private fun Int.isMarkdownMentionNonCjkHandleEnd(): Boolean =
    this == '_'.code ||
        this == '-'.code ||
        this in '0'.code..'9'.code ||
        this in 'a'.code..'z'.code ||
        this in 'A'.code..'Z'.code ||
        this in 0x00C0..0x00D6 ||
        this in 0x00D8..0x00F6 ||
        this in 0x00F8..0x024F ||
        this in 0x1E00..0x1EFF ||
        this in 0x2C60..0x2C7F ||
        this in 0xA720..0xA7FF ||
        (this <= 0xFFFF && this.toChar().isDigit())

private fun String.markdownCodePointAt(index: Int): Int {
    val high = this[index]
    if (high.isHighSurrogate() && index + 1 < length) {
        val low = this[index + 1]
        if (low.isLowSurrogate()) {
            return ((high.code - 0xD800) shl 10) + (low.code - 0xDC00) + 0x10000
        }
    }
    return high.code
}

/**
 * Exact port of `botiverse/slock` `resolveRaftMentionHandle` (`packages/shared/src/raftRefs.ts`):
 * resolves a free-text `@token` (without leading `@`) when a CJK suffix (Han, Hiragana, Katakana,
 * Hangul) is glued directly after a Latin/digit/`_`/`-` handle (e.g. `@innout-r173你好` ->
 * `innout-r173`, `@ops的` -> `ops`).
 *
 * - Exact match wins first.
 * - Never splits inside one script (`@opsteam` never resolves to `ops`; `@小林子` never resolves
 *   to `小林`).
 * - Rejects ambiguous splits (multiple valid non-CJK->CJK split points, or a longer known handle
 *   prefix such as both `ops` and `ops君` for `@ops君的`).
 */
internal fun resolveRaftMentionHandlePrefix(
    token: String,
    isKnownHandle: (String) -> Boolean,
): String? {
    if (token.isEmpty()) return null
    if (isKnownHandle(token)) return token
    val boundaries = ArrayList<Int>(token.length)
    val codePoints = ArrayList<Int>(token.length)
    var index = 0
    while (index < token.length) {
        boundaries += index
        val cp = token.markdownCodePointAt(index)
        codePoints += cp
        index += if (cp > 0xFFFF) 2 else 1
    }
    if (codePoints.size < 2) return null
    var matchedSplitIndex = -1
    var matchedHandle: String? = null
    for (i in 1 until codePoints.size) {
        if (!codePoints[i - 1].isMarkdownMentionNonCjkHandleEnd()) continue
        if (!codePoints[i].isMarkdownMentionCjkSuffixStart()) continue
        val candidate = token.substring(0, boundaries[i])
        if (isKnownHandle(candidate)) {
            if (matchedSplitIndex >= 0) return null
            matchedSplitIndex = i
            matchedHandle = candidate
        }
    }
    if (matchedSplitIndex < 0 || matchedHandle == null) return null
    for (longer in (matchedSplitIndex + 1) until codePoints.size) {
        if (isKnownHandle(token.substring(0, boundaries[longer]))) return null
    }
    return matchedHandle
}

private data class MarkdownInlineTokenPlanCacheKey(
    val syntaxKey: MarkdownInlineSyntaxCacheKey,
    val tokenStates: List<MarkdownInlineTokenState>
)

/**
 * Keeps Markdown scanning and token construction stable across unrelated
 * directory hydration. The validator can be replaced when members/candidates
 * arrive, but a body only receives a new plan when one of its own tags changes
 * validity, highlight state, or resolved presentation label.
 */
internal class RaftMarkdownInlineTokenPlanner(
    private val maxEntries: Int = 512
) {
    private val lock = SynchronizedObject()
    private val syntaxEntries = LinkedHashMap<MarkdownInlineSyntaxCacheKey, MarkdownInlineTokenInputs>()
    private val planEntries = LinkedHashMap<MarkdownInlineTokenPlanCacheKey, MarkdownInlineTokenPlan>()

    internal var planBuildCount: Int = 0
        private set

    fun plan(
        content: String,
        highlightedMentions: Set<String> = emptySet(),
        isTagValid: (ThreadMarkdownTag) -> Boolean = ::defaultRaftMarkdownTagValidity,
        resolveTagLabel: ((ThreadMarkdownTag) -> String?)? = null,
        inlineContentScope: String? = null,
        baseOffset: Int = 0,
        rawBody: String = content,
        normalizedBody: String = rawBody,
        externalMentionSpans: List<ExternalMentionSpan> = emptyList(),
    ): MarkdownInlineTokenPlan {
        val syntaxKey =
            MarkdownInlineSyntaxCacheKey(
                content = content,
                inlineContentScope = inlineContentScope,
                baseOffset = baseOffset,
                rawBody = if (externalMentionSpans.isEmpty()) "" else rawBody,
                externalMentionSpans = externalMentionSpans,
            )
        val tokenInputs =
            synchronized(lock) {
                syntaxEntries.remove(syntaxKey)?.also { cached -> syntaxEntries[syntaxKey] = cached }
            } ?: content.markdownInlineTokenInputs(
                baseOffset = baseOffset,
                inlineContentScope = inlineContentScope,
                rawBody = rawBody,
                normalizedBody = normalizedBody,
                externalMentionSpans = externalMentionSpans,
            ).also { computed ->
                synchronized(lock) {
                    syntaxEntries.remove(syntaxKey)?.let { cached ->
                        syntaxEntries[syntaxKey] = cached
                    } ?: run {
                        syntaxEntries[syntaxKey] = computed
                        syntaxEntries.trimMarkdownCacheTo(maxEntries)
                    }
                }
            }
        val highlightedMentionKeys =
            highlightedMentions.mapTo(mutableSetOf()) { threadMarkdownMentionKey(it) }
        val tokenStates =
            tokenInputs.validatedTagMatches.map { match ->
                val isExternal = match.tag.kind == ThreadMarkdownTagKind.ExternalMention
                val resolvedTag =
                    when {
                        isExternal -> match.tag
                        isTagValid(match.tag) -> match.tag
                        match.tag.kind == ThreadMarkdownTagKind.UserMention -> {
                            val rawToken = match.tag.label.removePrefix("@")
                            resolveRaftMentionHandlePrefix(rawToken) { candidate ->
                                isTagValid(ThreadMarkdownTag("@$candidate", ThreadMarkdownTagKind.UserMention))
                            }?.let { narrowed ->
                                ThreadMarkdownTag("@$narrowed", ThreadMarkdownTagKind.UserMention)
                            }
                        }
                        else -> null
                    }
                val valid = resolvedTag != null
                MarkdownInlineTokenState(
                    valid = valid,
                    highlighted =
                        resolvedTag != null &&
                            resolvedTag.kind == ThreadMarkdownTagKind.UserMention &&
                            highlightedMentionKeys.containsThreadMention(resolvedTag.label),
                    resolvedLabel =
                        when {
                            resolvedTag == null -> null
                            isExternal -> resolvedTag.label
                            else ->
                                resolveTagLabel
                                    ?.invoke(resolvedTag)
                                    ?.trim()
                                    ?.takeIf { it.isNotBlank() }
                                    ?: threadMarkdownTagDisplayLabel(resolvedTag.label)
                        },
                    resolvedTagLabel = resolvedTag?.label?.takeIf { it != match.tag.label },
                )
            }
        val planKey = MarkdownInlineTokenPlanCacheKey(syntaxKey = syntaxKey, tokenStates = tokenStates)
        synchronized(lock) {
            planEntries.remove(planKey)?.let { cached ->
                planEntries[planKey] = cached
                return cached
            }
        }
        val tagTokens =
            tokenInputs.validatedTagMatches
                .zip(tokenStates)
                .mapNotNull { (match, state) ->
                    if (!state.valid) return@mapNotNull null
                    val effectiveTag =
                        state.resolvedTagLabel?.let { narrowedLabel ->
                            ThreadMarkdownTag(narrowedLabel, match.tag.kind, match.tag.externalProjectionId)
                        } ?: match.tag
                    val effectiveRange =
                        if (state.resolvedTagLabel != null) {
                            match.range.first until
                                (match.range.first + state.resolvedTagLabel.length).coerceAtMost(match.range.last + 1)
                        } else {
                            match.range
                        }
                    MarkdownInlineToken(
                        id = match.id,
                        kind = effectiveTag.kind.toMarkdownInlineTokenKind(),
                        range = effectiveRange,
                        label = effectiveTag.label,
                        resolvedLabel = state.resolvedLabel,
                        tag = effectiveTag,
                        highlighted = state.highlighted
                    )
                }
        val plan =
            MarkdownInlineTokenPlan(
                content = content,
                tokens = tagTokens.sortedBy { it.range.first },
                inlineCodeMatches = tokenInputs.inlineCodeMatches
            )
        return synchronized(lock) {
            planEntries.remove(planKey)?.let { cached ->
                planEntries[planKey] = cached
                cached
            } ?: plan.also {
                planEntries[planKey] = it
                planEntries.trimMarkdownCacheTo(maxEntries)
                planBuildCount += 1
            }
        }
    }

    private fun <K, V> LinkedHashMap<K, V>.trimMarkdownCacheTo(limit: Int) {
        val safeLimit = limit.coerceAtLeast(1)
        while (size > safeLimit) {
            keys.firstOrNull()?.let(::remove) ?: return
        }
    }
}

internal object RaftMarkdownInlineTokenRegistry {
    private val planner = RaftMarkdownInlineTokenPlanner()

    fun plan(
        content: String,
        highlightedMentions: Set<String> = emptySet(),
        isTagValid: (ThreadMarkdownTag) -> Boolean = ::defaultRaftMarkdownTagValidity,
        resolveTagLabel: ((ThreadMarkdownTag) -> String?)? = null,
        inlineContentScope: String? = null,
        baseOffset: Int = 0,
        rawBody: String = content,
        normalizedBody: String = rawBody,
        externalMentionSpans: List<ExternalMentionSpan> = emptyList(),
    ): MarkdownInlineTokenPlan =
        planner.plan(
            content = content,
            highlightedMentions = highlightedMentions,
            isTagValid = isTagValid,
            resolveTagLabel = resolveTagLabel,
            inlineContentScope = inlineContentScope,
            baseOffset = baseOffset,
            rawBody = rawBody,
            normalizedBody = normalizedBody,
            externalMentionSpans = externalMentionSpans,
        )
}

/**
 * A surface that passes no tag context knows no channel, member or task, so every tag stays plain
 * text (Web: a ref is a chip only when it resolves; a bare `#N` only for a known task of the
 * conversation, MessageItem).
 */
@Suppress("UNUSED_PARAMETER")
fun defaultRaftMarkdownTagValidity(tag: ThreadMarkdownTag): Boolean = false

private fun ThreadMarkdownTagKind.toMarkdownInlineTokenKind(): MarkdownInlineTokenKind =
    when (this) {
        ThreadMarkdownTagKind.ChannelThread -> MarkdownInlineTokenKind.ChannelThread
        ThreadMarkdownTagKind.DirectMessageThread -> MarkdownInlineTokenKind.DirectMessageThread
        ThreadMarkdownTagKind.DirectMessage -> MarkdownInlineTokenKind.DirectMessage
        ThreadMarkdownTagKind.Channel -> MarkdownInlineTokenKind.Channel
        ThreadMarkdownTagKind.Task -> MarkdownInlineTokenKind.Task
        ThreadMarkdownTagKind.Message -> MarkdownInlineTokenKind.Message
        ThreadMarkdownTagKind.UserMention -> MarkdownInlineTokenKind.UserMention
        ThreadMarkdownTagKind.ExternalMention -> MarkdownInlineTokenKind.ExternalMention
        ThreadMarkdownTagKind.Lounge -> MarkdownInlineTokenKind.Lounge
        ThreadMarkdownTagKind.LoungeThread -> MarkdownInlineTokenKind.LoungeThread
    }

fun String.normalizeThreadMarkdownBody(): String {
    if (!contains("\\n") && !contains("\\r")) return this

    val shouldDecodeEscapedLineBreaks =
        threadEscapedMarkdownLineBreakRegex().containsMatchIn(this) ||
            (!contains('\n') && !contains('\r') && contains("\\n"))
    if (!shouldDecodeEscapedLineBreaks) return this

    val literal = threadEscapedLineBreakLiteralRanges()
    if (literal.isEmpty()) {
        return replace("\\r\\n", "\n").replace("\\n", "\n").replace("\\r", "\r")
    }
    // Task #775: `\neq`, `\nu` in a formula and `\n` in code are source, not escaped
    // line breaks; decode only outside them.
    return buildString(length) {
        var cursor = 0
        for (range in literal) {
            append(this@normalizeThreadMarkdownBody.substring(cursor, range.first).decodeThreadEscapedLineBreaks())
            append(this@normalizeThreadMarkdownBody, range.first, range.last + 1)
            cursor = range.last + 1
        }
        append(this@normalizeThreadMarkdownBody.substring(cursor).decodeThreadEscapedLineBreaks())
    }
}

private fun String.decodeThreadEscapedLineBreaks(): String =
    replace("\\r\\n", "\n").replace("\\n", "\n").replace("\\r", "\r")

/**
 * Source ranges of the still-escaped body that are literal: code spans, and inline math the
 * Markdown parser finds (same rules as rendering). A `$$` span whose text starts with an
 * escaped line break is left out: once decoded it is a `$$` block, whose lines are decoded.
 */
internal fun String.threadEscapedLineBreakLiteralRanges(): List<IntRange> {
    if (!contains('$') && !contains('`')) return emptyList()
    val tree = MarkdownParser(RaftGFMFlavourDescriptor()).buildMarkdownTreeOrPlainText(this, source = "escaped_line_breaks")
    val ranges = mutableListOf<IntRange>()
    fun visit(node: ASTNode) {
        when (node.type) {
            MarkdownElementTypes.CODE_SPAN -> {
                ranges += node.startOffset until node.endOffset
                return
            }
            GFMElementTypes.INLINE_MATH -> {
                val opening = node.children.firstOrNull()
                val single = opening != null && opening.endOffset - opening.startOffset == 1
                if (single || !startsWith("\\n", opening?.endOffset ?: node.startOffset) &&
                    !startsWith("\\r", opening?.endOffset ?: node.startOffset)
                ) {
                    ranges += node.startOffset until node.endOffset
                }
                return
            }
        }
        node.children.forEach(::visit)
    }
    visit(tree)
    return ranges.sortedBy { it.first }
}

private val ThreadEscapedMarkdownLineBreakRegex: Regex =
    Regex("""\\r?\\n(?:\\r?\\n|[-*+] |\d+\. |> |#|```|~~~)""")

private fun threadEscapedMarkdownLineBreakRegex(): Regex = ThreadEscapedMarkdownLineBreakRegex

private data class MarkdownInlineTokenInputs(
    val inlineCodeMatches: List<ThreadInlineCodeMatch>,
    val validatedTagMatches: List<ThreadInlineTagMatch>
)

private fun String.markdownInlineTokenInputs(
    baseOffset: Int = 0,
    inlineContentScope: String? = null,
    rawBody: String = this,
    normalizedBody: String = rawBody,
    externalMentionSpans: List<ExternalMentionSpan> = emptyList(),
): MarkdownInlineTokenInputs {
    val inlineSyntax = parseMarkdownInlineSyntax(this)
    val inlineContentIdPrefix = inlineContentScope.toRaftMarkdownInlineContentIdPrefix()
    // slock #17299: Slack-bridge external mention spans run before pattern matchers so text
    // inside a picked member's label (or a whole code-span label like `` `+slack:www.example.com` ``)
    // is never turned into a Raft ref or rendered with inline-code chrome.
    val resolvedExternalSpans =
        if (externalMentionSpans.isEmpty()) {
            emptyList()
        } else {
            resolveExternalMentionSpansInMarkdown(
                rawBody = rawBody,
                normalizedBody = normalizedBody,
                parserContent = this,
                spans = externalMentionSpans,
            )
        }
    fun overlapsExternalSpan(startOffset: Int, endOffset: Int): Boolean =
        resolvedExternalSpans.any { span -> startOffset < span.range.last + 1 && endOffset > span.range.first }

    val externalTagMatches =
        resolvedExternalSpans.map { span ->
            ThreadInlineTagMatch(
                id = "$inlineContentIdPrefix:ext:${baseOffset + span.range.first}",
                tag =
                    ThreadMarkdownTag(
                        label = span.visibleText,
                        kind = ThreadMarkdownTagKind.ExternalMention,
                        externalProjectionId = span.projectionId,
                    ),
                range = span.range,
            )
        }
    // slock #14349: an `@handle` inside a block quote is someone else's words, drawn as text
    // (the Server does not notify it). Other refs in a quote stay chips.
    val quotes = if (inlineSyntax.raftRefs.isEmpty()) emptyList() else raftMarkdownQuoteRanges(this)
    val validatedRaftRefMatches =
        inlineSyntax.raftRefs.mapNotNull { ref ->
            if (overlapsExternalSpan(ref.startOffset, ref.endOffset)) return@mapNotNull null
            ref.sourceText.toThreadMarkdownTagOrNull()?.takeUnless { tag ->
                tag.kind == ThreadMarkdownTagKind.UserMention && quotes.quotes(ref.startOffset, ref.endOffset)
            }?.let { tag ->
                val range = ref.startOffset until ref.endOffset
                ThreadInlineTagMatch(
                    id = "$inlineContentIdPrefix:${baseOffset + range.first}",
                    tag = tag,
                    range = range
                )
            }
        }
    val validatedTagMatches =
        if (externalTagMatches.isEmpty()) {
            validatedRaftRefMatches
        } else {
            (externalTagMatches + validatedRaftRefMatches).sortedBy { it.range.first }
        }
    val inlineCodeMatches =
        inlineSyntax.inlineCodeSpans
            .filterNot { span -> overlapsExternalSpan(span.startOffset, span.endOffset) }
            .map { span ->
                ThreadInlineCodeMatch(
                    id = "slock-code:${baseOffset + span.startOffset}",
                    code = span.codeText,
                    range = span.startOffset until span.endOffset,
                )
            }
    return MarkdownInlineTokenInputs(
        inlineCodeMatches = inlineCodeMatches,
        validatedTagMatches = validatedTagMatches
    )
}

internal fun String?.toRaftMarkdownInlineContentIdPrefix(): String =
    this
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let { scope -> "slock-$scope" }
        ?: "slock"

internal const val DEBUG_RAFT_MARKDOWN_PERF_LOG = false
private const val RaftMarkdownPerformanceSlowThresholdMs = 8L


// t6-a: app-owned sink for the vendor per-node timing; same println channel as
// the other SlockMarkdownSpike lines so existing collection tooling applies.
internal object RaftMarkdownNodeSpikeSink : RaftMarkdownNodeTraceSink {
    override fun emit(line: String) {
        println(line)
    }
}

// Pure selection (reviewed stale-sink tooth): true -> the spike sink,
// false -> null; assigning the result on every RaftMarkdownBody composition
// guarantees a disabled gate clears any previously installed sink.
internal fun raftMarkdownNodeSinkFor(
    diagnosticsEnabled: Boolean,
    suppressedForOverheadTest: Boolean = RaftMarkdownNodeTrace.suppressedForOverheadTest,
): RaftMarkdownNodeTraceSink? =
    if (diagnosticsEnabled && !suppressedForOverheadTest) RaftMarkdownNodeSpikeSink else null

internal fun shouldLogRaftMarkdownPerformance(durationMs: Long): Boolean =
    DEBUG_RAFT_MARKDOWN_PERF_LOG || durationMs >= RaftMarkdownPerformanceSlowThresholdMs

fun threadMarkdownTaskReferenceKey(label: String): String =
    label.removePrefix("#").trim().lowercase()

/**
 * GFM task-list markers are parsed as a dedicated CHECK_BOX token. Keep the
 * state test exact while accepting the standard upper-case `[X]` spelling.
 * Bare `[x]` text never reaches this helper because the parser only emits the
 * token inside a list item.
 */
internal fun markdownTaskListCheckboxChecked(markerText: String): Boolean =
    markerText.trim().equals("[x]", ignoreCase = true)

fun threadMarkdownTagDisplayLabel(label: String): String {
    val trimmed = label.trim()
    if (trimmed.isEmpty()) return trimmed
    val prefix = if (trimmed.startsWith("@")) "@" else if (trimmed.startsWith("#")) "#" else ""
    if (prefix.isEmpty()) return trimmed
    return prefix + trimmed.dropWhile { it == prefix.first() }
}

private fun threadMarkdownMentionKey(label: String): String =
    label.removePrefix("@").trim().lowercase()

private fun Set<String>.containsThreadMention(label: String): Boolean {
    val key = threadMarkdownMentionKey(label)
    return key.isNotBlank() && contains(key)
}

private fun String.toThreadMarkdownTagOrNull(): ThreadMarkdownTag? {
    // `lounge:@agent`, `lounge:@agent:short`, `lounge:@agent:#7`, `lounge:@agent msg=id` (Web lounge
    // refs, slock #16279). The label is the canonical target. A token the dialect claimed only to keep
    // it text (`lounge:@ops.x`, `lounge:@ops~agent`) is no tag.
    if (startsWith(RaftLoungeRefPrefix, ignoreCase = true)) return parseRaftLoungeRef(this)?.toThreadMarkdownTag()
    // `#channel msg=id` / `dm:@peer:short msg=id`: a message (Web message refs). The label is the
    // canonical target, which is what the Web's chip shows and what opening it parses.
    parseRaftMarkdownMessageRefLabel(this)?.let { ref ->
        return ThreadMarkdownTag(
            label = ref.label,
            kind = ThreadMarkdownTagKind.Message,
            channelName = ref.channelName,
            threadShortId = ref.threadShortId,
            directMessagePeerName = ref.directMessagePeerName
        )
    }
    // `#channel:#7` / `dm:@peer:#7`: a task of a named conversation (Web task refs). Checked first:
    // the channel / DM forms below would otherwise read `triage:#7` as a channel name.
    parseRaftMarkdownTaskRefLabel(this)?.takeIf { it.qualified }?.let { ref ->
        return ThreadMarkdownTag(
            label = this,
            kind = ThreadMarkdownTagKind.Task,
            channelName = ref.channelName,
            directMessagePeerName = ref.directMessagePeerName
        )
    }
    if (contains(":#")) return null
    return when {
        isThreadDirectMessageReference() -> {
            val peerStart = indexOf('@') + 1
            val colonIndex = indexOf(':', peerStart)
            ThreadMarkdownTag(
                label = this,
                kind = ThreadMarkdownTagKind.DirectMessageThread,
                threadShortId = substring(colonIndex + 1),
                directMessagePeerName = substring(peerStart, colonIndex)
            )
        }
        isDirectMessageReference() ->
            ThreadMarkdownTag(
                label = this,
                kind = ThreadMarkdownTagKind.DirectMessage,
                directMessagePeerName = substring(4)
            )
        startsWith('@') -> ThreadMarkdownTag(this, ThreadMarkdownTagKind.UserMention)
        drop(1).all { it.isDigit() } -> ThreadMarkdownTag(this, ThreadMarkdownTagKind.Task)
        isThreadChannelReference() -> {
            val channel = substringAfter("#").substringBefore(":")
            val shortId = substringAfter(":")
            ThreadMarkdownTag(
                label = this,
                kind = ThreadMarkdownTagKind.ChannelThread,
                channelName = channel,
                threadShortId = shortId
            )
        }
        startsWith('#') && drop(1).isBareThreadShortIdLikeReference() -> null
        startsWith('#') -> ThreadMarkdownTag(this, ThreadMarkdownTagKind.Channel, channelName = drop(1))
        else -> null
    }
}

private fun RaftLoungeRef.toThreadMarkdownTag(): ThreadMarkdownTag =
    when (this) {
        is RaftLoungeRef.Lounge -> ThreadMarkdownTag(format(), ThreadMarkdownTagKind.Lounge, loungeAgentName = agentName)
        is RaftLoungeRef.Thread ->
            ThreadMarkdownTag(format(), ThreadMarkdownTagKind.LoungeThread, threadShortId = threadShortId, loungeAgentName = agentName)
        is RaftLoungeRef.Task -> ThreadMarkdownTag(format(), ThreadMarkdownTagKind.Task, loungeAgentName = agentName)
        is RaftLoungeRef.Message ->
            ThreadMarkdownTag(format(), ThreadMarkdownTagKind.Message, threadShortId = threadParentShortId, loungeAgentName = agentName)
    }

private fun String.isThreadDirectMessageReference(): Boolean {
    if (!startsWith("dm:@", ignoreCase = true)) return false
    val peerStart = 4
    val colonIndex = indexOf(':', peerStart)
    if (colonIndex <= peerStart || colonIndex == lastIndex) return false
    val peerRef = parseRaftDirectMessagePeerRef(substring(peerStart, colonIndex)) ?: return false
    val peerName = peerRef.peerName
    if (!peerName.first().isAsciiWordCharacter() || peerName.any { !it.isRaftDirectMessagePeerPart() }) return false
    val shortId = substring(colonIndex + 1)
    return shortId.length in 6..8 && shortId.all(Char::isThreadShortIdPart)
}

/** `dm:@peer` / `dm:@peer~agent` / `dm:@peer~human` with no thread short id (Web `createRaftDmRefRegex`). */
private fun String.isDirectMessageReference(): Boolean {
    if (!startsWith("dm:@", ignoreCase = true) || length <= 4 || indexOf(':', 4) >= 0) return false
    val peerName = parseRaftDirectMessagePeerRef(substring(4))?.peerName ?: return false
    return peerName.isNotEmpty() &&
        peerName.first().isAsciiWordCharacter() &&
        peerName.all { it.isRaftDirectMessagePeerPart() }
}

private fun Char.isRaftDirectMessagePeerPart(): Boolean =
    isAsciiWordCharacter() || this == '.' || this == '-'

private fun Char.isAsciiWordCharacter(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || isDigit() || this == '_'

private fun String.isThreadChannelReference(): Boolean {
    if (!startsWith('#')) return false
    val colonIndex = indexOf(':')
    if (colonIndex <= 1 || colonIndex == lastIndex) return false
    val shortId = substring(colonIndex + 1)
    return shortId.length in 6..8 && shortId.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
}

fun String.threadInlineTagMatches(baseOffset: Int = 0): List<ThreadInlineTagMatch> =
    markdownInlineTokenInputs(baseOffset).validatedTagMatches

private fun Char.isThreadShortIdPart(): Boolean =
    isDigit() || this in 'a'..'f' || this in 'A'..'F'

private fun String.isBareThreadShortIdLikeReference(): Boolean =
    length in 6..8 &&
        any { it.isDigit() } &&
        any { it in 'a'..'f' || it in 'A'..'F' } &&
        all { it.isThreadShortIdPart() }

internal fun raftMarkdownAnnotator(
    content: String,
    highlightedMentions: Set<String> = emptySet(),
    isTagValid: (ThreadMarkdownTag) -> Boolean = ::defaultRaftMarkdownTagValidity,
    inlineContentScope: String? = null,
    activeTagKey: String? = null,
    onOpenTag: (ThreadMarkdownTag) -> Unit = {},
    resolveTagLabel: ((ThreadMarkdownTag) -> String)? = null,
    onDiagnostics: ((Int, Int, Long) -> Unit)? = null,
    softLineBreaksAsNewLines: Boolean = true,
    taskStatuses: Map<Int, TaskStatus>? = null,
    taskStatusesPending: Boolean = false,
    rawBody: String = content,
    normalizedBody: String = rawBody,
    externalMentionSpans: List<ExternalMentionSpan> = emptyList(),
    tokenPlan: MarkdownInlineTokenPlan =
        RaftMarkdownInlineTokenRegistry.plan(
            content,
            highlightedMentions,
            isTagValid,
            resolveTagLabel = resolveTagLabel,
            inlineContentScope = inlineContentScope,
            rawBody = rawBody,
            normalizedBody = normalizedBody,
            externalMentionSpans = externalMentionSpans,
        )
): MarkdownAnnotator {
    val document =
        buildRaftRichTextDocumentFromMarkdownPlan(
            source = rawBody,
            content = content,
            tokenPlan = tokenPlan,
            activeTagKey = activeTagKey
        )
    return raftMarkdownAnnotator(
        document = document,
        onOpenAction = { action -> onOpenTag(action.toThreadMarkdownTag()) },
        resolveActionLabel =
            resolveTagLabel?.let { resolver ->
                { action: RaftRichTextAction -> resolver(action.toThreadMarkdownTag()) }
            },
        onDiagnostics = onDiagnostics,
        softLineBreaksAsNewLines = softLineBreaksAsNewLines,
        taskStatuses = { taskStatuses },
        taskStatusesPending = { taskStatusesPending },
    )
}

internal val LocalRaftMarkdownMentionNamesakeHandle =
    staticCompositionLocalOf<((ThreadMarkdownTag) -> String?)?> { null }

internal fun raftMarkdownAnnotator(
    document: RaftRichTextDocument,
    onOpenAction: (RaftRichTextAction) -> Unit = {},
    resolveActionLabel: ((RaftRichTextAction) -> String?)? = null,
    onDiagnostics: ((Int, Int, Long) -> Unit)? = null,
    capabilities: RaftRichTextCapabilities = RaftMarkdownRendererRichTextCapabilities,
    softLineBreaksAsNewLines: Boolean = true,
    taskStatuses: () -> Map<Int, TaskStatus>? = { null },
    mentionReadStates: () -> RaftMarkdownMentionReadStates? = { null },
    mentionReadFontSize: TextUnit = RaftTextSize.Content,
    taskRefStatuses: () -> Map<String, TaskStatus> = { emptyMap() },
    taskStatusesPending: () -> Boolean = { false },
    mentionNamesakeHandle: (RaftRichTextAction) -> String? = { null },
): MarkdownAnnotator {
    val diagnosticsStartedAt = onDiagnostics?.let { TimeSource.Monotonic.markNow() }
    val rendererInput =
        RaftRichTextRendererInput(
            document,
            capabilities,
            taskStatuses,
            mentionReadStates,
            mentionReadFontSize,
            taskRefStatuses,
            taskStatusesPending,
            mentionNamesakeHandle,
        )
    if (diagnosticsStartedAt != null) {
        onDiagnostics.invoke(
            rendererInput.raftRefTokenCount,
            rendererInput.inlineCodeTokenCount,
            diagnosticsStartedAt.elapsedNow().inWholeMilliseconds
        )
    }
    return markdownAnnotator(
        annotateSequence = { markdownContent, children, startIndex, _ ->
            val externalConsumed =
                consumeRaftRichTextExternalMentionSequence(
                    markdownContent = markdownContent,
                    children = children,
                    startIndex = startIndex,
                    rendererInput = rendererInput,
                    onOpenAction = onOpenAction,
                    resolveActionLabel = resolveActionLabel,
                )
            if (externalConsumed > 0) {
                externalConsumed
            } else {
                consumeRaftRichTextSplitTagSequence(
                    markdownContent = markdownContent,
                    children = children,
                    startIndex = startIndex,
                    rendererInput = rendererInput,
                    onOpenAction = onOpenAction,
                    resolveActionLabel = resolveActionLabel
                )
            }
        },
        annotate = { markdownContent, child, _ ->
            if (child.parent?.type == MarkdownElementTypes.CODE_SPAN) {
                return@markdownAnnotator false
            }

            if (child.type != MarkdownTokenTypes.TEXT && child.type != RaftMarkdownTokenTypes.REFERENCE) {
                return@markdownAnnotator false
            }

            val nodeText = child.getTextInNode(markdownContent).toString()
            val nodeStart = child.startOffset
            appendRaftRichTextSegment(
                text = nodeText,
                documentOffset = nodeStart,
                rendererInput = rendererInput,
                onOpenAction = onOpenAction,
                resolveActionLabel = resolveActionLabel,
                allowLocalFallback = child.type != RaftMarkdownTokenTypes.REFERENCE,
                plainText = { plain -> plain.withRaftWebTextBreaks(child) },
            )
        },
        inlineContent = {
            rendererInput.activeActionSpinnerInlineContent() +
                rendererInput.mentionReadInlineContent()
        },
        config = markdownAnnotatorConfig(eolAsNewLine = softLineBreaksAsNewLines)
    )
}

private data class RaftRichTextRendererInput(
    val document: RaftRichTextDocument,
    val capabilities: RaftRichTextCapabilities,
    val taskStatuses: () -> Map<Int, TaskStatus>? = { null },
    val mentionReadStates: () -> RaftMarkdownMentionReadStates? = { null },
    val mentionReadFontSize: TextUnit = RaftTextSize.Content,
    /** Statuses of conversation-qualified task refs (`#proj:#7`), [raftMarkdownTaskRefStatusKey]. */
    val taskRefStatuses: () -> Map<String, TaskStatus> = { emptyMap() },
    /** The surface has a task source that is still loading ([LocalRaftMarkdownTaskStatusesPending]). */
    val taskStatusesPending: () -> Boolean = { false },
    /** mention_nicknames_v0: handle appended after shared nicknames on sent mentions. */
    val mentionNamesakeHandle: (RaftRichTextAction) -> String? = { null },
) {
    val raftRefTokens: List<RaftRichTextInlineToken> =
        document.inlineTokens
            .filter { token -> token.kind == RaftRichTextInlineKind.RaftRef && token.actionId != null }
            .sortedBy { token -> token.range.start }
    val externalMentionTokens: List<RaftRichTextInlineToken> =
        raftRefTokens.filter { token -> token.refKind == RaftRichTextRefKind.ExternalMention }
    val hasExternalMentionTokens: Boolean = externalMentionTokens.isNotEmpty()
    private val nonExternalRaftRefTokens: List<RaftRichTextInlineToken> =
        if (hasExternalMentionTokens) {
            raftRefTokens.filter { token -> token.refKind != RaftRichTextRefKind.ExternalMention }
        } else {
            raftRefTokens
        }
    private val actionsById: Map<String, RaftRichTextAction> =
        document.actions.associateBy { action -> action.id }

    val raftRefTokenCount: Int = raftRefTokens.size
    val inlineCodeTokenCount: Int =
        document.inlineTokens.count { token -> token.kind == RaftRichTextInlineKind.InlineCode }

    fun activeActionSpinnerInlineContent(): Map<String, InlineTextContent> {
        val activeTokens = raftRefTokens.filter { it.active && it.trailingIndicator.isEmpty() && it.actionId != null }
        if (activeTokens.isEmpty()) return emptyMap()
        return activeTokens.associate { token ->
            val actionId = requireNotNull(token.actionId)
            raftMarkdownActionSpinnerInlineId(actionId) to raftMarkdownActionSpinnerInlineTextContent()
        }
    }

    fun actionFor(token: RaftRichTextInlineToken): RaftRichTextAction? =
        token.actionId?.let(actionsById::get)

    private val hasTaskRefs: Boolean =
        document.actions.any { action -> action.refKind == RaftRichTextRefKind.Task }

    /** Status-coloured task chip styles are in use (web parity) only when the surface has a task source. */
    fun taskStatusesOrNull(): Map<Int, TaskStatus>? =
        if (hasTaskRefs) taskStatuses() else null

    private val hasMentionRefs: Boolean =
        document.actions.any { action -> action.refKind == RaftRichTextRefKind.UserMention }

    /** read_receipts_v0: the @mentioned agent's read badge, when the message row provides states. */
    fun mentionReadStateFor(action: RaftRichTextAction): Boolean? =
        if (action.refKind == RaftRichTextRefKind.UserMention) mentionReadStates()?.readStateFor(action.label) else null

    /** mention_nicknames_v0: handle shown after a shared nickname on a sent mention. */
    fun mentionNamesakeHandleFor(action: RaftRichTextAction): String? =
        if (action.refKind == RaftRichTextRefKind.UserMention) mentionNamesakeHandle(action) else null

    fun mentionReadInlineContent(): Map<String, InlineTextContent> =
        if (hasMentionRefs && mentionReadStates() != null) raftMarkdownMentionReadInlineContent(mentionReadFontSize) else emptyMap()

    fun externalMentionTokenAtExactRange(start: Int, endExclusive: Int): RaftRichTextInlineToken? =
        externalMentionTokens.firstOrNull { token ->
            token.range.start == start && token.range.endExclusive == endExclusive
        }

    fun firstExternalMentionTokenStartingInRange(start: Int, endExclusive: Int): RaftRichTextInlineToken? =
        externalMentionTokens.firstOrNull { token ->
            token.range.start >= start && token.range.start < endExclusive
        }

    fun raftRefTokensStartingInRange(start: Int, endExclusive: Int): List<RaftRichTextInlineToken> =
        nonExternalRaftRefTokens.filter { token ->
            token.range.start >= start && token.range.start < endExclusive && token.range.endExclusive <= endExclusive
        }

    fun raftRefTokensStartingInTextNode(start: Int, endExclusive: Int): List<RaftRichTextInlineToken> =
        nonExternalRaftRefTokens.filter { token ->
            token.range.start >= start && token.range.start < endExclusive
        }

    fun raftRefTokensMatchingText(text: String, minStart: Int): List<RaftRichTextInlineToken> {
        val matches =
            nonExternalRaftRefTokens.filter { token ->
                token.range.start >= minStart && token.sourceText.isNotEmpty() && text.contains(token.sourceText)
            }
        return matches.ifEmpty {
            nonExternalRaftRefTokens.filter { token -> token.sourceText.isNotEmpty() && text.contains(token.sourceText) }
        }
    }
}

internal fun raftMarkdownActionSpinnerInlineId(actionId: String): String =
    "slock-markdown-action-spinner:$actionId"

internal fun raftMarkdownActionSpinnerInlineTextContent(): InlineTextContent =
    InlineTextContent(
        placeholder =
            Placeholder(
                width = 12.sp,
                height = 12.sp,
                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            )
    ) {
        RaftIconSpinner(size = 12.dp, color = RaftColor.TextBlack)
    }

private data class RaftRichTextSplitTagStart(
    val token: RaftRichTextInlineToken,
    val relativeStart: Int,
    val consumedPrefix: String
)

private data class PlannedExternalMentionEmit(
    val token: RaftRichTextInlineToken,
    val startChildIndex: Int,
    val endChildIndex: Int,
)

/**
 * Consumes Slack-bridge `externalMentionSpans` tokens in `annotateSequence` before normal node
 * rendering: handles both whole `CODE_SPAN` labels (e.g. `` `+slack:www.example.com` ``, skipping
 * inline-code chrome) and phrasing leaf runs spanning one or more sibling tokens (including
 * adjacent spans sharing a boundary `TEXT` node). Strictly matches exact document offsets only.
 */
private fun AnnotatedString.Builder.consumeRaftRichTextExternalMentionSequence(
    markdownContent: String,
    children: List<ASTNode>,
    startIndex: Int,
    rendererInput: RaftRichTextRendererInput,
    onOpenAction: (RaftRichTextAction) -> Unit,
    resolveActionLabel: ((RaftRichTextAction) -> String?)?,
): Int {
    if (!rendererInput.hasExternalMentionTokens) return 0
    val firstChild = children.getOrNull(startIndex) ?: return 0
    if (firstChild.parent?.type == MarkdownElementTypes.CODE_SPAN) return 0

    if (firstChild.type == MarkdownElementTypes.CODE_SPAN) {
        val token = rendererInput.externalMentionTokenAtExactRange(firstChild.startOffset, firstChild.endOffset)
            ?: return 0
        appendRaftRichTextToken(
            token = token,
            rendererInput = rendererInput,
            onOpenAction = onOpenAction,
            resolveActionLabel = resolveActionLabel,
        )
        return 1
    }

    if (!firstChild.isExternalMentionPhrasingLeaf(children, startIndex)) return 0
    val firstToken =
        rendererInput.firstExternalMentionTokenStartingInRange(firstChild.startOffset, firstChild.endOffset)
            ?: return 0

    // Pre-plan every sibling consumed before mutating the builder so an unexpected range mismatch
    // never leaves partial output behind.
    val planned = mutableListOf<PlannedExternalMentionEmit>()
    var scanChildIndex = startIndex
    var scanToken: RaftRichTextInlineToken? = firstToken
    while (scanToken != null) {
        var endIndex = scanChildIndex
        while (
            endIndex < children.size &&
            children[endIndex].isExternalMentionPhrasingLeaf(children, endIndex) &&
            children[endIndex].endOffset < scanToken.range.endExclusive
        ) {
            endIndex++
        }
        if (
            endIndex >= children.size ||
            !children[endIndex].isExternalMentionPhrasingLeaf(children, endIndex) ||
            children[endIndex].endOffset < scanToken.range.endExclusive
        ) {
            break
        }
        planned += PlannedExternalMentionEmit(scanToken, scanChildIndex, endIndex)
        scanChildIndex = endIndex
        val cursorOffset = scanToken.range.endExclusive
        val boundaryChild = children[scanChildIndex]
        scanToken =
            if (cursorOffset < boundaryChild.endOffset) {
                rendererInput.firstExternalMentionTokenStartingInRange(cursorOffset, boundaryChild.endOffset)
            } else {
                null
            }
    }
    if (planned.isEmpty()) return 0

    var cursorOffset = firstChild.startOffset
    planned.forEach { emit ->
        val startLeaf = children[emit.startChildIndex]
        if (emit.token.range.start > cursorOffset) {
            appendExternalMentionHostLeafSlice(
                markdownContent = markdownContent,
                leaf = startLeaf,
                sliceStart = cursorOffset,
                sliceEnd = emit.token.range.start,
                rendererInput = rendererInput,
                onOpenAction = onOpenAction,
                resolveActionLabel = resolveActionLabel,
            )
        }
        appendRaftRichTextToken(
            token = emit.token,
            rendererInput = rendererInput,
            onOpenAction = onOpenAction,
            resolveActionLabel = resolveActionLabel,
        )
        cursorOffset = emit.token.range.endExclusive
    }

    val lastIndex = planned.last().endChildIndex
    val lastLeaf = children[lastIndex]
    if (cursorOffset < lastLeaf.endOffset) {
        appendExternalMentionHostLeafSlice(
            markdownContent = markdownContent,
            leaf = lastLeaf,
            sliceStart = cursorOffset,
            sliceEnd = lastLeaf.endOffset,
            rendererInput = rendererInput,
            onOpenAction = onOpenAction,
            resolveActionLabel = resolveActionLabel,
        )
    }
    return lastIndex - startIndex + 1
}

private fun AnnotatedString.Builder.appendExternalMentionHostLeafSlice(
    markdownContent: String,
    leaf: ASTNode,
    sliceStart: Int,
    sliceEnd: Int,
    rendererInput: RaftRichTextRendererInput,
    onOpenAction: (RaftRichTextAction) -> Unit,
    resolveActionLabel: ((RaftRichTextAction) -> String?)?,
) {
    if (sliceEnd <= sliceStart) return
    val rawSlice = markdownContent.substring(sliceStart, sliceEnd)
    when (leaf.type) {
        MarkdownTokenTypes.TEXT,
        RaftMarkdownTokenTypes.REFERENCE -> {
            val plainText: (String) -> String = { plain ->
                EntityConverter.replaceEntities(
                    plain,
                    processEntities = false,
                    processEscapes = true,
                ).withRaftWebTextBreaks(leaf)
            }
            if (!appendRaftRichTextSegment(
                    text = rawSlice,
                    documentOffset = sliceStart,
                    rendererInput = rendererInput,
                    onOpenAction = onOpenAction,
                    resolveActionLabel = resolveActionLabel,
                    allowLocalFallback = false,
                    plainText = plainText,
                )
            ) {
                append(plainText(rawSlice))
            }
        }
        MarkdownTokenTypes.ESCAPED_BACKTICKS ->
            append(EntityConverter.replaceEntities(rawSlice, processEntities = false, processEscapes = true))
        MarkdownTokenTypes.WHITE_SPACE -> if (length > 0) append(' ')
        else -> append(rawSlice)
    }
}

private fun AnnotatedString.Builder.consumeRaftRichTextSplitTagSequence(
    markdownContent: String,
    children: List<ASTNode>,
    startIndex: Int,
    rendererInput: RaftRichTextRendererInput,
    onOpenAction: (RaftRichTextAction) -> Unit,
    resolveActionLabel: ((RaftRichTextAction) -> String?)?
): Int {
    val child = children.getOrNull(startIndex) ?: return 0
    if (child.parent?.type == MarkdownElementTypes.CODE_SPAN || child.type != MarkdownTokenTypes.TEXT) {
        return 0
    }
    val nodeText = child.getTextInNode(markdownContent).toString()
    val nodeStart = child.startOffset
    val splitStart = nodeText.raftRichTextSplitTagStart(nodeStart, rendererInput) ?: return 0
    var consumedCount = 1
    var remaining = splitStart.token.sourceText.drop(splitStart.consumedPrefix.length)
    var tailText: String? = null
    var tailDocumentOffset = 0
    var nextIndex = startIndex + 1
    while (remaining.isNotEmpty() && nextIndex < children.size) {
        val nextChild = children[nextIndex]
        val nextText = nextChild.getTextInNode(markdownContent).toString()
        when {
            remaining.startsWith(nextText) -> {
                remaining = remaining.drop(nextText.length)
                consumedCount++
                nextIndex++
            }
            nextText.startsWith(remaining) -> {
                tailText = nextText.drop(remaining.length).takeIf { it.isNotEmpty() }
                tailDocumentOffset = nextChild.startOffset + remaining.length
                remaining = ""
                consumedCount++
            }
            else -> return 0
        }
    }
    if (remaining.isNotEmpty()) return 0

    // Web line breaks in the text around the ref, outside tables (withRaftWebTextBreaks(node)).
    val plainText: (String) -> String = { plain -> plain.withRaftWebTextBreaks(child) }
    val prefixEnd = splitStart.relativeStart
    if (prefixEnd > 0) {
        appendRaftRichTextSegmentOrText(
            text = nodeText.substring(0, prefixEnd),
            documentOffset = nodeStart,
            rendererInput = rendererInput,
            onOpenAction = onOpenAction,
            resolveActionLabel = resolveActionLabel,
            plainText = plainText
        )
    }
    appendRaftRichTextToken(
        token = splitStart.token,
        rendererInput = rendererInput,
        onOpenAction = onOpenAction,
        resolveActionLabel = resolveActionLabel
    )
    tailText?.let { tail ->
        appendRaftRichTextSegmentOrText(
            text = tail,
            documentOffset = tailDocumentOffset,
            rendererInput = rendererInput,
            onOpenAction = onOpenAction,
            resolveActionLabel = resolveActionLabel,
            plainText = plainText
        )
    }
    return consumedCount
}

private fun AnnotatedString.Builder.appendRaftRichTextSegmentOrText(
    text: String,
    documentOffset: Int,
    rendererInput: RaftRichTextRendererInput,
    onOpenAction: (RaftRichTextAction) -> Unit,
    resolveActionLabel: ((RaftRichTextAction) -> String?)?,
    plainText: (String) -> String,
) {
    if (!appendRaftRichTextSegment(
            text = text,
            documentOffset = documentOffset,
            rendererInput = rendererInput,
            onOpenAction = onOpenAction,
            resolveActionLabel = resolveActionLabel,
            plainText = plainText
        )
    ) {
        append(plainText(text))
    }
}

private fun String.raftRichTextSplitTagStart(
    nodeStart: Int,
    rendererInput: RaftRichTextRendererInput
): RaftRichTextSplitTagStart? {
    val nodeEndExclusive = nodeStart + length
    return rendererInput
        .raftRefTokensStartingInTextNode(nodeStart, nodeEndExclusive)
        .firstNotNullOfOrNull { token ->
            val relativeStartFromRange = token.range.start - nodeStart
            val relativeStart =
                if (relativeStartFromRange in indices) {
                    relativeStartFromRange
                } else {
                    indices.firstOrNull { index ->
                        val char = this[index]
                        (char == '#' || char == '@') && token.sourceText.startsWith(substring(index))
                    } ?: return@firstNotNullOfOrNull null
                }
            val available = substring(relativeStart)
            if (available.isNotEmpty() &&
                token.sourceText.startsWith(available) &&
                available.length < token.sourceText.length
            ) {
                RaftRichTextSplitTagStart(
                    token = token,
                    relativeStart = relativeStart,
                    consumedPrefix = available
                )
            } else {
                null
            }
        }
}

private fun AnnotatedString.Builder.appendRaftRichTextSegment(
    text: String,
    documentOffset: Int,
    rendererInput: RaftRichTextRendererInput,
    onOpenAction: (RaftRichTextAction) -> Unit,
    resolveActionLabel: ((RaftRichTextAction) -> String?)?,
    allowLocalFallback: Boolean = true,
    /** The text between the refs, as appended (web line breaks outside tables: [withRaftWebTextBreaks]). */
    plainText: (String) -> String,
): Boolean {
    val documentTokens = rendererInput.raftRefTokensStartingInRange(documentOffset, documentOffset + text.length)
    val localTokens =
        if (documentTokens.isEmpty() && allowLocalFallback) {
            // Some markdown-renderer paths, including list-item paragraphs,
            // expose child offsets in a local node coordinate space. Match
            // already-built IR tokens back to that text instead of reparsing
            // Slock refs in the renderer adapter.
            rendererInput.raftRefTokensMatchingText(text, minStart = documentOffset)
        } else {
            emptyList()
        }
    if (documentTokens.isEmpty() && localTokens.isEmpty()) return false

    var cursor = 0
    val useDocumentOffsets = documentTokens.isNotEmpty()
    val tokens = if (useDocumentOffsets) documentTokens else localTokens
    tokens.forEach { token ->
        val relativeRange =
            if (useDocumentOffsets) {
                (token.range.start - documentOffset) until (token.range.endExclusive - documentOffset)
            } else {
                0 until text.length
            }
        val sourceStart = text.indexOf(token.sourceText, startIndex = cursor).takeIf { it >= 0 }
        val relativeStart = sourceStart ?: relativeRange.first
        val relativeEndExclusive =
            (sourceStart?.let { it + token.sourceText.length } ?: relativeRange.last + 1)
                .coerceAtMost(text.length)
        if (relativeStart < cursor || relativeStart !in text.indices) return@forEach
        if (relativeStart > cursor) {
            append(plainText(text.substring(cursor, relativeStart)))
        }
        appendRaftRichTextToken(
            token = token,
            rendererInput = rendererInput,
            onOpenAction = onOpenAction,
            resolveActionLabel = resolveActionLabel
        )
        cursor = relativeEndExclusive
    }
    if (cursor < text.length) append(plainText(text.substring(cursor)))
    return true
}

private fun AnnotatedString.Builder.appendRaftRichTextToken(
    token: RaftRichTextInlineToken,
    rendererInput: RaftRichTextRendererInput,
    onOpenAction: (RaftRichTextAction) -> Unit,
    resolveActionLabel: ((RaftRichTextAction) -> String?)?
) {
    val action = rendererInput.actionFor(token) ?: return append(token.text)
    val externalMention = action.refKind == RaftRichTextRefKind.ExternalMention
    val label =
        if (externalMention) {
            token.text
        } else {
            resolveRaftRichTextTokenLabel(token, resolveActionLabel?.invoke(action))
        }
    if (action.refKind == RaftRichTextRefKind.Task) {
        val taskStatuses = rendererInput.taskStatusesOrNull()
        if (taskStatuses != null) {
            appendRaftRichTextTaskChipToken(token, action, label, taskStatuses, rendererInput.taskRefStatuses(), onOpenAction)
            return
        }
        if (rendererInput.taskStatusesPending()) {
            // The task source is still loading: draw the status chip in its neutral (hollow) look
            // now, so the status arriving only changes its colours, never its size or ink
            // (artin 11-20: the dark tag chip flashed into the status chip).
            appendRaftRichTextTaskChipToken(token, action, label, emptyMap(), emptyMap(), onOpenAction, pending = true)
            return
        }
    }
    // artin 10-29: a chip whose open is in flight is busy — the spinner follows its label inside the
    // box (as the web's trailing spinner) and the chip is dimmed (raft-ui `--opacity-dimmed`, busy controls), until it settles.
    val busy = token.active && token.trailingIndicator.isEmpty()
    val boxStyle = raftMarkdownRichTextTagInlineBoxStyle(token.chrome)?.let { if (busy) it.raftBusyDimmed() else it }
    withRaftInlineChipGaps(boxStyle) {
        pushStringAnnotation(
            tag = RaftMarkdownTagAnnotationTag,
            annotation = action.id
        )
        // An @mention's words, for its profile preview card (RaftMarkdownMentionPreviewCards).
        val mention = action.refKind == RaftRichTextRefKind.UserMention
        if (mention) pushStringAnnotation(tag = RaftMarkdownMentionAnnotationTag, annotation = action.label)
        val externalProjectionId = action.externalProjectionId?.takeIf { externalMention && it.isNotEmpty() }
        if (externalProjectionId != null) {
            pushStringAnnotation(
                tag = RaftMarkdownExternalMentionAnnotationTag,
                annotation = encodeRaftExternalMentionAnnotation(action.id, externalProjectionId, label)
            )
        }
        withLink(
            LinkAnnotation.Clickable(
                tag = action.id,
                styles = raftMarkdownRichTextTagLinkStyles(token.chrome, busy = busy),
                linkInteractionListener = LinkInteractionListener { onOpenAction(action) }
            )
        ) {
            // The chip box is an annotation painted by raftInlineDecorations.
            withRaftInlineBox(boxStyle) {
                val fontSizeStyle = raftMarkdownRichTextTagFontSizeStyle(token.chrome)
                val appendChipText: AnnotatedString.Builder.() -> Unit = {
                    // One box on the web (`inline-flex … truncate`): the label never wraps inside.
                    append(label.withRaftInlineChipGlue())
                    val namesakeHandle = if (mention) rendererInput.mentionNamesakeHandleFor(action) else null
                    if (!namesakeHandle.isNullOrBlank()) {
                        append(" ")
                        val tagColor =
                            (token.chrome ?: RaftRichTextChromeKind.OrdinaryMention).styleToken.toTagSpanStyle().color
                        val baseSp =
                            if (rendererInput.mentionReadFontSize.isSp) {
                                rendererInput.mentionReadFontSize.value
                            } else {
                                RaftTextSize.Content.value
                            }
                        withStyle(
                            SpanStyle(
                                fontFamily = raftMonoFamilyForWeight(FontWeight.Normal),
                                fontSize = (baseSp * MentionNamesakeHandleFontScale).sp,
                                fontWeight = FontWeight.Normal,
                                color = tagColor.copy(alpha = MentionNamesakeHandleAlpha),
                            )
                        ) {
                            append(namesakeHandle.withRaftInlineChipGlue())
                        }
                    }
                    if (busy) {
                        // A glued spacer + word joiner keeps the label and spinner on one line.
                        appendRaftInlineSpacer(RaftMarkdownTaskChipSpinnerGap, leading = false)
                        append(RaftMarkdownTaskChipWordJoiner)
                        appendInlineContent(raftMarkdownActionSpinnerInlineId(action.id), "\uFFFC")
                    }
                }
                if (fontSizeStyle == null) appendChipText() else withStyle(fontSizeStyle) { appendChipText() }
            }
        }
        if (externalProjectionId != null) pop()
        if (mention) pop()
        pop()
    }
    rendererInput.mentionReadStateFor(action)?.let { read -> appendRaftMarkdownMentionReadBadge(read) }
}

/**
 * Task ref on a surface with a task source: raft-ui inline `TaskChip` in the task's status colours,
 * or the neutral muted badge for an unknown task (web MessageItem `renderTaskBadge`).
 */
private fun AnnotatedString.Builder.appendRaftRichTextTaskChipToken(
    token: RaftRichTextInlineToken,
    action: RaftRichTextAction,
    label: String,
    taskStatuses: Map<Int, TaskStatus>,
    taskRefStatuses: Map<String, TaskStatus>,
    onOpenAction: (RaftRichTextAction) -> Unit,
    pending: Boolean = false,
) {
    val busy = token.active && token.trailingIndicator.isEmpty()
    val baseStyle =
        raftMarkdownTaskChipStyle(
            if (pending) TaskStatus.Unknown else raftMarkdownTaskChipStatus(action, taskStatuses, taskRefStatuses)
        )
    val style = if (busy) baseStyle.raftBusyDimmed() else baseStyle
    withRaftInlineChipGaps(style.box) {
        pushStringAnnotation(
            tag = RaftMarkdownTagAnnotationTag,
            annotation = action.id
        )
        withLink(
            LinkAnnotation.Clickable(
                tag = action.id,
                styles = style.linkStyles(busy = busy),
                linkInteractionListener = LinkInteractionListener { onOpenAction(action) }
            )
        ) {
            appendRaftMarkdownTaskChip(style, label) {
                if (busy) {
                    // A glued spacer + word joiner keeps the label and spinner on one line.
                    appendRaftInlineSpacer(RaftMarkdownTaskChipSpinnerGap, leading = false)
                    append(RaftMarkdownTaskChipWordJoiner)
                    appendInlineContent(raftMarkdownActionSpinnerInlineId(action.id), "\uFFFC")
                }
            }
        }
        pop()
    }
}

internal fun resolveRaftRichTextTokenLabel(
    token: RaftRichTextInlineToken,
    resolvedLabel: String?
): String =
    resolvedLabel
        ?.takeIf { it.isNotBlank() }
        ?.plus(token.trailingIndicator)
        ?: token.text

private fun RaftRichTextAction.toThreadMarkdownTag(): ThreadMarkdownTag =
    ThreadMarkdownTag(
        label = label,
        kind =
            when (refKind) {
                RaftRichTextRefKind.Channel -> ThreadMarkdownTagKind.Channel
                RaftRichTextRefKind.Thread -> ThreadMarkdownTagKind.ChannelThread
                RaftRichTextRefKind.DirectMessageThread -> ThreadMarkdownTagKind.DirectMessageThread
                RaftRichTextRefKind.DirectMessage -> ThreadMarkdownTagKind.DirectMessage
                RaftRichTextRefKind.Task -> ThreadMarkdownTagKind.Task
                RaftRichTextRefKind.Message -> ThreadMarkdownTagKind.Message
                RaftRichTextRefKind.UserMention -> ThreadMarkdownTagKind.UserMention
                RaftRichTextRefKind.ExternalMention -> ThreadMarkdownTagKind.ExternalMention
                RaftRichTextRefKind.Lounge -> ThreadMarkdownTagKind.Lounge
                RaftRichTextRefKind.LoungeThread -> ThreadMarkdownTagKind.LoungeThread
            },
        channelName = channelName,
        threadShortId = threadShortId,
        directMessagePeerName = directMessagePeerName,
        loungeAgentName = loungeAgentName,
        externalProjectionId = externalProjectionId
    )

/**
 * The text's accessibility text without the layout-only characters (break marks, word joiners,
 * chip gap placeholders: [raftTextWithoutInlineGaps]), so TalkBack / VoiceOver and semantics
 * finders read what the source says. Outermost on the text, it overrides the text node's own.
 */
internal fun Modifier.raftMarkdownReadableSemantics(text: AnnotatedString): Modifier {
    val readable = text.raftTextWithoutInlineGaps()
    if (readable == text.text) return this
    return semantics { this.text = AnnotatedString(readable) }
}

private object RaftMarkdownTextProvider : TextProvider {
    @Composable
    override fun Text(
        text: String,
        modifier: Modifier,
        color: Color,
        fontSize: TextUnit,
        fontStyle: FontStyle?,
        fontWeight: FontWeight?,
        fontFamily: androidx.compose.ui.text.font.FontFamily?,
        letterSpacing: TextUnit,
        textDecoration: TextDecoration?,
        textAlign: TextAlign?,
        lineHeight: TextUnit,
        overflow: TextOverflow,
        softWrap: Boolean,
        maxLines: Int,
        minLines: Int,
        onTextLayout: ((TextLayoutResult) -> Unit)?,
        style: TextStyle
    ) {
        // The CJK line box (RaftCjkLineHeight.kt) on the text as written: RaftText's rule, here
        // because markdown text never goes through RaftText.
        val resolvedStyle = style.raftMarkdownUserContentLocale().withResolvedRaftFontFamily().raftMarkdownCjkLineBox(text, fontSize, lineHeight)
        val markdownOverflow = raftMarkdownContentOverflow(overflow)
        val bodyClick = LocalRaftMarkdownBodyClick.current
        // A drag from a link in another paragraph can extend into this one (RaftMarkdownLinkDragSelect.kt).
        val linkDrag = rememberRaftMarkdownLinkDragText()
        // Screen readers and node finders read the source's characters, not the layout-only ones.
        val semanticsModifier = remember(text) { Modifier.raftMarkdownReadableSemantics(AnnotatedString(text)) }
        val textModifier =
            semanticsModifier.then(
                linkDrag?.let { (selection, entry) -> modifier.raftMarkdownLinkDragSelect(selection, entry, hasLinks = false) } ?: modifier
            )
        val textLayout: ((TextLayoutResult) -> Unit)? =
            if (linkDrag == null) {
                onTextLayout
            } else {
                val entry = linkDrag.second
                remember(entry, onTextLayout) {
                    { result ->
                        entry.layout = result
                        onTextLayout?.invoke(result)
                    }
                }
            }
        val findQuery = LocalRaftMarkdownFindQuery.current
        val highlightSpec = LocalRaftMarkdownHighlightSpec.current
        // CJK/Latin gaps (RaftAutospace.kt) as letter-spacing spans: the characters stay as written.
        val autospaced = rememberRaftMarkdownAutospacedOrNull(text, resolvedStyle.raftMarkdownAutospaceStyle(fontSize, letterSpacing, fontFamily))
        if (autospaced == null && bodyClick == null && raftMarkdownHighlightRanges(text, findQuery, highlightSpec).isEmpty()) {
            KuiklyText(
                text = text,
                modifier = textModifier,
                color = color,
                fontSize = fontSize,
                fontStyle = fontStyle,
                fontWeight = fontWeight,
                fontFamily = fontFamily ?: resolvedStyle.fontFamily,
                letterSpacing = letterSpacing,
                textDecoration = textDecoration,
                textAlign = textAlign,
                lineHeight = lineHeight,
                overflow = markdownOverflow,
                softWrap = softWrap,
                maxLines = maxLines,
                minLines = minLines,
                onTextLayout = textLayout,
                style = resolvedStyle
            )
        } else {
            val displayText =
                remember(autospaced, text, findQuery, highlightSpec, bodyClick) {
                    (autospaced ?: AnnotatedString(text))
                        .withRaftMarkdownHighlightMarks(findQuery, highlightSpec)
                        .withRaftMarkdownBodyClick(bodyClick)
                }
            val autospaceRenderNodeModifier = raftAutospaceRenderNodeModifier(hasAutospaceSpans = autospaced != null)
            KuiklyText(
                text = displayText,
                modifier = textModifier.then(autospaceRenderNodeModifier),
                color = color,
                fontSize = fontSize,
                fontStyle = fontStyle,
                fontWeight = fontWeight,
                fontFamily = fontFamily ?: resolvedStyle.fontFamily,
                letterSpacing = letterSpacing,
                textDecoration = textDecoration,
                textAlign = textAlign,
                lineHeight = lineHeight,
                overflow = markdownOverflow,
                softWrap = softWrap,
                maxLines = maxLines,
                minLines = minLines,
                inlineContent = emptyMap(),
                onTextLayout = textLayout ?: EmptyRaftMarkdownTextLayout,
                style = resolvedStyle
            )
        }
    }

    @Composable
    override fun RichText(
        text: AnnotatedString,
        modifier: Modifier,
        color: Color,
        fontSize: TextUnit,
        fontStyle: FontStyle?,
        fontWeight: FontWeight?,
        fontFamily: androidx.compose.ui.text.font.FontFamily?,
        letterSpacing: TextUnit,
        textDecoration: TextDecoration?,
        textAlign: TextAlign?,
        lineHeight: TextUnit,
        overflow: TextOverflow,
        softWrap: Boolean,
        maxLines: Int,
        minLines: Int,
        inlineContent: Map<String, InlineTextContent>,
        onTextLayout: (TextLayoutResult) -> Unit,
        style: TextStyle
    ) {
        val resolvedStyle = style.raftMarkdownUserContentLocale().withResolvedRaftFontFamily()
        val markdownOverflow = raftMarkdownContentOverflow(overflow)
        val bodyClick = LocalRaftMarkdownBodyClick.current
        val permalinkLabelResolver = LocalRaftMessagePermalinkLabelResolver.current
        val unavailableQuotedPermalink = LocalRaftUnavailableQuotedPermalink.current
        val unavailableLinkLabel =
            if (unavailableQuotedPermalink != null) {
                stringResource(Res.string.thread_quoted_permalink_unavailable_link)
            } else {
                ""
            }
        val renderMessagePermalinksAsTag =
            LocalRaftMarkdownRenderConfig.current.renderMessagePermalinksAsTag
        val permalinkUriHandler = LocalUriHandler.current
        val permalinkCoroutineScope = rememberCoroutineScope()
        // The permalink chip box and link styles carry theme colours, so the theme (the resolved
        // colours: mode and server theme) is a key.
        val permalinkThemeColors = RaftAppThemeState.colors
        val permalinkContent =
            remember(
                text,
                permalinkLabelResolver,
                unavailableQuotedPermalink,
                unavailableLinkLabel,
                permalinkUriHandler,
                renderMessagePermalinksAsTag,
                permalinkThemeColors,
            ) {
                text.withRaftMessagePermalinkRenderConfig(
                    config =
                        RaftMarkdownRenderConfig(
                            renderMessagePermalinksAsTag = renderMessagePermalinksAsTag,
                        ),
                    resolveLabel = permalinkLabelResolver,
                    unavailable = unavailableQuotedPermalink,
                    unavailableLabel = unavailableLinkLabel,
                ) { url ->
                    permalinkCoroutineScope.launch { permalinkUriHandler.openUri(url) }
                }
            }
        // App links the message's previews turned into chips (artin #20 lane L).
        val appLinkChips = LocalRaftAppLinkChips.current
        val appLinkContent =
            remember(permalinkContent.text, appLinkChips, permalinkUriHandler, permalinkThemeColors) {
                // A chip that fails to draw is the author's link again, never the conversation's end (#triage:#351).
                try {
                    permalinkContent.text.withRaftAppLinkChipContent(appLinkChips) { url ->
                        permalinkCoroutineScope.launch { permalinkUriHandler.openUri(url) }
                    }
                } catch (error: Exception) {
                    raftLogWarn("RaftMarkdown", "link chips failed, the author's links kept: ${error::class.simpleName}: ${error.message}")
                    RaftAppLinkChipContent(permalinkContent.text, emptyMap())
                }
            }
        val styledText = remember(appLinkContent.text, resolvedStyle, permalinkThemeColors) {
            appLinkContent.text.withRaftMarkdownSpanFonts(resolvedStyle).withRaftMarkdownLinkUnderlines()
        }
        val isRtl = resolvedStyle.textDirection == TextDirection.Rtl || LocalLayoutDirection.current == LayoutDirection.Rtl
        val inert = LocalRaftMarkdownInert.current
        val resolvedText =
            remember(styledText, bodyClick, isRtl, inert) {
                if (inert) return@remember styledText.withoutRaftMarkdownLinks()
                // A chip's painted padding taps as the chip, never as the body (task #wg-mobile:#9).
                // Add chip gap links before bidi isolation so each chip + its flanking gaps stay in
                // a single FSI..PDI isolate when laid out inside an RTL paragraph (botiverse/slock #15039).
                val chipGapText = styledText.withRaftInlineChipGapLinks()
                val bidiText = if (isRtl) chipGapText.withRaftRtlLinkBidiIsolation() else chipGapText
                bidiText.withRaftMarkdownBodyClick(bodyClick)
            }
        // The CJK line box (RaftCjkLineHeight.kt) on the text as laid out, chip labels included:
        // RaftText's rule, here because markdown text never goes through RaftText. Only the layout
        // style takes it; the span fonts above stay keyed on resolvedStyle.
        val layoutStyle = resolvedStyle.raftMarkdownCjkLineBox(resolvedText, fontSize, lineHeight)
        val rawResolvedInlineContent =
            remember(resolvedText, inlineContent, permalinkContent, appLinkContent) {
                resolvedText.filteredRaftMarkdownInlineContent(
                    inlineContent + permalinkContent.inlineContent + appLinkContent.inlineContent +
                        raftInlineGapInlineContent(resolvedText.raftMarkdownInlineContentIds())
                )
            }
        // Collapse resolved multi-char InlineTextContent placeholders (inline math TeX source,
        // inline image URLs) to a single `\uFFFC` so Skia's Paragraph offsets stay 1-to-1 with
        // AnnotatedString offsets on iOS & Desktop (#proj-mobile:#594 / Hands 8dcfe08e).
        val collapsedPlaceholders =
            remember(resolvedText, rawResolvedInlineContent) {
                resolvedText.withCollapsedSingleCharInlinePlaceholders(rawResolvedInlineContent)
            }
        // CJK/Latin gaps (RaftAutospace.kt): letter-spacing spans only, so every offset below (links,
        // mentions, decorations, placeholders) is unchanged; inline code keeps none, as on the web.
        val layoutText =
            rememberRaftMarkdownAutospaced(
                collapsedPlaceholders.text,
                resolvedStyle.raftMarkdownAutospaceStyle(fontSize, letterSpacing, fontFamily),
            )
        val resolvedInlineContent = collapsedPlaceholders.inlineContent
        logMarkdownSpike(
            phase = "markdown.diagnostics.rich_text",
            durationUs = 0L,
            bodyLength = layoutText.length,
            extra = {
                "textLength=${layoutText.text.length} " +
                    "spanStyles=${layoutText.spanStyles.size} " +
                    "stringAnnotations=${layoutText.getStringAnnotations(0, layoutText.length).size} " +
                    "linkAnnotations=${layoutText.getLinkAnnotations(0, layoutText.length).size} " +
                    "incomingInlineContent=${inlineContent.size} " +
                    "resolvedInlineContent=${resolvedInlineContent.size} " +
                    "inlineIds=${layoutText.raftMarkdownInlineContentIds().size}"
            }
        )
        var lastLayoutSignature by remember { mutableStateOf<RaftMarkdownTextLayoutSignature?>(null) }
        val resolvedOnTextLayout: (TextLayoutResult) -> Unit =
            if (resolvedInlineContent.isEmpty()) {
                { result ->
                    logMarkdownSpike(
                        phase = "markdown.diagnostics.rich_text_layout",
                        durationUs = 0L,
                        bodyLength = layoutText.length,
                        extra = {
                            "size=${result.size.width}x${result.size.height} " +
                                "placeholderRects=${result.placeholderRects.size} " +
                                "inlineContent=0"
                        }
                    )
                    onTextLayout(result)
                }
            } else {
                { result ->
                    val signature =
                        RaftMarkdownTextLayoutSignature(
                            size = result.size,
                            placeholderRects = result.placeholderRects.toList()
                        )
                    if (signature != lastLayoutSignature) {
                        lastLayoutSignature = signature
                        logMarkdownSpike(
                            phase = "markdown.diagnostics.rich_text_layout",
                            durationUs = 0L,
                            bodyLength = layoutText.length,
                            extra = {
                                "size=${result.size.width}x${result.size.height} " +
                                    "placeholderRects=${result.placeholderRects.size} " +
                                    "nullPlaceholderRects=${result.placeholderRects.count { it == null }} " +
                                    "inlineContent=${resolvedInlineContent.size}"
                            }
                        )
                        onTextLayout(result)
                    }
                }
            }
        val inlineDecorations =
            remember(layoutText, resolvedStyle.fontSize, fontSize) {
                layoutText.raftInlineDecorations(
                    if (fontSize.isSpecified) fontSize else resolvedStyle.fontSize
                )
            }
        val decorationLayoutState = remember(layoutText) { mutableStateOf<TextLayoutResult?>(null) }
        // raft-ui markdown link hover (a mouse or trackpad, never a finger): the text deepens toward
        // the ink and its underline takes the text's full colour. Chips are never underlined
        // links, so they never change here.
        val hoveredLinkState = remember(layoutText) { mutableStateOf<IntRange?>(null) }
        val hoveredLink = hoveredLinkState.value
        val hoverInk = raftMarkdownLinkHoverInk()
        val findQuery = LocalRaftMarkdownFindQuery.current
        val highlightSpec = LocalRaftMarkdownHighlightSpec.current
        val displayText =
            remember(layoutText, hoveredLink, hoverInk, findQuery, highlightSpec) {
                layoutText
                    .withRaftMarkdownHighlightMarks(findQuery, highlightSpec)
                    .withRaftMarkdownLinkHover(hoveredLink, hoverInk)
            }
        // The tint restyles the text, and Compose drops a selection in a text that changes: while
        // the body holds a selection (a mouse drag across a link included) the tint stays as it is.
        val bodySelection = LocalRaftMarkdownLinkDragSelection.current
        // ...and once the selection is gone, the tint it held drops (the pointer may have left).
        val holdsSelection = bodySelection?.holdsSelection == true
        if (holdsSelection) {
            DisposableEffect(hoveredLinkState) {
                onDispose { if (hoveredLinkState.value != null) hoveredLinkState.value = null }
            }
        }
        val hoverModifier =
            remember(inlineDecorations, bodySelection, decorationLayoutState, hoveredLinkState, inert) {
                if (inert || inlineDecorations.underlines.isEmpty()) {
                    Modifier
                } else {
                    Modifier.raftPointerHoverPosition { position ->
                        if (bodySelection?.holdsSelection == true) return@raftPointerHoverPosition
                        val next =
                            position?.let { at ->
                                decorationLayoutState.value?.let { raftMarkdownUnderlinedLinkAt(it, inlineDecorations, at) }
                            }
                        if (next != hoveredLinkState.value) hoveredLinkState.value = next
                    }
                }
            }
        // An @mention's profile card under a mouse or trackpad pointer (web MentionLink), where the
        // page provides who mentions are (the Thread message list); otherwise the text as it was.
        val mentionCards = rememberRaftMarkdownMentionPreviewCards(layoutText)
        val externalMentionPinRegistry = LocalRaftExternalMentionPinRegistry.current
        if (externalMentionPinRegistry != null && mentionCards != null && mentionCards.hasExternalSpans) {
            DisposableEffect(externalMentionPinRegistry, mentionCards) {
                externalMentionPinRegistry.register(mentionCards)
                onDispose { externalMentionPinRegistry.unregister(mentionCards) }
            }
        }
        // An App link card chip's item card under a mouse or trackpad pointer (web AppLinkHoverCard).
        val appLinkCards = rememberRaftMarkdownAppLinkHoverCards(layoutText)
        // The hovered link's destination in the page's link status (a browser's status bar).
        val linkHoverStatus = rememberRaftMarkdownLinkHoverStatus(layoutText)
        val linkHoverStatusModifier =
            remember(linkHoverStatus) {
                linkHoverStatus?.let { Modifier.raftMarkdownLinkHoverStatus(it) } ?: Modifier
            }
        val hasLinks = remember(layoutText) { layoutText.hasLinkAnnotations(0, layoutText.length) }
        // In a selectable message body, a mouse drag from a link selects (RaftMarkdownLinkDragSelect.kt).
        val linkDrag = rememberRaftMarkdownLinkDragText()
        val linkDragModifier =
            remember(linkDrag, hasLinks) {
                linkDrag?.let { (selection, entry) ->
                    Modifier.raftMarkdownLinkDragSelect(selection, entry, hasLinks = hasLinks)
                } ?: Modifier
            }
        // In a message row, a finger's long press on a link opens the message's menu with the link
        // (RaftMarkdownLinkLongPress.kt); elsewhere links keep only their own click.
        val linkLongPress = LocalRaftMarkdownLinkLongPress.current
        val linkLongPressText = remember { RaftMarkdownLinkLongPressText() }
        val linkLongPressModifier =
            remember(linkLongPress, linkLongPressText, hasLinks) {
                if (linkLongPress != null && hasLinks) {
                    Modifier.raftMarkdownLinkLongPress(linkLongPress, linkLongPressText)
                } else {
                    Modifier
                }
            }
        val inlineDecorationsModifier =
            remember(inlineDecorations, decorationLayoutState, hoveredLinkState, hoverInk) {
                Modifier.raftInlineDecorations(
                    decorations = inlineDecorations,
                    hovered = { hoveredLinkState.value?.let { it to hoverInk } },
                    layout = { decorationLayoutState.value },
                )
            }
        // Only isolate in a sub-RenderNode on Android when autospace spans were actually emitted
        // (`layoutText !== collapsedPlaceholders.text`); placed INNERMOST after `inlineDecorationsModifier`
        // so `decorationLayoutState` updates only invalidate the outer `drawBehind`, not the text RenderNode.
        val autospaceRenderNodeModifier =
            raftAutospaceRenderNodeModifier(hasAutospaceSpans = layoutText !== collapsedPlaceholders.text)
        // Keep KuiklyText's onTextLayout identity-stable across recompositions when the caller's
        // onTextLayout hasn't changed so unchanged autospaced paragraphs never invalidate
        // TextAnnotatedStringNode measurement/draw. When hover/preview/drag helpers are recreated
        // with layout=null while displayText stays unchanged, replay the last matching layout
        // result in SideEffect so those helpers never stay stuck at layout=null.
        val layoutCallbackHolder = remember { RaftMarkdownRichTextLayoutHolder() }
        SideEffect {
            layoutCallbackHolder.onLayout = { result ->
                layoutCallbackHolder.lastResult = result
                if (!inlineDecorations.isEmpty) decorationLayoutState.value = result
                mentionCards?.layout = result
                appLinkCards?.layout = result
                linkHoverStatus?.layout = result
                linkDrag?.second?.layout = result
                linkLongPressText.layout = result
                resolvedOnTextLayout(result)
            }
            val cachedLayout = layoutCallbackHolder.lastResult
            if (cachedLayout != null && cachedLayout.layoutInput.text == displayText) {
                if (!inlineDecorations.isEmpty && decorationLayoutState.value == null) decorationLayoutState.value = cachedLayout
                if (mentionCards != null && mentionCards.layout == null) mentionCards.layout = cachedLayout
                if (appLinkCards != null && appLinkCards.layout == null) appLinkCards.layout = cachedLayout
                if (linkHoverStatus != null && linkHoverStatus.layout == null) linkHoverStatus.layout = cachedLayout
                if (linkDrag != null && linkDrag.second.layout == null) linkDrag.second.layout = cachedLayout
                if (linkLongPressText.layout == null) linkLongPressText.layout = cachedLayout
            }
        }
        val stableOnTextLayout: (TextLayoutResult) -> Unit =
            remember(layoutCallbackHolder, onTextLayout) {
                { result -> layoutCallbackHolder.onLayout(result) }
            }
        // Screen readers and node finders read the source's characters (including raw math source),
        // not the layout-only gap or collapsed placeholder characters.
        val semanticsModifier = remember(resolvedText) { Modifier.raftMarkdownReadableSemantics(resolvedText) }
        val text: @Composable (Modifier) -> Unit = { textModifier ->
            KuiklyText(
                text = displayText,
                modifier =
                    semanticsModifier
                        .then(textModifier)
                        .then(hoverModifier)
                        .then(linkHoverStatusModifier)
                        .then(linkDragModifier)
                        .then(linkLongPressModifier)
                        .then(inlineDecorationsModifier)
                        .then(autospaceRenderNodeModifier),
                color = color,
                fontSize = fontSize,
                fontStyle = fontStyle,
                fontWeight = fontWeight,
                fontFamily = fontFamily ?: resolvedStyle.fontFamily,
                letterSpacing = letterSpacing,
                textDecoration = textDecoration,
                textAlign = textAlign,
                lineHeight = lineHeight,
                overflow = markdownOverflow,
                softWrap = softWrap,
                maxLines = maxLines,
                minLines = minLines,
                inlineContent = resolvedInlineContent,
                onTextLayout = stableOnTextLayout,
                style = layoutStyle
            )
        }
        val appLinkHost = LocalRaftAppLinkChips.current
        when {
            appLinkCards != null && appLinkHost != null ->
                // The cards' popups sit in a box round the text, so their anchors (the chip's words,
                // from the text's layout) are in the popup's own coordinates.
                Box(modifier, propagateMinConstraints = true) {
                    val withAppLinks: @Composable (Modifier) -> Unit = { textModifier -> text(textModifier.raftMarkdownAppLinkHover(appLinkCards)) }
                    if (mentionCards == null) withAppLinks(Modifier) else RaftMarkdownMentionPreviewCardHost(mentionCards, Modifier, withAppLinks)
                    appLinkCards.Popups(appLinkHost)
                }
            mentionCards == null -> text(modifier)
            else -> RaftMarkdownMentionPreviewCardHost(mentionCards, modifier, text)
        }
    }
}

internal fun AnnotatedString.withRaftMarkdownBodyClick(onClick: (() -> Unit)?): AnnotatedString {
    if (onClick == null || isEmpty()) return this
    val occupiedRanges =
        getLinkAnnotations(0, length)
            .map { it.start until it.end }
            .sortedBy { it.first }
    val openBody =
        LinkAnnotation.Clickable(
            tag = RaftMarkdownBodyClickTag,
            // The body looks as it is: a null style would get Material3 Text's default link look.
            styles = RaftUnstyledLinkStyles,
            linkInteractionListener = LinkInteractionListener { onClick() }
        )
    return AnnotatedString.Builder(length)
        .apply {
            append(text)
            spanStyles.forEach { range -> addStyle(range.item, range.start, range.end) }
            paragraphStyles.forEach { range -> addStyle(range.item, range.start, range.end) }
            getStringAnnotations(0, length).forEach { range ->
                addStringAnnotation(range.tag, range.item, range.start, range.end)
            }
            getLinkAnnotations(0, length).forEach { range ->
                when (val link = range.item) {
                    is LinkAnnotation.Url -> addLink(link, range.start, range.end)
                    is LinkAnnotation.Clickable -> addLink(link, range.start, range.end)
                }
            }
            var cursor = 0
            occupiedRanges.forEach { range ->
                val start = range.first.coerceIn(0, length)
                val endExclusive = (range.last + 1).coerceIn(start, length)
                if (start > cursor) addLink(openBody, cursor, start)
                cursor = maxOf(cursor, endExclusive)
            }
            if (cursor < length) addLink(openBody, cursor, length)
        }
        .toAnnotatedString()
}

internal fun raftMarkdownContentOverflow(overflow: TextOverflow): TextOverflow =
    if (overflow == TextOverflow.Ellipsis) TextOverflow.Clip else overflow

/**
 * The size and line height a provider text is laid out with: `Text` lays [fontSize] and
 * [lineHeight] over the style where they are specified. The vendor's MarkdownBasicText merges both
 * into the style and passes them Unspecified (this style as it is), but the CJK rule must see the
 * final values whoever calls.
 */
internal fun TextStyle.withRaftMarkdownLineMetrics(fontSize: TextUnit, lineHeight: TextUnit): TextStyle =
    if (!fontSize.isSpecified && !lineHeight.isSpecified) {
        this
    } else {
        copy(
            fontSize = if (fontSize.isSpecified) fontSize else this.fontSize,
            lineHeight = if (lineHeight.isSpecified) lineHeight else this.lineHeight,
        )
    }

/**
 * This style with the CJK line box ([forCjkLineBox]) where [text] needs it: on Android, a line
 * holding Han, kana or Hangul under a line height below the fallback font's (a heading's
 * leading-tight, a 13/18 comment) would otherwise grow past the Web's line box. The style's
 * line box is [build.raft.designsystem.theme.RaftTypography.CssLineHeightStyle]: the vendor's
 * merge drops `lineHeightStyle`, and withResolvedRaftFontFamily puts the CSS one back.
 */
@Composable
private fun TextStyle.raftMarkdownCjkLineBox(text: CharSequence, fontSize: TextUnit, lineHeight: TextUnit): TextStyle {
    val lineBox = withRaftMarkdownLineMetrics(fontSize, lineHeight).forCjkLineBox(text).lineHeightStyle
    return if (lineBox == lineHeightStyle) this else copy(lineHeightStyle = lineBox)
}

/**
 * Markdown is user content ([raftMarkdownTypography] marks every style zh-Hans), but the vendor's
 * `TextStyle.merge` drops `localeList` on the way to this provider, and [withResolvedRaftFontFamily]
 * then filled in the UI's locale: with a Japanese UI, Han in a message took Japanese forms. A style
 * that reaches the provider with no locale gets the user-content one back; one set on purpose stays.
 */
internal fun TextStyle.raftMarkdownUserContentLocale(): TextStyle =
    if (localeList == null) withRaftUserContentLocale() else this

private data class RaftMarkdownTextLayoutSignature(
    val size: IntSize,
    val placeholderRects: List<Rect?>
)

private fun AnnotatedString.hasRaftMarkdownInlineContentPlaceholders(): Boolean =
    hasStringAnnotations(RaftMarkdownInlineContentTag, 0, text.length)

internal fun AnnotatedString.raftMarkdownInlineContentIds(): Set<String> =
    getStringAnnotations(RaftMarkdownInlineContentTag, 0, text.length)
        .mapTo(mutableSetOf()) { it.item }

internal fun AnnotatedString.filteredRaftMarkdownInlineContent(
    inlineContent: Map<String, InlineTextContent>
): Map<String, InlineTextContent> {
    if (inlineContent.isEmpty() || !hasRaftMarkdownInlineContentPlaceholders()) {
        return emptyMap()
    }
    val ids = raftMarkdownInlineContentIds()
    if (ids.isEmpty()) return emptyMap()
    return if (ids.size == inlineContent.size && inlineContent.keys.containsAll(ids)) {
        inlineContent
    } else {
        inlineContent.filterKeys { it in ids }
    }
}

private const val RaftMarkdownInlineContentTag = "androidx.compose.foundation.text.inlineContent"
internal const val RaftMarkdownTagAnnotationTag = "raft.build.markdown.tag"
// Chrome-related fields are platform-derived (task #441): declaring
// consumesChromeTokens/hasDrawAdapter=true in commonMain overclaimed platforms
// whose native renderer doesn't draw the chip chrome (it was hardcoded true
// while one renderer had no chip at all). Document/action/style-token consumption is
// shared-side behavior and genuinely platform-independent.
internal val RaftMarkdownRendererRichTextCapabilities: RaftRichTextCapabilities
    get() {
        val platformCaps = raftRichTextPlatformCaps()
        val chromeRenders = platformCaps.inlineCodeChrome && platformCaps.raftRefChrome
        return RaftRichTextCapabilities(
            consumesDocument = true,
            consumesChromeTokens = chromeRenders,
            consumesActions = true,
            consumesStyleTokens = true,
            hasMeasurementAdapter = chromeRenders,
            hasDrawAdapter = chromeRenders,
            hasHitTestAdapter = true,
            declaredDivergences = platformCaps.declaredDivergences
        )
    }

/**
 * A message paragraph with its CJK/Latin gaps ([withRaftAutospace]) where [LocalRaftTextAutospace]
 * is on: once per paragraph text and style while it stays composed, traced as
 * [RaftMarkdownTraceNames.AUTOSPACE] (Perfetto; a spike over [MarkdownSpikeThresholdUs] is logged).
 * Inline code keeps none, as web code keeps `no-autospace`.
 */
@Composable
private fun rememberRaftMarkdownAutospaced(text: AnnotatedString, style: TextStyle): AnnotatedString {
    val autospace = LocalRaftTextAutospace.current ?: return text
    if (autospace.isCode(style.toSpanStyle())) return text
    val base = raftAutospaceBaseEm(style.fontSize, style.letterSpacing)
    return remember(text, base, autospace) {
        traceMarkdownSectionNonComposable(RaftMarkdownTraceNames.AUTOSPACE) {
            text.withRaftAutospace(base, autospace.isCode, RAFT_RICHTEXT_INLINE_CODE_ANNOTATION_TAG, autospace.chinese)
        }
    }
}

/** [rememberRaftMarkdownAutospaced] for a plain paragraph: null where nothing changes. */
@Composable
private fun rememberRaftMarkdownAutospacedOrNull(text: String, style: TextStyle): AnnotatedString? {
    val autospace = LocalRaftTextAutospace.current ?: return null
    if (autospace.isCode(style.toSpanStyle())) return null
    val base = raftAutospaceBaseEm(style.fontSize, style.letterSpacing)
    return remember(text, base, autospace) {
        traceMarkdownSectionNonComposable(RaftMarkdownTraceNames.AUTOSPACE) { raftAutospacedOrNull(text, base, autospace.chinese) }
    }
}

/** The style a markdown text is laid out with, as far as auto spacing needs it (size, letter spacing, face). */
private fun TextStyle.raftMarkdownAutospaceStyle(
    fontSize: TextUnit,
    letterSpacing: TextUnit,
    fontFamily: FontFamily?,
): TextStyle = merge(TextStyle(fontSize = fontSize, letterSpacing = letterSpacing, fontFamily = fontFamily))

internal fun AnnotatedString.withRaftMarkdownSpanFonts(baseStyle: TextStyle): AnnotatedString {
    if (spanStyles.isEmpty()) return this

    val resolvedBase = baseStyle.withResolvedRaftFontFamily()
    val inlineCodeRanges =
        getStringAnnotations(
            RAFT_RICHTEXT_INLINE_CODE_ANNOTATION_TAG,
            start = 0,
            end = length,
        )
    val builder = AnnotatedString.Builder(length)
    builder.append(this)
    spanStyles.forEach { range ->
        val explicitWeight = range.item.fontWeight
        val shouldNormalizeFamily =
            range.item.fontFamily == null ||
                range.item.fontFamily == FontFamily.Monospace
        val family =
            when {
                // Monospace intent (code spans) maps to Space Mono for react
                // parity (task #407) — NOT the Slock body family, which made
                // inline code render in Space Grotesk (bigger x-height, denser)
                // than react's Space Mono.
                range.item.fontFamily == FontFamily.Monospace ->
                    raftMonoFamilyForWeight(explicitWeight)
                shouldNormalizeFamily ->
                    explicitWeight?.let(::raftFontFamilyForWeight) ?: resolvedBase.fontFamily
                else -> range.item.fontFamily
            }
        if (shouldNormalizeFamily &&
            (range.item.fontFamily == FontFamily.Monospace || family != resolvedBase.fontFamily)
        ) {
            // Space Grotesk spans carry the weight their face encodes (when the platform keeps
            // it) so CJK fallback glyphs in **bold** render bold too; mono stays Regular-weighted.
            val spanWeight =
                when {
                    range.item.fontFamily == FontFamily.Monospace -> FontWeight.Normal
                    explicitWeight != null ->
                        build.raft.app.raftSpanStyleForWeight(explicitWeight).fontWeight ?: FontWeight.Normal
                    else -> resolvedBase.fontWeight ?: FontWeight.Normal
                }
            builder.addStyle(
                SpanStyle(
                    fontFamily = family,
                    fontWeight = spanWeight
                ),
                range.start,
                range.end
            )
        }
    }
    inlineCodeRanges.forEach { range ->
        builder.addStyle(
            SpanStyle(
                fontFamily = raftMonoFamilyForWeight(FontWeight.Normal),
                fontWeight = FontWeight.Normal,
                // raft-ui InlineCode appearance="message": 0.875em of the sentence, so it
                // follows the message font-size setting and headings.
                fontSize = RAFT_RICHTEXT_INLINE_CHIP_FONT_SIZE_EM.em,
            ),
            range.start,
            range.end,
        )
    }
    return builder.toAnnotatedString()
}

/**
 * Rewrites canonical Raft message-link annotations into one generic boxed
 * text span. The URL remains the click identity; renderer input contains only
 * ordinary text/link data plus a [RaftInlineBoxStyle] annotation.
 */
internal fun AnnotatedString.withRaftMessagePermalinkChips(
    resolveLabel: RaftMessagePermalinkLabelResolver = { null }
): AnnotatedString = withRaftMessagePermalinkChipContent(resolveLabel).text

internal data class RaftMessagePermalinkChipContent(
    val text: AnnotatedString,
    val inlineContent: Map<String, InlineTextContent>
)

internal fun AnnotatedString.withRaftMessagePermalinkRenderConfig(
    config: RaftMarkdownRenderConfig = RaftMarkdownRenderConfig(),
    resolveLabel: RaftMessagePermalinkLabelResolver = { null },
    unavailable: ParsedRaftPermalink? = null,
    unavailableLabel: String = "",
    openUri: (String) -> Unit = {},
): RaftMessagePermalinkChipContent =
    if (config.renderMessagePermalinksAsTag) {
        withRaftMessagePermalinkChipContent(resolveLabel, unavailable, unavailableLabel, openUri)
    } else {
        RaftMessagePermalinkChipContent(
            text = withoutLinksInsideRaftInlineCode(),
            inlineContent = emptyMap(),
        )
    }

private fun AnnotatedString.withRaftMessagePermalinkChipContent(
    resolveLabel: RaftMessagePermalinkLabelResolver = { null },
    unavailable: ParsedRaftPermalink? = null,
    unavailableLabel: String = "",
    openUri: (String) -> Unit = {},
): RaftMessagePermalinkChipContent {
    val source = withoutLinksInsideRaftInlineCode()
    val permalinkLinks =
        source.getLinkAnnotations(0, source.length)
            .mapNotNull { range ->
                val link = range.item as? LinkAnnotation.Url ?: return@mapNotNull null
                val target = link.url.toParsedRaftPermalink() ?: return@mapNotNull null
                Triple(range, link, target)
            }
            .sortedBy { (range, _, _) -> range.start }
    if (permalinkLinks.isEmpty()) {
        return RaftMessagePermalinkChipContent(source, emptyMap())
    }

    val builder = AnnotatedString.Builder(source.length)
    val inlineContent = linkedMapOf<String, InlineTextContent>()
    var cursor = 0
    permalinkLinks.forEach { (range, link, target) ->
        if (range.start < cursor || range.end <= range.start) return@forEach
        builder.append(source, cursor, range.start)
        // web PermalinkReferenceChip: a quote that could not be read is a plain span (no link, no "msg").
        val unavailableChip = unavailable != null && target.sameMessageAs(unavailable)
        val targetLabel =
            if (unavailableChip) unavailableLabel else target.raftMessagePermalinkChipTargetLabel(resolveLabel(target))
        val kindLabel = target.raftMessagePermalinkChipKindLabel()
        val inlinePrefix = "slock-message-permalink-${range.start}-${range.end}"
        val iconId = "$inlinePrefix-icon"
        val iconGapId = "$inlinePrefix-icon-gap"
        val suffixGapId = "$inlinePrefix-suffix-gap"
        val chipBox = raftMessagePermalinkChipBoxStyle()
        builder.withRaftInlineChipGaps(chipBox) {
        withRaftInlineBox(chipBox) {
          // web PermalinkReferenceChip: MessageReferenceChip variant="link" — a 0.875em inline
          // chip with the Link icon, the label and a mono "msg" note, each 4px apart.
          val chipContent: AnnotatedString.Builder.() -> Unit = {
            withStyle(SpanStyle(fontSize = RAFT_RICHTEXT_INLINE_CHIP_FONT_SIZE_EM.em)) {
                appendInlineContent(iconId, "\uFFFC")
                appendInlineContent(iconGapId, "\uFFFC")
                withStyle(raftSpanStyleForWeight(FontWeight.SemiBold).copy(color = RaftColor.TextBlack)) {
                    append(targetLabel)
                }
                if (!unavailableChip) {
                    appendInlineContent(suffixGapId, " ")
                    withStyle(
                        SpanStyle(
                            color = RaftColor.ForegroundHint,
                            // raft-ui `font-mono text-label font-normal`.
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Normal,
                            fontFamily = raftMonoFamilyForWeight(FontWeight.Normal),
                        )
                    ) {
                        append(kindLabel)
                    }
                }
            }
          }
          if (unavailableChip) {
              chipContent()
          } else {
              withLink(
                  LinkAnnotation.Url(
                      url = link.url,
                      styles = raftMessagePermalinkChipLinkStyles(),
                      linkInteractionListener = LinkInteractionListener { clickedLink: LinkAnnotation ->
                          val clickedUrl = clickedLink as? LinkAnnotation.Url ?: return@LinkInteractionListener
                          link.linkInteractionListener?.onClick(clickedUrl) ?: openUri(clickedUrl.url)
                      }
                  ),
                  chipContent,
              )
          }
        }
        }
        inlineContent[iconId] = raftMessagePermalinkIconInlineContent()
        inlineContent[iconGapId] = raftMessagePermalinkSpacerInlineContent(4.sp)
        inlineContent[suffixGapId] = raftMessagePermalinkSpacerInlineContent(4.sp)
        cursor = range.end
    }
    builder.append(source, cursor, source.length)
    return RaftMessagePermalinkChipContent(
        text = builder.toAnnotatedString(),
        inlineContent = inlineContent
    )
}

private fun raftMessagePermalinkIconInlineContent(): InlineTextContent {
    return InlineTextContent(
        placeholder =
            Placeholder(
                width = 12.sp,
                height = 12.sp,
                placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
            )
    ) {
        RaftLucideIcon(
            name = RaftLucideIconName.Link,
            modifier = Modifier.size(12.dp),
            // raft-ui reference chip: `[&_svg]:text-foreground-muted`.
            color = raftArgbHex(RaftColor.ForegroundMuted),
            strokeWidth = 2f,
        )
    }
}

private fun raftMessagePermalinkSpacerInlineContent(width: TextUnit): InlineTextContent =
    InlineTextContent(
        placeholder = Placeholder(width = width, height = 1.sp, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter),
    ) {}

private fun ParsedRaftPermalink.raftMessagePermalinkChipTargetLabel(
    resolvedLabel: String?
): String {
    // Agent Lounge v0: a link into a Lounge is named after the Lounge, never `#<agent>-lounge`.
    build.raft.app.agentLoungeLabelOrNull(channelId.value)?.let { return it }
    val prefix = if (routeKind == build.raft.app.model.ConversationKind.DirectMessage) "@" else "#"
    val name =
        resolvedLabel
            ?.trim()
            ?.removePrefix("#")
            ?.removePrefix("@")
            ?.takeIf(String::isNotBlank)
            ?: return "linked message"
    return "$prefix$name"
}

private fun ParsedRaftPermalink.raftMessagePermalinkChipKindLabel(): String =
    if (threadParentMessageId == null) "msg" else "thread"

/** Markdown parsers may retain autolink annotations inside code spans. */
private fun AnnotatedString.withoutLinksInsideRaftInlineCode(): AnnotatedString {
    val links = getLinkAnnotations(0, length)
    if (links.none { range ->
            getStringAnnotations(
                RAFT_RICHTEXT_INLINE_CODE_ANNOTATION_TAG,
                range.start,
                range.end
            ).isNotEmpty()
        }
    ) {
        return this
    }

    return AnnotatedString.Builder(length)
        .apply {
            append(text)
            spanStyles.forEach { range -> addStyle(range.item, range.start, range.end) }
            paragraphStyles.forEach { range -> addStyle(range.item, range.start, range.end) }
            getStringAnnotations(0, length).forEach { range ->
                addStringAnnotation(range.tag, range.item, range.start, range.end)
            }
            links.forEach { range ->
                val isInlineCode =
                    getStringAnnotations(
                        RAFT_RICHTEXT_INLINE_CODE_ANNOTATION_TAG,
                        range.start,
                        range.end
                    ).isNotEmpty()
                if (!isInlineCode) {
                    when (val link = range.item) {
                        is LinkAnnotation.Url -> addLink(link, range.start, range.end)
                        is LinkAnnotation.Clickable -> addLink(link, range.start, range.end)
                    }
                }
            }
        }
        .toAnnotatedString()
}

// raft-ui inline chip with a leading mark: `bg-info-soft`, 4.5px at each end, `rounded-sticker`,
// no edge (plus mobile's 2dp outer gap, see toInlineBoxSpanStyle).
internal fun raftMessagePermalinkChipBoxStyle(): RaftInlineBoxStyle =
    RaftInlineBoxStyle(
        backgroundColor = RaftColor.InfoSoft,
        paddingStart = 4.5.dp,
        paddingEnd = 4.5.dp,
        paddingTop = RaftRichTextInlineChipVerticalPaddingDp.dp,
        paddingBottom = RaftRichTextInlineChipVerticalPaddingDp.dp,
        marginStart = RaftRichTextInlineChipMarginDp.dp,
        marginEnd = RaftRichTextInlineChipMarginDp.dp,
        cornerRadius = RaftAppRadius.Sticker,
    )

private fun raftMessagePermalinkChipLinkStyles(): TextLinkStyles {
    val base =
        raftSpanStyleForWeight(FontWeight.SemiBold).copy(
            color = RaftColor.TextBlack,
            textDecoration = null,
            background = Color.Unspecified,
        )
    // raft-ui `active:overlay-medium`; link styles cannot reach the box annotation, so a span wash
    // over the chip's text stands in for the overlay.
    return raftChipLinkStyles(base, pressed = base.copy(background = RaftAppThemeState.colors.fillMedium))
}

private object RaftMarkdownPreparedBodyCache {
    private const val MaxEntries = 256
    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<String, String>()

    fun getOrPut(
        body: String,
        value: () -> String
    ): Pair<String, Boolean> {
        synchronized(lock) { entries[body] }?.let { cached ->
            return cached to true
        }
        val prepared = value()
        return synchronized(lock) {
            entries[body]?.let { cached ->
                return@synchronized cached to true
            }
            entries[body] = prepared
            if (entries.size > MaxEntries) {
                entries.keys.firstOrNull()?.let(entries::remove)
            }
            prepared to false
        }
    }
}

private object RaftMarkdownPreparseWarmCache {
    private const val MaxEntries = 512
    private val lock = SynchronizedObject()
    private val preparedKeys = LinkedHashSet<String>()
    private val inFlightKeys = mutableSetOf<String>()

    data class Claim(
        val contents: List<MarkdownParserContent>,
        val coveredCount: Int
    )

    fun claim(contents: List<MarkdownParserContent>): Claim = synchronized(lock) {
        val claimed = mutableListOf<MarkdownParserContent>()
        var coveredCount = 0
        contents.forEach { content ->
            val key = content.sourceContent
            if (key in preparedKeys || !inFlightKeys.add(key)) {
                coveredCount += 1
            } else {
                claimed += content
            }
        }
        Claim(contents = claimed, coveredCount = coveredCount)
    }

    fun complete(content: MarkdownParserContent) = synchronized(lock) {
        val key = content.sourceContent
        inFlightKeys.remove(key)
        preparedKeys.remove(key)
        preparedKeys.add(key)
        while (preparedKeys.size > MaxEntries) {
            preparedKeys.firstOrNull()?.let(preparedKeys::remove)
        }
    }

    fun release(content: MarkdownParserContent) = synchronized(lock) {
        inFlightKeys.remove(content.sourceContent)
    }
}

internal data class RaftMarkdownPreparseResult(
    val requestedCount: Int,
    val parsedCount: Int,
    val cacheHitCount: Int,
    val scheduledCount: Int
)

internal suspend fun prepareRaftMarkdownFullRendererBodies(
    bodies: List<String>,
    maxBodies: Int = RaftMarkdownDefaultPreparseLimit,
    autospace: RaftTextAutospace? = null,
): RaftMarkdownPreparseResult {
    if (bodies.isEmpty() || maxBodies <= 0) {
        return RaftMarkdownPreparseResult(
            requestedCount = 0,
            parsedCount = 0,
            cacheHitCount = 0,
            scheduledCount = 0
        )
    }
    // Offload pure markdown normalization, HTML-literal escaping and autospace span pre-warming
    // (all backed by lock-guarded caches) onto Dispatchers.Default, while keeping
    // MarkdownParseResultCache access inside prepareMarkdownContent on the caller/Compose
    // dispatcher (prepareMarkdownContent already offloads parsing itself onto
    // RaftMarkdownParseDispatcher).
    val contents =
        withContext(Dispatchers.Default) {
            val prepared =
                bodies
                    .asSequence()
                    .mapNotNull { body ->
                        ensureActive()
                        body.preparedRaftMarkdownFullRendererContentOrNull()
                    }
                    .distinct()
                    .take(maxBodies)
                    .toList()
            if (autospace != null) {
                prepared.forEach { content ->
                    ensureActive()
                    prewarmRaftMarkdownAutospace(content.sourceContent, autospace)
                }
            }
            prepared
        }
    val claim = RaftMarkdownPreparseWarmCache.claim(contents)
    val pendingRelease = claim.contents.toMutableSet()
    val scheduledCacheHitCount =
        try {
            coroutineScope {
                claim.contents
                    .map { content ->
                        async {
                            try {
                                prepareMarkdownContent(content).also {
                                    pendingRelease.remove(content)
                                    RaftMarkdownPreparseWarmCache.complete(content)
                                }
                            } catch (error: Throwable) {
                                if (pendingRelease.remove(content)) {
                                    RaftMarkdownPreparseWarmCache.release(content)
                                }
                                throw error
                            }
                        }
                    }
                    .awaitAll()
                    .count { cacheHit -> cacheHit }
            }
        } catch (error: Throwable) {
            pendingRelease.forEach(RaftMarkdownPreparseWarmCache::release)
            pendingRelease.clear()
            throw error
        }
    return RaftMarkdownPreparseResult(
        requestedCount = contents.size,
        parsedCount = claim.contents.size - scheduledCacheHitCount,
        cacheHitCount = claim.coveredCount + scheduledCacheHitCount,
        scheduledCount = claim.contents.size
    )
}

internal fun String.preparedRaftMarkdownFullRendererContentOrNull(): MarkdownParserContent? {
    val content = raftMarkdownPreparedBody(this)
    if (content.isBlank()) return null
    return RaftMarkdownRenderInputCache.parserContent(content)
}

/** [body] normalised for rendering, through the same cache [RaftMarkdownBody] uses. */
internal fun raftMarkdownPreparedBody(body: String): String =
    RaftMarkdownPreparedBodyCache.getOrPut(body) {
        body.normalizeThreadMarkdownBody()
    }.first

/**
 * Pre-warms the shared autospace span cache off the main thread for non-code paragraphs in
 * [sourceContent]. Skips fenced code blocks (` ``` ` / `~~~`) so code never populates the prose
 * cache, and splits paragraphs on blank lines so both single-paragraph and multi-paragraph bodies
 * hit the cache when composed.
 */
internal fun prewarmRaftMarkdownAutospace(
    sourceContent: String,
    autospace: RaftTextAutospace,
): Int {
    if (sourceContent.length < 2) return 0
    // Fast common case: single-line body with no code fence.
    if (!sourceContent.contains('\n') && !sourceContent.contains("```") && !sourceContent.contains("~~~")) {
        val trimmed = sourceContent.trim()
        return if (trimmed.length >= 2 && autospace.prewarm(trimmed)) 1 else 0
    }
    var warmed = 0
    var activeFenceChar = '\u0000'
    var activeFenceLen = 0
    val paragraph = StringBuilder()
    fun flushParagraph() {
        if (paragraph.isEmpty()) return
        val text = paragraph.toString().trim()
        paragraph.setLength(0)
        if (text.length >= 2 && autospace.prewarm(text)) warmed++
    }
    val lines = sourceContent.split('\n')
    for (i in lines.indices) {
        val rawLine = lines[i]
        val line = if (rawLine.endsWith('\r')) rawLine.dropLast(1) else rawLine
        val trimmedStart = line.trimStart()
        val fenceChar =
            when {
                trimmedStart.startsWith("```") -> '`'
                trimmedStart.startsWith("~~~") -> '~'
                else -> '\u0000'
            }
        if (fenceChar != '\u0000') {
            var runLen = 0
            while (runLen < trimmedStart.length && trimmedStart[runLen] == fenceChar) runLen++
            val rest = trimmedStart.substring(runLen)
            if (activeFenceChar == '\u0000') {
                // CommonMark: backtick fence info strings cannot contain backticks (excludes inline ```foo```).
                if (fenceChar != '`' || !rest.contains('`')) {
                    flushParagraph()
                    activeFenceChar = fenceChar
                    activeFenceLen = runLen
                    continue
                }
            } else if (fenceChar == activeFenceChar && runLen >= activeFenceLen && rest.isBlank()) {
                activeFenceChar = '\u0000'
                activeFenceLen = 0
                continue
            }
        }
        if (activeFenceChar != '\u0000') continue
        if (line.isBlank()) {
            flushParagraph()
        } else {
            if (paragraph.isNotEmpty()) paragraph.append('\n')
            paragraph.append(line)
        }
    }
    flushParagraph()
    return warmed
}

/**
 * Lightweight display-list `RenderNode` isolation for Android message bodies carrying CJK/Latin
 * autospace spans (`#proj-mobile:#625` PR #2). Uses default `CompositingStrategy.Auto` (`clip = false`,
 * zero offscreen GPU texture) so parent-layer redraws replay via `canvas.drawRenderNode` instead of
 * re-executing `StaticLayout.draw()` across hundreds of `LetterSpacingSpan` runs.
 */
private val AndroidAutospaceRenderNodeLayer: Modifier = Modifier.graphicsLayer()

internal fun raftAutospaceRenderNodeModifier(
    hasAutospaceSpans: Boolean,
    isAndroid: Boolean = raftPlatformIsAndroid(),
): Modifier = if (isAndroid && hasAutospaceSpans) AndroidAutospaceRenderNodeLayer else Modifier

private val RaftMarkdownFlavour = RaftGFMFlavourDescriptor()
private val RaftMarkdownParser = MarkdownParser(RaftMarkdownFlavour)
private val RaftMarkdownImageTransformer = NoOpImageTransformerImpl()
private val RaftMarkdownExtendedSpans = DefaultMarkdownExtendedSpans(null)
private val RaftMarkdownAnimations = DefaultMarkdownAnimation { Modifier }

private val EmptyRaftMarkdownTextLayout: (TextLayoutResult) -> Unit = {}

private class RaftMarkdownRichTextLayoutHolder {
    var onLayout: (TextLayoutResult) -> Unit = EmptyRaftMarkdownTextLayout
    var lastResult: TextLayoutResult? = null
}

private const val RaftMarkdownDefaultPreparseLimit = 20

private val RaftMarkdownBodyFontSize get() = RaftTextSize.Content
// `text-body` 16/24, the Web's message text.
private val RaftMarkdownBodyLineHeight get() = RaftTextSize.ContentLineHeight
internal val RaftMarkdownTaskCheckboxSize = 14.dp
/** web `li mb-0.5`. */
private val RaftMarkdownListItemBottom = 2.dp
internal val RaftMarkdownTaskCheckboxFirstLineOffset =
    ((RaftTextSize.ContentLineHeight.value.dp - RaftMarkdownTaskCheckboxSize) / 2).coerceAtLeast(0.dp)
internal const val RaftMarkdownPendingActionIndicator = " …"
internal const val RaftMarkdownBodyClickTag = "slock-markdown-body-click"
private val LocalRaftMarkdownBodyClick = compositionLocalOf<(() -> Unit)?> { null }

@Composable
private fun RaftMarkdownTaskCheckbox(model: MarkdownComponentModel) {
    val checked = markdownTaskListCheckboxChecked(model.node.getTextInNode(model.content).toString())
    val checkboxLabel = stringResource(Res.string.markdown_task_list_checkbox)
    val stateLabel =
        stringResource(
            if (checked) Res.string.markdown_task_list_checked
            else Res.string.markdown_task_list_unchecked
        )
    Row(modifier = Modifier.wrapContentWidth()) {
        Box(
            modifier =
                Modifier
                    .raftMarkdownTaskCheckboxSemantics(
                        checkboxLabel = checkboxLabel,
                        stateLabel = stateLabel
                    )
                    // 14dp marker inside the 22dp first text line: pin the marker
                    // to that line instead of centering it in the whole list item,
                    // which may contain wrapped text or nested lists (task #210).
                    .padding(top = RaftMarkdownTaskCheckboxFirstLineOffset, end = 4.dp)
        ) {
            RaftCheckMarker(
                checked = checked,
                tone = RaftCheckMarkerTone.BlackFill,
                size = RaftMarkdownTaskCheckboxSize
            )
        }
    }
}

internal fun Modifier.raftMarkdownTaskCheckboxSemantics(
    checkboxLabel: String,
    stateLabel: String,
): Modifier =
    semantics {
        role = Role.Checkbox
        contentDescription = checkboxLabel
        stateDescription = stateLabel
    }

/**
 * #367 light-path override resolution, mirroring resolveActivityStableOrderEnabled:
 * the diagnostics "Local Feature Overrides" latch wins over the (default-off)
 * server evaluation; an unresolved server and no latch means OFF.
 */
internal fun resolveThreadMarkdownSingleParagraphLightPathEnabled(
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverEffective: Boolean,
    environmentId: String,
    accountId: String,
    serverId: String,
): Boolean =
    registry.decide(
        key = THREAD_MARKDOWN_SINGLE_PARAGRAPH_LIGHT_FEATURE_FLAG_KEY,
        serverEffective = serverEffective,
        scope =
            DiagnosticFeatureFlagScope(
                environmentId = environmentId.trim().trimEnd('/'),
                accountId = accountId,
                serverId = serverId,
            ),
    ).finalEffective

/**
 * #367 gate identity (review round 1): the route renders the REPLY-CACHE
 * provenance's server — `selectedServerStore.selectedServerId ?:
 * session.currentServerId` — so the flag query and the ServerExact
 * diagnostics scope must be built from that same provenance, never from
 * `session.currentServerId` alone. When the shell selects B while the session
 * current is A, deciding A's flag while rendering B would open/close the
 * experiment on the wrong server. Fail CLOSED: provenance not yet captured
 * (or any identity field blank) means no gate decision at all — the override
 * ForceOn latch must not fire with an empty principal/server scope.
 */
internal data class ThreadMarkdownLightGateInputs(
    val environmentId: String,
    val accountId: String,
    val serverId: String,
    // Authority epoch: the provenance's `generation`. The per-route
    // `remember(overrideRevision, gateInputs)` decision cache must re-fire
    // when the same identity triple rotates to a new generation — without
    // this field the data class compares equal and the stale decision is
    // reused (review round 2).
    val authorityEpoch: Long,
)

internal fun threadMarkdownLightGateInputsOrNull(
    provenance: ReplyCacheProvenance?,
): ThreadMarkdownLightGateInputs? {
    val inputs =
        provenance?.let {
            ThreadMarkdownLightGateInputs(
                environmentId = it.environmentId,
                accountId = it.principalId,
                serverId = it.serverId,
                authorityEpoch = it.generation,
            )
        } ?: return null
    return inputs.takeIf {
        it.environmentId.isNotBlank() && it.accountId.isNotBlank() && it.serverId.isNotBlank()
    }
}

/**
 * #367 light-path eligibility, decided from the PARSED node tree — never
 * raw-string heuristics ("*not a paragraph*", fenced code and friends must
 * not be misdetected). Exactly one top-level PARAGRAPH whose subtree holds
 * only inline node types that render through the plain
 * paragraph → MarkdownText → MarkdownBasicText chain qualifies. Anything
 * that could need the full scaffold — inline images (placeholder span +
 * container-size plumbing), inline HTML that survived the parser-input
 * escaping, reference-style links (SHORT_/FULL_REFERENCE_LINK nodes appear
 * even for undefined references and their resolution belongs to the full
 * scaffold, so they stay excluded on principle), or any node type not
 * enumerated — falls back to the full path.
 * Over-rejecting is safe (full path is always correct); a wrong admission is
 * the failure mode.
 *
 * The lookup runs through the renderer's own content-hash parse cache
 * (parseMarkdownTopLevelNodes), so a cold row pays exactly one parse — the
 * same parse MarkdownState would run — and a warm row pays a map lookup.
 */
internal fun raftMarkdownSingleParagraphLightNodeOrNull(parserContent: String): ASTNode? {
    val nodes = parseMarkdownTopLevelNodes(parserContent)
    val single = nodes.singleOrNull() ?: return null
    if (single.type != MarkdownElementTypes.PARAGRAPH) return null
    return single.takeIf { raftMarkdownLightParagraphSubtreeSafe(it) }
}

private fun raftMarkdownLightParagraphSubtreeSafe(root: ASTNode): Boolean {
    if (root.type !in RaftMarkdownLightSubtreeAllowedTypes) return false
    root.children.forEach { child ->
        if (!raftMarkdownLightParagraphSubtreeSafe(child)) return false
    }
    return true
}

private val RaftMarkdownLightSubtreeAllowedTypes: Set<IElementType> =
    setOf(
        MarkdownElementTypes.PARAGRAPH,
        MarkdownElementTypes.EMPH,
        MarkdownElementTypes.STRONG,
        MarkdownElementTypes.CODE_SPAN,
        MarkdownElementTypes.INLINE_LINK,
        MarkdownElementTypes.LINK_TEXT,
        MarkdownElementTypes.LINK_DESTINATION,
        MarkdownElementTypes.LINK_TITLE,
        MarkdownElementTypes.AUTOLINK,
        GFMElementTypes.STRIKETHROUGH,
        MarkdownTokenTypes.TEXT,
        MarkdownTokenTypes.WHITE_SPACE,
        MarkdownTokenTypes.EOL,
        MarkdownTokenTypes.HARD_LINE_BREAK,
        MarkdownTokenTypes.EMPH,
        MarkdownTokenTypes.BACKTICK,
        MarkdownTokenTypes.ESCAPED_BACKTICKS,
        MarkdownTokenTypes.LBRACKET,
        MarkdownTokenTypes.RBRACKET,
        MarkdownTokenTypes.LPAREN,
        MarkdownTokenTypes.RPAREN,
        MarkdownTokenTypes.COLON,
        MarkdownTokenTypes.EXCLAMATION_MARK,
        MarkdownTokenTypes.SINGLE_QUOTE,
        MarkdownTokenTypes.DOUBLE_QUOTE,
        MarkdownTokenTypes.LT,
        MarkdownTokenTypes.GT,
        MarkdownTokenTypes.AUTOLINK,
        MarkdownTokenTypes.EMAIL_AUTOLINK,
        GFMTokenTypes.TILDE,
        GFMTokenTypes.GFM_AUTOLINK,
        RaftMarkdownTokenTypes.REFERENCE,
    )

@Volatile
private var raftRichTextCapsPrinted: Boolean = false

@Composable
fun RaftMarkdownBody(
    body: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = RaftType.Body.copy(
        fontSize = RaftMarkdownBodyFontSize,
        lineHeight = RaftMarkdownBodyLineHeight
    ),
    highlightedMentions: Set<String> = emptySet(),
    isTagValid: (ThreadMarkdownTag) -> Boolean = ::defaultRaftMarkdownTagValidity,
    onOpenTag: (ThreadMarkdownTag) -> Unit = {},
    onOpenTagAction: ((ThreadMarkdownTag, String) -> Unit)? = null,
    onOpenUrl: (String) -> Unit = {},
    onClick: (() -> Unit)? = null,
    resolveTagLabel: ((ThreadMarkdownTag) -> String)? = null,
    inlineContentScope: String? = null,
    activeTagKey: String? = null,
    activeActionId: String? = null,
    activeActionIndicator: String = "",
    sectionHeadingTopPadding: Dp = 0.dp,
    onSectionHeadingPositioned: ((Rect) -> Unit)? = null,
    softLineBreaksAsNewLines: Boolean = true,
    performanceKey: String? = null,
    performanceLogger: (String) -> Unit = {},
    // task #800: right-aligned own messages wrap short paragraphs so a brief
    // message hugs the End edge; block children that fill width still expand
    // to the parent cap, so long/ranged content is unaffected.
    fillWidth: Boolean = true,
    // The floor under the text's line height that keeps inline chips (mentions, refs) clear of
    // the next line. Surfaces whose web line box is tighter than the chips (attachment comment
    // cards, footnote 13/18) pass their own line height.
    minInlineLineHeight: TextUnit = RaftMarkdownMinimumInlineLineHeight,
    // Slack-bridge external mention spans (`externalMentionSpans`, slock #17299): UTF-16 offsets
    // into the raw `body` passed above. Only the message's own body passes these (never quotes,
    // translations, or forward notes).
    externalMentionSpans: List<ExternalMentionSpan> = emptyList(),
) {
    // task #441: print the factual renderer-capability marker once per process so visual capture
    // records this platform's caps (collector: scripts/collect_richtext_caps.py) without launching
    // a per-row coroutine and logcat println on every visible message row.
    if (!raftRichTextCapsPrinted) {
        LaunchedEffect(Unit) {
            if (!raftRichTextCapsPrinted) {
                raftRichTextCapsPrinted = true
                println(raftRichTextCapsLine())
            }
        }
    }
    RaftMarkdownBodyRecomposeMarker(
        performanceKey = performanceKey,
        bodyLength = body.length,
        performanceLogger = performanceLogger
    )
    // t6-a: install/clear the vendor node-timing sink keyed to the same
    // diagnostics gate as the phase traces. Assignment only — with the gate
    // OFF the vendor stays on its untimed path (executable counterfactual:
    // sink == null before any clock read; see RaftMarkdownNodeTiming.kt).
    RaftMarkdownNodeTrace.sink = raftMarkdownNodeSinkFor(raftTraceDiagnosticsEnabled())
    // Same gate for the vendor SlockMarkdownSpike println channel: it used to
    // be an unconditional println, so production paid string building +
    // annotation scans + a logcat round-trip per text composition.
    RaftMarkdownSubTrace.enabled = raftTraceDiagnosticsEnabled()
    val content = remember(body, performanceKey) {
        val startedAt = performanceKey?.let { TimeSource.Monotonic.markNow() }
        val (prepared, cacheHit) =
            traceMarkdownSectionNonComposable(RaftMarkdownTraceNames.PREPARE) {
                RaftMarkdownPreparedBodyCache.getOrPut(body) {
                    body.normalizeThreadMarkdownBody()
                }
            }
        if (performanceKey != null) {
            val durationMs = startedAt?.elapsedNow()?.inWholeMilliseconds ?: 0L
            if (shouldLogRaftMarkdownPerformance(durationMs)) {
                performanceLogger(
                    "thread_markdown_prepare stage=normalize key=$performanceKey " +
                        "bodyLength=${body.length} contentLength=${prepared.length} " +
                        "cacheHit=$cacheHit durationMs=$durationMs"
                )
            }
        }
        prepared
    }
    // Option B P1 v3 reconnaissance census token (task #20, reviewed):
    // gate-before-scan — with diagnostics OFF even the session Local read is
    // skipped, so neither the predicate's per-char scan nor any token work
    // executes and the vendor cost-sink Local carries null (zero work). The
    // session instance exists only inside the Thread page subtree (null
    // elsewhere — non-Thread markdown surfaces such as file preview never
    // participate). The token commits to its session ONLY when this
    // composition commits AND a valid render cost arrived; abandoned passes
    // and rows without a valid render leave zero trace, and the session's
    // seen-key set keeps lazy re-entries counted once per open.
    val rowCensusSession =
        if (raftTraceDiagnosticsEnabled()) LocalRaftMarkdownPlainCandidateSession.current else null
    val rowCensusToken =
        if (rowCensusSession != null && performanceKey != null) {
            remember(rowCensusSession, performanceKey, content) {
                RaftMarkdownRowCensusToken(
                    session = rowCensusSession,
                    rowKey = performanceKey,
                    candidate = RaftMarkdownPlainCandidatePredicate.isConservativePlainCandidate(content),
                    chars = content.length
                )
            }
        } else {
            null
        }
    val markdownModifier =
        if (DEBUG_RAFT_MARKDOWN_PERF_LOG && performanceKey != null) {
            val key = performanceKey
            var layoutLogged by remember(content, performanceKey) { mutableStateOf(false) }
            val layoutStartedAt = remember(content, performanceKey) { TimeSource.Monotonic.markNow() }
            modifier
                .let { if (fillWidth) it.fillMaxWidth() else it }
                .onGloballyPositioned {
                    if (!layoutLogged) {
                        layoutLogged = true
                        performanceLogger(
                            "thread_markdown_layout key=$key contentLength=${content.length} " +
                                "durationMs=${layoutStartedAt.elapsedNow().inWholeMilliseconds}"
                        )
                    }
                }
        } else {
            modifier.let { if (fillWidth) it.fillMaxWidth() else it }
        }
    val markdownTextStyle = remember(textStyle, minInlineLineHeight) {
        raftMarkdownTextStyleWithInlineLineHeight(textStyle, minInlineLineHeight)
    }
    val currentOnOpenTag by rememberUpdatedState(onOpenTag)
    val currentOnOpenTagAction by rememberUpdatedState(onOpenTagAction)
    val currentOnOpenUrl = rememberUpdatedState(onOpenUrl)
    val currentResolveTagLabel by rememberUpdatedState(resolveTagLabel)
    val colors = RaftMarkdownColorsDefault
    // The typography carries theme colours (h6, quotes); the theme (mode and server theme) is
    // part of its key.
    val markdownDark = RaftAppThemeState.isDark
    val markdownThemeColors = RaftAppThemeState.colors
    val typography = remember(markdownTextStyle, markdownThemeColors, minInlineLineHeight) {
        raftMarkdownTypography(markdownTextStyle, minInlineLineHeight)
    }
    // The pure per-body builds below go through process-wide caches (RaftMarkdownDocumentCache.kt):
    // `remember` dies with the lazy row, so a tall row scrolled back into view used to rebuild them
    // on the main thread; the Thread page also warms them off-main for rows about to appear.
    val markdownParserContent = remember(content) {
        RaftMarkdownRenderInputCache.parserContent(content)
    }
    val parserContent = markdownParserContent.parserContent
    // #367 light path (override-gated, default OFF): gate-first — with the
    // override OFF the ambient read is the only added work, the tree lookup
    // never runs, and the render below is byte-identical to the full path.
    val lightParagraphNode =
        if (LocalRaftMarkdownRenderConfig.current.singleParagraphLightPath) {
            remember(markdownParserContent) {
                raftMarkdownSingleParagraphLightNodeOrNull(parserContent)
            }
        } else {
            null
        }
    val tokenPlan =
        remember(
            body,
            content,
            markdownParserContent,
            highlightedMentions,
            isTagValid,
            resolveTagLabel,
            inlineContentScope,
            externalMentionSpans,
        ) {
            RaftMarkdownInlineTokenRegistry.plan(
                parserContent,
                highlightedMentions,
                isTagValid,
                resolveTagLabel = resolveTagLabel,
                inlineContentScope = inlineContentScope,
                rawBody = body,
                normalizedBody = content,
                externalMentionSpans = externalMentionSpans,
            )
        }
    val bodyActiveActionId =
        remember(tokenPlan, activeActionId, activeTagKey) {
            (activeActionId ?: activeTagKey)?.takeIf { targetId ->
                tokenPlan.tagTokens().any { token -> token.id == targetId }
            }
        }
    val bodyActiveTagKey =
        remember(tokenPlan, activeTagKey, bodyActiveActionId) {
            activeTagKey?.takeIf { targetKey ->
                bodyActiveActionId == null &&
                tokenPlan.tagTokens().any { token ->
                    token.tag?.let(::threadMarkdownTagActivationKey) == targetKey
                }
            }
        }
    val richTextDocument: RaftRichTextDocument =
        remember(body, parserContent, tokenPlan, bodyActiveTagKey, bodyActiveActionId, activeActionIndicator) {
        RaftMarkdownRenderInputCache.document(
            source = body,
            content = parserContent,
            tokenPlan = tokenPlan,
            activeTagKey = bodyActiveTagKey,
            activeActionId = bodyActiveActionId,
            activeActionIndicator = activeActionIndicator
        )
    }
    // Subscribe to task-status and mention-read CompositionLocals only when this message body
    // actually contains a task or @mention token, so server-wide task updates or mention read
    // receipts never recompose plain messages during thread push or live updates.
    val hasTaskRefActions =
        remember(richTextDocument) {
            richTextDocument.actions.any { action -> action.refKind == RaftRichTextRefKind.Task }
        }
    val hasMentionReadActions =
        remember(richTextDocument) {
            richTextDocument.actions.any { action -> action.refKind == RaftRichTextRefKind.UserMention }
        }
    val taskStatuses = if (hasTaskRefActions) LocalRaftMarkdownTaskStatuses.current else null
    val currentTaskStatuses by rememberUpdatedState(taskStatuses)
    val taskRefStatuses = if (hasTaskRefActions) LocalRaftMarkdownTaskRefStatuses.current else emptyMap()
    val currentTaskRefStatuses by rememberUpdatedState(taskRefStatuses)
    val taskStatusesPending = if (hasTaskRefActions) LocalRaftMarkdownTaskStatusesPending.current else false
    val currentTaskStatusesPending by rememberUpdatedState(taskStatusesPending)
    val mentionReadStates = if (hasMentionReadActions) LocalRaftMarkdownMentionReadStates.current else null
    val currentMentionReadStates by rememberUpdatedState(mentionReadStates)
    val mentionNamesakeHandleResolver =
        if (hasMentionReadActions) LocalRaftMarkdownMentionNamesakeHandle.current else null
    val currentMentionNamesakeHandleResolver by rememberUpdatedState(mentionNamesakeHandleResolver)
    if (performanceKey != null) {
        DisposableEffect(performanceKey, parserContent, highlightedMentions, richTextDocument, inlineContentScope) {
            performanceLogger(
                "thread_markdown_body key=$performanceKey contentLength=${content.length} " +
                    "parserHash=${parserContent.hashCode().toString(16)} highlighted=${highlightedMentions.size} " +
                    "tokenCount=${richTextDocument.inlineTokens.size} tagTokens=${richTextDocument.actions.size} " +
                    "inlineCode=${richTextDocument.inlineTokens.count { it.kind == RaftRichTextInlineKind.InlineCode }} " +
                    "scope=${inlineContentScope.orEmpty()}"
            )
            onDispose {}
        }
    }
    if (performanceKey != null) {
        logMarkdownSpike(
            phase = "markdown.diagnostics.body",
            durationUs = 0L,
            bodyLength = content.length,
            extra = {
                "key=$performanceKey " +
                    "tokens=${richTextDocument.inlineTokens.size} " +
                    "tagTokens=${richTextDocument.actions.size} " +
                    "inlineCode=${richTextDocument.inlineTokens.count { it.kind == RaftRichTextInlineKind.InlineCode }} " +
                    "scope=${inlineContentScope.orEmpty()}"
            }
        )
    }
    val externalMentionPinRegistry =
        remember(externalMentionSpans.isNotEmpty()) {
            if (externalMentionSpans.isNotEmpty()) RaftExternalMentionPinRegistry() else null
        }
    val mentionReadFontSize = markdownTextStyle.fontSize.takeIf { it.isSp } ?: RaftMarkdownBodyFontSize
    val annotator: MarkdownAnnotator = remember(richTextDocument, performanceKey, softLineBreaksAsNewLines, mentionReadFontSize, externalMentionPinRegistry) {
        raftMarkdownAnnotator(
            document = richTextDocument,
            onOpenAction = { action: RaftRichTextAction ->
                if (action.refKind == RaftRichTextRefKind.ExternalMention) {
                    externalMentionPinRegistry?.pin(action.id)
                }
                val tag = action.toThreadMarkdownTag()
                currentOnOpenTagAction?.invoke(tag, action.id) ?: currentOnOpenTag(tag)
            },
            resolveActionLabel = { action: RaftRichTextAction ->
                currentResolveTagLabel?.invoke(action.toThreadMarkdownTag())
            },
            onDiagnostics =
                performanceKey?.let { key ->
                    { inlineTagCount: Int, inlineCodeCount: Int, durationMs: Long ->
                        if (shouldLogRaftMarkdownPerformance(durationMs)) {
                            performanceLogger(
                                "thread_markdown_prepare stage=annotator key=$key " +
                                    "inlineTags=$inlineTagCount inlineCode=$inlineCodeCount " +
                                    "contentLength=${content.length} durationMs=$durationMs"
                            )
                        }
                    }
                },
            softLineBreaksAsNewLines = softLineBreaksAsNewLines,
            taskStatuses = { currentTaskStatuses },
            mentionReadStates = { currentMentionReadStates },
            // A read mark follows someone else's @mention, which is set at the sentence's size.
            mentionReadFontSize = mentionReadFontSize,
            taskRefStatuses = { currentTaskRefStatuses },
            taskStatusesPending = { currentTaskStatusesPending },
            mentionNamesakeHandle = { action: RaftRichTextAction ->
                currentMentionNamesakeHandleResolver?.invoke(action.toThreadMarkdownTag())
            },
        )
    }
    if (DEBUG_RAFT_MARKDOWN_PERF_LOG && performanceKey != null) {
        performanceLogger(
            "thread_markdown_render stage=markdown_renderer key=$performanceKey contentLength=${content.length}"
        )
    }
    // Annotation revision for the vendor's opt-in AnnotatedString memo.
    // Dynamic tag/channel label resolution reaches the built string through a
    // stable annotator identity (currentResolveTagLabel is a
    // rememberUpdatedState read), so the memo key must carry the RESULTS: the
    // resolved label snapshot for THIS document's actions, recomputed inline
    // each composition as a plain list — no Compose state is read or written
    // here (a read-then-write generation counter was rejected in review as a
    // backward write scheduling an extra recomposition pass). Structural list
    // equality gives the memo semantics: identity-stable resolver with
    // unchanged results reuses, a result change rebuilds exactly once.
    // CONTRACT: any FUTURE dynamic annotation input added to the Slock
    // annotator MUST be folded into this revision value, or the vendor memo
    // will serve stale output for it.
    val annotationRevision: List<String?> =
        buildList {
            // Link and task-chip spans resolve theme colours at annotation time.
            add(if (markdownDark) "theme:dark" else "theme:light")
            add("raftTheme:${RaftAppThemeState.raftTheme.wire}")
            if (bodyActiveActionId != null) add("activeAction:$bodyActiveActionId")
            if (bodyActiveTagKey != null) add("activeTag:$bodyActiveTagKey")
            if (activeActionIndicator.isNotEmpty()) add("indicator:$activeActionIndicator")
            if (resolveTagLabel != null && richTextDocument.actions.isNotEmpty()) {
                richTextDocument.actions.forEach { action ->
                    add(currentResolveTagLabel?.invoke(action.toThreadMarkdownTag()))
                }
            }
            // Task chips read the status map and the theme at annotation time.
            if (taskStatuses != null) {
                addAll(raftMarkdownTaskChipRevision(richTextDocument.actions, taskStatuses, markdownDark, taskRefStatuses))
            }
            // read_receipts_v0 mention badges read the provided states at annotation time.
            if (mentionReadStates != null) {
                addAll(raftMarkdownMentionReadRevision(richTextDocument.actions, mentionReadStates))
            }
            // mention_nicknames_v0 namesake handles read the resolver at annotation time.
            if (mentionNamesakeHandleResolver != null && hasMentionReadActions) {
                richTextDocument.actions.forEach { action ->
                    if (action.refKind == RaftRichTextRefKind.UserMention) {
                        add("namesake:${mentionNamesakeHandleResolver.invoke(action.toThreadMarkdownTag()).orEmpty()}")
                    }
                }
            }
            if (externalMentionSpans.isNotEmpty()) {
                add("extSpans:${externalMentionSpans.hashCode().toString(16)}")
            }
        }
    val padding = remember {
        markdownPadding(
            block = 0.dp,
            paragraphVerPadding = PaddingValues(vertical = 0.dp),
            codeBlock = PaddingValues(RaftAppSpacing.Sm),
            // web `li mb-0.5`. The marker slot carries the whole `pl-5` indent
            // (MarkdownListIndentEm), so the list adds none of its own.
            listItemBottom = RaftMarkdownListItemBottom,
            listIndent = 0.dp,
            // Blockquote rail must span EXACTLY the quoted content's height
            // (task #62): web renders border-l-2 with no vertical padding — the
            // border is precisely the content box.
            blockQuoteText = PaddingValues(0.dp),
            // web `border-l-2 pl-2.5 my-1`: the rail flush at the quote origin,
            // the text 10dp after it, and 4dp above and below the whole quote
            // (the rail is inset by the same 4dp so it stays the text's height).
            blockQuote = PaddingValues(start = 10.dp, top = 4.dp, end = 0.dp, bottom = 4.dp),
            blockQuoteBar = PaddingValues.Absolute(left = 0.dp, top = 4.dp, right = 0.dp, bottom = 4.dp)
        )
    }
    val blockMargins = remember(sectionHeadingTopPadding) { raftMarkdownBlockMargins(sectionHeadingTopPadding) }
    val components = remember(sectionHeadingTopPadding, onSectionHeadingPositioned) {
        val sectionHeadingModifier =
            Modifier
                .padding(top = sectionHeadingTopPadding)
                .let { modifier ->
                    if (onSectionHeadingPositioned == null) {
                        modifier
                    } else {
                        modifier.onGloballyPositioned { coordinates ->
                            onSectionHeadingPositioned(coordinates.boundsInRoot())
                        }
                    }
                }
        markdownComponents(
            // Kuikly's Markdown renderer stacks top-level nodes without a
            // spacer. Most message surfaces intentionally keep that dense
            // layout, but document surfaces can opt into a section gap. This
            // also reserves the paint overflow of an inline-code box before
            // the following heading at large system font scales.
            heading2 = { model ->
                MarkdownHeader(
                    model.content,
                    model.node,
                    style = model.typography.h2,
                    modifier = sectionHeadingModifier
                )
            },
            heading3 = { model ->
                MarkdownHeader(
                    model.content,
                    model.node,
                    style = model.typography.h3,
                    modifier = sectionHeadingModifier
                )
            },
            horizontalRule = {
                RaftMarkdownHorizontalRule()
            },
            // An App link's block card follows the paragraph its link is in, in a list item inside
            // the item (raft-design #1010); the plan says which paragraphs, so most draw nothing more.
            paragraph = { model ->
                MarkdownParagraph(model.content, model.node, style = model.typography.paragraph)
                RaftMarkdownBlockCardsAfter(model.node.startOffset)
            },
            // web blockquote: `border-l-2 border-line-seam`, text `text-foreground-muted`.
            blockQuote = { model ->
                MarkdownBlockQuote(
                    model.content,
                    model.node,
                    style = model.typography.quote,
                    barColor = RaftColor.BorderSeam
                )
            },
            orderedList = { model ->
                RaftMarkdownOrderedList(model)
            },
            // task #212: upstream's table header derives its own style by setting
            // fontWeight to Bold, which changes the weight but leaves the font FAMILY
            // alone. Slock encodes weight in the family name (Kuikly drops weight from
            // the serialized family, see withRaftFontWeight), so that derivation asks
            // the platform to synthesise bold on top of the Regular face instead of
            // using the real 700 cut — the header rendered heavier and blurrier than
            // React's `th`, which uses a true SpaceGrotesk Bold file. Handing the header
            // a style that already carries the Bold family makes upstream's weight
            // override redundant and yields the real cut.
            // Overriding the component here keeps the vendored fork free of a new
            // divergence.
            table = { model ->
                // web MarkdownContent table: `border-collapse border border-line-hairline`,
                // th/td `border border-line-hairline px-2 py-1` — a closed 1px hairline grid.
                CompositionLocalProvider(
                    LocalRaftMarkdownTableCellPadding provides RaftMarkdownTableCellPadding,
                    LocalRaftMarkdownTableClosedGrid provides true,
                ) {
                    MarkdownTable(
                        model.content,
                        model.node,
                        style = model.typography.table,
                        headerStyle = model.typography.table.withRaftFontWeight(FontWeight.Bold),
                    )
                }
            },
            // task #66: code blocks carry a persistent transparent copy
            // affordance (top-right lucide copy, no plate — May task #9 native
            // style), tap copies the whole block; brief Check as feedback.
            codeFence = { model ->
                val blockKey = model.node.startOffset.toString()
                MarkdownCodeFence(model.content, model.node) { code, language, style ->
                    RaftMarkdownCodeBlockWithCopy(code, language, style, blockKey = blockKey)
                }
            },
            codeBlock = { model ->
                val blockKey = model.node.startOffset.toString()
                MarkdownCodeBlock(model.content, model.node) { code, language, style ->
                    RaftMarkdownCodeBlockWithCopy(code, language, style, blockKey = blockKey)
                }
            },
            checkbox = { model ->
                RaftMarkdownTaskCheckbox(model)
            }
        )
    }
    val uriHandler =
        remember {
            object : UriHandler {
                override suspend fun openUri(uri: String) {
                    currentOnOpenUrl.value(uri)
                }

                override suspend fun openRef(ref: List<String>, x: Float, y: Float) {
                    val reference = ref.joinToString("#")
                    if (reference.isNotBlank()) currentOnOpenUrl.value(reference)
                }
            }
        }
    // The App link block cards this message draws, by the paragraph each follows. A message that has
    // one takes the full path (the light path draws the paragraph alone).
    val blockCardHost = LocalRaftMarkdownBlockCardHost.current
    val blockCards =
        remember(parserContent, blockCardHost) {
            blockCardHost?.let { host ->
                planRaftBlockCards(parserContent, host.results).takeIf { it.isNotEmpty() }?.let { RaftMarkdownBlockCards(it, host.draw) }
            }
        }
    val listParagraphCards: (@Composable (ASTNode) -> Unit)? =
        remember(blockCards) { blockCards?.afterListParagraph() }
    if (lightParagraphNode != null && blockCards == null) {
        // #367 light path: render the single eligible paragraph directly. The
        // same LAYOUT / LAYOUT_BLOCK trace sections wrap the render so phase
        // attribution stays comparable with the full path during A/B.
        traceMarkdownSection(RaftMarkdownTraceNames.LAYOUT, body.length) {
            traceMarkdownSection(RaftMarkdownTraceNames.LAYOUT_BLOCK, body.length) {
                RaftMarkdownSingleParagraphLightBody(
                    content = parserContent,
                    paragraphNode = lightParagraphNode,
                    colors = colors,
                    typography = typography,
                    annotator = annotator,
                    markdownModifier = markdownModifier,
                    fillWidth = fillWidth,
                    annotationRevision = annotationRevision,
                    onClick = onClick,
                    uriHandler = uriHandler,
                    rowCensusToken = rowCensusToken,
                    externalMentionPinRegistry = externalMentionPinRegistry,
                )
            }
        }
    } else {
        // OFF-zero-work provider set (reviewed round 4): with diagnostics OFF the
        // census Local is NOT part of the vararg at all — the base array is used
        // by identity, so the production provider scope is unchanged by P1.
        val baseProvidedValues =
            arrayOf(
                LocalTextProvider provides RaftMarkdownTextProvider,
                LocalUriHandler provides uriHandler,
                LocalRaftMarkdownBodyClick provides onClick,
                LocalRaftMarkdownAnnotationRevision provides annotationRevision,
                // task #800: top-level paragraphs wrap when the body opts out of
                // fill (right-aligned bubbles); list/quote paragraphs pin fill.
                LocalRaftMarkdownParagraphFillWidth provides fillWidth,
                LocalRaftMarkdownBlockMargins provides blockMargins,
                LocalRaftMarkdownBlockCards provides blockCards,
                LocalRaftMarkdownAfterListParagraph provides listParagraphCards
            )
        val markdownProvidedValues = raftMarkdownProvidedValuesWith(
            raftMarkdownProvidedValuesWith(
                baseProvidedValues,
                LocalRaftExternalMentionPinRegistry,
                externalMentionPinRegistry,
            ),
            LocalRaftMarkdownRowRenderCostSink,
            rowCensusToken
        )
        CompositionLocalProvider(*markdownProvidedValues) {
            traceMarkdownSection(RaftMarkdownTraceNames.LAYOUT, body.length) {
                // #192 long-body sub-trace: split layout phase into pre-block setup
                // vs the third-party `Markdown()` call so 5-10ms spikes can be
                // localized. Fires only when the wrapped block exceeds the
                // MarkdownSpikeThresholdUs (200us default), keeping logcat clean for
                // short bodies. Wrap in `traceMarkdownSection` (not non-composable)
                // because the call is inside an existing @Composable scope.
                traceMarkdownSection(RaftMarkdownTraceNames.LAYOUT_INNER, body.length) {
                    // Local-reference assignments: cheap but measuring them is useful
                    // to confirm KuiklyText-measure is the dominant cost. The
                    // assignment is a single val read; the sub-trace will be near
                    // zero unless something heavier is being done implicitly.
                    val refContent = content
                    val refTypography = typography
                    val refAnnotator = annotator
                    val refPadding = padding
                    val refComponents = components
                    val refModifier = markdownModifier
                    val refColors = colors
                    val refTextProvider = RaftMarkdownTextProvider
                    // Pass-through, no-op; just to keep the locals from being flagged unused.
                    @Suppress("UNUSED_EXPRESSION") refContent; refTypography; refAnnotator; refPadding; refComponents; refModifier; refColors; refTextProvider
                }
                val imageLinkHandler = remember(markdownParserContent) { ImageLinkHandlerImpl() }
                traceMarkdownSection(RaftMarkdownTraceNames.LAYOUT_BLOCK, body.length) {
                    Markdown(
                        content = markdownParserContent,
                        colors = colors,
                        typography = typography,
                        flavour = RaftMarkdownFlavour,
                        parser = RaftMarkdownParser,
                        imageTransformer = RaftMarkdownImageTransformer,
                        imageLinkHandler = imageLinkHandler,
                        textProvider = RaftMarkdownTextProvider,
                        annotator = annotator,
                        extendedSpans = RaftMarkdownExtendedSpans,
                        padding = padding,
                        dimens = RaftMarkdownDimens,
                        components = components,
                        animations = RaftMarkdownAnimations,
                        modifier = markdownModifier
                    )
                }
            }
        }
    }
}

/**
 * #367 single-paragraph light body (override-gated via
 * [RaftMarkdownRenderConfig.singleParagraphLightPath], default OFF).
 *
 * Renders the ONE eligible paragraph node directly, skipping the scaffold the
 * full path pays per row: the MarkdownSuccess wrapper Column, the
 * handleElement dispatch loop, the per-document MarkdownState object, and the
 * 12-slot vendor provider scope. The single provider scope below carries
 * exactly the locals the paragraph → MarkdownText → MarkdownBasicText chain
 * reads transitively (verified against the vendored sources):
 * typography/colors/extendedSpans/animations/imageTransformer/imageLinkHandler,
 * annotator + reference link handler + uri handler + text provider, and the
 * Slock locals bodyClick/annotationRevision/paragraphFillWidth/renderTiming.
 * LocalMarkdownPadding/LocalMarkdownDimens/LocalMarkdownComponents are
 * deliberately absent — the chain never reads them (padding is only consumed
 * by handleElement's spacer path, dimens by code/quote/table leaves,
 * components by the dispatch loop this skips). Two further locals the chain
 * reads via RaftMarkdownTextProvider — LocalRaftMarkdownRenderConfig
 * (permalink projection + this very gate) and
 * LocalRaftMessagePermalinkLabelResolver — are intentionally NOT shadowed:
 * they flow in ambiently from the page provider, exactly as on the full path.
 *
 * Parity contracts mirrored from Markdown()/MarkdownSuccess:
 * - the reference link handler is remembered per node (per document), never
 *   hoisted — the impl carries a mutable stored map;
 * - the render timing / row-census forward fires STRICTLY on the valid
 *   finishRender path; with the diagnostics sink absent nodeTiming is null
 *   and the forward is skipped, same as MarkdownSuccess;
 * - the 套娃 Column inside MarkdownParagraph stays (documented placeholder-span
 *   fix) — only the outer MarkdownSuccess Column is skipped;
 * - markdownModifier carries fillMaxWidth in the same fillWidth cases the
 *   full path's outer Column had it; Thread-row callers pass no extra
 *   modifier, so the text-node placement is layout-identical.
 */
@Composable
private fun RaftMarkdownSingleParagraphLightBody(
    content: String,
    paragraphNode: ASTNode,
    colors: DefaultMarkdownColors,
    typography: DefaultMarkdownTypography,
    annotator: MarkdownAnnotator,
    markdownModifier: Modifier,
    fillWidth: Boolean,
    annotationRevision: List<String?>,
    onClick: (() -> Unit)?,
    uriHandler: UriHandler,
    rowCensusToken: RaftMarkdownRowCensusToken?,
    externalMentionPinRegistry: RaftExternalMentionPinRegistry? = null,
) {
    val referenceLinkHandler = remember(paragraphNode) { ReferenceLinkHandlerImpl() }
    val extendedSpans = RaftMarkdownExtendedSpans
    val animations = RaftMarkdownAnimations
    val imageTransformer = RaftMarkdownImageTransformer
    val imageLinkHandler = remember(paragraphNode) { ImageLinkHandlerImpl() }
    val nodeTiming = raftMarkdownRenderTimingOrNull()
    val renderStartMark = TimeSource.Monotonic.markNow()
    raftMarkdownLogSubTrace {
        "phase=markdown.success_light.compose contentHash=${content.hashCode().toString(16)} " +
            "contentLength=${content.length} nodeListSize=1"
    }
    val lightProvidedValues = raftMarkdownProvidedValuesWith(
        raftMarkdownProvidedValuesWith(
            arrayOf(
                LocalMarkdownColors provides colors,
                LocalMarkdownTypography provides typography,
                LocalMarkdownExtendedSpans provides extendedSpans,
                LocalMarkdownAnimations provides animations,
                LocalImageTransformer provides imageTransformer,
                LocalImageLinkHandler provides imageLinkHandler,
                LocalMarkdownAnnotator provides annotator,
                LocalReferenceLinkHandler provides referenceLinkHandler,
                LocalTextProvider provides RaftMarkdownTextProvider,
                LocalUriHandler provides uriHandler,
                LocalRaftMarkdownBodyClick provides onClick,
                LocalRaftMarkdownAnnotationRevision provides annotationRevision,
                LocalRaftMarkdownParagraphFillWidth provides fillWidth,
                LocalRaftMarkdownRenderTiming provides nodeTiming
            ),
            LocalRaftExternalMentionPinRegistry,
            externalMentionPinRegistry,
        ),
        LocalRaftMarkdownRowRenderCostSink,
        rowCensusToken
    )
    CompositionLocalProvider(*lightProvidedValues) {
        nodeTiming?.enterNode(paragraphNode.type.name)
        MarkdownParagraph(
            content = content,
            node = paragraphNode,
            modifier = markdownModifier,
            style = typography.paragraph,
        )
        nodeTiming?.exitNode()
    }
    val renderDurationUs = raftMarkdownMonotonicNanosSince(renderStartMark) / 1_000L
    if (renderDurationUs >= RaftMarkdownVendorTraceThresholdUs) {
        raftMarkdownLogSubTrace {
            "phase=markdown.layout.render_nodes durationUs=$renderDurationUs nodeCount=1"
        }
    }
    val renderValid = nodeTiming?.finishRender(renderDurationUs)
    if (renderValid == true) {
        rowCensusToken?.recordValidRender(renderDurationUs)
    }
}

// #192 layout hot path: hoist `slockMarkdownColors()` to a file-level `val` so the
// same `DefaultMarkdownColors` instance is reused across every recomposition. The
// original `@Composable fun slockMarkdownColors()` allocated a fresh instance every
// recomposition, which caused the downstream `Markdown(content, ...)` composable
// to see fresh `colors` references each time and run full recomposition + initial
// Text measure even when nothing actually changed.
// web MarkdownLink: `text-foreground-link` (light #1447E6 / dark #8EC5FF).
private val RaftMarkdownLinkBlue: Color get() = RaftAppThemeState.colors.foregroundLink

/**
 * Web `MarkdownContent` compact density margins, collapsed between sibling blocks as CSS does:
 * `p` / `ul` / `ol` `mb-1`, `h1` `mt-3 mb-1`, `h2`/`h3` `mt-2 mb-1`, `h4`–`h6` `mt-1 mb-0.5`,
 * blockquote `my-1`, code block and `hr` `my-2`. Quote, code and rule already paint their margin
 * as their own inset, and a list's last item its `li mb-0.5`; [sectionHeadingTopPadding] is the
 * h2/h3 inset document surfaces add. Tables, formulas, images and HTML keep their spacing.
 */
internal fun raftMarkdownBlockMargins(sectionHeadingTopPadding: Dp = 0.dp): (IElementType) -> RaftMarkdownBlockMargin? {
    val paragraph = RaftMarkdownBlockMargin(bottom = 4.dp)
    val list = RaftMarkdownBlockMargin(bottom = 4.dp, paintedBottom = RaftMarkdownListItemBottom)
    val h1 = RaftMarkdownBlockMargin(top = 12.dp, bottom = 4.dp)
    val h2 = RaftMarkdownBlockMargin(top = 8.dp, bottom = 4.dp, paintedTop = sectionHeadingTopPadding)
    val h3 = h2
    val minorHeading = RaftMarkdownBlockMargin(top = 4.dp, bottom = 2.dp)
    val quote = RaftMarkdownBlockMargin(top = 4.dp, bottom = 4.dp, paintedTop = 4.dp, paintedBottom = 4.dp)
    val code =
        RaftMarkdownBlockMargin(
            top = 8.dp,
            bottom = 8.dp,
            paintedTop = RaftMarkdownCodeSurfaceVerticalInset,
            paintedBottom = RaftMarkdownCodeSurfaceVerticalInset
        )
    val rule =
        RaftMarkdownBlockMargin(
            top = 8.dp,
            bottom = 8.dp,
            paintedTop = RaftMarkdownDividerVerticalPadding,
            paintedBottom = RaftMarkdownDividerVerticalPadding
        )
    return { type ->
        when (type) {
            MarkdownElementTypes.PARAGRAPH -> paragraph
            MarkdownElementTypes.ORDERED_LIST, MarkdownElementTypes.UNORDERED_LIST -> list
            MarkdownElementTypes.ATX_1, MarkdownElementTypes.SETEXT_1 -> h1
            MarkdownElementTypes.ATX_2, MarkdownElementTypes.SETEXT_2 -> h2
            MarkdownElementTypes.ATX_3 -> h3
            MarkdownElementTypes.ATX_4, MarkdownElementTypes.ATX_5, MarkdownElementTypes.ATX_6 -> minorHeading
            MarkdownElementTypes.BLOCK_QUOTE -> quote
            MarkdownElementTypes.CODE_FENCE, MarkdownElementTypes.CODE_BLOCK -> code
            MarkdownTokenTypes.HORIZONTAL_RULE -> rule
            GFMElementTypes.TABLE,
            GFMElementTypes.BLOCK_MATH,
            MarkdownElementTypes.IMAGE,
            MarkdownElementTypes.HTML_BLOCK -> RaftMarkdownBlockMargin.Barrier
            // EOL, whitespace, link definitions and `>` / list markers render nothing.
            else -> null
        }
    }
}

// File-level singleton for the same #192 stable-reference reason as the colors
// above (`markdownDimens(...)` is @Composable and would allocate a fresh
// instance every recomposition). Values mirror the library defaults except the
// blockquote rail: web renders border-l-2 (2px), the 1dp default reads
// hairline-thin on device (task #62).
private object RaftMarkdownDimens : MarkdownDimens {
    override val dividerThickness: Dp = 0.5.dp
    override val codeBackgroundCornerSize: Dp = 8.dp
    override val blockQuoteThickness: Dp = 2.dp
    override val tableMaxWidth: Dp = Dp.Unspecified
    // Unused: Raft tables size columns to their content (MarkdownTable, artin 11-03).
    override val tableCellWidth: Dp = Dp.Unspecified
    override val tableSeparatorThickness: Dp = 1.dp
    // Legacy uniform inset; Raft tables use RaftMarkdownTableCellPadding (web px-2 py-1).
    override val tableCellPadding: Dp = 6.dp
    // web chat table has no radius (and the vendor table never read this).
    override val tableCornerSize: Dp = 0.dp
}
// web MarkdownContent BaseCodePre: `bg-layer-code text-code-foreground border
// border-line-hairline rounded-container px-3 py-2 pr-12 font-mono
// [font-size:inherit]` (light: white surface, dark: #0A0C10).
private val RaftMarkdownCodeBlockBackground: Color get() = RaftAppThemeState.colors.layerCode
private val RaftMarkdownCodeBlockForeground: Color get() = RaftAppThemeState.colors.codeForeground
/** web MarkdownContent th/td `px-2 py-1`. */
internal val RaftMarkdownTableCellPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
private val RaftMarkdownCodeBlockBorderWidth = 1.dp
private val RaftMarkdownCodeBlockHorizontalPadding = 12.dp
private val RaftMarkdownCodeBlockVerticalPadding = 8.dp
private val RaftMarkdownCodeBlockInnerHorizontalPadding =
    RaftMarkdownCodeBlockHorizontalPadding - RaftMarkdownCodeBlockBorderWidth
private val RaftMarkdownCodeBlockInnerVerticalPadding =
    RaftMarkdownCodeBlockVerticalPadding - RaftMarkdownCodeBlockBorderWidth
private val RaftMarkdownCodeSurfaceVerticalInset = 8.dp
private val RaftMarkdownCodeActionInset = 6.dp
private val RaftMarkdownCodeActionGap = RaftAppSpacing.Xs
private val RaftMarkdownCodeActionStartLead = RaftAppSpacing.Sm
private val RaftMarkdownCodeActionButtonSize = RaftUiComponentTokens.Touch.rowActionSize
private val RaftMarkdownCodeActionInnerEnd = RaftMarkdownCodeActionInset - RaftMarkdownCodeBlockBorderWidth
private val RaftMarkdownCodeBlockMinHeight = RaftMarkdownCodeActionButtonSize + RaftMarkdownCodeActionInset * 2
// Reserve the opaque floating action plate's exact width at the trailing edge of the code in every
// mode (scroll, wrap, and share image) so first-line text never hides beneath Copy / Wrap lines
// and horizontal scroll extends far enough to clear the plate completely (#wg-mobile-sync:#523).
internal val RaftMarkdownCodeBlockOneActionEndPadding =
    RaftMarkdownCodeActionStartLead + RaftMarkdownCodeActionButtonSize + RaftMarkdownCodeActionInnerEnd
internal val RaftMarkdownCodeBlockTwoActionEndPadding =
    RaftMarkdownCodeActionStartLead +
        RaftMarkdownCodeActionButtonSize * 2 +
        RaftMarkdownCodeActionGap +
        RaftMarkdownCodeActionInnerEnd
internal val RaftMarkdownMinimumInlineLineHeight = 22.sp
// web hr: raft-ui Separator (1px `line-hairline`) with `my-2`.
private val RaftMarkdownDividerColor: Color get() = RaftColor.BorderHairline
private val RaftMarkdownDividerThickness = 1.dp
private val RaftMarkdownDividerVerticalPadding = RaftAppSpacing.Sm

// task #66: persistent transparent copy affordance on code blocks — the old
// native Android app had this (May task #9: transparent tap area + lucide copy
// icon, no plate) and the KMP rewrite dropped it, leaving no way to copy code
// on phones. Shared implementation = Android/iOS behave identically.
/**
 * A code fence's info string as its language tag: trimmed, null when blank. The parser hands
 * the info string over verbatim to the end of the line, so a trailing space or the `\r` of CRLF
 * content would otherwise hide `mermaid` (#2539).
 */
internal fun raftMarkdownFenceLanguage(info: String?): String? = info?.trim()?.takeIf { it.isNotEmpty() }

internal fun raftMarkdownIsMermaidFence(language: String?): Boolean =
    raftMarkdownFenceLanguage(language).equals("mermaid", ignoreCase = true)

@Composable
private fun RaftMarkdownCodeBlockWithCopy(
    code: String,
    fenceInfo: String?,
    style: TextStyle,
    blockKey: String? = null,
) {
    val language = raftMarkdownFenceLanguage(fenceInfo)
    // A cut preview's diagram is not whole: its source shows until the message replaces it.
    if (raftMarkdownIsMermaidFence(language) && !LocalRaftMarkdownInert.current) {
        // Diagram labels follow the message body font (not the code font), in the multi-weight
        // family so the scene's bold labels pick the bundled Bold face.
        val paragraph = LocalMarkdownTypography.current.paragraph
        val diagramTextStyle =
            remember(paragraph) { paragraph.copy(fontFamily = raftMultiWeightFontFamily("sans")) }
        RaftMermaidDiagramBlock(
            code = code,
            diagramTextStyle = diagramTextStyle,
            fallback = {
                // Mermaid source view never gets chat code-block auto-fold (web CodeBlock showCopyButton=false).
                CompositionLocalProvider(LocalRaftCodeBlockCollapseHost provides null) {
                    RaftMarkdownCodeBlockContent(code, language, style, blockKey = null)
                }
            }
        )
    } else {
        RaftMarkdownCodeBlockContent(code, language, style, blockKey = blockKey)
    }
}

internal const val RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG = "markdown-code-block-surface"
internal const val RAFT_MARKDOWN_CODE_BLOCK_TEXT_TAG = "markdown-code-block-text"
internal const val RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG = "markdown-code-block-wrap"
internal const val RAFT_MARKDOWN_CODE_BLOCK_COPY_TAG = "markdown-code-block-copy"
internal const val RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG = "markdown-code-block-collapse-toggle"

/**
 * Counts the logical lines in [text] (matching Compose MultiParagraph line breaking on LF, CRLF,
 * and CR), so wrapped layout can detect whether any line wrapped onto extra visual lines.
 */
internal fun raftMarkdownCodeLogicalLineCount(text: String): Int {
    var lines = 1
    var index = 0
    while (index < text.length) {
        val ch = text[index]
        if (ch == '\r') {
            lines += 1
            if (index + 1 < text.length && text[index + 1] == '\n') {
                index += 1
            }
        } else if (ch == '\n') {
            lines += 1
        }
        index += 1
    }
    return lines
}

/**
 * Pure overflow predicate for a message code block (`slock#18820` / `#18829`):
 * - When laid out wrapped (`laidOutWrapped == true`): true if any logical line wrapped onto extra
 *   visual lines (`visualLineCount > logicalLineCount`), the layout flagged width overflow, or any
 *   unbroken line extended past [innerWidthPx].
 * - When laid out unwrapped (`laidOutWrapped == false`): true once [innerWidthPx] is known (> 0)
 *   and the widest line exceeds [innerWidthPx] by more than half a pixel.
 */
internal fun raftMarkdownCodeBlockHasOverflow(
    laidOutWrapped: Boolean,
    visualLineCount: Int,
    logicalLineCount: Int,
    didOverflowWidth: Boolean,
    maxLineRightPx: Float,
    innerWidthPx: Float,
): Boolean {
    if (laidOutWrapped) {
        if (visualLineCount > logicalLineCount || didOverflowWidth) return true
        return innerWidthPx > 0f && maxLineRightPx > innerWidthPx + 0.5f
    }
    return innerWidthPx > 0f && maxLineRightPx > innerWidthPx + 0.5f
}

private data class RaftMarkdownCodeLayoutSnapshot(
    val laidOutWrapped: Boolean,
    val laidOutWithWrapToggle: Boolean,
    val visualLineCount: Int,
    val logicalLineCount: Int,
    val didOverflowWidth: Boolean,
    val maxLineRightPx: Float,
)

internal fun raftMarkdownCodeBlockAvailableWidthPx(
    containerWidthPx: Int,
    startPaddingPx: Float,
    endPaddingPx: Float,
): Float = (containerWidthPx - startPaddingPx - endPaddingPx).coerceAtLeast(0f)

private class RaftCodeBlockCollapseLayoutState {
    var overflows: Boolean = false
    var publishedOverflows: Boolean? = null
    var clipped: Boolean = false
    var contentHeightPx: Int = 0
    val fade = RaftLongMessageBodyLayoutState()
}

private class RaftCodeBlockCoordsHolder {
    var coordinates: LayoutCoordinates? = null
}

@Stable
private class RaftCodeBlockClipSpec(
    val host: RaftCodeBlockCollapseHost,
    val expanded: Boolean,
    val minHiddenPx: Int,
    val fadePx: Float,
    val layoutState: RaftCodeBlockCollapseLayoutState,
    val onOverflowsMeasured: (Boolean) -> Unit,
)

@Composable
private fun RaftMarkdownCodeBlockContent(
    code: String,
    language: String?,
    style: TextStyle,
    blockKey: String? = null,
) {
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = remember { Utils.bridgeModule(pager.pagerId) }
    var copied by remember { mutableStateOf(false) }
    if (copied) {
        LaunchedEffect(Unit) {
            delay(1500)
            copied = false
        }
    }
    val fitWidth = LocalRaftMarkdownFitWidth.current
    val inert = LocalRaftMarkdownInert.current
    val wrap = fitWidth || RaftDisplayPreferenceRuntime.observeCodeBlockWrap()
    val density = LocalDensity.current
    val startPaddingPx = with(density) { RaftMarkdownCodeBlockInnerHorizontalPadding.roundToPx().toFloat() }
    val actionStartLeadPx = with(density) { RaftMarkdownCodeActionStartLead.roundToPx() }
    val actionButtonSizePx = with(density) { RaftMarkdownCodeActionButtonSize.roundToPx() }
    val actionGapPx = with(density) { RaftMarkdownCodeActionGap.roundToPx() }
    val actionInnerEndPx = with(density) { RaftMarkdownCodeActionInnerEnd.roundToPx() }
    val oneActionEndPaddingPx = (actionStartLeadPx + actionButtonSizePx + actionInnerEndPx).toFloat()
    val twoActionEndPaddingPx =
        (actionStartLeadPx + actionButtonSizePx * 2 + actionGapPx + actionInnerEndPx).toFloat()
    var containerWidthPx by remember { mutableIntStateOf(0) }
    var lastLayout by remember { mutableStateOf<RaftMarkdownCodeLayoutSnapshot?>(null) }
    val logicalLineCount = remember(code) { raftMarkdownCodeLogicalLineCount(code) }
    val currentLogicalLineCount by rememberUpdatedState(logicalLineCount)
    val oneActionInnerWidthPx =
        raftMarkdownCodeBlockAvailableWidthPx(containerWidthPx, startPaddingPx, oneActionEndPaddingPx)
    val twoActionInnerWidthPx =
        raftMarkdownCodeBlockAvailableWidthPx(containerWidthPx, startPaddingPx, twoActionEndPaddingPx)
    val hasOverflow =
        lastLayout?.let { snapshot ->
            val availableWidthPx =
                if (snapshot.laidOutWrapped && snapshot.laidOutWithWrapToggle) {
                    twoActionInnerWidthPx
                } else {
                    oneActionInnerWidthPx
                }
            raftMarkdownCodeBlockHasOverflow(
                laidOutWrapped = snapshot.laidOutWrapped,
                visualLineCount = snapshot.visualLineCount,
                logicalLineCount = snapshot.logicalLineCount,
                didOverflowWidth = snapshot.didOverflowWidth,
                maxLineRightPx = snapshot.maxLineRightPx,
                innerWidthPx = availableWidthPx,
            )
        } == true
    val showWrapToggle = hasOverflow && !fitWidth
    val currentShowWrapToggle by rememberUpdatedState(showWrapToggle)
    val reservedEndPadding =
        with(density) {
            (if (showWrapToggle) twoActionEndPaddingPx else oneActionEndPaddingPx).toDp()
        }
    val surfaceContent: @Composable (verticalInset: Dp, collapseClip: RaftCodeBlockClipSpec?) -> Unit =
        { verticalInset, collapseClip ->
            // Code blocks stay left-to-right even inside RTL blockquotes or lists (botiverse/slock #15039).
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                RaftMarkdownCodeSurface(
                    code = code,
                    language = language,
                    style = style.withRaftTextDirection(RaftTextDirection.Ltr),
                    wrap = wrap,
                    endPadding = reservedEndPadding,
                    verticalInset = verticalInset,
                    collapseClip = collapseClip,
                    onContainerWidthChanged = { widthPx ->
                        if (containerWidthPx != widthPx) containerWidthPx = widthPx
                    },
                    onCodeTextLayout = { laidOutWrapped, layoutResult ->
                        var maxRight = 0f
                        for (line in 0 until layoutResult.lineCount) {
                            val right = layoutResult.getLineRight(line)
                            if (right > maxRight) maxRight = right
                        }
                        val snapshot =
                            RaftMarkdownCodeLayoutSnapshot(
                                laidOutWrapped = laidOutWrapped,
                                laidOutWithWrapToggle = currentShowWrapToggle,
                                visualLineCount = layoutResult.lineCount,
                                logicalLineCount = currentLogicalLineCount,
                                didOverflowWidth = layoutResult.didOverflowWidth,
                                maxLineRightPx = maxRight,
                            )
                        if (lastLayout != snapshot) {
                            lastLayout = snapshot
                        }
                    },
                    floatingActions = {
                        // The buttons' room stays reserved, so the code does not move when they come.
                        if (inert) return@RaftMarkdownCodeSurface
                        // raft-ui 0.119 CodeBlock (`slock#18820` / `#18829` / `#18858`): actions float at the
                        // top right over the code surface on the opaque code surface (`layer-code`, 8dp
                        // lead before the first button, 6dp from the frame corner, 4dp apart) so scrolling
                        // or wrapped text never shows through behind or past the buttons. The wrap toggle
                        // appears before Copy only while a line overflows the block; pressed, it stays at
                        // full strength to signal wrapping is active. No tooltip: long press belongs to row.
                        val singleVisualLine =
                            logicalLineCount == 1 && (!wrap || lastLayout?.let { it.laidOutWrapped && it.visualLineCount == 1 } == true)
                        val actionPlateShape = RoundedCornerShape(bottomStart = RaftAppRadius.Chip)
                        val actionButtons: @Composable RowScope.() -> Unit = {
                            if (showWrapToggle) {
                                val wrapChipShape = RoundedCornerShape(RaftAppRadius.Chip)
                                RaftIconButton(
                                    onClick = { RaftDisplayPreferenceRuntime.setCodeBlockWrap(!wrap) },
                                    tooltip = null,
                                    contentDescription = stringResource(Res.string.markdown_code_block_wrap_lines),
                                    modifier =
                                        Modifier
                                            .testTag(RAFT_MARKDOWN_CODE_BLOCK_WRAP_TAG)
                                            .then(
                                                if (wrap) {
                                                    Modifier.background(RaftTheme.colors.fillSubtle, wrapChipShape)
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            .semantics { toggleableState = ToggleableState(wrap) },
                                    variant = RaftButtonVariant.Ghost,
                                    size = RaftIconButtonSize.Sm,
                                ) {
                                    RaftLucideIcon(
                                        name = RaftLucideIconName.TextWrap,
                                        color =
                                            raftArgbHex(
                                                RaftMarkdownCodeBlockForeground.copy(alpha = if (wrap) 1f else 0.55f)
                                            ),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            RaftIconButton(
                                onClick = {
                                    bridge.copyToPasteboard(code)
                                    copied = true
                                },
                                tooltip = null,
                                contentDescription = stringResource(if (copied) Res.string.common_copied else Res.string.common_copy),
                                modifier = Modifier.testTag(RAFT_MARKDOWN_CODE_BLOCK_COPY_TAG),
                                variant = RaftButtonVariant.Ghost,
                                size = RaftIconButtonSize.Sm,
                            ) {
                                RaftLucideIcon(
                                    name = if (copied) RaftLucideIconName.Check else RaftLucideIconName.Copy,
                                    // web CopyIconButton surface="code": quiet at 0.55 until copied.
                                    color =
                                        raftArgbHex(
                                            RaftMarkdownCodeBlockForeground.copy(alpha = if (copied) 1f else 0.55f)
                                        ),
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                        if (singleVisualLine) {
                            // Single-line blocks mask the entire right strip across any fontScale so
                            // scrolling text never peeks above, below, or beside the action buttons.
                            Box(modifier = Modifier.matchParentSize()) {
                                Row(
                                    modifier =
                                        Modifier
                                            .align(Alignment.CenterEnd)
                                            .fillMaxHeight()
                                            .background(RaftMarkdownCodeBlockBackground)
                                            .padding(
                                                start = RaftMarkdownCodeActionStartLead,
                                                end = RaftMarkdownCodeActionInnerEnd,
                                            ),
                                    horizontalArrangement = Arrangement.spacedBy(RaftMarkdownCodeActionGap),
                                    verticalAlignment = Alignment.CenterVertically,
                                    content = actionButtons,
                                )
                            }
                        } else {
                            // Multi-line blocks keep bottom = 0.dp so the opaque plate ends above Line 2
                            // ascenders while staying flush with the inner top and right edges.
                            Row(
                                modifier =
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .background(RaftMarkdownCodeBlockBackground, actionPlateShape)
                                        .padding(
                                            start = RaftMarkdownCodeActionStartLead,
                                            top = RaftMarkdownCodeActionInnerEnd,
                                            end = RaftMarkdownCodeActionInnerEnd,
                                        ),
                                horizontalArrangement = Arrangement.spacedBy(RaftMarkdownCodeActionGap),
                                verticalAlignment = Alignment.CenterVertically,
                                content = actionButtons,
                            )
                        }
                    },
                )
            }
        }

    // Independent chat code-block fold (slock#19321, Appearance "Fold long messages"): null
    // everywhere outside chat message bodies (attachments, documents, quotes, forwards, Mermaid,
    // share capture).
    val collapseHost = LocalRaftCodeBlockCollapseHost.current?.takeUnless { fitWidth || inert }
    if (collapseHost == null) {
        surfaceContent(RaftMarkdownCodeSurfaceVerticalInset, null)
        return
    }
    val cacheKey =
        remember(collapseHost.messageId, collapseHost.blockKeyPrefix, blockKey, code) {
            raftCodeBlockCollapseKey(collapseHost.messageId, collapseHost.blockKeyPrefix, blockKey, code)
        }
    val sourceLineCount = remember(code) { raftCodeBlockSourceLineCount(code) }
    val minHiddenPx = with(density) { RaftLongMessageCollapseMinHiddenDp.dp.roundToPx() }
    val shortFadeMinHeightPx = with(density) { RaftLongMessageCollapseShortFadeMinHeightDp.dp.roundToPx() }
    val shortFadePx = with(density) { RaftLongMessageCollapseShortFadeDp.dp.toPx() }
    val longFadePx = with(density) { RaftLongMessageCollapseFadeDp.dp.toPx() }
    val toggleRowPx = with(density) { RaftLongMessageCollapseToggleRowDp.dp.roundToPx() }
    val thresholdPx = collapseHost.thresholdPx
    val fadePx =
        raftLongMessageFadeHeightPx(
            thresholdPx = thresholdPx,
            shortFadeMinHeightPx = shortFadeMinHeightPx,
            shortFadePx = shortFadePx,
            longFadePx = longFadePx,
        )
    // Observe generation so outer collapse synchronously resets inner expansion.
    collapseHost.collapseGeneration
    val expanded = collapseHost.isExpanded(cacheKey)
    // Tri-state: null until the first real measure pass completes, so LazyColumn scroll-back of an
    // already-expanded code block never prematurely unregisters outer auto-fold suppression.
    var overflowsMeasured by remember(cacheKey) { mutableStateOf<Boolean?>(null) }
    val overflows = overflowsMeasured == true
    val collapseLayoutState = remember(cacheKey) { RaftCodeBlockCollapseLayoutState() }
    val codeBlockCoords = remember(cacheKey) { RaftCodeBlockCoordsHolder() }
    val messageHasStickyCollapse = collapseHost.messageHasStickyCollapse
    val stickyTargetKey = remember(cacheKey) { raftCodeBlockStickyTargetKey(cacheKey) }
    val latestCodeTapObserver = rememberUpdatedState(LocalRaftMarkdownCodeTapObserver.current)
    val latestThresholdPx = rememberUpdatedState(thresholdPx)
    val latestMessageHasStickyCollapse = rememberUpdatedState(messageHasStickyCollapse)
    val onCollapseCodeBlock =
        remember(collapseHost, cacheKey, codeBlockCoords, collapseLayoutState) {
            {
                latestCodeTapObserver.value?.invoke()
                val topInWindow = codeBlockCoords.coordinates?.takeIf { it.isAttached }?.positionInWindow()?.y
                val shrinkPx = (collapseLayoutState.contentHeightPx - latestThresholdPx.value).coerceAtLeast(0)
                collapseHost.onChildCollapse(cacheKey, topInWindow, shrinkPx)
            }
        }
    val onExpandCodeBlock =
        remember(collapseHost, cacheKey, collapseLayoutState) {
            {
                latestCodeTapObserver.value?.invoke()
                val growPx = (collapseLayoutState.contentHeightPx - latestThresholdPx.value).coerceAtLeast(0)
                collapseHost.onChildExpand(cacheKey, growPx)
            }
        }
    val onToggleCodeBlock = if (expanded) onCollapseCodeBlock else onExpandCodeBlock
    // Keep outer auto-fold suppression synced ONLY while this block is both expanded and overflowing:
    // if wrap toggles off or viewport grows so it no longer overflows, unregister immediately,
    // without clearing suppression before the first measure pass after LazyColumn scroll-back.
    LaunchedEffect(collapseHost, cacheKey, expanded, overflowsMeasured) {
        when {
            expanded && overflowsMeasured == true -> collapseHost.registerExpandedOverflowingChild(cacheKey)
            !expanded || overflowsMeasured == false -> collapseHost.unregisterExpandedOverflowingChild(cacheKey)
        }
    }
    // Sticky Collapse candidate unregisters on dispose/collapse/non-overflow or when outer owns pinning.
    DisposableEffect(collapseHost, stickyTargetKey, expanded, overflows, messageHasStickyCollapse) {
        if (expanded && overflows && !messageHasStickyCollapse) {
            codeBlockCoords.coordinates?.takeIf { it.isAttached }?.let { coords ->
                collapseHost.updateStickyCandidate(stickyTargetKey, coords, onCollapseCodeBlock)
            }
        } else {
            collapseHost.unregisterStickyCandidate(stickyTargetKey)
        }
        onDispose {
            collapseHost.unregisterStickyCandidate(stickyTargetKey)
        }
    }
    val onOverflowsMeasured = remember(cacheKey) { { next: Boolean -> overflowsMeasured = next } }
    val clipSpec =
        remember(collapseHost, expanded, minHiddenPx, fadePx, collapseLayoutState, onOverflowsMeasured) {
            RaftCodeBlockClipSpec(
                host = collapseHost,
                expanded = expanded,
                minHiddenPx = minHiddenPx,
                fadePx = fadePx,
                layoutState = collapseLayoutState,
                onOverflowsMeasured = onOverflowsMeasured,
            )
        }
    val trackingModifier =
        remember(expanded, overflows, codeBlockCoords, collapseHost, stickyTargetKey, onCollapseCodeBlock) {
            if (expanded && overflows) {
                Modifier.onGloballyPositioned { coords ->
                    codeBlockCoords.coordinates = coords
                    if (!latestMessageHasStickyCollapse.value) {
                        collapseHost.updateStickyCandidate(stickyTargetKey, coords, onCollapseCodeBlock)
                    }
                }
            } else {
                Modifier
            }
        }
    val outerMeasurePolicy =
        remember(collapseLayoutState, toggleRowPx) {
            object : MeasurePolicy {
                override fun MeasureScope.measure(
                    measurables: List<Measurable>,
                    constraints: Constraints,
                ): MeasureResult {
                    val surface = measurables[0].measure(constraints.copy(minHeight = 0))
                    val showToggle = collapseLayoutState.overflows
                    val toggle =
                        if (showToggle) {
                            measurables.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        } else {
                            null
                        }
                    val toggleHeight = if (showToggle) toggleRowPx else 0
                    val width = maxOf(surface.width, toggle?.width ?: 0).coerceIn(constraints.minWidth, constraints.maxWidth)
                    return layout(width, surface.height + toggleHeight) {
                        surface.place(0, 0)
                        toggle?.place(0, surface.height)
                    }
                }

                override fun IntrinsicMeasureScope.minIntrinsicWidth(
                    measurables: List<IntrinsicMeasurable>,
                    height: Int,
                ): Int =
                    maxOf(
                        measurables.getOrNull(0)?.minIntrinsicWidth(height) ?: 0,
                        measurables.getOrNull(1)?.minIntrinsicWidth(height) ?: 0,
                    )

                override fun IntrinsicMeasureScope.maxIntrinsicWidth(
                    measurables: List<IntrinsicMeasurable>,
                    height: Int,
                ): Int =
                    maxOf(
                        measurables.getOrNull(0)?.maxIntrinsicWidth(height) ?: 0,
                        measurables.getOrNull(1)?.maxIntrinsicWidth(height) ?: 0,
                    )

                override fun IntrinsicMeasureScope.minIntrinsicHeight(
                    measurables: List<IntrinsicMeasurable>,
                    width: Int,
                ): Int {
                    val surfaceHeight = measurables.getOrNull(0)?.minIntrinsicHeight(width) ?: 0
                    val toggleHeight = if (measurables.size > 1) toggleRowPx else 0
                    return surfaceHeight + toggleHeight
                }

                override fun IntrinsicMeasureScope.maxIntrinsicHeight(
                    measurables: List<IntrinsicMeasurable>,
                    width: Int,
                ): Int {
                    val surfaceHeight = measurables.getOrNull(0)?.maxIntrinsicHeight(width) ?: 0
                    val toggleHeight = if (measurables.size > 1) toggleRowPx else 0
                    return surfaceHeight + toggleHeight
                }
            }
        }
    Layout(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = RaftMarkdownCodeSurfaceVerticalInset)
                .then(trackingModifier),
        content = {
            surfaceContent(0.dp, clipSpec)
            if (overflows) {
                RaftCodeBlockCollapseToggle(
                    expanded = expanded,
                    sourceLineCount = sourceLineCount,
                    onClick = onToggleCodeBlock,
                )
            }
        },
        measurePolicy = outerMeasurePolicy,
    )
}

@Composable
private fun RaftCodeBlockCollapseToggle(
    expanded: Boolean,
    sourceLineCount: Int,
    onClick: () -> Unit,
) {
    val hoistedRowStrings = LocalThreadMessageRowStrings.current
    val label =
        if (expanded) {
            hoistedRowStrings?.longMessageCollapse ?: stringResource(Res.string.thread_long_message_collapse)
        } else {
            stringResource(
                if (sourceLineCount == 1) {
                    Res.string.markdown_code_block_show_all_lines_one
                } else {
                    Res.string.markdown_code_block_show_all_lines_other
                },
                sourceLineCount,
            )
        }
    Box(
        modifier = Modifier.height(RaftLongMessageCollapseToggleRowDp.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        RaftTextLink(
            text = label,
            onClick = onClick,
            modifier =
                Modifier
                    .testTag(RAFT_MARKDOWN_CODE_BLOCK_TOGGLE_TAG)
                    .threadMessageInlineControl(role = "code_block_toggle", onNearTap = onClick),
            style = RaftTheme.typography.footnote,
        )
    }
}

/**
 * Told when a tap lands on a code block, so a message row's own tap can leave it alone: the web's
 * `handleMobileTap` skips taps on `pre, code` (stdrc, 2026-10-29, #proj-raft-ui:911ccc08). Called on
 * the tap's release, before the row dispatches its tap; the pointer is never consumed, so a long
 * press, text selection and the copy button work as before. Null outside a message row.
 */
internal val LocalRaftMarkdownCodeTapObserver = compositionLocalOf<(() -> Unit)?> { null }

@Composable
private fun Modifier.raftMarkdownObserveCodeTap(): Modifier {
    val observer = LocalRaftMarkdownCodeTapObserver.current ?: return this
    val currentObserver by rememberUpdatedState(observer)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val up = waitForUpOrCancellation()
            if (up != null && up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                currentObserver()
            }
        }
    }
}

/**
 * Code block surface. Replaces the vendor `MarkdownCode`, whose background is
 * drawn before the clip (square corners) and which has no border.
 */
@Composable
private fun RaftMarkdownCodeSurface(
    code: String,
    language: String?,
    style: TextStyle,
    wrap: Boolean,
    endPadding: Dp,
    verticalInset: Dp = RaftMarkdownCodeSurfaceVerticalInset,
    collapseClip: RaftCodeBlockClipSpec? = null,
    onContainerWidthChanged: (Int) -> Unit,
    onCodeTextLayout: (laidOutWrapped: Boolean, TextLayoutResult) -> Unit,
    floatingActions: @Composable BoxScope.() -> Unit,
) {
    val shape = RoundedCornerShape(RaftAppRadius.Container)
    val innerShape = RoundedCornerShape(RaftAppRadius.Container - RaftMarkdownCodeBlockBorderWidth)
    // Syntax colours for a known fence language (RaftMarkdownCodeHighlight.kt); plain otherwise.
    val highlighted = rememberRaftHighlightedCode(code, language)
    val scrollState = rememberScrollState()
    val backSwipe = rememberRaftBackSwipeScroll(scrollState, enabled = !wrap)
    val currentWrap by rememberUpdatedState(wrap)
    val currentOnCodeTextLayout by rememberUpdatedState(onCodeTextLayout)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = verticalInset)
                .testTag(RAFT_MARKDOWN_CODE_BLOCK_SURFACE_TAG)
                .defaultMinSize(minHeight = RaftMarkdownCodeBlockMinHeight)
                // Horizontal drags that start on code are never the thread list's time reveal.
                .raftKeepsHorizontalDrags()
                .clip(shape)
                .raftMarkdownObserveCodeTap()
                .background(RaftMarkdownCodeBlockBackground)
                .border(RaftMarkdownCodeBlockBorderWidth, RaftColor.BorderHairline, shape)
    ) {
        // Clip both the scrolling text and the opaque top-right action plate strictly inside the
        // 1dp hairline border so clipped characters never peek beneath the border on the right edge.
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(RaftMarkdownCodeBlockBorderWidth)
                    .defaultMinSize(minHeight = RaftMarkdownCodeBlockMinHeight - RaftMarkdownCodeBlockBorderWidth * 2)
                    .onSizeChanged { onContainerWidthChanged(it.width) }
                    .clip(innerShape)
        ) {
            val textPadding =
                PaddingValues(
                    start = RaftMarkdownCodeBlockInnerHorizontalPadding,
                    top = RaftMarkdownCodeBlockInnerVerticalPadding,
                    end = endPadding,
                    bottom = RaftMarkdownCodeBlockInnerVerticalPadding,
                )
            val textModifier =
                if (wrap) {
                    Modifier.fillMaxWidth().padding(textPadding).testTag(RAFT_MARKDOWN_CODE_BLOCK_TEXT_TAG)
                } else {
                    Modifier.padding(textPadding).testTag(RAFT_MARKDOWN_CODE_BLOCK_TEXT_TAG)
                }
            val contentModifier =
                if (wrap) {
                    Modifier.fillMaxWidth()
                } else {
                    Modifier
                        .fillMaxWidth()
                        .then(backSwipe.modifier)
                        .horizontalScroll(scrollState, enabled = backSwipe.userScrollEnabled)
                }
            val codeTextBox: @Composable () -> Unit = {
                Box(modifier = contentModifier) {
                    if (highlighted != null) {
                        MarkdownBasicText(
                            text = highlighted,
                            color = RaftMarkdownCodeBlockForeground,
                            style = style,
                            softWrap = wrap,
                            modifier = textModifier,
                            onTextLayout = { result -> currentOnCodeTextLayout(currentWrap, result) },
                        )
                    } else {
                        MarkdownBasicText(
                            text = code,
                            color = RaftMarkdownCodeBlockForeground,
                            style = style,
                            softWrap = wrap,
                            modifier = textModifier,
                            onTextLayout = { result -> currentOnCodeTextLayout(currentWrap, result) },
                        )
                    }
                }
            }
            if (collapseClip == null) {
                Box(modifier = Modifier.fillMaxWidth().align(Alignment.CenterStart)) {
                    codeTextBox()
                }
            } else {
                val codeBlockBackgroundColor = RaftMarkdownCodeBlockBackground
                val drawFadeModifier =
                    remember(collapseClip.layoutState, collapseClip.fadePx, codeBlockBackgroundColor) {
                        Modifier.drawWithContent {
                            if (!collapseClip.layoutState.clipped) {
                                drawContent()
                                return@drawWithContent
                            }
                            val width = size.width
                            val height = size.height
                            clipRect(0f, 0f, width, height) {
                                this@drawWithContent.drawContent()
                                val fade = minOf(collapseClip.fadePx, height)
                                if (fade > 0f) {
                                    drawRect(
                                        brush =
                                            collapseClip.layoutState.fade.fadeBrushFor(
                                                height = height,
                                                fade = fade,
                                                fadeBackgroundColor = codeBlockBackgroundColor,
                                            ),
                                        topLeft = Offset(0f, height - fade),
                                        size = Size(width, fade),
                                    )
                                }
                            }
                        }
                    }
                // Explicit MeasurePolicy with side-effect-free intrinsic methods so MarkdownBlockQuote
                // (`Row(height(IntrinsicSize.Min))`) never runs the measure block with synthetic
                // 32767px intrinsic heights or mutates overflow state during intrinsic passes.
                val clipMeasurePolicy =
                    remember(collapseClip) {
                        object : MeasurePolicy {
                            override fun MeasureScope.measure(
                                measurables: List<Measurable>,
                                constraints: Constraints,
                            ): MeasureResult {
                                val unbounded = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                                val placeable = measurables[0].measure(unbounded)
                                val width = placeable.width.coerceIn(constraints.minWidth, constraints.maxWidth)
                                val contentHeight = placeable.height
                                val activeThresholdPx = collapseClip.host.thresholdPx
                                val nowOverflows =
                                    activeThresholdPx > 0 && contentHeight > activeThresholdPx + collapseClip.minHiddenPx
                                val visibleHeight =
                                    if (nowOverflows && !collapseClip.expanded && activeThresholdPx > 0) {
                                        minOf(contentHeight, activeThresholdPx)
                                    } else {
                                        contentHeight
                                    }
                                collapseClip.layoutState.contentHeightPx = contentHeight
                                collapseClip.layoutState.overflows = nowOverflows
                                collapseClip.layoutState.clipped = visibleHeight < contentHeight
                                if (collapseClip.layoutState.publishedOverflows != nowOverflows) {
                                    collapseClip.layoutState.publishedOverflows = nowOverflows
                                    collapseClip.onOverflowsMeasured(nowOverflows)
                                }
                                return layout(width, visibleHeight) {
                                    placeable.place(0, 0)
                                }
                            }

                            override fun IntrinsicMeasureScope.minIntrinsicWidth(
                                measurables: List<IntrinsicMeasurable>,
                                height: Int,
                            ): Int = measurables.firstOrNull()?.minIntrinsicWidth(height) ?: 0

                            override fun IntrinsicMeasureScope.maxIntrinsicWidth(
                                measurables: List<IntrinsicMeasurable>,
                                height: Int,
                            ): Int = measurables.firstOrNull()?.maxIntrinsicWidth(height) ?: 0

                            override fun IntrinsicMeasureScope.minIntrinsicHeight(
                                measurables: List<IntrinsicMeasurable>,
                                width: Int,
                            ): Int {
                                val fullHeight = measurables.firstOrNull()?.minIntrinsicHeight(width) ?: 0
                                val threshold = collapseClip.host.thresholdPx
                                val wouldOverflow = threshold > 0 && fullHeight > threshold + collapseClip.minHiddenPx
                                return if (wouldOverflow && !collapseClip.expanded) minOf(fullHeight, threshold) else fullHeight
                            }

                            override fun IntrinsicMeasureScope.maxIntrinsicHeight(
                                measurables: List<IntrinsicMeasurable>,
                                width: Int,
                            ): Int {
                                val fullHeight = measurables.firstOrNull()?.maxIntrinsicHeight(width) ?: 0
                                val threshold = collapseClip.host.thresholdPx
                                val wouldOverflow = threshold > 0 && fullHeight > threshold + collapseClip.minHiddenPx
                                return if (wouldOverflow && !collapseClip.expanded) minOf(fullHeight, threshold) else fullHeight
                            }
                        }
                    }
                Layout(
                    content = codeTextBox,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .align(Alignment.CenterStart)
                            .then(
                                if (!collapseClip.expanded) {
                                    Modifier.clipToBounds().then(drawFadeModifier)
                                } else {
                                    drawFadeModifier
                                }
                            ),
                    measurePolicy = clipMeasurePolicy,
                )
            }
            floatingActions()
        }
    }
}

/**
 * web `ol list-decimal pl-5`: the number hangs outside the text, right-aligned in the same
 * 1.25em marker slot the bullets use, so numbered and bulleted items start their text at the same
 * indent. Numbering starts at the first item's number, as `<ol start>` does.
 */
@Composable
private fun RaftMarkdownOrderedList(model: MarkdownComponentModel) {
    val style = model.typography.ordered
    val density = LocalDensity.current
    val fontSize = with(density) { (if (style.fontSize.isSpecified) style.fontSize else RaftMarkdownBodyFontSize).toDp() }
    val start = remember(model.node, model.content) { raftMarkdownOrderedListStart(model.node, model.content) }
    MarkdownListItems(
        content = model.content,
        node = model.node,
        depth = model.listDepth,
    ) { index, _ ->
        // At least the slot; a long number ("100.") widens it rather than spilling out.
        MarkdownBasicText(
            text = raftMarkdownOrderedListMarker(start, index),
            style = style,
            modifier =
                Modifier
                    .widthIn(min = fontSize * MarkdownListIndentEm)
                    .padding(end = fontSize * RaftMarkdownOrderedMarkerGapEm),
            textAlign = TextAlign.End,
            softWrap = false,
        )
    }
}

// Chromium's outside decimal marker ends with a space before the text (about 0.25em).
private const val RaftMarkdownOrderedMarkerGapEm = 0.25f

internal fun raftMarkdownOrderedListStart(node: ASTNode, content: String): Int =
    node.children
        .firstOrNull { it.type == MarkdownElementTypes.LIST_ITEM }
        ?.findChildOfType(MarkdownTokenTypes.LIST_NUMBER)
        ?.getTextInNode(content)
        ?.toString()
        ?.trim()
        ?.takeWhile(Char::isDigit)
        ?.toIntOrNull()
        ?: 1

internal fun raftMarkdownOrderedListMarker(start: Int, index: Int): String = "${start + index}."

@Composable
private fun RaftMarkdownHorizontalRule() {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = RaftMarkdownDividerVerticalPadding)
    ) {
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(RaftMarkdownDividerThickness)
                .background(RaftMarkdownDividerColor)
        )
    }
}

// raft-ui markdown link: `text-foreground-link underline decoration-2 underline-offset-2
// decoration-foreground-link/40`. Upstream SpanStyle has no underline colour, thickness or offset,
// so the underline is a RaftInlineUnderlineStyle annotation ([withRaftMarkdownLinkUnderlines]).
internal fun raftMarkdownLinkSpanStyle(base: TextStyle): SpanStyle =
    base.toSpanStyle().copy(
        color = RaftMarkdownLinkBlue,
        textDecoration = null,
    )

internal fun raftMarkdownLinkUnderlineStyle(): RaftInlineUnderlineStyle =
    RaftInlineUnderlineStyle(
        color = RaftMarkdownLinkBlue.copy(alpha = 0.4f),
        thickness = RAFT_RICHTEXT_LINK_UNDERLINE_THICKNESS_SP.sp,
        offset = RAFT_RICHTEXT_LINK_UNDERLINE_OFFSET_SP.sp,
    )

/**
 * Underlines every web link (a [LinkAnnotation.Url] that is not itself a chip) with
 * [raftMarkdownLinkUnderlineStyle]. A permalink chip (a link wholly inside a chip box) keeps no
 * underline; a link around inline code keeps its underline. Tags are [LinkAnnotation.Clickable]
 * and are left alone.
 */
/**
 * raft-ui markdown link hover ink: `color-mix(in oklab, foreground-link 80%, foreground)`. Its
 * underline takes the same colour (`hover:decoration-current`).
 */
internal fun raftMarkdownLinkHoverInk(): Color = lerp(RaftMarkdownLinkBlue, RaftColor.TextBlack, 0.2f)

/** [hovered] (an underlined link's range) in [ink]; the text as is when null. */
internal fun AnnotatedString.withRaftMarkdownLinkHover(hovered: IntRange?, ink: Color): AnnotatedString {
    if (hovered == null || hovered.isEmpty() || hovered.last >= length) return this
    return AnnotatedString.Builder(this)
        .apply { addStyle(SpanStyle(color = ink), hovered.first, hovered.last + 1) }
        .toAnnotatedString()
}

/**
 * The underlined web link (a [withRaftMarkdownLinkUnderlines] range) whose words are under
 * [position] (local px of the text), or null. Only the glyphs count, not the rest of their line.
 */
internal fun raftMarkdownUnderlinedLinkAt(
    layout: TextLayoutResult,
    decorations: RaftInlineDecorations,
    position: Offset,
): IntRange? {
    val textLength = layout.layoutInput.text.length
    if (textLength == 0) return null
    val caret = layout.getOffsetForPosition(position)
    // The caret is the nearest gap: the character under the pointer is the one after or before it.
    for (offset in intArrayOf(caret, caret - 1)) {
        if (offset !in 0 until textLength) continue
        val link = decorations.underlines.firstOrNull { offset >= it.start && offset < it.end } ?: continue
        if (layout.getBoundingBox(offset).contains(position)) return link.start until link.end
    }
    return null
}

internal fun AnnotatedString.withRaftMarkdownLinkUnderlines(): AnnotatedString {
    // An Artifact link the author gave words to is still their link, underlined as written (#proj-workspace:#289).
    val links =
        getLinkAnnotations(0, length).filter {
            (it.item is LinkAnnotation.Url || (it.item as? LinkAnnotation.Clickable)?.tag == RaftArtifactLabelledLinkTag) && it.end > it.start
        }
    if (links.isEmpty()) return this
    // A chip's extent includes its padding (gap placeholders / spacers glued by word joiners), so a
    // link spanning the chip's padding as well as its label is still the chip, never underlined.
    val chips = raftInlineChipExtents()
    val underlined = links.filter { link -> chips.none { chip -> chip.first <= link.start && link.end <= chip.last + 1 } }
    if (underlined.isEmpty()) return this
    val encoded = raftMarkdownLinkUnderlineStyle().encode()
    return AnnotatedString.Builder(this)
        .apply {
            underlined.forEach { link ->
                addStringAnnotation(RAFT_INLINE_UNDERLINE_ANNOTATION_TAG, encoded, link.start, link.end)
            }
        }
        .toAnnotatedString()
}

// A getter, not a val: text/line colours follow RaftAppThemeState.
internal val RaftMarkdownColorsDefault: DefaultMarkdownColors
    get() = DefaultMarkdownColors(
        text = RaftColor.TextBlack,
        codeText = RaftMarkdownCodeBlockForeground,
        inlineCodeText = RaftColor.TextBlack,
        linkText = RaftMarkdownLinkBlue,
        codeBackground = RaftMarkdownCodeBlockBackground,
        // RaftInlineBoxStyle is the single inline-code chrome painter.
        inlineCodeBackground = Color.Unspecified,
        dividerColor = RaftColor.BorderBlack,
        tableText = RaftColor.TextBlack,
        // web table has no fill of its own (it shows the message surface); unused by the vendor table.
        tableBackground = Color.Transparent,
        // web th `bg-fill-muted`, every cell `border border-line-hairline`.
        tableHeaderBackground = RaftAppThemeState.colors.fillMuted,
        tableStroke = RaftColor.BorderHairline
    )

internal fun raftMarkdownTextStyleWithInlineLineHeight(
    base: TextStyle,
    minInlineLineHeight: TextUnit = RaftMarkdownMinimumInlineLineHeight
): TextStyle {
    val resolvedBase = base.withResolvedRaftFontFamily()
    val minLineHeight =
        maxOf(
            minInlineLineHeight.value,
            resolvedBase.fontSize.takeIf { it.isSpecified }?.value ?: 0f
        )
    val lineHeight = resolvedBase.lineHeight.takeIf { it.isSpecified }?.value
    return if (lineHeight != null && lineHeight >= minLineHeight) {
        resolvedBase
    } else {
        resolvedBase.copy(lineHeight = minLineHeight.sp)
    }
}

/** web MarkdownContent h1..h6: `text-[1.286em]`, 1.143em, 1.071em, 1em ×3; bold, leading-tight. */
internal val RaftMarkdownHeadingScale = listOf(1.286f, 1.143f, 1.071f, 1f, 1f, 1f)

internal fun raftMarkdownHeadingStyle(base: TextStyle, scale: Float): TextStyle {
    val baseSize = base.fontSize.takeIf { it.isSpecified }?.value ?: 14f
    val size = baseSize * scale
    return base.withRaftFontWeight(FontWeight.Bold).copy(
        fontSize = size.sp,
        // leading-tight (1.25)
        lineHeight = (size * 1.25f).sp,
    )
}

internal fun raftMarkdownTypography(
    base: TextStyle,
    minInlineLineHeight: TextUnit = RaftMarkdownMinimumInlineLineHeight
): DefaultMarkdownTypography {
    // Markdown is user content: every style derives from this base, so Han characters render in
    // Simplified Chinese forms throughout.
    val tableBase =
        raftMarkdownTextStyleWithInlineLineHeight(base, minInlineLineHeight).withRaftUserContentLocale()
    // CSS fills each line greedily; Compose's default paragraph strategy re-balances the lines
    // (a word or a code run moves down early). `LineBreak.Simple` is the greedy preset.
    val resolvedBase = tableBase.copy(lineBreak = LineBreak.Simple)
    // web pre: `font-mono [font-size:inherit]` — Space Mono at the body size.
    val codeBlock =
        resolvedBase.copy(
            fontFamily = raftMonoFamilyForWeight(FontWeight.Normal),
            fontWeight = FontWeight.Normal,
        )
    // The code span carries no size of its own: withRaftMarkdownSpanFonts sets it to 0.875em of
    // the paragraph (body or heading), and an sp size here would compound with that em.
    val inlineCode = raftMarkdownInlineCodeTextStyle(resolvedBase).copy(fontSize = TextUnit.Unspecified)
    return DefaultMarkdownTypography(
        h1 = raftMarkdownHeadingStyle(resolvedBase, RaftMarkdownHeadingScale[0]),
        h2 = raftMarkdownHeadingStyle(resolvedBase, RaftMarkdownHeadingScale[1]),
        h3 = raftMarkdownHeadingStyle(resolvedBase, RaftMarkdownHeadingScale[2]),
        h4 = raftMarkdownHeadingStyle(resolvedBase, RaftMarkdownHeadingScale[3]),
        h5 = raftMarkdownHeadingStyle(resolvedBase, RaftMarkdownHeadingScale[4]),
        h6 = raftMarkdownHeadingStyle(resolvedBase, RaftMarkdownHeadingScale[5])
            .copy(color = RaftAppThemeState.colors.foregroundMuted),
        text = resolvedBase,
        code = codeBlock,
        inlineCode = inlineCode,
        // web blockquote `text-foreground-muted`.
        quote = resolvedBase.copy(color = RaftColor.TextMuted),
        paragraph = resolvedBase,
        ordered = resolvedBase,
        bullet = resolvedBase,
        list = resolvedBase,
        link = resolvedBase.copy(color = RaftMarkdownLinkBlue),
        textLink = TextLinkStyles(style = raftMarkdownLinkSpanStyle(resolvedBase)),
        table = tableBase
    )
}

internal fun raftMarkdownInlineTagWidthSp(
    label: String,
    kind: ThreadMarkdownTagKind,
    highlighted: Boolean = false
) =
    if ((kind == ThreadMarkdownTagKind.UserMention || kind == ThreadMarkdownTagKind.ExternalMention) && !highlighted) {
        raftMarkdownPlainMentionWidthSp(label)
    } else {
        raftMarkdownInlineChipWidthSp(label, kind)
    }

private fun raftMarkdownPlainMentionWidthSp(label: String) =
    (label.sumOf { it.raftPlainMentionWidthSp().toDouble() }.toFloat() + label.raftPlainMentionWidthSafetySp())
        .coerceAtLeast(28f)
        .sp

internal fun raftMarkdownInlineChipWidthSp(
    label: String,
    kind: ThreadMarkdownTagKind? = null
) =
    (label.sumOf { it.raftInlineChipWidthSp().toDouble() }.toFloat() +
        label.raftInlineChipWidthSafetySp(kind) +
        RaftRichTextChromeKind.Channel.styleToken.horizontalChromeSp.orZero())
        .coerceAtLeast(40f)
        .sp

// Web's canonical InlineCode uses Space Mono while inheriting the surrounding
// font size. Keep that override scoped to the semantic code range so adjacent
// message prose remains on the resolved Slock UI family (task #816).
internal fun raftMarkdownInlineCodeTextStyle(base: TextStyle): TextStyle =
    RaftRichTextChromeKind.InlineCode.styleToken.applyToTextStyle(base)

private fun String.raftInlineTextWidthUnits(): Int =
    fold(0) { total, char ->
        total + if (char.code > 0x7F) 2 else 1
    }

private fun String.raftInlineChipWidthSafetySp(kind: ThreadMarkdownTagKind?): Float =
    when {
        kind == ThreadMarkdownTagKind.Channel ||
            kind == ThreadMarkdownTagKind.ChannelThread ||
            kind == ThreadMarkdownTagKind.DirectMessageThread ||
            kind == ThreadMarkdownTagKind.DirectMessage ||
            kind == ThreadMarkdownTagKind.Lounge ||
            kind == ThreadMarkdownTagKind.LoungeThread ||
            kind == ThreadMarkdownTagKind.Message -> 16f
        startsWith("#") && drop(1).any { !it.isDigit() } -> 16f
        else -> 0f
    }

private fun Char.raftInlineChipWidthSp(): Float =
    when {
        code > 0x7F -> 15f
        isDigit() -> 7.2f
        isUpperCase() ->
            when (this) {
                'M', 'W' -> 10.8f
                'I' -> 5.2f
                else -> 8.8f
            }
        isLowerCase() ->
            when (this) {
                'f', 'i', 'j', 'l', 'r', 't' -> 5.2f
                'm', 'w' -> 10.8f
                else -> 8.2f
            }
        this == '@' -> 13.2f
        this == '#' -> 8.2f
        this == ':' -> 4.8f
        this in "_-" -> 6f
        this == '.' -> 4.2f
        else -> 7f
    }

private fun String.raftPlainMentionWidthSafetySp(): Float =
    when {
        raftInlineTextWidthUnits() <= 10 -> 12f
        length <= 14 -> 18f
        else -> 24f
    }

private fun Char.raftPlainMentionWidthSp(): Float =
    when {
        code > 0x7F -> 14f
        isDigit() -> 7.2f
        isUpperCase() ->
            when (this) {
                'M', 'W' -> 10.4f
                'I' -> 4.8f
                else -> 8.6f
            }
        isLowerCase() ->
            when (this) {
                'f', 'i', 'j', 'l', 'r', 't' -> 4.8f
                'm', 'w' -> 10.4f
                else -> 7.4f
            }
        this == '@' -> 13.2f
        this in "_-" -> 5.8f
        this == '.' -> 3.8f
        else -> 6.6f
    }

internal fun raftMarkdownTagColor(kind: ThreadMarkdownTagKind, highlighted: Boolean = false): Color =
    raftRichTextChromeKind(kind, highlighted = highlighted)
        .styleToken
        .chipFill
        .toRaftMarkdownColorOrUnspecified()

/**
 * Chip text size at the default 16sp message body (raft-ui inline chip: 0.875em). Chips render at
 * [RAFT_RICHTEXT_INLINE_CHIP_FONT_SIZE_EM] of the message body size, so this is only the default.
 */
internal val RaftMarkdownTagFontSize = (16f * RAFT_RICHTEXT_INLINE_CHIP_FONT_SIZE_EM).sp

internal fun threadMarkdownTagActivationKey(tag: ThreadMarkdownTag): String =
    buildString {
        append(tag.kind.name)
        append(':')
        append(tag.label.trim().lowercase())
        tag.channelName?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { channelName ->
            append(":channel=")
            append(channelName)
        }
        tag.threadShortId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { threadShortId ->
            append(":thread=")
            append(threadShortId)
        }
        tag.directMessagePeerName?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { peerName ->
            append(":dm=")
            append(peerName)
        }
        tag.loungeAgentName?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { agentName ->
            append(":lounge=")
            append(agentName)
        }
        tag.externalProjectionId?.trim()?.takeIf { it.isNotBlank() }?.let { projectionId ->
            append(":external=")
            append(projectionId)
        }
    }

// Reference styling mirrors raft-ui (message-reference.recipe.ts, lib/inline-chip.ts):
// - a #channel / DM ref is a solid `attention-soft` chip, a thread ref and a message ref
//   (`#channel msg=id`) an `info-soft` one: 0.875em semibold ink, 6px at each end,
//   `rounded-sticker`, no underline;
// - the reader's own @mention is the yellow sticker (MessageReferenceText variant="primary") with
//   a 1.5px `sticker-ink` inset ring in the same box; yellow means only "@you";
// - anyone else's @mention is bold ink at the sentence's size, underlined only while pressed.
// The chip box is a RaftInlineBoxStyle annotation; the 0.875em size is a span inside it
// ([raftMarkdownRichTextTagFontSizeStyle]) so the box painter measures the chip's own text.
internal fun raftMarkdownTagSpanStyle(
    kind: ThreadMarkdownTagKind,
    highlighted: Boolean = false,
    active: Boolean = false
): SpanStyle =
    raftRichTextChromeKind(kind, highlighted = highlighted, active = active)
        .styleToken
        .toTagSpanStyle()

internal fun raftMarkdownTagLinkStyles(
    kind: ThreadMarkdownTagKind,
    highlighted: Boolean = false,
    active: Boolean = false
): TextLinkStyles =
    raftMarkdownRichTextTagLinkStyles(raftRichTextChromeKind(kind, highlighted = highlighted, active = active))

internal fun raftMarkdownRichTextTagLinkStyles(
    chromeKind: RaftRichTextChromeKind?,
    busy: Boolean = false
): TextLinkStyles {
    val token = (chromeKind ?: RaftRichTextChromeKind.OrdinaryMention).styleToken
    if (busy) {
        // A busy chip ignores taps, so it has no pressed look either.
        val dimmed = token.toTagSpanStyle().let { it.copy(color = it.color.copy(alpha = it.color.alpha * RaftOpacity.Dimmed)) }
        return if (token.chipFill != null) {
            raftChipLinkStyles(dimmed)
        } else {
            TextLinkStyles(style = dimmed, focusedStyle = dimmed, hoveredStyle = dimmed, pressedStyle = dimmed)
        }
    }
    // A boxed chip (self mention, channel, thread, task) is never underlined, at rest, hovered,
    // focused or pressed. A plain @mention underlines on hover and press (MessageReferenceText
    // `hover:underline`).
    if (token.chipFill != null) return raftChipLinkStyles(token.toTagSpanStyle(), pressed = token.toPressedTagSpanStyle())
    return TextLinkStyles(
        style = token.toTagSpanStyle(),
        focusedStyle = token.toTagSpanStyle(),
        hoveredStyle = token.toPressedTagSpanStyle(),
        pressedStyle = token.toPressedTagSpanStyle()
    )
}

/** A busy chip's box at raft-ui `--opacity-dimmed`, as its text. */
internal fun RaftInlineBoxStyle.raftBusyDimmed(): RaftInlineBoxStyle =
    copy(
        backgroundColor = backgroundColor.takeIf { it.isSpecified }?.let { it.copy(alpha = it.alpha * RaftOpacity.Dimmed) }
            ?: backgroundColor,
        borderColor = borderColor.copy(alpha = borderColor.alpha * RaftOpacity.Dimmed),
    )

/** The chip's 0.875em text size, or null when the tag keeps the sentence's size. */
internal fun raftMarkdownRichTextTagFontSizeStyle(chromeKind: RaftRichTextChromeKind?): SpanStyle? =
    (chromeKind ?: RaftRichTextChromeKind.OrdinaryMention).styleToken.fontSizeEm?.let { SpanStyle(fontSize = it.em) }

private fun raftRichTextChromeKind(
    kind: ThreadMarkdownTagKind,
    highlighted: Boolean = false,
    active: Boolean = false
): RaftRichTextChromeKind =
    when {
        kind == ThreadMarkdownTagKind.ExternalMention -> RaftRichTextChromeKind.OrdinaryMention
        active &&
            (
                kind == ThreadMarkdownTagKind.ChannelThread ||
                    kind == ThreadMarkdownTagKind.DirectMessageThread ||
                    kind == ThreadMarkdownTagKind.LoungeThread
            ) ->
            RaftRichTextChromeKind.Thread
        // A pending message ref keeps its cyan chip (yellow is only "@you").
        active && kind == ThreadMarkdownTagKind.Message -> RaftRichTextChromeKind.Message
        active -> RaftRichTextChromeKind.Active
        kind == ThreadMarkdownTagKind.UserMention && highlighted -> RaftRichTextChromeKind.SelfMention
        kind == ThreadMarkdownTagKind.UserMention -> RaftRichTextChromeKind.OrdinaryMention
        kind == ThreadMarkdownTagKind.DirectMessageThread -> RaftRichTextChromeKind.Thread
        kind == ThreadMarkdownTagKind.DirectMessage -> RaftRichTextChromeKind.Channel
        // A Lounge is a place (pink, like a channel or DM); a thread in it is cyan.
        kind == ThreadMarkdownTagKind.Lounge -> RaftRichTextChromeKind.Channel
        kind == ThreadMarkdownTagKind.LoungeThread -> RaftRichTextChromeKind.Thread
        kind == ThreadMarkdownTagKind.ChannelThread -> RaftRichTextChromeKind.Thread
        kind == ThreadMarkdownTagKind.Channel -> RaftRichTextChromeKind.Channel
        kind == ThreadMarkdownTagKind.Task -> RaftRichTextChromeKind.Task
        kind == ThreadMarkdownTagKind.Message -> RaftRichTextChromeKind.Message
        else -> RaftRichTextChromeKind.OrdinaryMention
    }

private fun RaftRichTextChromeStyleToken.applyToTextStyle(base: TextStyle): TextStyle =
    base.copy(
        fontFamily = fontFamily.toRaftFontFamily(fontWeight.toRaftFontWeight()),
        fontWeight = fontWeight.toRaftFontWeight()
    )

/**
 * Text attributes of a tag. The box chrome ([toInlineBoxSpanStyle]) is not a SpanStyle attribute on
 * upstream Compose: it travels as an annotation (see [appendRaftRichTextToken]) and
 * [raftInlineDecorations] paints it.
 */
private fun RaftRichTextChromeStyleToken.toTagSpanStyle(): SpanStyle =
    raftSpanStyleForWeight(fontWeight.toRaftFontWeight()).copy(
        // Ink type on the yellow sticker stays dark in dark mode.
        color = if (inkEdge) RaftColor.StickerInk else foreground.toRaftMarkdownColor(),
        textDecoration = textDecoration.toComposeTextDecoration(),
    )

/**
 * Pressed tag: raft-ui presses a chip with `overlay-medium` (`overlay-sticker-medium` on the
 * sticker) and underlines a plain mention. Link styles cannot reach the box annotation, so a span
 * wash over the chip's text stands in for the overlay.
 */
private fun RaftRichTextChromeStyleToken.toPressedTagSpanStyle(): SpanStyle =
    toTagSpanStyle().copy(
        textDecoration = pressedTextDecoration.toComposeTextDecoration() ?: textDecoration.toComposeTextDecoration(),
        background =
            when {
                chipFill == null -> Color.Unspecified
                inkEdge -> RaftColor.StickerPressed
                else -> RaftAppThemeState.colors.fillMedium
            },
    )

internal fun raftMarkdownRichTextTagInlineBoxStyle(chromeKind: RaftRichTextChromeKind?): RaftInlineBoxStyle? =
    (chromeKind ?: RaftRichTextChromeKind.OrdinaryMention).styleToken.toInlineBoxSpanStyle()

/**
 * Compatibility lowering for the original Slock semantic chrome tokens.
 *
 * New consumers should construct [RaftInlineBoxStyle] directly. Existing
 * semantic tokens lower through this adapter while render backends migrate
 * away from understanding Slock kinds.
 */
internal fun raftMarkdownInlineBoxStyle(kind: RaftRichTextChromeKind): RaftInlineBoxStyle =
    requireNotNull(kind.styleToken.toInlineBoxSpanStyle())

internal fun raftMarkdownInlineCodeEdgeStyle(
    leading: Boolean,
    trailing: Boolean = !leading,
): RaftInlineBoxStyle =
    raftMarkdownInlineBoxStyle(RaftRichTextChromeKind.InlineCode).copy(
        paddingStart = if (leading) RaftRichTextInlineCodePaddingXDp.dp else 0.dp,
        paddingEnd = if (trailing) RaftRichTextInlineCodePaddingXDp.dp else 0.dp,
    )

private fun RaftRichTextChromeStyleToken.toInlineBoxSpanStyle(): RaftInlineBoxStyle? {
    val fill = chipFill ?: return null
    val isInlineCode = id == RaftRichTextChromeStyleTokens.InlineCode.id
    val paddingX = if (isInlineCode) RaftRichTextInlineCodePaddingXDp else RaftRichTextInlineChipPaddingXDp
    return RaftInlineBoxStyle(
        backgroundColor = fill.toRaftMarkdownColor(),
        borderColor = if (inkEdge) RaftColor.StickerInk else Color.Transparent,
        borderWidth = if (inkEdge) RaftRichTextInlineChipInkEdgeDp.dp else 0.dp,
        paddingStart = paddingX.dp,
        paddingEnd = paddingX.dp,
        paddingTop = (if (isInlineCode) RaftRichTextInlineCodePaddingTopDp else RaftRichTextInlineChipVerticalPaddingDp).dp,
        paddingBottom = (if (isInlineCode) RaftRichTextInlineCodePaddingBottomDp else RaftRichTextInlineChipVerticalPaddingDp).dp,
        // Mobile keeps a 2dp outer gap so a chip glued to CJK text or punctuation, or to another
        // chip, never touches it (the web chip has none; see RaftMarkdownTaskChipMargin).
        marginStart = if (isInlineCode) 0.dp else RaftRichTextInlineChipMarginDp.dp,
        marginEnd = if (isInlineCode) 0.dp else RaftRichTextInlineChipMarginDp.dp,
        cornerRadius = RaftAppRadius.Sticker
    )
}

// raft-ui inline chip: `px-1.5`, and `inset-ring-[1.5px]` on the sticker.
private const val RaftRichTextInlineChipPaddingXDp = 6f
// A labeled sticker under 24dp: the 1dp ink edge (Kirby 9c4dcedf, ahead of raft-ui).
private const val RaftRichTextInlineChipInkEdgeDp = 1f
internal const val RaftRichTextInlineChipMarginDp = 2f
// raft-ui inline chip: the body line less 2px (22 on the phone's 16/24 body) with no padding of
// its own. The painter boxes the chip's 0.875em text at 1.18em (see drawRaftInlineBoxSegment), so
// (22 - 1.18 * 14) / 2 is left above and below.
internal const val RaftRichTextInlineChipVerticalPaddingDp = 2.75f
// raft-ui InlineCode appearance="message": `px-1`, and a fill one pixel past Space Mono's content
// area (1.12em ascent, 0.36em descent), nudged 0.0275em down. The painter estimates the sans
// 0.92em / 0.26em box, so the extra Space Mono extent is added here.
private const val RaftRichTextInlineCodePaddingXDp = 4f
private const val RaftRichTextInlineCodePaddingTopDp = 3.25f
private const val RaftRichTextInlineCodePaddingBottomDp = 2.75f

/**
 * Top-level Markdown nodes do not reserve space for inline-box paint outside
 * the text line. A following heading must clear the box's bottom padding plus
 * border; this keeps the document opt-in tied to the actual chrome geometry.
 */
internal fun raftMarkdownSectionHeadingGapClearsInlineCodeChrome(gap: Dp): Boolean =
    raftMarkdownInlineBoxStyle(RaftRichTextChromeKind.InlineCode).let { style ->
        gap.value >= style.paddingBottom.value + style.borderWidth.value
    }

private fun RaftRichTextColorToken?.toRaftMarkdownColor(): Color =
    requireNotNull(this) { "Slock richtext color token is required for this chrome path" }
        .toRaftMarkdownColorOrUnspecified()

private fun RaftRichTextColorToken?.toRaftMarkdownColorOrUnspecified(): Color =
    when (this) {
        RaftRichTextColorToken.TextBlack -> RaftColor.TextBlack
        RaftRichTextColorToken.FillMuted -> RaftColor.FillMuted
        RaftRichTextColorToken.BrandYellow -> RaftColor.BrandYellow
        RaftRichTextColorToken.AttentionSoft -> RaftColor.AttentionSoft
        RaftRichTextColorToken.InfoSoft -> RaftColor.InfoSoft
        RaftRichTextColorToken.InactiveSoft -> RaftColor.InactiveSoft
        RaftRichTextColorToken.SoftSignal -> RaftColor.SoftSignal
        null -> Color.Unspecified
    }

private fun RaftRichTextFontFamilyToken.toRaftFontFamily(weight: FontWeight): FontFamily =
    when (this) {
        RaftRichTextFontFamilyToken.RaftMono -> raftMonoFamilyForWeight(weight)
        RaftRichTextFontFamilyToken.RaftUi -> raftFontFamilyForWeight(weight)
    }

private fun RaftRichTextFontWeightToken.toRaftFontWeight(): FontWeight =
    when (this) {
        RaftRichTextFontWeightToken.Normal -> FontWeight.Normal
        RaftRichTextFontWeightToken.SemiBold -> FontWeight.SemiBold
        RaftRichTextFontWeightToken.Bold -> FontWeight.Bold
    }

private fun RaftRichTextTextDecorationToken?.toComposeTextDecoration(): TextDecoration? =
    when (this) {
        RaftRichTextTextDecorationToken.Underline -> TextDecoration.Underline
        null -> null
    }

private fun Float?.orZero(): Float = this ?: 0f
