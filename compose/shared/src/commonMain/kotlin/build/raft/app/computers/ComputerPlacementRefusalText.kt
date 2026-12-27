package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import build.raft.app.resources.*

/**
 * Localized strings for [formatPlacementRefusalText] (web `placementRefusalText.ts`,
 * `#wg-agent-migration:#53`, `docs/contracts/computer-placement.md`):
 * "Only people on its list · lin can add you" / "Only people on its list · you can add yourself" /
 * "Only people on its list · an owner or admin can add you".
 */
internal class ComputerPlacementRefusalCopy(
    val withActor: (step: String, actor: String) -> String,
    val refusesYou: String,
    val canAddYouSelf: String,
    val canAddYouOther: (who: String) -> String,
    val adminCanAddYou: String,
)

/**
 * Formats why a Computer whose list excludes this person cannot be picked, and who can add them.
 * - [self] == true: the viewer (an owner/admin) can add themselves.
 * - [who] non-blank: that person (the attacher or named admin) can add the viewer.
 * - otherwise: an owner or admin can add the viewer.
 */
internal fun formatPlacementRefusalText(
    self: Boolean,
    who: String?,
    copy: ComputerPlacementRefusalCopy,
): String {
    val cleanWho = who?.trim()?.takeIf { it.isNotEmpty() }
    val actor =
        when {
            self -> copy.canAddYouSelf
            cleanWho != null -> copy.canAddYouOther(cleanWho)
            else -> copy.adminCanAddYou
        }
    return copy.withActor(copy.refusesYou, actor)
}

@Composable
internal fun rememberComputerPlacementRefusalCopy(): ComputerPlacementRefusalCopy {
    val withActor = stringResource(Res.string.agent_migration_target_reason_with_actor, "\u0001", "\u0002")
    val refusesYou = stringResource(Res.string.settings_computers_placement_refuses_you)
    val canAddYouSelf = stringResource(Res.string.settings_computers_placement_can_add_you_self)
    val canAddYouOther = stringResource(Res.string.settings_computers_placement_can_add_you_other, "\u0001")
    val adminCanAddYou = stringResource(Res.string.settings_computers_placement_admin_can_add_you)
    return remember(withActor, refusesYou, canAddYouSelf, canAddYouOther, adminCanAddYou) {
        ComputerPlacementRefusalCopy(
            withActor = { step, actor -> withActor.replace("\u0001", step).replace("\u0002", actor) },
            refusesYou = refusesYou,
            canAddYouSelf = canAddYouSelf,
            canAddYouOther = { who -> canAddYouOther.replace("\u0001", who) },
            adminCanAddYou = adminCanAddYou,
        )
    }
}
