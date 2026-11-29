package build.raft.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/**
 * How [RaftSiteDomain] lays out its line (raft-ui 0.107.4 `site-domain.tsx`: `truncate`,
 * `text-left [direction:rtl]` round a `<bdi dir="ltr">`): one line, never wrapped, read left to
 * right, and cut at its start.
 */
internal object RaftSiteDomainSpec {
    val overflow = TextOverflow.StartEllipsis
    val textDirection = TextDirection.Ltr
    const val MAX_LINES = 1
    const val SOFT_WRAP = false
}

/**
 * raft-ui 0.107.4 SiteDomain: a site's domain where the app says which site a page is on (the
 * in-app browser's bar, a floating window's title, a tab's host line).
 *
 * [host] is the domain as `URL.host` gives it: ASCII (punycode) for an internationalized
 * domain, with its port when it has one. Never a full address: the path goes beside it.
 *
 * Too long for its room, it loses its start, never its end, since the end says whose site it is
 * (`accounts.google.com.sign-in.evil-example.net` shows `…sign-in.evil-example.net`). The domain
 * reads left to right in any layout direction and starts at the left when it fits. [style] and
 * [color] are the surrounding text's (the web's domain takes its size and colour from around
 * it); an unspecified colour falls back to the style's, then the content colour.
 */
@Composable
fun RaftSiteDomain(
    host: String,
    modifier: Modifier = Modifier,
    style: TextStyle = RaftTheme.typography.body,
    color: Color = Color.Unspecified,
) {
    RaftText(
        text = host,
        modifier = modifier,
        style = style.copy(textDirection = RaftSiteDomainSpec.textDirection),
        color = color,
        maxLines = RaftSiteDomainSpec.MAX_LINES,
        softWrap = RaftSiteDomainSpec.SOFT_WRAP,
        overflow = RaftSiteDomainSpec.overflow,
    )
}
