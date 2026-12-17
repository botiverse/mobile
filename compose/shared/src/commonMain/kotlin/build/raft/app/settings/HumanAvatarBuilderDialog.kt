package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.DefaultRaftHumanPixelAvatarRecipe
import build.raft.app.RaftAppAvatarSticker
import build.raft.app.RaftAvatarKind
import build.raft.app.RaftHumanPixelAvatarArtData
import build.raft.app.RaftHumanPixelAvatarField
import build.raft.app.RaftHumanPixelAvatarOptions
import build.raft.app.RaftHumanPixelAvatarRecipe
import build.raft.app.RaftLiveRootAnchorRef
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPopoverAnchor
import build.raft.app.RaftPopoverLocalPoint
import build.raft.app.components.RaftSlotIcon
import build.raft.app.components.RaftUiControlledMenu
import build.raft.app.components.RaftUiMenuItem
import build.raft.app.data.AccountAvatarRecipeSaveRequest
import build.raft.app.model.raftUploadedHumanAvatarWireValueOrNull
import build.raft.app.raftCaptureLiveRootAnchor
import build.raft.app.raftHumanPixelAvatarArgb
import build.raft.app.randomRaftHumanPixelAvatarRecipe
import build.raft.app.readRaftHumanPixelAvatarRecipe
import build.raft.app.members.ProfileAvatarViewTriggerTag
import build.raft.app.members.RaftProfileAvatarLightbox
import build.raft.app.resources.*
import build.raft.app.serializeRaftHumanPixelAvatarRecipe
import build.raft.app.withOption
import build.raft.app.withRaftFontWeight
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialogSheet
import build.raft.designsystem.components.RaftTab
import build.raft.designsystem.components.RaftTabs
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftAvatarTrigger
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import build.raft.designsystem.tokens.RaftUiPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource

internal const val HumanAvatarEditTriggerTag = "human-avatar-edit-trigger"
internal const val HumanAvatarBuilderDialogTag = "human-avatar-builder-dialog"
internal const val HumanAvatarBuilderPreviewTag = "human-avatar-builder-preview"
internal const val HumanAvatarBuilderShuffleTag = "human-avatar-builder-shuffle"
internal const val HumanAvatarBuilderReplacesPhotoTag = "human-avatar-builder-replaces-photo"
internal const val HumanAvatarBuilderErrorTag = "human-avatar-builder-error"

internal fun humanAvatarBuilderTabTag(tab: HumanAvatarBuilderTab): String = "human-avatar-builder-tab-${tab.key}"
internal fun humanAvatarBuilderOptionTag(field: RaftHumanPixelAvatarField, id: String): String =
    "human-avatar-builder-option-${field.name.lowercase()}-$id"

internal enum class HumanAvatarBuilderTab(val key: String, val labelRes: StringResource) {
    Background("background", Res.string.avatar_builder_tab_background),
    Skin("skin", Res.string.avatar_builder_tab_skin),
    Hair("hair", Res.string.avatar_builder_tab_hair),
    Expression("expression", Res.string.avatar_builder_tab_expression),
    Accessories("accessories", Res.string.avatar_builder_tab_accessories),
}

/**
 * Wiring passed into [SettingsAccountContent] (or own human profile) when `human_avatar_builder_v0`
 * is enabled for the current server.
 */
internal class SettingsHumanAvatarBuilderUi(
    /** Persists [recipe] via `PUT /api/auth/me/avatar-recipe`; returns true once confirmed. */
    val onSaveRecipe: suspend (RaftHumanPixelAvatarRecipe) -> Boolean,
    val onSaved: (() -> Unit)? = null,
)

internal fun RaftHumanPixelAvatarRecipe.toSaveRequest(serverId: String? = null): AccountAvatarRecipeSaveRequest =
    AccountAvatarRecipeSaveRequest(
        background = background,
        skin = skin,
        hair = hair,
        hairColor = hairColor,
        expression = expression,
        head = head,
        face = face,
        serverId = serverId?.trim()?.takeIf(String::isNotEmpty),
    )

