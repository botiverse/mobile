package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import build.raft.app.markdown.RAFT_RICHTEXT_INLINE_CHIP_FONT_SIZE_EM
import build.raft.app.markdown.RaftRichTextChromeKind
import build.raft.app.markdown.raftInlineDecorations
import build.raft.app.markdown.raftInlineGapInlineContent
import build.raft.app.markdown.raftMarkdownInlineBoxStyle
import build.raft.app.markdown.raftMarkdownInlineContentIds
import build.raft.app.markdown.raftTextWithoutInlineGaps
import build.raft.app.markdown.withRaftInlineBox
import build.raft.app.markdown.withRaftInlineChipGaps
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.actionCardIconName
import build.raft.app.data.ActionCardMsgPart
import build.raft.app.data.ActionCardMsgSegment
import build.raft.app.data.ActionCardSpecAction
import build.raft.app.data.ActionCardSpecButton
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecEmphasis
import build.raft.app.data.ActionCardSpecEntityKind
import build.raft.app.data.ActionCardSpecEntityRef
import build.raft.app.data.ActionCardSpecFieldValue
import build.raft.app.data.ActionCardSpecIcon
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecNoticeTone
import build.raft.app.data.ActionCardSpecTextTone
import build.raft.app.data.AppLocale
import build.raft.app.data.actionCardDisplayLocale
import build.raft.app.data.currentSystemLanguageTag
import build.raft.app.data.CardDuration
import build.raft.app.data.CardElement
import build.raft.app.data.CardRelativeTime
import build.raft.app.data.CardStack
import build.raft.app.data.CardStackDirection
import build.raft.app.data.CardStackRole
import build.raft.app.data.RAFT_APP_LINK_CARD_MAX_DEPTH
import build.raft.app.data.RaftAppLinkCardElement
import build.raft.app.data.RaftAppLinkTextTone
import build.raft.app.data.appLinkDomain
import build.raft.app.data.actionCardScopeGroupLabel
import build.raft.app.data.cardCodePoints
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.renderActionCardMsg
import build.raft.app.data.renderActionCardMsgParts
import build.raft.app.data.repeatWhileProcessForeground
import build.raft.app.markdown.raftAppLinkKeepEnd
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftMessageActionCardActions
import build.raft.designsystem.components.RaftMessageActionCardHint
import build.raft.designsystem.components.RaftMessageActionCardNotice
import build.raft.designsystem.components.RaftMessageActionCardProperties
import build.raft.designsystem.components.RaftMessageActionCardProperty
import build.raft.designsystem.components.RaftMessageActionCardScope
import build.raft.designsystem.components.RaftMessageActionCardScopeList
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/**
 * What a card tree needs from the place that draws it. Link cards ([RaftAppLinkCardBody]) use
 * the defaults; action cards ([RaftActionCardView]) pass the viewer's locale, the store's names
 * and the frame's button state.
 *
 * - [displayLocale]: the contract locale key a [ActionCardSpecMsg] is read in (`en`, `zh-cn`,
 *   `ja`), see [rememberActionCardDisplayLocale].
 * - [entityName]: the name the app's store has for an entity (member, agent, channel or computer),
 *   or null when this viewer can't see it, which shows the card's `fallback`. Never a UUID.
 * - [onAction]: a Button was tapped; its element id.
 * - [buttonState]: whether the frame shows, enables or busies a button (a frozen card's, a
 *   view-only viewer's, the one running).
 */
@Stable
internal class RaftCardTreeContext(
    val displayLocale: String = "en",
    val entityName: (ActionCardSpecEntityRef) -> String? = { null },
    val onAction: (elementId: String) -> Unit = {},
    val columnGap: Dp = 6.dp,
    val buttonState: (elementId: String, button: ActionCardSpecButton) -> RaftCardButtonState = { _, _ -> RaftCardButtonState.Enabled },
    /** Property labels take only their width (raft-ui `fitLabels`): a question card answered on the card. */
    val fitLabels: Boolean = false,
    /**
     * Optional note above an actions row (schemaVersion 16 `forms[].buttonsNote`, shown only while
     * the button it belongs to is visible in the row).
     */
    val actionsRowNote: ((elementId: String, button: ActionCardSpecButton) -> String?)? = null,
    /**
     * Optional custom renderer for a visible Button in the tree (schemaVersion 16 `forms[].buttons`
     * replacing an `open_form` button). Returns `true` when it rendered the slot.
     */
    val renderCustomButton: (@Composable (elementId: String, button: ActionCardSpecButton, state: RaftCardButtonState) -> Boolean)? = null,
)

/** How the frame lets a card Button show. */
internal enum class RaftCardButtonState { Enabled, Disabled, Busy, Hidden }

/**
 * A json-render card tree from [root], one renderer for both catalogs (link cards:
 * `appPreviewCardSchema` v1, [RaftAppLinkCardElement]; action cards: `action-card.v1`, the
 * [ActionCardSpecTree][build.raft.app.data.ActionCardSpecTree] elements and the shared
 * [CardStack] / [CardRelativeTime] / [CardDuration]). The tree arrives validated (the parse
 * layer refuses anything else), so a missing id, a node past depth 4 or an element this client
 * doesn't know draws nothing.
 *
 * - Link card v1: a Stack is a column [RaftCardTreeContext.columnGap] apart; a Text is callout in
 *   `foreground` or, muted, `foreground-muted`; a Badge a neutral soft badge (DS PreviewCard).
 * - `action-card.v1` (web `LinkCardElements`, raft-ui MessageActionCard parts): a column Stack
 *   lays consecutive Fields out as one [RaftMessageActionCardProperties] and consecutive
 *   Buttons as one [RaftMessageActionCardActions]; a row Stack of Buttons is the actions row,
 *   any other row keeps its children on one line (texts truncate) or wraps when asked. A Stack
 *   with `role` (schemaVersion 6) is that part of the card: a `reason` column of one or two
 *   Texts is the quoted hint ([RaftMessageActionCardHint]), an `actions` row of Buttons the
 *   actions row; another shape under a role is the plain Stack. Text is
 *   callout (mono: `text-mono-meta`) in its tone, cut at `clamp` lines; a Badge is neutral and
 *   soft whatever its tone (DS PreviewCard); RelativeTime and Duration are `text-mono-meta`
 *   muted; an EntityRef is its name; ScopeList and Notice are the card's scope list and notice.
 *   See [RaftCardButton] for Buttons.
 */
