package build.raft.app.thread

import build.raft.app.resources.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import build.raft.app.DualPaneMinimumWidthDp
import build.raft.app.RaftBackHandler
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftEmptyStateDefaults
import build.raft.designsystem.components.raftTapSink
import build.raft.designsystem.theme.RaftTheme

/**
 * A DM, channel or thread that cannot be opened: it does not exist, was deleted, or this account
 * cannot read it. The server answers 404 for all three, so the app says one sentence that tells
 * none of them apart (web slock #13147 `ChannelAccessLost unavailable`), with one button. No
 * "403" or "permission" wording, and no icon or separate back arrow.
 *
 * An unknown server slug or a non-member stays on the neutral message-link / public-preview
 * not-found screen ([RaftMessageLinkNotFoundScreen]); it is not this state.
 */
internal fun isConversationUnavailableErrorCode(errorCode: String?): Boolean =
    threadUserFacingErrorCodeReason(errorCode) == ThreadUserFacingErrorReason.ItemNotFound

/**
 * Where [RaftConversationUnavailableState]'s button goes and how it is named. [wide]: the
 * dual-pane window, whose button returns to the server's channel list; otherwise the phone's
 * conversation list (Home tab). [onBack] leaves the unavailable conversation for that place.
 */
internal data class ConversationUnavailableNav(val wide: Boolean, val onBack: () -> Unit)

/** Provided by a thread page that can leave an unavailable conversation; absent keeps the old retry state. */
internal val LocalConversationUnavailableNav = staticCompositionLocalOf<ConversationUnavailableNav?> { null }

/** Raft DS EmptyState matching web `ChannelAccessLost`: 36dp message icon, muted headline, and one default medium button. */
@Composable
internal fun RaftConversationUnavailableState(
    wide: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RaftDesignSystemTheme {
        RaftEmptyState(
            title = stringResource(Res.string.conversation_unavailable_title),
            modifier = modifier.fillMaxSize().testTag("conversation-unavailable"),
            icon = { RaftContentLucideIcon(RaftLucideIconName.Message, size = RaftEmptyStateDefaults.IconSize) },
            actions = {
                RaftButton(
                    text =
                        stringResource(
                            if (wide) Res.string.conversation_unavailable_back_channels
                            else Res.string.conversation_unavailable_back_conversations
                        ),
                    onClick = onBack,
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    modifier = Modifier.testTag("conversation-unavailable-back"),
                )
            },
        )
    }
}

/** The state as a whole page (a permalink that resolved to 404), wide when the window is dual-pane wide. */
@Composable
internal fun RaftConversationUnavailableScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    RaftBackHandler(enabled = true, label = "conversation_unavailable", blocksBackSwipe = false) { onBack() }
    RaftDesignSystemTheme {
        BoxWithConstraints(
            modifier =
                modifier
                    .fillMaxSize()
                    .background(RaftTheme.colors.layerCanvas)
                    // The surface owns every touch under it (no tap reaches the shell beneath).
                    .raftTapSink()
        ) {
            RaftConversationUnavailableState(wide = maxWidth.value >= DualPaneMinimumWidthDp, onBack = onBack)
        }
    }
}
