package build.raft.designsystem.components

import build.raft.designsystem.focus.raftReportsFocusToAutofocusGuard
import build.raft.designsystem.gesture.raftKeepsBackSwipe
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.layout
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.RaftStrings
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiThemeColors

/** raft-ui Input / InputGroup / Textarea box metrics. */
object RaftTextFieldDefaults {
    /**
     * `h-control`: an input (and an input group) is 44dp tall for a finger. With a mouse or
     * trackpad in use ([build.raft.designsystem.theme.RaftPointerInput.Fine]) it is 34dp: the
     * field reads [RaftTheme.controls]`.height`; this is the touch value.
     */
    val Height: Dp = 44.dp

    /** [RaftTextFieldSize.Md] with a finger: `h-8`, a [RaftPickerTriggerButton]'s height (the 34dp control height under a mouse or trackpad). */
    val HeightMd: Dp = 32.dp

    /** `min-h-24`: a textarea is never shorter than 96dp. */
    val TextareaMinHeight: Dp = 96.dp

    /** An icon in an input-group addon (`size-4.5`). */
    val AddonIconSize: Dp = 18.dp

    /**
     * `--control-embedded-size`: a chip or a button embedded in a field, the field's height
     * less [EmbeddedInset] above and below, so the field keeps its height. 32dp for a finger,
     * 22dp for a mouse or trackpad (the 34 control less 6 + 6): the components read [RaftTheme.controls]`.embeddedSize`;
     * this is the touch value.
     */
    val EmbeddedControlSize: Dp = 32.dp

    /** `--control-embedded-inset`: how far an embedded chip or button sits inside the field's outer edge, and from its sibling. */
    val EmbeddedInset: Dp = 6.dp

    /**
     * Keyboard options for a single-line field that holds a name or an identifier (an agent,
     * channel or server name, a slug, a key, a model ID): autocorrect off. Pass it as
     * `keyboardOptions`, or `.copy(...)` it to add a keyboard type or an IME action.
     *
     * Besides not "fixing" identifiers, this works around an iOS crash in dialogs:
     * CMP-10674 (https://youtrack.jetbrains.com/issue/CMP-10674). When a tap lands while UIKit
     * holds an uncommitted autocorrect / inline-prediction candidate, UIKit commits it inside
     * Compose's touch flush, and `FlushCoroutineDispatcher.flush()` re-enters and runs tasks
     * twice. With autocorrect off there is no candidate to commit. A mitigation only (CJK IME
     * composition can still hit it); drop this reason once CMP ships the fix.
     */
    val NoAutoCorrectKeyboardOptions: KeyboardOptions = KeyboardOptions(autoCorrectEnabled = false)
}

/**
 * raft-ui InputGroupAddon `variant` for a [RaftTextField]'s text addons (`prefix`, `suffix`).
 */
enum class RaftTextFieldAddonVariant {
    /** A light mark inside the field: the text 2dp from the value (a search `/`, a unit). */
    Default,

    /**
     * Part of the value's structure (a protocol, a domain, a slug's `/`, the handle's `@`): a
     * `fill-muted` cell, `px-3`, behind a 1dp `line-hairline` divider; the value keeps its 12dp.
     * For a field with no icon addon on that side.
     */
    Container,
}

/**
 * raft-ui 0.78 InputGroup `size`: [Lg] (the default) is `h-control`, 44dp for a finger and the
 * pointer's control height under a mouse; [Md] is `h-8`, 32dp, the height of a
 * [RaftPickerTriggerButton] and a `md` Button, for a field that sits in a toolbar row beside
 * them (web Artifacts home's phone search beside its sort). A minimum either way, so a large
 * font scale still grows the box.
 */
enum class RaftTextFieldSize {
    Lg,
    Md,
}

/** Resolved colours of a field box (input, input group, textarea) in one state. */
internal data class RaftFieldBoxLook(
    val fill: Color,
    /** The 1dp `line-field` border, always drawn (Input: "Always draw the ink border"). */
    val border: Color,
    val text: Color,
    val placeholder: Color,
    /** Addon icons and text (`--ig-addon-fg` / `--ig-text-fg`). */
    val addon: Color,
)

/**
 * input.recipe.ts / input-group.tsx / textarea.tsx: `layer-card` with a 1dp `line-field`
 * border; invalid turns the border `danger-strong` and changes nothing else; disabled is
 * `fill-muted`, a `line-hairline` border and `foreground-disabled` type. Disabled wins
 * over invalid: nobody can fix a disabled field. [readOnly] (page hand-off item 5, the
 * read-only field) is `fill-muted` with a `line-hairline` border and `foreground-muted`
 * type: readable, plainly not editable.
 */
