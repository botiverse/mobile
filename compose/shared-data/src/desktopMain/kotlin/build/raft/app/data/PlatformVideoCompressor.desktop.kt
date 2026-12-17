package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@RaftCoreInternalApi actual fun createDefaultPlatformVideoCompressor(): RaftPlatformVideoCompressor =
    RaftDesktopPlatformVideoCompressor()

/**
 * Desktop passthrough video compressor: hardware transcoding is handled on mobile (Android/iOS),
 * while desktop cleanly declares `original` (`no_encoder`) and supports managed temp-file cleanup.
 */
private class RaftDesktopPlatformVideoCompressor : NoOpPlatformVideoCompressor() {
    private val tempDir: File by lazy {
        File(System.getProperty("java.io.tmpdir"), "raft-video-send")
    }

    override suspend fun tempFileExists(fileRef: String): Boolean =
        withContext(Dispatchers.IO) {
            val file = raftDesktopLocalFile(fileRef) ?: return@withContext false
            file.isFile && file.canRead() && file.length() > 0L
        }

    override fun deleteTempFile(fileRef: String) {
        runCatching {
            val file = raftDesktopLocalFile(fileRef) ?: return
            if (file.exists()) file.delete()
        }
    }

    override fun sweepOrphanedTempFiles(keepFileRefs: Set<String>, maxAgeMillis: Long) {
        runCatching {
            val dir = tempDir
            if (!dir.isDirectory) return
            val keepPaths = keepFileRefs.mapNotNull { raftDesktopLocalFile(it)?.canonicalPath }.toSet()
            val cutoff = System.currentTimeMillis() - maxAgeMillis
            dir.listFiles()?.forEach { candidate ->
                if (!candidate.isFile) return@forEach
                val canonical = runCatching { candidate.canonicalPath }.getOrNull()
                if (canonical != null && canonical in keepPaths) return@forEach
                if (candidate.lastModified() < cutoff) {
                    runCatching { candidate.delete() }
                }
            }
        }
    }
}
