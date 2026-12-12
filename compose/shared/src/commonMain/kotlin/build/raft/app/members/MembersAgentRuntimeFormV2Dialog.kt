package build.raft.app.members

import build.raft.app.resources.*
import build.raft.app.runtimeFormV2ShownErrors
import build.raft.app.thread.key
import build.raft.app.withRaftFontWeight
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftButtonSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import build.raft.app.data.DataResult
import build.raft.app.components.RaftUiBanner
import build.raft.app.components.RaftUiBannerSize
import build.raft.app.components.RaftUiBannerStatus
import build.raft.app.data.RuntimeFormV2Availability
import build.raft.app.data.SharedCreateAgentFormStore
import build.raft.app.data.SharedCreateAgentRuntimeCatalog
import build.raft.app.data.ExistingAgentRuntimeOptions
import build.raft.app.data.SharedCreateAgentRuntimeOption
import build.raft.app.data.currentRuntimeFormV2Availability
import build.raft.app.data.runtimeFormV2Availability
import build.raft.app.data.runtimeform.v2.RUNTIME_FORM_V2_FORM_REVISION_STALE
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Access
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Loaded
import build.raft.app.data.runtimeform.v2.RuntimeFormV2SubmitBody
import build.raft.app.data.runtimeform.v2.applyRuntimeFormV2Change
import build.raft.app.data.runtimeform.v2.initialRuntimeFormV2Values
import build.raft.app.data.runtimeform.v2.runtimeFormV2Submission
import build.raft.app.data.runtimeform.v2.runtimeFormV2ValuesAfterSourceReload
import build.raft.app.data.runtimeform.v2.validateRuntimeFormV2
import build.raft.app.fill
import build.raft.app.localized
import build.raft.app.members.localized
import build.raft.app.membersAgentModelLimitsWarningInEditor
import build.raft.app.model.MemberId
import build.raft.app.rememberRuntimeFormV2SourceRefresh
import build.raft.app.rememberRuntimeModelUpgradeTarget
import build.raft.app.rememberSameComputerEnvVarCopySource
import build.raft.app.data.BundledRuntimeCatalog
import build.raft.app.data.RaftRuntimeCatalogNames
import build.raft.app.data.runtimeCatalogDisplayName
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.EnsureServerRuntimeCatalog
import build.raft.app.MembersAgentModelLimitsWarning
import build.raft.app.RaftColor
import build.raft.app.RaftDialogFooter
import build.raft.app.RaftDialogPresentation
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftType
import build.raft.app.RaftUnifiedDialog
import build.raft.app.RuntimeEnvVarsCopySource
import build.raft.app.RuntimeFormV2Fields
import build.raft.app.RuntimeFormV2RuntimeSection
import build.raft.designsystem.components.RaftFormSpacing
import build.raft.app.RuntimeQuotaMachine
import build.raft.app.rememberRuntimeFieldRescan
import build.raft.app.rememberRuntimeRescanViewer
import build.raft.app.runtimeRescanMachineOf
import build.raft.app.runtimeRescanRequest
import build.raft.app.components.RaftSlotIcon
import androidx.compose.foundation.layout.widthIn

/**
 * Edit an agent's runtime settings through runtime form v2: the same form create
 * uses, prefilled by the server (`GET /agents/:id/runtime-form`). writeOnly fields
 * start blank, and blank means "keep the stored value". As on web, a Runtime
 * select sits at the top (options from this agent's computer, [machineRuntimeIds]).
 * Picking another runtime loads that runtime's create form
 * (`…/machines/:machineId/runtime-forms/v2/:runtimeId`, nothing prefilled, no secret to
 * keep); the switch counts as a change by itself and is confirmed before [onSave]
 * (which then starts a new session). A load failure shows a warning with Retry and
 * keeps Save disabled; there is no v1 fallback (task #8, retire runtime form v1). A
 * runtime without a v2 form ([runtimeCatalog] row without the marker), or an agent with
 * no computer ([machineId] null), shows "unavailable" instead, as web does.
 */
