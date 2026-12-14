package build.raft.app.thread

import build.raft.app.resources.*
import build.raft.app.submit
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import build.raft.designsystem.components.RaftButtonSize
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import build.raft.app.ACTION_CARD_QUESTION_ANSWER_LINE_KEYS
import build.raft.app.RAFT_LINK_SLOT
import build.raft.app.RaftCardTree
import build.raft.app.RaftCardTreeContext
import build.raft.app.RaftTraceIdNote
import build.raft.app.actionCardAnswerMsgText
import build.raft.app.actionCardContentText
import build.raft.app.actionCardMsgText
import build.raft.app.raftSentenceWithLink
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ACTION_CARD_RAW_TEXT_KEY
import build.raft.app.data.ActionCardFormIssue
import build.raft.app.data.ActionCardFormValue
import build.raft.app.data.ActionCardSpecCard
import build.raft.app.data.ActionCardSpecChoiceField
import build.raft.app.data.ActionCardSpecContent
import build.raft.app.data.ActionCardSpecDisplayElement
import build.raft.app.data.ActionCardSpecFieldValue
import build.raft.app.data.ActionCardSpecMsg
import build.raft.app.data.ActionCardSpecMsgParam
import build.raft.app.data.ActionCardSpecTree
import build.raft.app.data.CardStack
import build.raft.app.data.CardStackRole
import build.raft.app.data.QUESTION_ANSWER_SUMMARY_ID
import build.raft.app.data.QuestionAskActionCardType
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.checkActionCardFormValues
import build.raft.app.data.expiredAsOf
import build.raft.app.data.renderActionCardMsgText
import build.raft.app.get
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftFieldDescription
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMessageActionCardDefaults
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.designsystem.text.LocalRaftTextAutospace
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.text.spacedForMeasure
import build.raft.designsystem.theme.RaftTheme

// Question cards, redesigned (design lead's choice, 2026-11; the web does the same). Two looks:
// C, a row of buttons under the message (no card), for one short single choice the server placed
// on the card; B, a slim card, for every other question card. The rules are Jasper's.

/** How a `question:ask` card is drawn. */
internal enum class QuestionCardLayout {
    /** C: no frame; the question in semibold, a wrap row of outlined option buttons and Other, a hint line. */
    ButtonRow,

    /** B: a card without icon or "Answer question(s)" title; a single question is the title. */
    SlimCard,
}

/** At most this many options (Other not counted) are drawn as C's button row. */
internal const val QUESTION_BUTTON_ROW_MAX_OPTIONS: Int = 4

/**
 * C's options are at most this many columns wide each (Other not counted; a CJK or fullwidth
 * character counts 2): the server's `questionAskPlacement` limit, checked here only where the form
 * that carried `placement` is gone.
 */
internal const val QUESTION_BUTTON_ROW_MAX_OPTION_COLUMNS: Int = 32

/** The server's Msg key of a Choice's Other label; drawn with the app's "Other" (never "Other…"). */
internal const val QUESTION_OTHER_MSG_KEY: String = "actionCard.question.other"

/** A question's description row in a question card's body (`d_<question id>`, slock #17686), under its question. */
internal const val QUESTION_DESCRIPTION_ROW_PREFIX: String = "d_"

/** The server's Msg key of a question card's "For" row, which B shows as its description instead. */
internal const val QUESTION_FOR_MSG_KEY: String = "actionCard.question.for"

/**
 * The layout of [this] question card ([QuestionCardLayout]), or null for any other card.
 *
 * C needs exactly one question, single choice, at most [QUESTION_BUTTON_ROW_MAX_OPTIONS] options,
 * and what the server's `questionAskPlacement` calls inline: no pages, every option label at most
 * [QUESTION_BUTTON_ROW_MAX_OPTION_COLUMNS] columns. An open card carries that as `placement:
 * "inline"`, which is trusted, never re-measured. An answered card's spec keeps no form (the server
 * drops it with the answers), and an ended (expired, withdrawn) card keeps the shape it had when
 * asked (Jasper, raft-design #triage:#261), so for both the stored action decides with the same
 * rule ([ThreadActionCard.questions], [ThreadActionCard.questionHasPages]). Every other case, and a
 * card waiting on Confirm again, is B.
 */
internal fun ThreadActionCard.questionCardLayout(spec: ActionCardSpecCard): QuestionCardLayout? {
    if (!type.equals(QuestionAskActionCardType, ignoreCase = true)) return null
    if (needsReconfirmation) return QuestionCardLayout.SlimCard
    if (isExecuted || hasEnded) {
        val only = questions.singleOrNull()
        return if (
            !questionHasPages && only != null && only.kind == "single" && only.options in 1..QUESTION_BUTTON_ROW_MAX_OPTIONS &&
            only.widestOptionColumns <= QUESTION_BUTTON_ROW_MAX_OPTION_COLUMNS
        ) {
            QuestionCardLayout.ButtonRow
        } else {
            QuestionCardLayout.SlimCard
        }
    }
    val inline = spec.inlineQuestionForm() ?: return QuestionCardLayout.SlimCard
    val only = inline.fields.singleOrNull() ?: return QuestionCardLayout.SlimCard
    // `placement: "inline"` already says no pages and every label within 32 columns.
    return if (!only.multiple && only.options.size <= QUESTION_BUTTON_ROW_MAX_OPTIONS) QuestionCardLayout.ButtonRow else QuestionCardLayout.SlimCard
}

/**
 * The description C draws under its one question (questions.md, C and Rules; slock #12902, #17686),
 * or null: the inline Choice's own while the card is open (old and new cards alike), else the
 * server's `d_<id>` row in the body: a new card that ended unanswered, or was answered (the record
 * keeps it where it was, above the answer). An old answered or ended card has neither: no form, no
 * row. The body's `d_` row is never drawn on C (C draws no body), so it shows once.
 */
