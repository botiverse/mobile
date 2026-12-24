package build.raft.app

import androidx.compose.runtime.Composable
import build.raft.app.base.BridgeModule
import build.raft.app.compat.json.JSONObject
import build.raft.app.data.StoredAuthSession
import build.raft.app.network.AttachmentDownloadLocalBytes
import build.raft.app.network.HEADER_AUTHORIZATION
import build.raft.app.network.HEADER_SERVER_ID
import build.raft.app.resources.Res
import build.raft.app.resources.file_preview_action_open
import build.raft.app.resources.file_preview_download_already_saved
import build.raft.app.resources.file_preview_download_failed
import build.raft.app.resources.file_preview_download_saved
import build.raft.app.resources.file_preview_download_stopped
import build.raft.app.resources.file_preview_error_download_attachment
import build.raft.app.resources.file_preview_error_no_app
import build.raft.app.resources.file_preview_error_open_attachment
import build.raft.app.resources.file_preview_error_storage_unavailable
import build.raft.app.resources.file_preview_export_saved
import build.raft.app.resources.file_preview_private_download_saved
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.random.Random

/**
 * Identity of a file just saved to the device (Android Downloads or iOS Files + local cache) that
 * the completion toast's "Open" button can hand to a system app via `openAttachment`.
 */
internal data class RaftSavedDownloadOpenTarget(
    val attachmentId: String,
    val fileName: String,
    val owner: AttachmentOwnerLease,
    val mimeType: String? = null,
)

/**
 * App-scoped coroutine scope for opening a saved file from a completion toast, so tapping "Open"
 * still works after the originating page closes and `RaftCmpToasts` hands the toast to the active
 * window.
 */
