package build.raft.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.RaftPickerTriggerSize
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.components.rememberRaftInteractionSource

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
    const val ScrollList = "agent-migration-target-scroll-list"
    const val Empty = "agent-migration-target-empty"
    const val FilterEmpty = "agent-migration-target-filter-empty"
    const val RuntimeFilterOff = "agent-migration-target-runtime-off"
    const val RuntimeReset = "agent-migration-target-runtime-reset"
    const val ThisDeviceBadge = "agent-migration-target-this-device"

    fun row(machineId: String): String = "agent-migration-target-row-$machineId"
    fun detailsButton(machineId: String): String = "agent-migration-target-details-$machineId"
    fun openComputer(machineId: String): String = "agent-migration-target-open-computer-$machineId"
    fun refreshUsage(machineId: String): String = "agent-migration-target-refresh-usage-$machineId"
    fun sortOption(sort: AgentMigrationTargetSort): String = "agent-migration-target-sort-${sort.storageKey}"
    fun runtimeOption(runtime: String): String = "agent-migration-target-runtime-$runtime"
    fun owner(machineId: String): String = "agent-migration-target-owner-$machineId"
    fun description(machineId: String): String = "agent-migration-target-description-$machineId"
    fun reason(machineId: String): String = "agent-migration-target-reason-$machineId"
    fun warning(machineId: String): String = "agent-migration-target-warning-$machineId"
    fun info(machineId: String): String = "agent-migration-target-info-$machineId"
    fun usage(machineId: String): String = "agent-migration-target-usage-$machineId"
    fun runtimeMarks(machineId: String): String = "agent-migration-target-runtimes-$machineId"
    fun runtimeMarkItem(machineId: String, markKey: String): String = "agent-migration-target-runtime-mark-$machineId-$markKey"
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
 * Icon-only Sort menu button (web `TargetSortMenu`, slock #17635): a square [RaftPickerTriggerButton] at control height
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
    var expanded by remember { mutableStateOf(false) }
    val applied = sort != AgentMigrationTargetSort.Recommended
    val sortLabel = agentMigrationTargetSortLabel(sort)
    val accessibleLabel = stringResource(Res.string.settings_computers_rack_sort_label, sortLabel)

    Box(modifier = modifier) {
        RaftPickerTriggerButton(
            onClick = { expanded = !expanded },
            hasValue = applied,
            enabled = enabled,
            size = RaftPickerTriggerSize.Control,
            onClickLabel = accessibleLabel,
            modifier =
                Modifier
                    .semantics { contentDescription = accessibleLabel }
                    .testTag(AgentMigrationTargetTestTags.SortButton),
        ) {
            AgentMigrationTargetSortIcon(sort = sort, size = 18.dp, color = LocalRaftContentColor.current)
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
 * Icon-only Runtime filter menu + clear button (web `TargetRuntimeFilter`, slock #17635, #19230):
 * off by default so every Computer is listed (at rest its button is the Cpu icon alone, named
 * "Runtime", unfilled, no ×); once runtimes are chosen, shows up to two runtime marks plus `"+N"`
 * (`infoSoft`), opens a multi-select checklist with per-runtime counts and `{agent} uses` badge
 * (unticking the last runtime turns the filter off), and renders a ghost × button beside it while
 * runtimes are chosen.
 */
/** Maximum runtime marks shown inside the filter trigger before collapsing the rest into `"+N"` (slock #17656). */
private const val MAX_FILTER_MARKS = 2

@Composable
internal fun AgentMigrationTargetRuntimeFilter(
    choices: List<AgentMigrationRuntimeChoice>,
    chosen: List<String>,
    agentRuntime: String?,
    agentName: String,
    enabled: Boolean,
    onToggle: (String) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (choices.isEmpty()) return
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    var expanded by remember { mutableStateOf(false) }

    val activeMarks =
        remember(choices, chosen) {
            val chosenSet = chosen.toSet()
            choices.filter { it.runtime in chosenSet }.map { it.runtime }
        }
    val off = activeMarks.isEmpty()
    val applied = !off
    val visibleMarks = activeMarks.take(MAX_FILTER_MARKS)
    val moreCount = (activeMarks.size - visibleMarks.size).coerceAtLeast(0)
    val oneSelected = activeMarks.size <= 1
    // Web TargetRuntimeFilter (slock #17656, #19230): at rest named "Runtime"; once runtimes are
    // chosen, accessible name lists every chosen runtime ("Runtime: Claude Code and Codex CLI").
    val accessibleLabel =
        if (off) {
            stringResource(Res.string.settings_computers_rack_filter_runtime)
        } else {
            val chosenNames = activeMarks.map { observeRuntimeCatalogDisplayName(it) }
            val summary = memberRemovalImpactJoinLocalized(chosenNames)
            stringResource(Res.string.agent_migration_target_runtime_label, summary)
        }

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            RaftPickerTriggerButton(
                onClick = { expanded = !expanded },
                hasValue = applied,
                enabled = enabled,
                size = RaftPickerTriggerSize.Control,
                horizontalPadding = if (oneSelected) 0.dp else 8.dp,
                contentGap = 4.dp,
                onClickLabel = accessibleLabel,
                modifier =
                    Modifier
                        .semantics { contentDescription = accessibleLabel }
                        .testTag(AgentMigrationTargetTestTags.RuntimeFilterButton),
            ) {
                val ink = LocalRaftContentColor.current
                if (off) {
                    RaftSlotIcon(
                        RaftLucideIconName.Cpu,
                        size = 18.dp,
                        color = ink,
                        modifier = Modifier.testTag(AgentMigrationTargetTestTags.RuntimeFilterOff),
                    )
                } else {
                    val markSize = if (activeMarks.size == 1) 20.dp else 16.dp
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
            }
            RaftDropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                alignEnd = true,
                minWidth = 240.dp,
            ) {
                RaftMenuLabel(text = stringResource(Res.string.agent_migration_target_runtime_heading))
                val agentLabel = agentName.trim()
                val agentRuntimeTrimmed = agentRuntime?.trim()?.takeIf { it.isNotEmpty() }
                choices.forEach { choice ->
                    val checked = choice.runtime in chosen
                    val rowEnabled = enabled
                    val label = observeRuntimeCatalogDisplayName(choice.runtime)
                    val rowInk = if (rowEnabled) colors.foreground else colors.foregroundDisabled
                    val iconInk = if (rowEnabled) colors.foregroundMuted else colors.foregroundDisabled
                    val itemShape = RoundedCornerShape(RaftRadius.Chip)
                    val interactionSource = rememberRaftInteractionSource()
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

/**
 * Collapses [runtimes] to one mark per product brand (web `TargetRuntimeMarks`, slock #17762):
 * `pi` / `pi-sdk` / `builtin` share Pi's mark, `kimi` / `kimi-sdk` share Kimi's, and runtimes
 * without a brand mark keep their own terminal icon. The signed-out slash shows only when every
 * runtime sharing a mark is signed out. Every deduplicated mark is kept: a row draws them all
 * (#proj-mobile:#572; no "at most 5, then +N").
 */
internal fun collapseAgentMigrationTargetRuntimeMarks(
    runtimes: List<AgentMigrationTargetRuntimeMarkState>,
): List<AgentMigrationTargetRuntimeMarkState> {
    if (runtimes.isEmpty()) return emptyList()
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
    return collapsed
}

/**
 * Web `TargetRuntimeMarks` (`TargetComputerList.tsx`, slock #17635 / #17762): inline row of
 * deduplicated runtime brand marks for a Computer, every one of them (#proj-mobile:#572), with a
 * diagonal 45° strike-through only when every runtime sharing a mark is signed out. Wider than
 * the row, the marks wrap onto the next line between two marks, never cutting one. Nothing is
 * tappable; the spoken description names every runtime in [runtimes].
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val marks = remember(runtimes) { collapseAgentMigrationTargetRuntimeMarks(runtimes) }
    FlowRow(
        modifier =
            modifier
                .semantics(mergeDescendants = true) { contentDescription = spoken }
                .testTag(testTag),
        // Web `inline-flex flex-wrap gap-1.5` (slock #18347): 6dp between marks, across and between lines.
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        marks.forEach { item ->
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
    }
}
