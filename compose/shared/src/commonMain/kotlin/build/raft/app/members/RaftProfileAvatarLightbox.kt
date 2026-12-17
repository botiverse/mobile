package build.raft.app.members

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import build.raft.app.RaftAttachmentSaveDestination
import build.raft.app.RaftAttachmentSaveFailure
import build.raft.app.RaftAvatarKind
import build.raft.app.RaftImageLightbox
import build.raft.app.RaftImageLightboxItem
import build.raft.app.RaftImageLightboxPrimaryAction
import build.raft.app.RaftImageLightboxRequest
import build.raft.app.base.BridgeModule
import build.raft.app.currentAttachmentOwnerLease
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.image.raftNetworkImageCacheKey
import build.raft.app.model.isRelativeAppAvatarPath
import build.raft.app.raftAttachmentSaveFailure
import build.raft.app.raftAvatarFaceWireValue
import build.raft.app.raftAvatarImageCandidates
import build.raft.app.raftPlatformSupportsSaveImageToPhotos
import build.raft.app.resources.*
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.designsystem.components.RaftAvatarTrigger
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.rememberRaftInteractionSource
import build.raft.designsystem.tokens.RaftRadius
import kotlinx.coroutines.launch

internal const val ProfileAvatarViewTriggerTag = "profile-avatar-view-trigger"
internal const val ProfileAvatarLightboxChangeButtonTag = "profile-avatar-lightbox-change"

/**
 * Host-provided save action for a full-screen profile avatar lightbox: Save to Photos on mobile
 * (`android`, `ios`) and Download on desktop. Null in isolated previews/tests without a host bridge.
 */
internal fun interface RaftProfileAvatarSaver {
    suspend fun save(
        imageUrl: String,
        attachmentId: String,
        fileName: String,
        mimeType: String,
    )
}

internal val LocalRaftProfileAvatarSaver = staticCompositionLocalOf<RaftProfileAvatarSaver?> { null }

@Composable
internal fun rememberBridgeProfileAvatarSaver(
    bridge: BridgeModule,
    storeScope: RaftShellStoreScope,
): RaftProfileAvatarSaver {
    val savedToPhotosLabel = stringResource(Res.string.thread_image_preview_saved_to_photos)
    val savedToDownloadsLabel = stringResource(Res.string.file_preview_download_saved)
    val currentSavedToPhotos by rememberUpdatedState(savedToPhotosLabel)
    val currentSavedToDownloads by rememberUpdatedState(savedToDownloadsLabel)
    return remember(bridge, storeScope) {
        RaftProfileAvatarSaver { imageUrl, attachmentId, fileName, mimeType ->
            val owner = currentAttachmentOwnerLease(storeScope)
            val saveToPhotos = raftPlatformSupportsSaveImageToPhotos()
            val destination =
                if (saveToPhotos) {
                    RaftAttachmentSaveDestination.Photos
                } else {
                    RaftAttachmentSaveDestination.Downloads
                }
            if (owner == null) {
                val fallback =
                    if (saveToPhotos) {
                        RaftAttachmentSaveFailure.PhotosSaveFailed
                    } else {
                        RaftAttachmentSaveFailure.UnableToDownload
                    }
                bridge.errorToast(fallback.messageRes.desc().resolve())
                return@RaftProfileAvatarSaver
            }
            val result =
                if (saveToPhotos) {
                    bridge.saveImageToPhotos(
                        url = imageUrl,
                        attachmentId = attachmentId,
                        fileName = fileName,
                        owner = owner,
                        mimeType = mimeType,
                    )
                } else {
                    bridge.saveAttachment(
                        url = imageUrl,
                        attachmentId = attachmentId,
                        fileName = fileName,
                        owner = owner,
                        mimeType = mimeType,
                    )
                }
            val status = result?.optString("status").orEmpty()
            when (status) {
                "saved", "exported" ->
                    bridge.toast(if (saveToPhotos) currentSavedToPhotos else currentSavedToDownloads)
                "cancelled" -> Unit
                else -> {
                    val failure =
                        raftAttachmentSaveFailure(status, destination)
                            ?: if (saveToPhotos) {
                                RaftAttachmentSaveFailure.PhotosSaveFailed
                            } else {
                                RaftAttachmentSaveFailure.DownloadFailed
                            }
                    bridge.errorToast(failure.messageRes.desc().resolve())
                }
            }
        }
    }
}

