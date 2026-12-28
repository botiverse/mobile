package build.raft.designsystem.vcase

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.LocalRaftFocusedPreview
import build.raft.designsystem.components.LocalRaftHoveredPreview
import build.raft.designsystem.components.LocalRaftListRowIconSize
import build.raft.designsystem.components.LocalRaftPressedPreview
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.components.LocalRaftTooltipPreview
import build.raft.designsystem.components.RaftAgentStateChip
import build.raft.designsystem.components.RaftAgentTag
import build.raft.designsystem.components.RaftAvatar
import build.raft.designsystem.components.RaftAvatarAttentionLight
import build.raft.designsystem.components.RaftAvatarBadgeBox
import build.raft.designsystem.components.RaftAvatarBadgePosition
import build.raft.designsystem.components.RaftAvatarEmpty
import build.raft.designsystem.components.RaftAvatarGroup
import build.raft.designsystem.components.RaftAvatarGroupCount
import build.raft.designsystem.components.RaftAvatarOriginBox
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftAvatarTrigger
import build.raft.designsystem.components.RaftAvatarType
import build.raft.designsystem.components.RaftBackButton
import build.raft.designsystem.components.RaftBackButtonDefaults
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftCardFooterText
import build.raft.designsystem.components.RaftCardSection
import build.raft.designsystem.components.RaftCardVariant
import build.raft.designsystem.components.RaftCodeBlock
import build.raft.designsystem.components.RaftConversationKindGlyph
import build.raft.designsystem.components.RaftConversationKindIcon
import build.raft.designsystem.components.RaftDescriptionList
import build.raft.designsystem.components.RaftDescriptionListDirection
import build.raft.designsystem.components.RaftGlyph
import build.raft.designsystem.components.RaftGlyphIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonShape
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftIconTileSize
import build.raft.designsystem.components.RaftIconTileVariant
import build.raft.designsystem.components.RaftInboxItemLeading
import build.raft.designsystem.components.RaftInboxItemLeadingBadge
import build.raft.designsystem.components.RaftInboxItemLeadingDefaults
import build.raft.designsystem.components.RaftListRow
import build.raft.designsystem.components.RaftListRowChevron
import build.raft.designsystem.components.RaftListRowGroup
import build.raft.designsystem.components.RaftListRowMeta
import build.raft.designsystem.components.RaftListRowGroupItem
import build.raft.designsystem.components.RaftListRowGroupHeading
import build.raft.designsystem.components.RaftListRowAccordionItem
import build.raft.designsystem.components.RaftListRowText
import build.raft.designsystem.components.RaftListRowValue
import build.raft.designsystem.components.RaftListRowVariant
import build.raft.designsystem.components.RaftMentionMarker
import build.raft.designsystem.components.RaftMessageDelegatedAvatar
import build.raft.designsystem.components.RaftMessageImageDimensions
import build.raft.designsystem.components.RaftMessageImageFit
import build.raft.designsystem.components.RaftMessageImageFrame
import build.raft.designsystem.components.RaftMessageImageGallery
import build.raft.designsystem.components.RaftMessageReferenceReadMark
import build.raft.designsystem.components.RaftMeter
import build.raft.designsystem.components.RaftMeterSize
import build.raft.designsystem.components.RaftMutedCount
import build.raft.designsystem.components.RaftOtterIndicator
import build.raft.designsystem.components.RaftPageLoadState
import build.raft.designsystem.components.RaftPageLoadingBar
import build.raft.designsystem.components.RaftPanelNotice
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.RaftPickerTriggerSize
import build.raft.designsystem.components.RaftPresence
import build.raft.designsystem.components.RaftPressSurface
import build.raft.designsystem.components.RaftProgressBar
import build.raft.designsystem.components.RaftProgressBarSize
import build.raft.designsystem.components.RaftProgressBarVariant
import build.raft.designsystem.components.RaftQuietUnreadDot
import build.raft.designsystem.components.RaftRadio
import build.raft.designsystem.components.RaftReadOnlyComposer
import build.raft.designsystem.components.RaftReadOnlyField
import build.raft.designsystem.components.RaftRiskTone
import build.raft.designsystem.components.RaftRowTone
import build.raft.designsystem.components.RaftRuntimeChip
import build.raft.designsystem.components.RaftSection
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSectionEyebrowIcon
import build.raft.designsystem.components.RaftSidebarChannelItem
import build.raft.designsystem.components.RaftSidebarGroupLabel
import build.raft.designsystem.components.RaftSidebarItem
import build.raft.designsystem.components.RaftSidebarItemIcon
import build.raft.designsystem.components.RaftSidebarItemMeta
import build.raft.designsystem.components.RaftSidebarItemVariant
import build.raft.designsystem.components.RaftSidebarSectionAction
import build.raft.designsystem.components.RaftSidebarSectionHeader
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSkeletonVariant
import build.raft.designsystem.components.RaftSlider
import build.raft.designsystem.components.RaftSpinner
import build.raft.designsystem.components.RaftSpinnerSize
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.designsystem.components.RaftStep
import build.raft.designsystem.components.RaftStepStatus
import build.raft.designsystem.components.RaftSteps
import build.raft.designsystem.components.RaftStickerDisc
import build.raft.designsystem.components.RaftStickerTile
import build.raft.designsystem.components.RaftSwitch
import build.raft.designsystem.components.RaftTaskStatus
import build.raft.designsystem.components.RaftTaskStatusBadge
import build.raft.designsystem.components.RaftTaskStatusBadgeSize
import build.raft.designsystem.components.RaftTextLink
import build.raft.designsystem.components.RaftUnreadCount
import build.raft.designsystem.components.raftActiveStickerLook
import build.raft.designsystem.components.raftPressOverlay
import build.raft.designsystem.components.raftPressOverlayColor
import build.raft.designsystem.components.raftSticker
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import dev.vcase.VCase

// PR 2 display components: one golden per component x appearance holding its state
// matrix (see ComponentScreenshotTest for the conventions). Pressed, hovered and focused
// cells are forced through [LocalRaftPressedPreview] / [LocalRaftHoveredPreview] /
// [LocalRaftFocusedPreview], open tooltips through [LocalRaftTooltipPreview]; spinners are
// frozen on their first step.
//
// Visual-testing case ids (mobile DRI hand-off): [avatarListRow] reproduces
// `components.ui.avatar-list-row.states`; [listRow], [card], [descriptionList],
// [badgeTags], [sectionAndCode] and [banner] hold the parts of
// `screens.members.agent-detail.*`, `components.members.agent-detail.profile` and
// `components.settings.root.page`.
// These replace DisplayComponentScreenshotTest (each _light/_dark).

/** Spinners frozen on their first step. */
@Composable
private fun StillSpinner(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalRaftSpinnerStillStep provides 0, content = content)
}

@VCase("ds.conversation-kind-glyphs.gallery")
@Composable
fun ConversationKindGlyphsGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Caption("Thread, DirectMessage, Chat, Feedback: 16 at 1.5 and 2 (sidebar icon)")
        listOf(1.5f, 2f).forEach { stroke ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RaftConversationKindGlyph.entries.forEach { glyph ->
                    RaftConversationKindIcon(glyph, size = 16.dp, strokeWidth = stroke)
                }
            }
        }
    }
}

@VCase("ds.button.gallery")
@Composable
fun ButtonGallery() {
    StillSpinner {
        val states = listOf("Rest", "Pressed", "Focused", "Disabled", "Busy")
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Caption("", Modifier.width(72.dp))
                states.forEach { Caption(it, Modifier.width(132.dp)) }
            }
            RaftButtonVariant.entries.forEach { variant ->
                val onFrame = variant == RaftButtonVariant.OnFrame
                Row(
                    Modifier.then(if (onFrame) Modifier.background(RaftTheme.colors.layerFrame).padding(vertical = 6.dp) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Caption(variant.name, Modifier.width(72.dp))
                    states.forEach { state ->
                        Box(Modifier.width(132.dp)) {
                            StateCell(pressed = state == "Pressed", focused = state == "Focused") {
                                RaftButton(
                                    text = buttonLabel(variant),
                                    onClick = {},
                                    variant = variant,
                                    enabled = state != "Disabled",
                                    loading = state == "Busy",
                                    loadingLabel = "Saving…",
                                )
                            }
                        }
                    }
                }
            }
            Caption("Sizes: md 32, lg 44, xl 52; icons before and after the label")
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                RaftButton("Create Channel", onClick = {}, variant = RaftButtonVariant.Primary, leadingIcon = { Glyph(RaftGlyph.Plus) })
                RaftButton("Send for Review", onClick = {}, size = RaftButtonSize.Lg, trailingIcon = { Glyph(RaftGlyph.ChevronRight) })
                RaftButton("Continue", onClick = {}, variant = RaftButtonVariant.Primary, size = RaftButtonSize.Xl, modifier = Modifier.width(240.dp))
            }
            Caption("A label that doesn't fit ends in an ellipsis; trailing text (a link's domain) stays whole")
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(132.dp)) { RaftButton("Approve the quarterly release", onClick = {}) }
                RaftButton("Open settings", onClick = {}, variant = RaftButtonVariant.Ghost, trailingText = "linear.app")
                Box(Modifier.width(180.dp)) { RaftButton("Open integration settings", onClick = {}, trailingText = "linear.app") }
            }
        }
    }
}

/**
 * raft-ui 0.115.1 Button `compact` (raft-design button.md › Status-line actions): 22dp, caption
 * bold, 8dp padding, `radius-chip`, on a dense status line beside the 20dp status chip; every
 * variant and state, then the lines it is for (an agent's status line, a question card's Undo).
 */