@Composable
internal fun RaftCardTree(root: String, elements: Map<String, CardElement>, context: RaftCardTreeContext) {
    RaftCardNode(elements, root, depth = 0, inRow = false, context)
}

internal const val RAFT_CARD_BADGE_TAG = "card-badge"

/** Minimum width a card state badge keeps (`8rem` = `128.dp`) before yielding further to sibling text (slock #17646). */
internal val RaftCardBadgeMinWidth = 128.dp

/** Shrink priority of one item in a single-line card row ([RaftCardSingleLineRow]). */
internal enum class RaftCardRowShrinkRole { Fixed, Badge, Text }

/**
 * Allocates single-line widths across items without premature equal-splitting:
 * - If every item fits at its natural width, all items keep their natural width.
 * - Otherwise `Badge` items shrink first down to `min(natural, badgeMinPx)` (`8rem`), then
 *   `Text` items shrink proportionally, then `Badge` items shrink below `badgeMinPx`, and finally
 *   `Fixed` items cap only if unavoidable so nothing overflows [maxWidth].
 */
internal fun allocateCardSingleLineWidths(
    naturalWidths: List<Int>,
    roles: List<RaftCardRowShrinkRole>,
    maxWidth: Int,
    gapPx: Int,
    badgeMinPx: Int,
): List<Int> {
    val n = naturalWidths.size
    if (n == 0) return emptyList()
    val budget = (maxWidth - gapPx * (n - 1)).coerceAtLeast(0)
    val widths = IntArray(n) { naturalWidths[it].coerceAtLeast(0) }
    var overflow = widths.sum() - budget
    if (overflow <= 0) return widths.toList()

    fun shrinkIndices(indices: List<Int>, floorOf: (Int) -> Int) {
        if (overflow <= 0 || indices.isEmpty()) return
        val slack = IntArray(indices.size) { idx ->
            val i = indices[idx]
            (widths[i] - floorOf(i)).coerceAtLeast(0)
        }
        val totalSlack = slack.sum()
        if (totalSlack <= 0) return
        if (totalSlack <= overflow) {
            for (idx in indices.indices) {
                widths[indices[idx]] -= slack[idx]
            }
            overflow -= totalSlack
            return
        }
        var remaining = overflow
        for (idx in indices.indices) {
            val s = slack[idx]
            if (s <= 0) continue
            val cut = ((s.toLong() * overflow.toLong()) / totalSlack.toLong()).toInt().coerceIn(0, minOf(s, remaining))
            widths[indices[idx]] -= cut
            remaining -= cut
        }
        // Distribute integer-rounding remainder across items that still have slack.
        var cursor = 0
        while (remaining > 0 && cursor < indices.size) {
            val i = indices[cursor]
            if (widths[i] > floorOf(i)) {
                widths[i] -= 1
                remaining -= 1
            }
            cursor += 1
        }
        overflow = remaining
    }

    val badges = indicesWhere(roles) { it == RaftCardRowShrinkRole.Badge }
    val texts = indicesWhere(roles) { it == RaftCardRowShrinkRole.Text }
    val fixed = indicesWhere(roles) { it == RaftCardRowShrinkRole.Fixed }

    shrinkIndices(badges) { i -> minOf(widths[i], badgeMinPx) }
    shrinkIndices(texts) { 0 }
    shrinkIndices(badges) { 0 }
    shrinkIndices(fixed) { 0 }
    return widths.toList()
}

private inline fun indicesWhere(
    roles: List<RaftCardRowShrinkRole>,
    predicate: (RaftCardRowShrinkRole) -> Boolean,
): List<Int> = buildList { roles.forEachIndexed { index, role -> if (predicate(role)) add(index) } }

/**
 * Single-line card row that measures natural intrinsic widths first and shrinks overflowing
 * badges/texts without equal-split premature truncation or crushing short siblings (slock #17646).
 */
@Composable
internal fun RaftCardSingleLineRow(
    spacing: Dp,
    shrinkRoles: List<RaftCardRowShrinkRole>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(modifier = modifier, content = content) { measurables, constraints ->
        if (measurables.isEmpty()) {
            return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        }
        val gapPx = spacing.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables =
            if (!constraints.hasBoundedWidth) {
                measurables.map { it.measure(loose) }
            } else {
                val naturalWidths = measurables.map { it.maxIntrinsicWidth(constraints.maxHeight) }
                val roles =
                    List(measurables.size) { index ->
                        shrinkRoles.getOrElse(index) { RaftCardRowShrinkRole.Text }
                    }
                val allocated =
                    allocateCardSingleLineWidths(
                        naturalWidths = naturalWidths,
                        roles = roles,
                        maxWidth = constraints.maxWidth,
                        gapPx = gapPx,
                        badgeMinPx = RaftCardBadgeMinWidth.roundToPx(),
                    )
                measurables.mapIndexed { index, measurable ->
                    measurable.measure(loose.copy(maxWidth = allocated[index].coerceAtLeast(0)))
                }
            }
        val totalWidth =
            (placeables.sumOf { it.width } + gapPx * (placeables.size - 1))
                .coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = (placeables.maxOfOrNull { it.height } ?: 0).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(totalWidth, height) {
            var x = 0
            placeables.forEach { placeable ->
                placeable.placeRelative(x, (height - placeable.height) / 2)
                x += placeable.width + gapPx
            }
        }
    }
}

