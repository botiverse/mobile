package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadge

internal const val VideoOriginalBadgeTestTag = "video-original-badge"

/** Only a video its sender sent as picked is marked; any other declared value, or none, is not. */
internal fun showsVideoOriginalBadge(videoEncoding: String?): Boolean = videoEncoding == "original"

/** "Original quality" on a video sent uncompressed (web `VideoOriginalBadge`, slock#19282). */
@Composable
internal fun VideoOriginalBadge(videoEncoding: String?, modifier: Modifier = Modifier) {
    if (!showsVideoOriginalBadge(videoEncoding)) return
    RaftBadge(
        text = stringResource(Res.string.thread_video_original_badge),
        modifier = modifier.testTag(VideoOriginalBadgeTestTag),
    )
}