@VCase("ds.button.compact")
@Composable
fun ButtonCompactGallery() {
    StillSpinner {
        val states = listOf("Rest", "Pressed", "Focused", "Disabled", "Busy")
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Caption("", Modifier.width(72.dp))
                states.forEach { Caption(it, Modifier.width(96.dp)) }
            }
            RaftButtonVariant.entries.forEach { variant ->
                val onFrame = variant == RaftButtonVariant.OnFrame
                Row(
                    Modifier.then(if (onFrame) Modifier.background(RaftTheme.colors.layerFrame).padding(vertical = 6.dp) else Modifier),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Caption(variant.name, Modifier.width(72.dp))
                    states.forEach { state ->
                        Box(Modifier.width(96.dp)) {
                            StateCell(pressed = state == "Pressed", focused = state == "Focused") {
                                RaftButton(
                                    text = "Retry",
                                    onClick = {},
                                    variant = variant,
                                    size = RaftButtonSize.Compact,
                                    enabled = state != "Disabled",
                                    loading = state == "Busy",
                                    loadingLabel = "Retrying…",
                                )
                            }
                        }
                    }
                }
            }
            Caption("On a status line: as tall as the chip beside it, never squashed by hand")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                RaftBadge("Error", variant = RaftBadgeVariant.Danger)
                RaftButton("Retry", onClick = {}, size = RaftButtonSize.Compact)
                RaftButton("Change model", onClick = {}, size = RaftButtonSize.Compact)
                RaftButton("Stop", onClick = {}, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Compact)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                RaftText("Answered: Ship it", style = RaftTheme.typography.caption, color = RaftTheme.colors.foregroundMuted)
                RaftButton("Undo", onClick = {}, variant = RaftButtonVariant.Ghost, size = RaftButtonSize.Compact)
                RaftButton("Recheck", onClick = {}, size = RaftButtonSize.Compact, leadingIcon = { Glyph(RaftGlyph.Clock, 14.dp) })
            }
        }
    }
}

@VCase("ds.icon-button.gallery")
@Composable
fun IconButtonGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Xs (24) and Sm (28) at the chip radius, Md (32, 36 on the frame) and Lg (44): rest, pressed, hovered, focused, disabled")
        RaftButtonVariant.entries.forEach { variant ->
            val onFrame = variant == RaftButtonVariant.OnFrame
            Row(
                Modifier.then(if (onFrame) Modifier.background(RaftTheme.colors.layerFrame) else Modifier).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Caption(variant.name, Modifier.width(72.dp))
                (RaftIconButtonSize.entries - RaftIconButtonSize.Row).forEach { size ->
                    listOf("Rest", "Pressed", "Hovered", "Focused", "Disabled").forEach { state ->
                        StateCell(pressed = state == "Pressed", focused = state == "Focused", hovered = state == "Hovered") {
                            RaftIconButton(
                                onClick = {},
                                tooltip = "Add Reaction",
                                variant = variant,
                                size = size,
                                enabled = state != "Disabled",
                            ) {
                                Glyph(
                                    RaftGlyph.Plus,
                                    when (size) {
                                        RaftIconButtonSize.Lg -> 22.dp
                                        RaftIconButtonSize.Md -> 18.dp
                                        else -> 16.dp
                                    },
                                )
                            }
                        }
                    }
                    Box(Modifier.width(12.dp))
                }
            }
        }
    }
}

/**
 * [RaftIconButtonShape.Circle]: every variant at Sm (28), Md (32) and Lg (44), rest, pressed,
 * focused and disabled, then a pressed rounded and a pressed circle side by side: the same press
 * overlay, inside each outline.
 */
@VCase("ds.icon-button.circle")
@Composable
fun IconButtonCircleGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Circle: Sm (28), Md (32, 36 on the frame) and Lg (44): rest, pressed, focused, disabled")
        RaftButtonVariant.entries.forEach { variant ->
            val onFrame = variant == RaftButtonVariant.OnFrame
            Row(
                Modifier.then(if (onFrame) Modifier.background(RaftTheme.colors.layerFrame) else Modifier).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Caption(variant.name, Modifier.width(72.dp))
                listOf(RaftIconButtonSize.Sm, RaftIconButtonSize.Md, RaftIconButtonSize.Lg).forEach { size ->
                    listOf("Rest", "Pressed", "Focused", "Disabled").forEach { state ->
                        StateCell(pressed = state == "Pressed", focused = state == "Focused") {
                            RaftIconButton(
                                onClick = {},
                                tooltip = "Play",
                                variant = variant,
                                size = size,
                                shape = RaftIconButtonShape.Circle,
                                enabled = state != "Disabled",
                            ) {
                                Glyph(
                                    RaftGlyph.Plus,
                                    when (size) {
                                        RaftIconButtonSize.Lg -> 22.dp
                                        RaftIconButtonSize.Md -> 18.dp
                                        else -> 16.dp
                                    },
                                )
                            }
                        }
                    }
                    Box(Modifier.width(12.dp))
                }
            }
        }
        Caption("Pressed, Lg: Rounded (toolbars, top bars) and Circle (floating, media, voice / send)")
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf(RaftButtonVariant.Ghost, RaftButtonVariant.Default).forEach { variant ->
                RaftIconButtonShape.entries.forEach { shape ->
                    StateCell(pressed = true) {
                        RaftIconButton(
                            onClick = {},
                            tooltip = "Play",
                            variant = variant,
                            size = RaftIconButtonSize.Lg,
                            shape = shape,
                        ) { Glyph(RaftGlyph.Plus, 22.dp) }
                    }
                }
            }
        }
    }
}

/**
 * The top-bar Back: rest, pressed, focused, disabled; a head's Close ([RaftCloseButton]); a light
 * arrow on a dark overlay (image preview); and in a header row at its 3dp edge inset.
 */
@VCase("ds.back-button.gallery")
@Composable
fun BackButtonGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("Back (44, 22 arrow): rest, pressed, focused, disabled; Close; compact Close (icon-sm)")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("Rest", "Pressed", "Focused", "Disabled").forEach { state ->
                StateCell(pressed = state == "Pressed", focused = state == "Focused") {
                    RaftBackButton(onClick = {}, label = "Back", enabled = state != "Disabled")
                }
            }
            build.raft.designsystem.components.RaftCloseButton(onClick = {}, label = "Close")
            build.raft.designsystem.components.RaftCloseButton(onClick = {}, label = "Close", size = build.raft.designsystem.components.RaftCloseButtonSize.Sm)
        }
        Caption("On a dark overlay")
        Row(Modifier.background(Color(0xFF111111)).padding(4.dp)) {
            RaftBackButton(onClick = {}, label = "Back", color = Color.White)
        }
        Caption("In a top bar")
        Row(
            Modifier.width(320.dp).height(56.dp).background(RaftTheme.colors.layerFrame).padding(start = RaftBackButtonDefaults.EdgeInset),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftBackButton(onClick = {}, label = "Back")
            RaftText("Search", style = RaftTheme.typography.headline)
        }
    }
}

/**
 * The long-press / hover tooltip of an icon button, open: above a ghost button with
 * room above it, below one at the top of the window. The button under it is pressed.
 */
@VCase("ds.icon-button-tooltip.gallery", settleFrames = 2, frameIntervalMs = 0)
@Composable
fun IconButtonTooltipGallery() {
    CompositionLocalProvider(LocalRaftTooltipPreview provides true) {
        Box(Modifier.width(360.dp).height(150.dp)) {
            StateCell(pressed = true) {
                RaftIconButton(onClick = {}, tooltip = "Add Reaction", variant = RaftButtonVariant.Ghost, modifier = Modifier.align(Alignment.TopStart).padding(start = 48.dp)) {
                    Glyph(RaftGlyph.Plus, 18.dp)
                }
            }
            RaftIconButton(
                onClick = {},
                tooltip = "Copy Connect Command",
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Lg,
                modifier = Modifier.align(Alignment.BottomCenter),
            ) { Glyph(RaftGlyph.Copy, 22.dp) }
        }
    }
}

@VCase("ds.card.gallery")
@Composable
fun CardGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.width(340.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Caption("Default: header, content, footer")
            RaftCard(
                title = "Release readiness",
                description = "Three checks left before Friday.",
                trailing = { RaftBadge("In Review", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Information) },
                footer = { RaftCardFooterText("Updated by Wug 2 hours ago") },
            ) {
                RaftText("Changelog drafted and the build is green on every platform.")
            }
            Caption("Default: header only, leading icon")
            RaftCard(
                title = "Notifications",
                description = "Mentions and direct messages.",
                leading = { Glyph(RaftGlyph.AtSign) },
            )
            Caption("Inset: header and sections")
            RaftCard(
                variant = RaftCardVariant.Inset,
                title = "Auto-archive",
                description = "Archive channels with no messages for 30 days.",
                trailing = { RaftSwitch(checked = true, onCheckedChange = {}) },
            ) {
                RaftCardSection { RaftText("Keep pinned channels") }
                RaftCardSection { RaftText("Notify the owner first") }
            }
            Caption("Link card: pressed; inactive")
            StateCell(pressed = true) {
                RaftCard(onClick = {}) { RaftText("studio-mac · 3 agents") }
            }
            RaftCard(inactive = true, onClick = {}) { RaftText("travel-laptop · Offline") }
        }
        Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Caption("Option: unchecked, checked, pressed, focused")
            RaftCard(
                variant = RaftCardVariant.Option,
                title = "This computer",
                description = "The agent runs here while the app is open.",
                leading = { RaftRadio(selected = false, onClick = null) },
                onClick = {},
            )
            RaftCard(
                variant = RaftCardVariant.Option,
                title = "A cloud computer",
                description = "Always on. Uses your plan's hours.",
                leading = { RaftRadio(selected = true, onClick = null) },
                onClick = {},
                selected = true,
            )
            StateCell(pressed = true) {
                RaftCard(
                    variant = RaftCardVariant.Option,
                    title = "Pressed",
                    description = "The pressed overlay over the card.",
                    leading = { RaftRadio(selected = false, onClick = null) },
                    onClick = {},
                )
            }
            StateCell(focused = true) {
                RaftCard(
                    variant = RaftCardVariant.Option,
                    title = "Focused",
                    description = "The focus ring outside the card.",
                    leading = { RaftRadio(selected = false, onClick = null) },
                    onClick = {},
                )
            }
        }
    }
}