/**
 * Returns whether Save should be enabled in [HumanAvatarBuilderDialog]:
 * - over a photo or no avatar, saving always replaces it (enabled immediately);
 * - over an existing built pixel avatar, enabled only when the look differs from the stored one.
 */
internal fun humanAvatarBuilderHasChanges(
    storedAvatarUrl: String?,
    draftRecipe: RaftHumanPixelAvatarRecipe,
): Boolean {
    val stored = readRaftHumanPixelAvatarRecipe(storedAvatarUrl) ?: return true
    return serializeRaftHumanPixelAvatarRecipe(stored) != serializeRaftHumanPixelAvatarRecipe(draftRecipe)
}

internal data class HumanAvatarViewLightboxSpec(
    val memberId: String,
    val displayName: String,
    val imageUrls: List<String>,
)

/**
 * Your own avatar edit menu (web `HumanAvatarEditMenu.tsx`, behind `human_avatar_builder_v0`):
 * - Without a custom uploaded photo ([viewLightbox] null/empty): tapping the avatar opens the menu
 *   with "Upload a photo" and (when [builderUi] is non-null) "Build an avatar".
 * - With a custom uploaded photo ([viewLightbox] non-empty): tapping the avatar opens the
 *   full-screen image viewer first (`view_then_edit`), and tapping "Change" inside the viewer
 *   closes it and triggers the edit flow (the upload/build menu when both exist, direct upload
 *   when only upload exists, or the builder dialog when only the builder exists).
 */
@Composable
internal fun HumanAvatarEditMenu(
    avatarUrl: String?,
    busy: Boolean,
    enabled: Boolean,
    onUpload: (() -> Unit)?,
    builderUi: SettingsHumanAvatarBuilderUi?,
    modifier: Modifier = Modifier,
    anchorIdentity: String = "human-avatar-edit",
    viewLightbox: HumanAvatarViewLightboxSpec? = null,
    avatar: @Composable () -> Unit,
) {
    val anchorRef = remember(anchorIdentity) { RaftLiveRootAnchorRef(identity = anchorIdentity) }
    var menuAnchor by remember { mutableStateOf<RaftPopoverAnchor?>(null) }
    var builderOpen by remember { mutableStateOf(false) }
    val activeViewLightbox = viewLightbox?.takeIf { it.imageUrls.isNotEmpty() }
    var lightboxOpen by remember(activeViewLightbox) { mutableStateOf(false) }
    LaunchedEffect(builderUi == null) {
        if (builderUi == null) builderOpen = false
    }
    val editTriggerLabel =
        if (busy) {
            stringResource(Res.string.settings_common_uploading_avatar)
        } else {
            stringResource(Res.string.avatar_edit_trigger)
        }
    val viewTriggerLabel = stringResource(Res.string.member_action_view_avatar)
    val uploadLabel = stringResource(Res.string.avatar_edit_upload)
    val buildLabel = stringResource(Res.string.avatar_edit_build)
    val canOpenEditFlow = enabled && !busy && (onUpload != null || builderUi != null)
    val opensViewerFirst = activeViewLightbox != null && !busy
    val triggerEnabled = opensViewerFirst || canOpenEditFlow
    val triggerLabel = if (opensViewerFirst) viewTriggerLabel else editTriggerLabel
    val triggerTag = if (opensViewerFirst) ProfileAvatarViewTriggerTag else HumanAvatarEditTriggerTag
    val triggerSource = rememberRaftInteractionSource()

    fun launchEditFlow() {
        if (!canOpenEditFlow) return
        when {
            onUpload != null && builderUi != null ->
                menuAnchor = anchorRef.resolve(RaftPopoverLocalPoint.BottomStart)
            onUpload != null -> onUpload()
            builderUi != null -> builderOpen = true
        }
    }

    Box(
        modifier =
            modifier
                .raftCaptureLiveRootAnchor(anchorRef)
                .testTag(triggerTag)
                .semantics { contentDescription = triggerLabel }
                .raftClickable(
                    enabled = triggerEnabled,
                    role = Role.Button,
                    onClickLabel = triggerLabel,
                    shape = RoundedCornerShape(RaftRadius.Sticker),
                    // The avatar's own look: no clip (it cut the Xl hard shadow and the dark
                    // die-cut ring), and the press darkens the face ([RaftAvatarTrigger]).
                    tier = RaftHoverTier.None,
                    interactionSource = triggerSource,
                    clipToShape = false,
                    onClick = {
                        if (opensViewerFirst) {
                            lightboxOpen = true
                        } else {
                            menuAnchor = anchorRef.resolve(RaftPopoverLocalPoint.BottomStart)
                        }
                    },
                ),
        contentAlignment = Alignment.Center,
    ) {
        RaftAvatarTrigger(triggerSource) { avatar() }
    }

    val anchor = menuAnchor
    if (anchor != null && canOpenEditFlow) {
        val items =
            buildList {
                if (onUpload != null) {
                    add(
                        RaftUiMenuItem(
                            id = "upload",
                            label = uploadLabel,
                            icon = RaftLucideIconName.Upload,
                        )
                    )
                }
                if (builderUi != null) {
                    add(
                        RaftUiMenuItem(
                            id = "build",
                            label = buildLabel,
                            icon = RaftLucideIconName.SmilePlus,
                        )
                    )
                }
            }
        RaftUiControlledMenu(
            expanded = true,
            anchor = anchor,
            items = items,
            onSelect = { id ->
                menuAnchor = null
                when (id) {
                    "upload" -> onUpload?.invoke()
                    "build" -> if (builderUi != null) builderOpen = true
                }
            },
            onDismiss = { menuAnchor = null },
            verticalOffset = 6.dp,
            showDividers = false,
        )
    }

    if (lightboxOpen && activeViewLightbox != null) {
        RaftProfileAvatarLightbox(
            memberId = activeViewLightbox.memberId,
            displayName = activeViewLightbox.displayName,
            imageUrls = activeViewLightbox.imageUrls,
            onDismiss = { lightboxOpen = false },
            onChangeAvatar = if (canOpenEditFlow) ({ launchEditFlow() }) else null,
        )
    }

    if (builderOpen && builderUi != null) {
        HumanAvatarBuilderDialog(
            avatarUrl = avatarUrl,
            onDismiss = { builderOpen = false },
            onSave = builderUi.onSaveRecipe,
            onSaved = builderUi.onSaved,
        )
    }
}

