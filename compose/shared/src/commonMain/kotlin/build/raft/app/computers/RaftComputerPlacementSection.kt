package build.raft.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import build.raft.app.data.ComputerNotTakenReason
import build.raft.app.data.ComputerPlacement
import build.raft.app.data.ComputerPlacementMode
import build.raft.app.data.ComputerPlacementNotTakenAgent
import build.raft.app.data.ComputerPlacementPerson
import build.raft.app.data.ComputerPlacementRepository
import build.raft.app.data.DataResult
import build.raft.app.data.RealtimeGuardedActiveThreadSink
import build.raft.app.data.SharedRealtimeDomainEventOwner
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCombobox
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftRadioGroup
import build.raft.designsystem.components.RaftRadioRow
import build.raft.designsystem.components.RaftSection
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/*
 * Computer detail > Who can put agents here (`computer_allowed_users_v0`, `#wg-mobile-sync:#604`,
 * `#wg-agent-migration:#53`, botiverse/slock `#19904`/`#19911`, web `ComputerPlacementSection.tsx`
 * + `useComputerPlacement.ts`):
 * - Shown only while `computer_allowed_users_v0` is on for this server AND the machine is a
 *   managed Computer (`isComputer == true`) AND the server answered `GET .../placement`.
 * - Mode radio group ("Anyone who can create agents" vs "Only people on the list"), immediate save
 *   per change, optimistic mode with rollback + inline error on server refusal.
 * - When mode is `list`: shows who it is attached by first (never removable), then allowed users
 *   with Remove buttons (when `canEdit`), then an "Add someone" member picker (non-guest humans not
 *   already listed).
 * - When `!canEdit`: shows who can change this setting (the attacher or server owner/admin).
 * - When `notTaken` is non-empty: shows "Agents it doesn't take" list, each opening that agent's
 *   profile with why it wasn't taken and what to do.
 */

internal const val RAFT_COMPUTER_PLACEMENT_TAG = "computer-placement"
internal const val RAFT_COMPUTER_PLACEMENT_MODE_EVERYONE_TAG = "computer-placement-mode-everyone"
internal const val RAFT_COMPUTER_PLACEMENT_MODE_LIST_TAG = "computer-placement-mode-list"
internal const val RAFT_COMPUTER_PLACEMENT_MODE_STATUS_TAG = "computer-placement-mode-status"
internal const val RAFT_COMPUTER_PLACEMENT_LIST_TAG = "computer-placement-list"
internal const val RAFT_COMPUTER_PLACEMENT_LIST_STATUS_TAG = "computer-placement-list-status"
internal const val RAFT_COMPUTER_PLACEMENT_ADD_TAG = "computer-placement-add"
internal const val RAFT_COMPUTER_PLACEMENT_CHANGE_BY_TAG = "computer-placement-change-by"
internal const val RAFT_COMPUTER_PLACEMENT_NOT_TAKEN_TAG = "computer-placement-not-taken"

internal fun raftComputerPlacementPersonTag(userId: String): String = "computer-placement-person-$userId"
internal fun raftComputerPlacementRemoveTag(userId: String): String = "computer-placement-remove-$userId"
internal fun raftComputerPlacementNotTakenRowTag(agentId: String): String = "computer-placement-not-taken-$agentId"

internal fun shouldShowComputerPlacementSection(
    enabled: Boolean,
    isComputer: Boolean,
    placement: ComputerPlacement?,
    membersOwn: Boolean = false,
): Boolean {
    if (!enabled || !isComputer || placement == null) return false
    // Web ComputerPlacementSection (slock #20326): a member's Computer whose key was revoked
    // with nobody attached, nobody on the list, and no notTaken agents has nothing to show read-only.
    val readOnly = membersOwn && !placement.canEdit
    if (
        readOnly &&
        placement.mode == ComputerPlacementMode.List &&
        placement.attachedBy == null &&
        placement.users.isEmpty() &&
        placement.notTaken.isEmpty()
    ) {
        return false
    }
    return true
}