@VCase("ds.badge-tags.gallery")
@Composable
fun BadgeTagsGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Caption("Unread", Modifier.width(96.dp))
            RaftUnreadCount(3)
            RaftUnreadCount(12)
            RaftUnreadCount(140)
            Caption("Mention")
            RaftMentionMarker()
            Caption("Muted")
            RaftMutedCount(8)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Caption("Agent", Modifier.width(96.dp))
            RaftText("Wug", style = RaftTheme.typography.body.copy(fontWeight = FontWeight.SemiBold))
            RaftAgentTag()
            RaftRuntimeChip("Claude Code")
            RaftRuntimeChip("Built-in Pi", showCpuIcon = true)
            RaftRuntimeChip("Codex", trailing = { RaftStatusDot(variant = RaftStatusVariant.Success, size = RaftStatusSize.Sm) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Caption("State chips", Modifier.width(96.dp))
            RaftPresence.entries.forEach { RaftAgentStateChip(it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Caption("Roles", Modifier.width(96.dp))
            RaftBadge("Owner", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Primary)
            RaftBadge("Admin", appearance = RaftBadgeAppearance.Soft)
            RaftBadge("Online", variant = RaftBadgeVariant.Success)
            RaftBadge("API_KEY", appearance = RaftBadgeAppearance.Outline)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            // Narrower than its label: ends in an ellipsis, never a half glyph.
            Caption("Truncated", Modifier.width(96.dp))
            RaftBadge(
                "Thinking about the release notes",
                modifier = Modifier.width(120.dp),
                appearance = RaftBadgeAppearance.Soft,
                variant = RaftBadgeVariant.Primary,
            )
            RaftBadge("OPENAI_API_KEY=••••••••", modifier = Modifier.width(110.dp), appearance = RaftBadgeAppearance.Outline)
        }
    }
}

@VCase("ds.avatar.gallery")
@Composable
fun AvatarGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Bottom) {
            RaftAvatarSize.entries.forEach { size ->
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    RaftAvatar(RaftAvatarType.Human, size, initials = if (size.maxInitials == 2) "AL" else "A", presence = RaftPresence.Online)
                    RaftAvatar(RaftAvatarType.Agent, size, presence = RaftPresence.Busy)
                    RaftAvatar(RaftAvatarType.Human, size)
                    Caption(size.name)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Caption("Presence")
            RaftPresence.entries.forEach { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md, presence = it) }
            Caption("Stack")
            RaftAvatarGroup {
                RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Sm, initials = "A")
                RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Sm)
                RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Sm, initials = "B")
                RaftAvatarGroupCount("+3", RaftAvatarSize.Sm)
            }
            Caption("Hard shadow")
            RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Lg, hardShadow = true)
        }
    }
}

/**
 * raft-ui 0.120.10 `AvatarOrigin` (another server's mark, top-left) at every size, without and with
 * a logo, over the presence light; then `AvatarBadge` `position="top-right"`, the unread dot.
 */
@VCase("ds.avatar-origin.gallery")
@Composable
fun AvatarOriginGallery() {
    val logo: @Composable (@Composable () -> Unit) -> Unit = { Box(Modifier.fillMaxSize().background(RaftUiPalette.selected)) }
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.Bottom) {
        RaftAvatarSize.entries.forEach { size ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RaftAvatarOriginBox(size, initial = "P") { RaftAvatar(RaftAvatarType.Human, size, initials = "A") }
                RaftAvatarOriginBox(size, initial = "P", logo = logo) {
                    RaftAvatar(RaftAvatarType.Agent, size, presence = RaftPresence.Online)
                }
                RaftAvatarBadgeBox(
                    size = size,
                    badge = { RaftAvatarAttentionLight(size, cutout = RaftTheme.surfaceColor) },
                    position = RaftAvatarBadgePosition.TopRight,
                ) { RaftAvatar(RaftAvatarType.Server, size, initials = "S") }
                Caption(size.name)
            }
        }
    }
}

/** raft-ui `group/avatar-trigger`: at rest, then pressed; the edge and the light keep their color. */
@VCase("ds.avatar-trigger.gallery")
@Composable
fun AvatarTriggerGallery() {
    val source = remember { MutableInteractionSource() }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(false, true).forEach { pressed ->
            CompositionLocalProvider(LocalRaftPressedPreview provides pressed) {
                RaftAvatarTrigger(source) {
                    RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Lg, initials = "AL", presence = RaftPresence.Online)
                    RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md, presence = RaftPresence.Busy)
                    RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Md)
                }
            }
        }
        Caption("Default, pressed")
    }
}

/**
 * raft-ui empty identity (`rf-avatar--empty`, web members strip "Add Member" tile): at md
 * next to a real md face and a `+N` count, then pressed, disabled, and at sm / lg.
 */
@VCase("ds.avatar-empty.gallery")
@Composable
fun AvatarEmptyGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Md, initials = "A")
        RaftAvatarGroupCount("+12", RaftAvatarSize.Md)
        RaftAvatarEmpty(RaftAvatarSize.Md, contentDescription = "Add Member", onClick = {})
        CompositionLocalProvider(LocalRaftPressedPreview provides true) {
            RaftAvatarEmpty(RaftAvatarSize.Md, contentDescription = "Add Member", onClick = {})
        }
        RaftAvatarEmpty(RaftAvatarSize.Md, contentDescription = "Add Member", enabled = false, onClick = {})
        RaftAvatarEmpty(RaftAvatarSize.Sm, contentDescription = "Add Member")
        RaftAvatarEmpty(RaftAvatarSize.Lg, contentDescription = "Add Member")
        Caption("Default, pressed, disabled, sm, lg")
    }
}

/**
 * raft-ui `MessageItemDelegatedAvatar` (RFC 077): an assistant's 2xs face in the corner
 * of its owner's md avatar, next to an agent's presence light for the corner and
 * overhang; a deleted assistant (grayed, faded, over the surface); on a highlighted row,
 * where the ring and backing take the row's surface.
 */
@VCase("ds.message-delegated-avatar.gallery")
@Composable
fun MessageDelegatedAvatarGallery() {
    val pixelFace: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(RaftUiPalette.selected)) }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md, presence = RaftPresence.Online)
            DelegatedOwner { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xxs, image = pixelFace) }
            DelegatedOwner { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xxs) }
            DelegatedOwner(deleted = true) { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xxs) }
            Caption("Presence, face, placeholder, deleted")
        }
        val rowFill = RaftTheme.colors.fillMedium.compositeOver(RaftTheme.colors.layerCanvas)
        Row(
            Modifier.background(rowFill).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DelegatedOwner(surface = rowFill) { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xxs, image = pixelFace) }
            DelegatedOwner(surface = rowFill, deleted = true) { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xxs) }
            Caption("On a highlighted row")
        }
    }
}

/**
 * raft-ui InboxItemLeading + InboxItemLeadingBadge: a channel thread (tile + badge), a DM
 * thread with a person and with an agent (avatar + badge, no presence light), and for
 * contrast a plain agent DM (presence light) and a plain channel (no badge); then the
 * same badge on a selected (`info-soft`) row, whose ring stays the canvas.
 */
@VCase("ds.inbox-item-leading.gallery")
@Composable
fun InboxItemLeadingGallery() {
    val threadBadge: @Composable () -> Unit = {
        RaftInboxItemLeadingBadge {
            RaftConversationKindIcon(RaftConversationKindGlyph.Thread, size = RaftInboxItemLeadingDefaults.BadgeIcon)
        }
    }
    val channelTile: @Composable () -> Unit = {
        RaftIconTile(size = RaftIconTileSize.Md) { RaftGlyphIcon(RaftGlyph.Hash, size = RaftIconTileSize.Md.icon) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftInboxItemLeading(badge = threadBadge) { channelTile() }
            RaftInboxItemLeading(badge = threadBadge) { RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Md, initials = "SK") }
            RaftInboxItemLeading(badge = threadBadge) { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md) }
            Caption("Threads")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftInboxItemLeading { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md, presence = RaftPresence.Online) }
            RaftInboxItemLeading { channelTile() }
            Caption("DM, channel")
        }
        Row(
            Modifier.background(RaftTheme.colors.infoSoft.compositeOver(RaftTheme.colors.layerCanvas)).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftInboxItemLeading(badge = threadBadge) { channelTile() }
            RaftInboxItemLeading(badge = threadBadge) { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md) }
            Caption("Selected row")
        }
    }
}

/**
 * Web `OttieRailAvatar`: the round sticker face at the phone Home row's 24dp and the rail's
 * 28dp, over the canvas and over a yellow (selected) sticker; the ink edge over the image,
 * the die-cut ring outside it in dark.
 */
@VCase("ds.sticker-disc.gallery")
@Composable
fun StickerDiscGallery() {
    val face: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
        Box(Modifier.fillMaxSize().background(RaftUiPalette.presenceExternal))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        RaftStickerDisc(size = 24.dp, image = face)
        RaftStickerDisc(size = 28.dp, image = face)
        Box(Modifier.background(RaftUiPalette.selected).padding(8.dp)) { RaftStickerDisc(size = 24.dp, image = face) }
        Caption("24, 28, on a sticker")
    }
}

@Composable
private fun DelegatedOwner(
    deleted: Boolean = false,
    surface: Color = RaftTheme.surfaceColor,
    face: @Composable () -> Unit,
) {
    RaftAvatarBadgeBox(
        size = RaftAvatarSize.Md,
        badge = { RaftMessageDelegatedAvatar(deleted = deleted, surfaceColor = surface) { face() } },
    ) {
        RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Md, initials = "AL")
    }
}

