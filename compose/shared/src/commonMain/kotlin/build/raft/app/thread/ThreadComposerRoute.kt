package build.raft.app.thread

import build.raft.app.assistant.LocalThreadAssistantOtter
import build.raft.app.assistant.ThreadAssistantContextChip
import build.raft.app.assistant.ThreadAssistantOtterFrameEdge
import build.raft.designsystem.components.raftPaneGridFitHead
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftToastAvoid
import build.raft.app.resources.*
import build.raft.app.retainInputFocusForInteractions
import build.raft.app.thread.threadComposerDraftKey
import build.raft.app.thread.toComposerImagePlatformFile
import build.raft.app.threadComposerCanExpand
import build.raft.app.threadComposerDraftKey
import build.raft.app.threadComposerRenderedSuggestions
import build.raft.app.toComposerImagePlatformFile
import build.raft.app.toThreadComposerUiState
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftReadOnlyComposer
import build.raft.app.base.putIfAbsent
import build.raft.app.buildPendingMentionTargetMap
import build.raft.app.ComposerMentionCandidate
import build.raft.app.ComposerStructuredMentionAgentType
import build.raft.app.ComposerStructuredMentionExternalType
import build.raft.app.ComposerStructuredMentionUserType
import build.raft.app.MentionNamesakeCandidate
import build.raft.app.ThreadComposerMentionNicknamesConfig
import build.raft.app.buildComposerMentionUnits
import build.raft.app.composerHandleOwners
import build.raft.app.data.MENTION_NICKNAMES_FEATURE_FLAG_KEY
import build.raft.app.data.PlatformFile
import build.raft.app.data.ThreadSendMessageMention
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.map
import build.raft.app.format.RaftFormat
import build.raft.app.get
import build.raft.app.listedForMembersReaderRole
import build.raft.app.messages
import build.raft.app.data.SharedMembersChannelSuggestionSlice
import build.raft.app.data.SharedMembersLoadStatus
import build.raft.app.data.SharedMembersMemberSuggestion
import build.raft.app.data.SharedMembersMemberSuggestionSlice
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.canonicalServerMembersMentionHandle
import build.raft.app.data.memberOrigin
import build.raft.app.data.memberRowServerLabel
import build.raft.app.data.toExternalMemberMentionSuggestions
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MemberServerRef
import build.raft.app.model.ServerId
import build.raft.app.model.avatarSlotResolution
import build.raft.app.model.hidesHumanDirectoryForViewer
import build.raft.app.toRaftAvatarLabel
import build.raft.app.nonBlank
import build.raft.app.normalizeThreadAttachmentUploadDraftKey
import build.raft.app.onSizeChangedDp
import build.raft.app.optString
import build.raft.app.members.originLabel
import build.raft.app.raftComposerImagePickerIsStrictImage
import build.raft.app.shell.raftWindowWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.ComposerFocusOnOpen
import build.raft.app.members.LocalRaftChannelJointServers
import build.raft.app.LocalThreadComposerExpandState
import build.raft.app.LocalThreadComposerFloatStack
import build.raft.app.PendingMentionTargetMap
import build.raft.app.RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_ERROR_CODE
import build.raft.app.RaftAgentStatusResolver
import build.raft.app.members.RaftAppBotIdentity
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftColor
import build.raft.app.RaftComposerChannelItem
import build.raft.app.RaftComposerMemberItem
import build.raft.app.RaftFilePreviewComposerImageEventPayload
import build.raft.app.RaftFilePreviewGalleryImage
import build.raft.app.RaftFilePreviewPayload
import build.raft.app.RaftFilePreviewVideoExtensions
import build.raft.app.RaftTextFieldNativeEditingStateReader
import build.raft.app.RaftThreadComposerPayload
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.SharedThreadComposerAttachment
import build.raft.app.SharedThreadComposerDraftIntent
import build.raft.app.SharedThreadComposerDraftState
import build.raft.app.SharedThreadComposerDraftViewModel
import build.raft.app.ThreadComposerAttachImageAction
import build.raft.app.ThreadComposerCaptureImageAction
import build.raft.app.ThreadComposerClipboardImageSource
import build.raft.app.ThreadComposerContent
import build.raft.app.ThreadComposerFileDrop
import build.raft.app.ThreadComposerFileDropZone
import build.raft.app.ThreadComposerInsertMentionRequest
import build.raft.app.ThreadComposerSendAdmission
import build.raft.app.ThreadComposerSendRequest
import build.raft.app.ThreadComposerSuggestionDemand
import build.raft.app.ThreadComposerSurface
import build.raft.app.ThreadComposerUiState
import build.raft.app.ThreadDmAgentRuntimeRetiredNotice
import build.raft.app.compat.json.JSONArray
import build.raft.app.compat.json.JSONObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.atomicfu.locks.synchronized
import kotlinx.atomicfu.locks.SynchronizedObject

internal enum class ThreadPickedAttachmentComposerAction {
    None,
    OpenImageAnnotation,
    UploadToComposer
}

internal fun resolveThreadPickedAttachmentComposerAction(
    action: String,
    fileCount: Int,
    allFilesAreImages: Boolean = true,
): ThreadPickedAttachmentComposerAction {
    return when {
        fileCount <= 0 -> ThreadPickedAttachmentComposerAction.None
        (action == ThreadComposerAttachImageAction || action == ThreadComposerCaptureImageAction) &&
            allFilesAreImages ->
            ThreadPickedAttachmentComposerAction.OpenImageAnnotation
        else -> ThreadPickedAttachmentComposerAction.UploadToComposer
    }
}

/**
 * Decision returned by the composer remove boundary.
 *
 * Removing a tile and retiring its native temporary bytes are two different operations.  The
 * reducer owns the former; this helper only decides whether the request belongs to the currently
 * mounted draft and, when the row is a cache-owned local image, which ref may be retired.  A
 * server-owned/remote row is still removable, but its URL/ref is never handed to the native
 * retirement bridge.
 */
internal data class ThreadComposerAttachmentRemoval(
    val accepted: Boolean,
    val reason: String = "",
    val fileRefToRetire: String? = null
)

private val ThreadComposerImageFileExtensions =
    setOf("avif", "bmp", "gif", "heic", "heif", "jpeg", "jpg", "png", "svg", "webp")

/**
 * Normalize a local file handle for ownership comparisons without turning it into a new source of
 * truth.  Native retirement performs the final cache-root check; this boundary only admits the
 * two representations emitted by our hosts (an absolute path or a host-less file URI) and rejects
 * ambiguous URI/path forms before they can reach that bridge.
 */