internal val raftSavedDownloadToastOpenScope: CoroutineScope by lazy {
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

/**
 * Resolves the localized toast text for a host `saveAttachment` completion payload using only
 * structured status fields (never raw host diagnostic `message`). Android answers a file already
 * committed to Downloads with `alreadySaved`, and a newly published Downloads copy with `cached`;
 * iOS Files picker sets `savedTo == "files"`; desktop and other saves use [saved].
 */
internal fun raftSavedDownloadToastMessage(
    result: JSONObject?,
    saved: String,
    savedToDownloads: String,
    alreadySaved: String,
    savedToFiles: String,
): String =
    when {
        result?.optBoolean("alreadySaved") == true -> alreadySaved
        result?.optBoolean("cached") == true -> savedToDownloads
        result?.optString("savedTo") == "files" -> savedToFiles
        else -> saved
    }

/**
 * Resolves the saved download's display name from the host's save payload when available (e.g., an
 * Artifact download named by `Content-Disposition`), falling back to [fallbackFileName].
 */
internal fun raftSavedDownloadTargetFromResult(
    attachmentId: String,
    fallbackFileName: String,
    owner: AttachmentOwnerLease,
    mimeType: String?,
    result: JSONObject?,
): RaftSavedDownloadOpenTarget {
    val savedFileName =
        result?.optString("fileName")?.trim()?.takeIf { it.isNotBlank() }
            ?: fallbackFileName.trim().ifBlank { "attachment" }
    return RaftSavedDownloadOpenTarget(
        attachmentId = attachmentId.trim(),
        fileName = savedFileName,
        owner = owner,
        mimeType = mimeType?.trim()?.takeIf { it.isNotBlank() },
    )
}

internal fun raftCanOfferSavedDownloadOpenAction(
    target: RaftSavedDownloadOpenTarget?,
    openLabel: String,
    hasDesktopDownloadBar: Boolean,
    ownerAllowed: Boolean,
): Boolean =
    !hasDesktopDownloadBar &&
        target != null &&
        target.attachmentId.isNotBlank() &&
        openLabel.isNotBlank() &&
        ownerAllowed

/**
 * Shows the post-download confirmation toast, attaching an "Open" button on mobile (Android/iOS)
 * so the user can immediately open the saved file in a system app that handles it.
 *
 * Opening uses `requirePublicDownload = true` (never re-downloading over the network) and
 * `retainAfterPageDestroyed = true` on [openScope], while re-checking [ProcessAttachmentAuthScopes]
 * at tap time so a sign-out or account switch fails closed.
 */
internal fun raftShowSavedDownloadToast(
    bridge: BridgeModule,
    message: String,
    openLabel: String,
    target: RaftSavedDownloadOpenTarget?,
    openResultTerms: RaftAttachmentOpenResultTerms,
    hasDesktopDownloadBar: Boolean = raftPlatformSavedFileHost() != null,
    openScope: CoroutineScope = raftSavedDownloadToastOpenScope,
) {
    val canOfferOpen =
        raftCanOfferSavedDownloadOpenAction(
            target = target,
            openLabel = openLabel,
            hasDesktopDownloadBar = hasDesktopDownloadBar,
            ownerAllowed = target != null && ProcessAttachmentAuthScopes.allows(target.owner),
        )
    if (!canOfferOpen || target == null) {
        bridge.toast(message)
        return
    }
    val opening = atomic(false)
    bridge.toastWithAction(
        content = message,
        actionLabel = openLabel,
        onAction = {
            if (!ProcessAttachmentAuthScopes.allows(target.owner)) return@toastWithAction
            if (!opening.compareAndSet(false, true)) return@toastWithAction
            openScope.launch {
                val result =
                    bridge.openAttachment(
                        url = "",
                        attachmentId = target.attachmentId,
                        fileName = target.fileName,
                        owner = target.owner,
                        mimeType = target.mimeType,
                        requirePublicDownload = true,
                        retainAfterPageDestroyed = true,
                    )
                val status = result?.optString("status").orEmpty()
                val failureMessage = raftAttachmentOpenResultMessage(status, openResultTerms)
                if (failureMessage != null) {
                    bridge.log(
                        "saved_download_toast_open_failed attachment=${target.attachmentId.take(8)} " +
                            "status=${raftAttachmentOpenDiagnosticStatus(status)} " +
                            "errorKind=${raftAttachmentOpenDiagnosticErrorKind(result?.optString("errorKind"))}"
                    )
                    bridge.toast(failureMessage)
                }
            }
        },
    )
}

/** Localized strings for saving a file requested by an embedded Raft WebView page. */
internal data class RaftWebViewDownloadToastStrings(
    val savedMessage: String,
    val savedToDownloadsMessage: String,
    val alreadySavedMessage: String,
    val savedToFilesMessage: String,
    val failedMessage: String,
    val openActionLabel: String,
    val openResultTerms: RaftAttachmentOpenResultTerms,
)

@Composable
internal fun rememberRaftWebViewDownloadToastStrings(): RaftWebViewDownloadToastStrings {
    val failedMessage = stringResource(Res.string.file_preview_error_download_attachment)
    return RaftWebViewDownloadToastStrings(
        savedMessage = stringResource(Res.string.file_preview_private_download_saved),
        savedToDownloadsMessage = stringResource(Res.string.file_preview_download_saved),
        alreadySavedMessage = stringResource(Res.string.file_preview_download_already_saved),
        savedToFilesMessage = stringResource(Res.string.file_preview_export_saved),
        failedMessage = failedMessage,
        openActionLabel = stringResource(Res.string.file_preview_action_open),
        openResultTerms =
            RaftAttachmentOpenResultTerms(
                downloadStopped = stringResource(Res.string.file_preview_download_stopped),
                unableToDownloadAttachment = failedMessage,
                noAppCanOpenFile = stringResource(Res.string.file_preview_error_no_app),
                storageUnavailable = stringResource(Res.string.file_preview_error_storage_unavailable),
                downloadFailed = stringResource(Res.string.file_preview_download_failed),
                unableToOpenAttachment = stringResource(Res.string.file_preview_error_open_attachment),
            ),
    )
}

/** A file-name-safe FNV-1a 64-bit cache key for a device copy of a WebView download. */
internal fun raftWebViewDownloadCacheId(prefix: String, serverId: String, key: String): String {
    var hash = -0x340d631b7bdddcdbL // FNV offset basis 14695981039346656037
    for (byte in "$serverId|$key".encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xff)
        hash *= 0x100000001b3L
    }
    return "$prefix-" + hash.toULong().toString(16).padStart(16, '0')
}

/**
 * Saves a [RaftWebViewDownload] (`blob:`/`data:`/`WKDownload` bytes or a same-origin http(s) URL)
 * through `bridge.saveAttachment` and shows the localized confirmation toast with an "Open" action.
 */