@VCase("ds.status-dot.gallery")
@Composable
fun StatusDotGallery() {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RaftStatusSize.entries.forEach { size ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Caption(size.name, Modifier.width(28.dp))
                RaftStatusVariant.entries.forEach { RaftStatusDot(variant = it, size = size) }
                Box(Modifier.width(12.dp))
                RaftPresence.entries.forEach { RaftStatusDot(presence = it, size = size) }
            }
        }
        RaftPresence.entries.forEach { presence ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                RaftStatusDot(presence = presence)
                RaftText(presence.word, style = RaftTheme.typography.footnote)
            }
        }
    }
}

/**
 * raft-ui TaskStatusBadge: the five statuses at `default` (22dp) and `sm` (20dp), then the
 * status editor's trigger (chevron) at rest for every status (each in its own `-soft`
 * wash), then one trigger forced pressed (the only darker chip) and a read-only (disabled)
 * trigger.
 */
@VCase("ds.task-status-badge.gallery")
@Composable
fun TaskStatusBadgeGallery() {
    val labels =
        mapOf(
            RaftTaskStatus.Todo to "Todo",
            RaftTaskStatus.InProgress to "In Progress",
            RaftTaskStatus.InReview to "In Review",
            RaftTaskStatus.Done to "Done",
            RaftTaskStatus.Closed to "Closed",
        )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RaftTaskStatusBadgeSize.entries.forEach { size ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Caption(size.name, Modifier.width(40.dp))
                labels.forEach { (status, label) -> RaftTaskStatusBadge(status = status, text = label, size = size) }
            }
        }
        // Editable at rest: every status keeps its own -soft wash (no overlay).
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Caption("Edit", Modifier.width(40.dp))
            labels.forEach { (status, label) -> RaftTaskStatusBadge(status = status, text = label, onClick = {}) }
        }
        // Only while pressed does fill-pressed darken the wash; read-only (enabled = false) keeps the rest look.
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Caption("Press", Modifier.width(40.dp))
            StateCell(pressed = true) {
                RaftTaskStatusBadge(status = RaftTaskStatus.InReview, text = "In Review", onClick = {})
            }
            Caption("Off")
            RaftTaskStatusBadge(status = RaftTaskStatus.Done, text = "Done", onClick = {}, enabled = false)
        }
        // Beside the status, the assignee picker at the chip size: same 22dp box and radius.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Caption("Pair", Modifier.width(40.dp))
            RaftTaskStatusBadge(status = RaftTaskStatus.InProgress, text = "In Progress", onClick = {})
            RaftPickerTriggerButton("@Wug", {}, hasValue = true, size = RaftPickerTriggerSize.Chip)
            RaftPickerTriggerButton("Unassigned", {}, size = RaftPickerTriggerSize.Chip)
            RaftPickerTriggerButton("@Wug", {}, hasValue = true, enabled = false, showIndicator = false, size = RaftPickerTriggerSize.Chip)
        }
    }
}

@VCase("ds.message-reference-read-mark.gallery")
@Composable
fun MessageReferenceReadMarkGallery() {
    // raft-design #794: a bare 10dp check, stroke 2.5, lime-700 in light, the online lime in dark.
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        RaftMessageReferenceReadMark()
        RaftText("@alpha", style = RaftTheme.typography.body)
    }
}

@VCase("ds.skeleton.gallery")
@Composable
fun SkeletonGallery() {
    Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            RaftSkeleton(Modifier.width(120.dp), variant = RaftSkeletonVariant.Line, animated = false)
            RaftSkeleton(Modifier.size(64.dp, 40.dp), variant = RaftSkeletonVariant.Block, animated = false)
            RaftSkeleton(Modifier.size(35.dp), variant = RaftSkeletonVariant.Circle, animated = false)
        }
        RaftListRowGroup {
            repeat(3) { index ->
                RaftListRowSkeleton(divider = index > 0)
            }
        }
    }
}

/**
 * Steps in a column: in progress (number, then a spinner in the marker), failed, stopped
 * (wait), all finished, and a step with a description.
 */
@VCase("ds.steps.gallery")
@Composable
fun StepsGallery() {
    StillSpinner {
        val titles = listOf("Stop agent", "Pack workspace", "Transfer files", "Start on new computer", "Migration complete")
        val plain = titles.map { RaftStep(it) }
        val spinner: @Composable () -> Unit = { RaftSpinner(size = RaftSpinnerSize.Xs) }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Caption("Process, step 2")
                RaftSteps(plain, current = 2)
                Caption("Process with a spinner")
                RaftSteps(
                    titles.mapIndexed { i, t -> RaftStep(t, icon = if (i == 2) spinner else null) },
                    current = 3,
                )
                Caption("Description")
                RaftSteps(
                    listOf(RaftStep("Your team"), RaftStep("Computer", description = "Install Raft Computer, then sign in."), RaftStep("First agent")),
                    current = 2,
                )
                Caption("After the title: a count, then under a title that wraps")
                RaftSteps(
                    listOf(
                        RaftStep("Pack workspace", titleTrailing = { RaftListRowMeta("42%") }),
                        RaftStep("Transfer files to the new computer", titleTrailing = { RaftListRowMeta("1.2 GB of 3.4 GB") }),
                        RaftStep("Migration complete"),
                    ),
                    current = 2,
                )
            }
            Column(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Caption("Error, step 2")
                RaftSteps(plain, current = 2, status = RaftStepStatus.Error)
                Caption("Wait, step 1")
                RaftSteps(plain, current = 1, status = RaftStepStatus.Wait)
                Caption("Finish")
                RaftSteps(plain, current = 5, status = RaftStepStatus.Finish)
            }
        }
    }
}

/** Ottie, one still pose per step status, at the 40dp minimum and at 64dp, on the canvas and on a card. */
@VCase("ds.otter-indicator.gallery")
@Composable
fun OtterIndicatorGallery() {
    val colors = RaftTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(colors.layerCanvas, colors.layerCard).forEach { surface ->
            Row(
                Modifier.background(surface).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RaftStepStatus.entries.forEach { status ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        RaftOtterIndicator(status)
                        RaftOtterIndicator(status, size = 64.dp)
                        Caption(status.name)
                    }
                }
            }
        }
    }
}

/** Determinate sizes, header, warning, complete (success fill) and a frozen indeterminate bar. */
@VCase("ds.progress-bar.gallery")
@Composable
fun ProgressBarGallery() {
    Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        RaftProgressBar(value = 0f, size = RaftProgressBarSize.Sm, contentDescription = "Empty")
        RaftProgressBar(value = 0.42f, label = "Downloading design-crop.png", valueText = "42%")
        RaftProgressBar(value = 0.08f, size = RaftProgressBarSize.Lg, contentDescription = "Started")
        RaftProgressBar(
            value = 0.93f,
            variant = RaftProgressBarVariant.Warning,
            label = "Agent hours this month",
            valueText = "93 / 100",
        )
        RaftProgressBar(value = 1f, label = "Downloaded", valueText = "100%")
        RaftProgressBar(value = null, label = "Waiting for the server", animated = false)
    }
}

/**
 * The page load line on the top edge of a page (canvas, then card): no progress yet (the
 * still 8% line), part way, and the most it shows while the load still runs (95%, for a
 * page that reports 100%). Square ends, no track, from the start edge. Shown with no
 * appear delay and no motion; the run to the end and the fade are covered by
 * `RaftPageLoadingBarUiTest`.
 */
@VCase("ds.page-loading-bar.gallery")
@Composable
fun PageLoadingBarGallery() {
    val colors = RaftTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf<Float?>(null, 0.42f, 1f).forEach { progress ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                listOf(colors.layerCanvas, colors.layerCard).forEach { surface ->
                    Box(Modifier.size(width = 240.dp, height = 32.dp).background(surface)) {
                        RaftPageLoadingBar(
                            state = RaftPageLoadState.Loading(progress),
                            contentDescription = "Loading",
                            reducedMotion = true,
                            appearDelayMillis = 0,
                        )
                    }
                }
            }
        }
    }
}

/** The slider: at its start, part way with a header, at its end, keyboard focus, disabled. */
@VCase("ds.slider.gallery")
@Composable
fun SliderGallery() {
    Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftSlider(value = 320, onValueChange = {}, valueRange = 320..1080, contentDescription = "Start")
        RaftSlider(value = 560, onValueChange = {}, valueRange = 320..1080, label = "Image width", valueText = "560 dp")
        RaftSlider(value = 1080, onValueChange = {}, valueRange = 320..1080, label = "Image width", valueText = "1080 dp")
        CompositionLocalProvider(LocalRaftFocusedPreview provides true) {
            RaftSlider(value = 700, onValueChange = {}, valueRange = 320..1080, contentDescription = "Focused")
        }
        RaftSlider(value = 600, onValueChange = {}, valueRange = 320..1080, enabled = false, label = "Off", valueText = "600 dp")
    }
}

/** raft-ui 0.50: none and part used, high (80% used already warns), used up (a full warning bar), sm stacked, no value. */
@VCase("ds.meter.gallery")
@Composable
fun MeterGallery() {
    Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        RaftMeter(used = 0f, label = "Weekly limit", valueText = "0% used · resets in 6 days")
        RaftMeter(used = 62f, label = "5-hour limit", valueText = "62% used · resets in 3h")
        RaftMeter(used = 80f, label = "Opus weekly", valueText = "80% used · resets tomorrow")
        RaftMeter(used = 100f, label = "5-hour limit", valueText = "Used up · resets in 2h")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // A small share stays a pill, not a sliver (#proj-mobile:#706).
            RaftMeter(used = 2f, size = RaftMeterSize.Sm, label = "Antigravity", valueText = "2% used")
            RaftMeter(used = 12f, size = RaftMeterSize.Sm, label = "5-hour limit", valueText = "12% used · resets in 4h")
            RaftMeter(used = 91f, size = RaftMeterSize.Sm, label = "Weekly limit", valueText = "91% used · resets in 2 days")
        }
        RaftMeter(used = 45f, valueText = "45% used", showValue = false)
    }
}

