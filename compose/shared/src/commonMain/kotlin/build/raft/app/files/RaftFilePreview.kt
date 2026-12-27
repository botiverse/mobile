package build.raft.app

import build.raft.app.thread.showsVideoOriginalBadge
import build.raft.app.thread.VideoOriginalBadge
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.data.failureTraceIdOrNull
import build.raft.app.files.RaftFilePreviewDiffPanel
import build.raft.app.files.computeUnifiedDiffStats
import build.raft.app.files.isDiffPatchAttachment
import build.raft.app.markdown.RaftCleanCopyClipboardScope
import build.raft.app.nav.ProvideRaftPushedPaneDepth
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.settings.isCommittable
import build.raft.app.settings.localizedMessage
import build.raft.app.shell.authenticatedRouteOwnerOrNull
import build.raft.app.shell.openRaftPage
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.compat.ui.raftImeAwareSheetHeight
import build.raft.app.shell.raftKeyboardInsetExcludesBottomSafeArea
import build.raft.app.shell.raftShellStoreScope
import build.raft.app.shell.raftShellStoreScopeOrNull
import build.raft.app.shell.withRaftShellStoreScope
import build.raft.app.thread.LocalThreadInlineImageFallbackHost
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentCommentComposerImage
import build.raft.app.thread.ThreadAttachmentCommentsDialogState
import build.raft.app.data.ThreadAttachmentCommentDraft
import build.raft.app.data.ThreadAttachmentCommentDraftInput
import build.raft.app.data.ThreadAttachmentCommentDraftSendResult
import build.raft.app.data.parseSharedAttachmentUploadResult
import build.raft.app.data.AttachmentUploadResult
import build.raft.app.network.MultipartFile
import kotlinx.coroutines.async
import build.raft.app.thread.ThreadInlineAttachmentUrlBatcher
import build.raft.app.thread.ThreadInlineImageFallbackHost
import build.raft.app.thread.ThreadInlineImageFallbackState
import build.raft.app.thread.clearAttachmentCommentsError
import build.raft.app.thread.genericAttachmentMetaLine
import build.raft.app.thread.icon
import build.raft.app.thread.isHtmlAttachment
import build.raft.app.thread.isMarkdownAttachment
import build.raft.app.thread.isTextLikeAttachment
import build.raft.app.thread.messageRes
import build.raft.app.thread.raftFilePreviewShowsShareAction
import build.raft.app.thread.toComposerImagePlatformFile
import build.raft.app.thread.withAttachmentCommentDraftProjection
import build.raft.app.thread.withAttachmentCommentEditorValue
import build.raft.app.thread.withAttachmentCommentsError
import build.raft.app.toComposerImagePlatformFile
import org.jetbrains.compose.resources.StringResource
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.RaftSegment
import build.raft.designsystem.components.RaftSegmentedControl
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftPointerHover
import build.raft.designsystem.components.raftStateOverlay
import build.raft.designsystem.components.raftTouchTarget
import build.raft.designsystem.components.rememberRaftStateOverlay
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftCardVariant
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftCheckboxIndicator
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftTab
import build.raft.designsystem.components.RaftTabStrip
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.designsystem.gesture.raftKeepsBackSwipe
import build.raft.designsystem.gesture.raftBackSwipePaging
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import build.raft.webcontainer.WebContainerSafeAreaPolicy
import kotlinx.coroutines.CoroutineScope
import build.raft.app.base.BridgeAttachmentDownloadProgress
import build.raft.app.base.Utils
import build.raft.app.base.raftAttachmentHostDownloadId
import build.raft.app.base.reduceAttachmentDownloadProgress
import build.raft.app.components.RaftUiControlledMenu
import build.raft.app.components.RaftUiMenuItem
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.AttachmentPreview
import build.raft.app.data.AttachmentPreviewContent
import build.raft.app.data.AuthenticatedRouteAuthorityGateway
import build.raft.app.data.AuthenticatedRouteOperationRunner
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.normalizedOrNull
import build.raft.app.data.parseSharedAttachmentPreview
import build.raft.app.data.parseSharedThreadPickedPlatformFiles
import build.raft.app.data.DataResult
import build.raft.app.data.NetworkRaftThreadApi
import build.raft.app.data.PlatformFile
import build.raft.app.data.RealMemberRepository
import build.raft.app.data.PermissionBlocker
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.format.RaftFormat
import build.raft.app.iconName
import build.raft.app.localized
import build.raft.app.localizedMessage
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RaftEventBuses
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftAuthSessionStore
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.RaftThreadApiClient
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.ThreadAttachmentCommentItem
import build.raft.app.data.ThreadAttachmentCommentAnchor
import build.raft.app.data.ThreadApiResult
import kotlin.time.Clock
import build.raft.app.downloads.RaftBridgeSaveAttachmentTask
import build.raft.app.downloads.RaftDownloadCenterProcess
import build.raft.app.downloads.RaftDownloadDescriptor
import build.raft.app.transfer.RaftTransferProgress
import build.raft.app.downloads.RaftDownloadOutcome
import build.raft.app.downloads.RaftDownloadStatus
import build.raft.app.downloads.raftDownloadCenterEntryId
import build.raft.app.data.toThreadAttachmentCommentsFailureProjection
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.members.iconName
import build.raft.app.members.localized
import build.raft.app.messageRes
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.RaftWorkspaceFilePreview
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.network.binaryDownloadUrlDiagnostics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import build.raft.app.compat.ui.raftLoadImageBitmap
import build.raft.app.compat.ui.rememberAsyncImageBitmap
import build.raft.app.compat.ui.rememberRaftDisplayImageDecodeEdgePx
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import build.raft.app.compat.pager.LocalActivity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import build.raft.app.compat.pager.Page
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.ui.PlayState
import build.raft.app.compat.ui.VideoPlayControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import coil3.compose.LocalPlatformContext
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.app.components.RaftSlotIcon

internal const val RAFT_FILE_PREVIEW_PAGE = "compose_file_preview"
internal const val RAFT_COMPOSER_IMAGE_EDIT_EVENT = "slock.composerImageEdit"
/** Stable fail-closed code shared by every host's editor-output compressor. */
internal const val RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_ERROR_CODE =
    "attachment_image_compression_failed"

/** Source marker required on a successful native editor-output compression response. */
internal const val RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_SOURCE = "composer_image_compressor"

/** Source marker for an editor result that was delivered without a JPEG compression pass. */
internal const val RAFT_FILE_PREVIEW_IMAGE_EDITOR_SOURCE = "composer_image_editor"

/**
 * Resolve the source marker carried by a successful composer-image event from the explicit
 * finalization state.  Do not infer this from a MIME string: an original JPEG and a compressor
 * JPEG have the same MIME but different session semantics.
 */
internal fun raftFilePreviewComposerImageEventSource(compressed: Boolean): String =
    if (compressed) {
        RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_SOURCE
    } else {
        RAFT_FILE_PREVIEW_IMAGE_EDITOR_SOURCE
    }

/**
 * Validate the two fields which identify how an editor result was finalized.  The check is kept
 * in common code so producers and consumers share one closed vocabulary.  A compressor result
 * must be the literal JPEG representation; an uncompressed editor result must still be an image.
 */
internal fun raftFilePreviewComposerImageEventMetadataIsValid(
    source: String,
    compressed: Boolean,
    mimeType: String
): Boolean {
    val cleanSource = source.trim()
    val normalizedMimeType =
        mimeType
            .trim()
            .substringBefore(';')
            .lowercase()
    return when (cleanSource) {
        RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_SOURCE ->
            // Compression response admission uses the same literal wire value.  Do not let a
            // MIME parameter or case-normalized provider value masquerade as a proven JPEG.
            compressed && mimeType.trim() == "image/jpeg"
        RAFT_FILE_PREVIEW_IMAGE_EDITOR_SOURCE ->
            !compressed && normalizedMimeType.startsWith("image/")
        else -> false
    }
}

/**
 * The wire fields shared by every composer-image event consumer.
 *
 * Event data crosses a native/event-bus boundary, so `optString`/`optBoolean` defaults are not
 * safe here: a missing value must not be indistinguishable from a producer explicitly sending a
 * default.  Keep the type and presence checks in one parser so Thread and Settings cannot drift.
 */
internal data class RaftFilePreviewComposerImageEventPayload(
    val previewSessionId: String,
    val threadKey: String,
    val actionId: String,
    val action: String,
    val fileRef: String,
    val previewUri: String,
    val fileName: String,
    val mimeType: String,
    val source: String,
    val compressed: Boolean,
    val sizeBytes: Long?,
    val groupId: String?,
    val groupIndex: Int?,
    val groupTotal: Int?,
    /** task #286: explicit target slot when action=="replace"; blank for "complete" events. */
    val replaceAttachmentId: String
)

private fun JSONObject.requiredComposerImageEventString(key: String): String? {
    if (!has(key)) return null
    return (opt(key) as? String)?.trim()?.takeIf { it.isNotBlank() }
}

private fun JSONObject.requiredComposerImageEventBoolean(key: String): Boolean? {
    if (!has(key)) return null
    // Do not use optBoolean: the Kuikly JSON implementation intentionally coerces strings such
    // as "true", while this event contract requires a real JSON Boolean.
    return opt(key) as? Boolean
}

private fun JSONObject.optionalComposerImageEventLong(key: String): Long? {
    if (!has(key)) return null
    val value = opt(key) as? Number ?: return null
    val longValue = value.toLong()
    // Producers only emit a positive integral size. Reject fractional/negative values instead of
    // silently truncating a malformed native envelope.
    if (value.toDouble() != longValue.toDouble() || longValue <= 0L) return null
    return longValue
}

private fun JSONObject.optionalComposerImageEventInt(key: String): Int? {
    if (!has(key)) return null
    val value = opt(key) as? Number ?: return null
    val intValue = value.toInt()
    if (value.toDouble() != intValue.toDouble()) return null
    return intValue
}

/**
 * Parse and validate a composer-image event without applying a consumer-specific ownership
 * policy.  Settings and Thread both call this function before claiming/adopting the file.
 */
internal fun parseRaftFilePreviewComposerImageEvent(
    data: JSONObject,
    requireGroup: Boolean = false
): RaftFilePreviewComposerImageEventPayload? {
    val previewSessionId = data.requiredComposerImageEventString("previewSessionId") ?: return null
    val threadKey = data.requiredComposerImageEventString("threadKey") ?: return null
    val actionId = data.requiredComposerImageEventString("actionId") ?: return null
    val action = data.requiredComposerImageEventString("action") ?: return null
    if (action != "complete" && action != "replace") return null
    val replaceAttachmentId =
        data.requiredComposerImageEventString("replaceAttachmentId").orEmpty()
    if (action == "replace" && replaceAttachmentId.isBlank()) return null
    val fileRef = data.requiredComposerImageEventString("fileRef") ?: return null
    val previewUri = data.requiredComposerImageEventString("previewUri") ?: return null
    val fileName = data.requiredComposerImageEventString("fileName") ?: return null
    val mimeType = data.requiredComposerImageEventString("mimeType") ?: return null
    val source = data.requiredComposerImageEventString("source") ?: return null
    val compressed = data.requiredComposerImageEventBoolean("compressed") ?: return null
    if (!raftFilePreviewComposerImageEventMetadataIsValid(source, compressed, mimeType)) return null

    val sizeBytes =
        if (data.has("sizeBytes")) {
            data.optionalComposerImageEventLong("sizeBytes") ?: return null
        } else {
            null
        }
    val groupId =
        if (data.has("groupId")) {
            data.requiredComposerImageEventString("groupId") ?: return null
        } else {
            null
        }
    val groupIndex =
        if (data.has("groupIndex")) {
            data.optionalComposerImageEventInt("groupIndex") ?: return null
        } else {
            null
        }
    val groupTotal =
        if (data.has("groupTotal")) {
            data.optionalComposerImageEventInt("groupTotal") ?: return null
        } else {
            null
        }
    val hasAnyGroupField = groupId != null || groupIndex != null || groupTotal != null
    if (requireGroup && (groupId == null || groupIndex == null || groupTotal == null)) return null
    if (hasAnyGroupField && (groupId == null || groupIndex == null || groupTotal == null)) return null
    if (groupId != null) {
        val index = groupIndex ?: return null
        val total = groupTotal ?: return null
        if (index < 0 || total <= 0 || index >= total) return null
    }

    return RaftFilePreviewComposerImageEventPayload(
        previewSessionId = previewSessionId,
        threadKey = threadKey,
        actionId = actionId,
        action = action,
        fileRef = fileRef,
        previewUri = previewUri,
        fileName = fileName,
        mimeType = mimeType,
        source = source,
        compressed = compressed,
        sizeBytes = sizeBytes,
        groupId = groupId,
        groupIndex = groupIndex,
        groupTotal = groupTotal,
        replaceAttachmentId = replaceAttachmentId
    )
}

/**
 * A page-local token for an editor/gallery compression operation.
 *
 * The native bridge is asynchronous and a capture callback can outlive the page that requested
 * it.  The generation makes a late callback from an older request unmatchable even when a new
 * request is started with the same action id.  [retire] is permanent for the page instance.
 */
internal data class RaftFilePreviewComposerImageOperationToken(
    val generation: Long,
    val requestId: String
)

internal class RaftFilePreviewComposerImageOperationGate(
    private val requestIdFactory: (Long) -> String = { generation ->
        "file-preview-image-compress-$generation"
    }
) {
    private val lock = SynchronizedObject()
    private var nextGeneration = 0L
    private var active: RaftFilePreviewComposerImageOperationToken? = null
    private var retired = false

    fun begin(requestId: String = ""): RaftFilePreviewComposerImageOperationToken? =
        synchronized(lock) {
            if (retired || active != null) return@synchronized null
            nextGeneration += 1L
            val generation = nextGeneration
            val cleanRequestId = requestId.trim().ifBlank { requestIdFactory(generation) }
            RaftFilePreviewComposerImageOperationToken(generation, cleanRequestId).also {
                active = it
            }
        }

    fun isCurrent(token: RaftFilePreviewComposerImageOperationToken): Boolean =
        synchronized(lock) { !retired && active == token }

    /** Atomically consumes the operation. A duplicate/late completion returns false. */
    fun complete(token: RaftFilePreviewComposerImageOperationToken): Boolean =
        synchronized(lock) {
            if (retired || active != token) return@synchronized false
            active = null
            true
        }

    /** Cancels one operation without retiring the page (the user may retry). */
    fun cancel(token: RaftFilePreviewComposerImageOperationToken): Boolean =
        synchronized(lock) {
            if (retired || active != token) return@synchronized false
            active = null
            true
        }

    /** Invalidates every outstanding callback for this page instance. */
    fun retire() = synchronized(lock) {
        retired = true
        active = null
    }

    fun activeToken(): RaftFilePreviewComposerImageOperationToken? = synchronized(lock) { active }
}

internal sealed interface RaftFilePreviewCompressedImageResult {
    data class Success(val file: PlatformFile) : RaftFilePreviewCompressedImageResult

    data class Failure(
        val errorCode: String = RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_ERROR_CODE,
        val message: String = "Unable to compress image attachment"
    ) : RaftFilePreviewCompressedImageResult
}

/**
 * Parse the strict shared/native compression response.  A response is accepted only when the
 * native side returned exactly one JPEG produced by the composer compressor.  In particular,
 * an arbitrary picker file or a missing body is never treated as a successful compression.
 */
internal fun parseRaftFilePreviewCompressedImageResult(
    response: JSONObject?
): RaftFilePreviewCompressedImageResult {
    val code = response?.optInt("code", -1) ?: -1
    if (code != 200) {
        return RaftFilePreviewCompressedImageResult.Failure(
            // Keep the product-facing failure taxonomy stable even when a host
            // returns an unknown/malformed provider-specific code.
            errorCode = RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_ERROR_CODE,
            message =
                response
                    ?.optString("errorBodyText")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?: "Unable to compress image attachment"
        )
    }
    val filesJson =
        response?.optJSONArray("files")
            ?: response?.optString("bodyText")
                .orEmpty()
                .takeIf { it.isNotBlank() }
                ?.let { bodyText ->
                    runCatching { JSONObject(bodyText).optJSONArray("files") }.getOrNull()
                }
    if (filesJson == null || filesJson.length() != 1) {
        return RaftFilePreviewCompressedImageResult.Failure()
    }
    val rawFile = filesJson.optJSONObject(0) ?: return RaftFilePreviewCompressedImageResult.Failure()
    // parseSharedThreadPickedPlatformFiles supplies compatibility defaults (for example an
    // attachment-N file name).  Compression is stricter: every required field must be present in
    // the native envelope itself, so a malformed response can never be promoted accidentally.
    val rawFileRef = rawFile.optString("fileRef").trim()
    val rawFileName = rawFile.optString("fileName").trim()
    // MIME is an exact wire contract here.  Do not normalize case or strip
    // parameters: a host response with anything other than literal
    // `image/jpeg` is not proof that a JPEG was produced.
    val rawMimeType = rawFile.optString("mimeType").trim()
    val rawSource = rawFile.optString("source").trim()
    if (
        rawFileRef.isBlank() ||
            rawFileName.isBlank() ||
            rawMimeType != "image/jpeg" ||
            rawSource != RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_SOURCE
    ) {
        return RaftFilePreviewCompressedImageResult.Failure()
    }
    val files = parseSharedThreadPickedPlatformFiles(response)
    if (files.size != 1) {
        return RaftFilePreviewCompressedImageResult.Failure()
    }
    val file = files.single()
    val mimeType = file.mimeType.orEmpty().trim()
    if (
        file.fileRef?.trim() != rawFileRef ||
            file.fileName.trim() != rawFileName ||
            mimeType != "image/jpeg" ||
            file.source.trim() != rawSource
    ) {
        return RaftFilePreviewCompressedImageResult.Failure()
    }
    return RaftFilePreviewCompressedImageResult.Success(
        file.copy(mimeType = "image/jpeg", source = RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_SOURCE)
    )
}

/** Any file refs in a malformed/failed response are still retired; they are never adopted. */
internal fun raftFilePreviewCompressionResponseFileRefs(response: JSONObject?): Set<String> =
    parseSharedThreadPickedPlatformFiles(response)
        .mapNotNull { it.fileRef?.trim()?.takeIf { ref -> ref.isNotBlank() } }
        .toSet()

// task #113: whole-group edit-session result reconciliation (pure). A consumer
// (e.g. Settings feedback draft) accumulates per-image edit events for a group and
// only releases the whole group when N/N is present and consistent.
//
// The frozen authority lives on the request/session state: expectedGroupId + expectedCount.
// Freshness/generation is proven by the UNIQUE groupId plus the consumer's own
// account/page-generation gate (we intentionally do NOT fake a per-event token field;
// cross-process events carry no authoritative generation, so a token comparison here
// would either reject every legal event or accept spoofed old ones).
//
// `fold` only accepts ACTUAL event fields and must be zero-mutation on any group /
// total / range mismatch. A DUPLICATE index that replays the SAME itemKey is an
// idempotent no-op (exactly-once redelivery must not poison a complete group); a
// duplicate index with a CONFLICTING itemKey is rejected (poison).
internal data class RaftImageEditGroupState(
    val expectedGroupId: String,
    val expectedCount: Int,
    val total: Int? = null,
    val itemsByIndex: Map<Int, String> = emptyMap(),
    val rejects: List<String> = emptyList()
) {
    val isComplete: Boolean
        get() =
            total != null &&
                total == expectedCount &&
                itemsByIndex.size == expectedCount &&
                (0 until expectedCount).none { !itemsByIndex.containsKey(it) }
    /** A group is only committable when it is complete AND no event was ever rejected. */
    val isCommittable: Boolean
        get() = isComplete && rejects.isEmpty()
}

internal object RaftImageEditGroupReconcile {
    const val REJECT_WRONG_GROUP = "wrong_group"
    const val REJECT_TOTAL_MISMATCH = "total_mismatch"
    const val REJECT_OUT_OF_RANGE = "out_of_range"
    const val REJECT_DUPLICATE_CONFLICT = "duplicate_conflict"

    /**
     * Production-used group-total resolution: for a non-blank groupId the total is the
     * gallery size, floored to 1 so a single image with no gallery still emits total=1
     * (single-image N=1 contract, never 0). Blank groupId keeps legacy on-zero semantics.
     */
    fun resolveGroupTotal(groupId: String, gallerySize: Int): Int =
        if (groupId.isBlank()) gallerySize
        else gallerySize.coerceAtLeast(1)
    /**
     * Fold one incoming edit event (actual fields) into a group state. The state
     * already holds the frozen expected group id / count; any group/total/range
     * mismatch returns the state unchanged (zero mutation) plus the rejection reason.
     * A same-index idempotent replay (identical itemKey) is a no-op; only a conflicting
     * itemKey at an occupied index is rejected.
     */
    fun fold(
        state: RaftImageEditGroupState,
        actualGroupId: String,
        index: Int,
        total: Int,
        itemKey: String
    ): RaftImageEditGroupState {
        if (actualGroupId != state.expectedGroupId) {
            return state.withReject(REJECT_WRONG_GROUP)
        }
        if (total != state.expectedCount || total <= 0) {
            return state.withReject(REJECT_TOTAL_MISMATCH)
        }
        if (index < 0 || index >= total) {
            return state.withReject(REJECT_OUT_OF_RANGE)
        }
        val existing = state.itemsByIndex[index]
        if (existing != null) {
            if (existing == itemKey) return state // idempotent replay no-op
            return state.withReject(REJECT_DUPLICATE_CONFLICT)
        }
        return state.copy(
            total = total,
            itemsByIndex = state.itemsByIndex + (index to itemKey)
        )
    }

    private fun RaftImageEditGroupState.withReject(reason: String): RaftImageEditGroupState =
        if (reason in rejects) this
        else copy(rejects = rejects + reason)
}
private const val RaftFilePreviewSaveToPhotosActionId = "save-to-photos"

/** task #188: toggles the HTML attachment's desktop viewport. */
internal const val RaftFilePreviewDesktopModeActionId = "html-desktop-mode"
internal const val RaftFilePreviewCopyTextActionId = "copy-text"

/** Markdown / plain-text previews expose their source text for "copy all". */
internal fun RaftFilePreviewPayload.selectableSourceText(): String? =
    content.takeIf { (kind == "markdown" || kind == "text") && it.isNotBlank() }
private const val RaftFilePreviewSaveToFilesActionId = "save-to-files"
private const val RaftFilePreviewOpenWithActionId = "open-with"
private const val RaftFilePreviewDeleteDownloadActionId = "delete-download"
private const val RaftFilePreviewCommentsActionId = "comments"
private const val RaftFilePreviewDownloadActionId = "download"
private const val RaftFilePreviewShareActionId = "share"

internal enum class RaftFilePreviewExportIsolationEvent {
    Started,
    Succeeded,
    Cancelled,
    Failed
}

internal data class RaftFilePreviewExportIsolationState(
    val downloadStatus: String,
    val downloadProgress: BridgeAttachmentDownloadProgress?,
    val activeDownloadId: String?,
    val exportInProgress: Boolean
)

internal fun reduceRaftFilePreviewExportIsolationState(
    state: RaftFilePreviewExportIsolationState,
    event: RaftFilePreviewExportIsolationEvent
): RaftFilePreviewExportIsolationState =
    state.copy(exportInProgress = event == RaftFilePreviewExportIsolationEvent.Started)
internal const val RaftFilePreviewSourceThreadAttachment = "thread_attachment"
internal const val RaftFilePreviewSourceAgentWorkspace = "agent_workspace"
internal const val RaftFilePreviewRouteThreadAttachment = "thread_attachment"
internal const val RaftFilePreviewRouteAgentWorkspace = "agent_workspace"
internal const val RaftFilePreviewRouteEphemeral = "ephemeral"
private const val RaftFilePreviewLaunchContractVersion = 1
private const val RaftFilePreviewMarkdownMaxChars = 80_000
private const val RaftFilePreviewTextMaxChars = 96_000
private const val RaftFilePreviewImageGalleryMaxInFlightRequests = 2
private const val RaftScopedNavigationLogTag = "slock_scoped_navigation"

private val RaftFilePreviewJson = Json { ignoreUnknownKeys = true }

internal enum class RaftFilePreviewPhotosActionState { Hidden, Save, Saving, Retry, Busy }

internal data class RaftFilePreviewProgressEvent(
    val operation: AttachmentOperationToken,
    val progress: BridgeAttachmentDownloadProgress
)

internal class RaftFilePreviewProgressMailbox {
    private val events = Channel<RaftFilePreviewProgressEvent>(Channel.UNLIMITED)

    fun offer(operation: AttachmentOperationToken, progress: BridgeAttachmentDownloadProgress): Boolean =
        events.trySend(RaftFilePreviewProgressEvent(operation, progress)).isSuccess

    suspend fun nextOrNull(): RaftFilePreviewProgressEvent? = events.receiveCatching().getOrNull()

    fun close() {
        events.close()
    }
}

internal data class RaftFilePreviewExternalOperationIdentity(
    val source: String,
    val attachmentId: String,
    val path: String,
    val owner: AttachmentOwnerLease
)

internal fun raftFilePreviewShouldRetireExternalOperation(
    active: RaftFilePreviewExternalOperationIdentity?,
    visible: RaftFilePreviewExternalOperationIdentity?
): Boolean = active != null && active != visible

private data class ActiveOpenCancelTarget(
    val operation: AttachmentOperationToken,
    val downloadId: String,
    val attemptToken: String? = null,
    val recordVersion: Long? = null,
    val hostOpenStarted: Boolean = false,
    val stopRequested: Boolean = false
)

internal fun raftFilePreviewPdfIsPreparing(
    payload: RaftFilePreviewPayload,
    pdfState: RaftFilePreviewPdfState
): Boolean =
    (
        payload.kind == RaftFilePreviewPdfKind ||
            (payload.kind == "loading" && payload.requestedKind == RaftFilePreviewPdfKind)
        ) &&
        (pdfState is RaftFilePreviewPdfState.Idle || pdfState is RaftFilePreviewPdfState.Downloading)

internal fun raftFilePreviewPhotosActionState(
    supported: Boolean,
    eligible: Boolean,
    operation: String?,
    status: String
): RaftFilePreviewPhotosActionState =
    when {
        !supported || !eligible -> RaftFilePreviewPhotosActionState.Hidden
        status in setOf("downloading", "paused") && operation == "save_photos" ->
            RaftFilePreviewPhotosActionState.Saving
        status in setOf("downloading", "paused") -> RaftFilePreviewPhotosActionState.Busy
        status == "failed" && operation == "save_photos" -> RaftFilePreviewPhotosActionState.Retry
        else -> RaftFilePreviewPhotosActionState.Save
    }

internal data class RaftFilePreviewVideoSeekRequest(
    val id: Int,
    val timeMs: Int
)

@Serializable
internal data class WireRaftFilePreviewLaunchPayload(
    val version: Int = RaftFilePreviewLaunchContractVersion,
    val sessionId: String = "",
    val routeKind: String = "",
    val attachmentId: String = "",
    val previewKind: String = "",
    val attachmentCommentsEnabled: Boolean = false,
    val commentsInitiallyOpen: Boolean = false,
    val galleryAttachmentIds: List<String> = emptyList(),
    val galleryIndex: Int = 0,
    val agentId: String = "",
    val workspacePath: String = "",
    /**
     * Where the comment box's images upload ([RaftFilePreviewPayload.commentImageChannelId]). A thread
     * attachment page is always rebuilt from this route, so without it the box never offered Add image.
     */
    val commentImageChannelId: String = ""
)

internal fun newRaftFilePreviewSessionId(
    randomLong: () -> Long = { Random.nextLong() }
): String =
    "file-preview-${randomLong().toULong().toString(36)}-${randomLong().toULong().toString(36)}"

internal class RaftFilePreviewStore(
    private val maxEntries: Int = 32,
    private val idFactory: () -> String = { newRaftFilePreviewSessionId() }
) {
    private val entries = LinkedHashMap<String, RaftFilePreviewPayload>()

    fun put(payload: RaftFilePreviewPayload): String {
        var id = idFactory()
        while (id in entries) id = idFactory()
        entries[id] = payload
        while (entries.size > maxEntries) {
            val firstKey = entries.keys.firstOrNull() ?: break
            entries.remove(firstKey)
        }
        return id
    }

    fun get(id: String): RaftFilePreviewPayload? =
        entries[id]

    fun retire(id: String): Boolean = entries.remove(id) != null
}

internal data class RaftFilePreviewEphemeralSessionRegistration(
    val sessionId: String,
    val threadKey: String,
    val actionIds: Set<String>,
    val ownedTemporaryFileRefs: Set<String>
)

internal data class RaftFilePreviewEphemeralSessionRetirement(
    val cleanupFileRefs: Set<String> = emptySet(),
    val pendingFileRefs: Set<String> = emptySet(),
    val retiredSession: Boolean = false
)

internal sealed interface RaftFilePreviewEphemeralActionClaim {
    data object Rejected : RaftFilePreviewEphemeralActionClaim

    data class Accepted(val sessionComplete: Boolean) : RaftFilePreviewEphemeralActionClaim
}

/**
 * Process-local admission for composer/editor result events.
 *
 * The launch route is deliberately not an authority for a callback. A result must first move
 * through this registry, which is lost on process death and atomically consumes each action once.
 * A pending delivery survives ordinary page disposal long enough for the destination consumer to
 * claim it, but it cannot be reconstructed from a restored route or an old cross-process replay.
 */
internal class RaftFilePreviewEphemeralActionRegistry(
    private val maxSessions: Int = 64
) {
    private data class ActiveSession(
        val registration: RaftFilePreviewEphemeralSessionRegistration,
        val ownedTemporaryFileRefs: MutableSet<String>
    )

    private data class PendingSession(
        val threadKey: String,
        val expectedFileRefByActionId: Map<String, String>,
        val remainingActionIds: MutableSet<String>,
        val claimedActionIds: MutableSet<String>,
        val transferredActionIds: MutableSet<String>,
        val ownedTemporaryFileRefs: Set<String>
    )

    private val lock = SynchronizedObject()
    private val active = LinkedHashMap<String, ActiveSession>()
    private val pending = LinkedHashMap<String, PendingSession>()
    private val sessionOrder = linkedSetOf<String>()

    fun register(
        sessionId: String,
        threadKey: String,
        actionIds: Set<String>,
        ownedTemporaryFileRefs: Set<String>
    ): RaftFilePreviewEphemeralSessionRetirement {
        val normalizedSessionId = sessionId.trim()
        val normalizedThreadKey = threadKey.trim()
        val normalizedActions = actionIds.map(String::trim).filter(String::isNotBlank).toSet()
        val normalizedRefs = ownedTemporaryFileRefs.map(String::trim).filter(String::isNotBlank).toSet()
        require(normalizedSessionId.isNotBlank()) { "sessionId must not be blank" }
        require(normalizedThreadKey.isNotBlank()) { "threadKey must not be blank" }
        require(normalizedActions.isNotEmpty()) { "actionIds must not be empty" }
        require(normalizedActions.size == actionIds.size) { "actionIds must be unique" }
        val registration =
            RaftFilePreviewEphemeralSessionRegistration(
                sessionId = normalizedSessionId,
                threadKey = normalizedThreadKey,
                actionIds = normalizedActions,
                ownedTemporaryFileRefs = normalizedRefs
        )
        return synchronized(lock) {
            var cleanupRefs =
                active.remove(normalizedSessionId)?.ownedTemporaryFileRefs.orEmpty() +
                    pending.remove(normalizedSessionId)?.cleanupFileRefs().orEmpty()
            sessionOrder.remove(normalizedSessionId)
            active[normalizedSessionId] =
                ActiveSession(
                    registration = registration,
                    ownedTemporaryFileRefs = normalizedRefs.toMutableSet()
                )
            sessionOrder.add(normalizedSessionId)
            while (sessionOrder.size > maxSessions.coerceAtLeast(1)) {
                val evictedId = sessionOrder.firstOrNull() ?: break
                sessionOrder.remove(evictedId)
                cleanupRefs += active.remove(evictedId)?.ownedTemporaryFileRefs.orEmpty()
                cleanupRefs += pending.remove(evictedId)?.cleanupFileRefs().orEmpty()
            }
            RaftFilePreviewEphemeralSessionRetirement(cleanupFileRefs = cleanupRefs)
        }
    }

    fun trackOwnedTemporaryFileRef(
        sessionId: String,
        threadKey: String,
        fileRef: String
    ): Boolean {
        val normalizedSessionId = sessionId.trim()
        val normalizedThreadKey = threadKey.trim()
        val normalizedFileRef = fileRef.trim()
        if (normalizedSessionId.isBlank() || normalizedThreadKey.isBlank() || normalizedFileRef.isBlank()) {
            return false
        }
        return synchronized(lock) {
            val session = active[normalizedSessionId] ?: return@synchronized false
            if (session.registration.threadKey != normalizedThreadKey) return@synchronized false
            session.ownedTemporaryFileRefs += normalizedFileRef
            true
        }
    }

    fun prepareDeliveryBatch(
        sessionId: String,
        threadKey: String,
        fileRefByActionId: Map<String, String>
    ): RaftFilePreviewEphemeralSessionRetirement? {
        val normalizedSessionId = sessionId.trim()
        val normalizedThreadKey = threadKey.trim()
        val normalizedDeliveries =
            fileRefByActionId
                .mapKeys { it.key.trim() }
                .mapValues { it.value.trim() }
                .filter { (actionId, fileRef) -> actionId.isNotBlank() && fileRef.isNotBlank() }
        if (normalizedDeliveries.size != fileRefByActionId.size) return null
        return synchronized(lock) {
            val activeSession = active[normalizedSessionId] ?: return@synchronized null
            if (
                activeSession.registration.threadKey != normalizedThreadKey ||
                normalizedDeliveries.keys != activeSession.registration.actionIds
            ) {
                return@synchronized null
            }
            val existing = pending[normalizedSessionId]
            if (existing != null) return@synchronized null
            active.remove(normalizedSessionId)
            val deliveredFileRefs = normalizedDeliveries.values.toSet()
            val pendingOwnedFileRefs = activeSession.ownedTemporaryFileRefs intersect deliveredFileRefs
            pending[normalizedSessionId] =
                PendingSession(
                    threadKey = normalizedThreadKey,
                    expectedFileRefByActionId = normalizedDeliveries,
                    remainingActionIds = normalizedDeliveries.keys.toMutableSet(),
                    claimedActionIds = mutableSetOf(),
                    transferredActionIds = mutableSetOf(),
                    ownedTemporaryFileRefs = pendingOwnedFileRefs
                )
            RaftFilePreviewEphemeralSessionRetirement(
                cleanupFileRefs = activeSession.ownedTemporaryFileRefs - deliveredFileRefs,
                pendingFileRefs = pendingOwnedFileRefs
            )
        }
    }

    fun claim(
        sessionId: String,
        threadKey: String,
        actionId: String,
        fileRef: String
    ): RaftFilePreviewEphemeralActionClaim {
        val normalizedSessionId = sessionId.trim()
        val normalizedThreadKey = threadKey.trim()
        val normalizedActionId = actionId.trim()
        val normalizedFileRef = fileRef.trim()
        return synchronized(lock) {
            val session = pending[normalizedSessionId] ?: return@synchronized RaftFilePreviewEphemeralActionClaim.Rejected
            if (
                session.threadKey != normalizedThreadKey ||
                normalizedFileRef.isBlank() ||
                session.expectedFileRefByActionId[normalizedActionId] != normalizedFileRef ||
                normalizedActionId !in session.remainingActionIds
            ) {
                return@synchronized RaftFilePreviewEphemeralActionClaim.Rejected
            }
            session.remainingActionIds.remove(normalizedActionId)
            session.claimedActionIds.add(normalizedActionId)
            val complete = session.remainingActionIds.isEmpty()
            RaftFilePreviewEphemeralActionClaim.Accepted(sessionComplete = complete)
        }
    }

    fun markTransferred(
        sessionId: String,
        threadKey: String,
        actionId: String,
        fileRef: String
    ): Boolean {
        val normalizedSessionId = sessionId.trim()
        val normalizedThreadKey = threadKey.trim()
        val normalizedActionId = actionId.trim()
        val normalizedFileRef = fileRef.trim()
        return synchronized(lock) {
            val session = pending[normalizedSessionId] ?: return@synchronized false
            if (
                session.threadKey != normalizedThreadKey ||
                session.expectedFileRefByActionId[normalizedActionId] != normalizedFileRef ||
                normalizedActionId !in session.claimedActionIds
            ) {
                return@synchronized false
            }
            session.transferredActionIds.add(normalizedActionId)
            true
        }
    }

    fun markAllClaimedTransferred(sessionId: String): Boolean {
        val normalizedSessionId = sessionId.trim()
        return synchronized(lock) {
            val session = pending[normalizedSessionId] ?: return@synchronized false
            if (
                session.remainingActionIds.isNotEmpty() ||
                session.claimedActionIds != session.expectedFileRefByActionId.keys
            ) {
                return@synchronized false
            }
            session.transferredActionIds.addAll(session.claimedActionIds)
            true
        }
    }

    fun completePending(sessionId: String): Boolean {
        val normalizedSessionId = sessionId.trim()
        return synchronized(lock) {
            val session = pending[normalizedSessionId] ?: return@synchronized false
            if (
                session.remainingActionIds.isNotEmpty() ||
                session.transferredActionIds != session.expectedFileRefByActionId.keys
            ) {
                return@synchronized false
            }
            pending.remove(normalizedSessionId)
            sessionOrder.remove(normalizedSessionId)
            true
        }
    }

    fun retireActive(sessionId: String): RaftFilePreviewEphemeralSessionRetirement {
        val normalizedSessionId = sessionId.trim()
        return synchronized(lock) {
            val activeSession = active.remove(normalizedSessionId)
            if (activeSession != null) sessionOrder.remove(normalizedSessionId)
            if (activeSession == null) {
                RaftFilePreviewEphemeralSessionRetirement()
            } else {
                RaftFilePreviewEphemeralSessionRetirement(
                    cleanupFileRefs = activeSession.ownedTemporaryFileRefs,
                    retiredSession = true
                )
            }
        }
    }

    fun retirePending(sessionId: String): RaftFilePreviewEphemeralSessionRetirement {
        val normalizedSessionId = sessionId.trim()
        return synchronized(lock) {
            val pendingSession = pending.remove(normalizedSessionId)
            if (pendingSession != null) sessionOrder.remove(normalizedSessionId)
            if (pendingSession == null) {
                RaftFilePreviewEphemeralSessionRetirement()
            } else {
                RaftFilePreviewEphemeralSessionRetirement(
                    cleanupFileRefs = pendingSession.cleanupFileRefs(),
                    retiredSession = true
                )
            }
        }
    }

    fun retirePendingIfUnclaimed(sessionId: String): RaftFilePreviewEphemeralSessionRetirement {
        val normalizedSessionId = sessionId.trim()
        return synchronized(lock) {
            val pendingSession = pending[normalizedSessionId]
            if (pendingSession == null || pendingSession.claimedActionIds.isNotEmpty()) {
                RaftFilePreviewEphemeralSessionRetirement()
            } else {
                pending.remove(normalizedSessionId)
                sessionOrder.remove(normalizedSessionId)
                RaftFilePreviewEphemeralSessionRetirement(
                    cleanupFileRefs = pendingSession.cleanupFileRefs(),
                    retiredSession = true
                )
            }
        }
    }

    fun activeSessionIds(): Set<String> =
        synchronized(lock) { active.keys.toSet() + pending.keys }

    fun hasSession(sessionId: String): Boolean =
        synchronized(lock) {
            val normalizedSessionId = sessionId.trim()
            normalizedSessionId in active || normalizedSessionId in pending
        }

    private fun PendingSession.cleanupFileRefs(): Set<String> {
        val transferredFileRefs =
            transferredActionIds.mapNotNullTo(mutableSetOf()) { actionId ->
                expectedFileRefByActionId[actionId]
            }
        return ownedTemporaryFileRefs - transferredFileRefs
    }
}

/** Small persistent ledger for cache-owned refs; it never participates in route serialization. */
internal class RaftFilePreviewEphemeralCleanupLedger(
    private val store: SharedPreferenceStore,
    private val maxEntries: Int = 64
) {
    private val lock = SynchronizedObject()

    fun register(sessionId: String, fileRefs: Set<String>): Set<String> {
        val id = sessionId.trim()
        val refs = fileRefs.map(String::trim).filter(String::isNotBlank).toSet()
        if (id.isBlank() || refs.isEmpty()) return emptySet()
        return synchronized(lock) {
            val index = readIndex().toMutableList().apply { remove(id); add(id) }
            store.putString(recordKey(id), encode(refs))
            val evicted = mutableSetOf<String>()
            while (index.size > maxEntries.coerceAtLeast(1)) {
                val evictedId = index.removeAt(0)
                evicted += readRecord(evictedId)
                store.putString(recordKey(evictedId), null)
            }
            writeIndex(index)
            evicted
        }
    }

    fun addFileRefs(sessionId: String, fileRefs: Set<String>): Set<String> {
        val id = sessionId.trim()
        val refs = fileRefs.map(String::trim).filter(String::isNotBlank).toSet()
        if (id.isBlank() || refs.isEmpty()) return emptySet()
        return synchronized(lock) {
            registerLocked(id, readRecord(id) + refs)
        }
    }

    fun replace(sessionId: String, fileRefs: Set<String>): Set<String> {
        val id = sessionId.trim()
        return synchronized(lock) {
            if (id.isBlank()) return@synchronized emptySet()
            val refs = fileRefs.map(String::trim).filter(String::isNotBlank).toSet()
            if (refs.isEmpty()) {
                removeLocked(id)
                emptySet()
            } else {
                registerLocked(id, refs)
            }
        }
    }

    fun take(sessionId: String): Set<String> =
        synchronized(lock) {
            val id = sessionId.trim()
            if (id.isBlank()) emptySet() else readRecord(id).also { removeLocked(id) }
        }

    fun discard(sessionId: String, fileRefs: Set<String>) {
        val id = sessionId.trim()
        val refs = fileRefs.map(String::trim).filter(String::isNotBlank).toSet()
        if (id.isBlank() || refs.isEmpty()) return
        synchronized(lock) {
            val remaining = readRecord(id) - refs
            if (remaining.isEmpty()) {
                removeLocked(id)
            } else {
                store.putString(recordKey(id), encode(remaining))
            }
        }
    }

    fun takeOrphans(activeSessionIds: Set<String>): Set<String> =
        synchronized(lock) {
            val activeIds = activeSessionIds.map(String::trim).toSet()
            val orphanIds = readIndex().filterNot { it in activeIds }
            val refs = orphanIds.flatMapTo(mutableSetOf(), ::readRecord)
            orphanIds.forEach { removeLocked(it) }
            refs
        }

    private fun readIndex(): List<String> =
        runCatching {
            RaftFilePreviewJson.decodeFromString(
                RaftFilePreviewCleanupIndex.serializer(),
                store.getString(INDEX_KEY).orEmpty()
            ).sessionIds.filter(String::isNotBlank).distinct()
        }.getOrDefault(emptyList())

    private fun writeIndex(ids: List<String>) {
        store.putString(
            INDEX_KEY,
            RaftFilePreviewJson.encodeToString(RaftFilePreviewCleanupIndex.serializer(), RaftFilePreviewCleanupIndex(ids))
        )
    }

    private fun readRecord(sessionId: String): Set<String> =
        runCatching {
            RaftFilePreviewJson.decodeFromString(
                RaftFilePreviewCleanupRecord.serializer(),
                store.getString(recordKey(sessionId)).orEmpty()
            ).fileRefs.map(String::trim).filter(String::isNotBlank).toSet()
        }.getOrDefault(emptySet())

    private fun removeLocked(sessionId: String) {
        store.putString(recordKey(sessionId), null)
        writeIndex(readIndex().filterNot { it == sessionId })
    }

    private fun encode(fileRefs: Set<String>): String =
        RaftFilePreviewJson.encodeToString(
            RaftFilePreviewCleanupRecord.serializer(),
            RaftFilePreviewCleanupRecord(fileRefs = fileRefs.toList())
        )

    private fun registerLocked(sessionId: String, fileRefs: Set<String>): Set<String> {
        val index = readIndex().toMutableList().apply { remove(sessionId); add(sessionId) }
        store.putString(recordKey(sessionId), encode(fileRefs))
        val evicted = mutableSetOf<String>()
        while (index.size > maxEntries.coerceAtLeast(1)) {
            val evictedId = index.removeAt(0)
            evicted += readRecord(evictedId)
            store.putString(recordKey(evictedId), null)
        }
        writeIndex(index)
        return evicted
    }

    private fun recordKey(sessionId: String): String = "$RECORD_KEY_PREFIX$sessionId"

    private companion object {
        const val INDEX_KEY = "slock:file-preview:ephemeral-cleanup:index"
        const val RECORD_KEY_PREFIX = "slock:file-preview:ephemeral-cleanup:"
    }
}

@Serializable
private data class RaftFilePreviewCleanupIndex(val sessionIds: List<String> = emptyList())

@Serializable
private data class RaftFilePreviewCleanupRecord(
    val fileRefs: List<String> = emptyList()
)

private val ProcessRaftFilePreviewEphemeralActionRegistry = RaftFilePreviewEphemeralActionRegistry()
private val ProcessRaftFilePreviewEphemeralCleanupLedger: RaftFilePreviewEphemeralCleanupLedger by lazy {
    RaftFilePreviewEphemeralCleanupLedger(raftSharedPreferenceStore())
}

internal fun raftFilePreviewEphemeralActionRegistry(): RaftFilePreviewEphemeralActionRegistry =
    ProcessRaftFilePreviewEphemeralActionRegistry

internal fun raftFilePreviewEphemeralCleanupLedger(): RaftFilePreviewEphemeralCleanupLedger =
    ProcessRaftFilePreviewEphemeralCleanupLedger

internal fun raftFilePreviewPostComposerImageEvents(
    events: List<JSONObject>,
    eventBus: RaftEventBus = RaftEventBuses.inProcess()
): Boolean {
    var posted = true
    events.forEach { event ->
        val currentPosted =
            runCatching {
                eventBus.post(
                    RAFT_COMPOSER_IMAGE_EDIT_EVENT,
                    event,
                    crossProcess = false
                )
            }.isSuccess
        posted = currentPosted && posted
    }
    return posted
}

internal sealed interface RaftFilePreviewComposerImageEventAdmission {
    data class Rejected(
        val sessionId: String = "",
        val orphanedTemporaryFileRefs: Set<String> = emptySet()
    ) : RaftFilePreviewComposerImageEventAdmission

    data class Accepted(
        val sessionId: String,
        val threadKey: String,
        val actionId: String,
        val fileRef: String,
        val sessionComplete: Boolean
    ) : RaftFilePreviewComposerImageEventAdmission
}

internal fun raftFilePreviewClaimComposerImageEvent(
    eventData: JSONObject,
    expectedThreadKey: String,
    registry: RaftFilePreviewEphemeralActionRegistry = raftFilePreviewEphemeralActionRegistry(),
    cleanupLedger: RaftFilePreviewEphemeralCleanupLedger = raftFilePreviewEphemeralCleanupLedger()
): RaftFilePreviewComposerImageEventAdmission {
    val sessionId = eventData.optString("previewSessionId").trim()
    val threadKey = eventData.optString("threadKey").trim()
    val actionId = eventData.optString("actionId").trim()
    val fileRef = eventData.optString("fileRef").trim()
    val expectedKey = expectedThreadKey.trim()
    if (
        sessionId.isBlank() ||
        expectedKey.isBlank() ||
        threadKey != expectedKey ||
        actionId.isBlank() ||
        fileRef.isBlank()
    ) {
        return RaftFilePreviewComposerImageEventAdmission.Rejected(
            sessionId = sessionId,
            orphanedTemporaryFileRefs =
                if (sessionId.isNotBlank() && !registry.hasSession(sessionId)) {
                    cleanupLedger.take(sessionId)
                } else {
                    emptySet()
                }
        )
    }
    return when (val claim = registry.claim(sessionId, threadKey, actionId, fileRef)) {
        RaftFilePreviewEphemeralActionClaim.Rejected ->
            RaftFilePreviewComposerImageEventAdmission.Rejected(
                sessionId = sessionId,
                orphanedTemporaryFileRefs =
                    if (registry.hasSession(sessionId)) {
                        emptySet()
                    } else {
                        cleanupLedger.take(sessionId)
                    }
            )
        is RaftFilePreviewEphemeralActionClaim.Accepted ->
            RaftFilePreviewComposerImageEventAdmission.Accepted(
                sessionId = sessionId,
                threadKey = threadKey,
                actionId = actionId,
                fileRef = fileRef,
                sessionComplete = claim.sessionComplete
            )
    }
}

internal fun raftFilePreviewMarkComposerImageEventTransferred(
    admission: RaftFilePreviewComposerImageEventAdmission.Accepted,
    registry: RaftFilePreviewEphemeralActionRegistry = raftFilePreviewEphemeralActionRegistry(),
    cleanupLedger: RaftFilePreviewEphemeralCleanupLedger = raftFilePreviewEphemeralCleanupLedger()
): Boolean {
    val recorded =
        registry.markTransferred(
            sessionId = admission.sessionId,
            threadKey = admission.threadKey,
            actionId = admission.actionId,
            fileRef = admission.fileRef
        )
    if (recorded) {
        cleanupLedger.discard(admission.sessionId, setOf(admission.fileRef))
    }
    return recorded
}

/**
 * Finishes a fully claimed batch. Successful transfer drops cleanup ownership without deleting;
 * a rejected transfer returns every cache ref that the host must retire.
 */
internal fun raftFilePreviewFinishComposerImageEventSession(
    sessionId: String,
    transferred: Boolean,
    registry: RaftFilePreviewEphemeralActionRegistry = raftFilePreviewEphemeralActionRegistry(),
    cleanupLedger: RaftFilePreviewEphemeralCleanupLedger = raftFilePreviewEphemeralCleanupLedger()
): Set<String> {
    return if (transferred) {
        val marked = registry.markAllClaimedTransferred(sessionId)
        val completed = marked && registry.completePending(sessionId)
        if (completed) {
            cleanupLedger.take(sessionId)
            emptySet()
        } else {
            cleanupLedger.take(sessionId) + registry.retirePending(sessionId).cleanupFileRefs
        }
    } else {
        cleanupLedger.take(sessionId) + registry.retirePending(sessionId).cleanupFileRefs
    }
}

internal fun raftFilePreviewAbortComposerImageEventSession(
    sessionId: String,
    registry: RaftFilePreviewEphemeralActionRegistry = raftFilePreviewEphemeralActionRegistry(),
    cleanupLedger: RaftFilePreviewEphemeralCleanupLedger = raftFilePreviewEphemeralCleanupLedger()
): Set<String> =
    cleanupLedger.take(sessionId) +
        registry.retireActive(sessionId).cleanupFileRefs +
        registry.retirePending(sessionId).cleanupFileRefs

internal object RaftFilePreviewLaunchPayloadStore {
    private val store = RaftFilePreviewStore()

    fun put(payload: RaftFilePreviewPayload): String =
        store.put(payload)

    fun get(id: String): RaftFilePreviewPayload? =
        store.get(id)

    fun retire(id: String): Boolean =
        store.retire(id)
}

/**
 * task #287: process-local memo for signed attachment URLs used by remote
 * File Preview routes. The signed URL is owner-scoped, so the key carries the
 * normalized durable owner; entries expire on a fixed TTL because the wire
 * `expiresAt` is advisory-only today and a conservative clock window is the
 * safer bound. Re-opening the same image inside the TTL skips both the REST
 * round-trip and the re-download (the image cache stays warm on the same URL).
 */
internal data class RaftFilePreviewAttachmentUrlCacheKey(
    val owner: AuthenticatedRouteOwner,
    val attachmentId: String,
    val disposition: String,
    /**
     * Optional variant (`"playback"` for video playback renditions, #raft-architecture:#85 §4.5).
     * Null for default/original URLs so playback and original entries never overwrite each other.
     */
    val variant: String? = null,
)

internal class RaftFilePreviewAttachmentUrlCache(
    private val maxEntries: Int = 256,
    private val timeSource: TimeSource = TimeSource.Monotonic
) {
    private data class CachedEntry(
        val target: ThreadAttachmentOpenTarget,
        val expiresAtMark: TimeMark,
        val effectiveExpiresAtEpochMillis: Long? = null,
    )

    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<RaftFilePreviewAttachmentUrlCacheKey, CachedEntry>()

    fun get(key: RaftFilePreviewAttachmentUrlCacheKey): String? =
        getTarget(key)?.url

    /** Returns the full cached `{ url, expiresAt, thumbnailUrl, rasterPreviewUrl }` bundle if unexpired. */
    fun getTarget(key: RaftFilePreviewAttachmentUrlCacheKey): ThreadAttachmentOpenTarget? {
        val entry =
            synchronized(lock) {
                entries[key] ?: return null
            }
        val wallClockExpired =
            entry.effectiveExpiresAtEpochMillis != null &&
                currentEpochMillis() >= entry.effectiveExpiresAtEpochMillis
        return if (!entry.expiresAtMark.hasPassedNow() && !wallClockExpired) entry.target else null
    }

    /**
     * @param expiresAtEpochMillis wall-clock expiry parsed from the wire `expiresAt`; when null
     * (absent/unparseable) the URL lifetime is unknown and the entry is NOT stored.
     * @param expirySafetyMarginMillis subtracted from `expiresAt` so a nearly-dead URL is never
     * replayed (default 60 s). Entries that would expire inside the margin are not stored.
     */
    fun put(
        key: RaftFilePreviewAttachmentUrlCacheKey,
        url: String,
        expiresAtEpochMillis: Long? = null,
        expirySafetyMarginMillis: Long = 60_000L,
        fallbackTtlMillis: Long? = null,
    ) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return
        putTarget(
            key = key,
            target = ThreadAttachmentOpenTarget(url = trimmed, expiresAt = null),
            expiresAtEpochMillis = expiresAtEpochMillis,
            expirySafetyMarginMillis = expirySafetyMarginMillis,
            fallbackTtlMillis = fallbackTtlMillis,
        )
    }

    /**
     * Stores `{ url, expiresAt, thumbnailUrl?, rasterPreviewUrl? }` under one shared key and TTL
     * (#raft-architecture:#56) so thumbnails and full-screen previews reuse one `POST /api/attachments/urls` batch.
     */
    fun putTarget(
        key: RaftFilePreviewAttachmentUrlCacheKey,
        target: ThreadAttachmentOpenTarget,
        expiresAtEpochMillis: Long? = null,
        expirySafetyMarginMillis: Long = 60_000L,
        fallbackTtlMillis: Long? = null,
    ) {
        val cleanUrl = target.url.trim()
        if (cleanUrl.isEmpty()) return
        val normalized =
            target.copy(
                url = cleanUrl,
                thumbnailUrl = target.thumbnailUrl?.trim()?.takeIf { it.isNotEmpty() },
                rasterPreviewUrl = target.rasterPreviewUrl?.trim()?.takeIf { it.isNotEmpty() },
            )
        val lifetimeMillis =
            if (expiresAtEpochMillis != null) {
                expiresAtEpochMillis - currentEpochMillis() - expirySafetyMarginMillis
            } else {
                // Older servers' `POST /api/attachments/urls` omitted `expiresAt` (slock
                // ATTACHMENT_PRESIGNED_URL_TTL_SECONDS = 300 s); callers that opt in supply a
                // conservative fallback TTL and invalidate on load failure. Single-URL callers
                // keep `fallbackTtlMillis == null` so an unparseable/absent expiry is never cached.
                fallbackTtlMillis ?: return
            }
        if (lifetimeMillis <= 0) return
        val effectiveExpiresAtEpochMillis =
            expiresAtEpochMillis?.let { it - expirySafetyMarginMillis.coerceAtLeast(0L) }
        synchronized(lock) {
            entries[key] =
                CachedEntry(
                    target = normalized,
                    expiresAtMark = timeSource.markNow().plus(lifetimeMillis.milliseconds),
                    effectiveExpiresAtEpochMillis = effectiveExpiresAtEpochMillis,
                )
            while (entries.size > maxEntries) {
                val oldest = entries.keys.firstOrNull() ?: break
                entries.remove(oldest)
            }
        }
    }

    /** Drops a cached entry (e.g. after an image load error on an expired signed original or thumbnail URL). */
    fun invalidate(
        key: RaftFilePreviewAttachmentUrlCacheKey,
        expectedUrl: String? = null,
    ) {
        val expected = expectedUrl?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            val current = entries[key] ?: return
            if (expected != null && !current.target.containsUrl(expected)) return
            entries.remove(key)
        }
    }

    private fun ThreadAttachmentOpenTarget.containsUrl(candidate: String): Boolean =
        url == candidate || thumbnailUrl == candidate || rasterPreviewUrl == candidate

    /** Drops every cached signed URL entry for [attachmentId] across all owners and dispositions. */
    fun invalidateAttachment(attachmentId: String) {
        val cleanId = attachmentId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            val victims = entries.keys.filter { it.attachmentId == cleanId }
            victims.forEach(entries::remove)
        }
    }

    /**
     * Drops cached `variant=playback` entries for [attachmentIds] whose resolved answer was still
     * the original (`!target.isPlaybackVariant`), e.g. after a realtime/sync message update signals
     * that a playback rendition may now be ready (#raft-architecture:#85 §4.5). Already-ready
     * playback copies and non-playback entries are preserved.
     */
    fun invalidatePendingPlaybackOriginals(attachmentIds: Collection<String>) {
        val cleanIds = attachmentIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toSet()
        if (cleanIds.isEmpty()) return
        synchronized(lock) {
            val victims =
                entries.entries
                    .filter { (key, cached) ->
                        key.attachmentId in cleanIds &&
                            key.variant == build.raft.app.data.ATTACHMENT_URL_VARIANT_PLAYBACK &&
                            !cached.target.isPlaybackVariant
                    }
                    .map { it.key }
            victims.forEach(entries::remove)
        }
    }

    /** Clears all cached signed URLs (called on account sign-out). */
    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    /** Clears cached signed URLs belonging to [serverId] (and [accountId] when specified). */
    fun clearServer(serverId: String, accountId: String? = null) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            val victims =
                entries.keys.filter { key ->
                    key.owner.serverId == cleanServer && (cleanAccount == null || key.owner.accountId == cleanAccount)
                }
            victims.forEach(entries::remove)
        }
    }

    internal var currentEpochMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    internal companion object {
        /** 5-minute server presigned TTL (`ATTACHMENT_PRESIGNED_URL_TTL_SECONDS`) minus 60 s margin. */
        const val DefaultInlineFallbackUrlTtlMillis: Long = 4L * 60L * 1000L
    }
}

private val ProcessRaftFilePreviewAttachmentUrlCache = RaftFilePreviewAttachmentUrlCache()

internal fun raftFilePreviewAttachmentUrlCache(): RaftFilePreviewAttachmentUrlCache =
    ProcessRaftFilePreviewAttachmentUrlCache

/**
 * File Preview's route-local authenticated operation boundary. The durable
 * owner is identity-only; every network operation captures a fresh transient
 * receipt and drops a late result when environment/account/token/selection
 * authority changes while the request is in flight.
 */
internal class RaftFilePreviewRemoteOperationScope(
    internal val owner: AuthenticatedRouteOwner,
    gateway: AuthenticatedRouteAuthorityGateway
) {
    private val runner = AuthenticatedRouteOperationRunner(owner, gateway)

    suspend fun <T> run(
        block: suspend (RaftNetworkClient) -> DataResult<T>
    ): DataResult<T> =
        runner.run { _, networkClient -> block(networkClient) }
}

private fun filePreviewThreadApi(
    networkClient: RaftNetworkClient,
    diagnosticsLogger: (String) -> Unit
): RaftThreadApiClient =
    RaftThreadApiClient(
        transport = NetworkRaftThreadApi(networkClient),
        diagnosticsLogger = diagnosticsLogger
    )

private fun filePreviewMemberRepository(
    authStore: RaftAuthSessionStore,
    networkClient: RaftNetworkClient,
    warningLogger: (String) -> Unit,
    logger: (String) -> Unit
): RealMemberRepository =
    RealMemberRepository(
        sessionStore = authStore,
        networkClient = networkClient,
        warningLogger = warningLogger,
        logger = logger
    )

private suspend fun <T> RaftFilePreviewRemoteOperationScope.runThreadApi(
    diagnosticsLogger: (String) -> Unit,
    block: suspend (RaftThreadApiClient) -> T
): DataResult<T> =
    run { networkClient ->
        DataResult.Content(
            block(filePreviewThreadApi(networkClient, diagnosticsLogger))
        )
    }

private suspend fun RaftFilePreviewRemoteOperationScope.loadPreview(
    payload: RaftFilePreviewPayload,
    /** Lane of the attachment URL request: [raftFilePreviewImageResolutionPriority] for gallery images. */
    priority: DataRequestPriority,
    authStore: RaftAuthSessionStore,
    truncatedPreviewHint: String,
    errorStrings: ErrorPresentationStrings,
    diagnosticsLogger: (String) -> Unit,
    memberWarningLogger: (String) -> Unit,
    memberLogger: (String) -> Unit
): DataResult<RaftFilePreviewPayload?> {
    // task #287: reuse the signed image URL inside its TTL so a repeated
    // preview open skips both the REST call and the re-download.
    if (payload.source == RaftFilePreviewSourceThreadAttachment &&
        payload.kind == "loading" &&
        payload.requestedKind == "image"
    ) {
        val previewFileName = payload.externalFileName.ifBlank { payload.name }
        val isSvg = isSvgImageMimeType(payload.externalMimeType, previewFileName)
        val isRasterOnly = isRasterOnlyImagePreview(payload.externalMimeType, previewFileName)
        val forceRefresh = payload.forceRefreshImageUrl
        if (isRasterOnly && !forceRefresh) {
            val existingRaster = payload.currentRasterPreviewUrl()
            val existingThumb = payload.currentExplicitImageThumbnailUrl()
            // Already carrying a server large raster preview (up to 2048 px), or HEIC with its
            // rasterized thumbnail: open directly without re-asking `/attachments/:id/url` (slock#19947).
            val readyRasterUrl = existingRaster ?: if (!isSvg) existingThumb else null
            if (readyRasterUrl != null) {
                return DataResult.Content(
                    payload.copy(
                        kind = "image",
                        titleDesc = Res.string.file_preview_image.desc(),
                        imageUrl = readyRasterUrl,
                        imageUrlIsRasterPreview = existingRaster != null,
                        forceRefreshImageUrl = false,
                        message = "",
                        messageDesc = null,
                        error = null
                    )
                )
            }
        }
        val cacheKey =
            owner.normalizedOrNull()?.let { normalizedOwner ->
                RaftFilePreviewAttachmentUrlCacheKey(
                    owner = normalizedOwner,
                    attachmentId = payload.attachmentId.trim(),
                    disposition = "inline"
                )
            }
        if (forceRefresh && cacheKey != null) {
            raftFilePreviewAttachmentUrlCache().invalidate(cacheKey)
        }
        val cachedTarget =
            if (forceRefresh) {
                null
            } else {
                cacheKey?.takeIf { it.attachmentId.isNotBlank() }
                    ?.let(raftFilePreviewAttachmentUrlCache()::getTarget)
            }
        val cachedTargetValid =
            cachedTarget != null &&
                !isAttachmentOpenTargetExpired(cachedTarget, raftFilePreviewAttachmentUrlCache().currentEpochMillis())
        if (cachedTarget != null && !cachedTargetValid && cacheKey != null) {
            raftFilePreviewAttachmentUrlCache().invalidate(cacheKey)
        }
        val cachedUrl =
            if (cachedTargetValid) {
                pickAttachmentLightboxPreviewUrl(
                    target = cachedTarget,
                    rasterOnly = isRasterOnly,
                    preferRasterPreview = true,
                ) ?: if (isRasterOnly) payload.currentExplicitImageThumbnailUrl() else null
            } else {
                null
            }
        if (cachedUrl != null) {
            val cachedIsRasterPreview =
                isRasterOnly && cachedUrl == cachedTarget?.rasterPreviewUrl?.trim()
            diagnosticsLogger(
                "attachment_url cache=hit attachment=${payload.attachmentId.take(8)}"
            )
            return DataResult.Content(
                payload.copy(
                    kind = "image",
                    titleDesc = Res.string.file_preview_image.desc(),
                    imageUrl = cachedUrl,
                    imageUrlIsRasterPreview = cachedIsRasterPreview,
                    forceRefreshImageUrl = false,
                    message = "",
                    messageDesc = null,
                    error = null
                )
            )
        }
        var resolvedExpiresAt: String? = null
        var resolvedTarget: ThreadAttachmentOpenTarget? = null
        val result =
            run { networkClient ->
                DataResult.Content(
                    payload.loadThreadAttachmentPreview(
                        threadApi = filePreviewThreadApi(networkClient, diagnosticsLogger),
                        networkClient = networkClient,
                        priority = priority,
                        truncatedPreviewHint = truncatedPreviewHint,
                        expiresAtSink = { resolvedExpiresAt = it },
                        targetSink = { resolvedTarget = it },
                        diagnosticsLogger = diagnosticsLogger
                    )
                )
            }
        val resolved = (result as? DataResult.Content)?.data
        // A failed load keeps the thumbnail as imageUrl: never cache that as the signed URL.
        if (cacheKey != null && resolved?.kind == "image" && !resolved.imageFullLoadFailed && !resolved.imageUrl.isNullOrBlank()) {
            val targetToStore =
                resolvedTarget ?: ThreadAttachmentOpenTarget(url = resolved.imageUrl.orEmpty(), expiresAt = resolvedExpiresAt)
            raftFilePreviewAttachmentUrlCache().putTarget(
                key = cacheKey,
                target = targetToStore,
                expiresAtEpochMillis = parseRaftTimestampEpochMillisOrNull(resolvedExpiresAt)
            )
            diagnosticsLogger(
                "attachment_url cache=store attachment=${payload.attachmentId.take(8)} " +
                    "expiresAt=${resolvedExpiresAt ?: "none"}"
            )
        }
        return result
    }
    return run { networkClient ->
        val next =
            when (payload.source) {
                RaftFilePreviewSourceThreadAttachment ->
                    payload.loadThreadAttachmentPreview(
                        threadApi = filePreviewThreadApi(networkClient, diagnosticsLogger),
                        networkClient = networkClient,
                        priority = priority,
                        truncatedPreviewHint = truncatedPreviewHint,
                        diagnosticsLogger = diagnosticsLogger
                    )
                RaftFilePreviewSourceAgentWorkspace ->
                    payload.loadAgentWorkspacePreview(
                        memberRepository =
                            filePreviewMemberRepository(
                                authStore = authStore,
                                networkClient = networkClient,
                                warningLogger = memberWarningLogger,
                                logger = memberLogger
                            ),
                        errorStrings = errorStrings
                    )
                else -> null
            }
        DataResult.Content(next)
    }
}

private suspend fun RaftFilePreviewRemoteOperationScope.resolveExternalUrl(
    payload: RaftFilePreviewPayload,
    diagnosticsLogger: (String) -> Unit
): DataResult<String?> =
    runThreadApi(diagnosticsLogger) { threadApi ->
        payload.threadAttachmentExternalUrl(threadApi)
    }

internal data class RaftFilePreviewPayload(
    val kind: String = "unsupported",
    val requestedKind: String = "",
    val title: String = "",
    val titleDesc: StringDesc = Res.string.file_preview_title.desc(),
    val subtitle: String = "",
    val name: String = "",
    val path: String = "",
    val meta: String = "",
    val content: String = "",
    val markdown: Boolean = false,
    val imageUrl: String? = null,
    /**
     * Inline image URL already displayed in the message list when the attachment has no
     * `thumbnailUrl` (#proj-mobile:#293): kept as the preview underlay so opening full-screen
     * preview starts on the inline image instead of a blank loading screen.
     */
    val inlinePlaceholderUrl: String? = null,
    /** Server-rendered large raster preview URL (up to 2048 px) for `image/svg+xml` (slock#19947). */
    val rasterPreviewUrl: String? = null,
    /** True only when [imageUrl] came from a server `rasterPreviewUrl` (guides immutable Coil cache keying). */
    val imageUrlIsRasterPreview: Boolean = false,
    /** Set by retry after an expired signed URL fails to decode; skips inline/cache shortcuts to re-sign. */
    val forceRefreshImageUrl: Boolean = false,
    /** True when the full-size URL could not be loaded and [imageUrl] is only the thumbnail on screen. */
    val imageFullLoadFailed: Boolean = false,
    /** task #351: serialized [RaftFilePreviewXlsxCarrier] payload for the xlsx preview panel. */
    val xlsxSheetsJson: String = "",
    /** Serialized [RaftFilePreviewCsvCarrier] for the CSV table panel. */
    val csvTableJson: String = "",
    /** Server-computed diff stats (`GET attachments/:id/preview` `kind: "diff"`), when available. */
    val diffStats: AttachmentPreviewContent.Diff? = null,
    val message: String = "",
    val messageDesc: StringDesc? = Res.string.file_preview_no_preview.desc(),
    /** The server's reason for "no preview" (`too_large`, `unavailable`); the card says it. */
    val noPreviewReason: String = "",
    val error: String? = null,
    val externalUrl: String? = null,
    val videoUrl: String? = null,
    /** The attachment's declared `videoEncoding`: a video sent as `original` says so in the header. */
    val videoEncoding: String? = null,
    val audioOnly: Boolean = false,
    val externalFileName: String = "",
    val externalMimeType: String = "",
    val source: String = "",
    val attachmentId: String = "",
    val attachmentCommentsEnabled: Boolean = false,
    val commentsInitiallyOpen: Boolean = false,
    /**
     * Where a comment's images upload: the conversation the commented file's message is in (web
     * AttachmentCommentsPanel `parentMessage.channelId`; server slock#19609 refuses a draft with an
     * image from anywhere else), see [build.raft.app.thread.attachmentCommentImageChannelId]. Blank
     * when it isn't known, and not durable (a restored page): the box then takes no images.
     */
    val commentImageChannelId: String = "",
    val agentId: String = "",
    val imageGallery: List<RaftFilePreviewGalleryImage> = emptyList(),
    val imageGalleryIndex: Int = 0,
    val composerImageThreadKey: String = "",
    val composerImageActionId: String = "",
    // task #113: whole-group edit-session identity. Consumer (e.g. Settings feedback
    // draft) uses this to reconcile an N/N group; blank = legacy single-shot semantics.
    val composerImageGroupId: String = "",
    val composerImageFileRef: String = "",
    val composerImageFileName: String = "",
    val composerImageMimeType: String = "",
    val composerImageSizeBytes: Long? = null,
    val composerImagePreviewUri: String = "",
    /** Cache-owned refs are kept process/persistence-local and never serialized into route data. */
    val composerImageOwnedTemporaryFileRefs: List<String> = emptyList(),
    val composerImageReplaceAttachmentId: String = "",
    /**
     * Whether the editor output must make a second, host-owned JPEG compression pass before it
     * is delivered to the composer.  This is intentionally process-local and defaults to false
     * so non-composer previews cannot accidentally invoke the compressor.
     */
    val composerImageCompressAfterEdit: Boolean = false,
    /**
     * Thread composer confirm screens may expose the Original image policy. Feedback and
     * ordinary file previews leave this false so they cannot inherit a composer-only control.
     */
    val composerImageOriginalOptionEnabled: Boolean = false,
    /** True once the currently selected composer image has a final deliverable. */
    val composerImageEditCompleted: Boolean = false,
    /** True only when that final deliverable is the JPEG returned by the compressor. */
    val composerImageCompressed: Boolean = false,
    val composerImageCanComplete: Boolean = false,
    val composerImageCanEdit: Boolean = false,
    /**
     * Open straight in the image editor (a feedback image just picked). Back from that editor
     * closes the page without a result, and the editor's Done hands the edit over at once instead
     * of returning to the preview. Process-local, like the other composer-image fields.
     */
    val composerImageOpensInEditor: Boolean = false
)

@Serializable
internal data class RaftFilePreviewGalleryImage(
    val attachmentId: String,
    val name: String = "",
    val mimeType: String = "",
    val sizeLabel: String = "",
    val thumbnailUrl: String? = null,
    val rasterPreviewUrl: String? = null,
    val inlineUrl: String? = null,
    val inlineUrlIsRasterPreview: Boolean = false,
    val composerImageFileRef: String = "",
    val composerImagePreviewUri: String = "",
    val composerImageSizeBytes: Long? = null,
    val composerImageOwnedTemporary: Boolean = false,
    /**
     * Exact existing composer slot targeted by this editor item. Blank means a fresh picker
     * item, whose consumer should replace its synthetic local admission id.
     */
    val composerImageReplaceAttachmentId: String = "",
    /** Explicit process-local finalization state; do not infer this from MIME type. */
    val composerImageEditCompleted: Boolean = false,
    /** True only for a successful composer-image JPEG compression result. */
    val composerImageCompressed: Boolean = false
)

internal fun raftFilePreviewComposerImageGalleryActionId(
    baseActionId: String,
    attachmentId: String,
    index: Int
): String = "$baseActionId-gallery-$index-$attachmentId"

private fun RaftFilePreviewPayload.ephemeralComposerActionIds(): Set<String> {
    val baseActionId = composerImageActionId.trim().takeIf { it.isNotBlank() } ?: return emptySet()
    return if (imageGallery.isEmpty()) {
        setOf(baseActionId)
    } else {
        imageGallery.mapIndexedTo(linkedSetOf()) { index, image ->
            raftFilePreviewComposerImageGalleryActionId(
                baseActionId = baseActionId,
                attachmentId = image.attachmentId,
                index = index
            )
        }
    }
}

private fun RaftFilePreviewPayload.ownedEphemeralComposerFileRefs(): Set<String> =
    buildSet {
        composerImageOwnedTemporaryFileRefs
            .map(String::trim)
            .filter(String::isNotBlank)
            .forEach(::add)
        imageGallery
            .filter(RaftFilePreviewGalleryImage::composerImageOwnedTemporary)
            .map(RaftFilePreviewGalleryImage::composerImageFileRef)
            .map(String::trim)
            .filter(String::isNotBlank)
            .forEach(::add)
    }

private fun RaftFilePreviewPayload.toEphemeralSessionRegistrationOrNull(
    sessionId: String
): RaftFilePreviewEphemeralSessionRegistration? {
    val actionIds = ephemeralComposerActionIds()
    val threadKey = composerImageThreadKey.trim()
    if (actionIds.isEmpty() || threadKey.isBlank()) return null
    return RaftFilePreviewEphemeralSessionRegistration(
        sessionId = sessionId.trim(),
        threadKey = threadKey,
        actionIds = actionIds,
        ownedTemporaryFileRefs = ownedEphemeralComposerFileRefs()
    )
}

/**
 * Build composer-image delivery events as one atomic batch.
 *
 * A gallery is an N/N handoff: dropping a malformed member would make the consumer observe a
 * partial edit group and could leave the omitted temporary file without a delivery owner.  The
 * mapper therefore returns an empty list as soon as any gallery member cannot produce an event.
 * The single-image branch keeps the legacy no-group shape while resolving grouped single images
 * to the explicit N=1 contract.
 */
internal fun <T> raftFilePreviewComposerImageEventsForPayload(
    eventPayload: RaftFilePreviewPayload,
    singleEvent: (groupId: String, groupIndex: Int, groupTotal: Int) -> T?,
    galleryEvent: (
        index: Int,
        image: RaftFilePreviewGalleryImage,
        groupId: String,
        groupTotal: Int
    ) -> T?
): List<T> {
    val gallery = eventPayload.imageGallery
    val groupId = eventPayload.composerImageGroupId
    if (gallery.isEmpty()) {
        return listOfNotNull(
            singleEvent(
                groupId,
                eventPayload.imageGalleryIndex.coerceAtLeast(0),
                RaftImageEditGroupReconcile.resolveGroupTotal(groupId, gallery.size)
            )
        )
    }

    val groupTotal = gallery.size
    return gallery.mapIndexed { index, image ->
        galleryEvent(
            index,
            image,
            groupId,
            groupTotal
        ) ?: return emptyList()
    }
}

@Page(RAFT_FILE_PREVIEW_PAGE, supportInLocal = true)
internal class ComposeRaftFilePreviewPage : AuthenticatedProductPager(AuthenticatedProductRoute.FilePreview) {
    override fun willInit() {
        super.willInit()
        setAuthenticatedContent { RaftFilePreviewStandalonePageContent() }
    }
}

@Composable
private fun RaftFilePreviewStandalonePageContent() {
    // task #188: per-open view state, deliberately NOT persisted -- every preview starts adaptive,
    // matching browser behaviour and avoiding "the text shrank" on first open.
    //
    // Plain `remember` is correct here: this composable backs a per-attachment @Page, so a different
    // document means a new page and a fresh value. Checked while reviewing: `payload` can re-derive
    // within the page, but only for authority/expiry reasons on the SAME attachment.
    var htmlDesktopMode by remember { mutableStateOf(false) }
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = remember(pager.pagerId) { Utils.bridgeModule(pager.pagerId) }
    val params = pager.pageData.params
    val publicDownloadRepository =
        remember(bridge) { BridgeRaftFilePreviewPublicDownloadRepository(bridge) }
    val supportsPublicDownloadReadback = raftPlatformSupportsPublicAttachmentDownloadReadback()
    val supportsPrivateAttachmentExport = raftPlatformSupportsPrivateAttachmentExport()
    val storeScope = remember(params.toString(), pager.pagerId) {
        params.raftShellStoreScope(RaftShellStoreScope.Legacy.shellInstanceId)
    }
    val attachmentOwnerVersion by ProcessAttachmentAuthScopes.version.collectAsState()
    val attachmentOwner = remember(attachmentOwnerVersion, storeScope.shellInstanceId) {
        currentAttachmentOwnerLease(storeScope)
    }
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val coroutineScope = rememberCoroutineScope()
    val errorStrings = localizedErrorPresentationStrings()
    val ephemeralActionRegistry = remember { raftFilePreviewEphemeralActionRegistry() }
    val ephemeralCleanupLedger = remember { raftFilePreviewEphemeralCleanupLedger() }
    val launchPayloadTrace =
        remember(params.toString()) {
            val source = params.optString("payload")
            raftFilePreviewResolveLaunchPayload(
                source = source,
                loadPreviewPayload = RaftFilePreviewLaunchPayloadStore::get,
                retireEphemeralSession = { sessionId ->
                    RaftFilePreviewLaunchPayloadStore.retire(sessionId)
                    val active = ephemeralActionRegistry.retireActive(sessionId)
                    val pending = ephemeralActionRegistry.retirePending(sessionId)
                    active.cleanupFileRefs + pending.cleanupFileRefs
                }
            )
        }
    val routeOwner = remember(params.toString()) { params.authenticatedRouteOwnerOrNull() }
    val liveRouteOwner by
        remember(sharedStores, storeScope) {
            sharedStores.authenticatedRouteOwnerFlow(storeScope)
        }.collectAsState(sharedStores.currentAuthenticatedRouteOwner(storeScope))
    val remoteAuthorityCurrent =
        !launchPayloadTrace.requiresAuthenticatedRouteAuthority() ||
            (routeOwner != null && liveRouteOwner == routeOwner)
    val remoteOperationScope =
        remember(routeOwner, sharedStores, storeScope) {
            routeOwner?.let { owner ->
                RaftFilePreviewRemoteOperationScope(
                    owner = owner,
                    gateway = sharedStores.authenticatedRouteAuthorityGateway(storeScope)
                )
            }
        }
    val ownerScopedLaunchPayload =
        remember(launchPayloadTrace.payload, routeOwner, liveRouteOwner) {
            if (
                launchPayloadTrace.routeKind == RaftFilePreviewRouteThreadAttachment &&
                routeOwner != null &&
                liveRouteOwner == routeOwner
            ) {
                raftFilePreviewAttachmentMetadataStore().hydrate(routeOwner, launchPayloadTrace.payload)
            } else {
                launchPayloadTrace.payload
            }
        }
    val authStore = remember(sharedStores, storeScope) { sharedStores.authStore(storeScope) }
    LaunchedEffect(launchPayloadTrace.durationMs, launchPayloadTrace.responseBytes, launchPayloadTrace.result) {
        bridge.log(
            "file_preview_launch_payload_parse source=pageData result=${launchPayloadTrace.result} " +
                "responseBytes=${launchPayloadTrace.responseBytes} durationMs=${launchPayloadTrace.durationMs} dispatcher=caller"
        )
    }
    LaunchedEffect(launchPayloadTrace.sessionId, launchPayloadTrace.result) {
        val cleanupRefs =
            launchPayloadTrace.temporaryFileRefsToCleanup +
                ephemeralCleanupLedger.takeOrphans(ephemeralActionRegistry.activeSessionIds())
        if (cleanupRefs.isNotEmpty()) {
            bridge.retireFilePreviewTemporaryFiles(
                sessionId = launchPayloadTrace.sessionId,
                fileRefs = cleanupRefs.toList()
            )
        }
    }
    var payload by remember(ownerScopedLaunchPayload, remoteAuthorityCurrent) {
        mutableStateOf(
            if (
                launchPayloadTrace.requiresAuthenticatedRouteAuthority() &&
                !remoteAuthorityCurrent
            ) {
                ownerScopedLaunchPayload.withFilePreviewAuthorityRejected()
            } else {
                ownerScopedLaunchPayload
            }
        )
    }
    var attachmentCommentsState by remember(payload.attachmentId) {
        mutableStateOf<ThreadAttachmentCommentsDialogState?>(null)
    }
    val videoHandoffCoordinator = LocalRaftInlineVideoHandoff.current
    DisposableEffect(payload.attachmentId, videoHandoffCoordinator) {
        val attachmentId = payload.attachmentId
        onDispose {
            if (attachmentId.isNotBlank()) {
                videoHandoffCoordinator.dropHandoff(attachmentId)
            }
        }
    }
    // The latest comment-chip jump into the open video (web registerVideoTimestampJumpHandler).
    var videoCommentJump by remember(payload.attachmentId) {
        mutableStateOf<RaftFilePreviewVideoSeekRequest?>(null)
    }
    var imageGalleryResolutionState by remember(launchPayloadTrace.payload.imageGallery) {
        mutableStateOf(RaftFilePreviewImageGalleryResolutionState())
    }
    val imageGalleryResolutionJobs = remember(launchPayloadTrace.payload.imageGallery) {
        mutableMapOf<String, Job>()
    }
    val composerImageEditFlow = rememberRaftFilePreviewComposerImageEditFlow(payload)
    var composerImageEditMode by composerImageEditFlow::editMode
    val liveGalleryPageIndex =
        remember(ownerScopedLaunchPayload) {
            mutableStateOf(ownerScopedLaunchPayload.imageGalleryIndex)
        }
    val composerImageEditorState =
        remember(payload.composerImageActionId, payload.attachmentId, payload.imageUrl, composerImageEditMode) {
            RaftComposerImageEditorState()
        }
    var composerImageEditSaving by remember(payload.composerImageActionId) { mutableStateOf(false) }
    var composerImageFinalizing by remember(payload.composerImageActionId) { mutableStateOf(false) }
    val composerImageOperationGate =
        remember(launchPayloadTrace.sessionId, payload.composerImageActionId) {
            RaftFilePreviewComposerImageOperationGate()
        }
    val activeComposerImageOperationJob = remember { mutableStateOf<Job?>(null) }
    val composerImageEditCaptureOwner =
        RaftComposerImageEditCaptureOwner(
            actionId = payload.composerImageActionId,
            attachmentId = payload.attachmentId,
            imageUrl = payload.imageUrl,
            editMode = composerImageEditMode,
        )
    val composerImageEditCaptureSlot = remember(composerImageEditCaptureOwner) {
        mutableStateOf(RaftComposerImageEditCaptureSlot(composerImageEditCaptureOwner))
    }
    val onComposerImageEditCaptureRef =
        remember(composerImageEditCaptureOwner) {
            { ref: RaftViewCaptureRef ->
                composerImageEditCaptureSlot.value =
                    composerImageEditCaptureSlot.value.bind(
                        owner = composerImageEditCaptureOwner,
                        ref = ref,
                    )
            }
        }
    var downloadStatus by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf("idle") }
    var downloadMessage by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf("") }
    var downloadProgress by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf<BridgeAttachmentDownloadProgress?>(null) }
    var externalOperation by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf<String?>(null) }
    var activeDownloadId by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf<String?>(null) }
    var activeAttachmentOperation by remember {
        mutableStateOf<AttachmentOperationToken?>(null)
    }
    val activeOpenCancelTarget = remember {
        mutableStateOf<ActiveOpenCancelTarget?>(null)
    }
    var activeExportOperation by remember {
        mutableStateOf<AttachmentOperationToken?>(null)
    }
    var exportInProgress by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf(false) }
    val activeExternalOperationJob = remember { mutableStateOf<Job?>(null) }
    var activeExternalOperationIdentity by remember {
        mutableStateOf<RaftFilePreviewExternalOperationIdentity?>(null)
    }
    var nextDownloadGeneration by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf(0L) }
    var nextExportGeneration by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf(0L) }
    var activeDownloadStartedAt by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf<TimeMark?>(null) }
    var firstBridgeDownloadId by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf<String?>(null) }
    var firstRenderedDownloadId by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf<String?>(null) }
    fun applyExportIsolationEvent(event: RaftFilePreviewExportIsolationEvent) {
        val next =
            reduceRaftFilePreviewExportIsolationState(
                state =
                    RaftFilePreviewExportIsolationState(
                        downloadStatus = downloadStatus,
                        downloadProgress = downloadProgress,
                        activeDownloadId = activeDownloadId,
                        exportInProgress = exportInProgress
                    ),
                event = event
            )
        downloadStatus = next.downloadStatus
        downloadProgress = next.downloadProgress
        activeDownloadId = next.activeDownloadId
        exportInProgress = next.exportInProgress
    }
    var publicDownloadState by remember(payload.source, payload.attachmentId, payload.path) {
        mutableStateOf<RaftFilePreviewPublicDownloadState>(
            if (supportsPublicDownloadReadback) {
                RaftFilePreviewPublicDownloadState.Checking
            } else {
                RaftFilePreviewPublicDownloadState.NotDownloaded
            }
        )
    }
    var activePublicDownloadQuery by remember {
        mutableStateOf<RaftFilePreviewPublicDownloadQuery?>(null)
    }
    var observedPublicDownloadQuery by remember {
        mutableStateOf<RaftFilePreviewPublicDownloadQuery?>(null)
    }
    var attachmentCacheAttemptToken by remember(payload.source, payload.attachmentId, payload.path) { mutableStateOf<String?>(null) }
    val downloadProgressMailbox = remember(payload.source, payload.attachmentId, payload.path) {
        RaftFilePreviewProgressMailbox()
    }
    val unableToSendComment = stringResource(Res.string.file_preview_error_send_comment)
    val commentDraftSaveFailed = stringResource(Res.string.thread_comments_save_draft_failed)
    val commentDraftDeleteFailed = stringResource(Res.string.thread_comments_delete_draft_failed)
    val commentDraftDeleted = stringResource(Res.string.thread_comments_draft_deleted)
    val commentDraftUndo = stringResource(Res.string.common_undo)
    val commentImagesOnly = stringResource(Res.string.thread_comments_images_only)
    val commentTooManyImages = stringResource(Res.string.thread_comments_too_many_images, AttachmentCommentComposerMaxImages)
    val commentImageUploadFailed = stringResource(Res.string.thread_composer_attachment_upload_failed)
    val attachmentFallback = stringResource(Res.string.file_preview_fallback_attachment)
    val actionTerms = raftFilePreviewLocalizedActionTerms()
    val downloadStopped = stringResource(Res.string.file_preview_download_stopped)
    val downloadFailed = stringResource(Res.string.file_preview_download_failed)
    val downloadFailedNamedTemplate =
        stringResource(Res.string.message_attachment_download_failed, RaftSavedToFolderPlaceholder)
    val retryDownloadLabel = stringResource(Res.string.message_attachment_download_retry)
    val downloadSaved = stringResource(Res.string.file_preview_download_saved)
    val privateDownloadSaved = stringResource(Res.string.file_preview_private_download_saved)
    val fileExportSaved = stringResource(Res.string.file_preview_export_saved)
    val fileExportFailed = stringResource(Res.string.file_preview_export_failed)
    val savedFileTerms =
        RaftFilePreviewSavedFileTerms(
            showInFinder = stringResource(Res.string.file_preview_action_show_in_finder),
            showInFolder = stringResource(Res.string.file_preview_action_show_in_folder),
            savedToFolder = stringResource(Res.string.file_preview_saved_to_folder, RaftSavedToFolderPlaceholder),
        )
    val unableToDownloadAttachment = stringResource(Res.string.file_preview_error_download_attachment)
    val noAppCanOpenFile = stringResource(Res.string.file_preview_error_no_app)
    val storageUnavailable = stringResource(Res.string.file_preview_error_storage_unavailable)
    val unableToOpenAttachment = stringResource(Res.string.file_preview_error_open_attachment)
    val downloadedFileDeleted = stringResource(Res.string.file_preview_download_deleted)
    val copiedLabel = stringResource(Res.string.common_copied)
    val viewerImageEditUnavailableLabel = stringResource(Res.string.common_error)
    val unableToDeleteDownload = stringResource(Res.string.file_preview_error_delete_download)
    val attachmentOpenResultTerms =
        RaftAttachmentOpenResultTerms(
            downloadStopped = downloadStopped,
            unableToDownloadAttachment = unableToDownloadAttachment,
            noAppCanOpenFile = noAppCanOpenFile,
            storageUnavailable = storageUnavailable,
            downloadFailed = downloadFailed,
            unableToOpenAttachment = unableToOpenAttachment
        )
    val imageEditorLoading = stringResource(Res.string.file_preview_error_editor_loading)
    val composerImageCompressionFailed =
        stringResource(Res.string.thread_error_reason_attachment_image_compression_failed)
    val composerImageHandoffFailed = stringResource(Res.string.thread_error_attachment_upload)
    val imageEditorExportFailed = stringResource(Res.string.file_preview_error_editor_export)
    val imageSavedToPhotos = stringResource(Res.string.thread_image_preview_saved_to_photos)
    val imagePhotosPermissionDenied = stringResource(Res.string.thread_image_preview_photos_permission_denied)
    val imagePhotosPermissionRestricted = stringResource(Res.string.thread_image_preview_photos_permission_restricted)
    val imagePhotosUnsupported = stringResource(Res.string.thread_image_preview_photos_unsupported)
    val imagePhotosSaveFailed = stringResource(Res.string.thread_image_preview_photos_save_failed)
    val truncatedPreviewHint = stringResource(Res.string.file_preview_truncated_open_with_hint)
    val attachmentCacheId = payload.attachmentCacheId()
    val attachmentCacheFileName = payload.attachmentCacheFileName()
    val visibleExternalOperationIdentity =
        attachmentOwner?.let { owner ->
            RaftFilePreviewExternalOperationIdentity(
                source = payload.source,
                attachmentId = payload.attachmentId,
                path = payload.path,
                owner = owner
            )
        }
    fun cancelActiveOpenOperation() {
        val target = activeOpenCancelTarget.value ?: return
        activeOpenCancelTarget.value = null
        bridge.attachmentDownloadControlDetached(
            downloadId = raftAttachmentHostDownloadId(target.operation.owner, target.downloadId),
            owner = target.operation.owner,
            expectedAttemptToken = target.attemptToken,
            expectedRecordVersion = target.recordVersion,
            action = "stop"
        )
    }
    LaunchedEffect(visibleExternalOperationIdentity) {
        if (
            raftFilePreviewShouldRetireExternalOperation(
                active = activeExternalOperationIdentity,
                visible = visibleExternalOperationIdentity
            )
        ) {
            cancelActiveOpenOperation()
            val retiringJob = activeExternalOperationJob.value
            activeAttachmentOperation = null
            activeExportOperation = null
            applyExportIsolationEvent(RaftFilePreviewExportIsolationEvent.Cancelled)
            activeExternalOperationIdentity = null
            activeExternalOperationJob.value = null
            activeDownloadId = null
            downloadProgress = null
            downloadStatus = "idle"
            downloadMessage = ""
            externalOperation = null
            retiringJob?.cancel()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            cancelActiveOpenOperation()
            val retiringJob = activeExternalOperationJob.value
            activeAttachmentOperation = null
            activeExportOperation = null
            applyExportIsolationEvent(RaftFilePreviewExportIsolationEvent.Cancelled)
            activeExternalOperationIdentity = null
            activeExternalOperationJob.value = null
            retiringJob?.cancel()
        }
    }
    DisposableEffect(downloadProgressMailbox) {
        onDispose { downloadProgressMailbox.close() }
    }
    LaunchedEffect(downloadProgressMailbox) {
        while (true) {
            val event = downloadProgressMailbox.nextOrNull() ?: break
            val operation = event.operation
            val progress = event.progress
            if (!attachmentOperationCommitAllowed(operation, activeAttachmentOperation?.operationId.orEmpty())) continue
            val expectedDownloadId = activeDownloadId ?: continue
            if (progress.downloadedBytes > 0L && firstBridgeDownloadId != expectedDownloadId) {
                firstBridgeDownloadId = expectedDownloadId
                bridge.log(
                    "file_preview_download phase=first_bridge downloadIdHash=${expectedDownloadId.hashCode().toString(16)} " +
                        "sequence=${progress.sequence} downloadedBytes=${progress.downloadedBytes} " +
                        "elapsedMs=${activeDownloadStartedAt?.elapsedNow()?.inWholeMilliseconds ?: -1L}"
                )
            }
            downloadProgress =
                raftFilePreviewReducePageProgress(
                    current = downloadProgress,
                    incoming = progress,
                    owner = operation.owner,
                    activeDownloadId = expectedDownloadId
                )
            attachmentCacheAttemptToken = progress.attemptToken.takeIf(String::isNotBlank)
            val currentCancelTarget = activeOpenCancelTarget.value
            if (currentCancelTarget != null && currentCancelTarget.operation.operationId == operation.operationId) {
                activeOpenCancelTarget.value =
                    currentCancelTarget.copy(
                        attemptToken =
                            downloadProgress?.attemptToken?.takeIf(String::isNotBlank)
                                ?: currentCancelTarget.attemptToken,
                        recordVersion = downloadProgress?.recordVersion ?: currentCancelTarget.recordVersion
                    )
            }
        }
    }
    LaunchedEffect(downloadProgress?.downloadId, downloadProgress?.downloadedBytes) {
        val progress = downloadProgress ?: return@LaunchedEffect
        if (progress.downloadedBytes <= 0L || firstRenderedDownloadId == progress.downloadId) return@LaunchedEffect
        withFrameNanos { _ -> }
        firstRenderedDownloadId = progress.downloadId
        bridge.log(
            "file_preview_download phase=first_render downloadIdHash=${progress.downloadId.hashCode().toString(16)} " +
                "sequence=${progress.sequence} downloadedBytes=${progress.downloadedBytes} " +
                "elapsedMs=${activeDownloadStartedAt?.elapsedNow()?.inWholeMilliseconds ?: -1L}"
        )
    }
    // Download centre row of this attachment (selector: only this row recomposes the page).
    val downloadCenter = RaftDownloadCenterProcess.center
    val centerEntryId =
        attachmentOwner?.let { owner ->
            raftDownloadCenterEntryId(owner.principalKey.value, attachmentCacheId, attachmentCacheFileName)
        }
    val centerEntry by remember(centerEntryId) {
        centerEntryId?.let(downloadCenter::entry) ?: flowOf(null)
    }.collectAsState(initial = null)
    // Compose 版: where the save panel put this attachment, to show it in Finder or open it.
    val savedFileHost = remember { raftPlatformSavedFileHost() }
    // Bumped when a saved file turns out to be gone, so the page offers Download again.
    var savedFileRecheck by remember(centerEntryId) { mutableStateOf(0) }
    // A download this page did not start (or started before it was reopened) is still running
    // in the centre: show its progress and controls instead of a second Download button.
    val centerOwnsActiveDownload =
        centerEntry?.status?.isActive == true && activeAttachmentOperation == null && downloadStatus == "idle"
    fun setAttachmentCommentsState(next: ThreadAttachmentCommentsDialogState) {
        attachmentCommentsState =
            attachmentCommentsState
                ?.takeIf { current -> current.attachment.id == next.attachment.id }
                ?.let { next }
    }
    fun loadAttachmentComments(state: ThreadAttachmentCommentsDialogState) {
        coroutineScope.launch {
            val operationScope =
                remoteOperationScope?.takeIf { remoteAuthorityCurrent }
                    ?: run {
                        payload = payload.withFilePreviewAuthorityRejected()
                        attachmentCommentsState = null
                        return@launch
                    }
            val authorityResult =
                operationScope.runThreadApi(
                    diagnosticsLogger = { message -> bridge.log("file_preview_thread_api $message") }
                ) { threadApi ->
                    threadApi.attachmentComments(state.attachment.id)
                }
            val next =
                when (val result = (authorityResult as? DataResult.Content)?.data) {
                    is ThreadApiResult.Success ->
                        state.copy(
                            status = "loaded",
                            page = result.data,
                            sending = false,
                            resolvingCommentIds = emptySet()
                        ).clearAttachmentCommentsError()
                    is ThreadApiResult.Failure -> {
                        val failure = result.toThreadAttachmentCommentsFailureProjection()
                        state.copy(
                            status = "error",
                            sending = false,
                            resolvingCommentIds = emptySet()
                        ).withAttachmentCommentsError(
                            errorCode = failure.errorCode,
                            serverMessage = failure.serverMessage,
                            traceId = failure.traceId
                        )
                    }
                    null -> {
                        payload = payload.withFilePreviewAuthorityRejected()
                        attachmentCommentsState = null
                        return@launch
                    }
                }
            setAttachmentCommentsState(next)
        }
    }
    // A video's comment drafts and the box's images (slock#19524 / #19510, RaftAttachmentCommentDrafts.kt).
    val latestCommentDraftsOperationScope = rememberUpdatedState(remoteOperationScope?.takeIf { remoteAuthorityCurrent })
    val latestCommentsPosted =
        rememberUpdatedState<() -> Unit> {
            attachmentCommentsState?.let { current ->
                val loading = current.copy(status = "loading").clearAttachmentCommentsError()
                attachmentCommentsState = loading
                loadAttachmentComments(loading)
            }
        }
    val commentDrafts =
        remember(payload.attachmentId) {
            val draftsAttachmentId = payload.attachmentId
            RaftAttachmentCommentDraftsController(
                attachmentId = draftsAttachmentId,
                scope = coroutineScope,
                gateway =
                    RaftFilePreviewCommentDraftsGateway(
                        attachmentId = draftsAttachmentId,
                        operationScope = { latestCommentDraftsOperationScope.value },
                        log = { message -> bridge.log("file_preview_thread_api $message") },
                    ),
                readBox = { attachmentCommentsState?.takeIf { it.attachment.id == draftsAttachmentId } },
                writeBox = { next ->
                    attachmentCommentsState =
                        attachmentCommentsState?.takeIf { it.attachment.id == draftsAttachmentId }?.let { next }
                },
                onCommentsPosted = { latestCommentsPosted.value() },
                notify = { notice ->
                    when (notice) {
                        is RaftAttachmentCommentDraftNotice.SaveFailed -> bridge.toast(notice.serverMessage ?: commentDraftSaveFailed)
                        RaftAttachmentCommentDraftNotice.DeleteFailed -> bridge.toast(commentDraftDeleteFailed)
                        is RaftAttachmentCommentDraftNotice.Deleted ->
                            notice.undo?.let { undo ->
                                bridge.toastWithAction(commentDraftDeleted, actionLabel = commentDraftUndo, onAction = undo)
                            } ?: bridge.toast(commentDraftDeleted)
                    }
                },
            )
        }
    // Drafts are a video's (web `drafts={videoComments ? drafts : undefined}`). The drafts read runs
    // for any attachment with comments, though: it tells a server with comment drafts and images
    // (slock#19516 / #19510, the same release) from an older one, which ignores a comment's images.
    val videoCommentDraftsEnabled = payload.supportsAttachmentComments() && payload.supportsVideoTimestampComments()
    val commentDraftsProbeEnabled = payload.supportsAttachmentComments()
    LaunchedEffect(commentDrafts, commentDraftsProbeEnabled) {
        if (commentDraftsProbeEnabled) commentDrafts.start()
    }
    // Not the comments' thread (`page.threadChannelId`): for a file in a channel that is the thread
    // under its message, another conversation, and the server refuses its images (slock#19609).
    fun commentImageChannelId(): String? = payload.commentImageChannelId.trim().takeIf { it.isNotBlank() }
    /** Uploads one picked image to [channelId]; its id, or null when it failed (the tile says so). */
    suspend fun uploadCommentImage(channelId: String, file: PlatformFile, localId: String, attachmentId: String): String? {
        val operationScope = remoteOperationScope?.takeIf { remoteAuthorityCurrent }
        val uploaded: DataResult<AttachmentUploadResult>? =
            operationScope?.run<AttachmentUploadResult> { networkClient ->
                val response =
                    networkClient.uploadAttachments(
                        priority = DataRequestPriority.Foreground,
                        channelId = ChannelId(channelId),
                        files =
                            listOf(
                                MultipartFile(
                                    name = "files",
                                    fileName = file.fileName,
                                    mimeType = file.mimeType ?: "application/octet-stream",
                                    bytes = file.bytes,
                                    fileRef = file.fileRef,
                                    sizeBytes = file.sizeBytes,
                                )
                            ),
                    )
                val parsed =
                    if (response.isSuccessful) {
                        runCatching { parseSharedAttachmentUploadResult(response.bodyText.orEmpty()) }.getOrNull()
                    } else {
                        null
                    }
                if (parsed != null) {
                    DataResult.Content(parsed)
                } else {
                    DataResult.Error(ScreenError(code = "http_${response.code}", retryable = true, traceId = response.traceId))
                }
            }
        val uploadedId = (uploaded as? DataResult.Content)?.data?.attachments?.firstOrNull()?.id?.value?.takeIf { it.isNotBlank() }
        bridge.log("file_preview_comment_image_upload status=${if (uploadedId != null) "ok" else "failed"} attachment=${attachmentId.take(8)}")
        if (uploadedId != null) {
            // The box and the posted comment show this device's own copy, as a sent message's image.
            file.fileRef?.takeIf { it.isNotBlank() }?.let { ref ->
                build.raft.app.image.RaftSentAttachmentLocalImages.registry.register(
                    listOf(
                        build.raft.app.image.RaftSentAttachmentLocalSource(
                            attachmentId = uploadedId,
                            fileRef = ref,
                            mimeType = file.mimeType,
                            sizeBytes = file.sizeBytes ?: 0L,
                        )
                    )
                )
            }
        } else {
            bridge.toast(commentImageUploadFailed)
        }
        attachmentCommentsState =
            attachmentCommentsState?.takeIf { it.attachment.id == attachmentId }?.let { current ->
                current.copy(
                    composerImages =
                        current.composerImages.map { image ->
                            if (image.localId == localId) image.copy(attachmentId = uploadedId, failed = uploadedId == null) else image
                        }
                )
            }
        return uploadedId
    }
    /** The box's Add image (web ComposerAttachButtons): pick images, up to 4, each uploading at once. */
    fun addCommentImages() {
        val current = attachmentCommentsState ?: return
        val channelId = commentImageChannelId() ?: return
        val attachmentId = current.attachment.id
        coroutineScope.launch {
            val response =
                bridge.threadAttachmentUpload(
                    channelId = AttachmentCommentImagePickerChannel,
                    imageOnly = true,
                    compressImages = true,
                )
            val code = response?.optInt("code", 0) ?: 0
            if (code == 204) return@launch
            if (code !in 200..299) {
                bridge.toast(commentImageUploadFailed)
                return@launch
            }
            val box = attachmentCommentsState?.takeIf { it.attachment.id == attachmentId } ?: return@launch
            val admission = admitAttachmentCommentImages(parseSharedThreadPickedPlatformFiles(response), box.composerImages.size)
            if (admission.notImages > 0) bridge.toast(commentImagesOnly)
            if (admission.overLimit > 0) bridge.toast(commentTooManyImages)
            if (admission.admitted.isEmpty()) return@launch
            val added =
                admission.admitted.map { file ->
                    file to
                        ThreadAttachmentCommentComposerImage(
                            localId = "comment-image-${Random.nextLong().toULong().toString(36)}",
                            name = file.fileName,
                            mimeType = file.mimeType.orEmpty(),
                        )
                }
            attachmentCommentsState = box.copy(composerImages = box.composerImages + added.map { it.second }).clearAttachmentCommentsError()
            added.forEach { (file, image) ->
                commentDrafts.trackUpload(
                    image.localId,
                    coroutineScope.async { uploadCommentImage(channelId, file, image.localId, attachmentId) },
                )
            }
        }
    }
    fun removeCommentImage(localId: String) {
        commentDrafts.forgetUpload(localId)
        attachmentCommentsState =
            attachmentCommentsState?.let { current ->
                current.copy(composerImages = current.composerImages.filterNot { it.localId == localId })
            }
    }
    fun closeAttachmentComments() {
        if (videoCommentDraftsEnabled) attachmentCommentsState?.let(commentDrafts::closeBox)
        attachmentCommentsState = null
    }
    fun openAttachmentComments() {
        if (!payload.supportsAttachmentComments()) return
        val opened =
            ThreadAttachmentCommentsDialogState(
                attachment =
                    RaftThreadAttachmentItem(
                        id = payload.attachmentId,
                        name = payload.externalFileName.ifBlank { payload.name.ifBlank { attachmentFallback } },
                        mimeType = payload.externalMimeType
                    ),
                status = "loading",
                pendingAnchorLabel = payload.externalFileName.ifBlank { payload.name.ifBlank { attachmentFallback } }
            )
        // Words a closed box could not keep as a draft are back in it.
        val state =
            commentDrafts.takeLeftover()?.let { left ->
                opened.copy(
                    draft = left.draft,
                    composerImages = left.composerImages,
                    pendingAnchor = left.pendingAnchor,
                    pendingAnchorLabel = left.pendingAnchorLabel,
                )
            } ?: opened
        attachmentCommentsState = state
        loadAttachmentComments(state)
        if (commentDrafts.drafts?.loadFailed == true) commentDrafts.reload()
    }
    fun reloadAttachmentComments() {
        val current = attachmentCommentsState ?: return
        val loading = current.copy(status = "loading").clearAttachmentCommentsError()
        attachmentCommentsState = loading
        loadAttachmentComments(loading)
    }
    fun sendAttachmentComment() {
        // A draft back in the box: it goes, with the box's words as they are now.
        if (commentDrafts.drafts?.editingId != null) {
            commentDrafts.sendEdited()
            return
        }
        val current = attachmentCommentsState ?: return
        if (!current.canSendBox || current.sending) return
        val body = current.boxContent()
        val imageIds = current.readyImageIds
        attachmentCommentsState = current.copy(sending = true).clearAttachmentCommentsError()
        coroutineScope.launch {
            val operationScope =
                remoteOperationScope?.takeIf { remoteAuthorityCurrent }
                    ?: run {
                        payload = payload.withFilePreviewAuthorityRejected()
                        attachmentCommentsState = null
                        return@launch
                    }
            val authorityResult =
                operationScope.runThreadApi(
                    diagnosticsLogger = { message -> bridge.log("file_preview_thread_api $message") }
                ) { threadApi ->
                    // The anchor is read from the state at send time: a timestamp attached just
                    // before the tap rides along (web #3960).
                    threadApi.sendAttachmentCommentWithImages(current.attachment.id, body, current.pendingAnchor, imageIds)
                }
            when (val result = (authorityResult as? DataResult.Content)?.data) {
                is ThreadApiResult.Success -> {
                    val loading =
                        current.withAttachmentCommentDraftProjection("").copy(
                            status = "loading",
                            sending = false,
                            pendingQuoteLabel = null,
                            composerImages = emptyList(),
                        ).afterAnchoredCommentAccepted().clearAttachmentCommentsError()
                    attachmentCommentsState = loading
                    loadAttachmentComments(loading)
                }
                is ThreadApiResult.Failure -> {
                    val failure = result.toThreadAttachmentCommentsFailureProjection()
                    attachmentCommentsState =
                        attachmentCommentsState
                            ?.takeIf { it.attachment.id == current.attachment.id }
                            ?.copy(sending = false)
                            ?.withAttachmentCommentsError(
                                errorCode = failure.errorCode,
                                serverMessage = failure.serverMessage,
                                traceId = failure.traceId
                            )
                    val commentFailureError =
                        if (result.code <= 0) {
                            ScreenError(
                                code = failure.errorCode.takeUnless { it == "http_${result.code}" } ?: "network_unavailable",
                                retryable = true,
                                traceId = failure.traceId,
                            )
                        } else {
                            ScreenError(
                                code = "http_${result.code}",
                                retryable = result.code >= 500 || result.code == 429,
                                serverCode = failure.errorCode.takeUnless { it == "http_${result.code}" },
                                serverMessage = failure.serverMessage,
                                traceId = failure.traceId,
                            )
                        }
                    bridge.errorToast(unableToSendComment, commentFailureError)
                }
                null -> {
                    payload = payload.withFilePreviewAuthorityRejected()
                    attachmentCommentsState = null
                }
            }
        }
    }
    /**
     * Resolves [target]'s full-size URL under the gallery's in-flight bound. [preload] marks a
     * neighbour fetched ahead of a swipe: it yields its slot to the shown image and, on failure,
     * leaves the shown payload alone.
     */
    fun startImageGalleryResolution(target: RaftFilePreviewPayload, preload: Boolean) {
        // Checked before claiming a slot, so a missing scope cannot leave a request "in flight" forever.
        val resolutionOperationScope = remoteOperationScope ?: return
        val start = imageGalleryResolutionState.beginResolution(target, preload)
        imageGalleryResolutionState = start.state
        val requestPayload = start.requestPayload ?: return
        start.cancelAttachmentId?.let { attachmentId ->
            imageGalleryResolutionJobs.remove(attachmentId)?.cancel()
            bridge.log(
                "file_preview_image_resolve status=cancelled attachment=${attachmentId.take(8)} reason=concurrency_limit"
            )
        }
        bridge.log(
            "file_preview_image_resolve status=start attachment=${requestPayload.attachmentId.take(8)} preload=$preload " +
                "kind=${requestPayload.kind} thumbnail=${requestPayload.currentImageThumbnailUrl()?.let(::binaryDownloadUrlDiagnostics) ?: "none"}"
        )
        val resolutionJob = coroutineScope.launch(start = CoroutineStart.LAZY) {
            try {
                val loadResult =
                    resolutionOperationScope.loadPreview(
                        payload = requestPayload,
                        // Neighbour preloads wait behind on-screen work; the shown image does not.
                        priority = raftFilePreviewImageResolutionPriority(preload),
                        authStore = authStore,
                        truncatedPreviewHint = truncatedPreviewHint,
                        errorStrings = errorStrings,
                        diagnosticsLogger = { message -> bridge.log("file_preview_thread_api $message") },
                        memberWarningLogger = { message -> bridge.log("file_preview_member_warning $message") },
                        memberLogger = { message -> bridge.log("file_preview_member $message") }
                    )
                val nextPayload =
                    (loadResult as? DataResult.Content)?.data
                        ?: run {
                            // A neighbour preload never replaces the shown payload.
                            if (!preload) {
                                payload = requestPayload.withFilePreviewAuthorityRejected()
                            }
                            return@launch
                        }
                if (
                    !imageGalleryResolutionJobs.ownsImageGalleryResolution(
                        requestPayload.attachmentId,
                        currentCoroutineContext()[Job]
                    )
                ) {
                    return@launch
                }
                imageGalleryResolutionState =
                    imageGalleryResolutionState.completeResolution(
                        requestPayload = requestPayload,
                        resolvedPayload = nextPayload
                    )
                val visiblePayload = payload.withResolvedImageGalleryPayload(nextPayload)
                if (visiblePayload != null) {
                    payload = visiblePayload
                }
                bridge.log(
                    "file_preview_image_resolve status=committed attachment=${nextPayload.attachmentId.take(8)} " +
                        "visible=${visiblePayload != null} cached=${nextPayload.hasResolvedRemoteImageComparedTo(requestPayload)} " +
                        "kind=${nextPayload.kind} error=${nextPayload.error ?: "none"} " +
                        "primary=${nextPayload.imageUrl?.let(::binaryDownloadUrlDiagnostics) ?: "none"} " +
                        "fallback=${nextPayload.currentImageThumbnailUrl()?.let(::binaryDownloadUrlDiagnostics) ?: "none"}"
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                if (
                    !imageGalleryResolutionJobs.ownsImageGalleryResolution(
                        requestPayload.attachmentId,
                        currentCoroutineContext()[Job]
                    )
                ) {
                    return@launch
                }
                val failedPayload = requestPayload.imageGalleryResolutionFailurePayload()
                payload.withResolvedImageGalleryPayload(failedPayload)?.let { visiblePayload ->
                    payload = visiblePayload
                }
                bridge.log(
                    "file_preview_image_resolve status=failed attachment=${requestPayload.attachmentId.take(8)} " +
                        "type=${throwable::class.simpleName ?: "unknown"}"
                )
            } finally {
                val currentJob = currentCoroutineContext()[Job]
                if (imageGalleryResolutionJobs.ownsImageGalleryResolution(requestPayload.attachmentId, currentJob)) {
                    imageGalleryResolutionJobs.remove(requestPayload.attachmentId)
                    imageGalleryResolutionState =
                        imageGalleryResolutionState.finishResolution(requestPayload.attachmentId)
                }
            }
        }
        imageGalleryResolutionJobs[requestPayload.attachmentId] = resolutionJob
        resolutionJob.start()
    }
    // Neighbour preload: resolve the previous and next images' full-size URLs once the shown image
    // has its own request (or is resolved), so a swipe lands on the full image; the keep-alive
    // painters below then fetch those URLs. Re-run as slots free up, since a preload only takes a
    // free slot and never cancels the shown image's request.
    LaunchedEffect(
        payload.attachmentId,
        payload.imageGalleryIndex,
        payload.kind,
        imageGalleryResolutionState.inFlightAttachmentIds,
        imageGalleryResolutionState.resolvedPayloadByAttachmentId.keys,
        remoteAuthorityCurrent,
        remoteOperationScope
    ) {
        if (!remoteAuthorityCurrent || remoteOperationScope == null) return@LaunchedEffect
        payload.imageGalleryPreloadPayloads(imageGalleryResolutionState).forEach { neighbour ->
            startImageGalleryResolution(neighbour, preload = true)
        }
    }
    var bypassedLocalMediaUris by remember(payload.attachmentId) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(
        payload.source,
        payload.attachmentId,
        payload.agentId,
        payload.path,
        payload.kind,
        bypassedLocalMediaUris,
        remoteAuthorityCurrent,
        remoteOperationScope
    ) {
        if (
            payload.source == RaftFilePreviewSourceThreadAttachment ||
            payload.source == RaftFilePreviewSourceAgentWorkspace
        ) {
            if (!remoteAuthorityCurrent) {
                payload = payload.withFilePreviewAuthorityRejected()
                return@LaunchedEffect
            }
            if (remoteOperationScope == null) {
                payload = payload.withFilePreviewAuthorityRejected()
                return@LaunchedEffect
            }
        }
        payload.resolveLocalThreadMediaPreviewIfAvailable(
            bridge = bridge,
            owner = attachmentOwner,
            bypassedLocalUris = bypassedLocalMediaUris,
        )?.let { localPayload ->
            if (!localPayload.audioOnly) {
                build.raft.app.data.raftLogAttachmentUrlVariant(
                    attachmentId = localPayload.attachmentId,
                    requested = build.raft.app.data.ATTACHMENT_URL_VARIANT_PLAYBACK,
                    served = "local",
                )
            }
            payload = localPayload
            return@LaunchedEffect
        }
        if (payload.isPendingThreadImageGalleryResolution()) {
            imageGalleryResolutionState.resolvedPayloadByAttachmentId[payload.attachmentId]
                ?.let(payload::withResolvedImageGalleryPayload)
                ?.let { cachedPayload ->
                    payload = cachedPayload
                    return@LaunchedEffect
                }
            startImageGalleryResolution(payload, preload = false)
            return@LaunchedEffect
        }
        if (
            payload.source == RaftFilePreviewSourceThreadAttachment &&
            payload.kind == "loading" &&
            payload.requestedKind == "image"
        ) {
            bridge.log(
                "file_preview_image_resolve status=start attachment=${payload.attachmentId.take(8)} " +
                    "kind=${payload.kind} thumbnail=${payload.currentImageThumbnailUrl()?.let(::binaryDownloadUrlDiagnostics) ?: "none"}"
            )
        }
        val nextPayload =
            when (payload.source) {
                RaftFilePreviewSourceThreadAttachment,
                RaftFilePreviewSourceAgentWorkspace -> {
                    val scope = remoteOperationScope ?: return@LaunchedEffect
                    when (
                        val result =
                            scope.loadPreview(
                                payload = payload,
                                // The file the user tapped: same lane as the gallery's shown image.
                                priority = raftFilePreviewImageResolutionPriority(preload = false),
                                authStore = authStore,
                                truncatedPreviewHint = truncatedPreviewHint,
                                errorStrings = errorStrings,
                                diagnosticsLogger = { message -> bridge.log("file_preview_thread_api $message") },
                                memberWarningLogger = { message -> bridge.log("file_preview_member_warning $message") },
                                memberLogger = { message -> bridge.log("file_preview_member $message") }
                            )
                    ) {
                        is DataResult.Content -> result.data
                        else -> payload.withFilePreviewAuthorityRejected()
                    }
                }
                else -> null
            }
        if (nextPayload != null) {
            payload = nextPayload
            if (nextPayload.source == RaftFilePreviewSourceThreadAttachment && nextPayload.requestedKind == "image") {
                bridge.log(
                    "file_preview_image_resolve status=committed attachment=${nextPayload.attachmentId.take(8)} " +
                        "kind=${nextPayload.kind} error=${nextPayload.error ?: "none"} " +
                        "primary=${nextPayload.imageUrl?.let(::binaryDownloadUrlDiagnostics) ?: "none"} " +
                        "fallback=${nextPayload.currentImageThumbnailUrl()?.let(::binaryDownloadUrlDiagnostics) ?: "none"}"
                )
            }
        }
    }
    LaunchedEffect(payload.commentsInitiallyOpen, payload.attachmentId, payload.source) {
        if (payload.commentsInitiallyOpen && attachmentCommentsState == null) {
            openAttachmentComments()
        }
    }
    val previewImageDecodeTracker =
        remember(payload.attachmentId, payload.imageUrl) {
            RaftFilePreviewImageDecodeTracker()
        }
    LaunchedEffect(payload.kind, payload.requestedKind, payload.attachmentId, payload.imageUrl) {
        if (payload.shouldRenderImagePreview()) {
            bridge.log(
                "file_preview_image_render attachment=${payload.attachmentId.take(8)} kind=${payload.kind} " +
                    "primary=${payload.imageUrl?.let(::binaryDownloadUrlDiagnostics) ?: "none"} " +
                    "fallback=${payload.currentImageThumbnailUrl()?.let(::binaryDownloadUrlDiagnostics) ?: "none"}"
            )
        }
    }
    val canOpenWith = canOpenPayloadWithExternalViewer(payload)
    val canOpenComments = payload.supportsAttachmentComments()
    val photosActionState =
        raftFilePreviewPhotosActionState(
            supported = raftPlatformSupportsSaveImageToPhotos(),
            eligible = payload.supportsSaveToPhotos(),
            operation = externalOperation,
            status = downloadStatus
        )
    val publicDownloadQuery =
        attachmentOwner
            ?.takeIf { canOpenWith && supportsPublicDownloadReadback }
            ?.let { owner ->
                RaftFilePreviewPublicDownloadQuery(
                    attachmentId = attachmentCacheId,
                    fileName = attachmentCacheFileName,
                    owner = owner,
                    mimeType = payload.externalMimeType
                )
            }
    suspend fun refreshPublicDownloadState(
        query: RaftFilePreviewPublicDownloadQuery
    ): RaftFilePreviewPublicDownloadObservation? {
        val observation = publicDownloadRepository.inspect(query)
        if (!ProcessAttachmentAuthScopes.allows(query.owner)) return null
        val committed =
            raftFilePreviewCommitPublicDownloadObservation(
                request = query,
                current = activePublicDownloadQuery,
                observation = observation
            ) ?: return null
        publicDownloadState = committed.state
        observedPublicDownloadQuery = query
        attachmentCacheAttemptToken = committed.attemptToken
        if (committed.state is RaftFilePreviewPublicDownloadState.Downloaded) {
            payload = payload.upgradeVideoToLocalDownloadIfAvailable(bridge, query.owner, bypassedLocalMediaUris)
        }
        return committed
    }
    LaunchedEffect(publicDownloadQuery) {
        activePublicDownloadQuery = publicDownloadQuery
        attachmentCacheAttemptToken = null
        if (publicDownloadQuery == null) {
            publicDownloadState = RaftFilePreviewPublicDownloadState.NotDownloaded
            observedPublicDownloadQuery = null
            return@LaunchedEffect
        }
        publicDownloadState = RaftFilePreviewPublicDownloadState.Checking
        observedPublicDownloadQuery = null
        refreshPublicDownloadState(publicDownloadQuery)
    }
    val visiblePublicDownloadState =
        raftFilePreviewVisiblePublicDownloadState(
            current = publicDownloadQuery,
            observedFor = observedPublicDownloadQuery,
            observedState = publicDownloadState
        )
    var centerObservedActive by remember(centerEntryId) { mutableStateOf(false) }
    LaunchedEffect(centerEntryId, centerEntry?.status) {
        val status = centerEntry?.status ?: return@LaunchedEffect
        if (status.isActive) {
            if (!centerObservedActive) centerObservedActive = true
        } else if (centerObservedActive) {
            centerObservedActive = false
            // A centre-owned download finished while this page was open: re-read the
            // committed copy so Open/Install replaces Download.
            if (status == RaftDownloadStatus.Completed) {
                publicDownloadQuery?.let { refreshPublicDownloadState(it) }
                payload = payload.upgradeVideoToLocalDownloadIfAvailable(bridge, attachmentOwner, bypassedLocalMediaUris)
            }
        }
    }
    suspend fun resolveRemoteExternalUrlResult(
        currentPayload: RaftFilePreviewPayload
    ): DataResult<String?>? {
        if (
            currentPayload.source != RaftFilePreviewSourceThreadAttachment ||
            currentPayload.attachmentId.isBlank()
        ) {
            return null
        }
        val operationScope = remoteOperationScope?.takeIf { remoteAuthorityCurrent } ?: return null
        return operationScope.resolveExternalUrl(
            payload = currentPayload,
            diagnosticsLogger = { message -> bridge.log("file_preview_thread_api $message") }
        )
    }

    suspend fun resolveRemoteExternalUrl(
        currentPayload: RaftFilePreviewPayload
    ): String? = (resolveRemoteExternalUrlResult(currentPayload) as? DataResult.Content)?.data

    /**
     * task #319: a private staging copy may already exist for an attachment the user
     * already opened/downloaded. Probe the cache before resolving a fresh signed URL —
     * on a hit the caller can open the local file directly and skip the
     * `attachments/{id}/url` round-trip (and the no-op download flow it used to spin up).
     * Returns a `file://` URL for the cached file, or null when there is no usable
     * private copy (or the payload is not a thread attachment).
     */
    suspend fun raftFilePreviewPrivateCachedOpenUrl(
        payload: RaftFilePreviewPayload,
        owner: AttachmentOwnerLease
    ): String? {
        if (payload.source != RaftFilePreviewSourceThreadAttachment) return null
        val status =
            bridge.attachmentCacheStatus(
                attachmentId = payload.attachmentCacheId(),
                fileName = payload.attachmentCacheFileName(),
                owner = owner,
                mimeType = payload.externalMimeType
            ) ?: return null
        if (!status.optBoolean("privateCached", false)) return null
        val path = status.optString("privatePath").takeIf { it.isNotBlank() } ?: return null
        return raftAttachmentPathToFileUri(path) ?: "file://$path"
    }

    suspend fun openPayloadExternally(
        currentPayload: RaftFilePreviewPayload,
        policy: RaftFilePreviewExternalOpenPolicy,
        operation: AttachmentOperationToken,
        share: Boolean = false,
        onRemoteDownloadStarting: () -> Unit = {}
    ): String? {
        val downloadId = activeDownloadId ?: currentPayload.filePreviewDownloadId()
        // Probe the private open cache before showing download chrome or requesting a signed URL:
        // an already-cached PDF or previously shared attachment launches immediately (and offline)
        // without flashing the download progress overlay.
        if (!policy.requirePublicDownload && currentPayload.source == RaftFilePreviewSourceThreadAttachment) {
            val privateCachedUrl =
                raftFilePreviewPrivateCachedOpenUrl(
                    payload = currentPayload,
                    owner = operation.owner
                )
            if (privateCachedUrl != null) {
                val preProbeTarget = activeOpenCancelTarget.value
                if (preProbeTarget != null && preProbeTarget.operation.operationId == operation.operationId) {
                    if (preProbeTarget.stopRequested) return downloadStopped
                    activeOpenCancelTarget.value = preProbeTarget.copy(hostOpenStarted = true)
                }
                val cachedResult =
                    bridge.openAttachment(
                        url = privateCachedUrl,
                        attachmentId = currentPayload.attachmentCacheId(),
                        fileName = currentPayload.attachmentCacheFileName(),
                        owner = operation.owner,
                        mimeType = currentPayload.externalMimeType,
                        downloadId = downloadId,
                        requirePublicDownload = false,
                        share = share,
                        onProgress = null
                    )
                val cachedStatus = cachedResult?.optString("status").orEmpty()
                if (cachedStatus != "missing") {
                    if (!attachmentOperationCommitAllowed(operation, activeAttachmentOperation?.operationId.orEmpty())) return null
                    publicDownloadState = raftFilePreviewPublicDownloadStateAfterOpen(visiblePublicDownloadState, cachedResult)
                    observedPublicDownloadQuery = publicDownloadQuery
                    return when (cachedStatus) {
                        "opened", "", "install_permission_required", "install_via_files" -> {
                            if (cachedResult?.optBoolean("cached", false) == true) {
                                publicDownloadQuery?.let { refreshPublicDownloadState(it) }
                            }
                            activeDownloadId = null
                            null
                        }
                        "cancelled" -> {
                            activeDownloadId = null
                            raftAttachmentOpenResultMessage("cancelled", attachmentOpenResultTerms)
                        }
                        "save_cancelled" -> {
                            activeDownloadId = null
                            null
                        }
                        else -> {
                            activeDownloadId = null
                            raftAttachmentOpenResultMessage(cachedStatus, attachmentOpenResultTerms)
                                ?: unableToOpenAttachment
                        }
                    }
                }
                val postProbeTarget = activeOpenCancelTarget.value
                if (postProbeTarget != null && postProbeTarget.operation.operationId == operation.operationId) {
                    if (postProbeTarget.stopRequested) return downloadStopped
                    activeOpenCancelTarget.value = postProbeTarget.copy(hostOpenStarted = false)
                }
            }
            if (policy.trackProgress) {
                if (!attachmentOperationCommitAllowed(operation, activeAttachmentOperation?.operationId.orEmpty())) return null
                onRemoteDownloadStarting()
            }
        }
        val tracedResult =
            runRaftFilePreviewExternalOpenTraceFlow(
                policy = policy,
                resolveUrl = {
                    if (policy.requirePublicDownload) {
                        // Public-only open is identity/journal driven and must remain usable offline.
                        // Native code will fail closed before private materialization if readback misses.
                        currentPayload.externalUrl.orEmpty()
                    } else if (currentPayload.source == RaftFilePreviewSourceThreadAttachment) {
                        // A URL hydrated for rendering is not durable action authority. Resolve a
                        // fresh attachment URL inside the authenticated pre/post-operation fence.
                        resolveRemoteExternalUrl(currentPayload)
                    } else {
                        currentPayload.externalUrl?.takeIf { it.isNotBlank() }
                    }
                },
                onUrlResolved = { externalUrl ->
                    if (policy.trackProgress) {
                        activeDownloadId = downloadId
                        bridge.log(
                            "file_preview_download phase=url_resolved " +
                                "downloadIdHash=${downloadId.orEmpty().hashCode().toString(16)} " +
                                "elapsedMs=${activeDownloadStartedAt?.elapsedNow()?.inWholeMilliseconds ?: -1L} " +
                                binaryDownloadUrlDiagnostics(externalUrl)
                        )
                    }
                },
                openHost = { externalUrl ->
                    val preHostTarget = activeOpenCancelTarget.value
                    if (
                        preHostTarget != null &&
                        preHostTarget.operation.operationId == operation.operationId &&
                        preHostTarget.stopRequested
                    ) {
                        JSONObject().put("status", "cancelled")
                    } else {
                        if (preHostTarget != null && preHostTarget.operation.operationId == operation.operationId) {
                            activeOpenCancelTarget.value = preHostTarget.copy(hostOpenStarted = true)
                        }
                        bridge.openAttachment(
                            url = externalUrl,
                            attachmentId = currentPayload.attachmentCacheId(),
                            fileName = currentPayload.attachmentCacheFileName(),
                            owner = operation.owner,
                            mimeType = currentPayload.externalMimeType,
                            downloadId = downloadId,
                            requirePublicDownload = policy.requirePublicDownload,
                            share = share,
                            onProgress =
                                if (policy.trackProgress) {
                                    { progress -> downloadProgressMailbox.offer(operation, progress) }
                                } else {
                                    null
                                }
                        )
                    }
                },
                statusOf = { result -> result?.optString("status") },
                errorKindOf = { result -> result?.optString("errorKind") },
                trace = bridge::log
            )
        val result =
            when (tracedResult) {
                RaftFilePreviewExternalOpenTraceResult.UrlResolutionFailed -> return unableToDownloadAttachment
                is RaftFilePreviewExternalOpenTraceResult.HostTerminal -> tracedResult.result
            }
        if (!attachmentOperationCommitAllowed(operation, activeAttachmentOperation?.operationId.orEmpty())) return null
        publicDownloadState = raftFilePreviewPublicDownloadStateAfterOpen(visiblePublicDownloadState, result)
        observedPublicDownloadQuery = publicDownloadQuery
        return when (result?.optString("status").orEmpty()) {
            // APK install handed to the system settings switch or the file manager: that screen is
            // the feedback, no toast.
            "opened", "", "install_permission_required", "install_via_files" -> {
                if (result?.optBoolean("cached", false) == true) {
                    publicDownloadQuery?.let { refreshPublicDownloadState(it) }
                }
                activeDownloadId = null
                null
            }
            "cancelled" -> {
                activeDownloadId = null
                raftAttachmentOpenResultMessage("cancelled", attachmentOpenResultTerms)
            }
            "save_cancelled" -> {
                activeDownloadId = null
                null
            }
            "missing" -> {
                attachmentCacheAttemptToken = null
                activeDownloadId = null
                raftAttachmentOpenResultMessage("missing", attachmentOpenResultTerms)
            }
            "no_app" -> raftAttachmentOpenResultMessage("no_app", attachmentOpenResultTerms)
            "storage_failed" -> raftAttachmentOpenResultMessage("storage_failed", attachmentOpenResultTerms)
            "download_failed" -> raftAttachmentOpenResultMessage("download_failed", attachmentOpenResultTerms)
            else -> raftAttachmentOpenResultMessage("failed", attachmentOpenResultTerms)
        }
    }
    suspend fun savePayloadExternally(
        currentPayload: RaftFilePreviewPayload,
        trackProgress: Boolean,
        operation: AttachmentOperationToken,
        toPhotos: Boolean,
        exportPrivateDownload: Boolean
    ): RaftFilePreviewSaveOutcome? {
        val displayFileName = currentPayload.name.ifBlank { currentPayload.externalFileName }
        val externalUrl =
            if (exportPrivateDownload) {
                null
            } else if (currentPayload.source == RaftFilePreviewSourceThreadAttachment) {
                val urlResult = resolveRemoteExternalUrlResult(currentPayload)
                (urlResult as? DataResult.Content)?.data?.takeIf { it.isNotBlank() }
                    ?: return raftFilePreviewSaveFailureOutcome(
                        failure = if (toPhotos) RaftAttachmentSaveFailure.PhotosSaveFailed else RaftAttachmentSaveFailure.UnableToDownload,
                        fileName = displayFileName,
                        namedDownloadFailedTemplate = downloadFailedNamedTemplate,
                        fallbackMessage = if (toPhotos) imagePhotosSaveFailed else unableToDownloadAttachment,
                        traceId = urlResult?.failureTraceIdOrNull(),
                        handledByDownloadCenter = false,
                        hasDesktopDownloadBar = savedFileHost != null,
                    )
            } else {
                currentPayload.externalUrl?.takeIf { it.isNotBlank() }
                    ?: return raftFilePreviewSaveFailureOutcome(
                        failure = if (toPhotos) RaftAttachmentSaveFailure.PhotosSaveFailed else RaftAttachmentSaveFailure.UnableToDownload,
                        fileName = displayFileName,
                        namedDownloadFailedTemplate = downloadFailedNamedTemplate,
                        fallbackMessage = if (toPhotos) imagePhotosSaveFailed else unableToDownloadAttachment,
                        traceId = null,
                        handledByDownloadCenter = false,
                        hasDesktopDownloadBar = savedFileHost != null,
                    )
            }
        val downloadId =
            if (trackProgress) {
                activeDownloadId ?: currentPayload.filePreviewDownloadId()
            } else {
                null
            }
        if (trackProgress) {
            activeDownloadId = downloadId
            bridge.log(
                "file_preview_download phase=url_resolved downloadIdHash=${downloadId.orEmpty().hashCode().toString(16)} " +
                    "elapsedMs=${activeDownloadStartedAt?.elapsedNow()?.inWholeMilliseconds ?: -1L} " +
                    externalUrl?.let(::binaryDownloadUrlDiagnostics).orEmpty()
            )
        }
        val progressCallback: ((BridgeAttachmentDownloadProgress) -> Unit)? =
            if (trackProgress) {
                { progress -> downloadProgressMailbox.offer(operation, progress) }
            } else {
                null
            }
        val handledByDownloadCenter = !exportPrivateDownload && !toPhotos && trackProgress
        val result =
            if (exportPrivateDownload) {
                bridge.exportDownloadedAttachment(
                    attachmentId = currentPayload.attachmentCacheId(),
                    fileName = currentPayload.attachmentCacheFileName(),
                    owner = operation.owner,
                    mimeType = currentPayload.externalMimeType
                )
            } else if (toPhotos) {
                bridge.saveImageToPhotos(
                    url = externalUrl.orEmpty(),
                    attachmentId = currentPayload.attachmentCacheId(),
                    fileName = currentPayload.attachmentCacheFileName(),
                    owner = operation.owner,
                    mimeType = currentPayload.externalMimeType,
                    downloadId = downloadId,
                    onProgress = progressCallback
                )
            } else if (trackProgress) {
                // Download centre (artin 10-21): the transfer is owned by the app-scoped centre,
                // so leaving this page no longer cancels it. This page only awaits the outcome.
                val outcome =
                    RaftDownloadCenterProcess.center.start(
                        descriptor =
                            RaftDownloadDescriptor(
                                id = raftDownloadCenterEntryId(
                                    ownerKey = operation.owner.principalKey.value,
                                    attachmentId = currentPayload.attachmentCacheId(),
                                    fileName = currentPayload.attachmentCacheFileName()
                                ),
                                ownerKey = operation.owner.principalKey.value,
                                attachmentId = currentPayload.attachmentCacheId(),
                                fileName = currentPayload.attachmentCacheFileName(),
                                mimeType = currentPayload.externalMimeType,
                                accountKey = operation.owner.accountKey
                            ),
                        task =
                            RaftBridgeSaveAttachmentTask(
                                bridge = bridge,
                                owner = operation.owner,
                                attachmentId = currentPayload.attachmentCacheId(),
                                fileName = currentPayload.attachmentCacheFileName(),
                                mimeType = currentPayload.externalMimeType,
                                initialUrl = externalUrl.orEmpty(),
                                downloadIdForAttempt = { attempt ->
                                    val base = downloadId ?: currentPayload.filePreviewDownloadId()
                                    if (attempt <= 1) base else "$base:retry$attempt"
                                },
                                resolveUrl = {
                                    runCatching { resolveRemoteExternalUrl(currentPayload) }.getOrNull()
                                        ?: currentPayload.externalUrl?.takeIf { it.isNotBlank() }
                                },
                                onPageProgress = progressCallback
                            )
                    ).await()
                JSONObject().apply {
                    put("status", outcome.hostStatus)
                    (outcome as? RaftDownloadOutcome.Failed)?.message?.let { put("message", it) }
                    (outcome as? RaftDownloadOutcome.Failed)?.errorKind?.let { put("errorKind", it) }
                    (outcome as? RaftDownloadOutcome.Failed)?.traceId?.let { put("traceId", it) }
                    (outcome as? RaftDownloadOutcome.Completed)?.localUri?.let { put("uri", it) }
                }
            } else {
                bridge.saveAttachment(
                    url = externalUrl.orEmpty(),
                    attachmentId = currentPayload.attachmentCacheId(),
                    fileName = currentPayload.attachmentCacheFileName(),
                    owner = operation.owner,
                    mimeType = currentPayload.externalMimeType,
                    downloadId = downloadId,
                    onProgress = progressCallback
                )
            }
        val currentOperationId =
            if (exportPrivateDownload) {
                activeExportOperation?.operationId.orEmpty()
            } else {
                activeAttachmentOperation?.operationId.orEmpty()
            }
        if (!attachmentOperationCommitAllowed(operation, currentOperationId)) return null
        return when (result?.optString("status").orEmpty()) {
            "saved", "exported" -> {
                if (!toPhotos && !exportPrivateDownload && supportsPublicDownloadReadback) {
                    val query = publicDownloadQuery ?: return null
                    val observation = refreshPublicDownloadState(query) ?: return null
                    if (observation.state !is RaftFilePreviewPublicDownloadState.Downloaded) {
                        return RaftFilePreviewSaveOutcome(errorMessage = storageUnavailable)
                    }
                }
                if (!toPhotos) {
                    payload = payload.upgradeVideoToLocalDownloadIfAvailable(bridge, operation.owner, bypassedLocalMediaUris)
                }
                if (!exportPrivateDownload) activeDownloadId = null
                // Compose 版: the window's download bar says "Saved to Downloads · Show in Finder"
                // (RaftDesktopDownloadBar), wherever the user is by then; no second toast here.
                val savedToFolder =
                    result?.optString("uri")?.takeIf { it.isNotBlank() && !toPhotos }
                        ?.let { uri -> savedFileHost?.folderName(uri) }
                if (savedToFolder == null) {
                    val savedMessage =
                        raftFilePreviewSavedMessage(
                            exportPrivateDownload = exportPrivateDownload,
                            toPhotos = toPhotos,
                            supportsPublicDownloadReadback = supportsPublicDownloadReadback,
                            supportsPrivateAttachmentExport = supportsPrivateAttachmentExport,
                            downloadSaved = downloadSaved,
                            privateDownloadSaved = privateDownloadSaved,
                            fileExportSaved = fileExportSaved,
                            imageSavedToPhotos = imageSavedToPhotos
                        )
                    if (toPhotos || exportPrivateDownload) {
                        bridge.toast(savedMessage)
                    } else {
                        raftShowSavedDownloadToast(
                            bridge = bridge,
                            message = savedMessage,
                            openLabel = actionTerms.open,
                            target =
                                raftSavedDownloadTargetFromResult(
                                    attachmentId = currentPayload.attachmentCacheId(),
                                    fallbackFileName = currentPayload.attachmentCacheFileName(),
                                    owner = operation.owner,
                                    mimeType = currentPayload.externalMimeType,
                                    result = result,
                                ),
                            openResultTerms = attachmentOpenResultTerms,
                            hasDesktopDownloadBar = savedFileHost != null,
                        )
                    }
                }
                null
            }
            "cancelled" -> {
                if (!exportPrivateDownload) activeDownloadId = null
                if (exportPrivateDownload) null else RaftFilePreviewSaveOutcome(errorMessage = downloadStopped, suppressToast = true)
            }
            else -> {
                val status = result?.optString("status").orEmpty()
                val failure =
                    raftAttachmentSaveFailure(
                        status = status,
                        destination =
                            when {
                                exportPrivateDownload -> RaftAttachmentSaveDestination.FilesExport
                                toPhotos -> RaftAttachmentSaveDestination.Photos
                                else -> RaftAttachmentSaveDestination.Downloads
                            }
                    ) ?: RaftAttachmentSaveFailure.UnableToDownload
                bridge.log(
                    "file_preview_save_failed attachment=${currentPayload.attachmentId.take(8)} " +
                        "status=${raftAttachmentOpenDiagnosticStatus(status)} " +
                        "errorKind=${raftAttachmentOpenDiagnosticErrorKind(result?.optString("errorKind"))} " +
                        "failure=${failure.name} message=${raftAttachmentHostMessageForLog(result?.optString("message"))}"
                )
                val fallbackMessage =
                    when (failure) {
                        RaftAttachmentSaveFailure.DownloadFailed -> downloadFailed
                        RaftAttachmentSaveFailure.StorageUnavailable -> storageUnavailable
                        RaftAttachmentSaveFailure.UnableToDownload -> unableToDownloadAttachment
                        RaftAttachmentSaveFailure.FilesExportFailed -> fileExportFailed
                        RaftAttachmentSaveFailure.PhotosPermissionDenied -> imagePhotosPermissionDenied
                        RaftAttachmentSaveFailure.PhotosPermissionRestricted -> imagePhotosPermissionRestricted
                        RaftAttachmentSaveFailure.PhotosUnsupportedImage -> imagePhotosUnsupported
                        RaftAttachmentSaveFailure.PhotosSaveFailed -> imagePhotosSaveFailed
                    }
                raftFilePreviewSaveFailureOutcome(
                    failure = failure,
                    fileName = displayFileName,
                    namedDownloadFailedTemplate = downloadFailedNamedTemplate,
                    fallbackMessage = fallbackMessage,
                    traceId = result?.optString("traceId")?.takeIf { it.isNotBlank() },
                    handledByDownloadCenter = handledByDownloadCenter,
                    hasDesktopDownloadBar = savedFileHost != null,
                )
            }
        }
    }
    // PDF preview: download the file into the attachment cache (the same private copy Open uses),
    // with progress, then hand the local path to the platform viewer. Leaving the page cancels
    // the download through the bridge call's cancellation.
    var pdfState by remember(payload.attachmentId) { mutableStateOf<RaftFilePreviewPdfState>(RaftFilePreviewPdfState.Idle) }
    var pdfAttempt by remember(payload.attachmentId) { mutableStateOf(0) }
    val pdfOwnerReady = attachmentOwner != null
    LaunchedEffect(payload.kind, payload.attachmentId, pdfAttempt, pdfOwnerReady, remoteAuthorityCurrent) {
        if (payload.kind != RaftFilePreviewPdfKind) return@LaunchedEffect
        // A shown or failed document stays; Retry resets a download failure to Idle first. A
        // document the viewer could not open again is prepared once more (Downloading, reload).
        if (pdfState is RaftFilePreviewPdfState.Ready || pdfState is RaftFilePreviewPdfState.Failed) return@LaunchedEffect
        val owner = attachmentOwner ?: return@LaunchedEffect
        val requestPayload = payload
        if (pdfState !is RaftFilePreviewPdfState.Downloading) pdfState = raftFilePreviewPdfDownloadStarted()
        // A percent-encoded file:// URI: onPdfPrepared hands the viewer its decoded path.
        val cachedUri = raftFilePreviewPrivateCachedOpenUrl(requestPayload, owner)
        if (!cachedUri.isNullOrBlank()) {
            pdfState = pdfState.onPdfPrepared(status = "ready", path = cachedUri)
            return@LaunchedEffect
        }
        val url =
            try {
                resolveRemoteExternalUrl(requestPayload)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                null
            }
        if (url.isNullOrBlank()) {
            pdfState = pdfState.onPdfPrepared(status = "failed", path = null, message = unableToDownloadAttachment)
            return@LaunchedEffect
        }
        bridge.log("file_preview_pdf phase=prepare attachment=${requestPayload.attachmentId.take(8)} ${binaryDownloadUrlDiagnostics(url)}")
        val result =
            bridge.openAttachment(
                url = url,
                attachmentId = requestPayload.attachmentCacheId(),
                fileName = requestPayload.attachmentCacheFileName(),
                owner = owner,
                mimeType = requestPayload.externalMimeType,
                prepareOnly = true,
                onProgress = { progress -> pdfState = pdfState.onPdfDownloadProgress(progress) }
            )
        val status = result?.optString("status").orEmpty()
        bridge.log("file_preview_pdf phase=prepared attachment=${requestPayload.attachmentId.take(8)} status=$status")
        pdfState =
            pdfState.onPdfPrepared(
                status = status,
                path = result?.optString("path"),
                message =
                    when (status) {
                        "storage_failed" -> raftAttachmentOpenResultMessage("storage_failed", attachmentOpenResultTerms)
                        "download_failed" -> raftAttachmentOpenResultMessage("download_failed", attachmentOpenResultTerms)
                        else -> null
                    }
            )
    }
    fun onPdfRenderError(error: RaftPdfDocumentError) {
        val next = pdfState.onPdfRenderError(error)
        val reload = next is RaftFilePreviewPdfState.Downloading && next.reload
        bridge.log(
            "file_preview_pdf phase=render_error attachment=${payload.attachmentId.take(8)} error=$error " +
                "next=${if (reload) "reload" else "failed"}"
        )
        pdfState = next
        // Runs the prepare effect again (it only starts on a key change).
        if (reload) pdfAttempt += 1
    }
    fun onPdfRendered() {
        pdfState = pdfState.onPdfRendered()
    }
    fun retryFullImage() {
        if (!payload.imageFullLoadFailed) return
        remoteOperationScope?.owner?.normalizedOrNull()?.let { owner ->
            val id = payload.attachmentId.trim()
            if (id.isNotEmpty()) {
                raftFilePreviewAttachmentUrlCache().invalidate(
                    RaftFilePreviewAttachmentUrlCacheKey(owner, id, "inline")
                )
            }
        }
        payload = payload.withImageFullLoadRetry()
    }

    fun onFullImageLoadError(failedAttachmentId: String, failedUrl: String) {
        val cleanId = failedAttachmentId.trim()
        if (cleanId.isEmpty()) return
        remoteOperationScope?.owner?.normalizedOrNull()?.let { owner ->
            raftFilePreviewAttachmentUrlCache().invalidate(
                RaftFilePreviewAttachmentUrlCacheKey(owner, cleanId, "inline"),
                expectedUrl = failedUrl,
            )
        }
        if (cleanId in imageGalleryResolutionState.resolvedPayloadByAttachmentId) {
            imageGalleryResolutionState =
                imageGalleryResolutionState.copy(
                    resolvedPayloadByAttachmentId = imageGalleryResolutionState.resolvedPayloadByAttachmentId - cleanId
                )
        }
        if (payload.attachmentId.trim() == cleanId && payload.kind == "image" && !payload.imageFullLoadFailed) {
            payload = payload.copy(imageFullLoadFailed = true)
        }
    }

    fun retryPdf() {
        if (!pdfState.canRetry) return
        pdfState = RaftFilePreviewPdfState.Idle
        pdfAttempt += 1
    }

    fun requestExternalSave(toPhotos: Boolean = false, exportPrivateDownload: Boolean = false) {
        if (!canOpenWith || exportInProgress || !raftFilePreviewCanStartExternalOperation(downloadStatus)) return
        if (toPhotos && !payload.supportsSaveToPhotos()) return
        if (exportPrivateDownload && (!supportsPrivateAttachmentExport || visiblePublicDownloadState !is RaftFilePreviewPublicDownloadState.Downloaded)) return
        val owner = attachmentOwner ?: return
        // Saving a cached file still performs a potentially slow MediaStore export. Keep the
        // request observable so cache hits show Saving progress and remain cancellable/bounded.
        val trackProgress = !exportPrivateDownload
        externalOperation =
            when {
                toPhotos -> "save_photos"
                exportPrivateDownload -> "export_files"
                else -> "download"
            }
        if (!exportPrivateDownload) downloadMessage = ""
        if (exportPrivateDownload) {
            nextExportGeneration += 1L
            val exportOperationId = "export:${payload.filePreviewDownloadId(nextExportGeneration)}"
            activeExportOperation = AttachmentOperationToken(
                owner = owner,
                operationId = exportOperationId,
                downloadId = exportOperationId
            )
            applyExportIsolationEvent(RaftFilePreviewExportIsolationEvent.Started)
        } else if (trackProgress) {
            nextDownloadGeneration += 1L
            downloadStatus = "downloading"
            activeDownloadId = payload.filePreviewDownloadId(nextDownloadGeneration)
            activeAttachmentOperation = AttachmentOperationToken(
                owner = owner,
                operationId = activeDownloadId.orEmpty(),
                downloadId = activeDownloadId.orEmpty()
            )
            activeDownloadStartedAt = TimeSource.Monotonic.markNow()
            firstBridgeDownloadId = null
            firstRenderedDownloadId = null
            downloadProgress = RaftFilePreviewInitialDownloadProgress.copy(downloadId = activeDownloadId.orEmpty())
        } else {
            downloadStatus = "idle"
            activeDownloadId = null
            downloadProgress = null
        }
        val operation =
            if (exportPrivateDownload) {
                activeExportOperation
            } else {
                activeAttachmentOperation
            } ?: return
        val requestPayload = payload
        val requestIdentity = visibleExternalOperationIdentity
        activeExternalOperationIdentity = requestIdentity
        val operationJob =
            coroutineScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val outcome = savePayloadExternally(requestPayload, trackProgress, operation, toPhotos, exportPrivateDownload)
                    val currentOperationId =
                        if (exportPrivateDownload) {
                            activeExportOperation?.operationId.orEmpty()
                        } else {
                            activeAttachmentOperation?.operationId.orEmpty()
                        }
                    if (!attachmentOperationCommitAllowed(operation, currentOperationId)) return@launch
                    val error = outcome?.errorMessage
                    if (exportPrivateDownload) {
                        applyExportIsolationEvent(
                            if (error == null) {
                                RaftFilePreviewExportIsolationEvent.Succeeded
                            } else {
                                RaftFilePreviewExportIsolationEvent.Failed
                            }
                        )
                        activeExportOperation = null
                        if (error != null && !outcome.suppressToast) bridge.toast(error)
                    } else if (error == null) {
                        downloadStatus = "idle"
                        downloadMessage = ""
                        // The host saved the file: this page's transfer is done (100%, not before).
                        downloadProgress = downloadProgress?.completed()
                        activeDownloadId = null
                        activeAttachmentOperation = null
                    } else {
                        downloadStatus = if (error == downloadStopped) "idle" else "failed"
                        downloadMessage = error
                        downloadProgress = null
                        activeDownloadId = null
                        activeAttachmentOperation = null
                        if (error != downloadStopped && !outcome.suppressToast) {
                            if (outcome.retryable) {
                                bridge.errorToastWithRetry(
                                    content = error,
                                    retryLabel = retryDownloadLabel,
                                    onRetry = {
                                        if (coroutineScope.isActive && visibleExternalOperationIdentity == requestIdentity) {
                                            requestExternalSave(toPhotos = toPhotos, exportPrivateDownload = exportPrivateDownload)
                                        }
                                    },
                                    traceId = outcome.traceId,
                                )
                            } else {
                                bridge.toast(error)
                            }
                        }
                    }
                } finally {
                    if (exportPrivateDownload && activeExportOperation?.operationId == operation.operationId) {
                        applyExportIsolationEvent(RaftFilePreviewExportIsolationEvent.Cancelled)
                        activeExportOperation = null
                    }
                    if (activeExternalOperationJob.value == currentCoroutineContext()[Job]) {
                        activeExternalOperationJob.value = null
                        activeExternalOperationIdentity = null
                    }
                }
            }
        activeExternalOperationJob.value = operationJob
        operationJob.start()
    }
    fun requestExternalOpen(share: Boolean = false) {
        val policy = raftFilePreviewExternalOpenPolicy(visiblePublicDownloadState)
        val rejectionReason =
            raftFilePreviewExternalOpenRejectionReason(
                canOpenWith = canOpenWith,
                exportInProgress = exportInProgress,
                downloadStatus = downloadStatus,
                hasOwner = attachmentOwner != null,
                hasPolicy = policy != null
            )
        if (!traceRaftFilePreviewExternalOpenAdmission(rejectionReason, policy, bridge::log)) return
        val owner = attachmentOwner ?: return
        val admittedPolicy = policy ?: return
        // Share reuses the public download or private cached copy when already on the device,
        // and otherwise fetches into the private cache (with progress) before launching the
        // system share sheet (Android ACTION_SEND / iOS UIActivityViewController).
        externalOperation = "open"
        downloadMessage = ""
        nextDownloadGeneration += 1L
        activeDownloadId = payload.filePreviewDownloadId(nextDownloadGeneration)
        activeAttachmentOperation = AttachmentOperationToken(
            owner = owner,
            operationId = activeDownloadId.orEmpty(),
            downloadId = activeDownloadId.orEmpty()
        )
        // Cached opens still cross an irreversible native launch boundary. Keep them non-idle
        // so a second tap cannot supersede this operation token before URI grant/startActivity
        // completes, and hold off flipping to "downloading" on thread attachments until the
        // private cache probe misses so already-cached PDFs/files never flash download chrome.
        val deferDownloadChrome =
            admittedPolicy.trackProgress && payload.source == RaftFilePreviewSourceThreadAttachment
        downloadStatus =
            raftFilePreviewExternalOpenAdmissionStatus(
                admittedPolicy.trackProgress && !deferDownloadChrome
            )
        activeDownloadStartedAt = TimeSource.Monotonic.markNow()
        if (admittedPolicy.trackProgress && !deferDownloadChrome) {
            firstBridgeDownloadId = null
            firstRenderedDownloadId = null
            downloadProgress = RaftFilePreviewInitialDownloadProgress.copy(downloadId = activeDownloadId.orEmpty())
        } else {
            downloadProgress = null
        }
        val operation = activeAttachmentOperation ?: return
        activeOpenCancelTarget.value =
            ActiveOpenCancelTarget(
                operation = operation,
                downloadId = operation.downloadId
            )
        val requestPayload = payload
        activeExternalOperationIdentity = visibleExternalOperationIdentity
        val operationJob =
            coroutineScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val error =
                        openPayloadExternally(
                            currentPayload = requestPayload,
                            policy = admittedPolicy,
                            operation = operation,
                            share = share,
                            onRemoteDownloadStarting = {
                                downloadStatus = raftFilePreviewExternalOpenAdmissionStatus(trackProgress = true)
                                firstBridgeDownloadId = null
                                firstRenderedDownloadId = null
                                downloadProgress =
                                    RaftFilePreviewInitialDownloadProgress.copy(downloadId = operation.downloadId)
                            }
                        )
                    if (!attachmentOperationCommitAllowed(operation, activeAttachmentOperation?.operationId.orEmpty())) return@launch
                    if (error == null) {
                        downloadStatus = "idle"
                        downloadMessage = ""
                        downloadProgress = downloadProgress?.completed()
                        activeDownloadId = null
                        activeAttachmentOperation = null
                    } else {
                        downloadStatus = if (error == downloadStopped) "idle" else "failed"
                        downloadMessage = error
                        downloadProgress = null
                        activeDownloadId = null
                        activeAttachmentOperation = null
                        if (error != downloadStopped) {
                            bridge.errorToast(error)
                        }
                    }
                } finally {
                    if (activeOpenCancelTarget.value?.operation?.operationId == operation.operationId) {
                        activeOpenCancelTarget.value = null
                    }
                    if (activeExternalOperationJob.value == currentCoroutineContext()[Job]) {
                        activeExternalOperationJob.value = null
                        activeExternalOperationIdentity = null
                    }
                }
            }
        activeExternalOperationJob.value = operationJob
        operationJob.start()
    }
    fun requestDownloadControl(action: String) {
        val centerId = centerEntryId
        if (centerId != null && downloadCenter.isActive(centerId) &&
            (centerOwnsActiveDownload || externalOperation == "download")
        ) {
            when (action) {
                "pause" -> {
                    if (!centerOwnsActiveDownload) downloadStatus = "paused"
                    downloadCenter.pause(centerId)
                }
                "resume" -> {
                    if (!centerOwnsActiveDownload) downloadStatus = "downloading"
                    downloadCenter.resume(centerId)
                }
                "stop" -> {
                    if (!centerOwnsActiveDownload) {
                        downloadStatus = "idle"
                        downloadMessage = downloadStopped
                    }
                    downloadCenter.cancel(centerId)
                }
            }
            return
        }
        val downloadId = activeDownloadId ?: return
        val operation = activeAttachmentOperation ?: return
        if (!raftAttachmentDownloadControlAllowed(downloadProgress, action)) {
            // MediaStore export is cancellable but not resumable. Do not optimistically show a
            // fake Paused state while the native copy continues.
            return
        }
        val progressSnapshot = downloadProgress
        val isExternalOpen = externalOperation == "open"
        val cancelTarget = activeOpenCancelTarget.value?.takeIf { it.operation.operationId == operation.operationId }
        when (action) {
            "pause" -> downloadStatus = "paused"
            "resume" -> downloadStatus = "downloading"
            "stop" -> {
                if (isExternalOpen && cancelTarget != null && !cancelTarget.hostOpenStarted) {
                    // Stop arrived during URL resolution before host openAttachment started;
                    // abort immediately so a slow network does not leave the page stuck in "opening".
                    activeOpenCancelTarget.value = null
                    val retiringJob = activeExternalOperationJob.value
                    activeAttachmentOperation = null
                    activeExternalOperationIdentity = null
                    activeExternalOperationJob.value = null
                    activeDownloadId = null
                    downloadProgress = null
                    downloadStatus = "idle"
                    downloadMessage = downloadStopped
                    externalOperation = null
                    retiringJob?.cancel()
                    return
                }
                if (isExternalOpen && cancelTarget != null) {
                    activeOpenCancelTarget.value = cancelTarget.copy(stopRequested = true)
                }
                // Keep external "open" non-idle until the host finishes cancelling its active
                // slot so an immediate second Share tap never collides with "busy".
                downloadStatus = if (isExternalOpen) "opening" else "idle"
                downloadMessage = downloadStopped
                if (isExternalOpen) {
                    downloadProgress = null
                }
            }
        }
        coroutineScope.launch {
            val controlResult =
                bridge.attachmentDownloadControl(
                    // The host runs the download under its principal-scoped id.
                    downloadId = raftAttachmentHostDownloadId(operation.owner, downloadId),
                    owner = operation.owner,
                    expectedAttemptToken =
                        progressSnapshot?.attemptToken?.takeIf(String::isNotBlank) ?: cancelTarget?.attemptToken,
                    expectedRecordVersion = progressSnapshot?.recordVersion ?: cancelTarget?.recordVersion,
                    action = action
                )
            val controlStatus = controlResult.optString("status")
            if (
                action == "stop" &&
                isExternalOpen &&
                (controlStatus == "missing" || controlStatus == "failed") &&
                activeAttachmentOperation?.operationId == operation.operationId &&
                activeExternalOperationJob.value?.isActive != true
            ) {
                downloadStatus = "idle"
                activeDownloadId = null
                activeAttachmentOperation = null
                if (activeOpenCancelTarget.value?.operation?.operationId == operation.operationId) {
                    activeOpenCancelTarget.value = null
                }
                externalOperation = null
            }
        }
    }
    fun requestDeleteDownload() {
        val downloaded = visiblePublicDownloadState as? RaftFilePreviewPublicDownloadState.Downloaded ?: return
        if (!canOpenWith || exportInProgress || !raftFilePreviewCanStartExternalOperation(downloadStatus)) return
        val owner = attachmentOwner ?: return
        coroutineScope.launch {
            val result =
                bridge.deleteAttachmentCache(
                    attachmentId = attachmentCacheId,
                    fileName = attachmentCacheFileName,
                    owner = owner,
                    expectedAttemptToken = attachmentCacheAttemptToken,
                    expectedRecordVersion = downloaded.generation,
                    mimeType = payload.externalMimeType
                )
            if (!ProcessAttachmentAuthScopes.allows(owner)) return@launch
            val status = result?.optString("status").orEmpty()
            if (status == "ok" || status.isBlank()) {
                RaftAttachmentLocalPlaybackUriCache.evict(owner, attachmentCacheId)
                publicDownloadState = RaftFilePreviewPublicDownloadState.NotDownloaded
                observedPublicDownloadQuery = publicDownloadQuery
                attachmentCacheAttemptToken = null
                downloadStatus = "idle"
                downloadMessage = ""
                downloadProgress = null
                if (payload.kind == "video" && payload.videoUrl?.isLocalAttachmentPlaybackUri() == true) {
                    payload = payload.copy(kind = "loading", requestedKind = if (payload.audioOnly) "audio" else "video", videoUrl = null)
                }
                bridge.toast(downloadedFileDeleted)
            } else {
                bridge.log(
                    "file_preview_delete_download_failed status=${raftAttachmentOpenDiagnosticStatus(status)} " +
                        "message=${raftAttachmentHostMessageForLog(result?.optString("message"))}"
                )
                bridge.toast(unableToDeleteDownload)
            }
        }
    }
    fun selectImageGalleryIndex(index: Int) {
        payload.withImageGalleryIndex(index, imageGalleryResolutionState.resolvedPayloadByAttachmentId)?.let { nextPayload ->
            cancelActiveOpenOperation()
            val retiringJob = activeExternalOperationJob.value
            activeAttachmentOperation = null
            activeExportOperation = null
            applyExportIsolationEvent(RaftFilePreviewExportIsolationEvent.Cancelled)
            activeExternalOperationIdentity = null
            activeExternalOperationJob.value = null
            retiringJob?.cancel()
            payload = nextPayload
            liveGalleryPageIndex.value = nextPayload.imageGalleryIndex
            downloadStatus = "idle"
            downloadMessage = ""
            externalOperation = null
            downloadProgress = null
            activeDownloadId = null
        }
    }
    fun retireCurrentEphemeralSession(cleanupPending: Boolean = false) {
        val sessionId = launchPayloadTrace.sessionId
        RaftFilePreviewLaunchPayloadStore.retire(sessionId)
        val activeRetirement = ephemeralActionRegistry.retireActive(sessionId)
        val pendingRetirement =
            if (cleanupPending) {
                // A synchronous listener may already have claimed a file and be suspending while
                // it transfers ownership. Only a wholly unclaimed batch is safe to abort here.
                ephemeralActionRegistry.retirePendingIfUnclaimed(sessionId)
            } else {
                RaftFilePreviewEphemeralSessionRetirement()
            }
        val ledgerRefs =
            if (
                activeRetirement.retiredSession ||
                pendingRetirement.retiredSession ||
                !ephemeralActionRegistry.hasSession(sessionId)
            ) {
                ephemeralCleanupLedger.take(sessionId)
            } else {
                emptySet()
            }
        val cleanupRefs =
            activeRetirement.cleanupFileRefs +
                pendingRetirement.cleanupFileRefs +
                ledgerRefs
        if (cleanupRefs.isNotEmpty()) {
            bridge.retireFilePreviewTemporaryFiles(sessionId, cleanupRefs.toList())
        }
    }
    /**
     * Admit a host-created temporary ref to the currently live preview session.
     *
     * A false result is terminal for the caller: the session was already retired (usually page
     * disposal) or the ref did not satisfy the session identity.  The helper retires the ref on
     * that path so a late native result cannot continue toward delivery as an unowned file.
     */
    fun trackEphemeralTemporaryFileRef(fileRef: String): Boolean {
        val cleanRef = fileRef.trim()
        if (cleanRef.isBlank()) return false
        val tracked =
            ephemeralActionRegistry.trackOwnedTemporaryFileRef(
                sessionId = launchPayloadTrace.sessionId,
                threadKey = payload.composerImageThreadKey,
                fileRef = cleanRef
            )
        if (!tracked) {
            bridge.retireFilePreviewTemporaryFiles(
                sessionId = launchPayloadTrace.sessionId,
                fileRefs = listOf(cleanRef)
            )
            return false
        }
        val evictedRefs =
            ephemeralCleanupLedger.addFileRefs(
                sessionId = launchPayloadTrace.sessionId,
                fileRefs = setOf(cleanRef)
            )
        if (evictedRefs.isNotEmpty()) {
            bridge.retireFilePreviewTemporaryFiles(
                sessionId = launchPayloadTrace.sessionId,
                fileRefs = evictedRefs.toList()
            )
        }
        return true
    }
    fun composerImageEventData(
        fileRef: String,
        previewUri: String?,
        actionId: String = payload.composerImageActionId,
        fileName: String = payload.composerImageFileName.ifBlank { payload.externalFileName.ifBlank { payload.name.ifBlank { "image.png" } } },
        mimeType: String = payload.composerImageMimeType.ifBlank { payload.externalMimeType.ifBlank { "image/png" } },
        compressed: Boolean = payload.composerImageCompressed,
        source: String = raftFilePreviewComposerImageEventSource(compressed),
        sizeBytes: Long? = payload.composerImageSizeBytes,
        replaceAttachmentId: String = payload.composerImageReplaceAttachmentId,
        threadKey: String = payload.composerImageThreadKey,
        // task #113 whole-group contract: groupId + ordinal within the gallery + total count.
        // Blank groupId keeps legacy single-shot semantics (index/total ignored).
        // When groupId is set but this is a single image with no gallery, total must be 1
        // (single-image N=1 contract), never 0.
        groupId: String = payload.composerImageGroupId,
        groupIndex: Int = payload.imageGalleryIndex.coerceAtLeast(0),
        groupTotal: Int = RaftImageEditGroupReconcile.resolveGroupTotal(groupId, payload.imageGallery.size)
    ): JSONObject? {
        if (
            actionId.isBlank() ||
                fileRef.isBlank() ||
                !raftFilePreviewComposerImageEventMetadataIsValid(
                    source = source,
                    compressed = compressed,
                    mimeType = mimeType
                )
        ) {
            return null
        }
        return JSONObject().apply {
            put("previewSessionId", launchPayloadTrace.sessionId)
            put("threadKey", threadKey)
            put("actionId", actionId)
            put("action", if (replaceAttachmentId.isBlank()) "complete" else "replace")
            put("fileRef", fileRef)
            // A local picker/editor may not provide a separate thumbnail URI.  The upload handle
            // is still a valid preview source, and the shared consumer parser requires a
            // non-blank field; never emit an empty previewUri that would make an otherwise valid
            // finalization event undeclarable.
            put(
                "previewUri",
                previewUri?.trim()?.takeIf { it.isNotBlank() } ?: fileRef.trim()
            )
            put("fileName", fileName)
            put("mimeType", mimeType)
            put("source", source.trim())
            put("compressed", compressed)
            sizeBytes?.takeIf { it > 0L }?.let { put("sizeBytes", it) }
            put("replaceAttachmentId", replaceAttachmentId)
            if (groupId.isNotBlank()) {
                put("groupId", groupId)
                put("groupIndex", groupIndex)
                put("groupTotal", groupTotal)
            }
        }
    }
    fun logComposerImageHandoffRejected(reason: String, eventCount: Int) {
        bridge.logWarn(
            "composer_image_handoff_rejected reason=$reason events=$eventCount " +
                "session=${launchPayloadTrace.sessionId.take(12)} " +
                "gallery=${payload.imageGallery.size} compress=${payload.composerImageCompressAfterEdit}"
        )
    }
    fun postComposerImageEvents(
        events: List<JSONObject>,
        closePage: Boolean = true,
        threadKey: String = payload.composerImageThreadKey
    ): Boolean {
        if (events.isEmpty()) {
            logComposerImageHandoffRejected("no_events", events.size)
            return false
        }
        val fileRefByActionId =
            events.associate { event ->
                event.optString("actionId") to event.optString("fileRef")
            }
        if (fileRefByActionId.size != events.size) {
            logComposerImageHandoffRejected("duplicate_action_id", events.size)
            return false
        }
        val retirement =
            ephemeralActionRegistry.prepareDeliveryBatch(
                sessionId = launchPayloadTrace.sessionId,
                threadKey = threadKey,
                fileRefByActionId = fileRefByActionId
            )
        if (retirement == null) {
            // A duplicate/late native callback can arrive after the first delivery
            // already moved this session to pending. Retire only an active session;
            // never abort or delete a batch that a consumer may already own.
            logComposerImageHandoffRejected("delivery_batch_unavailable", events.size)
            retireCurrentEphemeralSession(cleanupPending = false)
            return false
        }
        val ledgerEvictedRefs = ephemeralCleanupLedger.replace(
            sessionId = launchPayloadTrace.sessionId,
            fileRefs = retirement.pendingFileRefs
        )
        val cleanupBeforePost = retirement.cleanupFileRefs + ledgerEvictedRefs
        if (cleanupBeforePost.isNotEmpty()) {
            bridge.retireFilePreviewTemporaryFiles(
                sessionId = launchPayloadTrace.sessionId,
                fileRefs = cleanupBeforePost.toList()
            )
        }
        // Editor results are admitted by a process-local exactly-once registry. Relaying them
        // through the platform cannot add a valid consumer, but can replay an already delivered
        // event. Attempt every action even if an unrelated local listener throws on an earlier one.
        val posted = raftFilePreviewPostComposerImageEvents(events)
        if (!posted) {
            logComposerImageHandoffRejected("event_post_failed", events.size)
            retireCurrentEphemeralSession(cleanupPending = true)
            return false
        }
        RaftFilePreviewLaunchPayloadStore.retire(launchPayloadTrace.sessionId)
        if (closePage) {
            pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
        }
        return true
    }
    fun postComposerImageResult(
        fileRef: String,
        previewUri: String?,
        actionId: String = payload.composerImageActionId,
        fileName: String = payload.composerImageFileName.ifBlank { payload.externalFileName.ifBlank { payload.name.ifBlank { "image.png" } } },
        mimeType: String = payload.composerImageMimeType.ifBlank { payload.externalMimeType.ifBlank { "image/png" } },
        compressed: Boolean = payload.composerImageCompressed,
        source: String = raftFilePreviewComposerImageEventSource(compressed),
        sizeBytes: Long? = payload.composerImageSizeBytes,
        replaceAttachmentId: String = payload.composerImageReplaceAttachmentId,
        closePage: Boolean = true,
        threadKey: String = payload.composerImageThreadKey,
        groupId: String = payload.composerImageGroupId,
        groupIndex: Int = payload.imageGalleryIndex.coerceAtLeast(0),
        groupTotal: Int = RaftImageEditGroupReconcile.resolveGroupTotal(groupId, payload.imageGallery.size)
    ): Boolean {
        val event =
            composerImageEventData(
                fileRef = fileRef,
                previewUri = previewUri,
                actionId = actionId,
                fileName = fileName,
                mimeType = mimeType,
                compressed = compressed,
                source = source,
                sizeBytes = sizeBytes,
                replaceAttachmentId = replaceAttachmentId,
                threadKey = threadKey,
                groupId = groupId,
                groupIndex = groupIndex,
                groupTotal = groupTotal
            ) ?: return false
        return postComposerImageEvents(
            listOf(event),
            closePage = closePage,
            threadKey = threadKey
        )
    }
    fun cleanupComposerImageTemporaryRefs(fileRefs: Collection<String>) {
        val refs =
            fileRefs
                .map(String::trim)
                .filter(String::isNotBlank)
                .toSet()
        if (refs.isNotEmpty()) {
            bridge.retireFilePreviewTemporaryFiles(
                sessionId = launchPayloadTrace.sessionId,
                fileRefs = refs.toList()
            )
        }
    }

    fun composerImageOperationRequestId(
        token: RaftFilePreviewComposerImageOperationToken,
        index: Int
    ): String =
        "${token.requestId}-item-${index.coerceAtLeast(0)}"

    suspend fun compressComposerImageFile(
        source: PlatformFile,
        token: RaftFilePreviewComposerImageOperationToken,
        index: Int
    ): Pair<PlatformFile?, Set<String>> {
        val sourceRef = source.fileRef?.trim()?.takeIf { it.isNotBlank() }
            ?: return null to emptySet()
        bridge.log("composer_image_compress_start index=$index sourceBytes=${source.sizeBytes ?: -1}")
        val response =
            bridge.compressThreadImage(
                fileRef = sourceRef,
                fileName = source.fileName.ifBlank { "image.png" },
                mimeType = source.mimeType?.ifBlank { "image/png" } ?: "image/png",
                requestId = composerImageOperationRequestId(token, index)
            )
        // A malformed host envelope may echo the input ref.  That ref is not a
        // generated JPEG and must remain available for a user retry; only refs
        // other than the source are eligible for cleanup on a failed attempt.
        val responseRefs =
            raftFilePreviewCompressionResponseFileRefs(response)
                .filterNot { it == sourceRef }
                .toSet()
        if (!composerImageOperationGate.isCurrent(token)) {
            bridge.log("composer_image_compress_result index=$index result=stale")
            return null to responseRefs
        }
        val parsed = parseRaftFilePreviewCompressedImageResult(response)
        bridge.log(
            "composer_image_compress_result index=$index sourceBytes=${source.sizeBytes ?: -1} " +
                "result=${if (parsed is RaftFilePreviewCompressedImageResult.Success) "success" else "failure"} " +
                "outputBytes=${(parsed as? RaftFilePreviewCompressedImageResult.Success)?.file?.sizeBytes ?: -1}"
        )
        return when (parsed) {
            is RaftFilePreviewCompressedImageResult.Success -> {
                val outputRef = parsed.file.fileRef?.trim().orEmpty()
                // Native must write a new object.  Reusing the source ref would make a later
                // retry observe a partially overwritten source and is therefore fail-closed.
                if (outputRef.isBlank() || outputRef == sourceRef) {
                    null to (responseRefs + outputRef).filterNot { it == sourceRef }.toSet()
                } else {
                    if (!trackEphemeralTemporaryFileRef(outputRef)) {
                        // The page/session may have been retired while the native bridge was
                        // running.  Do not let an otherwise valid JPEG escape that ownership
                        // fence; the helper has already requested ref retirement.
                        null to (responseRefs + outputRef)
                    } else {
                        parsed.file to emptySet()
                    }
                }
            }
            is RaftFilePreviewCompressedImageResult.Failure -> null to responseRefs
        }
    }

    fun composerImageEventsForPayload(
        eventPayload: RaftFilePreviewPayload
    ): List<JSONObject> {
        return raftFilePreviewComposerImageEventsForPayload(
            eventPayload = eventPayload,
            singleEvent = { groupId, groupIndex, groupTotal ->
                composerImageEventData(
                    fileRef = eventPayload.composerImageFileRef,
                    previewUri = eventPayload.composerImagePreviewUri.ifBlank { eventPayload.imageUrl },
                    actionId = eventPayload.composerImageActionId,
                    fileName = eventPayload.composerImageFileName.ifBlank {
                        eventPayload.externalFileName.ifBlank { eventPayload.name.ifBlank { "image.png" } }
                    },
                    mimeType = eventPayload.composerImageMimeType.ifBlank {
                        eventPayload.externalMimeType.ifBlank { "image/png" }
                    },
                    compressed = eventPayload.composerImageCompressed,
                    source = raftFilePreviewComposerImageEventSource(eventPayload.composerImageCompressed),
                    sizeBytes = eventPayload.composerImageSizeBytes,
                    replaceAttachmentId = eventPayload.composerImageReplaceAttachmentId,
                    threadKey = eventPayload.composerImageThreadKey,
                    groupId = groupId,
                    groupIndex = groupIndex,
                    groupTotal = groupTotal
                )
            },
            galleryEvent = { index, image, groupId, groupTotal ->
                composerImageEventData(
                    fileRef = image.composerImageFileRef,
                    previewUri = image.composerImagePreviewUri.ifBlank { image.thumbnailUrl.orEmpty() },
                    actionId =
                        raftFilePreviewComposerImageGalleryActionId(
                            baseActionId = eventPayload.composerImageActionId,
                            attachmentId = image.attachmentId,
                            index = index
                        ),
                    fileName = image.name.ifBlank { "image.png" },
                    mimeType = image.mimeType.ifBlank { "image/png" },
                    compressed = image.composerImageCompressed,
                    source = raftFilePreviewComposerImageEventSource(image.composerImageCompressed),
                    sizeBytes = image.composerImageSizeBytes,
                    // Fresh picker galleries use a blank target so Settings/Thread consumers
                    // receive the legacy `complete` action.  A Thread editor gallery records an
                    // explicit remote slot in composerImageReplaceAttachmentId; carry that
                    // witness instead of deriving it from the synthetic local id.
                    replaceAttachmentId = image.composerImageReplaceAttachmentId,
                    threadKey = eventPayload.composerImageThreadKey,
                    groupId = groupId,
                    groupIndex = index,
                    groupTotal = groupTotal
                )
            }
        )
    }

    fun postComposerImageSelection() {
        // First statement on purpose: a missing tap log then means the click never reached
        // this handler, independent of every gate below.
        bridge.log("composer_image_done_tap finalizing=$composerImageFinalizing")
        if (composerImageFinalizing) {
            logComposerImageHandoffRejected("finalizing", 0)
            return
        }
        val token =
            composerImageOperationGate.begin(
                requestId = "${payload.composerImageActionId.ifBlank { launchPayloadTrace.sessionId }}-done"
            )
        if (token == null) {
            logComposerImageHandoffRejected("operation_busy", 0)
            return
        }
        bridge.log(
            "composer_image_done_start gallery=${payload.imageGallery.size} " +
                "compress=${payload.composerImageCompressAfterEdit} " +
                "sizeBytes=${payload.composerImageSizeBytes ?: -1}"
        )
        composerImageFinalizing = true
        val operationJob =
            coroutineScope.launch(start = CoroutineStart.LAZY) {
                val generatedRefs = mutableSetOf<String>()
                try {
                    var workingPayload = payload
                    val compressAfterEdit = workingPayload.composerImageCompressAfterEdit
                    if (workingPayload.imageGallery.isNotEmpty()) {
                        for ((index, image) in workingPayload.imageGallery.withIndex()) {
                            if (image.isComposerImageFinalized(compressAfterEdit)) continue
                            val source = image.toComposerImagePlatformFile()
                    val finalFileAndCleanup =
                                if (compressAfterEdit) {
                                    compressComposerImageFile(source, token, index)
                                } else {
                                    source to emptySet()
                                }
                            val finalFile = finalFileAndCleanup.first
                            if (finalFile == null || !composerImageOperationGate.isCurrent(token)) {
                                cleanupComposerImageTemporaryRefs(
                                    generatedRefs + finalFileAndCleanup.second
                                )
                                if (composerImageOperationGate.isCurrent(token)) {
                                    composerImageOperationGate.complete(token)
                                    composerImageFinalizing = false
                                    bridge.toast(composerImageCompressionFailed)
                                }
                                return@launch
                            }
                            if (compressAfterEdit) {
                                finalFile.fileRef?.trim()?.takeIf { it.isNotBlank() }?.let(generatedRefs::add)
                            }
                            workingPayload =
                                workingPayload.withComposerImageGalleryFinalResult(
                                    index = index,
                                    file = finalFile,
                                    compressed = compressAfterEdit
                                )
                        }
                    } else if (
                        !workingPayload.composerImageEditCompleted ||
                            (compressAfterEdit && !workingPayload.composerImageCompressed)
                    ) {
                        val source = workingPayload.toComposerImagePlatformFile()
                        val finalFileAndCleanup =
                            if (compressAfterEdit) {
                                compressComposerImageFile(source, token, 0)
                            } else {
                                source to emptySet()
                            }
                        val finalFile = finalFileAndCleanup.first
                        if (finalFile == null || !composerImageOperationGate.isCurrent(token)) {
                            cleanupComposerImageTemporaryRefs(
                                generatedRefs + finalFileAndCleanup.second
                            )
                            if (composerImageOperationGate.isCurrent(token)) {
                                composerImageOperationGate.complete(token)
                                composerImageFinalizing = false
                                bridge.toast(composerImageCompressionFailed)
                            }
                            return@launch
                        }
                        if (compressAfterEdit) {
                            finalFile.fileRef?.trim()?.takeIf { it.isNotBlank() }?.let(generatedRefs::add)
                        }
                        workingPayload =
                            workingPayload.withComposerImageFinalResult(
                                file = finalFile,
                                compressed = compressAfterEdit
                            )
                    }
                    if (!composerImageOperationGate.isCurrent(token)) {
                        cleanupComposerImageTemporaryRefs(generatedRefs)
                        return@launch
                    }
                    val events = composerImageEventsForPayload(workingPayload)
                    if (
                        events.isEmpty() ||
                            (workingPayload.imageGallery.isNotEmpty() &&
                                events.size != workingPayload.imageGallery.size)
                    ) {
                        cleanupComposerImageTemporaryRefs(generatedRefs)
                        retireCurrentEphemeralSession(cleanupPending = false)
                        composerImageOperationGate.complete(token)
                        composerImageFinalizing = false
                        bridge.toast(composerImageCompressionFailed)
                        return@launch
                    }
                    val posted =
                        postComposerImageEvents(
                            events = events,
                            threadKey = workingPayload.composerImageThreadKey
                        )
                    if (!posted) {
                        composerImageOperationGate.complete(token)
                        composerImageFinalizing = false
                        // postComposerImageEvents already logged the reason; never leave Done
                        // looking like a dead button.
                        bridge.toast(composerImageHandoffFailed)
                        return@launch
                    }
                    // Commit page-local payload only after registry admission and event relay
                    // both succeed. A stale/failed post may retire generated refs; writing the
                    // working snapshot before that point would leave the UI pointing at files
                    // that have already been cleaned up.
                    payload = workingPayload
                    composerImageOperationGate.complete(token)
                    composerImageFinalizing = false
                } catch (cancelled: CancellationException) {
                    composerImageOperationGate.cancel(token)
                    cleanupComposerImageTemporaryRefs(generatedRefs)
                    throw cancelled
                } catch (error: Throwable) {
                    logComposerImageHandoffRejected("exception_${error::class.simpleName.orEmpty()}", 0)
                    composerImageOperationGate.complete(token)
                    cleanupComposerImageTemporaryRefs(generatedRefs)
                    if (composerImageOperationGate.activeToken() == null) {
                        composerImageFinalizing = false
                        bridge.toast(composerImageCompressionFailed)
                    }
                } finally {
                    if (activeComposerImageOperationJob.value === currentCoroutineContext()[Job]) {
                        activeComposerImageOperationJob.value = null
                    }
                }
            }
        activeComposerImageOperationJob.value = operationJob
        operationJob.start()
    }

    fun requestComposerImageEditSave() {
        if (composerImageEditSaving || composerImageFinalizing) return
        val captureView = composerImageEditCaptureSlot.value.ref
        if (captureView == null) {
            bridge.toast(imageEditorLoading)
            return
        }
        val token =
            composerImageOperationGate.begin(
                requestId = "${payload.composerImageActionId.ifBlank { launchPayloadTrace.sessionId }}-save"
            ) ?: return
        composerImageEditSaving = true
        val captureTerminal = atomic(false)
        // CMP: the editor subtree is recorded into a GraphicsLayer (Modifier.raftCaptureRef) and
        // encoded to a cache PNG, replacing Kuikly `toImage(ImageType.FILE, 1)`. The capture runs
        // NonCancellable so a produced file always reaches the gate check below for cleanup.
        val onCaptured: (RaftViewCaptureResult) -> Unit = toImage@{ result ->
            if (!captureTerminal.compareAndSet(false, true)) return@toImage
            val fileRef = result.fileRef?.trim().orEmpty()
            // The capture has no cancellation handle. If the page went away while the snapshot
            // was being produced, retire the late file but never touch page state.
            if (!composerImageOperationGate.isCurrent(token)) {
                fileRef.takeIf { it.isNotBlank() }?.let { ref ->
                    cleanupComposerImageTemporaryRefs(listOf(ref))
                }
                return@toImage
            }
            if (fileRef.isBlank()) {
                fileRef.takeIf { it.isNotBlank() }?.let { ref ->
                    cleanupComposerImageTemporaryRefs(listOf(ref))
                }
                composerImageOperationGate.complete(token)
                composerImageEditSaving = false
                bridge.toast(result.errorMessage.orEmpty().ifBlank { imageEditorExportFailed })
                return@toImage
            }
            if (!trackEphemeralTemporaryFileRef(fileRef)) {
                // The session can retire between the gate check and registry admission. The
                // helper already requested ref retirement; only reset UI while this token is
                // still live.
                if (composerImageOperationGate.complete(token)) {
                    composerImageEditSaving = false
                    bridge.toast(composerImageCompressionFailed)
                }
                return@toImage
            }
            val editPayload = payload
            val source =
                PlatformFile(
                    id = "composer-editor-${fileRef.hashCode().toUInt().toString(16)}",
                    fileName = editPayload.currentComposerImageFileName().toRaftSnapshotPngFileName(),
                    mimeType = RaftSnapshotMimeType,
                    previewUri = fileRef,
                    fileRef = fileRef,
                    source = RAFT_FILE_PREVIEW_IMAGE_EDITOR_SOURCE
                )
            val operationJob =
                coroutineScope.launch(start = CoroutineStart.LAZY) {
                    val cleanupRefs = mutableSetOf(fileRef)
                    try {
                        val finalFile: PlatformFile
                        val compressed: Boolean
                        if (editPayload.composerImageCompressAfterEdit) {
                            val compressedResult = compressComposerImageFile(source, token, 0)
                            cleanupRefs += compressedResult.second
                            finalFile = compressedResult.first ?: run {
                                cleanupComposerImageTemporaryRefs(cleanupRefs)
                                composerImageOperationGate.complete(token)
                                composerImageEditSaving = false
                                bridge.toast(composerImageCompressionFailed)
                                return@launch
                            }
                            compressed = true
                        } else {
                            finalFile = source
                            compressed = false
                        }
                        // Keep every generated ref in the failure ledger until the delivery
                        // relay has accepted it.  The source PNG is always tracked above; a
                        // successful compressor adds a distinct JPEG that also needs cleanup if
                        // the page goes stale or the immediate-send relay is rejected.
                        finalFile.fileRef
                            ?.trim()
                            ?.takeIf { it.isNotBlank() }
                            ?.let(cleanupRefs::add)
                        if (!composerImageOperationGate.isCurrent(token)) {
                            cleanupComposerImageTemporaryRefs(cleanupRefs)
                            return@launch
                        }
                        val nextPayload = editPayload.withComposerImageFinalResult(finalFile, compressed)
                        if (!nextPayload.composerImageCanComplete) {
                            // Immediate-send previews have no composer consumer to update after
                            // this page closes.  Relay the exact next-payload fields first; only
                            // after registry admission + event delivery succeeds may page-local
                            // payload state point at the generated file.
                            val posted =
                                postComposerImageResult(
                                    fileRef = nextPayload.composerImageFileRef,
                                    previewUri = nextPayload.composerImagePreviewUri,
                                    actionId = nextPayload.composerImageActionId,
                                    fileName = nextPayload.composerImageFileName,
                                    mimeType = nextPayload.composerImageMimeType,
                                    compressed = compressed,
                                    source = raftFilePreviewComposerImageEventSource(compressed),
                                    sizeBytes = nextPayload.composerImageSizeBytes,
                                    replaceAttachmentId = nextPayload.composerImageReplaceAttachmentId,
                                    closePage = false,
                                    threadKey = nextPayload.composerImageThreadKey,
                                    groupId = nextPayload.composerImageGroupId,
                                    groupIndex = nextPayload.imageGalleryIndex.coerceAtLeast(0),
                                    groupTotal =
                                        RaftImageEditGroupReconcile.resolveGroupTotal(
                                            nextPayload.composerImageGroupId,
                                            nextPayload.imageGallery.size
                                        )
                                )
                            if (!posted) {
                                // postComposerImageEvents owns failure cleanup.  In particular,
                                // it must preserve a pending ref if a synchronous consumer
                                // claimed it before an unrelated listener threw; deleting the
                                // whole cleanup set here would race that consumer's transfer.
                                composerImageOperationGate.complete(token)
                                composerImageEditSaving = false
                                return@launch
                            }
                        }
                        // A completable session keeps the result for the caller's later Done;
                        // an immediate-send session reaches this point only after relay success.
                        // A page opened in the editor hands the edit over now (the preview's own
                        // Done path, which closes the page); if that fails it stays on the preview.
                        val handOver = composerImageEditFlow.saved()
                        payload = nextPayload.copy(composerImageOpensInEditor = false)
                        composerImageEditSaving = false
                        composerImageOperationGate.complete(token)
                        if (!nextPayload.composerImageCanComplete) {
                            pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
                        } else if (handOver) {
                            postComposerImageSelection()
                        }
                    } catch (cancelled: CancellationException) {
                        composerImageOperationGate.cancel(token)
                        cleanupComposerImageTemporaryRefs(cleanupRefs)
                        throw cancelled
                    } catch (_: Throwable) {
                        composerImageOperationGate.complete(token)
                        cleanupComposerImageTemporaryRefs(cleanupRefs)
                        composerImageEditSaving = false
                        bridge.toast(composerImageCompressionFailed)
                    } finally {
                        if (activeComposerImageOperationJob.value === currentCoroutineContext()[Job]) {
                            activeComposerImageOperationJob.value = null
                        }
                    }
                }
            activeComposerImageOperationJob.value = operationJob
            operationJob.start()
        }
        coroutineScope.launch {
            withContext(NonCancellable) {
                val result =
                    try {
                        captureView.captureToPngFile()
                    } catch (error: Throwable) {
                        RaftViewCaptureResult(fileRef = null, errorMessage = error.message)
                    }
                onCaptured(result)
            }
        }
    }
    DisposableEffect(launchPayloadTrace.sessionId, launchPayloadTrace.routeKind) {
        onDispose {
            // Invalidate callbacks before retiring the ephemeral registry. Cancellation then
            // reaches BridgeModule's invokeOnCancellation, which asks each host to cancel its
            // request-id keyed codec operation and remove its output.
            composerImageOperationGate.retire()
            activeComposerImageOperationJob.value?.cancel()
            activeComposerImageOperationJob.value = null
            if (launchPayloadTrace.routeKind == RaftFilePreviewRouteEphemeral) {
                retireCurrentEphemeralSession(cleanupPending = false)
            } else {
                RaftFilePreviewLaunchPayloadStore.retire(launchPayloadTrace.sessionId)
            }
        }
    }
    // The centre's row stands in for this page's own progress when the centre owns the run.
    val centerActiveEntry = centerEntry?.takeIf { centerOwnsActiveDownload }
    val shownDownloadStatus =
        when (centerActiveEntry?.status) {
            RaftDownloadStatus.Paused -> "paused"
            RaftDownloadStatus.Downloading -> "downloading"
            else -> downloadStatus
        }
    val liveDownloadView =
        centerActiveEntry?.toFilePreviewDownloadView()
            ?: raftFilePreviewDownloadView(
                status = downloadStatus,
                progress = downloadProgress,
                errorMessage = downloadMessage.ifBlank { null }
            )
    // A fast download keeps its panel up for a moment instead of flashing; a stop clears it at once.
    val downloadView =
        rememberRaftHeldDownloadView(
            view = liveDownloadView,
            hold = downloadMessage != downloadStopped && centerEntry?.status != RaftDownloadStatus.Cancelled
        )
    val downloadUiState = raftFilePreviewDownloadUiState(visiblePublicDownloadState, shownDownloadStatus)
    val downloadActive = downloadUiState == RaftFilePreviewDownloadUiState.Downloading
    val savedFile =
        remember(savedFileHost, centerEntry?.status, centerEntry?.localUri, downloadActive, savedFileRecheck) {
            raftFilePreviewSavedFile(centerEntry, downloading = downloadActive, host = savedFileHost)
        }
    fun requestSavedFileAction(reveal: Boolean) {
        val host = savedFileHost ?: return
        val file = savedFile ?: return
        coroutineScope.launch {
            val done = if (reveal) host.reveal(file.uri) else host.open(file.uri)
            if (!done) {
                if (!host.exists(file.uri)) {
                    // Moved or deleted since: back to Download.
                    savedFileRecheck += 1
                } else {
                    bridge.toast(unableToOpenAttachment)
                }
            }
        }
    }
    // The page's close path: the header back button, and a swipe down on the image viewer.
    fun closePreviewPage() {
        if (launchPayloadTrace.routeKind == RaftFilePreviewRouteEphemeral) {
            retireCurrentEphemeralSession(cleanupPending = false)
        } else {
            RaftFilePreviewLaunchPayloadStore.retire(launchPayloadTrace.sessionId)
        }
        pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME).closePage()
    }
    // Exit composer image edit mode before popping the file preview lightbox / page.
    RaftBackHandler(
        enabled = composerImageEditMode,
        label = "file_preview_composer_image_editor",
        blocksBackSwipe = false,
    ) {
        if (composerImageEditFlow.back(saving = composerImageEditSaving)) {
            closePreviewPage()
        }
    }
    ProvideRaftPushedPaneDepth(
        pushed = composerImageEditMode,
        onNavigateBack = {
            if (composerImageEditFlow.back(saving = composerImageEditSaving)) {
                closePreviewPage()
            }
        },
    ) {
    RaftFilePreviewPageScaffold(
        title = if (composerImageEditMode) stringResource(Res.string.file_preview_editor_title) else payload.previewHeaderTitle(),
        // A long press on the title copies the file name (not the editor title or a stand-in).
        titleCopyText = if (composerImageEditMode) null else payload.previewHeaderCopyText(),
        titleBadge =
            if (showsVideoOriginalBadge(payload.videoEncoding)) {
                { VideoOriginalBadge(payload.videoEncoding) }
            } else {
                null
            },
        subtitle = if (composerImageEditMode) null else payload.previewHeaderSubtitle(),
        iconName = if (composerImageEditMode) RaftLucideIconName.Pencil else payload.previewIconName(),
        onBack = {
            if (composerImageEditFlow.back(saving = composerImageEditSaving)) {
                closePreviewPage()
            }
        },
        contentPadding = 0.dp,
        trailingContent =
            if (composerImageEditMode) {
                {
                    RaftFilePreviewImageEditorHistoryActions(
                        state = composerImageEditorState,
                        saving = composerImageEditSaving,
                    )
                }
            } else {
                null
            },
        overflowMenuItems =
            if (composerImageEditMode) {
                emptyList()
            } else listOfNotNull(
                // task #188: only HTML attachments get a desktop-mode toggle.
                if (payload.kind == "html") {
                    RaftUiMenuItem(
                        id = RaftFilePreviewDesktopModeActionId,
                        // A constant action label: `selected` already renders the checkmark, so
                        // swapping the text to "Adaptive mode" while desktop mode was ON read like
                        // "currently adaptive" (caught on device, Android 12).
                        label = stringResource(Res.string.file_preview_desktop_mode_off),
                        icon = RaftLucideIconName.Monitor,
                        selected = htmlDesktopMode
                    )
                } else {
                    null
                },
                // The body itself is selectable in place; this copies the whole source.
                if (payload.selectableSourceText() != null) {
                    RaftUiMenuItem(
                        id = RaftFilePreviewCopyTextActionId,
                        label =
                            stringResource(
                                if (payload.kind == "markdown") {
                                    Res.string.thread_action_copy_markdown
                                } else {
                                    Res.string.file_preview_action_copy_text
                                }
                            ),
                        icon = RaftLucideIconName.Copy
                    )
                } else {
                    null
                },
                // ⋯ > Edit (artin, task #32): the conversation that shows this image opens the
                // editor; the edited copy goes into its composer (RaftViewerImageEdit.kt).
                if (payload.offersViewerImageEdit()) raftViewerImageEditMenuItem() else null,
                if (photosActionState != RaftFilePreviewPhotosActionState.Hidden) {
                    RaftUiMenuItem(
                        id = RaftFilePreviewSaveToPhotosActionId,
                        label =
                            stringResource(
                                when (photosActionState) {
                                    RaftFilePreviewPhotosActionState.Saving ->
                                        Res.string.thread_image_preview_saving_to_photos
                                    RaftFilePreviewPhotosActionState.Retry ->
                                        Res.string.thread_image_preview_retry_save_to_photos
                                    else -> Res.string.thread_image_preview_save_to_photos
                                }
                            ),
                        icon = RaftLucideIconName.Save,
                        loading = photosActionState == RaftFilePreviewPhotosActionState.Saving,
                        enabled =
                            photosActionState == RaftFilePreviewPhotosActionState.Save ||
                                photosActionState == RaftFilePreviewPhotosActionState.Retry
                    )
                } else {
                    null
                },
                if (canOpenComments) {
                    RaftUiMenuItem(
                        id = RaftFilePreviewCommentsActionId,
                        label = stringResource(Res.string.file_preview_action_comments),
                        icon = RaftLucideIconName.Comment
                    )
                } else {
                    null
                },
                if (canOpenWith && downloadUiState != null) {
                    RaftUiMenuItem(
                        id = RaftFilePreviewOpenWithActionId,
                        label = raftFilePreviewOverflowActionLabel(payload, downloadUiState, actionTerms),
                        icon = RaftLucideIconName.ExternalLink,
                        enabled = !exportInProgress && raftFilePreviewCanStartExternalOperation(downloadStatus)
                    )
                } else {
                    null
                },
                // The PDF viewer and the video player replace the file page, so Download stays
                // reachable here (Open with above is "open in another app").
                if (raftFilePreviewOverflowShowsDownload(payload.kind, canOpenWith, downloadUiState)) {
                    RaftUiMenuItem(
                        id = RaftFilePreviewDownloadActionId,
                        label = actionTerms.download,
                        icon = RaftLucideIconName.Download,
                        enabled = !exportInProgress && raftFilePreviewCanStartExternalOperation(downloadStatus)
                    )
                } else {
                    null
                },
                if (
                    raftFilePreviewOverflowShowsShare(
                        canOpenWith = canOpenWith,
                        downloadState = downloadUiState,
                        supportsAttachmentShare =
                            supportsPublicDownloadReadback && raftFilePreviewPayloadSupportsRemoteShare(payload),
                        previewPreparing = raftFilePreviewPdfIsPreparing(payload, pdfState)
                    )
                ) {
                    RaftUiMenuItem(
                        id = RaftFilePreviewShareActionId,
                        label = stringResource(Res.string.common_share),
                        icon = RaftLucideIconName.Share2,
                        enabled = !exportInProgress && raftFilePreviewCanStartExternalOperation(downloadStatus)
                    )
                } else {
                    null
                },
                if (
                    canOpenWith &&
                    supportsPrivateAttachmentExport &&
                    visiblePublicDownloadState is RaftFilePreviewPublicDownloadState.Downloaded
                ) {
                    RaftUiMenuItem(
                        id = RaftFilePreviewSaveToFilesActionId,
                        label =
                            stringResource(
                                if (exportInProgress) {
                                    Res.string.file_preview_action_saving_to_files
                                } else {
                                    Res.string.file_preview_action_save_to_files
                                }
                            ),
                        icon = RaftLucideIconName.Download,
                        loading = exportInProgress,
                        enabled = !exportInProgress && raftFilePreviewCanStartExternalOperation(downloadStatus)
                    )
                } else {
                    null
                },
                if (canOpenWith && downloadUiState == RaftFilePreviewDownloadUiState.Downloaded) {
                    RaftUiMenuItem(
                        id = RaftFilePreviewDeleteDownloadActionId,
                        label = stringResource(Res.string.file_preview_action_delete_downloaded),
                        icon = RaftLucideIconName.Trash2
                    )
                } else {
                    null
                }
            ),
        onOverflowMenuSelect = { id ->
            when (id) {
                RaftViewerImageMenuEditId ->
                    if (raftPostViewerImageEditRequest(payload.viewerShownAttachmentId())) {
                        closePreviewPage()
                    } else {
                        // No open conversation shows this image any more: stay here.
                        bridge.toast(viewerImageEditUnavailableLabel)
                    }
                RaftFilePreviewSaveToPhotosActionId -> requestExternalSave(toPhotos = true)
                RaftFilePreviewCommentsActionId -> openAttachmentComments()
                RaftFilePreviewOpenWithActionId -> requestExternalOpen()
                RaftFilePreviewDownloadActionId -> requestExternalSave()
                RaftFilePreviewShareActionId -> requestExternalOpen(share = true)
                RaftFilePreviewSaveToFilesActionId -> requestExternalSave(exportPrivateDownload = true)
                RaftFilePreviewDeleteDownloadActionId -> requestDeleteDownload()
                // task #188: toggle the HTML desktop viewport. Selection goes through this one
                // dispatcher; RaftUiMenuItem itself is data-only.
                // The reload itself lives next to the WebView (RaftFilePreviewPayloadContent),
                // which is a separate composable and reloads when this prop changes.
                RaftFilePreviewDesktopModeActionId -> htmlDesktopMode = !htmlDesktopMode
                RaftFilePreviewCopyTextActionId ->
                    payload.selectableSourceText()?.let { text ->
                        bridge.copyToPasteboard(text)
                        bridge.toast(copiedLabel)
                    }
            }
        }
    ) {
        val primaryActionEnabled =
            downloadUiState != null &&
                downloadUiState != RaftFilePreviewDownloadUiState.Downloading &&
                !exportInProgress &&
                raftFilePreviewCanStartExternalOperation(downloadStatus)
        if (composerImageEditMode) {
            RaftFilePreviewComposerImageEditor(
                payload = payload,
                state = composerImageEditorState,
                saving = composerImageEditSaving,
                onCaptureRef = onComposerImageEditCaptureRef,
                onDone = ::requestComposerImageEditSave,
                onEditorTimingLog = { line -> bridge.log(line) },
                modifier = Modifier.weight(1f).fillMaxWidth()
            )
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                RaftFilePreviewPayloadContent(
                    payload = payload,
                    onOpenUrl = {},
                    htmlDesktopMode = htmlDesktopMode,
                    videoComments =
                        if (payload.supportsAttachmentComments() && payload.supportsVideoTimestampComments()) {
                            val commentsState = attachmentCommentsState
                            RaftFilePreviewVideoComments(
                                commentMode = commentsState != null && commentsState.page?.viewer?.canComment != false,
                                hasTimestampAnchor = commentsState?.hasVideoTimestampAnchor == true,
                                jumpRequest = videoCommentJump,
                                onAttachTimestamp = { timeSeconds ->
                                    attachmentCommentsState = attachmentCommentsState?.withPendingVideoTimestamp(timeSeconds)
                                }
                            )
                        } else {
                            null
                        },
                    downloadStatusLabel =
                        when (shownDownloadStatus) {
                            "downloading", "paused" ->
                                raftFilePreviewLocalizedActiveDownloadStatusLabel(downloadProgress, shownDownloadStatus)
                            "failed" -> downloadMessage.ifBlank { downloadFailed }
                            else -> null
                        },
                    downloadInProgress = downloadActive,
                    downloadPaused = shownDownloadStatus == "paused",
                    downloadView = downloadView,
                    downloadState = downloadUiState,
                    primaryActionEnabled = primaryActionEnabled,
                    savedFileActions =
                        savedFile?.takeIf { canOpenWith }?.let {
                            RaftFilePreviewSavedFileActions(
                                revealLabel = raftFilePreviewRevealActionLabel(savedFileHost?.revealsInFinder == true, savedFileTerms),
                                openLabel = actionTerms.open,
                                message = raftFilePreviewSavedToFolderMessage(it.folderName, savedFileTerms),
                                onReveal = { requestSavedFileAction(reveal = true) },
                                onOpen = { requestSavedFileAction(reveal = false) },
                            )
                        },
                    onDownload =
                        if (canOpenWith) {
                            when (raftFilePreviewPrimaryAction(downloadUiState)) {
                                RaftFilePreviewPrimaryAction.Save -> ({ requestExternalSave() })
                                RaftFilePreviewPrimaryAction.Open -> ({ requestExternalOpen() })
                                null -> ({})
                            }
                        } else {
                            null
                        },
                    onPauseDownload = { requestDownloadControl("pause") },
                    onResumeDownload = { requestDownloadControl("resume") },
                    onStopDownload = { requestDownloadControl("stop") },
                    onImageGalleryIndexChange = ::selectImageGalleryIndex,
                    onImageGalleryVisibleIndexChange = { liveGalleryPageIndex.value = it },
                    imageGalleryPagePayload = { index ->
                        payload.withImageGalleryIndex(index, imageGalleryResolutionState.resolvedPayloadByAttachmentId)
                    },
                    onImageSwipeDismiss = ::closePreviewPage,
                    pdfState = pdfState,
                    onPdfRenderError = ::onPdfRenderError,
                    onPdfRendered = ::onPdfRendered,
                    onPdfRetry = ::retryPdf,
                    onImageRetry = ::retryFullImage,
                    onImageLoadError = ::onFullImageLoadError,
                    onImageDecoded = { attachmentId, imageUrl ->
                        previewImageDecodeTracker.onImageDecoded(attachmentId, imageUrl)?.let(bridge::log)
                    },
                    onOpenInOtherApp = if (canOpenWith) ({ requestExternalOpen() }) else null,
                    onLocalVideoSourceFailed = { failedLocalUri ->
                        RaftAttachmentLocalPlaybackUriCache.evict(attachmentOwner, attachmentCacheId)
                        bypassedLocalMediaUris = bypassedLocalMediaUris + failedLocalUri
                        if (payload.kind == "video" && payload.videoUrl == failedLocalUri) {
                            payload = payload.copy(kind = "loading", requestedKind = if (payload.audioOnly) "audio" else "video", videoUrl = null)
                        }
                    },
                    onRetryLoad =
                        if (payload.canRetryPreviewLoad()) {
                            { payload = payload.withPreviewReload() }
                        } else {
                            null
                        },
                    onShare =
                        if (raftFilePreviewShowsShareAction(canOpenWith, downloadUiState)) {
                            { requestExternalOpen(share = true) }
                        } else {
                            null
                        },
                    modifier = Modifier.fillMaxSize()
                )
                RaftFilePreviewImageGalleryCacheKeepAlive(
                    entries =
                        payload.imageGalleryKeepAliveEntries(
                            imageGalleryResolutionState.resolvedPayloadByAttachmentId
                        ),
                    maxDecodeEdgePx = rememberRaftDisplayImageDecodeEdgePx(),
                )
            }
            RaftFilePreviewComposerImageActionBar(
                payload = payload,
                // Finalization is asynchronous; keep the action visibly disabled while the
                // in-flight operation owns the session, in addition to the function-level
                // duplicate guard.
                enabled = !downloadActive && !composerImageFinalizing,
                onEdit = {
                    val targetIndex = liveGalleryPageIndex.value
                    if (
                        payload.imageGallery.size > 1 &&
                        targetIndex in payload.imageGallery.indices &&
                        targetIndex != payload.imageGalleryIndex
                    ) {
                        selectImageGalleryIndex(targetIndex)
                    }
                    composerImageEditMode = true
                },
                onComplete = ::postComposerImageSelection,
                onOriginalImageChange = { enabled ->
                    payload = payload.withComposerOriginalImage(enabled)
                },
            )
        }
        // A phone's line for the drafts, under the video whether the comments are open or not.
        if (videoCommentDraftsEnabled && attachmentCommentsState?.page?.viewer?.canComment != false) {
            commentDrafts.drafts?.let { drafts ->
                RaftAttachmentCommentDraftStatusLine(
                    state = drafts,
                    onSend = commentDrafts::sendAll,
                    onRetryLoad = commentDrafts::reload,
                    // With the comments open, their panel is under the line and clears the bar itself.
                    bottomSafeArea = if (attachmentCommentsState == null) raftBottomSafeAreaPadding() else 0.dp,
                )
            }
        }
        commentDrafts.deleteAsked?.let {
            RaftAttachmentCommentDeleteImageDraftDialog(
                onConfirm = commentDrafts::confirmDelete,
                onDismiss = commentDrafts::dismissDelete,
            )
        }
        attachmentCommentsState?.let { state ->
            RaftFilePreviewAttachmentCommentsPanel(
                state = state,
                onClose = ::closeAttachmentComments,
                drafts = if (videoCommentDraftsEnabled) commentDrafts.drafts else null,
                onOpenDraft = commentDrafts::openDraft,
                onDeleteDraft = commentDrafts::delete,
                // Only a server with the drafts routes takes a comment's images: an older one would
                // post an image-only comment as "[1 attachment]" with no image.
                onAddImage =
                    if (attachmentCommentTakesImages(commentImageChannelId(), commentDrafts.drafts)) ::addCommentImages else null,
                onRemoveImage = ::removeCommentImage,
                onDraftChange = { draft ->
                    attachmentCommentsState =
                        attachmentCommentsState
                            ?.takeIf { it.attachment.id == state.attachment.id }
                            ?.withAttachmentCommentEditorValue(draft)
                },
                onRetry = ::reloadAttachmentComments,
                onSend = ::sendAttachmentComment,
                onClearAnchor = {
                    attachmentCommentsState =
                        attachmentCommentsState
                            ?.takeIf { it.attachment.id == state.attachment.id }
                            ?.withoutPendingAnchor()
                },
                onAnchorJump =
                    if (payload.supportsVideoTimestampComments()) {
                        { anchor -> videoCommentJump = videoCommentJump.nextVideoTimestampJump(anchor) ?: videoCommentJump }
                    } else {
                        null
                    },
                routeOwnerProvider = { sharedStores.currentAuthenticatedRouteOwner(storeScope) },
                fetchCommentImageUrls = { ids ->
                    fetchRaftFilePreviewCommentImageUrls(
                        operationScope = remoteOperationScope?.takeIf { remoteAuthorityCurrent },
                        ids = ids,
                        log = bridge::log,
                    )
                },
                resolveCommentImageFullUrl = { attachmentId ->
                    resolveRaftFilePreviewCommentImageTarget(
                        operationScope = remoteOperationScope?.takeIf { remoteAuthorityCurrent },
                        owner = sharedStores.currentAuthenticatedRouteOwner(storeScope)?.normalizedOrNull(),
                        attachmentId = attachmentId,
                        forceRefresh = false,
                        log = bridge::log,
                    )?.url
                },
                resolveCommentImageTarget = { attachmentId, forceRefresh ->
                    resolveRaftFilePreviewCommentImageTarget(
                        operationScope = remoteOperationScope?.takeIf { remoteAuthorityCurrent },
                        owner = sharedStores.currentAuthenticatedRouteOwner(storeScope)?.normalizedOrNull(),
                        attachmentId = attachmentId,
                        forceRefresh = forceRefresh,
                        log = bridge::log,
                    )
                },
                invalidateCommentImageUrl = { attachmentId, failedUrl ->
                    sharedStores.currentAuthenticatedRouteOwner(storeScope)?.normalizedOrNull()?.let { owner ->
                        raftFilePreviewAttachmentUrlCache().invalidate(
                            key = RaftFilePreviewAttachmentUrlCacheKey(owner, attachmentId.trim(), "inline"),
                            expectedUrl = failedUrl,
                        )
                    }
                },
                logger = bridge::log,
            )
        }
    }
    }
}

/** The picker's tag for a comment's images (the native picker keys its temporary files by it). */
internal const val AttachmentCommentImagePickerChannel = "attachment-comment-images"

/** The drafts routes through the preview's authenticated operation boundary. */
private class RaftFilePreviewCommentDraftsGateway(
    private val attachmentId: String,
    private val operationScope: () -> RaftFilePreviewRemoteOperationScope?,
    private val log: (String) -> Unit,
) : RaftAttachmentCommentDraftsGateway {
    private suspend fun <T> call(block: suspend (RaftThreadApiClient) -> ThreadApiResult<T>): ThreadApiResult<T>? {
        val scope = operationScope() ?: return null
        return (scope.runThreadApi(diagnosticsLogger = log) { api -> block(api) } as? DataResult.Content)?.data
    }

    override suspend fun load(): ThreadApiResult<List<ThreadAttachmentCommentDraft>>? =
        call { it.attachmentCommentDrafts(attachmentId) }

    override suspend fun save(draftId: String?, input: ThreadAttachmentCommentDraftInput): ThreadApiResult<ThreadAttachmentCommentDraft>? =
        call { it.saveAttachmentCommentDraft(attachmentId, draftId, input) }

    override suspend fun delete(draftId: String): ThreadApiResult<Unit>? =
        call { it.deleteAttachmentCommentDraft(attachmentId, draftId) }

    override suspend fun send(draftIds: List<String>): ThreadApiResult<ThreadAttachmentCommentDraftSendResult>? =
        call { it.sendAttachmentCommentDrafts(attachmentId, draftIds) }
}

private suspend fun fetchRaftFilePreviewCommentImageUrls(
    operationScope: RaftFilePreviewRemoteOperationScope?,
    ids: List<String>,
    log: (String) -> Unit,
): ThreadApiResult<Map<String, ThreadAttachmentOpenTarget>> {
    val scope = operationScope ?: return ThreadApiResult.Failure(code = 401)
    val authorityResult =
        scope.runThreadApi(diagnosticsLogger = { message -> log("file_preview_comment_image_api $message") }) { threadApi ->
            threadApi.attachmentUrls(DataRequestPriority.Visible, ids)
        }
    return (authorityResult as? DataResult.Content)?.data ?: ThreadApiResult.Failure(code = 401)
}

private suspend fun resolveRaftFilePreviewCommentImageTarget(
    operationScope: RaftFilePreviewRemoteOperationScope?,
    owner: AuthenticatedRouteOwner?,
    attachmentId: String,
    forceRefresh: Boolean,
    log: (String) -> Unit,
): ThreadAttachmentOpenTarget? =
    resolveAttachmentLightboxTarget(
        owner = owner,
        attachmentId = attachmentId,
        forceRefresh = forceRefresh,
        priority = DataRequestPriority.Foreground,
        fetchUrl = { priority, cleanId ->
            val scope = operationScope ?: return@resolveAttachmentLightboxTarget ThreadApiResult.Failure(code = 401)
            val authorityResult =
                scope.runThreadApi(diagnosticsLogger = { message -> log("file_preview_comment_lightbox_api $message") }) { threadApi ->
                    threadApi.attachmentUrl(priority, cleanId, disposition = "inline")
                }
            (authorityResult as? DataResult.Content)?.data ?: ThreadApiResult.Failure(code = 401)
        },
        onFailure = { response ->
            log("file_preview_comment_lightbox status=url_failed attachmentId=${attachmentId.trim().take(8)} code=${response.code}")
        },
    )

/**
 * The attachment comments sheet under the preview: the web phone sheet's panel
 * ([RaftAttachmentCommentsPanel]) on half of the preview's height.
 */
@Composable
internal fun RaftFilePreviewAttachmentCommentsPanel(
    state: ThreadAttachmentCommentsDialogState,
    onClose: () -> Unit,
    onDraftChange: (TextFieldValue) -> Unit,
    onRetry: () -> Unit,
    onSend: () -> Unit,
    onClearAnchor: () -> Unit,
    onAnchorJump: ((ThreadAttachmentCommentAnchor) -> Unit)? = null,
    drafts: RaftAttachmentCommentDraftsState? = null,
    onOpenDraft: ((ThreadAttachmentCommentDraft) -> Unit)? = null,
    onDeleteDraft: ((ThreadAttachmentCommentDraft) -> Unit)? = null,
    onAddImage: (() -> Unit)? = null,
    onRemoveImage: ((String) -> Unit)? = null,
    routeOwnerProvider: () -> AuthenticatedRouteOwner? = { null },
    fetchCommentImageUrls: (suspend (List<String>) -> ThreadApiResult<Map<String, ThreadAttachmentOpenTarget>>)? = null,
    resolveCommentImageFullUrl: (suspend (String) -> String?)? = null,
    resolveCommentImageTarget: (suspend (attachmentId: String, forceRefresh: Boolean) -> ThreadAttachmentOpenTarget?)? = null,
    invalidateCommentImageUrl: ((attachmentId: String, failedUrl: String) -> Unit)? = null,
    logger: (String) -> Unit = {},
    modifier: Modifier =
        Modifier
            .fillMaxWidth()
            .raftImeAwareSheetHeight(RaftFilePreviewCommentsSheetHeightFraction, bottomSafeArea = raftBottomSafeAreaPadding())
) {
    val coroutineScope = rememberCoroutineScope()
    val currentRouteOwnerProvider by rememberUpdatedState(routeOwnerProvider)
    val currentFetchCommentImageUrls by rememberUpdatedState(fetchCommentImageUrls)
    val currentResolveCommentImageFullUrl by rememberUpdatedState(resolveCommentImageFullUrl)
    val currentResolveCommentImageTarget by rememberUpdatedState(resolveCommentImageTarget)
    val currentInvalidateCommentImageUrl by rememberUpdatedState(invalidateCommentImageUrl)
    val currentLogger by rememberUpdatedState(logger)
    val hasFetchCommentImageUrls = fetchCommentImageUrls != null
    val inlineImageFallbackStateHolder =
        remember(state.attachment.id) { mutableStateOf(ThreadInlineImageFallbackState()) }
    val inlineImageBatcher =
        remember(coroutineScope, state.attachment.id, hasFetchCommentImageUrls) {
            if (!hasFetchCommentImageUrls) {
                null
            } else {
                ThreadInlineAttachmentUrlBatcher(
                    coroutineScope = coroutineScope,
                    ownerProvider = { currentRouteOwnerProvider() },
                    fetchBatch = { ids ->
                        currentFetchCommentImageUrls?.invoke(ids) ?: ThreadApiResult.Failure(code = 401)
                    },
                    readState = { inlineImageFallbackStateHolder.value },
                    writeState = { next -> inlineImageFallbackStateHolder.value = next },
                    logger = { line -> currentLogger(line) },
                )
            }
        }
    val inlineImageFallbackHost =
        inlineImageBatcher?.let { batcher ->
            ThreadInlineImageFallbackHost(
                state = inlineImageFallbackStateHolder.value,
                requestFallback = batcher::request,
                onFallbackError = batcher::invalidateAndRetry,
                retryFallback = batcher::retry,
                peekCachedUrl = batcher::peekCachedUrl,
                peekCachedTarget = batcher::peekCachedTarget,
                upgradeToThumbnail = batcher::upgradeToThumbnail,
            )
        }
    var commentImageLightboxRequest by remember(state.attachment.id) {
        mutableStateOf<RaftImageLightboxRequest?>(null)
    }
    val effectiveFallbackHost = inlineImageFallbackHost ?: LocalThreadInlineImageFallbackHost.current
    CompositionLocalProvider(LocalThreadInlineImageFallbackHost provides effectiveFallbackHost) {
        RaftAttachmentCommentsPanel(
            state = state,
            onDraftChange = onDraftChange,
            onRetry = onRetry,
            onSend = onSend,
            onClose = onClose,
            onClearAnchor = onClearAnchor,
            onAnchorJump = onAnchorJump,
            drafts = drafts,
            onOpenDraft = onOpenDraft,
            onDeleteDraft = onDeleteDraft,
            onAddImage = onAddImage,
            onRemoveImage = onRemoveImage,
            bottomSafeArea = raftBottomSafeAreaPadding(),
            onOpenCommentImage = { comment, images, index ->
                commentImageLightboxRequest =
                    attachmentCommentImageLightboxRequest(
                        comment = comment,
                        images = images,
                        index = index,
                        inlineImageUrlLookup = { id ->
                            val image = images.firstOrNull { it.id == id }
                            val rasterOnly = image != null && isRasterOnlyImagePreview(image.mimeType, image.name)
                            val target =
                                effectiveFallbackHost?.peekCachedTarget?.invoke(id)
                                    ?: effectiveFallbackHost?.state?.resolvedTarget(id)
                            if (target != null) {
                                pickAttachmentLightboxPreviewUrl(target, rasterOnly = rasterOnly, preferRasterPreview = true)
                            } else if (!rasterOnly) {
                                effectiveFallbackHost?.peekCachedUrl?.invoke(id)
                                    ?: effectiveFallbackHost?.state?.resolvedUrls?.get(id)
                            } else {
                                null
                            }
                        },
                    )
            },
            modifier = modifier
        )
    }
    commentImageLightboxRequest?.let { request ->
        RaftImageLightbox(
            request = request,
            resolveFullUrl = { attachmentId ->
                currentResolveCommentImageFullUrl?.invoke(attachmentId)
                    ?: effectiveFallbackHost?.peekCachedUrl?.invoke(attachmentId)
                    ?: effectiveFallbackHost?.state?.resolvedUrls?.get(attachmentId)
            },
            resolveTarget =
                currentResolveCommentImageTarget?.let { resolveTarget ->
                    { attachmentId, forceRefresh ->
                        resolveTarget(attachmentId, forceRefresh)
                            ?: if (!forceRefresh) {
                                effectiveFallbackHost?.peekCachedTarget?.invoke(attachmentId)
                                    ?: effectiveFallbackHost?.state?.resolvedTarget(attachmentId)
                            } else {
                                null
                            }
                    }
                },
            onFullUrlError = { attachmentId, failedUrl ->
                currentInvalidateCommentImageUrl?.invoke(attachmentId, failedUrl)
            },
            onDismiss = { commentImageLightboxRequest = null },
            onDownload = null,
            onOpenWith = null,
        )
    }
}

private const val RaftFilePreviewCommentsSheetHeightFraction = 0.5f

@Composable
internal fun RaftFilePreviewComposerImageActionBar(
    payload: RaftFilePreviewPayload,
    enabled: Boolean,
    onEdit: () -> Unit,
    onComplete: () -> Unit,
    onOriginalImageChange: (Boolean) -> Unit = {},
) {
    if (payload.composerImageActionId.isBlank()) return
    if (!payload.composerImageCanEdit && !payload.composerImageCanComplete) return
    val bottomSafeArea = raftBottomSafeAreaPadding()
    val originalImageSelected = payload.composerOriginalImageSelected()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(RaftColor.SurfaceWhite)
                .padding(
                    start = RaftAppSpacing.Md,
                    top = RaftAppSpacing.Sm,
                    end = RaftAppSpacing.Md,
                    bottom = RaftAppSpacing.Sm + bottomSafeArea,
                ),
        horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        raftFilePreviewComposerImageActionSlots(
            canEdit = payload.composerImageCanEdit,
            canComplete = payload.composerImageCanComplete,
            originalImageOptionEnabled = payload.showsComposerOriginalImageOption(),
        ).forEach { slot ->
            when (slot) {
                RaftFilePreviewComposerImageActionSlot.Edit ->
                    RaftButton(
                        text = stringResource(Res.string.common_edit),
                        onClick = onEdit,
                        variant = RaftButtonVariant.Default,
                        size = RaftButtonSize.Md,
                        enabled = enabled && payload.imageUrl != null,
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.Pencil) }
                    )
                RaftFilePreviewComposerImageActionSlot.OriginalImage -> {
                    val labelColor =
                        if (enabled) {
                            RaftColor.TextBlack.copy(alpha = 0.6f)
                        } else {
                            RaftColor.TextMutedGray
                        }
                    Row(
                        modifier =
                            Modifier
                                .toggleable(
                                    value = originalImageSelected,
                                    enabled = enabled,
                                    role = Role.Checkbox,
                                    onValueChange = onOriginalImageChange,
                                )
                                .heightIn(min = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RaftCheckboxIndicator(checked = originalImageSelected, enabled = enabled)
                        Text(
                            text = stringResource(Res.string.thread_composer_original_image),
                            style =
                                RaftType.Caption
                                    .withRaftFontWeight(FontWeight.Bold)
                                    .copy(lineHeight = 18.sp, color = labelColor),
                            color = labelColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                RaftFilePreviewComposerImageActionSlot.FlexibleSpacer ->
                    Box(modifier = Modifier.weight(1f))
                RaftFilePreviewComposerImageActionSlot.Done ->
                    RaftButton(
                        text = stringResource(Res.string.common_done),
                        onClick = onComplete,
                        variant = RaftButtonVariant.Primary,
                        size = RaftButtonSize.Md,
                        enabled = enabled && payload.canCompleteComposerImageSelection(),
                        leadingIcon = { RaftSlotIcon(RaftLucideIconName.Check) }
                    )
            }
        }
    }
}

internal enum class RaftFilePreviewComposerImageActionSlot {
    Edit,
    OriginalImage,
    FlexibleSpacer,
    Done,
}

internal fun raftFilePreviewComposerImageActionSlots(
    canEdit: Boolean,
    canComplete: Boolean,
    originalImageOptionEnabled: Boolean = false,
): List<RaftFilePreviewComposerImageActionSlot> =
    buildList {
        if (canEdit) add(RaftFilePreviewComposerImageActionSlot.Edit)
        if (originalImageOptionEnabled && canComplete) {
            add(RaftFilePreviewComposerImageActionSlot.OriginalImage)
        }
        add(RaftFilePreviewComposerImageActionSlot.FlexibleSpacer)
        if (canComplete) add(RaftFilePreviewComposerImageActionSlot.Done)
    }

internal enum class RaftComposerImageEditorTool {
    Pencil,
    Text,
    Mosaic,
    Crop,
}

internal data class RaftComposerImageCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val isUncropped: Boolean
        get() = left <= 0.0001f && top <= 0.0001f && right >= 0.9999f && bottom >= 0.9999f

    val widthFraction: Float get() = (right - left).coerceAtLeast(0.01f)
    val heightFraction: Float get() = (bottom - top).coerceAtLeast(0.01f)

    companion object {
        val Uncropped = RaftComposerImageCropRect(0f, 0f, 1f, 1f)
    }
}

internal enum class RaftComposerImagePencilMode {
    Ink,
    Eraser,
}

internal val RaftComposerImageEditorDefaultPenColor = Color(0xFFFF3B30) // raft-color: image-editor pen palette
internal val RaftComposerImageEditorPenColors =
    listOf(
        Color(0xFFFFFFFF), // raft-color: image-editor pen palette
        Color(0xFF111111), // raft-color: image-editor pen palette
        RaftComposerImageEditorDefaultPenColor,
        Color(0xFFFF9500), // raft-color: image-editor pen palette
        Color(0xFFFFCC00), // raft-color: image-editor pen palette
        Color(0xFF34C759), // raft-color: image-editor pen palette
        Color(0xFF32ADE6), // raft-color: image-editor pen palette
    )
private const val RaftComposerImageMosaicTileSizePx = 18f
private const val RaftComposerImageMosaicBrushRadius = 1

/**
 * How far past its own edges (in tiles) a mosaic tile may pick its colour from. A tile is painted
 * with one pixel picked at random from this wider window, so neighbouring tiles share no fixed
 * relation to the glyphs under them (#720: AI de-mosaicing).
 */
internal const val RaftComposerImageMosaicSampleSpread = 0.5f

/** Largest random lighten/darken laid over a mosaic tile (alpha of a white or black wash). */
internal const val RaftComposerImageMosaicMaxJitterAlpha = 0.14f

/** Seed of mosaic operations restored without one (content built from [RaftComposerImageEditorContent.mosaicTiles] alone). */
private const val RaftComposerImageMosaicLegacySeed = 0x5EED_4D05_A1C0_0720L

@Composable
private fun RaftFilePreviewImageEditorDoneButton(
    saving: Boolean,
    imageAvailable: Boolean,
    onDone: () -> Unit,
) {
    RaftButton(
        text =
            if (saving) {
                stringResource(Res.string.file_preview_editor_saving)
            } else {
                stringResource(Res.string.common_done)
            },
        onClick = onDone,
        variant = RaftButtonVariant.Primary,
        size = RaftButtonSize.Md,
        enabled = imageAvailable,
        loading = saving,
        leadingIcon = { RaftSlotIcon(RaftLucideIconName.Check) },
    )
}

internal data class RaftComposerImageTextAnnotation(
    val id: Int,
    val text: String,
    val position: Offset,
    val color: Color = RaftComposerImageTextDefaultColor,
)

internal val RaftComposerImageTextDefaultColor = Color(0xFFFF3B30) // raft-color: text annotation drawn on the photo

/**
 * Caller-local text draft for one image-editor identity.
 *
 * Kuikly's String TextField contract expects the newest text to be fed back unchanged. Keep the
 * image identity beside the text so a stale editor callback cannot carry one image's draft into
 * another image, and deliberately avoid applying a hidden length transform at this write edge.
 */
internal data class RaftFilePreviewAnnotationDraft(
    val imageUrl: String?,
    val text: String = "",
) {
    fun updated(imageUrl: String?, nextText: String): RaftFilePreviewAnnotationDraft =
        if (imageUrl == this.imageUrl) {
            copy(text = nextText)
        } else {
            RaftFilePreviewAnnotationDraft(imageUrl = imageUrl, text = nextText)
        }

    fun cleared(): RaftFilePreviewAnnotationDraft = copy(text = "")
}

internal data class RaftComposerImageStroke(
    val points: List<Offset>,
    val color: Color = Color(0xFFFF3B30), // raft-color: image-editor pen palette default
    /** Line width in editor-canvas pixels ([RaftComposerImagePenWidth]). */
    val width: Float = RaftComposerImagePencilStrokeWidthPx,
)

internal data class RaftComposerImageMosaicTile(
    val column: Int,
    val row: Int,
)

internal data class RaftComposerImageMosaicSample(
    val sourceX: Int,
    val sourceY: Int,
    val destinationX: Int,
    val destinationY: Int,
    val destinationWidth: Int,
    val destinationHeight: Int,
    /**
     * Random wash over the tile: > 0 lightens (white at this alpha), < 0 darkens (black at -alpha),
     * within ±[RaftComposerImageMosaicMaxJitterAlpha].
     */
    val jitter: Float = 0f,
)

internal sealed interface RaftComposerImageDrawOperation {
    /**
     * One mosaic gesture. Each tile is painted with a pixel picked at random near it plus a random
     * wash, both drawn from [seed] (a fresh secure random number per gesture,
     * [raftComposerImageNewMosaicSeed]), so the colours are not a function of the pixels underneath
     * and two mosaics of the same photo differ. The seed lives in the operation so the screen, undo /
     * redo and the export all draw the same tiles.
     */
    data class Mosaic(
        val tiles: Set<RaftComposerImageMosaicTile>,
        val seed: Long,
    ) : RaftComposerImageDrawOperation

    data class Pencil(val stroke: RaftComposerImageStroke) : RaftComposerImageDrawOperation
}

internal data class RaftComposerImageEditorContent(
    val strokes: List<RaftComposerImageStroke> = emptyList(),
    val mosaicTiles: Set<RaftComposerImageMosaicTile> = emptySet(),
    val textAnnotations: List<RaftComposerImageTextAnnotation> = emptyList(),
    val drawOperations: List<RaftComposerImageDrawOperation> = emptyList(),
    val cropRect: RaftComposerImageCropRect = RaftComposerImageCropRect.Uncropped,
    /**
     * Clockwise quarter turns of the whole picture. The edits above stay in the unrotated canvas;
     * the canvas is turned as a whole on screen and in the export
     * (RaftComposerImageEditorTransform.kt).
     */
    val rotationQuarterTurns: Int = 0,
)

internal data class RaftComposerImageEditorHistory(
    val content: RaftComposerImageEditorContent = RaftComposerImageEditorContent(),
    val undoStack: List<RaftComposerImageEditorContent> = emptyList(),
    val redoStack: List<RaftComposerImageEditorContent> = emptyList(),
) {
    val canUndo: Boolean
        get() = undoStack.isNotEmpty()

    val canRedo: Boolean
        get() = redoStack.isNotEmpty()

    fun apply(nextContent: RaftComposerImageEditorContent): RaftComposerImageEditorHistory =
        if (nextContent == content) {
            this
        } else {
            copy(content = nextContent, undoStack = undoStack + content, redoStack = emptyList())
        }

    fun replaceWithoutHistory(nextContent: RaftComposerImageEditorContent): RaftComposerImageEditorHistory =
        if (nextContent == content) this else copy(content = nextContent)

    fun commitTransaction(origin: RaftComposerImageEditorContent): RaftComposerImageEditorHistory =
        if (origin == content) this else copy(undoStack = undoStack + origin, redoStack = emptyList())

    fun undo(): RaftComposerImageEditorHistory {
        val previous = undoStack.lastOrNull() ?: return this
        return copy(content = previous, undoStack = undoStack.dropLast(1), redoStack = redoStack + content)
    }

    fun redo(): RaftComposerImageEditorHistory {
        val next = redoStack.lastOrNull() ?: return this
        return copy(content = next, undoStack = undoStack + content, redoStack = redoStack.dropLast(1))
    }
}

internal class RaftComposerImageEditorState(
    initialHistory: RaftComposerImageEditorHistory = RaftComposerImageEditorHistory(),
) {
    var history by mutableStateOf(initialHistory)
        private set

    fun update(nextHistory: RaftComposerImageEditorHistory) {
        history = nextHistory
    }

    fun undo() {
        history = history.undo()
    }

    fun redo() {
        history = history.redo()
    }
}

@Composable
internal fun RaftFilePreviewImageEditorHistoryActions(
    state: RaftComposerImageEditorState,
    saving: Boolean,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftFilePreviewBorderlessIconButton(
            icon = RaftLucideIconName.Undo2,
            label = stringResource(Res.string.common_undo),
            onClick = state::undo,
            enabled = !saving && state.history.canUndo,
            size = RaftIconButtonSize.Md,
            iconSize = 22.dp,
        )
        RaftFilePreviewBorderlessIconButton(
            icon = RaftLucideIconName.Redo2,
            label = stringResource(Res.string.common_redo),
            onClick = state::redo,
            enabled = !saving && state.history.canRedo,
            size = RaftIconButtonSize.Md,
            iconSize = 22.dp,
        )
        Box(modifier = Modifier.size(width = 12.dp, height = 1.dp))
    }
}

internal fun raftComposerImageEditorCaptureSize(
    imageWidth: Int,
    imageHeight: Int,
    maxWidth: Float,
    maxHeight: Float,
    cropRect: RaftComposerImageCropRect = RaftComposerImageCropRect.Uncropped,
): Size? {
    if (imageWidth <= 0 || imageHeight <= 0 || maxWidth <= 0f || maxHeight <= 0f) return null
    val effectiveWidth = (imageWidth * cropRect.widthFraction).coerceAtLeast(1f)
    val effectiveHeight = (imageHeight * cropRect.heightFraction).coerceAtLeast(1f)
    val scale = min(maxWidth / effectiveWidth, maxHeight / effectiveHeight)
    if (!scale.isFinite() || scale <= 0f) return null
    return Size(width = effectiveWidth * scale, height = effectiveHeight * scale)
}

/**
 * Whether a composer-image preview shows its editor, and what Back and a saved edit do.
 *
 * A page opened in the editor ([RaftFilePreviewPayload.composerImageOpensInEditor], a feedback
 * image just picked) treats Back as Cancel: the page closes with no result, so the image the
 * caller already holds stays as it was. Its Done hands the edit over at once. Otherwise the editor
 * is entered from the preview's Edit, Back returns to the preview, and Done waits for the
 * preview's own Done.
 */
@Stable
internal class RaftFilePreviewComposerImageEditFlow(
    val opensInEditor: Boolean,
) {
    var editMode by mutableStateOf(opensInEditor)

    /** Header Back. True when the page should close. */
    fun back(saving: Boolean): Boolean =
        when {
            !editMode -> true
            saving -> false
            opensInEditor -> true
            else -> {
                editMode = false
                false
            }
        }

    /** The editor's Done saved its result. True when that result is to be handed over now. */
    fun saved(): Boolean {
        editMode = false
        return opensInEditor
    }
}

@Composable
internal fun rememberRaftFilePreviewComposerImageEditFlow(
    payload: RaftFilePreviewPayload,
): RaftFilePreviewComposerImageEditFlow =
    remember(
        payload.composerImageActionId,
        payload.attachmentId,
        payload.imageUrl.takeIf { payload.imageGallery.size <= 1 },
    ) {
        RaftFilePreviewComposerImageEditFlow(
            opensInEditor =
                payload.composerImageOpensInEditor &&
                    payload.composerImageCanEdit &&
                    payload.composerImageActionId.isNotBlank() &&
                    payload.imageUrl != null,
        )
    }

internal data class RaftComposerImageEditCaptureOwner(
    val actionId: String,
    val attachmentId: String,
    val imageUrl: String?,
    val editMode: Boolean,
)

internal data class RaftComposerImageEditCaptureSlot(
    val owner: RaftComposerImageEditCaptureOwner,
    val ref: RaftViewCaptureRef? = null,
) {
    fun bind(
        owner: RaftComposerImageEditCaptureOwner,
        ref: RaftViewCaptureRef,
    ): RaftComposerImageEditCaptureSlot =
        if (owner == this.owner) copy(ref = ref) else this
}

/**
 * Per-editor-session monotonic timing tracker (#wg-mobile-feedback:#267): records once when the
 * working bitmap finishes decoding, when the gesture-bearing canvas box is laid out and ready to
 * accept input, and when the user's first edit gesture hits the canvas.
 */
internal class RaftComposerImageEditorTimingTracker(
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val enteredAt = timeSource.markNow()
    private var decodedElapsedMs: Long? = null
    private var canvasReadyElapsedMs: Long? = null
    private var firstGestureLogged = false

    fun onImageDecoded(imageWidth: Int, imageHeight: Int): String? {
        if (imageWidth <= 0 || imageHeight <= 0 || decodedElapsedMs != null) return null
        val elapsed = enteredAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
        decodedElapsedMs = elapsed
        return "composer_image_editor_image_decoded elapsedMs=$elapsed imageWidth=$imageWidth imageHeight=$imageHeight"
    }

    fun onCanvasReady(canvasWidthPx: Int, canvasHeightPx: Int): String? {
        val decodeMs = decodedElapsedMs ?: return null
        if (canvasWidthPx <= 0 || canvasHeightPx <= 0 || canvasReadyElapsedMs != null) return null
        val elapsed = enteredAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
        canvasReadyElapsedMs = elapsed
        val layoutAfterDecodeMs = (elapsed - decodeMs).coerceAtLeast(0L)
        return "composer_image_editor_canvas_ready elapsedMs=$elapsed decodeMs=$decodeMs " +
            "layoutAfterDecodeMs=$layoutAfterDecodeMs canvasWidthPx=$canvasWidthPx canvasHeightPx=$canvasHeightPx"
    }

    fun onFirstGesture(tool: RaftComposerImageEditorTool, gesture: String): String? {
        if (firstGestureLogged) return null
        firstGestureLogged = true
        val elapsed = enteredAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
        val sinceCanvasReadyMs = canvasReadyElapsedMs?.let { (elapsed - it).coerceAtLeast(0L) } ?: -1L
        return "composer_image_editor_first_gesture elapsedMs=$elapsed sinceCanvasReadyMs=$sinceCanvasReadyMs " +
            "tool=${tool.name.lowercase()} gesture=$gesture"
    }
}

/** Per-preview-image monotonic decode tracker (#wg-mobile-feedback:#267). */
internal class RaftFilePreviewImageDecodeTracker(
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val startedAt = timeSource.markNow()
    private var logged = false

    fun onImageDecoded(attachmentId: String, imageUrl: String): String? {
        if (logged || imageUrl.isBlank()) return null
        logged = true
        val elapsed = startedAt.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
        return "file_preview_image_decoded attachment=${attachmentId.take(8).ifBlank { "none" }} elapsedMs=$elapsed " +
            "source=${binaryDownloadUrlDiagnostics(imageUrl)}"
    }
}

@Composable
internal fun RaftFilePreviewComposerImageEditor(
    payload: RaftFilePreviewPayload,
    state: RaftComposerImageEditorState,
    saving: Boolean,
    onCaptureRef: (RaftViewCaptureRef) -> Unit,
    onDone: () -> Unit,
    initialTool: RaftComposerImageEditorTool = RaftComposerImageEditorTool.Pencil,
    initialPencilOptionsExpanded: Boolean = false,
    initialCropAspect: RaftComposerImageCropAspect = RaftComposerImageCropAspect.Free,
    /** The working picture when the caller already has it decoded (screenshot tests). */
    previewImage: ImageBitmap? = null,
    /**
     * Desktop / wide chrome (RaftComposerImageDesktopEditor.kt): a top bar with tool popovers
     * instead of the bottom bar, plus wheel zoom, Space-pan, Esc and Return. Null: the phone bar.
     */
    desktopChrome: RaftComposerImageEditorDesktopChrome? = null,
    /** Diagnostic timing sink for editor decode/canvas-ready/first-gesture milestones (#wg-mobile-feedback:#267). */
    onEditorTimingLog: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val activeStrokePoints = remember(payload.imageUrl) { mutableListOf<Offset>() }
    var activeStrokeRevision by remember(payload.imageUrl) { mutableStateOf(0) }
    val activeMosaicTiles = remember(payload.imageUrl) { mutableSetOf<RaftComposerImageMosaicTile>() }
    var activeMosaicRevision by remember(payload.imageUrl) { mutableStateOf(0) }
    // Seed of the mosaic gesture in progress; the committed operation keeps it, so lifting the
    // finger does not reshuffle the tiles.
    var activeMosaicSeed by remember(payload.imageUrl) { mutableStateOf(raftComposerImageNewMosaicSeed()) }
    var eraseGestureOrigin by remember(payload.imageUrl) { mutableStateOf<RaftComposerImageEditorContent?>(null) }
    var textGestureOrigin by remember(payload.imageUrl) { mutableStateOf<RaftComposerImageEditorContent?>(null) }
    var activeTextAnnotationId by remember(payload.imageUrl) { mutableStateOf<Int?>(null) }
    var textDraft by remember(payload.imageUrl) {
        mutableStateOf(RaftFilePreviewAnnotationDraft(imageUrl = payload.imageUrl))
    }
    var textPosition by remember(payload.imageUrl) { mutableStateOf(Offset(32f, 32f)) }
    var editorCanvasSize by remember(payload.imageUrl) { mutableStateOf(IntSize(0, 0)) }
    val textAnnotationSizes = remember(payload.imageUrl) { mutableStateMapOf<Int, IntSize>() }
    var nextTextAnnotationId by remember(payload.imageUrl) {
        mutableStateOf((state.history.content.textAnnotations.maxOfOrNull { it.id } ?: -1) + 1)
    }
    // The text the colour row edits: the one just placed or last moved.
    var focusedTextAnnotationId by remember(payload.imageUrl) { mutableStateOf<Int?>(null) }
    var tool by remember(payload.imageUrl, initialTool) { mutableStateOf(initialTool) }
    var pencilMode by remember(payload.imageUrl) { mutableStateOf(RaftComposerImagePencilMode.Ink) }
    var selectedPenColor by remember(payload.imageUrl) { mutableStateOf(RaftComposerImageEditorDefaultPenColor) }
    var pencilOptionsExpanded by remember(payload.imageUrl, initialPencilOptionsExpanded) {
        mutableStateOf(initialPencilOptionsExpanded)
    }
    var penWidth by remember(payload.imageUrl) { mutableStateOf(RaftComposerImagePenWidth.Thin) }
    var cropAspect by remember(payload.imageUrl, initialCropAspect) { mutableStateOf(initialCropAspect) }
    // Pinch zoom / pan of the stage (two fingers); edits stay in canvas pixels underneath.
    var viewTransform by remember(payload.imageUrl) { mutableStateOf(RaftComposerImageViewTransform.Identity) }
    val editorFocusRequester = remember { FocusRequester() }
    var spaceHeld by remember(payload.imageUrl) { mutableStateOf(false) }
    val desktopToolBounds = remember(payload.imageUrl) { mutableStateMapOf<RaftComposerImageEditorTool, Pair<Float, Float>>() }
    var keyboardInsetDp by remember(payload.imageUrl) { mutableStateOf(0f) }
    val bottomSafeArea = raftBottomSafeAreaPadding()
    val keyboardInsetExcludesBottomSafeArea = raftKeyboardInsetExcludesBottomSafeArea()
    // The working picture: decoded no larger than the window (the export decodes the original once).
    val loadedImage = rememberAsyncImageBitmap(if (previewImage != null) null else payload.imageUrl)
    val mosaicImage = previewImage ?: loadedImage
    val timingTracker =
        remember(payload.composerImageActionId, payload.imageUrl) {
            RaftComposerImageEditorTimingTracker()
        }
    val latestTimingTracker by rememberUpdatedState(timingTracker)
    val latestTimingLog by rememberUpdatedState(onEditorTimingLog)
    val latestSaving by rememberUpdatedState(saving)
    val latestImage by rememberUpdatedState(mosaicImage)
    LaunchedEffect(timingTracker) {
        latestTimingLog?.invoke(
            "composer_image_editor_enter opensInEditor=${payload.composerImageOpensInEditor} " +
                "gallery=${payload.imageGallery.size} " +
                "source=${payload.imageUrl?.let(::binaryDownloadUrlDiagnostics) ?: "none"}"
        )
    }
    LaunchedEffect(timingTracker, mosaicImage) {
        mosaicImage?.let { image ->
            timingTracker.onImageDecoded(image.width, image.height)?.let { latestTimingLog?.invoke(it) }
        }
    }
    val platformContext = LocalPlatformContext.current
    val textMeasurer = rememberTextMeasurer()
    val annotationTextStyle =
        // common-map-compat: allow-nonmap-merge
        LocalTextStyle.current.merge(
            RaftType.ButtonBold.copy(fontSize = 20.sp, lineHeight = 24.sp, color = Color(0xFFFF3B30)) // raft-color: text annotation drawn on the photo
        )
    val focusManager = LocalFocusManager.current
    val editorDensity = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    var stageSize by remember(payload.imageUrl) { mutableStateOf(Size.Zero) }
    var cropCaptureSize by remember(payload.imageUrl) { mutableStateOf<Size?>(null) }
    var transientCropRect by remember(payload.imageUrl) { mutableStateOf(state.history.content.cropRect) }
    var activeCropHandle by remember(payload.imageUrl) { mutableStateOf(RaftCropDragHandle.None) }
    var cropDragOriginContent by remember(payload.imageUrl) { mutableStateOf<RaftComposerImageEditorContent?>(null) }
    // Save re-renders the edits over the photo decoded at its own resolution (capped, see
    // RaftComposerImageEditorExport) instead of snapshotting the screen-sized canvas.
    val renderFullResolution: suspend () -> ImageBitmap? = render@{
        val imageUrl = payload.imageUrl ?: return@render null
        val displayImage = mosaicImage ?: return@render null
        val canvasSize = editorCanvasSize
        val content = state.history.content
        val exportText =
            RaftComposerImageExportText(
                measurer = textMeasurer,
                style = annotationTextStyle,
                borderColor = RaftColor.StickerInk,
            )
        val source =
            raftLoadImageBitmap(
                context = platformContext,
                model = imageUrl,
                maxDecodeEdgePx = raftComposerImageExportDecodeEdgePx(displayImage.width, displayImage.height),
            ) ?: return@render null
        // The photo, mosaic and pencil (the heavy part) off the main thread; the text boxes on it,
        // since text layout must not run beside the UI's (CMP-10613, see drawRaftComposerImageExportText).
        val base =
            withContext(Dispatchers.Default) {
                renderRaftComposerImageExportBase(
                    source = source,
                    content = content,
                    canvasSize = canvasSize,
                    density = editorDensity,
                    mosaicSource = displayImage,
                )
            } ?: return@render null
        withContext(Dispatchers.Main) {
            drawRaftComposerImageExportText(base, content.textAnnotations, exportText)
        }
        base.bitmap
    }
    // The text the colour row shows: the focused text, else the newest one.
    fun colourTextAnnotation(): RaftComposerImageTextAnnotation? {
        val texts = state.history.content.textAnnotations
        return texts.firstOrNull { it.id == focusedTextAnnotationId } ?: texts.lastOrNull()
    }
    fun syncColourToFocusedText() {
        colourTextAnnotation()?.let { selectedPenColor = it.color }
    }
    // A colour picked in the text tool: new text takes it, and so does the focused text.
    fun selectTextColor(color: Color) {
        selectedPenColor = color
        val focusedId = focusedTextAnnotationId ?: return
        val content = state.history.content
        if (content.textAnnotations.none { it.id == focusedId && it.color != color }) return
        state.update(
            state.history.apply(
                content.copy(
                    textAnnotations =
                        content.textAnnotations.map { if (it.id == focusedId) it.copy(color = color) else it }
                )
            )
        )
    }
        fun selectTool(nextTool: RaftComposerImageEditorTool) {
        if (tool == RaftComposerImageEditorTool.Text && nextTool != RaftComposerImageEditorTool.Text) {
            focusManager.clearFocus(force = true)
            keyboardInsetDp = 0f
            // Back to the editor, so Cmd/Ctrl+Z reach it again.
            runCatching { editorFocusRequester.requestFocus() }
        }
        if (tool == RaftComposerImageEditorTool.Crop && nextTool != RaftComposerImageEditorTool.Crop) {
            transientCropRect = state.history.content.cropRect
        } else if (nextTool == RaftComposerImageEditorTool.Crop) {
            transientCropRect = state.history.content.cropRect
        }
        pencilOptionsExpanded =
            raftFilePreviewPencilOptionsExpandedAfterToolSelection(
                currentTool = tool,
                selectedTool = nextTool,
                currentlyExpanded = pencilOptionsExpanded,
            )
        if (nextTool == RaftComposerImageEditorTool.Crop) {
            // The crop handles work on the whole picture.
            viewTransform = RaftComposerImageViewTransform.Identity
        }
        if (nextTool == RaftComposerImageEditorTool.Text && tool != RaftComposerImageEditorTool.Text) {
            syncColourToFocusedText()
        }
        tool = nextTool
    }
    fun erasedContentAt(point: Offset): RaftComposerImageEditorContent {
        val content = state.history.content
        val nextStrokes = raftComposerImageEraseStrokes(content.strokes, point)
        val shouldClearActiveStroke = raftComposerImageStrokeHit(activeStrokePoints, point)
        val nextMosaicTiles = raftComposerImageEraseMosaicTiles(content.mosaicTiles, point)
        val nextActiveMosaicTiles = raftComposerImageEraseMosaicTiles(activeMosaicTiles, point)
        val nextTexts =
            raftComposerImageEraseTextAnnotations(
                annotations = content.textAnnotations,
                point = point,
                layoutSizes = textAnnotationSizes,
                densityScale = editorDensity.density,
                fontScale = editorDensity.fontScale,
            )
        if (shouldClearActiveStroke) {
            activeStrokePoints.clear()
            activeStrokeRevision += 1
        }
        if (nextActiveMosaicTiles != activeMosaicTiles) {
            activeMosaicTiles.clear()
            activeMosaicTiles.addAll(nextActiveMosaicTiles)
            activeMosaicRevision += 1
        }
        return content
            .copy(
                strokes = nextStrokes,
                mosaicTiles = nextMosaicTiles,
                textAnnotations = nextTexts,
            )
            .raftComposerImageRetainDrawOperations(
                strokes = nextStrokes,
                mosaicTiles = nextMosaicTiles,
            )
    }
    fun eraseAt(point: Offset, recordHistory: Boolean) {
        val nextContent = erasedContentAt(point)
        state.update(
            if (recordHistory) {
                state.history.apply(nextContent)
            } else {
                state.history.replaceWithoutHistory(nextContent)
            }
        )
    }
    fun addTextAnnotation(): Boolean {
        val nextText = textDraft.text.trim()
        if (nextText.isBlank()) return false
        val nextContent =
            raftComposerImageAddTextDraft(
                content = state.history.content,
                draft = nextText,
                position =
                    raftComposerImageClampTextPosition(
                        position = textPosition,
                        annotationSize =
                            raftComposerImageTextFallbackSize(
                                text = nextText,
                                densityScale = editorDensity.density,
                                fontScale = editorDensity.fontScale,
                            ),
                        canvasSize = editorCanvasSize,
                    ),
                annotationId = nextTextAnnotationId,
                color = selectedPenColor,
            )
        state.update(
            state.history.apply(nextContent)
        )
        focusedTextAnnotationId = nextTextAnnotationId
        nextTextAnnotationId += 1
        textDraft = textDraft.cleared()
        return true
    }
    var editorFinishing by remember(payload.imageUrl) { mutableStateOf(false) }
    LaunchedEffect(saving) {
        if (!saving) {
            editorFinishing = false
        }
    }
    fun applyCurrentCrop(): Boolean {
        var applied = false
        if (mosaicImage != null && transientCropRect != state.history.content.cropRect) {
            val nextContent = raftApplyCropToContent(
                content = state.history.content,
                newCrop = transientCropRect,
                imageWidth = mosaicImage.width,
                imageHeight = mosaicImage.height,
                maxWidth = stageSize.width * editorDensity.density,
                maxHeight = stageSize.height * editorDensity.density,
            )
            state.update(state.history.apply(nextContent))
            applied = true
        }
        selectTool(RaftComposerImageEditorTool.Pencil)
        return applied
    }
    fun requestDone() {
        if (editorFinishing || saving) return
        if (tool == RaftComposerImageEditorTool.Crop) {
            editorFinishing = true
            applyCurrentCrop()
            coroutineScope.launch {
                repeat(2) { withFrameNanos { _ -> } }
                onDone()
            }
            return
        }
        if (!addTextAnnotation()) {
            onDone()
            return
        }
        editorFinishing = true
        coroutineScope.launch {
            repeat(2) { withFrameNanos { _ -> } }
            onDone()
        }
    }
    val editorBottomPadding =
        raftFilePreviewEditorBottomPadding(
            keyboardInsetDp = keyboardInsetDp,
            bottomSafeArea = bottomSafeArea,
            keyboardInsetExcludesBottomSafeArea = keyboardInsetExcludesBottomSafeArea,
        )
    fun rotateClockwise() {
        val image = mosaicImage ?: return
        if (saving || editorFinishing) return
        state.update(
            state.history.apply(
                raftApplyRotateToContent(
                    content = state.history.content,
                    imageWidth = image.width,
                    imageHeight = image.height,
                    stageWidth = stageSize.width * editorDensity.density,
                    stageHeight = stageSize.height * editorDensity.density,
                )
            )
        )
        viewTransform = RaftComposerImageViewTransform.Identity
    }
    fun resetCrop() {
        cropAspect = RaftComposerImageCropAspect.Free
        transientCropRect = RaftComposerImageCropRect.Uncropped
        if (mosaicImage != null) {
            val nextContent = raftApplyCropToContent(
                content = state.history.content,
                newCrop = RaftComposerImageCropRect.Uncropped,
                imageWidth = mosaicImage.width,
                imageHeight = mosaicImage.height,
                maxWidth = stageSize.width * editorDensity.density,
                maxHeight = stageSize.height * editorDensity.density,
            )
            state.update(state.history.apply(nextContent))
        }
    }
    fun selectCropAspect(aspect: RaftComposerImageCropAspect) {
        cropAspect = aspect
        val image = mosaicImage ?: return
        val ratio = aspect.pixelRatio(image.width, image.height) ?: return
        if (!raftCropMatchesRatio(transientCropRect, ratio, image.width, image.height)) {
            transientCropRect = raftCropRectForAspect(transientCropRect, ratio, image.width, image.height)
        }
    }
    LaunchedEffect(Unit) {
        // Desktop: Cmd/Ctrl+Z reach the editor without a click first. The text tool's field
        // focuses itself instead.
        if (tool != RaftComposerImageEditorTool.Text) {
            runCatching { editorFocusRequester.requestFocus() }
        } else {
            // Opened on the text tool: the colour row starts at the text's colour.
            syncColourToFocusedText()
        }
    }
    // The text tool's field and Add (the phone's bottom bar, the desktop's Text popover).
    val textInputRow: @Composable (Modifier) -> Unit = { rowModifier ->
        Row(
            modifier = rowModifier,
            horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
                    TextField(
                        value = textDraft.text,
                        onValueChange = { nextText ->
                            textDraft = textDraft.updated(payload.imageUrl, nextText)
                        },
                        placeholder =
                            stringResource(
                                // Click with a mouse / trackpad (the desktop, a wide window or a
                                // narrow one), tap on a touch screen.
                                if (desktopChrome != null || RaftTheme.pointerInput == RaftPointerInput.Fine) {
                                    Res.string.file_preview_placeholder_click_to_add_text
                                } else {
                                    Res.string.file_preview_placeholder_tap_to_add_text
                                }
                            ),
                        placeholderColor = RaftTheme.colors.foregroundHint,
                        autoFocus = true,
                        keyboardHeightChange = { params ->
                            keyboardInsetDp = params.height.coerceAtLeast(0f)
                        },
                        maxLines = 1,
                        textStyle = RaftType.Input.copy(fontSize = 14.sp, lineHeight = 18.sp, color = RaftTheme.colors.foreground),
                        // RaftTextField's box (layer-card, 1dp line-field, control radius): this
                        // field stays the platform TextField for its autofocus and keyboard-height
                        // callback, which the editor's bottom padding follows.
                        // As tall as the Lg Add beside it (a field is control height: 44dp by
                        // touch, 34dp under a fine pointer); its look is unchanged.
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = RaftTheme.controls.height)
                                .background(RaftTheme.colors.layerCard, RoundedCornerShape(RaftRadius.Control))
                                .border(RaftStroke.Hairline, RaftTheme.colors.lineField, RoundedCornerShape(RaftRadius.Control))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                    RaftIconButton(
                        onClick = { addTextAnnotation() },
                        tooltip = stringResource(Res.string.common_add),
                        variant = RaftButtonVariant.Primary,
                        size = RaftIconButtonSize.Lg,
                        enabled = !saving && !editorFinishing && textDraft.text.isNotBlank()
                    ) {
                        RaftSlotIcon(RaftLucideIconName.Check)
                    }
                    Box(modifier = Modifier.size(width = 12.dp, height = 1.dp))
        }
    }
    val editorActionsEnabled = !saving && !editorFinishing
    Box(modifier = modifier.fillMaxSize()) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .focusRequester(editorFocusRequester)
                .focusable()
                .onPreviewKeyEvent { event ->
                    if (desktopChrome != null) {
                        when (
                            raftComposerImageDesktopKey(
                                key = event.key,
                                down = event.type == KeyEventType.KeyDown,
                                textTool = tool == RaftComposerImageEditorTool.Text,
                            )
                        ) {
                            RaftComposerImageDesktopKey.SpaceDown -> {
                                spaceHeld = true
                                return@onPreviewKeyEvent true
                            }
                            RaftComposerImageDesktopKey.SpaceUp -> {
                                spaceHeld = false
                                return@onPreviewKeyEvent true
                            }
                            RaftComposerImageDesktopKey.Cancel -> {
                                if (editorActionsEnabled) desktopChrome.onCancel()
                                return@onPreviewKeyEvent true
                            }
                            RaftComposerImageDesktopKey.Done -> {
                                requestDone()
                                return@onPreviewKeyEvent true
                            }
                            null -> Unit
                        }
                    }
                    // The text tool's field keeps its own undo.
                    if (event.type != KeyEventType.KeyDown || tool == RaftComposerImageEditorTool.Text) {
                        return@onPreviewKeyEvent false
                    }
                    when (
                        raftComposerImageEditorShortcut(
                            key = event.key,
                            command = event.isMetaPressed || event.isCtrlPressed,
                            shift = event.isShiftPressed,
                        )
                    ) {
                        RaftComposerImageEditorShortcut.Undo -> {
                            if (editorActionsEnabled) state.undo()
                            true
                        }
                        RaftComposerImageEditorShortcut.Redo -> {
                            if (editorActionsEnabled) state.redo()
                            true
                        }
                        null -> false
                    }
                }
    ) {
        if (desktopChrome != null) {
            RaftComposerImageDesktopTopBar(
                tool = tool,
                enabled = mosaicImage != null && editorActionsEnabled,
                saving = saving || editorFinishing,
                canUndo = state.history.canUndo && editorActionsEnabled,
                canRedo = state.history.canRedo && editorActionsEnabled,
                onSelectTool = ::selectTool,
                onRotate = ::rotateClockwise,
                onUndo = state::undo,
                onRedo = state::redo,
                onCancel = desktopChrome.onCancel,
                onDone = ::requestDone,
                onToolBounds = { item, left, right -> desktopToolBounds[item] = left to right },
            )
        }
        // The black stage may letterbox for editing, but nativeRef must cover only source-ratio
        // pixels. Otherwise toImage bakes the stage's black bars into the uploaded attachment.
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color(0xFF000000)) // raft-color: image editor stage is black in both modes
                    .clipToBounds()
                    .raftCropSystemGestureExclusion(tool == RaftComposerImageEditorTool.Crop)
                    .raftKeepsBackSwipe(tool == RaftComposerImageEditorTool.Crop)
                    .pointerInput(payload.imageUrl, tool) {
                        // Crop gestures live on the full black stage (not clipped to the image Box)
                        // so touches starting on or slightly outside the bottom/side edges still
                        // grab the handle, and handle detection runs at initial finger-down before
                        // touch slop can shift the point into Center.
                        if (tool != RaftComposerImageEditorTool.Crop) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (latestSaving || editorFinishing) return@awaitEachGesture
                            val currentCanvas =
                                if (editorCanvasSize.width > 0 && editorCanvasSize.height > 0) {
                                    Size(editorCanvasSize.width.toFloat(), editorCanvasSize.height.toFloat())
                                } else {
                                    cropCaptureSize?.let {
                                        Size(it.width * editorDensity.density, it.height * editorDensity.density)
                                    } ?: return@awaitEachGesture
                                }
                            val stagePx = Size(size.width.toFloat(), size.height.toFloat())
                            val turns = state.history.content.rotationQuarterTurns
                            val canvasDown =
                                raftComposerImageViewToCanvas(
                                    point = down.position,
                                    canvasSize = currentCanvas,
                                    stageSize = stagePx,
                                    turns = turns,
                                    view = RaftComposerImageViewTransform.Identity,
                                )
                            val hitRadiusPx = RaftCropHandleHitRadiusDp * editorDensity.density
                            val handle =
                                raftCropDetectHandle(
                                    point = canvasDown,
                                    cropRect = transientCropRect,
                                    canvasSize = currentCanvas,
                                    hitRadius = hitRadiusPx,
                                )
                            if (handle == RaftCropDragHandle.None) return@awaitEachGesture

                            var started = false
                            try {
                                drag(down.id) { change ->
                                    val stageDelta = change.positionChange()
                                    if (stageDelta != Offset.Zero) {
                                        change.consume()
                                        if (latestSaving || editorFinishing) return@drag
                                        if (!started) {
                                            started = true
                                            latestTimingTracker
                                                .onFirstGesture(RaftComposerImageEditorTool.Crop, "drag")
                                                ?.let { latestTimingLog?.invoke(it) }
                                            activeCropHandle = handle
                                            cropDragOriginContent = state.history.content
                                        }
                                        val canvasDelta = raftComposerImageViewDeltaToCanvas(stageDelta, turns)
                                        val image = latestImage
                                        val imageWidth = image?.width ?: 0
                                        val imageHeight = image?.height ?: 0
                                        transientCropRect =
                                            raftCropApplyDragWithAspect(
                                                handle = handle,
                                                cropRect = transientCropRect,
                                                dragAmount = canvasDelta,
                                                canvasSize = currentCanvas,
                                                ratio = cropAspect.pixelRatio(imageWidth, imageHeight),
                                                imageWidth = imageWidth,
                                                imageHeight = imageHeight,
                                            )
                                    }
                                }
                            } finally {
                                activeCropHandle = RaftCropDragHandle.None
                                cropDragOriginContent = null
                            }
                        }
                    }
                    .pointerInput(payload.imageUrl, tool) {
                        // Two fingers zoom and pan the picture in every tool but Crop; one finger
                        // stays with the tool. The pinch takes the gesture in the Initial pass, so
                        // a stroke the first finger had started is cancelled, not committed.
                        if (tool == RaftComposerImageEditorTool.Crop) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.count { it.pressed } >= 2) {
                                    val canvasPx = editorCanvasSize
                                    val turnedPx =
                                        if (raftComposerImageTurnSwapsSides(state.history.content.rotationQuarterTurns)) {
                                            Size(canvasPx.height.toFloat(), canvasPx.width.toFloat())
                                        } else {
                                            Size(canvasPx.width.toFloat(), canvasPx.height.toFloat())
                                        }
                                    viewTransform =
                                        viewTransform.raftComposerImagePinch(
                                            centroid = event.calculateCentroid(useCurrent = true),
                                            zoomChange = event.calculateZoom(),
                                            panChange = event.calculatePan(),
                                            stageSize = Size(size.width.toFloat(), size.height.toFloat()),
                                            visibleSize = turnedPx,
                                        )
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .then(
                        if (desktopChrome != null) {
                            Modifier.raftComposerImageDesktopStageGestures(
                                enabled = tool != RaftComposerImageEditorTool.Crop,
                                spaceHeld = spaceHeld,
                                view = { viewTransform },
                                onView = { viewTransform = it },
                                visibleSize = {
                                    raftComposerImageTurnedSize(
                                        Size(editorCanvasSize.width.toFloat(), editorCanvasSize.height.toFloat()),
                                        state.history.content.rotationQuarterTurns,
                                    )
                                },
                            )
                        } else {
                            Modifier
                        }
                    ),
            contentAlignment = Alignment.Center
        ) {
            val committedContent = state.history.content
            val isCropTool = tool == RaftComposerImageEditorTool.Crop
            val currentCrop = if (isCropTool) RaftComposerImageCropRect.Uncropped else committedContent.cropRect
            val stageWidth = maxWidth.value
            val stageHeight = maxHeight.value
            SideEffect {
                val currentSize = Size(stageWidth, stageHeight)
                if (stageSize != currentSize) {
                    stageSize = currentSize
                }
            }
            val quarterTurns = committedContent.rotationQuarterTurns
            // Leave a breathing margin around the photo in Crop mode so all four edges and
            // handles sit inside the dark stage away from the bottom toolbar / screen edges and
            // render unclipped even when Uncropped.
            val cropStageInsetDp = if (isCropTool) RaftCropStageInsetDp else 0f
            val fitStageWidth = (stageWidth - cropStageInsetDp * 2f).coerceAtLeast(1f)
            val fitStageHeight = (stageHeight - cropStageInsetDp * 2f).coerceAtLeast(1f)
            // Unrotated canvas size: turned by the graphics layer below, it fits the stage.
            val captureSize =
                mosaicImage?.let { image ->
                    raftComposerImageEditorCanvasSize(
                        imageWidth = image.width,
                        imageHeight = image.height,
                        stageWidth = fitStageWidth,
                        stageHeight = fitStageHeight,
                        cropRect = currentCrop,
                        turns = quarterTurns,
                    )
                }
            SideEffect {
                if (cropCaptureSize != captureSize) {
                    cropCaptureSize = captureSize
                }
            }
            LaunchedEffect(timingTracker, mosaicImage, captureSize, editorCanvasSize) {
                val image = mosaicImage ?: return@LaunchedEffect
                if (captureSize != null && editorCanvasSize.width > 0 && editorCanvasSize.height > 0) {
                    timingTracker.onImageDecoded(image.width, image.height)?.let { latestTimingLog?.invoke(it) }
                    timingTracker.onCanvasReady(editorCanvasSize.width, editorCanvasSize.height)?.let { latestTimingLog?.invoke(it) }
                }
            }
            if (captureSize != null) {
                Box(
                    modifier =
                        Modifier
                            .requiredSize(width = captureSize.width.dp, height = captureSize.height.dp)
                            .graphicsLayer {
                                // Pointer input below arrives in the unrotated canvas's own
                                // coordinates; Compose inverts this layer for hit testing.
                                rotationZ = quarterTurns * 90f
                                scaleX = viewTransform.zoom
                                scaleY = viewTransform.zoom
                                translationX = viewTransform.pan.x
                                translationY = viewTransform.pan.y
                            }
                            .clipToBounds()
                            .onGloballyPositioned { coordinates -> editorCanvasSize = coordinates.size }
                            .raftCaptureRef(onRef = onCaptureRef, render = renderFullResolution)
                            .pointerInput(payload.imageUrl, tool, pencilMode, selectedPenColor, penWidth, cropAspect, spaceHeld) {
                        if (tool == RaftComposerImageEditorTool.Crop || spaceHeld) return@pointerInput
                        // raw-click: image editor canvas, a tap draws / places at the point; not a control
                        detectTapGestures { position ->
                            if (saving || editorFinishing) return@detectTapGestures
                            latestTimingTracker.onFirstGesture(tool, "tap")?.let { latestTimingLog?.invoke(it) }
                            when (tool) {
                                RaftComposerImageEditorTool.Pencil ->
                                    if (pencilMode == RaftComposerImagePencilMode.Eraser) {
                                        eraseAt(position, recordHistory = true)
                                    } else {
                                        state.update(
                                            state.history.apply(
                                                state.history.content.raftComposerImageAppendStroke(
                                                    RaftComposerImageStroke(
                                                        points = listOf(position, position),
                                                        color = selectedPenColor,
                                                        width = penWidth.px,
                                                    )
                                                )
                                            )
                                        )
                                    }
                                RaftComposerImageEditorTool.Text -> textPosition = position
                                RaftComposerImageEditorTool.Mosaic -> {
                                    state.update(
                                        raftComposerImageCommitMosaicGesture(
                                            history = state.history,
                                            tiles = raftComposerImageMosaicTilesAt(position),
                                            seed = raftComposerImageNewMosaicSeed(),
                                        )
                                    )
                                }
                                RaftComposerImageEditorTool.Crop -> {}
                            }
                        }
                    }
                    .raftKeepsBackSwipe(tool != RaftComposerImageEditorTool.Text)
                    .pointerInput(payload.imageUrl, tool, pencilMode, selectedPenColor, penWidth, cropAspect, spaceHeld) {
                        if (tool == RaftComposerImageEditorTool.Text || tool == RaftComposerImageEditorTool.Crop || spaceHeld) return@pointerInput
                        var lastMosaicPoint = Offset.Zero
                        detectDragGestures(
                            onDragStart = { start ->
                                if (saving || editorFinishing) return@detectDragGestures
                                latestTimingTracker.onFirstGesture(tool, "drag")?.let { latestTimingLog?.invoke(it) }
                                when (tool) {
                                    RaftComposerImageEditorTool.Pencil ->
                                        if (pencilMode == RaftComposerImagePencilMode.Ink) {
                                            activeStrokePoints.clear()
                                            activeStrokePoints.add(start)
                                            activeStrokeRevision += 1
                                        } else {
                                            eraseGestureOrigin = state.history.content
                                            eraseAt(start, recordHistory = false)
                                        }
                                    RaftComposerImageEditorTool.Text -> {
                                        activeTextAnnotationId = null
                                        textPosition = start
                                    }
                                    RaftComposerImageEditorTool.Mosaic -> {
                                        activeMosaicTiles.clear()
                                        activeMosaicSeed = raftComposerImageNewMosaicSeed()
                                        lastMosaicPoint = start
                                        raftComposerImageAccumulateMosaicTiles(activeMosaicTiles, start)
                                        activeMosaicRevision += 1
                                    }
                                    RaftComposerImageEditorTool.Crop -> Unit
                                }
                            },
                            onDragEnd = {
                                when {
                                    tool == RaftComposerImageEditorTool.Pencil &&
                                        pencilMode == RaftComposerImagePencilMode.Ink &&
                                        activeStrokePoints.isNotEmpty() -> {
                                        val committedPoints =
                                            if (activeStrokePoints.size == 1) {
                                                listOf(activeStrokePoints.first(), activeStrokePoints.first())
                                            } else {
                                                activeStrokePoints.toList()
                                            }
                                        state.update(
                                            state.history.apply(
                                                state.history.content.raftComposerImageAppendStroke(
                                                    RaftComposerImageStroke(
                                                        points = committedPoints,
                                                        color = selectedPenColor,
                                                        width = penWidth.px,
                                                    )
                                                )
                                            )
                                        )
                                    }
                                    tool == RaftComposerImageEditorTool.Pencil &&
                                        pencilMode == RaftComposerImagePencilMode.Eraser ->
                                        eraseGestureOrigin?.let { origin ->
                                            state.update(state.history.commitTransaction(origin))
                                        }
                                    tool == RaftComposerImageEditorTool.Mosaic && activeMosaicTiles.isNotEmpty() ->
                                        state.update(
                                            raftComposerImageCommitMosaicGesture(
                                                history = state.history,
                                                tiles = activeMosaicTiles,
                                                seed = activeMosaicSeed,
                                            )
                                        )
                                    tool == RaftComposerImageEditorTool.Text && activeTextAnnotationId != null ->
                                        textGestureOrigin?.let { origin ->
                                            state.update(state.history.commitTransaction(origin))
                                        }
                                    tool == RaftComposerImageEditorTool.Crop -> {
                                        activeCropHandle = RaftCropDragHandle.None
                                        cropDragOriginContent = null
                                    }
                                }
                                eraseGestureOrigin = null
                                textGestureOrigin = null
                                activeTextAnnotationId = null
                                activeCropHandle = RaftCropDragHandle.None
                                cropDragOriginContent = null
                                activeStrokePoints.clear()
                                activeStrokeRevision += 1
                                if (activeMosaicTiles.isNotEmpty()) {
                                    activeMosaicTiles.clear()
                                    activeMosaicRevision += 1
                                }
                            },
                            onDragCancel = {
                                eraseGestureOrigin?.let { origin ->
                                    state.update(state.history.replaceWithoutHistory(origin))
                                }
                                textGestureOrigin?.let { origin ->
                                    state.update(state.history.replaceWithoutHistory(origin))
                                }
                                eraseGestureOrigin = null
                                textGestureOrigin = null
                                activeTextAnnotationId = null
                                activeCropHandle = RaftCropDragHandle.None
                                cropDragOriginContent = null
                                activeStrokePoints.clear()
                                activeStrokeRevision += 1
                                if (activeMosaicTiles.isNotEmpty()) {
                                    activeMosaicTiles.clear()
                                    activeMosaicRevision += 1
                                }
                            }
                        ) { change, dragAmount ->
                            change.consume()
                            if (saving || editorFinishing) return@detectDragGestures
                            when (tool) {
                                RaftComposerImageEditorTool.Pencil ->
                                    if (pencilMode == RaftComposerImagePencilMode.Ink) {
                                        activeStrokePoints.add(change.position)
                                        activeStrokeRevision += 1
                                    } else {
                                        eraseAt(change.position, recordHistory = false)
                                    }
                                RaftComposerImageEditorTool.Text -> textPosition = change.position
                                RaftComposerImageEditorTool.Mosaic -> {
                                    val changed =
                                        raftComposerImageAccumulateMosaicTilesAlongLine(
                                            target = activeMosaicTiles,
                                            start = lastMosaicPoint,
                                            end = change.position,
                                        )
                                    lastMosaicPoint = change.position
                                    if (changed) {
                                        activeMosaicRevision += 1
                                    }
                                }
                                RaftComposerImageEditorTool.Crop -> Unit
                            }
                        }
                            },
                    contentAlignment = Alignment.Center
                ) {
            val committedContent = state.history.content
            key(committedContent, currentCrop) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Kuikly's native Canvas is retained across ordinary snapshot invalidations.
                    // Key the committed surface by immutable editor content so Undo/Redo disposes
                    // the old native node, starts from a blank surface, and replays only the current
                    // operation stack. This mirrors Android View.invalidate() + onDraw() replay.
                    drawRaftComposerBackgroundImage(
                        image = mosaicImage,
                        cropRect = currentCrop,
                    )
                    if (tool != RaftComposerImageEditorTool.Crop) {
                        // Same drawing as the full-resolution export (RaftComposerImageEditorExport).
                        drawRaftComposerImageDrawOperations(
                            image = mosaicImage,
                            content = committedContent,
                            cropRect = currentCrop,
                        )
                    }
                }
            }
            if (tool != RaftComposerImageEditorTool.Crop) {
                val activeMosaicSnapshot =
                    raftComposerImageActiveMosaicTiles(
                        touchedTiles = activeMosaicTiles,
                        committedTiles = state.history.content.mosaicTiles,
                    )
                val activeStrokeSnapshot = activeStrokePoints.toList()
                val activeMosaicSeedSnapshot = activeMosaicSeed
                key(activeMosaicRevision, activeStrokeRevision, selectedPenColor, penWidth, currentCrop) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawRaftComposerImageMosaic(
                            image = mosaicImage,
                            tiles = activeMosaicSnapshot,
                            seed = activeMosaicSeedSnapshot,
                            cropRect = currentCrop,
                        )
                        activeStrokeSnapshot.windowed(2).forEach { segment ->
                            drawLine(
                                color = selectedPenColor,
                                start = segment[0],
                                end = segment[1],
                                strokeWidth = penWidth.px,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                }
                state.history.content.textAnnotations.forEach { annotation ->
                Box(
                    modifier =
                        Modifier
                            .offset {
                                IntOffset(
                                    x = annotation.position.x.roundToInt(),
                                    y = annotation.position.y.roundToInt(),
                                )
                            }
                            .widthIn(min = 48.dp, max = 260.dp)
                            .onGloballyPositioned { coordinates ->
                                val actualSize = coordinates.size
                                textAnnotationSizes[annotation.id] = actualSize
                                val clampedPosition =
                                    raftComposerImageClampTextPosition(
                                        position = annotation.position,
                                        annotationSize = actualSize,
                                        canvasSize = editorCanvasSize,
                                    )
                                if (clampedPosition != annotation.position) {
                                    state.update(
                                        state.history.replaceWithoutHistory(
                                            raftComposerImageMoveTextAnnotation(
                                                content = state.history.content,
                                                annotationId = annotation.id,
                                                position = clampedPosition,
                                            )
                                        )
                                    )
                                }
                            }
                            .raftKeepsBackSwipe(tool == RaftComposerImageEditorTool.Text)
                            .pointerInput(payload.imageUrl, annotation.id, tool) {
                                if (tool != RaftComposerImageEditorTool.Text) return@pointerInput
                                detectDragGestures(
                                    onDragStart = {
                                        focusedTextAnnotationId = annotation.id
                                        selectedPenColor = annotation.color
                                        textGestureOrigin = state.history.content
                                        activeTextAnnotationId = annotation.id
                                    },
                                    onDragEnd = {
                                        textGestureOrigin?.let { origin ->
                                            state.update(state.history.commitTransaction(origin))
                                        }
                                        textGestureOrigin = null
                                        activeTextAnnotationId = null
                                    },
                                    onDragCancel = {
                                        textGestureOrigin?.let { origin ->
                                            state.update(state.history.replaceWithoutHistory(origin))
                                        }
                                        textGestureOrigin = null
                                        activeTextAnnotationId = null
                                    },
                                ) { _, dragAmount ->
                                    val annotationId = activeTextAnnotationId ?: return@detectDragGestures
                                    val current =
                                        state.history.content.textAnnotations.firstOrNull { it.id == annotationId }
                                            ?: return@detectDragGestures
                                    val nextPosition = current.position + dragAmount
                                    state.update(
                                        state.history.replaceWithoutHistory(
                                            raftComposerImageMoveTextAnnotation(
                                                content = state.history.content,
                                                annotationId = annotationId,
                                                position = raftComposerImageClampTextPosition(
                                                    position = nextPosition,
                                                    annotationSize =
                                                        textAnnotationSizes[annotationId]
                                                            ?: raftComposerImageTextFallbackSize(
                                                                text = current.text,
                                                                densityScale = editorDensity.density,
                                                                fontScale = editorDensity.fontScale,
                                                            ),
                                                    canvasSize = editorCanvasSize,
                                                ),
                                            )
                                        )
                                    )
                                }
                            }
                            .background(Color(0xCCFFFFFF)) // raft-color: text annotation drawn on the photo
                            .border(1.dp, RaftColor.StickerInk)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = annotation.text,
                        style = RaftType.ButtonBold.copy(fontSize = 20.sp, lineHeight = 24.sp, color = annotation.color),
                        color = annotation.color,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                    }
            }
                }
                if (tool == RaftComposerImageEditorTool.Crop) {
                    val cropGridAlpha by animateFloatAsState(
                        targetValue = if (activeCropHandle != RaftCropDragHandle.None) 1f else 0f,
                        animationSpec = tween(durationMillis = if (activeCropHandle != RaftCropDragHandle.None) 150 else 300),
                        label = "raft_crop_grid_alpha",
                    )
                    // Draw the crop frame & outset L-brackets as an unclipped sibling above the
                    // image Box so they rest cleanly on the black stage margin (or dimmed scrim).
                    Canvas(
                        modifier =
                            Modifier
                                .requiredSize(width = captureSize.width.dp, height = captureSize.height.dp)
                                .graphicsLayer {
                                    rotationZ = quarterTurns * 90f
                                }
                    ) {
                        drawRaftCropOverlay(
                            cropRect = transientCropRect,
                            canvasSize = Size(size.width, size.height),
                            density = editorDensity.density,
                            gridAlpha = cropGridAlpha,
                            activeHandle = activeCropHandle,
                        )
                    }
                }
            }
        }
        if (desktopChrome != null) {
            // The desktop's tools are in the top bar; their options open as popovers below.
        } else if (tool == RaftComposerImageEditorTool.Pencil && pencilOptionsExpanded) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(
                            raftFilePreviewEditorControlsHeight(
                                secondaryControlsVisible = true,
                                bottomPadding = editorBottomPadding,
                            )
                        )
                        .background(RaftColor.SurfaceWhite)
            ) {
                RaftFilePreviewPencilOptions(
                    mode = pencilMode,
                    selectedColor = selectedPenColor,
                    enabled = !saving && !editorFinishing,
                    onSelectEraser = { pencilMode = RaftComposerImagePencilMode.Eraser },
                    onSelectColor = { color ->
                        selectedPenColor = color
                        pencilMode = RaftComposerImagePencilMode.Ink
                    },
                    width = penWidth,
                    onSelectWidth = { width ->
                        penWidth = width
                        pencilMode = RaftComposerImagePencilMode.Ink
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = RaftAppSpacing.Sm,
                                top = 6.dp,
                                end = RaftAppSpacing.Sm,
                                bottom = RaftAppSpacing.Sm,
                            ),
                )
                RaftFilePreviewImageEditorPrimaryControls(
                    tool = tool,
                    saving = saving || editorFinishing,
                    imageAvailable = payload.imageUrl != null,
                    onSelectTool = ::selectTool,
                    onRotate = ::rotateClockwise,
                    onDone = ::requestDone,
                )
                Box(modifier = Modifier.fillMaxWidth().height(editorBottomPadding))
            }
        } else if (tool == RaftComposerImageEditorTool.Text) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(
                            raftFilePreviewEditorControlsHeight(
                                secondaryControlsVisible = true,
                                bottomPadding = editorBottomPadding,
                            )
                        )
                        .background(RaftColor.SurfaceWhite)
            ) {
                textInputRow(
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = RaftAppSpacing.Sm,
                            end = RaftAppSpacing.Sm,
                            bottom = RaftAppSpacing.Sm,
                        )
                )
                RaftFilePreviewImageEditorPrimaryControls(
                    tool = tool,
                    saving = saving || editorFinishing,
                    imageAvailable = payload.imageUrl != null,
                    onSelectTool = ::selectTool,
                    onRotate = ::rotateClockwise,
                    onDone = ::requestDone,
                )
                Box(modifier = Modifier.fillMaxWidth().height(editorBottomPadding))
            }
        } else if (tool == RaftComposerImageEditorTool.Crop) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(
                            raftFilePreviewEditorControlsHeight(
                                secondaryControlsVisible = true,
                                bottomPadding = editorBottomPadding,
                            )
                        )
                        .background(RaftColor.SurfaceWhite)
            ) {
                RaftFilePreviewCropOptions(
                    aspect = cropAspect,
                    onSelectAspect = ::selectCropAspect,
                    canReset = !transientCropRect.isUncropped || !state.history.content.cropRect.isUncropped,
                    enabled = !saving && !editorFinishing,
                    onReset = ::resetCrop,
                    onApply = {
                        applyCurrentCrop()
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = RaftAppSpacing.Sm,
                                top = 6.dp,
                                end = RaftAppSpacing.Sm,
                                bottom = RaftAppSpacing.Sm,
                            ),
                )
                RaftFilePreviewImageEditorPrimaryControls(
                    tool = tool,
                    saving = saving || editorFinishing,
                    imageAvailable = payload.imageUrl != null,
                    onSelectTool = ::selectTool,
                    onRotate = ::rotateClockwise,
                    onDone = ::requestDone,
                )
                Box(modifier = Modifier.fillMaxWidth().height(editorBottomPadding))
            }
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(
                            raftFilePreviewEditorControlsHeight(
                                secondaryControlsVisible = false,
                                bottomPadding = editorBottomPadding,
                            )
                        )
                        .background(RaftColor.SurfaceWhite)
            ) {
                RaftFilePreviewImageEditorPrimaryControls(
                    tool = tool,
                    saving = saving || editorFinishing,
                    imageAvailable = payload.imageUrl != null,
                    onSelectTool = ::selectTool,
                    onRotate = ::rotateClockwise,
                    onDone = ::requestDone,
                )
                Box(modifier = Modifier.fillMaxWidth().height(editorBottomPadding))
            }
        }
    }
    if (desktopChrome != null) {
        // The active tool's options, in a popover under it (the same option rows as the phone's).
        val optionsTool = tool.takeIf { it != RaftComposerImageEditorTool.Mosaic }
        val anchor = optionsTool?.let { desktopToolBounds[it] }
        if (optionsTool != null && anchor != null) {
            RaftComposerImageDesktopToolPopover(
                anchorLeft = anchor.first,
                anchorRight = anchor.second,
                width = if (optionsTool == RaftComposerImageEditorTool.Crop) 392.dp else 380.dp,
            ) {
                when (optionsTool) {
                    RaftComposerImageEditorTool.Pencil ->
                        RaftFilePreviewPencilOptions(
                            mode = pencilMode,
                            selectedColor = selectedPenColor,
                            enabled = editorActionsEnabled,
                            onSelectEraser = { pencilMode = RaftComposerImagePencilMode.Eraser },
                            onSelectColor = { color ->
                                selectedPenColor = color
                                pencilMode = RaftComposerImagePencilMode.Ink
                            },
                            width = penWidth,
                            onSelectWidth = { width ->
                                penWidth = width
                                pencilMode = RaftComposerImagePencilMode.Ink
                            },
                        )
                    RaftComposerImageEditorTool.Text -> {
                        textInputRow(Modifier.fillMaxWidth())
                        Box(modifier = Modifier.height(RaftAppSpacing.Sm))
                        RaftComposerImageColorRow(
                            selectedColor = selectedPenColor,
                            enabled = editorActionsEnabled,
                            onSelectColor = ::selectTextColor,
                        )
                    }
                    RaftComposerImageEditorTool.Crop ->
                        RaftFilePreviewCropOptions(
                            aspect = cropAspect,
                            onSelectAspect = ::selectCropAspect,
                            canReset = !transientCropRect.isUncropped || !state.history.content.cropRect.isUncropped,
                            enabled = editorActionsEnabled,
                            onReset = ::resetCrop,
                            onApply = { applyCurrentCrop() },
                        )
                    RaftComposerImageEditorTool.Mosaic -> Unit
                }
            }
        }
    }
    }
}

/** The pen colours as one radio row (the pen options' swatches; the desktop Text popover). */
@Composable
internal fun RaftComposerImageColorRow(
    selectedColor: Color,
    enabled: Boolean,
    onSelectColor: (Color) -> Unit,
    modifier: Modifier = Modifier,
) {
    val penLabel = stringResource(Res.string.file_preview_toolbar_pen)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftComposerImageEditorPenColors.forEachIndexed { index, color ->
            RaftFilePreviewColorSwatch(
                color = color,
                selected = selectedColor == color,
                enabled = enabled,
                label = "$penLabel ${index + 1}",
                onClick = { onSelectColor(color) },
            )
        }
    }
}

@Composable
private fun RaftFilePreviewImageEditorPrimaryControls(
    tool: RaftComposerImageEditorTool,
    saving: Boolean,
    imageAvailable: Boolean,
    onSelectTool: (RaftComposerImageEditorTool) -> Unit,
    onRotate: () -> Unit,
    onDone: () -> Unit,
) {
    // Tools, then Rotate (an action, not a mode), then Done; Undo / Redo stay in the page header.
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(
                    start = RaftAppSpacing.Sm,
                    top = 6.dp,
                    end = RaftAppSpacing.Sm,
                ),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RaftFilePreviewEditorToolButton(
            label = stringResource(Res.string.file_preview_toolbar_pen),
            icon = RaftLucideIconName.Pencil,
            selected = tool == RaftComposerImageEditorTool.Pencil,
            enabled = !saving,
            onClick = { onSelectTool(RaftComposerImageEditorTool.Pencil) }
        )
        RaftFilePreviewEditorToolButton(
            label = stringResource(Res.string.file_preview_toolbar_text),
            icon = RaftLucideIconName.Type,
            selected = tool == RaftComposerImageEditorTool.Text,
            enabled = !saving,
            onClick = { onSelectTool(RaftComposerImageEditorTool.Text) }
        )
        RaftFilePreviewEditorToolButton(
            label = stringResource(Res.string.file_preview_toolbar_mosaic),
            icon = RaftLucideIconName.Mosaic,
            selected = tool == RaftComposerImageEditorTool.Mosaic,
            enabled = !saving,
            onClick = { onSelectTool(RaftComposerImageEditorTool.Mosaic) }
        )
        RaftFilePreviewEditorToolButton(
            label = stringResource(Res.string.file_preview_toolbar_crop),
            icon = RaftLucideIconName.Crop,
            selected = tool == RaftComposerImageEditorTool.Crop,
            enabled = !saving,
            onClick = { onSelectTool(RaftComposerImageEditorTool.Crop) }
        )
        RaftFilePreviewEditorToolButton(
            label = stringResource(Res.string.file_preview_toolbar_rotate),
            icon = RaftLucideIconName.RotateCw,
            selected = false,
            enabled = !saving && imageAvailable,
            onClick = onRotate
        )
        Box(modifier = Modifier.weight(1f))
        RaftFilePreviewImageEditorDoneButton(
            saving = saving,
            imageAvailable = imageAvailable,
            onDone = onDone,
        )
        Box(modifier = Modifier.size(width = 12.dp, height = 1.dp))
    }
}

@Composable
internal fun RaftFilePreviewPencilOptions(
    mode: RaftComposerImagePencilMode,
    selectedColor: Color,
    enabled: Boolean,
    onSelectEraser: () -> Unit,
    onSelectColor: (Color) -> Unit,
    width: RaftComposerImagePenWidth,
    onSelectWidth: (RaftComposerImagePenWidth) -> Unit,
    modifier: Modifier = Modifier,
) {
    val penLabel = stringResource(Res.string.file_preview_toolbar_pen)
    // Eraser | two widths | colours; scrolls sideways on a narrow phone rather than squeezing.
    Row(
        modifier = modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftFilePreviewBorderlessIconButton(
            icon = RaftLucideIconName.Eraser,
            label = stringResource(Res.string.file_preview_toolbar_erase),
            onClick = onSelectEraser,
            enabled = enabled,
            iconColor =
                if (mode == RaftComposerImagePencilMode.Eraser) RaftColor.AccentRedArgb else raftArgbHex(raftComposerImageOptionInk()),
            size = RaftIconButtonSize.Lg,
            iconSize = 22.dp,
        )
        Box(
            modifier =
                Modifier
                    .size(width = 1.dp, height = 28.dp)
                    .background(raftComposerImageOptionMuted().copy(alpha = 0.45f))
        )
        RaftComposerImagePenWidth.entries.forEach { choice ->
            RaftFilePreviewPenWidthChoice(
                dotSize = if (choice == RaftComposerImagePenWidth.Thin) 6.dp else 13.dp,
                selected = mode == RaftComposerImagePencilMode.Ink && width == choice,
                enabled = enabled,
                label =
                    stringResource(
                        if (choice == RaftComposerImagePenWidth.Thin) {
                            Res.string.file_preview_pen_width_thin
                        } else {
                            Res.string.file_preview_pen_width_thick
                        }
                    ),
                onClick = { onSelectWidth(choice) },
            )
        }
        Box(
            modifier =
                Modifier
                    .size(width = 1.dp, height = 28.dp)
                    .background(raftComposerImageOptionMuted().copy(alpha = 0.45f))
        )
        RaftComposerImageEditorPenColors.forEachIndexed { index, color ->
            RaftFilePreviewColorSwatch(
                color = color,
                selected = mode == RaftComposerImagePencilMode.Ink && selectedColor == color,
                enabled = enabled,
                label = "$penLabel ${index + 1}",
                onClick = { onSelectColor(color) },
            )
        }
    }
}

@Composable
internal fun RaftFilePreviewPenWidthChoice(
    dotSize: androidx.compose.ui.unit.Dp,
    selected: Boolean,
    enabled: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    // One choice of the pen width group (a radio, like the colour swatches): a dot of the width.
    val source = rememberRaftInteractionSource()
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Medium, enabled = enabled)
    Box(
        modifier =
            Modifier
                .size(28.dp)
                .raftPointerHover(source, enabled)
                .raftStateOverlay(overlay, CircleShape)
                .raftTouchTarget(enabled = enabled, interactionSource = source, onClick = onClick)
                .selectable(
                    selected = selected,
                    interactionSource = source,
                    indication = null,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                )
                .semantics { contentDescription = label }
                .border(
                    width = if (selected) RaftAppStroke.Strong else 0.dp,
                    color = if (selected) RaftTheme.colors.lineStrong else Color.Transparent,
                    shape = CircleShape,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(dotSize)
                    .background(raftComposerImageOptionInk(), CircleShape)
        )
    }
}

@Composable
internal fun RaftFilePreviewColorSwatch(
    color: Color,
    selected: Boolean,
    enabled: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    // One choice of the pen colour group: a radio, with the design-system hover / press overlay
    // in the swatch's circle.
    val source = rememberRaftInteractionSource()
    val overlay = rememberRaftStateOverlay(source, RaftHoverTier.Medium, enabled = enabled)
    Box(
        modifier =
            Modifier
                .size(28.dp)
                .raftPointerHover(source, enabled)
                .raftStateOverlay(overlay, CircleShape)
                .raftTouchTarget(enabled = enabled, interactionSource = source, onClick = onClick)
                .selectable(
                    selected = selected,
                    interactionSource = source,
                    indication = null,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                )
                .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .size(if (selected) 26.dp else 22.dp)
                    .background(color, CircleShape)
                    // The edge follows the circle: a square edge clipped by the circle showed its
                    // straight sides inside a dark swatch (artin, #32).
                    .border(
                        width = if (selected) RaftAppStroke.Strong else RaftAppStroke.Thin,
                        color = RaftTheme.colors.lineStrong,
                        shape = CircleShape,
                    )
        )
    }
}

@Composable
internal fun RaftFilePreviewCropOptions(
    aspect: RaftComposerImageCropAspect,
    onSelectAspect: (RaftComposerImageCropAspect) -> Unit,
    canReset: Boolean,
    enabled: Boolean,
    onReset: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Free / 1:1 / Original: the shape the crop rectangle keeps while its handles move.
        RaftSegmentedControl(modifier = Modifier.weight(1f, fill = false)) {
            RaftComposerImageCropAspect.entries.forEach { choice ->
                RaftSegment(
                    text =
                        stringResource(
                            when (choice) {
                                RaftComposerImageCropAspect.Free -> Res.string.file_preview_crop_aspect_free
                                RaftComposerImageCropAspect.Square -> Res.string.file_preview_crop_aspect_square
                                RaftComposerImageCropAspect.Original -> Res.string.file_preview_crop_aspect_original
                            }
                        ),
                    selected = aspect == choice,
                    enabled = enabled,
                    onClick = { onSelectAspect(choice) },
                )
            }
        }
        RaftButton(
            text = stringResource(Res.string.file_preview_crop_reset),
            onClick = onReset,
            enabled = enabled && canReset,
        )
        RaftButton(
            text = stringResource(Res.string.file_preview_crop_apply),
            onClick = onApply,
            enabled = enabled,
            variant = RaftButtonVariant.Primary,
        )
    }
}

@Composable
private fun RaftFilePreviewEditorToolButton(
    label: String,
    icon: RaftLucideIconName,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // raft-ui ghost action (hover / press overlay, focus ring); the chosen tool reads from its
    // accent icon and bold label.
    RaftPanelAction(
        onClick = onClick,
        enabled = enabled,
        modifier =
            modifier
                .padding(horizontal = 2.dp)
                .semantics {
                    contentDescription = label
                    this.selected = selected
                },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            RaftLucideIcon(
                name = icon,
                color = if (enabled) raftFilePreviewEditorToolIconColor(selected = selected) else RaftColor.TextMutedGrayArgb,
                modifier = Modifier.size(20.dp),
            )
            Box(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (enabled) {
                    if (selected) RaftColor.TextBlack else RaftColor.TextMutedGray
                } else {
                    RaftColor.TextMutedGray
                },
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun RaftFilePreviewBorderlessIconButton(
    icon: RaftLucideIconName,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    iconColor: String = raftArgbHex(raftComposerImageOptionInk()),
    size: RaftIconButtonSize = RaftIconButtonSize.Lg,
    iconSize: androidx.compose.ui.unit.Dp = 22.dp,
    modifier: Modifier = Modifier,
) {
    // raft-ui ghost icon button: transparent at rest, press overlay on hover and press.
    RaftIconButton(
        onClick = onClick,
        tooltip = label,
        modifier = modifier,
        variant = RaftButtonVariant.Ghost,
        size = size,
        enabled = enabled,
    ) {
        // The undo / redo glyph keeps its 22dp in the 32dp (`Md`, 18dp glyph) box.
        RaftLucideIcon(
            name = icon,
            color = if (enabled) iconColor else raftArgbHex(raftComposerImageOptionMuted()),
            modifier = Modifier.requiredSize(iconSize),
        )
    }
}

/*
 * The editor's option rows (pen, text colours, crop) draw with the enclosing theme, so the same
 * rows sit on the phone's bottom bar (the app's appearance) and in the desktop popovers (the
 * editor's dark chrome). Under the app's own theme these are RaftColor.TextBlack / TextMutedGray.
 */
@Composable
private fun raftComposerImageOptionInk(): Color = RaftTheme.colors.foreground

@Composable
private fun raftComposerImageOptionMuted(): Color =
    if (RaftTheme.isDark) RaftTheme.colors.foregroundMuted else build.raft.app.designtokens.RaftUiPalette.neutral500

internal fun raftFilePreviewEditorToolIconColor(selected: Boolean): String =
    if (selected) RaftColor.AccentRedArgb else RaftColor.TextBlackArgb

internal fun raftFilePreviewPencilOptionsExpandedAfterToolSelection(
    currentTool: RaftComposerImageEditorTool,
    selectedTool: RaftComposerImageEditorTool,
    currentlyExpanded: Boolean,
): Boolean =
    when (selectedTool) {
        RaftComposerImageEditorTool.Pencil ->
            if (currentTool == RaftComposerImageEditorTool.Pencil) {
                !currentlyExpanded
            } else {
                true
            }
        RaftComposerImageEditorTool.Text,
        RaftComposerImageEditorTool.Mosaic,
        RaftComposerImageEditorTool.Crop -> false
    }

internal fun raftFilePreviewEditorControlsHeight(
    secondaryControlsVisible: Boolean,
    bottomPadding: androidx.compose.ui.unit.Dp,
): androidx.compose.ui.unit.Dp =
    6.dp +
        bottomPadding +
        RaftAppSize.IconButton +
        if (secondaryControlsVisible) RaftAppSpacing.Sm + RaftAppSize.IconButton else 0.dp

internal fun raftFilePreviewEditorBottomPadding(
    keyboardInsetDp: Float,
    bottomSafeArea: androidx.compose.ui.unit.Dp,
    keyboardInsetExcludesBottomSafeArea: Boolean,
): androidx.compose.ui.unit.Dp {
    val keyboardInset = keyboardInsetDp.coerceAtLeast(0f).dp
    val safeAreaInset =
        if (keyboardInsetDp > 0f && !keyboardInsetExcludesBottomSafeArea) {
            0.dp
        } else {
            bottomSafeArea
        }
    return 6.dp + keyboardInset + safeAreaInset
}

internal fun raftComposerImageTextFallbackSize(
    text: String,
    densityScale: Float = 1f,
    fontScale: Float = 1f,
): IntSize {
    val charactersPerLine = 18
    val lineCount = ceil(text.length.coerceAtLeast(1) / charactersPerLine.toFloat()).toInt().coerceIn(1, 3)
    val safeDensity = densityScale.coerceAtLeast(0.1f)
    val safeFontScale = fontScale.coerceAtLeast(0.1f)
    val widthDp =
        if (text.length > charactersPerLine) {
            260f
        } else {
            (text.length.coerceAtLeast(1) * 13f + 18f).coerceIn(48f, 260f)
        }
    val heightPx = lineCount * 24f * safeDensity * safeFontScale + 10f * safeDensity
    return IntSize(
        width = (widthDp * safeDensity).roundToInt(),
        height = heightPx.roundToInt(),
    )
}

internal fun RaftComposerImageTextAnnotation.hitTest(
    point: Offset,
    layoutSize: IntSize = raftComposerImageTextFallbackSize(text),
): Boolean {
    val width = layoutSize.width.toFloat()
    val height = layoutSize.height.toFloat()
    return point.x >= position.x - 10f &&
        point.x <= position.x + width &&
        point.y >= position.y - 10f &&
        point.y <= position.y + height
}

internal fun raftComposerImageTopmostTextAnnotationAt(
    annotations: List<RaftComposerImageTextAnnotation>,
    point: Offset,
    layoutSizes: Map<Int, IntSize> = emptyMap(),
    densityScale: Float = 1f,
    fontScale: Float = 1f,
): RaftComposerImageTextAnnotation? =
    annotations.lastOrNull { annotation ->
        annotation.hitTest(
            point = point,
            layoutSize =
                layoutSizes[annotation.id]
                    ?: raftComposerImageTextFallbackSize(
                        text = annotation.text,
                        densityScale = densityScale,
                        fontScale = fontScale,
                    ),
        )
    }

internal fun raftComposerImageEraseTextAnnotations(
    annotations: List<RaftComposerImageTextAnnotation>,
    point: Offset,
    layoutSizes: Map<Int, IntSize> = emptyMap(),
    densityScale: Float = 1f,
    fontScale: Float = 1f,
): List<RaftComposerImageTextAnnotation> =
    annotations.filterNot { annotation ->
        annotation.hitTest(
            point = point,
            layoutSize =
                layoutSizes[annotation.id]
                    ?: raftComposerImageTextFallbackSize(
                        text = annotation.text,
                        densityScale = densityScale,
                        fontScale = fontScale,
                    ),
        )
    }

internal fun raftComposerImageClampTextPosition(
    position: Offset,
    annotationSize: IntSize,
    canvasSize: IntSize,
): Offset {
    val maxX =
        if (canvasSize.width > 0) {
            (canvasSize.width - annotationSize.width).coerceAtLeast(0).toFloat()
        } else {
            Float.POSITIVE_INFINITY
        }
    val maxY =
        if (canvasSize.height > 0) {
            (canvasSize.height - annotationSize.height).coerceAtLeast(0).toFloat()
        } else {
            Float.POSITIVE_INFINITY
        }
    return Offset(
        x = position.x.coerceIn(0f, maxX),
        y = position.y.coerceIn(0f, maxY),
    )
}

internal fun raftComposerImageMoveTextAnnotation(
    content: RaftComposerImageEditorContent,
    annotationId: Int,
    position: Offset,
): RaftComposerImageEditorContent {
    var changed = false
    val nextAnnotations =
        content.textAnnotations.map { annotation ->
            if (annotation.id == annotationId && annotation.position != position) {
                changed = true
                annotation.copy(position = position)
            } else {
                annotation
            }
        }
    return if (changed) content.copy(textAnnotations = nextAnnotations) else content
}

internal fun raftComposerImageAddTextDraft(
    content: RaftComposerImageEditorContent,
    draft: String,
    position: Offset,
    annotationId: Int,
    color: Color = RaftComposerImageTextDefaultColor,
): RaftComposerImageEditorContent {
    val text = draft.trim()
    if (text.isEmpty()) return content
    return content.copy(
        textAnnotations =
            content.textAnnotations +
                RaftComposerImageTextAnnotation(
                    id = annotationId,
                    text = text,
                    position = position,
                    color = color,
                )
    )
}

internal fun raftComposerImageEraseStrokes(
    strokes: List<RaftComposerImageStroke>,
    point: Offset,
): List<RaftComposerImageStroke> =
    strokes.filterNot { stroke -> raftComposerImageStrokeHit(stroke.points, point) }

internal fun raftComposerImageMosaicTilesAt(
    point: Offset,
    tileSizePx: Float = RaftComposerImageMosaicTileSizePx,
    brushRadius: Int = RaftComposerImageMosaicBrushRadius,
): Set<RaftComposerImageMosaicTile> {
    val tiles = mutableSetOf<RaftComposerImageMosaicTile>()
    raftComposerImageAccumulateMosaicTiles(
        target = tiles,
        point = point,
        tileSizePx = tileSizePx,
        brushRadius = brushRadius,
    )
    return tiles
}

/** A fresh mosaic seed from the platform's secure random source ([Uuid.random]). */
@OptIn(ExperimentalUuidApi::class)
internal fun raftComposerImageNewMosaicSeed(): Long = Uuid.random().toLongs { most, least -> most xor least }

internal fun raftComposerImageCommitMosaicGesture(
    history: RaftComposerImageEditorHistory,
    tiles: Collection<RaftComposerImageMosaicTile>,
    seed: Long,
): RaftComposerImageEditorHistory {
    if (tiles.isEmpty()) return history
    val committedTiles = tiles.toSet() - history.content.mosaicTiles
    if (committedTiles.isEmpty()) return history
    val nextTiles = history.content.mosaicTiles + committedTiles
    return history.apply(
        history.content.copy(
            mosaicTiles = nextTiles,
            drawOperations =
                history.content.raftComposerImageResolvedDrawOperations() +
                    RaftComposerImageDrawOperation.Mosaic(committedTiles, seed),
        )
    )
}

internal fun raftComposerImageActiveMosaicTiles(
    touchedTiles: Set<RaftComposerImageMosaicTile>,
    committedTiles: Set<RaftComposerImageMosaicTile>,
): Set<RaftComposerImageMosaicTile> = touchedTiles - committedTiles

internal fun RaftComposerImageEditorContent.raftComposerImageAppendStroke(
    stroke: RaftComposerImageStroke,
): RaftComposerImageEditorContent =
    copy(
        strokes = strokes + stroke,
        drawOperations =
            raftComposerImageResolvedDrawOperations() +
                RaftComposerImageDrawOperation.Pencil(stroke),
    )

internal fun RaftComposerImageEditorContent.raftComposerImageResolvedDrawOperations():
    List<RaftComposerImageDrawOperation> =
    if (drawOperations.isNotEmpty()) {
        drawOperations
    } else {
        buildList {
            if (mosaicTiles.isNotEmpty()) {
                add(RaftComposerImageDrawOperation.Mosaic(mosaicTiles, RaftComposerImageMosaicLegacySeed))
            }
            strokes.forEach { add(RaftComposerImageDrawOperation.Pencil(it)) }
        }
    }

internal fun RaftComposerImageEditorContent.raftComposerImageRetainDrawOperations(
    strokes: List<RaftComposerImageStroke>,
    mosaicTiles: Set<RaftComposerImageMosaicTile>,
): RaftComposerImageEditorContent {
    val retained =
        raftComposerImageResolvedDrawOperations().mapNotNull { operation ->
            when (operation) {
                is RaftComposerImageDrawOperation.Mosaic ->
                    (operation.tiles intersect mosaicTiles)
                        .takeIf { it.isNotEmpty() }
                        ?.let { operation.copy(tiles = it) }
                is RaftComposerImageDrawOperation.Pencil ->
                    operation.takeIf { operation.stroke in strokes }
            }
        }
    return copy(drawOperations = retained)
}

internal fun raftComposerImageAccumulateMosaicTiles(
    target: MutableSet<RaftComposerImageMosaicTile>,
    point: Offset,
    tileSizePx: Float = RaftComposerImageMosaicTileSizePx,
    brushRadius: Int = RaftComposerImageMosaicBrushRadius,
): Boolean {
    if (tileSizePx <= 0f || brushRadius < 0) return false
    val centerColumn = floor(point.x / tileSizePx).toInt()
    val centerRow = floor(point.y / tileSizePx).toInt()
    var changed = false
    for (column in (centerColumn - brushRadius)..(centerColumn + brushRadius)) {
        for (row in (centerRow - brushRadius)..(centerRow + brushRadius)) {
            if (column >= 0 && row >= 0) {
                changed = target.add(RaftComposerImageMosaicTile(column = column, row = row)) || changed
            }
        }
    }
    return changed
}

internal fun raftComposerImageAccumulateMosaicTilesAlongLine(
    target: MutableSet<RaftComposerImageMosaicTile>,
    start: Offset,
    end: Offset,
    tileSizePx: Float = RaftComposerImageMosaicTileSizePx,
    brushRadius: Int = RaftComposerImageMosaicBrushRadius,
): Boolean {
    if (tileSizePx <= 0f || brushRadius < 0) return false
    val dx = end.x - start.x
    val dy = end.y - start.y
    val distance = sqrt(dx * dx + dy * dy)
    val step = (tileSizePx * 0.5f).coerceAtLeast(4f)
    var changed = raftComposerImageAccumulateMosaicTiles(target, start, tileSizePx, brushRadius)
    if (distance > 0f) {
        val steps = ceil(distance / step).toInt()
        for (i in 1..steps) {
            val t = i.toFloat() / steps.toFloat()
            val point = Offset(start.x + dx * t, start.y + dy * t)
            changed = raftComposerImageAccumulateMosaicTiles(target, point, tileSizePx, brushRadius) || changed
        }
    }
    return changed
}

/**
 * Where one mosaic [tile] takes its colour from and where it is painted. The colour pixel is picked
 * at random (from [seed] and the tile, so the same operation always draws the same) anywhere in the
 * tile widened by [RaftComposerImageMosaicSampleSpread] tiles on each side, and a random
 * [RaftComposerImageMosaicSample.jitter] wash goes over it: no tile is a fixed function (centre
 * pixel, mean) of the pixels under it, which is what de-mosaicing models invert.
 */
internal fun raftComposerImageMosaicSample(
    tile: RaftComposerImageMosaicTile,
    seed: Long,
    imageWidth: Int,
    imageHeight: Int,
    canvasWidth: Float,
    canvasHeight: Float,
    tileSizePx: Float = RaftComposerImageMosaicTileSizePx,
    cropRect: RaftComposerImageCropRect = RaftComposerImageCropRect.Uncropped,
): RaftComposerImageMosaicSample? {
    if (
        imageWidth <= 0 ||
        imageHeight <= 0 ||
        canvasWidth <= 0f ||
        canvasHeight <= 0f ||
        tileSizePx <= 0f
    ) {
        return null
    }
    val effectiveWidth = (imageWidth * cropRect.widthFraction).coerceAtLeast(1f)
    val effectiveHeight = (imageHeight * cropRect.heightFraction).coerceAtLeast(1f)
    val scale = min(canvasWidth / effectiveWidth, canvasHeight / effectiveHeight)
    if (!scale.isFinite() || scale <= 0f) return null
    val renderedWidth = effectiveWidth * scale
    val renderedHeight = effectiveHeight * scale
    val renderedLeft = (canvasWidth - renderedWidth) / 2f
    val renderedTop = (canvasHeight - renderedHeight) / 2f
    val renderedRight = renderedLeft + renderedWidth
    val renderedBottom = renderedTop + renderedHeight
    val tileLeft = tile.column * tileSizePx
    val tileTop = tile.row * tileSizePx
    val destinationLeft = maxOf(tileLeft, renderedLeft)
    val destinationTop = maxOf(tileTop, renderedTop)
    val destinationRight = minOf(tileLeft + tileSizePx + 0.5f, renderedRight)
    val destinationBottom = minOf(tileTop + tileSizePx + 0.5f, renderedBottom)
    if (destinationRight <= destinationLeft || destinationBottom <= destinationTop) return null
    val spread = tileSizePx * RaftComposerImageMosaicSampleSpread
    val windowLeft = maxOf(tileLeft - spread, renderedLeft)
    val windowTop = maxOf(tileTop - spread, renderedTop)
    val windowRight = minOf(tileLeft + tileSizePx + spread, renderedRight)
    val windowBottom = minOf(tileTop + tileSizePx + spread, renderedBottom)
    val random = RaftComposerImageMosaicTileRandom(seed, tile)
    val pickX = windowLeft + random.nextUnit() * (windowRight - windowLeft)
    val pickY = windowTop + random.nextUnit() * (windowBottom - windowTop)
    val jitter = (random.nextUnit() * 2f - 1f) * RaftComposerImageMosaicMaxJitterAlpha
    val sampleX =
        ((pickX - renderedLeft) / scale + cropRect.left * imageWidth)
            .toInt()
            .coerceIn(0, imageWidth - 1)
    val sampleY =
        ((pickY - renderedTop) / scale + cropRect.top * imageHeight)
            .toInt()
            .coerceIn(0, imageHeight - 1)
    val destinationX = floor(destinationLeft).toInt()
    val destinationY = floor(destinationTop).toInt()
    return RaftComposerImageMosaicSample(
        sourceX = sampleX,
        sourceY = sampleY,
        destinationX = destinationX,
        destinationY = destinationY,
        destinationWidth = (ceil(destinationRight).toInt() - destinationX).coerceAtLeast(1),
        destinationHeight = (ceil(destinationBottom).toInt() - destinationY).coerceAtLeast(1),
        jitter = jitter,
    )
}

/**
 * Per-tile random numbers derived from a mosaic operation's seed (SplitMix64). The seed itself comes
 * from a secure source; this only spreads it over the tiles so redraws are identical.
 */
private class RaftComposerImageMosaicTileRandom(seed: Long, tile: RaftComposerImageMosaicTile) {
    private var state: Long =
        seed xor (tile.column.toLong() * -0x61c8864680b583ebL) xor (tile.row.toLong() * -0x3d4d51c2d82b14b1L)

    fun nextUnit(): Float {
        state += -0x61c8864680b583ebL
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        z = z xor (z ushr 31)
        // Top 24 bits -> [0, 1).
        return (z ushr 40).toFloat() / (1 shl 24).toFloat()
    }
}

internal fun raftComposerBackgroundImageSrcRect(
    imageWidth: Int,
    imageHeight: Int,
    cropRect: RaftComposerImageCropRect = RaftComposerImageCropRect.Uncropped,
): Pair<IntOffset, IntSize> {
    if (imageWidth <= 0 || imageHeight <= 0) {
        return Pair(IntOffset.Zero, IntSize.Zero)
    }
    val srcX = (cropRect.left * imageWidth).roundToInt().coerceIn(0, imageWidth - 1)
    val srcY = (cropRect.top * imageHeight).roundToInt().coerceIn(0, imageHeight - 1)
    val srcRight = (cropRect.right * imageWidth).roundToInt().coerceIn(srcX + 1, imageWidth)
    val srcBottom = (cropRect.bottom * imageHeight).roundToInt().coerceIn(srcY + 1, imageHeight)
    val srcWidth = (srcRight - srcX).coerceAtLeast(1)
    val srcHeight = (srcBottom - srcY).coerceAtLeast(1)
    return Pair(IntOffset(srcX, srcY), IntSize(srcWidth, srcHeight))
}

internal fun DrawScope.drawRaftComposerBackgroundImage(
    image: ImageBitmap?,
    cropRect: RaftComposerImageCropRect = RaftComposerImageCropRect.Uncropped,
) {
    val readyImage = image?.takeIf { it.width > 0 && it.height > 0 } ?: return
    val (srcOffset, srcSize) =
        raftComposerBackgroundImageSrcRect(
            imageWidth = readyImage.width,
            imageHeight = readyImage.height,
            cropRect = cropRect,
        )
    if (srcSize.width <= 0 || srcSize.height <= 0) return
    val dstWidth = size.width.roundToInt().coerceAtLeast(1)
    val dstHeight = size.height.roundToInt().coerceAtLeast(1)
    drawImage(
        image = readyImage,
        srcOffset = srcOffset,
        srcSize = srcSize,
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(dstWidth, dstHeight),
    )
}

internal fun DrawScope.drawRaftComposerImageMosaic(
    image: ImageBitmap?,
    tiles: Collection<RaftComposerImageMosaicTile>,
    seed: Long,
    cropRect: RaftComposerImageCropRect = RaftComposerImageCropRect.Uncropped,
) {
    val readyImage = image?.takeIf { it.width > 0 && it.height > 0 } ?: return
    tiles.forEach { tile ->
        val sample =
            raftComposerImageMosaicSample(
                tile = tile,
                seed = seed,
                imageWidth = readyImage.width,
                imageHeight = readyImage.height,
                canvasWidth = size.width,
                canvasHeight = size.height,
                cropRect = cropRect,
            ) ?: return@forEach
        drawImage(
            image = readyImage,
            srcOffset = IntOffset(sample.sourceX, sample.sourceY),
            srcSize = IntSize(1, 1),
            dstOffset = IntOffset(sample.destinationX, sample.destinationY),
            dstSize = IntSize(sample.destinationWidth, sample.destinationHeight),
        )
        if (sample.jitter != 0f) {
            drawRect(
                color = if (sample.jitter > 0f) Color.White else Color.Black, // raft-color: mosaic wash over photo pixels, not UI
                topLeft = Offset(sample.destinationX.toFloat(), sample.destinationY.toFloat()),
                size = Size(sample.destinationWidth.toFloat(), sample.destinationHeight.toFloat()),
                alpha = abs(sample.jitter),
            )
        }
    }
}

internal fun raftComposerImageEraseMosaicTiles(
    tiles: Set<RaftComposerImageMosaicTile>,
    point: Offset,
    tileSizePx: Float = RaftComposerImageMosaicTileSizePx,
): Set<RaftComposerImageMosaicTile> {
    if (tiles.isEmpty() || tileSizePx <= 0f) return tiles
    val thresholdSquared = 24f * 24f
    return tiles.filterTo(mutableSetOf()) { tile ->
        val center =
            Offset(
                x = (tile.column + 0.5f) * tileSizePx,
                y = (tile.row + 0.5f) * tileSizePx,
            )
        center.raftDistanceSquaredTo(point) > thresholdSquared
    }
}

internal fun raftComposerImageStrokeHit(stroke: List<Offset>, point: Offset): Boolean {
    if (stroke.isEmpty()) return false
    val thresholdSquared = 22f * 22f
    return stroke.any { it.raftDistanceSquaredTo(point) <= thresholdSquared } ||
        stroke.windowed(2).any { segment ->
            raftDistanceToSegmentSquared(point = point, start = segment[0], end = segment[1]) <= thresholdSquared
        }
}

private fun Offset.raftDistanceSquaredTo(other: Offset): Float {
    val dx = x - other.x
    val dy = y - other.y
    return dx * dx + dy * dy
}

private fun raftDistanceToSegmentSquared(point: Offset, start: Offset, end: Offset): Float {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared == 0f) return point.raftDistanceSquaredTo(start)
    val t = (((point.x - start.x) * dx + (point.y - start.y) * dy) / lengthSquared).coerceIn(0f, 1f)
    val projection = Offset(start.x + t * dx, start.y + t * dy)
    return point.raftDistanceSquaredTo(projection)
}

internal const val RaftCropStageInsetDp = 24f
internal const val RaftCropHandleHitRadiusDp = 44f

internal enum class RaftCropDragHandle {
    TopLeft,
    Top,
    TopRight,
    Right,
    BottomRight,
    Bottom,
    BottomLeft,
    Left,
    Center,
    None,
}

internal fun raftCropDetectHandle(
    point: Offset,
    cropRect: RaftComposerImageCropRect,
    canvasSize: Size,
    hitRadius: Float = 36f,
): RaftCropDragHandle {
    if (canvasSize.width <= 0f || canvasSize.height <= 0f) return RaftCropDragHandle.None
    val rectLeft = cropRect.left * canvasSize.width
    val rectTop = cropRect.top * canvasSize.height
    val rectRight = cropRect.right * canvasSize.width
    val rectBottom = cropRect.bottom * canvasSize.height

    fun distanceSquared(cx: Float, cy: Float): Float {
        val dx = point.x - cx
        val dy = point.y - cy
        return dx * dx + dy * dy
    }
    val rectWidth = rectRight - rectLeft
    val rectHeight = rectBottom - rectTop
    val insideBox = point.x in rectLeft..rectRight && point.y in rectTop..rectBottom
    // Keep an interior band for moving the whole crop box when small, while letting touches
    // outside the box use the full hit radius (Center cannot be hit outside anyway).
    val effectiveHitRadius =
        if (insideBox) {
            minOf(hitRadius, rectWidth / 3f, rectHeight / 3f).coerceAtLeast(8f)
        } else {
            hitRadius.coerceAtLeast(8f)
        }
    val r2 = effectiveHitRadius * effectiveHitRadius

    // Check corners first (highest priority, choosing the closest corner within hit radius).
    val nearestCorner =
        listOf(
            RaftCropDragHandle.TopLeft to distanceSquared(rectLeft, rectTop),
            RaftCropDragHandle.TopRight to distanceSquared(rectRight, rectTop),
            RaftCropDragHandle.BottomLeft to distanceSquared(rectLeft, rectBottom),
            RaftCropDragHandle.BottomRight to distanceSquared(rectRight, rectBottom),
        )
            .filter { (_, d2) -> d2 <= r2 }
            .minByOrNull { (_, d2) -> d2 }
    if (nearestCorner != null) return nearestCorner.first

    // Check edges across the full edge span so there is no dead notch beside corners.
    val edgeCandidates = buildList {
        if (point.x in rectLeft..rectRight && abs(point.y - rectTop) <= effectiveHitRadius) {
            add(RaftCropDragHandle.Top to abs(point.y - rectTop))
        }
        if (point.x in rectLeft..rectRight && abs(point.y - rectBottom) <= effectiveHitRadius) {
            add(RaftCropDragHandle.Bottom to abs(point.y - rectBottom))
        }
        if (point.y in rectTop..rectBottom && abs(point.x - rectLeft) <= effectiveHitRadius) {
            add(RaftCropDragHandle.Left to abs(point.x - rectLeft))
        }
        if (point.y in rectTop..rectBottom && abs(point.x - rectRight) <= effectiveHitRadius) {
            add(RaftCropDragHandle.Right to abs(point.x - rectRight))
        }
    }
    edgeCandidates.minByOrNull { (_, dist) -> dist }?.let { return it.first }

    // Check center (moving whole box)
    if (insideBox) {
        return RaftCropDragHandle.Center
    }

    return RaftCropDragHandle.None
}

internal fun raftCropApplyDrag(
    handle: RaftCropDragHandle,
    cropRect: RaftComposerImageCropRect,
    dragAmount: Offset,
    canvasSize: Size,
    minDimensionFraction: Float = 0.1f,
): RaftComposerImageCropRect {
    if (canvasSize.width <= 0f || canvasSize.height <= 0f || handle == RaftCropDragHandle.None) {
        return cropRect
    }
    val dLeft = dragAmount.x / canvasSize.width
    val dTop = dragAmount.y / canvasSize.height

    var newLeft = cropRect.left
    var newTop = cropRect.top
    var newRight = cropRect.right
    var newBottom = cropRect.bottom

    when (handle) {
        RaftCropDragHandle.TopLeft -> {
            newLeft = (cropRect.left + dLeft).coerceIn(0f, cropRect.right - minDimensionFraction)
            newTop = (cropRect.top + dTop).coerceIn(0f, cropRect.bottom - minDimensionFraction)
        }
        RaftCropDragHandle.Top -> {
            newTop = (cropRect.top + dTop).coerceIn(0f, cropRect.bottom - minDimensionFraction)
        }
        RaftCropDragHandle.TopRight -> {
            newRight = (cropRect.right + dLeft).coerceIn(cropRect.left + minDimensionFraction, 1f)
            newTop = (cropRect.top + dTop).coerceIn(0f, cropRect.bottom - minDimensionFraction)
        }
        RaftCropDragHandle.Right -> {
            newRight = (cropRect.right + dLeft).coerceIn(cropRect.left + minDimensionFraction, 1f)
        }
        RaftCropDragHandle.BottomRight -> {
            newRight = (cropRect.right + dLeft).coerceIn(cropRect.left + minDimensionFraction, 1f)
            newBottom = (cropRect.bottom + dTop).coerceIn(cropRect.top + minDimensionFraction, 1f)
        }
        RaftCropDragHandle.Bottom -> {
            newBottom = (cropRect.bottom + dTop).coerceIn(cropRect.top + minDimensionFraction, 1f)
        }
        RaftCropDragHandle.BottomLeft -> {
            newLeft = (cropRect.left + dLeft).coerceIn(0f, cropRect.right - minDimensionFraction)
            newBottom = (cropRect.bottom + dTop).coerceIn(cropRect.top + minDimensionFraction, 1f)
        }
        RaftCropDragHandle.Left -> {
            newLeft = (cropRect.left + dLeft).coerceIn(0f, cropRect.right - minDimensionFraction)
        }
        RaftCropDragHandle.Center -> {
            val width = cropRect.right - cropRect.left
            val height = cropRect.bottom - cropRect.top
            val clampedDLeft = dLeft.coerceIn(-cropRect.left, 1f - cropRect.right)
            val clampedDTop = dTop.coerceIn(-cropRect.top, 1f - cropRect.bottom)
            newLeft = cropRect.left + clampedDLeft
            newRight = newLeft + width
            newTop = cropRect.top + clampedDTop
            newBottom = newTop + height
        }
        RaftCropDragHandle.None -> {}
    }

    return RaftComposerImageCropRect(
        left = newLeft.coerceIn(0f, 1f),
        top = newTop.coerceIn(0f, 1f),
        right = newRight.coerceIn(0f, 1f),
        bottom = newBottom.coerceIn(0f, 1f),
    )
}

internal fun raftRemapPoint(
    point: Offset,
    oldCrop: RaftComposerImageCropRect,
    newCrop: RaftComposerImageCropRect,
    oldCanvasSize: Size,
    newCanvasSize: Size,
): Offset {
    if (oldCanvasSize.width <= 0f || oldCanvasSize.height <= 0f ||
        newCanvasSize.width <= 0f || newCanvasSize.height <= 0f) {
        return point
    }
    val normX = oldCrop.left + (point.x / oldCanvasSize.width) * oldCrop.widthFraction
    val normY = oldCrop.top + (point.y / oldCanvasSize.height) * oldCrop.heightFraction
    val newRelX = (normX - newCrop.left) / newCrop.widthFraction
    val newRelY = (normY - newCrop.top) / newCrop.heightFraction
    return Offset(newRelX * newCanvasSize.width, newRelY * newCanvasSize.height)
}

internal fun raftRemapStroke(
    stroke: RaftComposerImageStroke,
    oldCrop: RaftComposerImageCropRect,
    newCrop: RaftComposerImageCropRect,
    oldCanvasSize: Size,
    newCanvasSize: Size,
): RaftComposerImageStroke {
    val remappedPoints = stroke.points.map { pt ->
        raftRemapPoint(pt, oldCrop, newCrop, oldCanvasSize, newCanvasSize)
    }
    return stroke.copy(points = remappedPoints)
}

internal fun raftRemapTextAnnotations(
    annotations: List<RaftComposerImageTextAnnotation>,
    oldCrop: RaftComposerImageCropRect,
    newCrop: RaftComposerImageCropRect,
    oldCanvasSize: Size,
    newCanvasSize: Size,
): List<RaftComposerImageTextAnnotation> =
    annotations.map { ann ->
        ann.copy(position = raftRemapPoint(ann.position, oldCrop, newCrop, oldCanvasSize, newCanvasSize))
    }

internal fun raftRemapMosaicTiles(
    tiles: Set<RaftComposerImageMosaicTile>,
    oldCrop: RaftComposerImageCropRect,
    newCrop: RaftComposerImageCropRect,
    oldCanvasSize: Size,
    newCanvasSize: Size,
    tileSizePx: Float = RaftComposerImageMosaicTileSizePx,
): Set<RaftComposerImageMosaicTile> {
    if (tiles.isEmpty() || oldCanvasSize.width <= 0f || oldCanvasSize.height <= 0f ||
        newCanvasSize.width <= 0f || newCanvasSize.height <= 0f) {
        return tiles
    }
    val remapped = mutableSetOf<RaftComposerImageMosaicTile>()
    tiles.forEach { tile ->
        val p1 = Offset(tile.column * tileSizePx, tile.row * tileSizePx)
        val p2 = Offset((tile.column + 1) * tileSizePx, (tile.row + 1) * tileSizePx)
        val r1 = raftRemapPoint(p1, oldCrop, newCrop, oldCanvasSize, newCanvasSize)
        val r2 = raftRemapPoint(p2, oldCrop, newCrop, oldCanvasSize, newCanvasSize)
        val minX = minOf(r1.x, r2.x)
        val maxX = maxOf(r1.x, r2.x)
        val minY = minOf(r1.y, r2.y)
        val maxY = maxOf(r1.y, r2.y)
        val startCol = floor(minX / tileSizePx).toInt().coerceAtLeast(0)
        val endCol = floor(maxX / tileSizePx).toInt().coerceAtLeast(startCol)
        val startRow = floor(minY / tileSizePx).toInt().coerceAtLeast(0)
        val endRow = floor(maxY / tileSizePx).toInt().coerceAtLeast(startRow)
        for (c in startCol..endCol) {
            for (r in startRow..endRow) {
                remapped.add(RaftComposerImageMosaicTile(c, r))
            }
        }
    }
    return remapped
}

internal fun raftRemapContentForCrop(
    content: RaftComposerImageEditorContent,
    newCrop: RaftComposerImageCropRect,
    oldCanvasSize: Size,
    newCanvasSize: Size,
): RaftComposerImageEditorContent {
    val oldCrop = content.cropRect
    if (oldCrop == newCrop) return content
    val newStrokes = content.strokes.map { raftRemapStroke(it, oldCrop, newCrop, oldCanvasSize, newCanvasSize) }
    val newTexts = raftRemapTextAnnotations(content.textAnnotations, oldCrop, newCrop, oldCanvasSize, newCanvasSize)
    val newTiles = raftRemapMosaicTiles(content.mosaicTiles, oldCrop, newCrop, oldCanvasSize, newCanvasSize)
    val newDrawOps = content.raftComposerImageResolvedDrawOperations().map { op ->
        when (op) {
            is RaftComposerImageDrawOperation.Mosaic ->
                op.copy(tiles = raftRemapMosaicTiles(op.tiles, oldCrop, newCrop, oldCanvasSize, newCanvasSize))
            is RaftComposerImageDrawOperation.Pencil ->
                RaftComposerImageDrawOperation.Pencil(raftRemapStroke(op.stroke, oldCrop, newCrop, oldCanvasSize, newCanvasSize))
        }
    }
    return content.copy(
        cropRect = newCrop,
        strokes = newStrokes,
        textAnnotations = newTexts,
        mosaicTiles = newTiles,
        drawOperations = newDrawOps,
    )
}

internal fun raftApplyCropToContent(
    content: RaftComposerImageEditorContent,
    newCrop: RaftComposerImageCropRect,
    imageWidth: Int,
    imageHeight: Int,
    maxWidth: Float,
    maxHeight: Float,
): RaftComposerImageEditorContent {
    val oldCrop = content.cropRect
    if (oldCrop == newCrop) return content
    // A turned canvas fits the stage with its sides swapped (RaftComposerImageEditorTransform.kt).
    val fitBox = raftComposerImageEditorFitBox(maxWidth, maxHeight, content.rotationQuarterTurns)
    val oldCapture = raftComposerImageEditorCaptureSize(
        imageWidth = imageWidth,
        imageHeight = imageHeight,
        maxWidth = fitBox.width,
        maxHeight = fitBox.height,
        cropRect = oldCrop,
    ) ?: return content.copy(cropRect = newCrop)
    val newCapture = raftComposerImageEditorCaptureSize(
        imageWidth = imageWidth,
        imageHeight = imageHeight,
        maxWidth = fitBox.width,
        maxHeight = fitBox.height,
        cropRect = newCrop,
    ) ?: return content.copy(cropRect = newCrop)
    return raftRemapContentForCrop(
        content = content,
        newCrop = newCrop,
        oldCanvasSize = oldCapture,
        newCanvasSize = newCapture,
    )
}

internal fun DrawScope.drawRaftCropOverlay(
    cropRect: RaftComposerImageCropRect,
    canvasSize: Size,
    density: Float,
    gridAlpha: Float = 0f,
    activeHandle: RaftCropDragHandle = RaftCropDragHandle.None,
) {
    if (canvasSize.width <= 0f || canvasSize.height <= 0f) return
    val rectLeft = cropRect.left * canvasSize.width
    val rectTop = cropRect.top * canvasSize.height
    val rectRight = cropRect.right * canvasSize.width
    val rectBottom = cropRect.bottom * canvasSize.height
    val rectWidth = rectRight - rectLeft
    val rectHeight = rectBottom - rectTop
    if (rectWidth <= 0f || rectHeight <= 0f) return

    val scrimColor = Color(0x99000000) // raft-color: crop overlay drawn on the photo
    if (rectTop > 0f) {
        drawRect(
            color = scrimColor,
            topLeft = Offset(0f, 0f),
            size = Size(canvasSize.width, rectTop),
        )
    }
    if (rectBottom < canvasSize.height) {
        drawRect(
            color = scrimColor,
            topLeft = Offset(0f, rectBottom),
            size = Size(canvasSize.width, canvasSize.height - rectBottom),
        )
    }
    if (rectLeft > 0f) {
        drawRect(
            color = scrimColor,
            topLeft = Offset(0f, rectTop),
            size = Size(rectLeft, rectHeight),
        )
    }
    if (rectRight < canvasSize.width) {
        drawRect(
            color = scrimColor,
            topLeft = Offset(rectRight, rectTop),
            size = Size(canvasSize.width - rectRight, rectHeight),
        )
    }

    // Rule-of-thirds guidelines fade in only while actively dragging (TOCropViewController /
    // Telegram-iOS / CanHub Guidelines.ON_TOUCH), keeping the photo uncluttered at rest.
    val clampedGridAlpha = gridAlpha.coerceIn(0f, 1f)
    if (clampedGridAlpha > 0.01f) {
        val gridBackingColor = Color(0xFF000000).copy(alpha = 0.22f * clampedGridAlpha) // raft-color: crop overlay drawn on the photo
        val gridColor = Color(0xFFFFFFFF).copy(alpha = 0.72f * clampedGridAlpha) // raft-color: crop overlay drawn on the photo
        val gridStroke = (0.75f * density).coerceAtLeast(1f)
        val gridBackingStroke = gridStroke + (1.25f * density).coerceAtLeast(1f)
        val oneThirdW = rectWidth / 3f
        val twoThirdW = 2f * rectWidth / 3f
        val oneThirdH = rectHeight / 3f
        val twoThirdH = 2f * rectHeight / 3f

        fun drawGridLine(start: Offset, end: Offset) {
            drawLine(color = gridBackingColor, start = start, end = end, strokeWidth = gridBackingStroke)
            drawLine(color = gridColor, start = start, end = end, strokeWidth = gridStroke)
        }
        drawGridLine(Offset(rectLeft + oneThirdW, rectTop), Offset(rectLeft + oneThirdW, rectBottom))
        drawGridLine(Offset(rectLeft + twoThirdW, rectTop), Offset(rectLeft + twoThirdW, rectBottom))
        drawGridLine(Offset(rectLeft, rectTop + oneThirdH), Offset(rectRight, rectTop + oneThirdH))
        drawGridLine(Offset(rectLeft, rectTop + twoThirdH), Offset(rectRight, rectTop + twoThirdH))
    }

    // Crisp 1dp white border outset onto the black stage margin (or dimmed scrim when cropped),
    // matching TOCropOverlayView ({-1, -1, w+2, h+2}) so white-on-dark contrast holds even on a
    // pure-white photo without dark outlines.
    val handleColor = Color(0xFFFFFFFF) // raft-color: crop overlay drawn on the photo
    val borderWidth = (1f * density).coerceAtLeast(1f)
    val borderOutset = borderWidth / 2f
    drawRect(
        color = handleColor,
        topLeft = Offset(rectLeft - borderOutset, rectTop - borderOutset),
        size = Size(rectWidth + borderWidth, rectHeight + borderWidth),
        style = Stroke(width = borderWidth),
    )

    // Highlight the active edge while dragging it (Telegram-iOS TGPhotoCropAreaView pattern).
    val activeEdgeWidth = (2.5f * density).coerceAtLeast(2f)
    val activeEdgeOutset = activeEdgeWidth / 2f
    when (activeHandle) {
        RaftCropDragHandle.Top ->
            drawLine(
                color = handleColor,
                start = Offset(rectLeft, rectTop - activeEdgeOutset),
                end = Offset(rectRight, rectTop - activeEdgeOutset),
                strokeWidth = activeEdgeWidth,
            )
        RaftCropDragHandle.Bottom ->
            drawLine(
                color = handleColor,
                start = Offset(rectLeft, rectBottom + activeEdgeOutset),
                end = Offset(rectRight, rectBottom + activeEdgeOutset),
                strokeWidth = activeEdgeWidth,
            )
        RaftCropDragHandle.Left ->
            drawLine(
                color = handleColor,
                start = Offset(rectLeft - activeEdgeOutset, rectTop),
                end = Offset(rectLeft - activeEdgeOutset, rectBottom),
                strokeWidth = activeEdgeWidth,
            )
        RaftCropDragHandle.Right ->
            drawLine(
                color = handleColor,
                start = Offset(rectRight + activeEdgeOutset, rectTop),
                end = Offset(rectRight + activeEdgeOutset, rectBottom),
                strokeWidth = activeEdgeWidth,
            )
        else -> Unit
    }

    // Pure-white 3dp x 20dp L-brackets flush outside the four corners (TOCropOverlayView /
    // TGPhotoCropAreaView): their entire thickness sits on the black stage margin when uncropped
    // and on the dark scrim once cropped inward.
    val maxCornerLen = (minOf(rectWidth, rectHeight) / 2f).coerceAtLeast(1f)
    val cornerLen = (20f * density).coerceIn(minOf(12f, maxCornerLen), maxCornerLen)
    val cornerThickness = (3f * density).coerceAtLeast(2.5f)
    val cornerOutset = cornerThickness / 2f
    val cornerStroke =
        Stroke(
            width = cornerThickness,
            cap = StrokeCap.Butt,
            join = StrokeJoin.Miter,
        )

    fun drawOutsetCorner(
        outerX: Float,
        outerY: Float,
        endX: Float,
        endY: Float,
    ) {
        val path =
            Path().apply {
                moveTo(endX, outerY)
                lineTo(outerX, outerY)
                lineTo(outerX, endY)
            }
        drawPath(path = path, color = handleColor, style = cornerStroke)
    }
    drawOutsetCorner(rectLeft - cornerOutset, rectTop - cornerOutset, rectLeft + cornerLen, rectTop + cornerLen)
    drawOutsetCorner(rectRight + cornerOutset, rectTop - cornerOutset, rectRight - cornerLen, rectTop + cornerLen)
    drawOutsetCorner(rectLeft - cornerOutset, rectBottom + cornerOutset, rectLeft + cornerLen, rectBottom - cornerLen)
    drawOutsetCorner(rectRight + cornerOutset, rectBottom + cornerOutset, rectRight - cornerLen, rectBottom - cornerLen)
}

internal data class FilePreviewLaunchPayloadTrace(
    val payload: RaftFilePreviewPayload,
    val responseBytes: Int,
    val durationMs: Long,
    val result: String,
    val routeKind: String = "",
    val sessionId: String = "",
    val temporaryFileRefsToCleanup: Set<String> = emptySet()
)

internal fun raftFilePreviewResolveLaunchPayload(
    source: String,
    loadPreviewPayload: (String) -> RaftFilePreviewPayload?,
    retireEphemeralSession: (String) -> Set<String> = { emptySet() }
): FilePreviewLaunchPayloadTrace {
    val startedAt = TimeSource.Monotonic.markNow()
    val parsedLaunch =
        source
            .takeIf { it.isNotBlank() }
            ?.let {
                runCatching { RaftFilePreviewJson.decodeFromString(WireRaftFilePreviewLaunchPayload.serializer(), it) }
            }
    val launch = parsedLaunch?.getOrNull()?.normalizedOrNull()
    // Remote routes never consume the process-local payload candidate. Even in the
    // opening process it may contain an old signed URL or display snapshot, so the
    // durable identity must reconstruct a loading payload and hydrate canonically.
    // Only an ephemeral route may use its unguessable process-local capability.
    val candidate =
        launch
            ?.takeIf { it.routeKind == RaftFilePreviewRouteEphemeral }
            ?.sessionId
            ?.let(loadPreviewPayload)
    val candidateMatches =
        launch != null && candidate != null && candidate.matchesFilePreviewLaunch(launch)
    var temporaryFileRefsToCleanup = emptySet<String>()
    val restoredPayload =
        when {
            candidateMatches -> candidate
            launch?.routeKind == RaftFilePreviewRouteThreadAttachment ->
                launch.toRestoredThreadAttachmentPayload()
            launch?.routeKind == RaftFilePreviewRouteAgentWorkspace ->
                agentWorkspaceLazyPreviewPayload(
                    agentId = launch.agentId,
                    path = launch.workspacePath
                )
            launch?.routeKind == RaftFilePreviewRouteEphemeral -> {
                temporaryFileRefsToCleanup = retireEphemeralSession(launch.sessionId)
                null
            }
            else -> null
        }
    val result =
        when {
            candidateMatches -> "success"
            restoredPayload != null && launch?.routeKind == RaftFilePreviewRouteThreadAttachment ->
                "restored_thread_attachment"
            restoredPayload != null && launch?.routeKind == RaftFilePreviewRouteAgentWorkspace ->
                "restored_agent_workspace"
            launch?.routeKind == RaftFilePreviewRouteEphemeral -> "ephemeral_expired"
            parsedLaunch?.isSuccess == true -> "invalid_launch"
            else -> "failure"
        }
    return FilePreviewLaunchPayloadTrace(
        payload =
            restoredPayload ?: RaftFilePreviewPayload(
                titleDesc = Res.string.file_preview_unavailable.desc(),
                messageDesc = Res.string.file_preview_error_load_payload.desc(),
                error =
                    when {
                        launch?.routeKind == RaftFilePreviewRouteEphemeral ->
                            "ephemeral_preview_expired"
                        parsedLaunch?.isSuccess == true -> "invalid_file_preview_launch"
                        else -> "payload_parse_failed"
                    }
            ),
        responseBytes = source.encodeToByteArray().size,
        durationMs = startedAt.elapsedNow().inWholeMilliseconds,
        result = result,
        routeKind = launch?.routeKind.orEmpty(),
        sessionId = launch?.sessionId.orEmpty(),
        temporaryFileRefsToCleanup = temporaryFileRefsToCleanup
    )
}

internal fun FilePreviewLaunchPayloadTrace.requiresAuthenticatedRouteAuthority(): Boolean =
    routeKind == RaftFilePreviewRouteThreadAttachment ||
        routeKind == RaftFilePreviewRouteAgentWorkspace

private fun RaftFilePreviewPayload.withFilePreviewAuthorityRejected(): RaftFilePreviewPayload =
    copy(
        kind = "error",
        titleDesc = Res.string.file_preview_unavailable.desc(),
        subtitle = "",
        name = "",
        path = "",
        meta = "",
        content = "",
        imageUrl = null,
        externalUrl = null,
        videoUrl = null,
        videoEncoding = null,
        externalFileName = "",
        externalMimeType = "",
        source = "",
        attachmentId = "",
        attachmentCommentsEnabled = false,
        commentsInitiallyOpen = false,
        agentId = "",
        imageGallery = emptyList(),
        imageGalleryIndex = 0,
        message = "",
        messageDesc = Res.string.file_preview_error_load_payload.desc(),
        error = "authenticated_route_authority_changed",
        composerImageThreadKey = "",
        composerImageActionId = "",
        composerImageGroupId = "",
        composerImageFileRef = "",
        composerImageFileName = "",
        composerImageMimeType = "",
        composerImageSizeBytes = null,
        composerImagePreviewUri = "",
        composerImageOwnedTemporaryFileRefs = emptyList(),
        composerImageReplaceAttachmentId = "",
        composerImageCompressAfterEdit = false,
        composerImageOriginalOptionEnabled = false,
        composerImageEditCompleted = false,
        composerImageCompressed = false,
        composerImageCanComplete = false,
        composerImageCanEdit = false
    )

private fun WireRaftFilePreviewLaunchPayload.normalizedOrNull(): WireRaftFilePreviewLaunchPayload? {
    if (version != RaftFilePreviewLaunchContractVersion) return null
    val cleanSessionId = sessionId.trim().takeIf { it.isNotBlank() } ?: return null
    return when (routeKind) {
        RaftFilePreviewRouteThreadAttachment -> {
            val cleanAttachmentId = attachmentId.trim().takeIf { it.isNotBlank() } ?: return null
            val cleanPreviewKind = previewKind.normalizedRemotePreviewKindOrNull() ?: return null
            val cleanGalleryIds = galleryAttachmentIds.map(String::trim)
            if (cleanGalleryIds.any(String::isBlank) || cleanGalleryIds.distinct().size != cleanGalleryIds.size) {
                return null
            }
            val cleanGalleryIndex =
                if (cleanGalleryIds.isEmpty()) {
                    if (galleryIndex != 0) return null
                    0
                } else {
                    if (galleryIndex !in cleanGalleryIds.indices) return null
                    if (cleanGalleryIds[galleryIndex] != cleanAttachmentId) return null
                    galleryIndex
                }
            if (agentId.isNotBlank() || workspacePath.isNotBlank()) return null
            if (commentsInitiallyOpen && !attachmentCommentsEnabled) return null
            copy(
                sessionId = cleanSessionId,
                routeKind = RaftFilePreviewRouteThreadAttachment,
                attachmentId = cleanAttachmentId,
                previewKind = cleanPreviewKind,
                galleryAttachmentIds = cleanGalleryIds,
                galleryIndex = cleanGalleryIndex,
                agentId = "",
                workspacePath = ""
            )
        }
        RaftFilePreviewRouteAgentWorkspace -> {
            val cleanAgentId = agentId.trim().takeIf { it.isNotBlank() } ?: return null
            val cleanPath = workspacePath.trim().takeIf { it.isNotBlank() } ?: return null
            if (
                attachmentId.isNotBlank() ||
                previewKind.isNotBlank() ||
                attachmentCommentsEnabled ||
                commentsInitiallyOpen ||
                galleryAttachmentIds.isNotEmpty() ||
                galleryIndex != 0
            ) {
                return null
            }
            copy(
                sessionId = cleanSessionId,
                routeKind = RaftFilePreviewRouteAgentWorkspace,
                attachmentId = "",
                previewKind = "",
                galleryAttachmentIds = emptyList(),
                galleryIndex = 0,
                agentId = cleanAgentId,
                workspacePath = cleanPath
            )
        }
        RaftFilePreviewRouteEphemeral -> {
            if (
                attachmentId.isNotBlank() ||
                previewKind.isNotBlank() ||
                attachmentCommentsEnabled ||
                commentsInitiallyOpen ||
                galleryAttachmentIds.isNotEmpty() ||
                galleryIndex != 0 ||
                agentId.isNotBlank() ||
                workspacePath.isNotBlank()
            ) {
                return null
            }
            copy(
                sessionId = cleanSessionId,
                routeKind = RaftFilePreviewRouteEphemeral,
                attachmentId = "",
                previewKind = "",
                galleryAttachmentIds = emptyList(),
                galleryIndex = 0,
                agentId = "",
                workspacePath = ""
            )
        }
        else -> null
    }
}

private fun String.normalizedRemotePreviewKindOrNull(): String? =
    trim().lowercase().takeIf {
        it in setOf("image", "markdown", "text", "html", "video", "audio", RaftFilePreviewPdfKind, "file")
    }

private fun RaftFilePreviewPayload.matchesFilePreviewLaunch(
    launch: WireRaftFilePreviewLaunchPayload
): Boolean =
    when (launch.routeKind) {
        RaftFilePreviewRouteThreadAttachment ->
            composerImageActionId.isBlank() &&
                source == RaftFilePreviewSourceThreadAttachment &&
                attachmentId.trim() == launch.attachmentId &&
                durableRemotePreviewKind() == launch.previewKind &&
                attachmentCommentsEnabled == launch.attachmentCommentsEnabled &&
                commentsInitiallyOpen == launch.commentsInitiallyOpen &&
                imageGallery.map { it.attachmentId.trim() } == launch.galleryAttachmentIds &&
                (imageGallery.isEmpty() || imageGalleryIndex == launch.galleryIndex)
        RaftFilePreviewRouteAgentWorkspace ->
            composerImageActionId.isBlank() &&
                source == RaftFilePreviewSourceAgentWorkspace &&
                agentId.trim() == launch.agentId &&
                path.trim() == launch.workspacePath
        RaftFilePreviewRouteEphemeral ->
            toFilePreviewLaunchRouteKind() == RaftFilePreviewRouteEphemeral
        else -> false
    }

private fun WireRaftFilePreviewLaunchPayload.toRestoredThreadAttachmentPayload(): RaftFilePreviewPayload {
    val gallery = galleryAttachmentIds.map { RaftFilePreviewGalleryImage(attachmentId = it) }
    return RaftFilePreviewPayload(
        kind = "loading",
        requestedKind = previewKind,
        titleDesc = previewKind.filePreviewTitleDesc(),
        messageDesc = Res.string.common_loading.desc(),
        source = RaftFilePreviewSourceThreadAttachment,
        attachmentId = attachmentId,
        attachmentCommentsEnabled = attachmentCommentsEnabled,
        commentsInitiallyOpen = commentsInitiallyOpen,
        imageGallery = gallery,
        imageGalleryIndex = galleryIndex,
        commentImageChannelId = commentImageChannelId.trim()
    )
}

private fun String.filePreviewTitleDesc(): StringDesc =
    when (this) {
        "image" -> Res.string.file_preview_image.desc()
        "markdown" -> Res.string.file_preview_markdown.desc()
        "text" -> Res.string.file_preview_text.desc()
        "html" -> Res.string.file_preview_html.desc()
        "video" -> Res.string.file_preview_video.desc()
        "audio" -> Res.string.file_preview_audio.desc()
        RaftFilePreviewPdfKind -> Res.string.file_preview_pdf.desc()
        else -> Res.string.file_preview_title.desc()
    }

internal fun raftFilePreviewLaunchDescriptor(
    sessionId: String,
    payload: RaftFilePreviewPayload
): WireRaftFilePreviewLaunchPayload {
    val cleanSessionId = sessionId.trim()
    return when (payload.toFilePreviewLaunchRouteKind()) {
        RaftFilePreviewRouteThreadAttachment -> {
            val galleryIds = payload.imageGallery.map { it.attachmentId.trim() }
            val matchingGalleryIndex = galleryIds.indexOf(payload.attachmentId.trim())
            val durableGalleryIds =
                galleryIds.takeIf {
                    it.isNotEmpty() &&
                        it.none(String::isBlank) &&
                        it.distinct().size == it.size &&
                        matchingGalleryIndex >= 0
                }.orEmpty()
            WireRaftFilePreviewLaunchPayload(
                sessionId = cleanSessionId,
                routeKind = RaftFilePreviewRouteThreadAttachment,
                attachmentId = payload.attachmentId.trim(),
                previewKind = payload.durableRemotePreviewKind(),
                attachmentCommentsEnabled = payload.attachmentCommentsEnabled,
                commentsInitiallyOpen = payload.commentsInitiallyOpen,
                galleryAttachmentIds = durableGalleryIds,
                galleryIndex = if (durableGalleryIds.isEmpty()) 0 else matchingGalleryIndex,
                commentImageChannelId = payload.commentImageChannelId.trim()
            )
        }
        RaftFilePreviewRouteAgentWorkspace ->
            WireRaftFilePreviewLaunchPayload(
                sessionId = cleanSessionId,
                routeKind = RaftFilePreviewRouteAgentWorkspace,
                agentId = payload.agentId.trim(),
                workspacePath = payload.path.trim()
            )
        else ->
            WireRaftFilePreviewLaunchPayload(
                sessionId = cleanSessionId,
                routeKind = RaftFilePreviewRouteEphemeral
            )
    }
}

private fun RaftFilePreviewPayload.toFilePreviewLaunchRouteKind(): String =
    when {
        composerImageActionId.isNotBlank() -> RaftFilePreviewRouteEphemeral
        source == RaftFilePreviewSourceThreadAttachment && attachmentId.isNotBlank() ->
            RaftFilePreviewRouteThreadAttachment
        source == RaftFilePreviewSourceAgentWorkspace && agentId.isNotBlank() && path.isNotBlank() ->
            RaftFilePreviewRouteAgentWorkspace
        else -> RaftFilePreviewRouteEphemeral
    }

private fun RaftFilePreviewPayload.durableRemotePreviewKind(): String =
    when {
        requestedKind == "image" -> "image"
        requestedKind == "html" -> "html"
        requestedKind == "audio" -> "audio"
        requestedKind == RaftFilePreviewPdfKind -> RaftFilePreviewPdfKind
        raftFilePreviewIsPdfAttachment(
            fileName = name.ifBlank { path.ifBlank { externalFileName } },
            mimeType = externalMimeType
        ) -> RaftFilePreviewPdfKind
        raftFilePreviewIsMarkdownAttachment(
            fileName = name.ifBlank { path.ifBlank { externalFileName } },
            mimeType = externalMimeType
        ) -> "markdown"
        raftFilePreviewIsHtmlAttachment(
            fileName = name.ifBlank { path.ifBlank { externalFileName } },
            mimeType = externalMimeType
        ) -> "html"
        raftFilePreviewIsMp3AudioAttachment(
            fileName = name.ifBlank { path.ifBlank { externalFileName } },
            mimeType = externalMimeType
        ) -> "audio"
        requestedKind == "video" -> "video"
        requestedKind == "markdown" -> "markdown"
        requestedKind == "text" -> "text"
        else -> "file"
    }

internal fun Pager.openRaftFilePreviewPage(
    payload: RaftFilePreviewPayload,
    sourceStoreScope: RaftShellStoreScope? = null,
    onEphemeralSessionRegistered: ((String) -> Boolean)? = null
): Boolean {
    val sourceScope = resolveRaftFilePreviewSourceStoreScope(pageData.params, sourceStoreScope)
    if (sourceScope == null) {
        raftLogWarn(
            tag = RaftScopedNavigationLogTag,
            message = "slock_scoped_navigation_rejected reason=missing_source_scope target=$RAFT_FILE_PREVIEW_PAGE"
        )
        return false
    }
    val sharedStores = RaftSharedStoreRegistry.currentOrNull()
    val storeScope = sharedStores?.currentNavigationStoreScope(sourceScope) ?: sourceScope
    val sessionId = RaftFilePreviewLaunchPayloadStore.put(payload)
    val launch = raftFilePreviewLaunchDescriptor(sessionId, payload)
    val liveOwner = sharedStores?.currentAuthenticatedRouteOwner(storeScope)
    val sourceRouteOwner = pageData.params.authenticatedRouteOwnerOrNull()
    val targetServerId =
        resolveRaftFilePreviewTargetServerId(
            sourcePageData = pageData.params,
            storeScope = storeScope,
            liveAuthorityAvailable = sharedStores != null,
            liveOwner = liveOwner
        )
    if (
        launch.routeKind == RaftFilePreviewRouteThreadAttachment &&
        liveOwner != null &&
        (sourceRouteOwner == null || sourceRouteOwner == liveOwner)
    ) {
        raftFilePreviewAttachmentMetadataStore().capture(liveOwner, payload)
    }
    val ephemeralActionRegistry = raftFilePreviewEphemeralActionRegistry()
    val ephemeralCleanupLedger = raftFilePreviewEphemeralCleanupLedger()
    val ephemeralRegistration = payload.toEphemeralSessionRegistrationOrNull(sessionId)
    val registrationCleanupRefs =
        if (ephemeralRegistration != null) {
            val retired =
                ephemeralActionRegistry.register(
                    sessionId = ephemeralRegistration.sessionId,
                    threadKey = ephemeralRegistration.threadKey,
                    actionIds = ephemeralRegistration.actionIds,
                    ownedTemporaryFileRefs = ephemeralRegistration.ownedTemporaryFileRefs
                )
            retired.cleanupFileRefs +
                ephemeralCleanupLedger.register(
                    sessionId = sessionId,
                    fileRefs = ephemeralRegistration.ownedTemporaryFileRefs
                )
        } else {
            emptySet()
        }
    if (registrationCleanupRefs.isNotEmpty()) {
        Utils.bridgeModule(pagerId).retireFilePreviewTemporaryFiles(
            sessionId = sessionId,
            fileRefs = registrationCleanupRefs.toList()
        )
    }

    fun retireEphemeralRegistration(): Set<String> {
        RaftFilePreviewLaunchPayloadStore.retire(sessionId)
        val cleanupRefs =
            ephemeralActionRegistry.retireActive(sessionId).cleanupFileRefs +
                ephemeralActionRegistry.retirePending(sessionId).cleanupFileRefs +
                ephemeralCleanupLedger.take(sessionId)
        if (cleanupRefs.isNotEmpty()) {
            Utils.bridgeModule(pagerId).retireFilePreviewTemporaryFiles(
                sessionId = sessionId,
                fileRefs = cleanupRefs.toList()
            )
        }
        return cleanupRefs
    }

    // Notify the caller only after the registry has accepted this exact session.  A callback
    // before registration could hand a consumer an owner token for a session that was immediately
    // evicted/replaced by the registry's bounded-session policy.
    if (ephemeralRegistration != null) {
        // An ephemeral launch without a live registry row has no authority for a Done callback.
        // This can happen when the bounded registry evicts the row between registration and this
        // check (or when a test/configuration uses a zero-capacity registry).  Never open an
        // ownerless preview: retire the payload, ledger and any remaining refs first.
        if (!ephemeralActionRegistry.hasSession(sessionId)) {
            retireEphemeralRegistration()
            return false
        }
        val ownerAccepted =
            runCatching { onEphemeralSessionRegistered?.invoke(sessionId) ?: true }
                .getOrDefault(false)
        if (!ownerAccepted) {
            // The page-local owner was already disposed (or otherwise rejected this session).
            // Do not open a preview whose callback can never be consumed; retire every registry,
            // ledger, and launch-payload entry synchronously before returning to the caller.
            retireEphemeralRegistration()
            return false
        }
        // A concurrent preview registration may evict this bounded process-local row after the
        // owner callback returns. Recheck immediately before opening the route so no page is
        // launched with a session that cannot produce an admissible Done event.
        if (!ephemeralActionRegistry.hasSession(sessionId)) {
            retireEphemeralRegistration()
            return false
        }
    }
    val launchPageData = raftFilePreviewLaunchPageData(launch, storeScope, targetServerId)
    val opened =
        openRaftPage(
            RAFT_FILE_PREVIEW_PAGE,
            launchPageData,
            storeScopeOverride = storeScope,
            authenticatedRouteAuthorityRequired = launch.requiresAuthenticatedRouteAuthority()
        )
    if (!opened) {
        if (ephemeralRegistration != null) {
            retireEphemeralRegistration()
        } else {
            RaftFilePreviewLaunchPayloadStore.retire(sessionId)
        }
    }
    return opened
}

internal fun resolveRaftFilePreviewSourceStoreScope(
    sourcePageData: JSONObject,
    sourceStoreScope: RaftShellStoreScope?
): RaftShellStoreScope? =
    sourceStoreScope ?: sourcePageData.raftShellStoreScopeOrNull()

internal fun resolveRaftFilePreviewTargetServerId(
    sourcePageData: JSONObject,
    storeScope: RaftShellStoreScope,
    liveAuthorityAvailable: Boolean,
    liveOwner: AuthenticatedRouteOwner?
): String? =
    if (liveAuthorityAvailable) {
        liveOwner?.serverId
    } else {
        sourcePageData.optString("serverId").trim().takeIf(String::isNotBlank)
            ?: storeScope.initialServerId
    }

internal fun raftFilePreviewLaunchPageData(
    launch: WireRaftFilePreviewLaunchPayload,
    storeScope: RaftShellStoreScope,
    targetServerId: String? = storeScope.initialServerId
): JSONObject =
    JSONObject().apply {
        put("pageName", RAFT_FILE_PREVIEW_PAGE)
        if (launch.requiresAuthenticatedRouteAuthority()) {
            put("serverId", targetServerId.orEmpty())
        }
        put(
            "payload",
            RaftFilePreviewJson.encodeToString(
                WireRaftFilePreviewLaunchPayload.serializer(),
                launch
            )
        )
    }.withRaftShellStoreScope(storeScope)

internal fun WireRaftFilePreviewLaunchPayload.requiresAuthenticatedRouteAuthority(): Boolean =
    routeKind == RaftFilePreviewRouteThreadAttachment ||
        routeKind == RaftFilePreviewRouteAgentWorkspace

internal fun RaftThreadAttachmentItem.toThreadAttachmentLazyPreviewPayload(
    kind: String,
    imageGallery: List<RaftThreadAttachmentItem> = emptyList(),
    imageGalleryIndex: Int = 0,
    attachmentCommentsEnabled: Boolean = false,
    inlineImageUrlsByAttachmentId: Map<String, String> = emptyMap(),
): RaftFilePreviewPayload {
    val inlinePlaceholder =
        if (kind == "image") {
            inlineImageUrlsByAttachmentId[id]?.trim()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
    val cleanRasterPreview = rasterPreviewUrl?.trim()?.takeIf { it.isNotBlank() }
    val rasterOnly = kind == "image" && isRasterOnlyImagePreview(mimeType, name)
    val initialImageUrl =
        if (kind == "image") {
            if (rasterOnly) {
                cleanRasterPreview ?: thumbnailUrl?.trim()?.takeIf { it.isNotBlank() } ?: inlinePlaceholder
            } else {
                thumbnailUrl?.trim()?.takeIf { it.isNotBlank() } ?: inlinePlaceholder
            }
        } else {
            null
        }
    return RaftFilePreviewPayload(
        kind = "loading",
        requestedKind = kind,
        titleDesc = when (kind) {
            "image" -> Res.string.file_preview_image.desc()
            "markdown" -> Res.string.file_preview_markdown.desc()
            "text" -> Res.string.file_preview_text.desc()
            "video" -> Res.string.file_preview_video.desc()
            RaftFilePreviewPdfKind -> Res.string.file_preview_pdf.desc()
            else -> Res.string.file_preview_title.desc()
        },
        subtitle = name,
        name = name,
        path = name,
        meta = genericAttachmentMetaLine(),
        imageUrl = initialImageUrl,
        inlinePlaceholderUrl = inlinePlaceholder,
        rasterPreviewUrl = cleanRasterPreview,
        imageUrlIsRasterPreview = rasterOnly && cleanRasterPreview != null && initialImageUrl == cleanRasterPreview,
        messageDesc = Res.string.common_loading.desc(),
        externalFileName = name.ifBlank { "attachment-${id.take(8)}" },
        externalMimeType = mimeType,
        videoEncoding = videoEncoding.takeIf { kind == "video" },
        source = RaftFilePreviewSourceThreadAttachment,
        attachmentId = id,
        attachmentCommentsEnabled = attachmentCommentsEnabled,
        imageGallery = imageGallery.map { it.toRaftFilePreviewGalleryImage(inlineImageUrlsByAttachmentId[it.id]) },
        imageGalleryIndex = imageGalleryIndex.coerceAtLeast(0)
    )
}

internal fun RaftThreadAttachmentItem.toThreadAttachmentCommentsPreviewPayload(
    commentsEnabled: Boolean
): RaftFilePreviewPayload? {
    if (!commentsEnabled) return null
    val video = raftFilePreviewIsPreviewableVideoAttachment(fileName = name, mimeType = mimeType)
    if (!video && !raftFilePreviewAttachmentSupportsViewerComments(fileName = name, mimeType = mimeType)) return null
    val kind =
        when {
            video -> "video"
            isMarkdownAttachment() -> "markdown"
            isTextLikeAttachment() || isHtmlAttachment() -> "text"
            else -> "file"
        }
    return toThreadAttachmentLazyPreviewPayload(
        kind = kind,
        attachmentCommentsEnabled = true
    ).copy(commentsInitiallyOpen = true)
}

internal fun RaftFilePreviewPayload.supportsAttachmentComments(): Boolean =
    source == RaftFilePreviewSourceThreadAttachment &&
        attachmentId.isNotBlank() &&
        attachmentCommentsEnabled &&
        (
            raftFilePreviewAttachmentSupportsViewerComments(externalFileName, externalMimeType) ||
                supportsVideoTimestampComments()
        )

/** Video previews comment beside the player with timestamp anchors (web VideoPreviewBody); audio has none. */
internal fun RaftFilePreviewPayload.supportsVideoTimestampComments(): Boolean =
    !audioOnly &&
        requestedKind != "audio" &&
        (
            kind == "video" ||
                requestedKind == "video" ||
                raftFilePreviewIsPreviewableVideoAttachment(externalFileName, externalMimeType)
        )

/**
 * Attachment types whose comments open inside the file viewer, as on web: Markdown, text/code and CSV
 * (margin comments there), XLSX and HTML (side panel there). Web gives no comments to images
 * (descoped), PDFs, audio, or files it cannot preview. Video comments open beside the player
 * ([supportsVideoTimestampComments]), so they are not listed here.
 */
internal fun raftFilePreviewAttachmentSupportsViewerComments(fileName: String, mimeType: String): Boolean =
    !raftFilePreviewIsPdfAttachment(fileName, mimeType) &&
        (
            raftFilePreviewIsMarkdownAttachment(fileName, mimeType) ||
                raftFilePreviewIsHtmlAttachment(fileName, mimeType) ||
                raftFilePreviewIsCsvAttachment(fileName, mimeType) ||
                raftFilePreviewIsXlsxAttachment(fileName, mimeType) ||
                raftFilePreviewIsTextLikeAttachment(fileName, mimeType)
            )

private fun RaftFilePreviewPayload.supportsSaveToPhotos(): Boolean =
    source == RaftFilePreviewSourceThreadAttachment &&
        attachmentId.isNotBlank() &&
        (requestedKind == "image" || kind == "image")

internal fun agentWorkspaceLazyPreviewPayload(agentId: String, path: String): RaftFilePreviewPayload =
    RaftFilePreviewPayload(
        kind = "loading",
        requestedKind = "workspace",
        titleDesc = Res.string.file_preview_title.desc(),
        subtitle = path,
        name = path,
        path = path,
        messageDesc = Res.string.common_loading.desc(),
        source = RaftFilePreviewSourceAgentWorkspace,
        agentId = agentId
    )

internal suspend fun RaftFilePreviewPayload.loadThreadAttachmentPreview(
    threadApi: RaftThreadApiClient,
    networkClient: RaftNetworkClient,
    priority: DataRequestPriority,
    truncatedPreviewHint: String,
    expiresAtSink: ((String?) -> Unit)? = null,
    targetSink: ((ThreadAttachmentOpenTarget) -> Unit)? = null,
    diagnosticsLogger: (String) -> Unit = {}
): RaftFilePreviewPayload? {
    if (source != RaftFilePreviewSourceThreadAttachment || attachmentId.isBlank() || kind != "loading") return null
    val wantsMarkdown =
        requestedKind == "markdown" ||
            raftFilePreviewIsMarkdownAttachment(
                fileName = name.ifBlank { path.ifBlank { externalFileName } },
                mimeType = externalMimeType
            )
    val previewFileName = name.ifBlank { path.ifBlank { externalFileName } }
    val wantsImage =
        requestedKind == "image" ||
            raftFilePreviewIsImageAttachment(fileName = previewFileName, mimeType = externalMimeType)
    val wantsVideo =
        requestedKind == "video" ||
            raftFilePreviewIsPreviewableVideoAttachment(
                fileName = previewFileName,
                mimeType = externalMimeType
            )
    val wantsAudio =
        requestedKind == "audio" ||
            raftFilePreviewIsAudioAttachment(
                fileName = previewFileName,
                mimeType = externalMimeType
            )
    val wantsHtml =
        requestedKind == "html" ||
            raftFilePreviewIsHtmlAttachment(
                fileName = previewFileName,
                mimeType = externalMimeType
            )
    val wantsXlsx =
        requestedKind == "xlsx" ||
            raftFilePreviewIsXlsxAttachment(
                fileName = previewFileName,
                mimeType = externalMimeType
            )
    val wantsCsv =
        !wantsXlsx && raftFilePreviewIsCsvAttachment(fileName = previewFileName, mimeType = externalMimeType)
    // Web parity (attachmentPreview.ts): a `.pdf` name or `application/pdf`. The file itself is
    // fetched into the attachment cache by the page, so no preview request is needed here.
    val wantsPdf =
        requestedKind == RaftFilePreviewPdfKind ||
            raftFilePreviewIsPdfAttachment(fileName = previewFileName, mimeType = externalMimeType)
    val wantsText =
        requestedKind == "text" ||
            (!wantsMarkdown &&
            !wantsHtml &&
            !wantsXlsx &&
            raftFilePreviewIsTextLikeAttachment(
                fileName = name.ifBlank { path.ifBlank { externalFileName } },
                mimeType = externalMimeType
            ))
    return when {
        wantsPdf ->
            copy(
                kind = RaftFilePreviewPdfKind,
                titleDesc = Res.string.file_preview_pdf.desc(),
                message = "",
                messageDesc = null
            )
        wantsMarkdown -> loadThreadMarkdownAttachmentPreview(threadApi, networkClient, priority, truncatedPreviewHint)
        wantsXlsx -> loadThreadXlsxAttachmentPreview(networkClient)
        wantsImage -> loadThreadImageAttachmentPreview(threadApi, priority, expiresAtSink, targetSink, diagnosticsLogger)
        wantsVideo -> loadThreadVideoAttachmentPreview(threadApi, priority)
        wantsAudio ->
            loadThreadVideoAttachmentPreview(threadApi, priority, title = Res.string.file_preview_audio.desc(), audioOnly = true)
        wantsHtml -> loadThreadHtmlAttachmentPreview(threadApi)
        // The text path draws a server CSV payload as the table too; a CSV-labelled file that
        // is not text-like (an Excel-MIME export) has no raw-text fallback.
        wantsText || wantsCsv ->
            loadThreadTextAttachmentPreview(
                threadApi,
                networkClient,
                priority,
                truncatedPreviewHint,
                rawTextFallback = wantsText
            )
        else ->
            copy(
                kind = "unsupported",
                titleDesc = Res.string.file_preview_title.desc(),
                message = "",
                messageDesc = Res.string.file_preview_no_preview.desc()
            )
    }
}

private suspend fun RaftFilePreviewPayload.loadThreadImageAttachmentPreview(
    threadApi: RaftThreadApiClient,
    priority: DataRequestPriority,
    expiresAtSink: ((String?) -> Unit)? = null,
    targetSink: ((ThreadAttachmentOpenTarget) -> Unit)? = null,
    diagnosticsLogger: (String) -> Unit = {}
): RaftFilePreviewPayload {
    // Kuikly Compose image rendering already caches by source URL through
    // KuiklyImageCacheManager -> MemoryCacheModule and the native image adapter.
    val result =
        fetchAttachmentUrlWithRetry(
            onRetry = { attempt, failure ->
                diagnosticsLogger(
                    "attachment_url retry=$attempt attachment=${attachmentId.take(8)} code=${failure.code}"
                )
            }
        ) {
            threadApi.attachmentUrl(priority, attachmentId, disposition = "inline")
        }
    return withImageUrlResult(result, targetSink = targetSink, expiresAtSink = expiresAtSink)
}

private suspend fun RaftFilePreviewPayload.loadThreadHtmlAttachmentPreview(
    threadApi: RaftThreadApiClient
): RaftFilePreviewPayload {
    val target =
        when (val response = threadApi.attachmentHtmlPreviewUrl(attachmentId)) {
            is ThreadApiResult.Success -> response.data.url.takeIf { it.isNotBlank() }
            is ThreadApiResult.Failure -> null
        } ?: return copy(
            kind = "error",
            titleDesc = Res.string.file_preview_unavailable.desc(),
            message = "",
            messageDesc = Res.string.file_preview_error_load_html.desc(),
            error = "html_preview_url_failed"
        )
    return copy(
        kind = "html",
        titleDesc = Res.string.file_preview_html.desc(),
        content = "",
        imageUrl = null,
        videoUrl = null,
        externalUrl = target,
        message = "",
        messageDesc = null,
        error = null
    )
}

private suspend fun RaftFilePreviewPayload.loadThreadVideoAttachmentPreview(
    threadApi: RaftThreadApiClient,
    priority: DataRequestPriority,
    title: StringDesc = Res.string.file_preview_video.desc(),
    audioOnly: Boolean = false
): RaftFilePreviewPayload {
    // Contract §4.5 (#raft-architecture:#85): video players request variant=playback and play
    // whatever comes back (720p copy when ready, original while pending / flag OFF / older server).
    // Audio-only previews stay on the default original URL.
    val response =
        if (audioOnly) {
            threadApi.attachmentUrl(priority, attachmentId, disposition = "inline")
        } else {
            threadApi.attachmentUrl(
                priority = priority,
                attachmentId = attachmentId,
                disposition = "inline",
                variant = build.raft.app.data.ATTACHMENT_URL_VARIANT_PLAYBACK,
            )
        }
    val target =
        when (response) {
            is ThreadApiResult.Success -> response.data.url.takeIf { it.isNotBlank() }
            is ThreadApiResult.Failure -> null
        } ?: return copy(
            kind = "error",
            titleDesc = Res.string.file_preview_unavailable.desc(),
            message = "",
            messageDesc = Res.string.file_preview_error_load_media.desc(),
            error = "video_preview_url_failed"
        )
    if (!audioOnly && response is ThreadApiResult.Success) {
        build.raft.app.data.raftLogAttachmentUrlVariant(
            attachmentId = attachmentId,
            requested = build.raft.app.data.ATTACHMENT_URL_VARIANT_PLAYBACK,
            served = response.data.servedVariantToken,
            retriedWithoutVariant = response.data.retriedWithoutVariant,
        )
    }
    return copy(
        kind = "video",
        titleDesc = title,
        videoUrl = target,
        audioOnly = audioOnly,
        message = "",
        messageDesc = null,
        error = null
    )
}

/**
 * What `GET attachments/:id/preview` answered (task #203: text/markdown bodies come back already
 * truncated to a safe size with an explicit `truncated` flag, so text-like previews stop
 * downloading whole files through signed URLs).
 */
internal sealed interface RaftFilePreviewServerAnswer {
    data class Ok(val preview: AttachmentPreview) : RaftFilePreviewServerAnswer

    /**
     * The server read the file and has no preview for it (web `openDocumentPreview`: say so and
     * download instead). [reason] is the wire `reason` (`too_large`, `unavailable`, `unsupported`).
     */
    data class Unsupported(val reason: String) : RaftFilePreviewServerAnswer

    /** No usable answer: no response, a non-2xx, or a body that does not parse. */
    data object Failed : RaftFilePreviewServerAnswer
}

internal val RaftFilePreviewServerAnswer.okPreview: AttachmentPreview?
    get() = (this as? RaftFilePreviewServerAnswer.Ok)?.preview

internal fun raftFilePreviewServerAnswer(code: Int, bodyText: String?): RaftFilePreviewServerAnswer {
    if (code !in 200..299) return RaftFilePreviewServerAnswer.Failed
    val body = bodyText?.takeIf { it.isNotBlank() } ?: return RaftFilePreviewServerAnswer.Failed
    val preview = parseSharedAttachmentPreview(body) ?: return RaftFilePreviewServerAnswer.Failed
    return when {
        preview.isOk -> RaftFilePreviewServerAnswer.Ok(preview)
        preview.status == "unsupported" ->
            RaftFilePreviewServerAnswer.Unsupported(preview.reason ?: RaftFilePreviewNoPreviewReasonUnsupported)
        else -> RaftFilePreviewServerAnswer.Failed
    }
}

private suspend fun fetchServerAttachmentPreview(
    networkClient: RaftNetworkClient,
    attachmentId: String
): RaftFilePreviewServerAnswer {
    val cleanId = attachmentId.trim().takeIf { it.isNotBlank() } ?: return RaftFilePreviewServerAnswer.Failed
    val response =
        try {
            networkClient.request(
                priority = DataRequestPriority.Visible,
                path = "attachments/$cleanId/preview"
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            return RaftFilePreviewServerAnswer.Failed
        }
    return raftFilePreviewServerAnswer(response.code, response.bodyText)
}

internal const val RaftFilePreviewNoPreviewReasonTooLarge = "too_large"
internal const val RaftFilePreviewNoPreviewReasonUnavailable = "unavailable"
internal const val RaftFilePreviewNoPreviewReasonUnsupported = "unsupported"

/**
 * A raw-text fallback failure that is a load error (an error with Retry), not "this file has no
 * preview": no response, the signed URL refused (401/403), the file gone (404/410), or a
 * transient answer (408/429/5xx). [httpCode] is null when no response arrived.
 */
internal fun raftFilePreviewRawFetchIsLoadError(httpCode: Int?): Boolean =
    httpCode == null ||
        httpCode == 401 || httpCode == 403 || httpCode == 404 || httpCode == 408 ||
        httpCode == 410 || httpCode == 429 || httpCode in 500..599

/**
 * Bytes that are not text (git's heuristic: a NUL in the first 8000 characters). Such a body
 * shows the download card rather than garbage.
 */
internal fun raftFilePreviewLooksBinary(body: String): Boolean =
    body.indexOf('\u0000').let { it in 0 until 8000 }

/**
 * How a client-side raw fetch that produced no preview is shown: the download card when the
 * server already said the file has no preview and the failure is not a load error, or when the
 * bytes are not text; otherwise the load error with Retry.
 */
internal fun raftFilePreviewRawFallbackShowsDownload(
    serverAnswer: RaftFilePreviewServerAnswer,
    httpCode: Int?,
): Boolean =
    serverAnswer is RaftFilePreviewServerAnswer.Unsupported && !raftFilePreviewRawFetchIsLoadError(httpCode)

/** The file page's no-preview card (Download, Open in another app), as web downloads instead. */
internal fun RaftFilePreviewPayload.withNoPreviewDownload(
    reason: String = RaftFilePreviewNoPreviewReasonUnsupported
): RaftFilePreviewPayload =
    copy(
        kind = "unsupported",
        titleDesc = Res.string.file_preview_title.desc(),
        content = "",
        markdown = false,
        message = "",
        messageDesc = Res.string.file_preview_no_preview.desc(),
        error = null,
        noPreviewReason = reason,
    )

/** The server's reason when it said "no preview"; plain "unsupported" otherwise. */
internal fun RaftFilePreviewServerAnswer.noPreviewReason(): String =
    (this as? RaftFilePreviewServerAnswer.Unsupported)?.reason ?: RaftFilePreviewNoPreviewReasonUnsupported

/** Retry for a load error: the page loads the same file again. */
internal fun RaftFilePreviewPayload.withPreviewReload(): RaftFilePreviewPayload =
    copy(
        kind = "loading",
        titleDesc = Res.string.file_preview_title.desc(),
        message = "",
        messageDesc = Res.string.common_loading.desc(),
        error = null
    )

/** The load errors of a thread attachment's preview, which Retry loads again. */
internal fun RaftFilePreviewPayload.canRetryPreviewLoad(): Boolean =
    kind == "error" &&
        source == RaftFilePreviewSourceThreadAttachment &&
        attachmentId.isNotBlank() &&
        error in RaftFilePreviewRetryableLoadErrors

private val RaftFilePreviewRetryableLoadErrors =
    setOf(
        "text_preview_url_failed",
        "text_preview_fetch_failed",
        "markdown_preview_url_failed",
        "markdown_preview_fetch_failed",
        "html_preview_url_failed",
        "video_preview_url_failed",
    )

/**
 * Text-like attachments. A `kind: "csv"` server preview becomes the CSV table (web
 * `CsvPreviewPane`), whatever kind the caller asked for: a restored route knows only "text".
 * Without a server text/CSV preview the raw body is fetched as plain text, unless
 * [rawTextFallback] is false (then the file shows the no-preview card, as on the web). A raw
 * fetch that yields no text shows the no-preview card too when the server had already said the
 * file has no preview, or the bytes are binary; a load error keeps the error with Retry.
 */
private suspend fun RaftFilePreviewPayload.loadThreadTextAttachmentPreview(
    threadApi: RaftThreadApiClient,
    networkClient: RaftNetworkClient,
    priority: DataRequestPriority,
    truncatedPreviewHint: String,
    rawTextFallback: Boolean = true
): RaftFilePreviewPayload {
    val serverAnswer = fetchServerAttachmentPreview(networkClient, attachmentId)
    val serverPreview = serverAnswer.okPreview
    val csvCarrier =
        (serverPreview?.content as? AttachmentPreviewContent.Csv)?.let { csv ->
            raftFilePreviewCsvCarrier(csv, responseTruncated = serverPreview.truncated)
        }
    if (csvCarrier != null) {
        return copy(
            kind = "csv",
            titleDesc = Res.string.file_preview_csv.desc(),
            content = "",
            markdown = false,
            message = "",
            messageDesc = null,
            error = null,
            csvTableJson = encodeRaftFilePreviewCsv(csvCarrier),
        )
    }
    if (!rawTextFallback) {
        return withNoPreviewDownload(serverAnswer.noPreviewReason())
    }
    val serverText = (serverPreview?.content as? AttachmentPreviewContent.Text)?.text
    if (serverPreview != null && serverText != null) {
        val previewBody =
            if (serverPreview.truncated) serverText + "\n\n$truncatedPreviewHint" else serverText
        return copy(
            kind = "text",
            titleDesc = Res.string.file_preview_text.desc(),
            content = previewBody,
            markdown = false,
            message = "",
            messageDesc = null,
            error = null
        )
    }
    val target =
        when (val response = threadApi.attachmentUrl(priority, attachmentId, disposition = "inline")) {
            is ThreadApiResult.Success -> response.data.url.takeIf { it.isNotBlank() }
            is ThreadApiResult.Failure -> null
        } ?: return copy(
            kind = "error",
            titleDesc = Res.string.file_preview_unavailable.desc(),
            message = "",
            messageDesc = Res.string.file_preview_error_load_text.desc(),
            error = "text_preview_url_failed"
        )
    val response =
        try {
            networkClient.requestRawAbsoluteUrl(
                priority = DataRequestPriority.Visible,
                url = target
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            return copy(
                kind = "error",
                titleDesc = Res.string.file_preview_unavailable.desc(),
                message = "",
                messageDesc = Res.string.file_preview_error_load_text.desc(),
                error = "text_preview_fetch_failed"
            )
        }
    if (response.code !in 200..299) {
        if (raftFilePreviewRawFallbackShowsDownload(serverAnswer, response.code)) {
            return withNoPreviewDownload(serverAnswer.noPreviewReason())
        }
        return copy(
            kind = "error",
            titleDesc = Res.string.file_preview_unavailable.desc(),
            message = "",
            messageDesc = Res.string.file_preview_error_load_text.desc(),
            error = "text_preview_fetch_failed"
        )
    }
    val body = response.bodyText.orEmpty()
    if (raftFilePreviewLooksBinary(body)) {
        return withNoPreviewDownload(serverAnswer.noPreviewReason())
    }
    val serverDiff = serverPreview?.content as? AttachmentPreviewContent.Diff
    val resolvedName = name.ifBlank { path.ifBlank { externalFileName } }
    val computedDiffStats =
        serverDiff
            ?: if (isDiffPatchAttachment(resolvedName, externalMimeType)) {
                computeUnifiedDiffStats(body)
            } else {
                null
            }
    val previewBody =
        if (body.length > RaftFilePreviewTextMaxChars) {
            body.take(RaftFilePreviewTextMaxChars) + "\n\n$truncatedPreviewHint"
        } else {
            body
        }
    return copy(
        kind = "text",
        titleDesc = Res.string.file_preview_text.desc(),
        content = previewBody,
        diffStats = computedDiffStats,
        markdown = false,
        message = "",
        messageDesc = null,
        error = null
    )
}

private suspend fun RaftFilePreviewPayload.loadThreadMarkdownAttachmentPreview(
    threadApi: RaftThreadApiClient,
    networkClient: RaftNetworkClient,
    priority: DataRequestPriority,
    truncatedPreviewHint: String
): RaftFilePreviewPayload {
    val serverAnswer = fetchServerAttachmentPreview(networkClient, attachmentId)
    val serverPreview = serverAnswer.okPreview
    val serverMarkdown = (serverPreview?.content as? AttachmentPreviewContent.Markdown)?.markdown
    if (serverPreview != null && serverMarkdown != null) {
        val previewBody =
            if (serverPreview.truncated) {
                serverMarkdown + "\n\n$truncatedPreviewHint"
            } else {
                serverMarkdown
            }
        return copy(
            kind = "markdown",
            titleDesc = Res.string.file_preview_markdown.desc(),
            content = previewBody,
            markdown = true,
            message = "",
            messageDesc = null,
            error = null
        )
    }
    val target =
        when (val response = threadApi.attachmentUrl(priority, attachmentId, disposition = "inline")) {
            is ThreadApiResult.Success -> response.data.url.takeIf { it.isNotBlank() }
            is ThreadApiResult.Failure -> null
        } ?: return copy(
            kind = "error",
            titleDesc = Res.string.file_preview_unavailable.desc(),
            message = "",
            messageDesc = Res.string.file_preview_error_load_markdown.desc(),
            error = "markdown_preview_url_failed"
        )
    val response =
        try {
            networkClient.requestRawAbsoluteUrl(
                priority = DataRequestPriority.Visible,
                url = target
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            return copy(
                kind = "error",
                titleDesc = Res.string.file_preview_unavailable.desc(),
                message = "",
                messageDesc = Res.string.file_preview_error_load_markdown.desc(),
                error = "markdown_preview_fetch_failed"
            )
        }
    if (response.code !in 200..299) {
        if (raftFilePreviewRawFallbackShowsDownload(serverAnswer, response.code)) {
            return withNoPreviewDownload(serverAnswer.noPreviewReason())
        }
        return copy(
            kind = "error",
            titleDesc = Res.string.file_preview_unavailable.desc(),
            message = "",
            messageDesc = Res.string.file_preview_error_load_markdown.desc(),
            error = "markdown_preview_fetch_failed"
        )
    }
    if (raftFilePreviewLooksBinary(response.bodyText.orEmpty())) {
        return withNoPreviewDownload(serverAnswer.noPreviewReason())
    }
    val body =
        response.bodyText?.takeIf { it.isNotBlank() }
            ?: return copy(
                kind = "error",
                titleDesc = Res.string.file_preview_unavailable.desc(),
                message = "",
                messageDesc = Res.string.file_preview_error_markdown_empty.desc(),
                error = "markdown_preview_empty"
            )
    val previewBody =
        if (body.length > RaftFilePreviewMarkdownMaxChars) {
            body.take(RaftFilePreviewMarkdownMaxChars) + "\n\n$truncatedPreviewHint"
        } else {
            body
        }
    return copy(
        kind = "markdown",
        titleDesc = Res.string.file_preview_markdown.desc(),
        content = previewBody,
        markdown = true,
        message = "",
        messageDesc = null,
        error = null
    )
}

/** task #351: server-parsed XLSX preview (web #7168 contract). Reuses the shared
 * `attachments/:id/preview` endpoint; the payload carries the bounded sheets as JSON. */
private suspend fun RaftFilePreviewPayload.loadThreadXlsxAttachmentPreview(
    networkClient: RaftNetworkClient,
): RaftFilePreviewPayload {
    val serverAnswer = fetchServerAttachmentPreview(networkClient, attachmentId)
    val xlsx = serverAnswer.okPreview?.content as? AttachmentPreviewContent.Xlsx
    if (xlsx != null) {
        return copy(
            kind = "xlsx",
            titleDesc = Res.string.file_preview_xlsx.desc(),
            content = "",
            markdown = false,
            message = "",
            messageDesc = null,
            error = null,
            xlsxSheetsJson = encodeRaftFilePreviewXlsx(xlsx),
        )
    }
    return withNoPreviewDownload(serverAnswer.noPreviewReason())
}

@Serializable
internal data class RaftFilePreviewXlsxSheetCarrier(
    val name: String,
    val headers: List<String>,
    val rows: List<List<String>>,
    val rowCount: Int,
    val columnCount: Int,
    val truncated: Boolean,
)

@Serializable
internal data class RaftFilePreviewXlsxCarrier(
    val sheets: List<RaftFilePreviewXlsxSheetCarrier>,
    val sheetCount: Int,
    val truncated: Boolean,
)

internal fun encodeRaftFilePreviewXlsx(xlsx: AttachmentPreviewContent.Xlsx): String =
    runCatching {
        RaftFilePreviewJson.encodeToString(
            RaftFilePreviewXlsxCarrier.serializer(),
            RaftFilePreviewXlsxCarrier(
                sheets =
                    xlsx.sheets.map { sheet ->
                        RaftFilePreviewXlsxSheetCarrier(
                            name = sheet.name,
                            headers = sheet.headers,
                            rows = sheet.rows,
                            rowCount = sheet.rowCount,
                            columnCount = sheet.columnCount,
                            truncated = sheet.truncated,
                        )
                    },
                sheetCount = xlsx.sheetCount,
                truncated = xlsx.truncated,
            )
        )
    }.getOrDefault("")

internal fun parseRaftFilePreviewXlsx(json: String): RaftFilePreviewXlsxCarrier? =
    runCatching {
        RaftFilePreviewJson.decodeFromString(RaftFilePreviewXlsxCarrier.serializer(), json)
    }.getOrNull()


private suspend fun RaftFilePreviewPayload.threadAttachmentExternalUrl(
    threadApi: RaftThreadApiClient
): String? {
    if (source != RaftFilePreviewSourceThreadAttachment || attachmentId.isBlank()) return null
    return when (val response = threadApi.attachmentUrl(DataRequestPriority.Visible, attachmentId, disposition = "attachment")) {
        is ThreadApiResult.Success -> response.data.url.takeIf { it.isNotBlank() }
        is ThreadApiResult.Failure -> null
    }
}

private suspend fun RaftFilePreviewPayload.loadAgentWorkspacePreview(
    memberRepository: RealMemberRepository,
    errorStrings: ErrorPresentationStrings
): RaftFilePreviewPayload? {
    if (source != RaftFilePreviewSourceAgentWorkspace || agentId.isBlank() || path.isBlank() || kind != "loading") return null
    return when (val result = memberRepository.readAgentWorkspaceFile(DataRequestPriority.Visible, MemberId(agentId), path)) {
        is DataResult.Content -> result.data.preview.toRaftFilePreviewPayload(result.data.path).copy(source = source, agentId = agentId)
        is DataResult.Empty ->
            copy(
                kind = "error",
                titleDesc = Res.string.file_preview_unavailable.desc(),
                message = "",
                messageDesc = Res.string.file_preview_file_unavailable.desc(),
                error = "empty_preview"
            )
        is DataResult.Error -> withAgentWorkspaceLoadError(result.error, errorStrings)
        is DataResult.NoPermission -> withAgentWorkspacePermissionError(result.blocker, errorStrings)
    }
}

internal fun RaftFilePreviewPayload.withAgentWorkspaceLoadError(
    error: ScreenError,
    errorStrings: ErrorPresentationStrings
): RaftFilePreviewPayload =
    copy(
        kind = "error",
        titleDesc = Res.string.file_preview_unavailable.desc(),
        message = error.userFacingMessage(errorStrings),
        messageDesc = null,
        error = error.code
    )

internal fun RaftFilePreviewPayload.withAgentWorkspacePermissionError(
    blocker: PermissionBlocker,
    errorStrings: ErrorPresentationStrings
): RaftFilePreviewPayload =
    copy(
        kind = "error",
        titleDesc = Res.string.file_preview_hidden.desc(),
        message = blocker.userFacingMessage(errorStrings),
        messageDesc = null,
        error = blocker.code
    )

internal fun raftFilePreviewIsMarkdownAttachment(fileName: String, mimeType: String): Boolean {
    val normalizedMime = mimeType.substringBefore(';').trim()
    return normalizedMime.equals("text/markdown", ignoreCase = true) ||
        normalizedMime.equals("text/x-markdown", ignoreCase = true) ||
        fileName.endsWith(".md", ignoreCase = true) ||
        fileName.endsWith(".markdown", ignoreCase = true)
}

/**
 * Desktop-mode render width in CSS pixels, matching a common desktop browser viewport.
 *
 * `public` since task #514: the iOS render view passes it through to
 * [raftFilePreviewDesktopScalePercent] from native code, and a duplicated literal there would be
 * exactly the drift this constant exists to prevent.
 */
const val RaftFilePreviewDesktopViewportWidth = 1280

/**
 * task #188: the script that makes an HTML attachment render as the desktop layout.
 *
 * Pinning the viewport WIDTH is what a browser's "Request desktop site" does, and it is the width
 * that makes the page's own responsive breakpoints choose the wide layout.
 *
 * Two things make the naive version (find-or-create the meta at document-start) wrong, both from
 * Argus's review:
 *  1. at document-start the page's own `<meta name=viewport content="width=device-width">` has not
 *     been parsed yet, so creating one gets overwritten a moment later;
 *  2. pages may insert their viewport meta dynamically.
 * So this rewrites EVERY existing viewport meta, re-runs on DOMContentLoaded, and observes later
 * insertions. And 3. (the Artifact viewer's Desktop Mode, measured in Chromium): a document-start
 * script can run before `<html>` exists, so it observes the document itself and waits rather than
 * throwing (which used to leave only the onPageFinished re-run to widen the page).
 */
internal fun raftFilePreviewDesktopViewportScript(
    width: Int = RaftFilePreviewDesktopViewportWidth
): String {
    // Width ONLY -- deliberately no `initial-scale`.
    //
    // With `initial-scale=1.0` a 1280-wide layout is drawn at 100%, so on a 720px-wide phone only
    // about 480px of it is visible: desktop mode looked broken on exactly the default case, pages
    // that ship their own viewport meta. Omitting initial-scale lets the WebView's overview mode fit
    // the whole 1280 to the screen, which is what a browser's "Request desktop site" does, and keeps
    // a/b/c visually consistent.
    //
    // `user-scalable=no` / `maximum-scale` are still never set: desktop mode changes layout, not
    // the user's ability to zoom.
    val content = "width=$width"
    return "(function(){" +
        "var c='$content';" +
        "function apply(){" +
        "var ms=document.querySelectorAll('meta[name=viewport]');" +
        // At document start there may be no element at all yet (Chromium runs document-start
        // scripts before <html> exists): then wait for the observer instead of throwing.
        "if(ms.length===0){" +
        "var r=document.head||document.documentElement;if(!r)return;" +
        "var m=document.createElement('meta');m.name='viewport';" +
        "r.appendChild(m);ms=[m];}" +
        "for(var i=0;i<ms.length;i++){if(ms[i].getAttribute('content')!==c)ms[i].setAttribute('content',c);}}" +
        "apply();" +
        "if(document.readyState==='loading'){" +
        "document.addEventListener('DOMContentLoaded',apply);}" +
        "if(window.MutationObserver){" +
        // The document, not its element: the element may not exist yet, and its arrival is a mutation.
        "new MutationObserver(apply).observe(document,{childList:true,subtree:true});}" +
        "})();"
}

/**
 * Lower bound for the desktop-mode fit scale, in percent.
 *
 * `setInitialScale` takes an integer percent. On an implausibly narrow viewport the honest ratio
 * approaches zero, and a scale of 0/1 percent renders nothing usable, so the platform call is
 * clamped. Keeping the bound here means every platform clamps at the same place instead of each
 * choosing its own floor.
 */
const val RaftFilePreviewDesktopScaleMinPercent = 10

/**
 * The fit scale that makes a [viewportPx]-wide WebView show the whole desktop layout, in percent.
 *
 * This is the one piece of arithmetic task #188's desktop mode depends on, and it is the same on
 * every platform: `viewportPx / (desktopCssWidth * dpr)`. It lives in shared code so Android and iOS
 * cannot drift into slightly different formulas with different edge cases.
 *
 * Returns `null` when no fit should be applied:
 * - a non-positive viewport width (the prop can arrive before the first layout pass), or
 * - a non-positive or non-finite `dpr`, or
 * - a ratio at or above 1, where the layout already fits and shrinking it would be wrong.
 *
 * Callers must treat `null` as "leave the view alone", not as a failure.
 */
fun raftFilePreviewDesktopScalePercent(
    viewportPx: Int,
    dpr: Float,
    desktopCssWidth: Int = RaftFilePreviewDesktopViewportWidth,
    minPercent: Int = RaftFilePreviewDesktopScaleMinPercent
): Int? {
    if (viewportPx <= 0) return null
    if (!dpr.isFinite() || dpr <= 0f) return null
    if (desktopCssWidth <= 0) return null
    val needed = viewportPx.toFloat() / (desktopCssWidth.toFloat() * dpr)
    if (needed <= 0f || needed >= 1f) return null
    return (needed * 100).toInt().coerceIn(minPercent, 100)
}

internal fun raftFilePreviewIsHtmlAttachment(fileName: String, mimeType: String): Boolean {
    val normalizedMime = mimeType.substringBefore(';').trim()
    val normalizedName = fileName.substringBefore('?').substringBefore('#')
    return normalizedMime.equals("text/html", ignoreCase = true) ||
        normalizedName.endsWith(".html", ignoreCase = true) ||
        normalizedName.endsWith(".htm", ignoreCase = true)
}

/** task #351: server-parsed XLSX preview applies to the zip-based xlsx/xlsm family only
 * (web #7168 contract; legacy .xls and ODS stay on the download fallback). */
internal fun raftFilePreviewIsXlsxAttachment(fileName: String, mimeType: String): Boolean {
    val normalizedMime = mimeType.substringBefore(';').trim().lowercase()
    val normalizedName = fileName.substringBefore('?').substringBefore('#')
    return normalizedName.endsWith(".xlsx", ignoreCase = true) ||
        normalizedName.endsWith(".xlsm", ignoreCase = true) ||
        normalizedMime == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
}

internal enum class RaftPreviewableVideoContainer {
    Mp4,
    QuickTime,
    M4v,
    ThreeGpp,
    ThreeGpp2,
    WebM,
    Matroska,
    MpegTs,
    MpegPs,
    Flv
}

internal enum class RaftVideoPlayerFormatProfile {
    AndroidMedia3,
    IosAvPlayer,

    /** The Compose desktop app on macOS: ComposeMediaPlayer's AVFoundation (AVPlayer) bridge. */
    DesktopMacAvFoundation
}

internal fun raftVideoPlayerFormatProfileSupports(
    profile: RaftVideoPlayerFormatProfile,
    container: RaftPreviewableVideoContainer
): Boolean =
    when (profile) {
        // Media3 ExoPlayer 1.6.1 progressive extractors. QuickTime/M4V/3GPP are
        // ISO-BMFF variants handled by its MP4 extractor; sample codecs remain
        // device-dependent and can still reach the shared playback error state.
        RaftVideoPlayerFormatProfile.AndroidMedia3 -> true
        // AVPlayer's file-backed audiovisual families. WebM/Matroska/TS/PS/FLV
        // are not admitted merely because a particular OS/device might decode
        // their samples through another framework.
        RaftVideoPlayerFormatProfile.IosAvPlayer,
        RaftVideoPlayerFormatProfile.DesktopMacAvFoundation ->
            when (container) {
                RaftPreviewableVideoContainer.Mp4,
                RaftPreviewableVideoContainer.QuickTime,
                RaftPreviewableVideoContainer.M4v,
                RaftPreviewableVideoContainer.ThreeGpp,
                RaftPreviewableVideoContainer.ThreeGpp2 -> true
                else -> false
            }
    }

/** Which player plays a recognised video container: the platform's own, or VLC (iOS only). */
internal enum class RaftVideoPlaybackEngine {
    /** Media3 on Android, AVPlayer on iOS, ComposeMediaPlayer on the desktop. */
    Platform,

    /** MobileVLCKit on iOS: the containers AVPlayer cannot demux (WebM, MKV, TS/PS, FLV). */
    Vlc
}

/**
 * The player for [container]: the platform's own when its [profile] demuxes it, else VLC where
 * the platform has it ([vlcAvailable]), else null (the file page's download card, with
 * [raftFilePreviewUnplayableVideoNote]).
 */
internal fun raftVideoPlaybackEngineFor(
    profile: RaftVideoPlayerFormatProfile?,
    vlcAvailable: Boolean,
    container: RaftPreviewableVideoContainer
): RaftVideoPlaybackEngine? =
    when {
        profile != null && raftVideoPlayerFormatProfileSupports(profile, container) -> RaftVideoPlaybackEngine.Platform
        vlcAvailable -> RaftVideoPlaybackEngine.Vlc
        else -> null
    }

/** [raftVideoPlaybackEngineFor] of an attachment's name and MIME type; null when it is no recognised video. */
internal fun raftFilePreviewVideoPlaybackEngine(
    fileName: String,
    mimeType: String,
    profile: RaftVideoPlayerFormatProfile? = raftPlatformVideoPlayerFormatProfile(),
    vlcAvailable: Boolean = raftPlatformVlcVideoEngineAvailable()
): RaftVideoPlaybackEngine? =
    raftFilePreviewVideoContainer(fileName = fileName, mimeType = mimeType)
        ?.let { container -> raftVideoPlaybackEngineFor(profile, vlcAvailable, container) }

/** The engine a file page's video payload plays with (Platform for audio and unrecognised files). */
internal fun RaftFilePreviewPayload.videoPlaybackEngine(
    profile: RaftVideoPlayerFormatProfile? = raftPlatformVideoPlayerFormatProfile(),
    vlcAvailable: Boolean = raftPlatformVlcVideoEngineAvailable()
): RaftVideoPlaybackEngine =
    if (audioOnly) {
        RaftVideoPlaybackEngine.Platform
    } else {
        raftFilePreviewVideoPlaybackEngine(
            fileName = externalFileName.ifBlank { name.ifBlank { path } },
            mimeType = externalMimeType,
            profile = profile,
            vlcAvailable = vlcAvailable
        ) ?: RaftVideoPlaybackEngine.Platform
    }

/**
 * VLC could not open the file: it failed before it ever played (the open or its probe of the
 * container failed). The file page then shows the download card with its note and Open in
 * another app instead of the player. A failure after playback started (a dropped connection)
 * stays in the player. The platform players keep their own failure state.
 */
internal fun raftVideoFallbackEngineOpenFailed(
    engine: RaftVideoPlaybackEngine,
    playState: PlayState,
    everPlayed: Boolean
): Boolean = engine == RaftVideoPlaybackEngine.Vlc && playState == PlayState.ERROR && !everPlayed

/**
 * The kind the file page draws [payload] as: a video VLC could not open ([vlcOpenFailedSource]
 * is its link) draws as the download card ("file"); everything else as its own kind.
 */
internal fun raftFilePreviewContentKind(
    payload: RaftFilePreviewPayload,
    engine: RaftVideoPlaybackEngine,
    vlcOpenFailedSource: String?
): String =
    if (
        payload.kind == "video" &&
        engine == RaftVideoPlaybackEngine.Vlc &&
        vlcOpenFailedSource != null &&
        vlcOpenFailedSource == payload.videoUrl
    ) {
        "file"
    } else {
        payload.kind
    }

internal fun raftFilePreviewVideoContainer(
    fileName: String,
    mimeType: String
): RaftPreviewableVideoContainer? {
    val normalizedMime = mimeType.substringBefore(';').trim().lowercase()

    // task #511: ".ts" is ambiguous — overwhelmingly TypeScript source in chat
    // attachments, but OS MIME tables (Android MimeTypeMap, Python mimetypes)
    // auto-tag it video/mp2t. When the extension already resolves to a known
    // text/code extension, prefer the text path over the video container guess.
    val fileExtension =
        fileName
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
    if (normalizedMime == "video/mp2t" && fileExtension in RaftFilePreviewTextFileExtensions) {
        return null
    }

    val byMime =
        when (normalizedMime) {
            "video/mp4" -> RaftPreviewableVideoContainer.Mp4
            "video/quicktime" -> RaftPreviewableVideoContainer.QuickTime
            "video/x-m4v" -> RaftPreviewableVideoContainer.M4v
            "video/3gpp" -> RaftPreviewableVideoContainer.ThreeGpp
            "video/3gpp2" -> RaftPreviewableVideoContainer.ThreeGpp2
            "video/webm" -> RaftPreviewableVideoContainer.WebM
            "video/x-matroska", "application/x-matroska" -> RaftPreviewableVideoContainer.Matroska
            "video/mp2t" -> RaftPreviewableVideoContainer.MpegTs
            "video/mpeg" -> RaftPreviewableVideoContainer.MpegPs
            "video/flv", "video/x-flv" -> RaftPreviewableVideoContainer.Flv
            else -> null
        }
    if (byMime != null) return byMime

    return when (fileExtension) {
        "mp4" -> RaftPreviewableVideoContainer.Mp4
        "mov", "qt" -> RaftPreviewableVideoContainer.QuickTime
        "m4v" -> RaftPreviewableVideoContainer.M4v
        "3gp", "3gpp" -> RaftPreviewableVideoContainer.ThreeGpp
        "3g2", "3gp2" -> RaftPreviewableVideoContainer.ThreeGpp2
        "webm" -> RaftPreviewableVideoContainer.WebM
        "mkv" -> RaftPreviewableVideoContainer.Matroska
        "m2ts", "mts" -> RaftPreviewableVideoContainer.MpegTs
        "mpg", "mpeg", "m2p", "ps" -> RaftPreviewableVideoContainer.MpegPs
        "flv" -> RaftPreviewableVideoContainer.Flv
        else -> null
    }
}

internal fun raftFilePreviewIsPreviewableVideoAttachment(fileName: String, mimeType: String): Boolean =
    raftFilePreviewVideoContainer(fileName = fileName, mimeType = mimeType)
        ?.let(::raftPlatformSupportsVideoAttachmentContainer) == true

// task #556: mp3 attachments play through the same Media3-backed player as
// video (audio-only source, blank surface). Scoped to mp3; video is scoped to
// the concrete platform player's documented container matrix, widened deliberately
// for task #134.
internal fun raftFilePreviewIsMp3AudioAttachment(fileName: String, mimeType: String): Boolean {
    val normalizedMime = mimeType.substringBefore(';').trim()
    if (normalizedMime.equals("audio/mpeg", ignoreCase = true)) return true
    if (normalizedMime.equals("audio/mp3", ignoreCase = true)) return true
    return fileName.substringBefore('?').substringBefore('#').endsWith(".mp3", ignoreCase = true)
}

private val RaftFilePreviewAudioMimeTypes =
    setOf(
        "audio/mpeg",
        "audio/mp3",
        "audio/wav",
        "audio/x-wav",
        "audio/wave",
        "audio/aac",
        "audio/mp4",
        "audio/x-m4a",
        "audio/ogg",
        "audio/opus",
        "audio/webm",
        "audio/flac",
        "audio/x-flac"
    )

private val RaftFilePreviewSupportedAudioExtensions =
    setOf(
        "mp3",
        "wav",
        "m4a",
        "aac",
        "ogg",
        "oga",
        "opus",
        "weba",
        "flac"
    )

internal fun raftFilePreviewIsAudioAttachment(fileName: String, mimeType: String): Boolean {
    val normalizedMime = mimeType.substringBefore(';').trim().lowercase()
    if (normalizedMime in RaftFilePreviewAudioMimeTypes) return true
    val cleanName = fileName.substringBefore('?').substringBefore('#').lowercase()
    val extension = cleanName.substringAfterLast('.', missingDelimiterValue = "")
    return extension in RaftFilePreviewSupportedAudioExtensions
}

internal fun raftFilePreviewIsTextLikeAttachment(fileName: String, mimeType: String): Boolean {
    val normalizedMime = mimeType.substringBefore(';').trim().lowercase()
    if (normalizedMime.startsWith("text/")) return true
    if (normalizedMime in RaftFilePreviewTextMimeTypes) return true
    val extension = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    return extension in RaftFilePreviewTextFileExtensions
}

private val RaftFilePreviewTextMimeTypes =
    setOf(
        "application/csv",
        "application/ecmascript",
        "application/javascript",
        "application/json",
        "application/ld+json",
        "application/sql",
        "application/toml",
        "application/typescript",
        "application/x-javascript",
        "application/x-ndjson",
        "application/x-patch",
        "application/x-python-code",
        "application/x-sh",
        "application/x-yaml",
        "application/xml",
        "image/svg+xml"
    )

private val RaftFilePreviewTextFileExtensions =
    setOf(
        "bash",
        "c",
        "cc",
        "cfg",
        "cjs",
        "conf",
        "cpp",
        "cs",
        "css",
        "csv",
        "diff",
        "env",
        "go",
        "h",
        "hpp",
        "htm",
        "html",
        "ini",
        "java",
        "js",
        "json",
        "jsonl",
        "jsx",
        "kt",
        "kts",
        "less",
        "log",
        "mjs",
        "patch",
        "php",
        "properties",
        "py",
        "rb",
        "rs",
        "sass",
        "scss",
        "sh",
        "sql",
        "svg",
        "swift",
        "text",
        "toml",
        "ts",
        "tsx",
        "tsv",
        "txt",
        "xml",
        "yaml",
        "yml",
        "zsh"
    )

internal fun RaftWorkspaceFilePreview.toRaftFilePreviewPayload(path: String): RaftFilePreviewPayload =
    when (this) {
        is RaftWorkspaceFilePreview.Text ->
            RaftFilePreviewPayload(
                kind = if (markdown) "markdown" else "text",
                titleDesc =
                    if (markdown) {
                        Res.string.file_preview_markdown.desc()
                    } else {
                        Res.string.file_preview_text.desc()
                    },
                subtitle = path.ifBlank { this.path },
                name = path.ifBlank { this.path },
                path = this.path,
                meta = membersWorkspaceMetaLine(path),
                content = content,
                markdown = markdown
            )
        is RaftWorkspaceFilePreview.Image ->
            RaftFilePreviewPayload(
                kind = "image",
                titleDesc = Res.string.file_preview_image.desc(),
                subtitle = path.ifBlank { this.path },
                name = path.ifBlank { this.path },
                path = this.path,
                meta = membersWorkspaceMetaLine(path),
                imageUrl = imageUrl,
                message = description.orEmpty(),
                messageDesc =
                    if (description.isNullOrBlank()) {
                        Res.string.file_preview_error_image_unavailable.desc()
                    } else {
                        null
                    }
            )
        is RaftWorkspaceFilePreview.Unsupported ->
            RaftFilePreviewPayload(
                kind = "unsupported",
                titleDesc = Res.string.file_preview_title.desc(),
                subtitle = path.ifBlank { this.path },
                name = path.ifBlank { this.path },
                path = this.path,
                meta = membersWorkspaceMetaLine(path),
                message = reason,
                messageDesc = null
            )
        is RaftWorkspaceFilePreview.Error ->
            RaftFilePreviewPayload(
                kind = "error",
                titleDesc = Res.string.file_preview_unavailable.desc(),
                subtitle = path,
                name = path,
                path = path,
                message = reason,
                messageDesc = null,
                error = reason
            )
        is RaftWorkspaceFilePreview.Loading ->
            RaftFilePreviewPayload(
                kind = "loading",
                requestedKind = "workspace",
                titleDesc = Res.string.file_preview_title.desc(),
                subtitle = path,
                name = path,
                path = path,
                message = detail,
                messageDesc = if (detail.isBlank()) Res.string.common_loading.desc() else null
            )
    }

@Composable
internal fun RaftFilePreviewPayloadContent(
    payload: RaftFilePreviewPayload,
    onOpenUrl: (String) -> Unit,
    /** task #188: HTML attachments render as the desktop layout when true. */
    htmlDesktopMode: Boolean = false,
    /** Video timestamp comments for the open video; null when the video has no comments here. */
    videoComments: RaftFilePreviewVideoComments? = null,
    downloadStatusLabel: String? = null,
    downloadInProgress: Boolean = false,
    downloadPaused: Boolean = false,
    downloadView: RaftFilePreviewDownloadView? = null,
    downloadState: RaftFilePreviewDownloadUiState? = RaftFilePreviewDownloadUiState.NotDownloaded,
    primaryActionEnabled: Boolean = true,
    /** Compose 版: the saved copy's Show in Finder / Open, in place of Download; null otherwise. */
    savedFileActions: RaftFilePreviewSavedFileActions? = null,
    onDownload: (() -> Unit)? = null,
    onPauseDownload: (() -> Unit)? = null,
    onResumeDownload: (() -> Unit)? = null,
    onStopDownload: (() -> Unit)? = null,
    onImageGalleryIndexChange: ((Int) -> Unit)? = null,
    onImageGalleryVisibleIndexChange: ((Int) -> Unit)? = null,
    /** Share the downloaded file (system share sheet); offered on the file page once downloaded. */
    onShare: (() -> Unit)? = null,
    /**
     * The gallery image at an index, as it would be shown once selected (resolved full-size URL when
     * known, else its thumbnail); renders the neighbouring pages of the image pager. Null falls back
     * to the gallery's thumbnails.
     */
    imageGalleryPagePayload: ((Int) -> RaftFilePreviewPayload?)? = null,
    /** Swipe down on an unzoomed image closes the viewer through this; null disables the gesture. */
    onImageSwipeDismiss: (() -> Unit)? = null,
    /** PDF: the cache download, then the viewer (see [RaftFilePreviewPdfState]). */
    pdfState: RaftFilePreviewPdfState = RaftFilePreviewPdfState.Idle,
    onPdfRenderError: (RaftPdfDocumentError) -> Unit = {},
    /** PDF: the viewer showed the document (a later failure to re-open it reloads once again). */
    onPdfRendered: () -> Unit = {},
    onPdfRetry: (() -> Unit)? = null,
    /** The full image failed to load and the thumbnail is shown: the banner's Retry. */
    onImageRetry: (() -> Unit)? = null,
    /** Primary full-res image URL failed in Coil (e.g. expired signed URL): evict cached URL and show Retry. */
    onImageLoadError: ((attachmentId: String, failedUrl: String) -> Unit)? = null,
    /** Primary image URL finished decoding in Coil (#wg-mobile-feedback:#267). */
    onImageDecoded: ((attachmentId: String, imageUrl: String) -> Unit)? = null,
    /**
     * Hand the file to another app via the native open-with / share sheet: the PDF failure
     * fallback and the fallback cards when no in-app preview is shown.
     */
    onOpenInOtherApp: (() -> Unit)? = null,
    /** A local `file://` / `content://` video source failed before playing: fall back to remote URL. */
    onLocalVideoSourceFailed: ((failedLocalUri: String) -> Unit)? = null,
    /** A load error (network, expired link, file gone): Retry loads the preview again. */
    onRetryLoad: (() -> Unit)? = null,
    /** The player profile whose unplayable videos get a note on the download card (tests pin it). */
    videoProfile: RaftVideoPlayerFormatProfile? = raftPlatformVideoPlayerFormatProfile(),
    /** Whether VLC plays the containers [videoProfile] cannot (iOS; tests pin it). */
    vlcVideoAvailable: Boolean = raftPlatformVlcVideoEngineAvailable(),
    modifier: Modifier = Modifier
) {
    val onToggleDownload = if (downloadPaused) onResumeDownload else onPauseDownload
    val videoEngine =
        remember(payload.externalFileName, payload.name, payload.path, payload.externalMimeType, payload.audioOnly, videoProfile, vlcVideoAvailable) {
            payload.videoPlaybackEngine(profile = videoProfile, vlcAvailable = vlcVideoAvailable)
        }
    // The link VLC could not open: the page shows the download card for it instead of the player.
    // A new link (Retry, a refreshed preview) tries the player again.
    var vlcOpenFailedSource by remember { mutableStateOf<String?>(null) }
    val actionTerms = raftFilePreviewLocalizedActionTerms()
    val fallbackFile = stringResource(Res.string.file_preview_fallback_file)
    if (payload.kind == "loading" || payload.kind == "image") {
        // One call site for the loading (thumbnail) and resolved (full-size) payloads of an image, so
        // the pager, each page's zoom (keyed by image identity) and the image surface's underlay
        // survive the swap.
        RaftFilePreviewImageGallerySurface(
            payload = payload,
            onImageGalleryIndexChange = onImageGalleryIndexChange,
            onImageGalleryVisibleIndexChange = onImageGalleryVisibleIndexChange,
            pagePayload = imageGalleryPagePayload ?: { index -> payload.withImageGalleryIndex(index) },
            onSwipeDismiss = onImageSwipeDismiss,
            modifier = modifier.fillMaxSize()
        ) { pagePayload, selected, zoomState ->
            when {
                pagePayload.raftFilePreviewShowsImage() ->
                    RaftFilePreviewDownloadStatusOverlay(
                        statusLabel = downloadStatusLabel.takeIf { selected },
                        showProgress = selected && downloadInProgress,
                        downloadView = downloadView,
                        downloadPaused = downloadPaused,
                        onToggleDownload = onToggleDownload,
                        onStopDownload = onStopDownload,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            val pageRasterOnly =
                                isRasterOnlyImagePreview(
                                    pagePayload.externalMimeType,
                                    pagePayload.externalFileName.ifBlank { pagePayload.name },
                                )
                            val isThreadAttachmentImage =
                                pagePayload.source == RaftFilePreviewSourceThreadAttachment &&
                                    pagePayload.error.isNullOrBlank() &&
                                    !pagePayload.imageFullLoadFailed
                            val originalCacheKey =
                                if (isThreadAttachmentImage && !pageRasterOnly) {
                                    build.raft.app.image.raftAttachmentOriginalImageCacheKey(pagePayload.attachmentId)
                                } else {
                                    null
                                }
                            val rasterPreviewCacheKey =
                                if (isThreadAttachmentImage && pagePayload.imageUrlIsRasterPreview) {
                                    build.raft.app.image.raftAttachmentRasterPreviewImageCacheKey(pagePayload.attachmentId)
                                } else {
                                    null
                                }
                            val thumbnailOnlyCacheKey =
                                if (isThreadAttachmentImage && pageRasterOnly) {
                                    build.raft.app.image.raftAttachmentThumbnailImageCacheKey(pagePayload.attachmentId)
                                } else {
                                    null
                                }
                            val primaryUrl = pagePayload.imageUrl?.trim()?.takeIf { it.isNotBlank() }
                            var decodedPrimaryUrl by remember(primaryUrl) { mutableStateOf<String?>(null) }
                            LaunchedEffect(selected, decodedPrimaryUrl, pagePayload.attachmentId, primaryUrl) {
                                if (selected && primaryUrl != null && decodedPrimaryUrl == primaryUrl) {
                                    onImageDecoded?.invoke(pagePayload.attachmentId, primaryUrl)
                                }
                            }
                            val fallbackUrl = pagePayload.currentImageThumbnailUrl()
                            val explicitThumbnail = pagePayload.currentExplicitImageThumbnailUrl()
                            val inlinePlaceholder = pagePayload.currentInlinePlaceholderUrl()
                            val primaryCacheKey =
                                when {
                                    primaryUrl == null -> null
                                    rasterPreviewCacheKey != null -> rasterPreviewCacheKey
                                    pageRasterOnly -> thumbnailOnlyCacheKey
                                    originalCacheKey != null &&
                                        primaryUrl != explicitThumbnail &&
                                        (
                                            pagePayload.kind == "image" ||
                                                (pagePayload.kind == "loading" && inlinePlaceholder != null && primaryUrl == inlinePlaceholder)
                                        ) -> originalCacheKey
                                    else -> null
                                }
                            val fallbackCacheKey =
                                when {
                                    fallbackUrl == null -> null
                                    pageRasterOnly ->
                                        if (explicitThumbnail != null && fallbackUrl == explicitThumbnail) {
                                            thumbnailOnlyCacheKey
                                        } else {
                                            null
                                        }
                                    explicitThumbnail == null && fallbackUrl == inlinePlaceholder -> originalCacheKey
                                    else -> null
                                }
                            RaftFilePreviewImagePanel(
                                source = pagePayload.imageUrl,
                                fallbackSource = fallbackUrl,
                                contentDescription = pagePayload.name.ifBlank { pagePayload.path },
                                modifier = Modifier.fillMaxSize(),
                                backgroundColor = RaftColor.SurfaceWhite,
                                borderWidth = 0.dp,
                                zoomable = true,
                                zoomState = zoomState,
                                animated = !pageRasterOnly && pagePayload.raftFilePreviewImageMayAnimate(),
                                // Only the page on screen plays; its neighbours hold their frame.
                                animationActive = selected,
                                sourceCacheKey = primaryCacheKey,
                                fallbackCacheKey = fallbackCacheKey,
                                maxDecodeEdgePx = rememberRaftDisplayImageDecodeEdgePx(),
                                onImageStateChange = { state ->
                                    if (
                                        state is coil3.compose.AsyncImagePainter.State.Success &&
                                        primaryUrl != null
                                    ) {
                                        val loadedData = state.result.request.data.toString().trim()
                                        if (loadedData == primaryUrl) {
                                            decodedPrimaryUrl = primaryUrl
                                        }
                                    }
                                    if (
                                        state is coil3.compose.AsyncImagePainter.State.Error &&
                                        pagePayload.source == RaftFilePreviewSourceThreadAttachment &&
                                        pagePayload.kind == "image" &&
                                        !pagePayload.imageFullLoadFailed &&
                                        primaryUrl != null
                                    ) {
                                        val failedData = state.result.request.data.toString().trim()
                                        if (failedData == primaryUrl) {
                                            onImageLoadError?.invoke(pagePayload.attachmentId, primaryUrl)
                                        }
                                    }
                                },
                            )
                            if (selected && pagePayload.imageFullLoadFailed && onImageRetry != null) {
                                RaftFilePreviewImageLoadFailedBanner(
                                    onRetry = onImageRetry,
                                    modifier = Modifier.align(Alignment.BottomCenter)
                                )
                            }
                        }
                    }
                pagePayload.kind == "image" -> {
                    val offersOpenInOtherApp =
                        selected &&
                            raftFilePreviewFallbackOffersOpenInOtherApp(
                                hasOpenInOtherApp = onOpenInOtherApp != null,
                                hasPrimaryDownloadAction = onDownload != null,
                                downloadState = downloadState,
                                hasSavedFileActions = false
                            )
                    RaftFilePreviewGenericCard(
                        iconName = RaftLucideIconName.Image,
                        name = pagePayload.name.ifBlank { pagePayload.path },
                        meta = pagePayload.meta,
                        message =
                            pagePayload.localizedMessage().ifBlank {
                                stringResource(Res.string.file_preview_error_image_unavailable)
                            },
                        statusLabel = downloadStatusLabel.takeIf { selected },
                        showProgress = selected && downloadInProgress,
                        downloadView = downloadView,
                        secondaryActionLabel =
                            if (offersOpenInOtherApp) {
                                stringResource(Res.string.file_preview_action_open_in_other_app)
                            } else {
                                null
                            },
                        secondaryActionIcon = RaftLucideIconName.ExternalLink,
                        secondaryActionEnabled = !downloadInProgress && primaryActionEnabled,
                        onSecondaryAction = onOpenInOtherApp.takeIf { offersOpenInOtherApp },
                        actionLabel =
                            onDownload
                                ?.takeIf { selected && !downloadInProgress }
                                ?.let { raftFilePreviewPrimaryActionLabel(pagePayload, downloadState, actionTerms) },
                        actionIcon =
                            if (downloadInProgress || !selected) {
                                null
                            } else {
                                raftFilePreviewPrimaryActionIcon(pagePayload, downloadState)
                            },
                        actionEnabled = primaryActionEnabled,
                        onAction = onDownload?.takeIf { selected },
                        downloadPaused = downloadPaused,
                        onToggleDownload = onToggleDownload,
                        onStopDownload = onStopDownload,
                        modifier = Modifier.fillMaxSize().padding(RaftAppSpacing.Md)
                    )
                }
                else ->
                    RaftFilePreviewDownloadStatusOverlay(
                        statusLabel = downloadStatusLabel.takeIf { selected },
                        showProgress = selected && downloadInProgress,
                        downloadView = downloadView,
                        downloadPaused = downloadPaused,
                        onToggleDownload = onToggleDownload,
                        onStopDownload = onStopDownload,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        RaftFilePreviewLoadingIndicator(modifier = Modifier.fillMaxSize())
                    }
            }
        }
        return
    }
    when (raftFilePreviewContentKind(payload, videoEngine, vlcOpenFailedSource)) {
        "markdown" ->
            RaftFilePreviewDownloadStatusOverlay(
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize()
            ) {
                RaftFilePreviewMarkdownPanel(
                    name = payload.name.ifBlank { payload.path },
                    meta = payload.meta,
                    statusLabel = null,
                    status = "content",
                    body = payload.content,
                    error = null,
                    onOpenUrl = onOpenUrl,
                    modifier = Modifier.fillMaxSize(),
                    performanceKey = "preview:${payload.path}",
                    // Web attachmentPreviewSurfaces: the markdown card is text-body (16/24 400).
                    textStyle = RaftType.Body,
                    showChrome = false
                )
            }
        "text" ->
            RaftFilePreviewDownloadStatusOverlay(
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize()
            ) {
                val resolvedName = payload.name.ifBlank { payload.path.ifBlank { payload.externalFileName } }
                if (payload.diffStats != null || isDiffPatchAttachment(resolvedName, payload.externalMimeType)) {
                    val stats = payload.diffStats ?: remember(payload.content) { computeUnifiedDiffStats(payload.content) }
                    RaftFilePreviewDiffPanel(
                        stats = stats,
                        content = payload.content,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    RaftFilePreviewTextPanel(
                        name = resolvedName,
                        meta = payload.meta,
                        content = payload.content,
                        modifier = Modifier.fillMaxSize(),
                        showChrome = false
                    )
                }
            }
        "csv" -> {
            val csvCarrier = remember(payload.csvTableJson) { parseRaftFilePreviewCsv(payload.csvTableJson) }
            RaftFilePreviewDownloadStatusOverlay(
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize()
            ) {
                if (csvCarrier != null) {
                    RaftFilePreviewCsvPanel(csv = csvCarrier, modifier = Modifier.fillMaxSize())
                } else {
                    val offersOpenInOtherApp =
                        raftFilePreviewFallbackOffersOpenInOtherApp(
                            hasOpenInOtherApp = onOpenInOtherApp != null,
                            hasPrimaryDownloadAction = false,
                            downloadState = downloadState,
                            hasSavedFileActions = false
                        )
                    RaftFilePreviewGenericCard(
                        iconName = RaftLucideIconName.FileSpreadsheet,
                        name = payload.name.ifBlank { payload.path },
                        meta = payload.meta,
                        message = payload.localizedMessage().ifBlank { stringResource(Res.string.file_preview_no_preview) },
                        secondaryActionLabel =
                            if (offersOpenInOtherApp) {
                                stringResource(Res.string.file_preview_action_open_in_other_app)
                            } else {
                                null
                            },
                        secondaryActionIcon = RaftLucideIconName.ExternalLink,
                        secondaryActionEnabled = !downloadInProgress && primaryActionEnabled,
                        onSecondaryAction = onOpenInOtherApp.takeIf { offersOpenInOtherApp },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        "xlsx" -> {
            val xlsxCarrier = remember(payload.xlsxSheetsJson) { parseRaftFilePreviewXlsx(payload.xlsxSheetsJson) }
            RaftFilePreviewDownloadStatusOverlay(
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize()
            ) {
                if (xlsxCarrier != null && xlsxCarrier.sheets.isNotEmpty()) {
                    RaftFilePreviewXlsxPanel(
                        name = payload.name.ifBlank { payload.path },
                        meta = payload.meta,
                        sheets = xlsxCarrier.sheets,
                        truncated = xlsxCarrier.truncated,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    val offersOpenInOtherApp =
                        raftFilePreviewFallbackOffersOpenInOtherApp(
                            hasOpenInOtherApp = onOpenInOtherApp != null,
                            hasPrimaryDownloadAction = false,
                            downloadState = downloadState,
                            hasSavedFileActions = false
                        )
                    RaftFilePreviewGenericCard(
                        iconName = RaftLucideIconName.FileSpreadsheet,
                        name = payload.name.ifBlank { payload.path },
                        meta = payload.meta,
                        message = payload.localizedMessage().ifBlank { stringResource(Res.string.file_preview_no_preview) },
                        secondaryActionLabel =
                            if (offersOpenInOtherApp) {
                                stringResource(Res.string.file_preview_action_open_in_other_app)
                            } else {
                                null
                            },
                        secondaryActionIcon = RaftLucideIconName.ExternalLink,
                        secondaryActionEnabled = !downloadInProgress && primaryActionEnabled,
                        onSecondaryAction = onOpenInOtherApp.takeIf { offersOpenInOtherApp },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        "html" ->
            RaftFilePreviewDownloadStatusOverlay(
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize()
            ) {
                val previewUrl = payload.externalUrl.orEmpty()
                if (previewUrl.isNotBlank()) {
                    // task #188: the desktop viewport is injected at DOCUMENT START, so flipping the
                    // toggle cannot affect the document already on screen -- the WebView has to load
                    // again. Holding the controller lets us reload instead of rebuilding.
                    val htmlWideViewPortController = rememberRaftWebViewController()
                    // task #188, caught on device: this toggle cannot reach the document already on
                    // screen, because the viewport is injected at DOCUMENT START. The reload is NOT
                    // issued from here. Android's render view reloads itself right after it applies
                    // `useWideViewPort`, which guarantees the new setting and the new document are one
                    // ordered step; a reload from shared can arrive before the prop and would reload
                    // with the old setting (observed: reload happened, innerWidth stayed 480).
                    //
                    // `rememberRaftWebViewController()` is still held so the composable owns a stable
                    // controller across recompositions, but the toggle no longer dispatches a command.
                    RaftSandboxWebView(
                        url = previewUrl,
                        allowScripts = true,
                        // task #188: desktop mode pins a desktop-width viewport at document start, so
                        // the page's own responsive breakpoints pick the wide layout -- the same thing
                        // a browser's "Request desktop site" does. Off -> empty, i.e. the page's own meta.
                        //
                        // One shared mechanism, verified on both platforms' injection paths:
                        //   Android -- SlockSandboxWebViewRenderView applies injectedJavaScript
                        //   iOS     -- WKUserScript at WKUserScriptInjectionTimeAtDocumentStart
                        // The script itself is self-invoking and does not depend on any platform
                        // global, so a host-side wrapper that calls it in place leaves it intact.
                        injectedJavaScript =
                            if (htmlDesktopMode) raftFilePreviewDesktopViewportScript() else "",
                        // Android ignores `width=` in the viewport meta unless this is on, so the
                        // injected desktop viewport needs it; other platforms have no equivalent flag.
                        useWideViewPort = htmlDesktopMode,
                        controller = htmlWideViewPortController,
                        modifier = Modifier.fillMaxSize(),
                        backgroundArgb = RaftTheme.colors.layerCanvas.toArgb(),
                        safeAreaPolicy = WebContainerSafeAreaPolicy.BelowNativeTopBar,
                        diagnosticsSurface = "file_preview_html"
                    )
                } else {
                    RaftFilePreviewMessage(
                        iconName = RaftLucideIconName.TriangleAlert,
                        title = stringResource(Res.string.file_preview_unavailable),
                        detail = payload.localizedMessage().ifBlank { stringResource(Res.string.file_preview_error_load_html) },
                        modifier = Modifier.fillMaxWidth().padding(RaftAppSpacing.Md)
                    )
                }
            }
        "video" ->
            RaftFilePreviewDownloadStatusOverlay(
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize()
            ) {
                RaftFilePreviewVideoPanel(
                    source = payload.videoUrl.orEmpty(),
                    playbackIdentityKey = payload.attachmentId.ifBlank { payload.videoUrl.orEmpty() },
                    handoffAttachmentId = payload.attachmentId.takeIf { !payload.audioOnly && it.isNotBlank() },
                    name = payload.name.ifBlank { payload.path },
                    meta = payload.meta,
                    fallbackMessage = payload.localizedMessage(),
                    audioOnly = payload.audioOnly,
                    videoComments = videoComments,
                    engine = videoEngine,
                    onOpenFailed = { source -> vlcOpenFailedSource = source },
                    onLocalSourceFailed = { failedLocalUri -> onLocalVideoSourceFailed?.invoke(failedLocalUri) },
                    modifier = Modifier.fillMaxSize()
                )
            }
        RaftFilePreviewPdfKind ->
            RaftFilePreviewDownloadStatusOverlay(
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize()
            ) {
                RaftFilePreviewPdfPanel(
                    name = payload.name.ifBlank { payload.path.ifBlank { fallbackFile } },
                    meta = payload.meta,
                    state = pdfState,
                    onRenderError = onPdfRenderError,
                    onRendered = onPdfRendered,
                    onRetry = onPdfRetry,
                    onOpenInOtherApp = onOpenInOtherApp,
                    openInOtherAppEnabled = primaryActionEnabled,
                    modifier = Modifier.fillMaxSize()
                )
            }
        "error" ->
            RaftFilePreviewDownloadStatusOverlay(
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize()
            ) {
                RaftFilePreviewMessage(
                    iconName = RaftLucideIconName.TriangleAlert,
                    title = stringResource(Res.string.file_preview_unavailable),
                    detail =
                        raftFilePreviewVisibleErrorDetail(
                            localizedMessage = payload.localizedMessage(),
                            fallbackMessage = stringResource(Res.string.file_preview_error_load_generic)
                        ),
                    actionLabel = onRetryLoad?.let { stringResource(Res.string.common_retry) },
                    onAction = onRetryLoad,
                    modifier = Modifier.fillMaxWidth().padding(RaftAppSpacing.Md)
                )
            }
        else -> {
            val offersOpenInOtherApp =
                raftFilePreviewFallbackOffersOpenInOtherApp(
                    hasOpenInOtherApp = onOpenInOtherApp != null,
                    hasPrimaryDownloadAction = onDownload != null,
                    downloadState = downloadState,
                    hasSavedFileActions = savedFileActions != null
                )
            RaftFilePreviewGenericCard(
                iconName = raftFilePreviewFileIconName(payload),
                name = payload.name.ifBlank { payload.path.ifBlank { fallbackFile } },
                meta = payload.meta,
                message =
                    if (savedFileActions != null && !downloadInProgress) {
                        savedFileActions.message ?: raftFilePreviewUnsupportedFileMessage(payload, downloadable = true, videoProfile = videoProfile).localized()
                    } else if (downloadState == RaftFilePreviewDownloadUiState.Downloaded && onDownload != null) {
                        // An unplayable video keeps its note: Open / Share hand it to another app.
                        raftFilePreviewUnplayableVideoNote(payload, videoProfile)?.localized()
                            ?: stringResource(Res.string.file_preview_download_completed_hint)
                    } else {
                        raftFilePreviewUnsupportedFileMessage(payload, downloadable = onDownload != null, videoProfile = videoProfile).localized()
                    },
                statusLabel = downloadStatusLabel,
                showProgress = downloadInProgress,
                downloadView = downloadView,
                secondaryActionLabel =
                    if (offersOpenInOtherApp) {
                        stringResource(Res.string.file_preview_action_open_in_other_app)
                    } else {
                        null
                    },
                secondaryActionIcon = RaftLucideIconName.ExternalLink,
                secondaryActionEnabled = !downloadInProgress && primaryActionEnabled,
                onSecondaryAction = onOpenInOtherApp.takeIf { offersOpenInOtherApp },
                actionLabel =
                    savedFileActions?.revealLabel?.takeIf { !downloadInProgress }
                        ?: onDownload
                            ?.takeIf { !downloadInProgress }
                            ?.let { raftFilePreviewPrimaryActionLabel(payload, downloadState, actionTerms) },
                actionIcon =
                    when {
                        downloadInProgress -> null
                        savedFileActions != null -> RaftLucideIconName.FolderOpen
                        else -> raftFilePreviewPrimaryActionIcon(payload, downloadState)
                    },
                actionEnabled = primaryActionEnabled,
                onAction = savedFileActions?.onReveal ?: onDownload,
                companionAction =
                    savedFileActions?.let { RaftFilePreviewCardAction(it.openLabel, RaftLucideIconName.ExternalLink, it.onOpen) },
                onShare = onShare,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = modifier.fillMaxSize().padding(RaftAppSpacing.Md)
            )
        }
    }
}

/**
 * The image viewer: one image, or the images of one message in a pager.
 *
 * Gallery: a [HorizontalPager] whose drags are driven by [raftBackSwipePaging] (the neighbouring
 * image slides in under the finger and the release snaps to a page; the iOS back-swipe rules hold:
 * on the first image a back drag pops the page, past it the leading edge strip still does). The
 * selected image is [payload]; the others render from [pagePayload]. A zoomed image keeps the drag
 * for its pan, so the pager stays still, until the pan is pushed on against the image's side edge,
 * which hands the drag to the pager (iOS Photos). Each page keeps its own zoom, keyed by image
 * identity, and goes back to 1x once another image is selected.
 *
 * Swipe down on an unzoomed image (mostly vertical) drags it with the finger, shrinking it and
 * fading the background, and closes the viewer through [onSwipeDismiss] past a distance or on a
 * fast fling; otherwise it springs back.
 */
@Composable
private fun RaftFilePreviewImageGallerySurface(
    payload: RaftFilePreviewPayload,
    onImageGalleryIndexChange: ((Int) -> Unit)?,
    onImageGalleryVisibleIndexChange: ((Int) -> Unit)? = null,
    pagePayload: (Int) -> RaftFilePreviewPayload?,
    onSwipeDismiss: (() -> Unit)?,
    modifier: Modifier = Modifier,
    pageContent: @Composable (pagePayload: RaftFilePreviewPayload, selected: Boolean, zoomState: RaftZoomableImageState) -> Unit
) {
    val progressLabel = payload.imageGalleryProgressLabel()
    val dismissState = remember { RaftImageSwipeDismissState() }
    val dismissScope = rememberCoroutineScope()
    Box(
        modifier =
            modifier
                .clipToBounds()
                .onSizeChanged { dismissState.viewportHeight = it.height.toFloat() }
                .drawBehind { drawRect(RaftColor.SurfaceWhite, alpha = dismissState.backgroundAlpha) }
    ) {
        if (progressLabel != null && onImageGalleryIndexChange != null) {
            val selectedIndex = payload.imageGalleryIndex.coerceIn(0, payload.imageGallery.lastIndex)
            val pagerState = rememberPagerState(initialPage = selectedIndex) { payload.imageGallery.size }
            val currentSelectedIndex by rememberUpdatedState(selectedIndex)
            val currentOnIndexChange by rememberUpdatedState(onImageGalleryIndexChange)
            val currentOnVisibleIndexChange by rememberUpdatedState(onImageGalleryVisibleIndexChange)
            val programmaticTarget = remember(pagerState) { mutableStateOf<Int?>(null) }
            val hasPageSize by remember(pagerState) { derivedStateOf { pagerState.layoutInfo.pageSize > 0 } }
            // Selection -> pager (programmatic scroll). Keyed on selectedIndex, never on
            // isScrollInProgress: when a swipe finishes, the pager's currentPage already leads
            // selectedIndex until currentOnIndexChange recomposes, so keying on scroll completion
            // can race the swipe and snap the pager back.
            LaunchedEffect(pagerState, selectedIndex, hasPageSize) {
                if (
                    !hasPageSize ||
                    selectedIndex !in 0 until pagerState.pageCount ||
                    selectedIndex == pagerState.currentPage
                ) {
                    return@LaunchedEffect
                }
                programmaticTarget.value = selectedIndex
                try {
                    pagerState.scrollToPage(selectedIndex)
                } finally {
                    if (programmaticTarget.value == selectedIndex) {
                        programmaticTarget.value = null
                    }
                }
            }
            // Pager -> selection: driven by currentPage rather than settledPage. settledPage stays
            // on the previous image for the entire spring settle tail and can lag or freeze on iOS
            // (see TabPager), which left Edit opening the first image after swiping to the second.
            val currentPage = pagerState.currentPage
            SideEffect {
                if (hasPageSize && programmaticTarget.value == null && currentPage in 0 until pagerState.pageCount) {
                    currentOnVisibleIndexChange?.invoke(currentPage)
                }
            }
            LaunchedEffect(pagerState, currentPage, hasPageSize) {
                val pending = programmaticTarget.value
                if (pending != null) {
                    if (currentPage == pending) programmaticTarget.value = null
                    return@LaunchedEffect
                }
                if (!hasPageSize) return@LaunchedEffect
                if (currentPage != currentSelectedIndex && currentPage in 0 until pagerState.pageCount) {
                    currentOnIndexChange(currentPage)
                }
            }
            HorizontalPager(
                state = pagerState,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .raftBackSwipePaging(pagerState),
                // Driven by raftBackSwipePaging: the pager's own drag would consume the iOS back swipe.
                userScrollEnabled = false,
                beyondViewportPageCount = 1
            ) { page ->
                val selected = page == selectedIndex
                val shown = if (selected) payload else pagePayload(page)
                if (shown != null) {
                    RaftFilePreviewImageGalleryPage(
                        pagePayload = shown,
                        selected = selected,
                        inPager = true,
                        dismissState = dismissState,
                        dismissScope = dismissScope,
                        onSwipeDismiss = onSwipeDismiss,
                        pageContent = pageContent
                    )
                }
            }
        } else {
            RaftFilePreviewImageGalleryPage(
                pagePayload = payload,
                selected = true,
                inPager = false,
                dismissState = dismissState,
                dismissScope = dismissScope,
                onSwipeDismiss = onSwipeDismiss,
                pageContent = pageContent
            )
        }
        if (progressLabel != null) {
            RaftBadge(
                text = progressLabel,
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .graphicsLayer { alpha = dismissState.backgroundAlpha }
                        .padding(top = 12.dp, end = 12.dp),
            )
        }
    }
}

/** One page of the image viewer, with its own zoom (keyed by image identity) and the dismiss drag. */
@Composable
private fun RaftFilePreviewImageGalleryPage(
    pagePayload: RaftFilePreviewPayload,
    selected: Boolean,
    inPager: Boolean,
    dismissState: RaftImageSwipeDismissState,
    dismissScope: CoroutineScope,
    onSwipeDismiss: (() -> Unit)?,
    pageContent: @Composable (pagePayload: RaftFilePreviewPayload, selected: Boolean, zoomState: RaftZoomableImageState) -> Unit
) {
    // Keyed by identity, not URL: the full-size image replacing the thumbnail keeps the zoom.
    val zoomState =
        remember(pagePayload.raftFilePreviewImageZoomIdentity(), inPager) {
            RaftZoomableImageState(handsOffAtHorizontalEdge = inPager)
        }
    // A page that is no longer the selected image (swiped away) goes back to 1x.
    LaunchedEffect(zoomState, selected) {
        if (!selected) zoomState.reset()
    }
    val dismissible = selected && onSwipeDismiss != null && pagePayload.raftFilePreviewShowsImage()
    val currentOnSwipeDismiss by rememberUpdatedState(onSwipeDismiss)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .then(
                    if (dismissible) {
                        Modifier
                            .raftImageSwipeDismiss(
                                state = dismissState,
                                zoomState = zoomState,
                                scope = dismissScope,
                                onDismiss = { currentOnSwipeDismiss?.invoke() }
                            )
                            .raftImageSwipeDismissLayer(dismissState)
                    } else {
                        Modifier
                    }
                )
    ) {
        pageContent(pagePayload, selected, zoomState)
    }
}

/**
 * Keeps tiny invisible painters for immediate gallery neighbours (`currentIndex - 1` /
 * `currentIndex + 1`) bounded to [maxDecodeEdgePx] so swiping to an adjacent photo hits Coil's
 * memory cache. The visible page (`currentIndex`) is excluded because [RaftFilePreviewImagePanel]
 * already renders and decodes it (#wg-mobile-feedback:#269).
 */
@Composable
private fun RaftFilePreviewImageGalleryCacheKeepAlive(
    entries: List<Pair<String, String?>>,
    maxDecodeEdgePx: Int? = null,
    modifier: Modifier = Modifier
) {
    if (entries.isEmpty()) return
    Box(
        modifier =
            modifier
                .size(1.dp)
                .alpha(0f)
                .clipToBounds()
    ) {
        entries.forEach { (source, cacheKey) ->
            key(source, cacheKey) {
                RaftCachedImage(
                    source = source,
                    contentDescription = null,
                    cacheKey = cacheKey,
                    maxDecodeEdgePx = maxDecodeEdgePx,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

internal fun RaftFilePreviewPayload.previewIconName(): RaftLucideIconName =
    when (kind) {
        "markdown", "text" -> RaftLucideIconName.FileText
        "image" -> RaftLucideIconName.Image
        "video" -> RaftLucideIconName.Film
        RaftFilePreviewPdfKind -> RaftLucideIconName.FileText
        "error" -> RaftLucideIconName.TriangleAlert
        else -> raftFilePreviewFileIconName(this)
    }

/** Draws the file preview video/audio surface: platform player in production, fakeable in UI tests. */
internal typealias RaftFilePreviewVideoPlayerSlot =
    @Composable (
        source: String,
        playControl: VideoPlayControl,
        seekRequest: RaftFilePreviewVideoSeekRequest?,
        onPlayStateChanged: (PlayState) -> Unit,
        onPlayTimeChanged: (currentMs: Int, totalMs: Int) -> Unit,
        onFirstFrame: () -> Unit,
        modifier: Modifier
    ) -> Unit

internal val LocalRaftFilePreviewVideoPlayer =
    staticCompositionLocalOf<RaftFilePreviewVideoPlayerSlot> {
        { source, playControl, seekRequest, onPlayStateChanged, onPlayTimeChanged, onFirstFrame, modifier ->
            RaftFilePreviewKuiklyVideo(
                source = source,
                playControl = playControl,
                seekRequest = seekRequest,
                onPlayStateChanged = onPlayStateChanged,
                onPlayTimeChanged = onPlayTimeChanged,
                onFirstFrame = onFirstFrame,
                modifier = modifier
            )
        }
    }

private const val FILE_PREVIEW_HANDOFF_PREPLAY_NUDGE_MS = 40

/** Non-snapshot tracker for source upgrades and one-shot handoff application within a video preview session. */
private class RaftFilePreviewVideoSourceTracker(
    var previousSource: String,
    var handoffApplied: Boolean = false,
)

@Composable
internal fun RaftFilePreviewVideoPanel(
    source: String,
    name: String,
    meta: String,
    fallbackMessage: String,
    audioOnly: Boolean = false,
    videoComments: RaftFilePreviewVideoComments? = null,
    engine: RaftVideoPlaybackEngine = RaftVideoPlaybackEngine.Platform,
    playbackIdentityKey: String = source,
    handoffAttachmentId: String? = null,
    /** VLC could not open [source] ([raftVideoFallbackEngineOpenFailed]). */
    onOpenFailed: (source: String) -> Unit = {},
    /** A local `file://` / `content://` source failed before playing; caller falls back to remote URL. */
    onLocalSourceFailed: (source: String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val handoffCoordinator = LocalRaftInlineVideoHandoff.current
    val initialHandoff =
        remember(playbackIdentityKey, handoffAttachmentId, audioOnly, handoffCoordinator) {
            if (!audioOnly && !handoffAttachmentId.isNullOrBlank()) {
                handoffCoordinator.takeHandoff(handoffAttachmentId)
            } else {
                null
            }
        }
    val sourceTracker = remember(playbackIdentityKey) { RaftFilePreviewVideoSourceTracker(previousSource = source) }
    var lastObservedPositionMs by remember(playbackIdentityKey) { mutableStateOf(initialHandoff?.positionMs ?: 0) }
    var wasPlayingBeforeUpgrade by remember(playbackIdentityKey) { mutableStateOf(initialHandoff?.wasPlaying == true) }
    val currentHandoffCoordinator by rememberUpdatedState(handoffCoordinator)
    DisposableEffect(playbackIdentityKey, initialHandoff) {
        onDispose {
            if (initialHandoff != null) {
                currentHandoffCoordinator.returnToInline(
                    attachmentId = initialHandoff.attachmentId,
                    positionMs = lastObservedPositionMs,
                )
            }
        }
    }
    val upgradedToLocal =
        sourceTracker.previousSource != source &&
            !sourceTracker.previousSource.isLocalAttachmentPlaybackUri() &&
            source.isLocalAttachmentPlaybackUri()
    val applyHandoffNow = !sourceTracker.handoffApplied && source.isNotBlank() && initialHandoff != null
    val initialResumeTimeMs =
        when {
            upgradedToLocal && lastObservedPositionMs > 0 -> lastObservedPositionMs
            applyHandoffNow -> initialHandoff.positionMs
            else -> 0
        }
    val autoPlayNow =
        when {
            upgradedToLocal -> wasPlayingBeforeUpgrade
            applyHandoffNow -> initialHandoff.wasPlaying
            else -> false
        }
    if (applyHandoffNow) {
        sourceTracker.handoffApplied = true
    }
    if (sourceTracker.previousSource != source) {
        sourceTracker.previousSource = source
    }
    var awaitingInitialHandoffSeek by remember(source) {
        mutableStateOf(initialResumeTimeMs > FILE_PREVIEW_HANDOFF_PREPLAY_NUDGE_MS)
    }
    var playControl by remember(source) {
        mutableStateOf(if (autoPlayNow) VideoPlayControl.PLAY else VideoPlayControl.PREPLAY)
    }
    var playState by remember(source) { mutableStateOf(PlayState.NONE) }
    var everPlayed by remember(source) { mutableStateOf(false) }
    val currentOnOpenFailed by rememberUpdatedState(onOpenFailed)
    val currentOnLocalSourceFailed by rememberUpdatedState(onLocalSourceFailed)
    LaunchedEffect(source, engine, playState, everPlayed) {
        if (source.isLocalAttachmentPlaybackUri() && playState == PlayState.ERROR && !everPlayed) {
            currentOnLocalSourceFailed(source)
        } else if (raftVideoFallbackEngineOpenFailed(engine, playState, everPlayed)) {
            currentOnOpenFailed(source)
        }
    }
    var firstFrameVisible by remember(source) { mutableStateOf(false) }
    var currentTimeMs by remember(source) { mutableStateOf(initialResumeTimeMs) }
    var totalTimeMs by remember(source) { mutableStateOf(0) }
    var seekRequest by remember(source) {
        mutableStateOf(
            if (initialResumeTimeMs > 0) RaftFilePreviewVideoSeekRequest(id = 1, timeMs = initialResumeTimeMs) else null
        )
    }
    val canPlay = source.isNotBlank()
    val isPlaying = playState == PlayState.PLAYING
    val nativeController =
        raftFilePreviewVideoUsesNativeController(
            audioOnly = audioOnly,
            platformNativeController = raftPlatformUsesNativeVideoController(),
            platformPlaysAudioOnly = raftPlatformPlaysAudioOnlyMedia()
        )
    if (videoComments != null) {
        RaftFilePreviewVideoCommentEffects(
            videoComments = videoComments,
            source = source,
            playState = playState,
            currentTimeMs = currentTimeMs,
            onJump = { timeMs ->
                // web seek coalescer: pause, then seek; a jump never starts playback.
                awaitingInitialHandoffSeek = false
                playControl = VideoPlayControl.PAUSE
                currentTimeMs = timeMs
                lastObservedPositionMs = timeMs
                seekRequest = seekRequest.nextVideoSeekRequest(timeMs)
            }
        )
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF000000)) // raft-color: video viewer is black in both modes
            .padding(RaftAppSpacing.Md),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .heightIn(max = 420.dp)
                    .background(Color(0xFF000000)), // raft-color: video viewer is black in both modes
            contentAlignment = Alignment.Center
        ) {
            if (canPlay) {
                CompositionLocalProvider(
                    LocalRaftVideoPlayerRole provides RaftMediaPlayerRole.FilePreview,
                    LocalRaftVideoPlayerAudioOnly provides audioOnly,
                    LocalRaftVideoPlaybackEngine provides engine
                ) {
                    LocalRaftFilePreviewVideoPlayer.current(
                        source,
                        playControl,
                        seekRequest,
                        { state ->
                            val previousState = playState
                            playState = state
                            if (state == PlayState.PLAYING) {
                                everPlayed = true
                                wasPlayingBeforeUpgrade = true
                            } else if (state == PlayState.PAUSED || state == PlayState.PLAY_END) {
                                wasPlayingBeforeUpgrade = false
                            }
                            if (state == PlayState.PLAY_END) {
                                awaitingInitialHandoffSeek = false
                            }
                            // Mirror active playback transitions into playControl so a later PAUSE
                            // (comment jump) or PLAY (resuming after another player paused this
                            // one) is always a distinct transition, without turning initial PREPLAY
                            // or pre-playback PAUSED callbacks into unwanted PAUSE commands.
                            if (state == PlayState.PLAYING) {
                                playControl = raftVideoCommentMirroredPlayControl(playControl, state)
                            } else if (
                                state == PlayState.PAUSED &&
                                    playControl == VideoPlayControl.PLAY &&
                                    (previousState == PlayState.PLAYING || previousState == PlayState.BUFFERING)
                            ) {
                                playControl = raftVideoCommentMirroredPlayControl(playControl, state)
                            } else if (state == PlayState.PLAY_END && playControl == VideoPlayControl.PLAY && !nativeController) {
                                playControl = VideoPlayControl.PAUSE
                            }
                        },
                        { current, total ->
                            val (safeCurrent, safeTotal) =
                                raftVideoProgressForUi(
                                    currentMs = current,
                                    durationMs = total,
                                    terminal = playState == PlayState.PLAY_END,
                                )
                            totalTimeMs = safeTotal
                            if (!awaitingInitialHandoffSeek || safeCurrent > FILE_PREVIEW_HANDOFF_PREPLAY_NUDGE_MS) {
                                if (awaitingInitialHandoffSeek && safeCurrent > FILE_PREVIEW_HANDOFF_PREPLAY_NUDGE_MS) {
                                    awaitingInitialHandoffSeek = false
                                }
                                currentTimeMs = safeCurrent
                                lastObservedPositionMs = safeCurrent
                            }
                        },
                        {
                            firstFrameVisible = true
                        },
                        Modifier.fillMaxSize()
                    )
                }
            }
            if (!canPlay) {
                RaftFilePreviewVideoOverlayText(
                    iconName = RaftLucideIconName.TriangleAlert,
                    title = fallbackMessage.ifBlank { stringResource(Res.string.file_preview_error_load_media) },
                    detail = name.ifBlank { meta }
                )
            } else if (audioOnly && !nativeController) {
                // Audio sources render no frames — keep a persistent music
                // visual over the surface instead of a black box (task #556).
                // With the native controller the card is dropped entirely
                // (task #15): its play/seek cluster owns the surface and the
                // page header already shows the file name and meta.
                RaftFilePreviewVideoOverlayText(
                    iconName = RaftLucideIconName.FileMusic,
                    title = name.ifBlank { stringResource(Res.string.file_preview_audio) },
                    detail = meta
                )
            } else if (!nativeController && !firstFrameVisible && !isPlaying) {
                RaftFilePreviewVideoOverlayText(
                    iconName = RaftLucideIconName.Play,
                    title = name.ifBlank { stringResource(Res.string.file_preview_video) },
                    detail = meta
                )
            }
            if (!nativeController) {
                RaftFilePreviewVideoControls(
                    isPlaying = isPlaying,
                    canPlay = canPlay,
                    currentTimeMs = currentTimeMs,
                    totalTimeMs = totalTimeMs,
                    playState = playState,
                    onTogglePlay = {
                        playControl = if (isPlaying) VideoPlayControl.PAUSE else VideoPlayControl.PLAY
                    },
                    onSeek = { seekTimeMs ->
                        val nextTime = seekTimeMs.coerceIn(0, totalTimeMs.coerceAtLeast(0))
                        awaitingInitialHandoffSeek = false
                        currentTimeMs = nextTime
                        lastObservedPositionMs = nextTime
                        if (playState == PlayState.PLAY_END) {
                            playState = PlayState.PAUSED
                        }
                        seekRequest = RaftFilePreviewVideoSeekRequest(
                            id = (seekRequest?.id ?: 0) + 1,
                            timeMs = nextTime
                        )
                    },
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
        if (
            videoComments != null &&
            raftVideoCommentCanAddPausedTimestamp(
                commentMode = videoComments.commentMode,
                playState = playState,
                currentTimeMs = currentTimeMs,
                hasTimestampAnchor = videoComments.hasTimestampAnchor
            )
        ) {
            RaftFilePreviewVideoAddTimestampButton(
                currentTimeMs = currentTimeMs,
                onClick = { raftVideoCommentAnchorSeconds(currentTimeMs)?.let(videoComments.onAttachTimestamp) },
                modifier = Modifier.padding(top = RaftAppSpacing.Md)
            )
        }
    }
}

@Composable
private fun RaftFilePreviewVideoControls(
    isPlaying: Boolean,
    canPlay: Boolean,
    currentTimeMs: Int,
    totalTimeMs: Int,
    playState: PlayState,
    onTogglePlay: () -> Unit,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .background(Color(0xDD000000)) // raft-color: video scrim
                .border(RaftAppStroke.Thin, RaftColor.StickerPaper)
                .padding(horizontal = RaftAppSpacing.Sm, vertical = RaftAppSpacing.Xs),
        verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Xs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RaftIconButton(
                onClick = { if (canPlay) onTogglePlay() },
                tooltip = stringResource(if (isPlaying) Res.string.common_pause else Res.string.common_play),
                variant = RaftButtonVariant.Ghost,
                size = RaftIconButtonSize.Md,
                enabled = canPlay
            ) {
                RaftSlotIcon(if (isPlaying) RaftLucideIconName.Pause else RaftLucideIconName.Play)
            }
            Text(
                text = raftFilePreviewLocalizedVideoTimeLabel(currentTimeMs, totalTimeMs, playState),
                style = RaftType.Caption.withRaftFontWeight(FontWeight.Bold),
                color = RaftColor.StickerPaper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        RaftFilePreviewVideoProgressBar(
            progressPercent = raftFilePreviewVideoProgressPercent(currentTimeMs, totalTimeMs),
            totalTimeMs = totalTimeMs,
            onSeek = onSeek.takeIf { canPlay && totalTimeMs > 0 }
        )
    }
}

@Composable
private fun RaftFilePreviewVideoProgressBar(
    progressPercent: Int?,
    totalTimeMs: Int,
    onSeek: ((Int) -> Unit)? = null
) {
    val percent = progressPercent?.coerceIn(0, 100)
    var widthPx by remember { mutableStateOf(0f) }
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(18.dp)
                .onGloballyPositioned { coordinates ->
                    widthPx = coordinates.size.width.toFloat()
                }
                .then(
                    if (onSeek != null) {
                        Modifier.pointerInput(totalTimeMs, onSeek, widthPx) {
                            // raw-click: seek bar, a tap seeks to the point; not a control
                            detectTapGestures(
                                onTap = { offset ->
                                    val target = raftFilePreviewVideoSeekTimeFromTap(
                                        tapX = offset.x,
                                        widthPx = widthPx,
                                        totalTimeMs = totalTimeMs
                                    )
                                    if (target != null) {
                                        onSeek.invoke(target)
                                    }
                                }
                            )
                        }
                    } else {
                        Modifier
                    }
                ),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .background(Color(0x66000000)) // raft-color: video scrim
                    .border(RaftAppStroke.Thin, RaftColor.StickerPaper)
        ) {
            when (percent) {
                null -> {
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxSize()
                    )
                }
                else -> {
                    if (percent > 0) {
                        Box(
                            modifier =
                                Modifier
                                    .weight(percent.toFloat())
                                    .fillMaxSize()
                                    .background(RaftColor.AccentCyan)
                        )
                    }
                    if (percent < 100) {
                        Box(
                            modifier =
                                Modifier
                                    .weight((100 - percent).toFloat())
                                    .fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RaftFilePreviewVideoOverlayText(
    iconName: RaftLucideIconName,
    title: String,
    detail: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier =
            modifier
                .background(Color(0xCC000000)) // raft-color: video scrim
                .border(RaftAppStroke.Thin, RaftColor.StickerPaper)
                .padding(RaftAppSpacing.Md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Xs)
    ) {
        RaftLucideIcon(iconName, modifier = Modifier.size(34.dp), color = "#FFFFFFFF")
        Text(
            text = title,
            style = RaftType.Body.withRaftFontWeight(FontWeight.Bold),
            color = RaftColor.StickerPaper,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
        if (detail.isNotBlank()) {
            Text(
                text = detail,
                style = RaftType.Caption,
                color = RaftColor.StickerPaper,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun RaftFilePreviewKuiklyVideo(
    source: String,
    playControl: VideoPlayControl,
    seekRequest: RaftFilePreviewVideoSeekRequest?,
    onPlayStateChanged: (PlayState) -> Unit,
    onPlayTimeChanged: (Int, Int) -> Unit,
    onFirstFrame: () -> Unit,
    modifier: Modifier = Modifier
) {
    RaftVideoPlayer(
        source = source,
        playControl = playControl,
        seekRequestId = seekRequest?.id,
        seekTimeMs = seekRequest?.timeMs ?: 0,
        muted = false,
        rate = 1f,
        onPlayStateChanged = onPlayStateChanged,
        onPlayTimeChanged = onPlayTimeChanged,
        onFirstFrame = onFirstFrame,
        modifier = modifier
    )
}

internal data class RaftFilePreviewVideoStateTerms(
    val playing: String,
    val buffering: String,
    val paused: String,
    val ended: String,
    val playbackFailed: String,
    val ready: String
)

internal fun raftFilePreviewVideoTimeLabel(
    currentTimeMs: Int,
    totalTimeMs: Int,
    playState: PlayState,
    terms: RaftFilePreviewVideoStateTerms
): String {
    val stateLabel =
        when (playState) {
            PlayState.PLAYING -> terms.playing
            PlayState.BUFFERING -> terms.buffering
            PlayState.PAUSED -> terms.paused
            PlayState.PLAY_END -> terms.ended
            PlayState.ERROR -> terms.playbackFailed
            PlayState.NONE -> terms.ready
        }
    val current = currentTimeMs.raftFilePreviewVideoDurationLabel()
    val total = totalTimeMs.takeIf { it > 0 }?.raftFilePreviewVideoDurationLabel()
    return if (total == null) {
        "$stateLabel · $current"
    } else {
        "$stateLabel · $current / $total"
    }
}

@Composable
private fun raftFilePreviewLocalizedVideoTimeLabel(
    currentTimeMs: Int,
    totalTimeMs: Int,
    playState: PlayState
): String =
    raftFilePreviewVideoTimeLabel(
        currentTimeMs = currentTimeMs,
        totalTimeMs = totalTimeMs,
        playState = playState,
        terms =
            RaftFilePreviewVideoStateTerms(
                playing = stringResource(Res.string.file_preview_media_playing),
                buffering = stringResource(Res.string.file_preview_media_buffering),
                paused = stringResource(Res.string.file_preview_media_paused),
                ended = stringResource(Res.string.file_preview_media_ended),
                playbackFailed = stringResource(Res.string.file_preview_media_playback_failed),
                ready = stringResource(Res.string.file_preview_media_ready)
            )
    )

internal fun raftFilePreviewVideoProgressPercent(currentTimeMs: Int, totalTimeMs: Int): Int? {
    if (totalTimeMs <= 0) return null
    return ((currentTimeMs.coerceAtLeast(0).toFloat() / totalTimeMs.toFloat()) * 100f)
        .roundToInt()
        .coerceIn(0, 100)
}

internal fun raftFilePreviewVideoSeekTimeFromTap(tapX: Float, widthPx: Float, totalTimeMs: Int): Int? {
    if (widthPx <= 0f || totalTimeMs <= 0) return null
    return ((tapX.coerceIn(0f, widthPx) / widthPx) * totalTimeMs.toFloat())
        .roundToInt()
        .coerceIn(0, totalTimeMs)
}

private fun Int.raftFilePreviewVideoDurationLabel(): String {
    val totalSeconds = (coerceAtLeast(0) / 1000)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

internal fun RaftFilePreviewPayload.imageGalleryProgressLabel(): String? {
    val size = imageGallery.size
    if (size <= 1) return null
    val index = imageGalleryIndex.coerceIn(0, size - 1)
    return "${index + 1}/$size"
}

internal fun RaftFilePreviewPayload.canCompleteComposerImageSelection(): Boolean =
    if (imageGallery.isNotEmpty()) {
        imageGallery.all { image -> image.composerImageFileRef.isNotBlank() }
    } else {
        composerImageFileRef.isNotBlank()
    }

internal fun RaftFilePreviewPayload.showsComposerOriginalImageOption(): Boolean =
    composerImageOriginalOptionEnabled &&
        composerImageCanComplete &&
        composerImageActionId.isNotBlank()

internal fun RaftFilePreviewPayload.composerOriginalImageSelected(): Boolean =
    showsComposerOriginalImageOption() && !composerImageCompressAfterEdit

internal fun RaftFilePreviewPayload.withComposerOriginalImage(enabled: Boolean): RaftFilePreviewPayload =
    copy(composerImageCompressAfterEdit = !enabled)

/**
 * Returns whether at least one composer image still needs its final delivery representation.
 *
 * The source ref is deliberately not used as the completion signal: a picker ref may point at
 * an uncompressed source, and a PNG editor snapshot may need a JPEG pass.  Callers use this
 * predicate to start the asynchronous finalization workflow from the Done action; it must not be
 * used to disable that action (a pending item is exactly what Done has to finalize).
 */
internal fun RaftFilePreviewPayload.hasPendingComposerImageFinalization(): Boolean {
    if (!composerImageCanComplete) return false
    return if (imageGallery.isNotEmpty()) {
        imageGallery.any { image ->
            !image.composerImageEditCompleted ||
                (composerImageCompressAfterEdit && !image.composerImageCompressed)
        }
    } else {
        !composerImageEditCompleted ||
            (composerImageCompressAfterEdit && !composerImageCompressed)
    }
}

/** Alias with a noun-oriented name for call sites that describe a gallery workflow. */
internal fun RaftFilePreviewPayload.composerImageGalleryNeedsFinalization(): Boolean =
    hasPendingComposerImageFinalization()

internal fun RaftFilePreviewGalleryImage.isComposerImageFinalized(
    compressAfterEdit: Boolean
): Boolean =
    composerImageEditCompleted && (!compressAfterEdit || composerImageCompressed)

/**
 * Marks an existing source ref as the final representation without changing its ownership.  This
 * is used for the explicit "Original image" policy: the picker/editor ref is accepted as-is, but
 * its completion state is still recorded so a later Done tap cannot deliver it twice.
 */
internal fun RaftFilePreviewPayload.markComposerImageFinalized(
    compressed: Boolean
): RaftFilePreviewPayload {
    val currentIndex = imageGallery.takeIf { it.isNotEmpty() }?.let {
        imageGalleryIndex.coerceIn(0, it.lastIndex)
    }
    val updatedGallery =
        currentIndex?.let { index ->
            imageGallery.mapIndexed { itemIndex, image ->
                if (itemIndex == index) {
                    image.copy(
                        composerImageEditCompleted = true,
                        composerImageCompressed = compressed
                    )
                } else {
                    image
                }
            }
        } ?: imageGallery
    val selectedImage = currentIndex?.let(updatedGallery::get)
    return copy(
        composerImageEditCompleted = true,
        composerImageCompressed = compressed,
        imageGallery = updatedGallery,
        composerImageFileRef = selectedImage?.composerImageFileRef ?: composerImageFileRef,
        composerImageFileName = selectedImage?.name ?: composerImageFileName,
        composerImageMimeType = selectedImage?.mimeType ?: composerImageMimeType,
        composerImageSizeBytes = selectedImage?.composerImageSizeBytes ?: composerImageSizeBytes,
        composerImagePreviewUri =
            selectedImage?.composerImagePreviewUri?.ifBlank { selectedImage.thumbnailUrl.orEmpty() }
                ?: composerImagePreviewUri
    )
}

/** Mark one arbitrary gallery item final while preserving the current selection. */
internal fun RaftFilePreviewPayload.markComposerImageGalleryItemFinalized(
    index: Int,
    compressed: Boolean
): RaftFilePreviewPayload {
    if (index !in imageGallery.indices) return this
    val updatedGallery =
        imageGallery.mapIndexed { itemIndex, image ->
            if (itemIndex == index) {
                image.copy(
                    composerImageEditCompleted = true,
                    composerImageCompressed = compressed
                )
            } else {
                image
            }
        }
    val selectedIndex = imageGalleryIndex.coerceIn(0, imageGallery.lastIndex)
    val selectedImage = updatedGallery[selectedIndex]
    return copy(
        imageGallery = updatedGallery,
        composerImageEditCompleted = selectedImage.composerImageEditCompleted,
        composerImageCompressed = selectedImage.composerImageCompressed,
        composerImageFileRef = selectedImage.composerImageFileRef,
        composerImageFileName = selectedImage.name,
        composerImageMimeType = selectedImage.mimeType,
        composerImageSizeBytes = selectedImage.composerImageSizeBytes,
        composerImagePreviewUri = selectedImage.composerImagePreviewUri
    )
}

/** Convert an explicitly tracked gallery item back into a bridge-ready local file descriptor. */
internal fun RaftFilePreviewGalleryImage.toComposerImagePlatformFile(): PlatformFile =
    PlatformFile(
        id = attachmentId.ifBlank { composerImageFileRef.ifBlank { "composer-image" } },
        fileName = name.ifBlank { "image.png" },
        mimeType = mimeType.takeIf { it.isNotBlank() },
        sizeBytes = composerImageSizeBytes,
        previewUri = composerImagePreviewUri.ifBlank { thumbnailUrl.orEmpty() }
            .takeIf { it.isNotBlank() },
        fileRef = composerImageFileRef.takeIf { it.isNotBlank() },
        source = "composer_image_gallery"
    )

/** Convert a single-image payload into the same descriptor used by gallery finalization. */
internal fun RaftFilePreviewPayload.toComposerImagePlatformFile(): PlatformFile =
    PlatformFile(
        id = composerImageActionId.ifBlank { composerImageFileRef.ifBlank { "composer-image" } },
        fileName = composerImageFileName.ifBlank {
            composerImageFileRef.substringAfterLast('/').ifBlank { "image.png" }
        },
        mimeType = composerImageMimeType.ifBlank { externalMimeType }.takeIf { it.isNotBlank() },
        sizeBytes = composerImageSizeBytes,
        previewUri = composerImagePreviewUri.ifBlank { imageUrl.orEmpty() }
            .takeIf { it.isNotBlank() },
        fileRef = composerImageFileRef.takeIf { it.isNotBlank() },
        source = "composer_image_payload"
    )

/**
 * Applies one final editor/bypass result to the process-local payload.  The caller must have
 * already admitted the file through the native response parser when [compressed] is true.
 * Invalid/blank refs are rejected by returning the original payload unchanged.
 */
internal fun RaftFilePreviewPayload.withComposerImageFinalResult(
    file: PlatformFile,
    compressed: Boolean
): RaftFilePreviewPayload {
    val fileRef = file.fileRef?.trim()?.takeIf { it.isNotBlank() } ?: return this
    val mimeType =
        file.mimeType
            ?.trim()
            ?.substringBefore(';')
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: if (compressed) "image/jpeg" else RaftSnapshotMimeType
    if (compressed && mimeType != "image/jpeg") return this
    val currentIndex = imageGallery.takeIf { it.isNotEmpty() }?.let {
        imageGalleryIndex.coerceIn(0, it.lastIndex)
    }
    val currentImage = currentIndex?.let(imageGallery::get)
    val fallbackName =
        currentImage?.name
            .orEmpty()
            .ifBlank { currentComposerImageFileName() }
            .ifBlank { "image.png" }
    val fileName = file.fileName.trim().ifBlank {
        if (compressed) fallbackName.toJpegFileName() else fallbackName.toRaftSnapshotPngFileName()
    }
    val previewUri = file.previewUri?.trim()?.takeIf { it.isNotBlank() } ?: fileRef
    val sizeBytes = file.sizeBytes?.takeIf { it > 0L }
    val updatedGallery =
        currentIndex?.let { index ->
            imageGallery.mapIndexed { itemIndex, image ->
                if (itemIndex != index) {
                    image
                } else {
                    image.copy(
                        name = fileName,
                        mimeType = mimeType,
                        sizeLabel = sizeBytes?.takeIf { it > 0L }?.let { RaftFormat.bytes(it) }.orEmpty(),
                        thumbnailUrl = previewUri,
                        composerImageFileRef = fileRef,
                        composerImagePreviewUri = previewUri,
                        composerImageSizeBytes = sizeBytes,
                        composerImageOwnedTemporary = true,
                        composerImageEditCompleted = true,
                        composerImageCompressed = compressed
                    )
                }
            }
        } ?: imageGallery
    val ownedRefs =
        (composerImageOwnedTemporaryFileRefs + fileRef)
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
    return copy(
        name = fileName,
        imageUrl = previewUri,
        externalFileName = fileName,
        externalMimeType = mimeType,
        composerImageFileRef = fileRef,
        composerImageFileName = fileName,
        composerImageMimeType = mimeType,
        composerImageSizeBytes = sizeBytes,
        composerImagePreviewUri = previewUri,
        composerImageOwnedTemporaryFileRefs = ownedRefs,
        composerImageEditCompleted = true,
        composerImageCompressed = compressed,
        imageGallery = updatedGallery
    )
}

/** String-field convenience overload for native/event call sites. */
internal fun RaftFilePreviewPayload.withComposerImageFinalResult(
    fileRef: String,
    fileName: String,
    mimeType: String,
    previewUri: String? = fileRef,
    sizeBytes: Long? = null,
    compressed: Boolean = false
): RaftFilePreviewPayload =
    withComposerImageFinalResult(
        file =
            PlatformFile(
                id = "composer-final-${fileRef.hashCode().toUInt().toString(16)}",
                fileName = fileName,
                mimeType = mimeType,
                sizeBytes = sizeBytes,
                previewUri = previewUri,
                fileRef = fileRef,
                source = raftFilePreviewComposerImageEventSource(compressed)
            ),
        compressed = compressed
    )

/** Applies a result to an arbitrary gallery ordinal, preserving the selected index. */
internal fun RaftFilePreviewPayload.withComposerImageGalleryFinalResult(
    index: Int,
    file: PlatformFile,
    compressed: Boolean
): RaftFilePreviewPayload {
    if (imageGallery.isEmpty() || index !in imageGallery.indices) return this
    val fileRef = file.fileRef?.trim()?.takeIf { it.isNotBlank() } ?: return this
    val mimeType =
        file.mimeType
            ?.trim()
            ?.substringBefore(';')
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: if (compressed) "image/jpeg" else RaftSnapshotMimeType
    if (compressed && mimeType != "image/jpeg") return this
    val sourceImage = imageGallery[index]
    val fallbackName =
        sourceImage.name.ifBlank {
            if (compressed) "image.jpg" else "image.png"
        }
    val fileName = file.fileName.trim().ifBlank {
        if (compressed) fallbackName.toJpegFileName() else fallbackName.toRaftSnapshotPngFileName()
    }
    val previewUri = file.previewUri?.trim()?.takeIf { it.isNotBlank() } ?: fileRef
    val sizeBytes = file.sizeBytes?.takeIf { it > 0L }
    val updatedImage =
        sourceImage.copy(
            name = fileName,
            mimeType = mimeType,
            sizeLabel = sizeBytes?.takeIf { it > 0L }?.let { RaftFormat.bytes(it) }.orEmpty(),
            thumbnailUrl = previewUri,
            composerImageFileRef = fileRef,
            composerImagePreviewUri = previewUri,
            composerImageSizeBytes = sizeBytes,
            composerImageOwnedTemporary = true,
            composerImageEditCompleted = true,
            composerImageCompressed = compressed
        )
    val updatedGallery = imageGallery.toMutableList().also { it[index] = updatedImage }
    val nextOwnedRefs =
        (composerImageOwnedTemporaryFileRefs + fileRef)
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
    val selectedIndex = imageGalleryIndex.coerceIn(0, imageGallery.lastIndex)
    val selectedImage = updatedGallery[selectedIndex]
    return copy(
        name = selectedImage.name,
        imageUrl = selectedImage.composerImagePreviewUri.ifBlank { selectedImage.thumbnailUrl.orEmpty() }
            .takeIf { it.isNotBlank() },
        externalFileName = selectedImage.name,
        externalMimeType = selectedImage.mimeType,
        composerImageFileRef = selectedImage.composerImageFileRef,
        composerImageFileName = selectedImage.name,
        composerImageMimeType = selectedImage.mimeType,
        composerImageSizeBytes = selectedImage.composerImageSizeBytes,
        composerImagePreviewUri = selectedImage.composerImagePreviewUri,
        composerImageOwnedTemporaryFileRefs = nextOwnedRefs,
        composerImageEditCompleted = selectedImage.composerImageEditCompleted,
        composerImageCompressed = selectedImage.composerImageCompressed,
        imageGallery = updatedGallery
    )
}

internal fun RaftFilePreviewPayload.withComposerImageEditResult(fileRef: String): RaftFilePreviewPayload {
    val cleanRef = fileRef.trim().takeIf { it.isNotBlank() } ?: return this
    val editedFileName =
        imageGallery.getOrNull(imageGalleryIndex.coerceIn(0, imageGallery.lastIndex.coerceAtLeast(0)))?.name
            .orEmpty()
            .ifBlank { currentComposerImageFileName() }
            .toRaftSnapshotPngFileName()
    return withComposerImageFinalResult(
        file =
            PlatformFile(
                id = "composer-editor-${cleanRef.hashCode().toUInt().toString(16)}",
                fileName = editedFileName,
                mimeType = RaftSnapshotMimeType,
                previewUri = cleanRef,
                fileRef = cleanRef,
                source = RAFT_FILE_PREVIEW_IMAGE_EDITOR_SOURCE
            ),
        compressed = false
    )
}

private const val RaftSnapshotMimeType = "image/png"

private fun RaftFilePreviewPayload.currentComposerImageFileName(): String =
    composerImageFileName.ifBlank { externalFileName.ifBlank { name } }

private fun String.toRaftSnapshotPngFileName(): String {
    val leaf = substringAfterLast('/').substringAfterLast('\\').ifBlank { "image" }
    val stem = leaf.substringBeforeLast('.', missingDelimiterValue = leaf).ifBlank { "image" }
    return "$stem.png"
}

private fun String.toJpegFileName(): String {
    val leaf = substringAfterLast('/').substringAfterLast('\\').ifBlank { "image" }
    val stem = leaf.substringBeforeLast('.', missingDelimiterValue = leaf).ifBlank { "image" }
    return "$stem.jpg"
}

internal data class RaftFilePreviewImageGalleryResolutionState(
    val resolvedPayloadByAttachmentId: Map<String, RaftFilePreviewPayload> = emptyMap(),
    val inFlightAttachmentIds: List<String> = emptyList(),
    /** In-flight neighbour preloads (a subset of [inFlightAttachmentIds]); the shown image outranks them. */
    val preloadAttachmentIds: Set<String> = emptySet(),
    /**
     * Neighbours already preloaded once on this page. A failed or thumbnail-only preload is not
     * retried in the background (the image still resolves when shown); a preload cancelled for
     * the shown image is dropped from here so it can run again.
     */
    val preloadAttemptedAttachmentIds: Set<String> = emptySet()
) {
    /**
     * Starts resolving [payload]'s full-size URL, at most [RaftFilePreviewImageGalleryMaxInFlightRequests]
     * at a time. The shown image ([preload] false) takes a slot from the oldest preload first, then
     * from the oldest earlier image. A [preload] only takes a free slot: it never cancels anything
     * and waits (no request) while the slots are busy.
     */
    internal fun beginResolution(
        payload: RaftFilePreviewPayload,
        preload: Boolean = false
    ): RaftFilePreviewImageGalleryResolutionStart {
        val attachmentId = payload.attachmentId
        val unchanged =
            RaftFilePreviewImageGalleryResolutionStart(
                state = this,
                requestPayload = null,
                cancelAttachmentId = null
            )
        if (
            !payload.isPendingThreadImageGalleryResolution() ||
            attachmentId in resolvedPayloadByAttachmentId
        ) {
            return unchanged
        }
        if (attachmentId in inFlightAttachmentIds) {
            if (preload) return unchanged
            // Shown now: an in-flight preload of it is promoted (kept, not restarted).
            return RaftFilePreviewImageGalleryResolutionStart(
                state =
                    copy(
                        inFlightAttachmentIds = (inFlightAttachmentIds - attachmentId) + attachmentId,
                        preloadAttachmentIds = preloadAttachmentIds - attachmentId
                    ),
                requestPayload = null,
                cancelAttachmentId = null
            )
        }
        val full = inFlightAttachmentIds.size >= RaftFilePreviewImageGalleryMaxInFlightRequests
        if (full && preload) return unchanged
        val cancelAttachmentId =
            if (full) {
                inFlightAttachmentIds.firstOrNull { it in preloadAttachmentIds } ?: inFlightAttachmentIds.firstOrNull()
            } else {
                null
            }
        val nextInFlightAttachmentIds =
            (cancelAttachmentId?.let(inFlightAttachmentIds::minus) ?: inFlightAttachmentIds) + attachmentId
        val cancelledPreload = cancelAttachmentId?.takeIf { it in preloadAttachmentIds }
        val remainingPreloads = cancelledPreload?.let(preloadAttachmentIds::minus) ?: preloadAttachmentIds
        val attempted = cancelledPreload?.let(preloadAttemptedAttachmentIds::minus) ?: preloadAttemptedAttachmentIds
        return RaftFilePreviewImageGalleryResolutionStart(
            state =
                copy(
                    inFlightAttachmentIds = nextInFlightAttachmentIds,
                    preloadAttachmentIds = if (preload) remainingPreloads + attachmentId else remainingPreloads,
                    preloadAttemptedAttachmentIds = if (preload) attempted + attachmentId else attempted
                ),
            requestPayload = payload,
            cancelAttachmentId = cancelAttachmentId
        )
    }

    internal fun completeResolution(
        requestPayload: RaftFilePreviewPayload,
        resolvedPayload: RaftFilePreviewPayload
    ): RaftFilePreviewImageGalleryResolutionState {
        val attachmentId = requestPayload.attachmentId
        val nextResolvedPayloads =
            if (
                resolvedPayload.attachmentId == attachmentId &&
                resolvedPayload.isTerminalThreadImageGalleryPayload() &&
                resolvedPayload.hasResolvedRemoteImageComparedTo(requestPayload)
            ) {
                resolvedPayloadByAttachmentId + (attachmentId to resolvedPayload)
            } else {
                resolvedPayloadByAttachmentId
            }
        return copy(
            resolvedPayloadByAttachmentId = nextResolvedPayloads,
            inFlightAttachmentIds = inFlightAttachmentIds - attachmentId,
            preloadAttachmentIds = preloadAttachmentIds - attachmentId
        )
    }

    internal fun finishResolution(attachmentId: String): RaftFilePreviewImageGalleryResolutionState =
        copy(
            inFlightAttachmentIds = inFlightAttachmentIds - attachmentId,
            preloadAttachmentIds = preloadAttachmentIds - attachmentId
        )
}

/**
 * Request lane for resolving a gallery image's full-size URL: a neighbour [preload] is warmup work
 * (Background, behind every on-screen request); the shown image is what the user just tapped and is
 * waiting on (Foreground). On the Visible lane it queued behind a screen's worth of list and
 * image requests (Hands 43837e84: 9.5-20 s while Foreground calls took under 1 s).
 * Preloads still never cancel the shown image's request ([RaftFilePreviewImageGalleryResolutionState]).
 */
internal fun raftFilePreviewImageResolutionPriority(preload: Boolean): DataRequestPriority =
    if (preload) DataRequestPriority.Background else DataRequestPriority.Foreground

/**
 * Neighbour payloads whose full-size URL to resolve ahead of a swipe: next, then previous. Empty
 * until the shown image is resolved or its own request is in flight, so preloads never go first.
 */
internal fun RaftFilePreviewPayload.imageGalleryPreloadPayloads(
    state: RaftFilePreviewImageGalleryResolutionState
): List<RaftFilePreviewPayload> {
    if (imageGallery.size <= 1) return emptyList()
    if (isPendingThreadImageGalleryResolution() && attachmentId !in state.inFlightAttachmentIds) return emptyList()
    val currentIndex = imageGalleryIndex.coerceIn(0, imageGallery.lastIndex)
    return listOf(currentIndex + 1, currentIndex - 1)
        .filter(imageGallery.indices::contains)
        .mapNotNull { index -> withImageGalleryIndex(index, state.resolvedPayloadByAttachmentId) }
        .filter { neighbour ->
            neighbour.isPendingThreadImageGalleryResolution() &&
                neighbour.attachmentId != attachmentId &&
                neighbour.attachmentId !in state.inFlightAttachmentIds &&
                neighbour.attachmentId !in state.preloadAttemptedAttachmentIds
        }
}

internal data class RaftFilePreviewImageGalleryResolutionStart(
    val state: RaftFilePreviewImageGalleryResolutionState,
    val requestPayload: RaftFilePreviewPayload?,
    val cancelAttachmentId: String?
)

internal fun Map<String, Job>.ownsImageGalleryResolution(
    attachmentId: String,
    job: Job?
): Boolean =
    job != null && this[attachmentId] === job

private fun RaftFilePreviewPayload.isPendingThreadImageGalleryResolution(): Boolean =
    source == RaftFilePreviewSourceThreadAttachment &&
        attachmentId.isNotBlank() &&
        imageGallery.isNotEmpty() &&
        kind == "loading" &&
        requestedKind == "image"

private fun RaftFilePreviewPayload.isTerminalThreadImageGalleryPayload(): Boolean =
    source == RaftFilePreviewSourceThreadAttachment &&
        attachmentId.isNotBlank() &&
        imageGallery.isNotEmpty() &&
        kind != "loading" &&
        requestedKind == "image"

internal fun RaftFilePreviewPayload.withResolvedImageGalleryPayload(
    resolvedPayload: RaftFilePreviewPayload
): RaftFilePreviewPayload? {
    if (!isPendingThreadImageGalleryResolution()) return null
    if (attachmentId != resolvedPayload.attachmentId || !resolvedPayload.isTerminalThreadImageGalleryPayload()) return null
    return resolvedPayload.copy(
        imageGallery = imageGallery,
        imageGalleryIndex = imageGalleryIndex
    )
}

private fun RaftFilePreviewPayload.hasResolvedRemoteImageComparedTo(
    requestPayload: RaftFilePreviewPayload
): Boolean {
    if (imageFullLoadFailed || !error.isNullOrBlank()) return false
    val resolvedSource = imageUrl?.trim()?.takeIf { it.isNotBlank() } ?: return false
    val initialSource = requestPayload.imageUrl?.trim()?.takeIf { it.isNotBlank() }
    val inlinePlaceholder = requestPayload.currentInlinePlaceholderUrl()
    return resolvedSource != initialSource || (inlinePlaceholder != null && resolvedSource == inlinePlaceholder)
}

private fun RaftFilePreviewPayload.imageGalleryResolutionFailurePayload(): RaftFilePreviewPayload =
    copy(
        kind = "image",
        titleDesc = Res.string.file_preview_image.desc(),
        message = "",
        messageDesc =
            if (imageUrl.isNullOrBlank()) {
                Res.string.file_preview_error_image_unavailable.desc()
            } else {
                null
            },
        error = "image_preview_resolve_failed"
    )

internal fun RaftFilePreviewPayload.imageGalleryKeepAliveEntries(
    resolvedPayloadByAttachmentId: Map<String, RaftFilePreviewPayload> = emptyMap()
): List<Pair<String, String?>> {
    if (imageGallery.size <= 1) return emptyList()
    val currentIndex = imageGalleryIndex.coerceIn(0, imageGallery.lastIndex)
    // Skip currentIndex: RaftFilePreviewImagePanel already decodes and renders the visible page,
    // so keeping a hidden 1dp painter for it fires a duplicate concurrent decode (#269).
    val retainedIndices =
        (currentIndex - 1..currentIndex + 1)
            .filter { it in imageGallery.indices && it != currentIndex }
    val seen = LinkedHashSet<Pair<String, String?>>()
    retainedIndices.forEach { index ->
        val galleryImage = imageGallery[index]
        val rasterOnly = isRasterOnlyImagePreview(galleryImage.mimeType, galleryImage.name)
        val originalCacheKey = build.raft.app.image.raftAttachmentOriginalImageCacheKey(galleryImage.attachmentId)
        val rasterPreviewCacheKey = build.raft.app.image.raftAttachmentRasterPreviewImageCacheKey(galleryImage.attachmentId)
        val thumbnailCacheKey = build.raft.app.image.raftAttachmentThumbnailImageCacheKey(galleryImage.attachmentId)
        val thumb = galleryImage.thumbnailUrl?.trim()?.takeIf { it.isNotBlank() }
        thumb?.let { seen += it to null }
        val galleryRaster = galleryImage.rasterPreviewUrl?.trim()?.takeIf { it.isNotBlank() && it != thumb }
        galleryRaster?.let { seen += it to rasterPreviewCacheKey }
        galleryImage.inlineUrl
            ?.trim()
            ?.takeIf { it.isNotBlank() && it != thumb && it != galleryRaster }
            ?.let { url ->
                val key =
                    when {
                        !rasterOnly -> originalCacheKey
                        galleryImage.inlineUrlIsRasterPreview -> rasterPreviewCacheKey
                        else -> null
                    }
                seen += url to key
            }
        resolvedPayloadByAttachmentId[galleryImage.attachmentId]
            ?.takeUnless { it.imageFullLoadFailed || !it.error.isNullOrBlank() }
            ?.let { resolved ->
                val url = resolved.imageUrl?.trim()?.takeIf { it.isNotBlank() && it != thumb } ?: return@let
                val key =
                    when {
                        resolved.imageUrlIsRasterPreview -> rasterPreviewCacheKey
                        rasterOnly -> thumbnailCacheKey
                        else -> originalCacheKey
                    }
                seen += url to key
            }
    }
    return seen.sortedWith(compareBy<Pair<String, String?>>({ it.first }, { it.second.orEmpty() }))
}

internal fun RaftFilePreviewPayload.withImageGalleryIndex(
    index: Int,
    resolvedPayloadByAttachmentId: Map<String, RaftFilePreviewPayload> = emptyMap()
): RaftFilePreviewPayload? {
    if (imageGallery.isEmpty()) return null
    val nextIndex = index.coerceIn(0, imageGallery.lastIndex)
    val nextImage = imageGallery.getOrNull(nextIndex) ?: return null
    resolvedPayloadByAttachmentId[nextImage.attachmentId]?.let { resolvedPayload ->
        return resolvedPayload.copy(
            imageGallery = imageGallery,
            imageGalleryIndex = nextIndex
        )
    }
    return nextImage.toPreviewPayload(previous = this, imageGalleryIndex = nextIndex)
}

@Composable
internal fun RaftFilePreviewPayload.previewHeaderTitle(): String {
    val fallbackFile = stringResource(Res.string.file_preview_fallback_file)
    return raftFilePreviewHeaderTitle(
        fallbackFile = fallbackFile,
        localizedTitle = titleDesc.localized(),
    )
}

/** The file name the header's long press copies; null when the header shows a stand-in. */
@Composable
internal fun RaftFilePreviewPayload.previewHeaderCopyText(): String? {
    val fallbackFile = stringResource(Res.string.file_preview_fallback_file)
    return raftFilePreviewHeaderCopyText(fallbackFile)
}

internal fun RaftFilePreviewPayload.raftFilePreviewHeaderCopyText(fallbackFile: String): String? {
    if (name.isBlank() && path.isBlank() && externalFileName.isBlank() && title.isBlank()) return null
    return raftFilePreviewHeaderTitle(fallbackFile = fallbackFile, localizedTitle = "")
        .takeIf { it.isNotBlank() && it != fallbackFile }
}

internal fun RaftFilePreviewPayload.raftFilePreviewHeaderTitle(
    fallbackFile: String,
    localizedTitle: String,
): String {
    val titleSource =
        name
            .ifBlank { path }
            .ifBlank { externalFileName }
            .ifBlank { title }
            .ifBlank {
                if (source == RaftFilePreviewSourceThreadAttachment) fallbackFile else localizedTitle
            }
            .ifBlank { fallbackFile }
    return titleSource.raftFilePreviewFileName(fallbackFile)
}

@Composable
internal fun RaftFilePreviewPayload.previewHeaderSubtitle(): String? {
    val headerTitle = previewHeaderTitle()
    return raftFilePreviewVisibleSubtitle(headerTitle)
}

internal fun RaftFilePreviewPayload.raftFilePreviewVisibleSubtitle(headerTitle: String): String? =
    listOf(meta.withoutUserVisibleMimeType(), path, subtitle.withoutUserVisibleMimeType())
        .asSequence()
        .map { it.trim() }
        .firstOrNull { candidate ->
            candidate.isNotBlank() &&
                candidate != headerTitle &&
                candidate.raftFilePreviewFileName(fallback = "") != headerTitle &&
                !candidate.endsWith("preview", ignoreCase = true)
        }

internal fun String.withoutUserVisibleMimeType(): String =
    split('·')
        .asSequence()
        .map { it.trim() }
        .filterNot { it.isMimeTypePresentationSegment() }
        .filter { it.isNotBlank() }
        .joinToString(" · ")

private fun String.isMimeTypePresentationSegment(): Boolean {
    val normalized = substringBefore(';').trim().lowercase()
    val topLevel = normalized.substringBefore('/', missingDelimiterValue = "")
    if (topLevel !in RaftPresentationMimeTopLevels) return false
    val subtype = normalized.substringAfter('/', missingDelimiterValue = "")
    return subtype.isNotBlank() && subtype.none { it.isWhitespace() }
}

@Composable
private fun RaftFilePreviewPayload.localizedMessage(): String =
    message.ifBlank { messageDesc?.localized().orEmpty() }

internal fun raftFilePreviewVisibleErrorDetail(
    localizedMessage: String,
    fallbackMessage: String
): String =
    localizedMessage.takeIf { it.isNotBlank() }
        ?: fallbackMessage

private fun String.raftFilePreviewFileName(fallback: String): String {
    val normalized = trim().replace('\\', '/')
    return normalized.substringAfterLast('/').ifBlank { normalized.ifBlank { fallback } }
}

private fun RaftThreadAttachmentItem.toRaftFilePreviewGalleryImage(
    inlineUrl: String? = null,
): RaftFilePreviewGalleryImage =
    RaftFilePreviewGalleryImage(
        attachmentId = id,
        name = name,
        mimeType = mimeType,
        sizeLabel = sizeLabel,
        thumbnailUrl = thumbnailUrl,
        rasterPreviewUrl = rasterPreviewUrl?.trim()?.takeIf { it.isNotBlank() },
        inlineUrl = inlineUrl?.trim()?.takeIf { it.isNotBlank() },
    )

private fun RaftFilePreviewGalleryImage.toPreviewPayload(
    previous: RaftFilePreviewPayload,
    imageGalleryIndex: Int
): RaftFilePreviewPayload {
    val title = name
    val externalFileName = name.ifBlank { "attachment-${attachmentId.take(8)}" }
    val meta = sizeLabel
    if (previous.composerImageActionId.isNotBlank() && previous.composerImageCanComplete) {
        return previous.copy(
            kind = "image",
            requestedKind = "image",
            title = "",
            titleDesc = Res.string.file_preview_image.desc(),
            subtitle = title,
            name = title,
            path = title,
            meta = meta,
            imageUrl = composerImagePreviewUri.ifBlank { thumbnailUrl.orEmpty() }.takeIf { it.isNotBlank() },
            message = "",
            messageDesc = null,
            error = null,
            externalFileName = externalFileName,
            externalMimeType = mimeType,
            source = "",
            attachmentId = "",
            composerImageReplaceAttachmentId = composerImageReplaceAttachmentId,
            composerImageFileRef = composerImageFileRef,
            composerImageFileName = title,
            composerImageMimeType = mimeType,
            composerImageSizeBytes = composerImageSizeBytes,
            composerImagePreviewUri = composerImagePreviewUri.ifBlank { thumbnailUrl.orEmpty() },
            composerImageCompressAfterEdit = previous.composerImageCompressAfterEdit,
            composerImageEditCompleted = composerImageEditCompleted,
            composerImageCompressed = composerImageCompressed,
            imageGalleryIndex = imageGalleryIndex
        )
    }
    val rasterOnly = isRasterOnlyImagePreview(mimeType, name)
    val cleanRasterPreview = rasterPreviewUrl?.trim()?.takeIf { it.isNotBlank() }
    val resolvedInitialUrl =
        if (rasterOnly) {
            cleanRasterPreview
                ?: thumbnailUrl?.trim()?.takeIf { it.isNotBlank() }
                ?: inlineUrl?.trim()?.takeIf { it.isNotBlank() }
        } else {
            thumbnailUrl?.trim()?.takeIf { it.isNotBlank() } ?: inlineUrl?.trim()?.takeIf { it.isNotBlank() }
        }
    return previous.copy(
        kind = "loading",
        requestedKind = "image",
        title = "",
        titleDesc = Res.string.file_preview_image.desc(),
        subtitle = title,
        name = title,
        path = title,
        meta = meta,
        content = "",
        markdown = false,
        imageUrl = resolvedInitialUrl,
        inlinePlaceholderUrl = inlineUrl?.trim()?.takeIf { it.isNotBlank() },
        rasterPreviewUrl = cleanRasterPreview,
        imageUrlIsRasterPreview =
            rasterOnly &&
                (
                    (cleanRasterPreview != null && resolvedInitialUrl == cleanRasterPreview) ||
                        (inlineUrlIsRasterPreview && resolvedInitialUrl == inlineUrl?.trim())
                    ),
        forceRefreshImageUrl = false,
        message = "",
        messageDesc = Res.string.common_loading.desc(),
        error = null,
        externalUrl = null,
        videoUrl = null,
        externalFileName = externalFileName,
        externalMimeType = mimeType,
        source = RaftFilePreviewSourceThreadAttachment,
        attachmentId = attachmentId,
        imageGalleryIndex = imageGalleryIndex
    )
}

@Composable
internal fun RaftFilePreviewOverflowMenuButton(
    onOpenMenu: (RaftPopoverAnchor) -> Unit,
    modifier: Modifier = Modifier
) {
    val menuAnchor = remember { RaftLiveRootAnchorRef(identity = "file_preview_overflow") }
    RaftIconButton(
        onClick = {
            menuAnchor.resolve(RaftPopoverLocalPoint.BottomEnd)?.let(onOpenMenu)
        },
        tooltip = stringResource(Res.string.tab_more),
        modifier = modifier.raftCaptureLiveRootAnchor(menuAnchor),
        variant = RaftButtonVariant.Ghost,
        size = RaftIconButtonSize.Md
    ) {
        RaftSlotIcon(RaftLucideIconName.Ellipsis)
    }
}

private fun RaftWorkspaceFilePreview.Text.membersWorkspaceMetaLine(fallbackPath: String): String =
    listOfNotNull(
        sizeBytes?.let { RaftFormat.bytes(it) },
        modifiedAt?.takeIf { it.isNotBlank() }
    ).joinToString(" · ").ifBlank { path.ifBlank { fallbackPath } }

private fun RaftWorkspaceFilePreview.Image.membersWorkspaceMetaLine(fallbackPath: String): String =
    listOfNotNull(
        sizeBytes?.let { RaftFormat.bytes(it) },
        modifiedAt?.takeIf { it.isNotBlank() }
    ).joinToString(" · ").ifBlank { path.ifBlank { fallbackPath } }

private fun RaftWorkspaceFilePreview.Unsupported.membersWorkspaceMetaLine(fallbackPath: String): String =
    listOfNotNull(
        sizeBytes?.let { RaftFormat.bytes(it) },
        modifiedAt?.takeIf { it.isNotBlank() }
    ).joinToString(" · ").ifBlank { path.ifBlank { fallbackPath } }

private val RaftPresentationMimeTopLevels =
    setOf("application", "audio", "chemical", "example", "font", "image", "message", "model", "multipart", "text", "video")

internal data class RaftFilePreviewDownloadStatusTerms(
    val downloading: String,
    val paused: String,
    val saving: String
)

internal data class RaftAttachmentOpenResultTerms(
    val downloadStopped: String,
    val unableToDownloadAttachment: String,
    val noAppCanOpenFile: String,
    val storageUnavailable: String,
    val downloadFailed: String,
    val unableToOpenAttachment: String
)

internal fun raftAttachmentOpenResultMessage(
    status: String,
    terms: RaftAttachmentOpenResultTerms
): String? =
    // Native messages are diagnostic-only: shared semantic status owns user-visible copy.
    when (status) {
        "opened", "" -> null
        "save_cancelled", "install_permission_required", "install_via_files" -> null
        "cancelled" -> terms.downloadStopped
        "missing" -> terms.unableToDownloadAttachment
        "no_app" -> terms.noAppCanOpenFile
        "storage_failed" -> terms.storageUnavailable
        "download_failed" -> terms.downloadFailed
        else -> terms.unableToOpenAttachment
    }

/** Where a save puts the attachment: Downloads (or the platform's save sheet), Photos, or a Files export. */
internal enum class RaftAttachmentSaveDestination { Downloads, Photos, FilesExport }

/** What a failed attachment save tells the user; one catalog string each ([messageRes]). */
internal data class RaftFilePreviewSaveOutcome(
    val errorMessage: String,
    val traceId: String? = null,
    val retryable: Boolean = false,
    val suppressToast: Boolean = false,
)

internal fun raftFilePreviewSaveFailureOutcome(
    failure: RaftAttachmentSaveFailure,
    fileName: String,
    namedDownloadFailedTemplate: String,
    fallbackMessage: String,
    traceId: String?,
    handledByDownloadCenter: Boolean,
    hasDesktopDownloadBar: Boolean,
): RaftFilePreviewSaveOutcome {
    val isDownloadFailure =
        failure == RaftAttachmentSaveFailure.DownloadFailed ||
            failure == RaftAttachmentSaveFailure.UnableToDownload
    val message =
        if (isDownloadFailure) {
            build.raft.app.thread.raftAttachmentDownloadFailedMessage(
                template = namedDownloadFailedTemplate,
                placeholder = RaftSavedToFolderPlaceholder,
                fileName = fileName,
                fallback = fallbackMessage,
            )
        } else {
            fallbackMessage
        }
    return RaftFilePreviewSaveOutcome(
        errorMessage = message,
        traceId = traceId,
        retryable = isDownloadFailure,
        suppressToast = hasDesktopDownloadBar && handledByDownloadCenter,
    )
}

internal enum class RaftAttachmentSaveFailure(val messageRes: StringResource) {
    DownloadFailed(Res.string.file_preview_download_failed),
    StorageUnavailable(Res.string.file_preview_error_storage_unavailable),
    UnableToDownload(Res.string.file_preview_error_download_attachment),
    FilesExportFailed(Res.string.file_preview_export_failed),
    PhotosPermissionDenied(Res.string.thread_image_preview_photos_permission_denied),
    PhotosPermissionRestricted(Res.string.thread_image_preview_photos_permission_restricted),
    PhotosUnsupportedImage(Res.string.thread_image_preview_photos_unsupported),
    PhotosSaveFailed(Res.string.thread_image_preview_photos_save_failed),
}

/**
 * The failure a host save result reports, by its status word only, or null when the save did not
 * fail ("saved" / "exported" / "cancelled"). The host's `message` is the platform's own English
 * ("Unable to create Downloads file", "Another file save is already active") and goes to the log,
 * never to the user.
 */
internal fun raftAttachmentSaveFailure(
    status: String,
    destination: RaftAttachmentSaveDestination,
): RaftAttachmentSaveFailure? =
    when (status) {
        "saved", "exported", "cancelled" -> null
        "download_failed" -> RaftAttachmentSaveFailure.DownloadFailed
        "storage_failed" ->
            when (destination) {
                RaftAttachmentSaveDestination.Downloads -> RaftAttachmentSaveFailure.StorageUnavailable
                RaftAttachmentSaveDestination.Photos -> RaftAttachmentSaveFailure.PhotosSaveFailed
                RaftAttachmentSaveDestination.FilesExport -> RaftAttachmentSaveFailure.FilesExportFailed
            }
        "permission_denied" -> RaftAttachmentSaveFailure.PhotosPermissionDenied
        "permission_restricted" -> RaftAttachmentSaveFailure.PhotosPermissionRestricted
        "unsupported_image" -> RaftAttachmentSaveFailure.PhotosUnsupportedImage
        "photos_failed" -> RaftAttachmentSaveFailure.PhotosSaveFailed
        else ->
            when (destination) {
                RaftAttachmentSaveDestination.Downloads -> RaftAttachmentSaveFailure.UnableToDownload
                RaftAttachmentSaveDestination.Photos -> RaftAttachmentSaveFailure.PhotosSaveFailed
                RaftAttachmentSaveDestination.FilesExport -> RaftAttachmentSaveFailure.FilesExportFailed
            }
    }

/**
 * A host's free-text failure message for a log line: one line, URLs dropped, bounded. The message
 * is the platform's own words, kept for diagnosis since the user only sees catalog copy.
 */
internal fun raftAttachmentHostMessageForLog(message: String?): String =
    message
        ?.replace(RaftAttachmentLogUrl, "<url>")
        ?.replace(Regex("\\s+"), " ")
        ?.trim()
        ?.take(160)
        ?.ifBlank { null }
        ?: "none"

private val RaftAttachmentLogUrl = Regex("[a-zA-Z][a-zA-Z0-9+.-]*://\\S+")

internal fun raftAttachmentOpenDiagnosticStatus(status: String?): String {
    val normalized = status?.trim()?.lowercase().orEmpty()
    return when (normalized) {
        "opened", "cancelled", "missing", "no_app", "storage_failed", "download_failed", "failed",
        "install_permission_required", "install_via_files", "install_unsupported" -> normalized
        "" -> "none"
        else -> "other"
    }
}

/**
 * The host's failure category (e.g. `http_status`, `storage_prepare`) for diagnostics. Only a short
 * identifier is logged; anything else (free text, URLs) collapses to `other`.
 */
internal fun raftAttachmentOpenDiagnosticErrorKind(errorKind: String?): String {
    val normalized = errorKind?.trim()?.lowercase().orEmpty()
    return when {
        normalized.isEmpty() -> "none"
        normalized.length <= 40 && normalized.all { it in 'a'..'z' || it in '0'..'9' || it == '_' } -> normalized
        else -> "other"
    }
}

internal fun raftFilePreviewExternalOpenRejectionReason(
    canOpenWith: Boolean,
    exportInProgress: Boolean,
    downloadStatus: String,
    hasOwner: Boolean,
    hasPolicy: Boolean
): String? =
    when {
        !canOpenWith -> "unsupported"
        exportInProgress -> "export_busy"
        !raftFilePreviewCanStartExternalOperation(downloadStatus) -> "operation_busy"
        !hasOwner -> "owner_missing"
        !hasPolicy -> "state_checking"
        else -> null
    }

internal fun traceRaftFilePreviewExternalOpenAdmission(
    rejectionReason: String?,
    policy: RaftFilePreviewExternalOpenPolicy?,
    trace: (String) -> Unit
): Boolean {
    if (rejectionReason != null) {
        trace("file_preview_open stage=rejected reason=$rejectionReason")
        return false
    }
    val admittedPolicy = policy ?: return false
    trace(
        "file_preview_open stage=admitted " +
            "committedRequired=${admittedPolicy.requirePublicDownload} trackProgress=${admittedPolicy.trackProgress}"
    )
    return true
}

internal sealed interface RaftFilePreviewExternalOpenTraceResult<out T> {
    data object UrlResolutionFailed : RaftFilePreviewExternalOpenTraceResult<Nothing>

    data class HostTerminal<T>(val result: T) : RaftFilePreviewExternalOpenTraceResult<T>
}

internal suspend fun <T> runRaftFilePreviewExternalOpenTraceFlow(
    policy: RaftFilePreviewExternalOpenPolicy,
    resolveUrl: suspend () -> String?,
    onUrlResolved: suspend (String) -> Unit,
    openHost: suspend (String) -> T,
    statusOf: (T) -> String?,
    errorKindOf: (T) -> String? = { null },
    trace: (String) -> Unit
): RaftFilePreviewExternalOpenTraceResult<T> {
    val resolvedUrl = resolveUrl()
    val url =
        if (policy.requirePublicDownload) {
            // A committed public copy is identity/journal driven. Its host must receive the
            // request even when the remote URL is absent so it can resolve the offline copy.
            resolvedUrl.orEmpty()
        } else {
            resolvedUrl?.takeIf { it.isNotBlank() }
        }
    if (url == null) {
        trace(
            "file_preview_open stage=url_resolution_failed " +
                "committedRequired=${policy.requirePublicDownload} trackProgress=${policy.trackProgress}"
        )
        return RaftFilePreviewExternalOpenTraceResult.UrlResolutionFailed
    }
    onUrlResolved(url)
    trace(
        "file_preview_open stage=host_handoff " +
            "committedRequired=${policy.requirePublicDownload} trackProgress=${policy.trackProgress}"
    )
    val result = openHost(url)
    trace(
        "file_preview_open stage=host_terminal status=${raftAttachmentOpenDiagnosticStatus(statusOf(result))} " +
            "errorKind=${raftAttachmentOpenDiagnosticErrorKind(errorKindOf(result))}"
    )
    return RaftFilePreviewExternalOpenTraceResult.HostTerminal(result)
}

internal fun raftFilePreviewDownloadStatusLabel(
    progress: BridgeAttachmentDownloadProgress?,
    terms: RaftFilePreviewDownloadStatusTerms
): String {
    val percent = progress?.percent
    val speedLabel = RaftFormat.speed(progress?.bytesPerSecond)
    val downloadedLabel = progress?.downloadedBytes?.takeIf { it > 0L }?.let { RaftFormat.bytes(it) }
    val verb =
        when {
            progress?.status == "paused" -> terms.paused
            progress?.phase?.startsWith("export_") == true -> terms.saving
            else -> terms.downloading
        }
    val primary =
        when {
            percent != null -> "$verb $percent%"
            downloadedLabel != null -> "$verb $downloadedLabel"
            else -> "$verb..."
        }
    return listOfNotNull(primary, speedLabel).joinToString(" · ")
}

internal fun raftAttachmentDownloadControlAllowed(
    progress: BridgeAttachmentDownloadProgress?,
    action: String
): Boolean =
    progress?.phase?.startsWith("export_") != true || (action != "pause" && action != "resume")

internal fun raftFilePreviewCanStartExternalOperation(status: String): Boolean =
    status !in setOf("downloading", "paused", "opening")

internal fun raftFilePreviewExternalOpenAdmissionStatus(trackProgress: Boolean): String =
    if (trackProgress) "downloading" else "opening"

internal fun raftFilePreviewShowsDownloadProgress(status: String): Boolean =
    status == "downloading" || status == "paused"

internal fun raftFilePreviewSavedMessage(
    exportPrivateDownload: Boolean,
    toPhotos: Boolean,
    supportsPublicDownloadReadback: Boolean,
    supportsPrivateAttachmentExport: Boolean,
    downloadSaved: String,
    privateDownloadSaved: String,
    fileExportSaved: String,
    imageSavedToPhotos: String
): String =
    when {
        exportPrivateDownload -> fileExportSaved
        toPhotos -> imageSavedToPhotos
        supportsPrivateAttachmentExport -> privateDownloadSaved
        supportsPublicDownloadReadback -> downloadSaved
        else -> fileExportSaved
    }

internal fun raftFilePreviewActiveDownloadStatusLabel(
    progress: BridgeAttachmentDownloadProgress?,
    status: String,
    terms: RaftFilePreviewDownloadStatusTerms
): String {
    val activeProgress =
        progress
            ?: RaftFilePreviewInitialDownloadProgress.copy(
                status = if (status == "paused") "paused" else "progress"
            )
    return raftFilePreviewDownloadStatusLabel(activeProgress, terms)
}

@Composable
internal fun raftFilePreviewLocalizedActiveDownloadStatusLabel(
    progress: BridgeAttachmentDownloadProgress?,
    status: String
): String {
    return raftFilePreviewActiveDownloadStatusLabel(
        progress = progress,
        status = status,
        terms =
            RaftFilePreviewDownloadStatusTerms(
                downloading = stringResource(Res.string.file_preview_download_downloading),
                paused = stringResource(Res.string.file_preview_download_paused),
                saving = stringResource(Res.string.file_preview_download_saving)
            )
    )
}

/**
 * Folds one host sample into the page's own download progress. The host names the download by
 * its principal-scoped id ([raftAttachmentHostDownloadId]); fencing on the page's own unscoped
 * [activeDownloadId] dropped every sample, so the page never left its first, empty state.
 */
internal fun raftFilePreviewReducePageProgress(
    current: BridgeAttachmentDownloadProgress?,
    incoming: BridgeAttachmentDownloadProgress,
    owner: AttachmentOwnerLease,
    activeDownloadId: String
): BridgeAttachmentDownloadProgress? =
    reduceAttachmentDownloadProgress(
        current = current,
        incoming = incoming,
        expectedDownloadId = raftAttachmentHostDownloadId(owner, activeDownloadId)
    )

internal val RaftFilePreviewInitialDownloadProgress =
    BridgeAttachmentDownloadProgress(
        downloadId = "",
        sequence = 0L,
        phase = "preparing",
        status = "progress",
        transfer = RaftTransferProgress.notStarted()
    )

internal data class RaftFilePreviewActionTerms(
    val download: String,
    val install: String,
    val open: String,
    val openWith: String
)

@Composable
internal fun raftFilePreviewLocalizedActionTerms(): RaftFilePreviewActionTerms =
    RaftFilePreviewActionTerms(
        download = stringResource(Res.string.file_preview_action_download),
        install = stringResource(Res.string.file_preview_action_install),
        open = stringResource(Res.string.file_preview_action_open),
        openWith = stringResource(Res.string.file_preview_action_open_with)
    )

internal fun raftFilePreviewPrimaryActionLabel(
    payload: RaftFilePreviewPayload,
    downloadState: RaftFilePreviewDownloadUiState?,
    terms: RaftFilePreviewActionTerms
): String? =
    when (downloadState) {
        RaftFilePreviewDownloadUiState.NotDownloaded -> terms.download
        RaftFilePreviewDownloadUiState.Downloaded ->
            if (payload.isAndroidPackageArchive()) terms.install else terms.open
        RaftFilePreviewDownloadUiState.Downloading,
        null -> null
    }

internal enum class RaftFilePreviewPrimaryAction {
    Save,
    Open
}

internal fun raftFilePreviewPrimaryAction(
    downloadState: RaftFilePreviewDownloadUiState?
): RaftFilePreviewPrimaryAction? =
    when (downloadState) {
        RaftFilePreviewDownloadUiState.NotDownloaded -> RaftFilePreviewPrimaryAction.Save
        RaftFilePreviewDownloadUiState.Downloaded -> RaftFilePreviewPrimaryAction.Open
        RaftFilePreviewDownloadUiState.Downloading,
        null -> null
    }

/**
 * The file page's note for a video this platform's player cannot play (#triage:#442): WebM, MKV,
 * TS/PS or FLV on iOS's AVPlayer and the macOS desktop player. It says why the file shows as a
 * download card and points at Download / Open with. Null for a playable video, for anything that
 * is not a recognised video container, and where there is no player ([profile] null). Android's
 * Media3 plays every recognised container, so it never shows.
 */
internal fun raftFilePreviewUnplayableVideoNote(
    payload: RaftFilePreviewPayload,
    profile: RaftVideoPlayerFormatProfile? = raftPlatformVideoPlayerFormatProfile()
): StringDesc? {
    if (profile == null || payload.audioOnly) return null
    val container =
        raftFilePreviewVideoContainer(
            fileName = payload.externalFileName.ifBlank { payload.name.ifBlank { payload.path } },
            mimeType = payload.externalMimeType
        ) ?: return null
    if (raftVideoPlayerFormatProfileSupports(profile, container)) return null
    return when (profile) {
        RaftVideoPlayerFormatProfile.AndroidMedia3 -> null
        RaftVideoPlayerFormatProfile.IosAvPlayer -> Res.string.file_preview_video_format_unplayable_ios.desc()
        RaftVideoPlayerFormatProfile.DesktopMacAvFoundation -> Res.string.file_preview_video_format_unplayable_mac.desc()
    }
}

/**
 * Whether a file-preview fallback card offers a secondary "Open in another app" button.
 *
 * Suppresses a duplicate button when the card already exposes an equivalent open action:
 * - [hasSavedFileActions] (Desktop saved copy already shows Reveal + Open)
 * - [hasPrimaryDownloadAction] when [downloadState] is [RaftFilePreviewDownloadUiState.Downloaded]
 *   (the primary button is already Open / Install calling the same external-open path) or null
 *   (public download state is still being probed, matching the hidden primary action).
 */
internal fun raftFilePreviewFallbackOffersOpenInOtherApp(
    hasOpenInOtherApp: Boolean,
    hasPrimaryDownloadAction: Boolean,
    downloadState: RaftFilePreviewDownloadUiState?,
    hasSavedFileActions: Boolean = false
): Boolean {
    if (!hasOpenInOtherApp || hasSavedFileActions) return false
    if (
        hasPrimaryDownloadAction &&
        (downloadState == null || downloadState == RaftFilePreviewDownloadUiState.Downloaded)
    ) {
        return false
    }
    return true
}

internal fun raftFilePreviewUnsupportedFileMessage(
    payload: RaftFilePreviewPayload,
    downloadable: Boolean,
    videoProfile: RaftVideoPlayerFormatProfile? = raftPlatformVideoPlayerFormatProfile()
): StringDesc =
    raftFilePreviewUnplayableVideoNote(payload, videoProfile) ?: when {
        downloadable && payload.noPreviewReason == RaftFilePreviewNoPreviewReasonTooLarge ->
            Res.string.file_preview_no_preview_too_large_download.desc()
        downloadable && payload.noPreviewReason == RaftFilePreviewNoPreviewReasonUnavailable ->
            Res.string.file_preview_no_preview_temporarily_download.desc()
        downloadable -> Res.string.file_preview_download_to_open.desc()
        payload.message.isNotBlank() -> payload.message.desc()
        else -> payload.messageDesc ?: Res.string.file_preview_no_preview.desc()
    }

/**
 * Whether the overflow menu offers Download: for the previews whose viewer takes the place of the
 * file page and its Download button (PDF, video), until the file is downloaded.
 */
internal fun raftFilePreviewOverflowShowsDownload(
    kind: String,
    canOpenWith: Boolean,
    downloadState: RaftFilePreviewDownloadUiState?
): Boolean =
    canOpenWith &&
        downloadState == RaftFilePreviewDownloadUiState.NotDownloaded &&
        (kind == RaftFilePreviewPdfKind || kind == "video")

/**
 * Only remote-fetchable payloads (thread attachments or HTTP/HTTPS URLs) can go through
 * `bridge.openAttachment` for Share. Local Feedback draft URIs (`file://` / `content://`) set
 * `externalUrl` for inline preview but are not downloadable via HTTP and must not expose Share.
 */
internal fun raftFilePreviewPayloadSupportsRemoteShare(payload: RaftFilePreviewPayload): Boolean {
    if (payload.source == RaftFilePreviewSourceThreadAttachment && payload.attachmentId.isNotBlank()) return true
    val externalUrl = payload.externalUrl?.trim().orEmpty()
    return externalUrl.startsWith("http://", ignoreCase = true) ||
        externalUrl.startsWith("https://", ignoreCase = true)
}

/**
 * Share in the top-right overflow menu across all previewable and downloadable attachment kinds
 * on mobile hosts (Android ACTION_SEND / iOS UIActivityViewController). Hidden on desktop hosts
 * that do not implement `openAttachment`, while a download is running, or while an un-downloaded
 * PDF is still preparing its initial preview copy.
 */
internal fun raftFilePreviewOverflowShowsShare(
    canOpenWith: Boolean,
    downloadState: RaftFilePreviewDownloadUiState?,
    supportsAttachmentShare: Boolean = true,
    previewPreparing: Boolean = false
): Boolean =
    supportsAttachmentShare &&
        canOpenWith &&
        downloadState != null &&
        downloadState != RaftFilePreviewDownloadUiState.Downloading &&
        (downloadState == RaftFilePreviewDownloadUiState.Downloaded || !previewPreparing)

internal fun raftFilePreviewOverflowActionLabel(
    payload: RaftFilePreviewPayload,
    downloadState: RaftFilePreviewDownloadUiState,
    terms: RaftFilePreviewActionTerms
): String =
    when {
        downloadState == RaftFilePreviewDownloadUiState.Downloaded && payload.isAndroidPackageArchive() -> terms.install
        else -> terms.openWith
    }

internal fun raftFilePreviewFileIconName(payload: RaftFilePreviewPayload): RaftLucideIconName =
    raftFileTypeIconName(fileName = payload.attachmentCacheFileName(), mimeType = payload.externalMimeType)

/** The type icon of a file by its MIME type and name (file preview, download centre). */
internal fun raftFileTypeIconName(fileName: String, mimeType: String): RaftLucideIconName {
    val mime = mimeType.substringBefore(';').trim().lowercase()
    val name = fileName.substringBefore('?').substringBefore('#')
    val extension = name.substringAfterLast('.', missingDelimiterValue = "").lowercase()
    return when {
        mime == "application/vnd.android.package-archive" || extension == "apk" -> RaftLucideIconName.Package
        raftFilePreviewIsImageAttachment(fileName = name, mimeType = mime) ->
            RaftLucideIconName.FileImage
        mime.startsWith("video/") || extension in RaftFilePreviewVideoExtensions ->
            RaftLucideIconName.FileVideoCamera
        mime.startsWith("audio/") || extension in RaftFilePreviewAudioExtensions ->
            RaftLucideIconName.FileMusic
        mime in RaftFilePreviewArchiveMimeTypes || extension in RaftFilePreviewArchiveExtensions ->
            RaftLucideIconName.FileArchive
        mime in RaftFilePreviewSpreadsheetMimeTypes || extension in RaftFilePreviewSpreadsheetExtensions ->
            RaftLucideIconName.FileSpreadsheet
        mime in RaftFilePreviewPresentationMimeTypes || extension in RaftFilePreviewPresentationExtensions ->
            RaftLucideIconName.Presentation
        mime in RaftFilePreviewJsonMimeTypes || extension in RaftFilePreviewJsonExtensions ->
            RaftLucideIconName.FileBraces
        mime in RaftFilePreviewTerminalMimeTypes || extension in RaftFilePreviewTerminalExtensions ->
            RaftLucideIconName.FileTerminal
        mime in RaftFilePreviewCodeMimeTypes || extension in RaftFilePreviewCodeExtensions ->
            RaftLucideIconName.FileCode
        extension in RaftFilePreviewTypedTextExtensions ->
            RaftLucideIconName.FileType
        mime.startsWith("text/") ||
            extension in RaftFilePreviewDocumentExtensions ->
            RaftLucideIconName.FileText
        else -> RaftLucideIconName.File
    }
}

internal fun raftFilePreviewIsImageAttachment(fileName: String, mimeType: String): Boolean {
    val mime = mimeType.substringBefore(';').trim().lowercase()
    val extension = fileName.substringBefore('?').substringBefore('#').substringAfterLast('.', missingDelimiterValue = "").lowercase()
    return mime.startsWith("image/") || extension in RaftFilePreviewImageExtensions
}

private val RaftFilePreviewImageExtensions =
    setOf("avif", "bmp", "gif", "heic", "heif", "jpeg", "jpg", "png", "svg", "webp")

internal fun raftComposerImagePickerIsStrictImage(fileName: String, mimeType: String): Boolean {
    val mime = mimeType.substringBefore(';').trim().lowercase()
    val extension =
        fileName
            .substringBefore('?')
            .substringBefore('#')
            .substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
    return mime.startsWith("image/") && extension in RaftFilePreviewImageExtensions
}

internal val RaftFilePreviewVideoExtensions =
    setOf("3gp", "avi", "flv", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "webm", "wmv")

private val RaftFilePreviewAudioExtensions =
    setOf("aac", "aiff", "flac", "m4a", "mid", "midi", "mp3", "oga", "ogg", "opus", "wav", "weba", "wma")

private val RaftFilePreviewArchiveExtensions =
    setOf("7z", "aar", "bz2", "dmg", "gz", "jar", "rar", "tar", "tgz", "war", "xz", "zip")

private val RaftFilePreviewSpreadsheetExtensions =
    setOf("csv", "numbers", "ods", "tsv", "xls", "xlsm", "xlsx")

private val RaftFilePreviewPresentationExtensions =
    setOf("key", "odp", "pps", "ppsx", "ppt", "pptx")

private val RaftFilePreviewJsonExtensions =
    setOf("geojson", "json", "json5")

private val RaftFilePreviewTerminalExtensions =
    setOf("bash", "bat", "cmd", "fish", "ps1", "sh", "zsh")

private val RaftFilePreviewCodeExtensions =
    setOf(
        "c", "cc", "cpp", "cs", "css", "dart", "go", "h", "hpp", "html", "java", "js", "jsx",
        "kt", "kts", "lua", "m", "mm", "php", "py", "rb", "rs", "sql", "swift", "toml", "ts",
        "tsx", "vue", "xml", "yaml", "yml"
    )

private val RaftFilePreviewTypedTextExtensions =
    setOf("log", "text", "txt")

private val RaftFilePreviewDocumentExtensions =
    setOf("doc", "docx", "md", "markdown", "odt", "pages", "pdf", "rtf")

private val RaftFilePreviewArchiveMimeTypes =
    setOf(
        "application/gzip",
        "application/java-archive",
        "application/vnd.rar",
        "application/x-7z-compressed",
        "application/x-bzip2",
        "application/x-gzip",
        "application/x-rar-compressed",
        "application/x-tar",
        "application/zip"
    )

private val RaftFilePreviewSpreadsheetMimeTypes =
    setOf(
        "application/vnd.ms-excel",
        "application/vnd.oasis.opendocument.spreadsheet",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "text/csv",
        "text/tab-separated-values"
    )

private val RaftFilePreviewPresentationMimeTypes =
    setOf(
        "application/vnd.ms-powerpoint",
        "application/vnd.oasis.opendocument.presentation",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    )

private val RaftFilePreviewJsonMimeTypes =
    setOf("application/geo+json", "application/json", "application/ld+json")

private val RaftFilePreviewTerminalMimeTypes =
    setOf("application/x-sh", "application/x-shellscript", "text/x-shellscript")

private val RaftFilePreviewCodeMimeTypes =
    setOf(
        "application/javascript",
        "application/typescript",
        "application/x-javascript",
        "application/xml",
        "text/css",
        "text/html",
        "text/javascript",
        "text/xml"
    )

private fun raftFilePreviewPrimaryActionIcon(
    payload: RaftFilePreviewPayload,
    downloadState: RaftFilePreviewDownloadUiState?
): RaftLucideIconName? =
    when (downloadState) {
        RaftFilePreviewDownloadUiState.NotDownloaded -> RaftLucideIconName.Download
        RaftFilePreviewDownloadUiState.Downloaded ->
            if (payload.isAndroidPackageArchive()) RaftLucideIconName.Package else RaftLucideIconName.ExternalLink
        RaftFilePreviewDownloadUiState.Downloading,
        null -> null
    }

private fun canOpenPayloadWithExternalViewer(payload: RaftFilePreviewPayload): Boolean =
    payload.externalUrl?.isNotBlank() == true ||
        (payload.source == RaftFilePreviewSourceThreadAttachment && payload.attachmentId.isNotBlank())

internal fun RaftFilePreviewPayload.attachmentCacheId(): String =
    attachmentId.ifBlank { path.ifBlank { name.ifBlank { externalFileName.ifBlank { "attachment" } } } }

internal fun RaftFilePreviewPayload.attachmentCacheFileName(): String =
    externalFileName
        .ifBlank { name }
        .ifBlank { path }
        .ifBlank { "attachment" }

private fun RaftFilePreviewPayload.filePreviewDownloadId(generation: Long? = null): String =
    listOfNotNull(generation?.let { "attempt-$it" }, source, attachmentCacheId(), attachmentCacheFileName())
        .joinToString(":")
        .filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == ':' || it == '.' }
        .take(160)
        .ifBlank { "file-preview-download" }

private fun RaftFilePreviewPayload.isAndroidPackageArchive(): Boolean {
    val mime = externalMimeType.substringBefore(';').trim()
    if (mime.equals("application/vnd.android.package-archive", ignoreCase = true)) return true
    val name = attachmentCacheFileName().substringBefore('?').substringBefore('#')
    return name.endsWith(".apk", ignoreCase = true)
}

@Composable
internal fun RaftFilePreviewPageScaffold(
    title: String,
    subtitle: String? = null,
    iconName: RaftLucideIconName,
    onBack: () -> Unit,
    titleCopyText: String? = null,
    titleBadge: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    contentPadding: androidx.compose.ui.unit.Dp = RaftAppSpacing.Md,
    trailingContent: (@Composable BoxScope.() -> Unit)? = null,
    overflowMenuItems: List<RaftUiMenuItem> = emptyList(),
    onOverflowMenuSelect: (String) -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    var menuAnchor by remember { mutableStateOf<RaftPopoverAnchor?>(null) }
    RaftInputFocusDismissHost { focusDismissModifier ->
        Box(modifier = modifier.then(focusDismissModifier).fillMaxSize().background(RaftColor.SurfaceWhite)) {
            Column(modifier = Modifier.fillMaxSize()) {
                RaftTopPageHeader(
                title = title,
                titleCopyText = titleCopyText,
                titleBadge = titleBadge,
                subtitle = subtitle,
                iconName = iconName,
                backgroundColor = RaftColor.SurfaceWhite,
                onBack = onBack,
                trailingContent =
                    trailingContent
                        ?: if (overflowMenuItems.isNotEmpty()) {
                            {
                                RaftFilePreviewOverflowMenuButton(
                                    onOpenMenu = { anchor ->
                                        menuAnchor = anchor
                                        menuOpen = true
                                    }
                                )
                            }
                        } else {
                            null
                        }
                )
                Column(
                    modifier = Modifier.fillMaxSize().padding(contentPadding),
                    verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Md)
                ) {
                    content()
                }
            }
            if (menuOpen && overflowMenuItems.isNotEmpty() && menuAnchor != null) {
                RaftUiControlledMenu(
                    expanded = menuOpen,
                    anchor = menuAnchor!!,
                    items = overflowMenuItems,
                    onSelect = { id ->
                        menuOpen = false
                        onOverflowMenuSelect(id)
                    },
                    onDismiss = { menuOpen = false }
                )
            }
        }
    }
}

@Composable
internal fun RaftFilePreviewGenericCard(
    iconName: RaftLucideIconName,
    name: String,
    meta: String,
    message: String,
    statusLabel: String? = null,
    showProgress: Boolean = false,
    downloadView: RaftFilePreviewDownloadView? = null,
    actionLabel: String? = null,
    actionIcon: RaftLucideIconName? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    secondaryActionIcon: RaftLucideIconName? = null,
    secondaryActionEnabled: Boolean = true,
    onSecondaryAction: (() -> Unit)? = null,
    companionAction: RaftFilePreviewCardAction? = null,
    onShare: (() -> Unit)? = null,
    downloadPaused: Boolean = false,
    onToggleDownload: (() -> Unit)? = null,
    onStopDownload: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val view =
        downloadView
            ?: RaftFilePreviewDownloadView(
                phase =
                    when {
                        showProgress && downloadPaused -> RaftFilePreviewDownloadPhase.Paused
                        showProgress -> RaftFilePreviewDownloadPhase.Active
                        else -> RaftFilePreviewDownloadPhase.Idle
                    }
            )
    // A failure keeps its words: the status label carries the host's message.
    val shown =
        if (view.phase == RaftFilePreviewDownloadPhase.Failed && view.errorMessage == null) {
            view.copy(errorMessage = statusLabel)
        } else {
            view
        }
    RaftFilePreviewFileDownloadCard(
        iconName = iconName,
        name = name,
        meta = meta,
        message = message,
        view = shown,
        actionLabel = actionLabel,
        actionIcon = actionIcon,
        actionEnabled = actionEnabled,
        onAction = onAction,
        secondaryActionLabel = secondaryActionLabel,
        secondaryActionIcon = secondaryActionIcon,
        secondaryActionEnabled = secondaryActionEnabled,
        onSecondaryAction = onSecondaryAction,
        companionAction = companionAction,
        onShare = onShare,
        onPause = onToggleDownload.takeIf { !downloadPaused },
        onResume = onToggleDownload.takeIf { downloadPaused },
        onCancel = onStopDownload,
        modifier = modifier
    )
}

@Composable
private fun RaftFilePreviewDownloadStatusOverlay(
    statusLabel: String?,
    showProgress: Boolean,
    downloadView: RaftFilePreviewDownloadView? = null,
    downloadPaused: Boolean = false,
    onToggleDownload: (() -> Unit)? = null,
    onStopDownload: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(modifier = modifier.fillMaxSize()) {
        content()
        if (statusLabel != null || showProgress) {
            RaftFilePreviewDownloadStatusBar(
                statusLabel = statusLabel,
                showProgress = showProgress,
                downloadView = downloadView,
                downloadPaused = downloadPaused,
                onToggleDownload = onToggleDownload,
                onStopDownload = onStopDownload,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}

/** The download status over a previewable file: a design-system card at the bottom. */
@Composable
private fun RaftFilePreviewDownloadStatusBar(
    statusLabel: String?,
    showProgress: Boolean,
    downloadView: RaftFilePreviewDownloadView? = null,
    downloadPaused: Boolean = false,
    onToggleDownload: (() -> Unit)? = null,
    onStopDownload: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val view =
        downloadView
            ?: RaftFilePreviewDownloadView(
                phase =
                    when {
                        showProgress && downloadPaused -> RaftFilePreviewDownloadPhase.Paused
                        showProgress -> RaftFilePreviewDownloadPhase.Active
                        else -> RaftFilePreviewDownloadPhase.Failed
                    }
            )
    RaftDesignSystemTheme {
        Box(modifier.fillMaxWidth().raftSafeAreaHorizontalPadding().padding(12.dp)) {
            if (showProgress && view.inProgress) {
                RaftCard(Modifier.fillMaxWidth()) {
                    RaftFilePreviewDownloadProgressBlock(
                        view = view,
                        onPause = onToggleDownload.takeIf { !downloadPaused },
                        onResume = onToggleDownload.takeIf { downloadPaused },
                        onCancel = onStopDownload
                    )
                }
            } else if (statusLabel != null) {
                RaftBanner(
                    description = view.errorMessage ?: statusLabel,
                    status = RaftBannerStatus.Warning,
                    size = RaftBannerSize.Sm,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/** The thumbnail stays on screen; this says the full image did not load and offers Retry. */
@Composable
internal fun RaftFilePreviewImageLoadFailedBanner(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    RaftDesignSystemTheme {
        RaftBanner(
            description = stringResource(Res.string.file_preview_image_full_load_failed),
            status = RaftBannerStatus.Warning,
            size = RaftBannerSize.Sm,
            modifier = modifier.fillMaxWidth().padding(12.dp),
            action = {
                RaftButton(
                    text = stringResource(Res.string.common_retry),
                    onClick = onRetry
                )
            }
        )
    }
}

@Composable
internal fun RaftFilePreviewMarkdownPanel(
    name: String,
    meta: String,
    statusLabel: String?,
    status: String,
    body: String?,
    error: String?,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
    performanceKey: String? = null,
    textStyle: TextStyle? = null,
    showChrome: Boolean = true
) {
    if (!showChrome && status == "content") {
        LazyColumn(
            modifier = modifier.fillMaxWidth().raftSafeAreaHorizontalPadding(),
            contentPadding = PaddingValues(RaftAppSpacing.Md),
            verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
        ) {
            item {
                // Long-press selects the rendered text in place; copy yields plain text, without the
                // rendered text's layout-only characters (RaftCopyText.kt).
                RaftCleanCopyClipboardScope {
                SelectionContainer(modifier = Modifier.fillMaxWidth()) {
                    RaftMarkdownBody(
                        body = body.orEmpty(),
                        textStyle = textStyle ?: RaftType.Body,
                        onOpenUrl = onOpenUrl,
                        modifier = Modifier.fillMaxWidth(),
                        softLineBreaksAsNewLines = false,
                        performanceKey = performanceKey
                    )
                }
                }
            }
        }
        return
    }
    RaftCard(
        modifier = modifier.fillMaxWidth().raftSafeAreaHorizontalPadding(),
        variant = RaftCardVariant.Inset,
    ) {
        RaftFilePreviewPanelHeader(
            name = name.ifBlank { stringResource(Res.string.file_preview_fallback_markdown) },
            copyText = name.ifBlank { null },
            meta = meta,
            statusLabel = statusLabel
        )
        RaftSeparator()
        when (status) {
            "content" ->
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(RaftAppSpacing.Md),
                    verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
                ) {
                    item {
                        RaftMarkdownBody(
                            body = body.orEmpty(),
                            textStyle = textStyle ?: RaftType.Body,
                            onOpenUrl = onOpenUrl,
                            modifier = Modifier.fillMaxWidth(),
                            softLineBreaksAsNewLines = false,
                            performanceKey = performanceKey
                        )
                    }
                }
            "error" ->
                RaftFilePreviewMessage(
                    iconName = RaftLucideIconName.FileText,
                    title = stringResource(Res.string.file_preview_markdown_unavailable),
                    detail = error.orEmpty().ifBlank { stringResource(Res.string.file_preview_markdown_open_with_hint) },
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
            else ->
                RaftFilePreviewLoadingIndicator(
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
        }
    }
}

@Composable
internal fun RaftFilePreviewTextPanel(
    name: String,
    meta: String,
    content: String,
    modifier: Modifier = Modifier,
    showChrome: Boolean = true
) {
    if (!showChrome) {
        LazyColumn(
            modifier = modifier.fillMaxWidth().raftSafeAreaHorizontalPadding(),
            contentPadding = PaddingValues(RaftAppSpacing.Md)
        ) {
            item {
                SelectionContainer(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = content,
                        modifier = Modifier.fillMaxWidth(),
                        // Web CodeBlockBody: text-mono-code (13/20 Space Mono).
                        style = RaftTheme.typography.monoCode,
                        color = RaftColor.TextBlack,
                        maxLines = Int.MAX_VALUE,
                        overflow = TextOverflow.Clip
                    )
                }
            }
        }
        return
    }
    RaftCard(
        modifier = modifier.fillMaxWidth().raftSafeAreaHorizontalPadding(),
        variant = RaftCardVariant.Inset,
    ) {
        RaftFilePreviewPanelHeader(
            name = name.ifBlank { stringResource(Res.string.file_preview_fallback_text_file) },
            copyText = name.ifBlank { null },
            meta = meta,
            statusLabel = null
        )
        RaftSeparator()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 280.dp, max = 560.dp)
                .padding(RaftAppSpacing.Sm)
        ) {
            Text(
                text = content,
                style = RaftTheme.typography.monoCode,
                color = RaftColor.TextBlack,
                maxLines = 28,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun RaftFilePreviewXlsxPanel(
    name: String,
    meta: String,
    sheets: List<RaftFilePreviewXlsxSheetCarrier>,
    truncated: Boolean,
    modifier: Modifier = Modifier,
) {
    var selectedSheetName by remember(sheets) { mutableStateOf(sheets.firstOrNull()?.name.orEmpty()) }
    val selectedSheet =
        remember(sheets, selectedSheetName) {
            sheets.firstOrNull { it.name == selectedSheetName } ?: sheets.firstOrNull()
        }
    RaftCard(
        modifier = modifier.fillMaxWidth().raftSafeAreaHorizontalPadding(),
        variant = RaftCardVariant.Inset,
    ) {
        RaftFilePreviewPanelHeader(
            name = name.ifBlank { stringResource(Res.string.file_preview_fallback_file) },
            meta = meta,
            statusLabel = null
        )
        RaftSeparator()
        if (sheets.size > 1) {
            // The sheet tabs: a panel tab strip (scrolls sideways, line-seam under it).
            RaftTabStrip {
                sheets.forEach { sheet ->
                    RaftTab(
                        text = sheet.name,
                        selected = sheet.name == selectedSheet?.name,
                        onClick = { selectedSheetName = sheet.name },
                    )
                }
            }
        }
        if (selectedSheet == null) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 280.dp, max = 560.dp)
                        .padding(RaftAppSpacing.Sm)
            ) {
                Text(
                    text = stringResource(Res.string.file_preview_no_preview),
                    // Web Xlsx pane: font-mono text-mono-meta (12/16).
                    style = RaftTheme.typography.monoMeta,
                    color = RaftColor.TextMutedGray
                )
            }
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 280.dp, max = 560.dp)
                        .padding(RaftAppSpacing.Sm)
            ) {
                RaftCard(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    variant = RaftCardVariant.Inset
                ) {
                    RaftFilePreviewDataTable(
                        headers = selectedSheet.headers,
                        rows = selectedSheet.rows,
                        columnCount = selectedSheet.columnCount.coerceIn(1, 20),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (truncated || selectedSheet.truncated) {
                    Text(
                        text = stringResource(Res.string.file_preview_truncated_open_with_hint),
                        style = RaftTheme.typography.monoMeta,
                        color = RaftColor.TextMutedGray,
                        modifier = Modifier.padding(top = RaftAppSpacing.Sm)
                    )
                }
            }
        }
    }
}

@Composable
internal fun RaftFilePreviewImagePanel(
    source: String?,
    fallbackSource: String? = null,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    placeholderLabel: String? = null,
    backgroundColor: androidx.compose.ui.graphics.Color = RaftColor.SurfaceWhite,
    borderWidth: androidx.compose.ui.unit.Dp = 0.dp,
    zoomable: Boolean = true,
    zoomState: RaftZoomableImageState? = null,
    /** Play [source] when it turns out to be an animated GIF / WebP. */
    animated: Boolean = false,
    animationActive: Boolean = true,
    sourceCacheKey: String? = null,
    fallbackCacheKey: String? = null,
    maxDecodeEdgePx: Int? = null,
    onImageStateChange: ((coil3.compose.AsyncImagePainter.State) -> Unit)? = null,
) {
    RaftAspectFitImagePreviewSurface(
        source = source,
        fallbackSource = fallbackSource,
        contentDescription = contentDescription,
        placeholderLabel = placeholderLabel ?: stringResource(Res.string.file_preview_image_placeholder),
        modifier = modifier.fillMaxWidth(),
        backgroundColor = backgroundColor,
        borderWidth = borderWidth,
        zoomable = zoomable,
        zoomState = zoomState,
        showLoadingIndicator = true,
        animateSource = animated,
        animationActive = animationActive,
        sourceCacheKey = sourceCacheKey,
        fallbackCacheKey = fallbackCacheKey,
        maxDecodeEdgePx = maxDecodeEdgePx,
        onImageStateChange = onImageStateChange,
    )
}

/**
 * Whether the viewer asks for this page's image to animate: a resolved full-size image (never
 * the loading page's thumbnail, a server still) whose metadata says GIF or WebP.
 */
internal fun RaftFilePreviewPayload.raftFilePreviewImageMayAnimate(): Boolean =
    kind == "image" &&
        !imageFullLoadFailed &&
        !imageUrl.isNullOrBlank() &&
        build.raft.app.image.raftImageMayBeAnimated(
            externalMimeType.ifBlank { composerImageMimeType },
            externalFileName,
            name,
            path,
            imageUrl
        )

/** Whether the viewer draws this payload as an image (a resolved image, or a thumbnail while it loads). */
internal fun RaftFilePreviewPayload.raftFilePreviewShowsImage(): Boolean =
    (kind == "image" && imageUrl != null) || (kind == "loading" && shouldRenderImagePreview())

internal fun RaftFilePreviewPayload.shouldRenderImagePreview(): Boolean =
    kind == "image" || (kind == "loading" && requestedKind == "image" && !imageUrl.isNullOrBlank())

/**
 * Which image the viewer shows, independent of the URL it is drawn from: the thumbnail and the
 * full-size image of one attachment share it, so the zoom survives that swap; another gallery
 * image, attachment or (composer) file gets a new one, so the zoom resets.
 */
internal data class RaftFilePreviewImageZoomIdentity(
    val source: String,
    val attachmentId: String,
    val galleryIndex: Int,
    val path: String,
    val composerImageFileRef: String
)

internal fun RaftFilePreviewPayload.raftFilePreviewImageZoomIdentity(): RaftFilePreviewImageZoomIdentity =
    RaftFilePreviewImageZoomIdentity(
        source = source,
        attachmentId = attachmentId,
        galleryIndex = if (imageGallery.isEmpty()) 0 else imageGalleryIndex,
        path = path,
        composerImageFileRef = composerImageFileRef
    )

internal fun RaftFilePreviewPayload.currentExplicitImageThumbnailUrl(): String? =
    imageGallery
        .takeIf { it.isNotEmpty() }
        ?.let { gallery -> gallery[imageGalleryIndex.coerceIn(gallery.indices)] }
        ?.thumbnailUrl
        ?.trim()
        ?.takeIf { it.isNotBlank() }

internal fun RaftFilePreviewPayload.currentRasterPreviewUrl(): String? =
    imageGallery
        .takeIf { it.isNotEmpty() }
        ?.let { gallery -> gallery[imageGalleryIndex.coerceIn(gallery.indices)] }
        ?.rasterPreviewUrl
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: rasterPreviewUrl?.trim()?.takeIf { it.isNotBlank() }

internal fun RaftFilePreviewPayload.currentInlinePlaceholderUrl(): String? =
    imageGallery
        .takeIf { it.isNotEmpty() }
        ?.let { gallery -> gallery[imageGalleryIndex.coerceIn(gallery.indices)] }
        ?.inlineUrl
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: inlinePlaceholderUrl?.trim()?.takeIf { it.isNotBlank() }

internal fun RaftFilePreviewPayload.currentImageThumbnailUrl(): String? =
    currentExplicitImageThumbnailUrl()
        ?: currentInlinePlaceholderUrl()
        ?: imageUrl?.trim()?.takeIf { kind == "loading" && requestedKind == "image" && it.isNotBlank() }

@Composable
internal fun RaftFilePreviewMessage(
    iconName: RaftLucideIconName,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier.padding(RaftAppSpacing.Lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RaftLucideIcon(iconName, modifier = Modifier.size(34.dp), color = raftLegacyIconInk())
        Text(
            text = title,
            style = RaftType.ButtonBold.copy(color = RaftColor.TextBlack),
            color = RaftColor.TextBlack,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (detail.isNotBlank()) {
            Text(
                text = detail,
                style = RaftType.Body.copy(color = RaftColor.TextMutedGray),
                color = RaftColor.TextMutedGray,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (actionLabel != null && onAction != null) {
            RaftDesignSystemTheme {
                RaftButton(text = actionLabel, onClick = onAction)
            }
        }
    }
}

@Composable
private fun RaftFilePreviewLoadingIndicator(
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.padding(RaftAppSpacing.Lg),
        contentAlignment = Alignment.Center
    ) {
        RaftHeaderRefreshIndicator()
    }
}

@Composable
private fun RaftFilePreviewPanelHeader(
    name: String,
    meta: String,
    statusLabel: String?,
    // The shown name; null when [name] is a stand-in ("Markdown", "Text file").
    copyText: String? = name,
) {
    // The header of a RaftCard: on the card's own surface, no strip of its own.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(RaftAppSpacing.Md),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = name,
            modifier = Modifier.raftCopyable(copyText),
            style = RaftType.Input.copy(fontSize = 16.sp, lineHeight = 20.sp),
            color = RaftColor.TextBlack,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (meta.isNotBlank()) {
            Text(
                text = meta,
                style = RaftType.Caption,
                color = RaftColor.TextMutedGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        statusLabel?.let {
            Text(
                text = it,
                style = RaftType.Caption,
                color = RaftColor.TextMutedGray,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