private fun normalizeThreadComposerOwnedFileRef(fileRef: String): Pair<String, String>? {
    val raw = fileRef.trim()
    if (raw.isBlank() || raw.any(Char::isISOControl) || '?' in raw || '#' in raw || '\\' in raw) {
        return null
    }
    val path =
        when {
            raw.startsWith("/") -> raw
            raw.startsWith("file://", ignoreCase = true) -> {
                val authorityAndPath = raw.substring(7)
                // `file://host/path` is not local to this app.  A valid file URI has an empty
                // authority and therefore starts with '/'.
                if (!authorityAndPath.startsWith("/")) return null
                authorityAndPath
            }
            else -> return null
        }
    if (path.length <= 1 || path.endsWith('/')) return null
    val lower = path.lowercase()
    // Reject encoded separators/dot segments as well as their literal forms.  Other percent
    // escapes (for example a space in a user filename) remain valid and are left untouched.
    if (lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")) return null
    val segments = path.split('/')
    // An absolute path has exactly one leading empty segment.  Any additional empty segment
    // would be a doubled separator which native path canonicalization may collapse; reject it so
    // the ownership comparison cannot be bypassed with an alternate spelling.  Dot segments are
    // rejected for the same reason (the bridge must receive an already-canonical local handle).
    if (segments.drop(1).any { it == ".." || it == "." || it.isEmpty() }) return null
    return raw to path
}

private fun threadComposerAttachmentExtension(value: String): String {
    val candidate = value.trim()
    if (candidate.isBlank()) return ""
    return candidate.substringAfterLast('.', missingDelimiterValue = "").lowercase()
}

private fun threadComposerAttachmentNameIsSafe(fileName: String): Boolean =
    fileName.isNotBlank() &&
        fileName.none(Char::isISOControl) &&
        '/' !in fileName &&
        '\\' !in fileName

internal fun resolveThreadComposerAttachmentRemoval(
    attachments: List<SharedThreadComposerAttachment>,
    removedAttachmentIds: Set<String>,
    attachmentId: String,
    draftKey: String?
): ThreadComposerAttachmentRemoval {
    val normalizedId = attachmentId.trim().takeIf { it.isNotBlank() }
        ?: return ThreadComposerAttachmentRemoval(accepted = false, reason = "blank_attachment_id")
    val normalizedDraftKey = normalizeThreadAttachmentUploadDraftKey(draftKey)
        ?: return ThreadComposerAttachmentRemoval(accepted = false, reason = "missing_draft_key")
    // Keep the draft identity in the decision even though the current return value does not
    // expose it.  This explicit read prevents callers from accidentally removing an unscoped row
    // while migrating to the composite upload identity.
    if (normalizedDraftKey.isBlank()) {
        return ThreadComposerAttachmentRemoval(accepted = false, reason = "missing_draft_key")
    }
    if (removedAttachmentIds.any { it.trim() == normalizedId }) {
        return ThreadComposerAttachmentRemoval(accepted = false, reason = "already_removed")
    }
    val attachment = attachments.firstOrNull { it.id.trim() == normalizedId }
        ?: return ThreadComposerAttachmentRemoval(accepted = false, reason = "attachment_not_found")

    val source = attachment.source?.trim().orEmpty()
    val fileRef = attachment.fileRef?.trim()?.takeIf { it.isNotBlank() }
    if (source !in ThreadComposerOwnedTemporarySources) {
        // Removing a visible server/remote/external row is a reducer operation, not a native-file
        // retirement operation.  Those rows are valid to remove from the mounted draft, but this
        // helper must never hand their URL/URI to the local retirement bridge because the composer
        // does not own those bytes.
        return ThreadComposerAttachmentRemoval(accepted = true)
    }
    if (fileRef == null) {
        return ThreadComposerAttachmentRemoval(accepted = false, reason = "missing_file_ref")
    }
    val normalizedRef =
        normalizeThreadComposerOwnedFileRef(fileRef)
            ?: return ThreadComposerAttachmentRemoval(accepted = false, reason = "invalid_file_ref")
    if (!threadComposerAttachmentNameIsSafe(attachment.fileName.trim())) {
        return ThreadComposerAttachmentRemoval(accepted = false, reason = "invalid_file_name")
    }

    val normalizedMime = attachment.mimeType.orEmpty().substringBefore(';').trim().lowercase()
    if (normalizedMime.isBlank()) {
        return ThreadComposerAttachmentRemoval(accepted = false, reason = "missing_mime_type")
    }
    if (normalizedMime.any(Char::isISOControl)) {
        return ThreadComposerAttachmentRemoval(accepted = false, reason = "invalid_mime_type")
    }
    val nameExtension = threadComposerAttachmentExtension(attachment.fileName)
    val refExtension = threadComposerAttachmentExtension(normalizedRef.second)
    val extensions = listOf(nameExtension, refExtension).filter(String::isNotBlank)
    val hasVideoExtension = extensions.any { it in RaftFilePreviewVideoExtensions }
    val hasImageExtension = extensions.any { it in ThreadComposerImageFileExtensions }
    val hasKnownNonImageExtension =
        extensions.any { it !in ThreadComposerImageFileExtensions && it !in RaftFilePreviewVideoExtensions }
    val isVideoMime = normalizedMime.startsWith("video/")
    val isImageMime = normalizedMime.startsWith("image/")

    // A tuple that disagrees about its media type is not safe to retire.  In particular, do not
    // trust an image MIME/name when the actual ref ends in a video suffix (or the reverse).
    if ((isImageMime && hasVideoExtension) || (isVideoMime && hasImageExtension)) {
        return ThreadComposerAttachmentRemoval(accepted = false, reason = "media_type_conflict")
    }
    if (
        (isImageMime && hasKnownNonImageExtension) ||
            (isVideoMime && hasKnownNonImageExtension) ||
            (!isImageMime && !isVideoMime && (hasImageExtension || hasVideoExtension))
    ) {
        return ThreadComposerAttachmentRemoval(accepted = false, reason = "media_type_conflict")
    }

    // Videos and non-image files may be removed from the draft, but they never qualify for the
    // image temporary-file retirement bridge.
    if (isVideoMime || hasVideoExtension || !isImageMime) {
        return ThreadComposerAttachmentRemoval(accepted = true)
    }

    // A sibling row can still own the same physical object.  Removing this tile is valid, but
    // retiring the ref would strand the sibling; compare canonical paths rather than raw URI
    // spelling so `/cache/x.jpg` and `file:///cache/x.jpg` cannot bypass the fence.
    val siblingOwnsRef =
        attachments.any { sibling ->
            if (sibling.id.trim() == normalizedId) {
                false
            } else {
                val siblingRawRef = sibling.fileRef?.trim()?.takeIf { it.isNotBlank() }
                // A malformed sibling spelling is conservatively treated as a holder when it is
                // byte-for-byte the same ref.  Otherwise compare canonical paths; URI/path
                // aliases cannot evade the shared-physical-file fence.
                siblingRawRef == normalizedRef.first ||
                    siblingRawRef?.let(::normalizeThreadComposerOwnedFileRef)?.second == normalizedRef.second
            }
        }
    if (siblingOwnsRef) {
        return ThreadComposerAttachmentRemoval(accepted = true)
    }
    return ThreadComposerAttachmentRemoval(accepted = true, fileRefToRetire = normalizedRef.first)
}

/** Identity of one cross-process composer-image event batch. */
internal data class ThreadComposerImageEventBatchKey(
    val sessionId: String,
    val threadKey: String,
    val groupId: String
)

/** Parsed event retained by the batch accumulator until the whole N/N group is present. */
internal data class ThreadComposerImageEventBatchItem(
    val eventData: JSONObject,
    val payload: RaftFilePreviewComposerImageEventPayload,
    val replaceAttachmentId: String? = null
) {
    val actionId: String
        get() = payload.actionId
    val fileRef: String
        get() = payload.fileRef
    val groupIndex: Int
        get() = payload.groupIndex ?: 0

    /** All fields which affect ownership/upload semantics, excluding JSONObject object identity. */
    internal val contentKey: String
        get() =
            listOf(
                payload.previewSessionId,
                payload.threadKey,
                payload.action,
                payload.fileRef,
                payload.previewUri,
                payload.fileName,
                payload.mimeType,
                payload.source,
                payload.compressed.toString(),
                payload.sizeBytes?.toString().orEmpty(),
                payload.groupId.orEmpty(),
                payload.groupIndex?.toString().orEmpty(),
                payload.groupTotal?.toString().orEmpty(),
                replaceAttachmentId.orEmpty()
            ).joinToString("\u0000")
}

internal sealed interface ThreadComposerImageEventBatchOffer {
    data object Added : ThreadComposerImageEventBatchOffer
    data object Duplicate : ThreadComposerImageEventBatchOffer
    data object Rejected : ThreadComposerImageEventBatchOffer
    data class Complete(val events: List<ThreadComposerImageEventBatchItem>) : ThreadComposerImageEventBatchOffer
}

/**
 * Pure N/N event accumulator used by the Thread consumer.
 *
 * It freezes session/thread/group identity and expected count at construction.  No caller may
 * upload or claim a member until [offer] returns [Complete].  Same-index replays with identical
 * content are idempotent; index/action/ref conflicts poison the whole accumulator.
 */
internal class ThreadComposerImageEventBatchAccumulator(
    val key: ThreadComposerImageEventBatchKey,
    val expectedCount: Int
) {
    private val itemsByIndex = linkedMapOf<Int, ThreadComposerImageEventBatchItem>()
    private val actionIds = mutableSetOf<String>()
    private val fileRefs = mutableSetOf<String>()
    private var rejected = false

    val isRejected: Boolean
        get() = rejected

    val isComplete: Boolean
        get() = !rejected && itemsByIndex.size == expectedCount &&
            (0 until expectedCount).all(itemsByIndex::containsKey)

    fun offer(item: ThreadComposerImageEventBatchItem): ThreadComposerImageEventBatchOffer {
        if (rejected || expectedCount <= 0) return ThreadComposerImageEventBatchOffer.Rejected
        val payload = item.payload
        val actualKey =
            ThreadComposerImageEventBatchKey(
                sessionId = payload.previewSessionId.trim(),
                threadKey = payload.threadKey.trim(),
                groupId = payload.groupId.orEmpty().trim()
            )
        val actualTotal = payload.groupTotal ?: 1
        val actualIndex = payload.groupIndex ?: 0
        if (
            actualKey != key ||
                actualTotal != expectedCount ||
                actualIndex !in 0 until expectedCount ||
                item.actionId.isBlank() ||
                item.fileRef.isBlank()
        ) {
            rejected = true
            return ThreadComposerImageEventBatchOffer.Rejected
        }

        val existing = itemsByIndex[actualIndex]
        if (existing != null) {
            return if (existing.contentKey == item.contentKey) {
                ThreadComposerImageEventBatchOffer.Duplicate
            } else {
                rejected = true
                ThreadComposerImageEventBatchOffer.Rejected
            }
        }
        if (item.actionId in actionIds || item.fileRef in fileRefs) {
            rejected = true
            return ThreadComposerImageEventBatchOffer.Rejected
        }
        itemsByIndex[actualIndex] = item
        actionIds += item.actionId
        fileRefs += item.fileRef
        return if (isComplete) {
            ThreadComposerImageEventBatchOffer.Complete(
                events = (0 until expectedCount).mapNotNull(itemsByIndex::get)
            )
        } else {
            ThreadComposerImageEventBatchOffer.Added
        }
    }

    fun eventsInIndexOrder(): List<ThreadComposerImageEventBatchItem> =
        if (isComplete) (0 until expectedCount).mapNotNull(itemsByIndex::get) else emptyList()

    fun abort() {
        rejected = true
        itemsByIndex.clear()
        actionIds.clear()
        fileRefs.clear()
    }
}

/**
 * Desktop paste: each copied image (the host's clipboard PNG) goes through the host image
 * compressor unless [originalImage] is on, as an editor image does on mobile. Finder files keep
 * their bytes. A failed compression keeps the pasted PNG (the paste still works); a successful
 * one retires the PNG it replaced.
 */
internal suspend fun threadComposerCompressPastedImages(
    files: List<PlatformFile>,
    originalImage: Boolean,
    compress: suspend (PlatformFile) -> PlatformFile?,
    retire: (List<String>) -> Unit,
    log: (String) -> Unit = {},
): List<PlatformFile> {
    if (originalImage) return files
    val replaced = mutableListOf<String>()
    val prepared =
        files.map { file ->
            val sourceRef = file.fileRef?.trim().orEmpty()
            if (file.source != ThreadComposerClipboardImageSource || sourceRef.isEmpty()) return@map file
            val compressed = compress(file)?.takeIf { !it.fileRef.isNullOrBlank() && it.fileRef != sourceRef }
            log("thread_attachment_paste_compress result=${if (compressed == null) "kept_original" else "compressed"}")
            if (compressed == null) {
                file
            } else {
                replaced += sourceRef
                compressed
            }
        }
    if (replaced.isNotEmpty()) retire(replaced)
    return prepared
}

/**
 * File picks never compress images and never surface the original-image toggle. 1.11 added
 * native JPEG compression on the generic attachFile path; product rolled that back so a File
 * JPEG stays its source bytes and hits the shared size gate. Image/camera picks still skip
 * compression here: they enter the editor first and are finalized after confirmation.
 * [action] and [originalImage] stay on the signature so the picker-admission freeze call site
 * does not change; neither argument can enable compression anymore.
 */
@Suppress("UNUSED_PARAMETER")
internal fun shouldCompressThreadAttachmentPickerImages(
    action: String,
    originalImage: Boolean,
): Boolean = false

/**
 * A generic picker can return a readable subset together with a compression error (HTTP-like
 * `206`).  Compression is an all-or-nothing policy: accepting that subset would silently send
 * some images compressed and leave the failed image out of the user's selection.  Keep the
 * response inspection pure so every host envelope (top-level fields or `bodyText`) follows the
 * same fail-closed rule.
 */
internal fun threadAttachmentPickerHasCompressionFailure(response: JSONObject?): Boolean {
    if (response == null) return false

    fun hasCompressionError(entries: JSONArray?): Boolean {
        if (entries == null) return false
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index) ?: continue
            if (entry.optString("errorCode").trim() == RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_ERROR_CODE) {
                return true
            }
        }
        return false
    }

    if (response.optString("errorCode").trim() == RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_ERROR_CODE ||
        hasCompressionError(response.optJSONArray("errors"))
    ) {
        return true
    }
    val body =
        response.optString("bodyText")
            .trim()
            .takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
            ?: return false
    return body.optString("errorCode").trim() == RAFT_FILE_PREVIEW_IMAGE_COMPRESSION_ERROR_CODE ||
        hasCompressionError(body.optJSONArray("errors"))
}

/**
 * Collect every temporary ref a native picker exposed in a failed compression envelope.  Hosts
 * normally put successful subset refs in `files`; a failed item may also carry a ref in `errors`
 * or a compatibility `fileRefs` array.  The native retirement bridge performs the cache-root
 * admission check, so this helper deliberately does not trust the ref's scheme/path here.
 */
internal fun threadAttachmentPickerCompressionFailureFileRefs(response: JSONObject?): Set<String> {
    if (response == null) return emptySet()
    val refs = linkedSetOf<String>()

    fun collectArray(array: JSONArray?) {
        if (array == null) return
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index)
            if (entry != null) {
                listOf("fileRef", "temporaryFileRef", "sourceFileRef")
                    .forEach { key ->
                        entry.optString(key).trim().takeIf { it.isNotBlank() }?.let(refs::add)
                    }
                // A few hosts wrap the actual item under `file`; retain that compatibility shape
                // without recursively walking arbitrary payload objects.
                entry.optJSONObject("file")?.optString("fileRef")
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
                    ?.let(refs::add)
            } else {
                array.optString(index)?.trim()?.takeIf { it.isNotBlank() }?.let(refs::add)
            }
        }
    }

    fun collectEnvelope(envelope: JSONObject) {
        collectArray(envelope.optJSONArray("files"))
        collectArray(envelope.optJSONArray("errors"))
        collectArray(envelope.optJSONArray("fileRefs"))
        listOf("fileRef", "temporaryFileRef", "sourceFileRef")
            .forEach { key ->
                envelope.optString(key).trim().takeIf { it.isNotBlank() }?.let(refs::add)
            }
    }

    collectEnvelope(response)
    response.optString("bodyText")
        .trim()
        .takeIf { it.isNotBlank() }
        ?.let { raw -> runCatching { JSONObject(raw) }.getOrNull() }
        ?.let(::collectEnvelope)
    return refs
}