@Composable
private fun RaftListRowSkeleton(divider: Boolean) {
    if (divider) Box(Modifier.fillMaxWidth().padding(start = 63.dp).height(1.dp).background(RaftTheme.colors.lineHairline))
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        RaftSkeleton(Modifier.size(35.dp), variant = RaftSkeletonVariant.Circle, animated = false)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RaftSkeleton(Modifier.width(140.dp), variant = RaftSkeletonVariant.Line, animated = false)
            RaftSkeleton(Modifier.width(200.dp), variant = RaftSkeletonVariant.Line, animated = false)
        }
    }
}

/** Web `ReadOnlyComposer`: a removed App Bot's DM under its warning notice. */
@VCase("ds.read-only-composer.gallery")
@Composable
fun ReadOnlyComposerGallery() {
    Column(Modifier.width(380.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftBanner(
            description = "@stamp was removed from this server. An admin can add it back in Settings › Applications.",
            status = RaftBannerStatus.Warning,
        )
        RaftReadOnlyComposer("Chat is unavailable")
    }
}

@VCase("ds.banner.gallery")
@Composable
fun BannerGallery() {
    Column(Modifier.width(380.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RaftBanner(
            title = "This channel is shared with Acme",
            description = "People and agents from Acme will see what you post here.",
            status = RaftBannerStatus.Info,
            action = { RaftButton("See Who", onClick = {}) },
        )
        RaftBanner(
            title = "The agent stopped",
            description = "Wug lost its connection to the computer. Restarting keeps its memory and its open tasks; resetting clears the session, the scratch files and every setting changed since the agent was created.",
            status = RaftBannerStatus.Warning,
        )
        RaftBanner(description = "Deleting Wug removes its messages from every channel.", status = RaftBannerStatus.Destructive)
        RaftBanner(description = "Your changes are saved.", status = RaftBannerStatus.Success, onDismiss = {})
        RaftBanner(description = "Reports include the last 200 lines of the log.", status = RaftBannerStatus.Info, size = RaftBannerSize.Sm)
        RaftBanner(description = "You have used 80% of this month's hours.", status = RaftBannerStatus.Default)
        Caption("Pending: a spinner leads, md and sm")
        RaftBanner(
            title = "Reconnecting after the upgrade",
            description = "Wug's computer is restarting on version 0.42.0. This takes about a minute.",
            status = RaftBannerStatus.Info,
            pending = true,
        )
        RaftBanner(description = "Waiting for the computer to connect.", status = RaftBannerStatus.Info, size = RaftBannerSize.Sm, pending = true)
        Caption("Sm: warning with a title, success, with a ×")
        RaftBanner(
            title = "Wug stops while it restarts",
            description = "Its open tasks stay where they are.",
            status = RaftBannerStatus.Warning,
            size = RaftBannerSize.Sm,
        )
        RaftBanner(description = "Moved to the new computer.", status = RaftBannerStatus.Success, size = RaftBannerSize.Sm)
        RaftBanner(description = "Wug's computer reconnected.", status = RaftBannerStatus.Info, size = RaftBannerSize.Sm, onDismiss = {})
        Caption("Panel notice")
        RaftPanelNotice(
            "Wug couldn't start: the runtime is missing.",
            actions = { RaftButton("View Logs", onClick = {}, variant = RaftButtonVariant.Ghost) },
        )
        Caption("Panel notice: info, destructive, success, default")
        RaftPanelNotice("Refreshing activity…", status = RaftBannerStatus.Info)
        RaftPanelNotice("Wug's memory was deleted and can't be restored.", status = RaftBannerStatus.Destructive)
        RaftPanelNotice("Saved.", status = RaftBannerStatus.Success)
        RaftPanelNotice("This panel shows the last 24 hours.", status = RaftBannerStatus.Default)
        Caption("Panel notice, pending: a spinner leads (info)")
        RaftPanelNotice("Activity may be out of date. It'll update on its own when Raft catches up.", status = RaftBannerStatus.Info, pending = true)
        Caption("Panel notice, stacked actions")
        RaftPanelNotice(
            "Wug couldn't start: the runtime exited with code 1 after loading the workspace. Check the computer's log for the missing dependency and restart the agent.",
            stackActions = true,
            actions = {
                RaftButton("Copy Info", onClick = {}, variant = RaftButtonVariant.Ghost)
                RaftButton("View Logs", onClick = {}, variant = RaftButtonVariant.Ghost)
            },
        )
    }
}

/**
 * RaftPanelNotice's actions by width (#proj-mobile:#575, web #574): in a phone-width notice
 * (380) they take their own line under the text, from where the text starts, and the text is
 * never clamped, however many lines it takes; from 480 (520 here) they stay on the right of
 * the first line. The actions are the agent error notice's: a ghost copy icon button and a
 * footnote View logs link; Copy alone (icon only) stays on the first line at every width.
 */
@VCase("ds.panel-notice.actions-by-width")
@Composable
fun PanelNoticeActionsByWidth() {
    val actions: @Composable RowScope.() -> Unit = {
        RaftIconButton(onClick = {}, tooltip = "Copy info", variant = RaftButtonVariant.Ghost, size = RaftIconButtonSize.Md) {
            RaftGlyphIcon(RaftGlyph.Copy, size = 16.dp)
        }
        RaftTextLink(text = "View logs", onClick = {}, style = RaftTheme.typography.footnote, maxLines = 1)
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Caption("380: actions under the text")
        RaftPanelNotice("Claude Code turn failed: You've hit your weekly limit · resets 7am (UTC)", Modifier.width(380.dp), actions = actions)
        Caption("380: a long error, in full")
        RaftPanelNotice(
            "Claude Code turn failed: the runtime exited with code 1 after loading the workspace. npm ERR! code ERESOLVE: " +
                "unable to resolve dependency tree while installing @anthropic-ai/claude-code. Check the computer's log for " +
                "the missing dependency, then restart the agent and try the turn again.",
            Modifier.width(380.dp),
            actions = actions,
        )
        Caption("380: Copy alone stays on the first line")
        RaftPanelNotice(
            "Claude Code turn failed: You've hit your weekly limit · resets 7am (UTC)",
            Modifier.width(380.dp),
            iconOnlyActions = true,
            actions = {
                RaftIconButton(onClick = {}, tooltip = "Copy info", variant = RaftButtonVariant.Ghost, size = RaftIconButtonSize.Md) {
                    RaftGlyphIcon(RaftGlyph.Copy, size = 16.dp)
                }
            },
        )
        Caption("380: a text button first starts by its label (raft-ui 0.116.0 --label-inset)")
        RaftPanelNotice(
            "Couldn't check the conversion's status.",
            Modifier.width(380.dp),
            actions = { RaftButton("Check status", onClick = {}, variant = RaftButtonVariant.Ghost) },
        )
        Caption("520: actions on the right of the first line")
        RaftPanelNotice("Claude Code turn failed: You've hit your weekly limit · resets 7am (UTC)", Modifier.width(520.dp), actions = actions)
        RaftPanelNotice(
            "Claude Code turn failed: the runtime exited with code 1 after loading the workspace. Check the computer's log " +
                "for the missing dependency, then restart the agent.",
            Modifier.width(520.dp),
            actions = actions,
        )
    }
}

/**
 * `components.ui.avatar-list-row.states`, with the web case's content: 342 wide, 16
 * padding, the two rows in one ListRowGroup (a 310dp card), human placeholder avatars,
 * the second row selected with the divider from the text column.
 */
@VCase("ds.avatar-list-row-states.gallery")
@Composable
fun AvatarListRowStatesGallery() {
    Box(Modifier.width(342.dp).background(RaftTheme.colors.layerCanvas).padding(16.dp)) {
        RaftListRowGroup(Modifier.fillMaxWidth()) {
            RaftListRow(
                title = "Cindy",
                subtitle = "Claude Code",
                onClick = {},
                leading = { RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Md) },
                trailing = { RaftBadge("Online", variant = RaftBadgeVariant.Success) },
            )
            RaftListRow(
                title = "Product UX Designer",
                subtitle = "product@slock.ai",
                onClick = {},
                divider = true,
                selected = true,
                leading = { RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Md) },
                trailing = { RaftButton("Open", onClick = {}) },
            )
        }
    }
}

// An agent row with a presence light cut out of the card and of the selected wash.
@VCase("ds.avatar-list-row-presence.gallery")
@Composable
fun AvatarListRowPresenceGallery() {
    Box(Modifier.width(342.dp).background(RaftTheme.colors.layerCanvas).padding(16.dp)) {
        RaftListRowGroup(Modifier.fillMaxWidth()) {
            RaftListRow(
                title = "Wug",
                subtitle = "@wug · claude-code",
                onClick = {},
                leading = { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md, presence = RaftPresence.Online) },
                trailing = { RaftBadge("Online", variant = RaftBadgeVariant.Success) },
            )
            RaftListRow(
                title = "Bugen",
                subtitle = "@bugen · codex",
                onClick = {},
                divider = true,
                selected = true,
                leading = { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md, presence = RaftPresence.Offline) },
                trailing = { RaftButton("Open", onClick = {}) },
            )
        }
    }
}

/**
 * The web members page roster (ChannelMembers presentation="page"): a group heading with
 * the count after a separator ("Humans · 2") and [RaftListRowText.Member] rows (15/20 title,
 * sans 12/16 sub-line), a role tag and a ghost remove button.
 */
@VCase("ds.member-list-row.gallery")
@Composable
fun MemberListRowGallery() {
    Column(Modifier.width(342.dp)) {
        RaftSidebarSectionHeader("Humans", expanded = true, onExpandedChange = {}, count = 2, countSeparator = " · ")
        RaftListRow(
            title = "Artea",
            subtitle = "Product Designer",
            onClick = {},
            text = RaftListRowText.Member,
            leading = { RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Md) },
            trailing = { RaftBadge("Channel Admin", appearance = RaftBadgeAppearance.Outline) },
        )
        RaftListRow(
            title = "Wug",
            subtitle = "Online",
            onClick = {},
            divider = true,
            text = RaftListRowText.Member,
            leading = { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Md, presence = RaftPresence.Online) },
        )
    }
}

