package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import build.raft.app.data.AgentNotTakenBy
import build.raft.app.data.ComputerNotTakenReason
import build.raft.app.data.ComputerPlacementPerson
import build.raft.app.model.MemberProfile
import build.raft.app.model.isExternalAgentRuntime
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.appendRaftTextLink
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/*
 * Agent profile > "This agent isn't on a Computer" notice (`computer_allowed_users_v0`,
 * `#wg-mobile-sync:#604`, `#wg-agent-migration:#53`, botiverse/slock `#19904`/`#19911`,
 * web `AgentNotTakenNotice.tsx`):
 * - Shown only while `computer_allowed_users_v0` is on for this server, for an agent that awaits a
 *   Computer (on no Computer, not archived, not external/cloud, not an App's bot, not a bounded
 *   public projection), and only when `GET /api/agents/:id` returned non-empty `notTakenBy`.
 * - Lists each Computer that refused to take it (with a clickable Computer name link), why, and
 *   whom to ask (or that the viewer can add/move directly).
 */

internal const val MEMBERS_AGENT_NOT_TAKEN_TAG = "agent-not-taken"

internal fun membersAgentNotTakenRowTag(machineId: String): String = "agent-not-taken-$machineId"

/** Placeholder substituted with a clickable Computer link when building the notice's `AnnotatedString`. */
private const val AGENT_NOT_TAKEN_COMPUTER_TOKEN = "__RAFT_NOT_TAKEN_COMPUTER__"

/**
 * Web `awaitsComputer`: an agent that runs on a Computer and is on none. External/cloud agents,
 * App bots, archived agents, and bounded public projections are excluded.
 */
internal fun membersAgentAwaitsComputer(
    machineId: String?,
    deleted: Boolean,
    isExternalAgent: Boolean,
    runtime: String?,
    managedByApp: Boolean,
    isBoundedPublicProjection: Boolean,
    computerHidden: Boolean = false,
): Boolean =
    machineId.isNullOrBlank() &&
        !computerHidden &&
        !deleted &&
        !isExternalAgent &&
        !isExternalAgentRuntime(runtime) &&
        !managedByApp &&
        !isBoundedPublicProjection

/** Whether [serverRole] holds `editMachines` (server owner or admin). */
internal fun membersServerRoleCanEditMachines(serverRole: String?): Boolean {
    val normalized = serverRole?.trim()?.lowercase()
    return normalized == "owner" || normalized == "admin"
}

/** Pure copy bundle for [formatAgentNotTakenEntryParts], matching web `AgentNotTakenNotice.tsx`. */
internal class AgentNotTakenCopy(
    val creator: (computer: String, creator: String) -> String,
    val creatorYou: (computer: String) -> String,
    val creatorUnknown: (computer: String) -> String,
    val noCreator: (computer: String) -> String,
    val notAutomatic: (computer: String) -> String = { c -> "$c doesn't take agents by itself." },
    val youCanAddSelf: String,
    val youCanAddOther: (creator: String) -> String,
    val askToAddSelf: (ask: String) -> String,
    val askToAddOther: (ask: String, creator: String) -> String,
    val askAdminToAddSelf: String,
    val askAdminToAddOther: (creator: String) -> String,
    val youCanMove: String,
    val askToMove: (ask: String) -> String,
    val askAdminToMove: String,
)

/** Formats the two sentences ("why" + "next") for one [AgentNotTakenBy] row, keeping [computerPlaceholder] in place. */
internal fun formatAgentNotTakenEntryParts(
    entry: AgentNotTakenBy,
    computerPlaceholder: String,
    currentUserId: String?,
    canEditMachines: Boolean,
    resolveName: (ComputerPlacementPerson) -> String,
    copy: AgentNotTakenCopy,
    canMoveNotAutomatic: Boolean = false,
): Pair<String, String> {
    val creator = entry.creator
    val ask = entry.ask
    val creatorName = creator?.let(resolveName).orEmpty()
    val askName = ask?.let(resolveName).orEmpty()
    val self = creator != null && currentUserId != null && creator.userId == currentUserId
    val viewerIsAsk = ask != null && currentUserId != null && ask.userId == currentUserId
    val viewerCanAdd = canEditMachines || viewerIsAsk
    // Moving it there takes being on the list, which an owner/admin may not be; whom it is attached by always is.
    val viewerCanMove = viewerIsAsk || (ask == null && canEditMachines)

    if (entry.reason == ComputerNotTakenReason.NotAutomatic) {
        return copy.notAutomatic(computerPlaceholder) to if (canMoveNotAutomatic) copy.youCanMove else ""
    }

    val why =
        when {
            entry.reason == ComputerNotTakenReason.NoCreator -> copy.noCreator(computerPlaceholder)
            creator == null -> copy.creatorUnknown(computerPlaceholder)
            self -> copy.creatorYou(computerPlaceholder)
            else -> copy.creator(computerPlaceholder, creatorName)
        }
    val next =
        if (creator != null) {
            when {
                viewerCanAdd -> if (self) copy.youCanAddSelf else copy.youCanAddOther(creatorName)
                ask != null -> if (self) copy.askToAddSelf(askName) else copy.askToAddOther(askName, creatorName)
                else -> if (self) copy.askAdminToAddSelf else copy.askAdminToAddOther(creatorName)
            }
        } else {
            when {
                viewerCanMove -> copy.youCanMove
                ask != null -> copy.askToMove(askName)
                else -> copy.askAdminToMove
            }
        }
    return why to next
}