internal fun ThreadActionCard.buttonRowDescription(spec: ActionCardSpecCard, inline: ActionCardInlineQuestionForm?, locale: String): String? {
    val own = inline?.fields?.singleOrNull()?.description?.let { renderActionCardMsgText(it, locale) }
    val row =
        own ?: spec.spec.elements.entries.firstNotNullOfOrNull { (id, node) ->
            val text = (node as? ActionCardSpecDisplayElement.Text)?.takeIf { id.startsWith(QUESTION_DESCRIPTION_ROW_PREFIX) }?.text
            when (text) {
                is ActionCardSpecContent.Plain -> text.text
                is ActionCardSpecContent.Message -> renderActionCardMsgText(text.msg, locale)
                null -> null
            }
        }
    return row?.takeIf { it.isNotBlank() }
}

/**
 * Whether [viewerUserId] is the person [this] question card asks: its addressee, or anyone when
 * it asks anyone in the channel. A card without an addressee (an older server) asks the viewer
 * as far as the App knows; the server's 403 `NOT_ADDRESSEE` stays final.
 */
internal fun ThreadActionCard.questionAsksViewer(viewerUserId: String?): Boolean {
    if (questionAsksAnyone) return true
    val addressee = questionAddresseeUserId ?: return true
    return viewerUserId != null && addressee.trim().equals(viewerUserId.trim(), ignoreCase = true)
}

/**
 * Whether [viewerUserId] is the named person who decides [this] `request:prepare` card
 * (RFC 085 §4.2, web `questionAddresseeId` / `requestCardNamesSomeoneElse`, slock #14874, #14875).
 * Fail-closed: missing addressee or viewer id returns false; the server's 403 `NOT_ADDRESSEE` stays final.
 */
internal fun ThreadActionCard.preparedRequestAddressedToViewer(viewerUserId: String?): Boolean {
    val addressee = questionAddresseeUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return addressee.equals(viewer, ignoreCase = true)
}

/**
 * Whether this viewer is shown the answerer close (`×`) control on [this] card (web
 * `useQuestionCardClose`, slock #16473, #18039): a `question:ask` card whose server serves
 * `answererCanClose`, while still `prepared` (past its `expiresAt` too, since question expiry is
 * soft), and this viewer may answer it ([canAnswer]).
 */
internal fun ThreadActionCard.questionAnswererCanClose(
    canAnswer: Boolean,
    nowMillis: Long,
): Boolean =
    type.equals(QuestionAskActionCardType, ignoreCase = true) &&
        answererCanClose &&
        canAnswer &&
        expiredAsOf(nowMillis).actionCardSpecStatus() == RaftActionCardStatus.Prepared

internal const val ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG = "action_card_question_close_button"
internal const val ACTION_CARD_QUESTION_CLOSE_UNDO_ROW_TAG = "action_card_question_close_undo_row"
internal const val ACTION_CARD_QUESTION_PAST_DEADLINE_TAG = "action_card_question_past_deadline"
internal const val ACTION_CARD_QUESTION_STATUS_TAG = "action_card_question_status"

/**
 * The `×` at the end of a question card's header that closes it without answering (web
 * `QuestionCardCloseControl`, slock #16473): a row-action ghost `×` ([RaftIconButtonSize.Sm],
 * 28dp box with 16dp glyph and 44dp touch hit area, always visible to who may close). Pressed,
 * "Closed · Undo" takes its place for [QUESTION_SUBMIT_UNDO_MS] before `POST /actions/:id/close`.
 */
@Composable
internal fun ActionCardQuestionCloseControl(
    waiting: Boolean,
    closing: Boolean,
    enabled: Boolean,
    onStartClose: () -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (waiting) {
        Row(
            modifier = modifier.testTag(ACTION_CARD_QUESTION_CLOSE_UNDO_ROW_TAG).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RaftText(
                stringResource(Res.string.thread_action_card_status_closed),
                style = RaftTheme.typography.callout,
                color = RaftTheme.colors.foregroundMuted,
            )
            RaftButton(
                size = RaftButtonSize.Compact,
                text = stringResource(Res.string.action_card_question_undo),
                onClick = onUndo,
            )
        }
    } else {
        RaftIconButton(
            onClick = onStartClose,
            tooltip = stringResource(Res.string.common_close),
            modifier = modifier.testTag(ACTION_CARD_QUESTION_CLOSE_BUTTON_TAG),
            variant = RaftButtonVariant.Ghost,
            size = RaftIconButtonSize.Sm,
            enabled = enabled && !closing,
            loading = closing,
        ) {
            RaftGlyphIcon(RaftGlyph.X, size = 16.dp)
        }
    }
}

/** How long a question card still waits ([questionTimeLeft]). */
internal sealed interface QuestionTimeLeft {
    /** More than a day: "N days left" (to the nearest day). */
    data class Days(val days: Int) : QuestionTimeLeft

    /** Under a day: "N hours left" (whole hours). */
    data class Hours(val hours: Int) : QuestionTimeLeft

    /** Under an hour: "Less than an hour left". */
    data object UnderAnHour : QuestionTimeLeft
}

private const val HOUR_MILLIS = 3_600_000L
private const val DAY_MILLIS = 24 * HOUR_MILLIS

/**
 * The time a question card has left at [nowMillis] before [expiresAtMillis] (its `expiresAt`), or
 * null: no deadline, or already past it (the card is drawn expired then). More than a day counts
 * days to the nearest one (a 7-day card just asked says 7, not 6), never below 1; under a day whole
 * hours; under an hour no number.
 */
internal fun questionTimeLeft(expiresAtMillis: Long?, nowMillis: Long): QuestionTimeLeft? {
    val left = (expiresAtMillis ?: return null) - nowMillis
    return when {
        left <= 0 -> null
        left > DAY_MILLIS -> QuestionTimeLeft.Days(((left + DAY_MILLIS / 2) / DAY_MILLIS).toInt().coerceAtLeast(1))
        left >= HOUR_MILLIS -> QuestionTimeLeft.Hours((left / HOUR_MILLIS).toInt())
        else -> QuestionTimeLeft.UnderAnHour
    }
}