@Composable
internal fun MembersAgentRuntimeFormV2Dialog(
    access: RuntimeFormV2Access,
    agentId: MemberId,
    machineId: String?,
    runtimeId: String,
    machineRuntimeIds: List<String>,
    activeAgent: Boolean,
    /** The agent's `modelLimits.defaultsReported` (botiverse/slock #13492). */
    modelLimitsDefaultsReported: Boolean = false,
    saving: Boolean,
    error: String?,
    errorFieldKeys: Set<String>,
    onDismiss: () -> Unit,
    onRuntimeSelected: () -> Unit,
    /** The computer's runtime-options rows (for the selected runtime's v2 marker), or null if unknown. */
    runtimeCatalog: suspend (machineId: String) -> SharedCreateAgentRuntimeCatalog?,
    /**
     * The agent's own runtime-options rows (`GET agents/:id/runtime-options`), or null while unknown:
     * the switch list is these rows (a deprecated runtime this server offers again included), named
     * from the server catalog; without them the catalog decides (#proj-runtime:#57).
     */
    agentRuntimeOptions: ExistingAgentRuntimeOptions? = null,
    /** Store used to load same-Computer agents for Advanced env-var copying (slock #16606). */
    createAgentFormStore: SharedCreateAgentFormStore? = null,
    /** The Computer's display name for the copy menu heading; falls back to "this Computer". */
    machineName: String? = null,
    /** Optional override for tests/fixtures so the copy menu stays store-free when injected. */
    envVarsCopyOverride: RuntimeEnvVarsCopySource? = null,
    /** True when the agent's Computer is offline or unknown (slock #16973: omit "(not installed)" on current runtime). */
    isMachineOffline: Boolean = false,
    /**
     * The agent's Computer as the computers store has it (online, `runtimeDetection`, who controls
     * it), for the runtime field's ↻ (slock #18922); null (unknown) offers none.
     */
    machineStatus: MembersMachineStatusRow.Machine? = null,
    /**
     * [newSession]: the change runs on a new session (a runtime switch, or a Codex model change),
     * so Restart now resets the session (web AgentProfileInfo `newSession`, botiverse/slock #13372).
     */
    onSave: (submit: RuntimeFormV2SubmitBody, runtimeSwitched: Boolean, newSession: Boolean) -> Unit
) {
    var selectedRuntimeId by remember(access, agentId, machineId, runtimeId) { mutableStateOf(runtimeId) }
    val runtimeSwitched = membersRuntimeFormV2EditRuntimeSwitched(runtimeId, selectedRuntimeId)
    var loadAttempt by remember(access, agentId, machineId, selectedRuntimeId) { mutableStateOf(0) }
    // A form that went stale mid-session (`form_revision_stale`) is reloaded whole, once; then it fails.
    var staleReloads by remember(access, agentId, machineId, selectedRuntimeId) { mutableStateOf(0) }
    var load by remember(access, agentId, machineId, selectedRuntimeId, loadAttempt, staleReloads) {
        mutableStateOf<MembersRuntimeFormV2EditLoad>(MembersRuntimeFormV2EditLoad.Loading)
    }
    LaunchedEffect(access, agentId, machineId, runtimeId, selectedRuntimeId, loadAttempt, staleReloads) {
        load = loadMembersRuntimeFormV2Edit(access, machineId, agentId, runtimeId, selectedRuntimeId, runtimeCatalog)
    }
    val loaded = (load as? MembersRuntimeFormV2EditLoad.Ready)?.loaded
    var pendingSwitchSubmit by remember(access, agentId, machineId) { mutableStateOf<RuntimeFormV2SubmitBody?>(null) }
    val form = loaded
    val initialValues = remember(form) { form?.let { initialRuntimeFormV2Values(it.form, it.sources) }.orEmpty() }
    var values by remember(form) { mutableStateOf(initialValues) }
    var touched by remember(form) { mutableStateOf(emptySet<String>()) }
    var advancedOpen by remember(form) { mutableStateOf(false) }
    // Re-probed option sources sit on top of the loaded form; render, validate and submit against them.
    val (current, sourceRefresh) =
        rememberRuntimeFormV2SourceRefresh(
            access,
            machineId,
            form,
            onFormStale = {
                if (staleReloads < 1) {
                    staleReloads += 1
                } else {
                    load = MembersRuntimeFormV2EditLoad.Failed(RUNTIME_FORM_V2_FORM_REVISION_STALE)
                }
            }
        ) { updated, sourceId ->
            values = runtimeFormV2ValuesAfterSourceReload(updated.form, updated.sources, values, sourceId)
        }
    // A switched runtime's create form has no stored secret to keep: validate it as create does.
    val errors = current?.let { validateRuntimeFormV2(it.form, it.sources, values, editing = !runtimeSwitched) }.orEmpty()
    val saveEnabled =
        membersRuntimeFormV2EditSaveEnabled(
            saving = saving,
            formReady = form != null,
            runtimeSwitched = runtimeSwitched,
            valuesChanged = values != initialValues,
            hasErrors = errors.isNotEmpty()
        )
    val failureCode = (load as? MembersRuntimeFormV2EditLoad.Failed)?.code
    val unavailable = load == MembersRuntimeFormV2EditLoad.Unavailable

    // Read here: dialog content is hosted at the page root, outside the route's usage access.
    val runtimeUsageAccess = LocalMembersRuntimeAccountUsageAccess.current
    val quotaMachine = machineId?.let { RuntimeQuotaMachine(it, access = runtimeUsageAccess) }
    val modelUpgradeTarget =
        rememberRuntimeModelUpgradeTarget(
            access = runtimeUsageAccess,
            serverId = access.serverId.value,
            machineId = machineId,
            runtimeId = (current ?: form)?.form?.runtimeId?.takeIf { it.isNotBlank() } ?: selectedRuntimeId,
        )
    // The runtime field's ↻ (web AgentRuntimeConfigEditor useRuntimeFormRescan, slock #18922): the
    // agent's Computer online, a viewer the rescan route lets ask; then the models with refresh.
    val rescanViewer = rememberRuntimeRescanViewer(createAgentFormStore, access.serverId.value)
    val runtimeRescan =
        rememberRuntimeFieldRescan(
            machine =
                machineId?.let { id ->
                    machineStatus?.let { status ->
                        runtimeRescanMachineOf(
                            machineId = id,
                            online = status.online,
                            runtimeDetection = status.runtimeDetection,
                            controlledByCurrentUser = status.controlledByCurrentUser,
                            attachedByCurrentUser = status.attachedByCurrentUser,
                            creatorId = status.creatorId,
                            currentUserId = rescanViewer.currentUserId,
                        )
                    }
                },
            canEditMachines = rescanViewer.canEditMachines,
            request = createAgentFormStore?.runtimeRescanRequest(access.serverId.value),
            loaded = current,
            sourceRefresh = sourceRefresh,
        )
    val envVarsCopy =
        envVarsCopyOverride
            ?: rememberSameComputerEnvVarCopySource(
                formStore = createAgentFormStore,
                serverId = access.serverId.value,
                machineId = machineId,
                machineName = machineName,
                targetRuntimeId = selectedRuntimeId,
                excludeAgentId = agentId.value,
            )
    // The one commit: the footer's Save on a wide window, the phone sheet's head button.
    val commitLabel =
        if (saving) stringResource(Res.string.member_action_saving)
        else stringResource(Res.string.member_action_save_runtime_config)
    val commit: () -> Unit = commit@{
        val submitting = current ?: form ?: return@commit
        val submit =
            RuntimeFormV2SubmitBody(
                runtimeId = submitting.form.runtimeId,
                formValues = runtimeFormV2Submission(submitting.form, values, submitting.sources),
                protocolVersion = submitting.form.protocolVersion
            )
        val newSession =
            membersRuntimeConfigSaveStartsNewSession(
                runtimeSwitched = runtimeSwitched,
                runtimeId = submit.runtimeId,
                modelChanged = values["model"] != initialValues["model"]
            )
        // Web (botiverse/slock #13372): only a stopped agent's runtime switch is confirmed; a
        // running agent's change saves at once and applies when it is next idle.
        if (membersRuntimeFormV2SaveNeedsSwitchConfirmation(runtimeSwitched, activeAgent)) {
            pendingSwitchSubmit = submit
        } else {
            onSave(submit, runtimeSwitched, newSession)
        }
    }
    RaftUnifiedDialog(
        title = stringResource(Res.string.member_dialog_edit_runtime_config),
        dismissEnabled = !saving,
        dismissOnOutsideTap = false,
        keyboardAvoidanceEnabled = true,
        onDismiss = onDismiss,
        presentation = RaftDialogPresentation.Sheet,
        commitLabel = commitLabel,
        onCommit = commit,
        commitEnabled = saveEnabled
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
                if (unavailable) {
                    item(key = "runtime-form-v2-unavailable") {
                        RaftUiBanner(
                            status = RaftUiBannerStatus.Warning,
                            description = stringResource(Res.string.runtime_form_v2_unavailable),
                            size = RaftUiBannerSize.Medium
                        )
                    }
                }
                if (failureCode != null) {
                    item(key = "runtime-form-v2-failure") {
                        RaftUiBanner(
                            status = RaftUiBannerStatus.Warning,
                            description = Res.string.runtime_form_v2_load_failed.format(listOf(failureCode)).localized(),
                            size = RaftUiBannerSize.Medium,
                            action = {
                                RaftButton(
                                    text = stringResource(Res.string.common_retry),
                                    onClick = {
                                        staleReloads = 0
                                        loadAttempt += 1
                                    },
                                    modifier = Modifier.widthIn(min = 72.dp),
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Md,
                                    enabled = !saving,
                                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.RefreshCw) }
                                )
                            }
                        )
                    }
                }
                item(key = "runtime-form-v2") {
                    // Opened from anywhere (not only the Members page): bring this server's catalog in.
                    EnsureServerRuntimeCatalog(access.serverId.value)
                    RuntimeFormV2RuntimeSection(
                        runtime = selectedRuntimeId,
                        onRuntimeChange = { picked ->
                            membersRuntimeFormV2EditRuntimeSelection(selectedRuntimeId, picked)?.let { next ->
                                // The draft and any server errors belong to the form they were made in.
                                selectedRuntimeId = next
                                onRuntimeSelected()
                            }
                        },
                        machineRuntimeIds = machineRuntimeIds,
                        runtimeAvailabilityError = null,
                        enabled = !saving,
                        quotaMachine = quotaMachine,
                        // This server's catalog read in this process, else bundled until it lands.
                        catalog = RaftRuntimeCatalogNames.observeCatalog(access.serverId.value) ?: BundledRuntimeCatalog,
                        currentRuntimeId = runtimeId,
                        options = membersRuntimeSwitchRows(agentRuntimeOptions, machineId),
                        isMachineOffline = isMachineOffline,
                        // Web AgentRuntimeConfigEditor: `<form className="stack-y-4">`.
                        spacing = RaftFormSpacing.Form,
                        rescan = runtimeRescan
                    ) {
                        if (load == MembersRuntimeFormV2EditLoad.Loading) {
                            Text(
                                text = stringResource(Res.string.agent_create_state_computers_loading),
                                style = RaftType.Caption,
                                color = RaftColor.TextMutedGray
                            )
                        } else if (form != null) {
                            val shown = current ?: form
                            RuntimeFormV2Fields(
                                loaded = shown,
                                values = values,
                                onChange = { key, value ->
                                    values = applyRuntimeFormV2Change(shown.form, shown.sources, values, key, value)
                                    touched = touched + key
                                },
                                errors = runtimeFormV2ShownErrors(errors, touched + errorFieldKeys),
                                serverErrorKeys = errorFieldKeys,
                                serverMessage = null,
                                editing = !runtimeSwitched,
                                advancedOpen = advancedOpen,
                                onAdvancedOpenChange = { advancedOpen = it },
                                enabled = !saving,
                                sourceRefresh = sourceRefresh,
                                envVarsCopy = envVarsCopy,
                                upgradeTarget = modelUpgradeTarget,
                                spacing = RaftFormSpacing.Form,
                            )
                        }
                    }
                }
                // Web: under the runtime fields, only while the draft is still the saved Built-in target.
                if (
                    membersAgentModelLimitsWarningInEditor(
                        defaultsReported = modelLimitsDefaultsReported,
                        selectedRuntimeId = selectedRuntimeId,
                        draftChanged = runtimeSwitched || values != initialValues
                    )
                ) {
                    item(key = "model-limits-defaults-warning") { MembersAgentModelLimitsWarning() }
                }
                error?.takeIf { it.isNotBlank() }?.let { message ->
                    item(key = "save-error") {
                        Text(
                            text = message,
                            style = RaftType.Caption.withRaftFontWeight(FontWeight.Bold).copy(color = RaftColor.DangerStrong),
                            color = RaftColor.DangerStrong
                        )
                    }
                }
            }
            RaftDialogFooter {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    enabled = !saving,
                    onClick = onDismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg
                )
                // Web AgentDetailPanel runtime editor: accent (primary) lg commit.
                RaftButton(
                    text = commitLabel,
                    enabled = saveEnabled,
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Lg,
                    onClick = commit
                )
            }
        }

    pendingSwitchSubmit?.let { submit ->
        build.raft.app.data.RaftRuntimeCatalogNames.observeCatalogs()
        val confirmation = membersRuntimeFormV2SwitchConfirmation(runtimeId, submit.runtimeId)
        MembersRuntimeSwitchConfirmationDialog(
            title = confirmation.title.localized(),
            message = confirmation.message.localized(),
            confirmLabel = confirmation.confirmLabel.localized(),
            onConfirm = {
                pendingSwitchSubmit = null
                onSave(submit, true, true)
            },
            onCancel = { pendingSwitchSubmit = null }
        )
    }
}