internal fun raftComposerImagePickerFilesAreStrictImages(files: List<PlatformFile>): Boolean =
    files.isNotEmpty() &&
        files.all { file ->
            raftComposerImagePickerIsStrictImage(
                fileName = file.fileName,
                mimeType = file.mimeType.orEmpty(),
            )
        }
/**
 * Synchronously ensures [composerDraftViewModel] has started the exact `(instanceId, draftKey)`
 * session before [ThreadComposerRoute] renders its first frame. [SharedThreadComposerDraftStore]'s
 * `Start` reduction and persistence read are synchronous in memory, so calling this during
 * composition (guarded by an O(1) identity equality check) eliminates the Frame-1 blank
 * placeholder flash while staying idempotent across recompositions.
 */
internal fun ensureThreadComposerDraftStarted(
    composerDraftViewModel: SharedThreadComposerDraftViewModel,
    composer: RaftThreadComposerPayload,
    draftKey: String?,
    serverId: String? = null,
) {
    val normalizedDraftKey = draftKey?.takeIf { it.isNotBlank() }
    val normalizedServerId = serverId?.trim()?.takeIf { it.isNotBlank() }
    val current = composerDraftViewModel.state.value
    if (current.instanceId == composer.instanceId && current.draftKey == normalizedDraftKey) {
        if (normalizedServerId != null && current.serverId != normalizedServerId) {
            composerDraftViewModel.dispatch(SharedThreadComposerDraftIntent.SetServerId(normalizedServerId))
        }
        return
    }
    composerDraftViewModel.dispatch(
        SharedThreadComposerDraftIntent.Start(
            composer = composer,
            draftKey = normalizedDraftKey,
            serverId = normalizedServerId,
        )
    )
}

internal class ThreadComposerRouteArgs(
    val baseComposerState: RaftThreadComposerPayload,
    val composerDraftViewModel: SharedThreadComposerDraftViewModel,
    val renderedPayload: RaftThreadScreenPayload,
    val timelineSlice: ThreadTimelineSlice,
    val resolvedAuxiliaryThreadId: String?,
    val surface: ThreadComposerSurface,
    val memberSuggestionsFlow: Flow<SharedMembersMemberSuggestionSlice>,
    val channelSuggestionsFlow: Flow<SharedMembersChannelSuggestionSlice>,
    val agentStatusResolver: RaftAgentStatusResolver,
    val onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    val onDropFiles: (ThreadComposerFileDrop) -> Unit,
    val onSendRequest: (ThreadComposerSendRequest) -> ThreadComposerSendAdmission,
    val insertMentionRequest: ThreadComposerInsertMentionRequest? = null,
    val onInsertMentionConsumed: (ThreadComposerInsertMentionRequest) -> Unit = {},
    val onSuggestionDemandChanged: (ThreadComposerSuggestionDemand) -> Unit = {},
    val composerSendKeyEnabled: Boolean = false,
    val composerSendKey: build.raft.app.data.RaftComposerSendKey = build.raft.app.data.RaftComposerSendKey.Default,
    val onKeyboardHeightChange: (Float) -> Unit = {},
    val adaptiveNativeEditingStateReader: RaftTextFieldNativeEditingStateReader? = null,
    val removedAppBot: RaftAppBotIdentity? = null,
    val autofocusOnOpen: ComposerFocusOnOpen? = null,
    val optimisticPendingAccess: Boolean = false,
    val dmAgentPeerId: String? = null,
    val storeScope: build.raft.app.data.RaftShellStoreScope = build.raft.app.data.RaftShellStoreScope.Legacy,
)

@Composable
internal fun ThreadComposerRouteFromArgs(
    args: ThreadComposerRouteArgs,
    removedAppBotOverride: RaftAppBotIdentity? = args.removedAppBot,
) {
    ThreadComposerRoute(
        baseComposerState = args.baseComposerState,
        composerDraftViewModel = args.composerDraftViewModel,
        renderedPayload = args.renderedPayload,
        timelineSlice = args.timelineSlice,
        resolvedAuxiliaryThreadId = args.resolvedAuxiliaryThreadId,
        surface = args.surface,
        memberSuggestionsFlow = args.memberSuggestionsFlow,
        channelSuggestionsFlow = args.channelSuggestionsFlow,
        agentStatusResolver = args.agentStatusResolver,
        onEvent = args.onEvent,
        onDropFiles = args.onDropFiles,
        onSendRequest = args.onSendRequest,
        insertMentionRequest = args.insertMentionRequest,
        onInsertMentionConsumed = args.onInsertMentionConsumed,
        onSuggestionDemandChanged = args.onSuggestionDemandChanged,
        composerSendKeyEnabled = args.composerSendKeyEnabled,
        composerSendKey = args.composerSendKey,
        onKeyboardHeightChange = args.onKeyboardHeightChange,
        adaptiveNativeEditingStateReader = args.adaptiveNativeEditingStateReader,
        removedAppBot = removedAppBotOverride,
        autofocusOnOpen = args.autofocusOnOpen,
        optimisticPendingAccess = args.optimisticPendingAccess,
        dmAgentPeerId = args.dmAgentPeerId,
        storeScope = args.storeScope,
    )
}

