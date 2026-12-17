package build.raft.designsystem.vcase

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.LocalRaftHoveredPreview
import build.raft.designsystem.components.LocalRaftPressedPreview
import build.raft.designsystem.components.RaftAddSlot
import build.raft.designsystem.components.RaftAddSlotRow
import build.raft.designsystem.components.RaftAvatar
import build.raft.designsystem.components.RaftAvatarGroupCount
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftAvatarType
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftLightboxDirection
import build.raft.designsystem.components.RaftLightboxNavigationButton
import build.raft.designsystem.components.RaftReferenceBadge
import build.raft.designsystem.components.RaftRemovableTag
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.theme.RaftTheme
import dev.vcase.VCase
import build.raft.designsystem.tokens.RaftUiPalette

@Composable
private fun SlotIcon(glyph: RaftGlyph = RaftGlyph.Plus) = RaftGlyphIcon(glyph, size = 16.dp)

/**
 * raft-design Shape › The add slot (raft-design #1679, #1691; slock #19218 / #19313): the members
 * strip's square after a real face and a `+N` count, at rest, hovered (`fill-subtle`), pressed
 * (`fill-medium`) and disabled; then the add-members list's rows: Add agent, the promoted
 * "Add agent “Nova”" on `brand-soft` hovered, a disabled row, and Invite people from outside
 * with its line and a spinner.
 */
@VCase("ds.add-slot.gallery")
@Composable
fun AddSlotGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Md, initials = "A")
            RaftAvatarGroupCount("+12", RaftAvatarSize.Md)
            RaftAddSlot("Add members", onClick = {}, size = RaftAvatarSize.Md.edge) { SlotIcon() }
            CompositionLocalProvider(LocalRaftHoveredPreview provides true) {
                RaftAddSlot("Add members", onClick = {}, size = RaftAvatarSize.Md.edge) { SlotIcon() }
            }
            CompositionLocalProvider(LocalRaftPressedPreview provides true) {
                RaftAddSlot("Add members", onClick = {}, size = RaftAvatarSize.Md.edge) { SlotIcon() }
            }
            RaftAddSlot("Add members", onClick = {}, size = RaftAvatarSize.Md.edge, enabled = false) { SlotIcon() }
            Caption("Default, hovered, pressed, disabled")
        }
        Column(Modifier.width(360.dp).background(RaftTheme.colors.layerCard).padding(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RaftAddSlotRow("Add agent", onClick = {}, description = "Joins #launch automatically after creation") { SlotIcon() }
            CompositionLocalProvider(LocalRaftHoveredPreview provides true) {
                RaftAddSlotRow("Add agent “Nova”", onClick = {}, description = "Joins #launch automatically after creation", tint = RaftTheme.colors.brandSoft) { SlotIcon() }
            }
            RaftAddSlotRow("Add agent", onClick = {}, enabled = false) { SlotIcon() }
            RaftAddSlotRow(
                "Invite people outside Acme",
                onClick = {},
                description = "They join this channel only",
                tileSize = 20.dp,
                trailing = { RaftSpinner(size = RaftSpinnerSize.Sm) },
            ) { SlotIcon(RaftGlyph.AtSign) }
        }
    }
}

/**
 * raft-ui `LightboxNavigationButton` on the lightbox's dark backdrop: previous and next at rest,
 * next hovered and pressed, and previous at the first image (disabled, still in place).
 */
@VCase("ds.lightbox-navigation.gallery")
@Composable
fun LightboxNavigationGallery() {
    Box(Modifier.background(RaftUiPalette.stickerInk).padding(24.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftLightboxNavigationButton(RaftLightboxDirection.Previous, "Previous image", onClick = {})
            RaftLightboxNavigationButton(RaftLightboxDirection.Next, "Next image", onClick = {})
            CompositionLocalProvider(LocalRaftHoveredPreview provides true) {
                RaftLightboxNavigationButton(RaftLightboxDirection.Next, "Next image", onClick = {})
            }
            CompositionLocalProvider(LocalRaftPressedPreview provides true) {
                RaftLightboxNavigationButton(RaftLightboxDirection.Next, "Next image", onClick = {})
            }
            RaftLightboxNavigationButton(RaftLightboxDirection.Previous, "Previous image", onClick = {}, enabled = false)
        }
    }
}

/**
 * A message reference badge (slock #19212): with a permalink (the soft `information` button),
 * hovered, and without one (soft `muted`); then removable tags (slock #19210), one long enough to
 * truncate in a narrow box, and one whose removal is under way.
 */
@VCase("ds.reference-and-removable-tags.gallery")
@Composable
fun ReferenceAndRemovableTagsGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftReferenceBadge("#launch:msg-7f3a", onClick = {}, icon = { RaftGlyphIcon(RaftGlyph.Hash, size = 14.dp) })
            CompositionLocalProvider(LocalRaftHoveredPreview provides true) {
                RaftReferenceBadge("#launch:msg-7f3a", onClick = {}, icon = { RaftGlyphIcon(RaftGlyph.Hash, size = 14.dp) })
            }
            RaftReferenceBadge("#archive:msg-91c0", icon = { RaftGlyphIcon(RaftGlyph.Hash, size = 14.dp) })
            Caption("Linked, hovered, no link")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftRemovableTag("Raft", removeLabel = "Remove “Raft”", onRemove = {})
            RaftRemovableTag("Kubernetes", removeLabel = "Remove “Kubernetes”", onRemove = {})
            CompositionLocalProvider(LocalRaftHoveredPreview provides true) {
                RaftRemovableTag("botiverse", removeLabel = "Remove “botiverse”", onRemove = {})
            }
            Box(Modifier.width(120.dp)) {
                RaftRemovableTag("a very long dictionary phrase", removeLabel = "Remove", onRemove = {})
            }
            RaftRemovableTag("Stamp", removeLabel = "Remove “Stamp”", onRemove = {}, removeEnabled = false)
        }
    }
}