internal fun raftFieldBoxLook(enabled: Boolean, invalid: Boolean, colors: RaftUiThemeColors, readOnly: Boolean = false): RaftFieldBoxLook =
    if (enabled && readOnly) {
        RaftFieldBoxLook(
            fill = colors.fillMuted,
            border = colors.lineHairline,
            text = colors.foregroundMuted,
            placeholder = colors.foregroundHint,
            addon = colors.foregroundHint,
        )
    } else if (!enabled) {
        RaftFieldBoxLook(
            fill = colors.fillMuted,
            border = colors.lineHairline,
            text = colors.foregroundDisabled,
            placeholder = colors.foregroundDisabled,
            addon = colors.foregroundDisabled,
        )
    } else {
        RaftFieldBoxLook(
            fill = colors.layerCard,
            border = if (invalid) colors.dangerStrong else colors.lineStrong,
            text = colors.foreground,
            placeholder = colors.foregroundHint,
            addon = colors.foregroundHint,
        )
    }

/**
 * raft-ui 0.8.0 Input, and InputGroup when it has addons: one line of text in a 44dp box,
 * a 1dp `line-field` border on `layer-card`, control radius, 12dp side padding and
 * the field type (`text-field`, 16/24 regular).
 *
 * Controlled: show [value] and update it from [onValueChange]. The editor itself edits a
 * [TextFieldState] kept in step with [value] ([rememberRaftTextFieldState]), so the IME is never
 * handed a stale value (iOS marked text survives, task #69).
 *
 * - [placeholder]: an example value ("Wug") in `foreground-hint`, never the label. Put
 *   the field in a [RaftField] for its label and help text.
 * - Focus: the focus ring (2dp gap, 2dp `line-strong`) outside the border, on any focus,
 *   a tap included (`focus:shadow-focus`, not `focus-visible`). The border stays. Its focus
 *   is reported to its window's [build.raft.designsystem.focus.RaftAutofocusGuard]
 *   ([build.raft.designsystem.focus.LocalRaftAutofocusGuard]), so an automatic focus request (the
 *   composer when a conversation opens in that window) never takes it.
 * - [invalid]: a `danger-strong` border (`data-invalid`), no ring of its own. Inside a
 *   [RaftField] with an error it defaults to true.
 * - [enabled] = false: `fill-muted`, `line-hairline` border, `foreground-disabled` text
 *   and placeholder. Disabled wins over invalid.
 * - [readOnly]: `fill-muted`, `line-hairline` border, `foreground-muted` text; still
 *   focusable and selectable.
 * - A value too long for the field scrolls while people type in it, and otherwise ends in an
 *   ellipsis (raft-ui 0.120.11, raft-design Forms > Long values in fields). While it is cut off,
 *   a mouse over it shows the whole value in a [RaftTooltip] (the web's `title`), never for a
 *   password or any field whose text is masked. Screen readers always get the whole value.
 * - Inside a [RaftField], screen readers read it by the field's label, and its error.
 *
 * InputGroup: the addons sit inside the border and the focus ring goes round the whole
 * group. [leading] / [trailing] take an 18dp icon in `foreground-hint` ([trailing] may be a
 * wider [RaftKbd] key hint, kept 18dp tall)
 * ([LocalRaftContentColor]), 12dp from the edge and 8dp from the text. [prefix] /
 * [suffix] take fixed text (a `/`, a domain, a unit) in Space Mono `text-mono-code`,
 * `foreground-hint`, 2dp from the text; [addonVariant] [RaftTextFieldAddonVariant.Container] sets
 * them in a `fill-muted` cell behind a hairline divider instead (InputGroupAddon `variant="container"`).
 *
 * [trailingAction] is InputGroup's button addon at the very end: a [RaftTextFieldAction]
 * (show the password, copy) or [RaftTextFieldClearAction] (show it once there is text). It
 * is embedded in the field (raft-design Shape > Inside a frame): 32dp, 6dp inside the field's
 * outer edge on every side, after any [suffix] or [trailing] icon.
 *
 * [leadingAction] is the same button addon at the very start (InputGroup `inline-start` with a
 * button, e.g. the web's sidebar section emoji picker): 6dp inside the start edge, the text
 * 4dp after it, before any [leading] icon or [prefix].
 */