internal suspend fun raftSaveWebViewDownloadWithOpenToast(
    bridge: BridgeModule,
    logPrefix: String,
    cachePrefix: String,
    serverId: String,
    accountId: String,
    webOrigin: String,
    owner: AttachmentOwnerLease?,
    readSession: suspend () -> StoredAuthSession?,
    download: RaftWebViewDownload,
    strings: RaftWebViewDownloadToastStrings,
    allowUrlDownload: (String) -> Boolean = { true },
    hasDesktopDownloadBar: Boolean = raftPlatformSavedFileHost() != null,
    openScope: CoroutineScope = raftSavedDownloadToastOpenScope,
) {
    var savedAttachmentId = ""
    var fallbackFileName = ""
    var savedMimeType: String? = null
    val result: JSONObject? =
        when (download) {
            is RaftWebViewDownload.Failed -> {
                bridge.log("$logPrefix action=save result=failed reason=${download.reason}")
                bridge.errorToast(strings.failedMessage)
                return
            }
            is RaftWebViewDownload.Bytes -> {
                if (owner == null) {
                    bridge.log("$logPrefix action=save kind=bytes result=no_owner")
                    bridge.errorToast(strings.failedMessage)
                    return
                }
                bridge.log("$logPrefix action=save kind=bytes bytes=${download.bytes.size}")
                val token = raftWebViewDownloadCacheId(cachePrefix, serverId, download.fileName + "|" + Random.nextLong())
                savedAttachmentId = token
                fallbackFileName = download.fileName
                savedMimeType = download.mimeType
                bridge.saveAttachment(
                    url = "${AttachmentDownloadLocalBytes.SCHEME}://download/$token",
                    attachmentId = token,
                    fileName = download.fileName,
                    owner = owner,
                    mimeType = download.mimeType,
                    localBytes = AttachmentDownloadLocalBytes.Source(download.bytes, download.fileName, download.mimeType),
                )
            }
            is RaftWebViewDownload.Url -> {
                val expectedOrigin = raftWebOriginOf(webOrigin)
                val session =
                    readSession()
                        ?.takeIf { it.user.id.trim() == accountId && it.accessToken.isNotBlank() }
                if (
                    owner == null ||
                    session == null ||
                    expectedOrigin == null ||
                    raftWebOriginOf(download.url) != expectedOrigin ||
                    !allowUrlDownload(download.url)
                ) {
                    bridge.log("$logPrefix action=save kind=url result=refused")
                    bridge.errorToast(strings.failedMessage)
                    return
                }
                bridge.log("$logPrefix action=save kind=url")
                val pageName = download.pageFileName
                val cacheId = raftWebViewDownloadCacheId(cachePrefix, serverId, download.url)
                val requestedName = raftWebViewDownloadFileName(pageName, download.contentDisposition, download.url, download.mimeType)
                savedAttachmentId = cacheId
                fallbackFileName = requestedName
                savedMimeType = download.mimeType
                val sessionHeaders =
                    buildMap {
                        put(HEADER_AUTHORIZATION, "Bearer ${session.accessToken}")
                        if (serverId.isNotBlank()) put(HEADER_SERVER_ID, serverId)
                    }
                bridge.saveAttachment(
                    url = download.url,
                    attachmentId = cacheId,
                    fileName = requestedName,
                    owner = owner,
                    mimeType = download.mimeType,
                    // The page's own name wins; else the name the response gives.
                    fileNameFromResponse = pageName == null,
                    sessionHeaders = sessionHeaders,
                )
            }
        }
    when (val status = result?.optString("status").orEmpty()) {
        "saved" -> {
            bridge.log("$logPrefix action=save result=saved")
            val toastMessage =
                raftSavedDownloadToastMessage(
                    result,
                    saved = strings.savedMessage,
                    savedToDownloads = strings.savedToDownloadsMessage,
                    alreadySaved = strings.alreadySavedMessage,
                    savedToFiles = strings.savedToFilesMessage,
                )
            val openTarget =
                owner?.let { currentOwner ->
                    raftSavedDownloadTargetFromResult(
                        attachmentId = savedAttachmentId,
                        fallbackFileName = fallbackFileName,
                        owner = currentOwner,
                        mimeType = savedMimeType,
                        result = result,
                    )
                }
            raftShowSavedDownloadToast(
                bridge = bridge,
                message = toastMessage,
                openLabel = strings.openActionLabel,
                target = openTarget,
                openResultTerms = strings.openResultTerms,
                hasDesktopDownloadBar = hasDesktopDownloadBar,
                openScope = openScope,
            )
        }
        "cancelled" -> bridge.log("$logPrefix action=save result=cancelled")
        else -> {
            bridge.log(
                "$logPrefix action=save result=failed status=${status.ifBlank { "none" }} " +
                    "errorKind=${result?.optString("errorKind").orEmpty().ifBlank { "none" }}"
            )
            bridge.errorToast(strings.failedMessage)
        }
    }
}