@Composable
internal fun rememberProfileAvatarApiBaseUrl(): String? =
    RaftSharedStoreRegistry.currentOrNull()
        ?.apiEnvironmentStore
        ?.current()
        ?.apiBaseUrl
        ?.trimEnd('/')

/**
 * Resolves the downloadable HTTP(S) image URL candidates for a profile avatar that actually renders
 * a custom uploaded/remote image (matching [build.raft.app.RaftAppAvatar]).
 *
 * Returns an empty list for null/blank avatars, default placeholders, initials monograms, retired
 * Gravatar values, and built-in/procedural pixel avatars (`pixel:...`, `pixel-human:v1:...`), so
 * non-image avatars are never clickable to open the full-screen image viewer.
 */
internal fun resolveProfileAvatarImageCandidates(
    kind: RaftAvatarKind,
    avatarWireValue: String?,
    apiBaseUrl: String?,
): List<String> {
    val faceWireValue =
        raftAvatarFaceWireValue(kind, avatarWireValue)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return emptyList()
    val isHttpOrRelativeImage =
        faceWireValue.startsWith("http://") ||
            faceWireValue.startsWith("https://") ||
            faceWireValue.isRelativeAppAvatarPath()
    if (!isHttpOrRelativeImage) return emptyList()
    return raftAvatarImageCandidates(faceWireValue, apiBaseUrl)
}

internal fun profileAvatarMimeType(imageUrl: String): String {
    val path = imageUrl.substringBefore('?').substringBefore('#').lowercase()
    return when {
        path.endsWith(".png") -> "image/png"
        path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
        path.endsWith(".gif") -> "image/gif"
        path.endsWith(".avif") -> "image/avif"
        else -> "image/webp"
    }
}

internal fun profileAvatarDownloadFileName(displayName: String, imageUrl: String): String {
    val path = imageUrl.substringBefore('?').substringBefore('#').lowercase()
    val ext =
        when {
            path.endsWith(".png") -> "png"
            path.endsWith(".jpg") -> "jpg"
            path.endsWith(".jpeg") -> "jpeg"
            path.endsWith(".gif") -> "gif"
            path.endsWith(".avif") -> "avif"
            else -> "webp"
        }
    val stem =
        displayName
            .trim()
            .lowercase()
            .replace(Regex("[^a-z0-9_-]+"), "-")
            .trim('-')
            .take(48)
    return if (stem.isEmpty()) "avatar.$ext" else "$stem-avatar.$ext"
}

/**
 * Deterministic attachment ID for Coil caching in [RaftImageLightbox]: keyed on both member ID and
 * the avatar content key so replacing a profile's avatar never displays a stale cached image.
 */
internal fun profileAvatarLightboxAttachmentId(memberId: String, imageUrl: String): String {
    val cleanMember = memberId.trim().ifEmpty { "member" }
    val contentHash = raftNetworkImageCacheKey(imageUrl).hashCode().toUInt().toString(16)
    return "profile-avatar-$cleanMember-$contentHash"
}

internal fun profileAvatarImageLightboxRequest(
    memberId: String,
    displayName: String,
    imageUrl: String,
): RaftImageLightboxRequest =
    RaftImageLightboxRequest(
        items =
            listOf(
                RaftImageLightboxItem(
                    attachment =
                        RaftThreadAttachmentItem(
                            id = profileAvatarLightboxAttachmentId(memberId, imageUrl),
                            name = profileAvatarDownloadFileName(displayName, imageUrl),
                            mimeType = profileAvatarMimeType(imageUrl),
                        ),
                    senderName = displayName,
                    inlinePlaceholderUrl = imageUrl,
                    mayBeAnimated = true,
                )
            ),
        index = 0,
    )

/**
 * Wraps a large profile avatar so tapping a custom image avatar opens it full-screen in
 * [RaftProfileAvatarLightbox] for everyone (managers and non-managers alike). When [onChangeAvatar]
 * is non-null, the viewer displays a "Change" button in its top bar that closes the viewer and
 * launches the existing avatar-change flow. When [imageUrls] is empty (initials/placeholder/pixel
 * preset), draws [avatar] directly with no click handler or interactive semantics.
 */