/**
 * Build a pixel avatar from Oscar's layers (port of web `HumanAvatarBuilderDialog.tsx`):
 * responsive [RaftDialogSheet] with the 99dp preview + Shuffle, five option tabs, Cancel and Save.
 */
@Composable
internal fun HumanAvatarBuilderDialog(
    avatarUrl: String?,
    onDismiss: () -> Unit,
    onSave: suspend (RaftHumanPixelAvatarRecipe) -> Boolean,
    onSaved: (() -> Unit)? = null,
    randomRecipe: () -> RaftHumanPixelAvatarRecipe = { randomRaftHumanPixelAvatarRecipe() },
) {
    var recipe by remember {
        mutableStateOf(readRaftHumanPixelAvatarRecipe(avatarUrl) ?: DefaultRaftHumanPixelAvatarRecipe)
    }
    var selectedTab by remember { mutableStateOf(HumanAvatarBuilderTab.Background) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var saveGeneration by remember { mutableStateOf(0L) }
    val scope = rememberCoroutineScope()
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnSave by rememberUpdatedState(onSave)
    val currentOnSaved by rememberUpdatedState(onSaved)

    val look = remember(recipe) { serializeRaftHumanPixelAvatarRecipe(recipe) }
    val replacesPhoto = remember(avatarUrl) { avatarUrl?.raftUploadedHumanAvatarWireValueOrNull() != null }
    val changed = remember(avatarUrl, recipe) { humanAvatarBuilderHasChanges(avatarUrl, recipe) }

    val pickOption: (RaftHumanPixelAvatarField, String) -> Unit = { field, id ->
        if (!saving) {
            failed = false
            recipe = recipe.withOption(field, id)
        }
    }

    val shuffle: () -> Unit = {
        if (!saving) {
            failed = false
            recipe = randomRecipe()
        }
    }

    val commitSave: () -> Unit = {
        if (!saving && changed) {
            val requestRecipe = recipe
            val generation = saveGeneration + 1L
            saveGeneration = generation
            saving = true
            failed = false
            scope.launch {
                val ok =
                    try {
                        currentOnSave(requestRecipe)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        false
                    } finally {
                        if (saveGeneration == generation) saving = false
                    }
                if (saveGeneration != generation) return@launch
                if (ok) {
                    currentOnDismiss()
                    currentOnSaved?.invoke()
                } else {
                    failed = true
                }
            }
        }
    }

    RaftDialogSheet(
        onDismissRequest = { if (!saving) currentOnDismiss() },
        title = stringResource(Res.string.avatar_builder_title),
        commitLabel =
            if (saving) {
                stringResource(Res.string.avatar_builder_saving)
            } else {
                stringResource(Res.string.avatar_builder_save)
            },
        onCommit = commitSave,
        modifier = Modifier.testTag(HumanAvatarBuilderDialogTag),
        commitEnabled = !saving && changed,
        commitLoading = saving,
        closeLabel = stringResource(Res.string.common_close),
        cancelLabel = stringResource(Res.string.common_cancel),
        closeEnabled = !saving,
    ) {
        val previewLabel = stringResource(Res.string.avatar_builder_preview)
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .testTag(HumanAvatarBuilderPreviewTag)
                            .semantics { contentDescription = previewLabel },
                ) {
                    RaftAppAvatarSticker(
                        kind = RaftAvatarKind.Human,
                        avatarWireValue = look,
                        label = "",
                        size = RaftAvatarSize.Xl,
                    )
                }
                RaftButton(
                    text = stringResource(Res.string.avatar_builder_shuffle),
                    onClick = shuffle,
                    modifier = Modifier.testTag(HumanAvatarBuilderShuffleTag),
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    enabled = !saving,
                    leadingIcon = { RaftSlotIcon(RaftLucideIconName.Dices) },
                )
            }

            if (replacesPhoto) {
                RaftBanner(
                    description = stringResource(Res.string.avatar_builder_replaces_photo),
                    status = RaftBannerStatus.Info,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(HumanAvatarBuilderReplacesPhotoTag),
                )
            }

            if (failed) {
                RaftBanner(
                    description = stringResource(Res.string.avatar_builder_save_failed),
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.testTag(HumanAvatarBuilderErrorTag),
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val partsLabel = stringResource(Res.string.avatar_builder_parts)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(vertical = 4.dp)
                            .semantics { contentDescription = partsLabel },
                ) {
                    RaftTabs {
                        HumanAvatarBuilderTab.entries.forEach { tab ->
                            RaftTab(
                                text = stringResource(tab.labelRes),
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                modifier = Modifier.testTag(humanAvatarBuilderTabTag(tab)),
                                enabled = !saving,
                            )
                        }
                    }
                }

                when (selectedTab) {
                    HumanAvatarBuilderTab.Background ->
                        HumanAvatarOptionTiles(
                            field = RaftHumanPixelAvatarField.Background,
                            recipe = recipe,
                            onPick = pickOption,
                            showLabels = false,
                            disabled = saving,
                        )

                    HumanAvatarBuilderTab.Skin ->
                        HumanAvatarOptionTiles(
                            field = RaftHumanPixelAvatarField.Skin,
                            recipe = recipe,
                            onPick = pickOption,
                            showLabels = false,
                            disabled = saving,
                        )

                    HumanAvatarBuilderTab.Hair ->
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            HumanAvatarOptionGroup(title = stringResource(Res.string.avatar_builder_hair_style)) {
                                HumanAvatarOptionTiles(
                                    field = RaftHumanPixelAvatarField.Hair,
                                    recipe = recipe,
                                    onPick = pickOption,
                                    showLabels = true,
                                    withoutHead = true,
                                    disabled = saving,
                                )
                            }
                            HumanAvatarOptionGroup(title = stringResource(Res.string.avatar_builder_hair_color)) {
                                HumanAvatarHairColorSwatches(
                                    recipe = recipe,
                                    onPick = pickOption,
                                    disabled = saving,
                                )
                            }
                        }

                    HumanAvatarBuilderTab.Expression ->
                        HumanAvatarOptionTiles(
                            field = RaftHumanPixelAvatarField.Expression,
                            recipe = recipe,
                            onPick = pickOption,
                            showLabels = true,
                            disabled = saving,
                        )

                    HumanAvatarBuilderTab.Accessories ->
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            HumanAvatarOptionGroup(title = stringResource(Res.string.avatar_builder_head)) {
                                HumanAvatarOptionTiles(
                                    field = RaftHumanPixelAvatarField.Head,
                                    recipe = recipe,
                                    onPick = pickOption,
                                    showLabels = true,
                                    disabled = saving,
                                )
                            }
                            HumanAvatarOptionGroup(title = stringResource(Res.string.avatar_builder_face)) {
                                HumanAvatarOptionTiles(
                                    field = RaftHumanPixelAvatarField.Face,
                                    recipe = recipe,
                                    onPick = pickOption,
                                    showLabels = true,
                                    disabled = saving,
                                )
                            }
                        }
                }
            }
        }
    }
}

