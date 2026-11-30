package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import org.jetbrains.compose.resources.StringResource

private const val NameTruncatingSentinel = "\uE000"

/**
 * Splits a localized label template around its interpolated [name] so only [name] truncates
 * while the surrounding locale words stay intact in every language order (web `NameTruncatingLabel`,
 * botiverse/slock #17646).
 */
internal data class RaftNameTruncatingLabelParts(
    val prefix: String,
    val name: String,
    val suffix: String,
)

internal fun splitNameTruncatingLabel(
    formattedWithSentinel: String,
    name: String,
    sentinel: String = NameTruncatingSentinel,
): RaftNameTruncatingLabelParts {
    val index = formattedWithSentinel.indexOf(sentinel)
    if (index < 0) return RaftNameTruncatingLabelParts(prefix = "", name = formattedWithSentinel, suffix = "")
    return RaftNameTruncatingLabelParts(
        prefix = formattedWithSentinel.substring(0, index),
        name = name,
        suffix = formattedWithSentinel.substring(index + sentinel.length),
    )
}

/**
 * Outline button matching `RaftButton(variant = Default, size = Md)` whose label interpolates a
 * potentially long [name] (`"Allow {App}"`, `"Retry with {model}"`, web `NameTruncatingLabel`,
 * botiverse/slock #17646): at most its row's width, only [name] gives up width and ends in `"…"`,
 * the surrounding words stay whole in every locale's order, and the full label is both its
 * [RaftTooltip] and its single accessible name.
 */
@Composable
internal fun RaftNameTruncatingOutlineButton(
    templateRes: StringResource,
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    loadingLabel: String = RaftTheme.strings.loading,
    nameTestTag: String? = null,
) {
    val fullLabel = stringResource(templateRes, name)
    val parts =
        splitNameTruncatingLabel(
            formattedWithSentinel = stringResource(templateRes, NameTruncatingSentinel),
            name = name,
        )
    val colors = RaftTheme.colors
    val active = enabled || loading
    val ink = if (active) colors.foreground else colors.foregroundDisabled
    val fill = if (active) colors.layerCard else colors.fillMuted
    val edge = if (active) colors.lineStrong else colors.lineHairline
    val shape = RoundedCornerShape(RaftRadius.Control)
    val textStyle = RaftTheme.typography.control.copy(fontWeight = FontWeight.Bold)
    val interactionSource = remember { MutableInteractionSource() }
    val accessibleLabel = if (loading && loadingLabel.isNotBlank()) loadingLabel else fullLabel
    RaftTooltip(text = fullLabel) {
        Box(
            modifier =
                modifier
                    .height(RaftTheme.sizes.controlHeightSmall)
                    .background(fill, shape)
                    .semantics {
                        text = AnnotatedString(accessibleLabel)
                        if (!enabled || loading) disabled()
                    }
                    // Keep focusable while loading (matches RaftButtonBox / web focusableWhenDisabled).
                    .raftClickable(
                        onClick = { if (!loading) onClick() },
                        enabled = enabled,
                        role = Role.Button,
                        shape = shape,
                        tier = RaftHoverTier.Medium,
                        surface = RaftPressSurface.Paper,
                        interactionSource = interactionSource,
                    )
                    .border(RaftStroke.Control, edge, shape)
                    .padding(horizontal = 12.dp + RaftStroke.Control),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalRaftContentColor provides ink) {
                Row(
                    modifier = Modifier.alpha(if (loading) 0f else 1f).clearAndSetSemantics {},
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (parts.prefix.isNotEmpty()) {
                        RaftText(
                            text = parts.prefix,
                            style = textStyle,
                            color = ink,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    RaftText(
                        text = parts.name,
                        style = textStyle,
                        color = ink,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier
                                .weight(1f, fill = false)
                                .then(if (nameTestTag != null) Modifier.testTag(nameTestTag) else Modifier),
                    )
                    if (parts.suffix.isNotEmpty()) {
                        RaftText(
                            text = parts.suffix,
                            style = textStyle,
                            color = ink,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                if (loading) {
                    RaftSpinner(
                        modifier = Modifier.clearAndSetSemantics {},
                        contentDescription = loadingLabel,
                    )
                }
            }
        }
    }
}
