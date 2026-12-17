package build.raft.app.core.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import build.raft.app.data.RaftPlatformFileChunkSource
import build.raft.app.data.RaftPlatformFileReadResult
import build.raft.app.data.RaftPlatformFileResolver
import build.raft.app.data.RaftPlatformFileStatResult
import build.raft.app.data.RaftSharedPlatformFileResolverProvider
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class AndroidPlatformFileResolver(
    context: Context
) : RaftPlatformFileResolver {
    private val appContext = context.applicationContext

    override suspend fun readFile(fileRef: String): RaftPlatformFileReadResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val bytes = openFileRefStream(Uri.parse(fileRef)).use { input -> input.readBytes() }
                RaftPlatformFileReadResult(code = 200, bytes = bytes, sizeBytes = bytes.size.toLong())
            }.getOrElse { throwable ->
                RaftPlatformFileReadResult(
                    code = 400,
                    bytes = ByteArray(0),
                    errorCode = "attachment_read_failed",
                    message = throwable.message ?: "Unable to read file"
                )
            }
        }

    override suspend fun statFile(fileRef: String): RaftPlatformFileStatResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = Uri.parse(fileRef)
                openFileRefStream(uri).use { }
                val sizeBytes = fileRefSize(uri)
                    ?: throw IOException("Attachment size unavailable")
                RaftPlatformFileStatResult(
                    code = 200,
                    sizeBytes = sizeBytes,
                    lastModifiedMillis = fileRefLastModifiedMillis(uri),
                )
            }.getOrElse { throwable ->
                RaftPlatformFileStatResult(
                    code = 400,
                    errorCode = "attachment_read_failed",
                    message = throwable.message ?: "Unable to read file"
                )
            }
        }

    override suspend fun openFileStream(
        fileRef: String,
        expectedSizeBytes: Long
    ): RaftPlatformFileChunkSource =
        withContext(Dispatchers.IO) {
            val uri = Uri.parse(fileRef)
            val input = openFileRefStream(uri)
            val actualSizeBytes = fileRefSize(uri)
            if (actualSizeBytes == null || actualSizeBytes != expectedSizeBytes) {
                input.close()
                throw IOException(
                    "Attachment size changed: expected=$expectedSizeBytes actual=${actualSizeBytes ?: "unknown"}"
                )
            }
            input.toRaftPlatformFileChunkSource()
        }

    override suspend fun openFileRangeStream(
        fileRef: String,
        expectedSizeBytes: Long,
        offsetBytes: Long,
        lengthBytes: Long,
    ): RaftPlatformFileChunkSource =
        withContext(Dispatchers.IO) {
            require(offsetBytes >= 0L && lengthBytes > 0L && offsetBytes + lengthBytes <= expectedSizeBytes) {
                "Invalid file range [$offsetBytes, ${offsetBytes + lengthBytes}) for size $expectedSizeBytes"
            }
            val uri = Uri.parse(fileRef)
            val input = openFileRefStream(uri)
            try {
                val actualSizeBytes = fileRefSize(uri)
                if (actualSizeBytes == null || actualSizeBytes != expectedSizeBytes) {
                    throw IOException(
                        "Attachment size changed: expected=$expectedSizeBytes actual=${actualSizeBytes ?: "unknown"}"
                    )
                }
                if (offsetBytes > 0L) {
                    var sought = false
                    if (input is FileInputStream) {
                        sought = runCatching {
                            input.channel.position(offsetBytes)
                            true
                        }.getOrDefault(false)
                    }
                    if (!sought) {
                        var remainingToSkip = offsetBytes
                        val skipBuf = ByteArray(8 * 1024)
                        while (remainingToSkip > 0L) {
                            val skipped = input.skip(remainingToSkip)
                            if (skipped > 0L) {
                                remainingToSkip -= skipped
                            } else {
                                val read = input.read(skipBuf, 0, minOf(skipBuf.size.toLong(), remainingToSkip).toInt())
                                if (read < 0) throw IOException("Attachment ended before range offset")
                                remainingToSkip -= read.toLong()
                            }
                        }
                    }
                }
                input.toBoundedRaftPlatformFileChunkSource(lengthBytes)
            } catch (error: Throwable) {
                runCatching { input.close() }
                throw error
            }
        }

    private fun openFileRefStream(uri: Uri): java.io.InputStream {
        if (uri.toString().isBlank()) throw IOException("No readable file")
        return if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path ?: throw IOException("No file path")
            File(path).takeIf { it.isFile }?.inputStream()
                ?: throw IOException("Unable to read file")
        } else {
            appContext.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to read file")
        }
    }

    private fun fileRefSize(uri: Uri): Long? =
        if (uri.scheme.equals("file", ignoreCase = true)) {
            uri.path?.let(::File)?.takeIf { it.isFile }?.length()?.takeIf { it > 0L }
        } else {
            appContext.contentResolver.openAssetFileDescriptor(uri, "r")
                ?.use { descriptor -> descriptor.length.takeIf { it > 0L } }
                ?: appContext.contentResolver
                    .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0)) {
                            cursor.getLong(0).takeIf { it > 0L }
                        } else {
                            null
                        }
                    }
        }

    private fun fileRefLastModifiedMillis(uri: Uri): Long? =
        if (uri.scheme.equals("file", ignoreCase = true)) {
            uri.path?.let(::File)?.takeIf { it.isFile }?.lastModified()?.takeIf { it >= 0L }
        } else {
            runCatching {
                appContext.contentResolver
                    .query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0)) {
                            cursor.getLong(0).takeIf { it >= 0L }
                        } else {
                            null
                        }
                    }
            }.getOrNull()
        }
}

private fun InputStream.toBoundedRaftPlatformFileChunkSource(maxLengthBytes: Long): RaftPlatformFileChunkSource {
    val input = this
    var remaining = maxLengthBytes
    return object : RaftPlatformFileChunkSource {
        override suspend fun read(maxBytes: Int): ByteArray =
            withContext(Dispatchers.IO) {
                if (remaining <= 0L) return@withContext ByteArray(0)
                val requested = minOf(maxBytes.toLong(), remaining).toInt()
                var read: Int
                do {
                    val buffer = ByteArray(requested)
                    read = input.read(buffer)
                    if (read < 0) return@withContext ByteArray(0)
                    if (read > 0) {
                        remaining -= read.toLong()
                        return@withContext if (read == buffer.size) buffer else buffer.copyOf(read)
                    }
                } while (read == 0)
                ByteArray(0)
            }

        override fun close() {
            runCatching { input.close() }
        }
    }
}

internal fun InputStream.toRaftPlatformFileChunkSource(): RaftPlatformFileChunkSource {
    val input = this
    return object : RaftPlatformFileChunkSource {
        override suspend fun read(maxBytes: Int): ByteArray =
            withContext(Dispatchers.IO) {
                var read: Int
                do {
                    val buffer = ByteArray(maxBytes)
                    read = input.read(buffer)
                    if (read < 0) return@withContext ByteArray(0)
                    if (read > 0) {
                        return@withContext if (read == buffer.size) buffer else buffer.copyOf(read)
                    }
                } while (read == 0)
                ByteArray(0)
            }

        override fun close() {
            runCatching { input.close() }
        }
    }
}

fun installAndroidAppScopePlatformFileResolver(context: Context) {
    val appContext = context.applicationContext
    RaftSharedPlatformFileResolverProvider.installAppScopeResolver {
        AndroidPlatformFileResolver(appContext)
    }
}