@Composable
internal fun questionTimeLeftText(left: QuestionTimeLeft): String =
    when (left) {
        is QuestionTimeLeft.Days ->
            if (left.days == 1) stringResource(Res.string.action_card_question_days_left_one, left.days) else stringResource(Res.string.action_card_question_days_left_other, left.days)
        is QuestionTimeLeft.Hours ->
            if (left.hours == 1) stringResource(Res.string.action_card_question_hours_left_one, left.hours) else stringResource(Res.string.action_card_question_hours_left_other, left.hours)
        QuestionTimeLeft.UnderAnHour -> stringResource(Res.string.action_card_question_under_an_hour)
    }

/** "[line] · [timeLeft]", or [line] alone without a deadline. */
internal fun questionLineWithTimeLeft(line: String, timeLeft: String?): String = if (timeLeft.isNullOrBlank()) line else "$line · $timeLeft"

/** A Choice's Other label as drawn: the app's "Other" for the server's known key, else the server's words. */
@Composable
internal fun questionOtherLabel(label: ActionCardSpecMsg, locale: String): String =
    if (label.key == QUESTION_OTHER_MSG_KEY) stringResource(Res.string.action_card_question_other) else renderActionCardMsgText(label, locale)

/** The question rows (`q_<id>` Fields) of [tree], in element order. */
private fun ActionCardSpecTree.questionRows(): List<ActionCardSpecDisplayElement.Field> =
    elements.filter { (id, node) -> id.startsWith("q_") && node is ActionCardSpecDisplayElement.Field }.values.filterIsInstance<ActionCardSpecDisplayElement.Field>()

/** The answer rows (`a_<id>` Fields) of [tree], in element order. */
private fun ActionCardSpecTree.answerRows(): List<ActionCardSpecDisplayElement.Field> =
    elements.filter { (id, node) -> id.startsWith("a_") && node is ActionCardSpecDisplayElement.Field }.values.filterIsInstance<ActionCardSpecDisplayElement.Field>()

/** A Field's value as one line of plain text (entities by [name], else their fallback). */
internal fun ActionCardSpecFieldValue.plainText(locale: String, name: (build.raft.app.data.ActionCardSpecEntityRef) -> String? = { null }): String =
    when (this) {
        is ActionCardSpecFieldValue.Plain -> text
        is ActionCardSpecFieldValue.Message -> renderActionCardMsgText(msg, locale, name)
        is ActionCardSpecFieldValue.Entities -> refs.joinToString(", ") { name(it) ?: it.fallback }
    }

/** How many questions [this] card asks: the stored action's, else its question rows (body, then record). */
internal fun ThreadActionCard.questionCount(spec: ActionCardSpecCard): Int =
    questions.size.takeIf { it > 0 }
        ?: spec.forms?.values?.firstOrNull()?.fields?.size?.takeIf { it > 0 }
        ?: spec.spec.questionRows().size.takeIf { it > 0 }
        ?: spec.result?.questionRows()?.size
        ?: 0

/**
 * Whether [this] card's title is raw agent-authored text (slock #17489 `titleIsAgentText`), such as
 * a single-question `question:ask` card whose title is the question itself.
 */
internal fun ActionCardSpecCard.titleIsAgentText(): Boolean = title.key == ACTION_CARD_RAW_TEXT_KEY

/**
 * A single question's text: the form's field label while it waits, its row in the body, its
 * row in the legacy answered record, or the card's own raw title (`slock#17489`, where a single
 * question's title is the question itself even after the form and `q_` row are gone). Null when
 * the card asks several or none can be read.
 */
internal fun ActionCardSpecCard.singleQuestionText(locale: String): String? {
    (forms?.values?.firstOrNull()?.fields?.singleOrNull() as? build.raft.app.data.ActionCardSpecKnownField)?.let { return renderActionCardMsgText(it.label, locale) }
    spec.questionRows().singleOrNull()?.let { return it.value.plainText(locale) }
    result?.questionRows()?.singleOrNull()?.let { return it.value.plainText(locale) }
    if (titleIsAgentText()) return renderActionCardMsgText(title, locale).takeIf { it.isNotBlank() }
    return null
}

/** The answers in an answered card's record (`a_<id>` rows), as plain text, joined with " · ". Null without a record. */
internal fun ActionCardSpecCard.questionAnswerText(locale: String): String? =
    result?.answerRows()?.map { it.value.plainText(locale) }?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }?.joinToString(" · ")

/** The agent a question card's form names (`{agent}` in its visibility line), as a fallback asker. */
internal fun ActionCardSpecCard.questionAskerRef(): build.raft.app.data.ActionCardSpecEntityRef? =
    forms?.values?.firstNotNullOfOrNull { form -> (form.description?.params?.get("agent") as? ActionCardSpecMsgParam.Entity)?.ref }

/**
 * The body of a question card without the frame's own rows (web `withoutQuestionFrameRows`,
 * slock #17489, raft-design `questions.md` Shape B):
 * - drops the "For" Field (replaced by the header description line),
 * - drops the single question's `q_*` Field when [singleQuestion] is true (now the title),
 * - drops the `reason` Stack (drawn directly as [QuestionCardReason] without a "Reason" label),
 * - drops any Stacks left empty by the removal (including `properties`).
 */
internal fun ActionCardSpecTree.withoutQuestionFrameRows(singleQuestion: Boolean): ActionCardSpecTree =
    withoutElements { id, node ->
        (node is ActionCardSpecDisplayElement.Field && ((id == "for" || node.label.key == QUESTION_FOR_MSG_KEY) || (singleQuestion && id.startsWith("q_")))) ||
            (node is CardStack && node.role == CardStackRole.Reason)
    }

/** Legacy alias kept for call-sites/tests; delegates to [withoutQuestionFrameRows]. */
internal fun ActionCardSpecTree.withoutSlimQuestionRows(singleQuestion: Boolean): ActionCardSpecTree =
    withoutQuestionFrameRows(singleQuestion)

