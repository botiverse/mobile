package build.raft.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.AgentMigrationTargetSort
import build.raft.app.data.observeRuntimeCatalogDisplayName
import build.raft.app.members.memberRemovalImpactJoinLocalized
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCheckboxIndicator
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuLabel
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke

/*
 * Toolbar controls and runtime marks for the Move Agent dialog's target picker
 * (web `TargetListControls.tsx` and `PixelAgentIcon.tsx`, botiverse/slock #17635).
 */

internal object AgentMigrationTargetTestTags {
    const val SortButton = "agent-migration-target-sort"
    const val RuntimeFilterButton = "agent-migration-target-runtime-filter"
    const val RuntimeClearButton = "agent-migration-target-runtime-clear"
    const val RuntimeMore = "agent-migration-target-runtime-more"
    const val ControlsRow = "agent-migration-target-controls"
    const val OrderCaption = "agent-migration-target-order-caption"
    const val Empty = "agent-migration-target-empty"
    const val FilterEmpty = "agent-migration-target-filter-empty"
    const val RuntimeShowAll = "agent-migration-target-runtime-show-all"
    const val RuntimeReset = "agent-migration-target-runtime-reset"
    const val ThisDeviceBadge = "agent-migration-target-this-device"

    fun sortOption(sort: AgentMigrationTargetSort): String = "agent-migration-target-sort-${sort.storageKey}"
    fun runtimeOption(runtime: String): String = "agent-migration-target-runtime-$runtime"
    fun owner(machineId: String): String = "agent-migration-target-owner-$machineId"
    fun description(machineId: String): String = "agent-migration-target-description-$machineId"
    fun reason(machineId: String): String = "agent-migration-target-reason-$machineId"
    fun warning(machineId: String): String = "agent-migration-target-warning-$machineId"
    fun info(machineId: String): String = "agent-migration-target-info-$machineId"
    fun infoSeparator(machineId: String): String = "agent-migration-target-info-sep-$machineId"
    fun runtimeMarks(machineId: String): String = "agent-migration-target-runtimes-$machineId"
    fun runtimeMarkItem(machineId: String, markKey: String): String = "agent-migration-target-runtime-mark-$machineId-$markKey"
    fun runtimeMarksMore(machineId: String): String = "agent-migration-target-runtimes-more-$machineId"
    fun groupHeading(group: AgentMigrationTargetGroup): String = "agent-migration-target-group-${group.name.lowercase()}"
}

/** One runtime mark shown on a target computer row, with optional signed-out strike-through. */
internal data class AgentMigrationTargetRuntimeMarkState(
    val runtime: String,
    val signedOut: Boolean,
)

// Web `PIXEL_AGENT_PATH` (`PixelAgentIcon.tsx`): 8x8 robot face sprite cells (x, y, width).
private val PixelAgentCells =
    listOf(
        Triple(1, 0, 6),
        Triple(0, 1, 1), Triple(7, 1, 1),
        Triple(0, 2, 1), Triple(2, 2, 1), Triple(5, 2, 1), Triple(7, 2, 1),
        Triple(0, 3, 1), Triple(2, 3, 1), Triple(5, 3, 1), Triple(7, 3, 1),
        Triple(0, 4, 1), Triple(7, 4, 1),
        Triple(0, 5, 1), Triple(3, 5, 2), Triple(7, 5, 1),
        Triple(0, 6, 1), Triple(7, 6, 1),
        Triple(1, 7, 6),
    )

/**
 * Web `PixelAgentIcon` (`PixelAgentIcon.tsx`, slock #17635): mono 8x8 pixel face for "Fewest agents",
 * drawn at 16dp centered inside [size] so its cells stay crisp.
 */
@Composable
internal fun AgentMigrationPixelAgentIcon(
    size: Dp,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.size(16.dp)) {
            val cell = this.size.width / 8f
            PixelAgentCells.forEach { (x, y, w) ->
                drawRect(
                    color = color,
                    topLeft = Offset(x * cell, y * cell),
                    size = Size(w * cell, cell),
                )
            }
        }
    }
}

