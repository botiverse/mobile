package build.raft.app.thread

import build.raft.app.resources.*
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAppAvatarSticker
import build.raft.app.RaftAvatarKind
import build.raft.app.model.ExternalMessageAuthor
import build.raft.app.rememberExternalProviderLabel
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftPreviewCardHeader
import build.raft.designsystem.components.RaftPreviewCardTitle
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme

/**
 * Web `ExternalIdentityPreviewBody` (`components/message/ExternalIdentityPreviewCard.tsx`): who a
 * Slack-bridged (external) author is, in a [build.raft.designsystem.components.RaftPreviewCard]
 * on their avatar in a message (the web's external @mention card is not wired yet). Never a
 * Raft member: no profile, no actions.
 *
 * - The avatar: the provider's picture, else the name's initials (web `AvatarSlot type="app"`).
 * - The name (`text-headline`), then "Slack · Human" (`text-footnote` `foreground-muted`; the kind
 *   alone without a provider), "From Acme" when the workspace is known, and "External identity"
 *   (`text-caption` `foreground-hint`).
 *
 * The web's App line and "Posted as" need the author's App and linked profile, which the app's
 * message author does not carry yet.
 */
@Composable
internal fun RaftExternalIdentityPreviewCardContent(
    author: ExternalMessageAuthor,
    /** The name to show: [externalAuthorShownName] (the localized "External user" when unnamed). */
    shownName: String,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    // Web `flex items-start gap-3 p-4`.
    RaftPreviewCardHeader(leading = { ExternalIdentityAvatar(author, shownName) }) {
        RaftPreviewCardTitle(shownName)
        val kind = stringResource(author.actorKindLabel())
        val provider = rememberExternalProviderLabel(author.provider)
        RaftText(
            if (provider != null) stringResource(Res.string.message_external_identity_provider_and_kind, provider, kind) else kind,
            style = typography.footnote,
            color = colors.foregroundMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        author.workspaceName?.let { workspace ->
            Spacer(Modifier.height(4.dp))
            RaftText(
                stringResource(Res.string.message_external_identity_from_workspace, workspace),
                style = typography.footnote,
                color = colors.foregroundMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        RaftText(
            stringResource(Res.string.message_external_identity_projection),
            style = typography.caption,
            color = colors.foregroundHint,
        )
    }
}

/** Web `EXTERNAL_ACTOR_KIND_MESSAGE_IDS`: `bot` reads "App"; anything unknown "External participant". */
internal fun ExternalMessageAuthor.actorKindLabel() =
    when (actorKind) {
        "human" -> Res.string.message_external_identity_kind_human
        "guest" -> Res.string.message_external_identity_kind_guest
        "remote" -> Res.string.message_external_identity_kind_remote
        "bot" -> Res.string.message_external_identity_kind_app
        else -> Res.string.message_external_identity_kind_unknown
    }

@Composable
private fun ExternalIdentityAvatar(author: ExternalMessageAuthor, shownName: String) {
    // web `AvatarSlot type="app"`: the external author's picture, else (or when it fails) their initials.
    RaftAppAvatarSticker(kind = RaftAvatarKind.Labeled, avatarWireValue = author.avatarUrl, label = shownName, size = RaftAvatarSize.Lg)
}
