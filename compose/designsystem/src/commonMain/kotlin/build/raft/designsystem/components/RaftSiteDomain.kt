package build.raft.designsystem.components

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.text.forCjkLineBox
import build.raft.designsystem.theme.LocalRaftContentColor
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
    const val ELLIPSIS = "…"
}

/**
 * Whether the platform's text engine draws [TextOverflow.StartEllipsis]. Android does; Skia's
 * paragraph (iOS, desktop) draws an end ellipsis instead, so there [RaftSiteDomain] cuts the
 * start itself ([raftStartEllipsized]).
 */
internal expect val raftTextDrawsStartEllipsis: Boolean

/**
 * [host] cut at its start to the longest end that fits after an ellipsis; [host] itself when it
 * fits. [fits] must hold for shorter text whenever it holds for longer text. Never splits a
 * surrogate pair.
 */
internal fun raftStartEllipsized(
    host: String,
    fits: (String) -> Boolean,
): String {
    if (fits(host)) return host
    fun cut(keep: Int): String {
        var start = host.length - keep
        if (start in 1 until host.length && host[start].isLowSurrogate()) start++
        return RaftSiteDomainSpec.ELLIPSIS + host.substring(start)
    }
    var low = 0
    var high = host.length - 1
    while (low < high) {
        val mid = (low + high + 1) / 2
        if (fits(cut(mid))) low = mid else high = mid - 1
    }
    return cut(low)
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
 * it); an unspecified colour falls back to the style's, then the content colour. Screen readers
 * get the whole domain.
 */
@Composable
fun RaftSiteDomain(
    host: String,
    modifier: Modifier = Modifier,
    style: TextStyle = RaftTheme.typography.body,
    color: Color = Color.Unspecified,
) {
    val lineStyle = style.copy(textDirection = RaftSiteDomainSpec.textDirection)
    if (raftTextDrawsStartEllipsis) {
        RaftText(
            text = host,
            modifier = modifier,
            style = lineStyle,
            color = color,
            maxLines = RaftSiteDomainSpec.MAX_LINES,
            softWrap = RaftSiteDomainSpec.SOFT_WRAP,
            overflow = RaftSiteDomainSpec.overflow,
        )
        return
    }
    // Skia path: measure in layout (not BoxWithConstraints, whose subcomposition throws under the
    // intrinsic sizing a menu or table asks for) and draw the kept end.
    val ink =
        when {
            color.isSpecified -> color
            lineStyle.color.isSpecified -> lineStyle.color
            else -> LocalRaftContentColor.current
        }
    val drawStyle = lineStyle.merge(TextStyle(color = ink)).forCjkLineBox(host)
    val measurer = rememberTextMeasurer()
    val shown = remember { RaftSiteDomainLine() }
    Box(
        modifier
            .clearAndSetSemantics { text = AnnotatedString(host) }
            .layout { measurable, constraints ->
                fun measure(line: String) = measurer.measure(line, drawStyle, maxLines = 1, softWrap = false)
                val room = constraints.maxWidth
                val line =
                    if (!constraints.hasBoundedWidth) {
                        host
                    } else {
                        raftStartEllipsized(host) { measure(it).size.width <= room }
                    }
                val result = measure(line)
                shown.result = result
                val placeable = measurable.measure(Constraints.fixed(0, 0))
                layout(
                    constraints.constrainWidth(result.size.width),
                    constraints.constrainHeight(result.size.height),
                ) { placeable.place(0, 0) }
            }.drawBehind { shown.result?.let { drawText(it) } },
    )
}

/** The line [RaftSiteDomain] measured last; state, so a new line redraws even at the same size. */
private class RaftSiteDomainLine {
    var result: TextLayoutResult? by mutableStateOf(null)
}
