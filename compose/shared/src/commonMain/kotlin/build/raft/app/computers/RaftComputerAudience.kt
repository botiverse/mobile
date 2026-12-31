package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import build.raft.app.data.SettingsComputerCreatorSnapshot
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.avatarWireValueForAvatarSlot
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftAvatarGroup
import build.raft.designsystem.components.RaftAvatarGroupCount
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.joinList

/*
 * Web `ComputerAudience.tsx` (botiverse/slock #20326, `docs/contracts/computer-placement.md`):
 * who may use a Computer a member added (`placementEditor == "attacher"` and `allowedUserIds != null`),
 * shown beside its name in the Computers list and beside its status on its detail page:
 * - "Only you" soft muted badge while nobody but the viewer may use it;
 * - else up to 3 human faces in a `RaftAvatarGroup` (who it is attached by first) plus `+N`, with
 *   an accessible label that names the known people and counts any unnamed/hidden ones.
 * Renders nothing on any non-member Computer or one open to everyone (`allowedUserIds == null`).
 */

private const val RAFT_COMPUTER_AUDIENCE_MAX_FACES = 3

internal fun raftComputerAudienceTestTag(computerId: String): String = "computer-audience-$computerId"

internal data class RaftComputerAudiencePerson(
    val id: String,
    val name: String?,
    val avatarWireValue: String?,
)

internal sealed interface RaftComputerAudiencePresentation {
    data object OnlyYou : RaftComputerAudiencePresentation

    data class Faces(val people: List<RaftComputerAudiencePerson>) : RaftComputerAudiencePresentation
}

/**
 * Pure projection of [ComputerAudience.tsx]: builds the deduplicated list of people
 * (`[attacherId, ...allowedUserIds]` where `attacherId = creator?.id ?: creatorUserId`), resolves
 * names/avatars from [members] (falling back to [creator]), and decides between `OnlyYou` and
 * `Faces`. Returns null when this Computer has no member-audience indicator to show.
 */
internal fun raftComputerAudiencePresentation(
    isMemberOwnComputer: Boolean,
    allowedUserIds: List<String>?,
    creator: SettingsComputerCreatorSnapshot?,
    creatorUserId: String?,
    members: List<MemberProfile>,
    viewerUserId: String?,
): RaftComputerAudiencePresentation? {
    if (!isMemberOwnComputer || allowedUserIds == null) return null
    val attacherId = creator?.id?.trim()?.takeIf { it.isNotEmpty() } ?: creatorUserId?.trim()?.takeIf { it.isNotEmpty() }
    val orderedIds =
        buildList {
            if (attacherId != null) add(attacherId)
            allowedUserIds.forEach { raw ->
                val clean = raw.trim()
                if (clean.isNotEmpty() && clean !in this) add(clean)
            }
        }
    if (orderedIds.isEmpty()) return null
    val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() }
    if (orderedIds.size == 1 && orderedIds[0] == viewer) {
        return RaftComputerAudiencePresentation.OnlyYou
    }
    val membersById = members.associateBy { it.id.value.trim() }
    val people =
        orderedIds.map { id ->
            val knownMember = membersById[id]
            val knownCreator = creator?.takeIf { it.id.trim() == id }
            val displayName =
                knownMember?.let { it.displayName.trim().ifBlank { it.handle.trim() } }?.takeIf { it.isNotEmpty() }
                    ?: knownCreator?.let { it.displayName?.trim()?.takeIf(String::isNotEmpty) ?: it.name.trim() }?.takeIf { it.isNotEmpty() }
            val avatarWire =
                when {
                    knownMember != null -> knownMember.avatarWireValueForAvatarSlot()
                    knownCreator != null ->
                        avatarWireValueForAvatarSlot(
                            kind = MemberKind.Human,
                            id = id,
                            avatarWireValue = null,
                            avatarUrl = knownCreator.avatarUrl,
                        )
                    else -> null
                }
            RaftComputerAudiencePerson(id = id, name = displayName, avatarWireValue = avatarWire)
        }
    return RaftComputerAudiencePresentation.Faces(people)
}

@Composable
internal fun RaftComputerAudience(
    computerId: String,
    isMemberOwnComputer: Boolean,
    allowedUserIds: List<String>?,
    creator: SettingsComputerCreatorSnapshot?,
    creatorUserId: String?,
    members: List<MemberProfile>,
    viewerUserId: String?,
    modifier: Modifier = Modifier,
) {
    val presentation =
        remember(isMemberOwnComputer, allowedUserIds, creator, creatorUserId, members, viewerUserId) {
            raftComputerAudiencePresentation(
                isMemberOwnComputer = isMemberOwnComputer,
                allowedUserIds = allowedUserIds,
                creator = creator,
                creatorUserId = creatorUserId,
                members = members,
                viewerUserId = viewerUserId,
            )
        } ?: return
    val tag = raftComputerAudienceTestTag(computerId)
    when (presentation) {
        RaftComputerAudiencePresentation.OnlyYou -> {
            RaftBadge(
                text = stringResource(Res.string.settings_computers_placement_only_you),
                appearance = RaftBadgeAppearance.Soft,
                variant = RaftBadgeVariant.Muted,
                modifier = modifier.testTag(tag),
            )
        }
        is RaftComputerAudiencePresentation.Faces -> {
            val people = presentation.people
            val names = people.mapNotNull { it.name }
            val unnamed = people.size - names.size
            val unnamedLabel =
                if (unnamed > 0) {
                    if (names.isNotEmpty()) {
                        if (unnamed == 1) {
                            stringResource(Res.string.settings_computers_placement_unnamed_others_one, unnamed)
                        } else {
                            stringResource(Res.string.settings_computers_placement_unnamed_others_other, unnamed)
                        }
                    } else {
                        if (unnamed == 1) {
                            stringResource(Res.string.settings_computers_placement_unnamed_people_one, unnamed)
                        } else {
                            stringResource(Res.string.settings_computers_placement_unnamed_people_other, unnamed)
                        }
                    }
                } else {
                    null
                }
            val spoken = LocalRaftStrings.current.joinList(if (unnamedLabel != null) names + unnamedLabel else names)
            RaftAvatarGroup(
                modifier =
                    modifier
                        .testTag(tag)
                        .clearAndSetSemantics {
                            if (spoken.isNotEmpty()) contentDescription = spoken
                        },
            ) {
                people.take(RAFT_COMPUTER_AUDIENCE_MAX_FACES).forEach { person ->
                    RaftAppAvatarSticker(
                        kind = RaftAvatarKind.Human,
                        avatarWireValue = person.avatarWireValue,
                        label = person.name.orEmpty(),
                        size = RaftAvatarSize.Xs,
                        cacheSubject = raftMemberAvatarCacheSubject(MemberKind.Human, person.id),
                    )
                }
                if (people.size > RAFT_COMPUTER_AUDIENCE_MAX_FACES) {
                    RaftAvatarGroupCount(
                        text = "+${people.size - RAFT_COMPUTER_AUDIENCE_MAX_FACES}",
                        size = RaftAvatarSize.Xs,
                    )
                }
            }
        }
    }
}