@Composable
fun RaftTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    readOnly: Boolean = false,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    prefix: String? = null,
    suffix: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    interactionSource: MutableInteractionSource? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    leadingAction: (@Composable () -> Unit)? = null,
    addonVariant: RaftTextFieldAddonVariant = RaftTextFieldAddonVariant.Default,
    size: RaftTextFieldSize = RaftTextFieldSize.Lg,
) {
    RaftTextField(
        state = rememberRaftTextFieldState(value, onValueChange, traceName = "RaftTextField"),
        modifier = modifier,
        placeholder = placeholder,
        enabled = enabled,
        readOnly = readOnly,
        invalid = invalid,
        leading = leading,
        trailing = trailing,
        prefix = prefix,
        suffix = suffix,
        keyboardOptions = keyboardOptions,
        onKeyboardAction = keyboardActions.toRaftKeyboardActionHandler(keyboardOptions.imeAction),
        outputTransformation = visualTransformation.toRaftOutputTransformation(),
        interactionSource = interactionSource,
        trailingAction = trailingAction,
        leadingAction = leadingAction,
        addonVariant = addonVariant,
        size = size,
    )
}

/** [RaftTextField] on a [TextFieldValue], for callers that own the selection and composition. */
@Composable
fun RaftTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    readOnly: Boolean = false,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    prefix: String? = null,
    suffix: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    interactionSource: MutableInteractionSource? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    leadingAction: (@Composable () -> Unit)? = null,
    addonVariant: RaftTextFieldAddonVariant = RaftTextFieldAddonVariant.Default,
    size: RaftTextFieldSize = RaftTextFieldSize.Lg,
) {
    RaftTextField(
        state = rememberRaftTextFieldState(value, onValueChange, traceName = "RaftTextField"),
        modifier = modifier,
        placeholder = placeholder,
        enabled = enabled,
        readOnly = readOnly,
        invalid = invalid,
        leading = leading,
        trailing = trailing,
        prefix = prefix,
        suffix = suffix,
        keyboardOptions = keyboardOptions,
        onKeyboardAction = keyboardActions.toRaftKeyboardActionHandler(keyboardOptions.imeAction),
        outputTransformation = visualTransformation.toRaftOutputTransformation(),
        interactionSource = interactionSource,
        trailingAction = trailingAction,
        leadingAction = leadingAction,
        addonVariant = addonVariant,
        size = size,
    )
}

/**
 * [RaftTextField] on a [TextFieldState] the caller holds: the state-based editor without a
 * controlled-value bridge. [outputTransformation] changes what is shown, not the state (a
 * password mask).
 */
@Composable
fun RaftTextField(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    readOnly: Boolean = false,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    prefix: String? = null,
    suffix: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
    outputTransformation: OutputTransformation? = null,
    interactionSource: MutableInteractionSource? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    leadingAction: (@Composable () -> Unit)? = null,
    addonVariant: RaftTextFieldAddonVariant = RaftTextFieldAddonVariant.Default,
    size: RaftTextFieldSize = RaftTextFieldSize.Lg,
) {
    RaftTextFieldBox(
        state = state,
        modifier = modifier,
        placeholder = placeholder,
        enabled = enabled,
        readOnly = readOnly,
        invalid = invalid,
        leading = leading,
        trailing = trailing,
        prefix = prefix,
        suffix = suffix,
        keyboardOptions = keyboardOptions,
        onKeyboardAction = onKeyboardAction,
        outputTransformation = outputTransformation,
        interactionSource = interactionSource,
        trailingAction = trailingAction,
        leadingAction = leadingAction,
        addonVariant = addonVariant,
        size = size,
    )
}

/**
 * The [RaftTextField] on a [TextFieldState], with what only the design system's own controls
 * set: [toolbar] is a field in a toolbar row among picker triggers and `md` buttons
 * ([RaftFitToolbar]'s search). It takes their type, `text-control` (14/22 with a finger, 13/18
 * with a mouse), not the field's 16/24, and at rest their 1dp `line-seam` outline drawn inside
 * the box instead of the 1.5dp `line-field` border, which it takes only while it has focus
 * (any focus, a tap included), so a resting search no longer looks focused beside them.
 * Invalid and disabled keep the field's own border.
 */
