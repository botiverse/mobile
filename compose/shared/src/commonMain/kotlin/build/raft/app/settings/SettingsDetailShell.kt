package build.raft.app.settings

import build.raft.designsystem.theme.RaftTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import build.raft.app.nav.raftEffectivePaneContext
import build.raft.designsystem.theme.RaftPointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.LocalRaftInputFocusOwnerRegistry
import build.raft.app.RaftAppRadius
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftAppStroke
import build.raft.app.RaftColor
import build.raft.app.RaftInputFocusDismissHost
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.compat.ui.ProvideRaftImeViewportCoordinator
import build.raft.app.compat.ui.RaftImeViewportCoordinator
import build.raft.app.compat.ui.raftImeExtraBottomPadding
import build.raft.app.shell.LocalRaftAppShellTopLevelPage
import build.raft.app.shell.RaftNativeNavBarAction
import build.raft.app.RaftTopPageHeader
import build.raft.app.RaftType
import build.raft.app.iconName
import build.raft.app.members.iconName
import build.raft.app.raftArgbHex
import build.raft.app.settings.iconName
import build.raft.designsystem.components.rememberRaftKeyboardDismiss

@Composable
internal fun SettingsDetailShell(
    title: String,
    subtitle: String,
    iconName: RaftLucideIconName? = null,
    applyTopSafeArea: Boolean = true,
    // 56 with a finger, 44 under a mouse or trackpad (sizing v12, raft-ui 0.65 desktop density).
    headerHeight: Dp = RaftTheme.controls.headHeight,
    onBack: () -> Unit,
    trailingContent: (@Composable () -> Unit)? = null,
    /** In place of the title (and subtitle) column, e.g. a title with its counts beside it. */
    titleContent: (@Composable RowScope.() -> Unit)? = null,
    // PROTOTYPE (native nav bar): [trailingContent] as bar buttons.
    nativeActions: List<RaftNativeNavBarAction> = emptyList(),
    // PROTOTYPE (native nav bar): subtitle published to the host bar (when [titleContent] renders custom meta).
    nativeSubtitle: String? = subtitle,
    // PROTOTYPE (native nav bar): intercept Back (in-page sub-view / active mode) before popping.
    nativeInterceptsBack: Boolean = false,
    // Settings/detail pages avoid the software keyboard by default; set false only when content owns its own IME padding.
    imePaddingEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    // The wide detail pane (RaftPaneNavDisplay) provides LocalRaftPaneContext: depth == 1 has no
    // Back (the sidebar list / rail is the way out), depth > 1 shows ‹ only (never ×), and
    // topBarCleared suppresses the status-bar inset under the wide top bar.
    val paneContext = raftEffectivePaneContext()
    val embeddedInWidePane = paneContext.isEmbeddedInWidePane
    val phoneTabRoot = LocalRaftPhoneTabRoot.current
    val imeCoordinator = remember { RaftImeViewportCoordinator() }
    val dismissKeyboard = rememberRaftKeyboardDismiss()
    val handleBack: () -> Unit = {
        dismissKeyboard()
        onBack()
    }
    val headerBack: (() -> Unit)? =
        if (phoneTabRoot) {
            null
        } else {
            paneContext.resolveBackAction(handleBack)
        }
    val shellBody: @Composable (Modifier) -> Unit = { hostModifier ->
        Column(modifier = hostModifier.fillMaxSize().background(RaftColor.Canvas)) {
            RaftTopPageHeader(
                title = title,
                subtitle = subtitle,
                // Web SettingsPanel's PanelHeader has no icon tile: where no Back leads the head (the
                // wide detail pane, the phone Settings tab), the title starts on the head's margin.
                iconName = iconName.takeUnless { embeddedInWidePane || phoneTabRoot },
                backgroundColor = RaftColor.SurfaceWhite,
                applyTopSafeArea = applyTopSafeArea && !paneContext.topBarCleared,
                headerHeight = headerHeight,
                onBack = headerBack,
                titleContent = titleContent,
                trailingContent = if (trailingContent != null) {
                    { trailingContent() }
                } else {
                    null
                },
                nativeSubtitle = nativeSubtitle,
                nativeActions = nativeActions,
                nativeOnBack = handleBack.takeIf { nativeInterceptsBack },
                nativeInterceptsBack = nativeInterceptsBack,
                topLevelPage = LocalRaftAppShellTopLevelPage.current,
            )
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(
                            if (imePaddingEnabled && !imeCoordinator.isContentPaddingClaimed) {
                                // Non-LazyColumn content (fixed buttons, verticalScroll forms) gets
                                // full live IME viewport clearance directly from the shell. When a
                                // descendant LazyColumn claims contentPadding IME clearance via
                                // rememberRaftImeAwareContentPadding, keep the viewport unshrunk so
                                // focused items are never evicted before BringIntoView runs.
                                Modifier.raftImeExtraBottomPadding(bottomSafeArea = 0.dp)
                            } else {
                                Modifier
                            }
                        )
            ) {
                ProvideRaftImeViewportCoordinator(coordinator = imeCoordinator) {
                    content()
                }
            }
        }
    }
    if (LocalRaftInputFocusOwnerRegistry.current == null) {
        RaftInputFocusDismissHost { focusDismissModifier -> shellBody(focusDismissModifier) }
    } else {
        shellBody(Modifier)
    }
}