/** Snapshot of placement state & callbacks passed into `RaftSettingsComputerDetailContent`. */
internal class RaftComputerPlacementBinding(
    val enabled: Boolean,
    val placement: ComputerPlacement?,
    val membersOwn: Boolean = false,
    val choosingMode: ComputerPlacementMode? = null,
    val saving: Boolean = false,
    val modeError: String? = null,
    val listError: String? = null,
    val onSetMode: (ComputerPlacementMode) -> Unit = {},
    val onAddUser: (String) -> Unit = {},
    val onRemoveUser: (String) -> Unit = {},
    val onOpenAgentById: ((String) -> Unit)? = null,
)

/**
 * Web `useComputerPlacement`: reads `GET /api/servers/:id/machines/:machineId/placement` when
 * enabled, applies mode / add-user / remove-user writes one request at a time, preserves request
 * ordering via `sentSeq`/`shownSeq`, clears on 4xx (flag off, Guest, older server) while keeping
 * the previous snapshot on 5xx/network errors, and re-reads after write failures.
 */
@Stable
internal class RaftComputerPlacementController(
    private val repository: ComputerPlacementRepository,
) {
    var placement by mutableStateOf<ComputerPlacement?>(null)
        private set
    var choosingMode by mutableStateOf<ComputerPlacementMode?>(null)
        private set
    var modeSaving by mutableStateOf(false)
        private set
    var listSaving by mutableStateOf(false)
        private set
    var modeError by mutableStateOf<String?>(null)
        private set
    var listError by mutableStateOf<String?>(null)
        private set

    val saving: Boolean
        get() = modeSaving || listSaving

    private var loadedKey: String? = null
    private var sentSeq: Long = 0L
    private var shownSeq: Long = 0L

    private fun beginRequest(): Long = ++sentSeq

    private fun acceptIfLatest(seq: Long, key: String, next: ComputerPlacement?) {
        if (seq < shownSeq || loadedKey != key) return
        shownSeq = seq
        placement = next
    }

    suspend fun refresh(
        serverId: ServerId?,
        machineId: String,
        enabled: Boolean,
    ) {
        val cleanServerId = serverId?.value?.trim().orEmpty()
        val cleanMachineId = machineId.trim()
        val key =
            if (enabled && cleanServerId.isNotEmpty() && cleanMachineId.isNotEmpty()) {
                "$cleanServerId:$cleanMachineId"
            } else {
                null
            }
        if (key == null) {
            loadedKey = null
            shownSeq = ++sentSeq
            placement = null
            choosingMode = null
            modeSaving = false
            listSaving = false
            modeError = null
            listError = null
            return
        }
        if (loadedKey != key) {
            loadedKey = key
            placement = null
            choosingMode = null
            modeError = null
            listError = null
        }
        val seq = beginRequest()
        val result =
            try {
                repository.getPlacement(ServerId(cleanServerId), cleanMachineId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        when (result) {
            is DataResult.Content -> acceptIfLatest(seq, key, result.data)
            is DataResult.Error -> {
                val status = result.error.httpStatus
                // 4xx (flag off, older server, Guest) means nothing to show; 5xx/offline keeps last answer.
                if (status != null && status < 500) {
                    acceptIfLatest(seq, key, null)
                }
            }
            is DataResult.NoPermission -> acceptIfLatest(seq, key, null)
            is DataResult.Empty, null -> Unit
        }
    }

    suspend fun setMode(
        serverId: ServerId?,
        machineId: String,
        mode: ComputerPlacementMode,
        fallbackError: String,
    ) {
        val cleanServerId = serverId?.value?.trim().orEmpty()
        val cleanMachineId = machineId.trim()
        val key = "$cleanServerId:$cleanMachineId"
        if (cleanServerId.isEmpty() || cleanMachineId.isEmpty() || loadedKey != key) return
        choosingMode = mode
        modeSaving = true
        modeError = null
        val seq = beginRequest()
        try {
            val result =
                try {
                    repository.setMode(ServerId(cleanServerId), cleanMachineId, mode)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    null
                }
            when (result) {
                is DataResult.Content -> acceptIfLatest(seq, key, result.data)
                else -> {
                    modeError = placementErrorMessage(result, fallbackError)
                    refresh(ServerId(cleanServerId), cleanMachineId, enabled = true)
                }
            }
        } finally {
            choosingMode = null
            modeSaving = false
        }
    }

    suspend fun addUser(
        serverId: ServerId?,
        machineId: String,
        userId: String,
        fallbackError: String,
    ) {
        val cleanServerId = serverId?.value?.trim().orEmpty()
        val cleanMachineId = machineId.trim()
        val key = "$cleanServerId:$cleanMachineId"
        if (cleanServerId.isEmpty() || cleanMachineId.isEmpty() || loadedKey != key) return
        listSaving = true
        listError = null
        val seq = beginRequest()
        try {
            val result =
                try {
                    repository.addUser(ServerId(cleanServerId), cleanMachineId, userId)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    null
                }
            when (result) {
                is DataResult.Content -> acceptIfLatest(seq, key, result.data)
                else -> {
                    listError = placementErrorMessage(result, fallbackError)
                    refresh(ServerId(cleanServerId), cleanMachineId, enabled = true)
                }
            }
        } finally {
            listSaving = false
        }
    }

    suspend fun removeUser(
        serverId: ServerId?,
        machineId: String,
        userId: String,
        fallbackError: String,
    ) {
        val cleanServerId = serverId?.value?.trim().orEmpty()
        val cleanMachineId = machineId.trim()
        val key = "$cleanServerId:$cleanMachineId"
        if (cleanServerId.isEmpty() || cleanMachineId.isEmpty() || loadedKey != key) return
        listSaving = true
        listError = null
        val seq = beginRequest()
        try {
            val result =
                try {
                    repository.removeUser(ServerId(cleanServerId), cleanMachineId, userId)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    null
                }
            when (result) {
                is DataResult.Content -> acceptIfLatest(seq, key, result.data)
                else -> {
                    listError = placementErrorMessage(result, fallbackError)
                    refresh(ServerId(cleanServerId), cleanMachineId, enabled = true)
                }
            }
        } finally {
            listSaving = false
        }
    }

    private fun placementErrorMessage(result: DataResult<ComputerPlacement>?, fallback: String): String =
        when (result) {
            is DataResult.Error -> result.error.serverMessage?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
            is DataResult.NoPermission -> result.blocker.serverMessage?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
            else -> fallback
        }
}

@Composable
internal fun rememberComputerPlacementEffect(
    controller: RaftComputerPlacementController,
    serverId: ServerId?,
    machineId: String,
    enabled: Boolean,
    refreshTick: Int,
    realtimeOwner: SharedRealtimeDomainEventOwner? = null,
) {
    LaunchedEffect(controller, serverId, machineId, enabled, refreshTick) {
        controller.refresh(serverId, machineId, enabled)
    }
    val scope = rememberCoroutineScope()
    val latestEnabled by rememberUpdatedState(enabled)
    val subscribedServerId = serverId?.value?.trim()?.takeIf { it.isNotEmpty() && enabled }
    val normalizedMachineId = machineId.trim()
    DisposableEffect(realtimeOwner, subscribedServerId, normalizedMachineId, controller) {
        if (realtimeOwner == null || subscribedServerId == null || normalizedMachineId.isEmpty()) {
            return@DisposableEffect onDispose {}
        }
        val sink =
            RealtimeGuardedActiveThreadSink { eventServerId, event ->
                if (
                    latestEnabled &&
                    eventServerId == subscribedServerId &&
                    event is RealtimeRefreshRequired &&
                    event.scope == RealtimeRefreshScope.Machines &&
                    (event.subjectId == null || event.subjectId == normalizedMachineId)
                ) {
                    scope.launch {
                        controller.refresh(ServerId(subscribedServerId), normalizedMachineId, enabled = true)
                    }
                }
            }
        realtimeOwner.registerGuardedActiveThreadSink(sink)
        onDispose { realtimeOwner.unregisterGuardedActiveThreadSink(sink) }
    }
}

/** Filters server members eligible to be added to a Computer's allowed-users list (non-guest humans not yet listed). */
internal fun computerPlacementAddableMembers(
    placement: ComputerPlacement,
    members: List<MemberProfile>,
): List<MemberProfile> {
    val listedIds = buildSet {
        placement.attachedBy?.userId?.let(::add)
        placement.users.forEach { add(it.userId) }
    }
    return members.filter { member ->
        member.kind == MemberKind.Human &&
            (member.membershipStatus == null || member.membershipStatus == "active") &&
            !member.serverRole?.trim().equals("guest", ignoreCase = true) &&
            member.id.value !in listedIds
    }
}

/** Resolves a person's display name from [membersById], falling back to the handle in [person]. */
internal fun computerPlacementPersonName(
    person: ComputerPlacementPerson,
    membersById: Map<String, MemberProfile>,
): String {
    val member = membersById[person.userId]
    return member?.displayName?.trim()?.takeIf { it.isNotEmpty() }
        ?: member?.handle?.trim()?.takeIf { it.isNotEmpty() }
        ?: person.name
}

@Composable
private fun computerPlacementPersonLabel(
    person: ComputerPlacementPerson,
    membersById: Map<String, MemberProfile>,
    currentUserId: String?,
): String {
    val name = computerPlacementPersonName(person, membersById)
    return if (currentUserId != null && person.userId == currentUserId) {
        stringResource(Res.string.settings_computers_owner_dialog_you, name)
    } else {
        name
    }
}

@Composable
internal fun RaftComputerPlacementSection(
    binding: RaftComputerPlacementBinding,
    members: List<MemberProfile>,
    currentUserId: String?,
    serverId: String? = null,
    modifier: Modifier = Modifier,
) {
    val placement = binding.placement ?: return
    if (!binding.enabled) return
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val membersById = remember(members) { members.associateBy { it.id.value } }
    val effectiveMode = binding.choosingMode ?: placement.mode
    val controlsDisabled = !placement.canEdit || binding.saving
    val readOnly = binding.membersOwn && !placement.canEdit
    if (
        readOnly &&
        effectiveMode == ComputerPlacementMode.List &&
        placement.attachedBy == null &&
        placement.users.isEmpty() &&
        placement.notTaken.isEmpty()
    ) {
        return
    }

    fun personName(person: ComputerPlacementPerson): String = computerPlacementPersonName(person, membersById)

    RaftSection(
        title = stringResource(Res.string.settings_computers_placement_title),
        modifier = modifier.testTag(RAFT_COMPUTER_PLACEMENT_TAG),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (readOnly) {
                if (effectiveMode == ComputerPlacementMode.Everyone) {
                    RaftText(
                        text = stringResource(Res.string.settings_computers_placement_everyone),
                        style = typography.callout,
                        color = colors.foreground,
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RaftRadioGroup {
                        RaftRadioRow(
                            label = stringResource(Res.string.settings_computers_placement_everyone),
                            selected = effectiveMode == ComputerPlacementMode.Everyone,
                            onClick = {
                                if (!controlsDisabled && effectiveMode != ComputerPlacementMode.Everyone) {
                                    binding.onSetMode(ComputerPlacementMode.Everyone)
                                }
                            },
                            enabled = !controlsDisabled,
                            modifier = Modifier.testTag(RAFT_COMPUTER_PLACEMENT_MODE_EVERYONE_TAG),
                        )
                        RaftRadioRow(
                            label = stringResource(Res.string.settings_computers_placement_list),
                            selected = effectiveMode == ComputerPlacementMode.List,
                            onClick = {
                                if (!controlsDisabled && effectiveMode != ComputerPlacementMode.List) {
                                    binding.onSetMode(ComputerPlacementMode.List)
                                }
                            },
                            enabled = !controlsDisabled,
                            modifier = Modifier.testTag(RAFT_COMPUTER_PLACEMENT_MODE_LIST_TAG),
                        )
                    }
                    binding.modeError?.takeIf { it.isNotBlank() }?.let { error ->
                        RaftText(
                            text = error,
                            style = typography.caption,
                            color = colors.dangerStrong,
                            modifier = Modifier.testTag(RAFT_COMPUTER_PLACEMENT_MODE_STATUS_TAG),
                        )
                    }
                }
            }

            if (effectiveMode == ComputerPlacementMode.List) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PlacementAllowedUsersList(
                        placement = placement,
                        members = members,
                        membersById = membersById,
                        currentUserId = currentUserId,
                        serverId = serverId,
                        disabled = binding.saving,
                        personName = ::personName,
                        onAddUser = binding.onAddUser,
                        onRemoveUser = binding.onRemoveUser,
                    )
                    binding.listError?.takeIf { it.isNotBlank() }?.let { error ->
                        RaftText(
                            text = error,
                            style = typography.caption,
                            color = colors.dangerStrong,
                            modifier = Modifier.testTag(RAFT_COMPUTER_PLACEMENT_LIST_STATUS_TAG),
                        )
                    }
                }
            }

            if (!placement.canEdit && !readOnly) {
                val changeByText =
                    placement.attachedBy?.let { attacher ->
                        stringResource(Res.string.settings_computers_placement_change_by_attacher, personName(attacher))
                    } ?: stringResource(Res.string.settings_computers_placement_change_by_admin)
                RaftText(
                    text = changeByText,
                    style = typography.callout,
                    color = colors.foregroundMuted,
                    modifier = Modifier.testTag(RAFT_COMPUTER_PLACEMENT_CHANGE_BY_TAG),
                )
            }

            if (placement.notTaken.isNotEmpty()) {
                PlacementNotTakenList(
                    entries = placement.notTaken,
                    canMove = placement.canPlace,
                    membersById = membersById,
                    currentUserId = currentUserId,
                    serverId = serverId,
                    personName = ::personName,
                    onOpenAgentById = binding.onOpenAgentById,
                )
            }
        }
    }
}

