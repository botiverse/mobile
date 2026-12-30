package build.raft.app.shared

import build.raft.app.network.raftDownloadFileName
import build.raft.app.data.legacyOpenFields
import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.app.PendingIntent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import androidx.compose.ui.graphics.toArgb
import build.raft.app.RaftApplication
import build.raft.app.data.LocalVoiceDictationPlatformPorts
import build.raft.app.data.RAFT_EARLY_ACCESS_GUIDE_GOOGLE_PLAY_BETA
import build.raft.app.data.RAFT_GOOGLE_PLAY_BETA_URL
import build.raft.app.data.RaftAppAppearanceRuntime
import build.raft.app.data.RaftServicesPrivacyGate
import build.raft.app.settings.raftReleaseNotesUrlForVersion
import build.raft.app.RaftWindowFocusScope
import build.raft.app.RaftDatabaseLaunchReadiness
import build.raft.app.voice.AndroidGameControllerPushToTalkHost
import build.raft.designsystem.focus.RaftFocusCoordinator
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.fonts.FontStyle
import android.net.Uri
import android.media.ExifInterface
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Base64InputStream
import android.util.DisplayMetrics
import android.util.LruCache
import android.util.Log
import android.view.Choreographer
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.annotation.RequiresApi
import androidx.lifecycle.lifecycleScope
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventTransitionState
import build.raft.app.R
import build.raft.app.shell.RAFT_SERVER_SWITCH_TAP_EPOCH_MILLIS
import build.raft.app.RAFT_WHITE_SCREEN_SUSPECT_MS
import build.raft.app.RAFT_WHITE_SCREEN_TAG
import build.raft.app.raftFirstFrameLine
import build.raft.app.raftWhiteScreenStage
import build.raft.app.raftWhiteScreenSuspectLine
import build.raft.app.MainActivity
import build.raft.app.cmp.RaftCmpRouter
import build.raft.app.cmp.RaftCmpRoot
import build.raft.app.cmp.RaftCmpToastLayer
import build.raft.app.cmp.RaftCmpToasts
import build.raft.app.RaftWebViewFileChooserHost
import build.raft.app.RaftAndroidWebViewProvider
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.RaftChildPageLoadListener
import build.raft.app.cmp.host.RaftHostEvents
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.cmp.host.RaftCmpPageArgs
import build.raft.app.cmp.host.RaftPageOpenTransition
import build.raft.app.nav.RaftPageStack
import build.raft.app.nav.RaftPageStackSavedState
import build.raft.app.nav.RaftStackOpenRoute
import build.raft.app.nav.RaftStackPage
import build.raft.app.nav.LocalRaftStackRootTab
import build.raft.app.nav.RaftStackRootTab
import build.raft.app.nav.seedFromShellPageData
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import build.raft.app.parseRaftJsonObjectOrNull
import build.raft.app.thread.renderThreadShareImageBitmap
import build.raft.app.toRaftJsonString
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.compat.ui.RaftToastHostImeBottomInset
import build.raft.designsystem.components.RaftSystemBarsAppearance
import build.raft.designsystem.components.applyRaftSystemBarsAppearance
import build.raft.designsystem.components.applyRaftTransparentSystemBars
import build.raft.designsystem.theme.RaftThemeState
import kotlinx.serialization.json.JsonObject
import java.lang.ref.WeakReference
import build.raft.app.BuildConfig
import build.raft.app.androidDefaultCustomTabsIntent
import build.raft.app.androidExternalBrowserIntent
import build.raft.app.shouldPreferDefaultCustomTabs
import build.raft.app.data.RaftDesktopShortcutContract
import build.raft.app.FeedbackDiagnosticsBinding
import build.raft.app.FeedbackDiagnosticsFailureReason
import build.raft.app.FeedbackDiagnosticsLifecycle
import build.raft.app.FeedbackDiagnosticsReference
import build.raft.app.RaftHostStrings
import build.raft.app.shell.releaseRaftShellStoreScope
import build.raft.app.selectExternalWebHandlerPackage
import build.raft.app.core.data.installAndroidAppScopePlatformFileResolver
import build.raft.app.core.data.installAndroidAppScopeVideoCompressor
import build.raft.app.core.data.auth.AndroidAuthApiFactory
import build.raft.app.core.data.auth.AndroidApiServerEnvironment
import build.raft.app.core.data.auth.AndroidApiServerEnvironmentStore
import build.raft.app.core.data.auth.AndroidMobileOAuth
import build.raft.app.core.data.auth.AndroidMobileOAuthPendingRequest
import build.raft.app.core.data.auth.AndroidMobileOAuthPendingStore
import build.raft.app.core.data.auth.androidMMKVAuthKeyValueStore
import build.raft.app.core.data.auth.installAndroidAppScopeSharedKeyValueStores
import build.raft.app.core.data.diagnostics.RaftAndroidLocalDiagnostics
import build.raft.app.core.data.diagnostics.RaftAuthCriticalJournal
import build.raft.app.core.data.diagnostics.RaftMemoryTelemetry
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.compat.ui.RaftImeDiagnostics
import build.raft.app.core.data.diagnostics.RaftMainThreadStallWatchdog
import build.raft.app.core.data.diagnostics.RaftPerformanceDiagnostics
import build.raft.app.core.data.diagnostics.RaftResumeFrameProbe
import build.raft.app.core.data.diagnostics.RaftNavTransitionFrameProbe
import build.raft.app.core.data.diagnostics.RaftScrollFrameProbe
import build.raft.app.core.data.storage.StorageClearTarget
import build.raft.app.core.data.storage.StorageManagementRepository
import build.raft.app.core.data.storage.StorageManagementSnapshot
import build.raft.app.core.data.storage.RAFT_PICKED_THREAD_ATTACHMENT_CACHE_DIR_NAME
import build.raft.app.widget.SlockActivityWidgetProvider
import build.raft.app.widget.SlockAgentStatusWidgetProvider
import build.raft.app.data.AuthSessionEvent
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.RAFT_APP_UPDATE_EVENT
import build.raft.app.data.RaftAppUpdatePermissionResume
import build.raft.app.data.RaftMinBuildGate
import build.raft.app.data.RaftShareSuggestionsHostProvider
import build.raft.app.data.SharedAuthDataSource
import build.raft.app.data.SharedAuthResult
import build.raft.app.data.SECOND_FACTOR_STEP_UP_REQUIRED_CODE
import build.raft.app.data.SharedSettingsUpdateTransactionState
import build.raft.app.data.clearRaftWebViewAuthStorageBestEffort
import build.raft.app.data.installAndroidAppScopeEventBus
import build.raft.app.data.postAndroidAppScopeEvent
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.revokeAuthSessionAtBaseUrlBestEffort
import build.raft.app.data.realtime.RaftRealtimeNotifyContract
import build.raft.app.data.realtime.RealtimeConnectionWitnessToken
import build.raft.app.data.realtime.GeneratedRealtimeContract
import build.raft.app.model.MemberKind
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.RaftAvatarMountedRenderDescriptor
import build.raft.app.data.parseRaftAvatarMountedRenderModel
import build.raft.app.network.SharedBinaryDownloader
import build.raft.app.network.SharedDownloadedBytes
import build.raft.app.network.AttachmentDownloadObserver
import build.raft.app.format.RaftFormat
import build.raft.app.format.RaftFormatLocale
import build.raft.app.transfer.RaftTransferProgress
import build.raft.app.network.AttachmentDownloadProgress
import build.raft.app.network.AttachmentDownloadResult
import build.raft.app.network.AttachmentDownloadCoordinator
import build.raft.app.network.binaryDownloadUrlDiagnostics
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMutationResult
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideSnapshot
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides
import build.raft.app.network.sync.ProcessReadStateV1DiagnosticOverride
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideMode
import build.raft.app.network.sync.ReadStateV1DiagnosticOverrideSnapshot
import build.hands.update.HandsDeviceId
import build.hands.update.HandsFeedback
import build.hands.update.HandsUpdateCheck
import build.hands.update.HandsUpdateEventListener
import build.hands.update.HandsUpdateStatus
import build.hands.update.UpdateChecker
import build.hands.update.internal.HandsClient
import build.hands.update.models.UpdateCheckResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.FileOutputStream
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okhttp3.OkHttpClient
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal const val THREAD_CAMERA_CAPTURE_CACHE_DIR_NAME = "slock-camera-captures"
internal const val THREAD_ATTACHMENT_IMAGE_MAX_EDGE_PX = 2048
internal const val THREAD_ATTACHMENT_IMAGE_JPEG_QUALITY = 82
internal const val THREAD_ATTACHMENT_IMAGE_COMPRESSION_ERROR = "attachment_image_compression_failed"
private val THREAD_ATTACHMENT_IMAGE_EXTENSIONS =
        setOf("avif", "bmp", "gif", "heic", "heif", "jpeg", "jpg", "png", "webp")
private val THREAD_ATTACHMENT_VIDEO_EXTENSIONS =
        setOf("3gp", "avi", "flv", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "webm", "wmv")

private class ThreadAttachmentImageCompressionException(
        message: String,
        cause: Throwable? = null,
) : IOException(message, cause)

private class ThreadImageCompressionCancelledException : IOException("cancelled")

private const val THREAD_IMAGE_COMPRESSION_CACHE_DIR_NAME = RAFT_PICKED_THREAD_ATTACHMENT_CACHE_DIR_NAME
private const val THREAD_IMAGE_COMPRESSION_SOURCE = "composer_image_compressor"
private const val THREAD_IMAGE_COMPRESSION_MAX_REQUEST_ID_LENGTH = 128
private const val THREAD_IMAGE_COMPRESSION_MAX_FILE_NAME_LENGTH = 256

private fun threadImageCompressionFailurePayload(): Map<String, Any> =
        mapOf(
                "code" to 400,
                "errorCode" to THREAD_ATTACHMENT_IMAGE_COMPRESSION_ERROR,
                "errorBodyText" to "Unable to compress image attachment"
        )

private fun normalizedThreadImageMimeType(value: String): String =
        value.substringBefore(';').trim().lowercase(Locale.US)

private fun threadImageCompressionFileName(fileName: String): String {
    val leaf = fileName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "image" }
    val stem = leaf.substringBeforeLast('.', leaf).ifBlank { "image" }
    val safeStem =
            stem.map { character ->
                if (
                        character.isLetterOrDigit() ||
                                character == '.' ||
                                character == '-' ||
                                character == '_' ||
                                character == ' '
                ) {
                    character
                } else {
                    '_'
                }
            }.joinToString("").trim().take(THREAD_IMAGE_COMPRESSION_MAX_FILE_NAME_LENGTH)
    return "${safeStem.ifBlank { "image" }}.jpg"
}

private fun threadImageCompressionPathInside(root: File, candidate: File): Boolean {
    val rootPath = root.canonicalPath.trimEnd(File.separatorChar) + File.separator
    return candidate.canonicalPath.startsWith(rootPath)
}

private fun parseThreadImageCompressionSource(
        fileRef: String,
        roots: List<File>
): File? {
    val raw = fileRef.trim()
    if (raw.isBlank() || raw.any(Char::isISOControl)) return null
    val path =
            if (raw.startsWith("/")) {
                raw
            } else {
                val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
                if (
                        !uri.scheme.equals("file", ignoreCase = true) ||
                                !uri.host.isNullOrBlank() ||
                                uri.query != null ||
                                uri.fragment != null
                ) {
                    return null
                }
                uri.path ?: return null
            }
    if (path.isBlank() || path.indexOf('\u0000') >= 0) return null
    val candidate = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
    if (!candidate.isFile || candidate.length() <= 0L) return null
    return candidate.takeIf { file -> roots.any { root -> threadImageCompressionPathInside(root, file) } }
}

private fun isThreadImageCompressionInput(
        fileName: String,
        mimeType: String,
        sourceFile: File
): Boolean {
    val normalizedMime = normalizedThreadImageMimeType(mimeType)
    if (!normalizedMime.startsWith("image/") || !sourceFile.isFile || sourceFile.length() <= 0L) {
        return false
    }
    val extension =
            fileName.substringAfterLast('.', "").trim().lowercase(Locale.US)
    if (extension in THREAD_ATTACHMENT_VIDEO_EXTENSIONS) return false
    // The provider-supplied display name is not authoritative.  A mismatched tuple can carry an
    // image MIME/name while the admitted cache path is actually a movie; reject the source path
    // extension before BitmapFactory gets a chance to interpret it as an image.
    val sourceExtension = sourceFile.extension.trim().lowercase(Locale.US)
    if (sourceExtension in THREAD_ATTACHMENT_VIDEO_EXTENSIONS) return false
    if (extension.isNotBlank() && extension !in THREAD_ATTACHMENT_IMAGE_EXTENSIONS) {
        // A renderer snapshot may carry a synthetic/unknown extension while still declaring a
        // valid image MIME.  Known non-image extensions are rejected above; unknown ones are
        // left to BitmapFactory's decode gate.
        return true
    }
    return true
}

private fun compressThreadImageFile(
        sourceFile: File,
        outputFile: File,
        isCancelled: () -> Boolean
) {
    fun checkCancelled() {
        if (isCancelled()) throw ThreadImageCompressionCancelledException()
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        throw ThreadAttachmentImageCompressionException("Unable to decode image attachment")
    }
    checkCancelled()
    val orientation =
            runCatching {
                ExifInterface(sourceFile.absolutePath).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    var decoded: Bitmap? = null
    var oriented: Bitmap? = null
    var resized: Bitmap? = null
    val partFile = File(outputFile.path + ".part")
    var committed = false
    try {
        // A cancellation may race the worker before it opens the output.  The part suffix keeps
        // that race from ever exposing a partially encoded JPEG at the final file name.
        runCatching { partFile.delete() }
        val sampleSize =
                imageCompressionSampleSizeForThreadImage(bounds.outWidth, bounds.outHeight)
        decoded =
                BitmapFactory.decodeFile(
                        sourceFile.absolutePath,
                        BitmapFactory.Options().apply { inSampleSize = sampleSize }
                ) ?: throw ThreadAttachmentImageCompressionException("Unable to decode image attachment")
        checkCancelled()
        oriented = decoded
        val decodedBitmap = requireNotNull(decoded)
        val orientationMatrix = threadImageOrientationMatrix(orientation)
        if (!orientationMatrix.isIdentity) {
            oriented = Bitmap.createBitmap(
                    decodedBitmap,
                    0,
                    0,
                    decodedBitmap.width,
                    decodedBitmap.height,
                    orientationMatrix,
                    true
            )
        }
        checkCancelled()
        val orientedBitmap = requireNotNull(oriented)
        val longestEdge = max(orientedBitmap.width, orientedBitmap.height)
        val scale = THREAD_ATTACHMENT_IMAGE_MAX_EDGE_PX.toFloat() /
                longestEdge.coerceAtLeast(1).toFloat()
        resized =
                if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                            orientedBitmap,
                            (orientedBitmap.width * scale).roundToInt().coerceAtLeast(1),
                            (orientedBitmap.height * scale).roundToInt().coerceAtLeast(1),
                            true
                    )
                } else {
                    orientedBitmap
                }
        checkCancelled()
        val resizedBitmap = requireNotNull(resized)
        val parent = outputFile.parentFile
        if (parent == null || (!parent.exists() && !parent.mkdirs()) || !parent.isDirectory) {
            throw ThreadAttachmentImageCompressionException("Attachment cache unavailable")
        }
        FileOutputStream(partFile).use { stream ->
            if (!resizedBitmap.compress(
                            Bitmap.CompressFormat.JPEG,
                            THREAD_ATTACHMENT_IMAGE_JPEG_QUALITY,
                            stream
                    )
            ) {
                throw ThreadAttachmentImageCompressionException("Unable to encode image attachment")
            }
        }
        checkCancelled()
        if (!partFile.isFile || partFile.length() <= 0L) {
            throw ThreadAttachmentImageCompressionException("Unable to encode image attachment")
        }
        checkCancelled()
        if (!partFile.renameTo(outputFile)) {
            throw ThreadAttachmentImageCompressionException("Unable to commit image attachment")
        }
        committed = true
        checkCancelled()
        if (!outputFile.isFile || outputFile.length() <= 0L) {
            throw ThreadAttachmentImageCompressionException("Unable to encode image attachment")
        }
    } catch (throwable: Throwable) {
        if (throwable is ThreadImageCompressionCancelledException ||
                        throwable is ThreadAttachmentImageCompressionException
        ) {
            throw throwable
        }
        throw ThreadAttachmentImageCompressionException(
                throwable.message ?: "Unable to compress image attachment",
                throwable
        )
    } finally {
        if (!committed || isCancelled()) {
            runCatching { partFile.delete() }
            runCatching { outputFile.delete() }
        }
        if (resized !== oriented) resized?.recycleIfNeededForThreadImage()
        if (oriented !== decoded) oriented?.recycleIfNeededForThreadImage()
        decoded?.recycleIfNeededForThreadImage()
    }
}

private fun imageCompressionSampleSizeForThreadImage(sourceWidth: Int, sourceHeight: Int): Int {
    var sampleSize = 1
    val sampledEdge = max(sourceWidth, sourceHeight).toLong()
    while (
            sampleSize <= Int.MAX_VALUE / 2 &&
                    sampledEdge / (sampleSize.toLong() * 2L) >= THREAD_ATTACHMENT_IMAGE_MAX_EDGE_PX
    ) {
        sampleSize *= 2
    }
    return sampleSize
}

private fun threadImageOrientationMatrix(orientation: Int): Matrix =
        Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    postRotate(90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    postRotate(-90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(-90f)
            }
        }

private fun Bitmap.recycleIfNeededForThreadImage() {
    runCatching {
        if (!isRecycled) recycle()
    }
}

/**
 * Environment-only summary text (used by the compact Hands feedback share reference and as the
 * header of [formatMergedSettingsDiagnosticsExportText]).
 */
internal fun formatSettingsDiagnosticsSummaryText(about: Map<String, Any>): String =
        buildString {
            appendLine("Raft diagnostics")
            appendLine()
            appendLine("Environment")
            appendMergedSettingsDiagnosticsEnvironmentRows(about)
        }

internal const val SETTINGS_DIAGNOSTICS_COPY_MAX_LOG_CHARS = 64_000
internal const val SETTINGS_DIAGNOSTICS_COPY_MAX_TOTAL_CHARS = 80_000

/**
 * User-facing Settings -> Diagnostics / About copy & share text: includes the Environment summary
 * plus sanitized recent logs, safely capped below Android's Binder clipboard transaction limit.
 */
internal fun formatSettingsDiagnosticsCopyShareText(
        about: Map<String, Any>,
        recentLogs: String,
        hasFallbackDiagnosticsLogs: Boolean,
        maxTotalChars: Int = SETTINGS_DIAGNOSTICS_COPY_MAX_TOTAL_CHARS,
): String {
    val safeMaxTotalChars = maxTotalChars.coerceAtLeast(0)
    val sanitizedLogs = build.raft.app.core.data.diagnostics.DiagnosticsSanitizer.sanitize(recentLogs).trim()
    val headerOnly =
            formatMergedSettingsDiagnosticsExportText(
                    about = about,
                    recentLogs = "",
                    hasFallbackDiagnosticsLogs = hasFallbackDiagnosticsLogs,
            )
    if (sanitizedLogs.isEmpty()) return headerOnly.take(safeMaxTotalChars)
    val overheadChars =
            formatMergedSettingsDiagnosticsExportText(
                    about = about,
                    recentLogs = "X",
                    hasFallbackDiagnosticsLogs = hasFallbackDiagnosticsLogs,
            ).length - 1
    val logBudget = (safeMaxTotalChars - overheadChars).coerceAtLeast(0)
    val boundedLogs =
            if (sanitizedLogs.length > logBudget) {
                sanitizedLogs.takeLast(logBudget)
            } else {
                sanitizedLogs
            }
    return formatMergedSettingsDiagnosticsExportText(
            about = about,
            recentLogs = boundedLogs,
            hasFallbackDiagnosticsLogs = hasFallbackDiagnosticsLogs,
    ).take(safeMaxTotalChars)
}

private fun StringBuilder.appendMergedSettingsDiagnosticsEnvironmentRows(about: Map<String, Any>) {
    appendDiagnosticsExportLine("App", about.diagnosticsStringValue("appName").ifBlank { "Raft" })
    appendDiagnosticsExportLine("Version", about.diagnosticsStringValue("versionLabel"))
    appendDiagnosticsExportLine("Version code", about.diagnosticsStringValue("versionCodeLabel"))
    appendDiagnosticsExportLine("Build", about.diagnosticsStringValue("buildLabel"))
    appendDiagnosticsExportLine("Source", about.diagnosticsStringValue("sourceLabel"))
    appendDiagnosticsExportLine("Package", about.diagnosticsStringValue("packageName"))
    appendDiagnosticsExportLine("Platform", about.diagnosticsStringValue("platformLabel"))
    appendDiagnosticsExportLine("SDK", about.diagnosticsStringValue("sdkLabel"))
    appendDiagnosticsExportLine("Device", about.diagnosticsStringValue("deviceLabel"))
    appendDiagnosticsExportLine("Model", about.diagnosticsStringValue("modelLabel"))
    appendDiagnosticsExportLine("WebView", about.diagnosticsStringValue("webViewLabel"))
    appendDiagnosticsExportLine("Install time", about.diagnosticsStringValue("installTimeLabel"))
    appendDiagnosticsExportLine("Screen", about.diagnosticsStringValue("screenLabel"))
    appendDiagnosticsExportLine("Density", about.diagnosticsStringValue("densityLabel"))
    appendDiagnosticsExportLine("Font scale", about.diagnosticsStringValue("fontScaleLabel"))
    appendDiagnosticsExportLine("Session", about.diagnosticsStringValue("sessionStatusLabel"))
    appendDiagnosticsExportLine("Signed in user", about.diagnosticsStringValue("signedInUserLabel"))
    appendDiagnosticsExportLine("Selected server", about.diagnosticsStringValue("selectedServerLabel"))
    appendDiagnosticsExportLine("Socket", about.diagnosticsStringValue("socketStatusLabel"))
}

/** The summary inside the Feedback diagnostics attachment; never copied or shared. */
internal fun formatMergedSettingsDiagnosticsExportText(
        about: Map<String, Any>,
        recentLogs: String,
        hasFallbackDiagnosticsLogs: Boolean
): String =
        buildString {
            append(formatSettingsDiagnosticsSummaryText(about))
            appendLine()
            appendLine("App diagnostics")
            appendDiagnosticsExportLine("TDLog", "disabled")
            appendDiagnosticsExportLine(
                    "App JSONL log",
                    if (hasFallbackDiagnosticsLogs) {
                        "enabled"
                    } else {
                        "pending"
                    }
            )
            appendDiagnosticsExportLine("Attachment", "App-owned diagnostics JSONL files are included in this zip when available.")
            appendLine()
            appendLine("Recent logs")
            appendLine()
            appendLine(recentLogs.trim().ifBlank { "No local diagnostics log files are currently available." })
        }

/** The "Recent logs" section of the summary inside a feedback zip: the logs are files next to it. */
internal const val FeedbackZipRecentLogsPointer =
    "In this zip: app_logs/ (recent-memory.jsonl = last minutes at full detail; launch-*/ = log shards, " +
        "see app_logs/feedback-selection.txt) and auth_logs/."

internal fun settingsDiagnosticsEnvironmentSection(exportText: String): String {
    val environmentStart = exportText.indexOf("Environment")
    if (environmentStart < 0) return ""
    val sectionStart = environmentStart + "Environment".length
    val diagnosticsStart = exportText.indexOf("\nApp diagnostics", sectionStart)
    val sectionEnd = if (diagnosticsStart >= 0) diagnosticsStart else exportText.length
    return exportText.substring(sectionStart, sectionEnd).trim()
}

internal fun settingsFeedbackShareEnvironmentSection(exportText: String): String {
    val allowedLabels =
        setOf(
            "App",
            "Version",
            "Version code",
            "Build",
            "Source",
            "Platform",
            "SDK",
            "Device",
            "Model",
            "WebView"
        )
    return settingsDiagnosticsEnvironmentSection(exportText)
        .lineSequence()
        .filter { line -> line.substringBefore(":").trim() in allowedLabels }
        .joinToString("\n")
}

internal fun handsFeedbackAttachmentNames(attachmentNames: List<String>): List<String> =
    attachmentNames
        .asSequence()
        .map { name ->
            name.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[\\r\\n]+"), " ")
                .trim()
        }
        .filter { it.isNotBlank() }
        .toList()

internal fun handsFeedbackAttachmentBlock(attachmentNames: List<String>): String? {
    val normalizedNames = handsFeedbackAttachmentNames(attachmentNames)
    if (normalizedNames.isEmpty()) return null
    return (listOf("attachments:") + normalizedNames).joinToString("\n")
}

internal fun formatHandsFeedbackShareText(
    ticketId: String,
    description: String,
    environment: String,
    utcTime: String,
    localTime: String,
    feedbackAppSlug: String,
    feedbackChannel: String,
    updateRoute: HandsUpdateRoute,
    deviceId: String,
    attachmentNames: List<String>
): String =
    buildString {
        append("Hands feedback ").append(ticketId.take(8))
        appendLine()
        append("Ticket: ").append(ticketId)
        appendLine()
        handsFeedbackAttachmentBlock(attachmentNames)?.let { block -> appendLine(block) }
        append("Submitted: ").append(utcTime).append(" (local ").append(localTime).append(")")
        appendLine()
        append("Hands feedback route: slug=").append(feedbackAppSlug)
            .append(", channel=").append(feedbackChannel)
        appendLine()
        append("SlockHandsUpdate request: mode=").append(updateRoute.mode)
            .append(", slug=").append(updateRoute.appSlug)
            .append(", channel=").append(updateRoute.channel)
            .append(", device_id=").append(deviceId.ifBlank { "--" })
        appendLine()
        appendLine()
        appendLine("Environment:")
        appendLine(environment.ifBlank { "--" })
        appendLine()
        appendLine()
        append("Feedback:")
        appendLine()
        append(description)
    }

private fun Map<String, Any>.diagnosticsStringValue(key: String): String =
        this[key]?.toString().orEmpty()

private fun StringBuilder.appendDiagnosticsExportLine(label: String, value: String?) {
    append(label)
    append(": ")
    appendLine(value?.takeIf { it.isNotBlank() } ?: "--")
}

/**
 * The capture slices of `exportThreadShareImage`'s `fragments`: one PNG path per line, a blank
 * line between messages (ThreadPage `threadShareFragmentsParam`). Each group is one message.
 */
internal fun threadShareFragmentGroups(fragments: String): List<List<String>> {
    val groups = mutableListOf<List<String>>()
    var current = mutableListOf<String>()
    fragments.lineSequence().map { it.trim() }.forEach { line ->
        if (line.isEmpty()) {
            if (current.isNotEmpty()) groups += current
            current = mutableListOf()
        } else {
            current += line
        }
    }
    if (current.isNotEmpty()) groups += current
    return groups
}

internal data class RaftLoadReadiness(
    val succeeded: Boolean,
    val completedAtMillis: Long
)

internal data class RaftRenderReadinessSnapshot(
    val createdAtMillis: Long,
    val resumedAtMillis: Long?,
    val topPageLoad: RaftLoadReadiness?,
    val childPageLoad: RaftLoadReadiness?,
    val hasWindowFocus: Boolean,
    val contentWidth: Int,
    val contentHeight: Int
)

private data class PendingAndroidAttachmentSaveAs(
    val operationId: String,
    val source: AndroidAttachmentContentUriSource,
    val owner: AndroidAttachmentOwnerLease,
    val attachmentId: String,
    val callback: RaftBridgeCallback?,
    val restoredFromActivityResultState: Boolean = false
)

private fun PendingAndroidAttachmentSaveAs.toSavedState(): Bundle =
        Bundle().apply {
            putString("operationId", operationId)
            putString("sourceKind", source.kind.name)
            putString("sourceUri", source.contentUri)
            putString("mimeType", source.mimeType)
            putString("displayName", source.displayName)
            putLong("sizeBytes", source.sizeBytes)
            putString("shellInstanceId", owner.shellInstanceId)
            putString("scopeId", owner.scopeId)
            putLong("authEpoch", owner.authEpoch)
            putString("principalKey", owner.principalKey)
            putLong("generation", owner.generation)
            putString("attachmentId", attachmentId)
        }

private fun Bundle.toPendingAndroidAttachmentSaveAs(): PendingAndroidAttachmentSaveAs? =
        runCatching {
            val sourceKind = AndroidAttachmentOpenSourceKind.valueOf(checkNotNull(getString("sourceKind")))
            PendingAndroidAttachmentSaveAs(
                    operationId = checkNotNull(getString("operationId")),
                    source =
                            AndroidAttachmentContentUriSource(
                                    kind = sourceKind,
                                    contentUri = checkNotNull(getString("sourceUri")),
                                    mimeType = checkNotNull(getString("mimeType")),
                                    displayName = checkNotNull(getString("displayName")),
                                    sizeBytes = getLong("sizeBytes"),
                                    durableCache = sourceKind == AndroidAttachmentOpenSourceKind.PublicDownload
                            ),
                    owner =
                            AndroidAttachmentOwnerLease(
                                    shellInstanceId = checkNotNull(getString("shellInstanceId")),
                                    scopeId = checkNotNull(getString("scopeId")),
                                    authEpoch = getLong("authEpoch"),
                                    principalKey = checkNotNull(getString("principalKey")),
                                    generation = getLong("generation")
                            ),
                    attachmentId = checkNotNull(getString("attachmentId")),
                    callback = null,
                    restoredFromActivityResultState = true
            )
        }.getOrNull()

internal fun restoredThreadCameraCaptureFile(cacheDir: File, savedPath: String?): File? {
    val cameraDir = File(cacheDir, THREAD_CAMERA_CAPTURE_CACHE_DIR_NAME).canonicalFile
    val candidate = savedPath?.takeIf(String::isNotBlank)?.let(::File)?.canonicalFile ?: return null
    return candidate.takeIf { file ->
        file.parentFile == cameraDir &&
            file.name.startsWith("camera-") &&
            file.name.endsWith(".jpg") &&
            file.isFile
    }
}

internal fun discardRestoredThreadCameraCaptureResult(file: File): Boolean =
    !file.exists() || file.delete()

private fun PendingAndroidAttachmentSaveAs.ownerOperationIsCurrent(): Boolean =
        restoredFromActivityResultState || ProcessAndroidAttachmentOwners.admit(owner)

/**
 * The Android page host: renders one page (any page registered with `RaftCmpRouter`, i.e. every
 * :shared page through `RaftPageRegistry`) with Compose Multiplatform inside `RaftCmpRoot`.
 *
 * Launched with the `pageName` / `pageData` extras through [start] / [startAppShell]. The app
 * shell runs in the [RaftAppShellActivity] / [RaftDocumentShellActivity] subclasses (task and
 * document launch modes); [RaftLegacyHostActivity] is kept only as a manifest entry point.
 *
 * - Edge to edge: pages pad themselves with window insets; the host also publishes the bar
 *   heights in pageData and as `slockWindowInsetsChanged` host events (Kuikly host contract).
 * - Back: Compose `BackHandler`s registered by the page run first; this host's fallback callback
 *   moves the app shell task to the back or finishes the page.
 * - Navigation 3 (on by default on Android Alpha/Release, remote kill-switch via
 *   `mobile_nav3_stack_v1` variant `"off"`/`"kill"`/`"disabled"`): the app shell draws the shared
 *   page stack and opens authenticated in-app pages on it by default ([RaftAndroidNav3StackContent],
 *   exclusions in RaftHostActivityOnlyPages / RaftAndroidNav3Stack.kt). Off, nothing here changes.
 * - Native capabilities: [RaftBridgeModule] behind [RaftCmpHost.bridgeTransport]
 *   (sync and async), host-bound ones through [RaftHostActivity].
 */
internal open class RaftCmpActivity :
    ComponentActivity(),
    RaftHostActivity,
    RaftCmpNavigator,
    RaftWebViewFileChooserHost {

    private val playUpdateControllerDelegate =
        lazy {
            if (BuildConfig.HANDS_APK_UPDATE_ENABLED) {
                null
            } else {
                RaftAndroidPlayInAppUpdates.create(application) {
                    RaftBridgeModule.emitPlayUpdateStatusEvent()
                }
            }
        }
    private val playUpdateController: RaftAndroidPlayUpdateController? by playUpdateControllerDelegate
    private val bridgeDelegate =
        lazy {
            val activityRef = WeakReference<Activity>(this)
            RaftBridgeModule(
                applicationContext,
                hostActivity = { activityRef.get() },
                playUpdateController = { playUpdateController },
            )
        }
    private val bridge by bridgeDelegate
    private val hostEvents = RaftHostEvents()
    private val windowFocusCoordinator = RaftFocusCoordinator()
    private val adaptivePaneHostDelegate =
        lazy {
            AndroidAdaptivePaneHost(
                activity = this,
                sendEvent = { event, data -> sendHostEvent(event, data) },
            )
        }
    private val adaptivePaneHost by adaptivePaneHostDelegate
    private val renderReadinessCreatedAtMillis = SystemClock.elapsedRealtime()
    @Volatile private var renderReadinessResumedAtMillis: Long? = null
    private val postFirstFrameResumeCoordinator = RaftPostFirstFrameResumeCoordinator()
    private var postFirstFrameResumeJob: Job? = null
    private var pendingPostFirstFrameVisibilityReport = false
    @Volatile private var renderReadinessTopPageLoad: RaftLoadReadiness? = null
    private val renderReadinessChildLoads = ConcurrentHashMap<String, RaftLoadReadiness>()
    private var pageSpec: RaftPageSpec? = null
    // Navigation 3 page stack of the app shell window; null with the switch off or on any other page.
    private var nav3Stack: RaftPageStack? = null
    // nav_transition_frames: one line per push, pop and predictive back gesture of that stack.
    private val nav3TransitionProbe by lazy {
        RaftNavTransitionFrameProbe(
            activity = this,
            isImeOpenForActivity = { activity -> (activity as? RaftCmpActivity)?.isHostImeOpen() },
        )
    }
    // dm:@artin:#236: the probe plus `ime_diag stack_back_*` lines for predictive back previews.
    private val nav3TransitionDiag by lazy { ImeDiagStackTransitions(nav3TransitionProbe, ::imeDiagWindowState) }
    // The page keys saved before this instance was recreated (process death, recreation).
    private var nav3SavedKeysText: String? = null
    // The shell tab under the stack's pages: written by the shell, saved with the keys.
    private val nav3RootTab = RaftStackRootTab()
    private var nav3SavedRootTab: String? = null
    // onNewIntent resets the window to the shell: the recreation must not bring the stack back.
    private var nav3DropStackOnSave = false
    // Activity results asked for by stack pages (picker, camera, WebView file chooser), by page key.
    // Made in onCreate, as results can come back before the (deferred) stack is attached.
    private var nav3Results: RaftStackActivityResults? = null
    // Instance-owned: onNewIntent may replace the Intent before this instance is destroyed.
    private var loginTransitionToken: String? = null
    private var homeColdStartSplashGate: HomeColdStartSplashGate? = null
    /** The canvas last painted behind the page, and the deferred recents task colour updater. */
    private var hostCanvasArgb: Int? = null
    private val recentsTaskColor = DeferredRecentsTaskColor()
    private var homeColdStartSplashTimeoutLogged = false
    private var homeColdStartUsesNativeHold = false
    private var homeColdStartHoldView: View? = null
    private val homeColdStartTimeoutRunnable = Runnable { handleHomeColdStartTimeout() }
    private val homeColdStartFallbackTimeoutRunnable =
        Runnable { handleHomeColdStartFallbackTimeout() }
    private var homeColdStartFirstDrawListener: ViewTreeObserver.OnDrawListener? = null
    private var hostAttached = false
    /** A new Intent arrived while not resumed: rebuild on the next resume ([raftHostRecreatesOnNewIntentNow]). */
    private var recreateOnResume = false
    /** The server-switch tap that opened this shell window (page data), for its first-frame line. */
    private var serverSwitchTapEpochMillis = 0L
    /** White-screen diagnostics: when this window was created and whether its page has drawn. */
    private var hostCreatedAtMillis = 0L
    private var hostFirstFrameDrawn = false
    private val whiteScreenHandler = Handler(Looper.getMainLooper())
    private val whiteScreenWatch = Runnable { checkWindowWhiteScreen() }
    // Hands 1af517cc / 5f4a14be: single authoritative IME height for this window on API 30+,
    // driven from onApplyWindowInsets when settled and WindowInsetsAnimation.onProgress per frame
    // during animations (see RaftHostImeInsets and AndroidImeAnimationTracker).
    private val hostImeInsets: RaftHostImeInsets? =
            if (Build.VERSION.SDK_INT >= 30) RaftHostImeInsets() else null
    // Hands 1af517cc / 5f4a14be: tracks platform IME animations into hostImeInsets.imeBottomPx
    // with Choreographer vsync-aligned settlement and one summary log per animation.
    private var imeAnimationTracker: AndroidImeAnimationTracker<WindowInsetsAnimation>? = null
    private var cmpFirstFrameListener: ViewTreeObserver.OnDrawListener? = null
    private var databaseLaunchDrawListener: ViewTreeObserver.OnDrawListener? = null
    private val threadAttachmentPickerLatch = AndroidPendingAttachmentPickerLatch<PendingThreadAttachmentUpload>()
    private var pendingAttachmentPickerRecoveryRunnable: Runnable? = null
    private var pendingThreadCameraCapture: PendingThreadCameraCapture? = null
    private var pendingAttachmentSaveAs: PendingAndroidAttachmentSaveAs? = null
    private var androidShellLaunchTarget: AndroidShellLaunchTarget? = null
    private val shellWindowOwnerToken: String = "raft-activity-${androidShellWindowOwnerSequence.incrementAndGet()}"
    private val realtimeVisibilityOwnerId: String by lazy {
        androidShellLaunchTarget?.shellInstanceId
            ?: pageSpec?.pageData?.shellInstanceId?.trim()?.takeIf(String::isNotBlank)
            ?: "legacy-app-shell"
    }
    // Registered before the page composes, so every Compose BackHandler the page installs runs first.
    private val hostSystemBackCallback =
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleHostSystemBack()
                }
            }
    private val threadImageAttachmentPickerLauncher: ActivityResultLauncher<PickVisualMediaRequest> =
            registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
                handleThreadAttachmentPickerResult(uris)
            }
    private val threadFileAttachmentPickerLauncher: ActivityResultLauncher<Array<String>> =
            registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                handleThreadAttachmentPickerResult(uris, persistable = true)
            }
    private val threadCameraAttachmentLauncher: ActivityResultLauncher<Uri> =
            registerForActivityResult(RaftTakePictureContract()) { captured ->
                handleThreadCameraCaptureResult(captured)
            }
    private val attachmentSaveAsLauncher: ActivityResultLauncher<Intent> =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                handleAttachmentSaveAsResult(result.resultCode, result.data?.data)
            }
    private var pendingWebViewFileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebViewFileChooserAllowMultiple: Boolean = false
    private val webViewFileChooserLauncher: ActivityResultLauncher<Intent> =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                val callback = pendingWebViewFileChooserCallback
                pendingWebViewFileChooserCallback = null
                val allowMultiple = pendingWebViewFileChooserAllowMultiple
                pendingWebViewFileChooserAllowMultiple = false
                val requestId = pendingWebViewFileChooserStackRequest
                pendingWebViewFileChooserStackRequest = null
                if (callback == null) {
                    nav3Results?.dropRecreated(RAFT_STACK_RESULT_WEB_FILE_CHOOSER)
                    return@registerForActivityResult
                }
                // A stack page's chooser: its files only while that page is still open.
                val deliver = requestId == null || nav3Results?.complete(requestId) != false
                val uris =
                    if (deliver) {
                        parseWebViewFileChooserResult(
                            resultCode = result.resultCode,
                            data = result.data,
                            allowMultiple = allowMultiple,
                        )
                    } else {
                        null
                    }
                RaftAppLog.record(
                    TAG,
                    "web_file_chooser_result resultCode=${result.resultCode} deliver=$deliver " +
                        "allowMultiple=$allowMultiple uriCount=${uris?.size ?: 0} " +
                        "hasClipData=${result.data?.clipData != null} hasData=${result.data?.data != null}",
                )
                callback.onReceiveValue(uris)
            }
    private var pendingWebViewFileChooserStackRequest: String? = null

    override fun launchSandboxWebViewFileChooser(
        params: WebChromeClient.FileChooserParams,
        callback: ValueCallback<Array<Uri>>,
    ): Boolean {
        if (pendingWebViewFileChooserCallback != null) {
            RaftAppLog.record(TAG, "web_file_chooser_rejected reason=pending_callback")
            callback.onReceiveValue(null)
            return true
        }
        runCatching {
            val allowMultiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
            val primaryIntent = buildWebViewFileChooserIntent(params)
            pendingWebViewFileChooserCallback = callback
            pendingWebViewFileChooserAllowMultiple = allowMultiple
            // A file input is a tap on the page on screen: the top stack page asked (not the shell).
            pendingWebViewFileChooserStackRequest =
                nav3TopPageKey()?.let { key -> nav3Results?.begin(key, RAFT_STACK_RESULT_WEB_FILE_CHOOSER) }
            RaftAppLog.record(
                TAG,
                "web_file_chooser_launch mode=${params.mode} allowMultiple=$allowMultiple " +
                    "primaryType=${primaryIntent.type.orEmpty()} " +
                    "extraMimeCount=${primaryIntent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.size ?: 0}",
            )
            launchWebViewFileChooserWithFallback(
                primaryIntent = primaryIntent,
                allowMultiple = allowMultiple,
                onFallback = {
                    RaftAppLog.record(
                        TAG,
                        "web_file_chooser_fallback reason=activity_not_found allowMultiple=$allowMultiple",
                    )
                },
                launch = { intent -> webViewFileChooserLauncher.launch(intent) },
            )
        }.onFailure { failure ->
            pendingWebViewFileChooserCallback = null
            pendingWebViewFileChooserAllowMultiple = false
            pendingWebViewFileChooserStackRequest?.let { nav3Results?.complete(it) }
            pendingWebViewFileChooserStackRequest = null
            RaftAppLog.record(
                TAG,
                "web_file_chooser_launch_failed reason=${failure::class.java.simpleName}",
            )
            callback.onReceiveValue(null)
        }
        // WebChromeClient.onShowFileChooser requires returning true whenever filePathCallback is
        // invoked (including cancellation via onReceiveValue(null)); returning false after calling
        // onReceiveValue(null) makes Chromium cancel it a second time and crash.
        return true
    }

    /** The content key of the stack page on screen, or null (stack off, or the shell on top). */
    private fun nav3TopPageKey(): String? {
        val pages = nav3Stack?.pages ?: return null
        return pages.lastOrNull()?.takeIf { pages.size > 1 }?.contentKey
    }
    private val pageName: String
        get() = resolvedPageName(intent)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Consume any one-shot dead-launcher handoff or persisted launcher server BEFORE
        // prepareHomeColdStartSplashIfNeeded() so cold-start splash gating sees the final
        // initialTab/tapEpochMillis, and strip FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY after writing
        // the sanitized/merged payload so subsequent resolvedPageData(intent) calls keep it.
        val clearSavedNav3ForPendingLaunch =
            if (this is RaftAppShellActivity) {
                val multiShellHostEnabled =
                    runCatching {
                        KeyValueChatLayoutPreferenceStore(raftSharedPreferenceStore())
                            .readMultiShellHostEnabledSync()
                    }.getOrDefault(false)
                prepareAndroidAppShellCreateIntent(
                    intent = intent,
                    taskId = taskId,
                    multiShellHostEnabled = multiShellHostEnabled,
                    currentOwner = { currentAndroidShellRouteOwner(applicationContext) },
                )
            } else {
                false
            }
        prepareHomeColdStartSplashIfNeeded()
        super.onCreate(savedInstanceState)
        if (!AndroidLoginTransitionRouting.observeHost(this)) {
            finish()
            return
        }
        raftLegacyAppShellTabRedirect(pageName, JSONObject(resolvedPageData(intent).text))?.let { shellPageData ->
            // Old page name of an app-shell tab (the Home 动态 page): open the shell on that tab.
            RaftAppLog.record("SlockKuiklyActivity", "legacy_tab_page_redirect page=$pageName")
            startAppShell(this, shellPageData)
            finish()
            return
        }
        if (pageName == PAGE_LOGIN) {
            loginTransitionToken = AndroidLoginTransitionRouting.bindLogin(
                this,
                intent.getStringExtra(AndroidLoginTransitionRouting.KEY_LOGIN_TRANSITION_TOKEN),
            )
            if (loginTransitionToken == null) {
                finish()
                return
            }
            intent.putExtra(AndroidLoginTransitionRouting.KEY_LOGIN_TRANSITION_TOKEN, loginTransitionToken)
        }
        requestHighestSupportedDisplayMode()
        schedulePickedThreadAttachmentCacheCleanup()
        installHuaweiAndroid12InsetsAnimationWorkaroundIfNeeded()
        nav3SavedKeysText =
            if (clearSavedNav3ForPendingLaunch) null else savedInstanceState?.getString(RAFT_NAV3_STACK_STATE_KEY)
        nav3SavedRootTab =
            if (clearSavedNav3ForPendingLaunch) null else savedInstanceState?.getString(RAFT_NAV3_STACK_ROOT_TAB_KEY)
        nav3Results =
            RaftStackActivityResults(
                isOpen = { key -> nav3Stack?.pages?.any { it.contentKey == key } == true },
                log = { line -> RaftAppLog.record(TAG, line) },
            ).apply { restore(savedInstanceState?.getString(RAFT_NAV3_STACK_RESULTS_KEY)) }
        pendingAttachmentSaveAs =
                savedInstanceState
                    ?.getBundle(ATTACHMENT_SAVE_AS_STATE_KEY)
                    ?.toPendingAndroidAttachmentSaveAs()
        pendingThreadCameraCapture = savedInstanceState
            ?.getString(THREAD_CAMERA_CAPTURE_STATE_KEY)
            ?.let { restoredThreadCameraCaptureFile(applicationContext.cacheDir, it) }
            ?.let { file ->
                PendingThreadCameraCapture(
                    uri = FileProvider.getUriForFile(
                        applicationContext,
                        "${applicationContext.packageName}.fileprovider",
                        file,
                    ),
                    file = file,
                    restoredAfterActivityRecreation = true,
                )
            }
        onBackPressedDispatcher.addCallback(this, hostSystemBackCallback)
        observeImeDiagBackGestures()
        // Seed the light/dark mode before anything is drawn: the resources carry the app's own
        // choice (RaftAndroidNightMode; the OS setting under System). Later switches arrive
        // through onConfigurationChanged (uiMode is a handled config change, see the manifest).
        RaftAppAppearanceRuntime.onSystemDarkChanged(androidSystemDark())
        RaftAppAppearanceRuntime.ensureLoaded()
        setContentView(R.layout.activity_raft)
        applyHostCanvasColor(hostWindowBackgroundColor())
        registerAndroidShellWindow(intent)
        // task #151: this page is the top of its task now (Activity-path push rules, RaftActivityPageOpens).
        RaftActivityPageOpens.Process.created(this, taskId, pageName, activityRoutePageData(resolvedPageData(intent).text))
        serverSwitchTapEpochMillis = pendingServerSwitchTapEpochMillis(intent)
        hostCreatedAtMillis = SystemClock.elapsedRealtime()
        whiteScreenHandler.postDelayed(whiteScreenWatch, RAFT_WHITE_SCREEN_SUSPECT_MS)
        setupImmersiveMode()
        setupImeInsetsRelayout()
        suppressVisualKeyboard()
        installHomeColdStartNativeHoldIfNeeded()
        if (homeColdStartUsesNativeHold) {
            attachHostAfterHoldFirstDraw()
        } else {
            attachHost()
        }
    }

    /**
     * High-refresh-rate support: adaptive-refresh devices (120Hz panels) cap
     * third-party windows at 60Hz unless the window explicitly requests a
     * display mode. Pick the highest-refresh [Display.Mode] that keeps the
     * current resolution so SurfaceFlinger is allowed to run this window at
     * 90/120Hz. Compose's frame clock follows `Choreographer`, which then
     * ticks at the unlocked rate. No-op below API 23 or when the panel exposes
     * a single mode.
     */
    private fun requestHighestSupportedDisplayMode() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val currentDisplay =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    display
                } else {
                    @Suppress("DEPRECATION") windowManager.defaultDisplay
                }
                        ?: return
        val currentMode = currentDisplay.mode ?: return
        val current =
                DisplayModeSpec(
                        modeId = currentMode.modeId,
                        physicalWidth = currentMode.physicalWidth,
                        physicalHeight = currentMode.physicalHeight,
                        refreshRate = currentMode.refreshRate,
                )
        val supported =
                currentDisplay.supportedModes?.map {
                    DisplayModeSpec(
                            modeId = it.modeId,
                            physicalWidth = it.physicalWidth,
                            physicalHeight = it.physicalHeight,
                            refreshRate = it.refreshRate,
                    )
                }
                        ?: return
        val bestMode = selectHighestRefreshSameResolutionMode(current, supported) ?: return
        val attrs = window.attributes
        attrs.preferredDisplayModeId = bestMode.modeId
        window.attributes = attrs
    }

    private fun installHuaweiAndroid12InsetsAnimationWorkaroundIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (
            !shouldUseMainThreadInsetsAnimationRunner(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                sdkInt = Build.VERSION.SDK_INT,
            )
        ) {
            return
        }

        // Keep this callback installed through ViewRoot teardown. On Android 12 its presence makes
        // InsetsController select the main-thread runner instead of InsetsAnimationThread, whose
        // asynchronous cancellation can leave a queued Surface transaction behind destroySurface.
        window.decorView.setWindowInsetsAnimationCallback(
            object : WindowInsetsAnimation.Callback(
                WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE
            ) {
                override fun onProgress(
                    insets: WindowInsets,
                    runningAnimations: MutableList<WindowInsetsAnimation>,
                ): WindowInsets = insets
            }
        )
        RaftAppLog.w(
            "SlockWindowInsets",
            "main_thread_insets_animation_runner_enabled " +
                "manufacturer=${Build.MANUFACTURER} model=${Build.MODEL} " +
                "sdk=${Build.VERSION.SDK_INT}",
        )
    }

    private fun attachHostAfterHoldFirstDraw() {
        val content = findViewById<View>(android.R.id.content)
        var drawObserved = false
        val listener =
            ViewTreeObserver.OnDrawListener {
                if (drawObserved) return@OnDrawListener
                drawObserved = true
                content.post {
                    removeHomeColdStartFirstDrawListener(content)
                    attachHost()
                }
            }
        homeColdStartFirstDrawListener = listener
        content.viewTreeObserver.addOnDrawListener(listener)
    }

    private fun attachHost() {
        if (hostAttached || isFinishing || isDestroyed) return
        RaftAdapters.init(applicationContext)
        val container = findViewById<ViewGroup>(R.id.raft_container)
        val spec = createPageSpec()
        pageSpec = spec
        RaftPerformanceDiagnostics.install(window)
        RaftPerformanceDiagnostics.updateRoute(container, spec.pageName)
        RaftPerformanceDiagnostics.updateOperation(container, "cmp_attach")
        if (!RaftCmpRouter.rendersOnCmp(spec.pageName)) {
            // RaftCmpRoot renders a placeholder; keep the old recoverable error surface on top.
            RaftAppLog.e(TAG, "cmp_host_unknown_page page=${spec.pageName}")
            showHostErrorSurface("UNKNOWN_PAGE")
        }
        val args = RaftCmpPageArgs.fromJsonText(spec.pageName, spec.pageData.text)
        val transport = KuiklyBridgeModuleTransport(bridge)
        val host =
            RaftCmpHost(
                capabilities = BridgeWireHostCapabilities(transport),
                navigator = this,
                bridgeTransport = transport,
                events = hostEvents,
                childPageLoads = RaftChildPageLoadListener(::onCmpChildPageLoadComplete),
            )
        val stack = createNav3StackIfEnabled(spec.pageName)
        nav3Stack = stack
        val shellArgs = raftAndroidNav3ShellArgs(args, stack, nav3SavedRootTab)
        if (stack != null) {
            nav3RootTab.seedFromShellPageData(shellArgs.pageData)
        }
        nav3SavedRootTab = null
        val composeView =
            ComposeView(this).apply {
                // Propagate WindowInsets past ComposeView so embedded Chromium WebViews can handle
                // native ime()/systemBars() insets (android_webview/docs/insets.md). Each WebView
                // zeroes any host-handled inset types via OnApplyWindowInsetsListener to prevent
                // double-padding on older Chromium or non-migrated surfaces.
                consumeWindowInsets = false
                setContent {
                    // Every root wears the light/dark mode this process reports from the windows'
                    // configurations (onCreate, onConfigurationChanged), not this window's own: a
                    // background window gets a switch only when shown again (RaftCmpRoot systemDark).
                    // One toast host for the window, over the shell and every stack page (each
                    // page's RaftCmpRoot uses it instead of adding its own).
                    // This window's own focus bookkeeping: another app window's dialog or focused
                    // field never decides this window's composer focus (RaftWindowFocusScope).
                    // The keyboard's own windows (Gboard's language picker) take window focus but
                    // leave the keyboard on this window: keep the composer's input session while
                    // it shows (#proj-mobile:#734).
                    RaftWindowFocusScope(
                        coordinator = windowFocusCoordinator,
                        hostImeVisible = hostImeInsets?.let { insets -> { insets.imeBottomPx > 0 } },
                    ) {
                        val voiceDictationPorts =
                            remember(application) {
                                (application as? RaftApplication)?.voiceDictationPlatformPorts
                            }
                        CompositionLocalProvider(
                            LocalRaftHostImeInsets provides hostImeInsets,
                            LocalVoiceDictationPlatformPorts provides voiceDictationPorts,
                        ) {
                            RaftCmpToastLayer {
                                RaftToastHostImeBottomInset()
                                if (stack == null) {
                                    RaftCmpRoot(
                                        args,
                                        host,
                                        onSystemBarsResolved = ::applySystemBarAppearance,
                                        onCanvasColorResolved = { color -> applyHostCanvasColor(color.toArgb()) },
                                        systemDark = RaftThemeState.App.systemDark,
                                    )
                                } else {
                                    RaftAndroidNav3StackContent(
                                        stack = stack,
                                        onSystemBars = ::applySystemBarAppearance,
                                        onCanvas = { color -> applyHostCanvasColor(color.toArgb()) },
                                        shell = { onBars, onCanvas ->
                                            CompositionLocalProvider(LocalRaftStackRootTab provides nav3RootTab) {
                                                RaftCmpRoot(shellArgs, host, onSystemBarsResolved = onBars, onCanvasColorResolved = onCanvas, systemDark = RaftThemeState.App.systemDark)
                                            }
                                        },
                                        page = { page, onBars, onCanvas ->
                                            val pageHost = remember(page) { nav3PageHost(stack, page, transport) }
                                            RaftCmpRoot(page.args, pageHost, onSystemBarsResolved = onBars, onCanvasColorResolved = onCanvas, systemDark = RaftThemeState.App.systemDark)
                                        },
                                        transitions = nav3TransitionDiag,
                                        rootSurface = { nav3RootTab.traceSurface },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        container.addView(
            composeView,
            0,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        observeCmpFirstFrame(composeView)
        hostAttached = true
        RaftAppLog.record(TAG, "cmp_host_open page=${spec.pageName}")
        adaptivePaneHost.start()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            reportRealtimeVisibility(AndroidHostVisibility.Visible, "deferred_host_attach")
        }
        RaftAndroidLocalDiagnostics.reportAppFullLaunch()
    }

    /**
     * The shell window's Navigation 3 page stack when the switch is on for this process
     * ([raftAndroidNav3StackEnabled]), with the pages saved before a recreation put back over the
     * shell (unusable saved keys: the shell alone).
     */
    private fun createNav3StackIfEnabled(pageName: String): RaftPageStack? {
        if (!raftAndroidNav3StackEnabled(pageName, ::raftSharedPreferenceStore)) return null
        val stack =
            RaftPageStack(
                hostPageData = { name, data -> nav3StackPageData(name, data) },
                log = { line -> RaftAppLog.record(TAG, "nav3_stack $line") },
            )
        val savedText = nav3SavedKeysText
        nav3SavedKeysText = null
        if (savedText != null) {
            val keys = raftAndroidNav3RestoredKeys(savedText)
            val restored = keys != null && stack.restore(keys)
            RaftAppLog.record(TAG, "nav3_stack_restore restored=$restored pages=${keys?.size ?: 0} chars=${savedText.length} rootTab=${nav3SavedRootTab.orEmpty()}")
        }
        stack.onChangeRequested = { nav3TransitionProbe.onNavigate() }
        RaftAppLog.record(TAG, "nav3_stack_on pages=${stack.pages.size}")
        return stack
    }

    /** A stack page's args: its key pageData plus what [start] adds to an Activity's (host facts, insets). */
    private fun nav3StackPageData(pageName: String, pageData: JsonObject): JsonObject {
        val hostData = JSONObject(pageData.toRaftJsonString()).withAndroidHostPageData(pageName)
        val withInsets = RaftPageData.fromJson(hostData).withAndroidRuntimeWindowInsets()
        return parseRaftJsonObjectOrNull(withInsets.text) ?: pageData
    }

    /** The host of one stack page: the Activity's bridge, its own navigator and events. */
    private fun nav3PageHost(stack: RaftPageStack, page: RaftStackPage, activityTransport: HostBridgeTransport): RaftCmpHost {
        val transport =
            RaftStackPageBridgeTransport(
                activityTransport,
                onClosePage = { stack.close(page) },
                pageKey = page.contentKey,
                results = nav3Results,
            )
        return RaftCmpHost(
            capabilities = BridgeWireHostCapabilities(transport),
            navigator =
                object : RaftCmpNavigator {
                    override fun openPage(pageName: String, pageData: JsonObject) = openPageFrom(page, pageName, pageData)

                    override fun openTransition(pageName: String, pageData: JsonObject) = openTransitionFrom(page, pageName, pageData)

                    override fun closePage() = stack.close(page)

                    override fun topPage(): RaftCmpPageArgs? = topStackPage()
                },
            bridgeTransport = transport,
            events = page.events,
            childPageLoads = RaftChildPageLoadListener(::onCmpChildPageLoadComplete),
        )
    }

    /** Child page load: render readiness for the embedded page (see [renderReadinessSnapshot]). */
    private fun onCmpChildPageLoadComplete(pageName: String, pageDataText: String, succeeded: Boolean) {
        renderReadinessChildLoads[pageName] =
            RaftLoadReadiness(succeeded = succeeded, completedAtMillis = SystemClock.elapsedRealtime())
    }

    private fun observeCmpFirstFrame(view: View) {
        var drawObserved = false
        val listener =
            ViewTreeObserver.OnDrawListener {
                if (drawObserved) return@OnDrawListener
                drawObserved = true
                view.post {
                    removeCmpFirstFrameListener(view)
                    onCmpFirstFrame()
                }
            }
        cmpFirstFrameListener = listener
        view.viewTreeObserver.addOnDrawListener(listener)
    }

    private fun removeCmpFirstFrameListener(view: View? = findViewById(R.id.raft_container)) {
        val listener = cmpFirstFrameListener ?: return
        cmpFirstFrameListener = null
        val observer = view?.viewTreeObserver ?: return
        if (observer.isAlive) observer.removeOnDrawListener(listener)
    }

    /**
     * First frame of the page composition: the CMP counterpart of Kuikly's page-load-complete
     * (render readiness, the task #482 insets replay) and of the app-shell child page load that
     * released the home cold-start splash.
     *
     * TODO(cmp-switch): the splash is now released on the shell's first frame, not when the home
     * child page finished loading its content (no child page load signal on CMP yet).
     */
    private fun onCmpFirstFrame() {
        if (isFinishing || isDestroyed) return
        recordWindowFirstFrame()
        recordServerSwitchWindowFirstFrame()
        val now = SystemClock.elapsedRealtime()
        renderReadinessTopPageLoad = RaftLoadReadiness(succeeded = true, completedAtMillis = now)
        window?.decorView?.rootWindowInsets?.let { insets ->
            lastPublishedInsetsKey = null
            publishWindowInsets(insets)
        }
        releaseHomeColdStartSplashAfterDatabaseLaunch()
        // task #6: warm the WebView provider once the first page has drawn, at the next main
        // idle slot (single shot per process, failure-silent; nothing waits for it).
        // Not on visual pages: the warm WebView binds Play services' FontsProvider, and a capture
        // process dies with it when Play services restarts (VT run 44924992344).
        if (!isVisualTestingPage()) RaftAndroidWebViewWarmup.schedule(applicationContext)
    }

    /**
     * #113: the shell's database launch gate builds the shared store off the main thread and shows
     * the launch surface meanwhile, so the first frame may be that surface. Keep the home splash
     * over it until the gate has the app (or the database recovery page) to show and that frame has
     * drawn: the launch goes from the splash straight to the app. The splash timeouts still bound it.
     */
    private fun releaseHomeColdStartSplashAfterDatabaseLaunch() {
        if (homeColdStartSplashGate == null) return
        if (RaftDatabaseLaunchReadiness.settled.value) {
            releaseHomeColdStartSplash(source = "cmp_first_frame")
            return
        }
        RaftAppLog.d("SlockBoot", "home_content_splash_waiting reason=database_launch page=$pageName")
        lifecycleScope.launch {
            RaftDatabaseLaunchReadiness.settled.first { it }
            val container = findViewById<View>(R.id.raft_container) ?: return@launch
            var drawObserved = false
            val listener =
                ViewTreeObserver.OnDrawListener {
                    if (drawObserved) return@OnDrawListener
                    drawObserved = true
                    container.post {
                        removeDatabaseLaunchDrawListener(container)
                        releaseHomeColdStartSplash(source = "database_launch")
                    }
                }
            databaseLaunchDrawListener = listener
            container.viewTreeObserver.addOnDrawListener(listener)
            // The gate's result composes in the next frame; make sure that frame draws.
            container.invalidate()
        }
    }

    private fun removeDatabaseLaunchDrawListener(view: View? = findViewById(R.id.raft_container)) {
        val listener = databaseLaunchDrawListener ?: return
        databaseLaunchDrawListener = null
        val observer = view?.viewTreeObserver ?: return
        if (observer.isAlive) observer.removeOnDrawListener(listener)
    }

    private fun releaseHomeColdStartSplash(source: String) {
        if (isFinishing || isDestroyed) return
        if (homeColdStartSplashGate?.release() == true) {
            removeHomeColdStartNativeHold(reason = source)
            RaftAppLog.d("SlockBoot", "home_content_splash_released source=$source page=$pageName")
        }
    }

    private fun androidSystemDark(): Boolean = isAndroidSystemDark(resources.configuration.uiMode)

    /**
     * Before the first frame: the window colour of the resolved app theme, whatever the OS mode the
     * resources were resolved in. Light keeps the cream splash colour behind the Home cold-start
     * splash; every other window (a server switch's window on its tab, pushed pages) takes the
     * canvas the page will paint, so it does not go cream, then the canvas.
     */
    private fun hostWindowBackgroundColor(): Int =
        raftHostWindowBackgroundArgb(
            dark = RaftAppAppearanceRuntime.isDark,
            homeSplash = homeColdStartSplashGate != null,
            canvasArgb = RaftAppAppearanceRuntime.canvasArgb,
            splashArgb = getColor(R.color.raft_surface_cream),
        )

    /** The window and root view behind the Compose page take the app canvas, so nothing flashes. */
    private fun applyHostCanvasColor(argb: Int) {
        window?.setBackgroundDrawable(ColorDrawable(argb))
        findViewById<View?>(R.id.raft_root)?.setBackgroundColor(argb)
        hostCanvasArgb = argb
        // The recents card when the system has no snapshot: the canvas, not the theme's white.
        // Deferred via decorView.post so Activity.setTaskDescription Binder IPC never stalls
        // onCreate, config changes, or page-transition Frame 1.
        recentsTaskColor.schedule(this, argb)
    }

    /**
     * The bars are transparent and the page draws edge to edge, so the icons follow what the page
     * paints under each bar (RaftCmpRoot's onSystemBarsResolved, by luminance): under the status
     * bar the frame of the head that pads for it (app shell top bar / phone head, section heads),
     * else the canvas; under the navigation bar the canvas or the tab bar's card, which are light
     * or dark together in every theme. RaftWindowDialog windows still apply their own
     * RaftTheme.isDark, so dialogs never copy this window's flags.
     */
    private fun applySystemBarAppearance(appearance: RaftSystemBarsAppearance) {
        window.applyRaftSystemBarsAppearance(appearance)
    }

    /** Kuikly `sendEvent`: delivered to the hosted page(s) as a pager event, on the main thread. */
    private fun sendHostEvent(event: String, data: Map<String, Any?>) {
        val payload = parseRaftJsonObjectOrNull(JSONObject(data).toString()) ?: JsonObject(emptyMap())
        val send = {
            hostEvents.send(event, payload)
            // Stack pages get the window's events too (each Activity had its own).
            nav3Stack?.pages?.drop(1)?.forEach { page -> page.events.send(event, payload) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            send()
        } else {
            runOnUiThread { send() }
        }
    }

    private fun removeHomeColdStartFirstDrawListener(
        content: View = findViewById(android.R.id.content)
    ) {
        val listener = homeColdStartFirstDrawListener ?: return
        if (content.viewTreeObserver.isAlive) {
            content.viewTreeObserver.removeOnDrawListener(listener)
        }
        homeColdStartFirstDrawListener = null
    }

    private fun prepareHomeColdStartSplashIfNeeded() {
        val resolvedPageName = resolvedPageName(intent)
        val pageDataText = resolvedPageData(intent).text
        val rebuiltOnNewIntent = intent?.getBooleanExtra(KEY_REBUILT_ON_NEW_INTENT, false) == true
        if (!shouldInstallHomeColdStartSplash(resolvedPageName, pageDataText, rebuiltOnNewIntent)) {
            appShellThemeWithoutHomeSplash(resolvedPageName)?.let(::setTheme)
            return
        }

        setTheme(R.style.Theme_Raft_AppShellStarting)
        val gate =
            HomeColdStartSplashGate(
                enabled = true,
                startedAtMillis = SystemClock.elapsedRealtime()
            )
        homeColdStartSplashGate = gate
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            homeColdStartUsesNativeHold = true
            RaftAppLog.d(
                "SlockBoot",
                "home_content_splash_installed page=$resolvedPageName mode=native_hold"
            )
            return
        }
        installSplashScreen().setKeepOnScreenCondition {
            shouldKeepHomeColdStartOnScreen(gate)
        }
        RaftAppLog.d(
            "SlockBoot",
            "home_content_splash_installed page=$resolvedPageName mode=compat_splash"
        )
    }

    private fun installHomeColdStartNativeHoldIfNeeded() {
        if (!homeColdStartUsesNativeHold) return
        val gate = homeColdStartSplashGate ?: return
        val content = findViewById<ViewGroup>(android.R.id.content)
        val holdView = layoutInflater.inflate(R.layout.raft_app_shell_splash_hold, content, false)
        content.addView(holdView)
        homeColdStartHoldView = holdView
        RaftAppLog.d("SlockBoot", "home_content_splash_hold_view_installed")
        scheduleHomeColdStartTimeout(gate)
    }

    private fun shouldKeepHomeColdStartOnScreen(gate: HomeColdStartSplashGate): Boolean {
        val keepOnScreen = gate.shouldKeepOnScreen(SystemClock.elapsedRealtime())
        if (!keepOnScreen && gate.timedOut() && !homeColdStartSplashTimeoutLogged) {
            homeColdStartSplashTimeoutLogged = true
            RaftAppLog.w(
                "SlockBoot",
                "home_content_splash_timeout timeoutMs=$HOME_COLD_START_SPLASH_TIMEOUT_MILLIS " +
                    "action=brand_fallback"
            )
        }
        return keepOnScreen
    }

    private fun scheduleHomeColdStartTimeout(gate: HomeColdStartSplashGate) {
        val delayMillis = gate.millisUntilTimeout(SystemClock.elapsedRealtime())
        if (delayMillis <= 0L) {
            handleHomeColdStartTimeout()
        } else {
            window.decorView.postDelayed(homeColdStartTimeoutRunnable, delayMillis)
        }
    }

    private fun handleHomeColdStartTimeout() {
        val gate = homeColdStartSplashGate ?: return
        if (shouldKeepHomeColdStartOnScreen(gate)) {
            scheduleHomeColdStartTimeout(gate)
            return
        }
        val fallbackDelayMillis = gate.millisUntilFallbackTimeout(SystemClock.elapsedRealtime())
        if (fallbackDelayMillis <= 0L) {
            handleHomeColdStartFallbackTimeout()
        } else {
            window.decorView.postDelayed(homeColdStartFallbackTimeoutRunnable, fallbackDelayMillis)
            RaftAppLog.d(
                "SlockBoot",
                "home_content_splash_fallback timeoutMs=$HOME_COLD_START_SPLASH_FALLBACK_TIMEOUT_MILLIS"
            )
        }
    }

    private fun handleHomeColdStartFallbackTimeout() {
        removeHomeColdStartNativeHold(reason = "fallback_timeout")
    }

    private fun removeHomeColdStartNativeHold(reason: String) {
        window.decorView.removeCallbacks(homeColdStartTimeoutRunnable)
        window.decorView.removeCallbacks(homeColdStartFallbackTimeoutRunnable)
        val holdView = homeColdStartHoldView ?: return
        (holdView.parent as? ViewGroup)?.removeView(holdView)
        homeColdStartHoldView = null
        RaftAppLog.d("SlockBoot", "home_content_splash_hold_view_removed reason=$reason")
    }

    @OptIn(build.raft.app.RaftCoreInternalApi::class)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTask + FLAG_ACTIVITY_CLEAR_TOP brings this Activity to front before cleared
        // Activities above it finish onDestroy(): trim stale entries synchronously.
        RaftActivityPageOpens.Process.broughtToFront(this, taskId)
        AndroidAppScopeRealtimeOwner.onActivityNewIntent(intent)
        val incomingPageName = resolvedPageName(intent)
        val incomingPageDataText = resolvedPageData(intent).text
        val notificationEvent = systemNotificationOpenEventFromPageDataOrNull(incomingPageDataText)
        val currentShellId = androidShellLaunchTarget?.shellInstanceId ?: DEFAULT_ANDROID_SHELL_INSTANCE_ID
        val incomingShellId = shellInstanceIdFromPageDataOrNull(incomingPageDataText)
        if (
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = pageName,
                incomingPageName = incomingPageName,
                preserveRequested = intent.getBooleanExtra(KEY_PRESERVE_LIVE_SHELL_ON_NEW_INTENT, false),
                recreatePending = recreateOnResume,
                hostAttached = hostAttached,
                notificationOpenEventPresent = notificationEvent != null,
                notificationOpenReady = AndroidSystemNotificationOpenReadiness.isReady(currentShellId),
                currentShellInstanceId = currentShellId,
                incomingShellInstanceId = incomingShellId,
            )
        ) {
            val externalShareToken =
                externalShareTokenFromPageDataOrNull(incomingPageDataText)
            if (externalShareToken != null) {
                nav3Stack?.let { stack ->
                    if (stack.pages.size > 1) {
                        raftAndroidNav3ClearForWindowReplace(stack, nav3Results)
                    }
                }
                build.raft.app.RaftExternalShareLaunchIngress.submit(
                    token = externalShareToken,
                    targetShellInstanceId = androidShellLaunchTarget?.shellInstanceId,
                )
            }
            val openDownloadCenter =
                shouldOpenDownloadCenterFromPageData(incomingPageDataText)
            if (openDownloadCenter) {
                build.raft.app.RaftDownloadCenterLaunchIngress.submit(
                    source = "android_download_notification",
                    targetShellInstanceId = androidShellLaunchTarget?.shellInstanceId,
                )
            }
            if (notificationEvent != null) {
                nav3Stack?.let { stack ->
                    if (
                        shouldClearNav3StackForNotificationTap(
                            stackPageCount = stack.pages.size,
                            topPage = stack.pages.lastOrNull()?.args,
                            notificationEvent = notificationEvent,
                        )
                    ) {
                        raftAndroidNav3ClearForWindowReplace(stack, nav3Results)
                    }
                }
                notificationEvent.put(ANDROID_SHELL_INSTANCE_ID_KEY, currentShellId)
                postAndroidAppScopeEvent(
                    eventName = build.raft.app.data.RaftSystemNotificationContract.OpenEventName,
                    eventData = notificationEvent,
                    source = "android_notification_new_intent",
                )
            }
            val line =
                "host_new_intent page=$incomingPageName currentPage=${pageSpec?.pageName.orEmpty()} " +
                    "state=${lifecycle.currentState} recreate=preserved" +
                    (if (externalShareToken != null) " externalShare=delivered" else "") +
                    (if (openDownloadCenter) " downloadCenter=delivered" else "") +
                    (if (notificationEvent != null) " notification=delivered" else "")
            RaftAppLog.record("SlockKuiklyActivity", line)
            RaftAndroidLocalDiagnostics.recordLog("info", "SlockKuiklyActivity", line)
            return
        }
        AndroidLoginTransitionRouting.retireHost(this)
        if (pageName == PAGE_LOGIN && resolvedPageName(intent) != PAGE_LOGIN) {
            AndroidLoginTransitionRouting.onDestroyed(this, loginTransitionToken, changingConfigurations = false)
            loginTransitionToken = null
        }
        androidShellLaunchTarget?.let { target ->
            AndroidShellWindowRegistry.unregister(target.shellInstanceId, ownerToken = shellWindowOwnerToken)
        }
        androidShellLaunchTarget = null
        val openDownloadCenterOnRecreate =
            shouldOpenDownloadCenterFromPageData(resolvedPageData(intent).text)
        setIntent(intent)
        intent.putExtra(KEY_REBUILT_ON_NEW_INTENT, true)
        registerAndroidShellWindow(intent)
        if (openDownloadCenterOnRecreate) {
            build.raft.app.RaftDownloadCenterLaunchIngress.submit(
                source = "android_download_notification",
                targetShellInstanceId = androidShellLaunchTarget?.shellInstanceId,
            )
        }
        // As today: a new intent resets the window to the shell (singleTask cleared the Activities
        // above it); pages on the stack are not brought back by the recreation.
        nav3DropStackOnSave = true
        val recreateNow = raftHostRecreatesOnNewIntentNow(lifecycle.currentState)
        val line =
            "host_new_intent page=${resolvedPageName(intent)} currentPage=${pageSpec?.pageName.orEmpty()} " +
                "state=${lifecycle.currentState} recreate=${if (recreateNow) "now" else "on_resume"}"
        RaftAppLog.record("SlockKuiklyActivity", line)
        RaftAndroidLocalDiagnostics.recordLog("info", "SlockKuiklyActivity", line)
        if (recreateNow) {
            recreate()
        } else {
            recreateOnResume = true
        }
    }

    /**
     * The tap time of the server switch that opened this window, once: a later rebuild of the same
     * window (rotation, a new Intent without a tap) does not log a first frame against it again.
     */
    private fun pendingServerSwitchTapEpochMillis(intent: Intent?): Long {
        val tap =
            runCatching {
                JSONObject(resolvedPageData(intent).text).optLong(RAFT_SERVER_SWITCH_TAP_EPOCH_MILLIS, 0L)
            }.getOrDefault(0L)
        if (tap <= 0L || intent?.getLongExtra(KEY_SERVER_SWITCH_FIRST_FRAME_LOGGED_TAP, 0L) == tap) return 0L
        return tap
    }

    /** `first_frame page=.. ms=.. scope=window`: this window's page drew, ms after the window was created. */
    private fun recordWindowFirstFrame() {
        if (hostFirstFrameDrawn) return
        hostFirstFrameDrawn = true
        build.raft.app.core.data.diagnostics.RaftStartupPhaseMarker.reached(
            build.raft.app.core.data.diagnostics.RaftStartupPhaseMarker.Phase.FirstFrame,
        )
        whiteScreenHandler.removeCallbacks(whiteScreenWatch)
        RaftAndroidLocalDiagnostics.recordLog(
            "info",
            RAFT_WHITE_SCREEN_TAG,
            raftFirstFrameLine("first_frame", pageName, SystemClock.elapsedRealtime() - hostCreatedAtMillis, scope = "window"),
        )
    }

    /**
     * A window whose page has not drawn [RAFT_WHITE_SCREEN_SUSPECT_MS] after it was created: a warn
     * line with why (not shown, or shown but not drawing). Page routes and web pages have their own
     * shared watches (RaftFirstContentWatch).
     */
    private fun checkWindowWhiteScreen() {
        if (hostFirstFrameDrawn || isFinishing || isDestroyed) return
        val stage =
            raftWhiteScreenStage(
                windowVisible = raftHostWindowVisible(lifecycle.currentState, window?.decorView?.isShown == true),
                drawn = false,
            ) ?: return
        RaftAndroidLocalDiagnostics.recordLog(
            "warn",
            RAFT_WHITE_SCREEN_TAG,
            raftWhiteScreenSuspectLine(pageName, SystemClock.elapsedRealtime() - hostCreatedAtMillis, stage, scope = "window") +
                " lifecycle=${lifecycle.currentState} focus=${hasWindowFocus()} attached=$hostAttached",
        )
    }

    private fun recordServerSwitchWindowFirstFrame() {
        val tap = serverSwitchTapEpochMillis
        if (tap <= 0L) return
        serverSwitchTapEpochMillis = 0L
        intent?.putExtra(KEY_SERVER_SWITCH_FIRST_FRAME_LOGGED_TAP, tap)
        val path =
            if (intent?.getBooleanExtra(KEY_REBUILT_ON_NEW_INTENT, false) == true) {
                RaftNewWindowPath.Reused
            } else {
                RaftNewWindowPath.Created
            }
        raftNewWindowFirstFrameLine(
            tapEpochMillis = tap,
            nowEpochMillis = System.currentTimeMillis(),
            path = path,
            page = pageName,
        )?.let { line -> RaftAndroidLocalDiagnostics.recordLog("info", "SlockHomeShell", line) }
    }

    /**
     * uiMode is a handled config change (manifest), so a light/dark switch (the OS's, or the
     * app's own choice, which RaftAndroidNightMode puts into the configuration) does not recreate
     * the host: the page keeps its tab, pushed pages and scroll positions. Compose follows the new
     * [Configuration] by itself; report the mode to the process-wide theme too, so native host
     * surfaces (window canvas, bar icons) switch on the same frame under System appearance.
     * Read from the resources after super: on API 29-30 RaftAndroidNightMode puts the app
     * choice's night bits back there (a listener of super) when the system rebuilt them from the
     * OS setting.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (RaftAppAppearanceRuntime.onSystemDarkChanged(androidSystemDark())) {
            applyHostCanvasColor(RaftAppAppearanceRuntime.canvasArgb)
            // Bar icons: the page reports them on its next frame (onSystemBarsResolved), from
            // what it paints under the bars; the mode alone would be wrong on a dark light-mode
            // frame (Space, Quest).
        }
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        val decorView = window?.decorView ?: return
        decorView.rootWindowInsets?.let(::publishWindowInsets) ?: decorView.requestApplyInsets()
    }

    override fun onDestroy() {
        val pendingChooserCallback = pendingWebViewFileChooserCallback
        pendingWebViewFileChooserCallback = null
        pendingWebViewFileChooserAllowMultiple = false
        pendingWebViewFileChooserStackRequest = null
        runCatching { pendingChooserCallback?.onReceiveValue(null) }
        RaftActivityPageOpens.Process.destroyed(this)
        AndroidLoginTransitionRouting.onDestroyed(
            this, loginTransitionToken, isChangingConfigurations,
        )
        removeHomeColdStartFirstDrawListener()
        removeHomeColdStartNativeHold(reason = "destroy")
        removeCmpFirstFrameListener()
        whiteScreenHandler.removeCallbacks(whiteScreenWatch)
        imeAnimationTracker?.dispose()
        imeAnimationTracker = null
        if (Build.VERSION.SDK_INT >= 30) {
            findViewById<View>(android.R.id.content)?.setWindowInsetsAnimationCallback(null)
        }
        cancelPendingAttachmentPickerRecovery()
        if (isFinishing) {
            pendingThreadCameraCapture?.file?.let { runCatching { it.delete() } }
            pendingThreadCameraCapture = null
            threadAttachmentPickerLatch.consume()?.callback?.invoke(mapOf("code" to 204, "bodyText" to ""))
        }
        removeDatabaseLaunchDrawListener()
        postFirstFrameResumeCoordinator.cancel()
        postFirstFrameResumeJob?.cancel()
        postFirstFrameResumeJob = null
        recentsTaskColor.cancel()
        if (adaptivePaneHostDelegate.isInitialized()) {
            adaptivePaneHost.stop()
        }
        RaftPerformanceDiagnostics.uninstall(window)
        if (shouldReleaseAndroidShellWindow(isFinishing, isChangingConfigurations)) {
            androidShellLaunchTarget?.let { target ->
                val released =
                    releaseAndroidShellWindowIfOwned(
                        target = target,
                        ownerToken = shellWindowOwnerToken,
                    ) { ownedTarget ->
                        AndroidShellWindowStore.remove(ownedTarget.shellInstanceId)
                        ownedTarget.serverId?.takeIf(String::isNotBlank)?.let { serverId ->
                            AndroidAppScopeRealtimeOwner.releaseRealtimeOwner(
                                serverId = ServerId(serverId),
                                shellInstanceId = ownedTarget.shellInstanceId,
                                explicitClose = true
                            )
                        }
                        ProcessAndroidAttachmentOwners.retireShell(ownedTarget.shellInstanceId)
                        releaseRaftShellStoreScope(ownedTarget.shellInstanceId, ownedTarget.serverId)
                    }
                val line =
                    if (released) {
                        "shell_window_released shellInstanceId=${target.shellInstanceId} ownerToken=$shellWindowOwnerToken"
                    } else {
                        val currentOwner = AndroidShellWindowRegistry.ownerTokenOrNull(target.shellInstanceId)
                        val reason = if (currentOwner == null) "already_released" else "superseded"
                        "shell_window_release_skipped shellInstanceId=${target.shellInstanceId} " +
                            "ownerToken=$shellWindowOwnerToken currentOwner=${currentOwner ?: "none"} reason=$reason"
                    }
                RaftAppLog.record("SlockKuiklyActivity", line)
                RaftAndroidLocalDiagnostics.recordLog(if (released) "info" else "warn", "SlockKuiklyActivity", line)
            }
        }
        super.onDestroy()
        if (playUpdateControllerDelegate.isInitialized()) playUpdateController?.release()
        if (bridgeDelegate.isInitialized()) bridge.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingAttachmentSaveAs?.let { pending ->
            outState.putBundle(ATTACHMENT_SAVE_AS_STATE_KEY, pending.toSavedState())
        }
        pendingThreadCameraCapture?.let { pending ->
            outState.putString(THREAD_CAMERA_CAPTURE_STATE_KEY, pending.file.canonicalPath)
        }
        if (!nav3DropStackOnSave) nav3Results?.encode()?.let { outState.putString(RAFT_NAV3_STACK_RESULTS_KEY, it) }
        nav3Stack?.takeUnless { nav3DropStackOnSave }?.savedKeys()?.takeIf { it.isNotEmpty() }?.let { keys ->
            val text = RaftPageStackSavedState.encode(keys)
            if (text != null) {
                outState.putString(RAFT_NAV3_STACK_STATE_KEY, text)
                nav3RootTab.tab?.let { outState.putString(RAFT_NAV3_STACK_ROOT_TAB_KEY, it) }
            } else {
                RaftAppLog.record(TAG, "nav3_stack_save_skipped pages=${keys.size} reason=size_guard")
            }
        }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        AndroidGameControllerPushToTalkHost.onHostStarted(applicationContext)
    }

    override fun onStop() {
        AndroidGameControllerPushToTalkHost.onHostStopped(applicationContext)
        threadAttachmentPickerLatch.onHostPausedOrStopped()
        RaftRecentsTaskColor.recordStop(this, pageName, hostCanvasArgb, recentsTaskColor.appliedArgb)
        super.onStop()
    }

    private fun registerAndroidShellWindow(intent: Intent?) {
        if (resolvedPageName(intent) != PAGE_APP_SHELL) return
        val target = androidShellLaunchTargetFromPageData(appShellPageDataFromIntent(intent)) ?: return
        androidShellLaunchTarget = target
        AndroidShellWindowRegistry.register(target, taskId = taskId, ownerToken = shellWindowOwnerToken)
        AndroidShellWindowStore.recordRegistered(
            target = target,
            taskId = taskId,
            fallbackOwner = currentAndroidShellRouteOwner(applicationContext),
        )
        RaftAppLog.record(
            "SlockKuiklyActivity",
            "shell_window_registered shellInstanceId=${target.shellInstanceId} " +
                "serverId=${target.serverId.orEmpty()} document=${target.documentShell} " +
                "ownerToken=$shellWindowOwnerToken",
        )
    }

    override fun onPause() {
        threadAttachmentPickerLatch.onHostPausedOrStopped()
        cancelPendingAttachmentPickerRecovery()
        pendingPostFirstFrameVisibilityReport = false
        postFirstFrameResumeCoordinator.cancel()
        postFirstFrameResumeJob?.cancel()
        postFirstFrameResumeJob = null
        RaftResumeFrameProbe.onActivityPaused(this)
        RaftScrollFrameProbe.onActivityPaused(this)
        RaftMainThreadStallWatchdog.onActivityPaused(this)
        if (nav3Stack != null) nav3TransitionProbe.onPaused()
        if (hostAttached) {
            reportRealtimeVisibility(AndroidHostVisibility.Hidden, "activity_on_pause")
        }
        super.onPause()
    }

    @Deprecated("Play In-App Updates Activity flow delivers result via onActivityResult")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (playUpdateControllerDelegate.isInitialized()) {
            playUpdateController?.onActivityResult(requestCode, resultCode)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (build.raft.app.AndroidRecordAudioPermissionBridge.onRequestPermissionsResult(requestCode, permissions, grantResults)) {
            return
        }
        // The notification permission rides the push registration (osPermission): report the
        // answer now, not at the next app start, without running NotificationManager/SharedPrefs
        // IPC on the main thread.
        val appContext = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            RaftNotificationPermissionReporter.report(appContext)
        }
    }

    override fun onResume() {
        super.onResume()
        RaftActivityPageOpens.Process.broughtToFront(this, taskId)
        if (recreateOnResume) {
            recreateOnResume = false
            RaftAndroidLocalDiagnostics.recordLog(
                "info",
                "SlockKuiklyActivity",
                "host_new_intent_recreate page=${resolvedPageName(intent)} source=on_resume",
            )
            recreate()
            return
        }
        renderReadinessResumedAtMillis = SystemClock.elapsedRealtime()
        RaftResumeFrameProbe.onActivityResumed(this, pageName)
        RaftScrollFrameProbe.onActivityResumed(this, pageName)
        RaftMainThreadStallWatchdog.onActivityResumed(this, pageName)
        suppressVisualKeyboard()
        if (hostAttached) {
            // Update the in-memory host-visibility bit immediately for Frame 1 readers, and defer
            // the ActionAppLifecycle broadcast until right after Frame 1 draws so the shell's
            // foreground refresh fan-out does not compete with Frame 1 (#proj-mobile:#269).
            AndroidAppScopeRealtimeOwner.markHostVisibilityState(
                visibility = AndroidHostVisibility.Visible,
                shellInstanceId = realtimeVisibilityOwnerId,
            )
            pendingPostFirstFrameVisibilityReport = true
        } else {
            pendingPostFirstFrameVisibilityReport = false
        }
        schedulePendingAttachmentPickerRecoveryIfNeeded()
        // Defer non-first-frame Binder IPCs (Play services/battery probes, widget queries,
        // notification permission/summary refreshes, keep-alive start) until after Frame 1 draws
        // so returning from background paints cleanly without stalling the opening scroll.
        postFirstFrameResumeCoordinator.scheduleAfterFirstFrame(window?.decorView) {
            dispatchPostFirstFrameResume()
        }
    }

    private fun dispatchPostFirstFrameResume() {
        if (pendingPostFirstFrameVisibilityReport && hostAttached) {
            pendingPostFirstFrameVisibilityReport = false
            reportRealtimeVisibility(AndroidHostVisibility.Visible, "activity_on_resume")
        }
        val appContext = applicationContext
        RaftBridgeModule.resumePendingHandsAutoInstall(appContext)
        RaftBridgeModule.resumeHandsDeltaInstallAfterPermission(appContext, lifecycleScope)
        postFirstFrameResumeJob?.cancel()
        postFirstFrameResumeJob =
            lifecycleScope.launch(Dispatchers.IO) {
                if (!BuildConfig.HANDS_APK_UPDATE_ENABLED) {
                    playUpdateController?.onActivityResume(this@RaftCmpActivity)
                }
                coroutineContext.ensureActive()
                RaftNotificationPermissionReporter.report(appContext)
                AndroidRealtimeKeepAliveController.onHostResumed(appContext)
                // A tapped conversation notification auto-cancels and lands here; drop its server's
                // summary if it was the last one.
                AndroidUnreadNotificationPoster.refreshUnreadGroupSummaries(appContext)
                coroutineContext.ensureActive()
                SlockActivityWidgetProvider.refreshAllWidgets(appContext)
                coroutineContext.ensureActive()
                SlockAgentStatusWidgetProvider.refreshAllWidgets(appContext)
                coroutineContext.ensureActive()
                AndroidRealtimeKeepAliveController.start(
                    context = appContext,
                    source = "activity_on_resume"
                )
            }
    }

    private fun reportRealtimeVisibility(
        visibility: AndroidHostVisibility,
        source: String,
    ) {
        AndroidAppScopeRealtimeOwner.onHostVisibilityChanged(
            visibility = visibility,
            shellInstanceId = realtimeVisibilityOwnerId,
            pageName = pageName,
            source = source
        )
    }

    /** Every touch down and key event: the "user was here" time a later kill report reads (throttled). */
    override fun onUserInteraction() {
        super.onUserInteraction()
        RaftMemoryTelemetry.onUserInteraction()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            suppressVisualKeyboard()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            windowFocusCoordinator.recordUserInteraction()
        }
        if (AndroidGameControllerPushToTalkHost.dispatchKeyEvent(event)) {
            return true
        }
        return try {
            super.dispatchKeyEvent(event)
        } catch (throwable: IllegalStateException) {
            if (!throwable.isAndroidTextFocusSearchCrash()) {
                throw throwable
            }
            Log.w(
                    "SlockKuiklyActivity",
                    "suppressed_text_focus_search_crash keyCode=${event.keyCode} action=${event.action}",
                    throwable
            )
            true
        }
    }

    private fun IllegalStateException.isAndroidTextFocusSearchCrash(): Boolean =
            message == "focus search returned a view that wasn't able to take focus!"

    private fun handleHostSystemBack() {
        if (moveAppShellTaskToBackIfNeeded()) return
        hostSystemBackCallback.isEnabled = false
        try {
            onBackPressedDispatcher.onBackPressed()
        } finally {
            hostSystemBackCallback.isEnabled = true
        }
    }

    override fun closeHostPage() {
        if (moveAppShellTaskToBackIfNeeded()) return
        finish()
    }

    override fun hostContentContainer(): ViewGroup? =
        if (isDestroyed) null else findViewById(R.id.raft_container)

    /**
     * Kuikly `RouterModule.openPage` (formerly the Kuikly router adapter): login replacement,
     * post-authentication hand-off, the app shell launch path and `slockReplaceCurrentPage`.
     */
    override fun openPage(pageName: String, pageData: JsonObject) = openPageFrom(null, pageName, pageData)

    override fun openTransition(pageName: String, pageData: JsonObject) = openTransitionFrom(null, pageName, pageData)

    override fun topPage(): RaftCmpPageArgs? = topStackPage()

    private fun topStackPage(): RaftCmpPageArgs? {
        val topHost = RaftActivityPageOpens.Process.topHost(taskId)
        if (topHost != null && topHost !== this) {
            return RaftActivityPageOpens.Process.topPage(taskId)
        }
        val stack = nav3Stack
        if (stack != null) {
            return stack.pages.lastOrNull()?.let { RaftCmpPageArgs(it.key.pageName, it.key.pageData) }
        }
        return RaftActivityPageOpens.Process.topPage(taskId)
    }

    /**
     * The open guard's window for an open from [from] ([RaftCmpNavigator.openTransition]): the
     * stack's push slide is timed; an Activity push is held by [RaftActivityPageOpens] for as long
     * as the new Activity's enter animation really runs, so the guard adds no fixed window.
     */
    private fun openTransitionFrom(from: RaftStackPage?, pageName: String, pageData: JsonObject): RaftPageOpenTransition {
        val stack = nav3Stack
        return if (stack != null && raftAndroidNav3OpenRoute(stack, pageName, pageData, from) == RaftStackOpenRoute.Stack) {
            RaftPageOpenTransition.Timed
        } else {
            RaftPageOpenTransition.Untimed
        }
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        // A push into this task has ended: an open held meanwhile goes now (RaftActivityPageOpens).
        RaftActivityPageOpens.Process.entered(this)
    }

    /** [pageDataText] as the page's route pageData (what [RaftActivityPageOpens] compares). */
    private fun activityRoutePageData(pageDataText: String): JsonObject =
        parseRaftJsonObjectOrNull(pageDataText) ?: JsonObject(emptyMap())

    /**
     * An open from the shell (or this page, [from] null) or from a stack page ([from]): onto the
     * stack by default with the stack on ([raftAndroidNav3OpenRoute]), else the Activity path for
     * explicit host-only exclusions, where `slockReplaceCurrentPage` from a stack page closes that
     * page instead of the window.
     */
    private fun openPageFrom(from: RaftStackPage?, pageName: String, pageData: JsonObject) {
        val data = JSONObject(pageData.toRaftJsonString())
        val clearToShellRoot = shouldClearToShellRoot(data)
        val stack = nav3Stack
        if (clearToShellRoot) {
            RaftActivityPageOpens.Process.popHostsAbove(this, taskId).forEach { host ->
                if (!host.isFinishing && !host.isDestroyed) {
                    host.finish()
                }
            }
            if (pageName == RaftPages.APP_SHELL) {
                if (stack != null) {
                    stack.open(pageName, pageData, from = from ?: stack.pages.first())
                }
                return
            }
        }
        if (stack != null && raftAndroidNav3OpenRoute(stack, pageName, pageData, from) == RaftStackOpenRoute.Stack) {
            stack.open(pageName, pageData, from = from ?: stack.pages.first())
            return
        }
        if (clearToShellRoot && stack != null) {
            while (stack.pages.size > 1) {
                stack.close(stack.pages.last())
            }
        }
        val replaceCurrent = shouldReplaceCurrentPage(data)
        if (pageName == RaftPages.LOGIN && replaceCurrent) {
            AndroidShellWindowStore.clear()
            AndroidPendingLauncherTaskLaunchStore.clear()
            AndroidLoginTransitionRouting.openReplacement(this, data)
            // Sign-out from a stack page (Account): the window is replaced as today; nothing on the
            // stack survives it, nor comes back with a recreation.
            if (stack != null && isFinishing) {
                RaftAppLog.record(TAG, "nav3_stack_window_replaced pages=${stack.pages.size}")
                raftAndroidNav3ClearForWindowReplace(stack, nav3Results)
                nav3DropStackOnSave = true
            }
            return
        }
        val startDestination = {
            if (pageName == RaftPages.APP_SHELL) {
                startAppShell(this, data)
            } else {
                start(this, pageName, data, animated = !shouldOpenWithoutAnimation(data))
            }
        }
        val sourcePageData = runCatching { JSONObject(resolvedPageData(intent).text) }.getOrNull()
        if (from == null && AndroidLoginTransitionRouting.isPostAuthReplacement(
                sourcePage = intent?.getStringExtra(KEY_PAGE_NAME),
                destination = pageName,
                replaceCurrent = replaceCurrent,
                sourcePageData = sourcePageData,
                destinationPageData = data,
            )) {
            if (!AndroidLoginTransitionRouting.afterSuccessfulAuthentication(
                    this, launchDestination = startDestination,
                )) return
        } else if (!replaceCurrent && pageName != RaftPages.APP_SHELL) {
            // task #151: a push of a page: not the page already on top of this task, not twice
            // while the last push is still coming in (a different page waits for it: latest wins).
            RaftActivityPageOpens.Process.open(
                taskId,
                pageName,
                activityRoutePageData(data.withAndroidHostPageData(pageName).toString()),
            ) {
                if (isFinishing || isDestroyed) {
                    RaftAppLog.record(TAG, "activity_open_dropped page=$pageName reason=opener_gone")
                } else {
                    startDestination()
                }
            }
        } else {
            startDestination()
        }
        if (replaceCurrent) {
            if (from != null && stack != null) {
                stack.close(from)
            } else {
                finish()
                if (shouldOpenWithoutAnimation(data)) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
                    } else {
                        @Suppress("DEPRECATION")
                        overridePendingTransition(0, 0)
                    }
                }
            }
        }
    }

    /** Kuikly `RouterModule.closePage` / bridge `closePage`. */
    override fun closePage() {
        closeHostPage()
    }

    private fun moveAppShellTaskToBackIfNeeded(): Boolean {
        val action = raftHostCloseAction(pageSpec?.pageName ?: pageName)
        if (action != RaftHostCloseAction.MoveTaskToBack) return false
        Log.i("SlockKuiklyActivity", "app_shell_close_to_background")
        moveTaskToBack(true)
        return true
    }

    // Controlled host error surface (task #230, kuikly-host-alignment-audit
    // row 81): fatal render failures log diagnostics and show a recoverable
    // native fallback instead of leaving a dead view or leaking a raw stack.
    private var hostErrorSurfaceShown = false

    private fun showHostErrorSurface(reasonCode: String) {
        if (hostErrorSurfaceShown || isFinishing || isDestroyed) return
        val container = findViewById<ViewGroup?>(R.id.raft_container) ?: return
        hostErrorSurfaceShown = true
        RaftAndroidLocalDiagnostics.recordLog(
            "error",
            TAG,
            "visual_host_error_surface reason=$reasonCode page=${pageSpec?.pageName ?: pageName}"
        )
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val surface =
            android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                setBackgroundColor(RaftAppAppearanceRuntime.canvasArgb)
                setPadding(dp(32), dp(32), dp(32), dp(32))
                isClickable = true
            }
        // Android string resources (the system language), not the shared catalog: this native
        // fallback stands in for a page Compose could not draw and depends on nothing there.
        surface.addView(
            android.widget.TextView(this).apply {
                text = getString(R.string.host_error_title)
                textSize = 20f
                setTextColor(RaftAppAppearanceRuntime.foregroundArgb)
                typeface = Typeface.DEFAULT_BOLD
            }
        )
        surface.addView(
            android.widget.TextView(this).apply {
                text = getString(R.string.host_error_message, reasonCode)
                textSize = 14f
                setTextColor(RaftAppAppearanceRuntime.foregroundMutedArgb)
                setPadding(0, dp(8), 0, dp(24))
                gravity = android.view.Gravity.CENTER
            }
        )
        surface.addView(
            android.widget.Button(this).apply {
                text = getString(R.string.host_error_reload)
                setOnClickListener { recreate() }
            }
        )
        if (!isTaskRoot) {
            surface.addView(
                android.widget.Button(this).apply {
                    text = getString(R.string.host_error_close)
                    setOnClickListener { finish() }
                }
            )
        }
        container.addView(
            surface,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    internal fun renderReadinessSnapshot(childPageName: String): RaftRenderReadinessSnapshot =
        RaftRenderReadinessSnapshot(
            createdAtMillis = renderReadinessCreatedAtMillis,
            resumedAtMillis = renderReadinessResumedAtMillis,
            topPageLoad = renderReadinessTopPageLoad,
            childPageLoad = renderReadinessChildLoads[childPageName],
            hasWindowFocus = window.decorView.hasWindowFocus(),
            contentWidth = window.decorView.width,
            contentHeight = window.decorView.height
        )

    override fun requestAttachmentSaveAs(
            dispatch: AndroidAttachmentOpenDispatch.SaveAs,
            callback: RaftBridgeCallback?
    ) {
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                callback?.invoke(AndroidAttachmentOpenResult.noApp(dispatch.source.durableCache).toBridgePayload())
                return@runOnUiThread
            }
            if (!ProcessAndroidAttachmentOwners.admit(dispatch.owner)) {
                callback?.invoke(AndroidAttachmentOpenResult.cancelled().toBridgePayload())
                return@runOnUiThread
            }
            if (pendingAttachmentSaveAs != null) {
                callback?.invoke(AndroidAttachmentOpenResult.failed().toBridgePayload())
                return@runOnUiThread
            }
            val pending =
                    PendingAndroidAttachmentSaveAs(
                            operationId = UUID.randomUUID().toString(),
                            source = dispatch.source,
                            owner = dispatch.owner,
                            attachmentId = dispatch.attachmentId,
                            callback = callback
                    )
            pendingAttachmentSaveAs = pending
            launchAttachmentSaveAsPicker(pending)
        }
    }

    private fun launchAttachmentSaveAsPicker(pending: PendingAndroidAttachmentSaveAs) {
        if (pendingAttachmentSaveAs?.operationId != pending.operationId) return
        if (!pending.ownerOperationIsCurrent()) {
            completeAttachmentSaveAs(pending.operationId, AndroidAttachmentOpenResult.cancelled())
            return
        }
        runCatching {
            attachmentSaveAsLauncher.launch(androidAttachmentCreateDocumentIntent(pending.source))
        }.onFailure { throwable ->
            if (throwable is ActivityNotFoundException) {
                showAttachmentSaveAsUnavailableDialog(pending)
            } else {
                RaftAppLog.record(
                        "SlockAttachmentOpen",
                        "attachmentId=${pending.attachmentId.take(8)} phase=save_as_picker status=failed type=${throwable::class.java.simpleName}"
                )
                completeAttachmentSaveAs(pending.operationId, AndroidAttachmentOpenResult.storageFailed())
            }
        }
    }

    private fun showAttachmentSaveAsUnavailableDialog(pending: PendingAndroidAttachmentSaveAs) {
        if (pendingAttachmentSaveAs?.operationId != pending.operationId || isFinishing || isDestroyed) {
            completeAttachmentSaveAs(pending.operationId, AndroidAttachmentOpenResult.saveCancelled())
            return
        }
        AlertDialog.Builder(this)
                .setTitle(R.string.attachment_save_as_unavailable_title)
                .setMessage(R.string.attachment_save_as_unavailable_message)
                .setPositiveButton(R.string.attachment_save_as_retry) { _, _ ->
                    launchAttachmentSaveAsPicker(pending)
                }
                .setNegativeButton(R.string.attachment_save_as_cancel) { _, _ ->
                    completeAttachmentSaveAs(pending.operationId, AndroidAttachmentOpenResult.saveCancelled())
                }
                .setOnCancelListener {
                    completeAttachmentSaveAs(pending.operationId, AndroidAttachmentOpenResult.saveCancelled())
                }
                .show()
    }

    private fun handleAttachmentSaveAsResult(resultCode: Int, destination: Uri?) {
        val pending = pendingAttachmentSaveAs ?: return
        if (resultCode != Activity.RESULT_OK || destination == null) {
            completeAttachmentSaveAs(pending.operationId, AndroidAttachmentOpenResult.saveCancelled())
            return
        }
        RaftThreadAdapter.execute("attachment-save-as") {
            val result =
                    AndroidAttachmentSaveAsCoordinator(
                            ownerIsCurrent = {
                                // A restored Activity Result is itself the one-time continuation of
                                // an owner-admitted picker launch. No new attachment action is admitted.
                                pending.ownerOperationIsCurrent()
                            },
                            sourceIsReadable = {
                                runCatching {
                                    contentResolver
                                        .openInputStream(Uri.parse(pending.source.contentUri))
                                        ?.use { true }
                                        ?: false
                                }.getOrDefault(false)
                            },
                            copyToDestination = { selectedDestination: Uri ->
                                copyAndroidAttachmentToDocument(
                                        resolver = contentResolver,
                                        source = pending.source,
                                        destination = selectedDestination
                                )
                            },
                            destinationMatchesSource = { selectedDestination: Uri ->
                                androidAttachmentDocumentMatchesSource(
                                        resolver = contentResolver,
                                        source = pending.source,
                                        destination = selectedDestination
                                )
                            },
                            deleteFailedDestination = { selectedDestination: Uri ->
                                contentResolver.delete(selectedDestination, null, null) > 0
                            },
                            onFailure = { throwable ->
                                RaftAppLog.record(
                                        "SlockAttachmentOpen",
                                        "attachmentId=${pending.attachmentId.take(8)} phase=save_as_copy status=failed type=${throwable::class.java.simpleName}"
                                )
                            }
                    ).save(pending.source, destination)
            if (result.status == AndroidAttachmentOpenStatus.Opened) {
                RaftAppLog.record(
                        "SlockAttachmentOpen",
                        "attachmentId=${pending.attachmentId.take(8)} status=saved_as sizeBytes=${pending.source.sizeBytes} mimeType=${pending.source.mimeType}"
                )
            }
            completeAttachmentSaveAs(pending.operationId, result)
        }
    }

    private fun completeAttachmentSaveAs(
            operationId: String,
            result: AndroidAttachmentOpenResult
    ) {
        runOnUiThread {
            val pending = pendingAttachmentSaveAs
                    ?.takeIf { it.operationId == operationId }
                    ?: return@runOnUiThread
            pendingAttachmentSaveAs = null
            val callback = pending.callback
            if (callback != null) {
                callback.invoke(result.toBridgePayload())
            } else {
                when (result.status) {
                    AndroidAttachmentOpenStatus.Opened ->
                            showRaftHostToast(this, getString(R.string.attachment_save_as_saved_toast))
                    AndroidAttachmentOpenStatus.SaveCancelled,
                    AndroidAttachmentOpenStatus.Cancelled -> Unit
                    else ->
                            showRaftHostToast(this, getString(R.string.attachment_save_as_failed_toast))
                }
            }
        }
    }

    private fun cancelPendingAttachmentPickerRecovery() {
        pendingAttachmentPickerRecoveryRunnable?.let { whiteScreenHandler.removeCallbacks(it) }
        pendingAttachmentPickerRecoveryRunnable = null
    }

    private fun schedulePendingAttachmentPickerRecoveryIfNeeded() {
        cancelPendingAttachmentPickerRecovery()
        val expectedToken = threadAttachmentPickerLatch.resumeRecoveryTokenOrNull() ?: return
        val recovery =
                Runnable {
                    pendingAttachmentPickerRecoveryRunnable = null
                    val orphaned = threadAttachmentPickerLatch.recoverIfOrphaned(expectedToken) ?: return@Runnable
                    pendingThreadCameraCapture?.file?.let { runCatching { it.delete() } }
                    pendingThreadCameraCapture = null
                    RaftAppLog.w("SlockKuiklyAttachment", "picker_orphaned_on_resume_recovered")
                    orphaned.callback?.invoke(mapOf("code" to 204, "bodyText" to ""))
                }
        pendingAttachmentPickerRecoveryRunnable = recovery
        // AndroidX ActivityResultRegistry delivers results at ON_START (before ON_RESUME), so any
        // real result has already consumed the latch before this main-looper runnable runs.
        whiteScreenHandler.post(recovery)
    }

    override fun requestThreadAttachmentUpload(
            channelId: String,
            imageOnly: Boolean,
            capture: Boolean,
            compressImages: Boolean,
            callback: RaftBridgeCallback?
    ) {
        if (threadAttachmentPickerLatch.isBusy) {
            callback?.invoke(
                    mapOf(
                            "code" to 409,
                            "bodyText" to "",
                            "errorCode" to "attachment_picker_busy",
                            "errorBodyText" to "Attachment picker already open"
                    )
            )
            return
        }
        cancelPendingAttachmentPickerRecovery()
        val pending =
                PendingThreadAttachmentUpload(
                        channelId = channelId,
                        imageOnly = imageOnly,
                        compressImages = compressImages,
                        callback = callback
                )
        if (threadAttachmentPickerLatch.begin(pending) == null) {
            callback?.invoke(
                    mapOf(
                            "code" to 409,
                            "bodyText" to "",
                            "errorCode" to "attachment_picker_busy",
                            "errorBodyText" to "Attachment picker already open"
                    )
            )
            return
        }
        runCatching {
                    if (capture) {
                        val cameraCapture = createPendingThreadCameraCapture()
                        pendingThreadCameraCapture = cameraCapture
                        threadCameraAttachmentLauncher.launch(cameraCapture.uri)
                    } else if (imageOnly) {
                        threadImageAttachmentPickerLauncher.launch(threadMediaAttachmentPickerRequest())
                    } else {
                        threadFileAttachmentPickerLauncher.launch(arrayOf("*/*"))
                    }
                }
                .onFailure { throwable ->
                    val imageCaptureHandlers =
                            runCatching {
                                @Suppress("DEPRECATION")
                                packageManager.queryIntentActivities(Intent(MediaStore.ACTION_IMAGE_CAPTURE), 0).size
                            }.getOrDefault(-1)
                    val cameraPerm =
                            runCatching {
                                ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.CAMERA)
                            }.getOrDefault(-2)
                    val sanitizedMsg = sanitizeCameraCaptureDiagnosticMessage(throwable.message)
                    RaftAppLog.w(
                            "SlockCameraCapture",
                            "attachment_picker_launch_failed capture=$capture imageOnly=$imageOnly " +
                                    "error=${throwable::class.simpleName} " +
                                    "cause=${throwable.cause?.let { it::class.simpleName }.orEmpty()} " +
                                    "msg=$sanitizedMsg " +
                                    "imageCaptureHandlers=$imageCaptureHandlers " +
                                    "cameraPerm=$cameraPerm"
                    )
                    pendingThreadCameraCapture?.file?.let { runCatching { it.delete() } }
                    pendingThreadCameraCapture = null
                    threadAttachmentPickerLatch.consume()
                    callback?.invoke(
                            mapOf(
                                    "code" to 0,
                                    "bodyText" to "",
                                    "errorCode" to "attachment_picker_unavailable",
                                    "errorBodyText" to (throwable.message ?: "Attachment picker unavailable")
                            )
                    )
                }
    }

    private fun createPendingThreadCameraCapture(): PendingThreadCameraCapture {
        val directory = File(applicationContext.cacheDir, THREAD_CAMERA_CAPTURE_CACHE_DIR_NAME)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Camera capture cache unavailable")
        }
        directory.listFiles()
                ?.filter { it.isFile }
                ?.forEach { file -> runCatching { file.delete() } }
        val file = File(directory, "camera-${System.currentTimeMillis()}-${System.nanoTime()}.jpg")
        if (!file.createNewFile()) {
            throw IOException("Camera capture file unavailable")
        }
        val uri =
                FileProvider.getUriForFile(
                        applicationContext,
                        "${applicationContext.packageName}.fileprovider",
                        file
                )
        return PendingThreadCameraCapture(uri = uri, file = file)
    }

    private fun handleThreadCameraCaptureResult(captured: Boolean) {
        cancelPendingAttachmentPickerRecovery()
        val cameraCapture = pendingThreadCameraCapture ?: run {
            nav3Results?.dropRecreated(RAFT_STACK_RESULT_ATTACHMENT_PICKER)
            threadAttachmentPickerLatch.consume()?.callback?.invoke(mapOf("code" to 204, "bodyText" to ""))
            return
        }
        pendingThreadCameraCapture = null
        if (cameraCapture.restoredAfterActivityRecreation) {
            nav3Results?.dropRecreated(RAFT_STACK_RESULT_ATTACHMENT_PICKER)
            val cleaned = runCatching {
                discardRestoredThreadCameraCaptureResult(cameraCapture.file)
            }.getOrDefault(false)
            RaftAppLog.w(
                "SlockCameraCapture",
                "camera_result_discarded_after_activity_recreation captured=$captured cleaned=$cleaned",
            )
            threadAttachmentPickerLatch.consume()?.callback?.invoke(mapOf("code" to 204, "bodyText" to ""))
            return
        }
        if (!captured || !cameraCapture.file.isFile || cameraCapture.file.length() <= 0L) {
            runCatching { cameraCapture.file.delete() }
            val pending = threadAttachmentPickerLatch.consume() ?: return
            pending.callback?.invoke(mapOf("code" to 204, "bodyText" to ""))
            return
        }
        handleThreadAttachmentPickerResult(
                uris = listOf(cameraCapture.uri),
                source = "platform_camera",
                sourceFilesToDelete = listOf(cameraCapture.file)
        )
    }

    private fun handleThreadAttachmentPickerResult(
            uris: List<Uri>,
            persistable: Boolean = false,
            source: String = "platform_picker",
            sourceFilesToDelete: List<File> = emptyList()
    ) {
        cancelPendingAttachmentPickerRecovery()
        val pending = threadAttachmentPickerLatch.consume() ?: run {
            // A picker result for a request made before this window was recreated: dropped.
            nav3Results?.dropRecreated(RAFT_STACK_RESULT_ATTACHMENT_PICKER)
            return
        }
        RaftAppLog.record(
                "SlockKuiklyAttachment",
                "picker_result uriCount=${uris.size}"
        )
        if (uris.isEmpty()) {
            pending.callback?.invoke(mapOf("code" to 204, "bodyText" to ""))
            return
        }
        if (persistable) {
            persistThreadAttachmentUriPermissions(uris)
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val result =
                    try {
                        readThreadPlatformPickedFiles(
                                uris = uris,
                                source = source,
                                imageOnly = pending.imageOnly,
                                compressImages = pending.compressImages
                        )
                    } finally {
                        sourceFilesToDelete.forEach { file -> runCatching { file.delete() } }
                    }
            withContext(Dispatchers.Main) {
                RaftAppLog.record(
                        "SlockKuiklyAttachment",
                        "picker_callback_deliver code=${result["code"]} thread=${Thread.currentThread().name}"
                )
                pending.callback?.invoke(result)
            }
        }
    }

    override fun readDroppedThreadAttachments(uris: List<String>, callback: RaftBridgeCallback?) {
        val parsed = uris.mapNotNull { ref -> runCatching { Uri.parse(ref) }.getOrNull()?.takeIf { it.scheme == "content" } }
        RaftAppLog.record("SlockKuiklyAttachment", "drop_result uriCount=${parsed.size}")
        if (parsed.isEmpty()) {
            callback?.invoke(mapOf("code" to 204, "bodyText" to ""))
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val result = readThreadPlatformPickedFiles(uris = parsed, source = "drop")
            withContext(Dispatchers.Main) { callback?.invoke(result) }
        }
    }

    private fun persistThreadAttachmentUriPermissions(uris: List<Uri>) {
        uris.forEach { uri ->
            runCatching {
                        contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    .onFailure { throwable ->
                        RaftAppLog.record(
                                "SlockKuiklyAttachment",
                                "picker_persist_permission_failed uriScheme=${uri.scheme.orEmpty()} error=${throwable.javaClass.simpleName}"
                        )
                    }
        }
    }

    private fun readThreadPlatformPickedFiles(
            uris: List<Uri>,
            source: String = "platform_picker",
            imageOnly: Boolean = false,
            compressImages: Boolean = false,
    ): Map<String, Any> {
        cleanupPickedThreadAttachmentCache()
        val files = mutableListOf<PickedThreadAttachment>()
        val errorsJson = JSONArray()
        uris.forEachIndexed { index, uri ->
            runCatching {
                        pickedThreadAttachmentRef(
                                uri,
                                imageOnly = imageOnly,
                                compressImages = compressImages
                        )
                    }
                    .onSuccess { file ->
                        files += file
                    }
                    .onFailure { throwable ->
                        val errorCode =
                                if (throwable is ThreadAttachmentImageCompressionException) {
                                    THREAD_ATTACHMENT_IMAGE_COMPRESSION_ERROR
                                } else {
                                    "attachment_read_failed"
                                }
                        errorsJson.put(
                                JSONObject()
                                        .put("index", index)
                                        .put("errorCode", errorCode)
                                        .put("message", throwable.message ?: "Attachment read failed")
                        )
                        RaftAppLog.record(
                                "SlockKuiklyAttachment",
                                "picker_file_read_failed index=$index uriScheme=${uri.scheme.orEmpty()} error=${throwable.javaClass.simpleName}"
                        )
                    }
        }
        if (files.isEmpty()) {
            val compressionFailed =
                    (0 until errorsJson.length()).any { index ->
                        errorsJson.optJSONObject(index)?.optString("errorCode") ==
                                THREAD_ATTACHMENT_IMAGE_COMPRESSION_ERROR
                    }
            return mapOf(
                    "code" to 400,
                    "bodyText" to "",
                    "errorCode" to if (compressionFailed) {
                        THREAD_ATTACHMENT_IMAGE_COMPRESSION_ERROR
                    } else {
                        "attachment_read_failed"
                    },
                    "errorBodyText" to if (compressionFailed) {
                        "Unable to compress image attachment"
                    } else {
                        "No readable attachments"
                    }
            )
        }
        val filesJson = JSONArray()
        files.forEachIndexed { index, file ->
            filesJson.put(
                    JSONObject()
                            .put("id", "picked-${System.nanoTime()}-$index")
                            .put("fileName", file.fileName)
                            .put("mimeType", file.mimeType)
                            .put("sizeBytes", file.sizeBytes)
                            .put("previewUri", file.previewUri)
                            .put("fileRef", file.fileRef)
                            .put("source", source)
            )
        }
        RaftAppLog.record(
                "SlockKuiklyAttachment",
                "picker_files_ready fileCount=${files.size} bytes=${files.sumOf { it.sizeBytes ?: 0L }}"
        )
        val skippedCount = errorsJson.length()
        val hasCompressionFailure =
                (0 until errorsJson.length()).any { index ->
                    errorsJson.optJSONObject(index)?.optString("errorCode") ==
                            THREAD_ATTACHMENT_IMAGE_COMPRESSION_ERROR
                }
        val body =
                JSONObject().put("files", filesJson).apply {
                    if (skippedCount > 0) {
                        put("errors", errorsJson)
                        put("skippedCount", skippedCount)
                    }
                }
        return buildMap {
            put("code", if (skippedCount > 0) 206 else 200)
            put("bodyText", body.toString())
            put("files", filesJson)
            if (skippedCount > 0) {
                put("errors", errorsJson)
                put("skippedCount", skippedCount)
                put(
                        "errorCode",
                        if (hasCompressionFailure) {
                            THREAD_ATTACHMENT_IMAGE_COMPRESSION_ERROR
                        } else {
                            "attachment_read_partial"
                        }
                )
                put("errorBodyText", "$skippedCount attachment(s) could not be read")
            }
        }
    }

    private fun pickedThreadAttachmentRef(
            uri: Uri,
            imageOnly: Boolean = false,
            compressImages: Boolean = false,
    ): PickedThreadAttachment {
        val fileName = queryPickedFileName(uri) ?: uri.lastPathSegment ?: "attachment"
        // A provider that reports nothing or a generic type (octet-stream) for invoice.pdf would
        // upload it untyped; the display name's extension decides then.
        val mimeType = androidAttachmentShareMimeType(fileName, contentResolver.getType(uri))
        val shouldCompress = compressImages && isImageAttachment(uri, fileName, mimeType, imageOnly)
        val cachedFile =
                if (shouldCompress) {
                    cacheCompressedPickedImage(uri, fileName, mimeType)
                } else {
                    cachePickedThreadAttachment(uri, fileName, mimeType)
                }
        val fileRef = Uri.fromFile(cachedFile).toString()
        val resolvedMimeType =
                if (shouldCompress) {
                    "image/jpeg"
                } else {
                    mimeType
                }
        val sizeBytes = cachedFile.length().takeIf { it > 0L } ?: queryPickedFileSize(uri)
        return PickedThreadAttachment(
                fileRef = fileRef,
                fileName = if (resolvedMimeType == "image/jpeg") {
                    compressedPickedImageFileName(fileName)
                } else {
                    fileName
                },
                mimeType = resolvedMimeType,
                previewUri = fileRef,
                sizeBytes = sizeBytes
        )
    }

    private fun isImageAttachment(
            uri: Uri,
            fileName: String,
            mimeType: String,
            imageOnly: Boolean
    ): Boolean {
        // A provider can report image/jpeg while its display name or URI path still identifies a
        // movie (for example, clip.mp4 + image/jpeg).  Extension/path evidence is authoritative
        // for the picker admission and must be rejected before trusting the MIME type; otherwise
        // generic attachFile would route the movie through the JPEG compressor.
        val videoPathCandidates = sequenceOf(
                fileName,
                uri.path.orEmpty(),
                uri.lastPathSegment.orEmpty()
        )
        if (videoPathCandidates.any { candidate ->
                    val extension = candidate
                            .substringBefore('?')
                            .substringBefore('#')
                            .substringAfterLast('/')
                            .substringAfterLast('\\')
                            .substringAfterLast('.', "")
                            .lowercase(Locale.US)
                    extension in THREAD_ATTACHMENT_VIDEO_EXTENSIONS
                }
        ) {
            return false
        }
        val normalizedMimeType = mimeType.substringBefore(';').trim().lowercase(Locale.US)
        if (normalizedMimeType.startsWith("video/")) return false
        if (normalizedMimeType.startsWith("image/")) return true
        val extension = fileName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .substringAfterLast('.', "")
                .lowercase(Locale.US)
        // PickVisualMedia.ImageAndVideo can return a video even though the shared
        // action was requested with imageOnly=true.  Check video extensions before
        // the image-only/octet-stream fallback so an unavailable provider MIME type
        // never sends an MP4/MOV through the image decoder.
        if (extension in THREAD_ATTACHMENT_IMAGE_EXTENSIONS) return true
        return imageOnly && normalizedMimeType == "application/octet-stream"
    }

    private fun compressedPickedImageFileName(fileName: String): String {
        val leaf = fileName.substringAfterLast('/').substringAfterLast('\\').ifBlank { "image" }
        val stem = leaf.substringBeforeLast('.', leaf).ifBlank { "image" }
        return "$stem.jpg"
    }

    private fun cacheCompressedPickedImage(uri: Uri, fileName: String, mimeType: String): File {
        val sourceFile = cachePickedThreadAttachment(uri, fileName, mimeType)
        val outputFile =
                File(
                        pickedThreadAttachmentCacheDir(),
                        safePickedThreadAttachmentFileName(
                                compressedPickedImageFileName(fileName),
                                "image/jpeg"
                        )
                )
        return try {
            compressPickedImageFile(sourceFile, outputFile)
            outputFile
        } catch (throwable: Throwable) {
            runCatching { outputFile.delete() }
            if (throwable is ThreadAttachmentImageCompressionException) {
                throw throwable
            }
            throw ThreadAttachmentImageCompressionException(
                    throwable.message ?: "Unable to compress image attachment",
                    throwable
            )
        } finally {
            runCatching { sourceFile.delete() }
        }
    }

    private fun compressPickedImageFile(sourceFile: File, outputFile: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw ThreadAttachmentImageCompressionException("Unable to decode image attachment")
        }
        val orientation =
                runCatching {
                    ExifInterface(sourceFile.absolutePath).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val sampleSize = imageCompressionSampleSize(bounds.outWidth, bounds.outHeight)
        var decoded: Bitmap? = null
        var oriented: Bitmap? = null
        var resized: Bitmap? = null
        try {
            decoded =
                    BitmapFactory.decodeFile(
                            sourceFile.absolutePath,
                            BitmapFactory.Options().apply { inSampleSize = sampleSize }
                    ) ?: throw ThreadAttachmentImageCompressionException("Unable to decode image attachment")
            oriented = decoded
            val decodedBitmap = requireNotNull(decoded)
            val orientationMatrix = imageOrientationMatrix(orientation)
            if (!orientationMatrix.isIdentity) {
                oriented = Bitmap.createBitmap(
                        decodedBitmap,
                        0,
                        0,
                        decodedBitmap.width,
                        decodedBitmap.height,
                        orientationMatrix,
                        true
                )
            }
            val orientedBitmap = requireNotNull(oriented)
            val longestEdge = max(orientedBitmap.width, orientedBitmap.height)
            val scale =
                    THREAD_ATTACHMENT_IMAGE_MAX_EDGE_PX.toFloat() /
                            longestEdge.coerceAtLeast(1).toFloat()
            resized =
                    if (scale < 1f) {
                        Bitmap.createScaledBitmap(
                                orientedBitmap,
                                (orientedBitmap.width * scale).roundToInt().coerceAtLeast(1),
                                (orientedBitmap.height * scale).roundToInt().coerceAtLeast(1),
                                true
                        )
                    } else {
                        orientedBitmap
                    }
            val resizedBitmap = requireNotNull(resized)
            if (!outputFile.parentFile?.exists().orFalse() &&
                    outputFile.parentFile?.mkdirs() != true) {
                throw ThreadAttachmentImageCompressionException("Attachment cache unavailable")
            }
            FileOutputStream(outputFile).use { stream ->
                if (!resizedBitmap.compress(
                                Bitmap.CompressFormat.JPEG,
                                THREAD_ATTACHMENT_IMAGE_JPEG_QUALITY,
                                stream
                        )
                ) {
                    throw ThreadAttachmentImageCompressionException("Unable to encode image attachment")
                }
            }
            if (!outputFile.isFile || outputFile.length() <= 0L) {
                throw ThreadAttachmentImageCompressionException("Unable to encode image attachment")
            }
        } catch (throwable: Throwable) {
            if (throwable is ThreadAttachmentImageCompressionException) throw throwable
            throw ThreadAttachmentImageCompressionException(
                    throwable.message ?: "Unable to compress image attachment",
                    throwable
            )
        } finally {
            // Every decoder/transform allocation is owned by this method.  Keep
            // nullable references until the end so exceptions from createBitmap,
            // createScaledBitmap, or the encoder cannot leak a native bitmap.
            if (resized !== oriented) resized?.recycleIfNeeded()
            if (oriented !== decoded) oriented?.recycleIfNeeded()
            decoded?.recycleIfNeeded()
        }
    }

    private fun imageCompressionSampleSize(sourceWidth: Int, sourceHeight: Int): Int {
        var sampleSize = 1
        val sampledEdge = max(sourceWidth, sourceHeight).toLong()
        while (
                sampleSize <= Int.MAX_VALUE / 2 &&
                        sampledEdge / (sampleSize.toLong() * 2L) >= THREAD_ATTACHMENT_IMAGE_MAX_EDGE_PX
        ) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun imageOrientationMatrix(orientation: Int): Matrix =
            Matrix().apply {
                when (orientation) {
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> {
                        postRotate(90f)
                        postScale(-1f, 1f)
                    }
                    ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                    ExifInterface.ORIENTATION_TRANSVERSE -> {
                        postRotate(-90f)
                        postScale(-1f, 1f)
                    }
                    ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(-90f)
                }
            }

    private fun Boolean?.orFalse(): Boolean = this == true

    private fun Bitmap.recycleIfNeeded() {
        runCatching {
            if (!isRecycled) recycle()
        }
    }

    private fun cachePickedThreadAttachment(uri: Uri, fileName: String, mimeType: String): File {
        val cacheDir = pickedThreadAttachmentCacheDir()
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            throw IOException("Attachment cache unavailable")
        }
        val targetFile =
                File(
                        cacheDir,
                        safePickedThreadAttachmentFileName(fileName, mimeType)
                )
        return try {
            val bytesCopied =
                    contentResolver.openInputStream(uri)?.use { input ->
                        targetFile.outputStream().use { output -> input.copyTo(output) }
                    } ?: throw IOException("Unable to read attachment")
            if (bytesCopied <= 0L || !targetFile.isFile || targetFile.length() <= 0L) {
                throw IOException("Unable to read attachment")
            }
            RaftAppLog.record(
                    "SlockKuiklyAttachment",
                    "picker_cached_file uriScheme=${uri.scheme.orEmpty()} fileName=${fileName.take(80)} bytes=${targetFile.length()}"
            )
            targetFile
        } catch (throwable: Throwable) {
            runCatching { targetFile.delete() }
            throw throwable
        }
    }

    private fun pickedThreadAttachmentCacheDir(): File =
            File(applicationContext.cacheDir, PICKED_THREAD_ATTACHMENT_CACHE_DIR_NAME)

    private fun cleanupPickedThreadAttachmentCache(cacheDir: File = pickedThreadAttachmentCacheDir()) {
        cleanupPickedThreadAttachmentCache(
                cacheDir = cacheDir,
                nowMillis = System.currentTimeMillis(),
                maxAgeMillis = PICKED_THREAD_ATTACHMENT_CACHE_MAX_AGE_MS,
                maxFiles = PICKED_THREAD_ATTACHMENT_CACHE_MAX_FILES
        )
    }

    private fun schedulePickedThreadAttachmentCacheCleanup() {
        if (!ProcessPickedThreadAttachmentCacheCleanup.claim()) return
        lifecycleScope.launch(Dispatchers.IO) {
            val result =
                    cleanupPickedThreadAttachmentCache(
                            cacheDir = pickedThreadAttachmentCacheDir(),
                            nowMillis = System.currentTimeMillis(),
                            maxAgeMillis = PICKED_THREAD_ATTACHMENT_CACHE_MAX_AGE_MS,
                            maxFiles = PICKED_THREAD_ATTACHMENT_CACHE_MAX_FILES
                    )
            RaftAppLog.record(
                    "SlockKuiklyAttachment",
                    "picker_cache_startup_cleanup stale=${result.deletedStaleCount} " +
                            "overflow=${result.deletedOverflowCount} retained=${result.retainedCount}"
            )
        }
    }

    private fun queryPickedFileName(uri: Uri): String? =
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getString(0)
                        } else {
                            null
                        }
                    }

    private fun queryPickedFileSize(uri: Uri): Long? =
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            cursor.getLong(0).takeIf { it > 0L }
                        } else {
                            null
                        }
                    }

    private fun createPageSpec(): RaftPageSpec {
        val pageData =
                resolvedPageData(intent)
                        .withAndroidRuntimeWindowInsets()
        return RaftPageSpec(
                pageName = pageName,
                pageData = pageData
        )
    }

    internal fun currentPageDataSnapshotForTest(): JSONObject =
            JSONObject(pageSpec?.pageData?.text.orEmpty())

    // task #482: safe-area snapshots are scoped per host window so a second
    // Activity or display can never pollute this window's inset state. The id
    // travels in pageData so embedded child pagers inherit their owner's
    // snapshot (children keep the same window).
    private val hostWindowId: String by lazy {
        "win:${System.identityHashCode(this)}"
    }

    private fun RaftPageData.withAndroidRuntimeWindowInsets(): RaftPageData =
            withAndroidRuntimeWindowInsets(androidRuntimeWindowInsets())

    // Explicit-values overload used by the live inset publisher so the stored
    // spec always carries the authoritative numbers from the dispatch that just
    // happened — decorView.rootWindowInsets can lag behind the callback.
    private fun RaftPageData.withAndroidRuntimeWindowInsets(
            insets: AndroidRuntimeWindowInsets,
    ): RaftPageData =
            RaftPageData.fromJson(
                    applyAndroidRuntimeWindowInsets(
                            json = JSONObject(text),
                            hostExcludesNavigationBar = androidHostExcludesNavigationBar(),
                            hostWindowId = hostWindowId,
                            insets = insets,
                    )
            )

    // A pushed page builds its pageData in onCreate, before its window is attached, so
    // rootWindowInsets is still null. Use the bars and horizontal safe areas the previous
    // host window last saw so the first frame neither flashes under the status bar nor
    // draws under a landscape display cutout or side navigation bar.
    private fun androidRuntimeWindowInsets(): AndroidRuntimeWindowInsets {
        val insets = window?.decorView?.rootWindowInsets
        if (insets != null) {
            return extractAndroidRuntimeWindowInsets(
                    insets = insets,
                    legacyStatusBarVisible = androidStatusBarVisible(),
                    inMultiWindowMode = isInMultiWindowMode,
            )
        }
        return lastKnownAndroidRuntimeWindowInsets(statusBarHidden = !androidStatusBarVisible())
    }

    private fun androidHostExcludesNavigationBar(): Boolean =
            androidHostExcludesNavigationBarForMode(null)

    // When the status bar is hidden (immersive / FLAG_FULLSCREEN / legacy
    // systemUiVisibility), pageData.statusBarHeight still reports the bar's
    // nominal height and the shared layer would reserve a full strip of dead
    // space at the top of every page. Flag it so the shared side can fall back
    // to a small fixed padding instead. In multi-window / freeform desktop mode
    // (or when a system caption bar is present), the window sits under its own
    // window chrome rather than a hidden status bar, so do not trigger the
    // immersive fallback. Undetectable => visible => flag off.
    private fun androidStatusBarVisible(): Boolean {
        if (isInMultiWindowMode) return true
        val decorView = window?.decorView ?: return true
        if (Build.VERSION.SDK_INT >= 30) {
            val insets = decorView.rootWindowInsets
            if (insets != null) {
                if (insets.getInsets(WindowInsets.Type.captionBar()).top > 0) return true
                return insets.isVisible(WindowInsets.Type.statusBars())
            }
        }
        if (window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_FULLSCREEN) != 0) {
            return false
        }
        @Suppress("DEPRECATION")
        return decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN == 0
    }

    // Ported from the upstream Kuikly demo host (KuiklyRenderActivity
    // setupImmersiveMode, kuikly-host-alignment-audit rows 43/78): proper
    // edge-to-edge via setDecorFitsSystemWindows(false) on API 30+ instead of
    // deprecated layout flags alone, plus cutout, bar-contrast, and light
    // status/navigation appearance handling. The bar icons follow the resolved
    // app theme (light icons on dark).
    private fun setupImmersiveMode() {
        val window = window ?: return
        applyDecorFitsSystemWindows(window)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        // Same bar backgrounds as every RaftWindowDialog window (designsystem).
        window.applyRaftTransparentSystemBars()
        if (Build.VERSION.SDK_INT >= 28) {
            val cutoutMode =
                    if (Build.VERSION.SDK_INT >= 30) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
            val attrs = window.attributes
            if (attrs.layoutInDisplayCutoutMode != cutoutMode) {
                attrs.layoutInDisplayCutoutMode = cutoutMode
                window.attributes = attrs
            }
        }
        // Before the page reports its own: the app shell's head paints the frame under the
        // status bar, other pages mostly the canvas.
        applySystemBarAppearance(
            RaftAppAppearanceRuntime.hostSystemBars(frameUnderStatusBar = pageName == RaftPages.APP_SHELL),
        )
    }

    private fun applyDecorFitsSystemWindows(window: Window) {
        if (Build.VERSION.SDK_INT < 35) {
            val flags =
                    if (Build.VERSION.SDK_INT >= 30) {
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    } else {
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    }
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or flags
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            keepContentRootEdgeToEdge()
        }
    }

    /**
     * The window's content root (the platform layout around android.R.id.content) never pads
     * itself by the system bars: pages own their insets (RaftAppSafeArea), so the host must stay
     * edge-to-edge whatever the platform decided for the window.
     *
     * Android 15 enforces edge-to-edge for targetSdk 35+, which turns
     * setDecorFitsSystemWindows() into a no-op. When a visible host is recreated (onNewIntent ->
     * recreate(), e.g. picking a server on Choose server, which is a translucent page over the
     * app shell), the platform keeps the old window and its ViewRootImpl, and early Android 15
     * builds attach the new PhoneWindow to it with the default decorFitsSystemWindows = true
     * before edge-to-edge enforcement is read from the theme. The content root then got the
     * status bar as top padding (and the navigation bar as bottom padding) and every page was
     * drawn shifted down, and no later setDecorFitsSystemWindows(false) could undo it. This
     * listener replaces the content root's own inset fitting and passes the insets on untouched,
     * which is what decorFitsSystemWindows = false means.
     */
    private fun keepContentRootEdgeToEdge() {
        val contentRoot = findViewById<View?>(android.R.id.content)?.parent as? View ?: return
        contentRoot.setOnApplyWindowInsetsListener(edgeToEdgeContentRootInsetsListener)
        contentRoot.setPadding(0, 0, 0, 0)
        contentRoot.requestApplyInsets()
    }

    // task #232: with setDecorFitsSystemWindows(false) (edge-to-edge, task
    // #230) the window no longer resizes when the IME toggles — adjustResize
    // is inert in that model — so no layout pass follows the keyboard and
    // Kuikly's Android11PlusKeyboardWatcher (global-layout driven, reads
    // rootWindowInsets ime−nav) never fires: the composer stayed behind the
    // keyboard. Insets are still dispatched, so force the layout pass the
    // watcher is waiting for whenever they change. On API < 30 decorFits stays
    // true and the legacy popup watcher still sees resizes, so only publish
    // updated window/cutout insets and delegate untouched to onApplyWindowInsets.
    private fun setupImeInsetsRelayout() {
        val content = findViewById<View>(android.R.id.content) ?: return
        if (Build.VERSION.SDK_INT < 30) {
            content.setOnApplyWindowInsetsListener { view, insets ->
                publishWindowInsets(insets)
                view.onApplyWindowInsets(insets)
            }
            return
        }
        val tracker = trackImeInsetsAnimations(content)
        content.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom?.let { initialImePx ->
            tracker?.onWindowInsetsApplied(initialImePx)
        }
        content.setOnApplyWindowInsetsListener { view, insets ->
            view.requestLayout()
            val imeBottomPx = insets.getInsets(WindowInsets.Type.ime()).bottom
            if (tracker != null) {
                tracker.onWindowInsetsApplied(imeBottomPx)
            } else if (hostImeInsets != null && hostImeInsets.imeBottomPx != imeBottomPx) {
                hostImeInsets.imeBottomPx = imeBottomPx
                Snapshot.sendApplyNotifications()
            }
            logImeDiagInsetsApplied(insets, imeBottomPx, tracker)
            // task #482: pageData is a one-shot snapshot taken before the first
            // inset dispatch, so it can carry zero/stale bar heights. Publish
            // every real dispatch to the shared layer, which merges it with the
            // renderer-reported value (max wins) and re-pads affected surfaces.
            publishWindowInsets(insets)
            insets
        }
    }

    private fun isHostImeOpen(): Boolean? {
        if (Build.VERSION.SDK_INT >= 30) {
            val imePx = hostImeInsets?.imeBottomPx ?: 0
            if (imePx > 0) return true
            val rootInsets = findViewById<View>(android.R.id.content)?.rootWindowInsets ?: return null
            return rootInsets.isVisible(WindowInsets.Type.ime()) ||
                rootInsets.getInsets(WindowInsets.Type.ime()).bottom > 0
        }
        val content = findViewById<View>(android.R.id.content) ?: return null
        val compatInsets = ViewCompat.getRootWindowInsets(content) ?: return null
        return compatInsets.isVisible(WindowInsetsCompat.Type.ime()) ||
            compatInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom > 0
    }

    // Hands 1af517cc / 5f4a14be: drives hostImeInsets.imeBottomPx as the single authoritative IME
    // height on Android — settled heights from onApplyWindowInsets, per-frame heights directly from
    // WindowInsetsAnimation.onProgress, and Choreographer vsync reconciliation if an OEM drops
    // onStart/onEnd (zero hardcoded millisecond timeouts). Installed on the content view so the
    // decor view's own callback (Huawei ALT-AL10 runner workaround) stays in place;
    // CONTINUE_ON_SUBTREE keeps Compose's subtree callback receiving the animation.
    private fun trackImeInsetsAnimations(content: View): AndroidImeAnimationTracker<WindowInsetsAnimation>? {
        val state = hostImeInsets ?: return null
        imeAnimationTracker?.dispose()
        val choreographer = Choreographer.getInstance()
        var pendingFrameAction: (() -> Unit)? = null
        val frameCallback =
                Choreographer.FrameCallback {
                    val action = pendingFrameAction
                    pendingFrameAction = null
                    action?.invoke()
                }
        val tracker =
                AndroidImeAnimationTracker<WindowInsetsAnimation>(
                        state = state,
                        nowMillis = SystemClock::uptimeMillis,
                        scheduleNextFrame = { onFrame ->
                            pendingFrameAction = onFrame
                            choreographer.removeFrameCallback(frameCallback)
                            choreographer.postFrameCallback(frameCallback)
                        },
                        cancelNextFrame = {
                            pendingFrameAction = null
                            choreographer.removeFrameCallback(frameCallback)
                        },
                        readSettledWindowImePx = {
                            content.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom
                        },
                        onStateChanged = Snapshot::sendApplyNotifications,
                        diag = ::imeDiagLog,
                )
        imeAnimationTracker = tracker
        content.setWindowInsetsAnimationCallback(
                object :
                        WindowInsetsAnimation.Callback(
                                WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE
                        ) {
                    // dm:@artin:#236: per IME animation progress lines (first frame, past half).
                    private val diagProgress = HashMap<WindowInsetsAnimation, ImeDiagAnimationProgress>()

                    override fun onPrepare(animation: WindowInsetsAnimation) {
                        if (animation.typeMask and WindowInsets.Type.ime() == 0) return
                        tracker.onPrepare(animation)
                        imeDiagLog(
                                "anim_prepare id=${imeDiagId(animation)} typeMask=${animation.typeMask} " +
                                        "stateImePx=${state.imeBottomPx} ${tracker.diagState()}",
                        )
                    }

                    override fun onStart(
                            animation: WindowInsetsAnimation,
                            bounds: WindowInsetsAnimation.Bounds,
                    ): WindowInsetsAnimation.Bounds {
                        if (animation.typeMask and WindowInsets.Type.ime() != 0) {
                            tracker.onStart(animation, animation.durationMillis)
                            diagProgress[animation] = ImeDiagAnimationProgress()
                            imeDiagLog(
                                    "anim_start id=${imeDiagId(animation)} durationMs=${animation.durationMillis} " +
                                            "userDriven=${animation.durationMillis < 0L} " +
                                            "interpolator=${animation.interpolator?.javaClass?.simpleName ?: "null"} " +
                                            "fraction=${imeDiagFraction(animation.fraction)} " +
                                            "lowerImePx=${bounds.lowerBound.bottom} upperImePx=${bounds.upperBound.bottom} " +
                                            "stateImePx=${state.imeBottomPx} ${tracker.diagState()}",
                            )
                        }
                        return bounds
                    }

                    override fun onProgress(
                            insets: WindowInsets,
                            runningAnimations: MutableList<WindowInsetsAnimation>,
                    ): WindowInsets {
                        if (runningAnimations.any { it.typeMask and WindowInsets.Type.ime() != 0 }) {
                            val imePx = insets.getInsets(WindowInsets.Type.ime()).bottom
                            tracker.onProgress(imePx)
                            for (animation in runningAnimations) {
                                if (animation.typeMask and WindowInsets.Type.ime() == 0) continue
                                val progress = diagProgress.getOrPut(animation) { ImeDiagAnimationProgress() }
                                progress.frames++
                                progress.lastImePx = imePx
                                val half = !progress.loggedHalf && animation.interpolatedFraction >= 0.5f
                                if (progress.frames == 1 || half) {
                                    if (half) progress.loggedHalf = true
                                    imeDiagLog(
                                            "anim_progress id=${imeDiagId(animation)} at=${if (progress.frames == 1) "first" else "half"} " +
                                                    "frame=${progress.frames} fraction=${imeDiagFraction(animation.interpolatedFraction)} " +
                                                    "imePx=$imePx stateImePx=${state.imeBottomPx}",
                                    )
                                }
                            }
                        }
                        return insets
                    }

                    override fun onEnd(animation: WindowInsetsAnimation) {
                        if (animation.typeMask and WindowInsets.Type.ime() == 0) return
                        val summary = tracker.onEnd(animation, animation.durationMillis)
                        val progress = diagProgress.remove(animation)
                        imeDiagLog(
                                "anim_end id=${imeDiagId(animation)} durationMs=${animation.durationMillis} " +
                                        "frames=${progress?.frames ?: -1} lastImePx=${progress?.lastImePx ?: -1} " +
                                        "lastOfBatch=${summary != null} timedOut=${summary?.timedOut ?: "null"} " +
                                        "stateImePx=${state.imeBottomPx} " +
                                        "windowImePx=${content.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: -1} " +
                                        tracker.diagState(),
                        )
                        if (summary == null) return
                        RaftAppLog.w(
                                "SlockIme",
                                "ime_animation_end durationMs=${summary.durationMs} " +
                                        "elapsedMs=${summary.elapsedMs} " +
                                        "progressFrames=${summary.progressFrames} " +
                                        "maxProgressImePx=${summary.maxProgressImePx} " +
                                        "windowImePx=${summary.windowImePx} timedOut=${summary.timedOut}",
                        )
                    }
                }
        )
        return tracker
    }

    // dm:@artin:#236 diagnostics (ime_diag): coalesced inset dispatch lines and a one-off window line.
    private val imeDiagInsetsLimiter = ImeDiagInsetsLineLimiter()
    private var imeDiagWindowLogged = false

    @RequiresApi(30)
    private fun logImeDiagInsetsApplied(
        insets: WindowInsets,
        imeBottomPx: Int,
        tracker: AndroidImeAnimationTracker<WindowInsetsAnimation>?,
    ) {
        if (!imeDiagWindowLogged) {
            imeDiagWindowLogged = true
            logImeDiagWindowOnce()
        }
        val key =
            "insets_applied systemImePx=$imeBottomPx " +
                "navBottomPx=${insets.getInsets(WindowInsets.Type.navigationBars()).bottom} " +
                "imeVisible=${insets.isVisible(WindowInsets.Type.ime())} " +
                "usedImePx=${hostImeInsets?.imeBottomPx ?: -1} " +
                "animInFlight=${tracker?.animationInFlight ?: "null"} " +
                (tracker?.diagState() ?: "tracker=null")
        imeDiagInsetsLimiter.admit(key)?.let(::imeDiagLog)
    }

    private fun logImeDiagWindowOnce() {
        val window = window ?: return
        // No platform getter for decorFitsSystemWindows: the host sets it false on API 30+
        // (applyDecorFitsSystemWindows); Android 15 enforces edge-to-edge for targetSdk 35+.
        val decorFits = if (Build.VERSION.SDK_INT >= 30) "false_set_by_host" else "legacy_flags"
        val edgeToEdgeEnforced = Build.VERSION.SDK_INT >= 35 && applicationInfo.targetSdkVersion >= 35
        val contentRoot = findViewById<View?>(android.R.id.content)?.parent as? View
        imeDiagLog(
            "window_state page=$pageName sdk=${Build.VERSION.SDK_INT} " +
                "targetSdk=${applicationInfo.targetSdkVersion} decorFitsSystemWindows=$decorFits " +
                "edgeToEdgeEnforced=$edgeToEdgeEnforced " +
                "softInputMode=0x${Integer.toHexString(window.attributes.softInputMode)} " +
                "contentRootPadTop=${contentRoot?.paddingTop ?: -1} contentRootPadBottom=${contentRoot?.paddingBottom ?: -1} " +
                "hostImeInsets=${hostImeInsets != null} tracker=${imeAnimationTracker != null}",
        )
    }

    /** Window IME state for the back / stack diagnostics lines. */
    private fun imeDiagWindowState(): String {
        val rootInsets = findViewById<View?>(android.R.id.content)?.rootWindowInsets
        val systemImePx =
            if (Build.VERSION.SDK_INT >= 30) rootInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: -1 else -1
        val imeVisible =
            if (Build.VERSION.SDK_INT >= 30) rootInsets?.isVisible(WindowInsets.Type.ime())?.toString() ?: "null" else "null"
        return "systemImePx=$systemImePx imeVisible=$imeVisible usedImePx=${hostImeInsets?.imeBottomPx ?: -1} " +
            (imeAnimationTracker?.diagState() ?: "tracker=null")
    }

    /**
     * dm:@artin:#236: every back gesture through this window's navigation event dispatcher (system
     * predictive back, Compose BackHandlers and NavDisplay share its processor): its start (edge,
     * the RaftBackHandler labels registered), one line past half, and its end. Completion vs
     * cancellation comes from the `back_handler_invoked` / `stack_back_preview_end` lines.
     */
    private fun observeImeDiagBackGestures() {
        lifecycleScope.launch {
            var inProgress = false
            var loggedHalf = false
            var samples = 0
            var lastProgress = 0f
            var maxProgress = 0f
            var edge = NavigationEvent.EDGE_NONE
            navigationEventDispatcher.transitionState.collect { state ->
                if (state is NavigationEventTransitionState.InProgress) {
                    val event = state.latestEvent
                    if (!inProgress) {
                        inProgress = true
                        loggedHalf = false
                        samples = 0
                        maxProgress = 0f
                        edge = event.swipeEdge
                        imeDiagLog(
                            "back_started edge=${imeDiagBackEdge(edge)} progress=${imeDiagFraction(event.progress)} " +
                                "labels=${RaftImeDiagnostics.backHandlerLabelsSummary()} ${imeDiagWindowState()}",
                        )
                    } else if (!loggedHalf && event.progress >= 0.5f) {
                        loggedHalf = true
                        imeDiagLog("back_progress at=half progress=${imeDiagFraction(event.progress)} samples=${samples + 1}")
                    }
                    samples++
                    lastProgress = event.progress
                    maxProgress = maxOf(maxProgress, event.progress)
                } else if (inProgress) {
                    inProgress = false
                    imeDiagLog(
                        "back_ended edge=${imeDiagBackEdge(edge)} lastProgress=${imeDiagFraction(lastProgress)} " +
                            "maxProgress=${imeDiagFraction(maxProgress)} samples=$samples " +
                            "labels=${RaftImeDiagnostics.backHandlerLabelsSummary()} ${imeDiagWindowState()}",
                    )
                }
            }
        }
    }

    private fun imeDiagBackEdge(edge: Int): String =
        when (edge) {
            NavigationEvent.EDGE_LEFT -> "left"
            NavigationEvent.EDGE_RIGHT -> "right"
            else -> "none"
        }

    private var lastPublishedInsetsKey: String? = null

    private fun publishWindowInsets(insets: WindowInsets) {
        val runtimeInsets =
                extractAndroidRuntimeWindowInsets(
                        insets = insets,
                        legacyStatusBarVisible = androidStatusBarVisible(),
                        inMultiWindowMode = isInMultiWindowMode,
                )
        val key = runtimeInsets.publishKey()
        if (key == lastPublishedInsetsKey) return
        lastPublishedInsetsKey = key
        if (!runtimeInsets.statusBarHidden) lastKnownStatusBarTopPx = runtimeInsets.statusBarHeightPx
        lastKnownNavigationBarBottomPx = runtimeInsets.navigationBarHeightPx
        lastKnownSafeAreaLeftPx = runtimeInsets.safeAreaLeftPx
        lastKnownSafeAreaRightPx = runtimeInsets.safeAreaRightPx
        // Keep the stored pageData spec in sync with the latest authoritative
        // values so pages/children attached later already carry this snapshot —
        // a pager event alone would be missed by observers registered after it
        // fired (and equal future events would be deduped away).
        pageSpec = pageSpec?.let { spec ->
            spec.copy(pageData = spec.pageData.withAndroidRuntimeWindowInsets(runtimeInsets))
        }
        sendHostEvent(
                EVENT_WINDOW_INSETS_CHANGED,
                androidWindowInsetsChangedPayload(hostWindowId, runtimeInsets),
        )
    }

    override fun updatePerformanceScene(action: String, sceneName: String) {
        val cleanScene = sceneName.takeIf { it.isNotBlank() } ?: return
        val container = findViewById<ViewGroup?>(R.id.raft_container) ?: return
        when (action) {
            "enter" -> {
                RaftPerformanceDiagnostics.updateRoute(container, cleanScene)
                RaftPerformanceDiagnostics.updateOperation(container, "scene_enter")
                RaftAndroidLocalDiagnostics.enterScene(cleanScene)
            }
            "exit" -> {
                RaftPerformanceDiagnostics.updateOperation(container, "scene_exit")
                RaftAndroidLocalDiagnostics.exitScene(cleanScene)
            }
            else ->
                    RaftAppLog.w(
                            "SlockPerfScene",
                            "unknown_action action=$action scene=$cleanScene"
                    )
        }
    }

    private fun suppressVisualKeyboard() {
        if (!isVisualTestingPage()) return
        window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        )
        hideVisualKeyboardNow()
        window.decorView.post { hideVisualKeyboardNow() }
    }

    private fun hideVisualKeyboardNow() {
        currentFocus?.clearFocus()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.hide(WindowInsets.Type.ime())
        } else {
            @Suppress("DEPRECATION")
            (getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        }
    }

    private fun isVisualTestingPage(): Boolean =
            intent.getBooleanExtra(KEY_SUPPRESS_SOFT_KEYBOARD, false) ||
                    (pageName.startsWith("compose_") && pageName.endsWith("_visual"))

    override fun requestRealtimeConnect(
        serverId: String,
        accessToken: String,
        shellInstanceId: String,
        lastSeq: Long,
        forceReconnect: Boolean,
        witness: RealtimeConnectionWitnessToken,
    ) {
        if (
            serverId.isBlank() ||
            accessToken.isBlank() ||
            witness.scopeLeaseId.isBlank() ||
            witness.principalId.isBlank() ||
            witness.authGeneration <= 0L ||
            witness.connectionFamilyId.isBlank()
        ) {
            return
        }
        AndroidAppScopeRealtimeOwner.connectFromSharedRequest(
            context = applicationContext,
            serverId = ServerId(serverId),
            accessToken = accessToken,
            shellInstanceId = shellInstanceId,
            requestedLastSeq = lastSeq,
            forceReconnect = forceReconnect,
            witness = witness,
        )
    }

    override fun requestRealtimeReconcile(
        serverIds: Set<String>,
        accessToken: String,
        environmentId: String,
        socketUrl: String,
        forceReconnect: Boolean,
        disconnectReason: String,
        witness: RealtimeConnectionWitnessToken,
        multiSession: Boolean,
    ) {
        // multiSession: shared sends it only with the multi-session realtime setting on (Phase 3); the
        // owner then keeps one session per server in serverIds instead of the single current server.
        AndroidAppScopeRealtimeOwner.reconcileFromSharedRequest(
            context = applicationContext,
            serverIds = serverIds.map(String::trim).filter(String::isNotEmpty).toSet(),
            accessToken = accessToken,
            environmentId = environmentId,
            socketUrl = socketUrl,
            forceReconnect = forceReconnect,
            disconnectReason = disconnectReason,
            witness = witness,
            multiSession = multiSession,
        )
    }

    override fun requestRealtimeDisconnect(
        reason: String,
        serverId: String,
        shellInstanceId: String,
        explicitClose: Boolean
    ) {
        AndroidRealtimeKeepAliveController.stop(applicationContext, reason)
        AndroidAppScopeRealtimeOwner.disconnectForSessionEnd(
            reason = reason,
            serverId = serverId.takeIf { it.isNotBlank() }?.let(::ServerId),
            shellInstanceId = shellInstanceId,
            explicitClose = explicitClose
        )
        // Both calls above clear background keep-alive; restore it if the background connection service
        // is up and this disconnect was not session-ending.
        AndroidRealtimeKeepAliveController.restoreBackgroundKeepAliveAfterDisconnect(applicationContext, reason)
    }

    override fun requestRealtimeCursorAdvance(
        serverId: String,
        appliedSeq: Long,
        witness: RealtimeConnectionWitnessToken,
    ) {
        val targetServerId = serverId.trim().takeIf(String::isNotEmpty) ?: return
        AndroidAppScopeRealtimeOwner.advanceResumeCursorFromSharedRequest(
            serverId = ServerId(targetServerId),
            appliedSeq = appliedSeq,
            witness = witness,
        )
    }

    companion object {
        private const val TAG = "SlockCmpHost"
        private val androidShellWindowOwnerSequence = AtomicLong(0L)

        // Last bars and horizontal safe areas seen by any host window; seeds a new window
        // before its own insets arrive.
        @Volatile internal var lastKnownStatusBarTopPx = 0
        @Volatile internal var lastKnownNavigationBarBottomPx = 0
        @Volatile internal var lastKnownSafeAreaLeftPx = 0
        @Volatile internal var lastKnownSafeAreaRightPx = 0
        private const val ATTACHMENT_SAVE_AS_STATE_KEY = "slockAttachmentSaveAsState"
        private const val THREAD_CAMERA_CAPTURE_STATE_KEY = "slockThreadCameraCaptureState"
        const val PAGE_LOGIN = RaftPages.LOGIN
        const val PAGE_AUTH_CHOOSE_SERVER = RaftPages.AUTH_CHOOSE_SERVER
        const val PAGE_APP_SHELL = RaftPages.APP_SHELL
        const val PAGE_THREAD = RaftPages.THREAD
        const val PAGE_HOME = RaftPages.HOME
        const val PAGE_MEMBERS = RaftPages.MEMBERS
        const val PAGE_SETTINGS_HOME = RaftPages.SETTINGS_HOME
        const val PAGE_SETTINGS_ACCOUNT = RaftPages.SETTINGS_ACCOUNT
        const val PAGE_SETTINGS_STORAGE = RaftPages.SETTINGS_STORAGE
        const val PAGE_SETTINGS_BILLING = RaftPages.SETTINGS_BILLING
        const val PAGE_ICON_GALLERY = RaftPages.ICON_GALLERY
        const val PAGE_ROUTER = RaftPages.ROUTER

        internal const val KEY_PAGE_NAME = "pageName"
        internal const val KEY_PAGE_DATA = "pageData"
        const val KEY_SUPPRESS_SOFT_KEYBOARD = "slockSuppressSoftKeyboard"

        internal const val KEY_APP_SHELL_NOTIFICATION_SERVER_ID = "slockNotificationServerId"
        internal const val KEY_APP_SHELL_NOTIFICATION_TARGET = "slockNotificationTarget"
        internal const val NOTIFICATION_TARGET_ACTIVITY = "activity"
        internal const val NOTIFICATION_TARGET_APP = "app"
        internal const val KEY_APP_SHELL_NOTIFICATION_APP_ID = "slockNotificationAppId"
        internal const val KEY_APP_SHELL_NOTIFICATION_THREAD_ID = "slockNotificationThreadId"
        internal const val KEY_APP_SHELL_NOTIFICATION_CHANNEL_ID = "slockNotificationChannelId"
        internal const val KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID = "slockNotificationMessageId"
        internal const val KEY_APP_SHELL_NOTIFICATION_PARENT_CHANNEL_ID = "slockNotificationParentChannelId"
        internal const val KEY_APP_SHELL_NOTIFICATION_PARENT_MESSAGE_ID = "slockNotificationParentMessageId"
        internal const val KEY_APP_SHELL_NOTIFICATION_KIND = "slockNotificationKind"
        internal const val KEY_APP_SHELL_NOTIFICATION_CATEGORY = "slockNotificationCategory"
        // Task v2 task-reply push (slock #11445); parsed in shared `parseRaftTaskConversationPushTarget`.
        internal const val KEY_APP_SHELL_NOTIFICATION_TASK_ID = "slockNotificationTaskId"
        internal const val KEY_APP_SHELL_NOTIFICATION_TASK_CONVERSATION_CHANNEL_ID =
                "slockNotificationTaskConversationChannelId"
        internal const val KEY_APP_SHELL_NOTIFICATION_TASK_MESSAGE_ID = "slockNotificationTaskMessageId"
        private const val KEY_REPLACE_CURRENT_PAGE = "slockReplaceCurrentPage"
        private const val KEY_OPEN_WITHOUT_ANIMATION = build.raft.app.shell.RAFT_OPEN_WITHOUT_ANIMATION
        private const val KEY_CLEAR_TO_SHELL_ROOT = build.raft.app.shell.RAFT_CLEAR_TO_SHELL_ROOT
        private const val KEY_VERIFY_KUIKLY_THREAD = "slockKuiklyVerifyThread"
        private const val KEY_VERIFY_KUIKLY_REACTIVE_OBSERVER = "slockKuiklyVerifyReactiveObserver"
        internal const val KEY_HOST_EXCLUDES_NAVIGATION_BAR = "slockHostExcludesNavigationBar"
        internal const val KEY_KEYBOARD_INSET_EXCLUDES_BOTTOM_SAFE_AREA =
                "slockKeyboardInsetExcludesBottomSafeArea"
        internal const val KEY_STATUS_BAR_HIDDEN = "slockStatusBarHidden"
        internal const val KEY_HOST_WINDOW_ID = "slockWindowId"
        // "statusBarHeight" / "safeAreaTop" / "navigationBarHeight" / "safeAreaBottom" /
        // "safeAreaLeft" / "safeAreaRight" are written as string px values by
        // withAndroidRuntimeWindowInsets(); they map to JSONObject params.safeAreaPx keys
        // in shared/shell/RaftAppSafeArea.kt.
        private const val EVENT_WINDOW_INSETS_CHANGED = "slockWindowInsetsChanged"
        private const val THREAD_SURFACE_CHANNEL = "channel"
        private const val THREAD_SURFACE_DIRECT_MESSAGE = "dm"
        private const val THREAD_SURFACE_REPLY_THREAD = "thread"
        private const val NOTIFICATION_CATEGORY_DIRECT_MESSAGE = "direct_message"
        /** The unified contract's DM category (slock docs/contracts/notifications.md §1.2). */
        private const val NOTIFICATION_CATEGORY_DM = "dm"
        private const val ACTION_OPEN_DIAGNOSTICS = "build.raft.app.diagnostics.OPEN"
        internal const val KEY_APP_SHELL_INITIAL_TAB = "slockInitialTab"
        /** Set on the Intent an existing window was rebuilt on (onNewIntent), for its first-frame line. */
        private const val KEY_REBUILT_ON_NEW_INTENT = "build.raft.app.rebuiltOnNewIntent"
        /**
         * Set on external link reveal Intents so an already-live [PAGE_APP_SHELL] comes forward
         * without recreating itself or dropping its Nav3 stack (#proj-mobile:#311).
         */
        internal const val KEY_PRESERVE_LIVE_SHELL_ON_NEW_INTENT = "build.raft.app.preserveLiveShellOnNewIntent"
        /** One-shot pageData flag delivered via [startAppShell] after clearing a covering Activity (#proj-mobile:#21). */
        internal const val KEY_APP_SHELL_OPEN_DOWNLOAD_CENTER = "slockOpenDownloadCenter"
        /** The tap a first-frame line was already written for (see pendingServerSwitchTapEpochMillis). */
        private const val KEY_SERVER_SWITCH_FIRST_FRAME_LOGGED_TAP = "build.raft.app.serverSwitchFirstFrameLoggedTap"
        private const val KEY_APP_SHELL_INITIAL_SETTINGS_DESTINATION = "slockInitialSettingsDestination"
        private const val KEY_DIAGNOSTICS_DEEP_LINK_ID = "slockDiagnosticsDeepLinkId"
        private const val KEY_DIAGNOSTICS_DEEP_LINK_AUTO_CLOSE_MS = "slockDiagnosticsDeepLinkAutoCloseMs"
        private const val PICKED_THREAD_ATTACHMENT_CACHE_MAX_FILES = 40
        private const val PICKED_THREAD_ATTACHMENT_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val PICKED_THREAD_ATTACHMENT_CACHE_DIR_NAME = RAFT_PICKED_THREAD_ATTACHMENT_CACHE_DIR_NAME

        fun start(
            context: Context,
            pageName: String,
            pageData: JSONObject = JSONObject(),
            clearTask: Boolean = false,
            documentShellId: String? = null,
            hostActivityClass: Class<out Activity>? = null,
            loginTransitionToken: String? = null,
            /** False: no open transition ([KEY_OPEN_WITHOUT_ANIMATION]). */
            animated: Boolean = true,
            /** True: reveal an already-live app shell without recreating it in onNewIntent. */
            preserveLiveShell: Boolean = false,
        ) {
            RaftAdapters.init(context.applicationContext)
            raftLegacyAppShellTabRedirect(pageName, pageData)?.let { shellPageData ->
                startAppShell(context, shellPageData, clearTask, preserveLiveShell = preserveLiveShell)
                return
            }
            val starter =
                buildStartIntent(
                    context = context,
                    pageName = pageName,
                    pageData = pageData,
                    clearTask = clearTask,
                    documentShellId = documentShellId,
                    hostActivityClass = hostActivityClass,
                    loginTransitionToken = loginTransitionToken,
                    animated = animated,
                    preserveLiveShell = preserveLiveShell,
                )
            context.startActivity(starter)
        }

        internal fun buildStartIntent(
            context: Context,
            pageName: String,
            pageData: JSONObject = JSONObject(),
            clearTask: Boolean = false,
            documentShellId: String? = null,
            hostActivityClass: Class<out Activity>? = null,
            loginTransitionToken: String? = null,
            animated: Boolean = true,
            preserveLiveShell: Boolean = false,
        ): Intent {
            val hostPageData = pageData.withAndroidHostPageData(pageName)
            val starter =
                Intent(context, hostActivityClass ?: raftHostActivityClass(pageName))
                    .putExtra(KEY_PAGE_NAME, pageName)
                    .putExtra(KEY_PAGE_DATA, RaftPageData.fromJson(hostPageData).text)
            loginTransitionToken?.let {
                starter.putExtra(AndroidLoginTransitionRouting.KEY_LOGIN_TRANSITION_TOKEN, it)
            }
            if (preserveLiveShell && pageName == PAGE_APP_SHELL && !clearTask) {
                starter.putExtra(KEY_PRESERVE_LIVE_SHELL_ON_NEW_INTENT, true)
            }
            if (clearTask) {
                starter.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            } else if (!documentShellId.isNullOrBlank()) {
                starter.data = Uri.parse(documentShellId)
                starter.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_RETAIN_IN_RECENTS)
            } else if (context !is Activity) {
                starter.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            if (!animated) starter.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            return starter
        }

        fun startAppShell(
            context: Context,
            pageData: JSONObject = JSONObject(),
            clearTask: Boolean = false,
            preserveLiveShell: Boolean = false,
        ) {
            val multiShellHostEnabled =
                runCatching {
                    KeyValueChatLayoutPreferenceStore(raftSharedPreferenceStore())
                        .readMultiShellHostEnabledSync()
                }.getOrDefault(false)
            dispatchAppShellLaunch(
                pageData = pageData,
                clearTask = clearTask,
                multiShellHostEnabled = multiShellHostEnabled,
                appTasksProvider = { snapshotAndroidAppTasks(context) },
                bringToFront = { taskId, removeOnFailure ->
                    bringAppTaskToFront(context, taskId, removeOnFailure = removeOnFailure)
                },
                launchStarter = { resolvedPageData, taskClear, documentShellId, hostActivityClass ->
                    start(
                        context = context,
                        pageName = PAGE_APP_SHELL,
                        pageData = resolvedPageData,
                        clearTask = taskClear,
                        documentShellId = documentShellId,
                        hostActivityClass = hostActivityClass,
                        preserveLiveShell = preserveLiveShell,
                    )
                },
            )
        }

        internal fun dispatchAppShellLaunch(
            pageData: JSONObject = JSONObject(),
            clearTask: Boolean = false,
            multiShellHostEnabled: Boolean,
            appTasksProvider: () -> List<AndroidAppTaskSnapshot>?,
            bringToFront: (taskId: Int, removeOnFailure: Boolean) -> Boolean,
            launchStarter: (
                resolvedPageData: JSONObject,
                clearTask: Boolean,
                documentShellId: String?,
                hostActivityClass: Class<out Activity>,
            ) -> Unit,
        ) {
            // A server switch to a server that already has a window: check live registry first,
            // then reconcile persisted windows + Android appTasks so dead tasks in Recents are
            // revived instead of spawning duplicate windows after process death.
            val existingWindow =
                if (clearTask) {
                    null
                } else {
                    androidServerSwitchExistingWindowOrNull(pageData, multiShellHostEnabled)
                        ?: if (multiShellHostEnabled) {
                            val owner = pageData.androidShellRouteOwnerOrNull()
                            if (owner != null) {
                                val reconciled =
                                    AndroidShellWindowStore.reconcile(
                                        appTasks = appTasksProvider(),
                                        environmentId = owner.environmentId,
                                        accountId = owner.accountId,
                                    )
                                androidServerSwitchReconciledWindowOrNull(pageData, true, reconciled)
                            } else {
                                null
                            }
                        } else {
                            null
                        }
                }
            val forwardTaskId = existingWindow?.bringForwardTaskId
            if (existingWindow != null && forwardTaskId != null) {
                val stashedForDeadLauncher = existingWindow.isDead && !existingWindow.target.documentShell
                if (stashedForDeadLauncher) {
                    AndroidPendingLauncherTaskLaunchStore.stash(
                        taskId = forwardTaskId,
                        serverId = pageData.androidShellRouteOwnerOrNull()?.serverId
                            ?: pageData.optNonNullString(build.raft.app.shell.RAFT_SHELL_SERVER_ID).takeIf { it.isNotEmpty() }
                            ?: pageData.optNonNullString(ANDROID_SHELL_SERVER_ID_KEY).takeIf { it.isNotEmpty() },
                        initialTab = pageData.optNonNullString(KEY_APP_SHELL_INITIAL_TAB).takeIf { it.isNotEmpty() },
                        tapEpochMillis = pageData.optLong(RAFT_SERVER_SWITCH_TAP_EPOCH_MILLIS, 0L),
                    )
                }
                if (bringToFront(forwardTaskId, existingWindow.isDead)) {
                    RaftAppLog.record(
                        "SlockKuiklyActivity",
                        "shell_window_brought_forward shellInstanceId=${existingWindow.target.shellInstanceId} " +
                            "taskId=$forwardTaskId dead=${existingWindow.isDead}",
                    )
                    return
                }
                if (stashedForDeadLauncher) {
                    AndroidPendingLauncherTaskLaunchStore.clear()
                }
            }
            val target =
                existingWindow?.target?.takeUnless { existingWindow.isDead && forwardTaskId != null }
                    ?: androidShellLaunchTargetFromPageData(pageData, multiShellHostEnabled)
                    ?: resolveAndroidShellLaunchTarget(pageData, multiShellHostEnabled)
            val resolvedPageData = pageData.withAndroidShellLaunchTarget(target)
            val taskLaunch = target.taskLaunchPlan(clearTask)
            launchStarter(
                resolvedPageData,
                taskLaunch.clearTask,
                taskLaunch.documentShellId,
                raftAppShellHostActivityClass(target),
            )
        }

        /** Brings this app's task [taskId] to the front as it is (no Intent); false when it is gone. */
        internal fun bringAppTaskToFront(
            context: Context,
            taskId: Int,
            removeOnFailure: Boolean = false,
        ): Boolean =
            runCatching {
                val task =
                    context.getSystemService(ActivityManager::class.java)
                        ?.appTasks
                        ?.firstOrNull { appTask ->
                            val info = runCatching { appTask.taskInfo }.getOrNull() ?: return@firstOrNull false
                            @Suppress("DEPRECATION")
                            val stableId = info.taskId.takeIf { it >= 0 } ?: info.persistentId
                            stableId == taskId
                        }
                        ?: run {
                            if (removeOnFailure) AndroidShellWindowStore.removeByTaskId(taskId)
                            return@runCatching false
                        }
                try {
                    task.moveToFront()
                    true
                } catch (_: Throwable) {
                    if (removeOnFailure) {
                        runCatching { task.finishAndRemoveTask() }
                        AndroidShellWindowStore.removeByTaskId(taskId)
                    }
                    false
                }
            }.getOrDefault(false)

        fun startAuthChooseServer(
            context: Context,
            pageData: JSONObject = JSONObject(),
            clearTask: Boolean = false
        ) {
            start(context, PAGE_AUTH_CHOOSE_SERVER, pageData, clearTask)
        }

        internal fun appShellPageDataFromIntent(intent: Intent?): JSONObject {
                val pageName = resolvedPageName(intent)
                return if (pageName == PAGE_APP_SHELL) {
                    JSONObject(resolvedPageData(intent).text)
                } else {
                    // An old page name that is an app-shell tab now (the Home 动态 page) opens
                    // the shell on that tab.
                    raftLegacyAppShellTabRedirect(pageName, JSONObject(resolvedPageData(intent).text))
                        ?: JSONObject()
                }
        }

        private fun resolvedPageName(intent: Intent?): String =
                if (intent.isDiagnosticsDeepLinkIntent()) {
                    intent?.getStringExtra(KEY_PAGE_NAME).takeUnless { it.isNullOrBlank() } ?: PAGE_APP_SHELL
                } else {
                    intent?.getStringExtra(KEY_PAGE_NAME).takeUnless { it.isNullOrBlank() } ?: PAGE_APP_SHELL
                }

        internal fun resolvedPageData(intent: Intent?): RaftPageData {
            val rawPageData =
                    if (intent.isDiagnosticsDeepLinkIntent() && intent?.getStringExtra(KEY_PAGE_NAME).isNullOrBlank()) {
                        diagnosticsDeepLinkPageData(intent)
                    } else {
                        JSONObject(RaftPageData.fromText(intent?.getStringExtra(KEY_PAGE_DATA)).text)
                    }
            if (intent?.hasExtra(RaftDesktopShortcutContract.KeyTargetId) == true) {
                intent.getStringExtra(RaftDesktopShortcutContract.KeyServerId)?.let {
                    rawPageData.put(RaftDesktopShortcutContract.KeyServerId, it)
                }
                intent.getStringExtra(RaftDesktopShortcutContract.KeyTargetId)?.let {
                    rawPageData.put(RaftDesktopShortcutContract.KeyTargetId, it)
                }
                intent.getStringExtra(RaftDesktopShortcutContract.KeyTargetKind)?.let {
                    rawPageData.put(RaftDesktopShortcutContract.KeyTargetKind, it)
                }
                intent.getStringExtra(RaftDesktopShortcutContract.KeyLaunchId)?.let {
                    rawPageData.put(RaftDesktopShortcutContract.KeyLaunchId, it)
                }
            }
            val pageDataForIntent =
                if (
                    resolvedPageName(intent) == PAGE_APP_SHELL &&
                    ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
                ) {
                    sanitizeAppShellPageDataForHistoryLaunch(rawPageData)
                } else {
                    rawPageData
                }
            return RaftPageData.fromJson(pageDataForIntent)
        }

        private fun Intent?.isDiagnosticsDeepLinkIntent(): Boolean =
                this?.action == ACTION_OPEN_DIAGNOSTICS

        private fun diagnosticsDeepLinkPageData(intent: Intent?): JSONObject {
            // t6-a overhead A/B (debug diagnostics only): apply the sink
            // suppression flag BEFORE any Markdown composition and emit a
            // content-free receipt so each run's arm is verifiable.
            if (intent?.hasExtra("suppress_md_node_sink") == true) {
                val suppressed = intent.getBooleanExtra("suppress_md_node_sink", false)
                com.tencent.kuiklybase.markdown.compose.RaftMarkdownNodeTrace
                    .suppressedForOverheadTest = suppressed
                RaftAppLog.record(
                    "SlockDiagnostics",
                    "md_node_sink_receipt mdNodeSink=${if (suppressed) "suppressed" else "enabled"}"
                )
            }
            val pageData =
                    JSONObject()
                            .put(KEY_PAGE_NAME, PAGE_APP_SHELL)
                            .put(KEY_APP_SHELL_INITIAL_TAB, "settings")
                            .put(KEY_APP_SHELL_INITIAL_SETTINGS_DESTINATION, "diagnostics")
                            .put(KEY_DIAGNOSTICS_DEEP_LINK_ID, "android-diagnostics-${System.currentTimeMillis()}")
                            .put(
                                    KEY_DIAGNOSTICS_DEEP_LINK_AUTO_CLOSE_MS,
                                    intent?.getLongExtra("auto_close_ms", 0L)?.coerceAtLeast(0L) ?: 0L
                            )
            RaftAppLog.record(
                    "SlockDiagnostics",
                    "diagnostics_deeplink_received " +
                            "autoCloseMs=${pageData.optLong(KEY_DIAGNOSTICS_DEEP_LINK_AUTO_CLOSE_MS, 0L)}"
            )
            return pageData
        }

        internal fun shouldReplaceCurrentPage(pageData: JSONObject): Boolean {
            return pageData.optBoolean(KEY_REPLACE_CURRENT_PAGE, false)
        }

        /** Shared `RAFT_OPEN_WITHOUT_ANIMATION`: the page takes the place of what its source shows over itself. */
        internal fun shouldOpenWithoutAnimation(pageData: JSONObject): Boolean =
            pageData.optBoolean(KEY_OPEN_WITHOUT_ANIMATION, false)

        /** Shared `RAFT_CLEAR_TO_SHELL_ROOT`: pop stale pages stacked above the live app shell root. */
        internal fun shouldClearToShellRoot(pageData: JSONObject): Boolean =
            pageData.optBoolean(KEY_CLEAR_TO_SHELL_ROOT, false)

        internal fun buildUnreadNotificationAppShellPageData(request: JSONObject): JSONObject? {
            val threadId = request.optTrimmedString("threadId") ?: return null
            val messageId = request.optTrimmedString("messageId") ?: return null
            val appShellPageData =
                    JSONObject()
                            .put("instanceId", "notification-app-shell-$threadId-$messageId")
                            .put(KEY_APP_SHELL_NOTIFICATION_THREAD_ID, threadId)
                            .put(KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID, messageId)
            request.optTrimmedString("serverId")?.let { serverId ->
                appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_SERVER_ID, serverId)
            }
            request.optTrimmedString("channelId")?.let { channelId ->
                appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_CHANNEL_ID, channelId)
            }
            request.optTrimmedString("parentChannelId")?.let { parentChannelId ->
                appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_PARENT_CHANNEL_ID, parentChannelId)
            }
            request.optTrimmedString("parentMessageId")?.let { parentMessageId ->
                appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_PARENT_MESSAGE_ID, parentMessageId)
            }
            request.optTrimmedString("kind")?.let { kind ->
                appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_KIND, kind)
            }
            request.optTrimmedString("category")?.let { category ->
                appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_CATEGORY, category)
            }
            request.optTrimmedString("taskConversationChannelId")?.let { conversationId ->
                appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_TASK_CONVERSATION_CHANNEL_ID, conversationId)
                request.optTrimmedString("taskId")?.let { taskId ->
                    appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_TASK_ID, taskId)
                }
                request.optTrimmedString("taskMessageId")?.let { taskMessageId ->
                    appShellPageData.put(KEY_APP_SHELL_NOTIFICATION_TASK_MESSAGE_ID, taskMessageId)
                }
            }
            return appShellPageData.withAndroidHostPageData(PAGE_APP_SHELL)
        }

        /**
         * The tap target of a notification (contract §4.5): its legacy conversation fields, else
         * its `route` (a notice's target, a newer server's payload), else switch to its server and
         * open Activity (`route` null: reminders, account notices, tests; or an agent route).
         */
        internal fun buildNotificationTapAppShellPageData(request: JSONObject): JSONObject? {
            buildUnreadNotificationAppShellPageData(request)?.let { return it }
            val route = build.raft.app.data.parseRaftNotificationRoute(request.optTrimmedString("route"))
            if (route is build.raft.app.data.RaftNotificationRoute.App) {
                return buildNotificationAppAppShellPageData(
                    serverId = route.serverId,
                    appId = route.appId,
                    notificationId = request.optTrimmedString("id") ?: request.optTrimmedString("groupKey"),
                )
            }
            if (route != null) {
                val fields = JSONObject()
                route.legacyOpenFields().forEach { (key, value) -> fields.put(key, value) }
                // The conversation itself: a thread's own channel is the push's conversationId.
                val conversation =
                    request.optTrimmedString("conversationId")
                        ?: fields.optTrimmedString("channelId")
                conversation?.let {
                    if (!fields.has("channelId")) fields.put("channelId", it)
                    fields.put("threadId", it)
                }
                if (route is build.raft.app.data.RaftNotificationRoute.Task) {
                    request.optTrimmedString("conversationId")?.let { fields.put("taskConversationChannelId", it) }
                    fields.optTrimmedString("taskMessageId")?.let { fields.put("messageId", it) }
                }
                buildUnreadNotificationAppShellPageData(fields)?.let { return it }
            }
            val serverId = route?.serverId ?: request.optTrimmedString("serverId") ?: return null
            return buildNotificationActivityAppShellPageData(serverId, request.optTrimmedString("id") ?: request.optTrimmedString("groupKey"))
        }

        /** Open the app shell on [serverId]'s Activity tab (`slockNotificationTarget: activity`). */
        internal fun buildNotificationActivityAppShellPageData(serverId: String, notificationId: String?): JSONObject =
            JSONObject()
                .put("instanceId", "notification-activity-$serverId-${notificationId.orEmpty()}")
                .put(KEY_APP_SHELL_NOTIFICATION_SERVER_ID, serverId)
                .put(KEY_APP_SHELL_NOTIFICATION_TARGET, NOTIFICATION_TARGET_ACTIVITY)
                .put(KEY_APP_SHELL_INITIAL_TAB, NOTIFICATION_TARGET_ACTIVITY)
                .withAndroidHostPageData(PAGE_APP_SHELL)

        /** Open the app shell on [serverId] and push [appId]'s installed App detail (`?installed_app=`, slock #16546). */
        internal fun buildNotificationAppAppShellPageData(
            serverId: String,
            appId: String,
            notificationId: String?,
        ): JSONObject =
            JSONObject()
                .put("instanceId", "notification-app-$serverId-$appId-${notificationId.orEmpty()}")
                .put(KEY_APP_SHELL_NOTIFICATION_SERVER_ID, serverId)
                .put(KEY_APP_SHELL_NOTIFICATION_TARGET, NOTIFICATION_TARGET_APP)
                .put(KEY_APP_SHELL_NOTIFICATION_APP_ID, appId)
                .withAndroidHostPageData(PAGE_APP_SHELL)

        internal fun buildUnreadNotificationThreadPageData(request: JSONObject): JSONObject? {
            val threadId = request.optTrimmedString("threadId") ?: return null
            val messageId = request.optTrimmedString("messageId") ?: return null
            val parentMessageId = request.optTrimmedString("parentMessageId")
            val parentChannelId =
                    request.optTrimmedString("parentChannelId")
                            ?: request.optTrimmedString("channelId").takeIf { parentMessageId != null }
            val surfaceKind =
                    when {
                        parentChannelId != null && parentMessageId != null -> THREAD_SURFACE_REPLY_THREAD
                        request.optString("category") == NOTIFICATION_CATEGORY_DIRECT_MESSAGE ||
                            request.optString("category") == NOTIFICATION_CATEGORY_DM ||
                            request.optString("kind") == THREAD_SURFACE_DIRECT_MESSAGE -> THREAD_SURFACE_DIRECT_MESSAGE
                        else -> THREAD_SURFACE_CHANNEL
                    }
            val instanceId = "notification-thread-$threadId-$messageId"
            val launchPayload =
                    JSONObject()
                            .put("instanceId", instanceId)
                            .put("surfaceKind", surfaceKind)
                            .put("sourceThreadId", threadId)
                            .put("streamChannelId", threadId)
                            .put("focusedMessageId", messageId)
                            .put("selectedTab", "chat")
                            .put("navigationLabel", "Back")
            if (surfaceKind != THREAD_SURFACE_CHANNEL) {
                launchPayload.put("threadId", threadId)
            }
            if (surfaceKind == THREAD_SURFACE_REPLY_THREAD) {
                launchPayload
                        .put("parentChannelId", parentChannelId)
                        .put("parentMessageId", parentMessageId)
                        .put("originParentMessageId", parentMessageId)
            }
            return JSONObject()
                    .put("payload", launchPayload.toString())
                    .put("instanceId", instanceId)
                    .withAndroidHostPageData(PAGE_THREAD)
        }

        private fun JSONObject.withAndroidHostPageData(pageName: String): JSONObject =
                JSONObject(toString()).apply {
                    put(KEY_PAGE_NAME, pageName)
                    putAndroidTimeContextIfMissing()
                    putKuiklyVerificationFlagsIfMissing()
                    if (pageName == PAGE_LOGIN || pageName == PAGE_APP_SHELL) {
                        put("slockSocialAuthProviders", "google,github")
                    }
                }

        private fun JSONObject.putAndroidTimeContextIfMissing() {
            val nowMillis = System.currentTimeMillis()
            val offsetMinutes = TimeZone.getDefault().getOffset(nowMillis) / 60_000
            if (!has("localOffsetMinutes")) {
                put("localOffsetMinutes", offsetMinutes)
            }
            if (!has("todayEpochDay")) {
                put("todayEpochDay", Math.floorDiv(nowMillis + offsetMinutes.toLong() * 60_000L, 86_400_000L))
            }
            if (!has("nowEpochMillis")) {
                put("nowEpochMillis", nowMillis)
            }
        }

        private fun JSONObject.putKuiklyVerificationFlagsIfMissing() {
            if (!has(KEY_VERIFY_KUIKLY_THREAD)) {
                put(KEY_VERIFY_KUIKLY_THREAD, BuildConfig.DEBUG)
            }
            if (!has(KEY_VERIFY_KUIKLY_REACTIVE_OBSERVER)) {
                put(KEY_VERIFY_KUIKLY_REACTIVE_OBSERVER, BuildConfig.DEBUG)
            }
        }

        private fun JSONObject.optTrimmedString(key: String): String? =
                optString(key).trim().takeIf { it.isNotBlank() }

        @Suppress("UNUSED_PARAMETER")
        internal fun androidHostExcludesNavigationBarForMode(navigationMode: Int?): Boolean {
            // task #232: setupImmersiveMode renders edge-to-edge (API 30+
            // setDecorFitsSystemWindows(false); older APIs use LAYOUT_HIDE_NAVIGATION),
            // so the host no longer lays Kuikly out above the navigation bar in any
            // navigation mode. Shared code must keep applying the bottom safe-area inset.
            return false
        }
    }
}

internal object RaftAdapters {
    private var initialized = false

    fun init(context: Context) {
        installAndroidAppScopeSharedKeyValueStores(context)
        installAndroidAppScopePlatformFileResolver(context)
        installAndroidAppScopeVideoCompressor(context)
        installAndroidAppScopeEventBus(context)
        AndroidSystemNotificationOpenReadiness.install()
        installAndroidThreadComposerTemporaryFileRetirement(context)
        RaftAndroidSqlDatabaseContext.init(context)
        SharedBinaryDownloader.setDiagnosticsLogger { tag, message ->
            // Transport failures must reach release-build feedback logs: avatar/image
            // downloads otherwise fail silently in production (Hands 39eec0a3/d208b2f2).
            if ("status=failed" in message || "status=canceled" in message) {
                RaftAppLog.w(tag, message)
            } else {
                RaftAppLog.record(tag, message)
            }
        }
        if (initialized) {
            return
        }
        initialized = true
        // #proj-mobile:#294: one-time off-main-thread cleanup of the retired slock-avatar-render-v1
        // durable avatar directory (image_cache/avatar_durable_v1); Coil owns avatar caching now.
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            cleanupLegacyAndroidAvatarCacheDir(appContext.cacheDir)
        }
    }
}

internal fun cleanupLegacyAndroidAvatarCacheDir(cacheDir: File?): Boolean {
    val root = cacheDir ?: return false
    val legacyDir = root.resolve(RAFT_ANDROID_IMAGE_CACHE_DIR_NAME).resolve("avatar_durable_v1")
    if (!legacyDir.exists()) return false
    return runCatching { legacyDir.deleteRecursively() }.getOrDefault(false)
}

private data class PendingThreadAttachmentUpload(
        val channelId: String,
        val imageOnly: Boolean,
        val compressImages: Boolean,
        val callback: RaftBridgeCallback?
)

private data class PendingThreadCameraCapture(
        val uri: Uri,
        val file: File,
        val restoredAfterActivityRecreation: Boolean = false,
)

private data class PickedThreadAttachment(
        val fileRef: String,
        val fileName: String,
        val mimeType: String,
        val previewUri: String,
        val sizeBytes: Long?
)

private object ProcessPickedThreadAttachmentCacheCleanup {
    private val claimed = AtomicBoolean(false)

    fun claim(): Boolean = claimed.compareAndSet(false, true)
}

internal data class PickedThreadAttachmentCacheCleanupResult(
        val deletedStaleCount: Int,
        val deletedOverflowCount: Int,
        val retainedCount: Int
)

internal fun cleanupPickedThreadAttachmentCache(
        cacheDir: File,
        nowMillis: Long,
        maxAgeMillis: Long,
        maxFiles: Int,
        deleteFile: (File) -> Boolean = File::delete
): PickedThreadAttachmentCacheCleanupResult {
    val files = cacheDir.listFiles()?.filter(File::isFile).orEmpty()
    val staleFiles = files.filter { file -> nowMillis - file.lastModified() > maxAgeMillis.coerceAtLeast(0L) }
    val deletedStaleCount = staleFiles.count { file -> runCatching { deleteFile(file) }.getOrDefault(false) }
    val retainedByAge = files.filter { file -> file.exists() && file !in staleFiles }.sortedByDescending(File::lastModified)
    val overflowFiles = retainedByAge.drop(maxFiles.coerceAtLeast(0))
    val deletedOverflowCount = overflowFiles.count { file -> runCatching { deleteFile(file) }.getOrDefault(false) }
    return PickedThreadAttachmentCacheCleanupResult(
            deletedStaleCount = deletedStaleCount,
            deletedOverflowCount = deletedOverflowCount,
            retainedCount = cacheDir.listFiles()?.count(File::isFile) ?: 0
    )
}

internal fun safePickedThreadAttachmentFileName(
        fileName: String,
        mimeType: String,
        nowMillis: Long = System.currentTimeMillis(),
        nanoTime: Long = System.nanoTime(),
        extensionForMimeType: (String) -> String? = { type ->
            MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
        }
): String {
    val baseName =
            fileName
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .ifBlank { "attachment" }
                    .map { character ->
                        if (character.isLetterOrDigit() || character == '.' || character == '-' || character == '_' || character == ' ') {
                            character
                        } else {
                            '_'
                        }
                    }
                    .joinToString("")
                    .trim()
                    .take(120)
                    .ifBlank { "attachment" }
    val withExtension =
            if (baseName.contains('.')) {
                baseName
            } else {
                val extension = extensionForMimeType(mimeType)
                if (extension.isNullOrBlank()) baseName else "$baseName.$extension"
            }
    return "picked-$nowMillis-$nanoTime-$withExtension"
}

internal fun threadMediaAttachmentPickerRequest(): PickVisualMediaRequest =
        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)

internal enum class RaftHostCloseAction {
    Finish,
    MoveTaskToBack
}

internal fun raftHostCloseAction(pageName: String?): RaftHostCloseAction =
        if (pageName == RaftPages.APP_SHELL) {
            RaftHostCloseAction.MoveTaskToBack
        } else {
            RaftHostCloseAction.Finish
        }

internal fun isRaftRenderableLocalImageSource(source: String): Boolean =
        source.startsWith("file://", ignoreCase = true) ||
                source.startsWith("content://", ignoreCase = true)

internal fun isRaftAvatarLegacyTerminalBridgeAction(action: String): Boolean =
        action == "retireOwner" || action == "retireSubject"

internal inline fun <T : AutoCloseable> withRaftAvatarRenderDeliveryLease(
        lease: T,
        deliver: (T) -> Unit
) {
    // Terminal drain must cover the observable delivery, not only decode/registration.
    try {
        deliver(lease)
    } finally {
        lease.close()
    }
}

internal fun raftAndroidBridgeUrlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

internal fun raftAndroidBridgeUrlDecode(value: String): String =
        URLDecoder.decode(value, StandardCharsets.UTF_8.name())

/**
 * The native side of `HRBridgeModule` on Android. Kuikly pages get one per render context; CMP pages
 * (`RaftCmpActivity`) create one directly and pass [hostActivity], since they have no Kuikly
 * render context to derive [activity] from. Kuikly pages leave it null (unchanged behaviour).
 */
/**
 * A notice from the Android host itself (a save, a link that no app opens): the design-system
 * toast of the foreground Compose window ([RaftCmpToasts]), the system toast when none is in the
 * foreground. Any thread.
 */
internal fun showRaftHostToast(context: Context, message: String, long: Boolean = false) {
    if (message.isBlank()) return
    val show = {
        if (!RaftCmpToasts.post(message)) {
            Toast.makeText(context.applicationContext, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
        }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) show() else Handler(Looper.getMainLooper()).post { show() }
}

internal class RaftBridgeModule(
        private val appContext: Context,
        private val hostActivity: (() -> Activity?)? = null,
        private val playUpdateController: (() -> RaftAndroidPlayUpdateController?)? = null,
) {
    /** The hosting Activity (a [RaftHostActivity] for every page host), or null once it is gone. */
    val activity: Activity?
        get() = hostActivity?.invoke()

    private val threadImageCompressionOperations = ConcurrentHashMap<String, ThreadImageCompressionOperation>()
    private val threadImageCompressionMainHandler = Handler(Looper.getMainLooper())
    private val feedbackDiagnosticsLifecycle = FeedbackDiagnosticsLifecycle()
    private val feedbackDiagnosticsUploads = ConcurrentHashMap<String, FeedbackDiagnosticsUpload>()
    private val feedbackDiagnosticsHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder().callTimeout(10, java.util.concurrent.TimeUnit.MINUTES).build()
    }

    private data class FeedbackDiagnosticsUpload(
        val requestId: String,
        val binding: FeedbackDiagnosticsBinding,
        val uploader: HandsDiagnosticsPreupload,
        @Volatile var job: Job? = null,
        @Volatile var authMonitorJob: Job? = null,
    )

    /**
     * Native callbacks can already be queued on the main handler when the renderer tears down
     * this module.  Keep a separate lifecycle fence for those preflight failures (which do not
     * have an operation entry to cancel) as well as for worker completions.
     */
    private val threadImageCompressionDestroyed = AtomicBoolean(false)

    internal suspend fun submitNativeFeedback(request: JSONObject): Map<String, Any> =
            submitFeedbackToHands(request)

    /**
     * One `HRBridgeModule` call. The return value is the synchronous result (`urlEncode`,
     * `currentTimestamp`, ...; see [isSynchronousMethod]); asynchronous results go to [callback].
     */
    fun call(method: String, params: String?, callback: RaftBridgeCallback?): Any? {
        return when (method) {
            "toast" -> toast(params)
            "openUrl" -> openUrl(params)
            "openAttachment" -> {
                openAttachment(params, callback)
                null
            }
            "saveAttachment" -> {
                saveAttachment(params, callback)
                null
            }
            "saveImageToPhotos" -> {
                saveImageToPhotos(params, callback)
                null
            }
            "cancelAttachmentExport" -> {
                cancelAttachmentExport(params)
                null
            }
            "attachmentCacheStatus" -> {
                RaftThreadAdapter.execute("attachment-public-status") {
                    callback?.invoke(attachmentCacheStatus(params))
                }
                null
            }
            "deleteAttachmentCache" -> {
                RaftThreadAdapter.execute("attachment-public-delete") {
                    callback?.invoke(deleteAttachmentCache(params))
                }
                null
            }
            "retireFilePreviewTemporaryFiles" -> {
                // BridgeModule uses a synchronous native call here.  The shared ownership lock
                // remains held until this method returns, therefore quarantine (rename) must be
                // complete before returning; only tombstone deletion may be deferred.
                retireFilePreviewTemporaryFiles(params)
            }
            "attachmentDownloadControl" -> {
                callback?.invoke(attachmentDownloadControl(params))
                null
            }
            "attachmentDownloadOwnerChanged" -> {
                attachmentDownloadOwnerChanged(params)
                null
            }
            "closePage" -> {
                cancelFeedbackDiagnosticsUploads()
                val hostActivity = activity
                if (hostActivity is RaftHostActivity) {
                    hostActivity.closeHostPage()
                } else {
                    hostActivity?.finish()
                }
                null
            }
            "log" -> {
                val payload = JSONObject(params ?: "{}")
                val content = payload.optString("content")
                val level = RaftBridgeLogLevel.fromWire(payload.optString("level"))
                if (content.startsWith("shared_realtime_auth_refresh_")) {
                    RaftAndroidLocalDiagnostics.recordAuthLog(level.name.lowercase(), "SlockKuikly", content)
                } else {
                    RaftAndroidLocalDiagnostics.recordLog(level.name.lowercase(), "SlockKuikly", content)
                }
                null
            }
            "copyToPasteboard" -> {
                copyToPasteboard(params)
                null
            }
            "exportThreadShareImage" -> {
                exportThreadShareImage(params, callback)
                null
            }
            "probeThreadViewportPixels" -> {
                probeThreadViewportPixels(params, callback)
                null
            }
            "saveThreadShareImage" -> {
                saveThreadShareImage(params, callback)
                null
            }
            "reportRealTime", "reportRealtime" -> {
                reportRealtime(params)
                null
            }
            "performanceScene" -> {
                performanceScene(params)
                null
            }
            "performanceMarker" -> {
                performanceMarker(params)
                null
            }
            "kuiklyPerformanceSnapshot" -> {
                kuiklyPerformanceSnapshot(params)
                null
            }
            "settingsCapability" -> {
                settingsCapability(params, callback)
                null
            }
            "avatarCacheCapability" -> {
                avatarCacheCapability(params, callback)
                null
            }
            "threadAttachmentUpload" -> {
                val request = JSONObject(params ?: "{}")
                (activity as? RaftHostActivity)?.requestThreadAttachmentUpload(
                        channelId = request.optString("channelId"),
                        imageOnly = request.optBoolean("imageOnly", false),
                        capture = request.optBoolean("capture", false),
                        compressImages = request.optBoolean("compressImages", false),
                        callback = callback
                ) ?: callback?.invoke(
                        mapOf(
                                "code" to 0,
                                "bodyText" to "",
                                "errorCode" to "attachment_picker_unavailable",
                                "errorBodyText" to "Attachment picker unavailable"
                        )
                )
                null
            }
            "threadAttachmentDrop" -> {
                val refs = JSONObject(params ?: "{}").optJSONArray("fileRefs")
                val uris = (0 until (refs?.length() ?: 0)).mapNotNull { index -> refs?.optString(index)?.takeIf { it.isNotBlank() } }
                (activity as? RaftHostActivity)?.readDroppedThreadAttachments(uris, callback)
                        ?: callback?.invoke(
                                mapOf(
                                        "code" to 0,
                                        "bodyText" to "",
                                        "errorCode" to "attachment_picker_unavailable",
                                        "errorBodyText" to "Attachment picker unavailable"
                                )
                        )
                null
            }
            "compressThreadImage" -> {
                compressThreadImage(params, callback)
                null
            }
            "cancelCompressThreadImage" -> {
                cancelCompressThreadImage(params)
                null
            }
            "urlEncode" -> {
                val payload = JSONObject(params ?: "{}")
                raftAndroidBridgeUrlEncode(payload.optString("string"))
            }
            "urlDecode" -> {
                val payload = JSONObject(params ?: "{}")
                raftAndroidBridgeUrlDecode(payload.optString("string"))
            }
            "currentTimestamp" -> System.currentTimeMillis().toString()
            "appBadge" -> {
                val payload = runCatching { JSONObject(params ?: "{}") }.getOrNull()
                if (payload != null) {
                    val count = payload.optInt("count", 0).coerceAtLeast(0)
                    val source = payload.optString("source").trim()
                    if (source != build.raft.app.data.AppBadgeSource.UNKNOWN.wire) {
                        build.raft.app.data.RaftBadgeTelemetry.recordBadgeSet(
                            count = count,
                            source = build.raft.app.data.raftBadgeSourceFromAppBridgeWire(source),
                        )
                    }
                }
                null
            }
            "syncDesktopShortcuts" -> {
                syncDesktopShortcuts(params)
                null
            }
            else -> {
                callback?.invoke(mapOf("code" to -1, "message" to "Method not implemented"))
                null
            }
        }
    }

    fun onDestroy() {
        cancelFeedbackDiagnosticsUploads()
        threadImageCompressionDestroyed.set(true)
        threadImageCompressionOperations.values.toList().forEach { operation ->
            cancelThreadImageCompression(operation)
            // A delivered operation may already have crossed the callback boundary and therefore
            // refuse the normal ACTIVE/PENDING cancellation CAS.  Destruction still owns every
            // generated cache object, including that terminal operation's .part sibling.
            runCatching { operation.removeOutputs() }
        }
        threadImageCompressionOperations.clear()
    }

    /**
     * Page close and renderer teardown invalidate every in-flight diagnostics request before the
     * WebView can be reused.  The uploader call is cancelled first, then the shared ledger is
     * invalidated so a queued progress/done callback cannot create a stale reference.
     */
    private fun cancelFeedbackDiagnosticsUploads() {
        feedbackDiagnosticsUploads.values.toList().forEach { operation ->
            feedbackDiagnosticsLifecycle.cancel(operation.requestId, operation.binding)
            operation.uploader.cancel()
            operation.job?.cancel()
            operation.authMonitorJob?.cancel()
        }
        feedbackDiagnosticsUploads.clear()
    }

    private fun compressThreadImage(params: String?, callback: RaftBridgeCallback?) {
        if (callback == null || threadImageCompressionDestroyed.get()) return
        val request = runCatching { JSONObject(params ?: "{}") }.getOrNull()
        val requestId = request?.optString("requestId")?.trim().orEmpty()
        val fileName = request?.optString("fileName")?.trim().orEmpty()
        val mimeType = normalizedThreadImageMimeType(request?.optString("mimeType").orEmpty())
        val fileRef = request?.optString("fileRef")?.trim().orEmpty()
        // Keep the bridge dispatch path free of filesystem probes.  In particular, canonicalPath,
        // isFile and length can block on a provider-backed cache; perform all source admission on
        // the worker after the request has been reserved in the operation map.
        val validRequest =
                request != null &&
                        requestId.isNotBlank() &&
                        requestId.length <= THREAD_IMAGE_COMPRESSION_MAX_REQUEST_ID_LENGTH &&
                        requestId.none(Char::isISOControl) &&
                        fileName.isNotBlank() &&
                        fileName.length <= THREAD_IMAGE_COMPRESSION_MAX_FILE_NAME_LENGTH &&
                        fileName.none { it == '/' || it == '\\' || it.isISOControl() } &&
                        mimeType.isNotBlank() &&
                        mimeType.startsWith("image/")
        if (!validRequest) {
            deliverThreadImageCompressionFailure(callback)
            return
        }
        val outputRoot = File(appContext.cacheDir, THREAD_IMAGE_COMPRESSION_CACHE_DIR_NAME)
        val outputFile =
                File(outputRoot, "composer-image-${UUID.randomUUID()}.jpg")
        val operation = ThreadImageCompressionOperation(requestId, callback, outputFile)
        if (threadImageCompressionOperations.putIfAbsent(requestId, operation) != null) {
            deliverThreadImageCompressionFailure(callback)
            return
        }
        RaftThreadAdapter.execute("thread-image-compress") {
            var successful = false
            try {
                if (operation.isCancelled()) throw ThreadImageCompressionCancelledException()
                val sourceRoots = listOfNotNull(appContext.cacheDir, appContext.externalCacheDir)
                val sourceFile = parseThreadImageCompressionSource(fileRef, sourceRoots)
                if (sourceFile == null || !isThreadImageCompressionInput(fileName, mimeType, sourceFile)) {
                    throw ThreadAttachmentImageCompressionException("Unable to decode image attachment")
                }
                val canonicalRoot = outputRoot.canonicalFile
                if (!canonicalRoot.exists() && !canonicalRoot.mkdirs()) {
                    throw ThreadAttachmentImageCompressionException("Attachment cache unavailable")
                }
                if (!canonicalRoot.isDirectory || !threadImageCompressionPathInside(canonicalRoot, outputFile)) {
                    throw ThreadAttachmentImageCompressionException("Attachment cache unavailable")
                }
                compressThreadImageFile(sourceFile, outputFile, operation::isCancelled)
                if (operation.isCancelled()) throw ThreadImageCompressionCancelledException()
                val outputRef = Uri.fromFile(outputFile).toString()
                val file =
                        JSONObject()
                                .put("fileRef", outputRef)
                                .put("fileName", threadImageCompressionFileName(fileName))
                                .put("mimeType", "image/jpeg")
                                .put("previewUri", outputRef)
                                .put("sizeBytes", outputFile.length())
                                .put("source", THREAD_IMAGE_COMPRESSION_SOURCE)
                val bodyText = JSONObject().put("files", JSONArray().put(file)).toString()
                successful = true
                finishThreadImageCompression(operation, mapOf("code" to 200, "bodyText" to bodyText))
            } catch (_: ThreadImageCompressionCancelledException) {
                cancelThreadImageCompression(operation)
            } catch (_: Throwable) {
                finishThreadImageCompression(operation, threadImageCompressionFailurePayload())
            } finally {
                if (!successful || operation.isCancelled()) {
                    runCatching { operation.removeOutputs() }
                }
                if (operation.isCancelled()) {
                    threadImageCompressionOperations.remove(requestId, operation)
                }
            }
        }
    }

    private fun cancelCompressThreadImage(params: String?) {
        val requestId = runCatching { JSONObject(params ?: "{}").optString("requestId") }
                .getOrNull()
                ?.trim()
                .orEmpty()
        if (requestId.isBlank()) return
        threadImageCompressionOperations[requestId]?.let(::cancelThreadImageCompression)
    }

    private fun cancelThreadImageCompression(operation: ThreadImageCompressionOperation) {
        val cancelled = synchronized(operation) {
            operation.state.compareAndSet(
                    ThreadImageCompressionOperation.ACTIVE,
                    ThreadImageCompressionOperation.CANCELLED
            ) ||
                    operation.state.compareAndSet(
                            ThreadImageCompressionOperation.PENDING,
                            ThreadImageCompressionOperation.CANCELLED
                    )
        }
        if (cancelled) {
            runCatching { operation.removeOutputs() }
            threadImageCompressionOperations.remove(operation.requestId, operation)
        }
    }

    private fun finishThreadImageCompression(
            operation: ThreadImageCompressionOperation,
            payload: Map<String, Any>
    ) {
        if (threadImageCompressionDestroyed.get() ||
                        threadImageCompressionOperations[operation.requestId] !== operation
        ) {
            cancelThreadImageCompression(operation)
            runCatching { operation.removeOutputs() }
            return
        }
        val pending = synchronized(operation) {
            operation.state.compareAndSet(
                    ThreadImageCompressionOperation.ACTIVE,
                    ThreadImageCompressionOperation.PENDING
            )
        }
        if (!pending) {
            runCatching { operation.outputFile.delete() }
            return
        }
        if (!threadImageCompressionMainHandler.post {
            var callbackFailed = false
            var removeOutput = false
            synchronized(operation) {
                if (threadImageCompressionDestroyed.get() ||
                                threadImageCompressionOperations[operation.requestId] !== operation ||
                                !operation.state.compareAndSet(
                                ThreadImageCompressionOperation.PENDING,
                                ThreadImageCompressionOperation.DELIVERED
                        )
                ) {
                    removeOutput = true
                } else if (threadImageCompressionDestroyed.get()) {
                    operation.state.compareAndSet(
                            ThreadImageCompressionOperation.DELIVERED,
                            ThreadImageCompressionOperation.CANCELLED
                    )
                    removeOutput = true
                } else {
                    // Hold the operation monitor across the final lifecycle check and callback.
                    // cancel/onDestroy use the same monitor, so they cannot force-cancel between
                    // this check and callback invocation and leave an unowned JPEG behind.
                    try {
                        operation.callback.invoke(payload)
                    } catch (_: Throwable) {
                        callbackFailed = true
                        operation.state.compareAndSet(
                                ThreadImageCompressionOperation.DELIVERED,
                                ThreadImageCompressionOperation.CANCELLED
                        )
                        removeOutput = true
                    }
                }
            }
            if (removeOutput || callbackFailed) {
                runCatching { operation.removeOutputs() }
            }
            threadImageCompressionOperations.remove(operation.requestId, operation)
        }) {
            cancelThreadImageCompression(operation)
        }
    }

    private fun deliverThreadImageCompressionFailure(callback: RaftBridgeCallback) {
        if (threadImageCompressionDestroyed.get()) return
        if (!threadImageCompressionMainHandler.post {
            if (!threadImageCompressionDestroyed.get()) {
                runCatching { callback.invoke(threadImageCompressionFailurePayload()) }
            }
        }) return
    }

    private data class ThreadImageCompressionOperation(
            val requestId: String,
            val callback: RaftBridgeCallback,
            val outputFile: File,
            val state: AtomicInteger = AtomicInteger(ACTIVE)
    ) {
        val partFile: File
            get() = File(outputFile.path + ".part")

        fun removeOutputs() {
            runCatching { partFile.delete() }
            runCatching { outputFile.delete() }
        }

        fun isCancelled(): Boolean = state.get() == CANCELLED

        companion object {
            const val ACTIVE = 0
            const val PENDING = 1
            const val DELIVERED = 2
            const val CANCELLED = 3
        }
    }

    private fun reportRealtime(params: String?) {
        val request = JSONObject(params ?: "{}")
        when (request.optString("action")) {
            "reconcile" -> {
                val serverIds = buildSet {
                    val values = request.optJSONArray("serverIds")
                    if (values != null) {
                        for (index in 0 until values.length()) {
                            values.optString(index).trim().takeIf(String::isNotEmpty)?.let(::add)
                        }
                    }
                }
                (activity as? RaftHostActivity)?.requestRealtimeReconcile(
                    serverIds = serverIds,
                    accessToken = request.optString("accessToken"),
                    environmentId = request.optString("environmentId"),
                    socketUrl = request.optString("socketUrl"),
                    forceReconnect = request.optBoolean("forceReconnect", false),
                    disconnectReason =
                        request.optString("disconnectReason")
                            .ifBlank { GeneratedRealtimeContract.DisconnectReason.AuthInvalid },
                    witness =
                        RealtimeConnectionWitnessToken(
                            scopeLeaseId = request.optString("authorityScopeLeaseId"),
                            principalId = request.optString("authorityPrincipalId"),
                            authGeneration = request.optLong("authorityAuthGeneration", 0L),
                            connectionFamilyId = request.optString("authorityConnectionFamilyId"),
                        ),
                    multiSession = request.optBoolean("multiSession", false),
                )
            }
            "connect" ->
                    (activity as? RaftHostActivity)?.requestRealtimeConnect(
                            serverId = request.optString("serverId"),
                            accessToken = request.optString("accessToken"),
                            shellInstanceId = request.optString("shellInstanceId"),
                            lastSeq = request.optLong("lastSeq", 0L),
                            forceReconnect = request.optBoolean("forceReconnect", false),
                            witness =
                                RealtimeConnectionWitnessToken(
                                    scopeLeaseId = request.optString("authorityScopeLeaseId"),
                                    principalId = request.optString("authorityPrincipalId"),
                                    authGeneration = request.optLong("authorityAuthGeneration", 0L),
                                    connectionFamilyId = request.optString("authorityConnectionFamilyId"),
                                )
                    )
            "cursorAdvance" ->
                    (activity as? RaftHostActivity)?.requestRealtimeCursorAdvance(
                            serverId = request.optString("serverId"),
                            appliedSeq = request.optLong("appliedSeq", 0L),
                            witness =
                                RealtimeConnectionWitnessToken(
                                    scopeLeaseId = request.optString("authorityScopeLeaseId"),
                                    principalId = request.optString("authorityPrincipalId"),
                                    authGeneration = request.optLong("authorityAuthGeneration", 0L),
                                    connectionFamilyId = request.optString("authorityConnectionFamilyId"),
                                )
                    )
            "disconnect" ->
                    (activity as? RaftHostActivity)?.requestRealtimeDisconnect(
                            reason = request.optString("reason").ifBlank { "shared_disconnect" },
                            serverId = request.optString("serverId"),
                            shellInstanceId = request.optString("shellInstanceId"),
                            explicitClose = request.optBoolean("explicitClose", false)
                    )
        }
    }

    private fun performanceScene(params: String?) {
        val request = JSONObject(params ?: "{}")
        val sceneName = request.optString("sceneName").trim()
        if (sceneName.isBlank()) return
        (activity as? RaftHostActivity)?.updatePerformanceScene(
                action = request.optString("action").ifBlank { "enter" },
                sceneName = sceneName
        )
    }

    private fun performanceMarker(params: String?) {
        val request = JSONObject(params ?: "{}")
        val routeName = request.optString("routeName").trim()
        val phase = request.optString("phase").trim()
        if (routeName.isBlank() && phase.isBlank()) return
        val container =
                (activity as? RaftHostActivity)
                        ?.hostContentContainer()
                        ?: return
        val durationMs =
                if (request.has("durationMs")) {
                    request.optLong("durationMs").takeIf { it >= 0L }
                } else {
                    null
                }
        val metadata = request.optJSONObject("metadata")
        RaftPerformanceDiagnostics.recordMarker(
                view = container,
                routeName = routeName,
                phase = phase,
                event = request.optString("event").trim(),
                sceneId = request.optString("sceneId").trim(),
                durationMs = durationMs,
                metadata = metadata.toStableLogText(),
                performanceMetadata = metadata.toStableStringMap()
        )
    }

    private fun kuiklyPerformanceSnapshot(params: String?) {
        RaftAndroidLocalDiagnostics.reportKuiklySnapshot(JSONObject(params ?: "{}"))
    }

    /**
     * The bridge `toast`: shared's `BridgeModule.toast` and the wire capabilities send it only
     * when no Compose window is in the foreground (`RaftCmpToasts.post` failed: the app in the
     * background, before the first frame), so it stays the system toast.
     */
    private fun toast(params: String?): Any? {
        val content = JSONObject(params ?: "{}").optString("content")
        if (content.isNotBlank()) {
            Toast.makeText(appContext, content, Toast.LENGTH_SHORT).show()
        }
        return null
    }

    private fun syncDesktopShortcuts(params: String?) {
        val request = runCatching { JSONObject(params ?: "{}") }.getOrNull() ?: return
        val rawShortcuts = request.optString("shortcuts")
        val shortcuts = RaftDesktopShortcutContract.deserializeList(rawShortcuts)
        AndroidDynamicShortcutCoordinator.updatePinnedShortcuts(appContext, shortcuts)
    }

    private fun copyToPasteboard(params: String?) {
        val content = JSONObject(params ?: "{}").optString("content")
        if (content.isBlank()) return
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Raft", content))
    }

    private fun exportThreadShareImage(params: String?, callback: RaftBridgeCallback?) {
        val hostActivity = activity?.takeIf { it is RaftHostActivity }
        if (hostActivity == null) {
            callback?.invoke(mapOf("status" to "failed", "message" to "Image export unavailable"))
            return
        }
        val request = JSONObject(params ?: "{}")
        hostActivity.runOnUiThread {
            captureThreadShareImage(hostActivity, request) { result -> callback?.invoke(result) }
        }
    }

    private fun probeThreadViewportPixels(params: String?, callback: RaftBridgeCallback?) {
        val hostActivity = activity?.takeIf { it is RaftHostActivity }
        if (hostActivity == null) {
            callback?.invoke(mapOf("status" to "failed", "message" to "Thread pixel probe unavailable"))
            return
        }
        val request =
                runCatching { JSONObject(params ?: "{}") }
                        .getOrElse {
                            callback?.invoke(mapOf("status" to "failed", "message" to "Invalid pixel probe request"))
                            return
                        }
        val generation = request.optLong("generation")
        val callbackDelivered = AtomicBoolean(false)
        fun deliver(payload: Map<String, Any?>) {
            if (callbackDelivered.compareAndSet(false, true)) {
                callback?.invoke(payload + ("generation" to generation))
            }
        }
        runCatching {
            hostActivity.runOnUiThread {
            val container =
                    (hostActivity as RaftHostActivity).hostContentContainer()
                            ?: run {
                                deliver(mapOf("status" to "failed", "message" to "Thread view unavailable"))
                                return@runOnUiThread
                            }
            if (container.width <= 0 || container.height <= 0) {
                deliver(mapOf("status" to "failed", "message" to "Thread view is not ready"))
                return@runOnUiThread
            }
            val left = request.optDouble("x", 0.0).roundToInt().coerceIn(0, container.width - 1)
            val top = request.optDouble("y", 0.0).roundToInt().coerceIn(0, container.height - 1)
            val width =
                    request.optDouble("width", 0.0).roundToInt()
                            .coerceAtLeast(1)
                            .coerceAtMost(container.width - left)
            val height =
                    request.optDouble("height", 0.0).roundToInt()
                            .coerceAtLeast(1)
                            .coerceAtMost(container.height - top)
            val bitmap =
                    runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
                            .getOrElse {
                                deliver(mapOf("status" to "failed", "message" to "Unable to allocate pixel probe"))
                                return@runOnUiThread
                            }
            val handler = Handler(Looper.getMainLooper())
            val nativeCompleted = AtomicBoolean(false)
            val bitmapRecycled = AtomicBoolean(false)
            fun recycleProbeBitmap() {
                if (bitmapRecycled.compareAndSet(false, true) && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
            val timeout =
                    Runnable {
                        if (nativeCompleted.compareAndSet(false, true)) {
                            deliver(mapOf("status" to "timeout", "message" to "PixelCopy callback timed out"))
                        }
                    }
            handler.postDelayed(timeout, 2_000L)
            fun finish(payload: Map<String, Any?>) {
                if (!nativeCompleted.compareAndSet(false, true)) return
                handler.removeCallbacks(timeout)
                recycleProbeBitmap()
                deliver(payload)
            }
            val complete: (Int) -> Unit = complete@{ pixelCopyResult ->
                if (nativeCompleted.get()) {
                    // A timeout already returned an infra receipt. PixelCopy is
                    // now finished, so its bitmap can be released without
                    // analyzing or publishing stale pixels.
                    recycleProbeBitmap()
                    return@complete
                }
                if (pixelCopyResult != PixelCopy.SUCCESS) {
                    finish(
                            mapOf(
                                    "status" to "failed",
                                    "pixelCopyResult" to pixelCopyResult
                            )
                    )
                } else {
                    // Capture view hierarchy stats synchronously on the UI thread, then offload
                    // pixel sampling to Dispatchers.Default so we never run ~216k JNI pixel reads
                    // on the main looper (#proj-mobile:#460).
                    val hierarchyStats =
                        runCatching { snapshotThreadViewportHierarchy(container) }
                            .getOrElse {
                                finish(mapOf("status" to "failed", "message" to "Unable to inspect thread view"))
                                return@complete
                            }
                    if (!nativeCompleted.compareAndSet(false, true)) {
                        recycleProbeBitmap()
                        return@complete
                    }
                    handler.removeCallbacks(timeout)
                    val scope =
                        (hostActivity as? ComponentActivity)?.lifecycleScope
                            ?: CoroutineScope(Dispatchers.Default)
                    val analysisJob =
                        scope.launch(Dispatchers.Default) {
                            val analyzed =
                                try {
                                    analyzeThreadViewportPixels(
                                        bitmap = bitmap,
                                        hierarchyStats = hierarchyStats,
                                        generation = generation,
                                        pixelCopyResult = pixelCopyResult,
                                    )
                                } catch (_: Throwable) {
                                    mapOf("status" to "failed", "message" to "Unable to analyze pixel probe")
                                } finally {
                                    recycleProbeBitmap()
                                }
                            handler.post { deliver(analyzed) }
                        }
                    // Handles both already-cancelled scopes and cancellation while queued before body entry.
                    analysisJob.invokeOnCompletion { cause ->
                        if (cause != null) {
                            recycleProbeBitmap()
                            handler.post { deliver(mapOf("status" to "failed", "message" to "Thread view is not ready")) }
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val locationInWindow = IntArray(2)
                container.getLocationInWindow(locationInWindow)
                val sourceRect =
                        Rect(
                                locationInWindow[0] + left,
                                locationInWindow[1] + top,
                                locationInWindow[0] + left + width,
                                locationInWindow[1] + top + height
                        )
                container.postOnAnimation {
                    container.postOnAnimation secondFrame@{
                        if (nativeCompleted.get()) {
                            recycleProbeBitmap()
                            return@secondFrame
                        }
                        if (hostActivity.isFinishing || hostActivity.isDestroyed) {
                            finish(mapOf("status" to "failed", "message" to "Thread view is not ready"))
                            return@secondFrame
                        }
                        runCatching {
                            PixelCopy.request(
                                    hostActivity.window,
                                    sourceRect,
                                    bitmap,
                                    complete,
                                    handler
                            )
                        }.onFailure {
                            finish(mapOf("status" to "failed", "message" to "PixelCopy request failed"))
                        }
                    }
                }
            } else {
                runCatching {
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.WHITE)
                    canvas.translate(-left.toFloat(), -top.toFloat())
                    container.draw(canvas)
                }.onSuccess {
                    complete(PixelCopy.SUCCESS)
                }.onFailure {
                    finish(mapOf("status" to "failed", "message" to "Unable to draw pixel probe"))
                }
            }
            }
        }.onFailure {
            deliver(mapOf("status" to "failed", "message" to "Unable to schedule pixel probe"))
        }
    }

    private data class ThreadViewportHierarchyStats(
        val descendants: Int,
        val visibleDescendants: Int,
        val attachedDescendants: Int,
        val layoutRequestedDescendants: Int,
        val rootChild: String,
    )

    private fun snapshotThreadViewportHierarchy(container: ViewGroup): ThreadViewportHierarchyStats {
        var descendants = 0
        var visibleDescendants = 0
        var attachedDescendants = 0
        var layoutRequestedDescendants = 0
        val pending = ArrayDeque<View>()
        for (index in 0 until container.childCount) pending.add(container.getChildAt(index))
        while (pending.isNotEmpty()) {
            val view = pending.removeFirst()
            descendants += 1
            if (view.visibility == View.VISIBLE && view.alpha > 0f) visibleDescendants += 1
            if (view.isAttachedToWindow) attachedDescendants += 1
            if (view.isLayoutRequested) layoutRequestedDescendants += 1
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) pending.add(view.getChildAt(index))
            }
        }
        return ThreadViewportHierarchyStats(
            descendants = descendants,
            visibleDescendants = visibleDescendants,
            attachedDescendants = attachedDescendants,
            layoutRequestedDescendants = layoutRequestedDescendants,
            rootChild = container.getChildAt(0)?.javaClass?.name.orEmpty(),
        )
    }

    private fun analyzeThreadViewportPixels(
        bitmap: Bitmap,
        hierarchyStats: ThreadViewportHierarchyStats,
        generation: Long,
        pixelCopyResult: Int
    ): Map<String, Any> {
        var sampleCount = 0
        var nonWhiteCount = 0
        var darkCount = 0
        val sampleStep = 4
        val bitmapWidth = bitmap.width
        val bitmapHeight = bitmap.height
        val rowPixels = IntArray(bitmapWidth)
        var y = 0
        while (y < bitmapHeight) {
            bitmap.getPixels(rowPixels, 0, bitmapWidth, 0, y, bitmapWidth, 1)
            var x = 0
            while (x < bitmapWidth) {
                val pixel = rowPixels[x]
                val red = Color.red(pixel)
                val green = Color.green(pixel)
                val blue = Color.blue(pixel)
                sampleCount += 1
                if (red < 248 || green < 248 || blue < 248) nonWhiteCount += 1
                if (red <= 64 && green <= 64 && blue <= 64) darkCount += 1
                x += sampleStep
            }
            y += sampleStep
        }
        val whiteCount = (sampleCount - nonWhiteCount).coerceAtLeast(0)
        return mapOf(
                "status" to "ok",
                "generation" to generation,
                "pixelCopyResult" to pixelCopyResult,
                "sampleCount" to sampleCount,
                "nonWhiteCount" to nonWhiteCount,
                "darkCount" to darkCount,
                "whitePermille" to if (sampleCount > 0) whiteCount * 1000 / sampleCount else 1000,
                "descendants" to hierarchyStats.descendants,
                "visibleDescendants" to hierarchyStats.visibleDescendants,
                "attachedDescendants" to hierarchyStats.attachedDescendants,
                "layoutRequestedDescendants" to hierarchyStats.layoutRequestedDescendants,
                "rootChild" to hierarchyStats.rootChild,
        )
    }

    private fun captureThreadShareImage(
        hostActivity: Activity,
        request: JSONObject,
        onResult: (Map<String, Any>) -> Unit
    ) {
        val container =
                (hostActivity as RaftHostActivity).hostContentContainer()
                        ?: run {
                            onResult(mapOf("status" to "failed", "message" to "Thread view unavailable"))
                            return
                        }
        if (container.width <= 0 || container.height <= 0) {
            onResult(mapOf("status" to "failed", "message" to "Thread view is not ready"))
            return
        }
        val fragmentGroups = threadShareFragmentGroups(request.optString("fragments"))
        if (fragmentGroups.isNotEmpty()) {
            stitchAndSaveThreadShareFragmentsAsync(hostActivity, fragmentGroups, onResult)
            return
        }
        val requestedX = request.optDouble("x", 0.0).roundToInt()
        val requestedY = request.optDouble("y", 0.0).roundToInt()
        val requestedWidth = request.optDouble("width", 0.0).roundToInt()
        val requestedHeight = request.optDouble("height", 0.0).roundToInt()
        val left = requestedX.coerceIn(0, container.width - 1)
        val top = requestedY.coerceIn(0, container.height - 1)
        val width =
                if (requestedWidth > 0) {
                    requestedWidth.coerceAtMost(container.width - left)
                } else {
                    container.width - left
                }.coerceAtLeast(1)
        val height =
                if (requestedHeight > 0) {
                    requestedHeight.coerceAtMost(container.height - top)
                } else {
                    container.height - top
                }.coerceAtLeast(1)
        val bitmap =
                runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
                        .getOrElse {
                            onResult(mapOf("status" to "failed", "message" to "Unable to capture image"))
                            return
                        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val locationInWindow = IntArray(2)
            container.getLocationInWindow(locationInWindow)
            val sourceRect =
                    Rect(
                            locationInWindow[0] + left,
                            locationInWindow[1] + top,
                            locationInWindow[0] + left + width,
                            locationInWindow[1] + top + height
                    )
            // Kuikly can publish the new LazyColumn placement before the
            // corresponding Surface pixels are presented. PixelCopy issued in
            // that window captures the preceding row even though
            // onGloballyPositioned already reports the selected row's bounds.
            // Cross two Android presentation frames at the platform boundary;
            // a coroutine delay in common code does not establish this Surface
            // ordering guarantee.
            container.postOnAnimation {
                container.postOnAnimation {
                    if (hostActivity.isFinishing || hostActivity.isDestroyed) {
                        bitmap.recycle()
                        onResult(mapOf("status" to "failed", "message" to "Thread view is not ready"))
                        return@postOnAnimation
                    }
                    runCatching {
                        PixelCopy.request(
                                hostActivity.window,
                                sourceRect,
                                bitmap,
                                { copyResult ->
                                    if (copyResult == PixelCopy.SUCCESS) {
                                        saveThreadShareBitmapAsync(
                                                hostActivity = hostActivity,
                                                bitmap = bitmap,
                                                frame = request.optBoolean("frame", true),
                                                onResult = onResult
                                        )
                                    } else {
                                        bitmap.recycle()
                                        onResult(
                                                mapOf(
                                                        "status" to "failed",
                                                        "message" to "Unable to capture image",
                                                        "pixelCopyResult" to copyResult
                                                )
                                        )
                                    }
                                },
                                Handler(Looper.getMainLooper())
                        )
                    }.onFailure {
                        bitmap.recycle()
                        onResult(mapOf("status" to "failed", "message" to "Unable to capture image"))
                    }
                }
            }
            return
        }
        runCatching {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            canvas.translate(-left.toFloat(), -top.toFloat())
            container.draw(canvas)
        }.onSuccess {
            saveThreadShareBitmapAsync(
                    hostActivity = hostActivity,
                    bitmap = bitmap,
                    frame = request.optBoolean("frame", true),
                    onResult = onResult
            )
        }.onFailure {
            bitmap.recycle()
            onResult(mapOf("status" to "failed", "message" to "Unable to capture image"))
        }
    }

    /**
     * Decodes and stacks capture slices off the main thread, frames the message rows on the main
     * thread (`renderThreadShareImageBitmap` uses Compose `TextMeasurer` / CMP-10613), then writes
     * the PNG and cleans expired cache files off the main thread.
     */
    private fun stitchAndSaveThreadShareFragmentsAsync(
            hostActivity: Activity,
            fragmentGroups: List<List<String>>,
            onResult: (Map<String, Any>) -> Unit
    ) {
        val scope = (hostActivity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
        if (!scope.isActive) {
            onResult(mapOf("status" to "failed", "message" to "Thread view is not ready"))
            return
        }
        scope.launch {
            var decodedRows: List<Bitmap>? = null
            var framedBitmap: Bitmap? = null
            try {
                withContext(Dispatchers.IO) {
                    decodedRows = decodeAndStitchThreadShareRows(fragmentGroups)
                }
                val rows = decodedRows
                if (rows == null) {
                    onResult(mapOf("status" to "failed", "message" to "Unable to capture image"))
                    return@launch
                }
                framedBitmap =
                        try {
                            runCatching { renderThreadShareImageBitmap(appContext, rows) }.getOrNull()
                        } finally {
                            rows.forEach { if (!it.isRecycled) it.recycle() }
                            decodedRows = null
                        }
                val exportBitmap = framedBitmap
                if (exportBitmap == null) {
                    onResult(mapOf("status" to "failed", "message" to "Unable to frame image"))
                    return@launch
                }
                val result =
                        withContext(Dispatchers.IO) {
                            writeThreadShareBitmap(exportBitmap, shareImage = true)
                        }
                framedBitmap = null
                onResult(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                onResult(mapOf("status" to "failed", "message" to "Unable to write image"))
            } finally {
                decodedRows?.forEach { if (!it.isRecycled) it.recycle() }
                framedBitmap?.let { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    /**
     * One bitmap per selected message, its capture slices stacked in order; the share image frames
     * each message on its own (see renderThreadShareImageBitmap). Runs on `Dispatchers.IO`.
     */
    private fun decodeAndStitchThreadShareRows(fragmentGroups: List<List<String>>): List<Bitmap>? {
        val rows = mutableListOf<Bitmap>()
        fun recycleRows() = rows.forEach { if (!it.isRecycled) it.recycle() }
        for (group in fragmentGroups) {
            val fragments = mutableListOf<Bitmap>()
            for (path in group) {
                val fragment = runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
                if (fragment == null) {
                    fragments.forEach { if (!it.isRecycled) it.recycle() }
                    recycleRows()
                    return null
                }
                fragments += fragment
            }
            val row =
                    if (fragments.size == 1) {
                        fragments.single()
                    } else {
                        val width = fragments.maxOf { it.width }.coerceAtLeast(1)
                        val height = fragments.sumOf { it.height }.coerceAtLeast(1)
                        runCatching {
                            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { output ->
                                val canvas = Canvas(output)
                                var top = 0f
                                fragments.forEach { fragment ->
                                    canvas.drawBitmap(fragment, 0f, top, null)
                                    top += fragment.height
                                }
                            }
                        }.also { fragments.forEach { if (!it.isRecycled) it.recycle() } }
                                .getOrElse {
                                    recycleRows()
                                    return null
                                }
                    }
            rows += row
        }
        return rows.takeIf { it.isNotEmpty() }
    }

    /**
     * Frames [bitmap] on the main thread when [frame] is true (`renderThreadShareImageBitmap` uses
     * Compose `TextMeasurer` / CMP-10613), then encodes PNG-100 and writes to disk on
     * `Dispatchers.IO`. Always recycles [bitmap] and any intermediate framed bitmap.
     */
    private fun saveThreadShareBitmapAsync(
            hostActivity: Activity,
            bitmap: Bitmap,
            frame: Boolean,
            onResult: (Map<String, Any>) -> Unit
    ) {
        val exportBitmap =
                if (frame) {
                    // One capture of the whole selection: it is the share image's only row.
                    val framed =
                            try {
                                runCatching { renderThreadShareImageBitmap(appContext, listOf(bitmap)) }.getOrNull()
                            } finally {
                                if (!bitmap.isRecycled) bitmap.recycle()
                            }
                    if (framed == null) {
                        onResult(mapOf("status" to "failed", "message" to "Unable to frame image"))
                        return
                    }
                    framed
                } else {
                    bitmap
                }
        val scope = (hostActivity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
        if (!scope.isActive) {
            if (!exportBitmap.isRecycled) exportBitmap.recycle()
            onResult(mapOf("status" to "failed", "message" to "Thread view is not ready"))
            return
        }
        scope.launch {
            try {
                val result =
                        withContext(Dispatchers.IO) {
                            writeThreadShareBitmap(exportBitmap, shareImage = frame)
                        }
                onResult(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                onResult(mapOf("status" to "failed", "message" to "Unable to write image"))
            } finally {
                if (!exportBitmap.isRecycled) exportBitmap.recycle()
            }
        }
    }

    /** Writes [exportBitmap] (recycled) to the share cache: a capture slice, or the [shareImage] itself. */
    private fun writeThreadShareBitmap(exportBitmap: Bitmap, shareImage: Boolean): Map<String, Any> {
        val exportWidth = exportBitmap.width
        val exportHeight = exportBitmap.height
        val file: File
        val saved: Boolean
        try {
            val exportDir = threadShareImageCacheDir()
            if (!exportDir.exists() && !exportDir.mkdirs()) {
                return mapOf("status" to "failed", "message" to "Storage unavailable")
            }
            if (shareImage) {
                cleanupThreadShareImageCache(exportDir)
            }
            file = File(exportDir, "raft-message-share-${System.currentTimeMillis()}-${System.nanoTime()}.png")
            saved =
                    runCatching {
                        file.outputStream().use { output ->
                            exportBitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                        }
                    }.getOrDefault(false)
        } finally {
            if (!exportBitmap.isRecycled) exportBitmap.recycle()
        }
        if (!saved || !file.exists() || file.length() <= 0L) {
            return mapOf("status" to "failed", "message" to "Unable to write image")
        }
        val uri =
                runCatching {
                    FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
                }.getOrElse {
                    return mapOf("status" to "failed", "message" to "Unable to expose image")
                }
        return mapOf(
                "status" to "ok",
                "uri" to uri.toString(),
                "path" to file.absolutePath,
                "fileName" to file.name,
                "mimeType" to "image/png",
                "width" to exportWidth,
                "height" to exportHeight
        )
    }

    private fun saveThreadShareImage(params: String?, callback: RaftBridgeCallback?) {
        RaftThreadAdapter.execute("thread-share-image-save") {
            val request = JSONObject(params ?: "{}")
            callback?.invoke(saveThreadShareImageFile(request))
        }
    }

    private fun saveThreadShareImageFile(request: JSONObject): Map<String, Any> {
        val source = File(request.optString("path"))
        if (!source.exists() || source.length() <= 0L) {
            return mapOf("status" to "failed", "message" to "Image file unavailable")
        }
        val displayName = "raft-message-share-${System.currentTimeMillis()}.png"
        val resolver = appContext.contentResolver
        val values =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Raft")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                }
        val uri =
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                        ?: return mapOf("status" to "failed", "message" to "Unable to save image")
        val copied =
                runCatching {
                    resolver.openOutputStream(uri)?.use { output ->
                        FileInputStream(source).use { input -> input.copyTo(output) }
                    } != null
                }.getOrDefault(false)
        if (!copied) {
            runCatching { resolver.delete(uri, null, null) }
            return mapOf("status" to "failed", "message" to "Unable to save image")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return mapOf(
                "status" to "ok",
                "uri" to uri.toString(),
                "message" to "Image saved to Pictures/Raft"
        )
    }

    private fun threadShareImageCacheDir(): File = File(appContext.cacheDir, THREAD_SHARE_IMAGE_CACHE_DIR_NAME)

    private fun cleanupThreadShareImageCache(cacheDir: File) {
        val now = System.currentTimeMillis()
        cacheDir.listFiles()
                ?.filter { file -> now - file.lastModified() > THREAD_SHARE_IMAGE_CACHE_MAX_AGE_MS }
                ?.forEach { file -> runCatching { file.delete() } }
    }

    /**
     * Legacy bridge support is intentionally terminal-only. Mounted production transport and
     * inspection use RaftAvatarMountedNativeProviderRegistry directly; reviving the old
     * inspect/await/finalize actions here would create a second downloader/byte authority.
     */
    private fun avatarCacheCapability(params: String?, callback: RaftBridgeCallback?) {
        val request = runCatching { JSONObject(params ?: "{}") }.getOrNull()
        val action = request?.optString("action").orEmpty()
        val controller = RaftAndroidAvatarCacheProcess.currentOrNull()
        if (request?.optString("protocol") != "slock_avatar_cache_v1" ||
                controller == null ||
                !isRaftAvatarLegacyTerminalBridgeAction(action)
        ) {
            callback?.invoke(mapOf("status" to "unsupported"))
            return
        }
        val nativePartitionKey = request.optString("nativePartitionKey")
        val nativeSubjectKey = request.optString("nativeSubjectKey")
        if (!nativePartitionKey.matches(RaftAndroidAvatarOpaqueComponentPattern) ||
                (action == "retireSubject" &&
                        !nativeSubjectKey.matches(RaftAndroidAvatarOpaqueComponentPattern))
        ) {
            callback?.invoke(mapOf("status" to "error", "code" to "avatar_cache_key_invalid"))
            return
        }
        CoroutineScope(Dispatchers.IO).launch {
            val result =
                    if (action == "retireOwner") {
                        controller.retireOwner(nativePartitionKey)
                    } else {
                        controller.retireLegacySubject(nativePartitionKey, nativeSubjectKey)
                    }
            val managedBytes = controller.managedBytes()
            val response =
                    if (result == build.raft.app.data.RaftAvatarNativeOperationResult.Accepted &&
                            managedBytes != null
                    ) {
                        mapOf(
                                "status" to "ok",
                                "managedSet" to "typed_avatar_only",
                                "managedIndex" to "opaque_partition_subject_bytes_v1",
                                "budgetScope" to "avatar_only",
                                "indexedRetirement" to true,
                                "managedBytes" to managedBytes.toString()
                        )
                    } else {
                        mapOf(
                                "status" to "error",
                                "code" to
                                        when (result) {
                                            build.raft.app.data.RaftAvatarNativeOperationResult.Stale ->
                                                "avatar_cache_stale"
                                            build.raft.app.data.RaftAvatarNativeOperationResult.AdmissionClosed ->
                                                "avatar_cache_admission_closed"
                                            build.raft.app.data.RaftAvatarNativeOperationResult.ExpectedIdentityMismatch ->
                                                "avatar_cache_identity_mismatch"
                                            build.raft.app.data.RaftAvatarNativeOperationResult.BusyCleanup ->
                                                "avatar_cache_cleanup_pending"
                                            build.raft.app.data.RaftAvatarNativeOperationResult.StorageFailure ->
                                                "avatar_cache_storage_failure"
                                            build.raft.app.data.RaftAvatarNativeOperationResult.Unsupported ->
                                                "avatar_cache_unsupported"
                                            build.raft.app.data.RaftAvatarNativeOperationResult.Accepted ->
                                                "avatar_cache_managed_bytes_unavailable"
                                        }
                        )
                    }
            callback?.invoke(response)
        }
    }

    private fun settingsCapability(params: String?, callback: RaftBridgeCallback?) {
        val request = JSONObject(params ?: "{}")
        val action = request.optString("action")
        if (!BuildConfig.HANDS_APK_UPDATE_ENABLED &&
            action in setOf("handsDownloadProgress", "handsUpdateCheck", "handsUpdateStatus", "handsUpdateInstall")
        ) {
            val controller = playUpdateController?.invoke()
            if (action == "handsDownloadProgress") {
                val token = request.optString("token")
                val progress = controller?.readProgress(token)
                callback?.invoke(progress ?: mapOf("status" to "unavailable"))
                return
            }
            if (controller == null) {
                callback?.invoke(handsApkUpdateDisabledResponse())
                return
            }
            val scope = (activity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
            scope.launch {
                val playResult =
                    runCatching {
                        when (action) {
                            "handsUpdateStatus" -> controller.checkStatus()
                            else ->
                                controller.startFlexibleUpdateOrComplete(
                                    activity = activity,
                                    onFallbackOpenStore = { _ -> openPlayStoreListing(appContext.packageName) },
                                )
                        }
                    }.getOrElse { throwable ->
                        RaftAppLog.w(
                            "SlockPlayUpdate",
                            "bridge_action_failed action=$action error=${throwable.javaClass.simpleName}"
                        )
                        null
                    }
                val response =
                    if (playResult != null) {
                        if (playResult["updateAvailable"] == true &&
                            handsUpdateRequestAllowed(action, RaftServicesPrivacyGate.allowsAutomatic())
                        ) {
                            val latestVersionCode = (playResult["latestVersionCode"] as? Number)?.toLong() ?: 0L
                            prefetchReleaseNotesForVersion(latestVersionCode, reason = "play_$action")
                        }
                        loadSettingsDeveloper() + playResult
                    } else {
                        handsApkUpdateDisabledResponse()
                    }
                callback?.invoke(response)
            }
            return
        }
        if (action == "handsDownloadProgress") {
            val token = request.optString("token")
            val tracked = handsUpdateDownloads.values.firstOrNull { it.downloadId.toString() == token }
            val scope = (activity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
            scope.launch {
                val progress =
                        if (token.startsWith(HANDS_DELTA_PROGRESS_TOKEN_PREFIX)) {
                            readHandsDeltaDownloadProgress(token)
                        } else {
                            withContext(Dispatchers.IO) {
                                runCatching { tracked?.progressPayload() }.getOrNull()
                            }
                        }
                callback?.invoke(progress ?: mapOf("status" to "unavailable"))
            }
            return
        }
        if (action == "handsUpdateCheck" || action == "handsUpdateStatus" || action == "handsUpdateInstall") {
            // A build given no Hands address (not one of ours) has nowhere to look for updates.
            if (BuildConfig.HANDS_BASE_URL.isBlank()) {
                callback?.invoke(handsApkUpdateDisabledResponse())
                return
            }
            val scope = (activity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
            scope.launch {
                // RAFT_PRIVACY_MODE: the automatic status check (Home's banner, About, the signed-out
                // banner) asks Hands only while every signed-in server answers privacy mode off;
                // otherwise it answers "nothing new" without a request. A person's own Check for
                // update (handsUpdateCheck) and Install always go.
                if (!handsUpdateRequestAllowed(action, RaftServicesPrivacyGate.allowsAutomatic())) {
                    RaftAppLog.infoAlways("SlockHandsUpdate", "check_skipped action=$action reason=privacy_mode")
                    callback?.invoke(handsUpdateStatusWithoutCheck())
                    return@launch
                }
                val result =
                        try {
                            val install = action != "handsUpdateStatus"
                            val tracked = handsUpdateDownloads.values.firstOrNull {
                                it.downloadId.toString() == request.optString("token")
                            }
                            if (action == "handsUpdateInstall" && tracked != null && !tracked.failed &&
                                tracked.status() == DownloadManager.STATUS_SUCCESSFUL) {
                                handsUpdateStatusCoalescer.invalidate()
                                // A completed local APK must remain installable while Hands is offline.
                                val local = tracked.toInstallResult(appContext, source = "progress_button")
                                loadSettingsDeveloper() + mapOf(
                                    "updateCheckSupported" to true,
                                    "updateAvailable" to true,
                                    "currentVersionLabel" to BuildConfig.VERSION_NAME,
                                    "currentVersionCode" to BuildConfig.VERSION_CODE.toLong(),
                                    "latestVersionCode" to tracked.versionCode,
                                    "updateTransactionState" to if (local.errorCode == null) "installer_opened" else "ready_to_install",
                                    "updateCheckStatusLabel" to local.statusLabel,
                                    "updateCheckActionLabel" to local.actionLabel,
                                    "updateCheckDetail" to local.detail,
                                    "updateCheckErrorCode" to local.errorCode.orEmpty(),
                                    "updateDownloadProgressToken" to tracked.downloadId.toString()
                                )
                            } else if (!install) {
                                checkHandsUpdateStatusCoalesced()
                            } else {
                                handsUpdateStatusCoalescer.invalidate()
                                checkHandsUpdate(install = true)
                            }
                        } catch (cancelled: CancellationException) {
                            // Leaving the Update page cancels lifecycleScope; never log a normal
                            // coroutine cancellation as a failed update check (#proj-mobile:#509).
                            throw cancelled
                        } catch (throwable: Throwable) {
                            RaftAppLog.infoAlways(
                                    "SlockHandsUpdate",
                                    "check_failed action=$action base=${BuildConfig.HANDS_BASE_URL} " +
                                            "error=${throwable.javaClass.simpleName} message=${throwable.message ?: "-"}"
                            )
                            mapOf(
                                    "status" to "error",
                                    "code" to "settings_hands_update_check_failed",
                                    "message" to (throwable.message ?: "Hands update check failed")
                            )
                        }
                callback?.invoke(result)
            }
            return
        }
        if (action == "feedbackDiagnosticsStart") {
            startFeedbackDiagnosticsUpload(request, callback)
            return
        }
        if (action == "feedbackDiagnosticsCancel") {
            cancelFeedbackDiagnosticsUpload(request, callback)
            return
        }
        if (action == "sendFeedback" || action == "submitFeedback") {
            RaftAppLog.record(
                    "SlockDiagnostics",
                    "settings_capability_feedback_action action=$action hasMessage=${request.optString("message").isNotBlank()} " +
                            "fileCount=${request.optJSONArray("files")?.length() ?: 0}"
            )
            val scope = (activity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
            scope.launch {
                val result = submitFeedbackToHands(request.takeIf { action == "submitFeedback" })
                RaftAppLog.record(
                        "SlockDiagnostics",
                        "settings_capability_feedback_result action=$action status=${result["status"]} code=${result["code"] ?: "-"}"
                )
                callback?.invoke(result)
            }
            return
        }
        if (action == "promoteFeedbackDraftAttachments" || action == "discardFeedbackDraftAttachments") {
            val scope = (activity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
            scope.launch {
                val result =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                        if (action == "promoteFeedbackDraftAttachments") {
                                            promoteFeedbackDraftAttachments(request)
                                        } else {
                                            discardFeedbackDraftAttachments(request)
                                        }
                                    }
                                    .getOrElse { throwable ->
                                        mapOf(
                                                "status" to "error",
                                                "code" to feedbackAttachmentPrepareErrorCode(throwable),
                                                "message" to (throwable.message
                                                        ?: "Feedback draft attachment storage failed")
                                        )
                                    }
                        }
                callback?.invoke(result)
            }
            return
        }
        if (action == "setApiEnvironment") {
            // Clearing the old server's session takes the auth-session lock: suspend, never block.
            val scope = (activity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
            scope.launchSettingsBridgeAction(callback) { setApiEnvironment(request) }
            return
        }
        if (action == "prefetchReleaseNotes") {
            val url = request.optString("url")
            if (!RaftReleaseNotesDocumentCache.isReleaseNotesUrl(url)) {
                callback?.invoke(mapOf("status" to "unsupported", "code" to "release_notes_prefetch_url_invalid"))
                return
            }
            val scope = (activity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.IO)
            scope.launch(Dispatchers.IO) {
                val startedAt = System.currentTimeMillis()
                val cached = RaftReleaseNotesDocumentCache.shared(appContext).prefetch(url)
                RaftAppLog.record(
                        "SlockReleaseNotes",
                        "prefetch_result cached=$cached durationMs=${System.currentTimeMillis() - startedAt} " +
                                binaryDownloadUrlDiagnostics(url)
                )
            }
            callback?.invoke(mapOf("status" to "started"))
            return
        }
        val scope = (activity as? ComponentActivity)?.lifecycleScope ?: CoroutineScope(Dispatchers.Main)
        when (action) {
            "loadStorage" -> {
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) { loadSettingsStorage() }
                }
                return
            }
            "clearStorage" -> {
                val target = request.optString("target")
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) { clearSettingsStorage(target) }
                }
                return
            }
            "loadAbout" -> {
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) { loadSettingsAbout() }
                }
                return
            }
            "loadOpenSourceLicenses" -> {
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) { loadOpenSourceLicenses() }
                }
                return
            }
            "loadDeveloper" -> {
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) { loadSettingsDeveloper() }
                }
                return
            }
            "setHandsUpdateChannel" -> {
                val requestedChannel = normalizeHandsRuntimeOverrideChannel(request.optString("channel"))
                scope.launchSettingsBridgeAction(callback) {
                    if (!handsRuntimeChannelSwitchSupportedForRuntime(appContext) || requestedChannel == null) {
                        mapOf("status" to "error", "code" to "settings_hands_update_channel_unsupported")
                    } else {
                        withContext(Dispatchers.IO) {
                            RaftHandsUpdateChannelStore(appContext).writeOverrideChannel(requestedChannel)
                        }
                        handsUpdateDownloads.clear()
                        handsUpdateStatusCoalescer.invalidate()
                        val effectiveChannel = handsEffectiveReleaseChannelForRuntime(appContext)
                        RaftAppLog.infoAlways(
                                "SlockHandsUpdate",
                                "channel_switched override=$requestedChannel channel=$effectiveChannel"
                        )
                        emitHandsUpdateStatusEvent()
                        runCatching { checkHandsUpdateStatusCoalesced() }
                            .getOrElse { loadSettingsDeveloper() }
                    }
                }
                return
            }
            "loadDiagnostics" -> {
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) { loadSettingsDiagnostics() }
                }
                return
            }
            "copyDiagnostics" -> {
                scope.launchSettingsBridgeAction(callback) {
                    val exportText = withContext(Dispatchers.IO) { buildSettingsDiagnosticsCopyShareText() }
                    copyText("Raft diagnostics", exportText)
                    RaftAppLog.record("SlockDiagnostics", "shared_copy_diagnostics chars=${exportText.length}")
                    mapOf("status" to "ok")
                }
                return
            }
            "shareDiagnostics" -> {
                scope.launchSettingsBridgeAction(callback) {
                    val exportText = withContext(Dispatchers.IO) { buildSettingsDiagnosticsCopyShareText() }
                    shareText(subject = "Raft diagnostics", text = exportText)
                    RaftAppLog.record("SlockDiagnostics", "shared_share_diagnostics chars=${exportText.length}")
                    mapOf("status" to "ok")
                }
                return
            }
            "clearDiagnostics" -> {
                // clearLocalDiagnosticsFiles flushes 3 queues serially (up to 6 s) and deletes files.
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) {
                        RaftAndroidLocalDiagnostics.clearLocalDiagnosticsFiles(appContext)
                    }
                    RaftAppLog.record("SlockDiagnostics", "shared_logs_cleared")
                    mapOf("status" to "ok")
                }
                return
            }
            "getNotificationPermissionStatus" -> {
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) { getNotificationPermissionStatusCapability() }
                }
                return
            }
            "requestNotificationPermission" -> {
                scope.launchSettingsBridgeAction(callback) {
                    requestNotificationPermissionCapability()
                }
                return
            }
            "sendTestNotification" -> {
                scope.launchSettingsBridgeAction(callback) {
                    sendTestNotificationCapability()
                }
                return
            }
            "postUnreadNotification" -> {
                scope.launchSettingsBridgeAction(callback) {
                    withContext(Dispatchers.IO) { postUnreadNotificationCapability(request) }
                }
                return
            }
        }
        val result =
                runCatching {
                    when (action) {
                        "apiEnvironmentChanged" -> onApiEnvironmentChanged(request)
                        "setDiagnosticFeatureFlagOverride" -> setDiagnosticFeatureFlagOverride(request)
                        // A message link's Share (the thread's link menu): the system share sheet with the address.
                        "shareText" -> {
                            val text = request.optString("text")
                            if (text.isBlank()) {
                                mapOf("status" to "failed")
                            } else {
                                shareText(subject = null, text = text)
                                mapOf("status" to "ok")
                            }
                        }
                        "prepareDiagnosticsFeedback" -> {
                            // Raft-channel upload flow retired: feedback goes to
                            // Hands via sendFeedback. A non-draft response skips
                            // the channel picker in the shared settings UI.
                            mapOf("status" to "unsupported")
                        }
                        "openNotificationSettings" -> {
                            openNotificationSettingsCapability()
                            mapOf("status" to "ok")
                        }
                        "openAppSettings" -> {
                            openAppSettingsCapability()
                            mapOf("status" to "ok")
                        }
                        "mobileOAuthLink" -> return startMobileOAuthLink(request, callback)
                        "appLoginPrepare" -> prepareAppLoginCapability()
                        "appLoginOpen" -> openAppLoginCapability(request)
                        else -> mapOf("status" to "error", "code" to "settings_capability_unknown")
                    }
                }.getOrElse { throwable ->
                    mapOf(
                            "status" to "error",
                            "code" to "settings_capability_failed",
                            "message" to (throwable.message ?: "Settings capability failed")
                    )
                }
        callback?.invoke(result)
    }

    /** Browser web login: PKCE for the shared coordinator, which keeps the verifier. */
    private fun prepareAppLoginCapability(): Map<String, Any> {
        val pkce = AndroidMobileOAuth.createPkce()
        return mapOf(
                "status" to "prepared",
                "generation" to UUID.randomUUID().toString(),
                "codeVerifier" to pkce.codeVerifier,
                "codeChallenge" to pkce.codeChallenge,
                "returnUri" to AndroidMobileOAuth.AppLoginReturnUri
        )
    }

    private fun openAppLoginCapability(request: JSONObject): Map<String, Any> {
        val authorizationUrl = request.optString("authorizationUrl").trim()
        if (!authorizationUrl.startsWith("https://")) {
            return mapOf("status" to "error", "code" to "settings_mobile_oauth_url_invalid")
        }
        val uri = Uri.parse(authorizationUrl)
        // The web login page is on the Raft web origin, which every installed Raft build claims as an App Link;
        // open a browser explicitly. Without one there is no fallback: a plain VIEW would land in a Raft app.
        val intent =
                androidExternalBrowserIntent(appContext, uri)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ?: return mapOf("status" to "error", "code" to "settings_mobile_oauth_browser_unavailable")
        return runCatching { appContext.startActivity(intent) }
                .fold(
                        onSuccess = { mapOf("status" to "started") },
                        onFailure = { mapOf("status" to "error", "code" to "settings_mobile_oauth_browser_failed") }
                )
    }

    private fun startMobileOAuthLink(request: JSONObject, callback: RaftBridgeCallback?) {
        val provider = request.optString("providerId").trim().lowercase(Locale.US)
        if (!AndroidMobileOAuth.isSupportedProvider(provider)) {
            callback?.invoke(
                    mapOf(
                            "status" to "error",
                            "code" to "settings_mobile_oauth_link_provider_unsupported",
                            "message" to "This account provider is not available on Android yet"
                    )
            )
            return
        }
        val lifecycleOwner = activity as? RaftHostActivity
        if (lifecycleOwner == null) {
            callback?.invoke(
                    mapOf(
                            "status" to "error",
                            "code" to "settings_mobile_oauth_link_host_unavailable",
                            "message" to "Unable to open ${provider.socialProviderDisplayName()} account linking"
                    )
            )
            return
        }

        lifecycleOwner.lifecycleScope.launch {
            val pkce = AndroidMobileOAuth.createPkce()
            val authDataSource =
                    SharedAuthDataSource(
                            api = AndroidAuthApiFactory.createAuthApi(appContext),
                            sessionStore =
                                    KeyValueAuthSessionStore(androidMMKVAuthKeyValueStore(appContext)),
                            diagnosticsLogger = ::logSharedAuthDiagnostics
                    )
            val startResult =
                    withContext(Dispatchers.IO) {
                        authDataSource.startMobileOAuthLink(
                                provider = provider,
                                returnUri = AndroidMobileOAuth.ReturnUri,
                                codeChallenge = pkce.codeChallenge
                        )
                    }
            when (startResult) {
                is SharedAuthResult.Success -> {
                    AndroidMobileOAuthPendingStore(appContext).save(
                            AndroidMobileOAuthPendingRequest(
                                    provider = provider,
                                    requestId = startResult.data.requestId,
                                    codeVerifier = pkce.codeVerifier,
                                    mode = AndroidMobileOAuth.ModeLink
                            )
                    )
                    val intent =
                            externalUrlIntent(Uri.parse(startResult.data.authorizationUrl), mimeType = null)
                    runCatching {
                                appContext.startActivity(intent)
                            }
                            .onSuccess {
                                callback?.invoke(mapOf("status" to "started", "code" to 202))
                            }
                            .onFailure { throwable ->
                                AndroidMobileOAuthPendingStore(appContext).clear()
                                val message =
                                        if (throwable is ActivityNotFoundException) {
                                            RaftHostStrings.mobileOAuthLinkNoBrowser(provider.socialProviderDisplayName())
                                        } else {
                                            RaftHostStrings.mobileOAuthLinkOpenFailed(provider.socialProviderDisplayName())
                                        }
                                showRaftHostToast(appContext, message)
                                callback?.invoke(
                                        mapOf(
                                                "status" to "error",
                                                "code" to "settings_mobile_oauth_link_open_failed",
                                                "message" to message
                                        )
                                )
                            }
                }
                is SharedAuthResult.Failure -> {
                    val stepUp = startResult.secondFactorStepUp
                    callback?.invoke(
                            if (stepUp != null) {
                                // Shared settings opens "Verify it's you" and starts the link again.
                                buildMap {
                                    put("status", "error")
                                    put("code", SECOND_FACTOR_STEP_UP_REQUIRED_CODE)
                                    put("message", startResult.message)
                                    put("methods", stepUp.methods.joinToString(","))
                                    startResult.traceId?.let { put("traceId", it) }
                                }
                            } else {
                                buildMap {
                                    put("status", "error")
                                    put("code", "settings_mobile_oauth_link_start_failed")
                                    put("message", startResult.message)
                                    startResult.traceId?.let { put("traceId", it) }
                                }
                            }
                    )
                }
                SharedAuthResult.Unauthenticated -> {
                    callback?.invoke(
                            mapOf(
                                    "status" to "error",
                                    "code" to "settings_mobile_oauth_link_auth_required",
                                    "message" to "Sign in again to link ${provider.socialProviderDisplayName()}."
                            )
                    )
                }
            }
        }
    }

    private fun loadSettingsStorage(
            snapshot: StorageManagementSnapshot = StorageManagementRepository(appContext).snapshot(),
            feedback: String? = null
    ): Map<String, Any> =
            mapOf(
                    "status" to "ok",
                    "totalSizeBytes" to snapshot.totalBytes,
                    "feedback" to feedback.orEmpty(),
                    // Serialized like entriesJson (#484): rows cross the render
                    // bridge as a primitive string, independent of container
                    // marshal support. The iOS host still sends structured
                    // "rows"; the shared parser accepts both.
                    "rowsJson" to
                            JSONArray()
                                    .put(
                                            storageRowJson(
                                                    target = "database",
                                                    title = "Local database",
                                                    detail = "Messages, task metadata, and server snapshots stored on this device.",
                                                    sizeBytes = snapshot.localDatabaseBytes,
                                                    clearEnabled = false
                                            )
                                    )
                                    .put(
                                            storageRowJson(
                                                    target = "imageCache",
                                                    title = "Image cache",
                                                    detail = "Downloaded image previews kept for faster viewing.",
                                                    sizeBytes = snapshot.imageCacheBytes,
                                                    clearEnabled = true
                                            )
                                    )
                                    .put(
                                            storageRowJson(
                                                    target = "attachmentDownloads",
                                                    title = "Attachment staging",
                                                    detail = "Temporary data from active or failed downloads. Completed files remain in Downloads.",
                                                    sizeBytes = snapshot.attachmentDownloadBytes,
                                                    clearEnabled = true
                                            )
                                    )
                                    .put(
                                            storageRowJson(
                                                    target = "temporaryAndLogs",
                                                    title = "Temporary files and logs",
                                                    detail = "Debug logs and temporary files generated by the app.",
                                                    sizeBytes = snapshot.temporaryAndLogBytes,
                                                    clearEnabled = true
                                            )
                                    )
                                    .toString()
            )

    private fun clearSettingsStorage(target: String): Map<String, Any> {
        val clearTarget =
                when (target) {
                    "imageCache" -> StorageClearTarget.ImageCache
                    "attachmentDownloads" -> StorageClearTarget.AttachmentDownloads
                    "temporaryAndLogs" -> StorageClearTarget.TemporaryAndLogs
                    else -> null
                } ?: return mapOf("status" to "error", "code" to "settings_storage_clear_unsupported")
        val repository = StorageManagementRepository(appContext)
        val snapshot =
                if (clearTarget == StorageClearTarget.AttachmentDownloads) {
                    repository.clearAttachmentStaging(::clearDirectAttachmentStaging)
                            ?: return mapOf(
                                    "status" to "error",
                                    "code" to "settings_storage_clear_failed"
                            )
                } else {
                    repository.clear(clearTarget)
                }
        val finalSnapshot =
                if (clearTarget == StorageClearTarget.TemporaryAndLogs) {
                    RaftAndroidLocalDiagnostics.clearLocalDiagnosticsFiles(appContext)
                    // Diagnostics logs are measured in this row but cleared here, after
                    // the repository snapshot; measure again so the row is not stale.
                    repository.snapshot()
                } else {
                    snapshot
                }
        val feedback =
                when (clearTarget) {
                    StorageClearTarget.ImageCache -> "Image cache cleared."
                    StorageClearTarget.AttachmentDownloads -> "Attachment staging cleared. Completed Downloads were not removed."
                    StorageClearTarget.TemporaryAndLogs -> "Temporary files and diagnostics logs cleared."
                }
        RaftAppLog.record("SlockStorage", "shared_clear target=$target")
        return loadSettingsStorage(snapshot = finalSnapshot, feedback = feedback)
    }

    private fun storageRowJson(
            target: String,
            title: String,
            detail: String,
            sizeBytes: Long,
            clearEnabled: Boolean
    ): JSONObject =
            JSONObject()
                    .put("target", target)
                    .put("title", title)
                    .put("detail", detail)
                    .put("sizeBytes", sizeBytes)
                    .put("clearEnabled", clearEnabled)

    private fun Long.hostSizeLabel(): String =
            RaftFormat.bytes(this, RaftFormatLocale.forLanguageTag(RaftHostStrings.appLocaleLanguageTag()))

    private suspend fun requestNotificationPermissionCapability(): Map<String, Any> {
        val (runtimeGranted, notificationsEnabled) =
                withContext(Dispatchers.IO) {
                    AndroidUnreadNotificationPoster.ensureSharedNotificationChannels(appContext)
                    val granted = hasNotificationPermission()
                    val enabled = if (granted) NotificationManagerCompat.from(appContext).areNotificationsEnabled() else false
                    granted to enabled
                }
        if (runtimeGranted) {
            return if (notificationsEnabled) {
                mapOf("status" to "ok", "code" to "permission_granted")
            } else {
                openNotificationSettingsCapability()
                mapOf(
                        "status" to "pending",
                        "code" to "notifications_disabled",
                        "message" to "System notification settings opened."
                )
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (requestPostNotificationsPermission()) {
                mapOf("status" to "pending", "code" to "permission_requested")
            } else {
                mapOf("status" to "error", "code" to "permission_denied")
            }
        } else {
            mapOf("status" to "error", "code" to "permission_denied")
        }
    }

    // The shared Settings > Notifications banner polls this on every load.
    // Codes must stay within the set systemNotificationPermissionSnapshot maps
    // (permission_authorized / permission_not_determined / permission_denied)
    // or the shared side falls back to a permanent "needs permission" banner.
    private fun getNotificationPermissionStatusCapability(): Map<String, Any> {
        val runtimeGranted = hasNotificationPermission()
        val notificationsEnabled = NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        val code =
                when {
                    runtimeGranted && notificationsEnabled -> "permission_authorized"
                    !runtimeGranted -> "permission_not_determined"
                    else -> "permission_denied"
                }
        val message =
                when (code) {
                    "permission_authorized" -> "System notifications are enabled for Raft."
                    "permission_not_determined" -> "Notification permission has not been requested yet."
                    else -> "System notifications are disabled for Raft in system settings."
                }
        return mapOf("status" to "ok", "code" to code, "message" to message)
    }

    private suspend fun sendTestNotificationCapability(): Map<String, Any> {
        val granted = withContext(Dispatchers.IO) { hasNotificationPermission() }
        if (!granted) {
            return requestNotificationPermissionCapability()
        }
        return withContext(Dispatchers.IO) {
            AndroidUnreadNotificationPoster.ensureSharedNotificationChannels(appContext)
            if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) {
                return@withContext mapOf("status" to "error", "code" to "notifications_disabled")
            }
            if (AndroidUnreadNotificationPoster.isNotificationChannelBlocked(appContext, AndroidUnreadNotificationPoster.UNREAD_MENTION_NOTIFICATION_CHANNEL_ID)) {
                return@withContext mapOf("status" to "error", "code" to "channel_blocked")
            }
            val notificationId = ((System.currentTimeMillis() % Int.MAX_VALUE).toInt()).coerceAtLeast(1)
            val contentIntent =
                    appContext.packageManager
                            .getLaunchIntentForPackage(appContext.packageName)
                            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            ?.putExtra(EXTRA_RAFT_APP_OPEN_SOURCE, RAFT_APP_OPEN_SOURCE_APP_NOTIFICATION)
                            ?.let { intent ->
                                PendingIntent.getActivity(
                                        appContext,
                                        notificationId,
                                        intent,
                                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                                )
                            }
            runCatching {
                        NotificationManagerCompat.from(appContext)
                                .notify(
                                        notificationId,
                                        // The HIGH-importance mention channel is the one that
                                        // heads-up pops on real devices; a test that lands
                                        // silently in the shade reads as "nothing happened".
                                        // It also makes channel_blocked feedback meaningful for
                                        // the channel users actually care about.
                                        NotificationCompat.Builder(appContext, AndroidUnreadNotificationPoster.UNREAD_MENTION_NOTIFICATION_CHANNEL_ID)
                                                .setSmallIcon(R.drawable.ic_stat_raft)
                                                .setContentTitle(appContext.getString(R.string.settings_notification_test_title))
                                                .setContentText(appContext.getString(R.string.settings_notification_test_text))
                                                .setStyle(
                                                        NotificationCompat.BigTextStyle()
                                                                .bigText(appContext.getString(R.string.settings_notification_test_text))
                                                )
                                                .setPriority(NotificationCompat.PRIORITY_HIGH)
                                                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                                                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                                                .setWhen(System.currentTimeMillis())
                                                .setShowWhen(true)
                                                .setContentIntent(contentIntent)
                                                .setAutoCancel(true)
                                                .build()
                                )
                        mapOf("status" to "ok", "code" to "posted", "notificationId" to notificationId)
                    }
                    .getOrElse { error ->
                        mapOf(
                                "status" to "error",
                                "code" to "post_failed",
                                "message" to (error.message ?: error.javaClass.simpleName)
                        )
                    }
        }
    }

    private fun postUnreadNotificationCapability(request: JSONObject): Map<String, Any> =
            AndroidUnreadNotificationPoster.postUnreadNotification(appContext, request)

    private fun hasNotificationPermission(): Boolean =
            AndroidUnreadNotificationPoster.hasNotificationPermission(appContext)

    private suspend fun requestPostNotificationsPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        val hostActivity = activity ?: appContext as? Activity ?: return false
        withContext(Dispatchers.IO) {
            RaftNotificationPermissionReporter.markRequested(appContext)
        }
        if (hostActivity.isFinishing || hostActivity.isDestroyed) return false
        hostActivity.requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS_CODE
        )
        RaftAppLog.record("SlockSettingsNotification", "permission_request_dialog_opened")
        return true
    }

    private fun openNotificationSettingsCapability() {
        val notificationSettingsIntent =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                } else {
                    null
                }
        runCatching {
                    if (notificationSettingsIntent != null) {
                        appContext.startActivity(notificationSettingsIntent)
                    } else {
                        throw ActivityNotFoundException("Notification settings unavailable")
                    }
                }
                .onFailure {
                    openAppSettingsCapability()
                }
    }

    private fun openAppSettingsCapability() {
        appContext.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", appContext.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
        )
    }

    private fun loadSettingsAbout(): Map<String, Any> {
        val packageInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        val displayMetrics = appContext.resources.displayMetrics
        val configuration = appContext.resources.configuration
        val versionCode = packageInfo.versionCodeCompat()
        val installTimeLabel =
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                        .apply { timeZone = TimeZone.getTimeZone("UTC") }
                        .format(Date(packageInfo.firstInstallTime))
        // Lock-free: the settings bridge runs on the main thread, where waiting on the session
        // lock can deadlock (#3823).
        val session =
                KeyValueAuthSessionStore(androidMMKVAuthKeyValueStore(appContext)).readCommittedSessionSnapshot()
        val selectedServer =
                session?.currentServerId?.let { serverId -> session.servers.firstOrNull { it.id == serverId } }
                        ?: session?.servers?.firstOrNull()
        return mapOf(
                "status" to "ok",
                "appName" to "Raft",
                "versionLabel" to (packageInfo.versionName ?: "unknown"),
                "versionCodeLabel" to versionCode,
                "buildLabel" to versionCode,
                "sourceLabel" to BuildConfig.GIT_COMMIT.ifBlank { "unknown" },
                "packageName" to appContext.packageName,
                "signedInUserLabel" to (session?.user?.bestDisplayName ?: "Signed out"),
                "selectedServerLabel" to (selectedServer?.name ?: "No selected server"),
                "sessionStatusLabel" to if (session != null) "Signed in" else "Signed out",
                "socketStatusLabel" to "Host active",
                "notificationStatusLabel" to "Managed by system settings",
                "deviceLabel" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                "modelLabel" to Build.MODEL,
                // The system WebView pages run in (#triage:#322: Huawei's own, older Chromium).
                "webViewLabel" to RaftAndroidWebViewProvider.label(appContext),
                "platformLabel" to "Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT}",
                "sdkLabel" to Build.VERSION.SDK_INT.toString(),
                "installTimeLabel" to installTimeLabel,
                "screenLabel" to "${displayMetrics.widthPixels}x${displayMetrics.heightPixels} px",
                "densityLabel" to "${displayMetrics.density} (${displayMetrics.densityDpi} dpi)",
                "fontScaleLabel" to configuration.fontScale.toString(),
                "baseUrl" to AndroidAuthApiFactory.currentBaseUrl(appContext),
                "buildTime" to BuildConfig.BUILD_TIME,
                "gitCommit" to BuildConfig.GIT_COMMIT
        )
    }

    private fun loadOpenSourceLicenses(): Map<String, Any> {
        val payloadText =
                runCatching {
                            appContext.assets.open("oss_licenses.json").bufferedReader().use { reader ->
                                reader.readText()
                            }
                        }
                        .getOrElse { throwable ->
                            RaftAppLog.record(
                                    "SlockSettings",
                                    "open_source_licenses_load_failed error=${throwable.javaClass.simpleName} message=${throwable.message ?: "-"}"
                            )
                            return mapOf(
                                    "status" to "error",
                                    "code" to "settings_open_source_licenses_asset_missing"
                            )
                        }
        val payload =
                runCatching { JSONObject(payloadText) }
                        .getOrElse { throwable ->
                            RaftAppLog.record(
                                    "SlockSettings",
                                    "open_source_licenses_parse_failed error=${throwable.javaClass.simpleName} message=${throwable.message ?: "-"}"
                            )
                            return mapOf(
                                    "status" to "error",
                                    "code" to "settings_open_source_licenses_asset_invalid"
                            )
                        }
        val sourceItems = payload.optJSONArray("items") ?: JSONArray()
        return mapOf(
                "status" to "ok",
                "schemaVersion" to payload.optInt("schemaVersion", 1),
                "variant" to payload.optString("variant"),
                "sourceConfiguration" to payload.optString("sourceConfiguration"),
                "itemCount" to sourceItems.length(),
                "payloadJson" to payloadText
        )
    }

    private fun loadSettingsDeveloper(
            feedback: String? = null,
            updateRoute: HandsUpdateRoute = handsUpdateRouteForRuntime(appContext)
    ): Map<String, Any> {
        val current = AndroidApiServerEnvironmentStore(appContext).current()
        val options =
                JSONArray().also { array ->
                    AndroidApiServerEnvironmentStore.predefined.forEach { environment ->
                        array.put(
                                JSONObject()
                                        .put("key", environment.key)
                                        .put("label", environment.label)
                                        .put("apiBaseUrl", environment.apiBaseUrl)
                                        .put("socketBaseUrl", environment.socketBaseUrl)
                                        .put("webUrl", environment.webUrl)
                        )
                    }
                }
        val channelSwitchSupported = handsRuntimeChannelSwitchSupportedForRuntime(appContext)
        val isPlayBuild =
                !BuildConfig.HANDS_APK_UPDATE_ENABLED &&
                        BuildConfig.APPLICATION_ID == HANDS_DELTA_PRODUCTION_APPLICATION_ID
        return mapOf(
                "status" to "ok",
                "environmentKey" to current.key,
                "environmentLabel" to current.label,
                "apiBaseUrl" to current.apiBaseUrl,
                "socketBaseUrl" to current.socketBaseUrl,
                "webUrl" to current.webUrl,
                "updateCheckSupported" to BuildConfig.HANDS_APK_UPDATE_ENABLED,
                "updateChannel" to if (BuildConfig.HANDS_APK_UPDATE_ENABLED) updateRoute.channel else "play",
                "updateChannelSwitchSupported" to channelSwitchSupported,
                "earlyAccessGuideKind" to if (isPlayBuild) RAFT_EARLY_ACCESS_GUIDE_GOOGLE_PLAY_BETA else "",
                "earlyAccessGuideUrl" to if (isPlayBuild) RAFT_GOOGLE_PLAY_BETA_URL else "",
                "updateCheckStatusLabel" to
                        if (BuildConfig.HANDS_APK_UPDATE_ENABLED) "Ready" else "Disabled",
                "updateCheckDetail" to
                        if (BuildConfig.HANDS_APK_UPDATE_ENABLED) {
                            "Check Hands channel ${updateRoute.channel} for a newer Android APK."
                        } else {
                            "Google Play builds update through Google Play and do not install APKs in-app."
                        },
                // Serialized like entriesJson (#484): options cross the render
                // bridge as a primitive string, independent of container
                // marshal support. The iOS host still sends structured
                // "options"; the shared parser accepts both.
                "optionsJson" to options.toString(),
                "feedback" to feedback.orEmpty()
        )
    }

    /** The status payload with no Hands request: the build as installed, nothing newer known. */
    private fun handsUpdateStatusWithoutCheck(): Map<String, Any> =
            loadSettingsDeveloper() +
                    mapOf(
                            "updateCheckSupported" to true,
                            "updateAvailable" to false,
                            "currentVersionLabel" to (BuildConfig.VERSION_NAME.ifBlank { BuildConfig.VERSION_CODE.toString() }),
                            "currentVersionCode" to BuildConfig.VERSION_CODE.toLong()
                    )

    /**
     * Passive `handsUpdateStatus` check off the main thread, coalescing concurrent callers and
     * reusing fresh idle results within [HANDS_UPDATE_STATUS_CACHE_TTL_MS] (#wg-mobile-feedback:#401).
     */
    private suspend fun checkHandsUpdateStatusCoalesced(): Map<String, Any> =
        withContext(Dispatchers.IO) {
            val arch = handsUpdateArch(appContext)
            val updateRoute = handsUpdateRouteForRuntime(appContext)
            val deviceId = HandsDeviceId.get(appContext)
            val languageTag =
                handsUpdateLanguageTag(
                    appLanguageTag = RaftHostStrings.appLocaleLanguageTag(),
                    systemLanguageTag = Locale.getDefault().toLanguageTag()
                )
            val cacheKey =
                HandsUpdateStatusCacheKey(
                    appSlug = updateRoute.appSlug,
                    channel = updateRoute.channel,
                    arch = arch,
                    languageTag = languageTag,
                    deltaEnabled = updateRoute.deltaEnabled,
                )
            handsUpdateStatusCoalescer.getOrFetch(cacheKey) {
                checkHandsUpdateWithParams(
                    install = false,
                    arch = arch,
                    updateRoute = updateRoute,
                    deviceId = deviceId,
                    languageTag = languageTag,
                )
            }
        }

    private suspend fun checkHandsUpdate(install: Boolean = true): Map<String, Any> {
        val (arch, updateRoute, deviceId, languageTag) =
            withContext(Dispatchers.IO) {
                val resolvedArch = handsUpdateArch(appContext)
                val resolvedRoute = handsUpdateRouteForRuntime(appContext)
                val resolvedDeviceId = HandsDeviceId.get(appContext)
                val resolvedLanguageTag =
                    handsUpdateLanguageTag(
                        appLanguageTag = RaftHostStrings.appLocaleLanguageTag(),
                        systemLanguageTag = Locale.getDefault().toLanguageTag()
                    )
                HandsUpdateCheckParams(
                    arch = resolvedArch,
                    updateRoute = resolvedRoute,
                    deviceId = resolvedDeviceId,
                    languageTag = resolvedLanguageTag,
                )
            }
        return checkHandsUpdateWithParams(
            install = install,
            arch = arch,
            updateRoute = updateRoute,
            deviceId = deviceId,
            languageTag = languageTag,
        )
    }

    private data class HandsUpdateCheckParams(
        val arch: String?,
        val updateRoute: HandsUpdateRoute,
        val deviceId: String,
        val languageTag: String,
    )

    private suspend fun checkHandsUpdateWithParams(
        install: Boolean,
        arch: String?,
        updateRoute: HandsUpdateRoute,
        deviceId: String,
        languageTag: String,
    ): Map<String, Any> {
        if (updateRoute.deltaEnabled) {
            return checkHandsDeltaUpdate(
                    install = install,
                    arch = arch,
                    updateRoute = updateRoute,
                    deviceId = deviceId,
                    languageTag = languageTag
            )
        }
        val response =
                HandsClient(BuildConfig.HANDS_BASE_URL)
                        .checkForUpdate(
                                slug = updateRoute.appSlug,
                                channel = updateRoute.channel,
                                currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
                                productType = "android-apk",
                                platform = "android",
                                arch = arch,
                                filetype = "apk",
                                deviceId = deviceId,
                                languageTag = languageTag
                        )
        val updateAvailable = response.requireUpdate() != null
        val displaySizes =
                response.handsUpdateDisplaySizes(deltaEnabled = false)
        RaftAppLog.infoAlways(
                "SlockHandsUpdate",
                "check status=ok mode=${updateRoute.mode} " +
                        "action=${if (install) "install" else "status"} " +
                        "slug=${updateRoute.appSlug} channel=${updateRoute.channel} arch=${arch ?: "-"} " +
                        "device_id=$deviceId language=${languageTag} " +
                        "current=${BuildConfig.VERSION_CODE} " +
                        "latest=${response.latest?.version_code ?: response.latest_version_code ?: 0} available=$updateAvailable"
        )
        val installResult =
                when {
                    install && updateAvailable -> installHandsUpdate(response, arch)
                    updateAvailable -> currentHandsDownloadResult(response, arch)
                    else -> HandsInstallResult()
                }
        val resolvedTransactionState =
                if (installResult.transactionState != SharedSettingsUpdateTransactionState.Unknown) {
                    installResult.transactionState
                } else {
                    SharedSettingsUpdateTransactionState.Idle
                }
        val resolvedRetryable =
                if (installResult.transactionState != SharedSettingsUpdateTransactionState.Unknown) {
                    installResult.retryable
                } else {
                    updateAvailable
                }
        val latestVersionCode = response.latest?.version_code ?: response.latest_version_code ?: 0L
        if (updateAvailable && latestVersionCode > 0L) {
            prefetchReleaseNotesForVersion(
                versionCode = latestVersionCode,
                reason = if (install) "hands_install" else "hands_status",
            )
        }
        if (!install && updateAvailable) {
            maybeStartHandsFullApkWifiPreload(
                    response = response,
                    arch = arch,
                    transactionState = resolvedTransactionState,
            )
        }
        val updateStatusLabel = installResult.statusLabel.ifBlank { response.handsStatusLabel() }
        val updateDetail = installResult.detail.ifBlank { response.handsDetail(displaySizes) }
        val feedback =
                when {
                    updateAvailable -> "Update available: ${response.latest?.version?.ifBlank { null } ?: "version code ${response.latest?.version_code ?: 0L}"}."
                    else -> "No Hands update available on ${updateRoute.channel}."
                }
        return loadSettingsDeveloper(feedback = feedback, updateRoute = updateRoute) +
                mapOf(
                        "updateCheckSupported" to true,
                        "updateTransactionState" to resolvedTransactionState.wireValue,
                        "updateTransactionRetryable" to resolvedRetryable,
                        "updateCheckStatusLabel" to updateStatusLabel,
                        "updateCheckDetail" to updateDetail,
                        "updateCheckActionLabel" to installResult.actionLabel,
                        "updateAvailable" to updateAvailable,
                        "updateForceUpdate" to (response.latest?.force_update == true),
                        "currentVersionLabel" to (BuildConfig.VERSION_NAME.ifBlank { BuildConfig.VERSION_CODE.toString() }),
                        "currentVersionCode" to BuildConfig.VERSION_CODE.toLong(),
                        "latestVersionLabel" to response.latest?.version.orEmpty(),
                        "latestVersionCode" to (response.latest?.version_code ?: response.latest_version_code ?: 0L),
                        "latestChangelog" to response.latest?.changelog.orEmpty(),
                        "updateDownloadUrl" to response.asset?.download_url.orEmpty(),
                        "updateDownloadProgressToken" to (handsUpdateDownloads[response.handsDownloadKey(arch)]?.downloadId?.toString().orEmpty()),
                        "updateDownloadSizesResolved" to true,
                        "updateFullDownloadSizeBytes" to (displaySizes.fullSizeBytes ?: 0L),
                        "updatePatchDownloadSizeBytes" to (displaySizes.patchSizeBytes ?: 0L),
                        "updateCheckedAtLabel" to System.currentTimeMillis().toString(),
                        "updateCheckErrorCode" to installResult.errorCode.orEmpty()
                )
    }

    private suspend fun checkHandsDeltaUpdate(
            install: Boolean,
            arch: String?,
            updateRoute: HandsUpdateRoute,
            deviceId: String,
            languageTag: String
    ): Map<String, Any> {
        val checker =
                handsDeltaUpdateChecker(
                        context = appContext,
                        updateRoute = updateRoute,
                        arch = arch,
                        deviceId = deviceId,
                        languageTag = languageTag
                )
        val status: HandsUpdateStatus
        val checkResult: Result<HandsUpdateCheck>?
        if (install) {
            status = installHandsDeltaUpdate(checker, languageTag)
            checkResult =
                    runCatching { checker.check(languageTag) }
                            .onFailure { if (it is CancellationException) throw it }
        } else {
            val localStatus = checker.statusUpdates().first()
            if (handsDeltaStatusSkipsNetworkCheck(localStatus.state)) {
                // Skip blocking status refresh on a network check while a delta patch or APK download
                // is already active so AppUpdatePage receives its progress token immediately even on slow links.
                checkResult = null
                status = localStatus
            } else {
                checkResult =
                        runCatching { checker.check(languageTag) }
                                .onFailure { if (it is CancellationException) throw it }
                status = checkResult.getOrNull()?.status ?: localStatus
            }
        }
        val currentVersionCode = status.installedVersionCode ?: BuildConfig.VERSION_CODE.toLong()
        val check = checkResult?.getOrNull()
        val offer = check?.offer
        checkResult?.exceptionOrNull()?.let { error ->
            RaftAppLog.infoAlways(
                    "SlockHandsUpdate",
                    "offer_check_failed action=${if (install) "install" else "status"} " +
                            "state=${status.state.wireValue} error=${error.javaClass.simpleName}"
            )
        }
        val offerChecked = checkResult?.isSuccess == true
        val offerAvailable = check?.updateAvailable == true && offer != null
        val offerTargetVersionCode = offer?.versionCode
        val decision =
                handsUpdateBridgeDecision(
                        sdkStateWire = status.state.wireValue,
                        sdkTarget =
                                HandsUpdateTargetIdentity(
                                        versionCode = status.targetVersionCode,
                                        buildId = status.targetBuildId,
                                        assetSha256 = status.assetSha256
                                ),
                        sdkInstalledVersionCode = status.installedVersionCode,
                        sdkRetryable = status.retryable,
                        offerChecked = offerChecked,
                        offerAvailable = offerAvailable,
                        offerTarget =
                                HandsUpdateTargetIdentity(
                                        versionCode = offerTargetVersionCode,
                                        buildId = offer?.buildId,
                                        assetSha256 = null
                                )
                )
        val sdkErrorCode =
                handsUpdateBridgeErrorCode(
                        decision = decision,
                        offerAvailable = offerAvailable,
                        sdkErrorCode = status.errorCode
                )
        // The SDK keeps install_permission_required until the installer opens: read it against the
        // permission as it is now (granted since then: a plain Install).
        val permission =
                handsDeltaInstallPermissionDecision(
                        state = decision.state,
                        errorCode = sdkErrorCode,
                        canInstall = checker.canInstallUpdates(),
                        permissionDeclared = AndroidPackageInstallPermission.isDeclared(appContext)
                )
        val errorCode = permission.errorCode
        val installResult = decision.toHandsInstallResult(errorCode, permission.presentation)
        // The target as the update transaction recorded it (name and notes included), so the page
        // names the build being installed while the check skips the offer or after a restart.
        val target = handsUpdateTransactionTarget(decision = decision, status = status, offer = offer)
        val latestVersionCode = offer?.versionCode ?: target.versionCode
        val displaySizes =
                offer?.handsUpdateDisplaySizes()
                        ?: HandsUpdateDisplaySizes()
        val updateDetail =
                installResult.detail.ifBlank {
                    RaftHostStrings.appUpdateDetail(
                            updateAvailable = decision.updateAvailable,
                            sizeLabel = displaySizes.downloadSizeBytes?.hostSizeLabel()
                    )
                }
        val feedback =
                if (decision.updateAvailable) {
                    "Update available: ${offer?.versionName?.ifBlank { null } ?: "version code $latestVersionCode"}."
                } else {
                    "No Hands update available on ${updateRoute.channel}."
                }
        RaftAppLog.infoAlways(
                "SlockHandsUpdate",
                "check status=ok mode=${updateRoute.mode} action=${if (install) "install" else "status"} " +
                        "slug=${updateRoute.appSlug} channel=${updateRoute.channel} arch=${arch ?: "-"} " +
                        "device_id=$deviceId language=$languageTag state=${decision.state.wireValue} " +
                        "current=$currentVersionCode latest=$latestVersionCode available=${decision.updateAvailable}"
        )
        if (decision.updateAvailable && latestVersionCode > 0L) {
            prefetchReleaseNotesForVersion(
                versionCode = latestVersionCode,
                reason = if (install) "hands_delta_install" else "hands_delta_status",
            )
        }
        if (!install && decision.updateAvailable) {
            handsDeltaSilentPrepareIfSupported(
                    checker = checker,
                    languageTag = languageTag,
                    updateRoute = updateRoute,
                    currentVersionCode = currentVersionCode,
                    latestVersionCode = latestVersionCode,
                    updateAvailable = decision.updateAvailable,
                    transactionState = decision.state,
            )
        }
        return loadSettingsDeveloper(feedback = feedback, updateRoute = updateRoute) +
                mapOf(
                        "updateCheckSupported" to true,
                        "updateTransactionState" to decision.state.wireValue,
                        "updateTransactionRetryable" to decision.retryable,
                        "updateCheckStatusLabel" to installResult.statusLabel,
                        "updateCheckDetail" to updateDetail,
                        "updateCheckActionLabel" to installResult.actionLabel,
                        "updateAvailable" to decision.updateAvailable,
                        "updateForceUpdate" to (offer?.forceUpdate == true),
                        "currentVersionLabel" to
                                if (currentVersionCode == BuildConfig.VERSION_CODE.toLong()) {
                                    BuildConfig.VERSION_NAME.ifBlank { currentVersionCode.toString() }
                                } else {
                                    currentVersionCode.toString()
                                },
                        "currentVersionCode" to currentVersionCode,
                        "updateDownloadUrl" to "",
                        "updateDownloadProgressToken" to
                                handsDeltaDownloadProgressToken(
                                        updateRoute = updateRoute,
                                        state = decision.state,
                                        targetVersionCode = decision.targetVersionCode
                                ),
                        "updateDownloadSizesResolved" to offerChecked,
                        "updateFullDownloadSizeBytes" to (displaySizes.fullSizeBytes ?: 0L),
                        "updatePatchDownloadSizeBytes" to (displaySizes.patchSizeBytes ?: 0L),
                        "updateCheckedAtLabel" to System.currentTimeMillis().toString(),
                        "updateCheckErrorCode" to errorCode.orEmpty()
                ) + handsDeltaUpdateTargetPayload(target = target, offer = offer)
    }

    private fun HandsUpdateBridgeDecision.toHandsInstallResult(
            errorCode: String?,
            presentation: HandsDeltaInstallPresentation
    ): HandsInstallResult =
            when (presentation) {
                // Worded as the full-APK route says it (HandsUpdateDownload.toInstallResult).
                HandsDeltaInstallPresentation.PermissionRequired ->
                        HandsInstallResult(
                                statusLabel = "Permission required",
                                detail = RaftHostStrings.appUpdateInstallPermissionRequired(),
                                actionLabel = "Install",
                                errorCode = errorCode
                        )
                HandsDeltaInstallPresentation.InstallUnsupported ->
                        HandsInstallResult(
                                statusLabel = "Install failed",
                                detail = RaftHostStrings.appUpdateInstallerFailed(),
                                actionLabel = "Install",
                                errorCode = errorCode
                        )
                HandsDeltaInstallPresentation.AsReported -> toHandsInstallResult(errorCode)
            }

    private fun HandsUpdateBridgeDecision.toHandsInstallResult(errorCode: String?): HandsInstallResult =
            when (state) {
                SharedSettingsUpdateTransactionState.Idle ->
                        HandsInstallResult(statusLabel = "Ready", actionLabel = "Download", errorCode = errorCode)
                SharedSettingsUpdateTransactionState.Checking ->
                        HandsInstallResult(statusLabel = "Checking", actionLabel = "Checking", errorCode = errorCode)
                SharedSettingsUpdateTransactionState.Patching ->
                        HandsInstallResult(statusLabel = "Preparing", actionLabel = "Preparing", errorCode = errorCode)
                SharedSettingsUpdateTransactionState.Downloading ->
                        HandsInstallResult(statusLabel = "Downloading", actionLabel = "Downloading", errorCode = errorCode)
                SharedSettingsUpdateTransactionState.ReadyToInstall,
                SharedSettingsUpdateTransactionState.InstallerOpened,
                SharedSettingsUpdateTransactionState.ReadyToRestart ->
                        HandsInstallResult(statusLabel = "Install", actionLabel = "Install", errorCode = errorCode)
                SharedSettingsUpdateTransactionState.Failed,
                SharedSettingsUpdateTransactionState.Stale ->
                        HandsInstallResult(statusLabel = "Download", actionLabel = "Download", errorCode = errorCode)
                SharedSettingsUpdateTransactionState.Installed ->
                        HandsInstallResult(statusLabel = "Installed", actionLabel = "Installed", errorCode = errorCode)
                SharedSettingsUpdateTransactionState.Unknown ->
                        HandsInstallResult(statusLabel = "Ready", actionLabel = "Download", errorCode = errorCode)
            }

    /**
     * Install on the Hands delta route (Alpha, Preview, and Main). While Raft may not install apps
     * the SDK (0.14+) opens nothing and another install() only checks Hands again
     * ([handsDeltaInstallPermissionDecision]), so a waiting APK leads to the "Install unknown apps"
     * switch instead, and so does an install() whose patch finished inside the call. One tap at a
     * time: a concurrent one only reads the live status.
     */
    private suspend fun installHandsDeltaUpdate(checker: UpdateChecker, languageTag: String): HandsUpdateStatus {
        val activityRef = WeakReference(activity)
        return runDetachedHandsDeltaInstall(
                installScope = handsDownloadCompleteScope,
                owner = handsDeltaUpdateCallOwner,
                install = {
                    if (!checker.canInstallUpdates()) {
                        val current = checker.status()
                        if (handsDeltaInstallPermission(current, checker).openPermissionSettings) {
                            requestHandsDeltaInstallPermission(
                                    source = "install_tap",
                                    status = current,
                                    hostActivity = activityRef.get()
                            )
                            return@runDetachedHandsDeltaInstall current
                        }
                    }
                    val installed = checker.install(languageTag)
                    if (handsDeltaInstallPermission(installed, checker).openPermissionSettings) {
                        requestHandsDeltaInstallPermission(
                                source = "install_result",
                                status = installed,
                                hostActivity = activityRef.get()
                        )
                    }
                    installed
                },
                onBusy = { checker.statusUpdates().first() },
                onDetachedError = { error ->
                    RaftAppLog.w(
                            "SlockHandsUpdate",
                            "install_detached_failed error=${error.javaClass.simpleName} message=${error.message ?: "-"}"
                    )
                }
        )
    }

    private suspend fun readHandsDeltaDownloadProgress(token: String): Map<String, Any>? {
        val updateRoute = handsUpdateRouteForRuntime(appContext)
        if (!updateRoute.deltaEnabled) return null
        val checker =
                handsDeltaUpdateChecker(
                        context = appContext,
                        updateRoute = updateRoute,
                        arch = handsUpdateArch(appContext),
                        deviceId = HandsDeviceId.get(appContext),
                        languageTag =
                                handsUpdateLanguageTag(
                                        appLanguageTag = RaftHostStrings.appLocaleLanguageTag(),
                                        systemLanguageTag = Locale.getDefault().toLanguageTag()
                                )
                )
        val status =
                runCatching { checker.statusUpdates().first() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrNull()
                        ?: return null
        return handsDeltaProgressPayload(token = token, status = status)
    }

    private fun handsDeltaInstallPermission(
            status: HandsUpdateStatus,
            checker: UpdateChecker
    ): HandsDeltaInstallPermissionDecision =
            handsDeltaInstallPermissionDecision(
                    state = SharedSettingsUpdateTransactionState.fromWire(status.state.wireValue),
                    errorCode = status.errorCode,
                    canInstall = checker.canInstallUpdates(),
                    permissionDeclared = AndroidPackageInstallPermission.isDeclared(appContext)
            )

    /**
     * Leads to Raft's "Install unknown apps" switch through the explained prompt, and just before the
     * page opens keeps "reopen the installer when Raft is back" ([RaftAppUpdatePermissionResume]):
     * Android restarts Raft when the switch changes; [resumeHandsDeltaInstallAfterPermission] reads it.
     */
    private fun requestHandsDeltaInstallPermission(
            source: String,
            status: HandsUpdateStatus,
            hostActivity: Activity? = activity
    ) {
        val detail = "source=$source state=${status.state.wireValue} target=${status.targetVersionCode ?: 0L}"
        val requested =
                AndroidPackageInstallPermission.requestUnknownSourcesSettings(
                        context = appContext,
                        activity = hostActivity,
                        logPrefix = "app_update_install_permission",
                        beforeOpenSettings = { RaftAppUpdatePermissionResume.repository.mark() },
                        record = { line -> RaftAppLog.w("SlockHandsUpdate", "$line $detail") }
                )
        RaftAppLog.w("SlockHandsUpdate", "install_permission_required $detail requested=$requested")
    }

    private fun maybeStartHandsFullApkWifiPreload(
            response: UpdateCheckResponse,
            arch: String?,
            transactionState: SharedSettingsUpdateTransactionState,
    ) {
        val latestVersionCode = response.latest?.version_code ?: response.latest_version_code ?: 0L
        if (latestVersionCode <= 0L || response.asset == null) return
        handsDownloadCompleteScope.launch {
            val (unmeteredWifi, batteryNotLow) = readHandsWifiPreloadDeviceConditions(appContext)
            val decision =
                    decideHandsWifiPreload(
                            HandsWifiPreloadContext(
                                    apkUpdateEnabled = BuildConfig.HANDS_APK_UPDATE_ENABLED,
                                    automaticAllowed = RaftServicesPrivacyGate.allowsAutomatic(),
                                    unmeteredWifi = unmeteredWifi,
                                    batteryNotLow = batteryNotLow,
                                    updateAvailable = true,
                                    currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
                                    latestVersionCode = latestVersionCode,
                                    transactionState = transactionState,
                                    alreadyAttemptedVersionCode = wifiPreloadAttemptedVersionCode,
                            )
                    )
            if (decision != HandsWifiPreloadDecision.Preload) {
                RaftAppLog.d(
                        "SlockHandsUpdate",
                        "wifi_preload_skipped mode=full_apk latest=$latestVersionCode reason=${decision.diagnosticReason}"
                )
                return@launch
            }
            synchronized(handsUpdateDownloadLock) {
                if (wifiPreloadAttemptedVersionCode == latestVersionCode) return@launch
                val existing = currentHandsDownload(response, arch)
                if (existing != null) {
                    val existingStatus = existing.status()
                    if (
                        existingStatus == DownloadManager.STATUS_SUCCESSFUL ||
                        existingStatus == DownloadManager.STATUS_PENDING ||
                        existingStatus == DownloadManager.STATUS_RUNNING ||
                        existingStatus == DownloadManager.STATUS_PAUSED
                    ) {
                        return@launch
                    }
                    handsUpdateDownloads.remove(existing.key)
                }
                wifiPreloadAttemptedVersionCode = latestVersionCode
                runCatching {
                    enqueueHandsApkInstall(
                            response = response,
                            arch = arch,
                            autoOpenInstaller = false,
                            unmeteredWifiOnly = true,
                    )
                }.onSuccess { download ->
                    RaftAppLog.infoAlways(
                            "SlockHandsUpdate",
                            "wifi_preload_queued mode=full_apk latest=$latestVersionCode downloadId=${download.downloadId}"
                    )
                    emitHandsUpdateStatusEvent()
                }.onFailure { error ->
                    RaftAppLog.w(
                            "SlockHandsUpdate",
                            "wifi_preload_enqueue_failed mode=full_apk latest=$latestVersionCode error=${error.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    private fun handsDeltaSilentPrepareIfSupported(
            checker: UpdateChecker,
            languageTag: String,
            updateRoute: HandsUpdateRoute,
            currentVersionCode: Long,
            latestVersionCode: Long,
            updateAvailable: Boolean,
            transactionState: SharedSettingsUpdateTransactionState,
    ) {
        if (!updateRoute.deltaEnabled || !updateAvailable || latestVersionCode <= 0L) return
        handsDownloadCompleteScope.launch {
            val (unmeteredWifi, batteryNotLow) = readHandsWifiPreloadDeviceConditions(appContext)
            val decision =
                    decideHandsWifiPreload(
                            HandsWifiPreloadContext(
                                    apkUpdateEnabled = BuildConfig.HANDS_APK_UPDATE_ENABLED,
                                    automaticAllowed = RaftServicesPrivacyGate.allowsAutomatic(),
                                    unmeteredWifi = unmeteredWifi,
                                    batteryNotLow = batteryNotLow,
                                    updateAvailable = updateAvailable,
                                    currentVersionCode = currentVersionCode,
                                    latestVersionCode = latestVersionCode,
                                    transactionState = transactionState,
                                    alreadyAttemptedVersionCode = wifiPreloadAttemptedVersionCode,
                            )
                    )
            if (decision != HandsWifiPreloadDecision.Preload) {
                RaftAppLog.d(
                        "SlockHandsUpdate",
                        "wifi_preload_skipped mode=${updateRoute.mode} latest=$latestVersionCode reason=${decision.diagnosticReason}"
                )
                return@launch
            }
            // Hands Android SDK 0.15.1+ UpdateChecker.prepare(languageTag) downloads/patches and
            // verifies the target APK to READY_TO_INSTALL without launching the system installer.
            var preparedStatus: HandsUpdateStatus? = null
            handsDeltaUpdateCallOwner.runIfEligible(eligible = true) {
                if (wifiPreloadAttemptedVersionCode == latestVersionCode) return@runIfEligible
                wifiPreloadAttemptedVersionCode = latestVersionCode
                RaftAppLog.infoAlways(
                        "SlockHandsUpdate",
                        "wifi_preload_delta_start mode=${updateRoute.mode} latest=$latestVersionCode language=$languageTag"
                )
                try {
                    preparedStatus = checker.prepare(languageTag)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    RaftAppLog.w(
                            "SlockHandsUpdate",
                            "wifi_preload_delta_failed mode=${updateRoute.mode} latest=$latestVersionCode " +
                                    "error=${error.javaClass.simpleName}"
                    )
                }
            }
            preparedStatus?.let { prepared ->
                RaftAppLog.infoAlways(
                        "SlockHandsUpdate",
                        "wifi_preload_delta_done mode=${updateRoute.mode} latest=$latestVersionCode " +
                                "state=${prepared.state.wireValue} target=${prepared.targetVersionCode ?: 0L} " +
                                "error=${prepared.errorCode.orEmpty()}"
                )
                prefetchReleaseNotesForVersion(
                    versionCode = prepared.targetVersionCode ?: latestVersionCode,
                    reason = "hands_delta_preload_done",
                )
                emitHandsUpdateStatusEvent()
            }
        }
    }

    private fun prefetchReleaseNotesForVersion(versionCode: Long, reason: String) {
        if (versionCode <= 0L) return
        val url =
            raftReleaseNotesUrlForVersion(
                versionCode = versionCode.toString(),
                systemLanguageTag = Locale.getDefault().toLanguageTag(),
            )
        if (!RaftReleaseNotesDocumentCache.isReleaseNotesUrl(url)) return
        handsDownloadCompleteScope.launch {
            val startedAt = System.currentTimeMillis()
            val cached = RaftReleaseNotesDocumentCache.shared(appContext).prefetch(url)
            RaftAppLog.record(
                "SlockReleaseNotes",
                "update_prefetch_result reason=$reason versionCode=$versionCode cached=$cached " +
                    "durationMs=${System.currentTimeMillis() - startedAt} " +
                    binaryDownloadUrlDiagnostics(url)
            )
        }
    }

    private suspend fun installHandsUpdate(
            response: UpdateCheckResponse,
            arch: String?
    ): HandsInstallResult {
        return runCatching {
                    synchronized(handsUpdateDownloadLock) {
                        val tracked = currentHandsDownload(response, arch)
                        if (tracked != null) {
                            val (status, reason) = tracked.statusAndReason()
                            when {
                                status == DownloadManager.STATUS_SUCCESSFUL -> {
                                    tracked.completed = true
                                    tracked.toInstallResult(appContext, source = "button")
                                }
                                shouldReplaceHandsDownloadOnExplicitInstall(
                                    status = status,
                                    reason = reason,
                                    unmeteredWifiOnly = tracked.unmeteredWifiOnly,
                                ) -> {
                                    RaftAppLog.infoAlways(
                                            "SlockHandsUpdate",
                                            "download_replace_existing key=${tracked.key} oldDownloadId=${tracked.downloadId} " +
                                                    "status=$status reason=${reason ?: -1} wifiOnly=${tracked.unmeteredWifiOnly}"
                                    )
                                    cancelHandsDownload(tracked)
                                    enqueueHandsApkInstall(
                                            response = response,
                                            arch = arch,
                                            autoOpenInstaller = true,
                                            unmeteredWifiOnly = false,
                                    ).toDownloadingInstallResult(response)
                                }
                                else -> {
                                    tracked.autoOpenOnComplete = true
                                    HandsInstallResult(
                                            statusLabel = "Downloading",
                                            detail = RaftHostStrings.appUpdateDownloading(),
                                            actionLabel = "Downloading",
                                            transactionState = SharedSettingsUpdateTransactionState.Downloading,
                                    )
                                }
                            }
                        } else {
                            enqueueHandsApkInstall(response, arch).toDownloadingInstallResult(response)
                        }
                    }
                }
                .getOrElse { error ->
                    RaftAppLog.infoAlways(
                            "SlockHandsUpdate",
                            "install_failed slug=${BuildConfig.HANDS_APP_SLUG} latest=${response.latest?.version_code ?: 0} " +
                                    "error=${error.javaClass.simpleName} message=${error.message ?: "-"}"
                    )
                    HandsInstallResult(
                            statusLabel = "Install failed",
                            // The platform's own words (English) stay in the log above.
                            detail = RaftHostStrings.appUpdateInstallFailed(),
                            actionLabel = "Download",
                            errorCode = error.javaClass.simpleName,
                            transactionState = SharedSettingsUpdateTransactionState.Failed,
                            retryable = true,
                    )
                }
    }

    private fun enqueueHandsApkInstall(
            response: UpdateCheckResponse,
            arch: String?,
            autoOpenInstaller: Boolean = true,
            unmeteredWifiOnly: Boolean = false,
    ): HandsUpdateDownload {
        val latest = response.latest ?: error("Hands response did not include a latest release.")
        val asset = response.asset ?: error("Hands response did not include an APK asset.")
        val downloadUrl = asset.download_url
        require(downloadUrl.startsWith("http://") || downloadUrl.startsWith("https://")) {
            "Can only download HTTP/HTTPS URIs: $downloadUrl"
        }
        val downloadManager =
                ContextCompat.getSystemService(appContext, DownloadManager::class.java)
                        ?: error("DownloadManager not available")
        val fileName = handsApkDownloadFileName(latest.version_code)
        val key = response.handsDownloadKey(arch)
        val title =
                buildString {
                    // The launcher label ("Raft Alpha" on the alpha build), as the system download row shows it.
                    append(appContext.getString(R.string.app_name))
                    latest.version.takeIf { it.isNotBlank() }?.let { append(" ").append(it) }
                }
        // AndroidManifest.xml intentionally omits DOWNLOAD_WITHOUT_NOTIFICATION (VISIBILITY_HIDDEN
        // would throw SecurityException). Silent Wi-Fi preloads use VISIBILITY_VISIBLE so no
        // completed-download notification lingers once ready; user-started downloads keep
        // VISIBILITY_VISIBLE_NOTIFY_COMPLETED.
        val notificationVisibility =
                if (autoOpenInstaller) {
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                } else {
                    DownloadManager.Request.VISIBILITY_VISIBLE
                }
        val request =
                DownloadManager.Request(Uri.parse(downloadUrl))
                        .setTitle(title)
                        .setDescription("Downloading latest version...")
                        .setNotificationVisibility(notificationVisibility)
                        .setAllowedOverMetered(!unmeteredWifiOnly)
                        .setAllowedOverRoaming(!unmeteredWifiOnly)
                        .setMimeType(ANDROID_PACKAGE_ARCHIVE_MIME_TYPE)
                        .setDestinationInExternalFilesDir(appContext, Environment.DIRECTORY_DOWNLOADS, fileName)
        if (unmeteredWifiOnly) {
            request.setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI)
        }
        val downloadId = AtomicLong(-1L)
        val handled = AtomicBoolean(false)
        val receiver =
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        val completedId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                        val expectedId = downloadId.get()
                        if (expectedId < 0L || completedId != expectedId) return
                        if (!handled.compareAndSet(false, true)) return
                        val self = this
                        val pendingResult = goAsync()
                        val finished = AtomicBoolean(false)
                        fun finishOnce() {
                            if (finished.compareAndSet(false, true)) {
                                runCatching { pendingResult?.finish() }
                            }
                        }
                        try {
                            handsDownloadCompleteScope.launch {
                                try {
                                    runCatching { appContext.unregisterReceiver(self) }
                                    val status = handsDownloadStatus(downloadManager, completedId)
                                    val download = handsUpdateDownloads[key]?.takeIf { it.downloadId == completedId }
                                    if (download == null) {
                                        return@launch
                                    }
                                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                        download.completed = true
                                        if (download.autoOpenOnComplete) {
                                            RaftAppLog.infoAlways(
                                                    "SlockHandsUpdate",
                                                    "download_ready downloadId=$completedId latest=${latest.version_code}"
                                            )
                                            openHandsDownloadedApkOrRequestPermissionAsync(
                                                    context = appContext,
                                                    download = download,
                                                    source = "download_complete"
                                            )
                                        } else {
                                            RaftAppLog.infoAlways(
                                                    "SlockHandsUpdate",
                                                    "wifi_preload_ready downloadId=$completedId latest=${latest.version_code}"
                                            )
                                        }
                                    } else {
                                        download.failed = true
                                        RaftAppLog.infoAlways(
                                                "SlockHandsUpdate",
                                                "download_failed downloadId=$completedId status=$status"
                                        )
                                    }
                                    emitHandsUpdateStatusEvent()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (throwable: Throwable) {
                                    handsUpdateDownloads[key]?.takeIf { it.downloadId == completedId }?.failed = true
                                    RaftAppLog.infoAlways(
                                            "SlockHandsUpdate",
                                            "download_complete_failed downloadId=$completedId error=${throwable.javaClass.simpleName}"
                                    )
                                    runCatching { emitHandsUpdateStatusEvent() }
                                } finally {
                                    finishOnce()
                                }
                            }
                        } catch (throwable: Throwable) {
                            finishOnce()
                            throw throwable
                        }
                    }
                }
        ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                ContextCompat.RECEIVER_EXPORTED
        )
        try {
            val enqueuedId = downloadManager.enqueue(request)
            val download =
                    HandsUpdateDownload(
                            key = key,
                            versionCode = latest.version_code,
                            downloadId = enqueuedId,
                            fileName = fileName,
                            downloadUrl = downloadUrl,
                            arch = arch.orEmpty(),
                            downloadManager = downloadManager,
                            unmeteredWifiOnly = unmeteredWifiOnly,
                            completionReceiver = receiver,
                            autoOpenOnComplete = autoOpenInstaller,
                    )
            // Register before publishing downloadId so an immediate ACTION_DOWNLOAD_COMPLETE broadcast
            // always finds the tracked entry.
            handsUpdateDownloads[key] = download
            downloadId.set(enqueuedId)
            return download
        } catch (error: Throwable) {
            runCatching { appContext.unregisterReceiver(receiver) }
            throw error
        }
    }

    private fun cancelHandsDownload(tracked: HandsUpdateDownload) {
        handsUpdateDownloads.remove(tracked.key, tracked)
        tracked.completionReceiver?.let { receiver ->
            runCatching { appContext.unregisterReceiver(receiver) }
        }
        runCatching { tracked.downloadManager.remove(tracked.downloadId) }
    }

    private fun currentHandsDownloadResult(response: UpdateCheckResponse, arch: String?): HandsInstallResult {
        val tracked = handsUpdateDownloads[response.handsDownloadKey(arch)] ?: return HandsInstallResult()
        val status = if (tracked.failed) DownloadManager.STATUS_FAILED else tracked.status()
        return when (status) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                tracked.completed = true
                HandsInstallResult(
                        statusLabel = "Install",
                        detail = RaftHostStrings.appUpdateDownloaded(),
                        actionLabel = "Install",
                        transactionState = SharedSettingsUpdateTransactionState.ReadyToInstall,
                        retryable = true,
                )
            }
            DownloadManager.STATUS_PENDING,
            DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PAUSED ->
                if (
                    shouldExposeHandsDownloadAsDownloading(
                        status = status,
                        unmeteredWifiOnly = tracked.unmeteredWifiOnly,
                        autoOpenOnComplete = tracked.autoOpenOnComplete,
                    )
                ) {
                    HandsInstallResult(
                            statusLabel = "Downloading",
                            detail = RaftHostStrings.appUpdateDownloading(),
                            actionLabel = "Downloading",
                            transactionState = SharedSettingsUpdateTransactionState.Downloading,
                    )
                } else {
                    HandsInstallResult()
                }
            else -> {
                HandsInstallResult(
                    statusLabel = "Failed", actionLabel = "Download",
                    errorCode = "settings_hands_update_download_failed",
                    transactionState = SharedSettingsUpdateTransactionState.Failed,
                    retryable = true,
                )
            }
        }
    }

    private fun currentHandsDownload(response: UpdateCheckResponse, arch: String?): HandsUpdateDownload? {
        val key = response.handsDownloadKey(arch)
        val tracked =
                handsUpdateDownloads[key]
                        ?: run {
                            if (handsUpdateDownloads.isNotEmpty()) {
                                RaftAppLog.infoAlways(
                                        "SlockHandsUpdate",
                                        "download_state_miss key=$key tracked=${handsUpdateDownloads.size}"
                                )
                            }
                            return null
                        }
        if (tracked.failed) {
            handsUpdateDownloads.remove(key)
            return null
        }
        return tracked
    }

    private fun HandsUpdateDownload.toDownloadingInstallResult(response: UpdateCheckResponse): HandsInstallResult {
        RaftAppLog.infoAlways(
                "SlockHandsUpdate",
                "download_queued slug=${BuildConfig.HANDS_APP_SLUG} latest=${response.latest?.version_code ?: 0} assetSize=${response.asset?.size_bytes ?: 0} downloadId=$downloadId"
        )
        emitHandsUpdateStatusEvent()
        return HandsInstallResult(
                statusLabel = "Downloading",
                detail = RaftHostStrings.appUpdateDownloading(),
                actionLabel = "Downloading",
                transactionState = SharedSettingsUpdateTransactionState.Downloading,
        )
    }

    private fun UpdateCheckResponse.handsDownloadKey(arch: String?): String =
            handsUpdateDownloadKey(
                    slug = BuildConfig.HANDS_APP_SLUG,
                    channel = channel,
                    versionCode = latest?.version_code ?: latest_version_code ?: 0L,
                    arch = arch
            )

    private fun HandsUpdateDownload.toInstallResult(context: Context, source: String): HandsInstallResult =
            when (openHandsDownloadedApkOrRequestPermission(context, this, source)) {
                HANDS_INSTALL_OPENED ->
                    HandsInstallResult(
                            statusLabel = "Install",
                            detail = RaftHostStrings.appUpdateInstallerOpened(),
                            actionLabel = "Install",
                            transactionState = SharedSettingsUpdateTransactionState.InstallerOpened,
                            retryable = true,
                    )
                HANDS_INSTALL_PERMISSION_REQUIRED ->
                    HandsInstallResult(
                            statusLabel = "Permission required",
                            detail = RaftHostStrings.appUpdateInstallPermissionRequired(),
                            actionLabel = "Install",
                            errorCode = "install_permission_required",
                            transactionState = SharedSettingsUpdateTransactionState.ReadyToInstall,
                            retryable = true,
                    )
                else ->
                    HandsInstallResult(
                            statusLabel = "Install failed",
                            detail = RaftHostStrings.appUpdateInstallerFailed(),
                            actionLabel = "Install",
                            errorCode = "install_intent_failed",
                            transactionState = SharedSettingsUpdateTransactionState.ReadyToInstall,
                            retryable = true,
                    )
            }

    private fun handsDownloadStatus(downloadManager: DownloadManager, downloadId: Long): Int {
        val cursor = downloadManager.query(DownloadManager.Query().setFilterById(downloadId)) ?: return DownloadManager.STATUS_FAILED
        cursor.use {
            if (!it.moveToFirst()) return DownloadManager.STATUS_FAILED
            val index = it.getColumnIndex(DownloadManager.COLUMN_STATUS)
            return if (index >= 0) it.getInt(index) else DownloadManager.STATUS_FAILED
        }
    }

    private data class HandsInstallResult(
            val statusLabel: String = "",
            val detail: String = "",
            val actionLabel: String = "",
            val errorCode: String? = null,
            val transactionState: SharedSettingsUpdateTransactionState = SharedSettingsUpdateTransactionState.Unknown,
            val retryable: Boolean = false,
    )

    private fun UpdateCheckResponse.handsStatusLabel(): String =
            if (requireUpdate() != null) "Update available" else "Current"

    private fun UpdateCheckResponse.handsDetail(displaySizes: HandsUpdateDisplaySizes): String =
            RaftHostStrings.appUpdateDetail(
                    updateAvailable = requireUpdate() != null,
                    sizeLabel = displaySizes.downloadSizeBytes?.hostSizeLabel()
            )

    private suspend fun setApiEnvironment(request: JSONObject): Map<String, Any> {
        val environmentKey = request.optString("environmentKey")
        val store = AndroidApiServerEnvironmentStore(appContext)
        val current = store.current()
        val customCandidate =
                if (environmentKey == AndroidApiServerEnvironmentStore.CustomKey) {
                    AndroidApiServerEnvironment(
                            key = environmentKey,
                            label = request.optString("environmentLabel").ifBlank { "Custom" },
                            apiBaseUrl = request.optString("apiBaseUrl"),
                            socketBaseUrl = request.optString("socketBaseUrl"),
                            webUrl = request.optString("webUrl")
                    )
                } else {
                    null
                }
        val target =
                if (customCandidate != null) {
                    store.resolve(customCandidate)
                } else {
                    store.resolveSelection(environmentKey)
                }
                        ?: return mapOf("status" to "error", "code" to "settings_developer_environment_unknown")
        val authStore = KeyValueAuthSessionStore(androidMMKVAuthKeyValueStore(appContext))
        val switch =
                switchApiEnvironment(
                        current = current,
                        target = target,
                        beforePersist = { before, _ ->
                            val session =
                                    try {
                                        authStore.readSession()
                                    } catch (cancellation: CancellationException) {
                                        throw cancellation
                                    } catch (_: Throwable) {
                                        null
                                    }
                            if (session != null) {
                                revokeAuthSessionAtBaseUrlBestEffort(
                                        apiBaseUrl = before.apiBaseUrl,
                                        session = session,
                                        diagnosticsLogger = { message ->
                                            RaftAppLog.record("SlockDeveloper", message)
                                        },
                                        source = "android_api_environment_changed",
                                )
                            }
                        },
                        persist = {
                            if (customCandidate != null) {
                                store.save(customCandidate)
                            } else {
                                store.select(environmentKey)
                            }
                        },
                        authStore = authStore
                ) { before, after ->
                    handsUpdateStatusCoalescer.invalidate()
                    RaftShareSuggestionsHostProvider.clear("api_environment_changed")
                    AndroidAppScopeRealtimeOwner.disconnectForSessionEnd("api_environment_changed")
                    RaftAppLog.record(
                            "SlockDeveloper",
                            "api_environment_changed from=${before.key} to=${after.key}"
                    )
                }
                        ?: return mapOf("status" to "error", "code" to "settings_developer_environment_unknown")
        val after = switch.after
        val changed = switch.changed
        if (changed) {
            clearRaftWebViewAuthStorageBestEffort(
                    diagnosticsLogger = { message -> RaftAppLog.record("SlockDeveloper", message) },
                    source = "android_api_environment_changed",
            )
        }
        return loadSettingsDeveloper(
                feedback =
                        if (changed) {
                            "API server switched to ${after.label}. Sign in again to use this environment."
                        } else {
                            "${after.label} is already selected."
                        }
        )
    }

    private fun onApiEnvironmentChanged(request: JSONObject): Map<String, Any> {
        AndroidAppScopeRealtimeOwner.disconnectForSessionEnd("api_environment_changed")
        RaftAppLog.record(
                "SlockDeveloper",
                "api_environment_changed from=${request.optString("beforeEnvironmentKey")} to=${request.optString("afterEnvironmentKey")}"
        )
        return mapOf("status" to "ok")
    }

    private fun loadSettingsDiagnostics(): Map<String, Any> {
        ProcessDiagnosticFeatureFlagOverrides.registry.configureEntitlement(
                BuildConfig.READ_STATE_DIAGNOSTIC_OVERRIDE_ENABLED
        )
        val entries =
                JSONArray().also { array ->
                    val journalEntries = RaftAuthCriticalJournal.recentEntries(appContext)
                    journalEntries.forEach { entry ->
                        array.put(
                                JSONObject()
                                        .put("timestampLabel", entry.timestampLabel)
                                        .put("tag", "${entry.tag}/${entry.event}")
                                        .put("message", entry.message)
                        )
                    }
                    if (journalEntries.isEmpty()) {
                        array.put(
                                JSONObject()
                                        .put("timestampLabel", System.currentTimeMillis().toString())
                                        .put("tag", "SlockAuth")
                                        .put("message", "No auth critical events have been recorded yet.")
                        )
                    }
                }
        return mapOf(
                "status" to "ok",
                "entriesJson" to entries.toString(),
                "readStateV1DiagnosticJson" to
                        ProcessReadStateV1DiagnosticOverride.controller.snapshot().toRedactedJson().toString(),
                "diagnosticFeatureFlagOverridesJson" to
                        ProcessDiagnosticFeatureFlagOverrides.registry.snapshots().toRedactedJson().toString()
        )
    }

    private fun setDiagnosticFeatureFlagOverride(request: JSONObject): Map<String, Any> {
        ProcessDiagnosticFeatureFlagOverrides.registry.configureEntitlement(
                BuildConfig.READ_STATE_DIAGNOSTIC_OVERRIDE_ENABLED
        )
        val key = request.optString("key").trim()
        val mode =
                when (request.optString("mode")) {
                    "force_off" -> DiagnosticFeatureFlagOverrideMode.ForceOff
                    "force_on" -> DiagnosticFeatureFlagOverrideMode.ForceOn
                    "server" -> DiagnosticFeatureFlagOverrideMode.Server
                    else -> return mapOf("status" to "error", "code" to "diagnostic_feature_flag_override_mode_unknown")
                }
        return when (val result = ProcessDiagnosticFeatureFlagOverrides.registry.setMode(key, mode)) {
            is DiagnosticFeatureFlagOverrideMutationResult.Applied -> {
                val snapshot = result.snapshot
                RaftAppLog.record(
                        "DiagnosticFeatureFlagOverride",
                        "source=diagnostic_override key=${snapshot.key} mode=${snapshot.mode.name} " +
                                "scope=${snapshot.boundScope?.toStableRedactedLabel() ?: "none"}"
                )
                mapOf(
                        "status" to "ok",
                        "diagnosticFeatureFlagOverridesJson" to
                                ProcessDiagnosticFeatureFlagOverrides.registry.snapshots().toRedactedJson().toString()
                )
            }
            is DiagnosticFeatureFlagOverrideMutationResult.Rejected ->
                mapOf(
                        "status" to "error",
                        "code" to result.code,
                        "diagnosticFeatureFlagOverridesJson" to
                                ProcessDiagnosticFeatureFlagOverrides.registry.snapshots().toRedactedJson().toString()
                )
        }
    }

    private data class DiagnosticsFeedbackFile(val file: File, val summaryText: String)

    /**
     * Submit in-app feedback to the Hands ticket system (kind=bug) with the
     * diagnostics archive attached. Returns status=ok when the ticket was
     * created so the settings UI can confirm.
     */
    private suspend fun submitFeedbackToHands(request: JSONObject? = null): Map<String, Any> {
        RaftAppLog.record(
                "SlockDiagnostics",
                "hands_feedback_submit_enter source=${if (request != null) "shared" else "native_prompt"} " +
                        "messageLength=${request?.optString("message")?.length ?: 0} " +
                        "fileCount=${request?.optJSONArray("files")?.length() ?: 0}"
        )
        val description = request?.optString("message")?.trim()?.takeIf { it.isNotBlank() }
            ?: promptFeedbackDescription()
            ?: return mapOf("status" to "cancelled").also {
                RaftAppLog.record("SlockDiagnostics", "hands_feedback_submit_cancelled reason=blank_or_cancelled")
            }
        val userFilesResult =
                withContext(Dispatchers.IO) {
                    runCatching { request?.optJSONArray("files").toFeedbackAttachmentFiles() }
                }
        val userFiles =
                userFilesResult.getOrElse { throwable ->
                    RaftAppLog.record(
                            "SlockDiagnostics",
                            "hands_feedback_attachment_prepare_failed error=${throwable.javaClass.simpleName} message=${throwable.message ?: "-"}"
                    )
                    return mapOf<String, Any>(
                            "status" to "error",
                            "code" to feedbackAttachmentPrepareErrorCode(throwable),
                            "message" to (throwable.message ?: "Unable to read feedback attachment")
                    )
                }
        val diagnosticsFile =
                if (HandsFeedbackAttachmentPolicy.canAttachDiagnostics(userFiles)) {
                    withContext(Dispatchers.IO) { prepareOptionalDiagnosticsFeedbackFile() }
                } else {
                    null
                }
        var attachments = HandsFeedbackAttachmentPolicy.selectAttachments(userFiles, diagnosticsFile)
        RaftAppLog.record(
                "SlockDiagnostics",
                "hands_feedback_submit_prepared messageLength=${description.length} " +
                        "userAttachmentCount=${userFiles.size} diagnosticsAttached=${diagnosticsFile != null} " +
                        "attachmentCount=${attachments.size}"
        )
        return runCatching {
            val feedbackClient = HandsFeedback(
                    context = appContext,
                    baseUrl = BuildConfig.HANDS_BASE_URL,
                    appSlug = BuildConfig.HANDS_APP_SLUG,
                    versionName = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE.toLong(),
                    channel = handsEffectiveReleaseChannelForRuntime(appContext),
                    clientKey = BuildConfig.HANDS_CLIENT_KEY,
            )
            val ticketId =
                    try {
                        attachments =
                                attachments.map(HandsFeedbackAttachmentPolicy::requireValidFile)
                        feedbackClient.submit(
                                message = description,
                                kind = "bug",
                                attachments = attachments,
                        )
                    } catch (throwable: Throwable) {
                        if (diagnosticsFile == null ||
                                !shouldRetryHandsFeedbackWithoutDiagnostics(throwable, diagnosticsFile)
                        ) {
                            throw throwable
                        }
                        attachments =
                                userFiles
                                        .take(HandsFeedbackAttachmentPolicy.maxAttachments)
                                        .map(HandsFeedbackAttachmentPolicy::requireValidFile)
                        RaftAppLog.record(
                                "SlockDiagnostics",
                                "hands_feedback_diagnostics_submit_skipped error=${throwable.javaClass.simpleName} " +
                                        "message=${throwable.message ?: "-"} retryAttachmentCount=${attachments.size}"
                        )
                        feedbackClient.submit(
                                message = description,
                                kind = "bug",
                                attachments = attachments,
                        )
                    }
            // Shareable reference the user can paste into the community channel.
            val attachmentNames = handsFeedbackAttachmentNames(attachments.map(File::getName))
            val shareText = buildHandsFeedbackShareText(ticketId, description, attachmentNames)
            withContext(Dispatchers.Main) {
                copyText("Hands feedback", shareText)
                showRaftHostToast(appContext, RaftHostStrings.feedbackCopiedMessage(), long = true)
            }
            RaftAppLog.record("SlockDiagnostics", "hands_feedback_submitted ticket=${ticketId.take(8)}")
            mapOf<String, Any>(
                    "status" to "ok",
                    "ticketId" to ticketId,
                    "shareText" to shareText,
                    "attachment_names" to attachmentNames
            )
        }.getOrElse {
            RaftAppLog.record(
                    "SlockDiagnostics",
                    "hands_feedback_submit_failed error=${it.javaClass.simpleName} message=${it.message ?: "-"}"
            )
            withContext(Dispatchers.Main) {
                showRaftHostToast(appContext, RaftHostStrings.feedbackFailedMessage(it.message), long = true)
            }
            mapOf<String, Any>(
                    "status" to "error",
                    "code" to handsFeedbackSubmitErrorCode(it),
                    "message" to (it.message ?: "feedback submission failed"),
            )
        }
    }

    private fun startFeedbackDiagnosticsUpload(
        request: JSONObject,
        callback: RaftBridgeCallback?,
    ) {
        // A diagnostics request has no useful owner without a callback. Do not generate or
        // upload a native archive that cannot deliver its terminal reference to the WebView.
        if (callback == null) return
        val requestId = request.optString("requestId").trim()
        val binding =
            FeedbackDiagnosticsBinding(
                accountId = request.optString("accountId").trim(),
                sessionGeneration = request.optLong("sessionGeneration", -1L),
                webViewGeneration = request.optLong("webViewGeneration", -1L),
            )
        // A replacement WebView/session can race a stale page's callback. Retire the old
        // transport before admitting the new binding so the single-request ledger remains
        // available to the replacement generation.
        feedbackDiagnosticsUploads.values.firstOrNull { it.binding != binding }?.let { stale ->
            cancelFeedbackDiagnosticsOperation(stale)
        }
        if (!feedbackDiagnosticsLifecycle.start(requestId, binding)) {
            RaftAppLog.w("SlockDiagnostics", "feedback_diagnostics_start_rejected requestId=$requestId")
            callback?.invoke(
                feedbackDiagnosticsEventPayload(
                    requestId,
                    binding,
                    type = "failed",
                    reason = FeedbackDiagnosticsFailureReason.GenerateFailed,
                    terminal = true,
                )
            )
            return
        }
        val uploader =
            HandsDiagnosticsPreupload(
                baseUrl = BuildConfig.HANDS_BASE_URL,
                appSlug = BuildConfig.HANDS_APP_SLUG,
                clientKey = BuildConfig.HANDS_CLIENT_KEY,
                httpClient = feedbackDiagnosticsHttpClient,
            )
        val operation = FeedbackDiagnosticsUpload(requestId, binding, uploader)
        feedbackDiagnosticsUploads[requestId] = operation
        val hostActivity = activity as? ComponentActivity
        if (hostActivity == null) {
            RaftAppLog.w("SlockDiagnostics", "feedback_diagnostics_no_activity requestId=$requestId")
            cancelFeedbackDiagnosticsOperation(operation)
            callback?.invoke(
                feedbackDiagnosticsEventPayload(
                    requestId,
                    binding,
                    type = "failed",
                    reason = FeedbackDiagnosticsFailureReason.GenerateFailed,
                    terminal = true,
                )
            )
            return
        }
        operation.job = hostActivity.lifecycleScope.launch {
            var archive: File? = null
            try {
                // Finish archive creation even if the lifecycle scope is cancelled so the path is
                // assigned and the finally block can delete the temporary file deterministically.
                val archiveFile = withContext(NonCancellable + Dispatchers.IO) { writeDiagnosticsFeedbackFile().file }
                archive = archiveFile
                val archiveSize = archiveFile.length()
                if (!feedbackDiagnosticsLifecycle.beginUpload(requestId, binding, archiveSize)) {
                    val reason =
                        if (archiveSize > FeedbackDiagnosticsLifecycle.MAX_BYTES) {
                            FeedbackDiagnosticsFailureReason.TooLarge
                        } else {
                            FeedbackDiagnosticsFailureReason.GenerateFailed
                        }
                    RaftAppLog.w(
                        "SlockDiagnostics",
                        "feedback_diagnostics_begin_upload_rejected requestId=$requestId " +
                            "reason=${reason.name.lowercase(Locale.US)} bytes=$archiveSize maxBytes=${FeedbackDiagnosticsLifecycle.MAX_BYTES}"
                    )
                    feedbackDiagnosticsLifecycle.failed(requestId, binding, reason)?.let { event ->
                        callback?.invoke(feedbackDiagnosticsEventPayload(event))
                    }
                    return@launch
                }
                val reference =
                    withContext(Dispatchers.IO) {
                        uploader.upload(archiveFile) { sent, total ->
                            hostActivity.runOnUiThread {
                                if (feedbackDiagnosticsLifecycle.phase(requestId, binding) == null) return@runOnUiThread
                                feedbackDiagnosticsLifecycle.progress(requestId, binding, sent, total)?.let { event ->
                                    callback?.invoke(feedbackDiagnosticsEventPayload(event))
                                }
                            }
                        }
                    }
                feedbackDiagnosticsLifecycle.done(requestId, binding, reference)?.let { event ->
                    callback?.invoke(feedbackDiagnosticsEventPayload(event))
                }
            } catch (_: CancellationException) {
                // Cancellation invalidates the ledger; never emit a late failed/done event.
                RaftAppLog.w(
                    "SlockDiagnostics",
                    "feedback_diagnostics_cancelled requestId=$requestId " +
                        "phase=${feedbackDiagnosticsLifecycle.phase(requestId, binding)?.name?.lowercase(Locale.US) ?: "cleared"}"
                )
            } catch (error: Throwable) {
                val reason =
                    when {
                        error is IllegalArgumentException && error.message.orEmpty().contains("size") ->
                            FeedbackDiagnosticsFailureReason.TooLarge
                        feedbackDiagnosticsLifecycle.phase(requestId, binding) ==
                                build.raft.app.FeedbackDiagnosticsRequestPhase.Preparing ->
                            FeedbackDiagnosticsFailureReason.GenerateFailed
                        else -> FeedbackDiagnosticsFailureReason.UploadFailed
                    }
                val statusSuffix =
                    if (error is HandsDiagnosticsPreuploadException) " status=${error.statusCode}" else ""
                val safeMessage =
                    build.raft.app.core.data.diagnostics.DiagnosticsSanitizer
                        .sanitize(error.message.orEmpty())
                        .replace(Regex("\\s+"), " ")
                        .take(160)
                RaftAppLog.w(
                    "SlockDiagnostics",
                    "feedback_diagnostics_failed requestId=$requestId reason=${reason.name.lowercase(Locale.US)} " +
                        "error=${error.javaClass.simpleName}$statusSuffix message=$safeMessage"
                )
                feedbackDiagnosticsLifecycle.failed(requestId, binding, reason)?.let { event ->
                    callback?.invoke(feedbackDiagnosticsEventPayload(event))
                }
            } finally {
                archive?.let { file -> withContext(NonCancellable + Dispatchers.IO) { runCatching { file.delete() } } }
                feedbackDiagnosticsUploads.remove(requestId, operation)
                operation.authMonitorJob?.cancel()
            }
        }
        monitorFeedbackDiagnosticsAuth(operation)
    }

    private fun monitorFeedbackDiagnosticsAuth(operation: FeedbackDiagnosticsUpload) {
        val hostActivity = activity as? ComponentActivity ?: return
        val authStore = KeyValueAuthSessionStore(androidMMKVAuthKeyValueStore(appContext))
        operation.authMonitorJob = hostActivity.lifecycleScope.launch {
            val initialAccount = withContext(Dispatchers.IO) { authStore.readSession()?.user?.id }
            if (initialAccount != operation.binding.accountId) {
                RaftAppLog.w(
                    "SlockDiagnostics",
                    "feedback_diagnostics_auth_cancelled requestId=${operation.requestId} " +
                        "reason=initial_account_mismatch hasSession=${initialAccount != null}"
                )
                cancelFeedbackDiagnosticsOperation(operation)
                return@launch
            }
            authStore.authSessionEvents.collect { event ->
                val currentAccount = withContext(Dispatchers.IO) { authStore.readSession()?.user?.id }
                val shouldCancel =
                    event is AuthSessionEvent.Cleared ||
                        event is AuthSessionEvent.Authenticated ||
                        currentAccount != operation.binding.accountId
                if (shouldCancel) {
                    val cancelReason =
                        when {
                            event is AuthSessionEvent.Cleared -> "session_cleared"
                            event is AuthSessionEvent.Authenticated -> "session_reauthenticated"
                            else -> "account_changed"
                        }
                    RaftAppLog.w(
                        "SlockDiagnostics",
                        "feedback_diagnostics_auth_cancelled requestId=${operation.requestId} reason=$cancelReason"
                    )
                    cancelFeedbackDiagnosticsOperation(operation)
                    return@collect
                }
            }
        }
    }

    private fun cancelFeedbackDiagnosticsUpload(
        request: JSONObject,
        callback: RaftBridgeCallback?,
    ) {
        val requestId = request.optString("requestId").trim()
        val binding =
            FeedbackDiagnosticsBinding(
                accountId = request.optString("accountId").trim(),
                sessionGeneration = request.optLong("sessionGeneration", -1L),
                webViewGeneration = request.optLong("webViewGeneration", -1L),
            )
        val operation = feedbackDiagnosticsUploads[requestId]
        val cancelled = feedbackDiagnosticsLifecycle.cancel(requestId, binding)
        if (cancelled && operation != null) {
            cancelFeedbackDiagnosticsOperation(operation)
        }
        callback?.invoke(
            mapOf(
                "status" to if (cancelled) "ok" else "ignored",
                "requestId" to requestId,
                "binding" to feedbackDiagnosticsBindingPayload(binding),
                "cancelled" to cancelled,
                "terminal" to true,
            )
        )
    }

    private fun cancelFeedbackDiagnosticsOperation(operation: FeedbackDiagnosticsUpload) {
        feedbackDiagnosticsLifecycle.cancel(operation.requestId, operation.binding)
        feedbackDiagnosticsUploads.remove(operation.requestId, operation)
        operation.uploader.cancel()
        operation.job?.cancel()
        operation.authMonitorJob?.cancel()
    }

    private fun feedbackDiagnosticsEventPayload(
        event: build.raft.app.FeedbackDiagnosticsLifecycleEvent,
    ): Map<String, Any> =
        when (event) {
            is build.raft.app.FeedbackDiagnosticsLifecycleEvent.Progress ->
                feedbackDiagnosticsEventPayload(
                    event.requestId,
                    event.binding,
                    type = "progress",
                    sent = event.sent,
                    total = event.total,
                    terminal = false,
                )
            is build.raft.app.FeedbackDiagnosticsLifecycleEvent.Done ->
                feedbackDiagnosticsEventPayload(
                    event.requestId,
                    event.binding,
                    type = "done",
                    reference = event.ref,
                    terminal = true,
                )
            is build.raft.app.FeedbackDiagnosticsLifecycleEvent.Failed ->
                feedbackDiagnosticsEventPayload(
                    event.requestId,
                    event.binding,
                    type = "failed",
                    reason = event.reason,
                    terminal = true,
                )
        }

    private fun feedbackDiagnosticsEventPayload(
        requestId: String,
        binding: FeedbackDiagnosticsBinding,
        type: String? = null,
        sent: Long? = null,
        total: Long? = null,
        reference: FeedbackDiagnosticsReference? = null,
        reason: FeedbackDiagnosticsFailureReason? = null,
        terminal: Boolean,
    ): Map<String, Any> =
        buildMap {
            put("status", "ok")
            put("requestId", requestId)
            put("binding", feedbackDiagnosticsBindingPayload(binding))
            put("terminal", terminal)
            type?.let { put("type", it) }
            sent?.let { put("sent", it) }
            total?.let { put("total", it) }
            reason?.let {
                put(
                    "reason",
                    when (it) {
                        FeedbackDiagnosticsFailureReason.GenerateFailed -> "generate_failed"
                        FeedbackDiagnosticsFailureReason.TooLarge -> "too_large"
                        FeedbackDiagnosticsFailureReason.UploadFailed -> "upload_failed"
                    },
                )
            }
            reference?.let {
                put(
                    "ref",
                    mapOf(
                        "r2_key" to it.r2Key,
                        "filename" to it.filename,
                        "content_type" to it.contentType,
                        "size" to it.size,
                    ),
                )
            }
        }

    private fun feedbackDiagnosticsBindingPayload(binding: FeedbackDiagnosticsBinding): Map<String, Any> =
        mapOf(
            "accountId" to binding.accountId,
            "sessionGeneration" to binding.sessionGeneration,
            "webViewGeneration" to binding.webViewGeneration,
        )

    private fun buildHandsFeedbackShareText(
            ticketId: String,
            description: String,
            attachmentNames: List<String>
    ): String {
        val updateRoute = handsUpdateRouteForRuntime(appContext)
        val environment = settingsFeedbackShareEnvironmentSection(buildSettingsDiagnosticsSummaryText())
        val utcTime =
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                        .apply { timeZone = TimeZone.getTimeZone("UTC") }
                        .format(Date())
        val localTime =
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
                        .format(Date())
        return formatHandsFeedbackShareText(
                ticketId = ticketId,
                description = description,
                environment = environment,
                utcTime = utcTime,
                localTime = localTime,
                feedbackAppSlug = BuildConfig.HANDS_APP_SLUG,
                feedbackChannel = handsEffectiveReleaseChannelForRuntime(appContext),
                updateRoute = updateRoute,
                deviceId = HandsDeviceId.get(appContext),
                attachmentNames = attachmentNames
        )
    }

    /** Native description prompt; returns null when cancelled or left blank. */
    private suspend fun promptFeedbackDescription(): String? {
        // AlertDialog needs a themed Activity context; appContext would crash and
        // the module itself is not a Context. No visible Activity → treat as cancelled.
        val host = activity ?: appContext as? Activity ?: return null
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                val input = EditText(host).apply {
                    hint = "Describe your feedback"
                    minLines = 3
                    setPadding(48, 32, 48, 32)
                }
                val dialog = AlertDialog.Builder(host)
                        .setTitle("Send feedback")
                        .setMessage("Your message plus device diagnostics will be sent to Hands. You'll get a copyable reference to share in the community.")
                        .setView(input)
                        .setPositiveButton("Send") { _, _ ->
                            val text = input.text?.toString()?.trim().orEmpty()
                            if (cont.isActive) cont.resume(text.ifBlank { null })
                        }
                        .setNegativeButton("Cancel") { _, _ ->
                            if (cont.isActive) cont.resume(null)
                        }
                        .setOnCancelListener {
                            if (cont.isActive) cont.resume(null)
                        }
                        .create()
                cont.invokeOnCancellation { runCatching { dialog.dismiss() } }
                dialog.show()
            }
        }
    }

    private fun writeDiagnosticsFeedbackFile(): DiagnosticsFeedbackFile {
        // The zip carries the logs themselves (app_logs/, auth_logs/): its summary points at them
        // instead of repeating them inline. This Feedback submit is the only path that sends logs.
        val summaryText = buildDiagnosticsFeedbackAttachmentSummaryText()
        val archive = RaftAndroidLocalDiagnostics.prepareDiagnosticsFeedbackArchive(appContext, summaryText)
        RaftAndroidLocalDiagnostics.uploadDiagnostics(
                context = appContext,
                attachment = archive,
                summary = "settings_feedback"
        )
        return DiagnosticsFeedbackFile(file = archive, summaryText = summaryText)
    }

    private fun prepareOptionalDiagnosticsFeedbackFile(): File? {
        return runCatching { writeDiagnosticsFeedbackFile().file }
                .getOrElse { throwable ->
                    RaftAppLog.record(
                            "SlockDiagnostics",
                            "hands_feedback_diagnostics_prepare_skipped error=${throwable.javaClass.simpleName} message=${throwable.message ?: "-"}"
                    )
                    null
                }
                ?.takeIf { file ->
                    val fits = file.length() in 1..HandsFeedbackAttachmentPolicy.maxAttachmentBytes
                    if (!fits) {
                        RaftAppLog.record(
                                "SlockDiagnostics",
                                "hands_feedback_diagnostics_attachment_skipped bytes=${file.length()} " +
                                        "max=${HandsFeedbackAttachmentPolicy.maxAttachmentBytes}"
                        )
                    }
                    fits
                }
    }

    private fun JSONArray?.toFeedbackAttachmentFiles(): List<File> {
        if (this == null) return emptyList()
        val files = mutableListOf<File>()
        for (index in 0 until length()) {
            if (files.size >= HandsFeedbackAttachmentPolicy.maxAttachments) break
            val fileJson = optJSONObject(index) ?: continue
            val fileName = fileJson.optString("fileName").ifBlank { "attachment-${index + 1}" }
            val mimeType = fileJson.optString("mimeType").ifBlank { "application/octet-stream" }
            val fileRef = fileJson.optString("fileRef").takeIf { it.isNotBlank() }
            val bodyBase64 = fileJson.optString("bodyBase64").takeIf { it.isNotBlank() }
            val file =
                    when {
                        bodyBase64 != null ->
                            writeHandsFeedbackBase64TempFile(
                                    fileName = fileName,
                                    mimeType = mimeType,
                                    bodyBase64 = bodyBase64,
                                    index = index
                            )
                        fileRef != null ->
                            copyHandsFeedbackFileRef(
                                    fileRef = fileRef,
                                    fileName = fileName,
                                    mimeType = mimeType,
                                    index = index
                            )
                        else -> null
                    }
            if (file != null) files.add(file)
        }
        return files
    }

    private fun promoteFeedbackDraftAttachments(request: JSONObject): Map<String, Any> {
        val filesJson = request.optJSONArray("files") ?: throw FeedbackAttachmentReadException("Missing files")
        val sources =
                buildList {
                    for (index in 0 until filesJson.length()) {
                        val file = filesJson.optJSONObject(index) ?: continue
                        add(
                                SettingsHandsFeedbackDraftAttachmentSource(
                                        id = file.optString("id"),
                                        fileName = file.optString("fileName").ifBlank { "attachment-${index + 1}" },
                                        mimeType = file.optString("mimeType").ifBlank { "application/octet-stream" },
                                        fileRef = file.optString("fileRef")
                                )
                        )
                    }
                }
        val storage = feedbackDraftAttachmentStorage()
        val promoted =
                storage.promoteGroup(
                        accountId = request.optString("accountId"),
                        groupId = request.optString("groupId"),
                        sources = sources,
                        maxBytes = request.optLong("maxBytes", 0L)
                )
        val files =
                JSONArray().also { array ->
                    promoted.forEach { file ->
                        array.put(
                                JSONObject()
                                        .put("id", file.id)
                                        .put("fileName", file.fileName)
                                        .put("mimeType", file.mimeType)
                                        .put("sizeBytes", file.sizeBytes)
                                        .put("previewUri", file.previewUri)
                                        .put("fileRef", file.fileRef)
                                        .put("source", "settings_feedback_draft")
                        )
                    }
                }
        return mapOf("status" to "ok", "files" to files)
    }

    private fun discardFeedbackDraftAttachments(request: JSONObject): Map<String, Any> {
        val refsJson = request.optJSONArray("fileRefs")
        val refs =
                buildList {
                    if (refsJson != null) {
                        for (index in 0 until refsJson.length()) {
                            refsJson.optString(index).takeIf(String::isNotBlank)?.let(::add)
                        }
                    }
                }
        feedbackDraftAttachmentStorage().discard(
                accountId = request.optString("accountId"),
                fileRefs = refs
        )
        return mapOf("status" to "ok")
    }

    private fun feedbackDraftAttachmentStorage(): SettingsHandsFeedbackDraftAttachmentStorage =
            SettingsHandsFeedbackDraftAttachmentStorage(
                    rootDirectory = File(appContext.filesDir, "settings-hands-feedback-drafts"),
                    openSource = { fileRef -> openHandsFeedbackFileRefStream(Uri.parse(fileRef)) }
            )

    private fun copyHandsFeedbackFileRef(
            fileRef: String,
            fileName: String,
            mimeType: String,
            index: Int
    ): File {
        val uri = Uri.parse(fileRef)
        if (uri.scheme.isNullOrBlank() || uri.scheme.equals("file", ignoreCase = true)) {
            val path = if (uri.scheme.isNullOrBlank()) fileRef else uri.path
                ?: throw FeedbackAttachmentReadException("No file path")
            return HandsFeedbackAttachmentPolicy.requireValidFile(File(path))
        }
        val target = createHandsFeedbackTempFile(fileName, mimeType, index)
        return try {
            openHandsFeedbackFileRefStream(uri).use { input ->
                target.outputStream().use { output ->
                    HandsFeedbackAttachmentPolicy.copyBounded(input, output)
                }
            }
            HandsFeedbackAttachmentPolicy.requireValidFile(target)
        } catch (throwable: Throwable) {
            runCatching { target.delete() }
            throw throwable
        }
    }

    private fun openHandsFeedbackFileRefStream(uri: Uri): java.io.InputStream {
        if (uri.toString().isBlank()) throw IOException("No readable feedback attachment")
        return if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: throw IOException("No file path")
            File(path).takeIf { it.isFile }?.inputStream()
                    ?: throw IOException("Unable to read feedback attachment")
        } else {
            appContext.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to read feedback attachment")
        }
    }

    private fun writeHandsFeedbackBase64TempFile(
            fileName: String,
            mimeType: String,
            bodyBase64: String,
            index: Int
    ): File {
        if (HandsFeedbackAttachmentPolicy.estimatedDecodedBase64Bytes(bodyBase64) >
                        HandsFeedbackAttachmentPolicy.maxAttachmentBytes
        ) {
            throw FeedbackAttachmentTooLargeException(HandsFeedbackAttachmentPolicy.maxAttachmentBytes)
        }
        val target = createHandsFeedbackTempFile(fileName, mimeType, index)
        return try {
            Base64InputStream(Base64StringInputStream(bodyBase64), Base64.DEFAULT).use { input ->
                target.outputStream().use { output ->
                    HandsFeedbackAttachmentPolicy.copyBounded(input, output)
                }
            }
            HandsFeedbackAttachmentPolicy.requireValidFile(target)
        } catch (throwable: Throwable) {
            runCatching { target.delete() }
            throw throwable
        }
    }

    private fun createHandsFeedbackTempFile(
            fileName: String,
            mimeType: String,
            index: Int
    ): File {
        val cacheDir = File(appContext.cacheDir, HANDS_FEEDBACK_ATTACHMENT_CACHE_DIR_NAME).apply { mkdirs() }
        cleanupHandsFeedbackAttachmentCache(cacheDir)
        val safeName = sanitizeHandsFeedbackFileName(fileName, mimeType, index)
        return File(cacheDir, "${System.currentTimeMillis()}-${System.nanoTime()}-$safeName")
    }

    private fun sanitizeHandsFeedbackFileName(fileName: String, mimeType: String, index: Int): String {
        val cleaned = fileName.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_', '.', '-')
                .take(80)
        val extension =
                cleaned.substringAfterLast('.', missingDelimiterValue = "")
                        .takeIf { it.isNotBlank() }
                        ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType).orEmpty()
        val base = cleaned.substringBeforeLast('.', missingDelimiterValue = cleaned).ifBlank { "attachment-${index + 1}" }
        return if (extension.isBlank()) base else "$base.$extension"
    }

    private fun cleanupHandsFeedbackAttachmentCache(cacheDir: File) {
        val now = System.currentTimeMillis()
        cacheDir.listFiles()
                ?.filter { file -> now - file.lastModified() > HANDS_FEEDBACK_ATTACHMENT_CACHE_MAX_AGE_MS }
                ?.forEach { file -> runCatching { file.delete() } }
    }

    private fun diagnosticsFeedbackMimeType(file: File): String =
            when (file.extension.lowercase()) {
                "zip" -> "application/zip"
                else -> "text/plain"
            }

    /** Compact Environment-only summary (used by Hands feedback share reference). */
    private fun buildSettingsDiagnosticsSummaryText(): String {
        val about = loadSettingsAbout()
        recordSettingsDiagnosticsEnvironment(about)
        return formatSettingsDiagnosticsSummaryText(about)
    }

    /** User-facing Settings copy/share text: Environment summary plus bounded sanitized recent logs. */
    private fun buildSettingsDiagnosticsCopyShareText(): String {
        val about = loadSettingsAbout()
        recordSettingsDiagnosticsEnvironment(about)
        val recentLogs =
            RaftAndroidLocalDiagnostics.exportRecentDiagnosticsText(
                context = appContext,
                maxChars = SETTINGS_DIAGNOSTICS_COPY_MAX_LOG_CHARS,
            )
        return formatSettingsDiagnosticsCopyShareText(
            about = about,
            recentLogs = recentLogs,
            hasFallbackDiagnosticsLogs = RaftAndroidLocalDiagnostics.hasFallbackDiagnosticsLogs(appContext),
        )
    }

    /** The summary written into the Feedback diagnostics zip, next to the log files it points at. */
    private fun buildDiagnosticsFeedbackAttachmentSummaryText(): String {
        val about = loadSettingsAbout()
        recordSettingsDiagnosticsEnvironment(about)
        val base = formatMergedSettingsDiagnosticsExportText(
                about = about,
                recentLogs = FeedbackZipRecentLogsPointer,
                hasFallbackDiagnosticsLogs = RaftAndroidLocalDiagnostics.hasFallbackDiagnosticsLogs(appContext)
        )
        val readState =
                ProcessReadStateV1DiagnosticOverride.controller.snapshot().toRedactedJson().toString(2)
        val featureFlags =
                ProcessDiagnosticFeatureFlagOverrides.registry.snapshots().toRedactedJson().toString(2)
        val realtimeSessions = AndroidAppScopeRealtimeOwner.realtimeSessionDiagnosticsText()
        return "$base\n\n=== DIAGNOSTIC FEATURE FLAG OVERRIDES (REDACTED) ===\n$featureFlags" +
                "\n\n=== READ STATE V1 DIAGNOSTIC (REDACTED) ===\n$readState" +
                "\n\n=== REALTIME SESSIONS ===\n$realtimeSessions"
    }

    private fun List<DiagnosticFeatureFlagOverrideSnapshot>.toRedactedJson(): JSONArray =
            JSONArray().also { array -> forEach { snapshot -> array.put(snapshot.toRedactedJson()) } }

    private fun DiagnosticFeatureFlagOverrideSnapshot.toRedactedJson(): JSONObject =
            JSONObject()
                    .put("key", key)
                    .put("supported", supported)
                    .put("scopeKind", scopeKind?.name ?: "unsupported")
                    .put("entitled", entitled)
                    .put("clientOverride", mode.name)
                    .put("expiresAtMillis", expiresAtMillis ?: 0L)
                    .put("clearReason", clearReason.orEmpty())
                    .put("observedScope", observedScope?.toStableRedactedLabel().orEmpty())
                    .put("boundScope", boundScope?.toStableRedactedLabel().orEmpty())
                    .put("serverEffective", lastDecision?.serverEffective?.toString().orEmpty())
                    .put("finalEffective", diagnosticFinalEffective()?.toString().orEmpty())
                    .put("precedence", diagnosticPrecedence())
                    .put("exactScopeMatched", lastDecision?.exactScopeMatched ?: false)
                    .put(
                            "evidence",
                            listOfNotNull(
                                    evidence.selectedScope?.let { scope ->
                                        "selected=${scope.toStableRedactedLabel()}"
                                    },
                                    evidence.witnessGeneration?.let { "generation=$it" },
                                    evidence.durableReadStateVersion?.let { version ->
                                        "durable=($version,${evidence.durableMaxReadSeq ?: "--"})"
                                    },
                                    evidence.latestAdjudication?.takeIf { it.isNotBlank() }?.let { "adjudication=$it" },
                                    evidence.destinationPublication?.takeIf { it.isNotBlank() }?.let { "publication=$it" },
                                    evidence.barrierState?.takeIf { it.isNotBlank() }?.let { "barrier=$it" },
                                    evidence.stalePublicationRejectedCount.takeIf { it > 0L }?.let { "staleRejected=$it" },
                            ).joinToString(" · ")
                    )

    private fun ReadStateV1DiagnosticOverrideSnapshot.toRedactedJson(): JSONObject =
            JSONObject()
                    .put("entitled", entitled)
                    .put("clientOverride", mode.name)
                    .put("expiresAtMillis", expiresAtMillis ?: 0L)
                    .put("clearReason", clearReason.orEmpty())
                    .put("observedScope", observedScope?.toStableRedactedLabel().orEmpty())
                    .put("boundScope", boundScope?.toStableRedactedLabel().orEmpty())
                    .put("serverEffective", lastDecision?.serverEffective?.toString().orEmpty())
                    .put("finalEffective", diagnosticFinalEffective()?.toString().orEmpty())
                    .put("precedence", diagnosticPrecedence())
                    .put("exactScopeMatched", lastDecision?.exactScopeMatched ?: false)
                    .put("selectedScope", selectedScope?.toStableRedactedLabel().orEmpty())
                    .put("witnessGeneration", witnessGeneration ?: 0L)
                    .put("durableReadStateVersion", durableReadStateVersion ?: 0L)
                    .put("durableMaxReadSeq", durableMaxReadSeq ?: -1L)
                    .put("latestAdjudication", latestAdjudication.orEmpty())
                    .put("destinationPublication", destinationPublication.orEmpty())
                    .put("barrierState", barrierState.orEmpty())
                    .put("stalePublicationRejectedCount", stalePublicationRejectedCount)

    private fun DiagnosticFeatureFlagOverrideSnapshot.diagnosticFinalEffective(): Boolean? =
            when (mode) {
                DiagnosticFeatureFlagOverrideMode.ForceOff -> false
                DiagnosticFeatureFlagOverrideMode.ForceOn -> true
                DiagnosticFeatureFlagOverrideMode.Server -> lastDecision?.serverEffective
            }

    private fun DiagnosticFeatureFlagOverrideSnapshot.diagnosticPrecedence(): String =
            when (mode) {
                DiagnosticFeatureFlagOverrideMode.ForceOff -> "diagnostic_override_force_off"
                DiagnosticFeatureFlagOverrideMode.ForceOn -> "diagnostic_override_force_on"
                DiagnosticFeatureFlagOverrideMode.Server -> lastDecision?.precedence ?: "not_observed"
            }

    private fun ReadStateV1DiagnosticOverrideSnapshot.diagnosticFinalEffective(): Boolean? =
            when (mode) {
                ReadStateV1DiagnosticOverrideMode.ForceOff -> false
                ReadStateV1DiagnosticOverrideMode.ForceOn -> true
                ReadStateV1DiagnosticOverrideMode.Server -> lastDecision?.serverEffective
            }

    private fun ReadStateV1DiagnosticOverrideSnapshot.diagnosticPrecedence(): String =
            when (mode) {
                ReadStateV1DiagnosticOverrideMode.ForceOff -> "diagnostic_override_force_off"
                ReadStateV1DiagnosticOverrideMode.ForceOn -> "diagnostic_override_force_on"
                ReadStateV1DiagnosticOverrideMode.Server -> lastDecision?.precedence ?: "not_observed"
            }

    private fun build.raft.app.network.sync.ReadStateV1DiagnosticExactScope.toStableRedactedLabel(): String =
            "env=${environmentId.stableDiagnosticId()} account=${accountId.stableDiagnosticId()} " +
                    "server=${serverId.stableDiagnosticId()} channel=${channelId.stableDiagnosticId()}"

    private fun DiagnosticFeatureFlagScope.toStableRedactedLabel(): String =
            buildString {
                append("env=${environmentId.stableDiagnosticId()} account=${accountId.stableDiagnosticId()} ")
                append("server=${serverId.stableDiagnosticId()}")
                channelId?.let { append(" channel=${it.stableDiagnosticId()}") }
            }

    private fun String.stableDiagnosticId(): String {
        var hash = 0xcbf29ce484222325UL
        encodeToByteArray().forEach { byte ->
            hash = (hash xor byte.toUByte().toULong()) * 0x100000001b3UL
        }
        return "#${hash.toString(16).takeLast(12).padStart(12, '0')}"
    }

    private fun recordSettingsDiagnosticsEnvironment(about: Map<String, Any>) {
        RaftAndroidLocalDiagnostics.recordLog(
                "info",
                "SlockDiagnostics",
                "environment app=${about.stringValue("appName").ifBlank { "Raft" }} " +
                        "version=${about.stringValue("versionLabel")} " +
                        "versionCode=${about.stringValue("versionCodeLabel")} " +
                        "build=${about.stringValue("buildLabel")} " +
                        "source=${about.stringValue("sourceLabel")} " +
                        "package=${about.stringValue("packageName")} " +
                        "platform=${about.stringValue("platformLabel")} " +
                        "sdk=${about.stringValue("sdkLabel")} " +
                        "device=${about.stringValue("deviceLabel")} " +
                        "model=${about.stringValue("modelLabel")} " +
                        "installTime=${about.stringValue("installTimeLabel")} " +
                        "screen=${about.stringValue("screenLabel")} " +
                        "density=${about.stringValue("densityLabel")} " +
                        "fontScale=${about.stringValue("fontScaleLabel")} " +
                        "session=${about.stringValue("sessionStatusLabel")} " +
                        "signedInUser=${about.stringValue("signedInUserLabel")} " +
                        "selectedServer=${about.stringValue("selectedServerLabel")} " +
                        "socket=${about.stringValue("socketStatusLabel")}"
        )
    }

    private fun Map<String, Any>.stringValue(key: String): String =
            this[key]?.toString().orEmpty()

    private fun shareText(subject: String?, text: String) {
        val intent =
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    if (subject != null) putExtra(Intent.EXTRA_SUBJECT, subject)
                    putExtra(Intent.EXTRA_TEXT, text)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
        runCatching {
            appContext.startActivity(
                    Intent.createChooser(intent, subject).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
            )
        }.onFailure {
            showRaftHostToast(appContext, appContext.getString(R.string.share_sheet_unavailable_toast))
        }
    }

    private fun copyText(label: String, content: String) {
        val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, content))
    }

    @Suppress("DEPRECATION")
    private fun android.content.pm.PackageInfo.versionCodeCompat(): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                longVersionCode.toString()
            } else {
                versionCode.toString()
            }

    private fun openUrl(params: String?): Any? {
        val request = JSONObject(params ?: "{}")
        val url = request.optString("url").takeIf { it.isNotBlank() } ?: return null
        val mimeType = request.optString("mimeType").takeIf { it.isNotBlank() }
        val uri = Uri.parse(url)
        // `browser: true` / `externalBrowser: true` (BridgeModule.openUrl): a browser even for a
        // Raft link. Without one, the shared in-app browser rather than a plain VIEW, which Raft's
        // own App Links route back here.
        val inBrowser =
            (request.optBoolean("browser", false) || request.optBoolean("externalBrowser", false)) &&
                mimeType == null &&
                uri.scheme?.lowercase() in setOf("http", "https")
        val hostActivity = activity?.takeUnless { it.isFinishing || it.isDestroyed }
        val isPlayUpdateListing =
            !BuildConfig.HANDS_APK_UPDATE_ENABLED &&
                mimeType == null &&
                isPlayListingUrl(url = url, packageName = appContext.packageName)
        val isPlayBetaOptIn =
            !BuildConfig.HANDS_APK_UPDATE_ENABLED &&
                mimeType == null &&
                isPlayTestingUrl(url = url, packageName = appContext.packageName)
        if (
            !BuildConfig.HANDS_APK_UPDATE_ENABLED &&
            hostActivity != null &&
            shouldInterceptPlayImmediateUpdate(
                url = url,
                packageName = appContext.packageName,
                minBuildGateDecision = RaftMinBuildGate.decision.value,
            )
        ) {
            val handled =
                playUpdateController?.invoke()?.tryStartImmediateUpdate(hostActivity) {
                    openPlayStoreListing(appContext.packageName)
                } == true
            if (handled) {
                return null
            }
        }
        if (isPlayUpdateListing) {
            openPlayStoreListing(appContext.packageName)
            return null
        }
        if (isPlayBetaOptIn) {
            openPlayStoreListing(packageName = appContext.packageName, webFallbackUrl = url)
            return null
        }
        openUrlDirectly(url = url, mimeType = mimeType, inBrowser = inBrowser)
        return null
    }

    /**
     * Opens this app's Play listing: the Play Store app first, then [webFallbackUrl] in an external
     * browser (never a Custom Tab), then the in-app browser.
     */
    private fun openPlayStoreListing(
        packageName: String,
        webFallbackUrl: String = playListingUrl(packageName),
    ) {
        val hostActivity = activity?.takeUnless { it.isFinishing || it.isDestroyed }
        val marketIntent =
            Intent(Intent.ACTION_VIEW, Uri.parse(playStoreMarketUri(packageName)))
                .setPackage(PLAY_STORE_PACKAGE)
                .apply { if (hostActivity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val webUrl = webFallbackUrl.trim().ifBlank { playListingUrl(packageName) }
        val webIntent =
            androidExternalBrowserIntent(appContext, Uri.parse(webUrl))
                ?.apply { if (hostActivity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val playAppResolvable =
            runCatching { marketIntent.resolveActivity(appContext.packageManager) != null }.getOrDefault(false)
        fun launch(intent: Intent): Boolean =
            runCatching { (hostActivity ?: appContext).startActivity(intent) }
                .onFailure { RaftAppLog.w("SlockPlayUpdate", "store_open_failed type=${it::class.java.simpleName}") }
                .isSuccess
        var target = choosePlayStoreOpenTarget(playAppResolvable, webIntent != null)
        if (target == PlayStoreOpenTarget.PLAY_APP && !launch(marketIntent)) {
            target = choosePlayStoreOpenTarget(false, webIntent != null)
        }
        if (target == PlayStoreOpenTarget.WEB && webIntent != null && !launch(webIntent)) {
            target = PlayStoreOpenTarget.IN_APP
        }
        if (target == PlayStoreOpenTarget.IN_APP && !openInAppBrowserFallback(webUrl, null)) {
            showRaftHostToast(appContext, appContext.getString(R.string.open_link_no_app_toast))
        }
        RaftAppLog.record("SlockPlayUpdate", "store_open target=${target.logLabel}")
    }

    private fun openUrlDirectly(url: String, mimeType: String?, inBrowser: Boolean) {
        val uri = Uri.parse(url)
        if (inBrowser && androidExternalBrowserIntent(appContext, uri) == null) {
            RaftAppLog.record("SlockOpenUrl", "browser=unavailable fallback=in_app_browser")
            if (!openInAppBrowserFallback(url, mimeType)) {
                showRaftHostToast(appContext, appContext.getString(R.string.open_link_no_app_toast))
            }
            return
        }
        if (shouldPreferDefaultCustomTabs(inBrowser = inBrowser, mimeType = mimeType, scheme = uri.scheme)) {
            val hostActivity = activity?.takeUnless { it.isFinishing || it.isDestroyed }
            val customTabsIntent =
                androidDefaultCustomTabsIntent(
                    context = appContext,
                    uri = uri,
                    addNewTaskFlag = hostActivity == null,
                )
            if (customTabsIntent != null) {
                val launched =
                    runCatching {
                        if (hostActivity != null) {
                            hostActivity.startActivity(customTabsIntent)
                        } else {
                            appContext.startActivity(customTabsIntent)
                        }
                        RaftAppLog.record("SlockOpenUrl", "customTabs=launch pkg=${customTabsIntent.`package`}")
                        true
                    }.onFailure { throwable ->
                        RaftAppLog.record(
                            "SlockOpenUrl",
                            "customTabs=failed pkg=${customTabsIntent.`package`} type=${throwable::class.java.simpleName}"
                        )
                    }.getOrDefault(false)
                if (launched) {
                    return
                }
            }
        }
        val viewIntent = externalUrlIntent(uri, mimeType)
        runCatching {
            appContext.startActivity(viewIntent)
        }.onFailure { throwable ->
            if (throwable is ActivityNotFoundException) {
                if (openInAppBrowserFallback(url, mimeType)) {
                    return@onFailure
                }
                showRaftHostToast(appContext, appContext.getString(R.string.open_link_no_app_toast))
            } else {
                showRaftHostToast(appContext, appContext.getString(R.string.open_link_failed_toast))
            }
        }
    }

    /**
     * When no external activity accepts a web URL, keep the link usable by opening the shared
     * in-app browser page instead of dropping the tap on the floor.
     */
    private fun openInAppBrowserFallback(url: String, mimeType: String?): Boolean {
        val isWebUrl = mimeType == null && Uri.parse(url).scheme?.lowercase() in setOf("http", "https")
        if (!isWebUrl) return false
        val pageData =
                JSONObject()
                        .put("pageName", RaftPages.IN_APP_BROWSER)
                        .put("url", url)
                        .put("outbound", true)
        return runCatching {
            RaftCmpActivity.start(activity ?: appContext, RaftPages.IN_APP_BROWSER, pageData)
        }.onFailure { throwable ->
            RaftAppLog.record(
                    "SlockOpenUrl",
                    "inAppBrowserFallback=failed type=${throwable::class.java.simpleName}"
            )
        }.isSuccess
    }

    /**
     * HTTP(S) links open as the web login does ([androidExternalBrowserIntent]): every open goes to the
     * same app, and never back into Raft. Other schemes retain the platform's ordinary implicit handler.
     */
    private fun externalUrlIntent(uri: Uri, mimeType: String?): Intent {
        val isWebUrl = mimeType == null && uri.scheme?.lowercase() in setOf("http", "https")
        val implicit =
                Intent(Intent.ACTION_VIEW).apply {
                    if (mimeType != null) {
                        setDataAndType(uri, mimeType)
                    } else {
                        data = uri
                    }
                    if (isWebUrl) {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
        if (!isWebUrl) {
            return implicit
        }
        return androidExternalBrowserIntent(appContext, uri)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: implicit
    }

    private fun openAttachment(params: String?, callback: RaftBridgeCallback?) {
        RaftThreadAdapter.execute("attachment-open") {
            val request = JSONObject(params ?: "{}")
            val startedAt = System.currentTimeMillis()
            val trackProgress = request.optBoolean("trackProgress", false)
            if (request.optBoolean("prepareOnly", false)) {
                // In-app preview (PDF): materialize the private cached copy and hand back its
                // path; nothing is launched.
                callback?.invoke(
                        prepareAttachmentForPreview(
                                request = request,
                                progressCallback =
                                        if (trackProgress) {
                                            { progress -> callback?.invoke(progress) }
                                        } else {
                                            null
                                        }
                        )
                )
                return@execute
            }
            val dispatch =
                    runCatching {
                        downloadAndOpenAttachment(
                                request = request,
                                progressCallback =
                                        if (trackProgress) {
                                            { progress -> callback?.invoke(progress) }
                                        } else {
                                            null
                                        }
                        )
                    }.getOrElse { throwable ->
                        RaftAppLog.record(
                                "SlockAttachmentOpen",
                                "attachmentId=${request.optString("attachmentId").take(8)} status=failed type=${throwable::class.java.simpleName} durationMs=${System.currentTimeMillis() - startedAt}"
                        )
                        AndroidAttachmentOpenDispatch.Complete(AndroidAttachmentOpenResult.failed())
                    }
            when (dispatch) {
                is AndroidAttachmentOpenDispatch.Complete -> callback?.invoke(dispatch.result.toBridgePayload())
                is AndroidAttachmentOpenDispatch.SaveAs -> {
                    val hostActivity = activity
                    val host = hostActivity as? RaftHostActivity
                    if (host == null || hostActivity.isFinishing || hostActivity.isDestroyed) {
                        callback?.invoke(AndroidAttachmentOpenResult.noApp(dispatch.source.durableCache).toBridgePayload())
                    } else {
                        host.requestAttachmentSaveAs(dispatch, callback)
                    }
                }
            }
        }
    }

    private fun saveAttachment(params: String?, callback: RaftBridgeCallback?) {
        RaftThreadAdapter.execute("attachment-save") {
            val request = JSONObject(params ?: "{}")
            val owner = request.attachmentOwnerLease()
                    ?: run {
                        callback?.invoke(mapOf("status" to "failed", "message" to "Authentication required"))
                        return@execute
                    }
            val identity = request.publicAttachmentIdentity(owner)
            val trackProgress = request.optBoolean("trackProgress", false)
            val authority = ProcessAndroidAttachmentPublicDownloads.get(appContext)
            if (!ProcessAndroidAttachmentMediaStoreCleanup.awaitCompletion() ||
                    !ProcessAndroidAttachmentPublicDownloads.awaitRecovery()) {
                callback?.invoke(
                        mapOf(
                                "status" to "storage_failed",
                                "cached" to false,
                                "message" to "Attachment storage recovery did not finish"
                        )
                )
                return@execute
            }
            val result =
                    runCatching {
                                authority.withIdentityLock(identity) {
                                    if (!ProcessAndroidAttachmentOwners.admit(owner)) {
                                        return@withIdentityLock mapOf(
                                                "status" to "cancelled",
                                                "cached" to false,
                                                "message" to "Attachment scope retired"
                                        )
                                    }
                                    authority.resolve(identity)?.let { committed ->
                                        return@withIdentityLock committed.toSavedAttachmentPayload()
                                    }
                                    val privateTarget = attachmentCacheFile(request, owner.principalKey)
                                    if (deleteDirectAttachmentCache(privateTarget, expectedAttemptToken = null) == "failed") {
                                        return@withIdentityLock mapOf(
                                                "status" to "storage_failed",
                                                "cached" to false,
                                                "message" to "Unable to prepare attachment storage"
                                        )
                                    }
                                    val preparationAttempt =
                                            runCatching {
                                                        prepareAttachment(
                                                                request = request,
                                                                operationId = request.optString("operationId"),
                                                                progressCallback =
                                                                    if (trackProgress) {
                                                                        { progress -> callback?.invoke(progress) }
                                                                    } else {
                                                                        null
                                                                    }
                                                        )
                                                    }
                                    if (preparationAttempt.isFailure) {
                                        val throwable = preparationAttempt.exceptionOrNull()
                                        val payload = attachmentSavePreparationFailurePayload(throwable)
                                        RaftAppLog.record(
                                                "SlockAttachmentExport",
                                                "phase=download status=${payload["status"]} type=${throwable?.javaClass?.simpleName}"
                                        )
                                        return@withIdentityLock payload
                                    }
                                    val preparation = preparationAttempt.getOrThrow()
                                    when (preparation) {
                                        is AttachmentPreparationResult.Terminal -> preparation.payload
                                        is AttachmentPreparationResult.Ready -> {
                                            val displayName =
                                                    publicDownloadDisplayName(
                                                            requestedFileName = preparation.requestedFileName,
                                                            fallbackExtension =
                                                                MimeTypeMap.getSingleton()
                                                                    .getExtensionFromMimeType(preparation.mimeType)
                                                    )
                                            runCatching {
                                                        publishAttachmentToDownloads(
                                                                identity = identity,
                                                                downloadId = preparation.downloadId,
                                                                owner = preparation.owner,
                                                                source = preparation.targetFile,
                                                                displayName = displayName,
                                                                mimeType = preparation.mimeType,
                                                                progressCallback =
                                                                    if (trackProgress) {
                                                                        { progress -> callback?.invoke(progress) }
                                                                    } else {
                                                                        null
                                                                    }
                                                        )
                                                    }
                                                    .getOrElse { throwable ->
                                                        deleteDirectAttachmentCache(
                                                                preparation.targetFile,
                                                                expectedAttemptToken = null
                                                        )
                                                        throw throwable
                                                    }
                                        }
                                    }
                                }
                            }
                            .getOrElse { throwable ->
                                RaftAppLog.record(
                                        "SlockAttachmentExport",
                                        "phase=public_authority status=failed type=${throwable::class.java.simpleName}"
                                )
                                mapOf(
                                        "status" to "storage_failed",
                                        "cached" to false,
                                        "message" to "Unable to save attachment"
                                )
                            }
            callback?.invoke(result)
        }
    }

    private fun saveImageToPhotos(params: String?, callback: RaftBridgeCallback?) {
        val request = JSONObject(params ?: "{}")
        val downloadId = request.optString("downloadId").takeIf(String::isNotBlank)
                ?: "${request.optString("attachmentId")}:${request.optString("fileName")}".take(160)
        val operationId = request.optString("operationId").takeIf(String::isNotBlank)
        val owner = request.attachmentOwnerLease()
        if (operationId == null || owner == null) {
            callback?.invoke(mapOf("status" to "failed", "message" to "Missing attachment export authority"))
            return
        }
        RaftThreadAdapter.execute("attachment-save-photos") {
            if (!ProcessAndroidAttachmentExportAuthorities.bind(owner, downloadId, operationId)) {
                callback?.invoke(mapOf("status" to "failed", "message" to "Missing attachment export authority"))
                return@execute
            }
            val authorityProgressCallback: RaftBridgeCallback? = callback?.let { downstream ->
                { payload ->
                    if (ProcessAndroidAttachmentExportAuthorities.isCurrent(owner, downloadId, operationId)) {
                        downstream(payload)
                    }
                }
            }
            val authorityTerminalCallback: RaftBridgeCallback? = callback?.let { downstream ->
                { payload ->
                    if (ProcessAndroidAttachmentExportAuthorities.retireIfCurrent(owner, downloadId, operationId)) {
                        downstream(payload)
                    }
                }
            }
            if (!ProcessAndroidAttachmentMediaStoreCleanup.awaitCompletion()) {
                authorityTerminalCallback?.invoke(
                        mapOf(
                                "status" to "storage_failed",
                                "message" to "Photos storage is still initializing"
                        )
                )
                return@execute
            }
            val trackProgress = request.optBoolean("trackProgress", false)
            val preparation =
                    runCatching {
                                prepareAttachment(
                                        request = request,
                                        operationId = operationId,
                                        operationIsCurrent = {
                                            ProcessAndroidAttachmentExportAuthorities.isCurrent(
                                                    owner,
                                                    downloadId,
                                                    operationId
                                            )
                                        },
                                        progressCallback =
                                                if (trackProgress) {
                                                    { progress -> authorityProgressCallback?.invoke(progress) }
                                                } else {
                                                    null
                                                }
                                )
                            }
                            .getOrElse {
                                authorityTerminalCallback?.invoke(mapOf("status" to "failed", "message" to "Unable to download attachment"))
                                return@execute
                            }
            when (preparation) {
                is AttachmentPreparationResult.Terminal -> authorityTerminalCallback?.invoke(preparation.payload)
                is AttachmentPreparationResult.Ready -> {
                    if (!ProcessAndroidAttachmentExportAuthorities.isCurrent(owner, downloadId, operationId)) {
                        return@execute
                    }
                    val validation =
                            validateAndroidGalleryImage(
                                    source = preparation.targetFile,
                                    fileName = preparation.requestedFileName,
                                    claimedMimeType = preparation.mimeType
                            )
                    if (validation == null) {
                        authorityTerminalCallback?.invoke(
                                mapOf(
                                        "status" to "unsupported_image",
                                        "message" to "This attachment is not a supported image",
                                        "retryable" to false
                                )
                        )
                        return@execute
                    }
                    val displayName =
                            publicDownloadDisplayName(
                                    requestedFileName = preparation.requestedFileName,
                                    fallbackExtension = MimeTypeMap.getSingleton().getExtensionFromMimeType(validation.mimeType)
                            )
                    authorityTerminalCallback?.invoke(
                            publishAttachmentToImages(
                                    downloadId = preparation.downloadId,
                                    operationId = operationId,
                                    owner = preparation.owner,
                                    source = preparation.targetFile,
                                    displayName = displayName,
                                    mimeType = validation.mimeType,
                                    width = validation.width,
                                    height = validation.height,
                                    cached = preparation.wasCached,
                                    progressCallback =
                                            if (trackProgress) {
                                                { progress -> authorityProgressCallback?.invoke(progress) }
                                            } else {
                                                null
                                            }
                            )
                    )
                }
            }
        }
    }

    private fun cancelAttachmentExport(params: String?) {
        val request = JSONObject(params ?: "{}")
        val downloadId = request.optString("downloadId").takeIf(String::isNotBlank) ?: return
        val operationId = request.optString("operationId").takeIf(String::isNotBlank) ?: return
        val owner = request.attachmentOwnerLease() ?: return
        val attemptToken = request.optString("attemptToken").takeIf(String::isNotBlank)
        ProcessAndroidAttachmentExportAuthorities.cancelIfCurrent(
                owner = owner,
                downloadId = downloadId,
                operationId = operationId,
                dispatch = { cleanup ->
                    RaftThreadAdapter.execute("attachment-save-photos-cancel", cleanup)
                },
                cleanup = {
                    runCatching {
                        AttachmentDownloadCoordinator.controlExisting(downloadId, attemptToken, "cancel")
                    }.onFailure { throwable ->
                        RaftAppLog.record(
                                "SlockAttachmentExport",
                                "phase=cancel_common status=failed type=${throwable::class.java.simpleName}"
                        )
                    }
                    runCatching {
                        attachmentDownloadsExportCoordinator.controlExisting(
                                downloadId = downloadId,
                                operationId = operationId,
                                expectedAttemptToken = attemptToken,
                                action = "cancel",
                                owner = owner
                        )
                    }.onFailure { throwable ->
                        RaftAppLog.record(
                                "SlockAttachmentExport",
                                "phase=cancel_gallery status=failed type=${throwable::class.java.simpleName}"
                        )
                    }
                }
        )
    }

    private fun attachmentDownloadOwnerChanged(params: String?) {
        val request = JSONObject(params ?: "{}")
        when (request.optString("action")) {
            "bind" -> request.attachmentOwnerLease()?.let(ProcessAndroidAttachmentOwners::bind)
            "retire_scope" ->
                request.optString("shellInstanceId").takeIf(String::isNotBlank)
                    ?.let(ProcessAndroidAttachmentOwners::retireShell)
            "retire_account" -> ProcessAndroidAttachmentOwners.retireAccount()
        }
    }

    private fun attachmentCacheStatus(params: String?): Map<String, Any> {
        val request = JSONObject(params ?: "{}")
        val owner = request.attachmentOwnerLease()
                ?: return mapOf("status" to "failed", "cached" to false, "message" to "Authentication required")
        if (!ProcessAndroidAttachmentOwners.admit(owner)) {
                return mapOf("status" to "cancelled", "cached" to false, "message" to "Attachment scope retired")
        }
        val identity = request.publicAttachmentIdentity(owner)
        val authority = ProcessAndroidAttachmentPublicDownloads.get(appContext)
        val privateTarget =
                attachmentCacheFile(
                        attachmentId = request.optString("attachmentId").takeIf { it.isNotBlank() } ?: "attachment",
                        principalKey = owner.principalKey,
                        cacheDir = attachmentOpenCacheDir()
                )
        val privateCached = privateTarget.isUsableAttachmentCacheFile()
        return runCatching {
                    authority.withIdentityLock(identity) {
                        val committed = authority.resolve(identity)
                        attachmentCacheStatusPayload(
                                committed = committed,
                                privateCached = privateCached,
                                privatePath =
                                        if (privateCached) privateTarget.absolutePath else ""
                        )
                    }
                }
                .getOrElse {
                    mapOf(
                            "status" to "storage_failed",
                            "cached" to false,
                            "message" to "Unable to inspect downloaded attachment"
                    )
                }
    }

    private fun deleteAttachmentCache(params: String?): Map<String, Any> {
        val request = JSONObject(params ?: "{}")
        val owner = request.attachmentOwnerLease()
                ?: return mapOf("status" to "failed", "message" to "Authentication required")
        if (!ProcessAndroidAttachmentOwners.admit(owner)) return mapOf("status" to "missing")
        val identity = request.publicAttachmentIdentity(owner)
        val targetFile = attachmentCacheFile(request, owner.principalKey)
        val openTargetFile =
                attachmentCacheFile(
                        attachmentId = request.optString("attachmentId").takeIf(String::isNotBlank) ?: "attachment",
                        principalKey = owner.principalKey,
                        cacheDir = attachmentOpenCacheDir()
                )
        val authority = ProcessAndroidAttachmentPublicDownloads.get(appContext)
        return runCatching {
                    authority.withIdentityLock(identity) {
                        val expectedAttemptToken = request.optString("attemptToken").takeIf(String::isNotBlank)
                        val privateClean =
                                listOf(targetFile, openTargetFile).all { privateTarget ->
                                    deleteDirectAttachmentCache(
                                            targetFile = privateTarget,
                                            expectedAttemptToken = expectedAttemptToken
                                    ) != "failed"
                                }
                        if (!privateClean || !authority.delete(identity)) {
                            mapOf("status" to "failed", "message" to "Unable to delete downloaded attachment")
                        } else {
                            mapOf("status" to "ok", "cached" to false, "deleted" to true)
                        }
                    }
                }
                .getOrElse {
                    mapOf("status" to "failed", "message" to "Unable to delete downloaded attachment")
                }
    }

    private fun retireFilePreviewTemporaryFiles(params: String?): String {
        val request = runCatching { JSONObject(params ?: "{}") }.getOrNull()
                ?: return "{\"status\":\"invalid\"}"
        val sessionId = request.optString("sessionId").trim()
        if (sessionId.isBlank() || sessionId.length > 256 || sessionId.any(Char::isISOControl)) {
            return "{\"status\":\"invalid\"}"
        }
        val refsJson = request.optJSONArray("fileRefs")
        val refs =
            buildList {
                if (refsJson != null) {
                    for (index in 0 until refsJson.length()) {
                        refsJson.optString(index).takeIf(String::isNotBlank)?.let(::add)
                    }
                }
            }
        val quarantine =
            quarantineFilePreviewTemporaryFiles(
                cacheRoots = listOfNotNull(appContext.cacheDir, appContext.externalCacheDir),
                fileRefs = refs
            )
        // The original pathname is vacant at this point.  Deleting only the returned tombstones
        // asynchronously is safe even if a later draft recreates that pathname.
        if (quarantine.quarantineFiles.isNotEmpty()) {
            RaftThreadAdapter.execute("file-preview-temp-tombstone-delete") {
                quarantine.quarantineFiles.forEach { tombstone ->
                    runCatching { tombstone.delete() }
                }
            }
        }
        RaftAppLog.record(
            "SlockFilePreviewCleanup",
            "session=$sessionId requested=${quarantine.requestedCount} admitted=${quarantine.admittedCount} " +
                "quarantined=${quarantine.quarantinedCount} rejected=${quarantine.rejectedCount}"
        )
        return JSONObject()
                .put("status", "quarantined")
                .put("requested", quarantine.requestedCount)
                .put("admitted", quarantine.admittedCount)
                .put("quarantined", quarantine.quarantinedCount)
                .put("rejected", quarantine.rejectedCount)
                .toString()
    }

    private fun attachmentDownloadControl(params: String?): Map<String, Any> {
        val request = JSONObject(params ?: "{}")
        val owner = request.attachmentOwnerLease()
                ?: return mapOf("status" to "failed", "message" to "Authentication required")
        if (!ProcessAndroidAttachmentOwners.admit(owner)) return mapOf("status" to "missing")
        val downloadId = request.optString("downloadId").takeIf { it.isNotBlank() }
                ?: return mapOf("status" to "failed", "message" to "Missing download id")
        val action = request.optString("action").lowercase(Locale.US)
        if (action == "cancel" || action == "stop") {
            ProcessAndroidAttachmentOpenCancellation.markCancelled(downloadId)
        }
        val expectedAttemptToken = request.optString("attemptToken").takeIf { it.isNotBlank() }
        val commonHandled = request.optBoolean("commonHandled", false)
        val downloadStatus =
                if (commonHandled) {
                    "missing"
                } else {
                    AttachmentDownloadCoordinator.control(downloadId, expectedAttemptToken, action)
                }
        val exportStatus = attachmentDownloadsExportCoordinator.control(downloadId, expectedAttemptToken, action, owner)
        val status = when {
            exportStatus != "missing" -> exportStatus
            else -> downloadStatus
        }
        return if (status == "failed") {
            mapOf("status" to "failed", "message" to "Unknown download action")
        } else if (status == "missing") {
            mapOf("status" to "missing", "message" to "Download is no longer active")
        } else {
            mapOf("status" to status)
        }
    }

    private fun prepareAttachment(
            request: JSONObject,
            cacheDir: File = attachmentCacheDir(),
            operationId: String = "",
            operationIsCurrent: () -> Boolean = { true },
            progressCallback: ((Map<String, Any>) -> Unit)? = null
    ): AttachmentPreparationResult {
        if (!operationIsCurrent()) {
            return AttachmentPreparationResult.Terminal(
                    mapOf("status" to "cancelled", "message" to "Save stopped")
            )
        }
        val urlText = request.optString("url").takeIf { it.isNotBlank() }
                ?: return AttachmentPreparationResult.Terminal(
                        mapOf("status" to "failed", "message" to "Unable to download attachment")
                )
        val attachmentId = request.optString("attachmentId").takeIf { it.isNotBlank() } ?: "attachment"
        val requestedFileName = request.optString("fileName").takeIf { it.isNotBlank() } ?: "attachment"
        val downloadId = request.optString("downloadId").takeIf { it.isNotBlank() }
                ?: "${attachmentId}:${requestedFileName}".take(160)
        val owner = request.attachmentOwnerLease()
                ?: return AttachmentPreparationResult.Terminal(
                        mapOf("status" to "failed", "message" to "Authentication required")
                )
        if (!ProcessAndroidAttachmentOwners.admit(owner)) {
            return AttachmentPreparationResult.Terminal(
                    mapOf("status" to "cancelled", "message" to "Attachment scope retired")
            )
        }
        val requestedMimeType = request.optString("mimeType").takeIf { it.isNotBlank() }
        if (!cacheDir.exists() && !cacheDir.mkdirs()) {
            return AttachmentPreparationResult.Terminal(
                    mapOf("status" to "storage_failed", "message" to "Storage unavailable")
            )
        }
        cleanupAttachmentCache(cacheDir, owner.principalKey)
        val targetFile =
                attachmentCacheFile(
                        attachmentId,
                        owner.principalKey,
                        cacheDir
                )
        val wasCached = targetFile.isUsableAttachmentCacheFile()
        if (!wasCached && urlText.startsWith("file://", ignoreCase = true)) {
            return AttachmentPreparationResult.Terminal(
                    mapOf(
                            "status" to "missing",
                            "message" to "Cached attachment is unavailable",
                            "cached" to false
                    )
            )
        }
        val directCompletion =
                if (!wasCached) {
                    try {
                        downloadAttachmentToFile(
                                owner,
                                urlText,
                                targetFile,
                                downloadId,
                                requestedMimeType,
                                operationId,
                                operationIsCurrent,
                                progressCallback
                        )
                    } catch (ignored: AttachmentDownloadStoppedException) {
                        return AttachmentPreparationResult.Terminal(
                                mapOf(
                                        "status" to "cancelled",
                                        "message" to "Download stopped",
                                        "cached" to false
                                )
                        )
                    } catch (failure: AttachmentDownloadFailedException) {
                        return AttachmentPreparationResult.Terminal(
                                attachmentDownloadFailurePayload(failure)
                        )
                    }
                } else {
                    null
                }
        // fileNameFromResponse (an Artifact's file or zip): the name the server gives
        // (Content-Disposition `filename*`, then `filename`, then the URL's last segment); the
        // caller's name only when the response was not read (a copy already on the device).
        val savedFileName =
                if (request.optBoolean("fileNameFromResponse", false) && directCompletion != null) {
                    raftDownloadFileName(directCompletion.contentDisposition, urlText, fallback = requestedFileName)
                } else {
                    requestedFileName
                }
        val buildReady = {
            AttachmentPreparationResult.Ready(
                    downloadId = downloadId,
                    owner = owner,
                    attachmentId = attachmentId,
                    requestedFileName = savedFileName,
                    targetFile = targetFile,
                    mimeType =
                            guessAttachmentMimeType(
                                    savedFileName,
                                    requestedMimeType ?: directCompletion?.contentType
                            ),
                    wasCached = wasCached
            )
        }
        val ready =
                if (directCompletion != null) {
                    if (operationIsCurrent()) {
                        directCompletion.ownerOperation.finishIfCurrent(buildReady)
                    } else {
                        directCompletion.ownerOperation.cancelAndCleanup()
                        null
                    }
                } else if (operationIsCurrent()) {
                    ProcessAndroidAttachmentOwners.runIfCurrent(owner, buildReady)
                } else {
                    null
                }
        return ready
                ?: AttachmentPreparationResult.Terminal(
                        mapOf(
                                "status" to "cancelled",
                                "message" to "Attachment scope retired",
                                "cached" to false
                        )
                )
    }

    private fun downloadAndOpenAttachment(
            request: JSONObject,
            progressCallback: ((Map<String, Any>) -> Unit)? = null
    ): AndroidAttachmentOpenDispatch {
        val owner = request.attachmentOwnerLease()
                ?: return AndroidAttachmentOpenDispatch.Complete(AndroidAttachmentOpenResult.failed())
        val openDownloadId = request.optString("downloadId").takeIf(String::isNotBlank)
        val operationIsCurrent = { !ProcessAndroidAttachmentOpenCancellation.isCancelled(openDownloadId) }
        try {
        if (!operationIsCurrent()) {
            return AndroidAttachmentOpenDispatch.Complete(AndroidAttachmentOpenResult.cancelled())
        }
        val identity = request.publicAttachmentIdentity(owner)
        val authority = ProcessAndroidAttachmentPublicDownloads.get(appContext)
        var resolverEmptySource: AndroidAttachmentContentUriSource? = null
        val coordinator =
                AndroidAttachmentOpenCoordinator<AttachmentPreparationResult.Ready>(
                        ownerIsCurrent = { ProcessAndroidAttachmentOwners.admit(owner) && operationIsCurrent() },
                        withIdentityLock = { requestedIdentity, block ->
                            authority.withIdentityLock(requestedIdentity) { block() }
                        },
                        resolvePublicSource = { requestedIdentity ->
                            authority.resolve(requestedIdentity)?.let(::androidAttachmentPublicOpenSource)
                        },
                        awaitPrivateRecovery = ProcessAndroidAttachmentPublicDownloads::awaitRecovery,
                        materializePrivate = {
                            when (
                                    val preparation =
                                            prepareAttachment(
                                                    request = request,
                                                    cacheDir = attachmentOpenCacheDir(),
                                                    operationIsCurrent = operationIsCurrent,
                                                    progressCallback = progressCallback
                                            )
                            ) {
                                is AttachmentPreparationResult.Terminal ->
                                        AndroidAttachmentPrivateMaterialization.Terminal(
                                                AndroidAttachmentOpenResult.terminal(
                                                        preparation.payload["status"]
                                                                ?.toString()
                                                                .orEmpty()
                                                )
                                        )
                                is AttachmentPreparationResult.Ready ->
                                        AndroidAttachmentPrivateMaterialization.Ready(preparation)
                            }
                        },
                        buildPrivateSource = { preparation ->
                            preparation.toPrivateAttachmentOpenSource()
                        },
                        launch = { source, privatePreparation ->
                            openResolvedAttachment(
                                    request = request,
                                    owner = owner,
                                    source = source,
                                    privateSourceFile = privatePreparation?.targetFile,
                                    operationIsCurrent = operationIsCurrent
                            ).also { result ->
                                if (result.status == AndroidAttachmentOpenStatus.NoApp) {
                                    resolverEmptySource = source
                                }
                            }
                        },
                        onPrivateSourceFailure = { throwable ->
                            RaftAppLog.record(
                                    "SlockAttachmentOpen",
                                    "attachmentId=${identity.attachmentId.take(8)} phase=private_uri status=storage_failed type=${throwable::class.java.simpleName}"
                            )
                        },
                        failureResult = { throwable ->
                            RaftAppLog.record(
                                    "SlockAttachmentOpen",
                                    "attachmentId=${identity.attachmentId.take(8)} phase=resolve status=failed type=${throwable::class.java.simpleName}"
                            )
                            if (throwable is AndroidAttachmentPublicStorageException) {
                                AndroidAttachmentOpenResult.storageFailed()
                            } else {
                                AndroidAttachmentOpenResult.failed()
                            }
                        }
                )
        val requirement =
                if (request.optBoolean("requirePublicDownload", false)) {
                    AndroidAttachmentOpenRequirement.PublicDownloadOnly
                } else {
                    AndroidAttachmentOpenRequirement.PublicOrPrivate
                }
        val result = coordinator.open(identity, requirement)
        return androidAttachmentOpenDispatch(
                result = result,
                resolverEmptySource = resolverEmptySource,
                owner = owner,
                attachmentId = identity.attachmentId
        )
        } finally {
            ProcessAndroidAttachmentOpenCancellation.clear(openDownloadId)
        }
    }

    /**
     * Downloads an attachment into the same private open cache that Open uses (or reuses the
     * cached copy) and returns `{status: "ready", path}` for an in-app viewer, or the terminal
     * payload (`cancelled`, `download_failed`, `storage_failed`, ...).
     */
    private fun prepareAttachmentForPreview(
            request: JSONObject,
            progressCallback: ((Map<String, Any>) -> Unit)?
    ): Map<String, Any> {
        val startedAt = System.currentTimeMillis()
        return runCatching {
                    when (
                            val preparation =
                                    prepareAttachment(
                                            request = request,
                                            cacheDir = attachmentOpenCacheDir(),
                                            progressCallback = progressCallback
                                    )
                    ) {
                        is AttachmentPreparationResult.Terminal -> preparation.payload
                        is AttachmentPreparationResult.Ready ->
                                mapOf(
                                        "status" to "ready",
                                        "path" to preparation.targetFile.absolutePath,
                                        "cached" to preparation.wasCached
                                )
                    }
                }
                .getOrElse { throwable ->
                    RaftAppLog.record(
                            "SlockAttachmentOpen",
                            "attachmentId=${request.optString("attachmentId").take(8)} phase=prepare_preview status=failed type=${throwable::class.java.simpleName} durationMs=${System.currentTimeMillis() - startedAt}"
                    )
                    mapOf("status" to "failed", "message" to "Unable to prepare attachment")
                }
    }

    private fun AttachmentPreparationResult.Ready.toPrivateAttachmentOpenSource(): AndroidAttachmentContentUriSource? {
        return androidAttachmentPrivateOpenSource(
                context = appContext,
                file = targetFile,
                displayName = requestedFileName,
                mimeType = mimeType
        )
    }

    private fun openResolvedAttachment(
            request: JSONObject,
            owner: AndroidAttachmentOwnerLease,
            source: AndroidAttachmentContentUriSource,
            privateSourceFile: File? = null,
            operationIsCurrent: () -> Boolean = { true }
    ): AndroidAttachmentOpenResult {
        if (!operationIsCurrent()) return AndroidAttachmentOpenResult.cancelled()
        val share = request.optBoolean("share", false)
        val packageArchive = !share && isAndroidPackageArchive(source.displayName, source.mimeType)
        if (!packageArchive) {
            // Share and Open with hand receivers a file named after the attachment: WeChat/QQ and
            // many viewers read the URI's last segment, which for the open cache is the
            // extension-less hash name (and for a public download a MediaStore row id). The
            // package installer reads the archive itself, so Install keeps the cache URI.
            val attachmentId = request.optString("attachmentId").ifBlank { "attachment" }
            val shareMimeType = androidAttachmentShareMimeType(source.displayName, source.mimeType)
            val staged =
                    runCatching {
                        stageAndroidAttachmentShareFile(
                                shareRoot = androidAttachmentShareRoot(appContext),
                                displayName = source.displayName,
                                mimeType = shareMimeType,
                                expectedSizeBytes = source.sizeBytes,
                                linkFrom =
                                        privateSourceFile.takeIf {
                                            source.kind == AndroidAttachmentOpenSourceKind.PrivateCache
                                        }
                        ) {
                            appContext.contentResolver.openInputStream(Uri.parse(source.contentUri))
                                    ?: error("Attachment source is unavailable")
                        }
                    }.getOrElse { throwable ->
                        RaftAppLog.record(
                                "SlockAttachmentOpen",
                                "attachmentId=${attachmentId.take(8)} phase=handoff_stage status=failed share=$share source=${source.kind.diagnosticName} type=${throwable::class.java.simpleName}"
                        )
                        return AndroidAttachmentOpenResult.storageFailed()
                    }
            if (!operationIsCurrent()) return AndroidAttachmentOpenResult.cancelled()
            val stagedResult =
                    launchResolvedAttachment(
                            request = request,
                            owner = owner,
                            source = androidAttachmentShareSource(appContext, staged, shareMimeType),
                            privateSourceFile = staged,
                            operationIsCurrent = operationIsCurrent
                    )
            return preserveAndroidAttachmentOriginResult(stagedResult, source)
        }
        return launchResolvedAttachment(request, owner, source, privateSourceFile, operationIsCurrent)
    }

    private fun launchResolvedAttachment(
            request: JSONObject,
            owner: AndroidAttachmentOwnerLease,
            source: AndroidAttachmentContentUriSource,
            privateSourceFile: File?,
            operationIsCurrent: () -> Boolean = { true }
    ): AndroidAttachmentOpenResult {
        val attachmentId = request.optString("attachmentId").ifBlank { "attachment" }
        val startedAt = System.currentTimeMillis()
        val requestedFileName = source.displayName
        val openMimeType = source.mimeType
        val share = request.optBoolean("share", false)
        // Share sends any file, an apk included, to the chooser; only Open installs a package.
        val isPackageArchive = !share && isAndroidPackageArchive(requestedFileName, openMimeType)
        val openSpec = androidAttachmentOpenLaunchSpec(source, isPackageArchive, share = share)
        val openIntents =
                androidAttachmentOpenIntents(
                        context = appContext,
                        spec = openSpec,
                        chooserTitle =
                                if (share) {
                                    appContext.getString(R.string.attachment_share_chooser_title)
                                } else {
                                    appContext.getString(R.string.attachment_open_with_chooser_title)
                                }
                )
        val result =
                AndroidAttachmentSourceLauncher(
                        sourceIsReadable = {
                            privateSourceFile.isReadableAttachmentOpenSource(source)
                        },
                        hasVisibleHandler = {
                            appContext.packageManager
                                    .queryIntentActivities(
                                            openIntents.targetIntent,
                                            PackageManager.MATCH_DEFAULT_ONLY
                                    )
                                    .isNotEmpty()
                        },
                        runIfOwnerCurrent = { block ->
                            if (!operationIsCurrent()) {
                                null
                            } else {
                                var cancelled = false
                                val value =
                                    ProcessAndroidAttachmentOwners.runIfLaunchable(owner) {
                                        if (!operationIsCurrent()) {
                                            cancelled = true
                                            null
                                        } else {
                                            block()
                                        }
                                    }
                                if (cancelled) null else value
                            }
                        },
                        launchSource = {
                            executeAndroidAttachmentPlatformLaunch(
                                    allowViewFallback = isPackageArchive,
                                    launchPrimary = {
                                        appContext.startActivity(openIntents.launchIntent)
                                        if (isPackageArchive) {
                                            RaftAppLog.w(
                                                    "SlockAttachmentOpen",
                                                    "attachment_install_launch attachmentId=${attachmentId.take(8)} intent=install_package source=${source.kind.diagnosticName}"
                                            )
                                        }
                                    },
                                    launchViewFallback = {
                                    val viewIntents =
                                            androidAttachmentOpenIntents(
                                                    context = appContext,
                                                    spec =
                                                        androidAttachmentOpenLaunchSpec(
                                                                source = source,
                                                                packageArchive = false
                                                        ).copy(launchInChooser = false),
                                                    chooserTitle = ""
                                            )
                                    appContext.startActivity(viewIntents.launchIntent)
                                    RaftAppLog.w(
                                            "SlockAttachmentOpen",
                                            "attachment_install_launch attachmentId=${attachmentId.take(8)} intent=view_fallback source=${source.kind.diagnosticName}"
                                    )
                                    },
                                    isActivityNotFound = { throwable ->
                                        throwable is ActivityNotFoundException
                                    }
                            )
                        },
                        isActivityNotFound = { throwable ->
                            throwable is ActivityNotFoundException
                        },
                        onFailure = { throwable ->
                            val failure =
                                    "attachmentId=${attachmentId.take(8)} phase=launch status=failed source=${source.kind.diagnosticName} type=${throwable::class.java.simpleName}"
                            if (isPackageArchive) {
                                RaftAppLog.w("SlockAttachmentOpen", "attachment_install_failed $failure")
                            } else {
                                RaftAppLog.record("SlockAttachmentOpen", failure)
                            }
                        },
                        packageInstallGate =
                                if (isPackageArchive) {
                                    AndroidPackageInstallPermission.gate(appContext, activity, attachmentId.take(8))
                                } else {
                                    null
                                }
                ).launch(
                        source = source,
                        action =
                            if (isPackageArchive) {
                                AndroidAttachmentOpenAction.Install
                            } else {
                                AndroidAttachmentOpenAction.Open
                            },
                        requiresVisibleHandler = !isPackageArchive
                )
        if (result.status == AndroidAttachmentOpenStatus.Opened) {
            RaftAppLog.record(
                    "SlockAttachmentOpen",
                    "attachmentId=${attachmentId.take(8)} status=opened source=${source.kind.diagnosticName} mimeType=$openMimeType cached=${source.durableCache} durationMs=${System.currentTimeMillis() - startedAt}"
            )
        } else if (result.status == AndroidAttachmentOpenStatus.NoApp) {
            val noApp =
                    "attachmentId=${attachmentId.take(8)} status=no_app source=${source.kind.diagnosticName} mimeType=$openMimeType durationMs=${System.currentTimeMillis() - startedAt}"
            if (isPackageArchive) {
                RaftAppLog.w("SlockAttachmentOpen", "attachment_install_no_installer $noApp")
            } else {
                RaftAppLog.record("SlockAttachmentOpen", noApp)
            }
        }
        return result
    }

    private fun publishAttachmentToDownloads(
            identity: AndroidAttachmentPublicIdentity,
            downloadId: String,
            owner: AndroidAttachmentOwnerLease,
            source: File,
            displayName: String,
            mimeType: String,
            progressCallback: ((Map<String, Any>) -> Unit)?
    ): Map<String, Any> {
        val resolver = appContext.contentResolver
        val authority = ProcessAndroidAttachmentPublicDownloads.get(appContext)
        val mediaStoreRequestToken = UUID.randomUUID().toString().replace("-", "")
        val transaction =
                AndroidAttachmentPublicDownloadTransaction(
                        authority = authority,
                        identity = identity,
                        displayName = displayName,
                        mimeType = mimeType,
                        deleteExact = { uri ->
                            runCatching { resolver.delete(Uri.parse(uri), null, null) > 0 }.getOrDefault(false)
                        }
                )
        val result =
                try {
                    attachmentDownloadsExportCoordinator.exportIfCurrent(
                        request =
                                AttachmentDownloadsExportRequest(
                                        downloadId = downloadId,
                                        source = source,
                                        displayName = displayName,
                                        mimeType = mimeType,
                                        owner = owner
                                ),
                        backend =
                                object : AttachmentDownloadsExportBackend {
                                    override fun insert(displayName: String, mimeType: String): String? {
                                        val values =
                                                ContentValues().apply {
                                                    put(
                                                            MediaStore.MediaColumns.DISPLAY_NAME,
                                                            pendingAttachmentMediaStoreDisplayName(
                                                                    mediaStoreRequestToken,
                                                                    displayName
                                                            )
                                                    )
                                                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                                                    put(
                                                            MediaStore.MediaColumns.RELATIVE_PATH,
                                                            ANDROID_ATTACHMENT_DOWNLOADS_RELATIVE_PATH
                                                    )
                                                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                                                }
                                        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)?.toString()
                                                ?: return null
                                        if (!transaction.attach(uri)) return null
                                        return uri
                                    }

                                    override fun openOutput(uri: String) = resolver.openOutputStream(Uri.parse(uri), "w")

                                    override fun publish(uri: String): Boolean {
                                        val values =
                                                ContentValues().apply {
                                                    put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                                                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                                                }
                                        if (resolver.update(Uri.parse(uri), values, null, null) <= 0) return false
                                        return transaction.verifyPublished(uri, source.length())
                                    }

                                    override fun deletePending(uri: String): Boolean =
                                            resolver.delete(
                                                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                                                    "${MediaStore.MediaColumns._ID} = ? AND " +
                                                            "${MediaStore.MediaColumns.IS_PENDING} = ? AND " +
                                                            "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?) AND " +
                                                            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                                                    arrayOf(
                                                            android.content.ContentUris.parseId(Uri.parse(uri)).toString(),
                                                            "1",
                                                            ANDROID_ATTACHMENT_DOWNLOADS_RELATIVE_PATH,
                                                            "$ANDROID_ATTACHMENT_DOWNLOADS_RELATIVE_PATH/",
                                                            "$ANDROID_ATTACHMENT_PENDING_NAME_PREFIX%"
                                                    )
                                            ) > 0

                                    override fun rowState(uri: String): AttachmentDownloadsRowState =
                                            runCatching {
                                                        val cursor = resolver.query(
                                                                Uri.parse(uri),
                                                                arrayOf(MediaStore.MediaColumns.IS_PENDING),
                                                                null,
                                                                null,
                                                                null
                                                        ) ?: return@runCatching AttachmentDownloadsRowState.Unknown
                                                        cursor.use {
                                                            if (!cursor.moveToFirst()) {
                                                                AttachmentDownloadsRowState.Missing
                                                            } else {
                                                                val pendingIndex =
                                                                        cursor.getColumnIndex(
                                                                                MediaStore.MediaColumns.IS_PENDING
                                                                        )
                                                                if (pendingIndex < 0) {
                                                                    AttachmentDownloadsRowState.Unknown
                                                                } else if (cursor.getInt(pendingIndex) == 1) {
                                                                    AttachmentDownloadsRowState.Pending
                                                                } else {
                                                                    AttachmentDownloadsRowState.Published
                                                                }
                                                            }
                                                        }
                                                    }
                                                    .getOrDefault(AttachmentDownloadsRowState.Unknown)
                                },
                        operationIsCurrent = { ProcessAndroidAttachmentOwners.admit(owner) },
                        observer = { progress ->
                            RaftAppLog.record(
                                    "SlockAttachmentExport",
                                    "phase=${progress.phase} keyHash=${downloadId.hashCode().toString(16)} " +
                                            "downloadedBytes=${progress.transfer.bytesDone} totalBytes=${progress.transfer.bytesTotal}"
                            )
                            progressCallback?.invoke(progress.toAndroidBridgePayload())
                                }
                    )
                } catch (throwable: Throwable) {
                    transaction.abort()
                    deleteDirectAttachmentCache(source, expectedAttemptToken = null)
                    throw throwable
                }
        val finalResult =
                finalizePublishedAttachmentDownload(
                        transaction = transaction,
                        result = result,
                        deletePrivateStaging = {
                            deleteDirectAttachmentCache(source, expectedAttemptToken = null)
                        }
                )
        RaftAppLog.record(
                "SlockAttachmentExport",
                "phase=terminal keyHash=${downloadId.hashCode().toString(16)} status=${finalResult.status} " +
                        "failurePhase=${finalResult.failurePhase.orEmpty()} sizeBytes=${finalResult.sizeBytes} " +
                        "storageCode=${finalResult.storageDiagnosticCode.orEmpty()} " +
                        "storageVerifyInspections=${finalResult.storageVerificationAttempts} " +
                        "storageCommitInspections=${finalResult.storageCommitAttempts}"
        )
        return buildMap {
            put("status", finalResult.status)
            put("message", finalResult.message)
            put("cached", finalResult.status == "saved")
            put("sizeBytes", finalResult.sizeBytes)
            finalResult.uri?.let { put("uri", it) }
            finalResult.fileName?.let { put("fileName", it) }
            finalResult.failurePhase?.let { put("phase", it) }
        }
    }

    private fun publishAttachmentToImages(
            downloadId: String,
            operationId: String,
            owner: AndroidAttachmentOwnerLease,
            source: File,
            displayName: String,
            mimeType: String,
            width: Int,
            height: Int,
            cached: Boolean,
            progressCallback: ((Map<String, Any>) -> Unit)?
    ): Map<String, Any> {
        val resolver = appContext.contentResolver
        val mediaStoreRequestToken = UUID.randomUUID().toString().replace("-", "")
        val result =
                attachmentDownloadsExportCoordinator.exportIfCurrent(
                        request =
                                AttachmentDownloadsExportRequest(
                                        downloadId = downloadId,
                                        operationId = operationId,
                                        source = source,
                                        displayName = displayName,
                                        mimeType = mimeType,
                                        owner = owner
                                ),
                        backend =
                                object : AttachmentDownloadsExportBackend {
                                    override fun insert(displayName: String, mimeType: String): String? {
                                        val values = ContentValues()
                                        values.put(
                                                MediaStore.MediaColumns.DISPLAY_NAME,
                                                pendingAttachmentMediaStoreDisplayName(mediaStoreRequestToken, displayName)
                                        )
                                        values.put(MediaStore.MediaColumns.RELATIVE_PATH, ANDROID_ATTACHMENT_IMAGES_RELATIVE_PATH)
                                        values.put(MediaStore.MediaColumns.IS_PENDING, 1)
                                        values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                                        return resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)?.toString()
                                    }

                                    override fun openOutput(uri: String) = resolver.openOutputStream(Uri.parse(uri), "w")

                                    override fun publish(uri: String): Boolean {
                                        val values = ContentValues().apply {
                                            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                                            put(MediaStore.MediaColumns.IS_PENDING, 0)
                                        }
                                        return resolver.update(Uri.parse(uri), values, null, null) > 0
                                    }

                                    override fun deletePending(uri: String): Boolean {
                                        return resolver.delete(
                                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                                                "${MediaStore.MediaColumns._ID} = ? AND " +
                                                        "${MediaStore.MediaColumns.IS_PENDING} = ? AND " +
                                                        "${MediaStore.MediaColumns.RELATIVE_PATH} IN (?, ?) AND " +
                                                        "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                                                arrayOf(
                                                        android.content.ContentUris.parseId(Uri.parse(uri)).toString(),
                                                        "1",
                                                        ANDROID_ATTACHMENT_IMAGES_RELATIVE_PATH,
                                                        "$ANDROID_ATTACHMENT_IMAGES_RELATIVE_PATH/",
                                                        "$ANDROID_ATTACHMENT_PENDING_NAME_PREFIX%"
                                                )
                                        ) > 0
                                    }

                                    override fun rowState(uri: String): AttachmentDownloadsRowState {
                                        return runCatching {
                                                    resolver.query(
                                                            Uri.parse(uri),
                                                            arrayOf(MediaStore.MediaColumns.IS_PENDING),
                                                            null,
                                                            null,
                                                            null
                                                    )?.use { cursor ->
                                                        if (!cursor.moveToFirst()) return@use AttachmentDownloadsRowState.Missing
                                                        val index = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                                                        if (index < 0) AttachmentDownloadsRowState.Unknown
                                                        else if (cursor.getInt(index) == 1) AttachmentDownloadsRowState.Pending
                                                        else AttachmentDownloadsRowState.Published
                                                    } ?: AttachmentDownloadsRowState.Unknown
                                                }
                                                .getOrDefault(AttachmentDownloadsRowState.Unknown)
                                    }
                                },
                        operationIsCurrent = {
                            ProcessAndroidAttachmentExportAuthorities.isCurrent(
                                    owner,
                                    downloadId,
                                    operationId
                            )
                        },
                        observer = { progress -> progressCallback?.invoke(progress.toAndroidBridgePayload()) }
                )
        return buildMap {
            put("status", result.status)
            put("message", if (result.status == "saved") "Saved to Photos" else result.message)
            put("cached", cached)
            put("sizeBytes", result.sizeBytes)
            put("mimeType", mimeType)
            put("pixelWidth", width)
            put("pixelHeight", height)
            result.uri?.let { put("uri", it) }
            result.fileName?.let { put("fileName", it) }
            result.failurePhase?.let { put("phase", it) }
        }
    }

    private fun attachmentCacheDir(): File =
            File(appContext.cacheDir, ANDROID_ATTACHMENT_PRIVATE_STAGING_DIR_NAME)

    private fun attachmentOpenCacheDir(): File =
            File(attachmentCacheDir(), ANDROID_ATTACHMENT_PRIVATE_OPEN_DIR_NAME)

    private fun attachmentCacheFile(request: JSONObject, principalKey: String): File =
            attachmentCacheFile(
                    attachmentId = request.optString("attachmentId").takeIf { it.isNotBlank() } ?: "attachment",
                    principalKey = principalKey
            )

    private fun attachmentCacheFile(
            attachmentId: String,
            principalKey: String,
            cacheDir: File = attachmentCacheDir()
    ): File =
            File(
                    cacheDir,
                    androidAttachmentPrivateCacheFileName(
                            AndroidAttachmentPublicIdentity(
                                    principalKey = principalKey,
                                    attachmentId = attachmentId
                            )
                    )
            )

    private fun File.isUsableAttachmentCacheFile(): Boolean =
            isFile &&
                    length() > 0L &&
                    System.currentTimeMillis() - lastModified() <= ATTACHMENT_CACHE_MAX_AGE_MS

    private fun downloadAttachmentToFile(
            owner: AndroidAttachmentOwnerLease,
            urlText: String,
            targetFile: File,
            downloadId: String,
            requestedMimeType: String?,
            operationId: String = "",
            operationIsCurrent: () -> Boolean = { true },
            progressCallback: ((Map<String, Any>) -> Unit)? = null
    ): DirectAttachmentDownloadCompletion {
        val requestStartedAt = SystemClock.elapsedRealtime()
        val downloadKeyHash = downloadId.hashCode().toString(16)
        val resultRef = AtomicReference<AttachmentDownloadResult?>()
        val completed = CountDownLatch(1)
        val ownerOperation =
                AndroidAttachmentDirectDownloadOwnerOperation(
                        registry = ProcessAndroidAttachmentOwners,
                        owner = owner,
                        operationId = "direct-download:$downloadId:${operationId.ifBlank { "default" }}",
                        cleanupAttempt = { attemptToken ->
                            cleanupDirectAttachmentAttempt(targetFile, attemptToken)
                        }
                )
        val observer =
                object : AttachmentDownloadObserver {
                    override fun onProgress(progress: AttachmentDownloadProgress) {
                        if (!ProcessAndroidAttachmentOwners.admit(owner) || !operationIsCurrent()) {
                            AttachmentDownloadCoordinator.control(
                                    downloadId = downloadId,
                                    expectedAttemptToken = progress.attemptToken,
                                    action = "cancel"
                            )
                            return
                        }
                        RaftAppLog.record(
                                "SlockAttachmentDownload",
                                "engine=direct phase=${progress.phase} keyHash=$downloadKeyHash " +
                                        "downloadedBytes=${progress.downloadedBytes} " +
                                        "expectedBytes=${progress.totalBytes ?: -1L} " +
                                        "elapsedMs=${SystemClock.elapsedRealtime() - requestStartedAt}"
                        )
                        progressCallback?.invoke(progress.toAndroidBridgePayload())
                    }

                    override fun onComplete(result: AttachmentDownloadResult) {
                        resultRef.set(result)
                        completed.countDown()
                    }
                }
        if (!operationIsCurrent() ||
                !ownerOperation.start {
                    AttachmentDownloadCoordinator.start(
                            downloadId = downloadId,
                            targetKey = targetFile.absolutePath,
                            url = urlText,
                            targetPath = targetFile.absolutePath,
                            observer = observer
                    )
                }) {
            throw AttachmentDownloadStoppedException()
        }
        try {
            completed.await()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            ownerOperation.cancelAndCleanup()
            throw AttachmentDownloadStoppedException()
        }
        val result =
                resultRef.get()
                        ?: run {
                            ownerOperation.cancelAndCleanup()
                            throw IllegalStateException("Attachment download ended without a result")
                        }
        if (!operationIsCurrent()) {
            ownerOperation.cancelAndCleanup()
            throw AttachmentDownloadStoppedException()
        }
        return when (result.status) {
            "complete" ->
                    DirectAttachmentDownloadCompletion(
                            contentType = result.contentType ?: requestedMimeType,
                            ownerOperation = ownerOperation,
                            contentDisposition = result.contentDisposition
                    )
            "cancelled" -> {
                ownerOperation.close()
                throw AttachmentDownloadStoppedException()
            }
            else -> {
                ownerOperation.cancelAndCleanup()
                throw AttachmentDownloadFailedException(
                        errorKind = result.errorKind,
                        message = result.message ?: result.errorKind ?: "Attachment download failed"
                )
            }
        }
    }

    private fun cleanupDirectAttachmentAttempt(targetFile: File, attemptToken: String) {
        val targetKey = targetFile.absolutePath
        val reservation =
                AttachmentDownloadCoordinator.beginTargetCleanup(
                        targetKey = targetKey,
                        expectedAttemptToken = attemptToken
                )
        if (reservation.status == "stale") return
        try {
            runCatching { targetFile.delete() }
        } finally {
            AttachmentDownloadCoordinator.finishTargetCleanup(targetKey, reservation.token)
        }
    }

    private fun cleanupAttachmentCache(cacheDir: File, principalKey: String) {
        cacheDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("$principalKey-") && !it.name.contains(".part") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(ATTACHMENT_CACHE_MAX_FILES)
                ?.forEach { runCatching { it.delete() } }
    }

    private fun guessAttachmentMimeType(fileName: String, mimeType: String?): String {
        if (fileName.substringAfterLast('.', missingDelimiterValue = "").equals("apk", ignoreCase = true)) {
            return ANDROID_PACKAGE_ARCHIVE_MIME_TYPE
        }
        val normalized = mimeType?.substringBefore(';')?.trim()?.takeIf { it.contains('/') }
        if (normalized.equals(ANDROID_PACKAGE_ARCHIVE_MIME_TYPE, ignoreCase = true)) {
            return ANDROID_PACKAGE_ARCHIVE_MIME_TYPE
        }
        // A generic server type (application/octet-stream, ...) defers to the file extension.
        return androidAttachmentShareMimeType(fileName, normalized)
    }

    private fun isAndroidPackageArchive(fileName: String, mimeType: String): Boolean =
            mimeType.equals(ANDROID_PACKAGE_ARCHIVE_MIME_TYPE, ignoreCase = true) ||
                    fileName.substringAfterLast('.', missingDelimiterValue = "").equals("apk", ignoreCase = true)

    private fun safeUrlForDiagnostics(rawUrl: String): String =
            runCatching {
                val url = URL(rawUrl)
                "${url.protocol}://${url.host}${url.path}"
            }.getOrDefault(rawUrl.substringBefore("?").take(160))

    companion object {
        const val MODULE_NAME = "HRBridgeModule"

        /**
         * Methods `BridgeModule` calls with `syncCall = true` that answer from their return value.
         * They are cheap and thread-safe, so [KuiklyBridgeModuleTransport.callSync] runs them on the
         * calling thread (Kuikly ran them on its context thread, not the main thread).
         */
        internal val synchronousMethods: Set<String> = setOf("urlEncode", "urlDecode", "currentTimestamp")

        internal fun isSynchronousMethod(method: String): Boolean = method in synchronousMethods
        private val handsUpdateDownloads = ConcurrentHashMap<String, HandsUpdateDownload>()
        private val handsUpdateDownloadLock = Any()
        private val handsDownloadCompleteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val handsDeltaUpdateCallOwner = HandsDeltaUpdateCallOwner()
        private val handsUpdateStatusCoalescer =
            HandsUpdateStatusCoalescer(fetchScope = handsDownloadCompleteScope)
        @Volatile private var pendingHandsAutoInstallKey: String? = null
        @Volatile private var wifiPreloadAttemptedVersionCode: Long = 0L
        private const val REQUEST_NOTIFICATIONS_CODE = 4207
        private const val ATTACHMENT_CACHE_MAX_FILES = 80
        private const val ATTACHMENT_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val THREAD_SHARE_IMAGE_CACHE_DIR_NAME = "slock-share-images"
        private const val THREAD_SHARE_IMAGE_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val HANDS_FEEDBACK_ATTACHMENT_CACHE_DIR_NAME = "hands-feedback-attachments"
        private const val HANDS_FEEDBACK_ATTACHMENT_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val ANDROID_PACKAGE_ARCHIVE_MIME_TYPE = "application/vnd.android.package-archive"
        private const val HANDS_INSTALL_OPENED = "opened"
        private const val HANDS_INSTALL_PERMISSION_REQUIRED = "permission_required"
        private const val HANDS_INSTALL_FAILED = "failed"

        internal fun resumePendingHandsAutoInstall(context: Context) {
            if (!BuildConfig.HANDS_APK_UPDATE_ENABLED) return
            val key = pendingHandsAutoInstallKey ?: return
            val download =
                    handsUpdateDownloads[key]
                            ?: run {
                                pendingHandsAutoInstallKey = null
                                return
                            }
            if (download.failed || download.status() != DownloadManager.STATUS_SUCCESSFUL) return
            if (!canRequestPackageInstalls(context)) return
            openHandsDownloadedApkOrRequestPermission(
                    context = context,
                    download = download,
                    source = "permission_resume"
            )
        }

        /**
         * Hands delta route (Alpha, Preview, and Main), on resume: Raft is back from the "Install
         * unknown apps" switch it led to for a waiting update (requestHandsDeltaInstallPermission).
         * Android restarts Raft when the switch changes, hence the stored marker. When Raft may
         * install now, the waiting installer reopens once, with no new check or download; a denial
         * clears the marker and opens nothing.
         */
        internal fun resumeHandsDeltaInstallAfterPermission(context: Context, scope: CoroutineScope) {
            val appContext = context.applicationContext
            // Run route resolution, marker lookup, and install-permission IPC off the main thread
            // (#proj-mobile:#269); hop back to Main only when reopening the system installer.
            scope.launch(Dispatchers.IO) {
                val updateRoute = handsUpdateRouteForRuntime(appContext)
                if (!updateRoute.deltaEnabled) return@launch
                val checker by lazy {
                    handsDeltaUpdateChecker(
                            context = appContext,
                            updateRoute = updateRoute,
                            arch = handsUpdateArch(appContext),
                            deviceId = HandsDeviceId.get(appContext),
                            languageTag = null
                    )
                }
                val outcome =
                        try {
                            handsDeltaPermissionResume(
                                    marker = RaftAppUpdatePermissionResume.repository,
                                    canInstall = { checker.canInstallUpdates() },
                                    reopen = {
                                        withContext(Dispatchers.Main.immediate) {
                                            handsDeltaUpdateCallOwner.runIfEligible(eligible = true) {
                                                checker.reopenPendingInstaller()
                                            }
                                        }
                                    }
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            RaftAppLog.w(
                                    "SlockHandsUpdate",
                                    "install_permission_resume_failed error=${error.javaClass.simpleName}"
                            )
                            return@launch
                        }
                if (outcome != HandsDeltaPermissionResume.NotWaiting) {
                    RaftAppLog.w("SlockHandsUpdate", "install_permission_resume outcome=${outcome.diagnosticName}")
                }
            }
        }

        /** The ABI an update is asked for; part of the Hands delta route's update authority. */
        private fun handsUpdateArch(context: Context): String? = handsUpdateArchForRuntime(context)

        /**
         * The Hands delta route's [UpdateChecker] (Alpha, Preview, and Main). Every caller builds
         * the same update authority (base URL, app, channel, product, platform, arch), so all of
         * them see one transaction.
         */
        private fun handsDeltaUpdateChecker(
                context: Context,
                updateRoute: HandsUpdateRoute,
                arch: String?,
                deviceId: String,
                languageTag: String?
        ): UpdateChecker =
                UpdateChecker(
                        context = context,
                        baseUrl = BuildConfig.HANDS_BASE_URL,
                        appSlug = updateRoute.appSlug,
                        installedVersionCode = BuildConfig.VERSION_CODE.toLong(),
                        channel = updateRoute.channel,
                        productType = "android-apk",
                        platform = "android",
                        arch = arch,
                        deviceId = deviceId,
                        deltaApplyEnabled = true,
                        languageTag = languageTag,
                        eventListener =
                                HandsUpdateEventListener { event ->
                                    RaftAppLog.infoAlways(
                                            "SlockHandsUpdate",
                                            handsUpdateEventLogLine(
                                                    name = event.name,
                                                    stateWire = event.state.wireValue,
                                                    targetVersionCode = event.targetVersionCode,
                                                    errorCode = event.errorCode,
                                                    requestedLanguageTag = event.requestedLanguageTag,
                                                    resolvedLanguageTag = event.resolvedLanguageTag
                                            )
                                    )
                                    if (handsUpdateEventShouldRefresh(event.name)) {
                                        emitHandsUpdateStatusEvent()
                                    }
                                }
                )

        private fun handsUpdateRouteForRuntime(context: Context): HandsUpdateRoute =
                build.raft.app.shared.handsUpdateRouteForRuntime(context)

        internal fun emitPlayUpdateStatusEvent() {
            emitHandsUpdateStatusEvent()
        }

        private fun emitHandsUpdateStatusEvent() {
            handsUpdateStatusCoalescer.invalidate()
            postAndroidAppScopeEvent(
                    eventName = RAFT_APP_UPDATE_EVENT,
                    eventData = JSONObject().put("source", "android")
            )
        }

        private fun openHandsDownloadedApkOrRequestPermission(
                context: Context,
                download: HandsUpdateDownload,
                source: String
        ): String {
            if (!BuildConfig.HANDS_APK_UPDATE_ENABLED) return HANDS_INSTALL_FAILED
            if (!canRequestPackageInstalls(context)) {
                pendingHandsAutoInstallKey = download.key
                openUnknownAppSourcesSettings(context)
                RaftAppLog.infoAlways(
                        "SlockHandsUpdate",
                        "install_permission_required source=$source key=${download.key} downloadId=${download.downloadId}"
                )
                return HANDS_INSTALL_PERMISSION_REQUIRED
            }
            pendingHandsAutoInstallKey = download.key
            return runCatching {
                        openDownloadedHandsApk(context, download.downloadManager, download.downloadId, download.fileName)
                        pendingHandsAutoInstallKey = null
                        HANDS_INSTALL_OPENED
                    }
                    .getOrElse { error ->
                        RaftAppLog.infoAlways(
                                "SlockHandsUpdate",
                                "install_intent_failed source=$source key=${download.key} downloadId=${download.downloadId} error=${error.javaClass.simpleName}"
                        )
                        HANDS_INSTALL_FAILED
                    }
        }

        /**
         * Runs `canRequestPackageInstalls` and DownloadManager/FileProvider URI resolution on
         * `Dispatchers.IO`, then starts the installer or unknown-sources settings Activity on
         * `Dispatchers.Main`.
         */
        private suspend fun openHandsDownloadedApkOrRequestPermissionAsync(
                context: Context,
                download: HandsUpdateDownload,
                source: String
        ): String {
            if (!BuildConfig.HANDS_APK_UPDATE_ENABLED) return HANDS_INSTALL_FAILED
            val canInstall =
                    try {
                        withContext(Dispatchers.IO) { canRequestPackageInstalls(context) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        RaftAppLog.infoAlways(
                                "SlockHandsUpdate",
                                "install_permission_check_failed downloadId=${download.downloadId} error=${error.javaClass.simpleName}"
                        )
                        return HANDS_INSTALL_FAILED
                    }
            if (!canInstall) {
                pendingHandsAutoInstallKey = download.key
                withContext(Dispatchers.Main) {
                    openUnknownAppSourcesSettings(context)
                }
                RaftAppLog.infoAlways(
                        "SlockHandsUpdate",
                        "install_permission_required source=$source key=${download.key} downloadId=${download.downloadId}"
                )
                return HANDS_INSTALL_PERMISSION_REQUIRED
            }
            pendingHandsAutoInstallKey = download.key
            return try {
                val installIntent =
                        withContext(Dispatchers.IO) {
                            buildDownloadedHandsApkInstallIntent(
                                    context = context,
                                    downloadManager = download.downloadManager,
                                    downloadId = download.downloadId,
                                    fileName = download.fileName
                            )
                        }
                withContext(Dispatchers.Main) {
                    context.startActivity(installIntent)
                }
                RaftAppLog.infoAlways(
                        "SlockHandsUpdate",
                        "install_intent_opened downloadId=${download.downloadId} uriScheme=${installIntent.data?.scheme.orEmpty()}"
                )
                pendingHandsAutoInstallKey = null
                HANDS_INSTALL_OPENED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                RaftAppLog.infoAlways(
                        "SlockHandsUpdate",
                        "install_intent_failed source=$source key=${download.key} downloadId=${download.downloadId} error=${error.javaClass.simpleName}"
                )
                HANDS_INSTALL_FAILED
            }
        }

        private fun buildDownloadedHandsApkInstallIntent(
                context: Context,
                downloadManager: DownloadManager,
                downloadId: Long,
                fileName: String
        ): Intent {
            val downloadedUri =
                    downloadManager.getUriForDownloadedFile(downloadId)
                            ?: queryDownloadedHandsApkFile(downloadManager, downloadId)?.let { file ->
                                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                            }
                            ?: error("Downloaded APK URI unavailable")
            return Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                setDataAndType(downloadedUri, ANDROID_PACKAGE_ARCHIVE_MIME_TYPE)
                clipData = ClipData.newUri(context.contentResolver, fileName, downloadedUri)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                putExtra(Intent.EXTRA_RETURN_RESULT, false)
            }
        }

        private fun openDownloadedHandsApk(
                context: Context,
                downloadManager: DownloadManager,
                downloadId: Long,
                fileName: String
        ) {
            val installIntent = buildDownloadedHandsApkInstallIntent(context, downloadManager, downloadId, fileName)
            context.startActivity(installIntent)
            RaftAppLog.infoAlways(
                    "SlockHandsUpdate",
                    "install_intent_opened downloadId=$downloadId uriScheme=${installIntent.data?.scheme.orEmpty()}"
            )
        }

        private fun queryDownloadedHandsApkFile(downloadManager: DownloadManager, downloadId: Long): File? {
            val cursor = downloadManager.query(DownloadManager.Query().setFilterById(downloadId)) ?: return null
            cursor.use {
                if (!it.moveToFirst()) return null
                val index = it.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                if (index < 0) return null
                val localUri = it.getString(index)?.takeIf { value -> value.isNotBlank() } ?: return null
                val uri = Uri.parse(localUri)
                return if (uri.scheme == "file" && !uri.path.isNullOrBlank()) File(uri.path!!) else null
            }
        }

        private fun canRequestPackageInstalls(context: Context): Boolean =
                Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                        context.packageManager.canRequestPackageInstalls()

        private fun openUnknownAppSourcesSettings(context: Context) {
            val intent =
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                            data = Uri.parse("package:${context.packageName}")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    } else {
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    }
            runCatching { context.startActivity(intent) }
                    .onFailure {
                        runCatching {
                            context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                            )
                        }
                    }
        }
    }
}

internal class AttachmentDownloadStoppedException : RuntimeException()

internal class AttachmentDownloadFailedException(
        val errorKind: String?,
        message: String
) : RuntimeException(message)

internal fun attachmentSavePreparationFailurePayload(
        throwable: Throwable?
): Map<String, Any> =
        when (throwable) {
            is AttachmentDownloadStoppedException ->
                    mapOf(
                            "status" to "cancelled",
                            "cached" to false,
                            "message" to (throwable.message ?: "Download stopped")
                    )
            is AttachmentDownloadFailedException -> attachmentDownloadFailurePayload(throwable)
            else ->
                    mapOf(
                            "status" to "storage_failed",
                            "cached" to false,
                            "message" to "Unable to prepare attachment storage"
                    )
        }

/**
 * task #319: payload for `attachmentCacheStatus`. `cached` is strictly "public download
 * committed" — it drives the Download-vs-Open-with UI choice and must NOT count the
 * private staging copy. The private copy is reported separately on `privateCached` +
 * `privatePath` so the open path can reuse it without re-fetching the signed URL.
 */
internal fun attachmentCacheStatusPayload(
        committed: AndroidAttachmentPublicRecord?,
        privateCached: Boolean,
        privatePath: String
): Map<String, Any> =
        mapOf(
                "status" to "ok",
                "cached" to (committed != null),
                "privateCached" to privateCached,
                "privatePath" to privatePath,
                "active" to false,
                "attemptToken" to "",
                "recordVersion" to (committed?.generation ?: -1L),
                "sizeBytes" to (committed?.sizeBytes ?: 0L),
                "uri" to committed?.uri.orEmpty()
        )

internal fun attachmentDownloadFailurePayload(
        failure: AttachmentDownloadFailedException
): Map<String, Any> {
    val storageFailure =
            failure.errorKind in setOf("storage_failed", "storage_write", "storage_prepare", "storage_publish")
    return mapOf(
            "status" to if (storageFailure) "storage_failed" else "download_failed",
            "cached" to false,
            "message" to (failure.message ?: "Attachment download failed")
    )
}

private data class DirectAttachmentDownloadCompletion(
        val contentType: String?,
        val ownerOperation: AndroidAttachmentDirectDownloadOwnerOperation,
        val contentDisposition: String? = null
)

private fun AttachmentDownloadProgress.toAndroidBridgePayload(): Map<String, Any> =
        raftTransferBridgePayload(downloadId, attemptToken, sequence, phase, transfer)

internal fun attachmentDownloadPartFiles(targetFile: File): List<File> {
    val legacyName = "${targetFile.name}.part"
    val attemptPrefix = "$legacyName-"
    return targetFile.parentFile
            ?.listFiles()
            ?.filter { file -> file.name == legacyName || file.name.startsWith(attemptPrefix) }
            .orEmpty()
}

internal fun deleteDirectAttachmentCache(
        targetFile: File,
        expectedAttemptToken: String?
): String {
    val targetKey = targetFile.absolutePath
    val reservation =
            AttachmentDownloadCoordinator.beginTargetCleanup(
                    targetKey = targetKey,
                    expectedAttemptToken = expectedAttemptToken
            )
    if (reservation.status == "stale") return "missing"
    try {
        if (reservation.status == "timeout") return "failed"
        val partsDeleted = attachmentDownloadPartFiles(targetFile).all { part -> part.delete() || !part.exists() }
        val targetDeleted = targetFile.delete() || !targetFile.exists()
        return if (partsDeleted && targetDeleted) "deleted" else "failed"
    } finally {
        AttachmentDownloadCoordinator.finishTargetCleanup(targetKey, reservation.token)
    }
}

internal fun clearDirectAttachmentStaging(directory: File): Boolean {
    val targetPrefix = directory.absolutePath.trimEnd(File.separatorChar) + File.separator
    return attachmentDownloadsExportCoordinator.runWithSourceDirectoryCleanup(targetPrefix) {
        val directoryReservation = AttachmentDownloadCoordinator.beginDirectoryCleanup(targetPrefix)
        try {
            val targets = linkedSetOf<File>()
            directoryReservation.targetKeys.mapTo(targets, ::File)
            directory.listFiles().orEmpty().filter(File::isFile).forEach { file ->
                val partMarker = file.name.lastIndexOf(".part-")
                when {
                    partMarker > 0 -> targets += File(file.parentFile, file.name.substring(0, partMarker))
                    file.name.endsWith(".part") -> targets += File(file.parentFile, file.name.removeSuffix(".part"))
                    else -> targets += file
                }
            }
            val targetsClean = targets.all { target ->
                deleteDirectAttachmentCache(target, expectedAttemptToken = null) != "failed"
            }
            val unexpectedChildrenClean = directory.listFiles().orEmpty().all { child ->
                child.deleteRecursively() || !child.exists()
            }
            targetsClean && unexpectedChildrenClean
        } finally {
            AttachmentDownloadCoordinator.finishDirectoryCleanup(targetPrefix, directoryReservation.token)
        }
    }
}

private fun File?.isReadableAttachmentOpenSource(source: AndroidAttachmentContentUriSource): Boolean =
        when (source.kind) {
            AndroidAttachmentOpenSourceKind.PublicDownload -> this == null
            AndroidAttachmentOpenSourceKind.PrivateCache ->
                    this != null && isFile && length() == source.sizeBytes && source.sizeBytes > 0L
        }

private sealed interface AttachmentPreparationResult {
    data class Ready(
            val downloadId: String,
            val owner: AndroidAttachmentOwnerLease,
            val attachmentId: String,
            val requestedFileName: String,
            val targetFile: File,
            val mimeType: String,
            val wasCached: Boolean
    ) : AttachmentPreparationResult

    data class Terminal(
            val payload: Map<String, Any>
    ) : AttachmentPreparationResult
}

private fun JSONObject.attachmentOwnerLease(): AndroidAttachmentOwnerLease? {
    val shellInstanceId = optString("shellInstanceId").takeIf(String::isNotBlank) ?: return null
    val scopeId = optString("ownerScopeId").takeIf(String::isNotBlank) ?: return null
    val principalKey =
            optString("ownerKey").takeIf { it.matches(AndroidAttachmentPrincipalKeyPattern) }
                    ?: return null
    val authEpoch = optLong("ownerAuthEpoch", -1L).takeIf { it >= 0L } ?: return null
    val generation = optLong("ownerGeneration", -1L).takeIf { it >= 0L } ?: return null
    return AndroidAttachmentOwnerLease(shellInstanceId, scopeId, authEpoch, principalKey, generation)
}

private fun JSONObject.publicAttachmentIdentity(
        owner: AndroidAttachmentOwnerLease
): AndroidAttachmentPublicIdentity =
        AndroidAttachmentPublicIdentity(
                principalKey = owner.principalKey,
                attachmentId = optString("attachmentId").takeIf(String::isNotBlank) ?: "attachment"
        )

private fun AndroidAttachmentPublicRecord.toSavedAttachmentPayload(): Map<String, Any> =
        buildMap {
            put("status", "saved")
            // Saved before, so nothing was written now; shared code words the toast (no host text).
            put("alreadySaved", true)
            put("cached", true)
            put("sizeBytes", sizeBytes)
            put("fileName", displayName)
            uri?.let { put("uri", it) }
        }

private val attachmentDownloadsExportCoordinator = AttachmentDownloadsExportCoordinator()

private fun AttachmentDownloadsExportProgress.toAndroidBridgePayload(): Map<String, Any> =
        raftTransferBridgePayload(downloadId, attemptToken, sequence, phase, transfer)

/** The meter state as the bridge `progress` event; values are forwarded, never recomputed. */
private fun raftTransferBridgePayload(
        downloadId: String,
        attemptToken: String,
        sequence: Long,
        phase: String,
        transfer: RaftTransferProgress
): Map<String, Any> =
        buildMap {
            put("downloadId", downloadId)
            put("attemptToken", attemptToken)
            put("sequence", sequence)
            put("phase", phase)
            put("status", "progress")
            put("downloadedBytes", transfer.bytesDone)
            transfer.bytesTotal?.let { put("totalBytes", it) }
            transfer.percent?.let { put("percent", it) }
            transfer.bytesPerSecond?.let { put("bytesPerSecond", it) }
        }

internal fun publicDownloadDisplayName(requestedFileName: String, fallbackExtension: String?): String {
    val baseName =
            requestedFileName
                    .substringAfterLast('/')
                    .substringAfterLast('\\')
                    .map { character ->
                        if (
                            character.isLetterOrDigit() ||
                            character == '.' ||
                            character == '-' ||
                            character == '_' ||
                            character == ' '
                        ) {
                            character
                        } else {
                            '_'
                        }
                    }
                    .joinToString("")
                    .trim()
                    .trim('.')
                    .take(120)
                    .ifBlank { "attachment" }
    if (baseName.contains('.') && !baseName.endsWith('.')) return baseName
    val extension = fallbackExtension?.trim()?.trimStart('.')?.takeIf { it.isNotBlank() }
    return if (extension.isNullOrBlank()) baseName else "$baseName.$extension"
}

private data class HandsUpdateDownload(
        val key: String,
        val versionCode: Long,
        val downloadId: Long,
        val fileName: String,
        val downloadUrl: String,
        val arch: String,
        val downloadManager: DownloadManager,
        val unmeteredWifiOnly: Boolean = false,
        val completionReceiver: BroadcastReceiver? = null,
        @Volatile var autoOpenOnComplete: Boolean = true,
        @Volatile var completed: Boolean = false,
        @Volatile var failed: Boolean = false
) {
    fun progressPayload(): Map<String, Any> {
        val cursor = downloadManager.query(DownloadManager.Query().setFilterById(downloadId))
        cursor?.use {
            if (it.moveToFirst()) {
                val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                return mapOf(
                    "status" to "ok",
                    "token" to downloadId.toString(),
                    "phase" to when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> "ready"
                        DownloadManager.STATUS_FAILED -> "failed"
                        DownloadManager.STATUS_PAUSED -> "paused"
                        else -> "downloading"
                    },
                    "downloadedBytes" to it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    "totalBytes" to it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                )
            }
        }
        return mapOf("status" to "ok", "token" to downloadId.toString(), "phase" to "failed")
    }

    fun status(): Int = statusAndReason().first

    fun statusAndReason(): Pair<Int, Int?> =
            if (completed) {
                DownloadManager.STATUS_SUCCESSFUL to null
            } else {
                queryStatusAndReason()
            }

    private fun queryStatusAndReason(): Pair<Int, Int?> {
        val cursor = downloadManager.query(DownloadManager.Query().setFilterById(downloadId))
                ?: return DownloadManager.STATUS_FAILED to null
        cursor.use {
            if (!it.moveToFirst()) return DownloadManager.STATUS_FAILED to null
            val statusIndex = it.getColumnIndex(DownloadManager.COLUMN_STATUS)
            val status = if (statusIndex >= 0) it.getInt(statusIndex) else DownloadManager.STATUS_FAILED
            val reasonIndex = it.getColumnIndex(DownloadManager.COLUMN_REASON)
            val reason = if (reasonIndex >= 0) it.getInt(reasonIndex) else null
            return status to reason
        }
    }
}

internal fun handsUpdateDownloadKey(
        slug: String,
        channel: String?,
        versionCode: Long,
        arch: String?
): String =
        listOf(
                slug,
                channel.orEmpty(),
                versionCode,
                arch.orEmpty()
        ).joinToString("|")

private fun String.socialProviderDisplayName(): String =
        when (lowercase(Locale.US)) {
            "github" -> "GitHub"
            "google" -> "Google"
            else -> "Social"
        }

private enum class RaftBridgeLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR;

    companion object {
        fun fromWire(value: String?): RaftBridgeLogLevel =
                when (value?.trim()?.lowercase()) {
                    "debug" -> DEBUG
                    "warn" -> WARN
                    "error",
                    "fatal" -> ERROR
                    else -> INFO
                }
    }
}

private fun logSharedAuthDiagnostics(message: String) {
    RaftAppLog.auth("SlockKuikly", "shared_auth $message")
}

internal fun JSONObject.toMap(): Map<String, Any> {
    val map = mutableMapOf<String, Any>()
    val keys = keys()
    while (keys.hasNext()) {
        val key = keys.next()
        when (val value = opt(key)) {
            is JSONObject -> map[key] = value.toMap()
            null -> Unit
            else -> map[key] = value
        }
    }
    return map
}

private fun JSONObject?.toStableLogText(): String {
    this ?: return ""
    val parts = mutableListOf<String>()
    val keys = keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val value = optString(key).take(80)
        if (key.isNotBlank() && value.isNotBlank()) {
            parts += "${key.take(40)}:$value"
        }
    }
    return parts.sorted().joinToString(separator = ",")
}

private fun JSONObject?.toStableStringMap(): Map<String, String> {
    this ?: return emptyMap()
    val result = linkedMapOf<String, String>()
    val keys = keys()
    while (keys.hasNext()) {
        val key = keys.next()
        if (key.isNotBlank()) result[key] = optString(key)
    }
    return result
}

/**
 * Drives [RaftBridgeModule.call] the way the Kuikly renderer did: asynchronous calls on the
 * main thread with the params as JSON text, callback results (maps, org.json values, strings) back
 * as JSON text; synchronous calls ([RaftBridgeModule.isSynchronousMethod]) on the calling
 * thread, answering the method's return value.
 */
internal class KuiklyBridgeModuleTransport(
    private val module: RaftBridgeModule,
) : HostBridgeTransport {
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun call(method: String, paramsJson: String, callback: ((String?) -> Unit)?) {
        val invoke = {
            module.call(method, paramsJson, callback?.let { deliver -> { result: Any? -> deliver(bridgeResultJson(result)) } })
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) invoke() else mainHandler.post(invoke)
    }

    override fun callSync(method: String, paramsJson: String): String? {
        if (!RaftBridgeModule.isSynchronousMethod(method)) return null
        return bridgeResultJson(module.call(method, paramsJson, null)) ?: ""
    }
}

internal fun bridgeResultJson(result: Any?): String? =
    when (result) {
        null -> null
        is String -> result
        is JSONObject -> result.toString()
        is JSONArray -> result.toString()
        is Map<*, *> -> JSONObject(result).toString()
        else -> JSONObject.wrap(result)?.toString()
    }

/** OS light/dark setting carried by a [Configuration.uiMode] value. */
internal fun isAndroidSystemDark(uiMode: Int): Boolean =
    (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

/** Content-root insets policy of [RaftCmpActivity]: fit nothing, pass every inset on. */
private val edgeToEdgeContentRootInsetsListener =
    View.OnApplyWindowInsetsListener { _, insets -> insets }

/**
 * Physical window-inset snapshot reported by the Android host into shared [RaftHostWindowInsets].
 * [safeAreaLeftPx] / [safeAreaRightPx] are physical left/right display cutout and system-bar
 * insets (for landscape punch-hole cameras and 3-button side navigation bars); IME is excluded.
 */
internal data class AndroidRuntimeWindowInsets(
    val statusBarHeightPx: Int,
    val navigationBarHeightPx: Int,
    val safeAreaLeftPx: Int,
    val safeAreaRightPx: Int,
    val statusBarHidden: Boolean,
) {
    fun publishKey(): String =
        "$statusBarHeightPx:$navigationBarHeightPx:$safeAreaLeftPx:$safeAreaRightPx:$statusBarHidden"
}

/**
 * Extracts vertical bar heights and physical horizontal safe areas from [WindowInsets].
 *
 * - API 30+: `systemBars() or displayCutout()` covers status bar, 3-button side navigation bar,
 *   and physical display cutouts/waterfalls without pulling in IME or portrait back-swipe
 *   `systemGestures()` margins.
 * - API 28–29: combines `systemWindowInsetLeft/Right` with `displayCutout.safeInsetLeft/Right`,
 *   and caps `systemWindowInsetBottom` by `stableInsetBottom` so an open IME under `adjustResize`
 *   is never published as navigation-bar safe area.
 */
internal fun extractAndroidRuntimeWindowInsets(
    insets: WindowInsets,
    sdkInt: Int = Build.VERSION.SDK_INT,
    legacyStatusBarVisible: Boolean = true,
    inMultiWindowMode: Boolean = false,
): AndroidRuntimeWindowInsets {
    if (sdkInt >= 30) {
        val top = insets.getInsets(WindowInsets.Type.statusBars()).top.coerceAtLeast(0)
        val navigationBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        val gestureBottom = insets.getInsets(WindowInsets.Type.systemGestures()).bottom
        val horizontalSafeArea =
            insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val hasCaptionBar = insets.getInsets(WindowInsets.Type.captionBar()).top > 0
        return AndroidRuntimeWindowInsets(
            statusBarHeightPx = top,
            navigationBarHeightPx = maxOf(navigationBottom, gestureBottom).coerceAtLeast(0),
            safeAreaLeftPx = horizontalSafeArea.left.coerceAtLeast(0),
            safeAreaRightPx = horizontalSafeArea.right.coerceAtLeast(0),
            statusBarHidden = !inMultiWindowMode && !hasCaptionBar && !insets.isVisible(WindowInsets.Type.statusBars()),
        )
    }
    @Suppress("DEPRECATION")
    val top = insets.systemWindowInsetTop.coerceAtLeast(0)
    @Suppress("DEPRECATION")
    val bottom = minOf(insets.systemWindowInsetBottom, insets.stableInsetBottom).coerceAtLeast(0)
    @Suppress("DEPRECATION")
    val systemLeft = insets.systemWindowInsetLeft
    @Suppress("DEPRECATION")
    val systemRight = insets.systemWindowInsetRight
    val cutout = if (sdkInt >= 28) insets.displayCutout else null
    val left = maxOf(systemLeft, cutout?.safeInsetLeft ?: 0).coerceAtLeast(0)
    val right = maxOf(systemRight, cutout?.safeInsetRight ?: 0).coerceAtLeast(0)
    return AndroidRuntimeWindowInsets(
        statusBarHeightPx = top,
        navigationBarHeightPx = bottom,
        safeAreaLeftPx = left,
        safeAreaRightPx = right,
        statusBarHidden = !inMultiWindowMode && !legacyStatusBarVisible,
    )
}

internal fun lastKnownAndroidRuntimeWindowInsets(statusBarHidden: Boolean): AndroidRuntimeWindowInsets =
    AndroidRuntimeWindowInsets(
        statusBarHeightPx = if (statusBarHidden) 0 else RaftCmpActivity.lastKnownStatusBarTopPx,
        navigationBarHeightPx = RaftCmpActivity.lastKnownNavigationBarBottomPx,
        safeAreaLeftPx = RaftCmpActivity.lastKnownSafeAreaLeftPx,
        safeAreaRightPx = RaftCmpActivity.lastKnownSafeAreaRightPx,
        statusBarHidden = statusBarHidden,
    )

/**
 * Seeds or clears the Android host inset keys on a page's [JSONObject] params. Positive values are
 * written as px strings; zero values remove stale keys so rotating back to portrait or hiding a
 * bar clears previous values without poisoning cold-start fallback detection when all edges are 0.
 */
internal fun applyAndroidRuntimeWindowInsets(
    json: JSONObject,
    hostExcludesNavigationBar: Boolean,
    hostWindowId: String,
    insets: AndroidRuntimeWindowInsets,
): JSONObject =
    json.apply {
        put(RaftCmpActivity.KEY_HOST_EXCLUDES_NAVIGATION_BAR, hostExcludesNavigationBar)
        put(RaftCmpActivity.KEY_KEYBOARD_INSET_EXCLUDES_BOTTOM_SAFE_AREA, true)
        put(RaftCmpActivity.KEY_HOST_WINDOW_ID, hostWindowId)
        val statusBarVisible = !insets.statusBarHidden
        put(RaftCmpActivity.KEY_STATUS_BAR_HIDDEN, insets.statusBarHidden)
        // task #482: feed the real WindowInsets pixel values through the shared resolver's
        // pageData contract (the live per-window event snapshot replaces this on every dispatch).
        if (statusBarVisible && insets.statusBarHeightPx > 0) {
            put("statusBarHeight", insets.statusBarHeightPx.toString())
            put("safeAreaTop", insets.statusBarHeightPx.toString())
        } else {
            remove("statusBarHeight")
            remove("safeAreaTop")
        }
        if (insets.navigationBarHeightPx > 0) {
            put("navigationBarHeight", insets.navigationBarHeightPx.toString())
            put("safeAreaBottom", insets.navigationBarHeightPx.toString())
        } else {
            remove("navigationBarHeight")
            remove("safeAreaBottom")
        }
        if (insets.safeAreaLeftPx > 0) {
            put("safeAreaLeft", insets.safeAreaLeftPx.toString())
        } else {
            remove("safeAreaLeft")
        }
        if (insets.safeAreaRightPx > 0) {
            put("safeAreaRight", insets.safeAreaRightPx.toString())
        } else {
            remove("safeAreaRight")
        }
    }

internal fun androidWindowInsetsChangedPayload(
    hostWindowId: String,
    insets: AndroidRuntimeWindowInsets,
): Map<String, Any> =
    mapOf(
        "statusBarHeightPx" to insets.statusBarHeightPx.toString(),
        "navigationBarHeightPx" to insets.navigationBarHeightPx.toString(),
        "safeAreaLeftPx" to insets.safeAreaLeftPx.toString(),
        "safeAreaRightPx" to insets.safeAreaRightPx.toString(),
        "statusBarHidden" to insets.statusBarHidden,
        RaftCmpActivity.KEY_HOST_WINDOW_ID to hostWindowId,
    )