@Composable
internal fun SettingsSharedPlaceholder(
    title: String,
    detail: String,
    iconName: RaftLucideIconName,
    bottomContentPadding: Dp = RaftAppSpacing.Lg
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).padding(bottom = bottomContentPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(52.dp).background(RaftColor.Brand, RoundedCornerShape(RaftAppRadius.Sticker)).border(RaftAppStroke.Control, RaftColor.StickerInk, RoundedCornerShape(RaftAppRadius.Sticker)),
            contentAlignment = androidx.compose.ui.Alignment.Center
        ) {
            RaftLucideIcon(iconName, modifier = Modifier.size(26.dp), color = raftArgbHex(RaftColor.StickerInk))
        }
        Text(title, style = RaftType.PageTitle.copy(color = RaftColor.TextBlack), color = RaftColor.TextBlack)
        Text(detail, style = RaftType.Body.copy(color = RaftColor.TextMutedGray), color = RaftColor.TextMutedGray)
    }
}

/**
 * A settings page's side padding: web SettingsPanel `px-4 md:px-(--surface-inset)`, so 16 on a
 * phone and, in the wide detail pane, 20 by touch and 16 under a mouse.
 */
@Composable
internal fun settingsPageHorizontalPadding(): Dp =
    if (raftEffectivePaneContext().isEmbeddedInWidePane && RaftTheme.pointerInput != RaftPointerInput.Fine) 20.dp else 16.dp

/**
 * True when a page (`Artifacts`, `Computers`, `Apps`) is hosted directly as a top-level phone
 * bottom-bar tab (`tab_bar_places_v0`): the phone keeps its status-bar top safe area and compact
 * phone layout while suppressing its root Back button.
 */
internal val LocalRaftPhoneTabRoot = staticCompositionLocalOf { false }

/**
 * Scrollable bottom content inset (dp) reserved for the phone bottom tab bar while hosted inside
 * [LocalRaftPhoneTabRoot]; `null` elsewhere so pushed pages keep their default bottom safe area.
 */
internal val LocalRaftPhoneTabRootBottomInset = staticCompositionLocalOf<Dp?> { null }

/**
 * Extra bottom clearance (dp) for full-height embedded WebView pages hosted inside
 * [LocalRaftPhoneTabRoot] (non-zero only when a floating native bottom tab bar overlays content).
 */
internal val LocalRaftPhoneTabRootWebViewBottomInset = staticCompositionLocalOf<Dp?> { null }

/** The Back a Settings page head shows: its own when allowed, none when suppressed. */
internal fun settingsDetailHeaderBack(onBack: () -> Unit, wideDetail: Boolean): (() -> Unit)? =
    onBack.takeUnless { wideDetail }