@VCase("ds.list-row.gallery")
@Composable
fun ListRowGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Caption("Default: tones, selected, pressed, focused, disabled")
            RaftListRowGroup {
                ChannelRow("general", RaftRowTone.Default, "Wug: Release notes are drafted.", badge = null)
                ChannelRow("design", RaftRowTone.Unread, "Ada: The new tabs are in.", badge = { RaftUnreadCount(4) }, divider = true)
                ChannelRow("ops", RaftRowTone.Unread, "Bugen: @you can you check the deploy?", badge = { RaftMentionMarker() }, divider = true)
                ChannelRow("random", RaftRowTone.Muted, "Lin: Lunch?", meta = "12", divider = true)
                ChannelRow("acme-shared", RaftRowTone.Away, "You haven't joined yet.", divider = true)
                ChannelRow("release", RaftRowTone.Unread, "Selected: no count shown.", badge = { RaftUnreadCount(2) }, divider = true, selected = true)
                StateCell(pressed = true) { ChannelRow("pressed", RaftRowTone.Default, "The pressed overlay.", divider = true) }
                StateCell(focused = true) { ChannelRow("focused", RaftRowTone.Default, "The inset focus outline.", divider = true) }
                ChannelRow("archived", RaftRowTone.Unread, "Disabled: no tone, no count.", badge = { RaftUnreadCount(9) }, divider = true, enabled = false)
            }
        }
        Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Caption("Plain: settings")
            RaftListRowGroup {
                RaftListRow("Appearance", variant = RaftListRowVariant.Plain, onClick = {}, trailing = { RaftListRowValue("System"); RaftListRowChevron() })
                RaftListRow(
                    "Notifications",
                    variant = RaftListRowVariant.Plain,
                    divider = true,
                    description = "Mentions and direct messages, on every device you are signed in on.",
                    wrapDescription = true,
                    trailing = { RaftSwitch(checked = true, onCheckedChange = {}) },
                )
                RaftListRow("Language", variant = RaftListRowVariant.Plain, divider = true, onClick = {}, enabled = false, trailing = { RaftListRowValue("English"); RaftListRowChevron() })
            }
            Caption("Entry: shortcuts")
            RaftListRowGroup {
                RaftListRow("Search", variant = RaftListRowVariant.Entry, onClick = {}, leading = { Glyph(RaftGlyph.Info, 20.dp) })
                RaftListRow("Activity", variant = RaftListRowVariant.Entry, onClick = {}, leading = { Glyph(RaftGlyph.AtSign, 20.dp) }, trailing = { RaftUnreadCount(3) })
            }
            Caption("Narrow, 240dp: the title gives way, then a long meta truncates")
            RaftListRowGroup(Modifier.width(240.dp)) {
                ChannelRow("release-announcements", RaftRowTone.Default, "Wug: Release notes are drafted.")
                ChannelRow("invites", RaftRowTone.Default, "Sent to", meta = "ada.lovelace@analytical-engine.example", divider = true)
            }
            Caption("Narrow, 240dp: a setting title wraps to two lines")
            RaftListRowGroup(Modifier.width(240.dp)) {
                RaftListRow(
                    "Receive notifications on this device",
                    variant = RaftListRowVariant.Plain,
                    description = "Your other devices still get them.",
                    wrapDescription = true,
                    titleMaxLines = 2,
                    trailing = { RaftSwitch(checked = true, onCheckedChange = {}) },
                )
            }
        }
    }
}

/**
 * raft-ui 0.84.0 ListRow `attached`: rows that belong to the setting above them draw no hairline
 * and, plain, no top padding (a display-only one under a switch, quiet hours' times); an
 * interactive one keeps the 44dp control height. The row after draws its hairline as usual.
 */
@VCase("ds.list-row-attached.gallery")
@Composable
fun ListRowAttachedGallery() {
    Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftListRowGroup {
            RaftListRow(
                "Quiet hours",
                variant = RaftListRowVariant.Plain,
                description = "No notifications between these times.",
                wrapDescription = true,
                trailing = { RaftSwitch(checked = true, onCheckedChange = {}) },
            )
            RaftListRow("22:00 to 08:00", variant = RaftListRowVariant.Plain, divider = true, attached = true)
            RaftListRow("Acme", variant = RaftListRowVariant.Plain, divider = true, onClick = {}, trailing = { RaftListRowValue("All messages"); RaftListRowChevron() })
            RaftListRow("#ops", variant = RaftListRowVariant.Plain, divider = true, attached = true, onClick = {}, trailing = { RaftListRowValue("Mentions"); RaftListRowChevron() })
            RaftListRow("Language", variant = RaftListRowVariant.Plain, divider = true, onClick = {}, trailing = { RaftListRowValue("English"); RaftListRowChevron() })
        }
    }
}

/**
 * raft-ui 0.87.0 ListRow risk: a channel's danger zone. Archive and Leave (can be undone) in
 * `warning-strong`, Delete (cannot) in `danger-strong`, title and icon only; the description and
 * chevron stay ink-2 / ink-3. A disabled Delete greys it. The icons are 18dp, the disabled one
 * too (raft-ui 0.102.2, raft-design #1296).
 */
@VCase("ds.list-row-risk.gallery")
@Composable
fun ListRowRiskGallery() {
    Column(Modifier.width(360.dp)) {
        RaftListRowGroup {
            RaftListRow(
                "Archive channel",
                variant = RaftListRowVariant.Plain,
                risk = RaftRiskTone.Warning,
                onClick = {},
                leading = { RaftGlyphIcon(RaftGlyph.Clock, size = LocalRaftListRowIconSize.current) },
                description = "Read-only for everyone; you can unarchive it.",
                wrapDescription = true,
                trailing = { RaftListRowChevron() },
            )
            RaftListRow(
                "Leave channel",
                variant = RaftListRowVariant.Plain,
                risk = RaftRiskTone.Warning,
                divider = true,
                onClick = {},
                leading = { RaftGlyphIcon(RaftGlyph.ArrowUpRight, size = LocalRaftListRowIconSize.current) },
            )
            RaftListRow(
                "Delete channel",
                variant = RaftListRowVariant.Plain,
                risk = RaftRiskTone.Danger,
                divider = true,
                onClick = {},
                leading = { RaftGlyphIcon(RaftGlyph.OctagonAlert, size = LocalRaftListRowIconSize.current) },
                description = "Removes every message. This can't be undone.",
                wrapDescription = true,
            )
            RaftListRow(
                "Delete channel",
                variant = RaftListRowVariant.Plain,
                risk = RaftRiskTone.Danger,
                divider = true,
                enabled = false,
                onClick = {},
                leading = { RaftGlyphIcon(RaftGlyph.OctagonAlert, size = LocalRaftListRowIconSize.current) },
            )
        }
    }
}

/**
 * raft-ui 0.120.0 `ListRowGroupHeading` and 0.120.1 `ListRowAccordion`: an agent's "Runs on" card
 * closed, with the first row open (chevron up, the panel on the row's title), and a row with no
 * icon open; then [RaftListRowGroupItem]s stacked as a `LazyColumn` stacks them, which must read as
 * the [RaftListRowGroup] beside it.
 */
@VCase("ds.list-row-accordion.gallery")
@Composable
fun ListRowAccordionGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf(false, true).forEach { open ->
                Column {
                    RaftListRowGroupHeading("Runs on")
                    RaftListRowGroup {
                        RaftListRowAccordionItem(
                            "Computer",
                            expanded = open,
                            onExpandedChange = {},
                            leading = { RaftGlyphIcon(RaftGlyph.Info, size = LocalRaftListRowIconSize.current) },
                        ) {
                            RaftText("The panel starts on the title.")
                        }
                        RaftListRowAccordionItem(
                            "Runtime & model",
                            expanded = false,
                            onExpandedChange = {},
                            divider = true,
                            leading = { RaftGlyphIcon(RaftGlyph.Clock, size = LocalRaftListRowIconSize.current) },
                            trailing = { RaftListRowValue("Claude Code", color = RaftTheme.colors.warningStrong) },
                        ) {}
                        RaftListRow("Role", variant = RaftListRowVariant.Plain, divider = true, onClick = {}, trailing = { RaftListRowValue("Member"); RaftListRowChevron() })
                    }
                }
            }
            RaftListRowGroup {
                RaftListRowAccordionItem("No icon", expanded = true, onExpandedChange = {}) {
                    RaftText("The panel starts on the row's edge.")
                }
            }
        }
        Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val rows = listOf("First", "Middle", "Last")
            Caption("RaftListRowGroup")
            RaftListRowGroup {
                rows.forEachIndexed { i, title -> RaftListRow(title, variant = RaftListRowVariant.Plain, divider = i > 0, onClick = {}, selected = i != 1) }
            }
            Caption("RaftListRowGroupItem, stacked")
            Column {
                rows.forEachIndexed { i, title ->
                    RaftListRowGroupItem(index = i, count = rows.size) {
                        RaftListRow(title, variant = RaftListRowVariant.Plain, divider = i > 0, onClick = {}, selected = i != 1)
                    }
                }
            }
            Caption("RaftListRowGroupItem, one row")
            RaftListRowGroupItem(index = 0, count = 1) {
                RaftListRow("Single", variant = RaftListRowVariant.Plain, onClick = {}, selected = true)
            }
        }
    }
}

/**
 * The quiet unread pixel (web `QuietUnreadDot`, botiverse/slock #11795): a conversation marked
 * unread with nothing counted, on its own and at the end of sidebar rows: a joined channel
 * (unread name), a muted one, a selected one (`sticker-ink`), and a DM.
 */