@Composable
internal fun RaftTextFieldBox(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    readOnly: Boolean = false,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    prefix: String? = null,
    suffix: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
    outputTransformation: OutputTransformation? = null,
    interactionSource: MutableInteractionSource? = null,
    trailingAction: (@Composable () -> Unit)? = null,
    leadingAction: (@Composable () -> Unit)? = null,
    addonVariant: RaftTextFieldAddonVariant = RaftTextFieldAddonVariant.Default,
    size: RaftTextFieldSize = RaftTextFieldSize.Lg,
    toolbar: Boolean = false,
) {
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val look = raftFieldBoxLook(enabled, invalid, RaftTheme.colors, readOnly)
    val isFocused = raftIsFocused(source)
    val focused = enabled && isFocused
    val field = LocalRaftFieldState.current
    val name = raftFieldSpokenName(field.label, field.required)
    val longValue = rememberRaftLongValue()
    // A read-only value stays cut off while focused, as on the web, until people select in it.
    val resting = !focused || (readOnly && state.selection.collapsed)
    RaftLongValueFromItsStart(longValue.scroll, state, resting)
    val masked = outputTransformation != null || keyboardOptions.keyboardType.isRaftPassword()
    BasicTextField(
        state = state,
        // Focused: cursor and selection drags (and single-line scrolling) keep the drag.
        // Its focus keeps an automatic focus request (the composer on open) away (RaftAutofocusGuard).
        modifier =
            modifier
                .raftKeepsBackSwipe(focused)
                .raftFieldSemantics(name, invalid, enabled, field.error)
                .raftReportsFocusToAutofocusGuard(),
        enabled = enabled,
        readOnly = readOnly,
        inputTransformation = rememberRaftTextInputTraceTransformation("RaftTextField"),
        textStyle = raftFieldTextStyle(look.text, toolbar),
        keyboardOptions = keyboardOptions.withRaftNativeTextInput(LocalRaftUseNativeTextInput.current),
        onKeyboardAction = onKeyboardAction,
        lineLimits = TextFieldLineLimits.SingleLine,
        onTextLayout = longValue.onTextLayout,
        interactionSource = source,
        cursorBrush = SolidColor(RaftTheme.colors.foreground),
        outputTransformation = outputTransformation,
        scrollState = longValue.scroll,
        decorator = { inner ->
            RaftInputBox(
                look,
                focused,
                state.text.isEmpty(),
                placeholder,
                leading,
                trailing,
                prefix,
                suffix,
                trailingAction,
                leadingAction,
                addonVariant,
                inner = { Box(Modifier.raftCutOffValue(longValue, resting, look.text)) { inner() } },
                size = size,
                toolbar = toolbar,
                title = if (resting && !masked && longValue.cutOff) raftLongValueTitle(state.text) else null,
            )
        },
    )
}

/**
 * What a one-line field knows about a value that may not fit it: how far the editor has
 * scrolled, and the layout of the text it shows (the mask, for a password).
 */
private class RaftLongValue(val scroll: ScrollState, val measurer: TextMeasurer) {
    /** Read while drawing only, so a new layout redraws the value and recomposes nothing. */
    var layout by mutableStateOf<(() -> TextLayoutResult?)?>(null)
        private set

    val onTextLayout: Density.(getResult: () -> TextLayoutResult?) -> Unit = { layout = it }

    /** The value is wider than the field. Before the first layout the range is [Int.MAX_VALUE]. */
    val overflows: Boolean get() = scroll.maxValue in 1 until Int.MAX_VALUE

    /** [overflows], and seen from its start: an unfocused value people dragged along shows what they dragged to. */
    val cutOff by derivedStateOf { overflows && scroll.value == 0 }
}

@Composable
private fun rememberRaftLongValue(): RaftLongValue {
    val scroll = rememberScrollState()
    val measurer = rememberTextMeasurer(cacheSize = 1)
    return remember(scroll, measurer) { RaftLongValue(scroll, measurer) }
}

/**
 * While [resting], takes the editor back to the start of its value, as a browser does on blur:
 * the editor itself stays where the caret left it, and a tap would then land on other text than
 * the one it shows. Again for a new value, which the editor follows to its caret.
 */
@Composable
private fun RaftLongValueFromItsStart(scroll: ScrollState, state: TextFieldState, resting: Boolean) {
    LaunchedEffect(scroll, state, resting) {
        if (!resting) return@LaunchedEffect
        snapshotFlow { state.text.toString() to scroll.maxValue }.collect { scroll.dispatchRawDelta(-scroll.value.toFloat()) }
    }
}

/**
 * Draws the value with an ellipsis at its end in place of the editor's clipped line, while it is
 * [resting] and [RaftLongValue.cutOff]. Only the drawing changes: the editor keeps its text, its
 * semantics and its gestures.
 */
private fun Modifier.raftCutOffValue(value: RaftLongValue, resting: Boolean, color: Color): Modifier =
    drawWithCache {
        val full = if (resting && value.cutOff) value.layout?.invoke() else null
        if (full == null) {
            onDrawWithContent { drawContent() }
        } else {
            val cut =
                value.measurer.measure(
                    text = full.layoutInput.text,
                    style = full.layoutInput.style,
                    overflow = TextOverflow.Ellipsis,
                    softWrap = false,
                    maxLines = 1,
                    constraints = Constraints(maxWidth = size.width.toInt()),
                    layoutDirection = full.layoutInput.layoutDirection,
                    density = full.layoutInput.density,
                )
            onDrawWithContent { drawText(cut, color = color) }
        }
    }

/** A field for a secret, also while its text is shown: its value never goes into a tooltip. */
private fun KeyboardType.isRaftPassword(): Boolean = this == KeyboardType.Password || this == KeyboardType.NumberPassword

