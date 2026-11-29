package build.raft.app.shared

import android.content.Context
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.network.SharedBinaryDownloader
import build.raft.app.network.SharedDownloadedBytes
import build.raft.app.network.binaryDownloadUrlDiagnostics
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

internal data class RaftReleaseNotesDocument(
    val bytes: ByteArray,
    val mimeType: String,
    val source: String,
    val contentSha256: String = "",
)

internal enum class RaftReleaseNotesRefreshOutcome(val wireValue: String) {
    /** Disk cache was updated with different HTML; an open WebView showing the prior copy should reload. */
    Updated("updated"),
    /** Network HTML matched the cached copy; no reload needed. */
    Unchanged("unchanged"),
    /** The document was just loaded live from network on this open; skipped duplicate fetch. */
    AlreadyFresh("already_fresh"),
    /** Network fetch failed or returned an unusable payload; existing cache was preserved. */
    Failed("failed"),
    /** URL is not a supported Hands release-notes URL. */
    InvalidUrl("invalid_url"),
}

/**
 * Disk cache for Hands release-notes HTML pages (`https://hands.build/notes/...`) with
 * stale-while-revalidate support:
 *
 * - Prefetched alongside update checks/installer preloads (and from Settings › About) so opening
 *   release notes renders immediately from disk (`loadForWebView`).
 * - Revalidated in the background on every page open (`refreshAfterOpen`); if the server returns
 *   different HTML bytes, the disk entry is atomically replaced and the caller reloads the WebView.
 */
