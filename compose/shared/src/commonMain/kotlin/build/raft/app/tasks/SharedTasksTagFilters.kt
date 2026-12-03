package build.raft.app

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.TasksUnassignedAssigneeFilterId
import build.raft.app.data.tasksIdentityFilterId
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.avatarWireValueForRenderedAvatar
import build.raft.app.resources.Res
import build.raft.app.resources.common_clear
import build.raft.app.resources.common_done
import build.raft.app.resources.common_no_matches
import build.raft.app.resources.stringResource
import build.raft.app.thread.icon
import build.raft.app.thread.key
import build.raft.designsystem.components.RaftComboboxOption
import build.raft.designsystem.components.RaftComboboxTagFilter
import build.raft.designsystem.components.RaftFitToolbarChoice
import build.raft.designsystem.theme.LocalRaftContentColor

/**
 * Resolves DM peer display names by canonical channel ID so the Tasks "Channels & DMs" filter
 * matches peers by both `@handle` and display name (web `ChannelFilterChip`, `slock#17982`).
 */
internal fun tasksDmDisplayNamesByChannelId(
    directory: SharedConversationDirectoryState,
    serverId: String?,
    members: List<MemberProfile>,
): Map<String, String> {
    val membersById = members.associateBy { it.id }
    val resolved = linkedMapOf<String, String>()
    directory.projectionsByCanonicalId.values.forEach { projection ->
        if (serverId != null && projection.serverId != serverId) return@forEach
        if (projection.conversationKind != ConversationKind.DirectMessage) return@forEach
        val memberDisplayName =
            projection.peerIdentity
                ?.memberId
                ?.let { membersById[it]?.displayName?.trim()?.takeIf(String::isNotEmpty) }
        val projectionTitle =
            projection.title
                .trim()
                .removePrefix("@")
                .takeIf { it.isNotEmpty() && it != projection.canonicalChannelId }
        val displayName = memberDisplayName ?: projectionTitle ?: return@forEach
        resolved[projection.canonicalChannelId] = displayName
    }
    return resolved
}

/**
 * Maps channel & DM [RaftFilterOption]s into [RaftComboboxOption]s for [RaftComboboxTagFilter]:
 * - Channels list under their group heading with `#` leading icon, `#name` as their tag/trigger
 *   label (`triggerLabel`), and `#name` as an extra search keyword so both `design` and `#design`
 *   match.
 * - DMs list under their group heading as `@peer`, matching `@peer`, `peer`, and the peer's display
 *   name (web `ChannelFilterChip`, `slock#17982`).
 */
internal fun tasksChannelComboboxOptions(
    options: List<RaftFilterOption>,
    dmDisplayNamesByChannelId: Map<String, String> = emptyMap(),
): List<RaftComboboxOption<String>> =
    options.map { option ->
        when {
            option.isLounge ->
                RaftComboboxOption(
                    value = option.id,
                    label = option.label,
                    group = option.group,
                    triggerLabel = option.label,
                )
            option.icon == RaftLucideIconName.Hash -> {
                val cleanName = option.label.removePrefix("#")
                val prefixed = "#$cleanName"
                RaftComboboxOption(
                    value = option.id,
                    label = cleanName,
                    group = option.group,
                    keywords = listOf(prefixed),
                    triggerLabel = prefixed,
                )
            }
            else -> {
                val cleanPeer = option.label.removePrefix("@")
                val displayName =
                    dmDisplayNamesByChannelId[option.id]
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() && !it.equals(cleanPeer, ignoreCase = true) }
                RaftComboboxOption(
                    value = option.id,
                    label = option.label,
                    group = option.group,
                    keywords = listOfNotNull(cleanPeer.takeIf { it.isNotBlank() }, displayName).distinct(),
                )
            }
        }
    }

/**
 * Builds the Creator / Assignee [RaftComboboxOption] list (web `IdentityFilterChip`, `slock#17982`):
 * - Unlabelled first group (`group = null`): the `"Created by me"` / `"Assigned to me"` shortcut
 *   (carrying the viewer's real `user:<id>` key, searchable by the shortcut wording as well as the
 *   viewer's own display name and `@handle`) and, for Assignee, `"Unassigned"`.
 * - Separated unlabelled group (`group = ""`, rendered after a hairline rule whenever shortcuts
 *   also match): remaining people and agents sorted A–Z by display name, excluding the viewer's
 *   duplicate row so one person has one value and one tag. Each person matches display name,
 *   `handle`, and `@handle`.
 */