/** A tooltip for a pasted page of text would cover the window: this much of it tells what it is. */
private const val RaftLongValueTitleLimit = 500

/** The tooltip of a cut-off value: the value; null when it is blank. */
internal fun raftLongValueTitle(text: CharSequence): String? =
    when {
        text.isBlank() -> null
        text.length > RaftLongValueTitleLimit -> text.take(RaftLongValueTitleLimit).toString() + "…"
        else -> text.toString()
    }

/**
 * raft-ui 0.8.0 Textarea: several lines of text in the input's box, at least [minHeight]
 * (96dp) tall, 10dp / 12dp padding. It grows with its content up to [maxHeight], then
 * scrolls inside. States are the input's ([RaftTextField]), focus ring included.
 *
 * [limit] adds the [RaftTextareaCounter] under the box at its end (TextareaGroup, 6dp
 * gap). Typing is never cut off at the limit, so the counter can show the text is over.
 *
 * [modifier] goes on the whole group (box and counter); [inputModifier] on the text field
 * itself, for what must reach the editor: a `focusRequester`, `onFocusChanged`, IME and
 * keyboard handling.
 */
@Composable
fun RaftTextarea(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    readOnly: Boolean = false,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    limit: Int? = null,
    minHeight: Dp = RaftTextFieldDefaults.TextareaMinHeight,
    maxHeight: Dp = Dp.Infinity,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    interactionSource: MutableInteractionSource? = null,
    inputModifier: Modifier = Modifier,
) {
    RaftTextarea(
        state = rememberRaftTextFieldState(value, onValueChange, traceName = "RaftTextarea"),
        modifier = modifier,
        placeholder = placeholder,
        enabled = enabled,
        readOnly = readOnly,
        invalid = invalid,
        limit = limit,
        minHeight = minHeight,
        maxHeight = maxHeight,
        keyboardOptions = keyboardOptions,
        onKeyboardAction = keyboardActions.toRaftKeyboardActionHandler(keyboardOptions.imeAction),
        interactionSource = interactionSource,
        inputModifier = inputModifier,
    )
}

/**
 * [RaftTextarea] on a [TextFieldValue], for callers that own the selection and composition
 * (a mention or emoji picker inserting at the caret). The counter counts the text.
 */
@Composable
fun RaftTextarea(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    readOnly: Boolean = false,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    limit: Int? = null,
    minHeight: Dp = RaftTextFieldDefaults.TextareaMinHeight,
    maxHeight: Dp = Dp.Infinity,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    interactionSource: MutableInteractionSource? = null,
    inputModifier: Modifier = Modifier,
) {
    RaftTextarea(
        state = rememberRaftTextFieldState(value, onValueChange, traceName = "RaftTextarea"),
        modifier = modifier,
        placeholder = placeholder,
        enabled = enabled,
        readOnly = readOnly,
        invalid = invalid,
        limit = limit,
        minHeight = minHeight,
        maxHeight = maxHeight,
        keyboardOptions = keyboardOptions,
        onKeyboardAction = keyboardActions.toRaftKeyboardActionHandler(keyboardOptions.imeAction),
        interactionSource = interactionSource,
        inputModifier = inputModifier,
    )
}

/** [RaftTextarea] on a [TextFieldState] the caller holds. The counter counts the state's text. */
@Composable
fun RaftTextarea(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    readOnly: Boolean = false,
    invalid: Boolean = LocalRaftFieldState.current.invalid,
    limit: Int? = null,
    minHeight: Dp = RaftTextFieldDefaults.TextareaMinHeight,
    maxHeight: Dp = Dp.Infinity,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
    interactionSource: MutableInteractionSource? = null,
    inputModifier: Modifier = Modifier,
) {
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val look = raftFieldBoxLook(enabled, invalid, RaftTheme.colors, readOnly)
    val isFocused = raftIsFocused(source)
    val focused = enabled && isFocused
    val field = LocalRaftFieldState.current
    val name = raftFieldSpokenName(field.label, field.required)
    RaftTextareaGroup(modifier, count = state.text.length, limit = limit, invalid = invalid && enabled) {
        BasicTextField(
            state = state,
            modifier =
                inputModifier
                    .fillMaxWidth()
                    .heightIn(min = minHeight, max = maxHeight)
                    // Focused: cursor and selection drags keep the drag from the host back swipe.
                    .raftKeepsBackSwipe(focused)
                    .raftFieldSemantics(name, invalid, enabled, field.error)
                    .raftReportsFocusToAutofocusGuard(),
            enabled = enabled,
            readOnly = readOnly,
            inputTransformation = rememberRaftTextInputTraceTransformation("RaftTextarea"),
            textStyle = raftFieldTextStyle(look.text),
            keyboardOptions = keyboardOptions.withRaftNativeTextInput(LocalRaftUseNativeTextInput.current),
            onKeyboardAction = onKeyboardAction,
            lineLimits = TextFieldLineLimits.MultiLine(),
            interactionSource = source,
            cursorBrush = SolidColor(RaftTheme.colors.foreground),
            decorator = { inner -> RaftTextareaBox(look, focused, minHeight, state.text.isEmpty(), placeholder, inner) },
        )
    }
}