/** The editor's form: [Loading] until the first answer, then the form or why it failed. */
internal sealed interface MembersRuntimeFormV2EditLoad {
    data object Loading : MembersRuntimeFormV2EditLoad
    data class Ready(val loaded: RuntimeFormV2Loaded) : MembersRuntimeFormV2EditLoad
    /** The load failed: a warning with Retry. */
    data class Failed(val code: String) : MembersRuntimeFormV2EditLoad
    /** No form to load (no computer, or the runtime has no v2 form): a plain notice, no Retry. */
    data object Unavailable : MembersRuntimeFormV2EditLoad
}

/** True when the Runtime select holds a runtime other than the agent's saved [agentRuntimeId]. */
internal fun membersRuntimeFormV2EditRuntimeSwitched(agentRuntimeId: String, selectedRuntimeId: String): Boolean =
    selectedRuntimeId.trim().let { it.isNotBlank() && it != agentRuntimeId.trim() }

/**
 * The runtime the Runtime select moves to when the user picks [picked], or null when
 * [picked] is blank or already selected ([currentRuntimeId]).
 */
internal fun membersRuntimeFormV2EditRuntimeSelection(currentRuntimeId: String, picked: String): String? =
    picked.trim().takeIf { it.isNotBlank() && it != currentRuntimeId.trim() }

