package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.data.RuntimeAccountUsageKey
import build.raft.app.data.RuntimeAccountUsageLoad
import build.raft.app.data.RuntimeAccountUsageRead
import build.raft.app.data.RuntimeQuotaLineCopy
import build.raft.app.data.RuntimeQuotaSummary
import build.raft.app.data.canViewMachineRuntimeAccountUsage
import build.raft.app.data.RuntimeQuotaLinePart
import build.raft.app.data.runtimeQuotaLineParts
import build.raft.app.data.summarizeRuntimeQuota
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.members.diagnosticsLabel
import build.raft.app.members.membersRuntimeAccountUsageKey
import build.raft.app.members.shownRuntimeAccountUsage
import build.raft.designsystem.components.RaftCombobox
import build.raft.designsystem.components.RaftFieldState
import build.raft.designsystem.components.LocalRaftFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftComboboxListAction
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftSelectTrigger
import build.raft.designsystem.theme.LocalRaftContentColor
import kotlinx.coroutines.launch

/**
 * One option of a machine/runtime picker that may carry a compact quota line: the usage of
 * [runtimeId] on [machineId]. [attachedByCurrentUser] and [creatorId] are the machine's facts
 * for [canViewMachineRuntimeAccountUsage]; when [machineFactsKnown] is false (a picker that
 * only knows the machine id) the server alone decides (a 403 shows no line).
 */
internal data class RuntimeQuotaRequest(
    val optionId: String,
    val machineId: String?,
    val runtimeId: String?,
    val machineFactsKnown: Boolean = false,
    val attachedByCurrentUser: Boolean = false,
    val creatorId: String? = null
)

/** Whether [access]'s viewer may see [request]'s machine usage (unknown facts: ask the server). */
internal fun MembersRuntimeAccountUsageAccess.mayRead(request: RuntimeQuotaRequest): Boolean {
    val who = viewer ?: return true
    if (!request.machineFactsKnown) return true
    return canViewMachineRuntimeAccountUsage(
        attachedByCurrentUser = request.attachedByCurrentUser,
        creatorId = request.creatorId,
        currentUserId = who.currentUserId,
        canEditMachines = who.canEditMachines
    )
}

/** The usage key of each request [access] may read, by option id. */
internal fun runtimeQuotaKeys(
    access: MembersRuntimeAccountUsageAccess?,
    requests: List<RuntimeQuotaRequest>
): Map<String, RuntimeAccountUsageKey> {
    if (access == null) return emptyMap()
    return requests
        .filter { access.mayRead(it) }
        .mapNotNull { request -> membersRuntimeAccountUsageKey(access, request.runtimeId, request.machineId)?.let { request.optionId to it } }
        .toMap()
}

/** The compact line facts of a usage [load], or null when it has nothing to show. */
internal fun RuntimeAccountUsageLoad?.quotaSummary(key: RuntimeAccountUsageKey): RuntimeQuotaSummary? =
    (this as? RuntimeAccountUsageLoad.Loaded)?.let { summarizeRuntimeQuota(key.provider, it.read) }

@Composable
internal fun rememberRuntimeQuotaLineCopy(): RuntimeQuotaLineCopy {
    val fiveHour = stringResource(Res.string.runtime_quota_window_five_hour)
    val week = stringResource(Res.string.runtime_quota_window_week)
    val used = stringResource(Res.string.runtime_quota_used, "\u0001", "\u0002")
    val usedUp = stringResource(Res.string.runtime_quota_used_up, "\u0001", "\u0002")
    val usedUpNoReset = stringResource(Res.string.runtime_quota_used_up_no_reset, "\u0001")
    val attention = stringResource(Res.string.runtime_quota_attention, "\u0001")
    val onCredits = stringResource(Res.string.runtime_quota_on_credits, "\u0001")
    return remember(fiveHour, week, used, usedUp, usedUpNoReset, attention, onCredits) {
        RuntimeQuotaLineCopy(
            fiveHour = fiveHour,
            week = week,
            used = { window, percent -> used.replace("\u0001", window).replace("\u0002", percent) },
            usedUp = { window, reset -> usedUp.replace("\u0001", window).replace("\u0002", reset) },
            usedUpNoReset = { window -> usedUpNoReset.replace("\u0001", window) },
            attention = { plan -> attention.replace("\u0001", plan) },
            onCredits = { window -> onCredits.replace("\u0001", window) },
        )
    }
}