@Composable
internal fun ThreadComposerRoute(
    baseComposerState: RaftThreadComposerPayload,
    composerDraftViewModel: SharedThreadComposerDraftViewModel,
    renderedPayload: RaftThreadScreenPayload,
    timelineSlice: ThreadTimelineSlice,
    resolvedAuxiliaryThreadId: String?,
    surface: ThreadComposerSurface,
    memberSuggestionsFlow: Flow<SharedMembersMemberSuggestionSlice>,
    channelSuggestionsFlow: Flow<SharedMembersChannelSuggestionSlice>,
    agentStatusResolver: RaftAgentStatusResolver,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    /** Files dropped on the composer (its drop zone): the page reads and admits them. */
    onDropFiles: (ThreadComposerFileDrop) -> Unit,
    onSendRequest: (ThreadComposerSendRequest) -> ThreadComposerSendAdmission,
    insertMentionRequest: ThreadComposerInsertMentionRequest? = null,
    onInsertMentionConsumed: (ThreadComposerInsertMentionRequest) -> Unit = {},
    onSuggestionDemandChanged: (ThreadComposerSuggestionDemand) -> Unit = {},
    composerSendKeyEnabled: Boolean = false,
    composerSendKey: build.raft.app.data.RaftComposerSendKey = build.raft.app.data.RaftComposerSendKey.Default,
    onKeyboardHeightChange: (Float) -> Unit,
    adaptiveNativeEditingStateReader: RaftTextFieldNativeEditingStateReader? = null,
    /** A removed App Bot's DM (or a thread in it): notice above a disabled composer. */
    removedAppBot: RaftAppBotIdentity? = null,
    /** Focus the composer when the conversation opens (ComposerAutofocusPolicy.kt). */
    autofocusOnOpen: ComposerFocusOnOpen? = null,
    /** True while rendering optimistically before access resolution finishes. */
    optimisticPendingAccess: Boolean = false,
    /** Peer agent id in an agent DM, for composer notices (retired runtime, slock #16830). */
    dmAgentPeerId: String? = null,
    storeScope: build.raft.app.data.RaftShellStoreScope = build.raft.app.data.RaftShellStoreScope.Legacy,
) {
    if (removedAppBot != null) {
        // The editor never mounts, so the saved draft stays in the store untouched.
        ThreadRemovedAppBotReadOnlyComposer(handle = removedAppBot.handle)
        return
    }
    // Subscribe to StateFlow emissions while also reading `.value` synchronously: when the parent
    // called `ensureThreadComposerDraftStarted(...)` earlier in this exact composition pass (for
    // example when a reply thread or joint channel refines `expectedDraftKey` mid-load),
    // `collectAsState()` still returns the previous emission for 1 frame. Falling back to the
    // stale collected value would fail `threadComposerEditorReadyToMount`, flash
    // `ThreadComposerRestingHeightPlaceholder`, detach `BasicTextField`, and dismiss the IME.
    val collectedDraftState by composerDraftViewModel.state.collectAsState()
    val liveDraftState = composerDraftViewModel.state.value
    val composerDraftState =
        if (liveDraftState != collectedDraftState) {
            liveDraftState
        } else {
            collectedDraftState
        }
    // The editor mounts as soon as its draft is loaded, also while the push slide runs, so the
    // composer slides in with the page (artin 11-22, 1.28). Holding it back until the slide
    // settled (#5320) left an empty strip sliding in and the input box popping in last; a static
    // at-rest copy during the slide is the 1.29 follow-up (#proj-mobile:#277).
    val expectedDraftKey = remember(surface) { surface.threadComposerDraftKey() }
    val restingHeightKey = surface.threadComposerRestingHeightKey()
    if (
        !threadComposerEditorReadyToMount(
            composerInstanceId = baseComposerState.instanceId,
            expectedDraftKey = expectedDraftKey,
            draftState = composerDraftState,
        )
    ) {
        // Reserve the editor's resting height while it waits to mount, so the message list above
        // is laid out at its final height on the first frame. Returning nothing here made the
        // bottom-pinned list jump up ~76pt one frame later on every channel entry.
        ThreadComposerRestingHeightPlaceholder(surface)
        return
    }
    val composerState =
        remember(
            baseComposerState,
            composerDraftState,
            renderedPayload.canSend,
            resolvedAuxiliaryThreadId,
            optimisticPendingAccess,
        ) {
            baseComposerState.withThreadComposerDraftState(
                draftState = composerDraftState,
                renderedPayload = renderedPayload,
                resolvedAuxiliaryThreadId = resolvedAuxiliaryThreadId,
                optimisticPendingAccess = optimisticPendingAccess,
            )
        }
    val composerUiState =
        composerState.toThreadComposerUiState().copy(
            structuredMentionNames = composerDraftState.structuredMentions.map { it.name },
            structuredMentions = composerDraftState.structuredMentions,
        )
    val composerAtRest = composerUiState.isThreadComposerAtRest()
    // The personal assistant's otter on this composer's frame edge, when the conversation has one.
    val assistantOtter = LocalThreadAssistantOtter.current
    val frameEdge: (@Composable (Boolean, Boolean, Dp) -> Unit)? =
        remember(assistantOtter) {
            assistantOtter?.let { otter ->
                val edge: @Composable (Boolean, Boolean, Dp) -> Unit = { composing, focused, stackedAbove ->
                    ThreadAssistantOtterFrameEdge(otter, composing, focused, stackedAbove)
                }
                edge
            }
        }
    val composerExpandState = LocalThreadComposerExpandState.current
    val composerExpanded =
        composerExpandState?.isExpanded(
            conversationKey = surface.expandConversationKey,
            canExpand = threadComposerCanExpand(expandable = true, windowWidthDp = raftWindowWidth()),
        ) == true
    // The assistant's DM in its panel: the conversation it was opened from, a chip above the
    // composer (web MessageInput's accessory row, `gap-1.5`), until × or the next message with text.
    Column(Modifier.fillMaxWidth().then(if (composerExpanded) Modifier.fillMaxHeight() else Modifier)) {
        ThreadDmAgentRuntimeRetiredNotice(
            dmAgentPeerId = dmAgentPeerId,
            renderedPayload = renderedPayload,
            agentStatusResolver = agentStatusResolver,
            storeScope = storeScope,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        surface.assistantContext?.let { attachment ->
            attachment.context?.let { context ->
                ThreadAssistantContextChip(
                    context = context,
                    onRemove = attachment::detach,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
        }
        // Editing a sent message (design b): the editing bar, or why an ended edit's text is here.
        LocalThreadMessageMutationHost.current?.let { host ->
            ThreadMessageEditAccessory(host, Modifier.padding(bottom = 6.dp))
        }
        // Web MessageInput's drop zone: files dragged over the composer light it up; a drop attaches
        // them as the attach button does.
        ThreadComposerFileDropZone(
            enabled = composerUiState.enabled && composerUiState.attachmentActionsEnabled && surface.sendChannelId != null,
            onDropFiles = onDropFiles,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (composerExpanded) Modifier.weight(1f) else Modifier)
                    .onSizeChangedDp { size ->
                        if (composerAtRest && !composerExpanded) {
                            ThreadComposerRestingHeight.record(restingHeightKey, size.height)
                        }
                    }
        ) {
        ThreadComposerContentWithSuggestions(
            surface = surface,
            state = composerUiState,
            threadMessages = timelineSlice.messages,
            originMessage = renderedPayload.originMessage,
            payloadMembers = renderedPayload.members,
            payloadMemberCandidates = renderedPayload.memberCandidates,
            prioritizeThreadParticipants = renderedPayload.shouldPrioritizeThreadMentionParticipants(),
            memberScopedMentions = renderedPayload.threadComposerMemberScopedMentions(),
            serverId = composerDraftState.serverId ?: storeScope.initialServerId,
            storeScope = storeScope,
            memberSuggestionsFlow = memberSuggestionsFlow,
            channelSuggestionsFlow = channelSuggestionsFlow,
            agentStatusResolver = agentStatusResolver,
            onEvent = onEvent,
            onSendRequest = onSendRequest,
            insertMentionRequest = insertMentionRequest,
            onInsertMentionConsumed = onInsertMentionConsumed,
            onSuggestionDemandChanged = onSuggestionDemandChanged,
            composerSendKeyEnabled = composerSendKeyEnabled,
            composerSendKey = composerSendKey,
            onKeyboardHeightChange = onKeyboardHeightChange,
            contentPaddingTop = 0.dp,
            contentPaddingBottom = 0.dp,
            adaptiveNativeEditingStateReader = adaptiveNativeEditingStateReader,
            frameEdge = frameEdge,
            autofocusOnOpen = autofocusOnOpen,
        )
        }
    }
}

/**
 * The DM with an App Bot removed from this server, and threads in it (botiverse/slock #11303
 * `RemovedAppBotDmNotice` over #11321 `ReadOnlyComposer`): a raft-ui warning Banner that says why
 * and where an admin adds the Bot back, 8dp above the one-line read-only composer ("Chat is
 * unavailable"; no typing, attachments, As Task or send). Web links "Settings › Applications" for
 * people who can manage Apps; the phone has no server Apps settings, so everyone reads plain text.
 */
@Composable
internal fun ThreadRemovedAppBotReadOnlyComposer(handle: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftBanner(
            description = stringResource(Res.string.thread_app_bot_removed_notice, handle.removePrefix("@")),
            status = RaftBannerStatus.Warning,
        )
        RaftReadOnlyComposer(text = stringResource(Res.string.thread_composer_chat_unavailable))
    }
}

/**
 * The composer's measured height at rest (empty draft, no attachments/actions/suggestions), per
 * composer surface kind, for the process lifetime. The pre-mount placeholder uses it so the
 * first frame already has the final list height; [DEFAULT_DP] covers the first open.
 */
internal object ThreadComposerRestingHeight {
    const val DEFAULT_DP = 76
    private val lock = SynchronizedObject()
    private val byKey = mutableMapOf<String, Int>()

    fun get(key: String): Int = synchronized(lock) { byKey[key] } ?: DEFAULT_DP

    fun record(key: String, heightDp: Int) {
        if (heightDp <= 0) return
        synchronized(lock) { byKey[key] = heightDp }
    }

    internal fun clearForTest() {
        synchronized(lock) { byKey.clear() }
    }
}

internal fun ThreadComposerSurface.threadComposerRestingHeightKey(): String = "$kind|$showTaskButton"

/**
 * The server a page's composer uploads belong to: the page's own (its shell scope's, else the
 * server its reply cache was captured for), the session's selection only when neither is known.
 */
internal fun threadComposerUploadOwnerServerId(
    shellServerId: String?,
    pageServerId: String?,
    sessionServerId: String?
): String? =
    listOf(shellServerId, pageServerId, sessionServerId).firstNotNullOfOrNull { id ->
        id?.trim()?.takeIf(String::isNotBlank)
    }

/**
 * The server a thread page reads per-server state for (feature flags, member directory): the
 * session's once captured, the shell's before, so the first frames already have a server.
 */
internal fun threadPageServerId(sessionServerId: String?, shellServerId: String?): String? =
    sessionServerId?.trim()?.takeIf { it.isNotBlank() } ?: shellServerId?.trim()?.takeIf { it.isNotBlank() }

/** The composer's slot at its resting height, before the editor itself can mount. */
@Composable
internal fun ThreadComposerRestingHeightPlaceholder(surface: ThreadComposerSurface) {
    Spacer(
        Modifier.fillMaxWidth()
            .height(ThreadComposerRestingHeight.get(surface.threadComposerRestingHeightKey()).dp)
            .testTag(ThreadComposerRestingHeightPlaceholderTestTag)
    )
}

internal const val ThreadComposerRestingHeightPlaceholderTestTag = "thread-composer-resting-placeholder"

/**
 * Whether the composer's dock keeps its slot while the footer is not decided yet: the timeline can
 * show (a cached frame while access refreshes) before the composer may mount, and an empty footer
 * then let the bottom-pinned list jump up by the composer's height a few frames after it appeared.
 * Only while a composer is still expected — never under an access error, a closed conversation or
 * another tab.
 */
internal fun threadReservesPendingComposerSlot(
    accessResolution: ThreadAccessResolution,
    payloadStatus: String,
    joined: Boolean,
    showComposer: Boolean,
    selectedTab: String?,
    composerLocked: Boolean
): Boolean =
    accessResolution != ThreadAccessResolution.Error &&
        accessResolution != ThreadAccessResolution.NoPermission &&
        payloadStatus != "error" &&
        !composerLocked &&
        shouldShowThreadComposerForTab(joined = joined, showComposer = showComposer, selectedTab = selectedTab)

internal fun ThreadComposerUiState.isThreadComposerAtRest(): Boolean =
    seedText.isBlank() &&
        pendingAttachments.isEmpty() &&
        pendingMentionActions.isEmpty() &&
        unresolvedMentionHandles.isEmpty() &&
        deliveryWarnings.isEmpty() &&
        statusLabel == null &&
        memberSuggestions.isEmpty() &&
        channelSuggestions.isEmpty()

/**
 * A restored draft is read synchronously by the persistence slice during Start, but Start itself
 * is dispatched from a launch effect. Mounting the native editor before that transition lets its
 * initial empty callback race the restored String projection and can leave native placeholder
 * drawing on top of restored text. Keep the editor unmounted until the store owns the exact
 * conversation draft session; later programmatic edits continue through editor commands.
 */
internal fun threadComposerEditorReadyToMount(
    composerInstanceId: String,
    expectedDraftKey: String?,
    draftState: SharedThreadComposerDraftState,
    pageInMotion: Boolean = false,
): Boolean =
    !pageInMotion &&
        composerInstanceId.isNotBlank() &&
        expectedDraftKey != null &&
        draftState.instanceId == composerInstanceId &&
        draftState.draftKey == expectedDraftKey

@Composable
internal fun ThreadComposerContentWithSuggestions(
    surface: ThreadComposerSurface,
    state: ThreadComposerUiState,
    threadMessages: List<RaftThreadMessageItem>,
    originMessage: RaftThreadMessageItem?,
    payloadMembers: List<RaftThreadMemberItem>,
    payloadMemberCandidates: List<RaftThreadMemberItem>,
    prioritizeThreadParticipants: Boolean,
    memberSuggestionsFlow: Flow<SharedMembersMemberSuggestionSlice>,
    channelSuggestionsFlow: Flow<SharedMembersChannelSuggestionSlice>,
    agentStatusResolver: RaftAgentStatusResolver,
    onEvent: (action: String, value: String?, asTask: Boolean?, attachmentId: String?) -> Unit,
    onSendRequest: (ThreadComposerSendRequest) -> ThreadComposerSendAdmission,
    insertMentionRequest: ThreadComposerInsertMentionRequest? = null,
    onInsertMentionConsumed: (ThreadComposerInsertMentionRequest) -> Unit = {},
    onSuggestionDemandChanged: (ThreadComposerSuggestionDemand) -> Unit = {},
    composerSendKeyEnabled: Boolean = false,
    composerSendKey: build.raft.app.data.RaftComposerSendKey = build.raft.app.data.RaftComposerSendKey.Default,
    onKeyboardHeightChange: (Float) -> Unit,
    contentPaddingTop: Dp,
    contentPaddingBottom: Dp,
    adaptiveNativeEditingStateReader: RaftTextFieldNativeEditingStateReader? = null,
    frameEdge: (@Composable (composing: Boolean, focused: Boolean, stackedAbove: Dp) -> Unit)? = null,
    autofocusOnOpen: ComposerFocusOnOpen? = null,
    memberScopedMentions: Boolean = false,
    serverId: String? = null,
    storeScope: RaftShellStoreScope = RaftShellStoreScope.Legacy,
    sharedStoresOverride: RaftSharedStoreProvider? = null,
    localHomeStateOverride: SharedHomeState? = null,
    localConversationDirectoryOverride: SharedConversationDirectoryState? = null,
    localServerMembersStateOverride: SharedServerMembersState? = null,
) {
    val sharedStores = sharedStoresOverride ?: RaftSharedStoreRegistry.currentOrNull()
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val homeStore = remember(sharedStores, storeScope) { sharedStores?.sharedHomeStore(storeScope) }
    val collectedHomeState = homeStore?.state?.collectAsState()?.value
    val effectiveHomeState = localHomeStateOverride ?: homeStore?.state?.value ?: collectedHomeState
    val directoryFlow =
        remember(sharedStores, storeScope, cleanServerId) {
            cleanServerId
                ?.let { id -> sharedStores?.conversationIdentityProvider(storeScope)?.observeServer(ServerId(id)) }
                ?: flowOf(SharedConversationDirectoryState())
        }
    val collectedDirectoryState by directoryFlow.collectAsState(SharedConversationDirectoryState())
    val effectiveDirectoryState = localConversationDirectoryOverride ?: collectedDirectoryState
    val serverMembersStore =
        remember(sharedStores, storeScope, cleanServerId) {
            cleanServerId?.let { id -> sharedStores?.existingServerMembersStoreOrNull(storeScope, ServerId(id)) }
        }
    val collectedServerMembersState = serverMembersStore?.state?.collectAsState()?.value
    val effectiveServerMembersState =
        localServerMembersStateOverride ?: serverMembersStore?.state?.value ?: collectedServerMembersState

    val initialMemberSlice =
        (memberSuggestionsFlow as? StateFlow<SharedMembersMemberSuggestionSlice>)?.value
            ?: SharedMembersMemberSuggestionSlice()
    val rawMemberSuggestionSlice by memberSuggestionsFlow.collectAsState(initialMemberSlice)
    val mentionScopeChannelId = surface.mentionScopeChannelId
    val memberSuggestionSlice =
        remember(rawMemberSuggestionSlice, effectiveServerMembersState, cleanServerId, mentionScopeChannelId, memberScopedMentions) {
            if (
                rawMemberSuggestionSlice.status == SharedMembersLoadStatus.Idle &&
                rawMemberSuggestionSlice.suggestions.isEmpty() &&
                cleanServerId != null &&
                effectiveServerMembersState != null
            ) {
                val cachedSlice =
                    effectiveServerMembersState.memberSuggestionSlice(
                        serverId = ServerId(cleanServerId),
                        mentionChannelId = mentionScopeChannelId,
                        memberScopedMentions = memberScopedMentions,
                    )
                if (cachedSlice.status == SharedMembersLoadStatus.Loaded || cachedSlice.suggestions.isNotEmpty()) {
                    cachedSlice
                } else {
                    rawMemberSuggestionSlice
                }
            } else {
                rawMemberSuggestionSlice
            }
        }
    val initialChannelSlice =
        (channelSuggestionsFlow as? StateFlow<SharedMembersChannelSuggestionSlice>)?.value
            ?: SharedMembersChannelSuggestionSlice()
    val channelSuggestionSlice by channelSuggestionsFlow.collectAsState(initialChannelSlice)
    val channelJointServers = LocalRaftChannelJointServers.current
    val loadedMemberSuggestions =
        remember(memberSuggestionSlice.suggestions, threadMessages, originMessage, prioritizeThreadParticipants, channelJointServers) {
            val threadParticipantRanks =
                threadMentionParticipantRanks(
                    threadMessages = threadMessages,
                    originMessage = originMessage,
                    prioritizeThreadParticipants = prioritizeThreadParticipants
                )
            memberSuggestionSlice.suggestions
                .sortForThreadMentionParticipants(threadParticipantRanks)
                .map { suggestion ->
                    suggestion.toRaftComposerMemberItem(
                        inThread = suggestion.isThreadMentionParticipant(threadParticipantRanks),
                        knownServers = channelJointServers,
                    )
                }
        }
    val channelSuggestionPublicPageLive =
        (effectiveHomeState?.content as? SharedHomeContentState.Content)
            ?.snapshot
            ?.takeIf { it.server.id.value.trim() == cleanServerId }
            ?.server
            ?.publicPageLive == true
    val loadedChannelSuggestions =
        remember(channelSuggestionSlice.suggestions, cleanServerId, channelSuggestionPublicPageLive) {
            channelSuggestionSlice.suggestions.map { suggestion ->
                RaftComposerChannelItem(
                    name = suggestion.name,
                    subtitle = suggestion.subtitle,
                    channelId = suggestion.channelId,
                    channelType = suggestion.channelType,
                    archived = suggestion.archived,
                    serverId = cleanServerId,
                    serverPublicPageLive = channelSuggestionPublicPageLive,
                )
            }
        }
    val localMemberSuggestions =
        remember(
            memberSuggestionSlice.status,
            cleanServerId,
            mentionScopeChannelId,
            memberScopedMentions,
            payloadMembers,
            threadMessages,
            originMessage,
            prioritizeThreadParticipants,
            effectiveServerMembersState,
            channelJointServers,
        ) {
            if (memberSuggestionSlice.status == SharedMembersLoadStatus.Loaded) {
                emptyList()
            } else {
                buildThreadComposerLocalMemberSuggestions(
                    serverId = cleanServerId,
                    mentionChannelId = mentionScopeChannelId,
                    memberScopedMentions = memberScopedMentions,
                    payloadMembers = payloadMembers,
                    threadMessages = threadMessages,
                    originMessage = originMessage,
                    prioritizeThreadParticipants = prioritizeThreadParticipants,
                    serverMembersState = effectiveServerMembersState,
                    knownServers = channelJointServers,
                )
            }
        }
    val localChannelSuggestions =
        remember(channelSuggestionSlice.status, cleanServerId, effectiveHomeState, effectiveDirectoryState) {
            if (channelSuggestionSlice.status == SharedMembersLoadStatus.Loaded) {
                emptyList()
            } else {
                buildThreadComposerLocalChannelSuggestions(
                    serverId = cleanServerId,
                    homeState = effectiveHomeState,
                    directoryState = effectiveDirectoryState,
                )
            }
        }
    var retainedMemberSuggestions by remember(surface) { mutableStateOf(emptyList<RaftComposerMemberItem>()) }
    var retainedChannelSuggestions by remember(surface) { mutableStateOf(emptyList<RaftComposerChannelItem>()) }
    LaunchedEffect(loadedMemberSuggestions, memberSuggestionSlice.status) {
        if (loadedMemberSuggestions.isNotEmpty() || memberSuggestionSlice.status == SharedMembersLoadStatus.Loaded) {
            retainedMemberSuggestions = loadedMemberSuggestions
        }
    }
    LaunchedEffect(loadedChannelSuggestions, channelSuggestionSlice.status) {
        if (loadedChannelSuggestions.isNotEmpty() || channelSuggestionSlice.status == SharedMembersLoadStatus.Loaded) {
            retainedChannelSuggestions = loadedChannelSuggestions
        }
    }
    val fallbackMemberSuggestions =
        remember(localMemberSuggestions, state.memberSuggestions) {
            mergeThreadComposerFallbackMemberSuggestions(localMemberSuggestions, state.memberSuggestions)
        }
    val fallbackChannelSuggestions =
        remember(localChannelSuggestions, state.channelSuggestions) {
            mergeThreadComposerFallbackChannelSuggestions(localChannelSuggestions, state.channelSuggestions)
        }
    val renderedMemberSuggestions =
        threadComposerRenderedSuggestions(
            loadedSuggestions = loadedMemberSuggestions,
            retainedSuggestions = retainedMemberSuggestions,
            fallbackSuggestions = fallbackMemberSuggestions,
            status = memberSuggestionSlice.status
        )
    val renderedChannelSuggestions =
        threadComposerRenderedSuggestions(
            loadedSuggestions = loadedChannelSuggestions,
            retainedSuggestions = retainedChannelSuggestions,
            fallbackSuggestions = fallbackChannelSuggestions,
            status = channelSuggestionSlice.status
        )
    val remoteBackingPresent = sharedStores != null && cleanServerId != null
    val effectiveMemberSliceStatus =
        if (memberSuggestionSlice.status == SharedMembersLoadStatus.Idle && remoteBackingPresent) {
            SharedMembersLoadStatus.InFlight
        } else {
            memberSuggestionSlice.status
        }
    val effectiveChannelSliceStatus =
        if (channelSuggestionSlice.status == SharedMembersLoadStatus.Idle && remoteBackingPresent) {
            SharedMembersLoadStatus.InFlight
        } else {
            channelSuggestionSlice.status
        }
    val pendingMentionTargets =
        remember(state.pendingMentionActions.isNotEmpty(), payloadMembers, payloadMemberCandidates) {
            if (state.pendingMentionActions.isNotEmpty()) {
                buildPendingMentionTargetMap(
                    payloadMembers = payloadMembers,
                    payloadMemberCandidates = payloadMemberCandidates,
                )
            } else {
                PendingMentionTargetMap.Empty
            }
        }
    val mentionFlagRevision by
        remember(sharedStores) {
            sharedStores?.serverFeatureFlags?.snapshotRevision
        }?.collectAsState() ?: remember { mutableStateOf(0L) }
    val mentionOverrideRevision by
        ProcessDiagnosticFeatureFlagOverrides.registry
            .revisionFor(MENTION_NICKNAMES_FEATURE_FLAG_KEY)
            .collectAsState()
    val mentionNicknamesEnabled =
        remember(sharedStores, cleanServerId, mentionFlagRevision, mentionOverrideRevision) {
            cleanServerId != null &&
                sharedStores?.serverFeatureFlags?.isMentionNicknamesEnabled(ServerId(cleanServerId)) == true
        }
    val mentionNicknamesConfig =
        remember(
            mentionNicknamesEnabled,
            state.structuredMentions,
            renderedMemberSuggestions,
            effectiveMemberSliceStatus,
            payloadMembers,
            payloadMemberCandidates,
            effectiveServerMembersState,
            effectiveHomeState,
            cleanServerId,
        ) {
            if (!mentionNicknamesEnabled) {
                null
            } else {
                val candidates =
                    renderedMemberSuggestions.mapNotNull { item ->
                        val id = item.memberId?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        val handle = item.handle.trim().removePrefix("@").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                        val type =
                            when (item.kind) {
                                MemberKind.Agent -> ComposerStructuredMentionAgentType
                                MemberKind.Human -> ComposerStructuredMentionUserType
                                MemberKind.External -> ComposerStructuredMentionExternalType
                                else -> return@mapNotNull null
                            }
                        ComposerMentionCandidate(
                            type = type,
                            id = id,
                            name = handle,
                            displayName = item.displayName.trim().takeIf { it.isNotEmpty() },
                        )
                    }
                val others = ArrayList<ThreadSendMessageMention>()
                val namesakeCandidates = ArrayList<MentionNamesakeCandidate>()
                val currentUser =
                    when (val homeContent = effectiveHomeState?.content) {
                        is SharedHomeContentState.Content -> homeContent.session.user
                        is SharedHomeContentState.Empty -> homeContent.session.user
                        is SharedHomeContentState.Loading -> homeContent.session?.user
                        is SharedHomeContentState.Error -> homeContent.session?.user
                        null -> null
                    }
                val currentUserName = currentUser?.name?.trim()?.takeIf { it.isNotEmpty() }
                if (currentUser != null && currentUser.id.isNotBlank() && currentUserName != null) {
                    others += ThreadSendMessageMention(ComposerStructuredMentionUserType, currentUser.id, currentUserName)
                    namesakeCandidates +=
                        MentionNamesakeCandidate(
                            type = ComposerStructuredMentionUserType,
                            id = currentUser.id,
                            handle = currentUserName,
                            displayName = currentUser.displayName,
                            isListed = true,
                        )
                }
                val serverDirectoryMembers =
                    cleanServerId?.let { id -> effectiveServerMembersState?.entryFor(ServerId(id))?.members }.orEmpty()
                for (profile in serverDirectoryMembers) {
                    val type =
                        when (profile.kind) {
                            MemberKind.Agent -> ComposerStructuredMentionAgentType
                            MemberKind.Human -> ComposerStructuredMentionUserType
                            else -> continue
                        }
                    val listed =
                        profile.kind != MemberKind.Agent ||
                            (profile.agentDeletedAt.isNullOrBlank() && profile.inMemberLists != false)
                    val cleanHandle = profile.handle.trim().removePrefix("@").trim()
                    if (cleanHandle.isEmpty()) continue
                    if (listed) {
                        others += ThreadSendMessageMention(type, profile.id.value, cleanHandle)
                    }
                    namesakeCandidates +=
                        MentionNamesakeCandidate(
                            type = type,
                            id = profile.id.value,
                            handle = cleanHandle,
                            displayName = profile.displayName,
                            isListed = listed,
                        )
                }
                fun addThreadMember(member: RaftThreadMemberItem) {
                    val type =
                        when {
                            member.kind.equals("agent", ignoreCase = true) -> ComposerStructuredMentionAgentType
                            member.kind.equals("human", ignoreCase = true) || member.kind.equals("user", ignoreCase = true) -> ComposerStructuredMentionUserType
                            else -> return
                        }
                    val cleanHandle = member.handle.trim().removePrefix("@").trim()
                    if (cleanHandle.isEmpty() || member.id.isBlank()) return
                    others += ThreadSendMessageMention(type, member.id, cleanHandle)
                    namesakeCandidates +=
                        MentionNamesakeCandidate(
                            type = type,
                            id = member.id,
                            handle = cleanHandle,
                            displayName = member.displayName,
                            isListed = true,
                        )
                }
                payloadMembers.forEach(::addThreadMember)
                payloadMemberCandidates.forEach(::addThreadMember)
                val owners = composerHandleOwners(candidates, others)
                val units = buildComposerMentionUnits(state.structuredMentions, candidates, namesakeCandidates)
                val rosterPending =
                    effectiveMemberSliceStatus == SharedMembersLoadStatus.InFlight ||
                        effectiveMemberSliceStatus == SharedMembersLoadStatus.Idle
                ThreadComposerMentionNicknamesConfig(
                    units = units,
                    allHandles = owners.keys,
                    owners = owners,
                    candidates = candidates,
                    rosterPending = rosterPending,
                    namesakeCandidates = namesakeCandidates,
                )
            }
        }
    val renderedState =
        remember(
            state,
            pendingMentionTargets,
            memberSuggestionSlice,
            effectiveMemberSliceStatus,
            renderedMemberSuggestions,
            channelSuggestionSlice,
            effectiveChannelSliceStatus,
            renderedChannelSuggestions,
            mentionNicknamesConfig,
        ) {
            state.copy(
                pendingMentionTargets = pendingMentionTargets,
                memberSuggestions = renderedMemberSuggestions,
                memberSuggestionsStatus = effectiveMemberSliceStatus,
                memberSuggestionsErrorCode = memberSuggestionSlice.errorCode,
                channelSuggestions = renderedChannelSuggestions,
                channelSuggestionsStatus = effectiveChannelSliceStatus,
                channelSuggestionsErrorCode = channelSuggestionSlice.errorCode,
                mentionNicknamesConfig = mentionNicknamesConfig,
            )
        }
    ThreadComposerContent(
        attachmentPreviewEnabled = true,
        surface = surface,
        state = renderedState,
        onEvent = onEvent,
        onSendRequest = onSendRequest,
        onKeyboardHeightChange = onKeyboardHeightChange,
        contentPaddingTop = contentPaddingTop,
        contentPaddingBottom = contentPaddingBottom,
        agentStatusResolver = agentStatusResolver,
        insertMentionRequest = insertMentionRequest,
        onInsertMentionConsumed = onInsertMentionConsumed,
        onSuggestionDemandChanged = onSuggestionDemandChanged,
        composerSendKeyEnabled = composerSendKeyEnabled,
        composerSendKey = composerSendKey,
        externalNativeEditingStateReader = adaptiveNativeEditingStateReader,
        frameEdge = frameEdge,
        autofocusOnOpen = autofocusOnOpen,
    )
}

internal fun RaftThreadScreenPayload.shouldPrioritizeThreadMentionParticipants(): Boolean =
    surfaceKind == RaftThreadSurfaceKind.DirectMessage ||
        parentChannelId.nonBlank() != null

internal fun List<SharedMembersMemberSuggestion>.sortForThreadMentionParticipants(
    threadMessages: List<RaftThreadMessageItem>,
    originMessage: RaftThreadMessageItem? = null,
    prioritizeThreadParticipants: Boolean
): List<SharedMembersMemberSuggestion> {
    val ranks =
        threadMentionParticipantRanks(
            threadMessages = threadMessages,
            originMessage = originMessage,
            prioritizeThreadParticipants = prioritizeThreadParticipants
        )
    return sortForThreadMentionParticipants(ranks)
}

private fun List<SharedMembersMemberSuggestion>.sortForThreadMentionParticipants(
    ranks: Map<String, Int>
): List<SharedMembersMemberSuggestion> {
    if (ranks.isEmpty()) return this
    fun List<SharedMembersMemberSuggestion>.sortGroup(): List<SharedMembersMemberSuggestion> =
        withIndex()
            .sortedWith(
                compareBy<IndexedValue<SharedMembersMemberSuggestion>>(
                    { indexed -> indexed.value.threadParticipantRank(ranks) },
                    { indexed -> indexed.index }
                )
            )
            .map { indexed -> indexed.value }
    val inThread = filter { it.isThreadMentionParticipant(ranks) }.sortGroup()
    val inThreadKeys = inThread.mapTo(mutableSetOf()) { it.threadMentionSuggestionKey() }
    val inChannel =
        filter { suggestion -> suggestion.inMentionChannel && suggestion.threadMentionSuggestionKey() !in inThreadKeys }
            .sortGroup()
    val inChannelKeys = inChannel.mapTo(mutableSetOf()) { it.threadMentionSuggestionKey() }
    val notInChannel =
        filter { suggestion ->
            val key = suggestion.threadMentionSuggestionKey()
            key !in inThreadKeys && key !in inChannelKeys
        }.sortGroup()
    return inThread + inChannel + notInChannel
}

private fun threadMentionParticipantRanks(
    threadMessages: List<RaftThreadMessageItem>,
    originMessage: RaftThreadMessageItem?,
    prioritizeThreadParticipants: Boolean
): Map<String, Int> {
    if (!prioritizeThreadParticipants || (threadMessages.isEmpty() && originMessage == null)) return emptyMap()
    return (listOfNotNull(originMessage) + threadMessages).recentThreadParticipantRanks()
}

private fun List<RaftThreadMessageItem>.recentThreadParticipantRanks(): Map<String, Int> {
    val ranks = LinkedHashMap<String, Int>()
    val seenAuthorIds = mutableSetOf<String>()
    var nextRank = 0
    for (message in asReversed()) {
        val authorId = message.authorId.trim().takeIf { it.isNotBlank() } ?: continue
        if (!seenAuthorIds.add(authorId)) continue
        val rank = nextRank
        nextRank += 1
        ranks[authorId.threadParticipantIdKey()] = rank
        message.authorHandle.threadParticipantHandleKey()?.let { handleKey ->
            ranks.putIfAbsent(handleKey, rank)
        }
    }
    return ranks
}

private fun SharedMembersMemberSuggestion.threadParticipantRank(ranks: Map<String, Int>): Int =
    threadParticipantKeys()
        .asSequence()
        .mapNotNull { key -> ranks[key] }
        .minOrNull()
        ?: Int.MAX_VALUE

private fun SharedMembersMemberSuggestion.isThreadMentionParticipant(ranks: Map<String, Int>): Boolean =
    threadParticipantRank(ranks) != Int.MAX_VALUE

private fun SharedMembersMemberSuggestion.threadMentionSuggestionKey(): String =
    memberId?.trim()?.takeIf { it.isNotBlank() }
        ?: handle.trim().lowercase().takeIf { it.isNotBlank() }
        ?: displayName.trim().lowercase()

private fun SharedMembersMemberSuggestion.threadParticipantKeys(): List<String> =
    buildList {
        memberId?.trim()?.takeIf { it.isNotBlank() }?.let { add(it.threadParticipantIdKey()) }
        handle.threadParticipantHandleKey()?.let { add(it) }
    }

private fun String.threadParticipantIdKey(): String = "id:${trim()}"

private fun String?.threadParticipantHandleKey(): String? =
    this
        ?.trim()
        ?.removePrefix("@")
        ?.takeIf { it.isNotBlank() }
        ?.lowercase()
        ?.let { "handle:$it" }

/**
 * The dock under a conversation's messages (channel, thread, DM) that holds its composer: the
 * page canvas with the composer 8dp under the list (web `COMPOSER_FULL_EDGE_CLASS` `pt-2`) and
 * [RaftAppSpacing.Sm] from the sides. No seam above it: on the web the composer's own box sits
 * on the canvas.
 */
@Composable
internal fun ThreadComposerDock(
    modifier: Modifier = Modifier,
    composerModifier: Modifier = Modifier,
    edgePadding: Dp = RaftAppSpacing.Sm,
    expanded: Boolean = false,
    keyboardLiftPx: Density.() -> Float = { 0f },
    composer: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val floatStack = LocalThreadComposerFloatStack.current
    val dockTopPadding = if (expanded) 12.dp else 8.dp
    val latestKeyboardLiftPx by rememberUpdatedState(keyboardLiftPx)
    if (floatStack != null) {
        SideEffect {
            floatStack.dockTopPadding = dockTopPadding
            floatStack.composerKeyboardLiftPx = { with(density) { latestKeyboardLiftPx() } }
        }
        DisposableEffect(floatStack) {
            onDispose {
                floatStack.dockTopPadding = 0.dp
                floatStack.composerKeyboardLiftPx = { 0f }
            }
        }
    }
    Column(
        modifier =
            modifier
                // Fit the visible width of a clipped RaftPaneGrid pane (Rule 2: panes narrower than
                // their content minimum lay out at 360dp and clip the end) so the composer card,
                // compact toolbar overflow, and Send button stay inside the visible pane and unfaded.
                .raftPaneGridFitHead()
                .fillMaxWidth()
                // The whole dock belongs to the focused composer: its margins and the keyboard lift
                // under the card (composerModifier) are outside the composer's own region, and a tap
                // there counted as outside and closed the keyboard (artin, dm 59d04ff4).
                .retainInputFocusForInteractions()
                .background(RaftColor.Canvas)
    ) {
        Box(
            modifier =
                Modifier.fillMaxWidth()
                    .then(if (expanded) Modifier.weight(1f) else Modifier)
                    // The dock's canvas runs edge to edge; the composer box keeps out of the
                    // horizontal safe area.
                    .raftSafeAreaHorizontalPadding()
                    .padding(
                        start = edgePadding,
                        top = dockTopPadding,
                        end = edgePadding,
                    )
                    .then(composerModifier)
                    // raft-ui: on a conversation page the window's toasts sit just above the composer.
                    // Gated by LocalRaftToastAvoidanceActive (immediately active on the top stack
                    // page, false on covered pages and inside RaftWindowDialog).
                    .raftToastAvoid(
                        keyboardPx = { with(density) { keyboardLiftPx() } },
                    )
        ) { composer() }
    }
}

/** Group identity for the initial Thread image editor's N/N event stream. */
internal fun threadComposerImageAnnotationGroupId(actionId: String, fileCount: Int): String =
    actionId.trim().takeIf { it.isNotBlank() && fileCount > 1 }?.let { "$it-group" }.orEmpty()

/**
 * Builds the production initial-picker preview payload. Keeping this construction
 * in a pure helper makes the group identity and the gallery cardinality directly
 * testable without mounting a pager or an event bus.
 */
internal fun threadComposerImageAnnotationPayload(
    threadInstanceKey: String,
    actionId: String,
    files: List<PlatformFile>,
    originalImage: Boolean,
): RaftFilePreviewPayload? {
    val firstFile = files.firstOrNull() ?: return null
    val previewUri = firstFile.composerLocalPreviewUri().orEmpty()
    return RaftFilePreviewPayload(
        kind = "image",
        // Shown only when the image has no name; resolved in the app language like the gallery's.
        titleDesc = Res.string.file_preview_image.desc(),
        subtitle = firstFile.fileName,
        name = firstFile.fileName,
        path = firstFile.fileName,
        meta =
            listOf(
                firstFile.sizeBytes?.takeIf { it > 0L }?.let { RaftFormat.bytes(it) }.orEmpty(),
                firstFile.mimeType.orEmpty()
            ).filter { it.isNotBlank() }.joinToString(" · "),
        imageUrl = previewUri.takeIf { it.isNotBlank() },
        messageDesc =
            if (previewUri.isBlank()) {
                Res.string.file_preview_error_image_unavailable.desc()
            } else {
                Res.string.file_preview_no_preview.desc()
            },
        externalFileName = firstFile.fileName,
        externalMimeType = firstFile.mimeType.orEmpty(),
        imageGallery = files.map { file -> file.toComposerImageGalleryImage() },
        composerImageThreadKey = threadInstanceKey,
        composerImageActionId = actionId,
        composerImageGroupId = threadComposerImageAnnotationGroupId(actionId, files.size),
        composerImageFileRef = firstFile.fileRef.orEmpty(),
        composerImageFileName = firstFile.fileName,
        composerImageMimeType = firstFile.mimeType.orEmpty(),
        composerImageSizeBytes = firstFile.sizeBytes,
        composerImagePreviewUri = previewUri,
        composerImageCompressAfterEdit = !originalImage,
        composerImageOriginalOptionEnabled = true,
        composerImageOwnedTemporaryFileRefs =
            files.filter(PlatformFile::isComposerImageOwnedTemporary)
                .mapNotNull(PlatformFile::fileRef),
        composerImageCanComplete = true,
        composerImageCanEdit = true
    )
}

/** Renderer-facing URI; [PlatformFile.fileRef] remains the platform upload handle. */
internal fun PlatformFile.composerLocalPreviewUri(): String? =
    previewUri?.takeIf { it.isNotBlank() }
        ?: fileRef?.takeIf { it.isNotBlank() }

/**
 * Rehydrate a persisted composer attachment into the platform-file descriptor used by the
 * editable preview.  The preview URI and upload handle are deliberately kept as separate fields:
 * a remote/local thumbnail must never be promoted to a fileRef merely because it is renderable.
 */
internal fun SharedThreadComposerAttachment.toComposerImagePlatformFile(): PlatformFile =
    PlatformFile(
        id = id,
        fileName = fileName,
        mimeType = mimeType,
        sizeBytes = sizeBytes.takeIf { it > 0L },
        previewUri = previewUri?.trim()?.takeIf { it.isNotBlank() }
            ?: fileRef?.trim()?.takeIf { it.isNotBlank() },
        fileRef = fileRef?.trim()?.takeIf { it.isNotBlank() },
        source = source.orEmpty()
    )

/**
 * Rehydrate only a still-sendable local draft row into the platform-file descriptor used by the
 * upload/retry path. Durable draft rows may also contain server-owned ready attachments and
 * render-only projections; those are deliberately not promoted to a local upload handle.
 *
 * `previewUri` is presentation-only. A remote thumbnail must never be copied into
 * [PlatformFile.fileRef] just because it is non-empty. The original source and fileRef are kept
 * (apart from surrounding whitespace) so a process-restored retry uses the same provider handle
 * that was persisted by the owning picker/editor bridge.
 */
internal fun SharedThreadComposerAttachment.toRestoredThreadComposerPlatformFile(): PlatformFile? {
    val normalizedStatus = status.trim().lowercase()
    if (normalizedStatus !in setOf("queued", "uploading", "failed")) return null

    val normalizedId = id.trim().takeIf { it.isNotBlank() } ?: return null
    val normalizedRef = fileRef?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val normalizedSource = source?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (
        normalizedSource != "external_share" &&
            normalizedSource !in ThreadComposerOwnedTemporarySources
    ) {
        return null
    }

    val normalizedName = fileName.trim().takeIf { it.isNotBlank() } ?: return null
    val normalizedPreview = previewUri?.trim()?.takeIf { it.isNotBlank() }
    val normalizedMime = mimeType?.trim()?.takeIf { it.isNotBlank() }
    return PlatformFile(
        id = normalizedId,
        fileName = normalizedName,
        mimeType = normalizedMime,
        sizeBytes = sizeBytes.takeIf { it > 0L },
        previewUri = normalizedPreview,
        fileRef = normalizedRef,
        source = normalizedSource
    )
}

internal fun PlatformFile.toComposerImageGalleryImage(): RaftFilePreviewGalleryImage =
    RaftFilePreviewGalleryImage(
        attachmentId = id,
        name = fileName,
        mimeType = mimeType.orEmpty(),
        sizeLabel = sizeBytes?.takeIf { it > 0L }?.let { RaftFormat.bytes(it) }.orEmpty(),
        thumbnailUrl = composerLocalPreviewUri(),
        composerImageFileRef = fileRef.orEmpty(),
        composerImagePreviewUri = composerLocalPreviewUri().orEmpty(),
        composerImageSizeBytes = sizeBytes,
        composerImageOwnedTemporary = isComposerImageOwnedTemporary()
    )

internal fun PlatformFile.isComposerImageOwnedTemporary(): Boolean {
    if (fileRef.isNullOrBlank() || source !in ThreadComposerOwnedTemporarySources) return false
    val normalizedMime = mimeType.orEmpty().substringBefore(';').trim().lowercase()
    val hasVideoExtension =
        sequenceOf(fileName, fileRef.orEmpty()).any { candidate ->
            val extension =
                candidate
                    .substringBefore('?')
                    .substringBefore('#')
                    .substringAfterLast('.', missingDelimiterValue = "")
                    .lowercase()
            extension in RaftFilePreviewVideoExtensions
        }
    return !normalizedMime.startsWith("video/") && !hasVideoExtension
}

internal fun SharedMembersMemberSuggestion.toRaftComposerMemberItem(
    inThread: Boolean,
    knownServers: List<MemberServerRef> = emptyList(),
): RaftComposerMemberItem {
    val resolvedOriginServers =
        if (isLocalServer) {
            emptyList()
        } else {
            resolveExternalMentionOriginServers(
                originServers = originServers,
                sourceServerId = sourceServerId,
                knownServers = knownServers,
            )
        }
    val resolvedServerLabel =
        if (isLocalServer) {
            sourceServerLabel
        } else {
            sourceServerLabel?.trim()?.takeIf { it.isNotEmpty() }
                ?: resolvedOriginServers.firstOrNull()?.originLabel()?.takeIf { it.isNotEmpty() }
        }
    return RaftComposerMemberItem(
        displayName = displayName,
        handle = handle,
        inMentionChannel = inMentionChannel,
        inThread = inThread,
        sourceServerId = sourceServerId,
        isLocalServer = isLocalServer,
        sourceServerLabel = resolvedServerLabel,
        kind = kind,
        description = description,
        avatarWireValue = avatarWireValue,
        avatarLabel = avatarLabel,
        memberId = memberId,
        originServers = resolvedOriginServers,
        externalProvider = externalProvider,
    )
}

private fun resolveExternalMentionOriginServers(
    originServers: List<MemberServerRef>,
    sourceServerId: String?,
    knownServers: List<MemberServerRef>,
): List<MemberServerRef> {
    val knownById =
        buildMap {
            for (server in knownServers) {
                val id = server.id.trim().takeIf { it.isNotEmpty() } ?: continue
                if (!containsKey(id)) put(id, server)
            }
        }
    if (originServers.isNotEmpty()) {
        return originServers.map { server ->
            val known = knownById[server.id.trim()] ?: return@map server
            server.copy(
                name = server.name.ifBlank { known.name },
                slug = server.slug.ifBlank { known.slug },
                avatarUrl = server.avatarUrl?.trim()?.takeIf { it.isNotEmpty() } ?: known.avatarUrl,
            )
        }
    }
    val cleanId = sourceServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    val known = knownById[cleanId] ?: return emptyList()
    if (known.originLabel().isEmpty()) return emptyList()
    return listOf(known)
}

internal fun buildThreadComposerLocalChannelSuggestions(
    serverId: String?,
    homeState: SharedHomeState? = null,
    directoryState: SharedConversationDirectoryState? = null,
): List<RaftComposerChannelItem> {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
    val deduped = LinkedHashMap<String, RaftComposerChannelItem>()
    fun putChannel(candidate: RaftComposerChannelItem) {
        val cleanName = candidate.name.trim().removePrefix("#").takeIf { it.isNotBlank() } ?: return
        val key = cleanName.lowercase()
        val normalized = candidate.copy(name = cleanName)
        val existing = deduped[key]
        if (existing == null || (existing.archived && !normalized.archived)) {
            deduped[key] = normalized
        } else if (existing.subtitle.isNullOrBlank() && !normalized.subtitle.isNullOrBlank()) {
            deduped[key] = existing.copy(subtitle = normalized.subtitle)
        }
    }
    val homeSnapshot =
        (homeState?.content as? SharedHomeContentState.Content)
            ?.snapshot
            ?.takeIf { it.server.id.value.trim() == cleanServerId }
    val serverPublicPageLive = homeSnapshot?.server?.publicPageLive == true
    homeSnapshot?.channels.orEmpty().forEach { row ->
        if (
            row.kind == ConversationKind.DirectMessage ||
            row.channelType.equals("dm", ignoreCase = true) ||
            row.channelType.equals("thread", ignoreCase = true)
        ) {
            return@forEach
        }
        putChannel(
            RaftComposerChannelItem(
                name = row.name,
                subtitle = row.subtitle?.trim()?.takeIf { it.isNotBlank() },
                channelId = row.channelId.value.takeIf { it.isNotBlank() },
                channelType = if (row.kind == ConversationKind.Joint) "joint" else row.channelType,
                archived = row.archived,
                serverId = cleanServerId,
                serverPublicPageLive = serverPublicPageLive,
            )
        )
    }
    directoryState?.projectionsByCanonicalId?.values.orEmpty().forEach { projection ->
        if (projection.serverId.trim() != cleanServerId) return@forEach
        if (
            projection.conversationKind != ConversationKind.Channel &&
            projection.conversationKind != ConversationKind.Joint
        ) {
            return@forEach
        }
        if (!projection.parentChannelId.isNullOrBlank()) return@forEach
        if (projection.surfaceKind != RaftThreadSurfaceKind.Channel) return@forEach
        if (
            projection.channelKind.equals("dm", ignoreCase = true) ||
            projection.channelKind.equals("thread", ignoreCase = true)
        ) {
            return@forEach
        }
        val safeTitle = threadHeaderSafeTitleOrNull(projection.title) ?: return@forEach
        putChannel(
            RaftComposerChannelItem(
                name = safeTitle,
                subtitle = projection.subtitle?.trim()?.takeIf { it.isNotBlank() },
                channelId = projection.canonicalChannelId.takeIf { it.isNotBlank() },
                channelType =
                    if (projection.conversationKind == ConversationKind.Joint) {
                        "joint"
                    } else {
                        projection.channelKind.takeIf { it.isNotBlank() }
                    },
                archived = projection.archived,
                serverId = cleanServerId,
                serverPublicPageLive = serverPublicPageLive,
            )
        )
    }
    return deduped.values.toList()
}

internal fun buildThreadComposerLocalMemberSuggestions(
    serverId: String?,
    mentionChannelId: String?,
    memberScopedMentions: Boolean,
    payloadMembers: List<RaftThreadMemberItem> = emptyList(),
    threadMessages: List<RaftThreadMessageItem> = emptyList(),
    originMessage: RaftThreadMessageItem? = null,
    prioritizeThreadParticipants: Boolean = false,
    serverMembersState: SharedServerMembersState? = null,
    knownServers: List<MemberServerRef> = emptyList(),
): List<RaftComposerMemberItem> {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val cleanMentionChannelId = mentionChannelId?.trim()?.takeIf { it.isNotEmpty() }
    val deduped = LinkedHashMap<String, SharedMembersMemberSuggestion>()
    fun putSuggestion(candidate: SharedMembersMemberSuggestion) {
        val key =
            candidate.memberId?.trim()?.takeIf { it.isNotEmpty() }?.let { "${candidate.kind.name}:$it" }
                ?: "${candidate.kind.name}:${candidate.handle.trim().lowercase()}"
        val existing = deduped[key]
        if (existing == null) {
            deduped[key] = candidate
        } else {
            deduped[key] =
                existing.copy(
                    displayName = existing.displayName.ifBlank { candidate.displayName },
                    inMentionChannel = existing.inMentionChannel || candidate.inMentionChannel,
                    description = existing.description ?: candidate.description,
                    avatarWireValue = existing.avatarWireValue ?: candidate.avatarWireValue,
                    memberId = existing.memberId ?: candidate.memberId,
                    sourceServerId = existing.sourceServerId ?: candidate.sourceServerId,
                    sourceServerLabel = existing.sourceServerLabel ?: candidate.sourceServerLabel,
                    originServers = existing.originServers.ifEmpty { candidate.originServers },
                    externalProvider = existing.externalProvider ?: candidate.externalProvider,
                )
        }
    }

    val inChannelIds = mutableSetOf<String>()

    // 1. Current conversation payload.members (already in the conversation/channel).
    payloadMembers.forEach { item ->
        if (item.kind.equals("system", ignoreCase = true) || item.id.trim().equals("system", ignoreCase = true)) {
            return@forEach
        }
        val cleanId = item.id.trim().takeIf { it.isNotEmpty() }
        if (cleanId != null) inChannelIds += cleanId
        val handle = item.handle.canonicalServerMembersMentionHandle(cleanId) ?: return@forEach
        val kind = item.kind.toLocalComposerMemberKind()
        val isLocal =
            item.inViewerServer
                ?: (item.originServers.isEmpty() && (cleanServerId == null || item.sourceServerId == null || item.sourceServerId.trim() == cleanServerId))
        putSuggestion(
            SharedMembersMemberSuggestion(
                displayName = item.displayName.trim().ifBlank { handle },
                handle = handle,
                inMentionChannel = true,
                sourceServerId = item.sourceServerId?.trim()?.takeIf { it.isNotEmpty() } ?: cleanServerId,
                isLocalServer = isLocal,
                sourceServerLabel = item.sourceServerLabel?.trim()?.takeIf { it.isNotEmpty() },
                kind = kind,
                description = item.description.trim().takeIf { it.isNotEmpty() },
                avatarWireValue = item.avatarUrl?.trim()?.takeIf { it.isNotEmpty() },
                avatarLabel = item.avatarLabel.trim().ifBlank { item.displayName.toRaftAvatarLabel().ifBlank { handle.toRaftAvatarLabel() } },
                memberId = cleanId,
                originServers = item.originServers,
            )
        )
    }

    // 2. SharedServerMembersStore channel slice for mentionChannelId (when cached in memory).
    if (cleanServerId != null && cleanMentionChannelId != null && serverMembersState != null) {
        serverMembersState.channelMemberSlices.forEach { (scope, slice) ->
            if (scope.serverId.trim() == cleanServerId && scope.channelId.trim() == cleanMentionChannelId) {
                slice.members.forEach { profile ->
                    if (profile.isDeletedComposerAgent()) return@forEach
                    val cleanId = profile.id.value.trim().takeIf { it.isNotEmpty() }
                    if (cleanId != null) inChannelIds += cleanId
                    profile.toLocalMemberSuggestionOrNull(localServerId = cleanServerId, inMentionChannel = true)
                        ?.let(::putSuggestion)
                }
                slice.externalMembers
                    .toExternalMemberMentionSuggestions(localServerId = cleanServerId)
                    .forEach(::putSuggestion)
            }
        }
    }

    // 3. Visible message authors (originMessage + threadMessages).
    val localMembersById =
        if (cleanServerId != null && serverMembersState != null) {
            serverMembersState
                .entryFor(ServerId(cleanServerId))
                ?.members
                .orEmpty()
                .filterNot { it.isDeletedComposerAgent() }
                .associateBy { it.id.value.trim() }
        } else {
            emptyMap()
        }
    val isJointChannel =
        knownServers.any { serverRef ->
            val refId = serverRef.id.trim()
            refId.isNotEmpty() && (cleanServerId == null || refId != cleanServerId)
        }
    val visibleMessages =
        buildList {
            if (originMessage != null) add(originMessage)
            addAll(threadMessages)
        }
    for (message in visibleMessages.asReversed()) {
        if (
            message.hiddenForMe ||
            message.messageType.equals("System", ignoreCase = true) ||
            message.authorKind.equals("system", ignoreCase = true) ||
            message.authorId.trim().equals("system", ignoreCase = true) ||
            !message.authorDeletedAt.isNullOrBlank()
        ) {
            continue
        }
        val cleanId = message.authorId.trim().takeIf { it.isNotEmpty() }
        if (cleanId != null) inChannelIds += cleanId
        val localDirectoryProfile = cleanId?.let { localMembersById[it] }
        if (localDirectoryProfile != null) {
            localDirectoryProfile
                .toLocalMemberSuggestionOrNull(localServerId = cleanServerId, inMentionChannel = true)
                ?.let(::putSuggestion)
            continue
        }
        val handle = message.authorHandle.canonicalServerMembersMentionHandle(cleanId) ?: continue
        val kind =
            if (message.externalAuthor != null) {
                MemberKind.External
            } else {
                message.authorKind.toLocalComposerMemberKind()
            }
        val candidateKey =
            cleanId?.let { "${kind.name}:$it" } ?: "${kind.name}:${handle.trim().lowercase()}"
        // In a joint channel, an author absent from payloadMembers, the channel slice, and the local
        // server directory may belong to the other server: skip guessing isLocalServer = true.
        if (isJointChannel && message.externalAuthor == null && candidateKey !in deduped) {
            continue
        }
        val displayName = message.authorName.trim().removePrefix("@").ifBlank { handle }
        putSuggestion(
            SharedMembersMemberSuggestion(
                displayName = displayName,
                handle = handle,
                inMentionChannel = true,
                sourceServerId = cleanServerId,
                isLocalServer = true,
                kind = kind,
                description = message.authorDescription?.trim()?.takeIf { it.isNotEmpty() },
                avatarWireValue = message.avatarWireValue?.trim()?.takeIf { it.isNotEmpty() },
                avatarLabel = message.avatarLabel.trim().ifBlank { displayName.toRaftAvatarLabel() },
                memberId = cleanId,
                externalProvider = message.externalAuthor?.provider?.trim()?.takeIf { it.isNotEmpty() },
            )
        )
    }

    // 4. SharedServerMembersStore server directory (when mentions are server-wide).
    if (!memberScopedMentions && cleanServerId != null && serverMembersState != null) {
        val entry = serverMembersState.entryFor(ServerId(cleanServerId))
        if (entry != null) {
            val hidesHumans = entry.server?.hidesHumanDirectoryForViewer() == true
            val directoryMembers = entry.members.listedForMembersReaderRole(entry.server?.role)
            directoryMembers.forEach { profile ->
                if (profile.isDeletedComposerAgent()) return@forEach
                val cleanId = profile.id.value.trim()
                if (hidesHumans && profile.kind == MemberKind.Human && cleanId !in inChannelIds) {
                    return@forEach
                }
                val inChannel = if (cleanMentionChannelId == null) true else (cleanId in inChannelIds)
                profile.toLocalMemberSuggestionOrNull(localServerId = cleanServerId, inMentionChannel = inChannel)
                    ?.let(::putSuggestion)
            }
        }
    }

    if (deduped.isEmpty()) return emptyList()
    val threadParticipantRanks =
        threadMentionParticipantRanks(
            threadMessages = threadMessages,
            originMessage = originMessage,
            prioritizeThreadParticipants = prioritizeThreadParticipants,
        )
    return deduped.values.toList()
        .sortForThreadMentionParticipants(threadParticipantRanks)
        .map { suggestion ->
            suggestion.toRaftComposerMemberItem(
                inThread = suggestion.isThreadMentionParticipant(threadParticipantRanks),
                knownServers = knownServers,
            )
        }
}

private fun MemberProfile.isDeletedComposerAgent(): Boolean =
    kind == MemberKind.System ||
        (kind == MemberKind.Agent && (!agentDeletedAt.isNullOrBlank() || inMemberLists == false))

private fun MemberProfile.toLocalMemberSuggestionOrNull(
    localServerId: String?,
    inMentionChannel: Boolean,
): SharedMembersMemberSuggestion? {
    val cleanId = id.value.trim().takeIf { it.isNotEmpty() } ?: return null
    val cleanHandle = handle.canonicalServerMembersMentionHandle(cleanId) ?: return null
    val avatar = avatarSlotResolution()
    val origin = memberOrigin(this, localServerId)
    val rosterServerId = serverId?.value?.trim()?.takeIf { it.isNotBlank() }
    val resolvedSourceServerId =
        if (origin.external) rosterServerId ?: localServerId else localServerId ?: rosterServerId
    return SharedMembersMemberSuggestion(
        displayName = displayName.trim().ifBlank { cleanHandle },
        handle = cleanHandle,
        inMentionChannel = inMentionChannel,
        sourceServerId = resolvedSourceServerId,
        isLocalServer = !origin.external,
        sourceServerLabel = memberRowServerLabel(this, localServerId),
        kind = kind,
        description = description?.trim()?.takeIf { it.isNotBlank() },
        avatarWireValue = avatar.effectiveAvatarWireValue,
        avatarLabel =
            avatarLabel.trim().takeIf { it.isNotBlank() }
                ?: displayName.toRaftAvatarLabel().ifBlank { cleanHandle.toRaftAvatarLabel() },
        memberId = cleanId,
        originServers = if (origin.external) origin.servers else emptyList(),
    )
}

private fun String.toLocalComposerMemberKind(): MemberKind =
    when (trim().lowercase()) {
        "agent" -> MemberKind.Agent
        "external", "external_projection" -> MemberKind.External
        "system" -> MemberKind.System
        else -> MemberKind.Human
    }

private fun mergeThreadComposerFallbackMemberSuggestions(
    localSuggestions: List<RaftComposerMemberItem>,
    stateSuggestions: List<RaftComposerMemberItem>,
): List<RaftComposerMemberItem> {
    if (localSuggestions.isEmpty()) return stateSuggestions
    if (stateSuggestions.isEmpty()) return localSuggestions
    val deduped = LinkedHashMap<String, RaftComposerMemberItem>()
    for (item in localSuggestions + stateSuggestions) {
        val key =
            item.memberId?.trim()?.takeIf { it.isNotEmpty() }?.let { "${item.kind.name}:$it" }
                ?: "${item.kind.name}:${item.handle.trim().lowercase()}"
        if (!deduped.containsKey(key)) deduped[key] = item
    }
    return deduped.values.toList()
}

private fun mergeThreadComposerFallbackChannelSuggestions(
    localSuggestions: List<RaftComposerChannelItem>,
    stateSuggestions: List<RaftComposerChannelItem>,
): List<RaftComposerChannelItem> {
    if (localSuggestions.isEmpty()) return stateSuggestions
    if (stateSuggestions.isEmpty()) return localSuggestions
    val deduped = LinkedHashMap<String, RaftComposerChannelItem>()
    for (item in localSuggestions + stateSuggestions) {
        val key = item.name.trim().removePrefix("#").lowercase()
        if (key.isNotEmpty() && !deduped.containsKey(key)) deduped[key] = item
    }
    return deduped.values.toList()
}
