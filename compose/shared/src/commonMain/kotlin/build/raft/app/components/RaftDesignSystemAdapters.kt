package build.raft.app.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import build.raft.designsystem.components.rememberRaftKeyboardDismiss
import build.raft.app.LocalRaftWindowPlatformInputGate
import build.raft.app.RaftEditorKeyboardIntent
import build.raft.app.compat.ui.KeyboardParams
import build.raft.app.raftAppEditorBehavior
import build.raft.app.raftPlatformHasFinePointer
import build.raft.app.raftResolveShowKeyboardOnFocus
import build.raft.app.raftResolvedKeyboardOptions
import build.raft.app.rememberRaftHardwareKeyboardConnected
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.RaftColor
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLiveRootAnchorRef
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPopoverAnchor
import build.raft.app.RaftPopoverAnchorResolver
import build.raft.app.RaftPopoverLocalPoint
import build.raft.app.raftCaptureLiveRootAnchor
import build.raft.app.raftArgbHex
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme

/**
 * A Lucide icon in a design-system slot (`RaftButton` / `RaftIconButton` / `RaftTextField` /
 * `RaftMenuItem` / `RaftBadge` icon), drawn in the slot's ink ([LocalRaftContentColor], CSS
 * `currentColor`). Without a [size] it fills the slot's icon box. [color] overrides the ink.
 */
@Composable
internal fun RaftSlotIcon(
    name: RaftLucideIconName,
    modifier: Modifier = Modifier,
    size: Dp? = null,
    color: Color? = null
) {
    val ink = color ?: LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftTheme.colors.foreground
    RaftLucideIcon(
        name,
        modifier = modifier.then(if (size != null) Modifier.size(size) else Modifier.fillMaxSize()),
        color = raftArgbHex(ink)
    )
}

/**
 * The design system's [RaftSpinner] where an icon of [size] would be (a row's, chip's or
 * tile's loading state): centred in that box, at the largest spinner that fits it
 * ([raftSpinnerSizeFor]). Without a [size] it fills a slot's icon box at `md`. [color]
 * overrides the ink; otherwise the slot's ink ([LocalRaftContentColor]), then the app's
 * foreground (it follows the app theme outside a `RaftDesignSystemTheme`).
 */
@Composable
internal fun RaftIconSpinner(
    modifier: Modifier = Modifier,
    size: Dp? = null,
    color: Color? = null,
    contentDescription: String? = null
) {
    val ink = color ?: LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftColor.TextBlack
    Box(
        modifier = modifier.then(if (size != null) Modifier.size(size) else Modifier.fillMaxSize()),
        contentAlignment = Alignment.Center
    ) {
        val spinnerSize = size?.let(::raftSpinnerSizeFor) ?: RaftSpinnerSize.Md
        if (contentDescription != null) {
            RaftSpinner(size = spinnerSize, color = ink, contentDescription = contentDescription)
        } else {
            RaftSpinner(size = spinnerSize, color = ink)
        }
    }
}

/**
 * The largest [RaftSpinnerSize] whose grid fits an icon box of [box] (xs 9.5, sm 12, md 14,
 * lg 19dp): a 12 / 13dp glyph becomes `sm`, a 14 to 18dp glyph `md`.
 */
internal fun raftSpinnerSizeFor(box: Dp): RaftSpinnerSize =
    RaftSpinnerSize.entries.lastOrNull { it.extent <= box } ?: RaftSpinnerSize.Xs

/**
 * The raft-ui button variant for a legacy brutal fill (see [raftButtonChrome]): the pink /
 * yellow fills are the primary sticker, red the danger and orange the warning sticker, a
 * transparent fill the ghost button and every other fill the default (ink-edged paper)
 * button. Inside a dialog footer the paper secondary is the ghost Cancel, as on raft-ui.
 */