/**
 * The agent's reason on a question card (web `questionReasonText`, slock #17489): the note of its
 * `role = "reason"` Stack (its last Text child), or null when none.
 */
internal fun ActionCardSpecTree.questionReasonContent(): ActionCardSpecContent? {
    val stack = elements.values.firstOrNull { it is CardStack && it.role == CardStackRole.Reason } as? CardStack ?: return null
    val note = stack.children.orEmpty().mapNotNull { elements[it] as? ActionCardSpecDisplayElement.Text }.lastOrNull() ?: return null
    return note.text
}

/**
 * The answered question card's record line, the first element of its result (`summary`, web
 * `questionRecordLine`, slock #17489). Null on pre-#17489 cards that carried no `summary` element.
 */
internal fun ActionCardSpecTree.questionRecordLine(): ActionCardSpecDisplayElement.Text? =
    elements[QUESTION_ANSWER_SUMMARY_ID] as? ActionCardSpecDisplayElement.Text

/**
 * The answered question card's result as its open body shows it (web `withoutQuestionRecord`,
 * slock #17489): on a card of several questions (child Stacks), drops `summary` so it is not
 * repeated above the per-question answers; on one question, keeps `summary` as its first line.
 */
internal fun ActionCardSpecTree.withoutQuestionRecord(): ActionCardSpecTree {
    val rootNode = elements[root] as? CardStack ?: return this
    val several = rootNode.children.orEmpty().any { elements[it] is CardStack }
    return if (several && questionRecordLine() != null) {
        withoutElements { id, _ -> id == QUESTION_ANSWER_SUMMARY_ID }
    } else {
        this
    }
}

/** True when [this] tree renders at least one element (false for an empty root Stack). */
internal fun ActionCardSpecTree.hasVisibleContent(): Boolean {
    val rootNode = elements[root] ?: return false
    return if (rootNode is CardStack) rootNode.children.orEmpty().any { it in elements } else true
}

internal const val ACTION_CARD_QUESTION_REASON_TAG = "action_card_question_reason"
internal const val ACTION_CARD_QUESTION_RECORD_LINE_TAG = "action_card_question_record_line"
internal const val ACTION_CARD_QUESTION_ANSWERS_TAG = "action_card_question_answers"
internal const val ACTION_CARD_QUESTION_ANSWER_LABEL_TAG = "action_card_question_answer_label"
internal const val ACTION_CARD_QUESTION_ANSWERED_AT_TAG = "action_card_question_answered_at"

private const val QUESTION_RECORD_WORD_JOINER = "\u2060"

/**
 * A question card's reason (web `QuestionCardReason`, slock #17710, #triage:#722): one plain grey
 * note line under the title with no "Reason" label and no quote rule — it is the question's own
 * description, not a quotation.
 */
@Composable
internal fun QuestionCardReason(
    reason: ActionCardSpecContent,
    context: RaftCardTreeContext,
    modifier: Modifier = Modifier,
) {
    RaftText(
        text = actionCardContentText(reason, context),
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag(ACTION_CARD_QUESTION_REASON_TAG),
        style = RaftTheme.typography.footnote,
        color = RaftTheme.colors.foregroundMuted,
    )
}

/**
 * Under an open answered question card's answers (web `QuestionCardAnsweredAt`, slock #17710,
 * #triage:#722): the completion line ("Answered · 09:47"), with tabular-nums mono time so it reads
 * as when the question was answered rather than asked. Renders nothing without a time label.
 */
