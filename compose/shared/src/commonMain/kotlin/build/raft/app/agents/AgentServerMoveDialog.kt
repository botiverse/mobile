package build.raft.app.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import build.raft.app.data.AGENT_SERVER_MOVE_CHECK_DELAY_MS
import build.raft.app.data.AgentServerMoveCheck
import build.raft.app.data.AgentServerMoveDataSource
import build.raft.app.data.AgentServerMoveTargets
import build.raft.app.data.AgentServerMoveView
import build.raft.app.data.DataResult
import build.raft.app.data.agentServerMoveRefusalSentence
import build.raft.app.data.migrationRunningWorkersLine
import build.raft.app.model.MemberId
import build.raft.app.model.validateAgentName
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftChoiceListItem
import build.raft.designsystem.components.RaftChoiceListSearch
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftField
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMultiChoiceList
import build.raft.designsystem.components.RaftSelectTrigger
import build.raft.designsystem.components.RaftTextField
import build.raft.designsystem.components.RaftTextFieldDefaults
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the server said of one `(serverId, name)` pair ahead of starting the move. */
private data class CheckedServerMoveChoice(
    val key: String,
    val result: AgentServerMoveCheck?,
    val refusal: String?,
)

/**
 * Dialog that moves an agent to another server on the same Computer
 * (web `AgentServerMoveDialog.tsx`, botiverse/slock `#19923`, `docs/contracts/agent-server-move.md`):
 * target server picker, agent handle on the new server, optional environment variable allow-list
 * (none ticked by default), four disclosure bullets, running-Workers warning, debounced pre-flight
 * check, and warning-colored Move commit.
 */