internal fun raftButtonVariantFor(backgroundColor: Color, inDialogFooter: Boolean = false): RaftButtonVariant {
    val chrome = raftButtonChrome(backgroundColor)
    return when (chrome.kind) {
        RaftButtonKind.Ghost -> RaftButtonVariant.Ghost
        RaftButtonKind.Outline ->
            if (inDialogFooter && backgroundColor == RaftColor.SurfaceWhite) RaftButtonVariant.Ghost else RaftButtonVariant.Default
        RaftButtonKind.Sticker ->
            when (chrome.fill) {
                RaftColor.Danger -> RaftButtonVariant.Danger
                RaftColor.Warning -> RaftButtonVariant.Warning
                else -> RaftButtonVariant.Primary
            }
    }
}

/**
 * The raft-ui icon-button variant for a legacy fill: the paper default becomes the ghost icon
 * button (web headers and toolbars draw no frame round an icon); stickers stay stickers.
 */
internal fun raftIconButtonVariantFor(backgroundColor: Color): RaftButtonVariant =
    when (val variant = raftButtonVariantFor(backgroundColor)) {
        RaftButtonVariant.Default -> RaftButtonVariant.Ghost
        else -> variant
    }

/**
 * A filter trigger in a toolbar filter row (Search, Tasks): the design-system
 * [RaftPickerTriggerButton] (32dp, control radius, `line-seam` ring at rest, `info-soft` once
 * [hasValue]) that opens its popover from its bottom-start corner. [onClick] receives the live
 * anchor; [onAnchorChanged] hands the popover a resolver that follows the trigger.
 */
@Composable
internal fun RaftAnchoredPickerTrigger(
    label: String,
    onClick: (RaftPopoverAnchor) -> Unit,
    anchorIdentity: Any,
    modifier: Modifier = Modifier,
    iconName: RaftLucideIconName? = null,
    hasValue: Boolean = false,
    enabled: Boolean = true,
    onAnchorChanged: ((RaftPopoverAnchorResolver) -> Unit)? = null
) {
    val currentOnAnchorChanged by rememberUpdatedState(onAnchorChanged)
    val anchor = remember(anchorIdentity) { RaftLiveRootAnchorRef(identity = anchorIdentity) }
    val anchorResolver = remember(anchor) { anchor.currentCaptureResolver(RaftPopoverLocalPoint.BottomStart) }
    var resolverNotified by remember(anchorResolver) { mutableStateOf(false) }
    Box(
        modifier =
            modifier.raftCaptureLiveRootAnchor(anchor) {
                if (!resolverNotified) {
                    resolverNotified = true
                    currentOnAnchorChanged?.invoke(anchorResolver)
                }
            }
    ) {
        RaftPickerTriggerButton(
            text = label,
            onClick = { anchor.resolve(RaftPopoverLocalPoint.BottomStart)?.let(onClick) },
            hasValue = hasValue,
            enabled = enabled,
            leadingIcon = iconName?.let { name -> { RaftSlotIcon(name) } }
        )
    }
}

internal class RaftDesignSystemEditor(
    val modifier: Modifier,
    val keyboardOptions: KeyboardOptions,
    val keyboardActions: KeyboardActions = KeyboardActions.Default,
)

/**
 * Wraps [keyboardActions] so an `ImeAction.Search` editor dismisses focus and the software keyboard
 * by default when the Search (or Done) action is triggered, unless the caller explicitly opted out
 * via [dismissKeyboardOnSearch] = false (e.g. in-thread find-next stepping).
 */
internal fun raftKeyboardActionsWithSearchDismiss(
    keyboardActions: KeyboardActions,
    imeAction: ImeAction,
    dismissKeyboardOnSearch: Boolean,
    dismissKeyboard: () -> Unit,
): KeyboardActions {
    if (!dismissKeyboardOnSearch || imeAction != ImeAction.Search) return keyboardActions
    val originalOnSearch = keyboardActions.onSearch
    val originalOnDone = keyboardActions.onDone
    return KeyboardActions(
        onDone =
            originalOnDone?.let { action ->
                {
                    dismissKeyboard()
                    action()
                }
            },
        onGo = keyboardActions.onGo,
        onNext = keyboardActions.onNext,
        onPrevious = keyboardActions.onPrevious,
        onSearch = {
            dismissKeyboard()
            originalOnSearch?.invoke(this)
        },
        onSend = keyboardActions.onSend,
    )
}