@Composable
internal fun QuestionCardAnsweredAt(
    timeLabel: String?,
    modifier: Modifier = Modifier,
) {
    val cleanTime = timeLabel?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val line = stringResource(Res.string.action_card_question_answered_at, cleanTime)
    val at = line.lastIndexOf(cleanTime)
    val timeStyle = RaftTheme.typography.monoMeta.copy(fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum").toSpanStyle()
    val styled =
        buildAnnotatedString {
            append(line)
            if (at >= 0) addStyle(timeStyle, at, at + cleanTime.length)
        }
    RaftText(
        text = styled,
        modifier = modifier.fillMaxWidth().testTag(ACTION_CARD_QUESTION_ANSWERED_AT_TAG),
        style = RaftTheme.typography.footnote,
        color = RaftTheme.colors.foregroundHint,
    )
}

/**
 * Under an answered question card's title while folded (web `QuestionCardRecordLine`, slock #17489,
 * raft-design `cards-in-messages.md` › The record line): the server's `summary` line with no `✓`
 * and no arrow, plain person name, only the chosen option semibold, followed by `· <time>` in
 * `monoMeta` hint style. Clamped to 2 lines while keeping `· <time>` always visible and never
 * starting a line of its own.
 */
@Composable
internal fun QuestionCardRecordLine(
    record: ActionCardSpecDisplayElement.Text,
    timeLabel: String?,
    context: RaftCardTreeContext,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val lineStyle = typography.footnote
    val timeStyle = typography.monoMeta.copy(fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
    val words =
        when (val content = record.text) {
            is ActionCardSpecContent.Plain -> AnnotatedString(content.text)
            is ActionCardSpecContent.Message ->
                if (content.msg.key in ACTION_CARD_QUESTION_ANSWER_LINE_KEYS) {
                    actionCardAnswerMsgText(content.msg, context, answerBoldColor = colors.foreground)
                } else {
                    actionCardMsgText(content.msg, context)
                }
        }
    val cleanTime = timeLabel?.takeIf { it.isNotBlank() }
    if (cleanTime == null) {
        RaftText(
            text = words,
            modifier = modifier.testTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG),
            style = lineStyle,
            color = colors.foregroundMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    val timeSpan =
        SpanStyle(
            color = colors.foregroundHint,
            fontSize = timeStyle.fontSize,
            fontWeight = FontWeight.Normal,
            fontFamily = timeStyle.fontFamily,
            fontFeatureSettings = "tnum",
        )
    fun combine(prefix: AnnotatedString, ellipsis: Boolean): AnnotatedString =
        buildAnnotatedString {
            append(prefix)
            if (ellipsis) append("…")
            append(QUESTION_RECORD_WORD_JOINER)
            withStyle(timeSpan) {
                append("\u00A0·\u00A0")
                append(cleanTime.replace(' ', '\u00A0'))
            }
        }
    val textMeasurer = rememberTextMeasurer()
    // The line draws with RaftText, so each try is measured with its CJK/Latin gaps too.
    val autospace = LocalRaftTextAutospace.current
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val maxWidthPx = constraints.maxWidth
        val display =
            remember(words, cleanTime, maxWidthPx, lineStyle, timeStyle, autospace) {
                val full = combine(words, ellipsis = false)
                if (maxWidthPx == Constraints.Infinity || maxWidthPx <= 0) {
                    full
                } else {
                    val measureConstraints = Constraints(maxWidth = maxWidthPx)
                    if (!textMeasurer.measure(autospace.spacedForMeasure(full, lineStyle), style = lineStyle, maxLines = 2, constraints = measureConstraints).hasVisualOverflow) {
                        full
                    } else {
                        fun safeEnd(n: Int): Int {
                            var end = n.coerceIn(0, words.length)
                            if (end > 0 && end < words.length && words[end - 1].isHighSurrogate()) end--
                            return end
                        }
                        var low = 0
                        var high = words.length
                        while (low < high) {
                            val mid = (low + high + 1) / 2
                            val candidate = combine(words.subSequence(0, safeEnd(mid)), ellipsis = true)
                            if (!textMeasurer.measure(autospace.spacedForMeasure(candidate, lineStyle), style = lineStyle, maxLines = 2, constraints = measureConstraints).hasVisualOverflow) {
                                low = mid
                            } else {
                                high = mid - 1
                            }
                        }
                        var cut = safeEnd(low)
                        while (cut > 0 && words[cut - 1].isWhitespace()) cut--
                        cut = safeEnd(cut)
                        combine(words.subSequence(0, cut), ellipsis = true)
                    }
                }
            }
        RaftText(
            text = display,
            modifier = Modifier.testTag(ACTION_CARD_QUESTION_RECORD_LINE_TAG),
            style = lineStyle,
            color = colors.foregroundMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private data class QuestionAnswerGroup(
    val id: String,
    val question: ActionCardSpecDisplayElement.Text?,
    val lines: List<ActionCardSpecDisplayElement.Text>,
    /** The question's description (`d_<id>`, second in its `a_<id>` Stack; slock #17686), kept with the answer. */
    val description: ActionCardSpecDisplayElement.Text? = null,
)

/** Parses a `slock#17489` answered result tree into per-question groups; null for legacy/other shapes. */
private fun ActionCardSpecTree.questionAnswerGroups(): List<QuestionAnswerGroup>? {
    val rootStack = elements[root] as? CardStack ?: return null
    val groups = mutableListOf<QuestionAnswerGroup>()
    for (id in rootStack.children.orEmpty()) {
        when (val node = elements[id]) {
            is ActionCardSpecDisplayElement.Text -> {
                val last = groups.lastOrNull()
                if (last != null && last.question == null) {
                    groups[groups.lastIndex] = last.copy(lines = last.lines + node)
                } else {
                    groups += QuestionAnswerGroup(id = id, question = null, lines = listOf(node))
                }
            }
            is CardStack -> {
                val texts = node.children.orEmpty().map { elements[it] as? ActionCardSpecDisplayElement.Text ?: return null }
                val question = texts.firstOrNull() ?: continue
                // Its description, the Text `d_<id>` of the question whose Stack is `a_<id>` (shared questionAnswersResult).
                val described = id.startsWith("a_") && node.children.orEmpty().getOrNull(1) == "$QUESTION_DESCRIPTION_ROW_PREFIX${id.removePrefix("a_")}"
                groups +=
                    QuestionAnswerGroup(
                        id = id,
                        question = question,
                        lines = texts.drop(if (described) 2 else 1),
                        description = if (described) texts[1] else null,
                    )
            }
            else -> return null
        }
    }
    return groups.takeIf { it.isNotEmpty() }
}

/**
 * An answered question card's open body (web `QuestionCardAnswers`, slock #17489): on a card of
 * several questions, each question's text in hint-label tier (`footnote` Medium `foregroundHint`),
 * its description under it when the record keeps one (as a muted Text, web `CardText` muted; slock
 * #17686: an approval's record says what was approved),
 * 4dp over its answer lines (`callout` `foreground`, only chosen option semibold), 12dp between
 * questions; on one question, the answer lines alone. Falls back to [RaftCardTree] for other shapes.
 */
@Composable
internal fun QuestionCardAnswers(
    tree: ActionCardSpecTree,
    context: RaftCardTreeContext,
    modifier: Modifier = Modifier,
) {
    val groups = remember(tree) { tree.questionAnswerGroups() }
    if (groups == null) {
        RaftCardTree(tree.root, tree.elements, context)
        return
    }
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(
        modifier = modifier.fillMaxWidth().testTag(ACTION_CARD_QUESTION_ANSWERS_TAG),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        groups.forEach { group ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                group.question?.let { question ->
                    RaftText(
                        text = actionCardContentText(question.text, context),
                        modifier = Modifier.testTag(ACTION_CARD_QUESTION_ANSWER_LABEL_TAG),
                        style = typography.footnote.copy(fontWeight = FontWeight.Medium),
                        color = colors.foregroundHint,
                    )
                }
                group.description?.let { description ->
                    RaftText(
                        text = actionCardContentText(description.text, context),
                        style = typography.callout,
                        color = colors.foregroundMuted,
                    )
                }
                group.lines.forEach { line ->
                    RaftText(
                        text = actionCardContentText(line.text, context),
                        style = typography.callout,
                        color = colors.foreground,
                    )
                }
            }
        }
    }
}

/**
 * C (question-card redesign): no card frame. The question in semibold as the message's last line,
 * its description, if any, in full under it (caption, `foreground-hint`, as web's ChoiceFieldControl),
 * a wrap row of outlined buttons (each option, then "Other"), and a small hint line under them.
 * Tapping an option submits it at once (the 1.5 s "Submitted · Undo" of [QuestionUndoableSubmit]);
 * "Other" opens the one-line input for the person's own answer, sent with its own button. A viewer
 * who isn't asked sees the buttons disabled ([canSubmit] false) and "Waiting for Maya to answer".
 * Answered, the buttons give way to one line, "✓ Maya answered **Postgres**" ([answeredLine],
 * [QuestionStatusLine]).
 *
 * A question of one option is a confirm ([isConfirm], slock #14497): its one button, with no Other,
 * is checked once pressed ([ActionCardConfirmButton]) and answers as any option does; an optional
 * one pressed again is taken back. Answered, it gives way to the same one line as any answer.
 * A 422's [serverIssuesTraceId] shows once under its issue ([RaftTraceIdNote]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActionCardQuestionButtonRow(
    question: String,
    inline: ActionCardInlineQuestionForm?,
    values: Map<String, ActionCardFormValue>,
    onValuesChange: (Map<String, ActionCardFormValue>) -> Unit,
    serverIssues: List<ActionCardFormIssue>,
    canSubmit: Boolean,
    submitting: Boolean,
    hint: String?,
    answeredLine: AnnotatedString?,
    error: String?,
    displayLocale: String,
    onSend: (Map<String, ActionCardFormValue>) -> Unit,
    modifier: Modifier = Modifier,
    serverIssuesTraceId: String? = null,
    errorTraceId: String? = null,
    headerTrailing: (@Composable () -> Unit)? = null,
    onWaitingChange: ((Boolean) -> Unit)? = null,
    endedLine: AnnotatedString? = null,
    description: String? = null,
    /** Soft-expired status label ("Expired", slock #18039) shown beside the question while still answerable. */
    statusLabel: String? = null,
    /** Soft-expired note ("No answer within 1 day. It can still be answered, and Scout will get the answer."). */
    pastDeadlineLine: String? = null,
) {
    RaftDesignSystemTheme {
        Column(
            modifier.fillMaxWidth().widthIn(max = RaftMessageActionCardDefaults.MaxWidth),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (statusLabel != null || headerTrailing != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    RaftText(
                        question,
                        modifier = Modifier.weight(1f),
                        style = RaftTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
                        color = RaftTheme.colors.foreground,
                    )
                    if (statusLabel != null) {
                        Row(
                            modifier = Modifier.padding(top = 4.dp).testTag(ACTION_CARD_QUESTION_STATUS_TAG),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RaftStatusDot(variant = RaftStatusVariant.Muted, size = RaftStatusSize.Md)
                            RaftText(
                                text = statusLabel,
                                style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = RaftTheme.colors.foregroundMuted,
                                maxLines = 1,
                            )
                        }
                    }
                    headerTrailing?.invoke()
                }
            } else {
                RaftText(question, style = RaftTheme.typography.body.copy(fontWeight = FontWeight.SemiBold), color = RaftTheme.colors.foreground)
            }
            val field = inline?.fields?.singleOrNull()
            // The question's description ([buttonRowDescription]): under the question, above the buttons (or the
            // answered or ended line), every line, for whoever sees the card (the asked person and everyone else alike).
            if (description != null) RaftFieldDescription(description)
            when {
                answeredLine != null -> QuestionStatusLine(answeredLine, check = true)
                inline != null && field != null ->
                    QuestionButtons(
                        inline = inline,
                        field = field,
                        values = values,
                        onValuesChange = onValuesChange,
                        serverIssues = serverIssues,
                        serverIssuesTraceId = serverIssuesTraceId,
                        canSubmit = canSubmit,
                        submitting = submitting,
                        hint = hint,
                        pastDeadlineLine = pastDeadlineLine,
                        displayLocale = displayLocale,
                        onSend = onSend,
                        onWaitingChange = onWaitingChange,
                    )
                endedLine != null -> QuestionHint(endedLine)
                hint != null -> QuestionHint(hint)
            }
            error?.takeIf { it.isNotBlank() }?.let {
                RaftBanner(description = it, status = RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
                RaftTraceIdNote(errorTraceId)
            }
        }
    }
}

/**
 * A question's one status line where its controls were (raft-design questions.md), on C and B
 * alike: `text-footnote` `foreground-muted`, led by an ink check when it says who answered ([check]).
 * Spans in [text] keep their own style (the answer in bold `foreground`, [questionAnsweredText]).
 */
@Composable
internal fun QuestionStatusLine(text: AnnotatedString, check: Boolean) {
    val colors = RaftTheme.colors
    val style = RaftTheme.typography.footnote
    Row(verticalAlignment = Alignment.Top) {
        if (check) {
            val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
            Box(Modifier.padding(top = ((lineHeight - 16.dp) / 2).coerceAtLeast(0.dp), end = 6.dp)) {
                RaftGlyphIcon(RaftGlyph.Check, size = 16.dp, color = colors.foreground)
            }
        }
        RaftText(text, style = style, color = colors.foregroundMuted)
    }
}

/**
 * "Maya answered **Postgres**": the localized line with the answer in bold body ink
 * (`foreground`), the rest as the line around it.
 */
@Composable
internal fun questionAnsweredText(answerer: String, answer: String): AnnotatedString {
    val line = stringResource(Res.string.action_card_question_answered_by, answerer, answer)
    val at = line.lastIndexOf(answer)
    val bold = SpanStyle(fontWeight = FontWeight.Bold, color = RaftTheme.colors.foreground)
    return buildAnnotatedString {
        append(line)
        if (at >= 0 && answer.isNotEmpty()) addStyle(bold, at, at + answer.length)
    }
}

@Composable
private fun QuestionHint(text: String, modifier: Modifier = Modifier) {
    RaftText(text, modifier = modifier, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
}

@Composable
private fun QuestionHint(text: AnnotatedString, modifier: Modifier = Modifier) {
    RaftText(text, modifier = modifier, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuestionButtons(
    inline: ActionCardInlineQuestionForm,
    field: ActionCardSpecChoiceField,
    values: Map<String, ActionCardFormValue>,
    onValuesChange: (Map<String, ActionCardFormValue>) -> Unit,
    serverIssues: List<ActionCardFormIssue>,
    serverIssuesTraceId: String?,
    canSubmit: Boolean,
    submitting: Boolean,
    hint: String?,
    pastDeadlineLine: String?,
    displayLocale: String,
    onSend: (Map<String, ActionCardFormValue>) -> Unit,
    onWaitingChange: ((Boolean) -> Unit)? = null,
) {
    val undoable = rememberQuestionUndoableSubmit(inline.formId, onSend)
    val scope = rememberCoroutineScope()
    var pickJob by remember(inline.formId) { mutableStateOf<Job?>(null) }
    val latestValues by rememberUpdatedState(values)
    var clientIssues by remember(inline.formId) { mutableStateOf(emptyList<ActionCardFormIssue>()) }
    var pendingShown by remember(inline.formId) { mutableStateOf(false) }
    var focusOther by remember(inline.formId) { mutableStateOf(false) }
    val waiting = undoable.waiting
    val currentOnWaitingChange by rememberUpdatedState(onWaitingChange)
    LaunchedEffect(waiting) { currentOnWaitingChange?.invoke(waiting) }
    DisposableEffect(Unit) { onDispose { currentOnWaitingChange?.invoke(false) } }
    val busy = submitting || waiting
    val value = (values[field.name] as? ActionCardFormValue.Choice) ?: ActionCardFormValue.Choice(emptyList())
    val other = field.other
    val otherChosen = other != null && value.other != null

    val submit = { now: Map<String, ActionCardFormValue> ->
        if (!submitting && !undoable.waiting && canSubmit) {
            if (actionCardFormHasPendingChoice(inline.fields, now)) {
                pendingShown = true
            } else {
                val issues = checkActionCardFormValues(inline.form, now)
                clientIssues = issues
                if (issues.isEmpty()) undoable.start(now)
            }
        }
    }

    val banners = serverIssues.filter { it.field == null || it.field != field.name }.map { renderActionCardMsgText(it.message, displayLocale) }.distinct()
    banners.forEach {
        RaftBanner(description = it, status = RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
    }
    val traceSpot =
        actionCardTraceIdSpot(serverIssuesTraceId, banners.isNotEmpty(), listOf(field.name)) { name ->
            clientIssues.none { it.field == name } && serverIssues.any { it.field == name }
        }
    if (traceSpot == ActionCardTraceIdSpot.UnderBanners) RaftTraceIdNote(serverIssuesTraceId)
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (field.isConfirm) {
            val option = field.options.single()
            val chosen = option.value in value.selected
            ActionCardConfirmButton(
                label = renderActionCardMsgText(option.label, displayLocale),
                chosen = chosen,
                onClick = {
                    if (canSubmit && !busy) {
                        val pressed = field.confirmPressed(value)
                        val next = latestValues + (field.name to (pressed ?: value))
                        clientIssues = emptyList()
                        if (pressed != null) onValuesChange(next)
                        pickJob?.cancel()
                        // Taken back (optional): nothing is sent. Else, as a tapped option: shown checked, then the undoable submit.
                        if (pressed == null || pressed.selected.isNotEmpty()) {
                            pickJob =
                                scope.launch {
                                    delay(QUESTION_CHOICE_PICK_HIGHLIGHT_MS)
                                    submit(next)
                                }
                        }
                    }
                },
                enabled = canSubmit && (!busy || chosen),
                loading = submitting && chosen,
            )
        }
        if (!field.isConfirm) field.options.forEach { option ->
            val chosen = !otherChosen && option.value in value.selected
            RaftButton(
                text = renderActionCardMsgText(option.label, displayLocale),
                onClick = {
                    if (canSubmit && !busy) {
                        val next = latestValues + (field.name to ActionCardFormValue.Choice(listOf(option.value)))
                        clientIssues = emptyList()
                        onValuesChange(next)
                        // Shown chosen for a moment (web CHOICE_PICK_HIGHLIGHT_MS), then the undoable submit.
                        pickJob?.cancel()
                        pickJob =
                            scope.launch {
                                delay(QUESTION_CHOICE_PICK_HIGHLIGHT_MS)
                                submit(next)
                            }
                    }
                },
                variant = RaftButtonVariant.Default,
                // The chosen answer stays readable while it waits for Undo or is sent; the rest wait.
                enabled = canSubmit && (!busy || chosen),
                loading = submitting && chosen,
                wrapLabel = true,
            )
        }
        if (other != null) {
            RaftButton(
                text = questionOtherLabel(other.label, displayLocale),
                onClick = {
                    if (canSubmit && !busy && !otherChosen) {
                        pickJob?.cancel()
                        focusOther = true
                        onValuesChange(latestValues + (field.name to ActionCardFormValue.Choice(emptyList(), value.other.orEmpty())))
                    }
                },
                variant = RaftButtonVariant.Default,
                enabled = canSubmit && (!busy || otherChosen),
                wrapLabel = true,
            )
        }
    }
    if (otherChosen && other != null && canSubmit) {
        ActionCardChoiceOtherInput(
            text = value.other.orEmpty(),
            onTextChange = {
                clientIssues = emptyList()
                onValuesChange(latestValues + (field.name to ActionCardFormValue.Choice(emptyList(), it)))
            },
            maxLength = other.maxLength,
            placeholder = other.placeholder?.let { renderActionCardMsgText(it, displayLocale) } ?: stringResource(Res.string.action_card_question_other_placeholder),
            focus = focusOther,
            onFocusHandled = { focusOther = false },
            onEnter = { submit(latestValues) },
        )
        if (!waiting) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                RaftButton(
                    text = renderActionCardMsgText(inline.form.submitLabel, displayLocale),
                    onClick = { submit(latestValues) },
                    variant = RaftButtonVariant.Default,
                    enabled = !busy,
                    loading = submitting,
                )
            }
        }
    }
    val issue = clientIssues.firstOrNull { it.field == field.name } ?: serverIssues.firstOrNull { it.field == field.name }
    val pending = if (pendingShown && issue == null && canSubmit) actionCardChoicePending(value) else null
    when {
        issue != null -> {
            RaftText(renderActionCardMsgText(issue.message, displayLocale), style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold), color = RaftTheme.colors.dangerStrong)
            if (traceSpot == ActionCardTraceIdSpot.UnderField(field.name)) RaftTraceIdNote(serverIssuesTraceId)
        }
        pending != null ->
            RaftText(
                stringResource(if (pending == ActionCardChoicePending.Write) Res.string.action_card_question_write_first else Res.string.action_card_question_choose_first),
                style = RaftTheme.typography.caption,
                color = RaftTheme.colors.foregroundHint,
            )
    }
    if ((waiting || submitting) && canSubmit) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RaftText(stringResource(Res.string.action_card_question_submitted), style = RaftTheme.typography.callout, color = RaftTheme.colors.foregroundMuted)
            if (waiting) {
                RaftButton(text = stringResource(Res.string.action_card_question_undo), onClick = { undoable.undo() }, size = RaftButtonSize.Compact)
            }
        }
    } else {
        if (hint != null) QuestionHint(hint)
        if (pastDeadlineLine != null) QuestionHint(pastDeadlineLine, modifier = Modifier.testTag(ACTION_CARD_QUESTION_PAST_DEADLINE_TAG))
    }
}

/** The default wait of a question card (shared `QUESTION_ASK_LIMITS.expiresInMinutes.default`, 7 days). */
internal const val QUESTION_DEFAULT_EXPIRES_IN_MINUTES: Int = 10_080

/** How long a question card waited, in the largest whole unit (web `formatQuestionWait`): 3 days, 12 hours, 90 minutes. */
internal sealed interface QuestionWait {
    data class Days(val days: Int) : QuestionWait

    data class Hours(val hours: Int) : QuestionWait

    data class Minutes(val minutes: Int) : QuestionWait
}

/** [minutes] (`expiresInMinutes`; null or not positive: the default 7 days) in its largest whole unit. */
internal fun questionWait(minutes: Int?): QuestionWait {
    val wait = minutes?.takeIf { it > 0 } ?: QUESTION_DEFAULT_EXPIRES_IN_MINUTES
    return when {
        wait % 1_440 == 0 -> QuestionWait.Days(wait / 1_440)
        wait % 60 == 0 -> QuestionWait.Hours(wait / 60)
        else -> QuestionWait.Minutes(wait)
    }
}

@Composable
internal fun questionWaitText(wait: QuestionWait): String =
    when (wait) {
        is QuestionWait.Days ->
            if (wait.days == 1) stringResource(Res.string.action_card_question_wait_days_one, wait.days) else stringResource(Res.string.action_card_question_wait_days_other, wait.days)
        is QuestionWait.Hours ->
            if (wait.hours == 1) stringResource(Res.string.action_card_question_wait_hours_one, wait.hours) else stringResource(Res.string.action_card_question_wait_hours_other, wait.hours)
        is QuestionWait.Minutes ->
            if (wait.minutes == 1) stringResource(Res.string.action_card_question_wait_minutes_one, wait.minutes) else stringResource(Res.string.action_card_question_wait_minutes_other, wait.minutes)
    }

/**
 * "Handled via Mei Lin's message." (web `QuestionCardEndedLine` for `handledBy`, slock #17265):
 * when [onOpenMessage] is provided, the localized message phrase is a strong inline text link
 * ([raftSentenceWithLink]); otherwise it renders as plain text without a link.
 */
@Composable
internal fun questionHandledLine(
    person: String,
    onOpenMessage: (() -> Unit)? = null,
): AnnotatedString {
    val linkText = stringResource(Res.string.action_card_question_handled_line_link, person)
    if (onOpenMessage == null) {
        return AnnotatedString(stringResource(Res.string.action_card_question_handled_line, linkText))
    }
    val sentence = stringResource(Res.string.action_card_question_handled_line, RAFT_LINK_SLOT)
    return raftSentenceWithLink(sentence, linkText, onClick = onOpenMessage)
}

/**
 * The one line an ended question card says where its question or options were (web
 * `QuestionCardEndedLine`, raft-design "When it ends unanswered"): closed by a person,
 * "Mei closed this question."; withdrawn as handled by a person's message, "Handled via Mei's
 * message." (linked when [onOpenHandledBy] is available, slock #17265); withdrawn, "Scout withdrew
 * these questions."; expired, "Mei didn't answer within 3 days. Scout was told." ([addressee]
 * null: asked of anyone, "Nobody answered within …"). Null for a card that hasn't ended or ended
 * in an unknown state.
 */
@Composable
internal fun ThreadActionCard.questionEndedLine(
    asker: String,
    addressee: String?,
    questionCount: Int,
    closer: String? = null,
    handler: String? = null,
    onOpenHandledBy: (() -> Unit)? = null,
): AnnotatedString? =
    when {
        isClosed -> {
            val by = closer?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.action_card_question_someone)
            AnnotatedString(stringResource(Res.string.action_card_question_closed_line, by))
        }
        isHandled -> {
            val by = handler?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.action_card_question_someone)
            questionHandledLine(by, onOpenHandledBy)
        }
        isWithdrawn ->
            AnnotatedString(
                if (questionCount == 1) {
                    stringResource(Res.string.action_card_question_withdrawn_line_one, asker)
                } else {
                    stringResource(Res.string.action_card_question_withdrawn_line_other, asker)
                },
            )
        isExpired -> {
            val duration = questionWaitText(questionWait(questionExpiresInMinutes))
            AnnotatedString(
                if (addressee != null) {
                    stringResource(Res.string.action_card_question_expired_line, addressee, duration, asker)
                } else {
                    stringResource(Res.string.action_card_question_expired_line_anyone, duration, asker)
                },
            )
        }
        else -> null
    }