/** The reading's `collectedAt` timestamp when [this] carries a snapshot, else null. */
internal fun RuntimeAccountUsageLoad?.availableCollectedAtOrNull(): String? =
    ((this as? RuntimeAccountUsageLoad.Loaded)?.read as? RuntimeAccountUsageRead.Available)?.snapshot?.collectedAt

/**
 * Whether [after] is a newer reading replacing an earlier known entry [before] (web
 * `useTargetUsageReads`, botiverse/slock #19332): the first read (`before == null`) is never
 * counted as newer; replacing missing/failed or an earlier `collectedAt` with a snapshot whose
 * `collectedAt` differs is.
 */
internal fun runtimeAccountUsageReadingIsNewer(
    before: RuntimeAccountUsageLoad?,
    after: RuntimeAccountUsageLoad,
): Boolean {
    if (before == null) return false
    val afterAt = after.availableCollectedAtOrNull() ?: return false
    return afterAt != before.availableCollectedAtOrNull()
}

/**
 * The usage read of each of [requests] [access] may read, by option id: absent while it loads.
 * Reads go through [access]'s store (60 s cache, one request per key in flight) and follow
 * [SharedRuntimeAccountUsageStore.cacheChanges] so a manual refresh or open-time GET updates both
 * the details sheet and the row's quota line; nothing is read without [access] (no usage on this
 * route) or for a machine the viewer may not see.
 */
@Composable
internal fun rememberRuntimeQuotaLoads(
    access: MembersRuntimeAccountUsageAccess?,
    requests: List<RuntimeQuotaRequest>
): RuntimeQuotaLoads {
    val keys = remember(access, requests) { runtimeQuotaKeys(access, requests) }
    val loads = remember(access) { mutableStateMapOf<RuntimeAccountUsageKey, RuntimeAccountUsageLoad>() }
    var newerReadings by remember(access) { mutableIntStateOf(0) }
    val keySet = remember(keys) { keys.values.toSet() }
    LaunchedEffect(access, keySet) {
        val store = access?.store ?: return@LaunchedEffect
        if (keySet.isEmpty()) return@LaunchedEffect
        fun record(key: RuntimeAccountUsageKey, value: RuntimeAccountUsageLoad, preserveLoadedOnFailure: Boolean) {
            val shown = value.shownRuntimeAccountUsage() ?: return
            val before = loads[key]
            if (preserveLoadedOnFailure && shown is RuntimeAccountUsageLoad.Failed && before is RuntimeAccountUsageLoad.Loaded) {
                return
            }
            if (runtimeAccountUsageReadingIsNewer(before, shown)) {
                newerReadings += 1
            }
            loads[key] = shown
        }
        launch {
            store.cacheChanges.collect { change ->
                if (change.key in keySet) {
                    record(change.key, change.value, preserveLoadedOnFailure = true)
                }
            }
        }
        keySet.filter { it !in loads }.forEach { key ->
            launch {
                val result = store.read(key)
                access.log("runtime_quota_read provider=${key.provider.wire} result=${result.diagnosticsLabel()}")
                if (result is RuntimeAccountUsageLoad.Superseded) {
                    access.onIdentityChanged()
                } else {
                    record(key, result, preserveLoadedOnFailure = false)
                }
            }
        }
    }
    return RuntimeQuotaLoads(
        keys = keys,
        loads = keys.mapNotNull { (optionId, key) -> loads[key]?.let { optionId to it } }.toMap(),
        newerReadings = newerReadings,
    )
}