/** The agent's rows for the switch list, while they are this computer's ([machineId]); else null. */
internal fun membersRuntimeSwitchRows(rows: ExistingAgentRuntimeOptions?, machineId: String?): List<SharedCreateAgentRuntimeOption>? =
    rows?.takeIf { it.machineId != null && it.machineId == machineId?.trim() }?.options

/**
 * Loads the editor's form: the agent's own edit form while [selectedRuntimeId] is its saved
 * runtime, otherwise [selectedRuntimeId]'s create form (no agent id, as web after task #8).
 * An agent without a computer, or a runtime (switch target or the agent's own) whose
 * runtime-options row has no v2 marker, is [MembersRuntimeFormV2EditLoad.Unavailable]
 * (nothing is requested); every load failure is
 * [MembersRuntimeFormV2EditLoad.Failed]. Nothing falls back to v1.
 */
internal suspend fun loadMembersRuntimeFormV2Edit(
    access: RuntimeFormV2Access,
    machineId: String?,
    agentId: MemberId,
    agentRuntimeId: String,
    selectedRuntimeId: String,
    runtimeCatalog: suspend (machineId: String) -> SharedCreateAgentRuntimeCatalog?
): MembersRuntimeFormV2EditLoad {
    val computer = machineId?.trim()?.takeIf { it.isNotBlank() } ?: return MembersRuntimeFormV2EditLoad.Unavailable
    val result =
        if (membersRuntimeFormV2EditRuntimeSwitched(agentRuntimeId, selectedRuntimeId)) {
            val target = selectedRuntimeId.trim()
            if (runtimeCatalog(computer).runtimeFormV2Availability(target) == RuntimeFormV2Availability.Unavailable) {
                return MembersRuntimeFormV2EditLoad.Unavailable
            }
            access.loader.loadCreate(access.serverId, computer, target)
        } else {
            // The agent's own runtime: same catalog check, so a runtime known to have no v2 form
            // shows "unavailable" rather than a Retry banner that can never succeed.
            if (runtimeCatalog(computer).currentRuntimeFormV2Availability(agentRuntimeId) == RuntimeFormV2Availability.Unavailable) {
                return MembersRuntimeFormV2EditLoad.Unavailable
            }
            access.loader.loadEdit(access.serverId, computer, agentId)
        }
    return when (result) {
        is DataResult.Content -> MembersRuntimeFormV2EditLoad.Ready(result.data)
        is DataResult.Error -> MembersRuntimeFormV2EditLoad.Failed(result.error.code)
        is DataResult.NoPermission -> MembersRuntimeFormV2EditLoad.Failed(result.blocker.code)
        is DataResult.Empty -> MembersRuntimeFormV2EditLoad.Failed(result.reason.name)
    }
}

