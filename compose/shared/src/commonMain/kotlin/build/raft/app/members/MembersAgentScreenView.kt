package build.raft.app.members

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.data.AGENT_SCREEN_MAX_WINDOWS
import build.raft.app.data.AgentScreenIntent
import build.raft.app.data.AgentScreenLoadState
import build.raft.app.data.AgentScreenReadResponse
import build.raft.app.data.AgentScreenState
import build.raft.app.data.AgentScreenWindow
import build.raft.app.data.AgentScreenWire
import build.raft.app.localized
import build.raft.app.model.MemberId
import build.raft.app.model.RaftRelativeTimeLabel
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.resolveRaftRelativeTimeLabel
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftEmptyStateDefaults
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftUiColorTokens
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Binding for Bottega's Activity › Screen view (`#wg-mobile-sync:#406`, `slock#17565`/`#17694`/
 * `#17699`/`#17702`, `AgentScreenView.tsx`).
 */
internal data class MembersAgentScreenBinding(
    val state: StateFlow<AgentScreenState>,
    val onIntent: (AgentScreenIntent) -> Unit,
)

internal object AgentScreenTestTags {
    const val View = "agent-screen-view"
    const val Summary = "agent-screen-summary"
    const val WindowsLeftOut = "agent-screen-windows-left-out"
    const val Meter = "agent-screen-meter"
    const val Cut = "agent-screen-cut"
    const val Empty = "agent-screen-empty"
    const val ErrorBanner = "agent-screen-error"

    fun windowCard(windowId: String): String = "agent-screen-window-$windowId"
    fun meterSegment(windowId: String): String = "agent-screen-meter-$windowId"
}

private val AgentScreenPaletteHues: List<Color> =
    listOf(
        RaftUiColorTokens.paletteCyan500,
        RaftUiColorTokens.paletteLavender500,
        RaftUiColorTokens.paletteOrange500,
        RaftUiColorTokens.paletteLime500,
        RaftUiColorTokens.palettePink500,
        RaftUiColorTokens.paletteYellow500,
        RaftUiColorTokens.paletteRed500,
        RaftUiColorTokens.paletteStone500,
    )

private val AgentScreenKnownAppHues: Map<String, Color> =
    mapOf(
        "raft" to RaftUiColorTokens.paletteCyan500,
        "notes" to RaftUiColorTokens.paletteLavender500,
        "editor" to RaftUiColorTokens.paletteOrange500,
        "terminal" to RaftUiColorTokens.paletteLime500,
    )

/**
 * Mirrors web `hueOf(app)` in `AgentScreenView.tsx`: deterministic palette hue per app name so the
 * meter segment, card edge, and app title share one color on every screen.
 */
internal fun agentScreenAppHue(app: String): Color {
    AgentScreenKnownAppHues[app]?.let { return it }
    var hash = 0u
    var i = 0
    while (i < app.length) {
        val first = app[i]
        val codePoint =
            if (first.isHighSurrogate() && i + 1 < app.length && app[i + 1].isLowSurrogate()) {
                val cp = (((first.code - 0xD800) shl 10) or (app[i + 1].code - 0xDC00)) + 0x10000
                i += 2
                cp
            } else {
                i += 1
                first.code
            }
        hash = hash * 31u + codePoint.toUInt()
    }
    return AgentScreenPaletteHues[(hash % AgentScreenPaletteHues.size.toUInt()).toInt()]
}

/** Comma-grouped non-negative integer for token/step readouts (`12,480`). */
internal fun formatAgentScreenNumber(value: Long): String {
    val raw = value.toString()
    if (raw.length <= 3) return raw
    val negative = raw.startsWith("-")
    val digits = if (negative) raw.substring(1) else raw
    val sb = StringBuilder(raw.length + digits.length / 3)
    if (negative) sb.append('-')
    val firstGroup = digits.length % 3
    for (idx in digits.indices) {
        if (idx > 0 && (idx - firstGroup) % 3 == 0) sb.append(',')
        sb.append(digits[idx])
    }
    return sb.toString()
}

internal fun agentScreenWindowDisplayName(win: AgentScreenWindow): String =
    if (win.title.isNotEmpty() && win.title != win.app) "${win.app} · ${win.title}" else win.app