/**
 * What [rememberRuntimeQuotaLoads] read: the [keys] it may read, the [loads] that came back, and
 * [newerReadings] (how many times a newer snapshot replaced an earlier entry, used by the Move
 * dialog to re-read `/agents/:id/migration-targets`).
 */
internal data class RuntimeQuotaLoads(
    val keys: Map<String, RuntimeAccountUsageKey>,
    val loads: Map<String, RuntimeAccountUsageLoad>,
    val newerReadings: Int = 0,
)

/**
 * The compact quota line of each option of [quota] that has one, by option id, in pieces
 * ([runtimeQuotaLineParts]); reset times read relative to now.
 */
@Composable
internal fun rememberRuntimeQuotaLineParts(quota: RuntimeQuotaLoads): Map<String, List<RuntimeQuotaLinePart>> =
    rememberRuntimeQuotaLineParts(quota.summaries())

/** The compact line facts of each option of [this] that has one, by option id, in [keys]' order. */
internal fun RuntimeQuotaLoads.summaries(): List<Pair<String, RuntimeQuotaSummary>> =
    keys.mapNotNull { (optionId, key) -> loads[optionId].quotaSummary(key)?.let { optionId to it } }

/** The compact quota line of each of [summaries], by option id, in pieces ([runtimeQuotaLineParts]). */
@Composable
internal fun rememberRuntimeQuotaLineParts(summaries: List<Pair<String, RuntimeQuotaSummary>>): Map<String, List<RuntimeQuotaLinePart>> {
    val copy = rememberRuntimeQuotaLineCopy()
    val timeContext = currentRaftTimeContextProvider?.current
    // Reset words for every used-up window, resolved in composition, as the usage card and the
    // rack count them (web `usageResetText`, slock #14717): "in 5 days"; a reset already past "3 hours ago".
    val resetLabels =
        summaries
            .flatMap { (_, summary) -> summary.segments.mapNotNull { if (it.usedUp && !it.onCredits) it.resetsAt else null } }
            .distinct()
            .associateWith { computerRuntimeUsageResetText(it, timeContext) }
    return summaries.associate { (optionId, summary) -> optionId to runtimeQuotaLineParts(summary, copy) { resetLabels[it] } }
}

/** The compact quota line of each of [requests] that has one, by option id ([rememberRuntimeQuotaLoads]). */
@Composable
internal fun rememberRuntimeQuotaLines(
    access: MembersRuntimeAccountUsageAccess?,
    requests: List<RuntimeQuotaRequest>
): Map<String, String> =
    rememberRuntimeQuotaLineParts(rememberRuntimeQuotaLoads(access, requests))
        .mapValues { (_, parts) -> parts.joinToString(" · ") { it.text } }

/** The machine a runtime picker reads quota lines on, and its facts when they are known. */
internal data class RuntimeQuotaMachine(
    val machineId: String,
    val factsKnown: Boolean = false,
    val attachedByCurrentUser: Boolean = false,
    val creatorId: String? = null,
    /**
     * The usage access read outside a dialog (dialog content is hosted at the page root, where
     * the route's [LocalMembersRuntimeAccountUsageAccess] does not reach); null: the local.
     */
    val access: MembersRuntimeAccountUsageAccess? = null
) {
    fun request(optionId: String, runtimeId: String?): RuntimeQuotaRequest =
        RuntimeQuotaRequest(
            optionId = optionId,
            machineId = machineId,
            runtimeId = runtimeId,
            machineFactsKnown = factsKnown,
            attachedByCurrentUser = attachedByCurrentUser,
            creatorId = creatorId
        )
}

internal fun SharedCreateAgentMachineOption.quotaMachine(): RuntimeQuotaMachine =
    RuntimeQuotaMachine(id, factsKnown = usageFactsKnown, attachedByCurrentUser = attachedByCurrentUser, creatorId = creatorId)

/** This computer's quota line request for [runtimeId] (the create dialog's computer picker). */
internal fun SharedCreateAgentMachineOption.quotaRequest(runtimeId: String?): RuntimeQuotaRequest = quotaMachine().request(id, runtimeId)