/**
 * The app editor behaviour ([raftAppEditorBehavior]: IME enter action, keyboard-height
 * events, focus callbacks, tap-outside focus dismiss) for a single-line design-system
 * `RaftTextField`, plus the delayed [autoFocus] request of the app editor. Put
 * [RaftDesignSystemEditor.modifier] on the field and pass its
 * [RaftDesignSystemEditor.keyboardOptions] and [RaftDesignSystemEditor.keyboardActions].
 */
@Composable
internal fun rememberRaftDesignSystemEditor(
    keyboardOptions: KeyboardOptions,
    keyboardActions: KeyboardActions,
    keyboardHeightChange: (KeyboardParams) -> Unit,
    focusRequester: FocusRequester,
    autoFocus: Boolean,
    onFocus: () -> Unit,
    onBlur: () -> Unit,
    dismissKeyboardOnSearch: Boolean = true,
): RaftDesignSystemEditor {
    val keyboardIntent = remember { RaftEditorKeyboardIntent() }
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val dismissKeyboard = rememberRaftKeyboardDismiss()
    val windowInputGate = LocalRaftWindowPlatformInputGate.current
    val effectiveShowKeyboardOnFocus =
        raftResolveShowKeyboardOnFocus(
            desktopHost = raftPlatformHasFinePointer(),
            hardwareKeyboardConnected = rememberRaftHardwareKeyboardConnected(),
            suppressKeyboardOnFocus = keyboardIntent.suppressKeyboardOnFocus,
            callerOverride = keyboardOptions.showKeyboardOnFocus,
        )
    val resolvedKeyboardOptions =
        raftResolvedKeyboardOptions(keyboardOptions, singleLine = true, imeActionRequested = true)
            .copy(showKeyboardOnFocus = effectiveShowKeyboardOnFocus)
    val effectiveKeyboardActions =
        raftKeyboardActionsWithSearchDismiss(
            keyboardActions = keyboardActions,
            imeAction = resolvedKeyboardOptions.imeAction,
            dismissKeyboardOnSearch = dismissKeyboardOnSearch,
            dismissKeyboard = dismissKeyboard,
        )
    val modifier =
        Modifier.raftAppEditorBehavior(
            singleLine = true,
            resolvedKeyboardOptions = resolvedKeyboardOptions,
            keyboardActions = effectiveKeyboardActions,
            keyboardHeightChange = keyboardHeightChange,
            focusRequester = focusRequester,
            onFocus = onFocus,
            onBlur = onBlur,
            keyboardIntent = keyboardIntent,
        )
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            keyboardIntent.focusWithKeyboard(
                focusRequester = focusRequester,
                softwareKeyboardController = softwareKeyboardController,
                beforeFocusDelayMs = 100L,
                hasActiveSession = { windowInputGate?.hasActiveHostSession == true },
            )
        }
    }
    return RaftDesignSystemEditor(modifier, resolvedKeyboardOptions, effectiveKeyboardActions)
}

/**
 * The app editor behaviour ([raftAppEditorBehavior], multi-line: keyboard-height events, focus
 * callbacks, tap-outside focus dismiss) for a design-system `RaftTextarea`'s `inputModifier`,
 * plus the delayed [autoFocus] request of the app editor.
 */
@Composable
internal fun rememberRaftTextareaEditorModifier(
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    focusRequester: FocusRequester = remember { FocusRequester() },
    autoFocus: Boolean = false,
    onFocus: () -> Unit = {},
    onBlur: () -> Unit = {}
): Modifier {
    val modifier =
        Modifier.raftAppEditorBehavior(
            singleLine = false,
            resolvedKeyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            keyboardHeightChange = {},
            focusRequester = focusRequester,
            onFocus = onFocus,
            onBlur = onBlur
        )
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            delay(100)
            focusRequester.requestFocus()
        }
    }
    return modifier
}