/** TextareaGroup: the textarea, then its counter at the end 6dp under it when there is a [limit]. */
@Composable
private fun RaftTextareaGroup(
    modifier: Modifier,
    count: Int,
    limit: Int?,
    invalid: Boolean,
    textarea: @Composable () -> Unit,
) {
    Column(modifier, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        textarea()
        if (limit != null) {
            RaftTextareaCounter(count = count, limit = limit, invalid = invalid)
        }
    }
}

/** The textarea's box round the editor: field chrome, `py-2.5 px-3`, the placeholder. */
@Composable
private fun RaftTextareaBox(
    look: RaftFieldBoxLook,
    focused: Boolean,
    minHeight: Dp,
    showPlaceholder: Boolean,
    placeholder: String?,
    inner: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight)
            .raftFieldChrome(look, focused, RaftTheme.controls.controlRadius)
            // CSS `py-2.5 px-3` sit inside the 1dp border.
            .padding(horizontal = 12.dp + RaftStroke.Field, vertical = 10.dp + RaftStroke.Field),
    ) {
        if (showPlaceholder && placeholder != null) {
            RaftText(placeholder, style = raftFieldTextStyle(look.placeholder))
        }
        inner()
    }
}

/**
 * raft-ui `TextareaCounter`: "[count]/[limit]" in Space Mono `text-mono-meta`, tabular,
 * `foreground-hint`; bold `danger-strong` once over the limit or when the field is [invalid].
 */
@Composable
fun RaftTextareaCounter(count: Int, limit: Int, modifier: Modifier = Modifier, invalid: Boolean = false) {
    val alarm = raftCounterAlarm(count, limit, invalid)
    val colors = RaftTheme.colors
    RaftText(
        text = "$count/$limit",
        modifier = modifier,
        style =
            RaftTheme.typography.monoMeta.copy(
                fontWeight = if (alarm) FontWeight.Bold else FontWeight.Normal,
                fontFeatureSettings = "tnum",
            ),
        color = if (alarm) colors.dangerStrong else colors.foregroundHint,
        maxLines = 1,
    )
}

/** The counter turns red past the limit (not at it) or inside an invalid field. */
internal fun raftCounterAlarm(count: Int, limit: Int, invalid: Boolean): Boolean = count > limit || invalid

/**
 * `text-field font-field`: raft-ui `--field-*`, 16/24 regular ([RaftTypography.field]); a
 * [toolbar] field ([RaftTextFieldBox]) takes its neighbours' `text-control` ([RaftTypography.control]).
 */
@Composable
private fun raftFieldTextStyle(color: Color, toolbar: Boolean = false): TextStyle =
    (if (toolbar) RaftTheme.typography.control else RaftTheme.typography.field).copy(color = color)

/**
 * The field box: focus ring outside, fill, and the 1dp `line-field` border inside. A tap
 * focuses a text field but draws no ring (the caret marks it); the ring shows after keyboard
 * navigation only (raft-ui 0.9.6 input modality, raft-design States > Focus).
 *
 * [radius]: `--control-radius` (10, 8 under a fine pointer) for a field at the control height
 * and a textarea (input.recipe.ts, textarea.tsx, input-group.tsx); the `md` input group keeps
 * `rounded-control` (8).
 */
@Composable
private fun Modifier.raftFieldChrome(look: RaftFieldBoxLook, focused: Boolean, radius: Dp, toolbar: Boolean = false): Modifier {
    val shape = RoundedCornerShape(radius)
    val keyboardMode = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val focusedPreview = LocalRaftFocusedPreview.current
    val ring = focused && (keyboardMode || focusedPreview)
    // A toolbar field at rest wears its neighbours' 1dp `line-seam` outline (picker-trigger-button
    // `inset-ring-line-seam`); focus, an invalid value or a disabled state keep the field's own border.
    val colors = RaftTheme.colors
    val resting = toolbar && !focused && look.border == colors.lineStrong
    return this
        .raftFocusRing(ring, radius, colors)
        .background(look.fill, shape)
        .then(
            if (resting) {
                Modifier.border(RaftStroke.Hairline, colors.lineSeam, shape)
            } else {
                Modifier.border(RaftStroke.Field, look.border, shape)
            },
        )
}

