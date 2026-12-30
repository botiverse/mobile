package build.raft.app

import build.raft.app.assistant.threadComposerComposing
import build.raft.app.data.RaftMessageDeliveryWarning
import build.raft.app.data.RaftMessageDeliveryWarningReason
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftAvatarSize
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftMenuItem
import build.raft.app.settings.matches
import build.raft.app.settings.raftComposerModEnterKeyLabel
import build.raft.app.shell.raftWindowWide
import build.raft.app.shell.raftWindowWidth
import build.raft.app.thread.LocalThreadQuoteReplyHost
import build.raft.app.thread.LocalThreadVoiceDictationHost
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadComposerQuoteCountBadge
import build.raft.app.thread.ThreadTaskComposerPlaceholder
import build.raft.app.thread.ThreadVoiceDictationDictionaryNoticeSlot
import build.raft.app.thread.onSent
import build.raft.app.thread.rememberThreadVoiceDictationDictionarySnapshot
import build.raft.app.thread.ThreadVoiceDictationHost
import build.raft.app.thread.ThreadVoiceDictationNoticeSlot
import build.raft.app.thread.ThreadVoiceDictationToolbarButton
import build.raft.app.thread.accepts
import build.raft.app.thread.appendThreadQuoteToComposer
import build.raft.app.thread.button
import build.raft.app.thread.displayName
import build.raft.app.thread.displaySizeLabel
import build.raft.app.thread.eligiblePendingMentionActionBatch
import build.raft.app.thread.focusThreadComposerForVoiceDictation
import build.raft.app.thread.icon
import build.raft.app.thread.rememberThreadVoiceDictationSubmitFlushCoordinator
import build.raft.app.thread.rememberVoiceDictationComposingUnderlineModifier
import build.raft.app.thread.startThreadComposerVoiceDictation
import build.raft.app.thread.threadComposerDraftKey
import build.raft.app.thread.threadHeaderSafeTitleOrNull
import build.raft.app.thread.threadSurfaceComposerPlaceholder
import build.raft.app.threadComposerDraftKey
import build.raft.app.rememberExternalProviderLabel
import build.raft.app.RaftBridgeProviderSlack
import build.raft.designsystem.components.raftTapSink
import kotlinx.serialization.Transient
import build.raft.app.transfer.raftComposerUploadDisplay
import build.raft.app.transfer.RaftTransferProgress
import build.raft.app.transfer.RaftTransferMeter
import build.raft.app.transfer.RaftComposerUploadDisplay
import build.raft.app.transfer.RaftComposerUploadPhase
import build.raft.designsystem.components.raftSlot
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.RaftSheet
import build.raft.designsystem.focus.LocalRaftFocusModalToken
import build.raft.designsystem.focus.LocalRaftFocusRegion
import build.raft.designsystem.focus.RaftFocusRequestSource
import build.raft.designsystem.focus.RaftFocusTicket
import build.raft.designsystem.focus.currentRaftFocusCoordinator
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.LocalRaftStrings
import build.raft.designsystem.theme.RaftTheme
import androidx.compose.ui.graphics.isSpecified
import build.raft.designsystem.components.RaftEmbeddedControls
import build.raft.designsystem.components.RaftTooltip
import build.raft.designsystem.components.RaftComposerAttachment
import build.raft.designsystem.components.RaftComposerAttachmentFile
import build.raft.designsystem.components.RaftComposerAttachmentGap
import build.raft.designsystem.components.RaftComposerAttachmentImage
import build.raft.designsystem.components.RaftComposerAttachmentRemove
import build.raft.designsystem.components.RaftComposerAttachmentRemoveOverhang
import build.raft.designsystem.components.RaftComposerAttachmentOverlay
import build.raft.designsystem.components.RaftComposerAttachmentPhase
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.base.BridgeModule
import build.raft.app.base.Utils
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.markdown.raftTextDirection
import build.raft.app.markdown.toComposeLayoutDirection
import build.raft.app.markdown.toComposeTextDirection
import build.raft.app.markdown.traceMarkdownSection
import build.raft.app.markdown.traceMarkdownSectionNonComposable
import build.raft.app.matches
import build.raft.app.members.RaftAppBotBadge
import build.raft.app.members.RaftAvatarWithOriginCorner
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.members.localized
import build.raft.app.members.rememberRaftMemberAppBot
import build.raft.designsystem.components.RaftCheckboxIndicator
import build.raft.app.components.RaftSlotIcon
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.app.components.raftCardSurface
import build.raft.app.components.raftControlSurface
import build.raft.app.components.raftLookOverlaySurface
import build.raft.app.data.RaftComposerSendKey
import build.raft.app.data.SharedMembersLoadStatus
import build.raft.app.data.VoiceDictationSessionMode
import build.raft.app.data.VoiceDictationStopReason
import build.raft.app.voice.ThreadComposerGameControllerPushToTalkEffect
import build.raft.app.displaySizeLabel
import build.raft.app.format.RaftFormat
import build.raft.app.localized
import build.raft.app.model.ConversationSummary
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberKind
import build.raft.app.model.Presence
import build.raft.app.model.MemberProfile
import build.raft.app.model.MemberServerRef
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.then
import build.raft.designsystem.components.toRaftTextFieldValue
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.FocusRequester
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.raftImeBottomPx
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import build.raft.app.accepts
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.IPagerEventObserver
import build.raft.app.compat.pager.Pager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import build.raft.designsystem.components.raftReorderableActions
import build.raft.designsystem.components.raftReorderableItem
import build.raft.designsystem.components.raftReorderableViewport
import build.raft.designsystem.components.rememberRaftReorderState
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.components.rememberRaftInteractionSource

private const val THREAD_COMPOSER_PAGE_DATA_EVENT = "slockPageData"
internal const val ThreadComposerAttachImageAction = "attachImage"
internal const val ThreadComposerCaptureImageAction = "captureImage"

internal fun threadComposerImageAction(longPress: Boolean): String =
    if (longPress) ThreadComposerCaptureImageAction else ThreadComposerAttachImageAction
private val ThreadComposerStandaloneTopPadding = 10.dp
private val ThreadComposerStandaloneBottomPadding = 8.dp
private val ThreadComposerHostKeyboardBasePadding = 12.dp
// web composer cases: a 342px canvas with the composer 20px in from each side and 8px down.
private val ThreadComposerVisualInputWidth = 302.dp
private const val ThreadComposerVisualInputTop = 8f
// raft-ui `ComposerInput` `min-h-6`.
private val ThreadComposerTextFieldMinHeight = 24.dp
private val ThreadComposerTextFieldMaxHeight = 80.dp
// raft-ui `ComposerIconButton` / `ComposerSubmit size="icon-sm"`: 32dp chip-radius boxes with
// an 18dp glyph (`iconMd`, whose `after:-inset-1.5` hit area reaches 44dp; Compose's minimum
// touch target extends the pointer bounds the same way).
private val ThreadComposerToolbarMinHeight = 32.dp
private val ThreadComposerIconButtonSize = 32.dp
private val ThreadComposerIconSize = 18.dp
// raft-ui 0.59 `Composer`: `px-3 pt-3` round the text and `pb-[calc(var(--control-embedded-inset)-1px)]`
// under the toolbar; `--control-embedded-inset` is how far the toolbar's buttons sit inside the
// card's outer edge (raft-design Shape > Inside a frame). `ComposerInput` adds its own `px-0.5`.
// The frame's `border-[1.5px]` sits outside that padding (CSS border-box), so the text and the
// toolbar keep 12dp / the embedded inset from the border's inner edge; `raftControlSurface` draws
// its border inside the box, so the padding adds the border's width.
private val ThreadComposerCardBorder = RaftAppStroke.Control
private val ThreadComposerCardPadding = 12.dp + ThreadComposerCardBorder
private val ThreadComposerEmbeddedInset = 6.dp
private val ThreadComposerCardPaddingBottom = ThreadComposerEmbeddedInset - 1.dp + ThreadComposerCardBorder
private val ThreadComposerInputPaddingHorizontal = 2.dp
// raft-ui `ComposerActions`: `gap-embedded-inset`. Buttons embedded in the frame
// sit as far apart as they sit from its edge (raft-design #810, shape.md "The space is even on
// every side"), so 6dp, not the old `gap-2` 8dp. Raft chrome casts no offset shadow, so this is
// the visible gap.
private val ThreadComposerLeftActionGroupSpacing = ThreadComposerEmbeddedInset
// The group at the end (quote count, send-key hint, "As task", send): web MessageInput's own
// `flex items-center gap-2`, not `ComposerMeta`; `ComposerToolbarLabel` is `gap-2` as well.
private val ThreadComposerRightActionGroupSpacing = 8.dp
private val ThreadComposerToolbarLabelSpacing = 8.dp
private const val ThreadComposerMentionActionNoticeDurationMillis = 1800L
private const val ThreadComposerSuggestionQueryDebounceMillis = 24L
private const val ThreadComposerImmediateFilterMaxCandidates = 512
// raft-ui 0.58.1 `ComposerSuggestionList` geometry: `max-h-60` root with `p-1`, opening
// `mb-2` above the composer; `min-h-9 px-2.5 py-1 gap-2.5` options with a `gap-1.5`
// title/meta content row; `px-2.5 pt-2 pb-1` caption group labels; 19dp compact avatars
// and framed channel tiles (11dp glyph).
private val ComposerSuggestionPanelMaxHeight = 240.dp
private val ComposerSuggestionPanelInset = 4.dp
private val ComposerSuggestionPopoverGap = 8.dp
private val ComposerSuggestionHeaderEstimatedHeight = 28.dp
private val ComposerMemberSuggestionRowMinHeight = 36.dp
private val ComposerChannelSuggestionRowMinHeight = 36.dp
private val ComposerSuggestionStatusRowMinHeight = 36.dp
private val ComposerSuggestionItemPaddingHorizontal = 10.dp
private val ComposerSuggestionItemPaddingVertical = 4.dp
private val ComposerSuggestionItemGap = 10.dp
private val ComposerSuggestionContentGap = 6.dp
private val ComposerMemberSuggestionAvatarSize = 19.dp
private val ComposerMemberSuggestionAvatarNameGap = ComposerSuggestionItemGap
// web `AgentActivityDot` in raft-ui `AvatarBadge` on the xs (19px) avatar: the badge shell
// sets the light to `size-[7px] -right-0.5 -bottom-0.5`.
private val ComposerMemberSuggestionStatusSize = 7.dp
// web `ComposerSuggestionTitle max-w-[12rem]`, server meta `max-w-[10rem]`, handle `max-w-[7rem]`.
private val ComposerSuggestionTitleMaxWidth = 192.dp
private val ComposerSuggestionWhitespaceRegex = Regex("\\s+")
private val ComposerSuggestionServerMaxWidth = 160.dp
private val ComposerSuggestionHandleMaxWidth = 112.dp
private val ComposerSuggestionTitleStyle: TextStyle
    get() = RaftType.Button.copy(fontSize = 14.sp, lineHeight = 20.sp)
private val ComposerSuggestionMetaStyle: TextStyle
    get() = RaftType.Caption
private val ComposerChannelSuggestionIconSize = 19.dp
private val ComposerChannelSuggestionGlyphSize = 11.dp
private val ThreadComposerVisualComponentWidth = 342.dp
private val ThreadComposerVisualComponentMinHeight = 100.dp
private const val ThreadComposerVisualSuggestionAnchorOffset = 216f
// web cases `composerOffsetTop`: the React capture puts the composer frame's top edge at 258px
// (member, offset 250) and 218px (channel, offset 210); the visual input sits 8dp into the box.
private const val ThreadComposerVisualMemberSuggestionAnchorOffset = 250f
private const val ThreadComposerVisualChannelSuggestionAnchorOffset = 210f
private const val ThreadComposerVisualSuggestionRepositionOffset = 336f
private const val ThreadComposerSuggestionScrollOracleFixture = "member_suggestions_scroll_oracle"
private const val ThreadComposerSuggestionRepositionOracleFixture = "member_suggestions_reposition_oracle"
private const val ThreadComposerSuggestionInteractionOracleFixture = "suggestion_interaction_hit_test_oracle"
private const val ThreadComposerSuggestionRepositionDelayMillis = 8_000L
private const val ThreadComposerMentionBatchDetailsVisualFixture = "pending_mention_actions_batch_details"
private const val ThreadComposerMentionBatchPartialNoticeVisualMarker =
    "__visual_pending_mention_batch_partial_notice__"
private const val ThreadComposerMentionBatchPartialNoticeTitleVisualMarker =
    "__visual_pending_mention_batch_partial_notice_title__"
private val ThreadComposerSuggestionScrollOracleUnderlay = Color(0xFF22D3EE) // raft-color: visual-test oracle colour
private val ThreadComposerSuggestionScrollOracleLeak = Color(0xFFEF4444) // raft-color: visual-test oracle colour
private val ThreadComposerSuggestionInteractionOracleSuccess = Color(0xFF22C55E) // raft-color: visual-test oracle colour
private const val ThreadComposerSuggestionInteractionOracleMarker = "ATTACH_IMAGE_RECEIVED"
internal val ThreadComposerSuggestionOutsidePointerMode =
    RaftFloatingOverlayOutsidePointerMode.PassThrough
private const val ThreadComposerVisualPreviewUri =
    "data:image/svg+xml;utf8,%3Csvg%20xmlns%3D%22http%3A%2F%2Fwww.w3.org%2F2000%2Fsvg%22%20viewBox%3D%220%200%20128%20128%22%3E%3Crect%20width%3D%22128%22%20height%3D%22128%22%20fill%3D%22%23FDE047%22%2F%3E%3Ccircle%20cx%3D%2288%22%20cy%3D%2240%22%20r%3D%2220%22%20fill%3D%22%23F472B6%22%2F%3E%3Cpath%20d%3D%22M16%20104L48%2068l22%2024%2018-16%2024%2028H16z%22%20fill%3D%22%23000000%22%2F%3E%3C%2Fsvg%3E"
private val threadComposerJson = Json { ignoreUnknownKeys = true }

internal class ThreadComposerSuggestionPortalOwner {
    private var generation: Long = 0L
    private var active: Boolean = true

    fun suspendForFocusLoss(expectedGeneration: Long): Boolean {
        if (generation != expectedGeneration) return false
        active = false
        return true
    }

    fun resumeForEditing(expectedGeneration: Long): Long {
        generation = maxOf(generation, expectedGeneration) + 1L
        active = true
        return generation
    }

    fun accepts(expectedGeneration: Long): Boolean =
        active && generation == expectedGeneration

    fun release() {
        generation += 1L
        active = false
    }
}

internal class ThreadComposerSuggestionPortalState {
    var presentation by mutableStateOf<ThreadComposerSuggestionPresentation?>(null)
        private set

    fun show(next: ThreadComposerSuggestionPresentation) {
        if (!next.owner.accepts(next.generation)) return
        if (presentation != next) presentation = next
    }

    fun clear(owner: ThreadComposerSuggestionPortalOwner, generation: Long) {
        if (!owner.accepts(generation)) return
        clearPresentation(owner)
    }

    fun suspendForFocusLoss(owner: ThreadComposerSuggestionPortalOwner, generation: Long) {
        if (!owner.suspendForFocusLoss(generation)) return
        clearPresentation(owner)
    }

    fun resumeForEditing(owner: ThreadComposerSuggestionPortalOwner, generation: Long): Long =
        owner.resumeForEditing(generation)

    fun retireForEditingContinuation(owner: ThreadComposerSuggestionPortalOwner, generation: Long): Long {
        val nextGeneration = resumeForEditing(owner, generation)
        clearPresentation(owner)
        return nextGeneration
    }

    fun acceptsEditingContinuation(owner: ThreadComposerSuggestionPortalOwner, generation: Long): Boolean =
        owner.accepts(generation)

    fun release(owner: ThreadComposerSuggestionPortalOwner) {
        owner.release()
        clearPresentation(owner)
    }

    private fun clearPresentation(owner: ThreadComposerSuggestionPortalOwner) {
        if (presentation?.owner === owner) presentation = null
    }
}

/**
 * Retires both suggestion visibility owners in the same focus-loss callback.
 *
 * iOS can publish the native editor blur before the child composition that owns `focused`
 * reaches its next SideEffect. Suspending this exact owner generation clears the lifted portal
 * and rejects delayed publication from the retired composition.
 */
internal fun dismissThreadComposerSuggestionsForFocusLoss(
    portalState: ThreadComposerSuggestionPortalState?,
    owner: ThreadComposerSuggestionPortalOwner,
    generation: Long,
    onFocusedChanged: (Boolean) -> Unit
) {
    if (portalState == null) {
        owner.suspendForFocusLoss(generation)
    } else {
        portalState.suspendForFocusLoss(owner, generation)
    }
    onFocusedChanged(false)
}

internal fun resumeThreadComposerSuggestionsForEditing(
    portalState: ThreadComposerSuggestionPortalState?,
    owner: ThreadComposerSuggestionPortalOwner,
    generation: Long,
    onFocusedChanged: (Boolean) -> Unit
): Long {
    val nextGeneration =
        portalState?.resumeForEditing(owner, generation) ?: owner.resumeForEditing(generation)
    onFocusedChanged(true)
    return nextGeneration
}

internal fun continueThreadComposerSuggestionsForEditing(
    portalState: ThreadComposerSuggestionPortalState?,
    owner: ThreadComposerSuggestionPortalOwner,
    generation: Long,
    onFocusedChanged: (Boolean) -> Unit
) {
    val accepted =
        portalState?.acceptsEditingContinuation(owner, generation) ?: owner.accepts(generation)
    if (accepted) {
        onFocusedChanged(true)
    }
}

internal fun hideThreadComposerSuggestionsForEditingContinuation(
    portalState: ThreadComposerSuggestionPortalState?,
    owner: ThreadComposerSuggestionPortalOwner,
    generation: Long,
    onFocusedChanged: (Boolean) -> Unit
): Long {
    val nextGeneration =
        portalState?.retireForEditingContinuation(owner, generation) ?: owner.resumeForEditing(generation)
    onFocusedChanged(false)
    return nextGeneration
}

internal data class ThreadComposerSuggestionPresentation(
    val owner: ThreadComposerSuggestionPortalOwner,
    val generation: Long,
    val anchorResolver: RaftPopoverAnchorResolver,
    val selectionContext: ThreadComposerSuggestionSelectionContext,
    val contentSize: Size,
    val panelState: ThreadComposerSuggestionPanelState,
    val surface: ThreadComposerSurface,
    val memberSuggestions: List<RaftComposerMemberItem>,
    val memberSelectedIndex: Int,
    val memberErrorCode: String?,
    val channelSuggestions: List<RaftComposerChannelItem>,
    val channelSelectedIndex: Int,
    val channelErrorCode: String?,
    val agentStatusResolver: RaftAgentStatusResolver,
    val onDismiss: () -> Unit,
    val onMemberClick: (ThreadComposerSuggestionSelectionContext, RaftComposerMemberItem) -> Unit,
    val onChannelClick: (ThreadComposerSuggestionSelectionContext, RaftComposerChannelItem) -> Unit
)

/** The rows the panel draws, in the order ↑ / ↓ move through; 0 while it shows a status row. */
internal fun ThreadComposerSuggestionPresentation.suggestionRowCount(): Int =
    when (panelState) {
        ThreadComposerSuggestionPanelState.MemberItems ->
            memberSuggestions.composerMemberSuggestionRowCount(surface.memberSuggestionHeadersVisible)
        ThreadComposerSuggestionPanelState.ChannelItems -> channelSuggestions.size
        else -> 0
    }

/** Inserts the row at [index] (clamped to the rows drawn) the way a click on that row does. */
internal fun ThreadComposerSuggestionPresentation.pickSuggestionRow(index: Int) {
    when (panelState) {
        ThreadComposerSuggestionPanelState.MemberItems ->
            memberSuggestions
                .composerMemberSuggestionCandidateAt(index, groupByMentionChannel = surface.memberSuggestionHeadersVisible)
                ?.let { member -> onMemberClick(selectionContext, member) }
        ThreadComposerSuggestionPanelState.ChannelItems ->
            channelSuggestions
                .getOrNull(threadComposerSuggestionSelectedIndex(index, channelSuggestions.size))
                ?.let { channel -> onChannelClick(selectionContext, channel) }
        else -> Unit
    }
}

internal val LocalThreadComposerSuggestionPortal =
    compositionLocalOf<ThreadComposerSuggestionPortalState?> { null }

@Composable
internal fun ThreadComposerSuggestionPortalHost(
    portalState: ThreadComposerSuggestionPortalState
) {
    val presentation = portalState.presentation ?: return
    val anchor = presentation.anchorResolver.resolveCurrentPlacement() ?: return
    val density = LocalDensity.current
    val panelWidth = with(density) { presentation.contentSize.width.toDp() }
    val panelHeight = with(density) { presentation.contentSize.height.toDp() }
    val viewportGapPx = with(density) { RaftFloatingDefaultViewportGap.dp.toPx() }
    val popoverGapPx = with(density) { ComposerSuggestionPopoverGap.toPx() }
    val currentOnDismiss by rememberUpdatedState(presentation.onDismiss)
    RaftAnchoredPopover(
        anchor = anchor,
        contentSize = presentation.contentSize,
        onDismiss = currentOnDismiss,
        viewportGap = viewportGapPx,
        verticalOffset = popoverGapPx,
        verticalOffsetAbove = popoverGapPx,
        verticalPlacement = RaftFloatingVerticalPlacement.Above,
        dismissActivationDelayMillis = RaftFloatingOverlayClickTriggeredDismissDelayMillis,
        // Suggestions are part of the active composer, not a modal menu. The shared focus host
        // already dismisses them when a real outside target takes focus; a full-screen dismiss
        // barrier would instead consume taps meant for the editor and attachment controls.
        outsidePointerMode = ThreadComposerSuggestionOutsidePointerMode
    ) {
        Box(
            modifier =
                Modifier
                    .width(panelWidth)
                    .height(panelHeight)
                    .retainInputFocusForInteractions()
                    // A tap between suggestions stays in the panel instead of reaching the
                    // composer under it. The sink takes no focus, so the editor keeps it.
                    .raftTapSink()
        ) {
            ComposerSuggestionPanelContent(
                panelState = presentation.panelState,
                surface = presentation.surface,
                memberSuggestions = presentation.memberSuggestions,
                memberSelectedIndex = presentation.memberSelectedIndex,
                memberErrorCode = presentation.memberErrorCode,
                channelSuggestions = presentation.channelSuggestions,
                channelSelectedIndex = presentation.channelSelectedIndex,
                channelErrorCode = presentation.channelErrorCode,
                agentStatusResolver = presentation.agentStatusResolver,
                onMemberClick = { member ->
                    presentation.onMemberClick(presentation.selectionContext, member)
                },
                onChannelClick = { channel ->
                    presentation.onChannelClick(presentation.selectionContext, channel)
                }
            )
        }
    }
}
private val threadComposerContentPayloadKeys =
    setOf(
        "placeholder",
        "enabled",
        "attachmentActionsEnabled",
        "originalImageOptionEnabled",
        "originalImage",
        "showAsTaskToggle",
        "composerMode",
        "statusLabel",
        "pendingAttachments",
        "pendingMentionActions",
        "unresolvedMentionHandles",
        "deliveryWarnings",
        "mentionActionNoticeTitle",
        "mentionActionNotice",
        "mentionActionStates",
        "removingMentionActionIds",
        "executingMentionActionStates",
        "memberSuggestions",
        "channelSuggestions",
        "hookLabels"
    )

@Serializable
internal data class RaftThreadComposerPayload(
    val instanceId: String = "",
    val seedText: String = "",
    val seedAsTask: Boolean = false,
    val syncNonce: Int = 0,
    @kotlinx.serialization.Transient val editorCommand: ThreadComposerEditorCommand? = null,
    val focusRequestNonce: Int = 0,
    @kotlinx.serialization.Transient
    val focusRequestMeta: ThreadComposerFocusRequestMeta = ThreadComposerFocusRequestMeta(),
    val placeholder: String = "Message",
    val enabled: Boolean = true,
    val attachmentActionsEnabled: Boolean = true,
    /** Whether this host surface owns the image policy checkbox. */
    val originalImageOptionEnabled: Boolean = true,
    /**
     * Session-only preference for image attachments.  The draft persistence slice deliberately
     * does not serialize this value; a new composer starts with compressed images by default.
     */
    val originalImage: Boolean = false,
    /** The server and this device compress videos, so a draft video offers "Send original". */
    @Transient val originalVideoAvailable: Boolean = false,
    @Transient val originalVideo: ThreadComposerOriginalVideo? = null,
    val showAsTaskToggle: Boolean = true,
    val composerMode: String = "idle",
    val statusLabel: String? = null,
    val pendingAttachments: List<RaftPendingAttachmentItem> = emptyList(),
    val pendingMentionActions: List<RaftPendingMentionActionItem> = emptyList(),
    /** The last send's `unresolvedMentionHandles` (the "Not notified" banner); empty: none. */
    val unresolvedMentionHandles: List<String> = emptyList(),
    /** The last send's `deliveryWarnings` (the DM agent delivery warning banner); empty: none. */
    val deliveryWarnings: List<RaftMessageDeliveryWarning> = emptyList(),
    val mentionActionNoticeTitle: String? = null,
    val mentionActionNotice: String? = null,
    val mentionActionStates: Map<String, String> = emptyMap(),
    val removingMentionActionIds: List<String> = emptyList(),
    val executingMentionActionIds: List<String> = emptyList(),
    val executingMentionActionStates: Map<String, String> = emptyMap(),
    val memberSuggestions: List<RaftComposerMemberItem> = emptyList(),
    val channelSuggestions: List<RaftComposerChannelItem> = emptyList(),
    val suggestionsOpen: Boolean = false,
    val surfaceKind: String = RaftThreadSurfaceKind.Channel,
    val mentionChannelId: String? = null,
    val parentMessageId: String? = null,
    val streamChannelId: String? = null,
    val hookLabels: List<String> = emptyList()
)

@Serializable
internal data class WireThreadComposerLaunchPayload(
    val instanceId: String = "",
    val seedText: String = "",
    val seedAsTask: Boolean = false,
    val syncNonce: Int = 0,
    val focusRequestNonce: Int = 0,
    val surfaceKind: String = RaftThreadSurfaceKind.Channel,
    val mentionChannelId: String? = null,
    val parentMessageId: String? = null,
    val streamChannelId: String? = null
)

internal data class ThreadComposerSurface(
    val kind: String = RaftThreadSurfaceKind.Channel,
    val channelId: String,
    val streamChannelId: String? = null,
    val parentChannelId: String? = null,
    val parentMessageId: String? = null,
    val mentionChannelId: String? = null,
    val jointChannelId: String? = null,
    val mentionChannelLabel: String? = null,
    val memberSuggestionHeadersVisible: Boolean = kind != RaftThreadSurfaceKind.DirectMessage,
    val showTaskButton: Boolean = true,
    /** False under task v2 outside a channel or a DM: nothing this composer sends is a task ([withTaskV2]). */
    val sendsAsTask: Boolean = true,
    /**
     * The personal assistant's DM in its panel: the conversation the panel was opened from, a chip
     * above this composer whose token rides on the next message (ThreadAssistantContext.kt).
     */
    val assistantContext: build.raft.app.assistant.ThreadAssistantContextAttachment? = null
) {
    val sendChannelId: String?
        get() = streamChannelId?.takeIf { it.isNotBlank() } ?: channelId.takeIf { it.isNotBlank() }

    /** Conversation identity for composer expansion: switching channels or threads starts collapsed. */
    val expandConversationKey: String
        get() =
            buildString {
                append(sendChannelId ?: channelId)
                parentMessageId?.takeIf { it.isNotBlank() }?.let {
                    append(':')
                    append(it)
                }
            }

    val mentionScopeChannelId: String?
        get() =
            mentionChannelId?.takeIf { it.isNotBlank() }
                ?: parentChannelId?.takeIf { it.isNotBlank() }
                ?: streamChannelId?.takeIf { it.isNotBlank() }
                ?: channelId.takeIf { it.isNotBlank() }
}

/**
 * Task v2 (web ChatPanel `showTaskButton={supportsChannelTasks && allowTasks}` since slock #13996,
 * 2026-11-11): a channel's or a DM's composer keeps "As task"; the message stays an ordinary
 * message and the server creates the task from it ("created from this message"). Every other
 * surface (a reply thread, a task's conversation) has no "As task" under task v2.
 */
internal fun ThreadComposerSurface.withTaskV2(): ThreadComposerSurface =
    when {
        kind == RaftThreadSurfaceKind.Channel || kind == RaftThreadSurfaceKind.DirectMessage -> this
        else -> copy(showTaskButton = false, sendsAsTask = false)
    }

/** The conversation a composer belongs to, for its open focus request: null until its send target is known. */
internal fun ThreadComposerSurface.composerAutofocusConversationKey(): String? =
    threadComposerDraftKey()?.let { "$kind|$it" }

internal fun ThreadComposerSurface.threadComposerDraftKey(): String? {
    val sendTarget = sendChannelId?.takeIf { it.isNotBlank() } ?: return null
    val normalizedJoint = jointChannelId?.trim()?.takeIf { it.isNotBlank() }
    return buildList {
        add("send" to sendTarget)
        add("parent" to parentMessageId.orEmpty())
        add("mention" to mentionScopeChannelId.orEmpty())
        if (normalizedJoint != null) {
            add("joint" to normalizedJoint)
        }
    }.joinToString(separator = "|") { (name, value) ->
        "$name=${value.threadComposerDraftKeyPart()}"
    }
}

private fun String.threadComposerDraftKeyPart(): String =
    if (isBlank()) {
        "_"
    } else {
        replace("%", "%25")
            .replace("|", "%7C")
            .replace("=", "%3D")
    }

internal data class ThreadComposerUiState(
    val instanceId: String = "",
    val seedText: String = "",
    val seedAsTask: Boolean = false,
    val syncNonce: Int = 0,
    val editorCommand: ThreadComposerEditorCommand? = null,
    val focusRequestNonce: Int = 0,
    val focusRequestMeta: ThreadComposerFocusRequestMeta = ThreadComposerFocusRequestMeta(),
    val placeholder: String = "Message",
    val enabled: Boolean = true,
    val attachmentActionsEnabled: Boolean = true,
    val originalImageOptionEnabled: Boolean = true,
    /**
     * Whether this host owns the tray's order (the chat composer's draft store does): its tiles
     * then reorder by drag and Move left / Move right. A host that keeps its own attachment list
     * (Hands feedback, a task's composer) leaves it off, so a drag can't show an order it never
     * applies. Not on [RaftThreadComposerPayload]: a payload host passes it to ThreadComposerContent.
     */
    val attachmentReorderEnabled: Boolean = true,
    val originalImage: Boolean = false,
    /** The toolbar's "Send original" box; null: not shown. */
    val originalVideo: ThreadComposerOriginalVideo? = null,
    val composerMode: String = "idle",
    val statusLabel: String? = null,
    val pendingAttachments: List<RaftPendingAttachmentItem> = emptyList(),
    val pendingMentionActions: List<RaftPendingMentionActionItem> = emptyList(),
    /** Server/channel roster lookup for naming pending mention targets as sent messages do. */
    val pendingMentionTargets: PendingMentionTargetMap = PendingMentionTargetMap.Empty,
    /** The last send's `unresolvedMentionHandles` (the "Not notified" banner); empty: none. */
    val unresolvedMentionHandles: List<String> = emptyList(),
    /** The last send's `deliveryWarnings` (the DM agent delivery warning banner); empty: none. */
    val deliveryWarnings: List<RaftMessageDeliveryWarning> = emptyList(),
    val mentionActionNoticeTitle: String? = null,
    val mentionActionNotice: String? = null,
    val mentionActionStates: Map<String, String> = emptyMap(),
    val removingMentionActionIds: List<String> = emptyList(),
    val executingMentionActionIds: List<String> = emptyList(),
    val executingMentionActionStates: Map<String, String> = emptyMap(),
    val memberSuggestions: List<RaftComposerMemberItem> = emptyList(),
    val memberSuggestionsStatus: SharedMembersLoadStatus = SharedMembersLoadStatus.Idle,
    val memberSuggestionsErrorCode: String? = null,
    val channelSuggestions: List<RaftComposerChannelItem> = emptyList(),
    val channelSuggestionsStatus: SharedMembersLoadStatus = SharedMembersLoadStatus.Idle,
    val channelSuggestionsErrorCode: String? = null,
    val suggestionsEnabled: Boolean = true,
    val suggestionsOpen: Boolean = false,
    val hookLabels: List<String> = emptyList(),
    val structuredMentionNames: List<String> = emptyList(),
    val structuredMentions: List<build.raft.app.data.ThreadSendMessageMention> = emptyList(),
    val mentionNicknamesConfig: ThreadComposerMentionNicknamesConfig? = null,
)

internal enum class ThreadComposerEditorCommandKind {
    Clear,
    Replace,
}

internal data class ThreadComposerEditorCommand(
    val id: Int,
    val kind: ThreadComposerEditorCommandKind,
    val text: String = "",
    val asTask: Boolean = false,
    val expectedText: String? = null,
    val expectedAsTask: Boolean? = null,
    /**
     * The edit a [ThreadComposerEditorCommandKind.Replace] stands for, when it is an edit of the
     * draft (a mention, a quote) rather than a whole new draft. A command held back during an IME
     * composition re-applies this edit to the text the composition committed; a whole-draft
     * Replace (null here) is instead re-checked against [expectedText] and dropped if the user
     * typed.
     */
    val edit: ThreadComposerDraftEdit? = null,
)

internal sealed interface ThreadComposerDraftEdit {
    val logKind: ThreadComposerProgrammaticEditKind

    fun applyTo(text: String): String

    data class InsertMention(val handle: String) : ThreadComposerDraftEdit {
        override val logKind: ThreadComposerProgrammaticEditKind get() = ThreadComposerProgrammaticEditKind.Mention

        override fun applyTo(text: String): String = text.withInsertedThreadMention(handle)
    }

    data class AppendQuote(val quote: String) : ThreadComposerDraftEdit {
        override val logKind: ThreadComposerProgrammaticEditKind get() = ThreadComposerProgrammaticEditKind.Quote

        override fun applyTo(text: String): String = appendThreadQuoteToComposer(text, quote)
    }
}

/** The `kind=` of a `composer_programmatic_edit` diagnostics line. */
internal enum class ThreadComposerProgrammaticEditKind(val wire: String) {
    Replace("replace"),
    Clear("clear"),
    Mention("mention"),
    Quote("quote"),
    Suggestion("suggestion"),
    Token("token"),
    SendSnapshot("sendSnapshot"),
}

/**
 * Always-on diagnostics for edits the app (not the IME) makes to the composer text: which kind,
 * whether an IME composition (marked text) was open, and whether the edit was held back until it
 * ended. Never the text. Goes to the same bridge-free channel as `bridge.log`.
 */
internal object ThreadComposerProgrammaticEditLog {
    var sink: (String) -> Unit = { raftLogInfo(BridgeModule.BRIDGE_LOG_TAG, it) }

    fun record(kind: ThreadComposerProgrammaticEditKind, composing: Boolean, deferred: Boolean) {
        sink("composer_programmatic_edit kind=${kind.wire} composing=$composing deferred=$deferred")
    }
}

private val ThreadComposerEditorCommand.logKind: ThreadComposerProgrammaticEditKind
    get() =
        when {
            kind == ThreadComposerEditorCommandKind.Clear -> ThreadComposerProgrammaticEditKind.Clear
            else -> edit?.logKind ?: ThreadComposerProgrammaticEditKind.Replace
        }

internal fun shouldApplyThreadComposerEditorCommand(
    localText: String,
    localAsTask: Boolean,
    command: ThreadComposerEditorCommand,
): Boolean =
    (command.expectedText == null || command.expectedText == localText) &&
        (command.expectedAsTask == null || command.expectedAsTask == localAsTask)

internal enum class ThreadComposerEditorCommandOutcome {
    Applied,
    Stale,
    AlreadyHandled,
    /** Held back while an IME composition is open; see [ThreadComposerEditorOwner.applyDeferredCommands]. */
    Deferred,
}

internal fun acceptThreadComposerEditorSessionUiEvent(
    sourceSessionId: Long,
    isActiveSession: (Long) -> Boolean,
    onAccepted: () -> Unit,
): Boolean {
    if (!isActiveSession(sourceSessionId)) return false
    onAccepted()
    return true
}

internal enum class ThreadComposerFocusRequestKeyboardMode {
    /** Explicitly focus the composer and raise the soft keyboard (Mention, Quote, keyboard handoff return). */
    RaiseKeyboard,

    /** Keep an already-open keyboard across a clear without raising a dismissed keyboard (Send). */
    KeepOpenKeyboardOnly,

    /** Move keyboard focus only without calling `softwareKeyboardController.show()` (deferred system requests). */
    FocusOnly,
}

internal const val ThreadComposerCardTestTag = "thread_composer_card"

internal data class ThreadComposerFocusTargetKey(
    val instanceId: String,
)

internal data class ThreadComposerFocusRequestMeta(
    val source: RaftFocusRequestSource = RaftFocusRequestSource.User("composer_request"),
    val keyboardMode: ThreadComposerFocusRequestKeyboardMode = ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard,
    val deferredTicket: RaftFocusTicket? = null,
) {
    val showsKeyboard: Boolean
        get() = keyboardMode == ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard
}

internal data class ThreadComposerSessionFocusRestorePlan(
    val requestFocus: Boolean,
    val showKeyboard: Boolean,
)

internal fun threadComposerSessionFocusRestorePlan(
    explicitFocusRequest: Boolean,
    editorSessionReplaced: Boolean,
    editorFocused: Boolean,
    keyboardInsetDp: Float,
    explicitRequestShowsKeyboard: Boolean = true,
    explicitKeyboardMode: ThreadComposerFocusRequestKeyboardMode =
        if (explicitRequestShowsKeyboard) {
            ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard
        } else {
            ThreadComposerFocusRequestKeyboardMode.KeepOpenKeyboardOnly
        },
): ThreadComposerSessionFocusRestorePlan {
    val keyboardVisible = keyboardInsetDp > 0f
    val transferVisibleEditor = editorSessionReplaced && editorFocused && keyboardVisible
    // A keep-only request (Send) holds an open keyboard across the clear but never raises a
    // keyboard the user has put away. A FocusOnly request (e.g. deferred post-image-edit focus)
    // moves keyboard focus without raising the IME.
    val explicitRaises =
        explicitFocusRequest && explicitKeyboardMode == ThreadComposerFocusRequestKeyboardMode.RaiseKeyboard
    val explicitKeeps =
        explicitFocusRequest &&
            explicitKeyboardMode == ThreadComposerFocusRequestKeyboardMode.KeepOpenKeyboardOnly &&
            keyboardVisible
    val explicitFocusOnly =
        explicitFocusRequest && explicitKeyboardMode == ThreadComposerFocusRequestKeyboardMode.FocusOnly
    return ThreadComposerSessionFocusRestorePlan(
        requestFocus = explicitRaises || explicitKeeps || explicitFocusOnly || transferVisibleEditor,
        showKeyboard = explicitRaises || explicitKeeps || transferVisibleEditor,
    )
}

internal fun dispatchThreadComposerHostKeyboardInset(
    nextInsetDp: Float,
    onKeyboardHeightChange: (Float) -> Unit,
): Float {
    val nextInset = nextInsetDp.coerceAtLeast(0f)
    onKeyboardHeightChange(nextInset)
    return nextInset
}

internal data class ThreadComposerTextSnapshot(
    val text: String,
    val selection: TextRange,
    val composition: TextRange?,
)

private fun TextRange.coercedToLength(length: Int): TextRange =
    TextRange(start.coerceIn(0, length), end.coerceIn(0, length))

private fun textContentEquals(a: CharSequence, b: CharSequence): Boolean {
    if (a.length != b.length) return false
    for (i in a.indices) if (a[i] != b[i]) return false
    return true
}

/**
 * Single-source native [TextFieldState] owner for [ThreadComposerContent] and its feedback
 * composer hosts.
 *
 * The native [BasicTextField] edits [textFieldState] directly with zero controlled
 * `TextFieldValue` / `onValueChange` round-trip bridge and zero legacy zero-selection repair.
 * Deliberate programmatic edits (Send clear, suggestion insert, draft restore, quote append)
 * mutate [textFieldState] explicitly via [TextFieldState.edit], while draft persistence and
 * autocomplete observe [textFieldState] strictly one-way.
 */
@Stable
internal class ThreadComposerEditorOwner(
    seedText: String,
    seedAsTask: Boolean,
    val textFieldState: TextFieldState =
        TextFieldState(
            initialText = seedText,
            initialSelection = TextRange(seedText.length),
        ),
) {
    var asTask by mutableStateOf(seedAsTask)
        private set
    var handledCommandId by mutableStateOf(0)
        private set
    var editorSessionId by mutableStateOf(1L)
        private set

    /**
     * Last text value already synced with the host draft store (initial seed, applied store
     * command, or emitted `"change"`). Prevents one-way `snapshotFlow` observation from echoing
     * store-originated commands back as user `"change"` events.
     */
    var lastPublishedText: String = textFieldState.text.toString()
        private set

    /**
     * Last snapshot produced at mount or by a programmatic edit, so the one-way `snapshotFlow`
     * observer distinguishes user typing / cursor movement from programmatic mutations.
     */
    var lastObservedSnapshot: ThreadComposerTextSnapshot = currentSnapshot()
        private set

    val text: String
        get() = textFieldState.text.toString()

    val selection: TextRange
        get() = textFieldState.selection

    val composition: TextRange?
        get() = textFieldState.composition

    val value: TextFieldValue
        get() = textFieldState.toRaftTextFieldValue()

    fun currentSnapshot(): ThreadComposerTextSnapshot =
        ThreadComposerTextSnapshot(
            text = textFieldState.text.toString(),
            selection = textFieldState.selection,
            composition = textFieldState.composition,
        )

    fun isActiveSession(sourceSessionId: Long): Boolean =
        sourceSessionId == editorSessionId

    fun acceptAsTask(sourceSessionId: Long, next: Boolean): Boolean {
        if (!isActiveSession(sourceSessionId)) return false
        asTask = next
        return true
    }

    fun markObserved(
        snapshot: ThreadComposerTextSnapshot = currentSnapshot(),
        publishedText: String? = null,
    ) {
        lastObservedSnapshot = snapshot
        if (publishedText != null) {
            lastPublishedText = publishedText
        }
    }

    /**
     * Deliberate programmatic edit of [textFieldState] (suggestion pick, mention insert, token
     * commit, quote serialization, feedback clear/restore). Mutates [textFieldState] directly and
     * places the caret at [cursor] without touching any controlled round-trip bridge.
     */
    fun applyProgrammaticText(
        sourceSessionId: Long,
        nextText: String,
        cursor: Int = nextText.length,
        selectionEnd: Int = cursor,
        publishAsSynced: Boolean = true,
    ): Boolean {
        if (!isActiveSession(sourceSessionId)) return false
        val clampedStart = cursor.coerceIn(0, nextText.length)
        val clampedEnd = selectionEnd.coerceIn(clampedStart, nextText.length)
        textFieldState.edit {
            if (!textContentEquals(asCharSequence(), nextText)) {
                replace(0, length, nextText)
            }
            selection = TextRange(clampedStart, clampedEnd)
        }
        val snapshot = currentSnapshot()
        lastObservedSnapshot = snapshot
        if (publishAsSynced) {
            lastPublishedText = snapshot.text
        }
        return true
    }

    /**
     * Minimal-range programmatic edit (for format toggle & shortcuts, preserving a single undo step)
     * or selection-only caret move when [replaceStart] == [replaceEnd] and [replacement] is empty.
     */
    fun applyProgrammaticRangeEdit(
        sourceSessionId: Long,
        replaceStart: Int,
        replaceEnd: Int,
        replacement: String,
        cursor: Int,
        selectionEnd: Int = cursor,
        publishAsSynced: Boolean = true,
    ): Boolean {
        if (!isActiveSession(sourceSessionId)) return false
        val textMutates = replaceStart != replaceEnd || replacement.isNotEmpty()
        textFieldState.edit {
            if (textMutates) {
                val safeStart = replaceStart.coerceIn(0, length)
                val safeEnd = replaceEnd.coerceIn(safeStart, length)
                replace(safeStart, safeEnd, replacement)
            }
            val clampedStart = cursor.coerceIn(0, length)
            val clampedEnd = selectionEnd.coerceIn(clampedStart, length)
            selection = TextRange(clampedStart, clampedEnd)
        }
        val snapshot = currentSnapshot()
        lastObservedSnapshot = snapshot
        if (textMutates && publishAsSynced) {
            lastPublishedText = snapshot.text
        }
        return true
    }

    /**
     * Action-boundary snapshot for Send: finishes an open IME composition without dropping
     * composing characters or jumping the selection, and returns the committed [TextFieldValue].
     */
    fun finishCompositionForActionBoundary(): TextFieldValue {
        val snapshot = textFieldState.toRaftTextFieldValue()
        if (snapshot.composition != null) {
            textFieldState.edit {
                selection = snapshot.selection.coercedToLength(length)
            }
            lastObservedSnapshot = currentSnapshot()
        }
        return snapshot.copy(composition = null)
    }

    /**
     * Store commands that arrived while an IME composition was open, in arrival order. Writing a
     * whole new value then would end the composition and commit the raw marked text (Pinyin
     * letters instead of the chosen characters), so they wait for [applyDeferredCommands].
     */
    private val deferredCommands = mutableStateListOf<ThreadComposerEditorCommand>()

    /** True when held commands can be applied now: some are held and no composition is open. */
    val hasDeferredCommandsReady: Boolean
        get() = deferredCommands.isNotEmpty() && textFieldState.composition == null

    fun apply(command: ThreadComposerEditorCommand): ThreadComposerEditorCommandOutcome {
        if (command.id <= handledCommandId) return ThreadComposerEditorCommandOutcome.AlreadyHandled
        handledCommandId = command.id
        val currentText = textFieldState.text.toString()
        if (!shouldApplyThreadComposerEditorCommand(currentText, asTask, command)) {
            return ThreadComposerEditorCommandOutcome.Stale
        }
        val composing = textFieldState.composition != null
        // Clear (Send) is immediate: the send already took the committed and composing text.
        if (composing && command.kind != ThreadComposerEditorCommandKind.Clear) {
            deferredCommands += command
            ThreadComposerProgrammaticEditLog.record(command.logKind, composing = true, deferred = true)
            return ThreadComposerEditorCommandOutcome.Deferred
        }
        ThreadComposerProgrammaticEditLog.record(command.logKind, composing = composing, deferred = false)
        if (command.kind == ThreadComposerEditorCommandKind.Clear) {
            // The draft these were edits of has been sent.
            deferredCommands.clear()
            editorSessionId += 1
        }
        writeCommandText(command, if (command.kind == ThreadComposerEditorCommandKind.Clear) "" else command.text)
        return ThreadComposerEditorCommandOutcome.Applied
    }

    /**
     * Applies the commands [apply] held back, once the composition has ended, against the text it
     * committed: a mention or quote is re-applied to that text; a whole-draft Replace still needs
     * the text it expected and is dropped if the user typed. Returns null when nothing was
     * applied or dropped (nothing held, or a composition is still open), else whether any held
     * command was applied.
     */
    fun applyDeferredCommands(): Boolean? {
        if (!hasDeferredCommandsReady) return null
        val held = deferredCommands.toList()
        deferredCommands.clear()
        var applied = false
        for (command in held) {
            val currentText = textFieldState.text.toString()
            val edit = command.edit
            val nextText =
                when {
                    command.expectedAsTask != null && command.expectedAsTask != asTask -> null
                    edit != null -> edit.applyTo(currentText)
                    shouldApplyThreadComposerEditorCommand(currentText, asTask, command) -> command.text
                    else -> null
                } ?: continue
            writeCommandText(command, nextText)
            applied = true
        }
        if (!applied) {
            // The caller reports staleEditorCommandIgnored with the live committed text, so mark
            // it published to avoid a redundant trailing "change" event from snapshotFlow.
            val snapshot = currentSnapshot()
            markObserved(snapshot, publishedText = snapshot.text)
        }
        return applied
    }

    private fun writeCommandText(command: ThreadComposerEditorCommand, nextText: String) {
        asTask = if (command.kind == ThreadComposerEditorCommandKind.Clear) false else command.asTask
        val currentText = textFieldState.text.toString()
        val shouldMutateState =
            if (command.kind == ThreadComposerEditorCommandKind.Clear) {
                currentText.isNotEmpty() || textFieldState.selection != TextRange.Zero || textFieldState.composition != null
            } else {
                // Only touch TextFieldState when the text actually changes so a same-text command
                // (e.g. asTask-only update or redundant hydrate) never bounces a mid-sentence caret.
                nextText != currentText
            }
        if (shouldMutateState) {
            val nextSelection =
                if (command.kind == ThreadComposerEditorCommandKind.Clear) {
                    TextRange.Zero
                } else {
                    TextRange(nextText.length)
                }
            textFieldState.edit {
                if (!textContentEquals(asCharSequence(), nextText)) {
                    replace(0, length, nextText)
                }
                selection = nextSelection
            }
        }
        val snapshot = currentSnapshot()
        lastObservedSnapshot = snapshot
        lastPublishedText = snapshot.text
    }
}

/**
 * Runs the store's [ThreadComposerEditorCommand]s against [owner]: each new command once, and the
 * commands the owner held back during an IME composition as soon as it ends. A held command that
 * changes the text reports it as a `change` (the store's draft must follow the editor); one that
 * was dropped reports `staleEditorCommandIgnored`, as a stale command does.
 */
@Composable
internal fun ThreadComposerEditorCommandEffects(
    instanceId: String,
    command: ThreadComposerEditorCommand?,
    owner: ThreadComposerEditorOwner,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
) {
    val currentOnEvent by rememberUpdatedState(onEvent)
    LaunchedEffect(instanceId, command?.id) {
        command ?: return@LaunchedEffect
        if (owner.apply(command) == ThreadComposerEditorCommandOutcome.Stale) {
            currentOnEvent("staleEditorCommandIgnored", owner.text, owner.asTask, null)
        }
    }
    LaunchedEffect(instanceId, owner) {
        snapshotFlow { owner.hasDeferredCommandsReady }.collect { ready ->
            if (!ready) return@collect
            val applied = owner.applyDeferredCommands() ?: return@collect
            currentOnEvent(if (applied) "change" else "staleEditorCommandIgnored", owner.text, owner.asTask, null)
        }
    }
}

internal data class ThreadComposerSendRequest(
    val editorSessionId: Long,
    val value: TextFieldValue,
    val asTask: Boolean,
    val optimisticResolvedQuotes: Map<String, build.raft.app.model.ResolvedInlineQuote>? = null,
)

internal enum class ThreadComposerSendAdmission {
    Started,
    Deferred,
    Rejected,
}

internal data class ThreadComposerInsertMentionRequest(
    val nonce: Int,
    val handle: String,
    /**
     * The author's structured mention (web `senderMentionInsert` carries `{ type, id, name }`), picked
     * like a suggestion once the `@handle` is in the text. Null: the token stays name-resolved.
     */
    val mention: build.raft.app.data.ThreadSendMessageMention? = null
)

internal enum class ThreadComposerSuggestionPanelState {
    Hidden,
    MemberItems,
    MemberLoading,
    MemberEmpty,
    MemberError,
    ChannelItems,
    ChannelLoading,
    ChannelEmpty,
    ChannelError
}

internal enum class ThreadComposerSuggestionRefreshRequest {
    Member,
    Channel
}

internal enum class ThreadComposerEnterAction {
    AcceptMemberSuggestion,
    AcceptChannelSuggestion,
    CommitSuggestionToken,
    Send,
    Noop
}

internal enum class ThreadComposerSuggestionSelectionMove {
    Up,
    Down
}

internal fun threadComposerSuggestionSelectedIndex(
    selectedIndex: Int,
    itemCount: Int
): Int =
    if (itemCount <= 0) {
        0
    } else {
        selectedIndex.coerceIn(0, itemCount - 1)
    }

internal fun threadComposerSuggestionSelectedIndexAfterMove(
    selectedIndex: Int,
    itemCount: Int,
    move: ThreadComposerSuggestionSelectionMove
): Int {
    if (itemCount <= 0) return 0
    val current = threadComposerSuggestionSelectedIndex(selectedIndex, itemCount)
    return when (move) {
        ThreadComposerSuggestionSelectionMove.Up ->
            if (current == 0) itemCount - 1 else current - 1
        ThreadComposerSuggestionSelectionMove.Down ->
            if (current == itemCount - 1) 0 else current + 1
    }
}

/**
 * Only a hardware Enter defers to an open IME composition (Enter commits the conversion). The soft
 * keyboard's Send key always acts: Gboard keeps the Latin word being typed in composition, so
 * gating it would make Send a no-op; the Send snapshot reader commits the composition instead
 * (raftWithFinishedComposition).
 */
internal fun threadComposerEnterDeferredByComposition(
    fromHardwareEnter: Boolean,
    composition: TextRange?,
): Boolean = fromHardwareEnter && composition != null

internal fun threadComposerEnterAction(
    trigger: RaftComposerSuggestionTrigger,
    panelState: ThreadComposerSuggestionPanelState,
    memberCount: Int,
    channelCount: Int,
    canSend: Boolean,
    isImeComposing: Boolean
): ThreadComposerEnterAction {
    if (isImeComposing) return ThreadComposerEnterAction.Noop
    return when (trigger) {
        is RaftComposerSuggestionTrigger.MemberTrigger ->
            when (panelState) {
                ThreadComposerSuggestionPanelState.MemberItems ->
                    if (memberCount > 0) ThreadComposerEnterAction.AcceptMemberSuggestion else ThreadComposerEnterAction.CommitSuggestionToken
                ThreadComposerSuggestionPanelState.MemberLoading,
                ThreadComposerSuggestionPanelState.MemberEmpty,
                ThreadComposerSuggestionPanelState.MemberError ->
                    ThreadComposerEnterAction.CommitSuggestionToken
                else ->
                    if (canSend) ThreadComposerEnterAction.Send else ThreadComposerEnterAction.Noop
            }

        is RaftComposerSuggestionTrigger.ChannelTrigger ->
            when (panelState) {
                ThreadComposerSuggestionPanelState.ChannelItems ->
                    if (channelCount > 0) ThreadComposerEnterAction.AcceptChannelSuggestion else ThreadComposerEnterAction.CommitSuggestionToken
                ThreadComposerSuggestionPanelState.ChannelLoading,
                ThreadComposerSuggestionPanelState.ChannelEmpty,
                ThreadComposerSuggestionPanelState.ChannelError ->
                    ThreadComposerEnterAction.CommitSuggestionToken
                else ->
                    if (canSend) ThreadComposerEnterAction.Send else ThreadComposerEnterAction.Noop
            }

        RaftComposerSuggestionTrigger.None ->
            if (canSend) ThreadComposerEnterAction.Send else ThreadComposerEnterAction.Noop
    }
}

/**
 * Only the "return key sends" preference decides whether the editor claims an IME action.
 *
 * A visible suggestion panel used to raise the action too, so Enter could accept a candidate even
 * in newline mode. Device measurement showed that leaves the editor permanently broken: the action
 * is pushed down when the panel opens, nothing withdraws it when the panel closes (Kuikly re-sends
 * returnKeyType only for single-line fields), and the stale Send then swallows Enter entirely —
 * no newline, no send — until the page is re-entered. Users would experience it as "this box
 * sometimes won't break lines" with no connection to having typed an @.
 *
 * Never raising the action in newline mode is how 1.9 behaved and is what the current contract
 * asks for: newline mode inserts a newline, suggestions are accepted by tapping them. A hardware
 * keyboard's Enter or Tab on a list that shows rows is the list's in both modes, as on the web
 * ([threadComposerSuggestionKeys]); that is a key handler and never touches the IME action.
 *
 * The underlying defect is avoided here, not repaired: Kuikly still re-sends returnKeyType only
 * for single-line fields, so on a multi-line editor an action that goes down never comes back up.
 * Anything that changes this editor's imeAction *while it is mounted* re-enters that state and
 * reproduces the swallowed Enter — with no exception, no failing test, and nothing visible short
 * of reading imeOptions on a device. Returning a value that can vary during the editor's lifetime
 * is what makes this function dangerous, which is why it now depends on the preference alone.
 */
internal fun threadComposerUsesImeAction(
    composerSendKeyEnabled: Boolean,
    @Suppress("UNUSED_PARAMETER") panelState: ThreadComposerSuggestionPanelState,
    @Suppress("UNUSED_PARAMETER") memberCount: Int,
    @Suppress("UNUSED_PARAMETER") channelCount: Int
): Boolean = composerSendKeyEnabled

/**
 * Effective IME action request for the composer editor: on a hardware keyboard / Compose desktop,
 * plain Enter sends only in [RaftComposerSendKey.Enter] mode ([RaftComposerSendKey.ModEnter] leaves
 * plain Enter as a newline while ⌘/Ctrl+Enter sends via [RaftHardwareEnterConfig]); on touch-only
 * mobile without a hardware keyboard, the soft-keyboard preference [composerSendKeyEnabled] wins.
 */
internal fun threadComposerEffectiveImeActionRequested(
    hardwareKeyboard: Boolean,
    composerSendKey: RaftComposerSendKey,
    composerSendKeyEnabled: Boolean,
): Boolean =
    if (hardwareKeyboard) {
        composerSendKey == RaftComposerSendKey.Enter
    } else {
        composerSendKeyEnabled
    }

/** Whether this host currently has a desktop or connected hardware keyboard for composer shortcuts. */
@Composable
internal fun rememberRaftComposerHasHardwareKeyboard(): Boolean =
    raftPlatformHasFinePointer() || rememberRaftHardwareKeyboardConnected() || raftPlatformIsiOSAppOnMac()

internal const val ThreadComposerSendKeyHintTestTag = "composer-send-key-hint"
internal const val ThreadComposerExpandToggleTestTag = "composer-expand-toggle"
internal const val ThreadComposerExpandedSurfaceTestTag = "composer-expanded-surface"

/**
 * Effective hardware-keyboard send mode (web `activeSendKey`, slock #16767): while the composer is
 * expanded, Enter always inserts a newline and ⌘/Ctrl+Enter sends for every account.
 */
internal fun threadComposerActiveSendKey(
    expanded: Boolean,
    composerSendKey: RaftComposerSendKey,
): RaftComposerSendKey = if (expanded) RaftComposerSendKey.ModEnter else composerSendKey

/** Height kept for the latest messages strip above an expanded composer (web `h-30` = 120px). */
internal val ThreadComposerExpandedMessageListStripHeight = 120.dp

/**
 * Whether an expandable conversation composer offers Expand / Collapse at [windowWidthDp]
 * (web slock #16670; uses [raftWindowWide] so iPad mini portrait and desktop switch with #307).
 */
internal fun threadComposerCanExpand(
    expandable: Boolean,
    windowWidthDp: Dp,
): Boolean = expandable && raftWindowWide(windowWidthDp)

/**
 * Conversation-scoped expanded state for writing long messages (web `useComposerExpand`, slock #16670):
 * belongs to one conversation column, starts collapsed when switching conversations, and collapses
 * automatically when the viewport narrows below the wide breakpoint ([raftWindowWide]).
 */
@Stable
internal class ThreadComposerExpandState {
    var expandedConversationKey: String? by mutableStateOf(null)
        private set

    fun isExpanded(conversationKey: String, canExpand: Boolean): Boolean =
        canExpand && conversationKey.isNotBlank() && expandedConversationKey == conversationKey

    fun toggle(conversationKey: String, canExpand: Boolean): Boolean {
        if (!canExpand || conversationKey.isBlank()) {
            expandedConversationKey = null
            return false
        }
        val next = if (expandedConversationKey == conversationKey) null else conversationKey
        expandedConversationKey = next
        return next != null
    }

    fun collapse() {
        expandedConversationKey = null
    }
}

/**
 * Provided by conversation hosts ([ThreadRouteScaffold]) that opt into the wide-viewport
 * expandable composer; null in compact dialogs such as `SendPromptDialog` or Forward.
 */
internal val LocalThreadComposerExpandState =
    staticCompositionLocalOf<ThreadComposerExpandState?> { null }

internal fun threadComposerImeAction(composerUsesImeAction: Boolean): ImeAction =
    if (composerUsesImeAction) ImeAction.Send else ImeAction.Default

internal fun threadComposerSuggestionRefreshRequest(
    focused: Boolean,
    trigger: RaftComposerSuggestionTrigger
): ThreadComposerSuggestionRefreshRequest? {
    if (!focused) return null
    return when (trigger) {
        is RaftComposerSuggestionTrigger.MemberTrigger -> ThreadComposerSuggestionRefreshRequest.Member
        is RaftComposerSuggestionTrigger.ChannelTrigger -> ThreadComposerSuggestionRefreshRequest.Channel
        RaftComposerSuggestionTrigger.None -> null
    }
}

internal fun threadComposerEffectiveSuggestionStatus(
    triggerActive: Boolean,
    rankingReady: Boolean,
    usesImmediateSuggestions: Boolean,
    sourceStatus: SharedMembersLoadStatus
): SharedMembersLoadStatus {
    if (!triggerActive || rankingReady || usesImmediateSuggestions) return sourceStatus
    return when (sourceStatus) {
        SharedMembersLoadStatus.InFlight,
        SharedMembersLoadStatus.Loaded -> SharedMembersLoadStatus.InFlight
        else -> sourceStatus
    }
}

internal fun threadComposerSuggestionPanelState(
    focused: Boolean,
    trigger: RaftComposerSuggestionTrigger,
    memberCount: Int,
    memberStatus: SharedMembersLoadStatus,
    channelCount: Int,
    channelStatus: SharedMembersLoadStatus
): ThreadComposerSuggestionPanelState {
    if (!focused) return ThreadComposerSuggestionPanelState.Hidden
    return when (trigger) {
        is RaftComposerSuggestionTrigger.MemberTrigger ->
            when {
                memberCount > 0 -> ThreadComposerSuggestionPanelState.MemberItems
                memberStatus == SharedMembersLoadStatus.Error -> ThreadComposerSuggestionPanelState.MemberError
                memberStatus == SharedMembersLoadStatus.InFlight -> ThreadComposerSuggestionPanelState.MemberLoading
                memberStatus == SharedMembersLoadStatus.Loaded -> ThreadComposerSuggestionPanelState.MemberEmpty
                else -> ThreadComposerSuggestionPanelState.MemberEmpty
            }

        is RaftComposerSuggestionTrigger.ChannelTrigger ->
            when {
                channelCount > 0 -> ThreadComposerSuggestionPanelState.ChannelItems
                channelStatus == SharedMembersLoadStatus.Error -> ThreadComposerSuggestionPanelState.ChannelError
                channelStatus == SharedMembersLoadStatus.InFlight -> ThreadComposerSuggestionPanelState.ChannelLoading
                channelStatus == SharedMembersLoadStatus.Loaded -> ThreadComposerSuggestionPanelState.ChannelEmpty
                else -> ThreadComposerSuggestionPanelState.ChannelEmpty
            }

        RaftComposerSuggestionTrigger.None -> ThreadComposerSuggestionPanelState.Hidden
    }
}

internal fun <T> threadComposerRenderedSuggestions(
    loadedSuggestions: List<T>,
    retainedSuggestions: List<T>,
    fallbackSuggestions: List<T>,
    status: SharedMembersLoadStatus
): List<T> =
    loadedSuggestions.takeIf { it.isNotEmpty() || status == SharedMembersLoadStatus.Loaded }
        ?: retainedSuggestions.takeIf { it.isNotEmpty() }
        ?: fallbackSuggestions

@Serializable
internal data class RaftPendingAttachmentItem(
    val id: String,
    val fileName: String,
    val sizeLabel: String = "",
    val sizeBytes: Long = 0L,
    val mimeType: String? = null,
    val previewUri: String? = null,
    val status: String = "ready",
    val errorCode: String? = null,
    val source: String? = null,
    val externalShareToken: String? = null,
    val externalShareAccountId: String? = null,
    val externalShareServerId: String? = null,
    /** What the finished upload of a video declared; the sender's own bubble shows it at once. */
    val videoEncoding: String? = null,
    /** The upload meter's state; null until the upload starts sending. Not serialized. */
    @Transient val uploadTransfer: RaftTransferProgress? = null,
    /** Client-side video compression state before upload starts; null outside compression. */
    @Transient val compressionProgress: build.raft.app.data.VideoCompressionUiProgress? = null,
) {
    /** What the tray shows for this attachment's upload; null when it is ready. */
    val uploadDisplay: RaftComposerUploadDisplay?
        get() = raftComposerUploadDisplay(status, uploadTransfer, compressionProgress)
}

@Serializable
internal data class RaftPendingMentionActionItem(
    val resolutionId: String,
    val messageId: String? = null,
    val channelId: String? = null,
    val channelName: String? = null,
    val targetType: String = "unknown",
    val targetHandle: String = "",
    val targetAvatarUrl: String? = null,
    val reason: String = "",
    val availableActions: List<String> = emptyList(),
    val expiresAt: String? = null
)

@Serializable
internal data class RaftComposerMemberItem(
    val displayName: String,
    val handle: String,
    val inMentionChannel: Boolean = true,
    val inThread: Boolean = false,
    val sourceServerId: String? = null,
    val isLocalServer: Boolean = true,
    val sourceServerLabel: String? = null,
    val kind: MemberKind = MemberKind.Human,
    val description: String? = null,
    val avatarWireValue: String? = null,
    val avatarLabel: String = displayName.toRaftAvatarLabel(),
    val memberId: String? = null,
    /** Someone from another server ([memberOrigin]): carries `servers[].avatarUrl` for the @ badge. */
    val originServers: List<MemberServerRef> = emptyList(),
    /** An External member's IM (`slack`, `feishu`); absent reads as Slack (web `externalProvider ?? "slack"`). */
    val externalProvider: String? = null,
)

@Serializable
internal data class RaftComposerChannelItem(
    val name: String,
    val subtitle: String? = null,
    /** The channel's id and wire type: its glyph comes from [LocalChannelEntityStore]. */
    val channelId: String? = null,
    val channelType: String? = null,
    /** Archived: offered like the web's `#` list, with its "Archived" badge. */
    val archived: Boolean = false,
    /** Server owning this channel, used for narrow [rememberChannelDisplay] subscriptions. */
    val serverId: String? = null,
    /** Whether the owning server has public page live (for PublicPage globe glyph). */
    val serverPublicPageLive: Boolean = false,
)

data class SharedThreadComposerSnapshot(
    val value: String = "",
    val asTask: Boolean = false
)

data class SharedThreadComposerFlowState(
    val hostDraftText: String,
    val liveDraftText: String,
    val payloadTextSeed: String,
    val hostDraftAsTask: Boolean,
    val liveDraftAsTask: Boolean,
    val payloadAsTaskSeed: Boolean,
    val syncNonce: Int = 0
) {
    companion object {
        fun initial(snapshot: SharedThreadComposerSnapshot): SharedThreadComposerFlowState =
            SharedThreadComposerFlowState(
                hostDraftText = snapshot.value,
                liveDraftText = snapshot.value,
                payloadTextSeed = snapshot.value,
                hostDraftAsTask = snapshot.asTask,
                liveDraftAsTask = snapshot.asTask,
                payloadAsTaskSeed = snapshot.asTask
            )
    }

    fun applyHostSnapshot(snapshot: SharedThreadComposerSnapshot): SharedThreadComposerFlowState =
        if (snapshot.value != hostDraftText || snapshot.asTask != hostDraftAsTask) {
            copy(
                hostDraftText = snapshot.value,
                liveDraftText = snapshot.value,
                payloadTextSeed = snapshot.value,
                hostDraftAsTask = snapshot.asTask,
                liveDraftAsTask = snapshot.asTask,
                payloadAsTaskSeed = snapshot.asTask,
                syncNonce = syncNonce + 1
            )
        } else {
            this
        }

    fun applyLocalChange(value: String, asTask: Boolean = liveDraftAsTask): SharedThreadComposerFlowState =
        copy(liveDraftText = value, liveDraftAsTask = asTask)
}

/** Composer UI formatting boundary; raw bytes win over old persisted display labels. */
internal fun RaftPendingAttachmentItem.displaySizeLabel(): String =
    sizeBytes.takeIf { it > 0L }?.let { RaftFormat.bytes(it) } ?: sizeLabel

internal fun SharedThreadComposerAttachment.displaySizeLabel(): String =
    sizeBytes.takeIf { it > 0L }?.let { RaftFormat.bytes(it) } ?: sizeLabel

data class SharedThreadComposerMemberSuggestion(
    val displayName: String,
    val handle: String
)

data class SharedThreadComposerChannelSuggestion(
    val name: String,
    val subtitle: String? = null
)

internal sealed class RaftComposerSuggestionTrigger {
    data class MemberTrigger(val query: String, val triggerStart: Int) : RaftComposerSuggestionTrigger()
    data class ChannelTrigger(val query: String, val triggerStart: Int) : RaftComposerSuggestionTrigger()
    object None : RaftComposerSuggestionTrigger()
}

internal enum class ThreadComposerSuggestionSelectionKind {
    Member,
    Channel
}

internal data class ThreadComposerSuggestionSelectionContext(
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val kind: ThreadComposerSuggestionSelectionKind,
    val triggerStart: Int,
    val query: String,
    val composition: TextRange? = null
)

internal fun threadComposerSuggestionSelectionContext(
    text: String,
    selectionStart: Int,
    selectionEnd: Int,
    suggestionsEnabled: Boolean,
    composition: TextRange? = null
): ThreadComposerSuggestionSelectionContext? {
    val safeStart = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
    val safeEnd = maxOf(selectionStart, selectionEnd).coerceIn(safeStart, text.length)
    val safeComposition = normalizeThreadComposerCompositionRange(composition, text.length)
    return when (
        val trigger =
            threadComposerSuggestionTrigger(
                text = text,
                cursor = safeStart,
                suggestionsEnabled = suggestionsEnabled,
                selectionEnd = safeEnd,
                composition = safeComposition
            )
    ) {
        is RaftComposerSuggestionTrigger.MemberTrigger ->
            ThreadComposerSuggestionSelectionContext(
                text = text,
                selectionStart = safeStart,
                selectionEnd = safeEnd,
                kind = ThreadComposerSuggestionSelectionKind.Member,
                triggerStart = trigger.triggerStart,
                query = trigger.query,
                composition = safeComposition
            )
        is RaftComposerSuggestionTrigger.ChannelTrigger ->
            ThreadComposerSuggestionSelectionContext(
                text = text,
                selectionStart = safeStart,
                selectionEnd = safeEnd,
                kind = ThreadComposerSuggestionSelectionKind.Channel,
                triggerStart = trigger.triggerStart,
                query = trigger.query,
                composition = safeComposition
            )
        RaftComposerSuggestionTrigger.None -> null
    }
}

/**
 * Composition-local bridge between one stable portal callback and the latest committed composer
 * state. Native editor changes update [draft] synchronously, while [updateComposition] publishes
 * the candidate set and commit edge only after a successful composition. Selection therefore
 * fails closed if the visible presentation belongs to an older text/range or candidate identity.
 */
internal class ThreadComposerSuggestionSelectionDispatcher(
    initialText: String,
    initialSelectionStart: Int,
    initialSelectionEnd: Int,
    initialSuggestionsEnabled: Boolean,
    initialComposition: TextRange? = null
) {
    private data class Draft(
        val text: String,
        val selectionStart: Int,
        val selectionEnd: Int,
        val composition: TextRange? = null
    )

    private var draft = normalizedDraft(initialText, initialSelectionStart, initialSelectionEnd, initialComposition)
    private var suggestionsEnabled = initialSuggestionsEnabled
    private var memberSuggestions: List<RaftComposerMemberItem> = emptyList()
    private var channelSuggestions: List<RaftComposerChannelItem> = emptyList()
    private var onCommit: (RaftComposerSuggestionEdit) -> Unit = {}

    fun updateDraft(
        text: String,
        selectionStart: Int,
        selectionEnd: Int,
        composition: TextRange? = null
    ) {
        draft = normalizedDraft(text, selectionStart, selectionEnd, composition)
    }

    fun updateComposition(
        suggestionsEnabled: Boolean,
        memberSuggestions: List<RaftComposerMemberItem>,
        channelSuggestions: List<RaftComposerChannelItem>,
        onCommit: (RaftComposerSuggestionEdit) -> Unit
    ) {
        this.suggestionsEnabled = suggestionsEnabled
        this.memberSuggestions = memberSuggestions
        this.channelSuggestions = channelSuggestions
        this.onCommit = onCommit
    }

    fun selectMember(
        expectedContext: ThreadComposerSuggestionSelectionContext,
        member: RaftComposerMemberItem
    ): Boolean {
        val currentContext = currentContext() ?: return false
        if (currentContext != expectedContext || currentContext.kind != ThreadComposerSuggestionSelectionKind.Member) {
            return false
        }
        if (memberSuggestions.none { current -> current.hasSameSuggestionIdentity(member) }) return false
        val replacementEnd =
            threadComposerSuggestionReplacementEnd(
                textLength = currentContext.text.length,
                selectionStart = currentContext.selectionStart,
                selectionEnd = currentContext.selectionEnd,
                triggerStart = currentContext.triggerStart,
                composition = currentContext.composition
            )
        val edit =
            applyRaftComposerSuggestionEdit(
                text = currentContext.text,
                selectionStart = currentContext.selectionStart,
                selectionEnd = replacementEnd,
                triggerStart = currentContext.triggerStart,
                replacement = "@${member.handle} "
            )?.copy(mention = member.composerStructuredMentionOrNull()) ?: return false
        onCommit(edit)
        return true
    }

    fun selectChannel(
        expectedContext: ThreadComposerSuggestionSelectionContext,
        channel: RaftComposerChannelItem
    ): Boolean {
        val currentContext = currentContext() ?: return false
        if (currentContext != expectedContext || currentContext.kind != ThreadComposerSuggestionSelectionKind.Channel) {
            return false
        }
        if (channelSuggestions.none { current -> current.name == channel.name }) return false
        val replacementEnd =
            threadComposerSuggestionReplacementEnd(
                textLength = currentContext.text.length,
                selectionStart = currentContext.selectionStart,
                selectionEnd = currentContext.selectionEnd,
                triggerStart = currentContext.triggerStart,
                composition = currentContext.composition
            )
        val edit =
            applyRaftComposerSuggestionEdit(
                text = currentContext.text,
                selectionStart = currentContext.selectionStart,
                selectionEnd = replacementEnd,
                triggerStart = currentContext.triggerStart,
                replacement = "#${channel.name} "
            ) ?: return false
        onCommit(edit)
        return true
    }

    private fun currentContext(): ThreadComposerSuggestionSelectionContext? =
        threadComposerSuggestionSelectionContext(
            text = draft.text,
            selectionStart = draft.selectionStart,
            selectionEnd = draft.selectionEnd,
            suggestionsEnabled = suggestionsEnabled,
            composition = draft.composition
        )

    private fun normalizedDraft(
        text: String,
        selectionStart: Int,
        selectionEnd: Int,
        composition: TextRange?
    ): Draft {
        val safeStart = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
        val safeEnd = maxOf(selectionStart, selectionEnd).coerceIn(safeStart, text.length)
        val safeComposition = normalizeThreadComposerCompositionRange(composition, text.length)
        return Draft(
            text = text,
            selectionStart = safeStart,
            selectionEnd = safeEnd,
            composition = safeComposition
        )
    }
}

private fun RaftComposerMemberItem.hasSameSuggestionIdentity(other: RaftComposerMemberItem): Boolean {
    val currentMemberId = memberId?.takeIf { it.isNotBlank() }
    val otherMemberId = other.memberId?.takeIf { it.isNotBlank() }
    return if (currentMemberId != null || otherMemberId != null) {
        currentMemberId != null &&
            currentMemberId == otherMemberId &&
            sourceServerId == other.sourceServerId
    } else {
        handle == other.handle && sourceServerId == other.sourceServerId
    }
}

@Composable
internal fun ThreadComposerScreen() {
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = Utils.bridgeModule(pager.pagerId)
    val params = pager.pageData.params
    var payloadText by remember { mutableStateOf(params.optString("payload")) }
    var instanceId by remember { mutableStateOf(params.optString("instanceId")) }
    var visualFixture by remember { mutableStateOf(params.optString("visualFixture")) }
    val visualMentionDrawerStartsClosed = params.optBoolean("androidVisualMentionDrawerStartsClosed", false)
    androidx.compose.runtime.DisposableEffect(pager) {
        val observer =
            object : IPagerEventObserver {
                override fun onPagerEvent(pagerEvent: String, eventData: JSONObject) {
                    if (pagerEvent != THREAD_COMPOSER_PAGE_DATA_EVENT) return
                    eventData.optString("payload").takeIf { it.isNotBlank() }?.let {
                        payloadText = it
                    }
                    eventData.optString("instanceId").takeIf { it.isNotBlank() }?.let {
                        instanceId = it
                    }
                    eventData.optString("visualFixture").takeIf { it.isNotBlank() }?.let {
                        visualFixture = it
                    }
                }
            }
        pager.addPagerEventObserver(observer)
        onDispose { pager.removePagerEventObserver(observer) }
    }
    val payloadTrace =
        rememberThreadComposerPayloadTrace(
            payload = payloadText,
            fallbackPageData = params.toString(),
            instanceId = instanceId,
            visualFixture = visualFixture
        )
    val payload = payloadTrace.payload
    LaunchedEffect(payloadText, instanceId, visualFixture) {
        bridge.log(
            "thread_composer_launch_payload_parse source=${payloadTrace.source} result=${payloadTrace.result} " +
                "responseBytes=${payloadTrace.responseBytes} durationMs=${payloadTrace.durationMs} dispatcher=caller"
        )
    }
    LaunchedEffect(payload.instanceId, payload.syncNonce) {
        bridge.log(
            "thread_composer_render instanceId=${payload.instanceId} syncNonce=${payload.syncNonce} attachments=${payload.pendingAttachments.size} mode=${payload.composerMode}"
        )
    }
    val suggestionPortal = remember(payload.instanceId) { ThreadComposerSuggestionPortalState() }
    var suggestionScrollOracleLeak by remember(payload.instanceId) { mutableStateOf(false) }
    var suggestionInteractionOracleActionReceived by remember(payload.instanceId) { mutableStateOf(false) }
    var suggestionRepositioned by remember(payload.instanceId) { mutableStateOf(false) }
    val suggestionScrollOracleEnabled =
        visualFixture == ThreadComposerSuggestionScrollOracleFixture ||
            visualFixture == ThreadComposerSuggestionRepositionOracleFixture
    val suggestionInteractionOracleEnabled =
        visualFixture == ThreadComposerSuggestionInteractionOracleFixture
    val suggestionUnderlayOracleEnabled =
        suggestionScrollOracleEnabled || suggestionInteractionOracleEnabled
    val suggestionRepositionOracleEnabled = visualFixture == ThreadComposerSuggestionRepositionOracleFixture
    LaunchedEffect(payload.instanceId, suggestionRepositionOracleEnabled) {
        suggestionRepositioned = false
        if (suggestionRepositionOracleEnabled) {
            delay(ThreadComposerSuggestionRepositionDelayMillis)
            suggestionRepositioned = true
        }
    }
    RaftInputFocusDismissHost(dismissOnScroll = false) { focusDismissModifier ->
        Box(
            modifier = focusDismissModifier.fillMaxSize().background(RaftColor.Canvas),
            contentAlignment = Alignment.TopCenter
        ) {
            if (suggestionUnderlayOracleEnabled) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .width(ThreadComposerVisualInputWidth)
                            .height(ComposerSuggestionPanelMaxHeight)
                            .background(ThreadComposerSuggestionScrollOracleUnderlay)
                            .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    RaftMarkdownBody(
                        body = "[UNDERLYING MESSAGE](https://raft.test/composer-suggestion-scroll-oracle)",
                        textStyle = RaftType.Body.withRaftFontWeight(FontWeight.Bold),
                        onOpenUrl = { suggestionScrollOracleLeak = true }
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(96.dp)
                            .background(
                                when {
                                    suggestionScrollOracleLeak -> ThreadComposerSuggestionScrollOracleLeak
                                    suggestionInteractionOracleActionReceived ->
                                        ThreadComposerSuggestionInteractionOracleSuccess
                                    else -> RaftColor.Canvas
                                }
                            ),
                    contentAlignment = Alignment.Center
                ) {
                    if (suggestionInteractionOracleActionReceived) {
                        Text(
                            text = ThreadComposerSuggestionInteractionOracleMarker,
                            style = RaftType.Caption,
                            color = RaftColor.TextBlack
                        )
                    }
                }
            }
            if (visualFixture == ThreadComposerMentionFloatVisualFixture) {
                // Web PendingMentionFloatCases.tsx `components.thread.composer.pending-mention-actions`
                // (slock#19076): after Send, the card floats over a stand-in list's end, 6dp above the
                // composer, as on a conversation page.
                ThreadComposerMentionFloatVisualCase(payload = payload, suggestionPortal = suggestionPortal)
            } else
            // No list above this standalone composer: its mention card stays stacked inside.
            CompositionLocalProvider(
                LocalThreadComposerSuggestionPortal provides suggestionPortal,
                LocalThreadComposerMentionCardFloats provides false,
            ) {
                Box(
                    modifier =
                        Modifier
                            .width(ThreadComposerVisualComponentWidth)
                            .heightIn(min = ThreadComposerVisualComponentMinHeight)
                            .offset(
                                x = 0f,
                                y =
                                    when {
                                        suggestionRepositionOracleEnabled && suggestionRepositioned ->
                                            ThreadComposerVisualSuggestionRepositionOffset
                                        visualFixture == "member_suggestions" ->
                                            ThreadComposerVisualMemberSuggestionAnchorOffset
                                        visualFixture == "channel_suggestions" ->
                                            ThreadComposerVisualChannelSuggestionAnchorOffset
                                        payload.suggestionsOpen -> ThreadComposerVisualSuggestionAnchorOffset
                                        else -> 0f
                                    }
                            )
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .width(ThreadComposerVisualInputWidth)
                            .offset(x = 0f, y = ThreadComposerVisualInputTop),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        ThreadComposerContent(
                            payload = payload,
                            initialMentionActionDetailsVisible =
                                !visualMentionDrawerStartsClosed &&
                                    (visualFixture == ThreadComposerMentionBatchDetailsVisualFixture ||
                                        visualFixture == "pending_mention_actions_batch_partial"),
                            attachmentPreviewEnabled = false,
                            agentStatusResolver =
                                if (visualFixture.isNotBlank()) {
                                    ThreadComposerVisualAgentStatusResolver
                                } else {
                                    EmptyRaftAgentStatusResolver
                                },
                            onEvent = { action, _, _, attachmentId ->
                                if (
                                    suggestionInteractionOracleEnabled &&
                                    action == "attachImage"
                                ) {
                                    suggestionInteractionOracleActionReceived = true
                                }
                                bridge.log(
                                    "thread_composer_visual_event instanceId=${payload.instanceId} action=$action attachmentId=${attachmentId.orEmpty()}"
                                )
                            },
                            contentPaddingTop = 0.dp,
                            contentPaddingBottom = ThreadComposerStandaloneBottomPadding
                        )
                    }
                }
            }
            ThreadComposerSuggestionPortalHost(suggestionPortal)
        }
    }
}

private const val ThreadComposerMentionFloatVisualFixture = "pending_mention_actions"
private val ThreadComposerMentionFloatVisualHeight = 290.dp
private val ThreadComposerMentionFloatVisualLines =
    listOf(
        "Release checklist is up. Ping me if a step is unclear.",
        "The visual diff for the composer is in the artifacts channel.",
        "@Android-Developer-4 please review the visual diff",
    )

@Composable
private fun ThreadComposerMentionFloatVisualCase(
    payload: RaftThreadComposerPayload,
    suggestionPortal: ThreadComposerSuggestionPortalState,
) {
    val floatStack = remember(payload.instanceId) { ThreadComposerFloatStack() }
    CompositionLocalProvider(
        LocalThreadComposerSuggestionPortal provides suggestionPortal,
        LocalThreadComposerFloatStack provides floatStack,
        LocalThreadComposerMentionCardFloats provides true,
    ) {
        Column(
            modifier =
                Modifier
                    .width(ThreadComposerVisualComponentWidth)
                    .height(ThreadComposerMentionFloatVisualHeight)
                    .background(RaftColor.Canvas)
        ) {
            // The list's end: messages resting on its normal 16dp bottom padding.
            Column(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)
            ) {
                ThreadComposerMentionFloatVisualLines.forEach { line ->
                    Text(text = line, style = RaftType.Body, color = RaftColor.TextBlack)
                }
            }
            // Drawn after the list, so the floating card paints over its end.
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.TopCenter
            ) {
                Box(modifier = Modifier.width(ThreadComposerVisualInputWidth)) {
                    ThreadComposerContent(
                        payload = payload,
                        initialMentionActionDetailsVisible = false,
                        attachmentPreviewEnabled = false,
                        agentStatusResolver = ThreadComposerVisualAgentStatusResolver,
                        onEvent = { _, _, _, _ -> },
                        contentPaddingTop = 0.dp,
                        contentPaddingBottom = ThreadComposerStandaloneBottomPadding
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberThreadComposerPayloadTrace(
    payload: String,
    fallbackPageData: String,
    instanceId: String,
    visualFixture: String
): ThreadComposerPayloadParseTrace =
    remember(payload, fallbackPageData, instanceId, visualFixture) {
        visualFixture.takeIf { it.isNotBlank() }?.let { fixture ->
            ThreadComposerPayloadParseTrace(
                payload = threadComposerVisualFixture(fixture, instanceId),
                durationMs = 0,
                responseBytes = fixture.encodeToByteArray().size,
                result = "visual_fixture",
                source = "visualFixture"
            )
        } ?: parseThreadComposerPayloadWithTrace(
            payload = payload,
            fallbackPageData = fallbackPageData,
            instanceId = instanceId
        )
    }

internal fun parseThreadComposerPayload(
    payload: String,
    fallbackPageData: String,
    instanceId: String
): RaftThreadComposerPayload {
    val primaryPayload = payload.trim()
    if (primaryPayload.isEmpty()) {
        return parseThreadComposerLaunchPayload(
            source = fallbackPageData,
            instanceId = instanceId,
            rejectAsFailure = true
        )
    }
    return parseThreadComposerLaunchPayload(
        source = primaryPayload,
        instanceId = instanceId,
        rejectAsFailure = true
    )
}

private fun parseThreadComposerPayloadWithTrace(
    payload: String,
    fallbackPageData: String,
    instanceId: String
): ThreadComposerPayloadParseTrace {
    val startedAt = TimeSource.Monotonic.markNow()
    val primaryPayload = payload.trim()
    val source = if (primaryPayload.isEmpty()) fallbackPageData else primaryPayload
    val parsed = parseThreadComposerPayload(payload, fallbackPageData, instanceId)
    return ThreadComposerPayloadParseTrace(
        payload = parsed,
        durationMs = startedAt.elapsedNow().inWholeMilliseconds,
        responseBytes = source.encodeToByteArray().size,
        result = if (parsed.composerMode == "failed") "failure" else "success",
        source = if (primaryPayload.isEmpty()) "fallbackPageData" else "payload"
    )
}

private data class ThreadComposerPayloadParseTrace(
    val payload: RaftThreadComposerPayload,
    val durationMs: Long,
    val responseBytes: Int,
    val result: String,
    val source: String
)

private fun failedThreadComposerPayload(instanceId: String): RaftThreadComposerPayload =
    RaftThreadComposerPayload(
        instanceId = instanceId,
        composerMode = "failed",
        statusLabel = "Composer payload parse failed"
    )

private fun String.hasThreadComposerContentKeys(): Boolean =
    runCatching {
        val element = threadComposerJson.parseToJsonElement(this)
        (element as? JsonObject)?.keys.orEmpty().any { key -> key in threadComposerContentPayloadKeys }
    }.getOrDefault(false)

private fun parseThreadComposerLaunchPayload(
    source: String,
    instanceId: String,
    rejectAsFailure: Boolean
): RaftThreadComposerPayload {
    val launchSource = source.trim().takeIf { it.isNotEmpty() } ?: "{}"
    if (launchSource.hasThreadComposerContentKeys()) {
        return if (rejectAsFailure) {
            failedThreadComposerPayload(instanceId)
        } else {
            RaftThreadComposerPayload(instanceId = instanceId)
        }
    }
    return runCatching {
        threadComposerJson
            .decodeFromString(WireThreadComposerLaunchPayload.serializer(), launchSource)
            .toThreadComposerContentPayload(instanceId)
    }.getOrElse {
        if (rejectAsFailure) {
            failedThreadComposerPayload(instanceId)
        } else {
            RaftThreadComposerPayload(instanceId = instanceId)
        }
    }
}

private const val ThreadComposerVisualOwnerId = "visual-user"
private const val ThreadComposerVisualCindyId = "agent-cindy"

/**
 * The visual fixture's agent activity: web VisualFixtureData agents are all `activity: "working"`
 * (the channel-members mock carries Cindy's), so their avatar light is the busy yellow.
 */
internal val ThreadComposerVisualAgentStatusResolver: RaftAgentStatusResolver = { memberId ->
    flowOf(
        memberId?.takeIf { it.startsWith("agent-") }?.let {
            raftAgentStatusIndicatorState(status = AgentStatus.Working, presence = Presence.Active, external = false)
        }
    )
}

private fun threadComposerVisualFixture(
    fixture: String,
    instanceId: String
): RaftThreadComposerPayload {
    val resolvedInstanceId = instanceId.ifBlank { "visual-thread-composer" }
    val base =
        RaftThreadComposerPayload(
            instanceId = resolvedInstanceId,
            // components.thread.composer.states draft: web's `fxMessages.composerSeed`
            // (VisualFixtureData.Messages.COMPOSER_SEED).
            seedText = "Review the Android composer crop before release.",
            syncNonce = 1,
            focusRequestNonce = 0,
            placeholder = "Message design",
            // web `components.thread.composer.member-suggestions`: the channel's members from the
            // react-provider `/channels/visual-thread-composer/members` mock (artin, Cindy), then the
            // rest of the server's agents in store order (VisualFixtureData fxProductUx, fxAndroidDev4).
            memberSuggestions =
                listOf(
                    RaftComposerMemberItem(
                        displayName = "artin",
                        handle = "artin",
                        inMentionChannel = true,
                        // The web row shows no description for artin (the channel-members mock's
                        // role is not a mention description).
                        kind = MemberKind.Human,
                        avatarLabel = "AR",
                        memberId = ThreadComposerVisualOwnerId
                    ),
                    RaftComposerMemberItem(
                        displayName = "Cindy",
                        handle = "Cindy",
                        inMentionChannel = true,
                        kind = MemberKind.Agent,
                        description = "Keeps visual testing release notes aligned.",
                        avatarWireValue = "pixel:robot",
                        avatarLabel = "CI",
                        memberId = ThreadComposerVisualCindyId
                    ),
                    RaftComposerMemberItem(
                        displayName = "Product UX Designer",
                        handle = "Product-UX-Designer",
                        inMentionChannel = false,
                        kind = MemberKind.Agent,
                        description = "Turns product feedback, screenshots, and release notes into actionable UX specs.",
                        avatarWireValue = "pixel:robot",
                        avatarLabel = "PU",
                        memberId = "agent-product-ux"
                    ),
                    RaftComposerMemberItem(
                        displayName = "Android Developer 4",
                        handle = "Android-Developer-4",
                        inMentionChannel = false,
                        kind = MemberKind.Agent,
                        description = "Implements shared Android/KMP UI fixes.",
                        avatarWireValue = "pixel:robot",
                        avatarLabel = "AD",
                        memberId = "agent-android-dev-4"
                    )
                ),
            channelSuggestions =
                listOf(
                    RaftComposerChannelItem(name = "design", subtitle = "Product and UI decisions"),
                    RaftComposerChannelItem(name = "product", subtitle = "Release tracking and acceptance"),
                    RaftComposerChannelItem(name = "android-artifacts", subtitle = "Builds and screenshots")
                )
        )
    return when (fixture) {
        "empty" -> base.copy(seedText = "")
        "as_task_selected" -> base.copy(seedAsTask = true)
        ThreadComposerMentionFloatVisualFixture ->
            base.copy(
                seedText = "",
                pendingMentionActions =
                    listOf(
                        RaftPendingMentionActionItem(
                            resolutionId = "visual-pending-mention-resolution",
                            messageId = "visual-pending-mention-message",
                            channelId = "visual-design",
                            channelName = "design",
                            targetType = "agent",
                            targetHandle = "Android-Developer-4",
                            targetAvatarUrl = "pixel:robot",
                            reason = "target_not_in_channel",
                            availableActions = listOf("add", "notify")
                        )
                    )
            )
        "pending_mention_actions_batch",
        ThreadComposerMentionBatchDetailsVisualFixture,
        "pending_mention_actions_batch_executing",
        "pending_mention_actions_batch_partial" -> {
            val actions =
                listOf(
                    RaftPendingMentionActionItem(
                        resolutionId = "visual-pending-mention-alex",
                        messageId = "visual-pending-mention-message",
                        channelId = "visual-design",
                        channelName = "design",
                        targetType = "user",
                        targetHandle = "Alex",
                        targetAvatarUrl = "pixel:human",
                        reason = "target_not_in_channel",
                        availableActions = listOf("add", "notify")
                    ),
                    RaftPendingMentionActionItem(
                        resolutionId = "visual-pending-mention-bryn",
                        messageId = "visual-pending-mention-message",
                        channelId = "visual-design",
                        channelName = "design",
                        targetType = "agent",
                        targetHandle = "Bryn",
                        targetAvatarUrl = "pixel:robot",
                        reason = "target_not_in_channel",
                        availableActions = listOf("add", "notify")
                    ),
                    RaftPendingMentionActionItem(
                        resolutionId = "visual-pending-mention-casey",
                        messageId = "visual-pending-mention-message",
                        channelId = "visual-design",
                        channelName = "design",
                        targetType = "user",
                        targetHandle = "Casey",
                        targetAvatarUrl = "pixel:human",
                        reason = "target_not_in_channel",
                        availableActions = listOf("add", "notify")
                    )
                )
            when (fixture) {
                "pending_mention_actions_batch_executing" ->
                    base.copy(
                        seedText = "",
                        pendingMentionActions = actions,
                        executingMentionActionIds = actions.map { it.resolutionId },
                        executingMentionActionStates = actions.associate { it.resolutionId to "added" }
                    )
                "pending_mention_actions_batch_partial" ->
                    base.copy(
                        seedText = "",
                        pendingMentionActions = actions.drop(1),
                        mentionActionNoticeTitle = ThreadComposerMentionBatchPartialNoticeTitleVisualMarker,
                        mentionActionNotice = ThreadComposerMentionBatchPartialNoticeVisualMarker
                    )
                else -> base.copy(seedText = "", pendingMentionActions = actions)
            }
        }
        "member_suggestions" -> base.copy(seedText = "@", suggestionsOpen = true)
        ThreadComposerSuggestionInteractionOracleFixture ->
            base.copy(seedText = "#", suggestionsOpen = true)
        ThreadComposerSuggestionScrollOracleFixture,
        ThreadComposerSuggestionRepositionOracleFixture ->
            base.copy(
                seedText = "@",
                suggestionsOpen = true,
                memberSuggestions =
                    (1..14).map { index ->
                        RaftComposerMemberItem(
                            displayName = "Scrollable candidate $index",
                            handle = "scroll-candidate-$index",
                            inMentionChannel = true,
                            kind = MemberKind.Agent,
                            description = "Suggestion row $index",
                            avatarWireValue = "pixel:robot"
                        )
                    }
            )
        "channel_suggestions" -> base.copy(seedText = "#", suggestionsOpen = true)
        "image_preview" ->
            base.copy(
                seedText = "Uploading the design crop for review.",
                pendingAttachments =
                    listOf(
                        RaftPendingAttachmentItem(
                            id = "visual-att-image-preview",
                            fileName = "composer-preview.png",
                            sizeLabel = "128 KB",
                            mimeType = "image/png",
                            previewUri = ThreadComposerVisualPreviewUri,
                            status = "ready"
                        )
                    )
            )
        "file_previews" ->
            base.copy(
                seedText = "Attaching build artifacts and logs.",
                pendingAttachments =
                    listOf(
                        RaftPendingAttachmentItem(
                            id = "visual-att-report",
                            fileName = "release-notes.pdf",
                            sizeLabel = "428 KB",
                            mimeType = "application/pdf",
                            status = "ready"
                        ),
                        RaftPendingAttachmentItem(
                            id = "picked-logs",
                            fileName = "android-smoke-log.zip",
                            sizeLabel = "1.8 MB",
                            mimeType = "application/zip",
                            status = "uploading",
                            uploadTransfer = RaftTransferMeter(bytesTotal = 100L).bytes(64L)
                        ),
                        RaftPendingAttachmentItem(
                            id = "picked-trace",
                            fileName = "oversized-trace.jsonl",
                            sizeLabel = "8.4 MB",
                            mimeType = "application/json",
                            status = "failed",
                            errorCode = "attachment_too_large"
                        )
                    )
            )
        else -> base
    }
}

private fun WireThreadComposerLaunchPayload.toThreadComposerContentPayload(
    instanceIdFallback: String
): RaftThreadComposerPayload =
    RaftThreadComposerPayload(
        instanceId = instanceId.ifBlank { instanceIdFallback },
        seedText = seedText,
        seedAsTask = seedAsTask,
        syncNonce = syncNonce,
        focusRequestNonce = focusRequestNonce,
        surfaceKind = surfaceKind,
        mentionChannelId = mentionChannelId,
        parentMessageId = parentMessageId,
        streamChannelId = streamChannelId
    )

internal fun RaftThreadComposerPayload.isDefaultThreadComposer(): Boolean =
    this == RaftThreadComposerPayload()

internal fun RaftThreadComposerPayload.toThreadComposerSurface(
    channelId: String,
    parentChannelId: String? = null,
    jointChannelId: String? = null,
    mentionChannelLabel: String? = null,
    memberSuggestionHeadersVisible: Boolean = surfaceKind != RaftThreadSurfaceKind.DirectMessage
): ThreadComposerSurface =
    ThreadComposerSurface(
        kind = surfaceKind,
        channelId = channelId,
        streamChannelId = streamChannelId,
        parentChannelId = parentChannelId,
        parentMessageId = parentMessageId,
        mentionChannelId = mentionChannelId,
        jointChannelId = jointChannelId?.trim()?.takeIf { it.isNotBlank() },
        mentionChannelLabel = mentionChannelLabel,
        memberSuggestionHeadersVisible = memberSuggestionHeadersVisible,
        showTaskButton = showAsTaskToggle
    )

internal fun RaftThreadComposerPayload.toThreadComposerUiState(): ThreadComposerUiState =
    ThreadComposerUiState(
        instanceId = instanceId,
        seedText = seedText,
        seedAsTask = seedAsTask,
        syncNonce = syncNonce,
        editorCommand = editorCommand,
        focusRequestNonce = focusRequestNonce,
        focusRequestMeta = focusRequestMeta,
        placeholder = placeholder,
        enabled = enabled,
        attachmentActionsEnabled = attachmentActionsEnabled,
        originalImageOptionEnabled = originalImageOptionEnabled,
        originalImage = originalImage,
        originalVideo = originalVideo,
        composerMode = composerMode,
        statusLabel = statusLabel,
        pendingAttachments = pendingAttachments,
        pendingMentionActions = pendingMentionActions,
        unresolvedMentionHandles = unresolvedMentionHandles,
        deliveryWarnings = deliveryWarnings,
        mentionActionNoticeTitle = mentionActionNoticeTitle,
        mentionActionNotice = mentionActionNotice,
        mentionActionStates = mentionActionStates,
        removingMentionActionIds = removingMentionActionIds,
        executingMentionActionIds = executingMentionActionIds,
        executingMentionActionStates = executingMentionActionStates,
        memberSuggestions = memberSuggestions,
        channelSuggestions = channelSuggestions,
        suggestionsOpen = suggestionsOpen,
        hookLabels = hookLabels
    )

internal fun threadComposerHostKeyboardLiftBottomPadding(
    keyboardInsetDp: Float,
    bottomContentPadding: Dp
): Dp {
    val keyboardInset = keyboardInsetDp.coerceAtLeast(0f).dp
    return if (keyboardInsetDp > 0f) {
        ThreadComposerHostKeyboardBasePadding + keyboardInset
    } else {
        bottomContentPadding
    }
}

internal fun RaftThreadScreenPayload.resolveThreadComposer(displayName: String = title): RaftThreadComposerPayload {
    val resolvedSurfaceKind =
        if (composer.surfaceKind == RaftThreadSurfaceKind.Channel && surfaceKind != RaftThreadSurfaceKind.Channel) {
            surfaceKind
        } else {
            composer.surfaceKind
        }
    val sourceStreamCandidate =
        sourceThreadId?.takeUnless {
            surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
                parentChannelId != null &&
                it == parentChannelId
        }
    // Phase 3 #3 #3 (#280): replace composer > screen > origin 3-level ?:` chains with
    // explicit per-source resolution. Composer-scope value wins; if absent, screen-scope
    // (from the parent RaftThreadScreenPayload) wins; if absent, fall back to the
    // origin hint only when the surface is not ReplyThread (ReplyThread must use the
    // parent channel id, not the source thread id).
    val resolvedStreamChannelId = resolveComposerStreamChannelId(
        composerValue = composer.streamChannelId,
        screenValue = streamChannelId,
        originCandidate = sourceStreamCandidate,
        surfaceKind = resolvedSurfaceKind
    )
    val resolvedParentMessageId = resolveComposerParentMessageId(
        composerValue = composer.parentMessageId,
        screenValue = parentMessageId,
        originValue = originParentMessageId,
        surfaceKind = resolvedSurfaceKind
    )
    val resolvedMentionChannelId = composer.mentionChannelId ?: parentChannelId
    val resolvedPlaceholder =
        if (composer.placeholder == "Message") {
            threadSurfaceComposerPlaceholder(
                surfaceKind = resolvedSurfaceKind,
                displayName = displayName,
                fallbackId = sourceThreadId ?: instanceId,
                channelKind = channelKind
            )
        } else {
            composer.placeholder
        }
    return composer.copy(
        instanceId = composer.instanceId.ifBlank { instanceId },
        placeholder = resolvedPlaceholder,
        enabled = canSend && composer.enabled,
        showAsTaskToggle = composer.showAsTaskToggle && resolvedSurfaceKind != RaftThreadSurfaceKind.ReplyThread,
        surfaceKind = resolvedSurfaceKind,
        mentionChannelId = resolvedMentionChannelId,
        parentMessageId = resolvedParentMessageId,
        streamChannelId = resolvedStreamChannelId
    )
}

/**
 * Per-surface composer stream channel resolver. Replaces the prior 3-level
 * \`composer.streamChannelId ?: streamChannelId ?: sourceStreamCandidate\` (反例 8).
 *
 * - Composer value always wins (UI composer can override).
 * - ReplyThread surfaces fall back to screen value only; origin hint is rejected
 *   (origin is the parent channel id, not the thread stream id).
 * - Other surfaces fall back to screen value, then to origin candidate.
 */
private fun resolveComposerStreamChannelId(
    composerValue: String?,
    screenValue: String?,
    originCandidate: String?,
    surfaceKind: String
): String? = when {
    !composerValue.isNullOrBlank() -> composerValue
    surfaceKind == RaftThreadSurfaceKind.ReplyThread -> screenValue?.takeIf { it.isNotBlank() }
    !screenValue.isNullOrBlank() -> screenValue
    else -> originCandidate?.takeIf { it.isNotBlank() }
}

/**
 * Per-surface composer parent message resolver. Replaces the prior 3-level
 * \`composer.parentMessageId ?: parentMessageId ?: originParentMessageId\` (反例 9).
 *
 * Composer value always wins; otherwise falls back to screen value, then origin value.
 * No surface-kind branching needed because parent message id is always the same kind
 * across all surfaces (the message the thread is anchored to).
 */
private fun resolveComposerParentMessageId(
    composerValue: String?,
    screenValue: String?,
    originValue: String?,
    surfaceKind: String
): String? = when {
    !composerValue.isNullOrBlank() -> composerValue
    !screenValue.isNullOrBlank() -> screenValue
    else -> originValue?.takeIf { it.isNotBlank() }
}

internal enum class ThreadComposerSuggestionDemand {
    None,
    Members,
    Channels
}

@Composable
internal fun ThreadComposerContent(
    payload: RaftThreadComposerPayload,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    onSendRequest: ((ThreadComposerSendRequest) -> ThreadComposerSendAdmission)? = null,
    onKeyboardHeightChange: (Float) -> Unit = {},
    contentPaddingTop: Dp = ThreadComposerStandaloneTopPadding,
    contentPaddingBottom: Dp = ThreadComposerStandaloneBottomPadding,
    hostPaddingHorizontal: Dp = 0.dp,
    hostPaddingTop: Dp = 0.dp,
    keyboardLiftBottomContentPadding: Dp? = null,
    composerSendKeyEnabled: Boolean = false,
    composerSendKey: RaftComposerSendKey = RaftComposerSendKey.Default,
    hardwareKeyboardConnected: Boolean = rememberRaftComposerHasHardwareKeyboard(),
    dismissKeyboardOnBlur: Boolean = false,
    attachmentPreviewEnabled: Boolean,
    /** See [ThreadComposerUiState.attachmentReorderEnabled]. */
    attachmentReorderEnabled: Boolean = true,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    insertMentionRequest: ThreadComposerInsertMentionRequest? = null,
    onInsertMentionConsumed: (ThreadComposerInsertMentionRequest) -> Unit = {},
    onSuggestionDemandChanged: (ThreadComposerSuggestionDemand) -> Unit = {},
    initialMentionActionDetailsVisible: Boolean = false,
    /**
     * Web MessageInput `frameEdge`: content on the composer frame's top edge, composed in the
     * frame's own box after the frame, given whether the composer holds text or an attachment,
     * whether its editor is focused, and how high what is stacked on the frame stands (notices,
     * cards, the attachment tray, with their gap; zero when nothing is) (the assistant's otter,
     * [build.raft.app.assistant.ThreadAssistantOtterFrameEdge]).
     */
    frameEdge: (@Composable (composing: Boolean, focused: Boolean, stackedAbove: Dp) -> Unit)? = null,
) {
    ThreadComposerContent(
        surface =
            payload.toThreadComposerSurface(
                channelId = payload.streamChannelId?.takeIf { it.isNotBlank() } ?: payload.instanceId
            ),
        state = payload.toThreadComposerUiState().copy(attachmentReorderEnabled = attachmentReorderEnabled),
        onEvent = onEvent,
        onSendRequest = onSendRequest,
        onKeyboardHeightChange = onKeyboardHeightChange,
        contentPaddingTop = contentPaddingTop,
        contentPaddingBottom = contentPaddingBottom,
        hostPaddingHorizontal = hostPaddingHorizontal,
        hostPaddingTop = hostPaddingTop,
        keyboardLiftBottomContentPadding = keyboardLiftBottomContentPadding,
        composerSendKeyEnabled = composerSendKeyEnabled,
        composerSendKey = composerSendKey,
        hardwareKeyboardConnected = hardwareKeyboardConnected,
        dismissKeyboardOnBlur = dismissKeyboardOnBlur,
        attachmentPreviewEnabled = attachmentPreviewEnabled,
        agentStatusResolver = agentStatusResolver,
        insertMentionRequest = insertMentionRequest,
        onInsertMentionConsumed = onInsertMentionConsumed,
        onSuggestionDemandChanged = onSuggestionDemandChanged,
        initialMentionActionDetailsVisible = initialMentionActionDetailsVisible,
        frameEdge = frameEdge,
    )
}

@Composable
internal fun ThreadComposerContent(
    surface: ThreadComposerSurface,
    state: ThreadComposerUiState,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    onSendRequest: ((ThreadComposerSendRequest) -> ThreadComposerSendAdmission)? = null,
    onKeyboardHeightChange: (Float) -> Unit = {},
    contentPaddingTop: Dp = ThreadComposerStandaloneTopPadding,
    contentPaddingBottom: Dp = ThreadComposerStandaloneBottomPadding,
    hostPaddingHorizontal: Dp = 0.dp,
    hostPaddingTop: Dp = 0.dp,
    keyboardLiftBottomContentPadding: Dp? = null,
    composerSendKeyEnabled: Boolean = false,
    composerSendKey: RaftComposerSendKey = RaftComposerSendKey.Default,
    hardwareKeyboardConnected: Boolean = rememberRaftComposerHasHardwareKeyboard(),
    dismissKeyboardOnBlur: Boolean = false,
    attachmentPreviewEnabled: Boolean,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    insertMentionRequest: ThreadComposerInsertMentionRequest? = null,
    onInsertMentionConsumed: (ThreadComposerInsertMentionRequest) -> Unit = {},
    onSuggestionDemandChanged: (ThreadComposerSuggestionDemand) -> Unit = {},
    initialMentionActionDetailsVisible: Boolean = false,
    /**
     * A4 adoption (task #18): lets the host page share the native-editing reader bound to this
     * composer's editor so a migration can read the latest value without a second UIKit walk.
     */
    externalNativeEditingStateReader: RaftTextFieldNativeEditingStateReader? = null,
    /**
     * Web MessageInput `frameEdge`: content on the composer frame's top edge, composed in the
     * frame's own box after the frame, given whether the composer holds text or an attachment,
     * whether its editor is focused, and how high what is stacked on the frame stands (notices,
     * cards, the attachment tray, with their gap; zero when nothing is) (the assistant's otter,
     * [build.raft.app.assistant.ThreadAssistantOtterFrameEdge]).
     */
    frameEdge: (@Composable (composing: Boolean, focused: Boolean, stackedAbove: Dp) -> Unit)? = null,
    /** Take the focus when this conversation opens (ComposerAutofocusPolicy.kt); focus only, no soft keyboard. */
    autofocusOnOpen: ComposerFocusOnOpen? = null,
) {
    val editorOwner = remember(state.instanceId) {
        ThreadComposerEditorOwner(state.seedText, state.seedAsTask)
    }
    ThreadComposerEditorCommandEffects(
        instanceId = state.instanceId,
        command = state.editorCommand,
        owner = editorOwner,
        onEvent = onEvent,
    )
    // Paste with only images on the clipboard attaches them (ThreadComposerImagePaste.kt).
    val composerClipboard = rememberThreadComposerClipboard()
    // The conversation composer's own focus never counts as another field's (RaftAutofocusGuard).
    CompositionLocalProvider(
        LocalRaftEditorIsConversationComposer provides true,
        LocalClipboard provides composerClipboard,
    ) {
    ThreadComposerContentLeaf(
        surface = surface,
        state = state,
        editorOwner = editorOwner,
        onEvent = onEvent,
        onSendRequest = onSendRequest,
        onKeyboardHeightChange = onKeyboardHeightChange,
        contentPaddingTop = contentPaddingTop,
        contentPaddingBottom = contentPaddingBottom,
        hostPaddingHorizontal = hostPaddingHorizontal,
        hostPaddingTop = hostPaddingTop,
        keyboardLiftBottomContentPadding = keyboardLiftBottomContentPadding,
        composerSendKeyEnabled = composerSendKeyEnabled,
        composerSendKey = composerSendKey,
        hardwareKeyboardConnected = hardwareKeyboardConnected,
        dismissKeyboardOnBlur = dismissKeyboardOnBlur,
        attachmentPreviewEnabled = attachmentPreviewEnabled,
        agentStatusResolver = agentStatusResolver,
        insertMentionRequest = insertMentionRequest,
        onInsertMentionConsumed = onInsertMentionConsumed,
        onSuggestionDemandChanged = onSuggestionDemandChanged,
        initialMentionActionDetailsVisible = initialMentionActionDetailsVisible,
        externalNativeEditingStateReader = externalNativeEditingStateReader,
        frameEdge = frameEdge,
        autofocusOnOpen = autofocusOnOpen,
    )
    }
}

@Composable
internal fun ThreadComposerContentLeaf(
    surface: ThreadComposerSurface,
    state: ThreadComposerUiState,
    editorOwner: ThreadComposerEditorOwner,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    onSendRequest: ((ThreadComposerSendRequest) -> ThreadComposerSendAdmission)? = null,
    onKeyboardHeightChange: (Float) -> Unit = {},
    contentPaddingTop: Dp = ThreadComposerStandaloneTopPadding,
    contentPaddingBottom: Dp = ThreadComposerStandaloneBottomPadding,
    hostPaddingHorizontal: Dp = 0.dp,
    hostPaddingTop: Dp = 0.dp,
    keyboardLiftBottomContentPadding: Dp? = null,
    composerSendKeyEnabled: Boolean = false,
    composerSendKey: RaftComposerSendKey = RaftComposerSendKey.Default,
    hardwareKeyboardConnected: Boolean = rememberRaftComposerHasHardwareKeyboard(),
    dismissKeyboardOnBlur: Boolean = false,
    attachmentPreviewEnabled: Boolean,
    agentStatusResolver: RaftAgentStatusResolver = EmptyRaftAgentStatusResolver,
    insertMentionRequest: ThreadComposerInsertMentionRequest? = null,
    onInsertMentionConsumed: (ThreadComposerInsertMentionRequest) -> Unit = {},
    onSuggestionDemandChanged: (ThreadComposerSuggestionDemand) -> Unit = {},
    initialMentionActionDetailsVisible: Boolean = false,
    externalNativeEditingStateReader: RaftTextFieldNativeEditingStateReader? = null,
    frameEdge: (@Composable (composing: Boolean, focused: Boolean, stackedAbove: Dp) -> Unit)? = null,
    autofocusOnOpen: ComposerFocusOnOpen? = null,
) {
    // #192 trace scope extension: wrap the full composer render. Delegate to
    // ThreadComposerContentLeafBody instead of capturing all parameters inside a
    // giant non-inline @Composable lambda; keeping DEX register pressure well below
    // 256 avoids an AGP/R8 high-register truncation VerifyError on Android release APKs.
    traceMarkdownSection(RaftComposerTraceNames.COMPOSER_RENDER, state.seedText.length) {
        ThreadComposerContentLeafBody(
            surface = surface,
            state = state,
            editorOwner = editorOwner,
            onEvent = onEvent,
            onSendRequest = onSendRequest,
            onKeyboardHeightChange = onKeyboardHeightChange,
            contentPaddingTop = contentPaddingTop,
            contentPaddingBottom = contentPaddingBottom,
            hostPaddingHorizontal = hostPaddingHorizontal,
            hostPaddingTop = hostPaddingTop,
            keyboardLiftBottomContentPadding = keyboardLiftBottomContentPadding,
            composerSendKeyEnabled = composerSendKeyEnabled,
            composerSendKey = composerSendKey,
            hardwareKeyboardConnected = hardwareKeyboardConnected,
            dismissKeyboardOnBlur = dismissKeyboardOnBlur,
            attachmentPreviewEnabled = attachmentPreviewEnabled,
            agentStatusResolver = agentStatusResolver,
            insertMentionRequest = insertMentionRequest,
            onInsertMentionConsumed = onInsertMentionConsumed,
            onSuggestionDemandChanged = onSuggestionDemandChanged,
            initialMentionActionDetailsVisible = initialMentionActionDetailsVisible,
            externalNativeEditingStateReader = externalNativeEditingStateReader,
            frameEdge = frameEdge,
            autofocusOnOpen = autofocusOnOpen,
        )
    }
}

@Composable
private fun ThreadComposerContentLeafBody(
    surface: ThreadComposerSurface,
    state: ThreadComposerUiState,
    editorOwner: ThreadComposerEditorOwner,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    onSendRequest: ((ThreadComposerSendRequest) -> ThreadComposerSendAdmission)?,
    onKeyboardHeightChange: (Float) -> Unit,
    contentPaddingTop: Dp,
    contentPaddingBottom: Dp,
    hostPaddingHorizontal: Dp,
    hostPaddingTop: Dp,
    keyboardLiftBottomContentPadding: Dp?,
    composerSendKeyEnabled: Boolean,
    composerSendKey: RaftComposerSendKey,
    hardwareKeyboardConnected: Boolean,
    dismissKeyboardOnBlur: Boolean,
    attachmentPreviewEnabled: Boolean,
    agentStatusResolver: RaftAgentStatusResolver,
    insertMentionRequest: ThreadComposerInsertMentionRequest?,
    onInsertMentionConsumed: (ThreadComposerInsertMentionRequest) -> Unit,
    onSuggestionDemandChanged: (ThreadComposerSuggestionDemand) -> Unit,
    initialMentionActionDetailsVisible: Boolean,
    externalNativeEditingStateReader: RaftTextFieldNativeEditingStateReader?,
    frameEdge: (@Composable (composing: Boolean, focused: Boolean, stackedAbove: Dp) -> Unit)?,
    autofocusOnOpen: ComposerFocusOnOpen?,
) {
    val fieldState = editorOwner.textFieldState
    val editorSessionId = editorOwner.editorSessionId
    val editorAsTask = editorOwner.asTask
    val text = fieldState.text.toString()
    // Quote replies v1 multi-quote interleaved composer (botiverse/slock #16027 / #16210).
    val quoteReplyHost = LocalThreadQuoteReplyHost.current
    val voiceDictationHost = LocalThreadVoiceDictationHost.current
    val currentVoiceDictationHost by rememberUpdatedState(voiceDictationHost)
    val voiceSubmitFlush =
        rememberThreadVoiceDictationSubmitFlushCoordinator(
            host = voiceDictationHost,
            instanceId = state.instanceId,
            editorOwner = editorOwner,
        )
    // Personal dictionary: the composer text when dictation ended, diffed once on an actual send.
    val voiceDictionarySnapshot = rememberThreadVoiceDictationDictionarySnapshot(voiceDictationHost, state.instanceId) { editorOwner.text }
    var voiceDictationQuoteBlockId by remember(state.instanceId) { mutableStateOf<String?>(null) }
    LaunchedEffect(state.instanceId, editorOwner.handledCommandId) {
        if (editorOwner.handledCommandId > 0) {
            currentVoiceDictationHost?.controller?.onUserEditedComposer(editorOwner.text)
        }
    }
    val unknownQuoteAuthor = stringResource(Res.string.thread_comments_unknown_author)
    val quoteController =
        remember(state.instanceId) {
            ThreadComposerQuoteController(
                initialDraft = text,
                resolveQuoteMeta = { refId, excerpt ->
                    resolveQuoteMetaForDraft(
                        refId = refId,
                        excerpt = excerpt,
                        loadedMessages = quoteReplyHost.loadedMessages(),
                        fallbackAuthorName = unknownQuoteAuthor,
                    )
                },
            )
        }
    var quoteClearedSessionId by remember(state.instanceId) { mutableStateOf(editorSessionId) }
    if (editorSessionId != quoteClearedSessionId) {
        quoteClearedSessionId = editorSessionId
        quoteController.resetBlocks()
    }
    quoteController.syncFromExternalDraft(
        draft = text,
        resolveQuoteMeta = { refId, excerpt ->
            resolveQuoteMetaForDraft(
                refId = refId,
                excerpt = excerpt,
                loadedMessages = quoteReplyHost.loadedMessages(),
                fallbackAuthorName = unknownQuoteAuthor,
            )
        },
    )
    val isSegmentedQuoteComposer = quoteController.isSegmented
    val activeFieldState =
        if (isSegmentedQuoteComposer) {
            quoteController.activeTextFieldState() ?: fieldState
        } else {
            fieldState
        }
    val activeText = activeFieldState.text.toString()
    val activeSelection = activeFieldState.selection
    val activeRawComposition = activeFieldState.composition
    // Task v2: never sends as a task, whatever a restored draft held.
    val asTask = editorAsTask && surface.sendsAsTask
    val currentOnEvent by rememberUpdatedState(onEvent)
    var focused by remember(state.instanceId) { mutableStateOf(state.suggestionsOpen) }
    var handledFocusRequestNonce by remember(state.instanceId) { mutableStateOf(state.focusRequestNonce) }
    var handledEditorSessionId by remember(state.instanceId) { mutableStateOf(editorSessionId) }
    val keyboardInsetDpState = remember(state.instanceId) { mutableStateOf(0f) }
    // Keep the native editor identity stable while a send clears the state. The logical session
    // still fences stale callbacks below, but recreating the FocusRequester makes the host text
    // field lose first-responder status before the restore effect can run.
    val composerFocusRequester = remember(state.instanceId) { FocusRequester() }
    val composerKeyboardIntent = remember(state.instanceId) { RaftEditorKeyboardIntent() }
    var plainComposerFocusNonce by remember(state.instanceId) { mutableIntStateOf(0) }
    var pendingPlainComposerFocus by remember(state.instanceId) {
        mutableStateOf<ThreadComposerPlainFocusRequest?>(null)
    }
    val composerFocusScope = rememberCoroutineScope()
    val focusOwnerRegistry = LocalRaftInputFocusOwnerRegistry.current
    val focusManager = LocalFocusManager.current
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val windowInputGate = LocalRaftWindowPlatformInputGate.current
    val hasActiveInputSession: () -> Boolean = { windowInputGate?.hasActiveHostSession == true }
    val expandState = LocalThreadComposerExpandState.current
    val expandConversationKey = surface.expandConversationKey
    val canExpandComposer =
        expandState != null && threadComposerCanExpand(expandable = true, windowWidthDp = raftWindowWidth())
    val composerExpanded =
        expandState?.isExpanded(conversationKey = expandConversationKey, canExpand = canExpandComposer) == true
    // Expanded, the composer fills the page and the list is a fixed strip: the card stays inside.
    val mentionCardFloats = LocalThreadComposerMentionCardFloats.current && !composerExpanded
    val liveMarkdownFinePointer = LocalThreadComposerLiveMarkdownFinePointerOverride.current ?: raftPlatformHasFinePointer()
    val liveMarkdownActive =
        threadComposerLiveMarkdownActive(
            expanded = composerExpanded,
            finePointer = liveMarkdownFinePointer,
            segmented = isSegmentedQuoteComposer,
            plainText = false,
        )
    val mentionNicknamesConfig = state.mentionNicknamesConfig
    val mentionNicknamesActive = mentionNicknamesConfig != null && !isSegmentedQuoteComposer
    val mentionEditTracker = remember(state.instanceId) { ComposerMentionEditTracker() }
    val mentionRawCopyTracker = remember(state.instanceId) { ComposerRawCopySelectionTracker() }
    val pendingWrittenMentions = remember(state.instanceId) { mutableListOf<ComposerWrittenMentions>() }
    var initialDraftScannedForNicknames by remember(state.instanceId) { mutableStateOf<String?>(null) }
    val currentMentionNicknamesConfig by rememberUpdatedState(mentionNicknamesConfig)
    val currentStructuredMentions by rememberUpdatedState(state.structuredMentions)
    LaunchedEffect(state.instanceId, state.editorCommand?.id) {
        if (state.editorCommand?.kind == ThreadComposerEditorCommandKind.Clear) {
            mentionEditTracker.forgetDraftState()
            mentionRawCopyTracker.clear()
            pendingWrittenMentions.clear()
            initialDraftScannedForNicknames = null
        }
    }
    val mentionUnitStyle =
        if (mentionNicknamesActive && !liveMarkdownActive) {
            val textColor = if (state.enabled && surface.sendChannelId != null) RaftColor.TextBlack else RaftColor.ForegroundDisabled
            val chipBg = RaftAppThemeState.colors.fillMedium
            val mono = raftMonoFamilyForWeight(FontWeight.Normal)
            val bodySp = RaftType.Input.fontSize.let { if (it.isSp) it.value else 15f }
            remember(textColor, chipBg, mono, bodySp) {
                ComposerMentionUnitStyle(
                    textColor = textColor,
                    chipBackground = chipBg,
                    monoFontFamily = mono,
                    bodyFontSizeSp = bodySp,
                )
            }
        } else {
            null
        }
    val mentionNicknamesController =
        if (mentionNicknamesActive && !liveMarkdownActive && mentionUnitStyle != null) {
            remember(state.instanceId, mentionRawCopyTracker, fieldState) {
                ThreadComposerMentionNicknamesController(
                    initialStyle = mentionUnitStyle,
                    composingRangeProvider = { fieldState.composition },
                    currentRawTextProvider = { fieldState.text.toString() },
                    currentRawSelectionProvider = { fieldState.selection },
                ).also {
                    it.rawCopyTracker = mentionRawCopyTracker
                }
            }
        } else {
            null
        }
    if (mentionNicknamesController != null && mentionUnitStyle != null && mentionNicknamesConfig != null) {
        val currentFieldText = fieldState.text.toString()
        SideEffect {
            mentionNicknamesController.enabled = true
            mentionNicknamesController.style = mentionUnitStyle
            mentionNicknamesController.composingRange = fieldState.composition
            mentionNicknamesController.allHandles = mentionNicknamesConfig.allHandles
            mentionNicknamesController.syncMentionUnits(
                units = mentionNicknamesConfig.units,
                sourceText = currentFieldText,
                handlesForPlaces = mentionNicknamesConfig.allHandles,
                authoritativeSeedText = state.seedText,
            )
            mentionNicknamesController.activeTypedHandleStart = mentionEditTracker.activeTypedHandleStart
            mentionNicknamesController.rawCopyTracker = mentionRawCopyTracker
        }
    }
    // Lazy initialization (Tenny condition 7): zero work while the composer is collapsed.
    val liveMarkdownTheme = if (liveMarkdownActive) rememberLiveMarkdownEditorTheme() else null
    val liveMarkdownController =
        if (liveMarkdownActive && liveMarkdownTheme != null) {
            remember(state.instanceId, mentionRawCopyTracker, fieldState) {
                ThreadComposerLiveMarkdownController(
                    initialTheme = liveMarkdownTheme,
                    composingRangeProvider = { fieldState.composition },
                    currentRawTextProvider = { fieldState.text.toString() },
                    currentRawSelectionProvider = { fieldState.selection },
                ).also {
                    it.rawCopyTracker = if (mentionNicknamesActive) mentionRawCopyTracker else null
                }
            }
        } else {
            null
        }
    if (liveMarkdownController != null && liveMarkdownTheme != null) {
        val currentFieldText = fieldState.text.toString()
        SideEffect {
            liveMarkdownController.theme = liveMarkdownTheme
            liveMarkdownController.focused = focused
            liveMarkdownController.composingRange = fieldState.composition
            liveMarkdownController.mentionNames = state.structuredMentionNames
            liveMarkdownController.allMentionHandles = mentionNicknamesConfig?.allHandles.orEmpty()
            liveMarkdownController.syncMentionUnits(
                units = mentionNicknamesConfig?.units,
                sourceText = currentFieldText,
                handlesForPlaces = mentionNicknamesConfig?.allHandles.orEmpty(),
                authoritativeSeedText = state.seedText,
            )
            liveMarkdownController.activeTypedMentionStart = mentionEditTracker.activeTypedHandleStart
            liveMarkdownController.rawCopyTracker = if (mentionNicknamesActive) mentionRawCopyTracker else null
        }
    }
    LaunchedEffect(state.instanceId, state.editorCommand?.id) {
        val kind = state.editorCommand?.kind
        if (kind == ThreadComposerEditorCommandKind.Clear || kind == ThreadComposerEditorCommandKind.Replace) {
            mentionNicknamesController?.clearOptimisticMentionUnits()
            liveMarkdownController?.clearOptimisticMentionUnits()
        }
    }
    fun dispatchWrittenMentions(
        written: ComposerWrittenMentions,
        cfg: ThreadComposerMentionNicknamesConfig,
        composingRange: TextRange? = null,
    ) {
        val resolvable = if (cfg.rosterPending) written.copy(handles = emptyList()) else written
        val found = composerMentionsWritten(resolvable, cfg.owners, cfg.candidates)
        if (cfg.rosterPending) {
            val remainingMentions = written.mentions.filterNot { it in found }
            if (written.handles.isNotEmpty() || remainingMentions.isNotEmpty()) {
                pendingWrittenMentions += written.copy(mentions = remainingMentions)
            }
        }
        if (found.isNotEmpty()) {
            val activeComp = composingRange?.takeIf { !it.collapsed }
            currentOnEvent(
                ThreadComposerSyncMentionsEvent,
                encodeThreadComposerSyncMentionsEvent(
                    ThreadComposerSyncMentionsPayload(
                        add = found,
                        allHandles = cfg.allHandles.toList(),
                        composingStart = activeComp?.min,
                        composingEnd = activeComp?.max,
                    )
                ),
                null,
                null,
            )
        }
    }
    LaunchedEffect(
        state.instanceId,
        mentionNicknamesActive,
        mentionNicknamesConfig?.rosterPending,
        mentionNicknamesConfig?.owners,
    ) {
        val cfg = currentMentionNicknamesConfig
        if (!mentionNicknamesActive || cfg == null) {
            mentionRawCopyTracker.clear()
            pendingWrittenMentions.clear()
            initialDraftScannedForNicknames = null
            return@LaunchedEffect
        }
        if (cfg.rosterPending) return@LaunchedEffect
        val currentText = editorOwner.value.text
        val liveComp = normalizeThreadComposerCompositionRange(editorOwner.textFieldState.composition, currentText.length)
        if (pendingWrittenMentions.isNotEmpty()) {
            val queued = pendingWrittenMentions.toList()
            pendingWrittenMentions.clear()
            val handlesPresent = composerWrittenMentionHandles(currentText).toSet()
            for (item in queued) {
                val filteredHandles = item.handles.filter { it in handlesPresent }
                val filteredMentions =
                    item.mentions.filter { mention ->
                        composerMentionPlaces(currentText, listOf(mention.name), cfg.allHandles, liveComp).isNotEmpty()
                    }
                if (filteredHandles.isNotEmpty() || filteredMentions.isNotEmpty()) {
                    dispatchWrittenMentions(
                        item.copy(handles = filteredHandles, mentions = filteredMentions),
                        cfg,
                        liveComp,
                    )
                }
            }
        }
        // Scan existing draft text once when opening under mention_nicknames_v0 (mirrors web `opening` effect).
        if (initialDraftScannedForNicknames == null && currentText.contains('@')) {
            initialDraftScannedForNicknames = currentText
            val handles = composerWrittenMentionHandles(currentText)
            if (handles.isNotEmpty()) {
                dispatchWrittenMentions(
                    ComposerWrittenMentions(how = ComposerWrittenMentionHow.Pasted, handles = handles),
                    cfg,
                )
            }
        } else if (initialDraftScannedForNicknames == null) {
            initialDraftScannedForNicknames = currentText
        }
    }
    val suggestionPortal = LocalThreadComposerSuggestionPortal.current
    val suggestionPortalOwner = remember(state.instanceId) { ThreadComposerSuggestionPortalOwner() }
    var suggestionPortalGeneration by remember(state.instanceId, suggestionPortalOwner) { mutableStateOf(0L) }
    val suggestionSelectionDispatcher =
        remember(state.instanceId) {
            ThreadComposerSuggestionSelectionDispatcher(
                initialText = state.seedText,
                initialSelectionStart = state.seedText.length,
                initialSelectionEnd = state.seedText.length,
                initialSuggestionsEnabled = state.suggestionsEnabled
            )
        }
    LaunchedEffect(state.instanceId, quoteController.duplicateFlashNonce) {
        if (quoteController.duplicateFlashBlockId == null) return@LaunchedEffect
        delay(1200L)
        quoteController.clearDuplicateFlash()
    }
    val currentAsTask by rememberUpdatedState(asTask)
    val firstCharLatencyTracker =
        remember(state.instanceId) {
            ThreadComposerFirstCharLatencyTracker().apply {
                syncProgrammaticText(editorOwner.lastPublishedText)
            }
        }
    // One-way observation of native TextFieldState edits (user typing, IME composing/commit,
    // cursor movement, text paste) to drive draft persistence and editing-continuation suggestions
    // without ever writing back into TextFieldState.
    LaunchedEffect(state.instanceId, editorOwner) {
        var previousComposition: TextRange? = editorOwner.currentSnapshot().composition
        snapshotFlow {
            if (quoteController.isSegmented) {
                null
            } else {
                editorOwner.currentSnapshot()
            }
        }.collect { snapshot ->
            if (snapshot == null) return@collect
            if (snapshot == editorOwner.lastObservedSnapshot) {
                // Programmatic restore/clear/suggestion-pick already marked this snapshot observed:
                // sync armed state without emitting a false first_char_latency sample, and reconcile
                // activeTypedHandleStart so accepting `@artin ` does not leave it stuck at `@`.
                previousComposition = snapshot.composition
                firstCharLatencyTracker.syncProgrammaticText(snapshot.text)
                if (currentMentionNicknamesConfig != null) {
                    mentionEditTracker.onSelectionChanged(snapshot.text, snapshot.selection)
                }
                return@collect
            }
            val previousText = editorOwner.lastPublishedText
            val prevComp = previousComposition
            previousComposition = snapshot.composition
            val activeComp = normalizeThreadComposerCompositionRange(snapshot.composition, snapshot.text.length)
            val prevActiveComp = normalizeThreadComposerCompositionRange(prevComp, previousText.length)
            editorOwner.markObserved(snapshot)
            suggestionSelectionDispatcher.updateDraft(
                text = snapshot.text,
                selectionStart = snapshot.selection.start,
                selectionEnd = snapshot.selection.end,
                composition = snapshot.composition,
            )
            continueThreadComposerSuggestionsForEditing(
                portalState = suggestionPortal,
                owner = suggestionPortalOwner,
                generation = suggestionPortalGeneration,
                onFocusedChanged = { focused = it },
            )
            if (activeComp != null && prevActiveComp == null) {
                currentVoiceDictationHost?.controller?.onImeCompositionChanged(composing = true)
            }
            if (snapshot.text != previousText) {
                val shouldMeasureFirstChar = firstCharLatencyTracker.onUserTextChanged(previousText, snapshot.text)
                val firstCharStartedAt = if (shouldMeasureFirstChar) TimeSource.Monotonic.markNow() else null
                editorOwner.markObserved(snapshot, publishedText = snapshot.text)
                currentVoiceDictationHost?.controller?.onUserEditedComposer(
                    currentComposerText = snapshot.text,
                    selectionStart = snapshot.selection.min,
                    selectionEnd = snapshot.selection.max,
                )
                currentOnEvent("change", snapshot.text, currentAsTask, encodeThreadComposerCompositionMeta(activeComp))
                val cfg = currentMentionNicknamesConfig
                if (cfg != null) {
                    val prevMentions = currentStructuredMentions
                    val written =
                        mentionEditTracker.onUserEdit(
                            previousText = previousText,
                            nextText = snapshot.text,
                            nextSelection = snapshot.selection,
                            nextComposition = activeComp,
                            previousMentions = prevMentions,
                            allHandles = cfg.allHandles,
                            previousComposition = prevActiveComp,
                        )
                    if (written != null) {
                        dispatchWrittenMentions(written, cfg, activeComp)
                    } else if (prevMentions.isNotEmpty() && cfg.allHandles.isNotEmpty()) {
                        val needsPrune =
                            prevMentions.any { mention ->
                                composerMentionPlaces(snapshot.text, listOf(mention.name), cfg.allHandles, activeComp).isEmpty()
                            }
                        if (needsPrune) {
                            currentOnEvent(
                                ThreadComposerSyncMentionsEvent,
                                encodeThreadComposerSyncMentionsEvent(
                                    ThreadComposerSyncMentionsPayload(
                                        add = emptyList(),
                                        allHandles = cfg.allHandles.toList(),
                                        composingStart = activeComp?.min,
                                        composingEnd = activeComp?.max,
                                    )
                                ),
                                null,
                                null,
                            )
                        }
                    }
                }
                if (firstCharStartedAt != null) {
                    val keyToStateMs = firstCharStartedAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
                    composerFocusScope.launch {
                        withFrameNanos { }
                        val durationMs = firstCharStartedAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
                        val sample =
                            firstCharLatencyTracker.recordSample(
                                durationMs = durationMs,
                                keyToStateMs = keyToStateMs,
                            )
                        raftLogInfo(
                            ThreadComposerFirstCharLatencyTracker.PERF_TAG,
                            formatFirstCharLatencyLogLine(sample = sample),
                        )
                    }
                }
            } else if (activeComp != null) {
                currentVoiceDictationHost?.controller?.onImeCompositionChanged(composing = true)
            } else {
                // Composition ended without changing text (e.g. user committed raw Latin letters
                // directly onto `@handle`): re-evaluate structured mentions with composingRange=null
                // and record newly lost mentions so Backspace can restore them.
                val cfg = currentMentionNicknamesConfig
                val prevMentions = currentStructuredMentions
                if (prevActiveComp != null && prevMentions.isNotEmpty()) {
                    val proseDropped =
                        prevMentions.any { mention ->
                            !composerStructuredMentionStillAppears(snapshot.text, mention.name, composingRange = null)
                        }
                    if (proseDropped) {
                        currentOnEvent("change", snapshot.text, currentAsTask, null)
                    }
                    if (cfg != null) {
                        mentionEditTracker.onCompositionEnded(
                            text = snapshot.text,
                            selection = snapshot.selection,
                            previousMentions = prevMentions,
                            allHandles = cfg.allHandles,
                            previousComposition = prevActiveComp,
                        )
                        if (cfg.allHandles.isNotEmpty()) {
                            val needsPrune =
                                prevMentions.any { mention ->
                                    composerMentionPlaces(snapshot.text, listOf(mention.name), cfg.allHandles, null).isEmpty()
                                }
                            if (needsPrune) {
                                currentOnEvent(
                                    ThreadComposerSyncMentionsEvent,
                                    encodeThreadComposerSyncMentionsEvent(
                                        ThreadComposerSyncMentionsPayload(
                                            add = emptyList(),
                                            allHandles = cfg.allHandles.toList(),
                                        )
                                    ),
                                    null,
                                    null,
                                )
                            }
                        }
                    }
                } else if (cfg != null) {
                    mentionEditTracker.onSelectionChanged(snapshot.text, snapshot.selection)
                }
            }
            if (activeComp == null && prevActiveComp != null) {
                currentVoiceDictationHost?.controller?.onImeCompositionChanged(composing = false)
            }
        }
    }
    val pendingQuoteInsert = quoteReplyHost.pendingInsertRequest
    LaunchedEffect(state.instanceId, pendingQuoteInsert?.nonce) {
        val request = pendingQuoteInsert ?: return@LaunchedEffect
        val (result, serialized) = quoteController.insertQuote(request.quote, editorOwner.value)
        when (result) {
            is InsertQuoteResult.Duplicate -> quoteReplyHost.reportFeedback(ThreadComposerQuoteFeedback.Duplicate)
            is InsertQuoteResult.Limit ->
                quoteReplyHost.reportFeedback(
                    ThreadComposerQuoteFeedback.LimitReached(build.raft.app.data.MAX_INLINE_QUOTES_PER_MESSAGE)
                )
            is InsertQuoteResult.Inserted -> {
                if (serialized != null) {
                    currentVoiceDictationHost?.controller?.onUserEditedComposer(null)
                    editorOwner.applyProgrammaticText(
                        sourceSessionId = editorOwner.editorSessionId,
                        nextText = serialized,
                        cursor = serialized.length,
                        publishAsSynced = true,
                    )
                    currentOnEvent("change", serialized, currentAsTask, null)
                }
            }
        }
        quoteReplyHost.consumeInsertRequest(request)
    }
    SideEffect {
        suggestionSelectionDispatcher.updateDraft(
            text = activeText,
            selectionStart = activeSelection.start,
            selectionEnd = activeSelection.end,
            composition = activeRawComposition,
        )
    }
    val suggestionAnchorRef = remember(state.instanceId) { RaftLiveRootAnchorRef(suggestionPortalOwner) }
    // Remembered across the stack's push and pop over this page (the node reattaches, this stays):
    // a lease-bound resolver left the panel unable to place itself until the page was rebuilt.
    val suggestionAnchorResolver =
        remember(state.instanceId, suggestionAnchorRef) {
            suggestionAnchorRef.currentCaptureResolver(RaftPopoverLocalPoint.Exact(Offset.Zero))
        }
    var composerCardSize by remember(state.instanceId) { mutableStateOf(IntSize.Zero) }
    // How high what sits above the composer frame stands, in px (see the measured column below).
    var contentAboveFrameHeight by remember(state.instanceId) { mutableStateOf(0) }
    val contentAboveFrame = contentAboveFrameHeight > 0
    // The floating mention card's height in px (0 when none), above the stack and its gap.
    var floatingCardHeight by remember(state.instanceId) { mutableStateOf(0) }
    val floatStack = LocalThreadComposerFloatStack.current
    val focusCoordinator = currentRaftFocusCoordinator()
    val focusRegion = LocalRaftFocusRegion.current
    val focusModalToken = LocalRaftFocusModalToken.current
    val composerFocusTargetKey = remember(state.instanceId) { ThreadComposerFocusTargetKey(state.instanceId) }
    val latestPlatformTouchPrimary by rememberUpdatedState(
        if (autofocusOnOpen == null) !rememberComposerAutofocusOnOpen() else false
    )
    val latestAutofocusOnOpen by rememberUpdatedState(autofocusOnOpen)
    DisposableEffect(focusCoordinator, composerFocusTargetKey) {
        onDispose { focusCoordinator.cancelPending(composerFocusTargetKey) }
    }
    LaunchedEffect(state.instanceId, editorSessionId, state.focusRequestNonce) {
        val explicitFocusRequest = state.focusRequestNonce > handledFocusRequestNonce
        val editorSessionReplaced = editorSessionId != handledEditorSessionId
        val focusRequestMeta = state.focusRequestMeta
        val explicitPlan =
            if (explicitFocusRequest) {
                threadComposerSessionFocusRestorePlan(
                    explicitFocusRequest = true,
                    editorSessionReplaced = false,
                    editorFocused = focused,
                    keyboardInsetDp = keyboardInsetDpState.value,
                    explicitKeyboardMode = focusRequestMeta.keyboardMode,
                )
            } else {
                ThreadComposerSessionFocusRestorePlan(requestFocus = false, showKeyboard = false)
            }
        val transferPlan =
            if (editorSessionReplaced) {
                threadComposerSessionFocusRestorePlan(
                    explicitFocusRequest = false,
                    editorSessionReplaced = true,
                    editorFocused = focused,
                    keyboardInsetDp = keyboardInsetDpState.value,
                )
            } else {
                ThreadComposerSessionFocusRestorePlan(requestFocus = false, showKeyboard = false)
            }
        handledEditorSessionId = editorSessionId
        if (explicitFocusRequest) {
            handledFocusRequestNonce = state.focusRequestNonce
        }
        val deferredTouchPrimary = latestAutofocusOnOpen?.let { !it.policy } ?: latestPlatformTouchPrimary
        var focusedByExplicit = false
        if (explicitPlan.requestFocus) {
            val explicitDecision =
                if (focusRequestMeta.deferredTicket != null) {
                    focusCoordinator.evaluate(
                        ticket = focusRequestMeta.deferredTicket,
                        touchPrimary = deferredTouchPrimary,
                        checkEpochs = true,
                        consume = true,
                    )
                } else {
                    val ticket =
                        focusCoordinator.request(
                            targetKey = composerFocusTargetKey,
                            region = focusRegion,
                            source = focusRequestMeta.source,
                            isText = true,
                            modalToken = focusModalToken,
                        )
                    focusCoordinator.evaluate(
                        ticket = ticket,
                        touchPrimary = deferredTouchPrimary,
                        checkEpochs = false,
                        consume = true,
                    )
                }
            if (explicitDecision.isAllowed) {
                focusedByExplicit = true
                suggestionPortalGeneration =
                    resumeThreadComposerSuggestionsForEditing(
                        portalState = suggestionPortal,
                        owner = suggestionPortalOwner,
                        generation = suggestionPortalGeneration,
                        onFocusedChanged = { focused = it }
                    )
                // FocusOnly system requests suppress showKeyboardOnFocus on touch-only hosts so
                // focus moves without raising the soft keyboard (while preserving hardware CJK IME).
                if (explicitPlan.showKeyboard) {
                    composerKeyboardIntent.focusWithKeyboard(
                        focusRequester = composerFocusRequester,
                        softwareKeyboardController = softwareKeyboardController,
                        hasActiveSession = hasActiveInputSession,
                    )
                } else {
                    composerKeyboardIntent.focusWithoutKeyboard(
                        focusRequester = composerFocusRequester,
                    )
                }
            }
        } else if (explicitFocusRequest) {
            val unusedTicket = focusRequestMeta.deferredTicket
            if (unusedTicket != null && focusCoordinator.isLatest(unusedTicket)) {
                focusCoordinator.cancelPending(unusedTicket.targetKey)
            }
        }
        // Handle editor-session transfer independently from explicit requests so a FocusOnly
        // request cannot accidentally raise a dismissed IME and a dropped deferred ticket cannot
        // suppress an unrelated active-editor handoff.
        if (transferPlan.requestFocus && (!focusedByExplicit || (!explicitPlan.showKeyboard && transferPlan.showKeyboard))) {
            val transferTicket =
                focusCoordinator.request(
                    targetKey = composerFocusTargetKey,
                    region = focusRegion,
                    source = RaftFocusRequestSource.System("editor_session_transfer"),
                    isText = true,
                    modalToken = focusModalToken,
                )
            val transferDecision =
                focusCoordinator.evaluate(
                    ticket = transferTicket,
                    touchPrimary = false,
                    checkEpochs = false,
                    consume = true,
                )
            if (transferDecision.isAllowed) {
                if (!focusedByExplicit) {
                    suggestionPortalGeneration =
                        resumeThreadComposerSuggestionsForEditing(
                            portalState = suggestionPortal,
                            owner = suggestionPortalOwner,
                            generation = suggestionPortalGeneration,
                            onFocusedChanged = { focused = it }
                        )
                }
                if (transferPlan.showKeyboard) {
                    composerKeyboardIntent.focusWithKeyboard(
                        focusRequester = composerFocusRequester,
                        softwareKeyboardController = softwareKeyboardController,
                        hasActiveSession = hasActiveInputSession,
                    )
                } else if (!focusedByExplicit) {
                    composerKeyboardIntent.focusWithoutKeyboard(
                        focusRequester = composerFocusRequester,
                    )
                }
            }
        }
    }
    // Desktop / hardware keyboard: opening the conversation puts the focus here (web MessageInput
    // autoFocus). Focus only: no softwareKeyboardController.show(), unlike the explicit requests above.
    // Once per conversation (its surface and thread / channel), never per composer instance: the
    // instance id swaps when the conversation finishes loading, and that is not an open.
    ComposerAutofocusOnOpenEffect(
        conversation = surface.composerAutofocusConversationKey(),
        focus = autofocusOnOpen,
        focusRequester = composerFocusRequester,
    )
    val selectionStart = minOf(activeSelection.start, activeSelection.end).coerceIn(0, activeText.length)
    val selectionEnd = maxOf(activeSelection.start, activeSelection.end).coerceIn(0, activeText.length)
    val activeComposition = normalizeThreadComposerCompositionRange(activeRawComposition, activeText.length)
    val effectiveMentionUnits =
        if (mentionNicknamesActive && mentionNicknamesConfig != null) {
            mentionNicknamesController?.effectiveMentionUnits(mentionNicknamesConfig.units)
                ?: liveMarkdownController?.effectiveMentionUnits(mentionNicknamesConfig.units)
                ?: mentionNicknamesConfig.units
        } else {
            emptyMap()
        }
    val rawSuggestionTrigger =
        remember(activeText, selectionStart, selectionEnd, activeComposition, state.suggestionsEnabled) {
            threadComposerSuggestionTrigger(
                text = activeText,
                cursor = selectionStart,
                suggestionsEnabled = state.suggestionsEnabled,
                selectionEnd = selectionEnd,
                composition = activeComposition
            )
        }
    val triggerOwnedByMentionUnit =
        mentionNicknamesActive &&
            mentionNicknamesConfig != null &&
            composerSuggestionTriggerOwnedByMentionUnit(
                source = activeText,
                selection = activeSelection,
                trigger = rawSuggestionTrigger,
                mentionUnits = effectiveMentionUnits,
                allHandles = mentionNicknamesConfig.allHandles,
                composingRange = activeComposition,
                activeTypedHandleStart = mentionEditTracker.activeTypedHandleStart,
            )
    val suggestionTrigger =
        if (triggerOwnedByMentionUnit) {
            RaftComposerSuggestionTrigger.None
        } else {
            rawSuggestionTrigger
        }
    if (!isSegmentedQuoteComposer) {
        val visualSelection =
            when {
                liveMarkdownActive && liveMarkdownController != null && liveMarkdownTheme != null ->
                    liveMarkdownController.computeVisualSelection(
                        source = activeText,
                        selection = activeSelection,
                        isFocused = focused,
                        mentionNames = state.structuredMentionNames,
                        mentionUnits = if (mentionNicknamesActive && mentionNicknamesConfig != null) effectiveMentionUnits else null,
                        allHandles = mentionNicknamesConfig?.allHandles.orEmpty(),
                        activeComposing = activeComposition,
                        activeTypedStart = mentionEditTracker.activeTypedHandleStart,
                        editorTheme = liveMarkdownTheme,
                    )
                mentionNicknamesActive && mentionNicknamesConfig != null -> {
                    val drawableOccurrences =
                        composerDrawableMentionOccurrences(
                            source = activeText,
                            mentionUnits = effectiveMentionUnits,
                            allHandles = mentionNicknamesConfig.allHandles,
                            selection = activeSelection,
                            composingRange = activeComposition,
                            activeTypedHandleStart = mentionEditTracker.activeTypedHandleStart,
                        )
                    computeComposerVisualSelection(
                        rawSource = activeText,
                        rawSelection = activeSelection,
                        occurrences = drawableOccurrences,
                    )
                }
                else -> activeSelection
            }
        SyncComposerMentionImmSelection(
            focused = focused,
            textFieldState = fieldState,
            visualSelection = visualSelection,
            appliedTransform = {
                liveMarkdownController?.lastAppliedTransformState
                    ?: mentionNicknamesController?.lastAppliedTransformState
            },
        )
    }
    val suggestionDemand =
        when (suggestionTrigger) {
            is RaftComposerSuggestionTrigger.MemberTrigger -> ThreadComposerSuggestionDemand.Members
            is RaftComposerSuggestionTrigger.ChannelTrigger -> ThreadComposerSuggestionDemand.Channels
            RaftComposerSuggestionTrigger.None -> ThreadComposerSuggestionDemand.None
        }
    val latestSuggestionDemandChanged by rememberUpdatedState(onSuggestionDemandChanged)
    LaunchedEffect(state.instanceId, suggestionDemand) {
        latestSuggestionDemandChanged(suggestionDemand)
    }
    DisposableEffect(state.instanceId) {
        onDispose { latestSuggestionDemandChanged(ThreadComposerSuggestionDemand.None) }
    }
    var indexedMemberSuggestions by remember(state.instanceId) {
        mutableStateOf<ThreadComposerIndexedSuggestions<RaftComposerMemberItem>?>(null)
    }
    var indexedChannelSuggestions by remember(state.instanceId) {
        mutableStateOf<ThreadComposerIndexedSuggestions<RaftComposerChannelItem>?>(null)
    }
    LaunchedEffect(state.instanceId, state.memberSuggestions) {
        val source = state.memberSuggestions
        val entries =
            if (source.isEmpty()) {
                emptyList()
            } else {
                withContext(Dispatchers.Default) { source.toThreadComposerMemberSuggestionSearchEntries() }
            }
        indexedMemberSuggestions = ThreadComposerIndexedSuggestions(source = source, entries = entries)
    }
    LaunchedEffect(state.instanceId, state.channelSuggestions) {
        val source = state.channelSuggestions
        val entries =
            if (source.isEmpty()) {
                emptyList()
            } else {
                withContext(Dispatchers.Default) { source.toThreadComposerChannelSuggestionSearchEntries() }
            }
        indexedChannelSuggestions = ThreadComposerIndexedSuggestions(source = source, entries = entries)
    }
    val synchronousMemberRanking =
        remember(suggestionTrigger, state.memberSuggestions, indexedMemberSuggestions) {
            val trigger = suggestionTrigger as? RaftComposerSuggestionTrigger.MemberTrigger
            if (trigger == null || trigger.query.isBlank()) {
                null
            } else if (state.memberSuggestions.isEmpty()) {
                emptyList()
            } else if (state.memberSuggestions.size > ThreadComposerImmediateFilterMaxCandidates) {
                null
            } else {
                val entries =
                    indexedMemberSuggestions
                        ?.takeIf {
                            it.matches(state.memberSuggestions) &&
                                it.entries.size <= ThreadComposerImmediateFilterMaxCandidates
                        }
                        ?.entries
                        ?: state.memberSuggestions.toThreadComposerMemberSuggestionSearchEntries()
                rankThreadComposerMemberSuggestionEntries(
                    query = trigger.query,
                    entries = entries,
                )
            }
        }
    val synchronousChannelRanking =
        remember(suggestionTrigger, state.channelSuggestions, indexedChannelSuggestions) {
            val trigger = suggestionTrigger as? RaftComposerSuggestionTrigger.ChannelTrigger
            if (trigger == null || trigger.query.isBlank()) {
                null
            } else if (state.channelSuggestions.isEmpty()) {
                emptyList()
            } else if (state.channelSuggestions.size > ThreadComposerImmediateFilterMaxCandidates) {
                null
            } else {
                val entries =
                    indexedChannelSuggestions
                        ?.takeIf {
                            it.matches(state.channelSuggestions) &&
                                it.entries.size <= ThreadComposerImmediateFilterMaxCandidates
                        }
                        ?.entries
                        ?: state.channelSuggestions.toThreadComposerChannelSuggestionSearchEntries()
                rankThreadComposerChannelSuggestionEntries(
                    query = trigger.query,
                    entries = entries,
                )
            }
        }
    val memberRankingRequest =
        remember(suggestionTrigger, indexedMemberSuggestions, state.memberSuggestions, synchronousMemberRanking) {
            if (synchronousMemberRanking != null) {
                null
            } else {
                (suggestionTrigger as? RaftComposerSuggestionTrigger.MemberTrigger)
                    ?.takeIf { trigger -> trigger.query.isNotBlank() }
                    ?.let { trigger ->
                        indexedMemberSuggestions
                            ?.takeIf { indexed -> indexed.matches(state.memberSuggestions) }
                            ?.let { indexed -> ThreadComposerSuggestionRankingRequest(trigger.query, indexed.entries) }
                    }
            }
        }
    val channelRankingRequest =
        remember(suggestionTrigger, indexedChannelSuggestions, state.channelSuggestions, synchronousChannelRanking) {
            if (synchronousChannelRanking != null) {
                null
            } else {
                (suggestionTrigger as? RaftComposerSuggestionTrigger.ChannelTrigger)
                    ?.takeIf { trigger -> trigger.query.isNotBlank() }
                    ?.let { trigger ->
                        indexedChannelSuggestions
                            ?.takeIf { indexed -> indexed.matches(state.channelSuggestions) }
                            ?.let { indexed -> ThreadComposerSuggestionRankingRequest(trigger.query, indexed.entries) }
                    }
            }
        }
    var memberRankingResult by remember(state.instanceId) {
        mutableStateOf<ThreadComposerSuggestionRankingResult<RaftComposerMemberItem>?>(null)
    }
    var channelRankingResult by remember(state.instanceId) {
        mutableStateOf<ThreadComposerSuggestionRankingResult<RaftComposerChannelItem>?>(null)
    }
    LaunchedEffect(state.instanceId, memberRankingRequest) {
        if (memberRankingRequest == null) {
            memberRankingResult = null
        } else {
            delay(ThreadComposerSuggestionQueryDebounceMillis)
            val suggestions =
                withContext(Dispatchers.Default) {
                    rankThreadComposerMemberSuggestionEntriesCancellable(
                        query = memberRankingRequest.query,
                        entries = memberRankingRequest.entries
                    )
                }
            memberRankingResult = ThreadComposerSuggestionRankingResult(memberRankingRequest, suggestions)
        }
    }
    LaunchedEffect(state.instanceId, channelRankingRequest) {
        if (channelRankingRequest == null) {
            channelRankingResult = null
        } else {
            delay(ThreadComposerSuggestionQueryDebounceMillis)
            val suggestions =
                withContext(Dispatchers.Default) {
                    rankThreadComposerChannelSuggestionEntriesCancellable(
                        query = channelRankingRequest.query,
                        entries = channelRankingRequest.entries
                    )
                }
            channelRankingResult = ThreadComposerSuggestionRankingResult(channelRankingRequest, suggestions)
        }
    }
    val memberRankingReady =
        memberRankingRequest != null && memberRankingResult?.request === memberRankingRequest
    val channelRankingReady =
        channelRankingRequest != null && channelRankingResult?.request === channelRankingRequest
    val immediateMemberSuggestions =
        (suggestionTrigger as? RaftComposerSuggestionTrigger.MemberTrigger)
            ?.let { trigger -> immediateThreadComposerMemberSuggestions(trigger.query, state.memberSuggestions) }
            .orEmpty()
    val immediateChannelSuggestions =
        (suggestionTrigger as? RaftComposerSuggestionTrigger.ChannelTrigger)
            ?.let { trigger -> immediateThreadComposerSuggestions(trigger.query, state.channelSuggestions) }
            .orEmpty()
    val memberUsesImmediateSuggestions =
        (suggestionTrigger as? RaftComposerSuggestionTrigger.MemberTrigger)?.query?.isBlank() == true
    val channelUsesImmediateSuggestions =
        (suggestionTrigger as? RaftComposerSuggestionTrigger.ChannelTrigger)?.query?.isBlank() == true
    val effectiveMemberRankingReady = memberRankingReady || synchronousMemberRanking != null
    val effectiveChannelRankingReady = channelRankingReady || synchronousChannelRanking != null
    val filteredMemberSuggestions =
        if (suggestionTrigger is RaftComposerSuggestionTrigger.MemberTrigger) {
            displayedThreadComposerSuggestions(
                usesImmediateSuggestions = memberUsesImmediateSuggestions,
                rankingReady = effectiveMemberRankingReady,
                rankingResultSuggestions =
                    if (memberRankingReady) {
                        memberRankingResult?.suggestions.orEmpty()
                    } else {
                        synchronousMemberRanking ?: memberRankingResult?.suggestions.orEmpty()
                    },
                immediateSuggestions = immediateMemberSuggestions,
                pendingFallbackSuggestions = synchronousMemberRanking.orEmpty(),
            )
        } else {
            emptyList()
        }
    val filteredChannelSuggestions =
        if (suggestionTrigger is RaftComposerSuggestionTrigger.ChannelTrigger) {
            displayedThreadComposerSuggestions(
                usesImmediateSuggestions = channelUsesImmediateSuggestions,
                rankingReady = effectiveChannelRankingReady,
                rankingResultSuggestions =
                    if (channelRankingReady) {
                        channelRankingResult?.suggestions.orEmpty()
                    } else {
                        synchronousChannelRanking ?: channelRankingResult?.suggestions.orEmpty()
                    },
                immediateSuggestions = immediateChannelSuggestions,
                pendingFallbackSuggestions = synchronousChannelRanking.orEmpty(),
            )
        } else {
            emptyList()
        }
    val effectiveMemberSuggestionsStatus =
        threadComposerEffectiveSuggestionStatus(
            triggerActive = suggestionTrigger is RaftComposerSuggestionTrigger.MemberTrigger,
            rankingReady = effectiveMemberRankingReady,
            usesImmediateSuggestions = memberUsesImmediateSuggestions,
            sourceStatus = state.memberSuggestionsStatus
        )
    val effectiveChannelSuggestionsStatus =
        threadComposerEffectiveSuggestionStatus(
            triggerActive = suggestionTrigger is RaftComposerSuggestionTrigger.ChannelTrigger,
            rankingReady = effectiveChannelRankingReady,
            usesImmediateSuggestions = channelUsesImmediateSuggestions,
            sourceStatus = state.channelSuggestionsStatus
        )
    // Esc closed the list (web useAutocomplete `dismiss`): it stays closed until the text changes.
    var suggestionsDismissed by remember(state.instanceId, activeText) { mutableStateOf(false) }
    val suggestionPanelState =
        if (suggestionsDismissed) {
            ThreadComposerSuggestionPanelState.Hidden
        } else {
            threadComposerSuggestionPanelState(
                focused = focused,
                trigger = suggestionTrigger,
                memberCount = filteredMemberSuggestions.size,
                memberStatus = effectiveMemberSuggestionsStatus,
                channelCount = filteredChannelSuggestions.size,
                channelStatus = effectiveChannelSuggestionsStatus
            )
        }
    val suggestionSelectionContext =
        threadComposerSuggestionSelectionContext(
            text = activeText,
            selectionStart = selectionStart,
            selectionEnd = selectionEnd,
            suggestionsEnabled = state.suggestionsEnabled,
            composition = activeComposition
        )
    // The open list's keyboard highlight (web useAutocomplete `index`): the first row, and back
    // there whenever the query changes ([ThreadComposerSuggestionHighlight]).
    var suggestionHighlight by remember(state.instanceId) { mutableStateOf(ThreadComposerSuggestionHighlight()) }
    val suggestionHighlightIndex = suggestionHighlight.indexFor(suggestionTrigger)
    val suggestionRefreshRequest =
        remember(focused, suggestionTrigger) {
            threadComposerSuggestionRefreshRequest(
                focused = focused,
                trigger = suggestionTrigger
            )
        }
    LaunchedEffect(state.instanceId, suggestionRefreshRequest) {
        when (suggestionRefreshRequest) {
            ThreadComposerSuggestionRefreshRequest.Member -> onEvent("refreshMemberSuggestions", null, null, null)
            ThreadComposerSuggestionRefreshRequest.Channel -> onEvent("refreshChannelSuggestions", null, null, null)
            null -> Unit
        }
    }
    LaunchedEffect(state.instanceId, state.mentionActionNotice) {
        if (!state.mentionActionNotice.isNullOrBlank()) {
            delay(ThreadComposerMentionActionNoticeDurationMillis)
            onEvent("dismissMentionNotice", null, null, null)
        }
    }
    val composerEnabled = state.enabled && surface.sendChannelId != null
    val hasReplyTextForSend = if (isSegmentedQuoteComposer) quoteController.hasReplyText else text.isNotBlank()
    val composerAcceptsSend =
        composerEnabled &&
            state.composerMode != "sending" &&
            state.composerMode != "uploading" &&
            state.composerMode != "no_permission" &&
            !state.pendingAttachments.hasFailedThreadAttachmentUpload() &&
            !state.pendingAttachments.hasRemovingThreadAttachment() &&
            !state.pendingAttachments.hasDiscardFailedThreadAttachment()
    val canSend =
        composerAcceptsSend &&
            !voiceSubmitFlush.awaitingSubmitFlush &&
            (hasReplyTextForSend || state.pendingAttachments.isNotEmpty())
    val activeComposerSendKey =
        threadComposerActiveSendKey(
            expanded = composerExpanded,
            composerSendKey = composerSendKey,
        )
    val effectiveImeActionRequested =
        threadComposerEffectiveImeActionRequested(
            hardwareKeyboard = hardwareKeyboardConnected,
            composerSendKey = composerSendKey,
            composerSendKeyEnabled = composerSendKeyEnabled,
        )
    val composerUsesImeAction =
        threadComposerUsesImeAction(
            composerSendKeyEnabled = effectiveImeActionRequested,
            panelState = suggestionPanelState,
            memberCount = filteredMemberSuggestions.size,
            channelCount = filteredChannelSuggestions.size
        )
    // None is serialized by the Kuikly iOS bridge as a terminal "done" key. Default keeps the
    // multiline editor's native return/newline affordance when neither send nor a visible
    // suggestion owns Enter.
    val composerKeyboardOptions = KeyboardOptions(imeAction = threadComposerImeAction(composerUsesImeAction))

    fun currentActiveFieldState(): TextFieldState =
        if (quoteController.isSegmented) {
            quoteController.activeTextFieldState() ?: editorOwner.textFieldState
        } else {
            editorOwner.textFieldState
        }

    fun emitChange(nextText: String = text, nextAsTask: Boolean = asTask) {
        onEvent("change", nextText, nextAsTask, null)
    }

    fun insertMentionAtCursor(
        handle: String,
        mention: build.raft.app.data.ThreadSendMessageMention? = null,
    ): Boolean {
        val segmentedNow = quoteController.isSegmented
        val liveState = currentActiveFieldState()
        val liveText = liveState.text.toString()
        val liveSelStart = minOf(liveState.selection.start, liveState.selection.end).coerceIn(0, liveText.length)
        val liveSelEnd = maxOf(liveState.selection.start, liveState.selection.end).coerceIn(liveSelStart, liveText.length)
        val edit = applyRaftComposerDirectMentionInsert(
            text = liveText,
            selectionStart = liveSelStart,
            selectionEnd = liveSelEnd,
            handle = handle
        ) ?: return false
        currentVoiceDictationHost?.controller?.onUserEditedComposer(null)
        if (segmentedNow) {
            val serialized = quoteController.replaceActiveTextBlock(edit.text, edit.cursor)
            if (!editorOwner.applyProgrammaticText(editorOwner.editorSessionId, serialized, cursor = serialized.length, publishAsSynced = true)) {
                return false
            }
            suggestionSelectionDispatcher.updateDraft(
                text = edit.text,
                selectionStart = edit.cursor,
                selectionEnd = edit.cursor
            )
            emitChange(nextText = serialized)
            return true
        }
        val pickedUnit = mention?.let { currentMentionNicknamesConfig?.unitFor(it) }
        if (pickedUnit != null) {
            mentionNicknamesController?.addOptimisticMentionUnit(pickedUnit, expectedText = edit.text)
            liveMarkdownController?.addOptimisticMentionUnit(pickedUnit, expectedText = edit.text)
        }
        if (!editorOwner.applyProgrammaticText(editorOwner.editorSessionId, edit.text, cursor = edit.cursor, publishAsSynced = true)) {
            if (pickedUnit != null) {
                mentionNicknamesController?.removeOptimisticMentionUnit(pickedUnit.name)
                liveMarkdownController?.removeOptimisticMentionUnit(pickedUnit.name)
            }
            return false
        }
        mentionEditTracker.clearActiveTypedHandle()
        suggestionSelectionDispatcher.updateDraft(
            text = edit.text,
            selectionStart = edit.cursor,
            selectionEnd = edit.cursor
        )
        emitChange(nextText = edit.text)
        return true
    }

    fun applyMarkdownEdit(edit: ThreadComposerMarkdownEdit) {
        if (!composerEnabled) return
        val segmentedNow = quoteController.isSegmented
        val selectionOnly = edit.start == edit.end && edit.text.isEmpty()
        if (!selectionOnly) {
            currentVoiceDictationHost?.controller?.onUserEditedComposer(null)
        }
        if (segmentedNow) {
            val serialized =
                quoteController.editActiveTextBlockRange(
                    replaceStart = edit.start,
                    replaceEnd = edit.end,
                    replacement = edit.text,
                    nextCursor = edit.selectionStart,
                    nextSelectionEnd = edit.selectionEnd,
                )
            if (selectionOnly) {
                suggestionSelectionDispatcher.updateDraft(
                    text = edit.nextValue,
                    selectionStart = edit.selectionStart,
                    selectionEnd = edit.selectionEnd,
                )
                return
            }
            if (serialized == null) return
            if (!editorOwner.applyProgrammaticText(editorOwner.editorSessionId, serialized, cursor = serialized.length, publishAsSynced = true)) {
                return
            }
            suggestionSelectionDispatcher.updateDraft(
                text = edit.nextValue,
                selectionStart = edit.selectionStart,
                selectionEnd = edit.selectionEnd,
            )
            emitChange(nextText = serialized)
            return
        }
        if (
            !editorOwner.applyProgrammaticRangeEdit(
                sourceSessionId = editorOwner.editorSessionId,
                replaceStart = edit.start,
                replaceEnd = edit.end,
                replacement = edit.text,
                cursor = edit.selectionStart,
                selectionEnd = edit.selectionEnd,
                publishAsSynced = true,
            )
        ) {
            return
        }
        suggestionSelectionDispatcher.updateDraft(
            text = edit.nextValue,
            selectionStart = edit.selectionStart,
            selectionEnd = edit.selectionEnd,
        )
        if (!selectionOnly) {
            emitChange(nextText = edit.nextValue)
        }
        runCatching { composerFocusRequester.requestFocus() }
    }

    fun applyMarkdownFormat(tool: ThreadComposerMarkdownTool) {
        if (!composerEnabled) return
        val liveState =
            if (quoteController.isSegmented) {
                quoteController.activeTextFieldState() ?: return
            } else {
                editorOwner.textFieldState
            }
        val liveText = liveState.text.toString()
        val liveSelStart = minOf(liveState.selection.start, liveState.selection.end).coerceIn(0, liveText.length)
        val liveSelEnd = maxOf(liveState.selection.start, liveState.selection.end).coerceIn(liveSelStart, liveText.length)
        val edit = threadComposerMarkdownEdit(liveText, liveSelStart, liveSelEnd, tool)
        applyMarkdownEdit(edit)
    }

    fun toggleInlineMarkdownFormat(tool: ThreadComposerInlineFormatTool) {
        if (!composerEnabled) return
        val liveState =
            if (quoteController.isSegmented) {
                quoteController.activeTextFieldState() ?: return
            } else {
                editorOwner.textFieldState
            }
        val liveText = liveState.text.toString()
        val liveSelStart = minOf(liveState.selection.start, liveState.selection.end).coerceIn(0, liveText.length)
        val liveSelEnd = maxOf(liveState.selection.start, liveState.selection.end).coerceIn(liveSelStart, liveText.length)
        val edit = threadComposerFormatToggleEdit(liveText, liveSelStart, liveSelEnd, tool) ?: return
        applyMarkdownEdit(edit)
    }

    // Read by the mention effect after it waited out a composition: the field's live TextFieldState
    // and an insert that works on it.
    val latestInsertMentionAtCursor by rememberUpdatedState<(String, build.raft.app.data.ThreadSendMessageMention?) -> Boolean> { handle, mention ->
        insertMentionAtCursor(handle, mention)
    }
    val currentOnInsertMentionConsumed by rememberUpdatedState(onInsertMentionConsumed)
    LaunchedEffect(state.instanceId, insertMentionRequest?.nonce) {
        val request = insertMentionRequest ?: return@LaunchedEffect
        val mentionTicket =
            focusCoordinator.request(
                targetKey = composerFocusTargetKey,
                region = focusRegion,
                source = RaftFocusRequestSource.User("insert_mention"),
                isText = true,
                modalToken = focusModalToken,
            )
        val capturedFocusEpoch = mentionTicket.capturedFocusEpoch
        try {
            // An avatar mention mid-composition would end it and commit the raw marked text; insert
            // at the caret of the text the composition commits instead.
            val composing = currentActiveFieldState().composition != null
            ThreadComposerProgrammaticEditLog.record(
                ThreadComposerProgrammaticEditKind.Mention,
                composing = composing,
                deferred = composing,
            )
            if (composing) snapshotFlow { currentActiveFieldState().composition }.first { it == null }
            if (latestInsertMentionAtCursor(request.handle, request.mention)) {
                // After the text, as a picked suggestion: the draft keeps it while `@handle` is there.
                request.mention?.let { mention ->
                    currentOnEvent(ThreadComposerSelectMentionEvent, encodeThreadComposerMentionEvent(mention), null, null)
                }
                // The avatar long-press starts outside the composer, so the shared root may already
                // have armed an outside-focus dismissal for this pointer sequence. Mention insertion
                // is a newer explicit editing intent; invalidate that old token before refocusing so
                // pointer-up cannot clear the focus and IME that this action just restored.
                // When deferred across an IME composition, committing marked text via Space/Enter
                // advances interactionEpoch, so guard on focusEpoch and otherTextFieldFocused
                // (modal stack is already enforced by mentionDecision).
                val mentionDecision =
                    focusCoordinator.evaluate(
                        ticket = mentionTicket,
                        checkEpochs = false,
                        consume = true,
                    )
                val allowFocus =
                    mentionDecision.isAllowed &&
                        (
                            !composing ||
                                (
                                    focusCoordinator.focusEpoch == capturedFocusEpoch &&
                                        !focusCoordinator.otherTextFieldFocused
                                )
                        )
                if (allowFocus) {
                    suggestionPortalGeneration =
                        resumeThreadComposerSuggestionsForEditing(
                            portalState = suggestionPortal,
                            owner = suggestionPortalOwner,
                            generation = suggestionPortalGeneration,
                            onFocusedChanged = { focused = it }
                        )
                    focusOwnerRegistry?.cancelPendingFocusDismissalForExplicitInputIntent()
                    // Android Back can dismiss the IME while the editor remains focused. A
                    // repeated avatar mention is an explicit input intent, so arm keyboard-show
                    // intent and reassert both logical focus and the software keyboard.
                    composerKeyboardIntent.focusWithKeyboard(
                        focusRequester = composerFocusRequester,
                        softwareKeyboardController = softwareKeyboardController,
                        hasActiveSession = hasActiveInputSession,
                    )
                }
            }
            currentOnInsertMentionConsumed(request)
        } finally {
            if (focusCoordinator.isLatest(mentionTicket)) {
                focusCoordinator.cancelPending(mentionTicket.targetKey)
            }
        }
    }

    fun applyMemberSuggestion(member: RaftComposerMemberItem) {
        val context = suggestionSelectionContext ?: return
        suggestionSelectionDispatcher.selectMember(context, member)
    }

    fun applyChannelSuggestion(channel: RaftComposerChannelItem) {
        val context = suggestionSelectionContext ?: return
        suggestionSelectionDispatcher.selectChannel(context, channel)
    }

    fun commitSuggestionToken() {
        val triggerStart =
            when (val trigger = suggestionTrigger) {
                is RaftComposerSuggestionTrigger.MemberTrigger -> trigger.triggerStart
                is RaftComposerSuggestionTrigger.ChannelTrigger -> trigger.triggerStart
                RaftComposerSuggestionTrigger.None -> return
            }
        val tokenEnd =
            threadComposerSuggestionReplacementEnd(
                textLength = activeText.length,
                selectionStart = selectionStart,
                selectionEnd = selectionEnd,
                triggerStart = triggerStart,
                composition = activeComposition
            )
        commitRaftComposerSuggestionToken(
            text = activeText,
            selectionStart = selectionStart,
            selectionEnd = tokenEnd,
            triggerStart = triggerStart
        )?.let { edit ->
            // Enter / Space on an open trigger commits the typed token now, composition included.
            ThreadComposerProgrammaticEditLog.record(
                ThreadComposerProgrammaticEditKind.Token,
                composing = currentActiveFieldState().composition != null,
                deferred = false,
            )
            currentVoiceDictationHost?.controller?.onUserEditedComposer(null)
            if (isSegmentedQuoteComposer) {
                val serialized = quoteController.replaceActiveTextBlock(edit.text, edit.cursor)
                if (!editorOwner.applyProgrammaticText(editorSessionId, serialized, cursor = serialized.length, publishAsSynced = true)) return@let
                suggestionSelectionDispatcher.updateDraft(
                    text = edit.text,
                    selectionStart = edit.cursor,
                    selectionEnd = edit.cursor
                )
                suggestionPortalGeneration =
                    hideThreadComposerSuggestionsForEditingContinuation(
                        portalState = suggestionPortal,
                        owner = suggestionPortalOwner,
                        generation = suggestionPortalGeneration,
                        onFocusedChanged = { focused = it }
                    )
                emitChange(nextText = serialized)
                return@let
            }
            if (!editorOwner.applyProgrammaticText(editorSessionId, edit.text, cursor = edit.cursor, publishAsSynced = true)) return@let
            mentionEditTracker.clearActiveTypedHandle()
            suggestionSelectionDispatcher.updateDraft(
                text = edit.text,
                selectionStart = edit.cursor,
                selectionEnd = edit.cursor
            )
            suggestionPortalGeneration =
                hideThreadComposerSuggestionsForEditingContinuation(
                    portalState = suggestionPortal,
                    owner = suggestionPortalOwner,
                    generation = suggestionPortalGeneration,
                    onFocusedChanged = { focused = it }
                )
            emitChange(nextText = edit.text)
        }
    }

    fun sendComposerMessage(forceAsTask: Boolean = false) {
        val sourceSessionId = editorOwner.editorSessionId
        voiceSubmitFlush.submit(
            controller = currentVoiceDictationHost?.controller,
            isStillActive = { editorOwner.isActiveSession(sourceSessionId) },
            dispatchNow = {
                val effectiveAsTask = currentAsTask || (forceAsTask && surface.sendsAsTask)
                val segmentedAtSend = quoteController.isSegmented
                val (sendFieldValue, optimisticQuotes) =
                    if (segmentedAtSend) {
                        val activeState = quoteController.activeTextFieldState()
                        val activeSnapshot = activeState?.toRaftTextFieldValue() ?: quoteController.activeFieldValue()
                        ThreadComposerProgrammaticEditLog.record(
                            ThreadComposerProgrammaticEditKind.SendSnapshot,
                            composing = activeSnapshot.composition != null,
                            deferred = false,
                        )
                        if (activeState != null && activeSnapshot.composition != null) {
                            activeState.edit {
                                selection = activeSnapshot.selection.coercedToLength(length)
                            }
                        }
                        val committedActive = activeSnapshot.copy(composition = null)
                        val (serialized, quotes) = quoteController.buildSendPayload(activeBlockOverride = committedActive)
                        TextFieldValue(serialized, selection = TextRange(serialized.length)) to quotes
                    } else {
                        val rawComposition = editorOwner.composition
                        ThreadComposerProgrammaticEditLog.record(
                            ThreadComposerProgrammaticEditKind.SendSnapshot,
                            composing = rawComposition != null,
                            deferred = false,
                        )
                        editorOwner.finishCompositionForActionBoundary() to null
                    }
                if (segmentedAtSend) {
                    if (!editorOwner.applyProgrammaticText(
                            sourceSessionId = sourceSessionId,
                            nextText = sendFieldValue.text,
                            cursor = sendFieldValue.selection.end,
                            publishAsSynced = true,
                        )
                    ) {
                        return@submit
                    }
                }
                val activeAfterSend = if (segmentedAtSend) quoteController.activeFieldValue() else sendFieldValue
                suggestionSelectionDispatcher.updateDraft(
                    text = activeAfterSend.text,
                    selectionStart = activeAfterSend.selection.start,
                    selectionEnd = activeAfterSend.selection.end,
                    composition = null,
                )
                val request =
                    ThreadComposerSendRequest(
                        editorSessionId = sourceSessionId,
                        value = sendFieldValue,
                        asTask = effectiveAsTask,
                        optimisticResolvedQuotes = optimisticQuotes,
                    )
                if (onSendRequest != null) {
                    val admission = onSendRequest.invoke(request)
                    if (admission != ThreadComposerSendAdmission.Rejected) {
                        currentVoiceDictationHost?.controller?.reportComposerSubmitted(sendFieldValue.text)
                        voiceDictionarySnapshot.onSent(currentVoiceDictationHost, sendFieldValue.text)
                        expandState?.collapse()
                    }
                } else {
                    if (sendFieldValue.text.isNotBlank()) {
                        currentVoiceDictationHost?.controller?.reportComposerSubmitted(sendFieldValue.text)
                        voiceDictionarySnapshot.onSent(currentVoiceDictationHost, sendFieldValue.text)
                    }
                    expandState?.collapse()
                    currentOnEvent("send", sendFieldValue.text, effectiveAsTask, null)
                }
            },
        )
    }

    fun handleKeyboardSend(fromHardwareEnter: Boolean, forceAsTask: Boolean = false) {
        when (
            threadComposerEnterAction(
                trigger = suggestionTrigger,
                panelState = suggestionPanelState,
                memberCount = filteredMemberSuggestions.size,
                channelCount = filteredChannelSuggestions.size,
                canSend = canSend,
                isImeComposing = threadComposerEnterDeferredByComposition(fromHardwareEnter, currentActiveFieldState().composition)
            )
        ) {
            ThreadComposerEnterAction.AcceptMemberSuggestion ->
                filteredMemberSuggestions
                    .composerMemberSuggestionCandidateAt(
                        selectedIndex = suggestionHighlight.indexFor(suggestionTrigger),
                        groupByMentionChannel = surface.memberSuggestionHeadersVisible
                    )
                    ?.let(::applyMemberSuggestion)
            ThreadComposerEnterAction.AcceptChannelSuggestion ->
                filteredChannelSuggestions
                    .getOrNull(
                        threadComposerSuggestionSelectedIndex(
                            suggestionHighlight.indexFor(suggestionTrigger),
                            filteredChannelSuggestions.size
                        )
                    )
                    ?.let(::applyChannelSuggestion)
            ThreadComposerEnterAction.CommitSuggestionToken -> commitSuggestionToken()
            ThreadComposerEnterAction.Send -> sendComposerMessage(forceAsTask = forceAsTask)
            ThreadComposerEnterAction.Noop -> Unit
        }
    }

    // ↑ ↓ Enter Tab Esc on the open @ / # list, as on the web ([threadComposerSuggestionKeyAction]):
    // only while this composer's list is on screen, read when the key arrives. Enter and Tab go
    // through the row's own click, so they insert exactly what a click inserts, never send.
    val suggestionKeyPresses = remember(state.instanceId) { ThreadComposerSuggestionKeyPresses() }
    val shortcutsUseCommand = remember { raftPlatformShortcutsUseCommand() }
    val formatShortcutPresses = remember(state.instanceId) { ThreadComposerFormatShortcutPresses() }
    LaunchedEffect(composerEnabled, focused) {
        if (!composerEnabled || !focused) {
            formatShortcutPresses.clear()
        }
    }
    fun handleSuggestionKeyDown(key: Key, shift: Boolean): Boolean {
        val shown = suggestionPortal?.presentation?.takeIf { it.owner === suggestionPortalOwner }
        if (shown != null) {
            val rowCount = shown.suggestionRowCount()
            val highlight = suggestionHighlight
            val action =
                threadComposerSuggestionKeyAction(
                    key = key,
                    shift = shift,
                    panelState = shown.panelState,
                    rowCount = rowCount,
                    composing = currentActiveFieldState().composition != null,
                )
            when (action) {
                ThreadComposerSuggestionKeyAction.None -> Unit
                ThreadComposerSuggestionKeyAction.MoveUp -> {
                    suggestionHighlight = highlight.moved(suggestionTrigger, rowCount, ThreadComposerSuggestionSelectionMove.Up)
                    return true
                }
                ThreadComposerSuggestionKeyAction.MoveDown -> {
                    suggestionHighlight = highlight.moved(suggestionTrigger, rowCount, ThreadComposerSuggestionSelectionMove.Down)
                    return true
                }
                ThreadComposerSuggestionKeyAction.Pick -> {
                    shown.pickSuggestionRow(highlight.indexFor(suggestionTrigger))
                    return true
                }
                ThreadComposerSuggestionKeyAction.Dismiss -> {
                    suggestionsDismissed = true
                    return true
                }
            }
        }
        // Esc cancels active voice dictation (or a pending short-wait submit flush without
        // discarding already-visible text) before collapsing an expanded composer.
        if (key == Key.Escape && currentActiveFieldState().composition == null) {
            val activeDictation = currentVoiceDictationHost?.controller
            if (activeDictation != null && activeDictation.isAwaitingSubmitFinal()) {
                activeDictation.cancelSubmitFlush(stoppedBy = VoiceDictationStopReason.Esc)
                return true
            }
            if (activeDictation != null && activeDictation.state.value.isActive) {
                // Ends only this dictation; an earlier utterance's HTTP fallback upload keeps going.
                activeDictation.cancel(discardProvisional = true, clearFallbacks = false)
                return true
            }
        }
        // Web useComposerExpand (slock #16670): Esc collapses the expanded composer only after
        // an open suggestion list (above) or IME composition has taken its own Esc.
        if (key == Key.Escape && composerExpanded && currentActiveFieldState().composition == null) {
            expandState?.collapse()
            return true
        }
        return false
    }
    fun startComposerVoiceDictation(
        deferStartMode: Boolean,
        mode: VoiceDictationSessionMode = VoiceDictationSessionMode.Tap,
    ) {
        startThreadComposerVoiceDictation(
            host = currentVoiceDictationHost,
            composerEnabled = composerEnabled,
            editorOwner = editorOwner,
            quoteController = quoteController,
            suggestionSelectionDispatcher = suggestionSelectionDispatcher,
            onQuoteBlockIdChanged = { voiceDictationQuoteBlockId = it },
            onEmitChange = { nextText -> currentOnEvent("change", nextText, currentAsTask, null) },
            deferStartMode = deferStartMode,
            mode = mode,
            isComposerFocused = focused,
            onRequestFocusWithoutKeyboard = { segmentedBlockId, selStart, selEnd ->
                focusThreadComposerForVoiceDictation(
                    focusCoordinator = focusCoordinator,
                    targetKey = composerFocusTargetKey,
                    region = focusRegion,
                    modalToken = focusModalToken,
                    focusOwnerRegistry = focusOwnerRegistry,
                    composerFocusScope = composerFocusScope,
                    composerKeyboardIntent = composerKeyboardIntent,
                    composerFocusRequester = composerFocusRequester,
                    quoteController = quoteController,
                    segmentedBlockId = segmentedBlockId,
                    selStart = selStart,
                    selEnd = selEnd,
                )
            },
        )
    }

    ThreadComposerGameControllerPushToTalkEffect(
        voiceDictationHost = voiceDictationHost,
        voiceSubmitFlush = voiceSubmitFlush,
        instanceId = state.instanceId,
        editorOwner = editorOwner,
        composerEnabled = composerEnabled,
        isComposerFocused = focused,
        canSend = { composerAcceptsSend },
        onStartVoiceDictation = {
            startComposerVoiceDictation(
                deferStartMode = false,
                mode = VoiceDictationSessionMode.Hold,
            )
        },
        onSendComposerMessage = { sendComposerMessage() },
    )

    val composerKeyboardActions =
        if (composerUsesImeAction) {
            KeyboardActions(onSend = { handleKeyboardSend(fromHardwareEnter = this === RaftHardwareEnterKeyboardActionScope) })
        } else {
            KeyboardActions.Default
        }

    val memberSuggestionTitle = surface.memberSuggestionTitle()
    val memberPanelEntryCount =
        remember(surface.memberSuggestionHeadersVisible, memberSuggestionTitle, filteredMemberSuggestions) {
            if (surface.memberSuggestionHeadersVisible) {
                composerMemberSuggestionPanelEntries(memberSuggestionTitle, filteredMemberSuggestions).entries.size
            } else {
                filteredMemberSuggestions.size
            }
        }
    val suggestionPanelHeight =
        remember(
            suggestionPanelState,
            surface.memberSuggestionHeadersVisible,
            memberPanelEntryCount,
            filteredChannelSuggestions.size
        ) {
            composerSuggestionPanelHeight(
                panelState = suggestionPanelState,
                memberCount = filteredMemberSuggestions.size,
                channelCount = filteredChannelSuggestions.size,
                includeMemberHeader = surface.memberSuggestionHeadersVisible,
                memberPanelEntryCount = memberPanelEntryCount
            )
        }
    val density = LocalDensity.current
    val composerImeInsets = WindowInsets.ime
    val composerHostIme = LocalRaftHostImeInsets.current
    val isComposerKeyboardOpen: () -> Boolean = {
        raftImeBottomPx(composerImeInsets, composerHostIme, density) > 0
    }
    val currentDismissSuggestions by rememberUpdatedState<() -> Unit> {
        dismissThreadComposerSuggestionsForFocusLoss(
            portalState = suggestionPortal,
            owner = suggestionPortalOwner,
            generation = suggestionPortalGeneration,
            onFocusedChanged = { focused = it }
        )
        focusManager.clearFocus(force = true)
    }
    val dismissSuggestionPopover =
        remember(suggestionPortalOwner) { { currentDismissSuggestions() } }
    val selectMemberSuggestion =
        remember(suggestionPortalOwner, suggestionSelectionDispatcher) {
            { context: ThreadComposerSuggestionSelectionContext, member: RaftComposerMemberItem ->
                suggestionSelectionDispatcher.selectMember(context, member)
                Unit
            }
        }
    val selectChannelSuggestion =
        remember(suggestionPortalOwner, suggestionSelectionDispatcher) {
            { context: ThreadComposerSuggestionSelectionContext, channel: RaftComposerChannelItem ->
                suggestionSelectionDispatcher.selectChannel(context, channel)
                Unit
            }
        }
    val suggestionPresentation =
        if (
            suggestionPanelState != ThreadComposerSuggestionPanelState.Hidden &&
            suggestionSelectionContext != null &&
            composerCardSize.width > 0 &&
            composerCardSize.height > 0
        ) {
            ThreadComposerSuggestionPresentation(
                owner = suggestionPortalOwner,
                generation = suggestionPortalGeneration,
                anchorResolver = suggestionAnchorResolver,
                selectionContext = suggestionSelectionContext,
                contentSize =
                    Size(
                        width = composerCardSize.width.toFloat(),
                        height = with(density) { suggestionPanelHeight.toPx() }
                    ),
                panelState = suggestionPanelState,
                surface = surface,
                memberSuggestions = filteredMemberSuggestions,
                memberSelectedIndex = suggestionHighlightIndex,
                memberErrorCode = state.memberSuggestionsErrorCode,
                channelSuggestions = filteredChannelSuggestions,
                channelSelectedIndex = suggestionHighlightIndex,
                channelErrorCode = state.channelSuggestionsErrorCode,
                agentStatusResolver = agentStatusResolver,
                onDismiss = dismissSuggestionPopover,
                onMemberClick = selectMemberSuggestion,
                onChannelClick = selectChannelSuggestion
            )
        } else {
            null
        }
    SideEffect {
        suggestionSelectionDispatcher.updateComposition(
            suggestionsEnabled = state.suggestionsEnabled,
            memberSuggestions = filteredMemberSuggestions,
            channelSuggestions = filteredChannelSuggestions,
            onCommit = onCommit@ { edit ->
                // A tapped suggestion replaces the typed query, composition included: the tap is
                // the commit, so it is not held back.
                ThreadComposerProgrammaticEditLog.record(
                    ThreadComposerProgrammaticEditKind.Suggestion,
                    composing = currentActiveFieldState().composition != null,
                    deferred = false,
                )
                currentVoiceDictationHost?.controller?.onUserEditedComposer(null)
                if (isSegmentedQuoteComposer) {
                    val serialized = quoteController.replaceActiveTextBlock(edit.text, edit.cursor)
                    if (!editorOwner.applyProgrammaticText(editorSessionId, serialized, cursor = serialized.length, publishAsSynced = true)) return@onCommit
                    suggestionSelectionDispatcher.updateDraft(
                        text = edit.text,
                        selectionStart = edit.cursor,
                        selectionEnd = edit.cursor
                    )
                    onEvent("change", serialized, asTask, null)
                    edit.mention?.let { mention -> onEvent(ThreadComposerSelectMentionEvent, encodeThreadComposerMentionEvent(mention), asTask, null) }
                    return@onCommit
                }
                val pickedUnit =
                    edit.mention?.let { mention ->
                        currentMentionNicknamesConfig?.unitFor(mention)
                    }
                if (pickedUnit != null) {
                    mentionNicknamesController?.addOptimisticMentionUnit(pickedUnit, expectedText = edit.text)
                    liveMarkdownController?.addOptimisticMentionUnit(pickedUnit, expectedText = edit.text)
                }
                if (!editorOwner.applyProgrammaticText(editorSessionId, edit.text, cursor = edit.cursor, publishAsSynced = true)) {
                    if (pickedUnit != null) {
                        mentionNicknamesController?.removeOptimisticMentionUnit(pickedUnit.name)
                        liveMarkdownController?.removeOptimisticMentionUnit(pickedUnit.name)
                    }
                    return@onCommit
                }
                mentionEditTracker.clearActiveTypedHandle()
                suggestionSelectionDispatcher.updateDraft(
                    text = edit.text,
                    selectionStart = edit.cursor,
                    selectionEnd = edit.cursor
                )
                onEvent("change", edit.text, asTask, null)
                // After the text: the draft keeps a mention only while its `@handle` is in the text.
                edit.mention?.let { mention -> onEvent(ThreadComposerSelectMentionEvent, encodeThreadComposerMentionEvent(mention), asTask, null) }
            }
        )
        if (suggestionPresentation == null) {
            suggestionPortal?.clear(suggestionPortalOwner, suggestionPortalGeneration)
        } else {
            suggestionPortal?.show(suggestionPresentation)
        }
    }
    DisposableEffect(suggestionPortal, suggestionPortalOwner) {
        onDispose { suggestionPortal?.release(suggestionPortalOwner) }
    }

    val hostBottomPaddingModifier =
        remember(keyboardLiftBottomContentPadding, keyboardInsetDpState) {
            if (keyboardLiftBottomContentPadding == null) {
                Modifier
            } else {
                Modifier.layout { measurable, constraints ->
                    val bottomPx =
                        threadComposerHostKeyboardLiftBottomPadding(
                            keyboardInsetDp = keyboardInsetDpState.value,
                            bottomContentPadding = keyboardLiftBottomContentPadding,
                        ).roundToPx().coerceAtLeast(0)
                    val placeable = measurable.measure(constraints.offset(vertical = -bottomPx))
                    val width = constraints.constrainWidth(placeable.width)
                    val height = constraints.constrainHeight(placeable.height + bottomPx)
                    layout(width, height) { placeable.placeRelative(0, 0) }
                }
            }
        }

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .then(if (composerExpanded) Modifier.fillMaxHeight().testTag(ThreadComposerExpandedSurfaceTestTag) else Modifier)
                .retainInputFocusForInteractions()
                .background(RaftColor.Canvas)
                .then(hostBottomPaddingModifier)
                .padding(
                    start = hostPaddingHorizontal,
                    top = hostPaddingTop,
                    end = hostPaddingHorizontal,
                ),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (composerExpanded) Modifier.fillMaxHeight() else Modifier)
                .padding(top = contentPaddingTop, bottom = contentPaddingBottom)
        ) {
            val onOpenMentionDetails: () -> Unit = {
                currentDismissSuggestions()
                softwareKeyboardController?.hide()
            }
            // The mention prompt card floats over the end of the list, pinned above the composer:
            // it takes no room, so it coming or going moves neither the list nor the composer
            // (artin, #proj-mobile:7ebe2479).
            val showsFloatingCard = mentionCardFloats && state.pendingMentionActions.isNotEmpty()
            LaunchedEffect(showsFloatingCard) {
                if (!showsFloatingCard) floatingCardHeight = 0
            }
            if (showsFloatingCard) {
                ThreadComposerFloatingCard(
                    onHeightChanged = { nextHeight ->
                        if (floatingCardHeight != nextHeight) floatingCardHeight = nextHeight
                    },
                ) {
                    ThreadComposerPendingMentionCard(
                        state = state,
                        surface = surface,
                        initialMentionActionDetailsVisible = initialMentionActionDetailsVisible,
                        onEvent = onEvent,
                        onOpenMentionDetails = onOpenMentionDetails,
                    )
                }
            }
            // Everything stacked above the composer frame (status, attachment tray, mention
            // notice): measured, so whatever sits on the frame's top edge (the otter)
            // can lie on top of any of it, clear of its buttons, without listing them (artin 11-02).
            ThreadComposerAboveFrameStack(
                voiceDictationHost = voiceDictationHost,
                composerEnabled = composerEnabled,
                state = state,
                attachmentPreviewEnabled = attachmentPreviewEnabled,
                surface = surface,
                initialMentionActionDetailsVisible = initialMentionActionDetailsVisible,
                mentionCardFloats = mentionCardFloats,
                onEvent = onEvent,
                onOpenMentionDetails = onOpenMentionDetails,
                onHeightChanged = { nextHeight ->
                    if (contentAboveFrameHeight != nextHeight) contentAboveFrameHeight = nextHeight
                },
            )
            Box(
                modifier =
                    Modifier
                        // The 6dp gap to what is stacked above, only when something is.
                        .padding(top = if (contentAboveFrame) 6.dp else 0.dp)
                        .fillMaxWidth()
                        .then(if (composerExpanded) Modifier.weight(1f) else Modifier)
                        .raftCaptureLiveRootAnchor(suggestionAnchorRef) { nextSize ->
                            if (composerCardSize != nextSize) composerCardSize = nextSize
                        }
            ) {
                // raft-ui `Composer`: card layer, container radius, 1.5dp line-strong edge,
                // no shadow. Expanded (slock #16767, cindyz Option A): keeps its framed ink border
                // and grows up the column with a top Markdown format row, editor filling height.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (composerExpanded) Modifier.fillMaxHeight() else Modifier)
                        .raftControlSurface(
                            fill = RaftColor.Card,
                            border = RaftColor.BorderBlack,
                            radius = RaftAppRadius.Container
                        )
                        .testTag(ThreadComposerCardTestTag)
                        .raftSlot("composer-frame")
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                                val activeDictation = currentVoiceDictationHost?.controller
                                if (activeDictation != null && activeDictation.isAwaitingSubmitFinal()) {
                                    activeDictation.cancelSubmitFlush(stoppedBy = VoiceDictationStopReason.Esc)
                                    return@onPreviewKeyEvent true
                                }
                            }
                            false
                        }
                        // Blank-area tap only forwards focus to the editor. No indication: the
                        // default one paints the whole card gray (pressed/focused overlay); raft-ui
                        // shows composer focus through the editor caret, not a fill.
                        // raw-click: blank-area tap only forwards focus to the editor; composer focus shows as the caret, not a fill
                        .clickable(
                            enabled = composerEnabled,
                            interactionSource = rememberRaftInteractionSource(),
                            indication = null
                        ) {
                            val tapTicket =
                                focusCoordinator.request(
                                    targetKey = composerFocusTargetKey,
                                    region = focusRegion,
                                    source = RaftFocusRequestSource.User("composer_tap"),
                                    isText = true,
                                    modalToken = focusModalToken,
                                )
                            if (focusCoordinator.evaluate(tapTicket, checkEpochs = false, consume = true).isAllowed) {
                                composerFocusScope.launch {
                                    composerKeyboardIntent.focusWithKeyboard(
                                        focusRequester = composerFocusRequester,
                                        softwareKeyboardController = softwareKeyboardController,
                                        hasActiveSession = hasActiveInputSession,
                                    )
                                }
                            }
                        }
                        .padding(
                            start = ThreadComposerCardPadding,
                            top = if (composerExpanded) ThreadComposerCardPaddingBottom else ThreadComposerCardPadding,
                            end = ThreadComposerCardPadding,
                            bottom = ThreadComposerCardPaddingBottom
                        ),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (composerExpanded) {
                        val activeInlineFormats by
                            remember(isSegmentedQuoteComposer, quoteController, editorOwner) {
                                derivedStateOf {
                                    val live =
                                        if (isSegmentedQuoteComposer) {
                                            quoteController.activeTextFieldState() ?: editorOwner.textFieldState
                                        } else {
                                            editorOwner.textFieldState
                                        }
                                    val text = live.text.toString()
                                    val sel = live.selection
                                    threadComposerActiveFormats(text, sel.start, sel.end)
                                }
                            }
                        ThreadComposerFormatBar(
                            enabled = composerEnabled,
                            hardwareKeyboardConnected = hardwareKeyboardConnected,
                            shortcutsUseCommand = shortcutsUseCommand,
                            activeFormats = activeInlineFormats,
                            editorFocusRequester = composerFocusRequester,
                            onToggleInlineFormat = ::toggleInlineMarkdownFormat,
                            onApplyFormat = ::applyMarkdownFormat,
                            onCollapse = {
                                expandState?.collapse()
                                if (!isSegmentedQuoteComposer) {
                                    runCatching { composerFocusRequester.requestFocus() }
                                }
                            },
                        )
                    }
                    // Clear retires the logical callback session, not the native editor view. A
                    // session-keyed subtree destroys the first responder and produces a visible
                    // IME dismiss→reopen cycle on iOS.
                    key(state.instanceId) {
                        val sourceSessionId = editorSessionId
                        // A host paste of images ([ThreadComposerImagePasteRequests]): only the
                        // composer whose editor has focus takes it; it is dropped otherwise.
                        val imagePasteFocusOwner = remember { Any() }
                        DisposableEffect(imagePasteFocusOwner) {
                            onDispose { ThreadComposerImagePasteRequests.editorFocusChanged(imagePasteFocusOwner, false) }
                        }
                        val imagePasteRequests = ThreadComposerImagePasteRequests.observeCount()
                        var handledImagePasteRequests by remember { mutableIntStateOf(imagePasteRequests) }
                        LaunchedEffect(imagePasteRequests) {
                            if (imagePasteRequests == handledImagePasteRequests) return@LaunchedEffect
                            handledImagePasteRequests = imagePasteRequests
                            if (ThreadComposerImagePasteRequests.focusedOwner === imagePasteFocusOwner) {
                                onEvent(ThreadComposerPasteAttachmentsAction, null, null, null)
                            }
                        }
                        val imagePasteClipboard = LocalClipboard.current as? ThreadComposerImagePasteClipboard
                        // Paste with only images on the clipboard: intercept the placeholder inside
                        // InputTransformation so it is reverted atomically before ever committing
                        // to TextFieldState, and open the images in the editor instead.
                        val imagePasteInputTransformation =
                            remember(imagePasteClipboard) {
                                imagePasteClipboard?.let { clipboard ->
                                    InputTransformation {
                                        if (clipboard.consumePlaceholderPaste() &&
                                            threadComposerIsImagePastePlaceholderEdit(
                                                previousText = originalText,
                                                previousSelection = originalSelection,
                                                changedText = asCharSequence(),
                                                changedSelection = selection,
                                            )
                                        ) {
                                            revertAllChanges()
                                            if (ThreadComposerImagePasteRequests.claim(ThreadComposerImagePasteRoute.Placeholder)) {
                                                currentOnEvent(ThreadComposerPasteAttachmentsAction, null, null, null)
                                            }
                                        }
                                    }
                                }
                            }
                        if (isSegmentedQuoteComposer) {
                            if (pendingPlainComposerFocus != null) {
                                LaunchedEffect(pendingPlainComposerFocus?.nonce) {
                                    pendingPlainComposerFocus = null
                                }
                            }
                            ThreadComposerQuoteBlocks(
                                controller = quoteController,
                                avatarLookup = quoteReplyHost.avatarLookup,
                                placeholder = localizedThreadComposerPlaceholder(state.placeholder),
                                composerEnabled = composerEnabled,
                                effectiveImeActionRequested = effectiveImeActionRequested,
                                composerKeyboardOptions = composerKeyboardOptions,
                                composerKeyboardActions = composerKeyboardActions,
                                hardwareEnterConfig =
                                    RaftHardwareEnterConfig(
                                        mode = activeComposerSendKey,
                                        hardwareKeyboard = hardwareKeyboardConnected,
                                        softEnterSends = if (composerExpanded) false else composerSendKeyEnabled,
                                        isImeComposing = { currentActiveFieldState().composition != null },
                                        canSendAsTask = surface.showTaskButton && surface.sendsAsTask,
                                        onSend = { handleKeyboardSend(fromHardwareEnter = true) },
                                        onSendAsTask = { handleKeyboardSend(fromHardwareEnter = true, forceAsTask = true) },
                                    ),
                                nativeEditingStateReader = externalNativeEditingStateReader,
                                inputTransformation = imagePasteInputTransformation,
                                suggestionKeyPresses = suggestionKeyPresses,
                                onSuggestionKeyDown = { key, shift -> handleSuggestionKeyDown(key, shift) },
                                shortcutsUseCommand = shortcutsUseCommand,
                                formatShortcutPresses = formatShortcutPresses,
                                onToggleInlineFormat = ::toggleInlineMarkdownFormat,
                                onKeyboardHeightChange = { heightDp ->
                                    val nextInset =
                                        dispatchThreadComposerHostKeyboardInset(
                                            nextInsetDp = heightDp,
                                            onKeyboardHeightChange = onKeyboardHeightChange,
                                        )
                                    if (nextInset != keyboardInsetDpState.value) {
                                        keyboardInsetDpState.value = nextInset
                                    }
                                },
                                isKeyboardOpen = isComposerKeyboardOpen,
                                onActiveTextChange = { blockId, activeState, serialized ->
                                    editorOwner.applyProgrammaticText(
                                        sourceSessionId = sourceSessionId,
                                        nextText = serialized,
                                        cursor = serialized.length,
                                        publishAsSynced = true,
                                    )
                                    suggestionSelectionDispatcher.updateDraft(
                                        text = activeState.text.toString(),
                                        selectionStart = activeState.selection.start,
                                        selectionEnd = activeState.selection.end,
                                        composition = activeState.composition,
                                    )
                                    continueThreadComposerSuggestionsForEditing(
                                        portalState = suggestionPortal,
                                        owner = suggestionPortalOwner,
                                        generation = suggestionPortalGeneration,
                                        onFocusedChanged = { focused = it }
                                    )
                                    currentVoiceDictationHost?.controller?.onUserEditedComposer(
                                        currentComposerText = if (blockId == voiceDictationQuoteBlockId) activeState.text.toString() else null,
                                        selectionStart = if (blockId == voiceDictationQuoteBlockId) activeState.selection.min else null,
                                        selectionEnd = if (blockId == voiceDictationQuoteBlockId) activeState.selection.max else null,
                                    )
                                    emitChange(nextText = serialized)
                                },
                                onActiveFocus = {
                                    acceptThreadComposerEditorSessionUiEvent(
                                        sourceSessionId = sourceSessionId,
                                        isActiveSession = editorOwner::isActiveSession,
                                    ) {
                                        suggestionPortalGeneration =
                                            resumeThreadComposerSuggestionsForEditing(
                                                portalState = suggestionPortal,
                                                owner = suggestionPortalOwner,
                                                generation = suggestionPortalGeneration,
                                                onFocusedChanged = { focused = it }
                                            )
                                        if (composerEnabled) {
                                            currentVoiceDictationHost?.onComposerFocusPrewarm?.invoke()
                                        }
                                    }
                                },
                                onActiveBlur = { _, collapsedSerialized ->
                                    if (collapsedSerialized != null) {
                                        editorOwner.applyProgrammaticText(
                                            sourceSessionId = sourceSessionId,
                                            nextText = collapsedSerialized,
                                            cursor = collapsedSerialized.length,
                                            publishAsSynced = true,
                                        )
                                        emitChange(nextText = collapsedSerialized)
                                    }
                                },
                                onSerializedCommit = { serialized, focusOffset ->
                                    val cursorPos =
                                        if (quoteController.isSegmented) {
                                            serialized.length
                                        } else {
                                            (focusOffset ?: serialized.length).coerceIn(0, serialized.length)
                                        }
                                    editorOwner.applyProgrammaticText(
                                        sourceSessionId = sourceSessionId,
                                        nextText = serialized,
                                        cursor = cursorPos,
                                        publishAsSynced = true,
                                    )
                                    currentVoiceDictationHost?.controller?.onUserEditedComposer(
                                        if (voiceDictationQuoteBlockId == null && !quoteController.isSegmented) serialized else null,
                                    )
                                    emitChange(nextText = serialized)
                                    if (!quoteController.isSegmented) {
                                        val raiseKeyboard = isComposerKeyboardOpen()
                                        // Prime keyboard-show intent before the plain TextField mounts
                                        // so frame 1 commits the right showKeyboardOnFocus with zero
                                        // extra frame delay, then defer requestFocus until the plain
                                        // branch has actually attached composerFocusRequester.
                                        if (raiseKeyboard) {
                                            composerKeyboardIntent.clearSuppression()
                                        } else {
                                            composerKeyboardIntent.suppressForFocusOnly()
                                        }
                                        plainComposerFocusNonce += 1
                                        pendingPlainComposerFocus =
                                            ThreadComposerPlainFocusRequest(
                                                nonce = plainComposerFocusNonce,
                                                raiseKeyboard = raiseKeyboard,
                                            )
                                    }
                                },
                                onJumpToQuotedMessage = quoteReplyHost.onJumpToQuotedMessage,
                                onPasteAttachments = {
                                    onEvent(ThreadComposerPasteAttachmentsAction, null, null, null)
                                },
                                voiceDictationHost = voiceDictationHost,
                                voiceDictationTargetBlockId = voiceDictationQuoteBlockId,
                                fill = composerExpanded,
                                modifier = if (composerExpanded) Modifier.weight(1f) else Modifier,
                            )
                        } else {
                        ThreadComposerPlainFocusHandoffEffect(
                            request = pendingPlainComposerFocus,
                            composerFocusRequester = composerFocusRequester,
                            composerKeyboardIntent = composerKeyboardIntent,
                            softwareKeyboardController = softwareKeyboardController,
                            hasActiveInputSession = hasActiveInputSession,
                            onConsumed = { consumedNonce ->
                                if (pendingPlainComposerFocus?.nonce == consumedNonce) {
                                    pendingPlainComposerFocus = null
                                }
                            },
                        )
                        // Hebrew, Arabic: right to left from the first letter, skipping mentions (slock #15039).
                        val composerDirection = remember(text) { raftTextDirection(text) }
                        val composerLayoutDirection =
                            composerDirection.toComposeLayoutDirection(LocalLayoutDirection.current)
                        val plainTextFieldScrollState = rememberScrollState()
                        val plainTextLayoutState = remember { mutableStateOf<TextLayoutResult?>(null) }
                        val activeMentionPillBackgroundColor =
                            when {
                                !mentionNicknamesActive -> Color.Unspecified
                                liveMarkdownController != null -> liveMarkdownTheme?.mentionUnitBackground ?: Color.Unspecified
                                else -> mentionUnitStyle?.chipBackground ?: Color.Unspecified
                            }
                        val plainMentionPillBackgroundModifier =
                            Modifier.composerMentionPillBackground(
                                enabled = mentionNicknamesActive && (liveMarkdownController != null || mentionNicknamesController != null),
                                renderedMentionsProvider = {
                                    liveMarkdownController?.readRenderedMentionSnapshot()
                                        ?: mentionNicknamesController?.readRenderedMentionSnapshot()
                                        ?: ComposerRenderedMentionSnapshot.Empty
                                },
                                layoutResultProvider = { plainTextLayoutState.value },
                                scrollState = plainTextFieldScrollState,
                                chipBackground = activeMentionPillBackgroundColor,
                                singleLine = false,
                            )
                        val plainVoiceDictationComposingModifier =
                            rememberVoiceDictationComposingUnderlineModifier(
                                host = if (voiceDictationQuoteBlockId == null) voiceDictationHost else null,
                                activeText = text,
                                imeComposing = fieldState.composition != null,
                                layoutResultProvider = { plainTextLayoutState.value },
                                scrollState = plainTextFieldScrollState,
                                singleLine = false,
                            )
                        val mentionBackspaceInputTransformation =
                            remember(
                                mentionEditTracker,
                                fieldState,
                                quoteController,
                                mentionNicknamesController,
                                liveMarkdownController,
                            ) {
                                composerMentionAtomicBackspaceInputTransformation(
                                    enabled = { currentMentionNicknamesConfig != null && !quoteController.isSegmented },
                                    isComposing = {
                                        normalizeThreadComposerCompositionRange(
                                            fieldState.composition,
                                            fieldState.text.length,
                                        ) != null
                                    },
                                    mentionUnits = {
                                        val cfg = currentMentionNicknamesConfig
                                        if (cfg == null) {
                                            emptyMap()
                                        } else {
                                            mentionNicknamesController?.effectiveMentionUnits(cfg.units)
                                                ?: liveMarkdownController?.effectiveMentionUnits(cfg.units)
                                                ?: cfg.units
                                        }
                                    },
                                    allHandles = { currentMentionNicknamesConfig?.allHandles.orEmpty() },
                                    activeTypedHandleStart = { mentionEditTracker.activeTypedHandleStart },
                                )
                            }
                        val plainInputTransformation =
                            remember(imagePasteInputTransformation, mentionBackspaceInputTransformation) {
                                if (imagePasteInputTransformation != null) {
                                    imagePasteInputTransformation.then(mentionBackspaceInputTransformation)
                                } else {
                                    mentionBackspaceInputTransformation
                                }
                            }
                        val baseClipboard = LocalClipboard.current
                        val mentionCopyClipboard =
                            if (mentionNicknamesActive) {
                                rememberComposerMentionCopyClipboard(
                                    delegate = baseClipboard,
                                    rawCopyTracker = mentionRawCopyTracker,
                                    isSelectionCollapsed = { fieldState.selection.collapsed },
                                )
                            } else {
                                baseClipboard
                            }
                        CompositionLocalProvider(
                            LocalLayoutDirection provides composerLayoutDirection,
                            LocalClipboard provides mentionCopyClipboard,
                        ) {
                        TextField(
                            state = fieldState,
                            placeholder = localizedThreadComposerPlaceholder(state.placeholder),
                            autoFocus = false,
                            onFocus = onFocus@ {
                                acceptThreadComposerEditorSessionUiEvent(
                                    sourceSessionId = sourceSessionId,
                                    isActiveSession = editorOwner::isActiveSession,
                                ) {
                                    suggestionPortalGeneration =
                                        resumeThreadComposerSuggestionsForEditing(
                                            portalState = suggestionPortal,
                                            owner = suggestionPortalOwner,
                                            generation = suggestionPortalGeneration,
                                            onFocusedChanged = { focused = it }
                                        )
                                    if (composerEnabled) {
                                        currentVoiceDictationHost?.onComposerFocusPrewarm?.invoke()
                                    }
                                }
                            },
                            onBlur = onBlur@ {
                                acceptThreadComposerEditorSessionUiEvent(
                                    sourceSessionId = sourceSessionId,
                                    isActiveSession = editorOwner::isActiveSession,
                                ) {
                                    dismissThreadComposerSuggestionsForFocusLoss(
                                        portalState = suggestionPortal,
                                        owner = suggestionPortalOwner,
                                        generation = suggestionPortalGeneration,
                                        onFocusedChanged = { focused = it }
                                    )
                                    if (dismissKeyboardOnBlur) {
                                        softwareKeyboardController?.hide()
                                    }
                                    onEvent("blur", null, null, null)
                                }
                            },
                            enabled = composerEnabled,
                            maxLines = if (composerExpanded) Int.MAX_VALUE else 4,
                            onTextLayout = { if (plainTextLayoutState.value != it) plainTextLayoutState.value = it },
                            // Only the preference decides the line mode. A multi-line field
                            // suppresses the IME action key, so with "return key sends" off the
                            // editor stays multi-line and Enter inserts a newline; the suggestion
                            // panel raising imeAction to Send has no effect in that mode, which is
                            // the agreed contract (accept a suggestion by tapping it instead).
                            //
                            // Known limitation: the native editor fixes its line mode once, so
                            // toggling the preference while this composer is alive does not take
                            // effect until the subtree is recreated. Changing it emits a warning
                            // from the native side rather than silently serving the old mode.
                            imeActionRequested = effectiveImeActionRequested,
                            keyboardOptions = composerKeyboardOptions,
                            keyboardActions = composerKeyboardActions,
                            hardwareEnterConfig =
                                RaftHardwareEnterConfig(
                                    mode = activeComposerSendKey,
                                    hardwareKeyboard = hardwareKeyboardConnected,
                                    softEnterSends = if (composerExpanded) false else composerSendKeyEnabled,
                                    isImeComposing = { currentActiveFieldState().composition != null },
                                    canSendAsTask = surface.showTaskButton && surface.sendsAsTask,
                                    onSend = { handleKeyboardSend(fromHardwareEnter = true) },
                                    onSendAsTask = { handleKeyboardSend(fromHardwareEnter = true, forceAsTask = true) },
                                ),
                            inputTransformation = plainInputTransformation,
                            outputTransformation =
                                liveMarkdownController?.outputTransformation
                                    ?: mentionNicknamesController?.outputTransformation,
                            traceName = "ThreadComposer",
                            // RaftType.Input uses the shared content size, same as message text.
                            textStyle = RaftType.Input.copy(
                                color = if (composerEnabled) RaftColor.TextBlack else RaftColor.ForegroundDisabled,
                                textDirection = composerDirection.toComposeTextDirection(),
                            ),
                            // Kuikly produces keyboardHeightChange from the native input node on
                            // every platform. The height is host/window geometry, not editor
                            // content state: restore the pre-session-retirement contract and never
                            // put this callback behind the text-session gate.
                            keyboardHeightChange = { params ->
                                val nextInset =
                                    dispatchThreadComposerHostKeyboardInset(
                                        nextInsetDp = params.height,
                                        onKeyboardHeightChange = onKeyboardHeightChange,
                                    )
                                if (nextInset != keyboardInsetDpState.value) {
                                    keyboardInsetDpState.value = nextInset
                                }
                            },
                            placeholderColor = RaftColor.ForegroundHint,
                            cursorBrush = SolidColor(RaftColor.TextBlack),
                            contentAlignment = if (composerExpanded) Alignment.TopStart else Alignment.CenterStart,
                            nativeEditingStateReader = externalNativeEditingStateReader,
                            // React mobile uses a one-line textarea; keep the toolbar as the touch target.
                            focusRequester = composerFocusRequester,
                            keyboardIntent = composerKeyboardIntent,
                            scrollState = plainTextFieldScrollState,
                            innerTextFieldModifier = plainMentionPillBackgroundModifier.then(plainVoiceDictationComposingModifier),
                            modifier = Modifier
                                // Where the focus is when a side thread closes (ComposerAutofocusPolicy.kt).
                                .composerReportsFocus(autofocusOnOpen)
                                .fillMaxWidth()
                                // raft-ui `composer-input` (the web's composer-textarea), for the component comparison.
                                .raftSlot("composer-input")
                                .padding(horizontal = ThreadComposerInputPaddingHorizontal)
                                .then(
                                    if (composerExpanded) {
                                        Modifier.weight(1f)
                                    } else {
                                        Modifier.heightIn(
                                            min = ThreadComposerTextFieldMinHeight,
                                            max = ThreadComposerTextFieldMaxHeight
                                        )
                                    }
                                )
                                .threadComposerImagePasteFocus(imagePasteFocusOwner)
                                .threadComposerPasteAttachments {
                                    onEvent(ThreadComposerPasteAttachmentsAction, null, null, null)
                                }
                                .threadComposerFormatShortcuts(
                                    enabled = composerEnabled,
                                    apple = shortcutsUseCommand,
                                    isComposing = { fieldState.composition != null },
                                    presses = formatShortcutPresses,
                                    onToggleFormat = ::toggleInlineMarkdownFormat,
                                )
                                // The open list's keys, ahead of the editor behaviour TextField
                                // chains after this modifier (the hardware-Enter send among it).
                                .threadComposerSuggestionKeys(suggestionKeyPresses) { key, shift ->
                                    handleSuggestionKeyDown(key, shift)
                                }
                                .threadComposerLiveMarkdownKeys(
                                    active = liveMarkdownActive,
                                    fieldState = fieldState,
                                    suggestionsOpen = suggestionPanelState != ThreadComposerSuggestionPanelState.Hidden,
                                    mentionNames = { state.structuredMentionNames },
                                )
                                .onPreviewKeyEvent { event ->
                                    if (!mentionNicknamesActive || liveMarkdownActive) return@onPreviewKeyEvent false
                                    if (event.type != KeyEventType.KeyDown || event.key != Key.Backspace) return@onPreviewKeyEvent false
                                    if (suggestionPanelState != ThreadComposerSuggestionPanelState.Hidden || fieldState.composition != null) {
                                        return@onPreviewKeyEvent false
                                    }
                                    if (event.isAltPressed || event.isCtrlPressed || event.isMetaPressed || event.isShiftPressed) {
                                        return@onPreviewKeyEvent false
                                    }
                                    val cfg = currentMentionNicknamesConfig ?: return@onPreviewKeyEvent false
                                    val effectiveUnits =
                                        mentionNicknamesController?.effectiveMentionUnits(cfg.units)
                                            ?: cfg.units
                                    val range =
                                        composerMentionAtomicBackspaceRange(
                                            source = fieldState.text.toString(),
                                            selection = fieldState.selection,
                                            mentionUnits = effectiveUnits,
                                            allHandles = cfg.allHandles,
                                            composingRange = null,
                                            activeTypedHandleStart = mentionEditTracker.activeTypedHandleStart,
                                        ) ?: return@onPreviewKeyEvent false
                                    fieldState.edit {
                                        replace(range.first, range.last + 1, "")
                                        selection = TextRange(range.first.coerceIn(0, length))
                                    }
                                    true
                                }
                                .then(
                                    if (liveMarkdownActive) {
                                        Modifier.testTag(ThreadComposerLiveMarkdownActiveTestTag)
                                    } else {
                                        Modifier
                                    }
                                )
                        )
                        }
                        }
                    }
                    if (state.hookLabels.isNotEmpty()) {
                        Text(
                            text = state.hookLabels.joinToString(" / "),
                            style = RaftType.Caption.copy(color = RaftColor.TextMutedGray),
                            color = RaftColor.TextMutedGray,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    // raft-ui `ComposerToolbar`: its buttons are embedded in the composer's frame.
                    ThreadComposerToolbarRow(
                        state = state,
                        surface = surface,
                        composerEnabled = composerEnabled,
                        isSegmentedQuoteComposer = isSegmentedQuoteComposer,
                        quoteCount = quoteController.quoteCount,
                        hardwareKeyboardConnected = hardwareKeyboardConnected,
                        composerExpanded = composerExpanded,
                        activeComposerSendKey = activeComposerSendKey,
                        asTask = asTask,
                        onToggleAsTask = { newValue ->
                            if (editorOwner.acceptAsTask(editorSessionId, newValue)) {
                                onEvent("toggleAsTask", null, newValue, null)
                            }
                        },
                        voiceDictationHost = voiceDictationHost,
                        onStartVoiceDictation = { deferStartMode ->
                            startComposerVoiceDictation(deferStartMode = deferStartMode)
                        },
                        canExpandComposer = canExpandComposer,
                        onExpandToggle = {
                            expandState?.toggle(
                                conversationKey = expandConversationKey,
                                canExpand = canExpandComposer,
                            )
                            if (!isSegmentedQuoteComposer) {
                                runCatching { composerFocusRequester.requestFocus() }
                            }
                        },
                        canSend = canSend,
                        voiceDictationFinishingSubmit = voiceSubmitFlush.awaitingSubmitFlush,
                        onSend = { sendComposerMessage() },
                        onEvent = onEvent,
                    )
                }
                // Web MessageInput `frameEdge`: drawn on the frame's top edge, after the frame (the
                // assistant's otter). Neither this box nor its parents clip, so it reaches up over the list.
                // The stack and its 6dp gap to the frame, plus whichever floats taller above it:
                // the floating mention card (pinned directly 6dp above the composer, covering any
                // status row) or the status row itself.
                val stackedAbovePx =
                    (if (contentAboveFrame) contentAboveFrameHeight + with(density) { 6.dp.roundToPx() } else 0) +
                        if (floatingCardHeight > 0) {
                            maxOf(
                                floatingCardHeight + with(density) { ThreadComposerFloatingCardGap.roundToPx() },
                                with(density) { (floatStack?.occupiedAboveComposer ?: 0.dp).roundToPx() },
                            )
                        } else {
                            0
                        }
                frameEdge?.invoke(
                    hasReplyTextForSend || state.pendingAttachments.isNotEmpty(),
                    focused,
                    with(density) { stackedAbovePx.toDp() },
                )
            }
        }
    }
}

internal data class ThreadComposerPlainFocusRequest(
    val nonce: Int,
    val raiseKeyboard: Boolean,
)

@Composable
private fun ThreadComposerPlainFocusHandoffEffect(
    request: ThreadComposerPlainFocusRequest?,
    composerFocusRequester: FocusRequester,
    composerKeyboardIntent: RaftEditorKeyboardIntent,
    softwareKeyboardController: SoftwareKeyboardController?,
    hasActiveInputSession: () -> Boolean,
    onConsumed: (Int) -> Unit,
) {
    val latestRequest by rememberUpdatedState(request)
    val latestOnConsumed by rememberUpdatedState(onConsumed)
    LaunchedEffect(request?.nonce) {
        val pending = latestRequest ?: return@LaunchedEffect
        try {
            if (pending.raiseKeyboard) {
                composerKeyboardIntent.focusWithKeyboard(
                    focusRequester = composerFocusRequester,
                    softwareKeyboardController = softwareKeyboardController,
                    hasActiveSession = hasActiveInputSession,
                )
            } else {
                composerKeyboardIntent.focusWithoutKeyboard(
                    focusRequester = composerFocusRequester,
                )
            }
        } finally {
            latestOnConsumed(pending.nonce)
        }
    }
}

@Composable
private fun ThreadComposerAboveFrameStack(
    voiceDictationHost: ThreadVoiceDictationHost?,
    composerEnabled: Boolean,
    state: ThreadComposerUiState,
    attachmentPreviewEnabled: Boolean,
    surface: ThreadComposerSurface,
    initialMentionActionDetailsVisible: Boolean,
    mentionCardFloats: Boolean,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    onOpenMentionDetails: () -> Unit,
    onHeightChanged: (Int) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().onSizeChanged { size -> onHeightChanged(size.height) },
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ThreadVoiceDictationNoticeSlot(
            host = voiceDictationHost,
            composerEditable = composerEnabled,
        )
        ThreadVoiceDictationDictionaryNoticeSlot(
            host = voiceDictationHost,
            composerEditable = composerEnabled,
        )
        state.statusLabel?.takeIf { it.isNotBlank() }?.let { status ->
            Text(
                text = localizedThreadComposerStatusLabel(status),
                style = RaftType.Caption.copy(
                    color = if (state.composerMode == "failed") RaftColor.DangerStrong else RaftColor.TextMutedGray
                ),
                color = if (state.composerMode == "failed") RaftColor.DangerStrong else RaftColor.TextMutedGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (state.pendingAttachments.isNotEmpty()) {
            ComposerAttachmentTray(
                attachments = state.pendingAttachments,
                enabled = state.enabled,
                previewEnabled = state.enabled && attachmentPreviewEnabled,
                reorderEnabled = state.attachmentReorderEnabled,
                onReorder = { order ->
                    onEvent(
                        ThreadComposerReorderAttachmentsAction,
                        encodeThreadComposerAttachmentOrder(order),
                        null,
                        null
                    )
                }
            ) { action, attachmentId ->
                onEvent(action, null, null, attachmentId)
            }
        }
        val localizedMentionActionNotice = state.localizedMentionActionNotice()
        val localizedMentionActionNoticeTitle = state.localizedMentionActionNoticeTitle()
        localizedMentionActionNotice?.let { notice ->
            MentionActionNotice(title = localizedMentionActionNoticeTitle, detail = notice)
        }
        // web MessageInput: `{isDmComposer && deliveryWarnings.length > 0 && <Banner …>}`,
        // above unresolved-mention and pending-mention notices (slock #19639).
        if (surface.showsDeliveryWarningNotice() && state.deliveryWarnings.isNotEmpty()) {
            DeliveryWarningsNotice(
                warnings = state.deliveryWarnings,
                onDismiss = { onEvent(ThreadComposerDismissDeliveryWarningsEvent, null, null, null) }
            )
        }
        // web MessageInput: `{!isDmComposer && unresolvedMentionHandles.length > 0 && <Banner …>}`,
        // between the mention notice and the pending mention actions.
        if (surface.showsUnresolvedMentionNotice() && state.unresolvedMentionHandles.isNotEmpty()) {
            UnresolvedMentionsNotice(
                handles = state.unresolvedMentionHandles,
                onDismiss = { onEvent(ThreadComposerDismissUnresolvedMentionsEvent, null, null, null) }
            )
        }
        // Floating (the default): drawn over the list by ThreadComposerFloatingCard instead.
        if (!mentionCardFloats) {
            ThreadComposerPendingMentionCard(
                state = state,
                surface = surface,
                initialMentionActionDetailsVisible = initialMentionActionDetailsVisible,
                onEvent = onEvent,
                onOpenMentionDetails = onOpenMentionDetails,
            )
        }
    }
}

@Composable
private fun ThreadComposerUiState.localizedMentionActionNotice(): String? =
    mentionActionNotice?.takeIf { it.isNotBlank() }?.let { notice ->
        if (notice == ThreadComposerMentionBatchPartialNoticeVisualMarker) {
            stringResource(Res.string.thread_composer_mention_batch_error_member_authority)
        } else {
            notice
        }
    }

@Composable
private fun ThreadComposerUiState.localizedMentionActionNoticeTitle(): String? =
    mentionActionNoticeTitle?.takeIf { it.isNotBlank() }?.let { title ->
        if (title == ThreadComposerMentionBatchPartialNoticeTitleVisualMarker) {
            stringResource(Res.string.thread_composer_mention_batch_result_summary, 1, 3)
        } else {
            title
        }
    }

/** The mention prompt card ("@X isn't in #channel · Add / Ignore"), when the last send left any. */
@Composable
private fun ThreadComposerPendingMentionCard(
    state: ThreadComposerUiState,
    surface: ThreadComposerSurface,
    initialMentionActionDetailsVisible: Boolean,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    onOpenMentionDetails: () -> Unit,
) {
    if (state.pendingMentionActions.isEmpty()) return
    val localPendingMentionTargets = LocalPendingMentionTargetMap.current
    val pendingMentionTargetMap =
        remember(localPendingMentionTargets, state.pendingMentionTargets, state.memberSuggestions) {
            buildPendingMentionTargetMap(memberSuggestions = state.memberSuggestions)
                .mergedWith(state.pendingMentionTargets)
                .mergedWith(localPendingMentionTargets)
        }
    PendingMentionActionBanner(
        actions = state.pendingMentionActions,
        pendingMentionTargetMap = pendingMentionTargetMap,
        channelLabel = surface.localizedMentionScopeChannelLabel(),
        actionStates = state.mentionActionStates,
        removingIds = state.removingMentionActionIds.toSet(),
        executingIds = state.executingMentionActionIds.toSet(),
        executingStates = state.executingMentionActionStates,
        onInvite = { resolutionId -> onEvent("inviteMention", resolutionId, null, null) },
        onNotify = { resolutionId -> onEvent("notifyMention", resolutionId, null, null) },
        onDismiss = { resolutionId -> onEvent("dismissMention", resolutionId, null, null) },
        onAddAll = { onEvent("addAllMentions", null, null, null) },
        mentionActionNoticeTitle = state.localizedMentionActionNoticeTitle(),
        mentionActionNotice = state.localizedMentionActionNotice(),
        initialDetailsVisible = initialMentionActionDetailsVisible,
        onOpenDetails = onOpenMentionDetails,
    )
}

private class RaftComposerAttachmentAction(
    val icon: RaftLucideIconName,
    val label: String,
    val longClickLabel: String? = null,
    val onLongClick: (() -> Unit)? = null,
    val onClick: () -> Unit,
)

@Composable
private fun ThreadComposerToolbarRow(
    state: ThreadComposerUiState,
    surface: ThreadComposerSurface,
    composerEnabled: Boolean,
    isSegmentedQuoteComposer: Boolean,
    quoteCount: Int,
    hardwareKeyboardConnected: Boolean,
    composerExpanded: Boolean,
    activeComposerSendKey: RaftComposerSendKey,
    asTask: Boolean,
    onToggleAsTask: (Boolean) -> Unit,
    voiceDictationHost: ThreadVoiceDictationHost?,
    onStartVoiceDictation: (deferStartMode: Boolean) -> Unit,
    canExpandComposer: Boolean,
    onExpandToggle: () -> Unit,
    canSend: Boolean,
    voiceDictationFinishingSubmit: Boolean = false,
    onSend: () -> Unit,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
) {
    RaftEmbeddedControls {
        val modEnterKeyLabel = raftComposerModEnterKeyLabel(raftPlatformShortcutsUseCommand())
        val cameraAvailable = remember { raftComposerCameraAvailable() }
        // Use the same callbacks for direct buttons and overflow menu items.
        val attachments = mutableListOf<RaftComposerAttachmentAction>()
        if (state.attachmentActionsEnabled) {
            val camera = if (cameraAvailable) {
                RaftComposerAttachmentAction(RaftLucideIconName.Camera, stringResource(Res.string.composer_take_photo)) {
                    onEvent(threadComposerImageAction(longPress = true), null, null, null)
                }
            } else null
            attachments += RaftComposerAttachmentAction(
                RaftLucideIconName.ImagePlus, stringResource(Res.string.composer_add_image),
                longClickLabel = camera?.label, onLongClick = camera?.onClick,
            ) { onEvent(threadComposerImageAction(longPress = false), null, null, null) }
            if (camera != null) attachments += camera
            attachments += RaftComposerAttachmentAction(
                RaftLucideIconName.Paperclip, stringResource(Res.string.composer_attach_file),
            ) { onEvent("attachFile", null, null, null) }
        }
        val video = state.originalVideo
        val originalVideo: (@Composable (withSize: Boolean) -> Unit)? =
            if (video != null) {
                { withSize ->
                    RaftTooltip(text = stringResource(Res.string.thread_composer_send_original_video_tooltip)) {
                        ComposerToolbarCheckbox(
                            label = stringResource(Res.string.thread_composer_send_original_video),
                            checked = video.checked,
                            enabled = composerEnabled,
                            onCheckedChange = { onEvent(ThreadComposerToggleOriginalVideoAction, null, it, null) },
                            modifier = Modifier.testTag(ThreadComposerOriginalVideoToggleTestTag),
                            detail = RaftFormat.bytes(video.totalBytes).takeIf { withSize && video.totalBytes > 0L },
                        )
                    }
                }
            } else {
                null
            }
        RaftComposerToolbarLayout(
            attachments = attachments,
            enabled = composerEnabled,
            compactMenu = { firstHidden ->
                if (firstHidden < attachments.size || surface.showTaskButton || (canExpandComposer && !composerExpanded)) {
                    var open by remember(state.instanceId, composerEnabled) { mutableStateOf(false) }
                    Box {
                        ComposerIconButton(
                            icon = RaftLucideIconName.Plus,
                            enabled = composerEnabled,
                            contentDescription = stringResource(Res.string.common_add),
                            modifier = Modifier.threadComposerSuggestionKeepsEditorFocus(),
                            onClick = { open = true },
                        )
                        RaftDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            attachments.drop(firstHidden).forEach { action ->
                                RaftMenuItem(
                                    text = action.label,
                                    onClick = { open = false; action.onClick() },
                                )
                            }
                            if (surface.showTaskButton) {
                                RaftMenuItem(
                                    text = stringResource(Res.string.thread_composer_as_task),
                                    checked = asTask,
                                    onClick = { open = false; onToggleAsTask(!asTask) },
                                )
                            }
                            if (canExpandComposer && !composerExpanded) {
                                RaftMenuItem(
                                    text = stringResource(Res.string.composer_expand),
                                    onClick = { open = false; onExpandToggle() },
                                )
                            }
                        }
                    }
                }
            },
            task = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ThreadComposerRightActionGroupSpacing)
                ) {
                    if (surface.showTaskButton) {
                        ComposerToolbarCheckbox(
                            label = stringResource(Res.string.thread_composer_as_task),
                            checked = asTask,
                            enabled = composerEnabled,
                            onCheckedChange = onToggleAsTask,
                            modifier = Modifier.weight(1f, fill = false).testTag("composer-as-task-toggle"),
                        )
                    }
                }
            },
            originalVideo = originalVideo,
            voice = {
                ThreadVoiceDictationToolbarButton(
                    host = voiceDictationHost,
                    composerEditable = composerEnabled,
                    onStart = onStartVoiceDictation,
                    modifier = Modifier.threadComposerSuggestionKeepsEditorFocus(),
                )
            },
            activeTask = {
                if (surface.showTaskButton && asTask) {
                    ComposerIconButton(
                        icon = RaftLucideIconName.SquareCheckBig,
                        enabled = composerEnabled,
                        contentDescription = stringResource(Res.string.thread_composer_as_task),
                        onClick = { onToggleAsTask(false) },
                    )
                }
            },
            quote = {
                if (isSegmentedQuoteComposer) ThreadComposerQuoteCountBadge(count = quoteCount)
            },
            expand = {
                if (canExpandComposer && !composerExpanded) {
                    // Web ComposerExpandButton (slock #16670 / #16767): last before
                    // Send while collapsed; once expanded, Collapse sits at the end
                    // of ThreadComposerFormatBar at the top of the card.
                    ComposerIconButton(
                        icon = RaftLucideIconName.Maximize2,
                        enabled = composerEnabled,
                        modifier =
                            Modifier
                                .threadComposerSuggestionKeepsEditorFocus()
                                .testTag(ThreadComposerExpandToggleTestTag),
                        contentDescription = stringResource(Res.string.composer_expand),
                        onClick = onExpandToggle,
                    )
                }
            },
            send = {
                ComposerSendButton(
                    enabled = canSend,
                    sending =
                        state.composerMode == "sending" ||
                            state.composerMode == "uploading" ||
                            voiceDictationFinishingSubmit,
                    finishingDictation = voiceDictationFinishingSubmit,
                    tooltipShortcut =
                        if (hardwareKeyboardConnected && activeComposerSendKey == RaftComposerSendKey.ModEnter) {
                            modEnterKeyLabel
                        } else {
                            null
                        },
                    onClick = onSend,
                )
            },
        )
    }
}

internal const val ThreadComposerOriginalVideoToggleTestTag = "composer-original-video-toggle"

/** raft-ui `ComposerToolbarLabel` with a checkbox: the whole row is one target. */
@Composable
private fun ComposerToolbarCheckbox(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    Row(
        modifier =
            modifier
                .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
                .heightIn(min = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ThreadComposerToolbarLabelSpacing)
    ) {
        RaftCheckboxIndicator(checked = checked, enabled = enabled)
        // raft-ui `ComposerToolbarLabel`: text-callout (14/20) semibold on foreground,
        // foreground-disabled when the composer is off.
        val labelColor = if (enabled) RaftColor.TextBlack else RaftColor.ForegroundDisabled
        Text(
            text = label,
            modifier = Modifier.weight(1f, fill = false),
            style =
                RaftType.Caption
                    .withRaftFontWeight(FontWeight.SemiBold)
                    .copy(fontSize = 14.sp, lineHeight = 20.sp, color = labelColor),
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (detail != null) {
            Text(text = detail, style = RaftTheme.typography.monoMeta, color = labelColor, maxLines = 1)
        }
    }
}

/** Web ComposerOriginalVideoToggle: the size follows the label from Tailwind's `sm` up. */
private val ComposerOriginalVideoSizeMinWidth = 640.dp

/** Its `mb-2`, on a line of its own above the tools. */
private val ComposerOriginalVideoLineGap = 8.dp

// Use the composer pane, not the window width. A tablet with a hardware keyboard
// can show a phone-sized pane alongside navigation and a software keyboard.
@Composable
private fun RaftComposerToolbarLayout(
    attachments: List<RaftComposerAttachmentAction>,
    enabled: Boolean,
    compactMenu: @Composable (Int) -> Unit,
    task: @Composable () -> Unit,
    /** "Send original" (with the videos' size or not): beside the task label, or a line above when that is full. */
    originalVideo: (@Composable (withSize: Boolean) -> Unit)?,
    voice: @Composable () -> Unit,
    activeTask: @Composable () -> Unit,
    quote: @Composable () -> Unit,
    expand: @Composable () -> Unit,
    send: @Composable () -> Unit,
) {
    SubcomposeLayout(
        modifier = Modifier.raftSlot("composer-toolbar").composerToolbarBleed()
            .fillMaxWidth().heightIn(min = ThreadComposerToolbarMinHeight),
    ) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        fun measureSlot(key: String, content: @Composable () -> Unit): Placeable =
            subcompose(key) { Box { content() } }.single().measure(loose)
        val submit = measureSlot("send", send)
        val mic = measureSlot("voice", voice)
        val taskLabel = measureSlot("task", task)
        val toggle = measureSlot("expand", expand)
        val count = measureSlot("quote", quote)
        val files = attachments.map { action ->
            measureSlot(action.icon.name) {
                ComposerIconButton(
                    icon = action.icon, enabled = enabled, contentDescription = action.label,
                    longClickLabel = action.longClickLabel, onLongClick = action.onLongClick,
                    onClick = action.onClick,
                )
            }
        }
        val preferredGap = ThreadComposerRightActionGroupSpacing.roundToPx()
        val fileGap = ThreadComposerLeftActionGroupSpacing.roundToPx()
        val minGap = RaftAppSpacing.Xs.roundToPx()
        val actions = listOf(mic, taskLabel, toggle, count).filter { it.width > 0 }
        val controlsWidth = submit.width + actions.sumOf { it.width } + files.sumOf { it.width }
        val gaps = actions.size + files.size
        val compact = controlsWidth + gaps * minGap > constraints.maxWidth
        val original =
            originalVideo?.let { content ->
                val withSize = constraints.maxWidth >= ComposerOriginalVideoSizeMinWidth.roundToPx()
                measureSlot("original") { content(withSize) }
            }
        val originalInline =
            original != null && !compact &&
                controlsWidth + original.width + (gaps + 1) * minGap <= constraints.maxWidth
        val originalInlineWidth = if (original != null && originalInline) original.width else 0
        val originalLineHeight =
            if (original != null && !originalInline) original.height + ComposerOriginalVideoLineGap.roundToPx() else 0
        val taskControl = if (compact) measureSlot("selected", activeTask) else taskLabel
        val right = if (compact) listOf(mic, taskControl, count).filter { it.width > 0 } else actions
        val rightWidth = submit.width + right.sumOf { it.width }
        // The Add trigger and Send are the same embedded icon size. Pack the
        // highest-priority actions in order before subcomposing the remaining menu.
        var visible = files.size
        var used = controlsWidth
        if (compact) {
            visible = 0
            used = rightWidth + submit.width
            for (file in files) {
                if (used + file.width + (right.size + visible + 2) * minGap > constraints.maxWidth) break
                used += file.width
                visible++
            }
        }
        val start = buildList {
            addAll(files.take(visible))
            if (compact) add(measureSlot("more") { compactMenu(visible) })
        }
        val preferred = used + originalInlineWidth + (start.size - 1).coerceAtLeast(0) * fileGap +
            (right.size + (if (originalInline) 1 else 0) + if (start.isEmpty()) 0 else 1) * preferredGap
        val width = constraints.constrainWidth(preferred)
        val gap = if (preferred <= width) preferredGap else minGap
        val height = constraints.constrainHeight(maxOf(
            submit.height, right.maxOfOrNull { it.height } ?: 0, start.maxOfOrNull { it.height } ?: 0,
        ))
        layout(width, constraints.constrainHeight(height + originalLineHeight)) {
            var end = width
            if (originalLineHeight > 0) original?.placeRelative(width - original.width, 0)
            fun placeEnd(item: Placeable) {
                if (item.width == 0) return
                end -= item.width
                item.placeRelative(end, originalLineHeight + (height - item.height) / 2)
                end -= gap
            }
            placeEnd(submit)
            if (!compact) placeEnd(toggle)
            placeEnd(mic)
            if (taskControl.width <= end) placeEnd(taskControl)
            if (originalInline) original?.let(::placeEnd)
            if (count.width <= end) placeEnd(count)
            var x = 0
            for (item in start) {
                if (x + item.width > end) break
                item.placeRelative(x, originalLineHeight + (height - item.height) / 2)
                x += item.width + minOf(gap, fileGap)
            }
        }
    }
}

/**
 * The toolbar reaches past the card's [ThreadComposerCardPadding] on both sides, so its first
 * and last buttons sit [ThreadComposerEmbeddedInset] inside the card's outer edge, as far as
 * the bottom one (raft-ui `ComposerToolbar` `mx-[calc(var(--control-embedded-inset)-…)]`).
 */
internal fun Modifier.composerToolbarBleed(): Modifier =
    layout { measurable, constraints ->
        // raft-ui `ComposerToolbar`: `mx-[calc(var(--control-embedded-inset)-0.75rem-1px)]`.
        val bleed = (ThreadComposerCardPadding - ThreadComposerCardPaddingBottom).roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = bleed * 2))
        layout(placeable.width - bleed * 2, placeable.height) { placeable.place(-bleed, 0) }
    }

internal fun composerSuggestionPanelHeight(
    panelState: ThreadComposerSuggestionPanelState,
    memberCount: Int,
    channelCount: Int,
    includeMemberHeader: Boolean = true,
    memberPanelEntryCount: Int = memberCount
): Dp {
    val estimated =
        when (panelState) {
            ThreadComposerSuggestionPanelState.MemberItems ->
                composerSuggestionPanelContentHeight(
                    itemCount = memberPanelEntryCount,
                    rowMinHeight = ComposerMemberSuggestionRowMinHeight,
                    includeHeader = includeMemberHeader
                )
            ThreadComposerSuggestionPanelState.ChannelItems ->
                composerSuggestionPanelContentHeight(
                    itemCount = channelCount,
                    rowMinHeight = ComposerChannelSuggestionRowMinHeight,
                    includeHeader = false
                )
            ThreadComposerSuggestionPanelState.MemberLoading,
            ThreadComposerSuggestionPanelState.MemberEmpty,
            ThreadComposerSuggestionPanelState.MemberError ->
                composerSuggestionPanelContentHeight(
                    itemCount = 1,
                    rowMinHeight = ComposerSuggestionStatusRowMinHeight,
                    includeHeader = includeMemberHeader
                )
            ThreadComposerSuggestionPanelState.ChannelLoading,
            ThreadComposerSuggestionPanelState.ChannelEmpty,
            ThreadComposerSuggestionPanelState.ChannelError ->
                composerSuggestionPanelContentHeight(
                    itemCount = 1,
                    rowMinHeight = ComposerSuggestionStatusRowMinHeight,
                    includeHeader = false
                )
            ThreadComposerSuggestionPanelState.Hidden ->
                0.dp
    }
    return estimated
}

internal fun composerSuggestionPanelContentHeight(
    itemCount: Int,
    rowMinHeight: Dp,
    includeHeader: Boolean = true
): Dp {
    val headerHeight = if (includeHeader) ComposerSuggestionHeaderEstimatedHeight else 0.dp
    val estimated =
        ComposerSuggestionPanelInset * 2 + headerHeight + rowMinHeight * itemCount.coerceAtLeast(1)
    return if (estimated > ComposerSuggestionPanelMaxHeight) ComposerSuggestionPanelMaxHeight else estimated
}

@Composable
private fun ComposerSuggestionPanelContent(
    panelState: ThreadComposerSuggestionPanelState,
    surface: ThreadComposerSurface,
    memberSuggestions: List<RaftComposerMemberItem>,
    memberSelectedIndex: Int,
    memberErrorCode: String?,
    channelSuggestions: List<RaftComposerChannelItem>,
    channelSelectedIndex: Int,
    channelErrorCode: String?,
    agentStatusResolver: RaftAgentStatusResolver,
    onMemberClick: (RaftComposerMemberItem) -> Unit,
    onChannelClick: (RaftComposerChannelItem) -> Unit
) {
    when (panelState) {
        ThreadComposerSuggestionPanelState.MemberItems -> {
            ComposerMemberSuggestionPanel(
                title = surface.memberSuggestionTitle(),
                showMembershipSections = surface.memberSuggestionHeadersVisible,
                members = memberSuggestions,
                selectedIndex = memberSelectedIndex,
                agentStatusResolver = agentStatusResolver,
                onClick = onMemberClick
            )
        }

        ThreadComposerSuggestionPanelState.MemberLoading -> {
            ComposerSuggestionStatusPanel(
                title = surface.memberSuggestionTitle(),
                message = stringResource(Res.string.thread_state_loading)
            )
        }

        ThreadComposerSuggestionPanelState.MemberEmpty -> {
            ComposerSuggestionStatusPanel(
                title = surface.memberSuggestionTitle(),
                message = stringResource(Res.string.composer_state_no_matching_members)
            )
        }

        ThreadComposerSuggestionPanelState.MemberError -> {
            ComposerSuggestionStatusPanel(
                title = surface.memberSuggestionTitle(),
                message = memberErrorCode?.takeIf { it.isNotBlank() }
                    ?: stringResource(Res.string.thread_composer_load_members_failed)
            )
        }

        ThreadComposerSuggestionPanelState.ChannelItems -> {
            val selectedIndex = threadComposerSuggestionSelectedIndex(channelSelectedIndex, channelSuggestions.size)
            ComposerSuggestionPanel(
                title = null,
                showTitleDivider = false,
                panelHeight =
                    composerSuggestionPanelContentHeight(
                        itemCount = channelSuggestions.size,
                        rowMinHeight = ComposerChannelSuggestionRowMinHeight,
                        includeHeader = false
                    ),
                itemCount = channelSuggestions.size,
                itemKey = { index -> "channel-$index-${channelSuggestions[index].name}" },
                highlightedItem = selectedIndex.takeIf { channelSuggestions.isNotEmpty() }
            ) { index ->
                val channel = channelSuggestions[index]
                ComposerChannelSuggestionRow(
                    channel = channel,
                    selected = index == selectedIndex,
                    onClick = { onChannelClick(channel) }
                )
            }
        }

        ThreadComposerSuggestionPanelState.ChannelLoading -> {
            ComposerSuggestionStatusPanel(
                title = null,
                message = stringResource(Res.string.thread_state_loading)
            )
        }

        ThreadComposerSuggestionPanelState.ChannelEmpty -> {
            ComposerSuggestionStatusPanel(
                title = null,
                message = stringResource(Res.string.composer_state_no_matching_channels)
            )
        }

        ThreadComposerSuggestionPanelState.ChannelError -> {
            ComposerSuggestionStatusPanel(
                title = null,
                message = channelErrorCode?.takeIf { it.isNotBlank() }
                    ?: stringResource(Res.string.thread_composer_load_channels_failed)
            )
        }

        ThreadComposerSuggestionPanelState.Hidden -> Unit
    }
}

@Composable
private fun ThreadComposerSurface.memberSuggestionTitle(): String? =
    if (!memberSuggestionHeadersVisible) {
        null
    } else {
        when (kind) {
            RaftThreadSurfaceKind.ReplyThread -> stringResource(Res.string.thread_composer_members_parent_channel)
            else -> stringResource(Res.string.thread_composer_members_this_channel)
        }
    }

@Composable
private fun ThreadComposerSurface.localizedMentionScopeChannelLabel(): String =
    mentionChannelLabel.toComposerChannelMentionLabel()
        ?: stringResource(Res.string.thread_composer_scope_this_channel)

@Composable
private fun localizedThreadComposerPlaceholder(rawPlaceholder: String): String {
    val normalized = rawPlaceholder.trim()
    val loungeName = LocalAgentLoungeComposerName.current
    return when {
        normalized == "Message" -> stringResource(Res.string.thread_composer_placeholder_message)
        normalized == "Reply in thread" -> stringResource(Res.string.thread_composer_placeholder_reply)
        normalized == ThreadTaskComposerPlaceholder -> stringResource(Res.string.task_conversation_composer_placeholder)
        normalized.startsWith("Message @") ->
            stringResource(
                Res.string.thread_composer_placeholder_dm,
                normalized.removePrefix("Message @")
            )
        // Agent Lounge v0: "Message {Name}'s Lounge", never the raw `#<agent>-lounge`.
        normalized.startsWith("Message #") && loungeName != null ->
            stringResource(Res.string.thread_composer_placeholder_named, loungeName)
        normalized.startsWith("Message #") ->
            stringResource(
                Res.string.thread_composer_placeholder_channel,
                normalized.removePrefix("Message #")
            )
        else -> rawPlaceholder
    }
}

@Composable
private fun localizedThreadComposerStatusLabel(status: String): String =
    if (status == "Composer payload parse failed") {
        stringResource(Res.string.thread_composer_payload_failed)
    } else {
        status
    }

internal fun ThreadComposerSurface.mentionScopeChannelLabel(): String =
    mentionChannelLabel.toComposerChannelMentionLabel()
        ?: "this channel"

internal fun String?.toComposerChannelMentionLabel(): String? {
    val raw = this?.trim().orEmpty()
    if (raw.isBlank()) return null
    if (raw.startsWith("#") || raw.startsWith("@")) return raw
    val display = threadHeaderSafeTitleOrNull(raw) ?: return null
    return "#${display.removePrefix("#")}"
}

internal fun List<RaftComposerMemberItem>.firstComposerMemberSuggestionCandidate(): RaftComposerMemberItem? =
    composerMemberSuggestionCandidateAt(0)

internal fun List<RaftComposerMemberItem>.composerMemberSuggestionCandidateAt(
    selectedIndex: Int,
    groupByMentionChannel: Boolean = true
): RaftComposerMemberItem? {
    if (isEmpty()) return null
    if (!groupByMentionChannel) {
        return getOrNull(threadComposerSuggestionSelectedIndex(selectedIndex, size))
    }
    val groups = composerMemberSuggestionGroups()
    val ordered = groups.inThread + groups.inMentionChannel + groups.notInMentionChannel
    val index = threadComposerSuggestionSelectedIndex(selectedIndex, ordered.size)
    return ordered.getOrNull(index)
}

/** How many rows the member panel draws for this list: the rows [composerMemberSuggestionCandidateAt] counts. */
internal fun List<RaftComposerMemberItem>.composerMemberSuggestionRowCount(groupByMentionChannel: Boolean = true): Int {
    if (!groupByMentionChannel) return size
    val groups = composerMemberSuggestionGroups()
    return groups.inThread.size + groups.inMentionChannel.size + groups.notInMentionChannel.size
}

internal data class ComposerMemberSuggestionGroups(
    val inThread: List<RaftComposerMemberItem>,
    val inMentionChannel: List<RaftComposerMemberItem>,
    val notInMentionChannel: List<RaftComposerMemberItem>
)

internal fun List<RaftComposerMemberItem>.composerMemberSuggestionGroups(): ComposerMemberSuggestionGroups {
    val inThread = filter { it.inThread }
    val inThreadKeys = inThread.mapTo(mutableSetOf()) { it.composerMemberSuggestionKey() }
    val inMentionChannel =
        filter { item -> item.inMentionChannel && item.composerMemberSuggestionKey() !in inThreadKeys }
    val inMentionChannelKeys = inMentionChannel.mapTo(mutableSetOf()) { it.composerMemberSuggestionKey() }
    val notInMentionChannel =
        filter { item ->
            val key = item.composerMemberSuggestionKey()
            key !in inThreadKeys && key !in inMentionChannelKeys
        }
    return ComposerMemberSuggestionGroups(
        inThread = inThread,
        inMentionChannel = inMentionChannel,
        notInMentionChannel = notInMentionChannel
    )
}

private fun RaftComposerMemberItem.composerMemberSuggestionKey(): String =
    memberId?.trim()?.takeIf { it.isNotBlank() }
        ?.let { "${kind.name}:$it" }
        ?: handle.trim().lowercase().takeIf { it.isNotBlank() }?.let { "${kind.name}:$it" }
        ?: "${kind.name}:${displayName.trim().lowercase()}"

internal fun List<RaftPendingAttachmentItem>.readyThreadAttachmentIdsForSend(): List<String> =
    filter { attachment -> attachment.isReadyThreadAttachmentForSend() }
        .map { attachment -> attachment.id }

internal fun List<RaftPendingAttachmentItem>.hasBlockingThreadAttachmentUpload(): Boolean =
    any { attachment -> attachment.id.isNotBlank() && !attachment.isReadyThreadAttachmentForSend() }

internal fun List<RaftPendingAttachmentItem>.hasUploadingThreadAttachment(): Boolean =
    any { attachment ->
        attachment.id.isNotBlank() &&
            attachment.status == "uploading"
    }

internal fun List<RaftPendingAttachmentItem>.hasRemovingThreadAttachment(): Boolean =
    any { attachment ->
        attachment.id.isNotBlank() &&
            attachment.status == ThreadComposerAttachmentStatusRemoving
    }

internal fun List<RaftPendingAttachmentItem>.hasFailedThreadAttachmentUpload(): Boolean =
    any { attachment -> attachment.id.isNotBlank() && attachment.status == "failed" }

internal fun List<RaftPendingAttachmentItem>.hasDiscardFailedThreadAttachment(): Boolean =
    any { attachment ->
        attachment.id.isNotBlank() &&
            attachment.status == ThreadComposerAttachmentStatusDiscardFailed
    }

internal fun RaftPendingAttachmentItem.isReadyThreadAttachmentForSend(): Boolean =
    id.isNotBlank() && status == "ready" && !id.startsWith("picked-")

internal fun RaftPendingAttachmentItem.canOpenComposerAttachmentPreview(composerEnabled: Boolean): Boolean =
    composerEnabled &&
        (
            isReadyThreadAttachmentForSend() ||
                (status == "queued" && source == "external_share" && !previewUri.isNullOrBlank())
        )

/**
 * Agent Lounge v0 (botiverse/slock messageService `lounge_agent_excluded`): another agent mentioned
 * in an agent's Lounge can only read there. Never deliverable: no Notify or Add, whatever the
 * answer lists; only Ignore.
 */
internal const val PendingMentionReasonLoungeAgentExcluded = "lounge_agent_excluded"

internal fun RaftPendingMentionActionItem.isLoungeAgentExcluded(): Boolean =
    reason == PendingMentionReasonLoungeAgentExcluded

internal fun RaftPendingMentionActionItem.supportsMentionAction(verb: String): Boolean =
    !isLoungeAgentExcluded() && availableActions.any { action ->
        when (verb) {
            "notify" -> action == "notify" || action == "notify_only"
            "invite" -> action == "invite" || action == "add"
            else -> false
        }
    }

internal fun RaftPendingMentionActionItem.targetLabel(displayName: String? = null): String {
    val handle = targetHandle.trim().ifBlank { targetType.trim() }
    if (targetType != "user" && targetType != "agent") {
        return handle.ifBlank { "@unknown" }
    }
    return mentionVisibleLabel(handle, displayName)
}

// The target's handle for the avatar's initials; no handle shows the placeholder icon
// (never "?" or the target type).
private fun RaftPendingMentionActionItem.targetAvatarName(): String = targetHandle.trim().removePrefix("@").trim()

/** The mention target's face: the matching roster member when there is one, else just its kind. */
private fun RaftPendingMentionActionItem.targetAvatarIdentity(target: PendingMentionTargetEntry?): RaftMemberAvatarIdentity =
    RaftMemberAvatarIdentity(
        kind = target?.kind ?: if (targetType == "agent") MemberKind.Agent else MemberKind.Human,
        memberId = target?.memberId,
        serverId = target?.sourceServerId,
    )

internal fun RaftPendingMentionActionItem.targetAvatarWireValue(): String? =
    targetAvatarUrl?.takeIf { it.isNotBlank() }

internal fun RaftPendingMentionActionItem.pendingMentionActionDescription(
    channelLabel: String,
    localState: String? = null,
    displayName: String? = null
): String {
    val target = targetLabel(displayName)
    if (isLoungeAgentExcluded()) {
        return "$target won't be notified: a message posted here goes only to this Lounge's agent. Mention them in a thread to notify them."
    }
    if (localState == "added") {
        return "$target was added to $channelLabel"
    }
    if (localState == "notified") {
        return "Notified $target once - still not in $channelLabel"
    }
    if (supportsMentionAction("invite") && !supportsMentionAction("notify")) {
        return "$target is not in $channelLabel and cannot see this message until added"
    }
    return "$target was not notified because they are not in $channelLabel"
}

@Composable
private fun RaftPendingMentionActionItem.localizedPendingMentionActionDescription(
    channelLabel: String,
    localState: String?,
    displayName: String? = null
): String {
    val target = targetLabel(displayName)
    if (isLoungeAgentExcluded()) {
        return stringResource(Res.string.thread_composer_mention_lounge_agent_excluded, target)
    }
    if (localState == "added") {
        return stringResource(Res.string.thread_composer_mention_added, target, channelLabel)
    }
    if (localState == "notified") {
        return stringResource(Res.string.thread_composer_mention_notified, target, channelLabel)
    }
    // Add with no Notify: private/joint channel outsider (slock #16718 / #16726).
    if (supportsMentionAction("invite") && !supportsMentionAction("notify")) {
        return stringResource(Res.string.thread_composer_mention_not_in_private_channel, target, channelLabel)
    }
    return stringResource(Res.string.thread_composer_mention_not_in_channel, target, channelLabel)
}

@Composable
private fun ComposerMemberSuggestionPanel(
    title: String?,
    showMembershipSections: Boolean,
    members: List<RaftComposerMemberItem>,
    selectedIndex: Int,
    agentStatusResolver: RaftAgentStatusResolver,
    onClick: (RaftComposerMemberItem) -> Unit
) {
    if (!showMembershipSections) {
        val clampedSelectedIndex = threadComposerSuggestionSelectedIndex(selectedIndex, members.size)
        ComposerSuggestionPanel(
            title = null,
            showTitleDivider = false,
            panelHeight =
                composerSuggestionPanelContentHeight(
                    itemCount = members.size,
                    rowMinHeight = ComposerMemberSuggestionRowMinHeight,
                    includeHeader = false
                ),
            itemCount = members.size,
            itemKey = { index -> "member-${members[index].composerMemberSuggestionKey()}" },
            highlightedItem = clampedSelectedIndex.takeIf { members.isNotEmpty() }
        ) { index ->
            val member = members[index]
            ComposerMemberSuggestionRow(
                member = member,
                inChannel = true,
                selected = clampedSelectedIndex == index,
                agentStatusResolver = agentStatusResolver,
                onClick = { onClick(member) }
            )
        }
        return
    }
    val localizedParentChannelTitle = stringResource(Res.string.thread_composer_members_parent_channel)
    val localizedNotInParentChannelTitle = stringResource(Res.string.thread_composer_members_not_parent_channel)
    val localizedNotInThisChannelTitle = stringResource(Res.string.thread_composer_members_not_this_channel)
    val panelEntries =
        composerMemberSuggestionPanelEntries(
            title = title,
            members = members,
            inThreadTitle = stringResource(Res.string.thread_composer_members_this_thread),
            inThisChannelTitle = stringResource(Res.string.thread_composer_members_this_channel),
            notInParentChannelTitle = localizedNotInParentChannelTitle,
            notInThisChannelTitle = localizedNotInThisChannelTitle,
            notInScopeTitle =
                if (title == localizedParentChannelTitle) {
                    localizedNotInParentChannelTitle
                } else {
                    localizedNotInThisChannelTitle
                }
        )
    val clampedSelectedIndex = threadComposerSuggestionSelectedIndex(selectedIndex, panelEntries.selectableCount)
    ComposerSuggestionPanel(
        title = panelEntries.title,
        showTitleDivider = false,
        panelHeight = composerSuggestionPanelContentHeight(
            itemCount = panelEntries.entries.size,
            rowMinHeight = ComposerMemberSuggestionRowMinHeight,
            includeHeader = panelEntries.title != null
        ),
        itemCount = panelEntries.entries.size,
        itemKey = { index ->
            panelEntries.entries[index].key
        },
        highlightedItem =
            panelEntries.entries
                .indexOfFirst { entry -> entry.member != null && entry.selectableIndex == clampedSelectedIndex }
                .takeIf { it >= 0 }
    ) { index ->
        val entry = panelEntries.entries[index]
        if (entry.headerText != null) {
            ComposerSuggestionHeader(
                text = entry.headerText,
                topDivider = entry.topDivider
            )
        } else {
            entry.member?.let { member ->
                ComposerMemberSuggestionRow(
                    member = member,
                    inChannel = entry.inChannel,
                    selected = clampedSelectedIndex == entry.selectableIndex,
                    agentStatusResolver = agentStatusResolver,
                    onClick = { onClick(member) }
                )
            }
        }
    }
}

private data class ComposerMemberSuggestionPanelModel(
    val title: String?,
    val entries: List<ComposerMemberSuggestionPanelEntry>,
    val selectableCount: Int
)

private data class ComposerMemberSuggestionPanelEntry(
    val key: String,
    val headerText: String? = null,
    val topDivider: Boolean = false,
    val member: RaftComposerMemberItem? = null,
    val selectableIndex: Int = -1,
    val inChannel: Boolean = true
)

private fun composerMemberSuggestionPanelEntries(
    title: String?,
    members: List<RaftComposerMemberItem>,
    inThreadTitle: String = "In this thread",
    inThisChannelTitle: String = "In this channel",
    notInParentChannelTitle: String = "Not in parent channel",
    notInThisChannelTitle: String = "Not in this channel",
    notInScopeTitle: String? = null
): ComposerMemberSuggestionPanelModel {
    val groups = members.composerMemberSuggestionGroups()
    val entries = mutableListOf<ComposerMemberSuggestionPanelEntry>()
    var selectableIndex = 0
    fun addRows(prefix: String, rows: List<RaftComposerMemberItem>, inChannel: Boolean) {
        rows.forEach { member ->
            entries +=
                ComposerMemberSuggestionPanelEntry(
                    key = "$prefix-${member.composerMemberSuggestionKey()}",
                    member = member,
                    selectableIndex = selectableIndex,
                    inChannel = inChannel
                )
            selectableIndex += 1
        }
    }
    val hasThreadSection = groups.inThread.isNotEmpty()
    addRows(prefix = "thread", rows = groups.inThread, inChannel = true)
    if (hasThreadSection && groups.inMentionChannel.isNotEmpty()) {
        entries +=
            ComposerMemberSuggestionPanelEntry(
                key = "mention-channel-header",
                headerText = title ?: inThisChannelTitle,
                topDivider = true
            )
    }
    addRows(prefix = "mention-channel", rows = groups.inMentionChannel, inChannel = true)
    if (groups.notInMentionChannel.isNotEmpty()) {
        entries +=
            ComposerMemberSuggestionPanelEntry(
                key = "not-in-mention-channel-header",
                headerText =
                    notInScopeTitle
                        ?: title.notInMentionScopeHeader(
                            notInParentChannelTitle = notInParentChannelTitle,
                            notInThisChannelTitle = notInThisChannelTitle
                        ),
                topDivider = entries.isNotEmpty()
            )
    }
    addRows(prefix = "not-in-mention-channel", rows = groups.notInMentionChannel, inChannel = false)
    return ComposerMemberSuggestionPanelModel(
        title = if (hasThreadSection) inThreadTitle else title,
        entries = entries,
        selectableCount = selectableIndex
    )
}

private fun String?.notInMentionScopeHeader(
    notInParentChannelTitle: String = "Not in parent channel",
    notInThisChannelTitle: String = "Not in this channel"
): String =
    // Scope titles are source-case resources now ("In parent channel"); match
    // case-insensitively so legacy uppercase payload titles keep working.
    when (this?.uppercase()) {
        "IN PARENT CHANNEL" -> notInParentChannelTitle
        "IN THIS CHANNEL" -> notInThisChannelTitle
        else -> notInThisChannelTitle
    }

@Composable
private fun ComposerSuggestionStatusPanel(
    title: String?,
    message: String
) {
    ComposerSuggestionPanel(
        title = title,
        showTitleDivider = false,
        panelHeight =
            composerSuggestionPanelContentHeight(
                itemCount = 1,
                rowMinHeight = ComposerSuggestionStatusRowMinHeight,
                includeHeader = title != null
            ),
        itemCount = 1,
        itemKey = { "status-$message" }
    ) {
        ComposerSuggestionStatusRow(message)
    }
}

@Composable
private fun ComposerSuggestionStatusRow(message: String) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = ComposerSuggestionStatusRowMinHeight)
                // A tap on the status line stays in the suggestion panel instead of reaching
                // what is under it (the sink takes no focus, so the editor keeps it).
                .raftTapSink()
                .padding(horizontal = ComposerSuggestionPanelInset + ComposerSuggestionItemPaddingHorizontal),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            text = message,
            style = RaftType.Caption.copy(color = RaftColor.TextMutedGray),
            color = RaftColor.TextMutedGray,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ComposerSuggestionHeader(
    text: String,
    topDivider: Boolean = false,
    bottomDivider: Boolean = false
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(Color.Transparent)
                // A tap on a group label stays in the suggestion panel instead of reaching what
                // is under it (the sink takes no focus, so the editor keeps it).
                .raftTapSink()
    ) {
        if (topDivider) {
            // web: `<Separator className="mt-1" />` then `<ComposerSuggestionGroup
            // className="pt-1">` -- the hairline spans the list's p-1.5 content box.
            Spacer(modifier = Modifier.height(4.dp))
            ComposerSuggestionDivider()
            Spacer(modifier = Modifier.height(4.dp))
        }
        // raft-ui `ComposerSuggestionGroupLabel`: text-caption bold on foreground-hint
        // in source case, px-2.5 pt-2 pb-1 inside the list's p-1.5 inset.
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = ComposerSuggestionPanelInset + ComposerSuggestionItemPaddingHorizontal,
                        top = 8.dp,
                        end = ComposerSuggestionPanelInset + ComposerSuggestionItemPaddingHorizontal,
                        bottom = 4.dp
                    )
        ) {
            Text(
                text = text,
                style =
                    RaftType.Caption
                        .withRaftFontWeight(FontWeight.Bold)
                        .copy(color = RaftColor.ForegroundHint),
                color = RaftColor.ForegroundHint
            )
        }
        if (bottomDivider) {
            ComposerSuggestionDivider()
        }
    }
}

/**
 * The server a mention candidate's corner mark stands for (web `candidate.origin`): someone from
 * another server whose server was named ([RaftComposerMemberItem.sourceServerLabel], the origin's
 * names); empty for the viewed server's people, a member of it who is also in another included.
 */
internal fun RaftComposerMemberItem.mentionOriginServers(): List<MemberServerRef> {
    if (isLocalServer) return emptyList()
    if (originServers.isNotEmpty()) return originServers
    val label = sourceServerLabel?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    return listOf(MemberServerRef(id = sourceServerId?.trim().orEmpty(), name = label))
}

/** The agent whose App Bot identity a mention candidate shows; null for people. */
internal fun RaftComposerMemberItem.mentionAppBotLookupMemberId(): String? =
    memberId?.trim()?.takeIf { kind == MemberKind.Agent && it.isNotBlank() }

/**
 * Web `MentionCandidateAvatar` (slock #17017): show an activity dot only for in-channel non-App-Bot
 * agents whose presence is actually known; omit both dot and badge shell when presence is unknown.
 */
internal fun resolveComposerMentionAgentStatusIndicatorState(
    inChannel: Boolean,
    kind: MemberKind?,
    isAppBot: Boolean,
    isOtherServer: Boolean,
    rawStatus: RaftAgentStatusIndicatorState?,
): RaftAgentStatusIndicatorState? {
    if (!inChannel || kind != MemberKind.Agent || isAppBot) return null
    val known = rawStatus.knownPresenceDotOrNull() ?: return null
    return if (isOtherServer && known.runningWorkers != null && !known.runningWorkersPresenceOnly) {
        known.copy(runningWorkers = 1, runningWorkersPresenceOnly = true)
    } else {
        known
    }
}

@Composable
internal fun ComposerMemberSuggestionRow(
    member: RaftComposerMemberItem,
    inChannel: Boolean,
    selected: Boolean,
    agentStatusResolver: RaftAgentStatusResolver,
    onClick: () -> Unit
) {
    // Web `MentionCandidateBody` (raft-ui ComposerSuggestion* parts): title, a soft muted
    // actor-type badge, the description and the source server as hint metas, and the
    // `@handle` in a mono aside. Not-in-channel rows are dimmed to 60%, their avatar to 60% of that.
    val description = member.description?.trim()?.replace(ComposerSuggestionWhitespaceRegex, " ")?.takeIf { it.isNotBlank() }
    val serverLabel = member.sourceServerLabel?.trim()?.takeIf { it.isNotBlank() }
    val actorTypeLabel =
        when (member.kind) {
            MemberKind.Human -> stringResource(Res.string.composer_mention_actor_human)
            MemberKind.Agent -> stringResource(Res.string.composer_mention_actor_agent)
            // web `MentionCandidateBody`: an IM participant's kind tag is their own provider's label.
            MemberKind.External -> rememberExternalProviderLabel(member.externalProvider ?: RaftBridgeProviderSlack)
            else -> null
        }
    val muted = !inChannel
    // web `MentionCandidateBody`: an App Bot is a Bot, not an Agent; the Bot badge takes the
    // kind tag's place, and its avatar has no activity light (`MentionCandidateAvatar`).
    val appBot = rememberRaftMemberAppBot(member.mentionAppBotLookupMemberId())
    // web `MentionCandidateAvatar`: the agent's activity light sits on the avatar corner
    // (`AgentActivityDot size="sm"`), only for members of this conversation with known presence.
    val agentStatus =
        if (inChannel && member.kind == MemberKind.Agent && appBot == null) {
            resolveComposerMentionAgentStatusIndicatorState(
                inChannel = true,
                kind = member.kind,
                isAppBot = false,
                isOtherServer = member.mentionOriginServers().isNotEmpty(),
                rawStatus = rememberRaftAgentStatusIndicatorState(agentStatusResolver, member.memberId),
            )
        } else {
            null
        }
    val agentDeliveryHold =
        if (agentStatus != null) {
            rememberAgentDeliveryHoldView(agentStatus)
        } else {
            null
        }
    val agentRunningWorkersText =
        if (agentStatus != null && agentDeliveryHold == null) {
            val nowMs = currentRaftTimeContextProvider?.current?.nowEpochMillis ?: build.raft.app.data.defaultNowMillis()
            agentStatus.busyThroughWorkers(nowMs = nowMs)?.localizedText()
        } else {
            null
        }
    ComposerSuggestionInteractiveRow(
        selected = selected,
        muted = muted,
        selectedColor = RaftColor.BrandSoft,
        minHeight = ComposerMemberSuggestionRowMinHeight,
        mutedOverlay = true,
        onClick = onClick
    ) {
        // web `MentionCandidateAvatar muted`: the avatar dims once more (`opacity-60`) inside the row's.
        Box(modifier = if (muted) Modifier.alpha(0.6f) else Modifier) {
            // Member labels (web #14535 MentionCandidateAvatar): a candidate from another server
            // carries a round corner on the avatar's top-left: the server's logo, or a plain dot when
            // the viewer has none (the xs face has no room for a tile; #proj-raft-ui:#276).
            RaftAvatarWithOriginCorner(
                servers = member.mentionOriginServers(),
                size = RaftAvatarSize.Xs,
            ) {
                RaftAvatarWithStatus(
                    statusColor = agentStatus?.color,
                    avatarSize = ComposerMemberSuggestionAvatarSize,
                    statusSize = ComposerMemberSuggestionStatusSize,
                    statusDescription = agentDeliveryHold?.text ?: agentRunningWorkersText,
                ) {
                    RaftMemberAvatar(
                        identity = RaftMemberAvatarIdentity(member.kind, member.memberId, member.sourceServerId),
                        // web `MentionCandidateAvatar`: a person is their uploaded avatar or, without one, the
                        // placeholder person icon, never initials (an empty label falls back to the icon).
                        label = if (member.kind == MemberKind.Human) "" else member.displayName.ifBlank { member.avatarLabel },
                        avatarSize = ComposerMemberSuggestionAvatarSize,
                        carriedAvatarWireValue = member.avatarWireValue,
                    )
                }
            }
        }
        if (muted) {
            // web `chatMentionGroups`: `<UserX size={12} />` in a `ComposerSuggestionIcon
            // variant="auxiliary"` (`-ml-1 size-3 text-foreground-hint`) after the avatar.
            Spacer(modifier = Modifier.width(ComposerSuggestionItemGap - 4.dp))
            RaftLucideIcon(
                RaftLucideIconName.UserX,
                modifier = Modifier.size(12.dp),
                color = raftArgbHex(RaftColor.ForegroundHint)
            )
        }
        Spacer(modifier = Modifier.width(ComposerMemberSuggestionAvatarNameGap))
        val metas =
            listOfNotNull<Pair<String, Dp?>>(
                description?.let { text -> text to null },
                serverLabel?.let { text -> text to ComposerSuggestionServerMaxWidth }
            )
        ComposerMentionSuggestionContent(
            modifier = Modifier.weight(1f),
            metas = metas,
            title = {
                Text(
                    text = member.displayName,
                    // raft-ui suggestion item: text-callout (14/20) medium on foreground.
                    style = ComposerSuggestionTitleStyle,
                    color = RaftColor.TextBlack,
                    // web `max-w-[12rem]`.
                    modifier = Modifier.widthIn(max = ComposerSuggestionTitleMaxWidth),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            hasBadge = appBot != null || actorTypeLabel != null,
            badge = {
                if (appBot != null) {
                    RaftAppBotBadge(identity = appBot, botName = member.displayName)
                } else {
                    actorTypeLabel?.let { ComposerSuggestionSoftBadge(it) }
                }
            },
            aside = {
                // raft-ui `ComposerSuggestionAside` + `ComposerSuggestionMeta variant="code"`
                // (`max-w-[7rem] truncate`).
                Text(
                    text = "@${member.handle}",
                    style = ComposerSuggestionMetaStyle.copy(fontFamily = RaftMonoFamily),
                    color = RaftColor.ForegroundHint,
                    modifier = Modifier.widthIn(max = ComposerSuggestionHandleMaxWidth),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        )
    }
}

/**
 * raft-ui `ComposerSuggestionContent` (`flex items-center gap-1.5`) for a mention row, with the
 * web flex priorities (raft-ui composer-suggestion-list recipe): the kind badge never shrinks
 * (`shrink-0`); the handle aside shows in full up to a third of the row (`ml-auto shrink-0
 * max-w-[33%]`); the name takes the rest (`flex-[0_1_auto]`, truncating only when it alone cannot
 * fit); text metas (`flex-1 basis-0`) start from zero and split what the name leaves. A plain Row
 * measured the name first, so a long name squeezed the badge out of the row.
 */
@Composable
private fun ComposerMentionSuggestionContent(
    modifier: Modifier,
    /** Text metas in order, each with its own max width (`max-w-*`) or null. */
    metas: List<Pair<String, Dp?>>,
    title: @Composable () -> Unit,
    hasBadge: Boolean,
    badge: @Composable () -> Unit,
    aside: @Composable () -> Unit
) {
    Layout(
        modifier = modifier,
        content = {
            Box(modifier = Modifier.layoutId("title")) { title() }
            if (hasBadge) Box(modifier = Modifier.layoutId("badge")) { badge() }
            metas.forEachIndexed { index, (text, _) ->
                Text(
                    text = text,
                    style = ComposerSuggestionMetaStyle,
                    color = RaftColor.ForegroundHint,
                    modifier = Modifier.layoutId("meta-$index"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box(modifier = Modifier.layoutId("aside")) { aside() }
        }
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = ComposerSuggestionContentGap.roundToPx()
        val loose = Constraints(maxWidth = width)
        val asidePlaceable =
            measurables.first { it.layoutId == "aside" }
                .measure(Constraints(maxWidth = (width * 0.33f).toInt()))
        val badgePlaceable = measurables.firstOrNull { it.layoutId == "badge" }?.measure(loose)
        val metaMeasurables = metas.indices.map { index -> measurables.first { it.layoutId == "meta-$index" } }
        val itemCount = 2 + (if (badgePlaceable != null) 1 else 0) + metaMeasurables.size
        val gaps = gap * (itemCount - 1)
        val titleMax = (width - asidePlaceable.width - (badgePlaceable?.width ?: 0) - gaps).coerceAtLeast(0)
        val titlePlaceable = measurables.first { it.layoutId == "title" }.measure(Constraints(maxWidth = titleMax))
        var leftover = (titleMax - titlePlaceable.width).coerceAtLeast(0)
        // `flex-1 basis-0` metas share the leftover equally; a capped meta's surplus goes to the rest.
        val shares = IntArray(metaMeasurables.size)
        val open = metaMeasurables.indices.toMutableList()
        while (open.isNotEmpty()) {
            val share = leftover / open.size
            val capped = open.filter { index -> metas[index].second?.roundToPx()?.let { it < share } == true }
            if (capped.isEmpty()) {
                open.forEach { index -> shares[index] = share }
                break
            }
            capped.forEach { index ->
                shares[index] = metas[index].second!!.roundToPx()
                leftover -= shares[index]
                open.remove(index)
            }
        }
        val metaPlaceables = metaMeasurables.mapIndexed { index, measurable -> measurable.measure(Constraints(maxWidth = shares[index])) }
        val height =
            (listOfNotNull(titlePlaceable, badgePlaceable, asidePlaceable) + metaPlaceables)
                .maxOf { it.height }
                .coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            var x = 0
            fun place(placeable: Placeable, advance: Int = placeable.width) {
                placeable.placeRelative(x, (height - placeable.height) / 2)
                x += advance + gap
            }
            place(titlePlaceable)
            badgePlaceable?.let { place(it) }
            metaPlaceables.forEachIndexed { index, placeable -> place(placeable, advance = shares[index]) }
            asidePlaceable.placeRelative(width - asidePlaceable.width, (height - asidePlaceable.height) / 2)
        }
    }
}

/** raft-ui `Badge appearance="soft" variant="muted"`: `control-height-compact`, `control-radius-compact`, caption semibold. */
@Composable
private fun ComposerSuggestionSoftBadge(label: String) {
    Box(
        modifier =
            Modifier
                // At least the chip's height: large text grows it instead of clipping the label.
                .heightIn(min = RaftTheme.controls.compactHeight)
                .background(RaftColor.InactiveSoft, RoundedCornerShape(RaftTheme.controls.compactRadius))
                .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = RaftType.Caption.withRaftFontWeight(FontWeight.SemiBold),
            color = RaftColor.TextBlack,
            maxLines = 1
        )
    }
}

/** Web hides the "Not notified" banner in a DM composer (`isDmComposer`: the composer's own channel is a DM). */
internal fun ThreadComposerSurface.showsUnresolvedMentionNotice(): Boolean =
    kind != RaftThreadSurfaceKind.DirectMessage

/** Web shows agent delivery warnings only in a DM composer (`isDmComposer`: the composer's own channel is a DM). */
internal fun ThreadComposerSurface.showsDeliveryWarningNotice(): Boolean =
    kind == RaftThreadSurfaceKind.DirectMessage

/** Composer event of the "Not notified" banner's × ([SharedThreadComposerDraftIntent.DismissUnresolvedMentions]). */
internal const val ThreadComposerDismissUnresolvedMentionsEvent = "dismissUnresolvedMentions"

/** Composer event of the DM delivery-warning banner's × ([SharedThreadComposerDraftIntent.DismissDeliveryWarnings]). */
internal const val ThreadComposerDismissDeliveryWarningsEvent = "dismissDeliveryWarnings"

internal enum class ThreadComposerDeliveryWarningKind {
    AgentStopped,
    AgentBusyOnTool,
    AgentStuckOnTool,
}

/**
 * Web MessageInput's priority when a DM send returns `deliveryWarnings` (slock #19639):
 * stopped wins over a long-running tool (`outputUnreported`), which wins over a stuck command.
 */
internal fun threadComposerDeliveryWarningKind(
    warnings: List<RaftMessageDeliveryWarning>,
): ThreadComposerDeliveryWarningKind? {
    if (warnings.isEmpty()) return null
    return when {
        warnings.any { it.reason == RaftMessageDeliveryWarningReason.AgentStopped } ->
            ThreadComposerDeliveryWarningKind.AgentStopped
        warnings.any { it.outputUnreported } ->
            ThreadComposerDeliveryWarningKind.AgentBusyOnTool
        else ->
            ThreadComposerDeliveryWarningKind.AgentStuckOnTool
    }
}

/**
 * Web MessageInput's DM delivery-warning banner: `<Banner intent="warning" density="sm" onClose
 * closeLabel="Dismiss delivery warning">…</Banner>`. Stays until its ×, the next send or a
 * composer switch (no timeout, as on web).
 */
@Composable
private fun DeliveryWarningsNotice(
    warnings: List<RaftMessageDeliveryWarning>,
    onDismiss: () -> Unit,
) {
    val kind = threadComposerDeliveryWarningKind(warnings) ?: return
    val descriptionRes =
        when (kind) {
            ThreadComposerDeliveryWarningKind.AgentStopped ->
                Res.string.thread_composer_agent_stopped_delivery_warning
            ThreadComposerDeliveryWarningKind.AgentBusyOnTool ->
                Res.string.thread_composer_agent_busy_on_tool_delivery_warning
            ThreadComposerDeliveryWarningKind.AgentStuckOnTool ->
                Res.string.thread_composer_agent_stuck_delivery_warning
        }
    RaftBanner(
        description = stringResource(descriptionRes),
        status = RaftBannerStatus.Warning,
        size = RaftBannerSize.Sm,
        onDismiss = onDismiss,
        dismissLabel = stringResource(Res.string.thread_composer_dismiss_delivery_warning),
    )
}

/** Web `message.composer.unresolvedMentions`: the handles as the server sent them, joined by ", ". */
internal fun threadComposerUnresolvedMentionHandlesLabel(handles: List<String>): String = handles.joinToString(", ")

/**
 * Web MessageInput's unresolved-mention notice: `<Banner intent="warning" density="sm" onClose
 * closeLabel="Dismiss unnotified mention warning">Not notified: {handles}. …</Banner>`. It stays
 * until its ×, the next send or a composer switch (no timeout, as on web).
 */
@Composable
private fun UnresolvedMentionsNotice(
    handles: List<String>,
    onDismiss: () -> Unit,
) {
    RaftBanner(
        description = stringResource(
            Res.string.thread_composer_unresolved_mentions,
            threadComposerUnresolvedMentionHandlesLabel(handles)
        ),
        status = RaftBannerStatus.Warning,
        size = RaftBannerSize.Sm,
        onDismiss = onDismiss,
        dismissLabel = stringResource(Res.string.thread_composer_dismiss_unresolved_mentions),
    )
}

@Composable
private fun MentionActionNotice(
    title: String?,
    detail: String
) {
    // Web MessageInput mention notice: one line, `rounded-control bg-fill-muted px-2.5 py-1.5
    // text-caption font-semibold text-foreground-muted` (12/16 600).
    val heading = title?.trim()?.takeIf { it.isNotEmpty() }
    val text =
        when {
            heading == null -> detail
            heading.last() in ".!?。！？" -> "$heading $detail"
            else -> "$heading. $detail"
        }
    Text(
        text = text,
        style = RaftTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
        color = RaftTheme.colors.foregroundMuted,
        modifier =
            Modifier
                .fillMaxWidth()
                .background(RaftTheme.colors.fillMuted, RaftTheme.shapes.control)
                .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

@Composable
private fun PendingMentionActionBanner(
    actions: List<RaftPendingMentionActionItem>,
    pendingMentionTargetMap: PendingMentionTargetMap,
    channelLabel: String,
    actionStates: Map<String, String>,
    removingIds: Set<String>,
    executingIds: Set<String>,
    executingStates: Map<String, String>,
    onInvite: (String) -> Unit,
    onNotify: (String) -> Unit,
    onDismiss: (String) -> Unit,
    onAddAll: () -> Unit,
    mentionActionNoticeTitle: String?,
    mentionActionNotice: String?,
    initialDetailsVisible: Boolean,
    onOpenDetails: () -> Unit
) {
    var detailsVisible by remember { mutableStateOf(initialDetailsVisible && actions.size >= 2) }
    val visibleActions =
        actions
            .filterNot { it.resolutionId.trim() in removingIds }
            .map(RaftPendingMentionActionItem::withNormalizedResolutionId)
            .distinctBy(RaftPendingMentionActionItem::resolutionId)
    val displayedActions =
        visibleActions.ifEmpty {
            actions.take(1).map(RaftPendingMentionActionItem::withNormalizedResolutionId)
        }
    val eligibleActions =
        eligiblePendingMentionActionBatch(
            actions = displayedActions,
            actionStates = actionStates,
            removingIds = removingIds,
            executingIds = executingIds
        )
    val batchExecutingIds =
        displayedActions
            .map { it.resolutionId }
            .distinct()
            .filter { resolutionId ->
                resolutionId in executingIds && executingStates[resolutionId] == "added"
            }
    val batchExecuting = batchExecutingIds.size >= 2
    LaunchedEffect(displayedActions.size, detailsVisible) {
        if (detailsVisible && displayedActions.isEmpty()) detailsVisible = false
    }
    Box(modifier = Modifier.fillMaxWidth()) {
        // raft-ui card: card layer, container radius, hairline, no shadow.
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .raftCardSurface()
                    .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (displayedActions.size == 1) {
                val action = displayedActions.single()
                PendingMentionActionRow(
                    action = action,
                    resolvedTarget = pendingMentionTargetMap.resolve(action),
                    channelLabel = action.channelName.toComposerChannelMentionLabel() ?: channelLabel,
                    executing = action.resolutionId in executingIds,
                    localState = actionStates[action.resolutionId],
                    removing = action.resolutionId in removingIds,
                    executingState = executingStates[action.resolutionId],
                    onInvite = { onInvite(action.resolutionId) },
                    onNotify = { onNotify(action.resolutionId) },
                    onDismiss = { onDismiss(action.resolutionId) }
                )
            } else {
                PendingMentionActionBatchSummary(
                    actions = displayedActions,
                    pendingMentionTargetMap = pendingMentionTargetMap,
                    channelLabel = channelLabel,
                    addAllVisible = eligibleActions.size >= 2 || batchExecuting,
                    batchExecuting = batchExecuting,
                    onAddAll = onAddAll,
                    onView = {
                        onOpenDetails()
                        detailsVisible = true
                    }
                )
            }
        }
    }
    // raft-ui Drawer as a bottom sheet (RaftSheet): the summary as its title, the actions in the
    // scrolling body, Add all / Done stacked at the bottom. Its RaftWindowDialog gives it the
    // theme's scrim and system bars and blocks the back swipe.
    if (detailsVisible) {
        val closeMentionSheet: () -> Unit = { detailsVisible = false }
        RaftSheet(
            onDismissRequest = closeMentionSheet,
            title = localizedPendingMentionBatchSummary(displayedActions.size, channelLabel),
            actions = {
                PendingMentionActionDetailsActions(
                    eligibleCount = eligibleActions.size,
                    batchExecuting = batchExecuting,
                    onAddAll = onAddAll,
                    onClose = closeMentionSheet
                )
            }
        ) {
            PendingMentionActionDetailsList(
                actions = displayedActions,
                pendingMentionTargetMap = pendingMentionTargetMap,
                channelLabel = channelLabel,
                actionStates = actionStates,
                removingIds = removingIds,
                executingIds = executingIds,
                executingStates = executingStates,
                mentionActionNoticeTitle = mentionActionNoticeTitle,
                mentionActionNotice = mentionActionNotice,
                onInvite = onInvite,
                onNotify = onNotify,
                onDismiss = onDismiss
            )
        }
    }
}

private fun RaftPendingMentionActionItem.withNormalizedResolutionId(): RaftPendingMentionActionItem {
    val normalized = resolutionId.trim()
    return if (normalized == resolutionId) this else copy(resolutionId = normalized)
}

@Composable
private fun PendingMentionActionBatchSummary(
    actions: List<RaftPendingMentionActionItem>,
    pendingMentionTargetMap: PendingMentionTargetMap,
    channelLabel: String,
    addAllVisible: Boolean,
    batchExecuting: Boolean,
    onAddAll: () -> Unit,
    onView: () -> Unit
) {
    val summary = localizedPendingMentionBatchSummary(actions.size, channelLabel)
    val overflowCount = (actions.size - 2).coerceAtLeast(0)
    val visibleNames =
        actions.take(2).joinToString(separator = " · ") { action ->
            action.targetLabel(pendingMentionTargetMap.displayName(action))
        }
    val namesLabel =
        if (overflowCount > 0) {
            "$visibleNames · ${stringResource(Res.string.thread_composer_mention_batch_more, overflowCount)}"
        } else {
            visibleNames
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PendingMentionActionAvatarStack(
            actions = actions,
            pendingMentionTargetMap = pendingMentionTargetMap,
            contentDescription = stringResource(Res.string.thread_composer_mention_batch_avatar_description, actions.size)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = summary,
                style = RaftType.Button.copy(fontSize = 12.sp),
                color = RaftColor.TextBlack,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = namesLabel,
                modifier = Modifier.testTag(PendingMentionActionBatchNamesTestTag),
                style = RaftType.Caption,
                color = RaftColor.TextMutedGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (addAllVisible) {
            ComposerTextChip(
                text =
                    if (batchExecuting) {
                        stringResource(Res.string.thread_composer_mention_batch_adding)
                    } else {
                        stringResource(Res.string.thread_composer_mention_batch_add_all)
                    },
                variant = ComposerTextChipVariant.White,
                enabled = !batchExecuting,
                loading = batchExecuting,
                leadingIcon = RaftLucideIconName.UserPlus,
                onClick = onAddAll
            )
        }
        ComposerTextChip(
            text = stringResource(Res.string.thread_composer_mention_batch_view),
            variant = ComposerTextChipVariant.White,
            enabled = true,
            leadingIcon = RaftLucideIconName.Users,
            onClick = onView
        )
    }
}

@Composable
private fun PendingMentionActionAvatarStack(
    actions: List<RaftPendingMentionActionItem>,
    pendingMentionTargetMap: PendingMentionTargetMap,
    contentDescription: String
) {
    Row(
        modifier = Modifier.semantics { this.contentDescription = contentDescription },
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        actions.take(2).forEach { action ->
            val target = pendingMentionTargetMap.resolve(action)
            RaftMemberAvatar(
                identity = action.targetAvatarIdentity(target),
                label = target?.avatarDisplayLabel() ?: action.targetAvatarName(),
                avatarSize = 24.dp,
                carriedAvatarWireValue = action.targetAvatarWireValue() ?: target?.avatarWireValue,
            )
        }
        val overflowCount = (actions.size - 2).coerceAtLeast(0)
        if (overflowCount > 0) {
            Box(
                modifier =
                    Modifier
                        .size(24.dp)
                        .background(RaftColor.FillMuted, RoundedCornerShape(RaftAppRadius.Sticker)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(Res.string.thread_composer_mention_batch_more, overflowCount),
                    style = RaftType.Caption.copy(fontSize = 9.sp, lineHeight = 11.sp),
                    color = RaftColor.TextBlack,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun PendingMentionActionDetailsList(
    actions: List<RaftPendingMentionActionItem>,
    pendingMentionTargetMap: PendingMentionTargetMap,
    channelLabel: String,
    actionStates: Map<String, String>,
    removingIds: Set<String>,
    executingIds: Set<String>,
    executingStates: Map<String, String>,
    mentionActionNoticeTitle: String?,
    mentionActionNotice: String?,
    onInvite: (String) -> Unit,
    onNotify: (String) -> Unit,
    onDismiss: (String) -> Unit
) {
    mentionActionNotice?.takeIf { it.isNotBlank() }?.let { notice ->
        Box(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            MentionActionNotice(title = mentionActionNoticeTitle, detail = notice)
        }
    }
    // The sheet's body scrolls: a plain column (a mention batch is a handful of rows).
    actions.forEachIndexed { index, action ->
        key(action.resolutionId) {
            PendingMentionActionCompactRow(
                action = action,
                resolvedTarget = pendingMentionTargetMap.resolve(action),
                channelLabel = action.channelName.toComposerChannelMentionLabel() ?: channelLabel,
                executing = action.resolutionId in executingIds,
                localState = actionStates[action.resolutionId],
                removing = action.resolutionId in removingIds,
                executingState = executingStates[action.resolutionId],
                onInvite = { onInvite(action.resolutionId) },
                onNotify = { onNotify(action.resolutionId) },
                onDismiss = { onDismiss(action.resolutionId) }
            )
            if (index < actions.lastIndex) RaftSeparator()
        }
    }
}

@Composable
private fun PendingMentionActionDetailsActions(
    eligibleCount: Int,
    batchExecuting: Boolean,
    onAddAll: () -> Unit,
    onClose: () -> Unit
) {
    if (eligibleCount >= 2 || batchExecuting) {
        RaftButton(
            text =
                if (batchExecuting) {
                    stringResource(Res.string.thread_composer_mention_batch_adding)
                } else {
                    stringResource(Res.string.thread_composer_mention_batch_add_all)
                },
            onClick = onAddAll,
            modifier = Modifier.fillMaxWidth(),
            variant = RaftButtonVariant.Primary,
            size = RaftButtonSize.Lg,
            loading = batchExecuting,
            leadingIcon = {
                val ink = LocalRaftContentColor.current.takeIf { it.isSpecified } ?: RaftTheme.colors.foreground
                RaftLucideIcon(RaftLucideIconName.UserPlus, modifier = Modifier.size(16.dp), color = raftArgbHex(ink))
            }
        )
    }
    RaftButton(
        text = stringResource(Res.string.common_done),
        onClick = onClose,
        modifier = Modifier.fillMaxWidth(),
        size = RaftButtonSize.Lg
    )
}

@Composable
private fun PendingMentionActionCompactRow(
    action: RaftPendingMentionActionItem,
    resolvedTarget: PendingMentionTargetEntry?,
    channelLabel: String,
    executing: Boolean,
    localState: String?,
    removing: Boolean,
    executingState: String?,
    onInvite: () -> Unit,
    onNotify: () -> Unit,
    onDismiss: () -> Unit
) {
    val targetLabel = action.targetLabel(resolvedTarget?.displayName)
    val targetAvatarLabel = resolvedTarget?.avatarDisplayLabel() ?: action.targetAvatarName()
    val canInvite = action.supportsMentionAction("invite") && localState == null
    val canNotify = action.supportsMentionAction("notify") && localState == null
    val contentAlpha = if (removing) 0.45f else 1f
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RaftMemberAvatar(
            identity = action.targetAvatarIdentity(resolvedTarget),
            label = targetAvatarLabel,
            avatarSize = 28.dp,
            carriedAvatarWireValue = action.targetAvatarWireValue() ?: resolvedTarget?.avatarWireValue,
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = targetLabel,
                modifier = Modifier.testTag(PendingMentionActionRowTargetTestTag),
                style = RaftType.Button.copy(fontSize = 12.sp),
                color = RaftColor.TextBlack.copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text =
                    if (action.isLoungeAgentExcluded()) {
                        stringResource(Res.string.thread_composer_mention_lounge_agent_excluded, targetLabel)
                    } else {
                        stringResource(Res.string.thread_composer_mention_batch_row_status, channelLabel)
                    },
                modifier = Modifier.testTag(PendingMentionActionRowStatusTestTag),
                style = RaftType.Caption.copy(fontSize = 10.sp, lineHeight = 12.sp),
                color = RaftColor.TextMutedGray.copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (localState == "added") {
                ComposerTextChip(
                    stringResource(Res.string.thread_composer_mention_added_chip),
                    variant = ComposerTextChipVariant.Disabled,
                    enabled = false,
                    leadingIcon = RaftLucideIconName.Check,
                    onClick = {}
                )
            } else if (canInvite) {
                ComposerTextChip(
                    if (executingState == "added") {
                        stringResource(Res.string.thread_composer_mention_adding_chip)
                    } else {
                        stringResource(Res.string.thread_composer_mention_add_chip)
                    },
                    variant = ComposerTextChipVariant.White,
                    enabled = !executing,
                    loading = executingState == "added",
                    leadingIcon = RaftLucideIconName.UserPlus,
                    onClick = onInvite
                )
            }
            if (localState == "notified") {
                ComposerTextChip(
                    stringResource(Res.string.thread_composer_mention_notified_chip),
                    variant = ComposerTextChipVariant.Disabled,
                    enabled = false,
                    leadingIcon = RaftLucideIconName.Check,
                    onClick = {}
                )
            } else if (canNotify) {
                ComposerTextChip(
                    if (executingState == "notified") {
                        stringResource(Res.string.thread_composer_mention_notifying_chip)
                    } else {
                        stringResource(Res.string.thread_composer_mention_notify_chip)
                    },
                    variant = ComposerTextChipVariant.White,
                    enabled = !executing,
                    loading = executingState == "notified",
                    leadingIcon = RaftLucideIconName.BellRing,
                    onClick = onNotify
                )
            }
            ComposerTextChip(
                stringResource(Res.string.thread_composer_mention_ignore_chip),
                variant = ComposerTextChipVariant.MutedText,
                enabled = !executing,
                onClick = onDismiss
            )
        }
    }
}

@Composable
private fun localizedPendingMentionBatchSummary(count: Int, channelLabel: String): String =
    if (count == 1) {
        stringResource(Res.string.thread_composer_mention_batch_summary_one, channelLabel)
    } else {
        stringResource(Res.string.thread_composer_mention_batch_summary_many, count, channelLabel)
    }

@Composable
private fun PendingMentionActionRow(
    action: RaftPendingMentionActionItem,
    resolvedTarget: PendingMentionTargetEntry?,
    channelLabel: String,
    executing: Boolean,
    localState: String?,
    removing: Boolean,
    executingState: String?,
    onInvite: () -> Unit,
    onNotify: () -> Unit,
    onDismiss: () -> Unit
) {
    val targetDisplayName = resolvedTarget?.displayName
    val targetLabel = action.targetLabel(targetDisplayName)
    val targetAvatarLabel = resolvedTarget?.avatarDisplayLabel() ?: action.targetAvatarName()
    val targetAvatarWireValue = action.targetAvatarWireValue() ?: resolvedTarget?.avatarWireValue
    val canInvite = action.supportsMentionAction("invite") && localState == null
    val canNotify = action.supportsMentionAction("notify") && localState == null
    val contentColor = if (removing) RaftColor.TextBlack.copy(alpha = 0.45f) else RaftColor.TextBlack
    val mutedColor = if (removing) RaftColor.TextMutedGray.copy(alpha = 0.45f) else RaftColor.TextMutedGray
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Web PendingMentionActionStripRow: `items-center gap-2`, a 14px UserX in hint ink, a 20px avatar.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RaftLucideIcon(
                RaftLucideIconName.UserX,
                modifier = Modifier.size(14.dp),
                color = raftArgbHex(RaftTheme.colors.foregroundHint.let { if (removing) it.copy(alpha = it.alpha * 0.45f) else it })
            )
            RaftMemberAvatar(
                identity = action.targetAvatarIdentity(resolvedTarget),
                label = targetAvatarLabel,
                avatarSize = 20.dp,
                carriedAvatarWireValue = targetAvatarWireValue,
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = targetLabel,
                    modifier = Modifier.testTag(PendingMentionActionRowTargetTestTag),
                    // Web PendingMentionActionStripRow: text-footnote font-bold (13/18 700).
                    style = RaftType.SectionLabel,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = action.localizedPendingMentionActionDescription(channelLabel, localState, targetDisplayName),
                    modifier = Modifier.testTag(PendingMentionActionRowStatusTestTag),
                    style = RaftType.Caption.copy(color = mutedColor),
                    color = mutedColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (localState == "added") {
                ComposerTextChip(
                    stringResource(Res.string.thread_composer_mention_added_chip),
                    variant = ComposerTextChipVariant.Disabled,
                    enabled = false,
                    leadingIcon = RaftLucideIconName.Check,
                    onClick = {}
                )
            } else if (canInvite) {
                ComposerTextChip(
                    if (executingState == "added") {
                        stringResource(Res.string.thread_composer_mention_adding_chip)
                    } else {
                        stringResource(Res.string.thread_composer_mention_add_chip)
                    },
                    variant = ComposerTextChipVariant.White,
                    enabled = !executing,
                    loading = executingState == "added",
                    leadingIcon = RaftLucideIconName.UserPlus,
                    onClick = onInvite
                )
            }
            if (localState == "notified") {
                ComposerTextChip(
                    stringResource(Res.string.thread_composer_mention_notified_chip),
                    variant = ComposerTextChipVariant.Disabled,
                    enabled = false,
                    leadingIcon = RaftLucideIconName.Check,
                    onClick = {}
                )
            } else if (canNotify) {
                ComposerTextChip(
                    if (executingState == "notified") {
                        stringResource(Res.string.thread_composer_mention_notifying_chip)
                    } else {
                        stringResource(Res.string.thread_composer_mention_notify_chip)
                    },
                    variant = ComposerTextChipVariant.White,
                    enabled = !executing,
                    loading = executingState == "notified",
                    leadingIcon = RaftLucideIconName.BellRing,
                    onClick = onNotify
                )
            }
            ComposerTextChip(
                stringResource(Res.string.thread_composer_mention_ignore_chip),
                variant = ComposerTextChipVariant.MutedText,
                enabled = !executing,
                onClick = onDismiss
            )
        }
    }
}

@Composable
internal fun ComposerAttachmentTray(
    attachments: List<RaftPendingAttachmentItem>,
    enabled: Boolean,
    previewEnabled: Boolean,
    reorderEnabled: Boolean = false,
    onReorder: (List<String>) -> Unit = {},
    onEvent: (action: String, attachmentId: String) -> Unit
) {
    // raft-ui `ComposerAttachments` (`gap-2 pt-1.5 pe-1.5`): the top and end room keeps each
    // tile's overhanging remove sticker inside the tray. One row that scrolls sideways (#4067): on
    // a phone a file tile fills a wrapped row, and a few of them pushed the text field off the
    // screen. The tile cut off at the edge shows there is more.
    RaftDesignSystemTheme {
        // web MessageInput `SortableAttachment` (dnd-kit, horizontal): the tiles reorder by drag.
        // On a touch screen a 500ms hold lifts a tile (raft-ui touch-drag), so a sideways swipe
        // still scrolls the tray and a tap still previews; letting go commits the new order,
        // which is the order the message sends its attachments in.
        val scrollState = rememberScrollState()
        val ids = attachments.map { it.id }
        val reorderState =
            rememberRaftReorderState(
                order = ids,
                gap = RaftComposerAttachmentGap,
                clampToEnds = true,
                orientation = Orientation.Horizontal,
            )
        val byId = attachments.associateBy { it.id }
        val commit by rememberUpdatedState(onReorder)
        val moveLeft = stringResource(Res.string.thread_composer_attachment_move_left)
        val moveRight = stringResource(Res.string.thread_composer_attachment_move_right)
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val canReorder = reorderEnabled && enabled && attachments.size > 1
        // The drag's order; a tile the state hasn't synced yet (added this frame) shows at its end.
        val shown = reorderState.order.filter { it in byId } + ids.filterNot { it in reorderState.order }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .raftReorderableViewport(reorderState, scrollState)
                    .horizontalScroll(scrollState)
                    .padding(top = RaftComposerAttachmentRemoveOverhang, end = RaftComposerAttachmentRemoveOverhang),
            horizontalArrangement = Arrangement.spacedBy(RaftComposerAttachmentGap)
        ) {
            shown.forEach { id ->
                val attachment = byId.getValue(id)
                key(id) {
                    ComposerAttachmentPreviewChip(
                        attachment = attachment,
                        enabled = enabled,
                        previewEnabled = previewEnabled,
                        modifier =
                            Modifier
                                .testTag(ComposerAttachmentTileTagPrefix + id)
                                .raftReorderableItem(
                                    state = reorderState,
                                    key = id,
                                    onOrderChange = { commit(it) },
                                    enabled = canReorder,
                                    liftedRadius = RaftRadius.Control,
                                ),
                        // A screen reader focuses the tile (the remove sticker is its own control):
                        // Move left / Move right sit there. Toward the start / the end: left /
                        // right unless right-to-left.
                        tileModifier =
                            if (canReorder) {
                                Modifier
                                    .semantics(mergeDescendants = true) {}
                                    .raftReorderableActions(
                                        state = reorderState,
                                        key = id,
                                        onOrderChange = { commit(it) },
                                        moveUpLabel = if (rtl) moveRight else moveLeft,
                                        moveDownLabel = if (rtl) moveLeft else moveRight,
                                    )
                            } else {
                                Modifier
                            },
                        onPreview = { onEvent("previewAttachment", attachment.id) },
                        onRemove = { onEvent("removeAttachment", attachment.id) },
                        onRetry = { onEvent("retryAttachments", attachment.id) }
                    )
                }
            }
        }
    }
}

/** A tray tile's test tag: this prefix and the attachment's id. */
internal const val ComposerAttachmentTileTagPrefix = "composer-attachment-"

/**
 * One tile of the tray on raft-ui `ComposerAttachment` (web MessageInput `SortableAttachmentChip`):
 * the image or file tile, the uploading or failed overlay, and the remove sticker.
 */
@Composable
private fun ComposerAttachmentPreviewChip(
    attachment: RaftPendingAttachmentItem,
    enabled: Boolean,
    previewEnabled: Boolean,
    modifier: Modifier = Modifier,
    tileModifier: Modifier = Modifier,
    onPreview: () -> Unit,
    onRemove: () -> Unit,
    onRetry: () -> Unit
) {
    val imagePreviewUri = attachment.previewUri?.takeIf { it.isNotBlank() }
    val onOpen = onPreview.takeIf { attachment.canOpenComposerAttachmentPreview(previewEnabled) }
    // The upload meter's chip state (phase, percent, words); a failed tile only while enabled.
    val upload =
        attachment.uploadDisplay?.takeIf {
            (it.phase != RaftComposerUploadPhase.Failed && it.phase != RaftComposerUploadPhase.DiscardFailed) || enabled
        }
    RaftComposerAttachment(modifier) {
        if (attachment.isComposerImageAttachment()) {
            RaftComposerAttachmentImage(
                // With no thumbnail (its picture names the file) the tile says which file it is.
                modifier =
                    if (imagePreviewUri == null) {
                        tileModifier.semantics { contentDescription = attachment.fileName }
                    } else {
                        tileModifier
                    },
                onClick = onOpen
            ) {
                if (imagePreviewUri != null) {
                    RaftAspectFitImagePreviewSurface(
                        source = imagePreviewUri,
                        contentDescription = attachment.fileName,
                        modifier = Modifier.fillMaxSize(),
                        borderWidth = 0.dp,
                        contentScale = RaftImageThumbnailContentScale
                    )
                } else if (upload == null) {
                    // With no thumbnail, an overlay's spinner or text stands in for the glyph.
                    RaftLucideIcon(RaftLucideIconName.Image, modifier = Modifier.size(20.dp), color = raftArgbHex(RaftTheme.colors.foregroundMuted))
                }
            }
        } else {
            RaftComposerAttachmentFile(
                title = attachment.fileName,
                meta =
                    listOf(
                        stringResource(Res.string.thread_composer_attachment_file),
                        attachment.displaySizeLabel(),
                    ).filter { it.isNotBlank() }.joinToString(" · "),
                modifier = tileModifier,
                onClick = onOpen
            ) {
                RaftLucideIcon(RaftLucideIconName.FileText, modifier = Modifier.size(16.dp), color = raftArgbHex(RaftTheme.colors.foregroundMuted))
            }
        }
        // The web's overlays on file and image tiles alike; mobile keeps Retry on a failed upload
        // and Remove on a failed draft discard (never re-uploading a completed server reservation).
        if (upload != null) {
            val failed = upload.phase == RaftComposerUploadPhase.Failed
            val discardFailed = upload.phase == RaftComposerUploadPhase.DiscardFailed
            RaftComposerAttachmentOverlay(
                phase = upload.phase.toComposerAttachmentPhase(),
                percent = upload.percent,
                label = upload.label.localized(),
                action =
                    when {
                        failed -> stringResource(Res.string.common_retry)
                        discardFailed -> stringResource(Res.string.common_remove)
                        else -> null
                    },
                onAction =
                    when {
                        failed -> onRetry
                        discardFailed -> onRemove
                        else -> null
                    }
            )
        }
        if (enabled) {
            RaftComposerAttachmentRemove(
                onClick = onRemove,
                enabled = upload?.phase != RaftComposerUploadPhase.Removing,
                contentDescription = "${stringResource(Res.string.common_remove)} ${attachment.fileName}"
            )
        }
    }
}

/**
 * The overlay a tile shows, or null at rest. A failed upload shows only while the composer is
 * enabled (Retry needs it). Main has no checking/finishing state yet; the transfer-progress
 * model maps onto [RaftComposerAttachmentPhase] here.
 */
/** The design system's overlay phase for the upload/discard chip phase. */
private fun RaftComposerUploadPhase.toComposerAttachmentPhase(): RaftComposerAttachmentPhase =
    when (this) {
        RaftComposerUploadPhase.Checking -> RaftComposerAttachmentPhase.Checking
        RaftComposerUploadPhase.CompressingQueued -> RaftComposerAttachmentPhase.Checking
        RaftComposerUploadPhase.Compressing -> RaftComposerAttachmentPhase.Uploading
        RaftComposerUploadPhase.Uploading -> RaftComposerAttachmentPhase.Uploading
        RaftComposerUploadPhase.Finishing -> RaftComposerAttachmentPhase.Finishing
        RaftComposerUploadPhase.Removing -> RaftComposerAttachmentPhase.Checking
        RaftComposerUploadPhase.Failed -> RaftComposerAttachmentPhase.Failed
        RaftComposerUploadPhase.DiscardFailed -> RaftComposerAttachmentPhase.Failed
    }

internal fun RaftPendingAttachmentItem.isComposerImageAttachment(): Boolean {
    val normalizedMime = mimeType?.substringBefore(";")?.trim()?.lowercase().orEmpty()
    return normalizedMime.startsWith("image/") && normalizedMime != "image/svg+xml"
}

@Composable
private fun ComposerSuggestionPanel(
    title: String?,
    showTitleDivider: Boolean = true,
    panelHeight: Dp,
    itemCount: Int,
    itemKey: (Int) -> Any,
    /** The keyboard-highlighted item (of [itemCount]), kept in view as it moves; null: none. */
    highlightedItem: Int? = null,
    itemContent: @Composable (Int) -> Unit
) {
    val listState = rememberLazyListState()
    // Its lazy index: after the top inset and the title.
    ThreadComposerSuggestionRevealEffect(
        listState = listState,
        listIndex = highlightedItem?.let { item -> 1 + (if (title != null) 1 else 0) + item }
    )
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(panelHeight)
                // raft-ui `ComposerSuggestionList`: popover layer, seam ring, float shadow.
                .raftLookOverlaySurface(),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().height(panelHeight),
            state = listState
        ) {
            // `p-1` block inset; the side inset lives on the rows and labels.
            item(key = "inset-top", contentType = "inset") {
                Spacer(modifier = Modifier.height(ComposerSuggestionPanelInset))
            }
            if (title != null) {
                item(key = "header-$title", contentType = "header") {
                    ComposerSuggestionHeader(
                        text = title,
                        bottomDivider = showTitleDivider
                    )
                }
            }
            items(itemCount, key = itemKey) { index ->
                itemContent(index)
            }
            item(key = "inset-bottom", contentType = "inset") {
                Spacer(modifier = Modifier.height(ComposerSuggestionPanelInset))
            }
        }
    }
}

@Composable
private fun ComposerChannelSuggestionRow(
    channel: RaftComposerChannelItem,
    selected: Boolean,
    onClick: () -> Unit
) {
    val display =
        rememberChannelDisplay(
            serverId = channel.serverId,
            channelId = channel.channelId,
            fallbackName = channel.name,
            fallbackType = channel.channelType,
            fallbackDescription = channel.subtitle,
            fallbackArchived = channel.archived,
        )
    val effectiveName = display.name.ifBlank { channel.name }
    val effectiveSubtitle = if (display.isCanonicalLoaded) display.description else channel.subtitle
    val effectiveArchived = if (display.isCanonicalLoaded) display.archived else channel.archived
    ComposerSuggestionInteractiveRow(
        selected = selected,
        muted = false,
        selectedColor = RaftColor.BrandSoft,
        minHeight = ComposerChannelSuggestionRowMinHeight,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier =
                    Modifier
                        .size(ComposerChannelSuggestionIconSize)
                        // raft-ui framed suggestion icon: fill-muted sticker, muted glyph.
                        .background(RaftColor.FillMuted, RoundedCornerShape(RaftAppRadius.Sticker)),
                contentAlignment = Alignment.Center
            ) {
                // web MessageInput channel suggestion `ChannelIcon`: the channel's own kind glyph.
                RaftChannelKindIcon(
                    display.kindGlyph(channel.serverPublicPageLive),
                    size = ComposerChannelSuggestionGlyphSize,
                    color = raftArgbHex(RaftColor.TextMuted)
                )
            }
            Spacer(modifier = Modifier.width(ComposerSuggestionItemGap))
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ComposerSuggestionContentGap)
            ) {
                Text(
                    text = effectiveName,
                    style = ComposerSuggestionTitleStyle,
                    color = RaftColor.TextBlack,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                effectiveSubtitle?.takeIf { it.isNotBlank() }?.let { subtitle ->
                    Text(
                        text = subtitle,
                        style = RaftType.Caption.copy(color = RaftColor.ForegroundHint),
                        color = RaftColor.ForegroundHint,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            // web MessageInput `#` row: an archived channel's soft muted badge at the end.
            if (effectiveArchived) {
                Spacer(modifier = Modifier.width(ComposerSuggestionContentGap))
                RaftBadge(
                    text = stringResource(Res.string.channel_settings_status_archived),
                    appearance = RaftBadgeAppearance.Soft,
                    variant = RaftBadgeVariant.Muted
                )
            }
        }
    }
}

@Composable
private fun ComposerSuggestionInteractiveRow(
    selected: Boolean,
    muted: Boolean,
    selectedColor: Color,
    minHeight: Dp,
    mutedOverlay: Boolean = false,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit
) {
    // raft-ui item: `hover:bg-brand-soft data-[highlighted=true]:bg-brand-soft`. The highlighted
    // item keeps the fill; hover and press take the same wash through raftClickable's Highlight
    // tier (no platform ripple).
    val background = if (selected) selectedColor else Color.Transparent
    // raft-ui `ComposerSuggestionList` item: inset 4dp (p-1) inside the
    // popover, rounded-chip highlight, px-2.5.
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = ComposerSuggestionPanelInset)
                .background(background, RoundedCornerShape(RaftAppRadius.Chip))
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = minHeight)
                    // A mouse press keeps the editor's focus, so the click lands and inserts at
                    // the caret ([threadComposerSuggestionKeepsEditorFocus]).
                    .threadComposerSuggestionKeepsEditorFocus()
                    .raftClickable(
                        onClick = onClick,
                        shape = RoundedCornerShape(RaftAppRadius.Chip),
                        tier = RaftHoverTier.Highlight,
                        selected = selected,
                    )
                    .padding(
                        horizontal = ComposerSuggestionItemPaddingHorizontal,
                        vertical = ComposerSuggestionItemPaddingVertical
                    ),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                // web `opacity-60` on not-in-channel options. An overlay box sized with
                // `fillMaxSize` didn't reliably cover a row that only has a minimum height,
                // so those rows showed at full strength.
                modifier = Modifier.fillMaxWidth().then(if (muted && mutedOverlay) Modifier.alpha(0.6f) else Modifier),
                verticalAlignment = Alignment.CenterVertically
            ) {
                content()
            }
        }
    }
}

@Composable
private fun ComposerSuggestionDivider() {
    Box(
        modifier =
            Modifier
                .padding(horizontal = ComposerSuggestionPanelInset)
                .fillMaxWidth()
                .height(RaftAppStroke.Thin)
                .background(RaftColor.BorderHairline)
    )
}

@Composable
internal fun ComposerIconButton(
    icon: RaftLucideIconName,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    contentDescription: String,
    // raft-ui `ComposerIconButton`: ghost (no fill, no ring) on foreground-icon.
    variant: RaftButtonVariant = RaftButtonVariant.Ghost,
    loading: Boolean = false,
    loadingLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    longClickLabel: String? = null,
    tooltipShortcut: String? = null,
    onClick: () -> Unit
) {
    val showSeparateShortcutTooltip = tooltipShortcut != null && contentDescription.isNotBlank()
    val resolvedLoadingLabel = loadingLabel ?: LocalRaftStrings.current.loading
    val button: @Composable (Modifier) -> Unit = { buttonModifier ->
        RaftIconButton(
            onClick = onClick,
            tooltip = if (showSeparateShortcutTooltip) null else contentDescription.takeIf { it.isNotBlank() },
            contentDescription = contentDescription.takeIf { it.isNotBlank() },
            modifier = buttonModifier,
            variant = variant,
            size = RaftIconButtonSize.Md,
            enabled = enabled,
            loading = loading,
            loadingLabel = resolvedLoadingLabel,
            onLongClick = onLongClick,
            longClickLabel = longClickLabel,
        ) {
            // raft-ui `ComposerIconButton`: `text-foreground-muted` glyphs; the send button keeps
            // its primary ink, and a disabled button keeps the button's own disabled ink.
            RaftSlotIcon(icon, color = RaftTheme.colors.foregroundMuted.takeIf { variant == RaftButtonVariant.Ghost && enabled })
        }
    }
    if (showSeparateShortcutTooltip) {
        RaftTooltip(
            text = contentDescription,
            modifier = modifier,
            openOnLongPress = onLongClick == null,
            shortcut = tooltipShortcut,
        ) {
            button(Modifier)
        }
    } else {
        button(modifier)
    }
}

@Composable
private fun ComposerSendButton(
    enabled: Boolean,
    sending: Boolean,
    finishingDictation: Boolean = false,
    tooltipShortcut: String? = null,
    onClick: () -> Unit
) {
    val sendLabel =
        if (finishingDictation) {
            stringResource(Res.string.thread_voice_dictation_finishing)
        } else {
            stringResource(Res.string.common_send)
        }
    // Busy keeps the pink under the spinner and ignores taps (raft-ui Button > States).
    ComposerIconButton(
        icon = RaftLucideIconName.Send,
        enabled = enabled || sending,
        contentDescription = sendLabel,
        variant = RaftButtonVariant.Primary,
        loading = sending,
        loadingLabel = sendLabel,
        tooltipShortcut = if (finishingDictation) null else tooltipShortcut,
        onClick = onClick
    )
}

internal fun threadComposerVisibleLeftActionGapDp(): Float =
    ThreadComposerLeftActionGroupSpacing.value

internal fun threadComposerVisibleRightActionGapDp(): Float =
    ThreadComposerRightActionGroupSpacing.value

internal fun threadComposerEmbeddedInsetDp(): Float = ThreadComposerEmbeddedInset.value

/** The card's padding round the text (start/end, top, bottom) and the input's own inset, in dp. */
internal fun threadComposerCardPaddingDp(): List<Float> =
    listOf(ThreadComposerCardPadding.value, ThreadComposerCardPadding.value, ThreadComposerCardPaddingBottom.value)

internal fun threadComposerInputPaddingHorizontalDp(): Float = ThreadComposerInputPaddingHorizontal.value

internal fun threadComposerIconButtonSizeDp(): Float = ThreadComposerIconButtonSize.value

internal fun threadComposerIconSizeDp(): Float = ThreadComposerIconSize.value

private enum class ComposerTextChipVariant {
    /** Web PendingMentionActionStripRow / Strip: Add, Notify and Add all are raft-ui `Button variant="outline"`. */
    White,
    Disabled,
    MutedText
}

@Composable
private fun ComposerTextChip(
    text: String,
    variant: ComposerTextChipVariant,
    enabled: Boolean = true,
    loading: Boolean = false,
    leadingIcon: RaftLucideIconName? = null,
    onClick: () -> Unit
) {
    if (variant == ComposerTextChipVariant.MutedText) {
        // Web PendingMentionActionStripRow: Dismiss is a raft-ui `Button variant="ghost" size="md"`.
        RaftButton(
            text = text,
            onClick = onClick,
            variant = RaftButtonVariant.Ghost,
            size = RaftButtonSize.Md,
            enabled = enabled,
        )
        return
    }

    if (variant == ComposerTextChipVariant.Disabled) {
        val colors = RaftTheme.colors
        Row(
            modifier =
                Modifier
                    // Web PendingMentionActionStripRow (slock#18819): sunken fill, no edge,
                    // `h-control-compact rounded-(--control-radius-compact) px-2`.
                    // At least the chip's height: large text grows it instead of clipping the label.
                    .heightIn(min = RaftTheme.controls.compactHeight)
                    .background(colors.fillMuted, RoundedCornerShape(RaftTheme.controls.compactRadius))
                    .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Success-state marks are Lucide icons, not "✓" text glyphs
            // (task #494 follow-up — the glyph used to live in the string
            // resource itself).
            leadingIcon?.let {
                RaftLucideIcon(
                    name = it,
                    color = raftArgbHex(colors.foregroundMuted),
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = text,
                style = RaftType.Caption.withRaftFontWeight(FontWeight.SemiBold),
                color = colors.foregroundMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        return
    }

    RaftButton(
        text = text,
        onClick = onClick,
        variant = RaftButtonVariant.Default,
        size = RaftButtonSize.Md,
        enabled = enabled,
        loading = loading,
        leadingIcon = leadingIcon?.let { icon -> { RaftSlotIcon(icon) } }
    )
}

internal data class RaftComposerSuggestionEdit(
    val text: String,
    val cursor: Int,
    /** The structured mention a picked suggestion adds (`POST /v2/messages` `mentions[]`). */
    val mention: build.raft.app.data.ThreadSendMessageMention? = null,
)

/** Composer event carrying a picked structured mention ([encodeThreadComposerMentionEvent]). */
internal const val ThreadComposerSelectMentionEvent = "selectMention"

private val ThreadComposerMentionEventJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

internal fun encodeThreadComposerMentionEvent(mention: build.raft.app.data.ThreadSendMessageMention): String =
    ThreadComposerMentionEventJson.encodeToString(build.raft.app.data.ThreadSendMessageMention.serializer(), mention)

internal fun decodeThreadComposerMentionEvent(value: String?): build.raft.app.data.ThreadSendMessageMention? =
    value?.let {
        runCatching {
            ThreadComposerMentionEventJson.decodeFromString(build.raft.app.data.ThreadSendMessageMention.serializer(), it)
        }.getOrNull()
    }

/** Composer event reconciling typed/pasted/restored structured mentions under `mention_nicknames_v0`. */
internal const val ThreadComposerSyncMentionsEvent = "syncMentions"

internal fun encodeThreadComposerCompositionMeta(composition: TextRange?): String? {
    val active = composition?.takeIf { !it.collapsed } ?: return null
    return "${active.min}:${active.max}"
}

internal fun decodeThreadComposerCompositionMeta(meta: String?): TextRange? {
    if (meta.isNullOrEmpty()) return null
    val sep = meta.indexOf(':')
    if (sep <= 0 || sep >= meta.lastIndex) return null
    val start = meta.substring(0, sep).toIntOrNull() ?: return null
    val end = meta.substring(sep + 1).toIntOrNull() ?: return null
    return if (start in 0 until end) TextRange(start, end) else null
}

@Serializable
internal data class ThreadComposerSyncMentionsPayload(
    val add: List<build.raft.app.data.ThreadSendMessageMention> = emptyList(),
    val allHandles: List<String> = emptyList(),
    val composingStart: Int? = null,
    val composingEnd: Int? = null,
)

internal fun encodeThreadComposerSyncMentionsEvent(payload: ThreadComposerSyncMentionsPayload): String =
    ThreadComposerMentionEventJson.encodeToString(ThreadComposerSyncMentionsPayload.serializer(), payload)

internal fun decodeThreadComposerSyncMentionsEvent(value: String?): ThreadComposerSyncMentionsPayload? =
    value?.let {
        runCatching {
            ThreadComposerMentionEventJson.decodeFromString(ThreadComposerSyncMentionsPayload.serializer(), it)
        }.getOrNull()
    }

/**
 * The structured mention a picked suggestion adds, as web `MessageInput.tsx` `doInsertMention` sends
 * it: a Slack participant `{ type: "external", id: <projection id>, name: <handle> }`, a person
 * `{ type: "user", id: <user id>, name }`, an agent `{ type: "agent", id: <agent id>, name }`. With the
 * id, `POST /v2/messages` notifies exactly the picked actor even when a person and an agent share
 * the name (slock `messageService.resolveMentionTargets`: an ambiguous raw `@name` reaches nobody).
 */
internal fun RaftComposerMemberItem.composerStructuredMentionOrNull(): build.raft.app.data.ThreadSendMessageMention? {
    if (kind != MemberKind.External) return composerPersonOrAgentStructuredMention(kind, memberId, handle)
    val id = memberId?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return build.raft.app.data.ThreadSendMessageMention(type = ComposerStructuredMentionExternalType, id = id, name = handle)
}

internal fun applyRaftComposerSuggestionEdit(
    text: String,
    selectionStart: Int,
    selectionEnd: Int,
    triggerStart: Int,
    replacement: String
): RaftComposerSuggestionEdit? {
    val safeStart = selectionStart.coerceIn(0, text.length)
    val safeEnd = selectionEnd.coerceIn(safeStart, text.length)
    if (triggerStart < 0 || triggerStart > safeStart) return null
    val suffixStart =
        if (replacement.lastOrNull()?.isWhitespace() == true && safeEnd < text.length && text[safeEnd].isWhitespace()) {
            safeEnd + 1
        } else {
            safeEnd
        }
    val nextText = text.substring(0, triggerStart) + replacement + text.substring(suffixStart)
    return RaftComposerSuggestionEdit(
        text = nextText,
        cursor = triggerStart + replacement.length
    )
}

internal fun commitRaftComposerSuggestionToken(
    text: String,
    selectionStart: Int,
    selectionEnd: Int,
    triggerStart: Int
): RaftComposerSuggestionEdit? {
    val safeStart = selectionStart.coerceIn(0, text.length)
    val safeEnd = selectionEnd.coerceIn(safeStart, text.length)
    if (triggerStart < 0 || triggerStart > safeStart) return null
    val nextText =
        if (safeEnd < text.length && text[safeEnd].isWhitespace()) {
            text
        } else {
            text.substring(0, safeEnd) + " " + text.substring(safeEnd)
        }
    return RaftComposerSuggestionEdit(
        text = nextText,
        cursor = (safeEnd + 1).coerceIn(0, nextText.length)
    )
}

internal fun applyRaftComposerDirectMentionInsert(
    text: String,
    selectionStart: Int,
    selectionEnd: Int,
    handle: String
): RaftComposerSuggestionEdit? {
    val token = handle.toThreadMentionToken() ?: return null
    val safeStart = selectionStart.coerceIn(0, text.length)
    val safeEnd = selectionEnd.coerceIn(safeStart, text.length)
    val prefix = text.substring(0, safeStart)
    val suffix = text.substring(safeEnd)
    val leadingSpace = if (prefix.isNotEmpty() && !prefix.last().isWhitespace()) " " else ""
    val trailingSpace = if (suffix.isNotEmpty() && suffix.first().isWhitespace()) "" else " "
    val mention = "$leadingSpace@$token$trailingSpace"
    val nextText = prefix + mention + suffix
    return RaftComposerSuggestionEdit(
        text = nextText,
        cursor = prefix.length + mention.length
    )
}

internal fun normalizeThreadComposerCompositionRange(
    composition: TextRange?,
    textLength: Int
): TextRange? {
    val range = composition ?: return null
    val start = minOf(range.start, range.end).coerceIn(0, textLength)
    val end = maxOf(range.start, range.end).coerceIn(start, textLength)
    return if (start < end) TextRange(start, end) else null
}

private fun activeThreadComposerCompositionRange(
    composition: TextRange?,
    safeStart: Int,
    safeEnd: Int,
    textLength: Int
): TextRange? {
    val normalized = normalizeThreadComposerCompositionRange(composition, textLength) ?: return null
    return if (safeStart <= normalized.end && safeEnd >= normalized.start) normalized else null
}

internal fun threadComposerSuggestionReplacementEnd(
    textLength: Int,
    selectionStart: Int,
    selectionEnd: Int,
    triggerStart: Int,
    composition: TextRange? = null
): Int {
    val safeStart = minOf(selectionStart, selectionEnd).coerceIn(0, textLength)
    val safeEnd = maxOf(selectionStart, selectionEnd).coerceIn(safeStart, textLength)
    val normalized = normalizeThreadComposerCompositionRange(composition, textLength) ?: return safeEnd
    val touchesTriggerOrSelection =
        normalized.start <= safeEnd && normalized.end >= minOf(triggerStart, safeStart)
    return if (touchesTriggerOrSelection) maxOf(safeEnd, normalized.end) else safeEnd
}

private fun isThreadComposerIgnoredComposingSeparator(ch: Char): Boolean =
    ch == '\u2006' || ch == '\u200B' || ch == '\uFEFF' || ch == '\'' || ch == '\u2019'

private fun isThreadComposerComposingContentChar(ch: Char): Boolean =
    !ch.isWhitespace() && !isThreadComposerIgnoredComposingSeparator(ch) && ch != '@' && ch != '#'

/**
 * Characters inserted by CJK / mobile IMEs inside an active marked-text (`composition`) span to
 * separate syllables (e.g. iOS Pinyin / Shuangpin inserts U+2006 SIX-PER-EM SPACE in `@f r`;
 * Android / desktop Pinyin IMEs insert `' '` or apostrophe `'` in `xi'an`). Line breaks, tabs,
 * full-width spaces, leading/trailing ASCII spaces, and anything outside `activeComposition`
 * never count as ignored separators so committed whitespace and trailing Space still terminate.
 */
private fun isThreadComposerIgnoredComposingChar(
    text: String,
    index: Int,
    scanEnd: Int,
    activeComposition: TextRange?
): Boolean {
    val comp = activeComposition ?: return false
    if (index !in comp.start until comp.end) return false
    val ch = text[index]
    if (isThreadComposerIgnoredComposingSeparator(ch)) return true
    if (ch != ' ') return false
    val limit = minOf(scanEnd, comp.end)
    var hasContentBefore = false
    for (prev in (index - 1) downTo comp.start) {
        val prevChar = text[prev]
        if (prevChar.isWhitespace() || prevChar == '@' || prevChar == '#') break
        if (isThreadComposerComposingContentChar(prevChar)) {
            hasContentBefore = true
            break
        }
    }
    if (!hasContentBefore) return false
    for (next in (index + 1) until limit) {
        val nextChar = text[next]
        if (nextChar.isWhitespace() || nextChar == '@' || nextChar == '#') break
        if (isThreadComposerComposingContentChar(nextChar)) return true
    }
    return false
}

internal fun detectRaftComposerSuggestionTrigger(
    text: String,
    cursor: Int = text.length,
    selectionEnd: Int = cursor,
    composition: TextRange? = null
): RaftComposerSuggestionTrigger {
    if (text.isBlank()) {
        return RaftComposerSuggestionTrigger.None
    }
    val safeStart = minOf(cursor, selectionEnd).coerceIn(0, text.length)
    val safeEnd = maxOf(cursor, selectionEnd).coerceIn(safeStart, text.length)
    val activeComposition =
        activeThreadComposerCompositionRange(
            composition = composition,
            safeStart = safeStart,
            safeEnd = safeEnd,
            textLength = text.length
        )
    val scanEnd =
        if (activeComposition != null) {
            maxOf(safeEnd, activeComposition.end).coerceIn(0, text.length)
        } else {
            safeStart
        }
    var triggerIndex = -1
    var triggerChar = ' '
    for (i in (scanEnd - 1) downTo 0) {
        val current = text[i]
        if (isThreadComposerIgnoredComposingChar(text, i, scanEnd, activeComposition)) {
            continue
        }
        if (current.isWhitespace()) {
            break
        }
        if (current == '@' || current == '#') {
            triggerIndex = i
            triggerChar = current
            break
        }
    }
    if (triggerIndex < 0 || triggerIndex >= safeStart) {
        return RaftComposerSuggestionTrigger.None
    }
    val query =
        if (activeComposition == null) {
            text.substring(triggerIndex + 1, scanEnd)
        } else {
            buildString(scanEnd - triggerIndex - 1) {
                for (i in (triggerIndex + 1) until scanEnd) {
                    if (!isThreadComposerIgnoredComposingChar(text, i, scanEnd, activeComposition)) {
                        append(text[i])
                    }
                }
            }
        }
    return when (triggerChar) {
        '@' -> RaftComposerSuggestionTrigger.MemberTrigger(query, triggerIndex)
        '#' -> RaftComposerSuggestionTrigger.ChannelTrigger(query, triggerIndex)
        else -> RaftComposerSuggestionTrigger.None
    }
}

internal fun threadComposerSuggestionTrigger(
    text: String,
    cursor: Int = text.length,
    suggestionsEnabled: Boolean = true,
    selectionEnd: Int = cursor,
    composition: TextRange? = null
): RaftComposerSuggestionTrigger =
    if (suggestionsEnabled) {
        detectRaftComposerSuggestionTrigger(
            text = text,
            cursor = cursor,
            selectionEnd = selectionEnd,
            composition = composition
        )
    } else {
        RaftComposerSuggestionTrigger.None
    }

internal const val ThreadComposerPasteAttachmentsAction = "pasteAttachments"

/** Cmd+V (Ctrl+V off macOS) with no Shift / Alt: the paste shortcut. */
internal fun threadComposerIsPasteShortcut(
    keyDown: Boolean,
    key: Key,
    meta: Boolean,
    ctrl: Boolean,
    shift: Boolean,
    alt: Boolean,
): Boolean = keyDown && key == Key.V && (meta || ctrl) && !shift && !alt

/** What the composer's key handler does with a key press, for paste ([threadComposerPasteShortcutDecision]). */
internal enum class ThreadComposerPasteShortcutDecision(val wire: String, val consumesKey: Boolean) {
    /** Not the paste shortcut. */
    NotPasteShortcut("not_paste_shortcut", consumesKey = false),
    /** The paste shortcut with no attachments on the clipboard: the text field pastes text. */
    PasteText("paste_text", consumesKey = false),
    /** The paste shortcut with attachments, left to the platform's paste action (iOS `paste:`). */
    LeaveToSystemPaste("leave_to_system_paste", consumesKey = false),
    /** The paste shortcut with attachments: the key handler attaches them (desktop). */
    PasteAttachments("paste_attachments", consumesKey = true),
}

internal fun threadComposerPasteShortcutDecision(
    shortcut: Boolean,
    clipboardHasAttachments: () -> Boolean,
    keyHandlerPastesAttachments: Boolean,
): ThreadComposerPasteShortcutDecision =
    when {
        !shortcut -> ThreadComposerPasteShortcutDecision.NotPasteShortcut
        !clipboardHasAttachments() -> ThreadComposerPasteShortcutDecision.PasteText
        !keyHandlerPastesAttachments -> ThreadComposerPasteShortcutDecision.LeaveToSystemPaste
        else -> ThreadComposerPasteShortcutDecision.PasteAttachments
    }

/**
 * Paste of files / an image by shortcut (web MessageInput `handlePaste`): when the clipboard holds
 * them, the paste shortcut attaches them ([onPaste]) instead of pasting text. Plain text, and
 * Android ([raftPlatformClipboardHasAttachments] is false there), paste as before. On iOS the key
 * passes through to the system paste action, which the host hooks
 * ([raftPlatformComposerKeyHandlerPastesAttachments]).
 */
internal fun Modifier.threadComposerPasteAttachments(onPaste: () -> Unit): Modifier =
    onPreviewKeyEvent { event ->
        val shortcut =
            threadComposerIsPasteShortcut(
                keyDown = event.type == KeyEventType.KeyDown,
                key = event.key,
                meta = event.isMetaPressed,
                ctrl = event.isCtrlPressed,
                shift = event.isShiftPressed,
                alt = event.isAltPressed,
            )
        threadComposerHandlePasteShortcut(
            shortcut = shortcut,
            clipboardHasAttachments = ::raftPlatformClipboardHasAttachments,
            keyHandlerPastesAttachments = raftPlatformComposerKeyHandlerPastesAttachments(),
            onPaste = onPaste,
        )
    }

/**
 * The composer key handler's paste step: decides ([threadComposerPasteShortcutDecision]), logs a
 * paste shortcut's decision, claims the press when it attaches, and returns whether the key is
 * consumed.
 */
internal fun threadComposerHandlePasteShortcut(
    shortcut: Boolean,
    clipboardHasAttachments: () -> Boolean,
    keyHandlerPastesAttachments: Boolean,
    onPaste: () -> Unit,
): Boolean {
    val decision = threadComposerPasteShortcutDecision(shortcut, clipboardHasAttachments, keyHandlerPastesAttachments)
    if (decision == ThreadComposerPasteShortcutDecision.NotPasteShortcut) return false
    ThreadComposerImagePasteLog.record("composer_paste_key route=key_handler decision=${decision.wire}")
    if (decision == ThreadComposerPasteShortcutDecision.PasteAttachments &&
        ThreadComposerImagePasteRequests.claim(ThreadComposerImagePasteRoute.KeyHandler)
    ) {
        onPaste()
    }
    return decision.consumesKey
}