/**
 * Save needs a loaded form without errors, and a change: edited values, or a runtime switch,
 * which is a change by itself even with the new form's defaults untouched.
 */
internal fun membersRuntimeFormV2EditSaveEnabled(
    saving: Boolean,
    formReady: Boolean,
    runtimeSwitched: Boolean,
    valuesChanged: Boolean,
    hasErrors: Boolean
): Boolean = !saving && formReady && (runtimeSwitched || valuesChanged) && !hasErrors

internal data class MembersRuntimeFormV2SwitchConfirmation(
    val title: StringDesc,
    val message: StringDesc,
    val confirmLabel: StringDesc
)

/**
 * Web AgentProfileInfo (botiverse/slock #13372): only a stopped agent's runtime switch is
 * confirmed (it starts on a new session). A running agent is not interrupted: its change, a
 * runtime switch included, saves without a confirmation and applies when it is next idle.
 */
internal fun membersRuntimeFormV2SaveNeedsSwitchConfirmation(runtimeSwitched: Boolean, activeAgent: Boolean): Boolean =
    runtimeSwitched && !activeAgent

/**
 * Web `newSession`: a runtime switch, or a Codex model change (Codex `thread/resume` pins the
 * model, so the server clears the session), runs on a new session.
 */
internal fun membersRuntimeConfigSaveStartsNewSession(runtimeSwitched: Boolean, runtimeId: String, modelChanged: Boolean): Boolean =
    runtimeSwitched || (runtimeId.trim() == "codex" && modelChanged)

/** Web `switchRuntimeInactiveMessage` (a stopped agent's switch): only the from/to runtimes. */
internal fun membersRuntimeFormV2SwitchConfirmation(
    fromRuntimeId: String,
    toRuntimeId: String
): MembersRuntimeFormV2SwitchConfirmation {
    val from = runtimeCatalogDisplayName(fromRuntimeId)
    val to = runtimeCatalogDisplayName(toRuntimeId)
    return MembersRuntimeFormV2SwitchConfirmation(
        title = Res.string.member_action_switch_runtime_config.desc(),
        message = Res.string.member_runtime_switch_inactive_message.format(listOf(from, to)),
        confirmLabel = Res.string.member_action_save_runtime_change.desc()
    )
}