@Composable
private fun RaftCardBadge(text: String, modifier: Modifier = Modifier) {
    // Web CardBadge (slock #17646): one truncating line with the full text in a tooltip so a
    // long state badge never clips siblings or hides its full wording.
    RaftTooltip(text = text, modifier = modifier) {
        RaftBadge(
            text = text,
            appearance = RaftBadgeAppearance.Soft,
            modifier = Modifier.testTag(RAFT_CARD_BADGE_TAG),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RaftCardNode(
    elements: Map<String, CardElement>,
    id: String,
    depth: Int,
    inRow: Boolean,
    context: RaftCardTreeContext,
) {
    if (depth > RAFT_APP_LINK_CARD_MAX_DEPTH) return
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    when (val node = elements[id]) {
        // Link card v1.
        is RaftAppLinkCardElement.Stack ->
            Column(verticalArrangement = Arrangement.spacedBy(context.columnGap)) {
                node.children.forEach { RaftCardNode(elements, it, depth + 1, inRow = false, context) }
            }
        is RaftAppLinkCardElement.Text ->
            RaftText(
                text = node.text,
                style = typography.callout,
                color = if (node.tone == RaftAppLinkTextTone.Muted) colors.foregroundMuted else colors.foreground,
                maxLines = if (inRow) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
        is RaftAppLinkCardElement.Badge -> RaftCardBadge(text = node.text)
        // Shared with link card v2, then action-card.v1.
        is CardStack ->
            when (val layout = actionCardStackLayout(node, elements)) {
                is RaftCardStackLayout.Reason -> RaftCardReason(layout.texts, context)
                RaftCardStackLayout.Actions -> RaftCardButtons(elements, node.childIds, context)
                RaftCardStackLayout.Column -> RaftCardColumn(elements, node.childIds, depth, context)
                RaftCardStackLayout.WrapRow ->
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        node.childIds.forEach { RaftCardNode(elements, it, depth + 1, inRow = true, context) }
                    }
                RaftCardStackLayout.Row -> {
                    val visibleIds = node.childIds.filter { cardRowChildDraws(elements[it], it, context) }
                    val roles = visibleIds.map { cardRowShrinkRole(elements[it]) }
                    RaftCardSingleLineRow(spacing = 6.dp, shrinkRoles = roles) {
                        visibleIds.forEach { childId ->
                            RaftCardNode(elements, childId, depth + 1, inRow = true, context)
                        }
                    }
                }
            }
        is CardRelativeTime ->
            RaftText(
                text = raftRelativeTimestampLabel(node.at, clampFutureSkewMinutes = RAFT_CARD_FUTURE_SKEW_CLAMP_MINUTES),
                style = typography.monoMeta,
                color = colors.foregroundMuted,
                maxLines = 1,
            )
        is CardDuration -> RaftCardDuration(node)
        is ActionCardSpecDisplayElement.Text -> {
            val color =
                when (node.tone) {
                    ActionCardSpecTextTone.Default -> colors.foreground
                    ActionCardSpecTextTone.Muted -> colors.foregroundMuted
                    // As raft-ui's own warning lines (web LinkCardElements): warning-strong.
                    ActionCardSpecTextTone.Warning -> colors.warningStrong
                }
            RaftCardRichText(
                text = actionCardContentRichText(node.text, context),
                style = if (node.mono) typography.monoMeta else typography.callout,
                color = color,
                maxLines = if (inRow) 1 else node.clamp ?: Int.MAX_VALUE,
            )
        }
        is ActionCardSpecDisplayElement.Badge ->
            RaftCardBadge(text = actionCardContentText(node.text, context).text)
        is ActionCardSpecDisplayElement.EntityRef ->
            RaftCardRichText(
                text = buildAnnotatedString { appendActionCardEntityRich(node.ref, context) },
                style = typography.callout,
                color = colors.foreground,
                maxLines = if (inRow) 1 else Int.MAX_VALUE,
            )
        is ActionCardSpecDisplayElement.Field -> RaftCardFields(listOf(node), context)
        is ActionCardSpecDisplayElement.ScopeList -> RaftCardScopeList(node)
        is ActionCardSpecDisplayElement.Notice -> RaftCardNotice(node, context)
        // Web ActionCardSpecRenderer (slock #17646): inside a mixed row, render the Button inline
        // rather than wrapping in full-width RaftMessageActionCardActions, so short badges and
        // buttons share one line and wrap only when they exceed the card's width.
        is ActionCardSpecButton ->
            if (inRow) {
                if (node.action !is ActionCardSpecAction.Unsupported) {
                    val state = context.buttonState(id, node)
                    if (state != RaftCardButtonState.Hidden) {
                        if (context.renderCustomButton?.invoke(id, node, state) != true) {
                            RaftCardButton(id, node, state, context)
                        }
                    }
                }
            } else {
                RaftCardButtons(elements, listOf(id), context)
            }
        // A missing id, or an element of a later catalog (the parse layer never lets one through).
        else -> Unit
    }
}

private fun cardRowChildDraws(node: CardElement?, id: String, context: RaftCardTreeContext): Boolean =
    when (node) {
        null -> false
        is ActionCardSpecButton ->
            node.action !is ActionCardSpecAction.Unsupported && context.buttonState(id, node) != RaftCardButtonState.Hidden
        else -> true
    }

private fun cardRowShrinkRole(node: CardElement?): RaftCardRowShrinkRole =
    when (node) {
        is RaftAppLinkCardElement.Badge,
        is ActionCardSpecDisplayElement.Badge -> RaftCardRowShrinkRole.Badge
        is RaftAppLinkCardElement.Text,
        is ActionCardSpecDisplayElement.Text,
        is ActionCardSpecDisplayElement.EntityRef -> RaftCardRowShrinkRole.Text
        else -> RaftCardRowShrinkRole.Fixed
    }

/** How [RaftCardNode] draws a [CardStack] ([actionCardStackLayout]). */
internal sealed interface RaftCardStackLayout {
    /** A `reason` Stack: the quoted hint. */
    data class Reason(val texts: RaftCardReasonTexts) : RaftCardStackLayout

    /** The card's actions row (raft-ui MessageActionCardActions: bottom right). */
    data object Actions : RaftCardStackLayout

    /** A column: runs of Fields and Buttons grouped ([RaftCardColumn]). */
    data object Column : RaftCardStackLayout

    data object WrapRow : RaftCardStackLayout

    data object Row : RaftCardStackLayout
}

/**
 * How [stack] is drawn. A `role` (schemaVersion 6; the parse keeps it only on its own
 * direction) comes first: a `reason` of one or two Texts is the hint, an `actions` row of
 * Buttons the actions row; any other shape under a role is the plain Stack. Only an explicit
 * role makes a hint: a Stack without one is never taken for a reason by its shape (unlike the
 * web's reading of cards stored before schemaVersion 6). A row of only Buttons was the actions
 * row before roles and still is.
 */
internal fun actionCardStackLayout(stack: CardStack, elements: Map<String, CardElement>): RaftCardStackLayout {
    val allButtons = stack.childIds.all { elements[it] is ActionCardSpecButton }
    // Web ActionCardSpecRenderer (slock #17646): a row holding a Button wraps whatever `wrap` says
    // so the button stays whole on its own line rather than squeezing a state badge beside it.
    val holdsButton = stack.childIds.any { elements[it] is ActionCardSpecButton }
    return when {
        stack.role == CardStackRole.Reason -> actionCardReasonTexts(elements, stack.childIds)?.let { RaftCardStackLayout.Reason(it) }
        stack.role == CardStackRole.Actions && allButtons -> RaftCardStackLayout.Actions
        else -> null
    } ?: when {
        stack.direction == CardStackDirection.Column -> RaftCardStackLayout.Column
        allButtons -> RaftCardStackLayout.Actions
        stack.wrap || holdsButton -> RaftCardStackLayout.WrapRow
        else -> RaftCardStackLayout.Row
    }
}

/** A `reason` Stack's texts: its note, under an optional label. */
internal data class RaftCardReasonTexts(
    val label: ActionCardSpecDisplayElement.Text?,
    val note: ActionCardSpecDisplayElement.Text,
)

/**
 * The texts of a `reason` Stack ([children]): one Text (the note) or two (a label, then the note),
 * as web `reasonHint`. Null for any other shape, which is drawn as the plain column it is.
 */
internal fun actionCardReasonTexts(elements: Map<String, CardElement>, children: List<String>): RaftCardReasonTexts? {
    val texts = children.map { elements[it] as? ActionCardSpecDisplayElement.Text ?: return null }
    return when (texts.size) {
        1 -> RaftCardReasonTexts(label = null, note = texts[0])
        2 -> RaftCardReasonTexts(label = texts[0], note = texts[1])
        else -> null
    }
}

/**
 * A `reason` Stack (web `reasonHint`): the agent's words as the DS quote, raft-ui
 * MessageActionCardHint ([RaftMessageActionCardHint]), its label (plain) above. The note keeps
 * its `clamp`; the tones are the hint's own.
 */
@Composable
private fun RaftCardReason(texts: RaftCardReasonTexts, context: RaftCardTreeContext) {
    RaftMessageActionCardHint(
        text = actionCardContentText(texts.note.text, context),
        label = texts.label?.let { actionCardContentText(it.text, context).text },
        maxLines = texts.note.clamp ?: Int.MAX_VALUE,
    )
}

/** A column Stack: runs of Fields are one property list, runs of Buttons one actions row. */
@Composable
private fun RaftCardColumn(
    elements: Map<String, CardElement>,
    children: List<String>,
    depth: Int,
    context: RaftCardTreeContext,
) {
    if (depth + 1 > RAFT_APP_LINK_CARD_MAX_DEPTH) return
    val runs = remember(children, elements) { actionCardColumnRuns(elements, children) }
    Column(verticalArrangement = Arrangement.spacedBy(context.columnGap)) {
        runs.forEach { run ->
            when (run) {
                is RaftCardColumnRun.Fields ->
                    RaftCardFields(run.ids.mapNotNull { elements[it] as? ActionCardSpecDisplayElement.Field }, context)
                is RaftCardColumnRun.Buttons -> RaftCardButtons(elements, run.ids, context)
                is RaftCardColumnRun.One -> RaftCardNode(elements, run.id, depth + 1, inRow = false, context)
            }
        }
    }
}

internal sealed interface RaftCardColumnRun {
    data class Fields(val ids: List<String>) : RaftCardColumnRun

    data class Buttons(val ids: List<String>) : RaftCardColumnRun

    data class One(val id: String) : RaftCardColumnRun
}

/** A column's children, consecutive Fields and consecutive Buttons each grouped. */
internal fun actionCardColumnRuns(elements: Map<String, CardElement>, children: List<String>): List<RaftCardColumnRun> {
    val runs = mutableListOf<RaftCardColumnRun>()
    children.forEach { id ->
        val last = runs.lastOrNull()
        when (elements[id]) {
            is ActionCardSpecDisplayElement.Field ->
                if (last is RaftCardColumnRun.Fields) runs[runs.lastIndex] = last.copy(ids = last.ids + id) else runs += RaftCardColumnRun.Fields(listOf(id))
            is ActionCardSpecButton ->
                if (last is RaftCardColumnRun.Buttons) runs[runs.lastIndex] = last.copy(ids = last.ids + id) else runs += RaftCardColumnRun.Buttons(listOf(id))
            else -> runs += RaftCardColumnRun.One(id)
        }
    }
    return runs
}

/** Fields as one raft-ui MessageActionCardProperties list (label over value on a phone). */
@Composable
private fun RaftCardFields(fields: List<ActionCardSpecDisplayElement.Field>, context: RaftCardTreeContext) {
    if (fields.isEmpty()) return
    val colors = RaftTheme.colors
    RaftMessageActionCardProperties(fitLabels = context.fitLabels) {
        fields.forEach { field ->
            val label = actionCardMsgText(field.label, context).text
            when (val value = field.value) {
                is ActionCardSpecFieldValue.Plain ->
                    RaftMessageActionCardProperty(
                        label = label,
                        value = value.text,
                        mono = field.mono == true,
                        valueColor = if (field.muted == true) colors.foregroundHint else Color.Unspecified,
                        // S0.1: at most `clamp` lines (1-6), with an ellipsis.
                        valueMaxLines = field.clamp ?: Int.MAX_VALUE,
                    )
                // Web: names in a value are bold, a Computer the cyan reference chip (ActionCardEntityChip);
                // `mono` is for text values only, never for references.
                is ActionCardSpecFieldValue.Message, is ActionCardSpecFieldValue.Entities -> {
                    val refs = value is ActionCardSpecFieldValue.Entities
                    val rich =
                        when (value) {
                            is ActionCardSpecFieldValue.Message -> actionCardMsgRichText(value.msg, context)
                            is ActionCardSpecFieldValue.Entities ->
                                buildAnnotatedString {
                                    value.refs.forEachIndexed { index, ref ->
                                        if (index > 0) append(", ")
                                        appendActionCardEntityRich(ref, context)
                                    }
                                }
                            else -> AnnotatedString("")
                        }
                    val typography = RaftTheme.typography
                    RaftMessageActionCardProperty(label = label) {
                        RaftCardRichText(
                            text = rich,
                            style =
                                if (!refs && field.mono == true) {
                                    typography.callout.copy(fontFamily = typography.monoMeta.fontFamily ?: FontFamily.Monospace)
                                } else {
                                    typography.callout
                                },
                            color = if (field.muted == true) colors.foregroundHint else colors.foreground,
                            maxLines = field.clamp ?: Int.MAX_VALUE,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The permissions an app asks for (web `ActionCardScopes`): "Permissions (N)", then each scope
 * with Raft's sentence for it; when Raft describes none of them, their names on one mono line.
 * S0.2 `groups` (permission groups, A1's [actionCardScopeGroupLabel]: "Servers · read") follow
 * as rows of their own, a group this build has no name for under its id. The web does not draw
 * them yet; nothing emits them before S1.
 */
@Composable
private fun RaftCardScopeList(node: ActionCardSpecDisplayElement.ScopeList) {
    val scopes = remember(node.scopes) { node.scopes.map { it.trim() }.filter { it.isNotEmpty() }.distinct() }
    val groups = node.groups.orEmpty()
    val label = stringResource(Res.string.thread_action_card_permissions, scopes.size)
    val described = scopes.any { it.lowercase() in RaftCardDescribedScopes }
    RaftMessageActionCardScopeList(label = label, viewportDescription = label.takeIf { described || groups.isNotEmpty() }) {
        if (described) {
            scopes.forEach { scope -> RaftMessageActionCardScope(scope, raftCardScopeDescription(scope)) }
        } else {
            RaftText(
                text = scopes.joinToString(", "),
                style = RaftTheme.typography.monoMeta,
                color = RaftTheme.colors.foreground,
            )
        }
        groups.forEach { group ->
            RaftMessageActionCardScope(name = actionCardScopeGroupLabel(group)?.let { stringResource(it) } ?: group)
        }
    }
}

private val RaftCardDescribedScopes = setOf("identity", "openid", "profile")

@Composable
private fun raftCardScopeDescription(scope: String): String =
    when (scope.lowercase()) {
        "identity" -> stringResource(Res.string.thread_action_card_scope_identity)
        "openid" -> stringResource(Res.string.thread_action_card_scope_openid)
        "profile" -> stringResource(Res.string.thread_action_card_scope_profile)
        else -> stringResource(Res.string.thread_action_card_scope_other)
    }

/** raft-ui MessageActionCardNotice: neutral; a warning one leads with the alert icon. */
@Composable
private fun RaftCardNotice(node: ActionCardSpecDisplayElement.Notice, context: RaftCardTreeContext) {
    val muted = raftArgbHex(RaftTheme.colors.foregroundMuted)
    RaftMessageActionCardNotice(
        text = actionCardMsgText(node.text, context).text,
        icon =
            if (node.tone == ActionCardSpecNoticeTone.Warning) {
                { RaftLucideIcon(RaftLucideIconName.TriangleAlert, color = muted, modifier = Modifier.size(14.dp)) }
            } else {
                null
            },
    )
}

/** Buttons as one raft-ui MessageActionCardActions row; the first reason a button is disabled (or a form's `buttonsNote`) is its note. */
@Composable
private fun RaftCardButtons(elements: Map<String, CardElement>, ids: List<String>, context: RaftCardTreeContext) {
    val buttons =
        ids.mapNotNull { id ->
            val button = elements[id] as? ActionCardSpecButton ?: return@mapNotNull null
            // Strip has made every button this App can't handle "Open in web"; none is left unsupported.
            if (button.action is ActionCardSpecAction.Unsupported) return@mapNotNull null
            val state = context.buttonState(id, button)
            if (state == RaftCardButtonState.Hidden) null else Triple(id, button, state)
        }
    if (buttons.isEmpty()) return
    var formNoteShown = false
    val note =
        buttons.firstNotNullOfOrNull { (id, button, _) ->
            button.disabledReason?.let { actionCardMsgText(it, context).text }
                ?: context.actionsRowNote?.invoke(id, button)?.also { formNoteShown = true }
        }
    val noteModifier = if (formNoteShown) Modifier.testTag(build.raft.app.thread.ACTION_CARD_FORM_BUTTONS_NOTE_TAG) else Modifier
    RaftMessageActionCardActions(note = note, noteModifier = noteModifier) {
        buttons.forEach { (id, button, state) ->
            if (context.renderCustomButton?.invoke(id, button, state) != true) {
                RaftCardButton(id, button, state, context)
            }
        }
    }
}

/**
 * A card Button: its label on one line, truncated when the card is narrow, the whole label in a
 * tooltip on a long press (and in semantics). A button to a URL outside Raft shows the link's
 * domain after its label, as link previews write it (no `www.`, its end kept). A tap reports
 * the element id to [RaftCardTreeContext.onAction]. A `disabledReason` disables it.
 *
 * Emphasis: `primary` is the default ink-outline button (raft-ui MessageActionCardActions: the
 * confirm is never pink), `secondary` a ghost button, `destructive` the red one.
 */
@Composable
private fun RaftCardButton(id: String, button: ActionCardSpecButton, state: RaftCardButtonState, context: RaftCardTreeContext) {
    val label = actionCardMsgPlain(button.label, context)
    val domain = (button.action as? ActionCardSpecAction.NavigateUrl)?.let { appLinkDomain(it.url) }?.let { raftAppLinkKeepEnd(it, 40) }
    RaftTooltip(text = if (domain != null) "$label · $domain" else label) {
        RaftButton(
            text = label,
            trailingText = domain,
            onClick = { context.onAction(id) },
            modifier = Modifier.testTag("action-card-button-$id"),
            variant =
                when (button.emphasis) {
                    ActionCardSpecEmphasis.Primary -> RaftButtonVariant.Default
                    ActionCardSpecEmphasis.Secondary -> RaftButtonVariant.Ghost
                    ActionCardSpecEmphasis.Destructive -> RaftButtonVariant.Danger
                },
            enabled = button.disabledReason == null && state != RaftCardButtonState.Disabled,
            loading = state == RaftCardButtonState.Busy,
        )
    }
}

/** How long something took (web `LinkCardDuration`): ticking each second while it runs. */
@Composable
private fun RaftCardDuration(node: CardDuration) {
    val text = raftCardDurationText(node) ?: return
    RaftText(
        text = text,
        style = RaftTheme.typography.monoMeta,
        color = RaftTheme.colors.foregroundMuted,
        maxLines = 1,
    )
}

/** A Duration's words ("1m 5s"), ticking each second while it runs; null when its start can't be read. */
@Composable
internal fun raftCardDurationText(node: CardDuration): String? {
    val start = remember(node.start) { parseRaftTimestampEpochMillisOrNull(node.start, localOffsetMinutes = 0) } ?: return null
    val end = remember(node.end) { node.end?.let { parseRaftTimestampEpochMillisOrNull(it, localOffsetMinutes = 0) } }
    val effectiveEnd =
        if (end != null) {
            end
        } else {
            var now by remember(node.start) { mutableLongStateOf(defaultNowMillis()) }
            LaunchedEffect(node.start) {
                // Ticks only while the app is in front; back in front it catches up at once.
                repeatWhileProcessForeground(intervalMillis = 1_000L) {
                    now = defaultNowMillis()
                }
            }
            now
        }
    val seconds = ((effectiveEnd - start).coerceAtLeast(0) / 1_000).toInt()
    val minutes = seconds / 60
    return when {
        seconds < 60 -> stringResource(Res.string.member_activity_overview_duration_seconds, seconds)
        minutes < 60 -> stringResource(Res.string.member_activity_overview_duration_minutes, minutes, seconds % 60)
        else -> stringResource(Res.string.member_activity_overview_duration_hours, minutes / 60, minutes % 60)
    }
}

// ---------------------------------------------------------------------------
// Msg text and entity names.

/** The contract locale key a card Msg is read in: the app's UI language (A1's [actionCardDisplayLocale]). */
@Composable
internal fun rememberActionCardDisplayLocale(): String {
    val appLocale by KmmResourceLocaleRuntime.locale.collectAsState()
    return remember(appLocale) {
        (appLocale ?: AppLocale.System).actionCardDisplayLocale(runCatching { currentSystemLanguageTag() }.getOrNull())
    }
}

/** An entity's name from the store, else the card's fallback; never its id. */
internal fun actionCardEntityName(ref: ActionCardSpecEntityRef, context: RaftCardTreeContext): String =
    context.entityName(ref)?.trim()?.removePrefix("@")?.removePrefix("#")?.takeIf { it.isNotBlank() } ?: ref.fallback

/**
 * An entity as a card shows it: the name for people and agents (raft-design #1027, web #13310: a card
 * uses the display name, no `@`), `#name` for channels, a computer's name.
 */
internal fun actionCardEntityMention(ref: ActionCardSpecEntityRef, context: RaftCardTreeContext): String {
    val name = actionCardEntityName(ref, context)
    return when (ref.kind) {
        ActionCardSpecEntityKind.User, ActionCardSpecEntityKind.Agent -> name
        ActionCardSpecEntityKind.Channel -> "#$name"
        ActionCardSpecEntityKind.Computer -> name
    }
}

/** Question answer lines whose chosen option (`answer` param) renders semibold (slock #17489, #19400). */
internal val ACTION_CARD_QUESTION_ANSWERED_KEYS: Set<String> =
    setOf(
        "actionCard.question.answeredLine",
        "actionCard.question.answeredMore",
        "actionCard.question.answeredLineFrom",
        "actionCard.question.answeredMoreFrom",
    )

/** Record-line keys for answers sent from another server on a joint channel (`slock#19400`, `#triage:#906`). */
internal val ACTION_CARD_QUESTION_ANSWER_FROM_KEYS: Set<String> =
    setOf(
        "actionCard.question.answeredLineFrom",
        "actionCard.question.answeredMoreFrom",
        "actionCard.question.wroteLineFrom",
        "actionCard.question.skippedLineFrom",
    )

/** All server-built question answer / record line keys (web `ANSWER_LINE_KEYS`, slock #17489, #19400). */
internal val ACTION_CARD_QUESTION_ANSWER_LINE_KEYS: Set<String> =
    ACTION_CARD_QUESTION_ANSWERED_KEYS +
        setOf(
            "actionCard.question.wroteLine",
            "actionCard.question.skippedLine",
            "actionCard.question.wroteLineFrom",
            "actionCard.question.skippedLineFrom",
        )

/** Max Unicode code points for a question card record line's `{server}` param (`slock#19400` `clip(server, 80)`). */
internal const val ACTION_CARD_QUESTION_ANSWER_SERVER_MAX_CODE_POINTS: Int = 80

/**
 * Clips [value] to at most [maxCodePoints] Unicode code points with a trailing `…`, matching
 * `slock` `actionCardSpecBuilder.ts` `clip()`.
 */
internal fun clipActionCardCodePoints(value: String, maxCodePoints: Int): String {
    if (maxCodePoints <= 0) return ""
    if (cardCodePoints(value) <= maxCodePoints) return value
    val keep = maxCodePoints - 1
    var count = 0
    var index = 0
    while (index < value.length && count < keep) {
        val ch = value[index]
        index += if (ch.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return value.substring(0, index) + "…"
}

/**
 * Renders a question answer or record line (`slock#17489`, `slock#19400`, raft-design `questions.md`):
 * the person (`user` entity ref) and any remote server name (`server` param, clipped to 80 code
 * points) render in plain weight as prose (no chip, no semibold); in `"Ava answered Tue 10:00"`,
 * `"Ava · from Lumen Labs answered Tue 10:00"`, and their `"+2"` twins only the chosen option
 * (`answer` param) is semibold, while `"wrote"` and `"skipped"` lines stay plain.
 */
internal fun actionCardAnswerMsgText(
    msg: ActionCardSpecMsg,
    context: RaftCardTreeContext,
    answerBoldColor: Color = Color.Unspecified,
): AnnotatedString {
    val boldAnswer = msg.key in ACTION_CARD_QUESTION_ANSWERED_KEYS
    val clipServer = msg.key in ACTION_CARD_QUESTION_ANSWER_FROM_KEYS
    return buildAnnotatedString {
        renderActionCardMsgParts(msg, context.displayLocale).forEach { part ->
            when (part) {
                is ActionCardMsgPart.Text ->
                    if (boldAnswer && part.paramName == "answer") {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = answerBoldColor)) {
                            append(part.text)
                        }
                    } else if (clipServer && part.paramName == "server") {
                        append(clipActionCardCodePoints(part.text, ACTION_CARD_QUESTION_ANSWER_SERVER_MAX_CODE_POINTS))
                    } else {
                        append(part.text)
                    }
                is ActionCardMsgPart.Ref -> append(actionCardEntityName(part.ref, context))
            }
        }
    }
}

/** A Msg where a slot takes rich text (title, Text, Notice, Field): entities as semibold mentions, or answer-line styling. */
internal fun actionCardMsgText(msg: ActionCardSpecMsg, context: RaftCardTreeContext): AnnotatedString {
    if (msg.key in ACTION_CARD_QUESTION_ANSWER_LINE_KEYS) {
        return actionCardAnswerMsgText(msg, context)
    }
    return buildAnnotatedString {
        renderActionCardMsg(msg, context.displayLocale).forEach { segment ->
            when (segment) {
                is ActionCardMsgSegment.Text -> append(segment.text)
                is ActionCardMsgSegment.Ref -> appendActionCardEntity(segment.ref, context)
            }
        }
    }
}

/** A Msg where a slot takes plain words (a Button label): entities as their plain names. */
internal fun actionCardMsgPlain(msg: ActionCardSpecMsg, context: RaftCardTreeContext): String =
    renderActionCardMsg(msg, context.displayLocale).joinToString("") { segment ->
        when (segment) {
            is ActionCardMsgSegment.Text -> segment.text
            is ActionCardMsgSegment.Ref -> actionCardEntityName(segment.ref, context)
        }
    }

internal fun actionCardContentText(content: ActionCardSpecContent, context: RaftCardTreeContext): AnnotatedString =
    when (content) {
        is ActionCardSpecContent.Plain -> AnnotatedString(content.text)
        is ActionCardSpecContent.Message -> actionCardMsgText(content.msg, context)
    }

/** A name is user content: semibold, with the user-content locale (Simplified Chinese Han forms). */
private fun AnnotatedString.Builder.appendActionCardEntity(ref: ActionCardSpecEntityRef, context: RaftCardTreeContext) {
    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, localeList = RaftUserContentLocaleList)) {
        append(actionCardEntityMention(ref, context))
    }
}

/**
 * A Msg where rich text is allowed and drawn by [RaftCardRichText] (a Field's value, a Text, web
 * `ActionCardRichText`): entities as [appendActionCardEntityRich] draws them, or answer-line styling.
 */
internal fun actionCardMsgRichText(msg: ActionCardSpecMsg, context: RaftCardTreeContext): AnnotatedString {
    if (msg.key in ACTION_CARD_QUESTION_ANSWER_LINE_KEYS) {
        return actionCardAnswerMsgText(msg, context)
    }
    return buildAnnotatedString {
        renderActionCardMsg(msg, context.displayLocale).forEach { segment ->
            when (segment) {
                is ActionCardMsgSegment.Text -> append(segment.text)
                is ActionCardMsgSegment.Ref -> appendActionCardEntityRich(segment.ref, context)
            }
        }
    }
}

internal fun actionCardContentRichText(content: ActionCardSpecContent, context: RaftCardTreeContext): AnnotatedString =
    when (content) {
        is ActionCardSpecContent.Plain -> AnnotatedString(content.text)
        is ActionCardSpecContent.Message -> actionCardMsgRichText(content.msg, context)
    }

/**
 * An entity where rich text is allowed (web `ActionCardEntityChip`): a person or an agent as their
 * name in bold (`MentionLink`, raft-ui MessageReferenceText `secondary`); a Computer as the cyan
 * reference chip (MessageReferenceChip `link`: `bg-info-soft`, 0.875em semibold); a channel as
 * before. One this viewer can't see is its fallback: semibold, a Computer's plain.
 */
internal fun AnnotatedString.Builder.appendActionCardEntityRich(ref: ActionCardSpecEntityRef, context: RaftCardTreeContext) {
    val known = context.entityName(ref)?.isNotBlank() == true
    when {
        ref.kind == ActionCardSpecEntityKind.Computer && known -> {
            val box = raftMarkdownInlineBoxStyle(RaftRichTextChromeKind.Message)
            withRaftInlineChipGaps(box) {
                withRaftInlineBox(box) {
                    withStyle(
                        SpanStyle(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = RAFT_RICHTEXT_INLINE_CHIP_FONT_SIZE_EM.em,
                            localeList = RaftUserContentLocaleList,
                        ),
                    ) {
                        append(actionCardEntityName(ref, context))
                    }
                }
            }
        }
        ref.kind == ActionCardSpecEntityKind.Computer -> append(actionCardEntityName(ref, context))
        (ref.kind == ActionCardSpecEntityKind.User || ref.kind == ActionCardSpecEntityKind.Agent) && known ->
            withStyle(SpanStyle(fontWeight = FontWeight.Bold, localeList = RaftUserContentLocaleList)) {
                append(actionCardEntityMention(ref, context))
            }
        else -> appendActionCardEntity(ref, context)
    }
}

/**
 * Rich card text ([actionCardMsgRichText]): a reference chip's box is painted behind the text and
 * its sides reserved by gap placeholders (the message body's inline chips, [raftInlineDecorations]);
 * text without a chip is plain [RaftText]. Cut at [maxLines] with an ellipsis.
 */
@Composable
internal fun RaftCardRichText(
    text: AnnotatedString,
    style: TextStyle,
    color: Color,
    maxLines: Int = Int.MAX_VALUE,
    modifier: Modifier = Modifier,
) {
    val decorations = remember(text, style.fontSize) { text.raftInlineDecorations(style.fontSize) }
    if (decorations.isEmpty) {
        RaftText(text = text, modifier = modifier, style = style, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    val inlineContent = remember(text) { raftInlineGapInlineContent(text.raftMarkdownInlineContentIds()) }
    val readable = remember(text) { text.raftTextWithoutInlineGaps() }
    val lineStyle = style.withRaftCardChipLineHeight(chips = decorations.boxes.isNotEmpty(), bodyLineHeight = RaftTheme.typography.body.lineHeight)
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    RaftText(
        text = text,
        modifier =
            modifier
                .semantics { this.text = AnnotatedString(readable) }
                .raftInlineDecorations(decorations) { layout },
        style = lineStyle,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        inlineContent = inlineContent,
        onTextLayout = { layout = it },
    )
}

/**
 * A line holding a reference chip is as tall as the chip: raft-ui's inline chip is `inline-flex`
 * with the body line less 2px as its line height (lib/inline-chip.ts), on the baseline, so in a
 * card's `text-callout` line (14/20 on a phone, under a 16/24 body) the 22px chip makes the line
 * 22. Here the chip is painted behind the text and never grows its line, so text with a chip takes
 * the taller line height. Only where the chip is taller than the line (not on a desktop's 14/22
 * callout, whose chip is 20); a chip text that wraps grows its other lines too (the web's stay).
 */
internal fun TextStyle.withRaftCardChipLineHeight(chips: Boolean, bodyLineHeight: TextUnit): TextStyle {
    if (!chips || !lineHeight.isSp || !bodyLineHeight.isSp) return this
    val chipLine = bodyLineHeight.value - RaftCardChipLineInsetSp
    return if (chipLine > lineHeight.value) copy(lineHeight = chipLine.sp) else this
}

// raft-ui inline chip: `leading-[calc(var(--text-body--line-height)-2px)]`.
private const val RaftCardChipLineInsetSp = 2f

/** The header icon the frame paints (web `SPEC_ICONS`); none draws the default (zap). */
internal fun actionCardIconName(icon: ActionCardSpecIcon?): RaftLucideIconName? =
    when (icon) {
        ActionCardSpecIcon.Hash -> RaftLucideIconName.Hash
        ActionCardSpecIcon.Bot -> RaftLucideIconName.Bot
        ActionCardSpecIcon.UserPlus -> RaftLucideIconName.UserPlus
        ActionCardSpecIcon.Key -> RaftLucideIconName.KeyRound
        ActionCardSpecIcon.App -> RaftLucideIconName.AppWindow
        ActionCardSpecIcon.Package -> RaftLucideIconName.Package
        ActionCardSpecIcon.Message -> RaftLucideIconName.Message
        ActionCardSpecIcon.Sparkles -> RaftLucideIconName.Lightbulb
        ActionCardSpecIcon.Plug -> RaftLucideIconName.Plug
        // As the web's typed cards draw them (ActionTypeIcon): restoring an App owner, upgrading.
        ActionCardSpecIcon.Shield -> RaftLucideIconName.ShieldAlert
        ActionCardSpecIcon.CreditCard -> RaftLucideIconName.CreditCard
        // No icon, or one a later contract adds: the frame's default.
        else -> null
    }