@Composable
internal fun agentMigrationTargetSortLabel(sort: AgentMigrationTargetSort): String =
    when (sort) {
        AgentMigrationTargetSort.Recommended -> stringResource(Res.string.agent_migration_target_sort_recommended)
        AgentMigrationTargetSort.Usage -> stringResource(Res.string.agent_migration_target_sort_usage)
        AgentMigrationTargetSort.Agents -> stringResource(Res.string.agent_migration_target_sort_agents)
        AgentMigrationTargetSort.Name -> stringResource(Res.string.settings_computers_rack_sort_name)
    }

@Composable
private fun AgentMigrationTargetSortIcon(
    sort: AgentMigrationTargetSort,
    size: Dp,
    color: Color,
) {
    when (sort) {
        AgentMigrationTargetSort.Recommended -> RaftSlotIcon(RaftLucideIconName.Sparkles, size = size, color = color)
        AgentMigrationTargetSort.Usage -> RaftSlotIcon(RaftLucideIconName.Gauge, size = size, color = color)
        AgentMigrationTargetSort.Agents -> AgentMigrationPixelAgentIcon(size = size, color = color)
        AgentMigrationTargetSort.Name -> RaftSlotIcon(RaftLucideIconName.ArrowDownAZ, size = size, color = color)
    }
}

/**
 * Icon-only Sort menu button (web `TargetSortMenu`, slock #17635): square button at control height
 * showing the active sort icon, tinted `infoSoft` when a non-default sort is applied.
 */
@Composable
internal fun AgentMigrationTargetSortMenu(
    sort: AgentMigrationTargetSort,
    onSelect: (AgentMigrationTargetSort) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = RaftTheme.colors
    val height = RaftTheme.controls.height
    var expanded by remember { mutableStateOf(false) }
    val applied = sort != AgentMigrationTargetSort.Recommended
    val sortLabel = agentMigrationTargetSortLabel(sort)
    val accessibleLabel = stringResource(Res.string.settings_computers_rack_sort_label, sortLabel)
    val shape = RoundedCornerShape(RaftTheme.controls.controlRadius)
    val fill =
        when {
            !enabled -> colors.fillMuted
            applied -> colors.infoSoft
            else -> Color.Transparent
        }
    val ink = if (enabled) colors.foreground else colors.foregroundDisabled

    Box(modifier = modifier) {
        Box(
            modifier =
                Modifier
                    .size(height)
                    .background(fill, shape)
                    .then(
                        if (!applied || !enabled) {
                            Modifier.border(RaftStroke.Hairline, colors.lineSeam, shape)
                        } else {
                            Modifier
                        }
                    )
                    .raftClickable(
                        onClick = { expanded = !expanded },
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = accessibleLabel,
                        shape = shape,
                        tier = RaftHoverTier.Medium,
                        surface = RaftPressSurface.Paper,
                    )
                    .semantics { contentDescription = accessibleLabel }
                    .testTag(AgentMigrationTargetTestTags.SortButton),
            contentAlignment = Alignment.Center,
        ) {
            AgentMigrationTargetSortIcon(sort = sort, size = 18.dp, color = ink)
        }
        RaftDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            alignEnd = true,
            minWidth = 220.dp,
        ) {
            RaftMenuLabel(text = stringResource(Res.string.agent_migration_target_sort_heading))
            AgentMigrationTargetSort.entries.forEach { option ->
                val optionInk = if (enabled) colors.foregroundMuted else colors.foregroundDisabled
                RaftMenuItem(
                    text = agentMigrationTargetSortLabel(option),
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                    checked = option == sort,
                    leadingIcon = { AgentMigrationTargetSortIcon(sort = option, size = 16.dp, color = optionInk) },
                    modifier = Modifier.testTag(AgentMigrationTargetTestTags.sortOption(option)),
                )
            }
        }
    }
}

