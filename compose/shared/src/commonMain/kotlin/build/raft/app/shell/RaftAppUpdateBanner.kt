package build.raft.app.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.RaftAppStroke
import build.raft.app.RaftColor
import build.raft.app.RaftHomeNotificationItem
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftType
import build.raft.app.resources.*
import build.raft.app.withRaftFontWeight
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding

internal const val RAFT_APP_UPDATE_BANNER_TAG = "raft_app_update_banner"

internal fun raftAppUpdateBannerActionLabel(
    notification: RaftHomeNotificationItem,
    fallbackViewLabel: String,
): String =
    if (notification.primaryActionActive && notification.actionLabel.isNotBlank()) {
        notification.actionLabel
    } else {
        fallbackViewLabel
    }

/**
 * The one-line app-update notice under a page's head: on every main tab of a layout without a top bar
 * ([RaftAppShellBodyNotices]; the wide top bar has [RaftAppTopBarUpdateButton] instead) and on the
 * signed-out pages.
 */
@Composable
internal fun RaftAppUpdateBanner(
    notification: RaftHomeNotificationItem,
    onClick: () -> Unit
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RAFT_APP_UPDATE_BANNER_TAG)
                .background(RaftColor.FillMuted)
                .raftClickable(onClick = onClick, tier = RaftHoverTier.Subtle)
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RaftLucideIcon(
            RaftLucideIconName.CircleArrowUp,
            modifier = Modifier.size(16.dp),
            color = RaftColor.TextBlackArgb
        )
        Text(
            text = notification.title.ifBlank { notification.body },
            modifier = Modifier.weight(1f),
            style = RaftType.ButtonBold.copy(fontSize = 12.sp, lineHeight = 15.sp),
            color = RaftColor.TextBlack,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = raftAppUpdateBannerActionLabel(notification, fallbackViewLabel = stringResource(Res.string.app_update_view)),
            style = RaftType.Caption.withRaftFontWeight(FontWeight.Bold).copy(fontSize = 11.sp, lineHeight = 14.sp),
            color = RaftColor.TextBlack,
            maxLines = 1
        )
        RaftLucideIcon(RaftLucideIconName.ChevronRight, modifier = Modifier.size(16.dp), color = RaftColor.TextBlackArgb)
    }
    Box(modifier = Modifier.fillMaxWidth().height(RaftAppStroke.Thin).background(RaftColor.BorderSeam))
}