@Composable
private fun PlacementAllowedUsersList(
    placement: ComputerPlacement,
    members: List<MemberProfile>,
    membersById: Map<String, MemberProfile>,
    currentUserId: String?,
    serverId: String?,
    disabled: Boolean,
    personName: (ComputerPlacementPerson) -> String,
    onAddUser: (String) -> Unit,
    onRemoveUser: (String) -> Unit,
) {
    val addableMembers = remember(placement, members) { computerPlacementAddableMembers(placement, members) }
    val addLabel = stringResource(Res.string.settings_computers_placement_add)
    val noMatchText = stringResource(Res.string.settings_computers_owner_dialog_no_match)
    val removeLabel = stringResource(Res.string.common_remove)
    val attachedBySubtitle = stringResource(Res.string.settings_computers_label_attached_by)
    val youTemplate = stringResource(Res.string.settings_computers_owner_dialog_you, "\u0001")
    val addOptions =
        remember(addableMembers, currentUserId, youTemplate) {
            addableMembers.map { member ->
                val baseName = member.displayName.ifBlank { member.handle }
                val display =
                    if (currentUserId != null && member.id.value == currentUserId) {
                        youTemplate.replace("\u0001", baseName)
                    } else {
                        baseName
                    }
                val handle = member.handle.trim().removePrefix("@")
                val label = if (handle.isNotEmpty()) "$display · @$handle" else display
                RaftComboboxOption(
                    value = member.id.value,
                    label = label,
                    keywords = listOfNotNull(handle.takeIf { it.isNotEmpty() }, member.displayName.takeIf { it.isNotBlank() }),
                )
            }
        }

    var rowIndex = 0
    RaftListRowGroup(Modifier.fillMaxWidth().testTag(RAFT_COMPUTER_PLACEMENT_LIST_TAG)) {
        placement.attachedBy?.let { attacher ->
            val member = membersById[attacher.userId]
            val title = computerPlacementPersonLabel(attacher, membersById, currentUserId)
            RaftListRow(
                title = title,
                subtitle = attachedBySubtitle,
                divider = rowIndex++ > 0,
                leading = {
                    RaftAppAvatarSticker(
                        kind = RaftAvatarKind.Human,
                        avatarWireValue = member?.avatarWireValueForAvatarSlot(),
                        label = title,
                        size = RaftAvatarSize.Md,
                        cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Human, attacher.userId),
                        cacheServerId = serverId,
                    )
                },
                modifier = Modifier.testTag(raftComputerPlacementPersonTag(attacher.userId)),
            )
        }
        placement.users.forEach { user ->
            val person = user.asPerson()
            val member = membersById[user.userId]
            val title = computerPlacementPersonLabel(person, membersById, currentUserId)
            val removeA11y = stringResource(Res.string.common_remove_value, personName(person))
            RaftListRow(
                title = title,
                divider = rowIndex++ > 0,
                leading = {
                    RaftAppAvatarSticker(
                        kind = RaftAvatarKind.Human,
                        avatarWireValue = member?.avatarWireValueForAvatarSlot(),
                        label = title,
                        size = RaftAvatarSize.Md,
                        cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Human, user.userId),
                        cacheServerId = serverId,
                    )
                },
                trailing =
                    if (placement.canEdit) {
                        {
                            RaftButton(
                                text = removeLabel,
                                onClick = { onRemoveUser(user.userId) },
                                variant = RaftButtonVariant.Default,
                                size = RaftButtonSize.Md,
                                enabled = !disabled,
                                modifier =
                                    Modifier
                                        .semantics { contentDescription = removeA11y }
                                        .testTag(raftComputerPlacementRemoveTag(user.userId)),
                            )
                        }
                    } else {
                        null
                    },
                modifier = Modifier.testTag(raftComputerPlacementPersonTag(user.userId)),
            )
        }
        if (placement.canEdit) {
            if (rowIndex > 0) {
                RaftSeparator(Modifier.padding(start = 16.dp))
            }
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag(RAFT_COMPUTER_PLACEMENT_ADD_TAG),
            ) {
                RaftCombobox(
                    value = null,
                    options = addOptions,
                    onValueChange = { userId -> onAddUser(userId) },
                    emptyText = { noMatchText },
                    placeholder = addLabel,
                    title = addLabel,
                    searchPlaceholder = addLabel,
                    enabled = !disabled,
                    label = addLabel,
                )
            }
        }
    }
}