/**
 * Icon-only Runtime filter menu + clear button (web `TargetRuntimeFilter`, slock #17635):
 * shows the chosen runtime marks inside the trigger button (`infoSoft` when non-default), opens
 * a multi-select checklist with per-runtime counts and `{agent} uses` badge (last checked runtime
 * cannot be unchecked), and renders a ghost × button beside it while non-default.
 */
/** Maximum runtime marks shown inside the filter trigger before collapsing the rest into `"+N"` (slock #17656). */
private const val MAX_FILTER_MARKS = 2

@Composable
internal fun AgentMigrationTargetRuntimeFilter(
    choices: List<AgentMigrationRuntimeChoice>,
    chosen: List<String>,
    agentRuntime: String?,
    agentName: String,
    isDefault: Boolean,
    enabled: Boolean,
    onToggle: (String) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (choices.isEmpty()) return
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val height = RaftTheme.controls.height
    var expanded by remember { mutableStateOf(false) }

    val activeMarks =
        remember(choices, chosen) {
            val chosenSet = chosen.toSet()
            choices.filter { it.runtime in chosenSet }.map { it.runtime }
        }
    val marksToDraw = activeMarks.ifEmpty { listOfNotNull(choices.firstOrNull()?.runtime) }
    val visibleMarks = marksToDraw.take(MAX_FILTER_MARKS)
    val moreCount = (marksToDraw.size - visibleMarks.size).coerceAtLeast(0)
    val oneSelected = marksToDraw.size <= 1
    // Web TargetRuntimeFilter (slock #17656): accessible name always lists every chosen runtime
    // ("Runtime: Claude Code, Codex CLI, and Gemini CLI") instead of "All" or "N runtimes".
    val chosenNames = marksToDraw.map { observeRuntimeCatalogDisplayName(it) }
    val summary = memberRemovalImpactJoinLocalized(chosenNames)
    val accessibleLabel = stringResource(Res.string.agent_migration_target_runtime_label, summary)
    val shape = RoundedCornerShape(RaftTheme.controls.controlRadius)
    val applied = !isDefault
    val fill =
        when {
            !enabled -> colors.fillMuted
            applied -> colors.infoSoft
            else -> Color.Transparent
        }
    val ink = if (enabled) colors.foreground else colors.foregroundDisabled

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Row(
                modifier =
                    Modifier
                        .height(height)
                        .widthIn(min = height)
                        .background(fill, shape)
                        .then(
                            if (!applied || !enabled) {
                                Modifier.border(RaftStroke.Hairline, colors.lineSeam, shape)
                            } else {
                                Modifier
                            }
                        )
                        .raftClickable(
                            onClick = { expanded = !expanded },
                            enabled = enabled,
                            role = Role.Button,
                            onClickLabel = accessibleLabel,
                            shape = shape,
                            tier = RaftHoverTier.Medium,
                            surface = RaftPressSurface.Paper,
                        )
                        .padding(horizontal = if (oneSelected) 0.dp else 8.dp)
                        .semantics { contentDescription = accessibleLabel }
                        .testTag(AgentMigrationTargetTestTags.RuntimeFilterButton),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val markSize = if (marksToDraw.size == 1) 20.dp else 16.dp
                visibleMarks.forEach { runtimeId ->
                    RaftRuntimeMark(runtimeId = runtimeId, color = ink, size = markSize)
                }
                if (moreCount > 0) {
                    RaftText(
                        text = "+$moreCount",
                        style = typography.footnote.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                        color = ink,
                        maxLines = 1,
                        modifier =
                            Modifier.clearAndSetSemantics {
                                testTag = AgentMigrationTargetTestTags.RuntimeMore
                            },
                    )
                }
            }
            RaftDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                alignEnd = true,
                minWidth = 240.dp,
            ) {
                RaftMenuLabel(text = stringResource(Res.string.agent_migration_target_runtime_heading))
                val keepOneDesc = stringResource(Res.string.agent_migration_target_runtime_keep_one)
                val agentLabel = agentName.trim()
                val agentRuntimeTrimmed = agentRuntime?.trim()?.takeIf { it.isNotEmpty() }
                choices.forEach { choice ->
                    val checked = choice.runtime in chosen
                    val isLast = checked && chosen.size <= 1
                    val rowEnabled = enabled && !isLast
                    val label = observeRuntimeCatalogDisplayName(choice.runtime)
                    val rowInk = if (rowEnabled) colors.foreground else colors.foregroundDisabled
                    val iconInk = if (rowEnabled) colors.foregroundMuted else colors.foregroundDisabled
                    val itemShape = RoundedCornerShape(RaftRadius.Chip)
                    val interactionSource = remember { MutableInteractionSource() }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .raftClickable(
                                    onClick = { onToggle(choice.runtime) },
                                    enabled = rowEnabled,
                                    role = Role.Checkbox,
                                    shape = itemShape,
                                    tier = RaftHoverTier.Highlight,
                                    surface = RaftPressSurface.Paper,
                                    interactionSource = interactionSource,
                                )
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .semantics {
                                    toggleableState = ToggleableState(checked)
                                    if (isLast) stateDescription = keepOneDesc
                                }
                                .testTag(AgentMigrationTargetTestTags.runtimeOption(choice.runtime)),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RaftCheckboxIndicator(checked = checked, enabled = rowEnabled)
                        RaftRuntimeMark(runtimeId = choice.runtime, color = iconInk, size = 16.dp)
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RaftText(
                                text = label,
                                style = typography.subhead,
                                color = rowInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (agentRuntimeTrimmed != null && agentRuntimeTrimmed in choice.runtimes && agentLabel.isNotEmpty()) {
                                RaftBadge(
                                    text = stringResource(Res.string.agent_migration_target_runtime_agent_uses, agentLabel),
                                    appearance = RaftBadgeAppearance.Soft,
                                    variant = RaftBadgeVariant.Muted,
                                )
                            }
                        }
                        RaftText(
                            text = choice.count.toString(),
                            style = typography.monoMeta,
                            color = if (rowEnabled) colors.foregroundHint else colors.foregroundDisabled,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        if (applied) {
            RaftIconButton(
                onClick = onReset,
                tooltip = stringResource(Res.string.agent_migration_target_runtime_clear),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Lg,
                enabled = enabled,
                modifier = Modifier.testTag(AgentMigrationTargetTestTags.RuntimeClearButton),
            ) {
                RaftGlyphIcon(RaftGlyph.X, size = 16.dp)
            }
        }
    }
}

/** Maximum distinct brand marks shown on one target computer row before collapsing the rest into `"+N"`. */
internal const val AGENT_MIGRATION_MAX_ROW_RUNTIME_MARKS = 5

/** Deduplicated visible marks and `"+N"` overflow count for a target computer row. */
internal data class AgentMigrationTargetRuntimeMarksLayout(
    val visible: List<AgentMigrationTargetRuntimeMarkState>,
    val overflowCount: Int,
)

/**
 * Collapses [runtimes] to one mark per product brand (web `TargetRuntimeMarks`, slock #17762):
 * `pi` / `pi-sdk` / `builtin` share Pi's mark, `kimi` / `kimi-sdk` share Kimi's, and runtimes
 * without a brand mark keep their own terminal icon. The signed-out slash shows only when every
 * runtime sharing a mark is signed out. At most [maxVisible] deduplicated marks are rendered; any
 * remaining deduplicated marks are counted in [AgentMigrationTargetRuntimeMarksLayout.overflowCount].
 */
internal fun collapseAgentMigrationTargetRuntimeMarks(
    runtimes: List<AgentMigrationTargetRuntimeMarkState>,
    maxVisible: Int = AGENT_MIGRATION_MAX_ROW_RUNTIME_MARKS,
): AgentMigrationTargetRuntimeMarksLayout {
    if (runtimes.isEmpty()) return AgentMigrationTargetRuntimeMarksLayout(emptyList(), 0)
    val collapsed = mutableListOf<AgentMigrationTargetRuntimeMarkState>()
    val indexByKey = HashMap<String, Int>()
    for (item in runtimes) {
        val key = RaftRuntimeMarks.markGroupKey(item.runtime)
        val existingIndex = indexByKey[key]
        if (existingIndex != null) {
            val existing = collapsed[existingIndex]
            collapsed[existingIndex] = existing.copy(signedOut = existing.signedOut && item.signedOut)
        } else {
            indexByKey[key] = collapsed.size
            collapsed += item
        }
    }
    val limit = maxVisible.coerceAtLeast(0)
    val visible = collapsed.take(limit)
    val overflow = (collapsed.size - visible.size).coerceAtLeast(0)
    return AgentMigrationTargetRuntimeMarksLayout(visible = visible, overflowCount = overflow)
}

/**
 * Web `TargetRuntimeMarks` (`TargetComputerList.tsx`, slock #17635 / #17762): inline row of
 * deduplicated runtime brand marks for a Computer (capped at [AGENT_MIGRATION_MAX_ROW_RUNTIME_MARKS]
 * plus `"+N"`), with a diagonal 45° strike-through only when every runtime sharing a mark is
 * signed out. The spoken description still names every runtime in [runtimes].
 */
@Composable
internal fun AgentMigrationTargetRuntimeMarks(
    machineId: String,
    runtimes: List<AgentMigrationTargetRuntimeMarkState>,
    color: Color,
    testTag: String = AgentMigrationTargetTestTags.runtimeMarks(machineId),
    modifier: Modifier = Modifier,
) {
    if (runtimes.isEmpty()) return
    val haloColor = RaftTheme.colors.layerCard
    val typography = RaftTheme.typography
    val names =
        runtimes.map { item ->
            val display = observeRuntimeCatalogDisplayName(item.runtime)
            if (item.signedOut) {
                stringResource(Res.string.agent_migration_target_runtime_signed_out, display)
            } else {
                display
            }
        }
    val spoken = names.joinToString(", ")
    val marksLayout = remember(runtimes) { collapseAgentMigrationTargetRuntimeMarks(runtimes) }
    Row(
        modifier =
            modifier
                .semantics(mergeDescendants = true) { contentDescription = spoken }
                .testTag(testTag),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        marksLayout.visible.forEach { item ->
            val markKey = RaftRuntimeMarks.markGroupKey(item.runtime)
            Box(
                modifier =
                    Modifier
                        .size(14.dp)
                        .testTag(AgentMigrationTargetTestTags.runtimeMarkItem(machineId, markKey))
                        .then(
                            if (item.signedOut) {
                                Modifier.drawWithContent {
                                    drawContent()
                                    val inset = 1.dp.toPx()
                                    val start = Offset(inset, size.height - inset)
                                    val end = Offset(size.width - inset, inset)
                                    drawLine(
                                        color = haloColor,
                                        start = start,
                                        end = end,
                                        strokeWidth = 3.dp.toPx(),
                                        cap = StrokeCap.Round,
                                    )
                                    drawLine(
                                        color = color,
                                        start = start,
                                        end = end,
                                        strokeWidth = 1.5.dp.toPx(),
                                        cap = StrokeCap.Round,
                                    )
                                }
                            } else {
                                Modifier
                            }
                        ),
                contentAlignment = Alignment.Center,
            ) {
                RaftRuntimeMark(runtimeId = item.runtime, color = color, size = 14.dp)
            }
        }
        if (marksLayout.overflowCount > 0) {
            RaftText(
                text = "+${marksLayout.overflowCount}",
                style = typography.footnote.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"),
                color = color,
                maxLines = 1,
                modifier =
                    Modifier.clearAndSetSemantics {
                        this.testTag = AgentMigrationTargetTestTags.runtimeMarksMore(machineId)
                    },
            )
        }
    }
}