@Composable
private fun HumanAvatarOptionGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RaftText(
            text = title,
            style = RaftTheme.typography.footnote.withRaftFontWeight(FontWeight.SemiBold),
            color = RaftTheme.colors.foregroundMuted,
            modifier = Modifier.semantics { heading() },
        )
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HumanAvatarOptionTiles(
    field: RaftHumanPixelAvatarField,
    recipe: RaftHumanPixelAvatarRecipe,
    onPick: (RaftHumanPixelAvatarField, String) -> Unit,
    showLabels: Boolean,
    disabled: Boolean,
    withoutHead: Boolean = false,
) {
    val colors = RaftTheme.colors
    val ringShape = RoundedCornerShape(RaftRadius.Sticker + 4.dp)
    val baseForTiles = remember(recipe, withoutHead) {
        if (withoutHead) recipe.withOption(RaftHumanPixelAvatarField.Head, "none") else recipe
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        field.optionIds.forEach { id ->
            val isSelected = recipe[field] == id
            val label = humanAvatarOptionLabel(field, id)
            val previewLook = remember(baseForTiles, field, id) {
                serializeRaftHumanPixelAvatarRecipe(baseForTiles.withOption(field, id))
            }
            Column(
                modifier =
                    Modifier
                        .width(72.dp)
                        .clip(RaftTheme.shapes.control)
                        .testTag(humanAvatarBuilderOptionTag(field, id))
                        .semantics(mergeDescendants = true) {
                            selected = isSelected
                            contentDescription = label
                        }
                        .raftClickable(
                            enabled = !disabled,
                            role = Role.RadioButton,
                            shape = RaftTheme.shapes.control,
                            selected = isSelected,
                            onClick = { onPick(field, id) },
                        )
                        .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .border(
                                width = 2.dp,
                                color = if (isSelected) colors.foreground else Color.Transparent,
                                shape = ringShape,
                            )
                            .padding(4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    RaftAppAvatarSticker(
                        kind = RaftAvatarKind.Human,
                        avatarWireValue = previewLook,
                        label = "",
                        size = RaftAvatarSize.Lg,
                    )
                }
                if (showLabels) {
                    RaftText(
                        text = label,
                        style =
                            if (isSelected) {
                                RaftTheme.typography.caption.withRaftFontWeight(FontWeight.Bold)
                            } else {
                                RaftTheme.typography.caption
                            },
                        color = if (isSelected) colors.foreground else colors.foregroundMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HumanAvatarHairColorSwatches(
    recipe: RaftHumanPixelAvatarRecipe,
    onPick: (RaftHumanPixelAvatarField, String) -> Unit,
    disabled: Boolean,
) {
    val colors = RaftTheme.colors
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        RaftHumanPixelAvatarField.HairColor.optionIds.forEach { id ->
            val isSelected = recipe.hairColor == id
            val label = humanAvatarOptionLabel(RaftHumanPixelAvatarField.HairColor, id)
            val artKey = RaftHumanPixelAvatarOptions[RaftHumanPixelAvatarField.HairColor]?.get(id)
            val hex = artKey?.let { RaftHumanPixelAvatarArtData.hairPalette[it] }
            val swatchColor = remember(hex) {
                hex?.let { Color(raftHumanPixelAvatarArgb(it)) } ?: colors.foreground
            }
            Box(
                modifier =
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .testTag(humanAvatarBuilderOptionTag(RaftHumanPixelAvatarField.HairColor, id))
                        .semantics {
                            selected = isSelected
                            contentDescription = label
                        }
                        .raftClickable(
                            enabled = !disabled,
                            role = Role.RadioButton,
                            shape = CircleShape,
                            selected = isSelected,
                            onClick = { onPick(RaftHumanPixelAvatarField.HairColor, id) },
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .border(
                                width = 2.dp,
                                color = if (isSelected) colors.foreground else Color.Transparent,
                                shape = CircleShape,
                            )
                            .padding(4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(swatchColor, CircleShape)
                                .border(RaftStroke.Control, RaftUiPalette.stickerInk, CircleShape),
                    )
                }
            }
        }
    }
}

@Composable
private fun humanAvatarOptionLabel(field: RaftHumanPixelAvatarField, id: String): String =
    when (field) {
        RaftHumanPixelAvatarField.Background ->
            when (id) {
                "yellow" -> stringResource(Res.string.avatar_builder_background_yellow)
                "pink" -> stringResource(Res.string.avatar_builder_background_pink)
                "sky" -> stringResource(Res.string.avatar_builder_background_sky)
                "mint" -> stringResource(Res.string.avatar_builder_background_mint)
                "lilac" -> stringResource(Res.string.avatar_builder_background_lilac)
                "cream" -> stringResource(Res.string.avatar_builder_background_cream)
                else -> id
            }

        RaftHumanPixelAvatarField.Skin -> stringResource(Res.string.avatar_builder_skin_tone, id)

        RaftHumanPixelAvatarField.Hair ->
            when (id) {
                "short" -> stringResource(Res.string.avatar_builder_hair_short)
                "side" -> stringResource(Res.string.avatar_builder_hair_side)
                "long" -> stringResource(Res.string.avatar_builder_hair_long)
                "bun" -> stringResource(Res.string.avatar_builder_hair_bun)
                "curly" -> stringResource(Res.string.avatar_builder_hair_curly)
                "buzz" -> stringResource(Res.string.avatar_builder_hair_buzz)
                else -> id
            }

        RaftHumanPixelAvatarField.HairColor ->
            when (id) {
                "ink" -> stringResource(Res.string.avatar_builder_hair_color_ink)
                "brown" -> stringResource(Res.string.avatar_builder_hair_color_brown)
                "blonde" -> stringResource(Res.string.avatar_builder_hair_color_blonde)
                "ginger" -> stringResource(Res.string.avatar_builder_hair_color_ginger)
                "grey" -> stringResource(Res.string.avatar_builder_hair_color_grey)
                else -> id
            }

        RaftHumanPixelAvatarField.Expression ->
            when (id) {
                "wink" -> stringResource(Res.string.avatar_builder_expression_wink)
                "grin" -> stringResource(Res.string.avatar_builder_expression_grin)
                "oh" -> stringResource(Res.string.avatar_builder_expression_oh)
                "smirk" -> stringResource(Res.string.avatar_builder_expression_smirk)
                "happy" -> stringResource(Res.string.avatar_builder_expression_happy)
                "calm" -> stringResource(Res.string.avatar_builder_expression_calm)
                "blush" -> stringResource(Res.string.avatar_builder_expression_blush)
                else -> id
            }

        RaftHumanPixelAvatarField.Head ->
            when (id) {
                "none" -> stringResource(Res.string.avatar_builder_none)
                "cap" -> stringResource(Res.string.avatar_builder_head_cap)
                "beanie" -> stringResource(Res.string.avatar_builder_head_beanie)
                "headphones" -> stringResource(Res.string.avatar_builder_head_headphones)
                else -> id
            }

        RaftHumanPixelAvatarField.Face ->
            when (id) {
                "none" -> stringResource(Res.string.avatar_builder_none)
                "glasses" -> stringResource(Res.string.avatar_builder_face_glasses)
                else -> id
            }
    }