@VCase("ds.quiet-unread-dot.gallery")
@Composable
fun QuietUnreadDotGallery() {
    Column(Modifier.width(360.dp)) {
        RaftQuietUnreadDot(contentDescription = "Marked as unread")
        RaftSidebarChannelItem(
            "proj-mobile",
            onClick = {},
            tone = RaftRowTone.Unread,
            trailing = { RaftQuietUnreadDot(contentDescription = "Marked as unread") },
        )
        RaftSidebarChannelItem(
            "proj-connectors",
            onClick = {},
            tone = RaftRowTone.Muted,
            trailing = { RaftQuietUnreadDot(contentDescription = "Marked as unread") },
        )
        RaftSidebarChannelItem(
            "general",
            onClick = {},
            selected = true,
            trailing = { RaftQuietUnreadDot(contentDescription = "Marked as unread") },
        )
        RaftSidebarItem(
            "Cindy",
            onClick = {},
            tone = RaftRowTone.Unread,
            variant = RaftSidebarItemVariant.Peer,
            leading = { RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Xxs, initials = "C") },
            trailing = { RaftQuietUnreadDot(contentDescription = "Marked as unread") },
        )
    }
}

/**
 * raft-ui Sidebar rows at the phone size (Home): the entry rows (20dp icon, 12dp gap),
 * group headers (collapsed, with attention, expanded with controls), DM rows (the peer
 * variant: aside parts 6dp apart) and channel rows in every state: mention plus
 * threads, unread plus threads, muted with unread, plain unread, selected (the yellow
 * sticker), private, away, a subtitle, pressed, a row and a header whose press-and-hold
 * menu is open (pressed; the header's attention pixel hidden), focused, a truncated
 * name, and a mark right after the name (`titleTrailing`; with a long name, and on a
 * selected row with a subtitle).
 */
@VCase("ds.sidebar.gallery")
@Composable
fun SidebarGallery() {
    Column(Modifier.width(360.dp)) {
        // Home's entry rows: a 20dp icon, 12dp to the name.
        val entry = RaftSidebarItemVariant.Entry
        RaftSidebarItem("Search", onClick = {}, variant = entry, leading = { RaftSidebarItemIcon(RaftGlyph.Search) })
        RaftSidebarItem(
            "Activity",
            onClick = {},
            variant = entry,
            leading = { RaftSidebarItemIcon(RaftGlyph.Info) },
            trailing = { RaftUnreadCount(41) },
        )
        RaftSidebarItem(
            "Saved",
            onClick = {},
            variant = entry,
            leading = { RaftSidebarItemIcon(RaftGlyph.Copy) },
            trailing = { RaftSidebarItemMeta("2") },
        )
        RaftSidebarSectionHeader(
            "Pinned",
            expanded = false,
            onExpandedChange = {},
            count = 3,
            actions = { RaftSidebarSectionAction(RaftGlyph.ArrowUpDown, "Sort Pinned", onClick = {}) },
        )
        RaftSidebarSectionHeader(
            "automation/infra",
            expanded = false,
            onExpandedChange = {},
            count = 6,
            attention = true,
            icon = { RaftStatusDot(variant = RaftStatusVariant.Information, size = RaftStatusSize.Lg) },
        )
        RaftSidebarSectionHeader(
            "Channels",
            expanded = true,
            onExpandedChange = {},
            count = 38,
            attention = true,
            actions = {
                RaftSidebarSectionAction(RaftGlyph.ArrowDownUp, "Sort Channels", onClick = {})
                // Any icon: an app icon through the slot.
                RaftSidebarSectionAction(tooltip = "Create Channel", onClick = {}) { Glyph(RaftGlyph.Plus, size = 14.dp) }
            },
        )
        RaftSidebarChannelItem("proj-raft-computer", onClick = {}, mentioned = true, unreadCount = 4, threadCount = 2)
        RaftSidebarChannelItem("proj-runtime", onClick = {}, unreadCount = 5, threadCount = 1)
        RaftSidebarChannelItem("proj-mobile", onClick = {}, threadCount = 3)
        RaftSidebarChannelItem("proj-connectors", onClick = {}, tone = RaftRowTone.Muted, unreadCount = 7)
        RaftSidebarChannelItem("wg-task-v2", onClick = {}, unreadCount = 5)
        RaftSidebarChannelItem("general", onClick = {}, selected = true, unreadCount = 120)
        RaftSidebarChannelItem("leadership", onClick = {}, isPrivate = true)
        RaftSidebarChannelItem("acme-shared", onClick = {}, tone = RaftRowTone.Away)
        // A DM: the aside's parts 6dp apart.
        RaftSidebarItem(
            "Bugen",
            onClick = {},
            variant = RaftSidebarItemVariant.Peer,
            subtitle = "planning the release candidate for next week",
            leading = { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xxs, initials = "B", presence = RaftPresence.Online) },
            trailing = {
                RaftSidebarItemMeta("Codex")
                RaftUnreadCount(4)
            },
        )
        StateCell(pressed = true) { RaftSidebarChannelItem("pressed", onClick = {}) }
        // Press and hold opened the row's menu: it keeps the press overlay.
        RaftSidebarChannelItem("menu-open", onClick = {}, onLongClick = {}, menuOpen = true)
        RaftSidebarSectionHeader(
            "Joint Channels",
            expanded = false,
            onExpandedChange = {},
            count = 1,
            attention = true,
            onLongClick = {},
            menuOpen = true,
        )
        StateCell(focused = true) { RaftSidebarChannelItem("focused", onClick = {}, unreadCount = 2) }
        StateCell(focused = true) { RaftSidebarChannelItem("focused-selected", onClick = {}, selected = true) }
        RaftSidebarChannelItem("a-channel-name-long-enough-to-run-past-the-end-of-the-row", onClick = {}, unreadCount = 9)
        // A mark right after the name (activity muted, a bridge): the name truncates, the mark stays.
        RaftSidebarChannelItem("release", onClick = {}, titleTrailing = { Glyph(RaftGlyph.Info, 14.dp) })
        RaftSidebarChannelItem(
            "a-bridged-channel-name-long-enough-to-run-past-the-end",
            onClick = {},
            unreadCount = 3,
            titleTrailing = { Glyph(RaftGlyph.Copy, 14.dp) },
        )
        RaftSidebarItem(
            "Wug",
            onClick = {},
            variant = RaftSidebarItemVariant.Peer,
            selected = true,
            subtitle = "idle",
            leading = { RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xxs, initials = "W") },
            titleTrailing = { Glyph(RaftGlyph.Info, 14.dp) },
        )
        RaftSidebarItem("This Mac", leading = { RaftSidebarItemIcon(RaftGlyph.Info) }, subtitle = "display-only row")
    }
}

@Composable
private fun ChannelRow(
    title: String,
    tone: RaftRowTone,
    description: String,
    badge: (@Composable () -> Unit)? = null,
    meta: String = "10:42",
    divider: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
) {
    RaftListRow(
        title = title,
        onClick = {},
        tone = tone,
        selected = selected,
        enabled = enabled,
        divider = divider,
        meta = meta,
        description = description,
        leading = {
            RaftIconTile(size = RaftIconTileSize.Md) { RaftText("#", style = RaftTheme.typography.headline, color = Color.Unspecified) }
        },
        badge = badge,
    )
}

@VCase("ds.description-list.gallery")
@Composable
fun DescriptionListGallery() {
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Caption("Vertical")
            RaftDescriptionList {
                Item("Status") { RaftAgentStateChip(RaftPresence.Busy) }
                Item("Assignee") {
                    RaftAvatar(RaftAvatarType.Agent, RaftAvatarSize.Xs)
                    RaftText("Wug")
                }
                Item("Created by", "Ada Lovelace")
                Item("Due date", null)
            }
            Caption("Vertical: values wrap")
            RaftDescriptionList {
                Item("Labels") {
                    listOf("design", "mobile", "release", "needs review").forEach {
                        RaftBadge(it, appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Information)
                    }
                }
                Item("Reviewer") {
                    RaftAvatar(RaftAvatarType.Human, RaftAvatarSize.Xs, initials = "A")
                    RaftText("Ada Lovelace of the Analytical Engine Society")
                }
            }
            Caption("Horizontal, 300dp, short values: beside their labels")
            RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) {
                Item("Runtime") { RaftBadge("Claude Code", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Information) }
                Item("Agent ID", "agt_7f3k29xq", mono = true)
                Item("Joined", "Oct 12, 2026")
            }
            Caption("Horizontal, 300dp, a value that fits only a line of its own: every label above, 10dp between facts")
            RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) {
                Item("Runtime") { RaftBadge("Claude Code", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Information) }
                Item("Owner", "Ada Lovelace, Analytical Engine")
                Item("Joined", "Oct 12, 2026")
            }
            Caption("Horizontal, 300dp, a paragraph: wraps beside its label")
            RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) {
                Item("Joined", "Oct 12, 2026")
                Item("About", "Keeps the release notes, the changelog and the docs site in step with every merge to main.")
            }
            Caption("Horizontal, 300dp, a chip row whose widest chip fits only a line of its own: every label above")
            RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) {
                Item("Joined", "Oct 12, 2026")
                Item("Runtimes") {
                    RaftBadge("Claude Code", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Information)
                    RaftBadge("Pi", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Information)
                    RaftBadge("Qwen Code (experimental) (not installed)", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Muted)
                }
            }
        }
        Column(Modifier.width(400.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Caption("Horizontal with no width limit (in a horizontal scroll)")
            Box(Modifier.horizontalScroll(rememberScrollState())) {
                RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) {
                    Item("Runtime") { RaftBadge("Claude Code", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Information) }
                    Item("Workspace path", "/home/wug/work/raft-mobile", mono = true)
                }
            }
            Caption("Horizontal, 400dp: two columns")
            RaftDescriptionList(direction = RaftDescriptionListDirection.Horizontal) {
                Item("Runtime") { RaftBadge("Claude Code", appearance = RaftBadgeAppearance.Soft, variant = RaftBadgeVariant.Information) }
                Item("Agent ID", "agt_7f3k29xq", mono = true)
                Item(
                    "Role",
                    termAccessory = {
                        RaftIconButton(onClick = {}, tooltip = "Explain Member Roles", variant = RaftButtonVariant.Ghost) {
                            Glyph(RaftGlyph.Info, 14.dp)
                        }
                    },
                ) { RaftText("Member") }
                Item("Email", "ada@example.com", mono = true)
            }
        }
    }
}