internal class RaftReleaseNotesDocumentCache(
    private val cacheDir: File,
    private val fetcher: suspend (String) -> SharedDownloadedBytes = SharedBinaryDownloader::fetchBytes,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
    private val maxFiles: Int = DEFAULT_MAX_FILES,
    private val logWarn: (String) -> Unit = { message ->
        runCatching { RaftAppLog.w("SlockReleaseNotes", message) }
    },
) {
    constructor(context: Context) : this(
        cacheDir = File(context.applicationContext.cacheDir, CACHE_DIR_NAME),
    )

    private data class FetchedDocument(
        val bytes: ByteArray,
        val mimeType: String,
        val sha256: String,
    )

    private data class ServedDocument(
        val sha256: String,
        val source: String,
    )

    private val urlLocks = ConcurrentHashMap<String, Any>()
    private val inFlightFetches = ConcurrentHashMap<String, CompletableFuture<FetchedDocument?>>()
    private val lastServed = ConcurrentHashMap<String, ServedDocument>()
    private val cleanupLock = Any()

    fun loadForWebView(url: String): RaftReleaseNotesDocument? {
        val canonicalUrl = canonicalReleaseNotesUrl(url) ?: return null
        read(canonicalUrl)?.let { cached ->
            lastServed[canonicalUrl] = ServedDocument(sha256 = cached.contentSha256, source = SOURCE_DISK)
            return cached.copy(source = SOURCE_DISK)
        }
        val fetched = fetchFromNetwork(canonicalUrl) ?: return null
        write(canonicalUrl, fetched.bytes)
        lastServed[canonicalUrl] = ServedDocument(sha256 = fetched.sha256, source = SOURCE_NETWORK)
        return RaftReleaseNotesDocument(
            bytes = fetched.bytes,
            mimeType = fetched.mimeType,
            source = SOURCE_NETWORK,
            contentSha256 = fetched.sha256,
        )
    }

    fun prefetch(url: String): Boolean {
        val canonicalUrl = canonicalReleaseNotesUrl(url) ?: return false
        if (read(canonicalUrl) != null) return true
        val fetched = fetchFromNetwork(canonicalUrl) ?: return false
        write(canonicalUrl, fetched.bytes)
        return true
    }

    fun refreshAfterOpen(url: String): RaftReleaseNotesRefreshOutcome {
        val canonicalUrl = canonicalReleaseNotesUrl(url) ?: return RaftReleaseNotesRefreshOutcome.InvalidUrl
        val served = lastServed[canonicalUrl]
        if (served != null && served.source == SOURCE_NETWORK) {
            // This open already loaded fresh bytes straight from network. Mark it as disk-backed
            // so a subsequent open or resume revalidates normally.
            lastServed.replace(canonicalUrl, served, served.copy(source = SOURCE_DISK))
            return RaftReleaseNotesRefreshOutcome.AlreadyFresh
        }
        val baselineSha256 = served?.sha256 ?: read(canonicalUrl)?.contentSha256
        val fetched = fetchFromNetwork(canonicalUrl) ?: return RaftReleaseNotesRefreshOutcome.Failed
        val changed =
            synchronized(lockFor(canonicalUrl)) {
                val diskDoc = readLocked(canonicalUrl)
                val diskDiffers = diskDoc == null || diskDoc.contentSha256 != fetched.sha256
                if (diskDiffers) {
                    writeLocked(canonicalUrl, fetched.bytes)
                } else {
                    runCatching { cacheFile(canonicalUrl).setLastModified(System.currentTimeMillis()) }
                }
                val currentServed = lastServed[canonicalUrl]
                (baselineSha256 != null && fetched.sha256 != baselineSha256) ||
                    (currentServed != null && currentServed.sha256 != fetched.sha256)
            }
        return if (changed) {
            RaftReleaseNotesRefreshOutcome.Updated
        } else {
            RaftReleaseNotesRefreshOutcome.Unchanged
        }
    }

    private fun lockFor(canonicalUrl: String): Any = urlLocks.computeIfAbsent(canonicalUrl) { Any() }

    private fun read(canonicalUrl: String): RaftReleaseNotesDocument? =
        synchronized(lockFor(canonicalUrl)) { readLocked(canonicalUrl) }

    private fun readLocked(canonicalUrl: String): RaftReleaseNotesDocument? {
        val file = cacheFile(canonicalUrl)
        if (!file.isFile || file.length() <= 0L || file.length() > maxBytes.toLong()) return null
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.isEmpty() || bytes.size > maxBytes) return null
            RaftReleaseNotesDocument(
                bytes = bytes,
                mimeType = "text/html",
                source = SOURCE_DISK,
                contentSha256 = sha256(bytes),
            )
        }.getOrNull()
    }

    private fun fetchFromNetwork(canonicalUrl: String): FetchedDocument? {
        val created = CompletableFuture<FetchedDocument?>()
        val existing = inFlightFetches.putIfAbsent(canonicalUrl, created)
        if (existing != null) {
            return try {
                existing.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            } catch (_: Throwable) {
                null
            }
        }
        var result: FetchedDocument? = null
        try {
            val downloaded = runBlocking { fetcher(canonicalUrl) }
            result = validateDownloadedDocument(canonicalUrl, downloaded)
            return result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            logWarn(
                "fetch_failed error=${error.javaClass.simpleName} ${binaryDownloadUrlDiagnostics(canonicalUrl)}"
            )
            return null
        } finally {
            inFlightFetches.remove(canonicalUrl, created)
            created.complete(result)
        }
    }

    private fun validateDownloadedDocument(
        canonicalUrl: String,
        downloaded: SharedDownloadedBytes,
    ): FetchedDocument? {
        val bytes = downloaded.bytes
        if (bytes.isEmpty() || bytes.size > maxBytes) {
            logWarn(
                "fetch_rejected reason=size bytes=${bytes.size} maxBytes=$maxBytes " +
                    binaryDownloadUrlDiagnostics(canonicalUrl)
            )
            return null
        }
        val mimeType =
            downloaded.contentType
                ?.substringBefore(';')
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "text/html"
        if (!mimeType.equals("text/html", ignoreCase = true)) {
            logWarn(
                "fetch_rejected reason=mime mime=$mimeType bytes=${bytes.size} " +
                    binaryDownloadUrlDiagnostics(canonicalUrl)
            )
            return null
        }
        return FetchedDocument(
            bytes = bytes,
            mimeType = mimeType,
            sha256 = sha256(bytes),
        )
    }

    private fun write(canonicalUrl: String, bytes: ByteArray) {
        synchronized(lockFor(canonicalUrl)) {
            writeLocked(canonicalUrl, bytes)
        }
    }

    private fun writeLocked(canonicalUrl: String, bytes: ByteArray) {
        if (!cacheDir.exists() && !cacheDir.mkdirs()) return
        val file = cacheFile(canonicalUrl)
        val tempFile = File(cacheDir, "${file.name}.${System.nanoTime()}.part")
        runCatching {
            tempFile.writeBytes(bytes)
            if (file.exists()) file.delete()
            if (!tempFile.renameTo(file)) {
                tempFile.copyTo(file, overwrite = true)
                tempFile.delete()
            }
        }.onFailure {
            runCatching { tempFile.delete() }
        }
        cleanup(keepFileName = file.name)
    }

    private fun cacheFile(canonicalUrl: String): File {
        val versionCode = releaseNotesVersionCode(canonicalUrl).orEmpty()
        return File(cacheDir, "${versionCode}_${sha256(canonicalUrl.toByteArray(Charsets.UTF_8))}.html")
    }

    private fun cleanup(keepFileName: String) {
        synchronized(cleanupLock) {
            cacheDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".html") }
                ?.sortedWith(
                    compareByDescending<File> { it.name == keepFileName }
                        .thenByDescending { it.lastModified() }
                )
                ?.drop(maxFiles)
                ?.forEach { file -> runCatching { file.delete() } }
        }
    }

    companion object {
        private const val CACHE_DIR_NAME = "release_notes_cache"
        private const val SOURCE_DISK = "disk"
        private const val SOURCE_NETWORK = "network"
        // Hands /notes/<slug> renders cumulative release history (~300 KB and growing).
        internal const val DEFAULT_MAX_BYTES = 4 * 1024 * 1024
        internal const val DEFAULT_MAX_FILES = 8

        @Volatile
        private var sharedInstance: RaftReleaseNotesDocumentCache? = null

        fun shared(context: Context): RaftReleaseNotesDocumentCache {
            sharedInstance?.let { return it }
            return synchronized(this) {
                sharedInstance ?: RaftReleaseNotesDocumentCache(context.applicationContext).also {
                    sharedInstance = it
                }
            }
        }

        fun isReleaseNotesUrl(url: String): Boolean = canonicalReleaseNotesUrl(url) != null

        internal fun canonicalReleaseNotesUrl(url: String): String? {
            val trimmed = url.trim().substringBefore('#')
            if (trimmed.isEmpty()) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            val valid =
                uri.scheme == "https" &&
                    uri.host == "hands.build" &&
                    uri.path?.startsWith("/notes/") == true &&
                    releaseNotesVersionCode(trimmed) != null
            return if (valid) trimmed else null
        }

        internal fun releaseNotesVersionCode(url: String): String? {
            val rawQuery = runCatching { URI(url.trim().substringBefore('#')).rawQuery }.getOrNull() ?: return null
            return rawQuery
                .split('&')
                .firstNotNullOfOrNull { pair ->
                    val eq = pair.indexOf('=')
                    if (eq <= 0) return@firstNotNullOfOrNull null
                    val key = pair.substring(0, eq)
                    if (key != "version_code") return@firstNotNullOfOrNull null
                    pair.substring(eq + 1).takeIf { value -> value.isNotBlank() && value.all(Char::isDigit) }
                }
        }

        internal fun sha256(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
        }
    }
}