@Composable
private fun PlacementNotTakenList(
    entries: List<ComputerPlacementNotTakenAgent>,
    canMove: Boolean,
    membersById: Map<String, MemberProfile>,
    currentUserId: String?,
    serverId: String?,
    personName: (ComputerPlacementPerson) -> String,
    onOpenAgentById: ((String) -> Unit)?,
) {
    Column(
        modifier = Modifier.fillMaxWidth().testTag(RAFT_COMPUTER_PLACEMENT_NOT_TAKEN_TAG),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RaftText(
            text = stringResource(Res.string.settings_computers_placement_not_taken_title),
            style = RaftTheme.typography.footnote,
            color = RaftTheme.colors.foreground,
        )
        RaftListRowGroup(Modifier.fillMaxWidth()) {
            entries.forEachIndexed { index, entry ->
                val agentMember = membersById[entry.agentId]
                val agentTitle =
                    agentMember?.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: entry.name
                val creator = entry.creator
                val description =
                    when {
                        entry.reason == ComputerNotTakenReason.NotAutomatic ->
                            if (canMove) {
                                stringResource(Res.string.settings_computers_placement_not_taken_not_automatic_can_move)
                            } else {
                                stringResource(Res.string.settings_computers_placement_not_taken_not_automatic)
                            }
                        entry.reason == ComputerNotTakenReason.NoCreator ->
                            stringResource(Res.string.settings_computers_placement_not_taken_no_creator)
                        creator == null ->
                            stringResource(Res.string.settings_computers_placement_not_taken_creator_unknown)
                        currentUserId != null && creator.userId == currentUserId ->
                            stringResource(Res.string.settings_computers_placement_not_taken_creator_you)
                        else ->
                            stringResource(Res.string.settings_computers_placement_not_taken_creator, personName(creator))
                    }
                RaftListRow(
                    title = agentTitle,
                    description = description,
                    wrapDescription = true,
                    alignTop = true,
                    divider = index > 0,
                    variant = RaftListRowVariant.Default,
                    onClick = onOpenAgentById?.let { open -> { open(entry.agentId) } },
                    leading = {
                        RaftAppAvatarSticker(
                            kind = RaftAvatarKind.Agent,
                            avatarWireValue = agentMember?.avatarWireValueForAvatarSlot(),
                            label = agentTitle,
                            size = RaftAvatarSize.Md,
                            cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Agent, entry.agentId),
                            cacheServerId = serverId,
                        )
                    },
                    modifier = Modifier.testTag(raftComputerPlacementNotTakenRowTag(entry.agentId)),
                )
            }
        }
    }
}