@Composable
internal fun ProfileAvatarViewTrigger(
    memberId: String,
    displayName: String,
    imageUrls: List<String>,
    modifier: Modifier = Modifier,
    onChangeAvatar: (() -> Unit)? = null,
    avatar: @Composable () -> Unit,
) {
    if (imageUrls.isEmpty()) {
        avatar()
        return
    }
    var lightboxOpen by remember(memberId, imageUrls) { mutableStateOf(false) }
    val viewAvatarLabel = stringResource(Res.string.member_action_view_avatar)
    val triggerSource = rememberRaftInteractionSource()
    Box(
        modifier =
            modifier
                .testTag(ProfileAvatarViewTriggerTag)
                .semantics { contentDescription = viewAvatarLabel }
                .raftClickable(
                    role = Role.Button,
                    onClickLabel = viewAvatarLabel,
                    shape = RoundedCornerShape(RaftRadius.Sticker),
                    tier = RaftHoverTier.None,
                    interactionSource = triggerSource,
                    clipToShape = false,
                    onClick = { lightboxOpen = true },
                ),
        contentAlignment = Alignment.Center,
    ) {
        RaftAvatarTrigger(triggerSource) { avatar() }
    }
    if (lightboxOpen) {
        RaftProfileAvatarLightbox(
            memberId = memberId,
            displayName = displayName,
            imageUrls = imageUrls,
            onDismiss = { lightboxOpen = false },
            onChangeAvatar = onChangeAvatar,
        )
    }
}

/**
 * Full-screen image viewer for a profile's custom avatar, reusing [RaftImageLightbox] (pinch-to-zoom,
 * double-tap zoom, swipe-down / tap-outside / Close / Back / Escape dismiss, Save to Photos /
 * Download when the host provides [LocalRaftProfileAvatarSaver], and a "Change" action when
 * [onChangeAvatar] is provided for viewers permitted to edit the avatar).
 */
@Composable
internal fun RaftProfileAvatarLightbox(
    memberId: String,
    displayName: String,
    imageUrls: List<String>,
    onDismiss: () -> Unit,
    onChangeAvatar: (() -> Unit)? = null,
) {
    if (imageUrls.isEmpty()) return
    var candidateIndex by remember(imageUrls) { mutableIntStateOf(0) }
    val activeUrl = imageUrls.getOrElse(candidateIndex) { imageUrls.first() }
    val request =
        remember(memberId, displayName, activeUrl) {
            profileAvatarImageLightboxRequest(
                memberId = memberId,
                displayName = displayName,
                imageUrl = activeUrl,
            )
        }
    val saver = LocalRaftProfileAvatarSaver.current
    val scope = rememberCoroutineScope()
    var saving by remember(activeUrl) { mutableStateOf(false) }
    val saveAction: ((RaftThreadAttachmentItem) -> Unit)? =
        saver?.let { activeSaver ->
            { attachment ->
                if (!saving) {
                    saving = true
                    scope.launch {
                        try {
                            activeSaver.save(
                                imageUrl = activeUrl,
                                attachmentId = attachment.id,
                                fileName = attachment.name,
                                mimeType = attachment.mimeType,
                            )
                        } finally {
                            saving = false
                        }
                    }
                }
            }
        }
    val saveToPhotos = raftPlatformSupportsSaveImageToPhotos()
    val changeLabel = stringResource(Res.string.member_action_change_avatar_short)
    val primaryAction =
        onChangeAvatar?.let { change ->
            RaftImageLightboxPrimaryAction(
                label = changeLabel,
                onClick = {
                    onDismiss()
                    change()
                },
                testTag = ProfileAvatarLightboxChangeButtonTag,
            )
        }
    RaftImageLightbox(
        request = request,
        resolveFullUrl = { activeUrl },
        onDismiss = onDismiss,
        onDownload = if (!saveToPhotos) saveAction else null,
        onOpenWith = null,
        onFullUrlError = { _, _ ->
            if (candidateIndex + 1 < imageUrls.size) {
                candidateIndex += 1
            }
        },
        onSaveToPhotos = if (saveToPhotos) saveAction else null,
        primaryAction = primaryAction,
    )
}