internal fun agentScreenOrderedWindows(windows: List<AgentScreenWindow>): List<AgentScreenWindow> {
    val onScreen = windows.filter { it.onScreen }
    val offScreen = windows.filter { !it.onScreen }
    return onScreen + offScreen
}

@Composable
internal fun MembersAgentScreenView(
    agentId: MemberId?,
    binding: MembersAgentScreenBinding,
    timeContext: RaftTimeContext,
    bottomSafeArea: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val state by binding.state.collectAsState()
    val load = if (state.agentId == agentId) state.load else AgentScreenLoadState.Loading
    val regionLabel = stringResource(Res.string.member_activity_overview_view_screen)
    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(RaftTheme.colors.layerCanvas)
                .semantics { contentDescription = regionLabel }
                .testTag(AgentScreenTestTags.View),
    ) {
        when (load) {
            AgentScreenLoadState.Loading -> Unit
            AgentScreenLoadState.Error -> {
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MembersPageInset, vertical = 12.dp),
                ) {
                    RaftBanner(
                        description = stringResource(Res.string.agent_screen_load_failed),
                        status = RaftBannerStatus.Warning,
                        size = RaftBannerSize.Sm,
                        modifier = Modifier.testTag(AgentScreenTestTags.ErrorBanner),
                    )
                }
            }
            is AgentScreenLoadState.Ready -> {
                when (val response = load.response) {
                    AgentScreenReadResponse.None -> {
                        Box(
                            modifier = Modifier.fillMaxSize().padding(bottom = bottomSafeArea).testTag(AgentScreenTestTags.Empty),
                            contentAlignment = Alignment.Center,
                        ) {
                            RaftEmptyState(
                                icon = {
                                    RaftContentLucideIcon(
                                        name = RaftLucideIconName.Monitor,
                                        size = RaftEmptyStateDefaults.IconSize,
                                    )
                                },
                                title = stringResource(Res.string.agent_screen_none),
                            )
                        }
                    }
                    is AgentScreenReadResponse.Known -> {
                        AgentScreenBody(
                            screen = response.screen,
                            timeContext = timeContext,
                            bottomSafeArea = bottomSafeArea,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentScreenBody(
    screen: AgentScreenWire,
    timeContext: RaftTimeContext,
    bottomSafeArea: Dp,
) {
    val ordered = remember(screen.windows) { agentScreenOrderedWindows(screen.windows) }
    val onScreen = remember(screen.windows) { screen.windows.filter { it.onScreen } }
    val usedTokens = remember(onScreen) { onScreen.sumOf { it.tokens } }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val drawnRelative =
        (resolveRaftRelativeTimeLabel(screen.capturedAt, timeContext) as? RaftRelativeTimeLabel.Relative)
            ?.localized()
            ?.takeIf { it.isNotBlank() }

    val summaryText =
        if (onScreen.size == 1) {
            stringResource(
                Res.string.agent_screen_summary_one,
                formatAgentScreenNumber(screen.step),
                formatAgentScreenNumber(usedTokens),
                formatAgentScreenNumber(screen.budget),
                onScreen.size,
            )
        } else {
            stringResource(
                Res.string.agent_screen_summary_other,
                formatAgentScreenNumber(screen.step),
                formatAgentScreenNumber(usedTokens),
                formatAgentScreenNumber(screen.budget),
                onScreen.size,
            )
        }
    val windowsLeftOutText =
        screen.windowsLeftOut?.takeIf { it > 0 }?.let { leftOut ->
            if (leftOut == 1) {
                stringResource(Res.string.agent_screen_windows_left_out_one, leftOut, AGENT_SCREEN_MAX_WINDOWS)
            } else {
                stringResource(Res.string.agent_screen_windows_left_out_other, leftOut, AGENT_SCREEN_MAX_WINDOWS)
            }
        }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = MembersPageInset,
                end = MembersPageInset,
                top = 12.dp,
                bottom = 16.dp + bottomSafeArea,
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "agent-screen-summary") {
            FlowRow(
                modifier = Modifier.fillMaxWidth().testTag(AgentScreenTestTags.Summary),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RaftText(
                    text = summaryText,
                    style = RaftTheme.typography.monoMeta,
                    color = RaftTheme.colors.foreground,
                )
                if (windowsLeftOutText != null) {
                    RaftText(
                        text = windowsLeftOutText,
                        modifier = Modifier.testTag(AgentScreenTestTags.WindowsLeftOut),
                        style = RaftTheme.typography.monoMeta,
                        color = RaftTheme.colors.foregroundMuted,
                    )
                }
                if (drawnRelative != null) {
                    RaftText(
                        text = stringResource(Res.string.agent_screen_captured_at, drawnRelative),
                        style = RaftTheme.typography.monoMeta,
                        color = RaftTheme.colors.foregroundMuted,
                    )
                }
            }
        }
        item(key = "agent-screen-meter") {
            AgentScreenMeter(
                screen = screen,
                onPick = { windowId ->
                    val targetIdx = ordered.indexOfFirst { it.id == windowId }
                    if (targetIdx >= 0) {
                        // Two header items (summary + meter) precede window cards.
                        scope.launch { listState.animateScrollToItem(index = targetIdx + 2) }
                    }
                },
            )
        }
        itemsIndexed(items = ordered, key = { idx, window -> "win-$idx-${window.id}" }) { _, window ->
            AgentScreenWindowCard(win = window, step = screen.step)
        }
    }
}

@Composable
private fun AgentScreenMeter(
    screen: AgentScreenWire,
    onPick: (String) -> Unit,
) {
    val costed = remember(screen.windows) { screen.windows.filter { it.onScreen && it.tokens > 0L } }
    val used = remember(costed) { costed.sumOf { it.tokens } }
    val free = (screen.budget - used).coerceAtLeast(0L)
    val scale = maxOf(screen.budget, used, 1L)
    val meterLabel = stringResource(Res.string.agent_screen_meter)
    val lineStrong = RaftTheme.colors.lineStrong
    val foreground = RaftTheme.colors.foreground

    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(16.dp)
                .semantics { contentDescription = meterLabel }
                .testTag(AgentScreenTestTags.Meter),
        contentAlignment = Alignment.CenterStart,
    ) {
        val totalWidth = maxWidth
        Row(
            modifier = Modifier.fillMaxWidth().height(12.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            costed.forEach { win ->
                val segmentLabel =
                    stringResource(
                        Res.string.agent_screen_segment,
                        agentScreenWindowDisplayName(win),
                        formatAgentScreenNumber(win.tokens),
                    )
                val hue = agentScreenAppHue(win.app)
                Box(
                    modifier =
                        Modifier
                            .weight(win.tokens.toFloat())
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(hue.copy(alpha = 0.85f))
                            .raftClickable(
                                onClick = { onPick(win.id) },
                                role = Role.Button,
                                onClickLabel = segmentLabel,
                                shape = RoundedCornerShape(2.dp),
                            )
                            .semantics { contentDescription = segmentLabel }
                            .testTag(AgentScreenTestTags.meterSegment(win.id)),
                )
            }
            if (free > 0L) {
                val freeLabel = stringResource(Res.string.agent_screen_free, formatAgentScreenNumber(free))
                Canvas(
                    modifier =
                        Modifier
                            .weight(free.toFloat())
                            .fillMaxHeight()
                            .semantics { contentDescription = freeLabel },
                ) {
                    val strokePx = 1.dp.toPx()
                    drawRoundRect(
                        color = lineStrong,
                        topLeft = Offset(strokePx / 2f, strokePx / 2f),
                        size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                        style =
                            Stroke(
                                width = strokePx,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()), 0f),
                            ),
                    )
                }
            }
        }
        if (screen.budget > 0L) {
            val fraction = (screen.budget.toFloat() / scale.toFloat()).coerceIn(0f, 1f)
            val tickOffset = (totalWidth * fraction - 1.dp).coerceAtLeast(0.dp)
            Box(
                modifier =
                    Modifier
                        .offset(x = tickOffset)
                        .width(2.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(foreground),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentScreenWindowCard(
    win: AgentScreenWindow,
    step: Long,
) {
    var shut by remember(win.id) { mutableStateOf(false) }
    val hue = agentScreenAppHue(win.app)
    val fresh = win.onScreen && step > 0L && win.changedAt == step
    val hasLines = win.lines.isNotEmpty()
    val open = win.onScreen && !shut && hasLines
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val edgeColor = lerp(colors.lineHairline, hue, if (fresh) 0.70f else 0.30f)
    val appInk = lerp(colors.foreground, hue, 0.70f)
    val cardShape = RoundedCornerShape(8.dp)

    val borderModifier =
        if (win.onScreen) {
            Modifier.border(width = 1.dp, color = edgeColor, shape = cardShape)
        } else {
            Modifier.drawBehind {
                val strokePx = 1.dp.toPx()
                val radiusPx = 8.dp.toPx()
                drawRoundRect(
                    color = edgeColor,
                    topLeft = Offset(strokePx / 2f, strokePx / 2f),
                    size = Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                    style =
                        Stroke(
                            width = strokePx,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()), 0f),
                        ),
                )
            }
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .alpha(if (win.onScreen) 1f else 0.60f)
                .clip(cardShape)
                .background(colors.layerCard)
                .then(borderModifier)
                .testTag(AgentScreenTestTags.windowCard(win.id)),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .raftClickable(
                        onClick = { shut = !shut },
                        enabled = win.onScreen && hasLines,
                        role = Role.Button,
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = win.app,
                        style = typography.monoMeta.copy(fontWeight = FontWeight.SemiBold),
                        color = appInk,
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (win.title.isNotEmpty() && win.title != win.app) {
                        RaftText(
                            text = win.title,
                            style = typography.monoCode,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (win.focused) {
                        RaftBadge(
                            text = stringResource(Res.string.agent_screen_focused),
                            appearance = RaftBadgeAppearance.Soft,
                            variant = RaftBadgeVariant.Information,
                        )
                    }
                    if (fresh) {
                        RaftBadge(
                            text = stringResource(Res.string.agent_screen_fresh),
                            appearance = RaftBadgeAppearance.Soft,
                            variant = RaftBadgeVariant.Accent,
                        )
                    }
                    if (win.collapsed) {
                        RaftBadge(
                            text = stringResource(Res.string.agent_screen_collapsed),
                            appearance = RaftBadgeAppearance.Outline,
                            variant = RaftBadgeVariant.Muted,
                        )
                    }
                    if (win.onScreen) {
                        RaftText(
                            text = stringResource(Res.string.agent_screen_cost, formatAgentScreenNumber(win.tokens)),
                            style = typography.monoMeta.copy(fontFeatureSettings = "tnum"),
                            color = colors.foregroundMuted,
                            maxLines = 1,
                            softWrap = false,
                        )
                    } else {
                        RaftBadge(
                            text = stringResource(Res.string.agent_screen_off_screen),
                            appearance = RaftBadgeAppearance.Outline,
                            variant = RaftBadgeVariant.Muted,
                        )
                    }
                }
            }
            if (win.holding.isNotEmpty() && win.holding != win.title) {
                RaftText(
                    text = win.holding,
                    style = typography.monoMeta,
                    color = colors.foregroundMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (open) {
            RaftSeparator()
            AgentScreenWindowLines(
                win = win,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun AgentScreenWindowLines(
    win: AgentScreenWindow,
    modifier: Modifier = Modifier,
) {
    val cut = win.cut
    val at = (cut?.at ?: win.lines.size).coerceIn(0, win.lines.size)
    val head = remember(win.lines, at) { win.lines.subList(0, at) }
    val tail = remember(win.lines, at) { win.lines.subList(at, win.lines.size) }
    val cutText =
        cut?.let { c ->
            if (c.lines == 1) {
                stringResource(Res.string.agent_screen_cut_one, c.lines)
            } else {
                stringResource(Res.string.agent_screen_cut_other, c.lines)
            }
        }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (head.isNotEmpty()) {
            RaftText(
                text = head.joinToString("\n"),
                style = RaftTheme.typography.monoCode,
                color = RaftTheme.colors.foreground,
            )
        }
        if (cutText != null) {
            RaftText(
                text = cutText,
                modifier = Modifier.padding(vertical = 4.dp).testTag(AgentScreenTestTags.Cut),
                style = RaftTheme.typography.monoMeta.copy(fontStyle = FontStyle.Italic),
                color = RaftTheme.colors.foregroundMuted,
            )
        }
        if (tail.isNotEmpty()) {
            RaftText(
                text = tail.joinToString("\n"),
                style = RaftTheme.typography.monoCode,
                color = RaftTheme.colors.foreground,
            )
        }
    }
}