internal fun tasksIdentityComboboxOptions(
    members: List<MemberProfile>,
    viewerUserId: String?,
    selfLabel: String?,
    unassignedLabel: String? = null,
    queryOnly: Boolean = false,
): List<RaftComboboxOption<String>> {
    val selfKey = viewerUserId?.trim()?.takeIf { it.isNotBlank() }?.let { "user:$it" }
    val selfMember = selfKey?.let { key -> members.firstOrNull { it.tasksIdentityFilterId() == key } }
    val shortcuts = buildList {
        if (selfKey != null && !selfLabel.isNullOrBlank()) {
            val selfHandle = selfMember?.handle?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
            add(
                RaftComboboxOption(
                    value = selfKey,
                    label = selfLabel,
                    group = null,
                    keywords =
                        listOfNotNull(
                            selfMember?.displayName?.trim()?.takeIf { it.isNotBlank() },
                            selfHandle,
                            selfHandle?.let { "@$it" },
                        ).distinct(),
                ),
            )
        }
        if (!unassignedLabel.isNullOrBlank()) {
            add(
                RaftComboboxOption(
                    value = TasksUnassignedAssigneeFilterId,
                    label = unassignedLabel,
                    group = null,
                ),
            )
        }
    }
    val peopleGroup = if (shortcuts.isNotEmpty()) "" else null
    val people =
        members
            .filter { member ->
                val id = member.tasksIdentityFilterId()
                id != selfKey && (!queryOnly || id.isTasksQueryIdentity())
            }
            .sortedWith(compareBy<MemberProfile> { it.displayName.lowercase() }.thenBy { it.tasksIdentityFilterId() })
            .map { member ->
                val handle = member.handle.trim().removePrefix("@").takeIf { it.isNotBlank() }
                RaftComboboxOption(
                    value = member.tasksIdentityFilterId(),
                    label = member.displayName,
                    group = peopleGroup,
                    keywords = listOfNotNull(handle, handle?.let { "@$it" }).distinct(),
                )
            }
    return shortcuts + people
}

/** Projects a multi-select [next] list back into toggle / clear intents against [selected]. */
internal fun <T> tasksApplyMultiSelection(
    selected: Set<T>,
    next: List<T>,
    onToggle: (T) -> Unit,
    onClear: () -> Unit,
) {
    if (next.isEmpty()) {
        if (selected.isNotEmpty()) onClear()
        return
    }
    val target = next.toSet()
    selected.filter { it !in target }.forEach(onToggle)
    next.filter { it !in selected }.forEach(onToggle)
}

/**
 * Builds one Tasks toolbar filter on [RaftComboboxTagFilter] inside [RaftFitToolbarChoice]:
 * unset it is a picker trigger; applied it shows removable tags in chosen order with responsive
 * `+N` folding and a clear ×, giving way to its icon + first tag at `RaftFitToolbarStep.FilterIcons`
 * and restoring labels/tags when wrapped onto the second line.
 */
@Composable
internal fun <T> tasksTagFilterChoice(
    name: String,
    icon: RaftLucideIconName,
    options: List<RaftComboboxOption<T>>,
    selected: Set<T>,
    onToggle: (T) -> Unit,
    onClear: () -> Unit,
    testTag: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    searchable: Boolean,
    searchPlaceholder: String = "",
    optionLeading: (@Composable (RaftComboboxOption<T>) -> Unit)? = null,
): Pair<RaftFitToolbarChoice, Boolean> {
    val noMatches = stringResource(Res.string.common_no_matches)
    val doneLabel = stringResource(Res.string.common_done)
    val clearLabel = stringResource(Res.string.common_clear)
    val values = selected.toList()
    val choice =
        RaftFitToolbarChoice(
            text = name,
            icon = { RaftLucideIcon(icon, Modifier.fillMaxSize(), color = raftArgbHex(LocalRaftContentColor.current)) },
            options = emptyList(),
            selectedKey = null,
            onSelect = {},
            applied = selected.isNotEmpty() || expanded,
            testTag = testTag,
            key = testTag,
            custom = { iconsOnly, controlHeight, withPopup ->
                RaftComboboxTagFilter(
                    name = name,
                    options = options,
                    values = values,
                    onValuesChange = { next -> tasksApplyMultiSelection(selected, next, onToggle, onClear) },
                    emptyText = { noMatches },
                    modifier = if (withPopup) Modifier.testTag(testTag) else Modifier,
                    leadingIcon = { RaftSlotIcon(icon) },
                    searchPlaceholder = searchPlaceholder,
                    doneLabel = doneLabel,
                    clearLabel = clearLabel,
                    optionLeading = optionLeading,
                    searchable = searchable,
                    expanded = if (withPopup) expanded else false,
                    onExpandedChange = if (withPopup) onExpandedChange else null,
                    iconOnly = iconsOnly,
                    minHeight = controlHeight,
                    triggerTestTag = if (withPopup) "$testTag-trigger" else null,
                )
            },
        )
    return choice to selected.isNotEmpty()
}

/** Leading avatar for Creator / Assignee rows: members show their avatar; shortcuts (`me`, `unassigned`) stay plain. */
@Composable
internal fun TasksIdentityOptionLeading(
    optionId: String,
    viewerIdentityId: String?,
    membersByIdentityId: Map<String, MemberProfile>,
    serverId: String?,
) {
    if (optionId == viewerIdentityId || optionId == TasksUnassignedAssigneeFilterId) return
    val member = membersByIdentityId[optionId] ?: return
    RaftMemberAvatar(
        identity = RaftMemberAvatarIdentity(member.kind, member.id.value, serverId = serverId?.trim()?.takeIf { it.isNotEmpty() }),
        label = member.displayName,
        avatarSize = 20.dp,
        carriedAvatarWireValue = member.avatarWireValueForRenderedAvatar(),
    )
}