@Composable
private fun RaftInputBox(
    look: RaftFieldBoxLook,
    focused: Boolean,
    showPlaceholder: Boolean,
    placeholder: String?,
    leading: (@Composable () -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    prefix: String?,
    suffix: String?,
    trailingAction: (@Composable () -> Unit)?,
    leadingAction: (@Composable () -> Unit)?,
    addonVariant: RaftTextFieldAddonVariant,
    inner: @Composable () -> Unit,
    size: RaftTextFieldSize = RaftTextFieldSize.Lg,
    toolbar: Boolean = false,
    title: String? = null,
) {
    // input-group.tsx: an addon is `px-3`, trimmed to 8dp (icon) / 2dp (text) on the
    // control's side, and the control drops its own padding on that side. All of it sits
    // inside the border. A button addon at the end is embedded in the field: 6dp inside its
    // outer edge (`--control-embedded-inset`), so the 32dp button leaves 6dp above and below too.
    val edge = 12.dp + RaftStroke.Field
    val actionEdge = RaftTextFieldDefaults.EmbeddedInset
    val hasAction = trailingAction != null
    // Before a button addon, the addons on its side end 4dp from it.
    val endEdge = if (hasAction) 4.dp else edge
    // After a button addon at the start, the same 4dp mirrored.
    val startEdge = if (leadingAction != null) 4.dp else edge
    val hasStart = leading != null || prefix != null || leadingAction != null
    val hasEnd = trailing != null || suffix != null || hasAction
    val container = addonVariant == RaftTextFieldAddonVariant.Container
    // `lg`: `rounded-(--control-radius)`; `md`: `rounded-control` at every pointer (input-group.tsx).
    val radius = if (size == RaftTextFieldSize.Md) RaftRadius.Control else RaftTheme.controls.controlRadius
    val prefixCell = container && prefix != null
    val suffixCell = container && suffix != null
    Row(
        Modifier
            .fillMaxWidth()
            // A minimum, so text at a large font scale grows the box instead of clipping.
            // `md`: `h-8`, and `md:pointer-fine:h-control` (34) under a mouse or trackpad (raft-ui 0.94).
            .heightIn(min = if (size == RaftTextFieldSize.Md) RaftTheme.controls.rowHeight ?: RaftTextFieldDefaults.HeightMd else RaftTheme.controls.height)
            // A container cell runs the box's full height (`self-stretch`).
            .then(if (container) Modifier.height(IntrinsicSize.Min) else Modifier)
            .raftFieldChrome(look, focused, radius, toolbar)
            // Its fill stays inside the rounded corners; the ring and border are drawn outside the clip.
            .then(if (container) Modifier.clip(RoundedCornerShape(radius)) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingAction != null) {
            Box(
                Modifier.padding(start = actionEdge, end = if (leading != null || prefix != null) 0.dp else 4.dp),
                contentAlignment = Alignment.Center,
            ) { leadingAction() }
        }
        CompositionLocalProvider(LocalRaftContentColor provides look.addon) {
            if (leading != null) {
                Box(
                    Modifier.padding(start = startEdge, end = if (prefix != null) 0.dp else 8.dp).size(RaftTextFieldDefaults.AddonIconSize),
                    contentAlignment = Alignment.Center,
                ) { leading() }
            }
            if (prefix != null && prefixCell) {
                RaftTextFieldAddonCell(prefix, look, start = if (leading != null) 12.dp else startEdge, end = 12.dp)
                RaftTextFieldAddonDivider()
            } else if (prefix != null) {
                // raft-ui 0.13: a text prefix takes at most half the field, then ellipsizes. A
                // cap, not a weight: a weight would hold half the field for a short prefix too
                // and leave the input only the other half.
                AddonText(
                    prefix,
                    Modifier
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth / 2))
                            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                        }
                        .padding(start = if (leading != null) 8.dp else startEdge, end = 2.dp),
                    look.addon,
                )
            }
        }
        Box(
            Modifier
                .weight(1f)
                .padding(
                    start = if (prefixCell) 12.dp else if (hasStart) 0.dp else edge,
                    end = if (suffixCell) 12.dp else if (hasEnd) 0.dp else edge,
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (showPlaceholder && placeholder != null) {
                RaftText(
                    placeholder,
                    style = raftFieldTextStyle(look.placeholder, toolbar),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            inner()
            if (title != null) {
                // Over the value, not round it, so that the editor stays the same node when the
                // tooltip comes and goes. The field's own gestures are on its outer box.
                RaftTooltip(title, Modifier.matchParentSize(), openOnLongPress = false) { Spacer(Modifier.fillMaxSize()) }
            }
        }
        CompositionLocalProvider(LocalRaftContentColor provides look.addon) {
            if (suffix != null && suffixCell) {
                RaftTextFieldAddonDivider()
                RaftTextFieldAddonCell(suffix, look, start = 12.dp, end = if (trailing != null || hasAction) 12.dp else endEdge)
            } else if (suffix != null) {
                AddonText(suffix, Modifier.padding(start = 2.dp, end = if (trailing != null) 8.dp else endEdge), look.addon)
            }
            if (trailing != null) {
                Box(
                    // An 18dp icon, or a wider key hint ([RaftKbd] "Esc", the search panel's field).
                    Modifier.padding(start = if (suffix != null) 0.dp else 8.dp, end = endEdge)
                        .widthIn(min = RaftTextFieldDefaults.AddonIconSize)
                        .height(RaftTextFieldDefaults.AddonIconSize),
                    contentAlignment = Alignment.Center,
                ) { trailing() }
            }
        }
        if (trailingAction != null) {
            Box(
                Modifier.padding(start = if (suffix != null || trailing != null) 0.dp else 4.dp, end = actionEdge),
                contentAlignment = Alignment.Center,
            ) { trailingAction() }
        }
    }
}

/**
 * raft-ui InputGroup button addon: a 32dp square inside a field's box, for the field's own
 * action, at the end of a [RaftTextField] (`trailingAction`). Embedded in the field's frame, it
 * wears `radius-chip` (raft-design Shape > Inside a frame). [label] names it in Title Case
 * ("Show Password", "Copy Invite Link"); [icon] is drawn at 16dp in its ink.
 *
 * - Rest: `foreground-muted` (combobox.tsx `clear`); pressed or hovered: `fill-pressed`
 *   under `foreground`. Keyboard focus: the focus ring.
 * - Disabled (by default when its [RaftField] is): `foreground-disabled`, no press.
 * - Its hit area reaches 44dp, the field's height.
 */
@Composable
fun RaftTextFieldAction(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
    interactionSource: MutableInteractionSource? = null,
    icon: @Composable () -> Unit,
) {
    val colors = RaftTheme.colors
    val source = interactionSource ?: remember { RaftDirectInteractionSource() }
    val isPressed = raftIsPressed(source)
    val isHovered = raftIsHovered(source)
    val active = enabled && (isPressed || isHovered)
    val isFocused = raftIsFocused(source)
    val focused = enabled && isFocused
    val ink =
        when {
            !enabled -> colors.foregroundDisabled
            active -> colors.foreground
            else -> colors.foregroundMuted
        }
    Box(
        modifier
            .size(RaftTheme.controls.embeddedSize)
            .raftFocusRing(focused, RaftRadius.Chip, colors)
            .raftPressOverlay(active, raftPressOverlayColor(RaftPressSurface.Paper, colors), RaftRadius.Chip)
            // 32dp drawn, 44dp to the touch (raft-design Spacing: draw small, hit 44).
            .raftTouchTarget(enabled, source, onClick)
            .raftPointerHover(source)
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalRaftContentColor provides ink) {
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) { icon() }
        }
    }
}