/**
 * A machine or runtime picker as the web's: a select at any count ([RaftCombobox]: the list
 * under the trigger up to 10, a searchable sheet beyond), with the shared search and no-match words.
 * With no options at all it is a disabled Select showing [emptyLabel] (or [placeholder]).
 */
@Composable
internal fun RuntimePickerChoice(
    value: String?,
    options: List<RaftComboboxOption<String>>,
    onValueChange: (String) -> Unit,
    title: String,
    placeholder: String,
    enabled: Boolean,
    emptyLabel: String? = null,
    optionLeading: (@Composable (RaftComboboxOption<String>) -> Unit)? = null,
    listAction: RaftComboboxListAction? = null
) {
    if (options.isEmpty() && listAction == null) {
        RaftSelectTrigger(value = emptyLabel, onClick = {}, placeholder = placeholder, enabled = false)
        return
    }
    val noMatches = stringResource(Res.string.runtime_picker_no_matches, "\u0001")
    // Web CreateAgentDialog / EditAgentDialog: a select at any count, never radios (artin
    // 2026-11-02). raft-ui ComboboxSelect: the list under the trigger, a searchable sheet past ten.
    // A form field (its label sits above it): the value in the field type, regular, as the web's
    // Select in a Field, not the standalone select's semibold.
    CompositionLocalProvider(LocalRaftFieldState provides RaftFieldState(enabled = enabled, label = title, inField = true)) {
        RaftCombobox(
            value = value,
            options = options,
            onValueChange = onValueChange,
            title = title,
            emptyText = { query -> noMatches.replace("\u0001", query) },
            placeholder = placeholder,
            searchPlaceholder = stringResource(Res.string.runtime_picker_search),
            enabled = enabled,
            label = title,
            optionLeading = optionLeading,
            listAction = listAction
        )
    }
}

/**
 * The runtime picker of the create and edit dialogs (web parity, botiverse/slock #11783 /
 * #11794 / #11822): [rows] grouped by what this computer can run, each runtime with, on
 * [quotaMachine], its compact quota line as its description, and Show All Supported / Show
 * Installed Only as the list's last row when [onShowAllChange] has something to toggle.
 */
@Composable
internal fun RuntimeSelectChoice(
    runtime: String,
    rows: RuntimePickerRows,
    showAll: Boolean,
    onShowAllChange: (Boolean) -> Unit,
    quotaMachine: RuntimeQuotaMachine?,
    enabled: Boolean,
    emptyLabel: String?,
    onSelect: (String) -> Unit
) {
    val quotaLines =
        rememberRuntimeQuotaLines(
            quotaMachine?.access ?: LocalMembersRuntimeAccountUsageAccess.current,
            remember(rows, quotaMachine) {
                if (quotaMachine == null) emptyList() else rows.rows.map { quotaMachine.request(it.id, it.id) }
            }
        )
    val copy = rememberRuntimePickerCopy()
    val options = runtimePickerOptions(rows.rows, copy, quotaLines)
    val iconsById = remember(rows) { rows.rows.mapNotNull { row -> row.icon?.let { row.id to it } }.toMap() }
    val showAllLabel = stringResource(Res.string.runtime_picker_show_all_supported)
    val installedOnlyLabel = stringResource(Res.string.runtime_picker_show_installed_only)
    RuntimePickerChoice(
        value = runtime.takeIf { id -> options.any { it.value == id } },
        options = options,
        onValueChange = onSelect,
        title = stringResource(Res.string.agent_create_label_runtime),
        placeholder = stringResource(Res.string.agent_create_placeholder_select_runtime),
        enabled = enabled,
        emptyLabel = emptyLabel,
        optionLeading = { option ->
            RaftRuntimeMark(
                runtimeId = option.value,
                color = LocalRaftContentColor.current,
                size = 16.dp,
                icon = iconsById[option.value],
            )
        },
        listAction =
            if (rows.canToggle) {
                RaftComboboxListAction(if (showAll) installedOnlyLabel else showAllLabel) { onShowAllChange(!showAll) }
            } else {
                null
            }
    )
}