@Composable
private fun rememberAgentNotTakenCopy(): AgentNotTakenCopy {
    val creator = stringResource(Res.string.agent_not_taken_creator, "\u0001", "\u0002")
    val creatorYou = stringResource(Res.string.agent_not_taken_creator_you, "\u0001")
    val creatorUnknown = stringResource(Res.string.agent_not_taken_creator_unknown, "\u0001")
    val noCreator = stringResource(Res.string.agent_not_taken_no_creator, "\u0001")
    val notAutomatic = stringResource(Res.string.agent_not_taken_not_automatic, "\u0001")
    val youCanAddSelf = stringResource(Res.string.agent_not_taken_you_can_add_self)
    val youCanAddOther = stringResource(Res.string.agent_not_taken_you_can_add_other, "\u0001")
    val askToAddSelf = stringResource(Res.string.agent_not_taken_ask_to_add_self, "\u0001")
    val askToAddOther = stringResource(Res.string.agent_not_taken_ask_to_add_other, "\u0001", "\u0002")
    val askAdminToAddSelf = stringResource(Res.string.agent_not_taken_ask_admin_to_add_self)
    val askAdminToAddOther = stringResource(Res.string.agent_not_taken_ask_admin_to_add_other, "\u0001")
    val youCanMove = stringResource(Res.string.agent_not_taken_you_can_move)
    val askToMove = stringResource(Res.string.agent_not_taken_ask_to_move, "\u0001")
    val askAdminToMove = stringResource(Res.string.agent_not_taken_ask_admin_to_move)
    return remember(
        creator,
        creatorYou,
        creatorUnknown,
        noCreator,
        notAutomatic,
        youCanAddSelf,
        youCanAddOther,
        askToAddSelf,
        askToAddOther,
        askAdminToAddSelf,
        askAdminToAddOther,
        youCanMove,
        askToMove,
        askAdminToMove,
    ) {
        AgentNotTakenCopy(
            creator = { c, p -> creator.replace("\u0001", c).replace("\u0002", p) },
            creatorYou = { c -> creatorYou.replace("\u0001", c) },
            creatorUnknown = { c -> creatorUnknown.replace("\u0001", c) },
            noCreator = { c -> noCreator.replace("\u0001", c) },
            notAutomatic = { c -> notAutomatic.replace("\u0001", c) },
            youCanAddSelf = youCanAddSelf,
            youCanAddOther = { p -> youCanAddOther.replace("\u0001", p) },
            askToAddSelf = { a -> askToAddSelf.replace("\u0001", a) },
            askToAddOther = { a, p -> askToAddOther.replace("\u0001", a).replace("\u0002", p) },
            askAdminToAddSelf = askAdminToAddSelf,
            askAdminToAddOther = { p -> askAdminToAddOther.replace("\u0001", p) },
            youCanMove = youCanMove,
            askToMove = { a -> askToMove.replace("\u0001", a) },
            askAdminToMove = askAdminToMove,
        )
    }
}

@Composable
internal fun MembersAgentNotTakenNotice(
    entries: List<AgentNotTakenBy>,
    currentUserId: String?,
    canEditMachines: Boolean,
    serverMembers: List<MemberProfile>,
    onOpenComputerById: ((String) -> Unit)?,
    canMoveNotAutomatic: (machineId: String) -> Boolean = { false },
    modifier: Modifier = Modifier,
) {
    if (entries.isEmpty()) return
    val copy = rememberAgentNotTakenCopy()
    val membersById = remember(serverMembers) { serverMembers.associateBy { it.id.value } }
    val resolveName: (ComputerPlacementPerson) -> String = { person ->
        val member = membersById[person.userId]
        member?.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: member?.handle?.trim()?.takeIf { it.isNotEmpty() }
            ?: person.name
    }
    RaftBanner(
        description = AnnotatedString(""),
        status = RaftBannerStatus.Warning,
        title = stringResource(Res.string.agent_not_taken_title),
        showIcon = true,
        live = false,
        modifier = modifier.testTag(MEMBERS_AGENT_NOT_TAKEN_TAG),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                entries.forEach { entry ->
                    val (whyTemplate, nextSentence) =
                        formatAgentNotTakenEntryParts(
                            entry = entry,
                            computerPlaceholder = AGENT_NOT_TAKEN_COMPUTER_TOKEN,
                            currentUserId = currentUserId,
                            canEditMachines = canEditMachines,
                            resolveName = resolveName,
                            copy = copy,
                            canMoveNotAutomatic = canMoveNotAutomatic(entry.machineId),
                        )
                    val line =
                        buildAnnotatedString {
                            val tokenIdx = whyTemplate.indexOf(AGENT_NOT_TAKEN_COMPUTER_TOKEN)
                            if (tokenIdx >= 0) {
                                append(whyTemplate.substring(0, tokenIdx))
                                if (onOpenComputerById != null) {
                                    appendRaftTextLink(
                                        text = entry.machineName,
                                        onClick = { onOpenComputerById(entry.machineId) },
                                    )
                                } else {
                                    append(entry.machineName)
                                }
                                append(whyTemplate.substring(tokenIdx + AGENT_NOT_TAKEN_COMPUTER_TOKEN.length))
                            } else {
                                append(whyTemplate)
                            }
                            if (nextSentence.isNotBlank()) {
                                append(" ")
                                append(nextSentence)
                            }
                        }
                    RaftText(
                        text = line,
                        style = RaftTheme.typography.callout,
                        color = RaftTheme.colors.foreground,
                        modifier = Modifier.testTag(membersAgentNotTakenRowTag(entry.machineId)),
                    )
                }
            }
        },
    )
}