@Composable
internal fun AgentServerMoveDialog(
    agentId: MemberId,
    agentHandle: String,
    dataSource: AgentServerMoveDataSource,
    onClose: () -> Unit,
    onStarted: (AgentServerMoveView?) -> Unit,
    checkDelayMs: Long = AGENT_SERVER_MOVE_CHECK_DELAY_MS,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val scope = rememberCoroutineScope()

    val title = stringResource(Res.string.agent_server_move_title)
    val loadFailedFallback = stringResource(Res.string.agent_server_move_load_failed)
    val startFailedFallback = stringResource(Res.string.agent_server_move_start_failed)

    var targets by remember(agentId.value) { mutableStateOf<AgentServerMoveTargets?>(null) }
    var chosenServerId by remember(agentId.value) { mutableStateOf<String?>(null) }
    var serverMenuOpen by remember(agentId.value) { mutableStateOf(false) }
    var typedName by remember(agentId.value) { mutableStateOf<String?>(null) }
    val name = typedName ?: agentHandle.removePrefix("@")
    var tickedEnvVars by remember(agentId.value) { mutableStateOf<Set<String>>(emptySet()) }
    var envVarSearchQuery by remember(agentId.value) { mutableStateOf("") }
    var checked by remember(agentId.value) { mutableStateOf<CheckedServerMoveChoice?>(null) }
    var runningWorkersLine by remember(agentId.value) { mutableStateOf<String?>(null) }
    var submitting by remember(agentId.value) { mutableStateOf(false) }
    var error by remember(agentId.value) { mutableStateOf<String?>(null) }
    var refusals by remember(agentId.value) { mutableIntStateOf(0) }

    // Guard against calling onStarted if the dialog was disposed while start was in flight.
    val shown = remember(agentId.value) { booleanArrayOf(true) }
    DisposableEffect(agentId.value) {
        shown[0] = true
        onDispose { shown[0] = false }
    }

    // Load eligible servers + env var names on open and again after a refused start (env vars may have changed).
    LaunchedEffect(agentId.value, dataSource, refusals) {
        val result =
            try {
                dataSource.fetchServerMoveTargets(agentId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        when (result) {
            is DataResult.Content -> targets = result.data
            null -> if (refusals == 0) error = loadFailedFallback
            else -> if (refusals == 0) error = agentServerMoveRefusalSentence(result) ?: loadFailedFallback
        }
    }

    // Load running Workers warning once on open (best-effort, never blocks).
    LaunchedEffect(agentId.value, dataSource) {
        runningWorkersLine = null
        val result =
            try {
                dataSource.runningWorkers(agentId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        if (result is DataResult.Content) {
            runningWorkersLine = migrationRunningWorkersLine(agentId.value, result.data)
        }
    }

    // Auto-select when only one destination server is available.
    val serverId = chosenServerId ?: targets?.servers?.singleOrNull()?.id
    val server = targets?.servers?.firstOrNull { it.id == serverId }
    val rawNameProblem = remember(name) { validateAgentName(name) }
    val nameProblem = rawNameProblem?.let { localizedServerMoveNameError(name, it) }
    val choiceKey = "${serverId.orEmpty()}\n$name"
    val check = checked?.takeIf { it.key == choiceKey }
    val canCheck = serverId != null && nameProblem == null

    LaunchedEffect(agentId.value, dataSource, canCheck, choiceKey, serverId, name, checkDelayMs) {
        if (!canCheck || serverId == null) return@LaunchedEffect
        if (checkDelayMs > 0L) delay(checkDelayMs)
        val result =
            try {
                dataSource.checkServerMove(agentId = agentId, serverId = serverId, name = name)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        checked =
            when (result) {
                is DataResult.Content -> CheckedServerMoveChoice(key = choiceKey, result = result.data, refusal = null)
                null -> CheckedServerMoveChoice(key = choiceKey, result = null, refusal = null)
                else -> CheckedServerMoveChoice(key = choiceKey, result = null, refusal = agentServerMoveRefusalSentence(result))
            }
    }

    // Strip any env var that was ticked before being removed on the server.
    val availableEnvVars = targets?.envVarNames.orEmpty()
    val effectiveEnvVars =
        remember(tickedEnvVars, availableEnvVars) {
            val allowed = availableEnvVars.toSet()
            tickedEnvVars.filterTo(linkedSetOf()) { it in allowed }
        }
    val envVarItems =
        remember(availableEnvVars) {
            availableEnvVars.map { envVar ->
                RaftChoiceListItem(value = envVar, label = envVar, searchText = envVar)
            }
        }

    val nameTaken = check?.result?.nameAvailable == false
    val nameError =
        nameProblem
            ?: if (nameTaken && server != null) {
                stringResource(Res.string.agent_server_move_name_taken, server.name)
            } else {
                null
            }
    val canSubmit = canCheck && !nameTaken && !submitting
    val problem = error ?: check?.refusal

    fun submit() {
        val targetServerId = serverId ?: return
        if (!canSubmit) return
        submitting = true
        error = null
        val chosenEnvVars = availableEnvVars.filter { it in effectiveEnvVars }
        scope.launch {
            val result =
                try {
                    dataSource.startServerMove(
                        agentId = agentId,
                        serverId = targetServerId,
                        name = name,
                        envVarNames = chosenEnvVars,
                    )
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    null
                }
            if (result is DataResult.Content) {
                if (shown[0]) onStarted(result.data)
            } else {
                error = result?.let(::agentServerMoveRefusalSentence) ?: startFailedFallback
                submitting = false
                refusals += 1
            }
        }
    }

    RaftDialogSheet(
        onDismissRequest = { if (!submitting) onClose() },
        title = title,
        commitLabel =
            stringResource(
                if (submitting) Res.string.member_action_starting else Res.string.agent_migration_move_confirm
            ),
        onCommit = ::submit,
        modifier = Modifier.testTag(AgentServerMoveTestTags.Dialog),
        commitEnabled = canSubmit,
        commitLoading = submitting,
        commitVariant = RaftButtonVariant.Warning,
        closeLabel = stringResource(Res.string.common_close),
        cancelLabel = stringResource(Res.string.common_cancel),
        closeEnabled = !submitting,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (targets?.servers?.isEmpty() == true) {
                RaftText(
                    text = stringResource(Res.string.agent_server_move_none),
                    style = typography.subhead,
                    color = colors.foreground,
                    modifier = Modifier.testTag(AgentServerMoveTestTags.NoneText),
                )
            } else {
                RaftField(
                    label = stringResource(Res.string.agent_server_move_server),
                    enabled = !submitting && targets != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(Modifier.fillMaxWidth()) {
                        RaftSelectTrigger(
                            value = server?.name,
                            onClick = { serverMenuOpen = !serverMenuOpen },
                            placeholder = stringResource(Res.string.agent_server_move_choose),
                            enabled = !submitting && targets != null,
                            expanded = serverMenuOpen,
                            onCollapse = { serverMenuOpen = false },
                            modifier = Modifier.fillMaxWidth().testTag(AgentServerMoveTestTags.ServerTrigger),
                        )
                        RaftDropdownMenu(
                            expanded = serverMenuOpen,
                            onDismissRequest = { serverMenuOpen = false },
                        ) {
                            targets?.servers.orEmpty().forEach { candidate ->
                                RaftMenuItem(
                                    text = candidate.name,
                                    checked = candidate.id == serverId,
                                    onClick = {
                                        chosenServerId = candidate.id
                                        error = null
                                        serverMenuOpen = false
                                    },
                                    modifier = Modifier.testTag(AgentServerMoveTestTags.serverOption(candidate.id)),
                                )
                            }
                        }
                    }
                }

                RaftField(
                    label = stringResource(Res.string.agent_server_move_agent_name),
                    error = nameError,
                    enabled = !submitting,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    RaftTextField(
                        value = name,
                        onValueChange = { next ->
                            typedName = next
                            error = null
                        },
                        enabled = !submitting,
                        keyboardOptions = RaftTextFieldDefaults.NoAutoCorrectKeyboardOptions.copy(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (canSubmit) submit() }),
                        modifier = Modifier.fillMaxWidth().testTag(AgentServerMoveTestTags.NameInput),
                    )
                }

                if (envVarItems.isNotEmpty()) {
                    RaftField(
                        label = stringResource(Res.string.agent_server_move_env_vars),
                        enabled = !submitting,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        RaftMultiChoiceList(
                            items = envVarItems,
                            values = effectiveEnvVars,
                            onValuesChange = { tickedEnvVars = it },
                            query = envVarSearchQuery,
                            onQueryChange = { envVarSearchQuery = it },
                            searchPlaceholder = stringResource(Res.string.agent_server_move_env_vars_search),
                            clearSearchLabel = stringResource(Res.string.agent_migration_target_clear_search),
                            noMatchLabel = stringResource(Res.string.common_no_matches),
                            emptyLabel = stringResource(Res.string.common_no_matches),
                            enabled = !submitting,
                            search = RaftChoiceListSearch.Auto,
                            lazy = false,
                            modifier = Modifier.fillMaxWidth().testTag(AgentServerMoveTestTags.EnvVars),
                        )
                    }
                }

                if (server != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag(AgentServerMoveTestTags.Notes),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            stringResource(Res.string.agent_server_move_note_agent, server.name),
                            stringResource(Res.string.agent_server_move_note_workspace, server.name),
                            stringResource(Res.string.agent_server_move_note_left),
                            stringResource(Res.string.agent_server_move_note_apps),
                        ).forEach { note ->
                            Row(Modifier.fillMaxWidth()) {
                                RaftText(
                                    text = "•",
                                    modifier = Modifier.width(20.dp),
                                    style = typography.subhead,
                                    color = colors.foreground,
                                )
                                RaftText(
                                    text = note,
                                    modifier = Modifier.weight(1f),
                                    style = typography.subhead,
                                    color = colors.foreground,
                                )
                            }
                        }
                    }
                }
            }

            runningWorkersLine?.takeIf { it.isNotBlank() }?.let { workersWarning ->
                RaftBanner(
                    description = workersWarning,
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.fillMaxWidth().testTag(AgentServerMoveTestTags.RunningWorkers),
                )
            }

            problem?.takeIf { it.isNotBlank() }?.let { problemText ->
                RaftBanner(
                    description = problemText,
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.fillMaxWidth().testTag(AgentServerMoveTestTags.ProblemBanner),
                )
            }
        }
    }
}

@Composable
private fun localizedServerMoveNameError(name: String, fallback: String): String =
    when {
        fallback.endsWith("is required") -> stringResource(Res.string.thread_action_card_error_agent_name_required)
        " is reserved." in fallback ->
            stringResource(Res.string.agent_create_error_name_reserved, name.trim().removePrefix("@").lowercase())
        "at least" in fallback -> stringResource(Res.string.agent_create_error_name_min)
        "at most" in fallback -> stringResource(Res.string.agent_create_error_name_max)
        "must start with a letter" in fallback -> stringResource(Res.string.agent_create_error_name_characters)
        "one script only" in fallback -> stringResource(Res.string.agent_create_error_name_mixed_script)
        else -> fallback
    }
