package build.raft.app.settings

import build.raft.designsystem.theme.RaftTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
    // Settings/detail pages avoid the software keyboard by default; set false only when content owns its own IME padding.
    imePaddingEnabled: Boolean = true,
    content: @Composable () -> Unit
) {
    // The wide Settings detail pane (SettingsWideListDetail): the list beside it is the way back,
    // so no Back, and the head sits under the wide top bar (no status-bar inset).
    val wideDetail = LocalRaftSettingsWideDetail.current
    val phoneTabRoot = LocalRaftPhoneTabRoot.current
    val imeCoordinator = remember { RaftImeViewportCoordinator() }
    val dismissKeyboard = rememberRaftKeyboardDismiss()
    val handleBack: () -> Unit = {
        dismissKeyboard()
        onBack()
    }
    val shellBody: @Composable (Modifier) -> Unit = { hostModifier ->
        Column(modifier = hostModifier.fillMaxSize().background(RaftColor.Canvas)) {
            RaftTopPageHeader(
                title = title,
                subtitle = subtitle,
                // Web SettingsPanel's PanelHeader has no icon tile: where no Back leads the head (the
                // wide detail pane, the phone Settings tab), the title starts on the head's margin.
                iconName = iconName.takeUnless { wideDetail || phoneTabRoot },
                backgroundColor = RaftColor.SurfaceWhite,
                applyTopSafeArea = applyTopSafeArea && !wideDetail,
                headerHeight = headerHeight,
                onBack = settingsDetailHeaderBack(handleBack, wideDetail || phoneTabRoot),
                titleContent = titleContent,
                trailingContent = if (trailingContent != null) {
                    { trailingContent() }
                } else {
                    null
                },
                nativeActions = nativeActions,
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

/** The Back a Settings page head shows: its own on the phone, none in the wide detail pane. */
internal fun settingsDetailHeaderBack(onBack: () -> Unit, wideDetail: Boolean): (() -> Unit)? =
    onBack.takeUnless { wideDetail }