/**
 * The clear (×) [RaftTextFieldAction] of a search or filter field: show it once there is
 * text, and empty the field in [onClear]. Named [label], by default [RaftStrings.clear]
 * from [LocalRaftStrings] (raft-ui asks for "Clear Search" on a search field).
 */
@Composable
fun RaftTextFieldClearAction(
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = LocalRaftStrings.current.clear,
    enabled: Boolean = LocalRaftFieldState.current.enabled,
) {
    RaftTextFieldAction(onClick = onClear, label = label, modifier = modifier, enabled = enabled) {
        RaftGlyphIcon(RaftGlyph.X, size = 16.dp)
    }
}

/** InputGroupAddon `variant="container"` text: a `fill-muted` cell the box's height, `px-3`. */
@Composable
private fun RaftTextFieldAddonCell(text: String, look: RaftFieldBoxLook, start: Dp, end: Dp) {
    Box(
        Modifier
            .fillMaxHeight()
            .background(RaftTheme.colors.fillMuted)
            .padding(start = start, end = end),
        contentAlignment = Alignment.Center,
    ) {
        AddonText(text, Modifier, look.addon)
    }
}

/** The container cell's `border-r` / `border-l`: 1dp `line-hairline`. */
@Composable
private fun RaftTextFieldAddonDivider() {
    Box(Modifier.width(1.dp).fillMaxHeight().background(RaftTheme.colors.lineHairline))
}

@Composable
private fun AddonText(text: String, modifier: Modifier, color: Color) {
    RaftText(
        text,
        modifier,
        style = RaftTheme.typography.monoCode,
        color = color,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}
