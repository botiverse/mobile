package build.raft.webcontainer

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.webkit.MimeTypeMap
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Optional custom Android share presenter (primarily for host customization or Robolectric tests). */
fun interface WebContainerAndroidSharePresenter {
    fun present(
        context: Context,
        request: WebContainerShareRequest,
        folder: File?,
    )
}

/**
 * Android configuration for in-page `navigator.share` file staging and chooser launch.
 *
 * Host apps whose `FileProvider` XML exposes a specific cache subdirectory (e.g. `app-share-files`)
 * provide a [WebContainerAndroidShareConfig] through [LocalAndroidWebShareConfig].
 */
data class WebContainerAndroidShareConfig(
    val stagingDirName: String = DEFAULT_WEB_CONTAINER_SHARE_STAGING_DIR_NAME,
    val fileProviderAuthorityProvider: (Context) -> String = { "${it.packageName}.fileprovider" },
    val presenter: WebContainerAndroidSharePresenter? = null,
)

/** Optional CompositionLocal supplying Android `navigator.share` staging and FileProvider settings. */
val LocalAndroidWebShareConfig = staticCompositionLocalOf<WebContainerAndroidShareConfig?> { null }

internal const val WEB_CONTAINER_SHARE_EXPIRY_RECHECK_MS: Long = 10_000L

internal val WebContainerAndroidShareIo: Executor by lazy {
    ThreadPoolExecutor(
        0,
        1,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue<Runnable>(),
    )
}

internal class WebContainerAndroidStagedShareSignal(
    val signal: WebContainerShareSignal,
    val folder: File?,
)

/**
 * Per-bridge Android share session writing streamed chunks into `<shareRoot>/<uuid>/<safeName>`
 * off the UI thread. [abortPending] cancels in-flight shares while keeping the session open for
 * keep-alive reuse; [close] permanently ends the session when the bridge is removed or destroyed.
 */
internal class WebContainerAndroidShareSession(
    private val defaultShareRoot: File,
    private val nowElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val nowWallMs: () -> Long = { System.currentTimeMillis() },
) : WebContainerShareSink {
    private val folders = HashMap<String, File>()
    private val fileNames = HashMap<String, List<String>>()
    private val receiver = WebContainerShareReceiver(sink = this, nowMillis = nowElapsedMs)
    private var activeShareRoot: File = defaultShareRoot
    private var closed: Boolean = false

    @Synchronized
    fun accept(raw: String, shareRoot: File = defaultShareRoot): List<WebContainerAndroidStagedShareSignal>? {
        if (closed) return emptyList()
        activeShareRoot = shareRoot
        return receiver.accept(raw)?.map(::staged)
    }

    @Synchronized
    fun hasPending(): Boolean = receiver.pendingCount > 0

    @Synchronized
    fun abortPending(reason: String): List<WebContainerAndroidStagedShareSignal> =
        receiver.abortAll(reason).map(::staged)

    @Synchronized
    fun close(): List<WebContainerAndroidStagedShareSignal> {
        closed = true
        return receiver.abortAll("closed").map(::staged)
    }

    @Synchronized
    fun expire(): List<WebContainerAndroidStagedShareSignal> = receiver.expire().map(::staged)

    private fun staged(signal: WebContainerShareSignal): WebContainerAndroidStagedShareSignal {
        val folder =
            if (signal is WebContainerShareSignal.Ready) {
                fileNames.remove(signal.request.id)
                folders.remove(signal.request.id)?.also { it.setLastModified(nowWallMs()) }
            } else {
                null
            }
        return WebContainerAndroidStagedShareSignal(signal, folder)
    }

    override fun open(id: String, fileNames: List<String>) {
        discard(id)
        val shareRoot = activeShareRoot
        sweep(shareRoot)
        val folder = File(shareRoot, UUID.randomUUID().toString())
        check(folder.mkdirs()) { "share folder" }
        folders[id] = folder
        this.fileNames[id] = fileNames
        fileNames.forEach { name ->
            val target = File(folder, name)
            check(target.parentFile == folder && target.createNewFile()) { "share file" }
        }
    }

    override fun append(id: String, fileIndex: Int, bytes: ByteArray) {
        val folder = checkNotNull(folders[id]) { "share folder" }
        val target = File(folder, checkNotNull(fileNames[id]) { "share files" }[fileIndex])
        FileOutputStream(target, true).use { it.write(bytes) }
    }

    override fun discard(id: String) {
        fileNames.remove(id)
        folders.remove(id)?.deleteRecursively()
    }

    private fun sweep(shareRoot: File) {
        val activeEntryNames = folders.values.mapTo(HashSet()) { it.name }
        val entries = shareRoot.listFiles()?.filter { it.isDirectory && it.name !in activeEntryNames } ?: return
        val stale =
            webContainerShareStaleStagingEntries(
                entries = entries.map { it.name to it.lastModified() },
                nowMillis = nowWallMs(),
            ).toSet()
        entries.filter { it.name in stale }.forEach { runCatching { it.deleteRecursively() } }
    }
}

/**
 * Presents Android's system share sheet for a completed [WebContainerShareRequest]. Staged files
 * are exposed via `FileProvider` with `FLAG_GRANT_READ_URI_PERMISSION` and `ClipData` so Android
 * 10+ share sheets render image previews cleanly.
 */
internal fun presentAndroidWebContainerShare(
    context: Context,
    request: WebContainerShareRequest,
    folder: File?,
    shareConfig: WebContainerAndroidShareConfig,
): Result<Unit> =
    runCatching {
        val customPresenter = shareConfig.presenter
        if (customPresenter != null) {
            customPresenter.present(context, request, folder)
            return@runCatching
        }
        val authority = shareConfig.fileProviderAuthorityProvider(context)
        val intent =
            if (request.files.isEmpty()) {
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, webContainerShareText(request.title, request.text, request.url))
                    if (request.title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, request.title)
                }
            } else {
                checkNotNull(folder) { "share folder" }
                val uris =
                    ArrayList(
                        request.files.map { file ->
                            val target = File(folder, file.name)
                            check(target.isFile && target.parentFile == folder && target.length() == file.size) {
                                "share file"
                            }
                            FileProvider.getUriForFile(context, authority, target)
                        },
                    )
                val type =
                    webContainerShareIntentType(
                        request.files.map { file ->
                            webContainerShareResolveMimeType(file.name, file.mimeType) { extension ->
                                MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                            }
                        },
                    )
                (
                    if (uris.size == 1) {
                        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
                    } else {
                        Intent(Intent.ACTION_SEND_MULTIPLE)
                            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    }
                ).apply {
                    this.type = type
                    if (request.title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, request.title)
                    webContainerShareText("", request.text, request.url)
                        .takeIf { it.isNotBlank() }
                        ?.let { putExtra(Intent.EXTRA_TEXT, it) }
                    clipData =
                        ClipData.newRawUri(request.files.first().name, uris[0]).also { clip ->
                            uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                        }
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        val launchContext = findLiveAndroidActivity(context) ?: context
        val chooser = Intent.createChooser(intent, request.title.takeIf { it.isNotBlank() })
        if (request.files.isNotEmpty()) chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (launchContext !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launchContext.startActivity(chooser)
    }