@VCase("ds.section-code.gallery")
@Composable
fun SectionCodeGallery() {
    Column(Modifier.width(360.dp).background(RaftTheme.colors.layerCanvas)) {
        RaftSection("Connect a computer", separator = false) {
            RaftCodeBlock(
                "npx @raft/agent connect --token rft_9c2b1f7e4a8d4c0e9b6f3a2d1c0b9a8f",
                action = {
                    RaftIconButton(onClick = {}, tooltip = "Copy Connect Command", variant = RaftButtonVariant.Ghost) {
                        Glyph(RaftGlyph.Copy)
                    }
                },
            )
            Box(Modifier.height(8.dp))
            RaftReadOnlyField("rft_9c2b…9a8f", mono = true)
            Box(Modifier.height(8.dp))
            RaftReadOnlyField(
                "Reviews pull requests in #design and posts a summary of every change that touches the tokens.",
                maxLines = Int.MAX_VALUE,
            )
            Box(Modifier.height(8.dp))
            RaftReadOnlyField("/home/wug/work/raft-mobile/compose/designsystem/src/commonMain/kotlin", mono = true, maxLines = 2)
        }
        RaftSection("Created agents", count = "3") {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RaftIconTileVariant.entries.forEach { variant ->
                    RaftIconTile(variant = variant) { Glyph(RaftGlyph.Info, 18.dp) }
                }
                RaftStickerTile(RaftUiPalette.selected) { Glyph(RaftGlyph.CircleCheck, 18.dp) }
                RaftStickerTile(RaftUiPalette.attention400, size = RaftIconTileSize.Lg) { Glyph(RaftGlyph.Plus, 22.dp) }
            }
        }
    }
}

/**
 * The section heading (web `SectionHeader`): the eyebrow alone, with a count, with a
 * 16dp hint icon, with both; and a [RaftSection] with an icon and an action.
 */
@VCase("ds.section-heading.gallery")
@Composable
fun SectionHeadingGallery() {
    Column(Modifier.width(360.dp).background(RaftTheme.colors.layerCanvas)) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            RaftSectionEyebrow("Profile")
            RaftSectionEyebrow("Created agents", count = "3")
            RaftSectionEyebrow("Notifications", icon = { RaftSectionEyebrowIcon(RaftGlyph.Info) })
            RaftSectionEyebrow("Computers", count = "12", icon = { RaftSectionEyebrowIcon(RaftGlyph.Hash) })
        }
        RaftSection(
            "Danger zone",
            icon = { RaftSectionEyebrowIcon(RaftGlyph.TriangleAlert) },
            action = { RaftButton("Edit", onClick = {}, size = RaftButtonSize.Md) },
        ) {
            RaftReadOnlyField("Leave or delete this server")
        }
    }
}

/**
 * The settings parts the web builds from raft-ui: the hub (S-1, `SettingsSidebarList`:
 * `SidebarGroupLabel` over `SidebarItem` rows at the phone size, one selected, one with
 * an attention dot) and a group of setting rows (S-16, `ListRowGroup` > plain
 * `ListRow` + `Switch`).
 */
@VCase("ds.settings-parts.gallery")
@Composable
fun SettingsPartsGallery() {
    Column(Modifier.width(360.dp)) {
        Column(Modifier.padding(horizontal = 8.dp)) {
            RaftSidebarGroupLabel("Personal")
            RaftSidebarItem("Account", onClick = {}, selected = true, leading = { RaftSidebarItemIcon(RaftGlyph.AtSign) })
            RaftSidebarItem("Notifications", onClick = {}, leading = { RaftSidebarItemIcon(RaftGlyph.Info) })
            RaftSidebarGroupLabel("Resources")
            RaftSidebarItem(
                "Feedback",
                onClick = {},
                leading = { RaftSidebarItemIcon(RaftGlyph.Copy) },
                trailing = { RaftStatusDot(variant = RaftStatusVariant.Accent) },
            )
        }
        RaftListRowGroup(Modifier.padding(16.dp).fillMaxWidth()) {
            RaftListRow(
                title = "Desktop notifications",
                variant = RaftListRowVariant.Plain,
                description = "Show a notification when a message arrives while Raft is in the background.",
                wrapDescription = true,
                trailing = { RaftSwitch(checked = true, onCheckedChange = {}, label = "Desktop notifications") },
            )
            RaftListRow(
                title = "Sound",
                variant = RaftListRowVariant.Plain,
                divider = true,
                trailing = { RaftSwitch(checked = false, onCheckedChange = {}, label = "Sound") },
            )
        }
    }
}

/**
 * raft-ui MessageImageGallery: a lone landscape, portrait and unsized image (each its
 * reserved box, `contain` on `fill-muted`), a row of two, a wrapped row of three, and
 * frames at rest, pressed and focused.
 */
@VCase("ds.message-image.gallery")
@Composable
fun MessageImageGallery() {
    Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Caption("Lone images: landscape, portrait (letterboxed), unknown size")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
            RaftMessageImageGallery(listOf(RaftMessageImageDimensions(400, 300)), Modifier.width(160.dp)) { FakeImage(4f / 3f, it.fit) }
            RaftMessageImageGallery(listOf(RaftMessageImageDimensions(300, 1000)), Modifier.width(80.dp)) { FakeImage(9f / 16f, it.fit) }
        }
        RaftMessageImageGallery(listOf(RaftMessageImageDimensions())) { FakeImage(9f / 19f, it.fit) }
        Caption("At its full 360dp: two, then three (rows of two, 144dp; the third sits alone)")
        RaftMessageImageGallery(List(2) { RaftMessageImageDimensions(800, 600) }) { FakeImage(4f / 3f, it.fit) }
        RaftMessageImageGallery(listOf(RaftMessageImageDimensions(800, 600), RaftMessageImageDimensions(300, 1000), RaftMessageImageDimensions(800, 600))) {
            FakeImage(if (it.index == 1) 0.3f else 4f / 3f, it.fit)
        }
        Caption("Narrower, 300dp: two, then three (rows of two, 128dp)")
        RaftMessageImageGallery(List(2) { RaftMessageImageDimensions(800, 600) }, Modifier.width(300.dp)) { FakeImage(4f / 3f, it.fit) }
        RaftMessageImageGallery(
            listOf(RaftMessageImageDimensions(800, 600), RaftMessageImageDimensions(300, 1000), RaftMessageImageDimensions(800, 600)),
            Modifier.width(300.dp),
        ) {
            FakeImage(if (it.index == 1) 0.3f else 4f / 3f, it.fit)
        }
        Caption("Frame: rest, pressed, focused, pending")
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            StateCell { RaftMessageImageFrame(Modifier.size(64.dp), onClick = {}) { FakeImage(1f, RaftMessageImageFit.Cover) } }
            StateCell(pressed = true) { RaftMessageImageFrame(Modifier.size(64.dp), onClick = {}) { FakeImage(1f, RaftMessageImageFit.Cover) } }
            StateCell(focused = true) { RaftMessageImageFrame(Modifier.size(64.dp), onClick = {}) { FakeImage(1f, RaftMessageImageFit.Cover) } }
            StateCell { RaftMessageImageFrame(Modifier.size(64.dp), pending = true) { FakeImage(1f, RaftMessageImageFit.Cover) } }
        }
    }
}

/** A stand-in photo of [ratio]: fills the cell when cropped, else sits letterboxed. */
@Composable
private fun FakeImage(ratio: Float, fit: RaftMessageImageFit) {
    val photo = Modifier.background(RaftUiPalette.attention400)
    if (fit == RaftMessageImageFit.Cover) {
        Box(Modifier.fillMaxSize().then(photo))
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1f).then(photo))
        }
    }
}

// Fixture parts ------------------------------------------------------------------

@Composable
private fun StateCell(pressed: Boolean = false, focused: Boolean = false, hovered: Boolean = false, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalRaftPressedPreview provides pressed,
        LocalRaftFocusedPreview provides focused,
        LocalRaftHoveredPreview provides hovered,
        content = content,
    )
}

/** A navigation item drawn with the active-sticker primitive (what tabs will use). */
@Composable
private fun StickerItem(label: String, active: Boolean) {
    val colors = RaftTheme.colors
    val look = raftActiveStickerLook(active, colors, restingInk = colors.foregroundMuted)
    Box(
        Modifier
            .height(32.dp)
            .raftSticker(
                look,
                RaftRadius.Control,
                pressed = LocalRaftPressedPreview.current,
                focused = LocalRaftFocusedPreview.current,
                colors = colors,
            )
            .padding(horizontal = 12.dp + RaftStroke.Control),
        contentAlignment = Alignment.Center,
    ) {
        RaftText(
            label,
            style = RaftTheme.typography.callout.copy(
                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
            ),
            color = look.ink,
        )
    }
}

@Composable
private fun OverlaySwatch(fill: Color, surface: RaftPressSurface) {
    val colors = RaftTheme.colors
    val shape = RoundedCornerShape(RaftRadius.Control)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(false, true).forEach { pressed ->
            Box(
                Modifier
                    .size(48.dp, 32.dp)
                    .background(fill, shape)
                    .raftPressOverlay(pressed, raftPressOverlayColor(surface, colors), RaftRadius.Control)
                    .border(RaftStroke.Hairline, colors.lineHairline, shape),
            )
        }
    }
}

@Composable
private fun Glyph(glyph: RaftGlyph, size: Dp = 16.dp) = RaftGlyphIcon(glyph, size = size)

private fun buttonLabel(variant: RaftButtonVariant): String =
    when (variant) {
        RaftButtonVariant.Primary -> "Create Channel"
        RaftButtonVariant.Default -> "Assign"
        RaftButtonVariant.Ghost -> "Cancel"
        RaftButtonVariant.Warning -> "Stop Wug"
        RaftButtonVariant.Danger -> "Delete Agent"
        RaftButtonVariant.OnFrame -> "Raft Labs"
    }
