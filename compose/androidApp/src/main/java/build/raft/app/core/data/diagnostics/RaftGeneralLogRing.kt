package build.raft.app.core.data.diagnostics

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

private const val DiagnosticsLogMaxTotalMiB = 30L

/** Ordinary persistent JSONL sink. Routing and auth-critical classification happen upstream. */
object RaftGeneralLogRing {
    private const val LogDirName = "raft_diagnostics_logs"
    private const val LogFileName = "raft-diagnostics.jsonl"
    private const val LogMaxBytes = 1L * 1024L * 1024L
    private const val LogMaxFiles = 30
    private const val LogMaxSessions = 5
    private const val LogMaxTotalBytes = DiagnosticsLogMaxTotalMiB * 1024L * 1024L
    private const val LogExportMaxFiles = LogMaxFiles
    private const val WriterBufferBytes = 8 * 1024
    internal const val FlushEveryLines = 16
    private const val FlushIntervalMillis = 1_000L
    // The full-detail ring behind `recent-memory.jsonl`: every line of the last few minutes,
    // including the ones the volume policy summarized out of the persistent log (1.25).
    private const val MemoryEntryLimit = 1_536
    internal const val RecentMaxAgeMillis = 3L * 60L * 1_000L
    private const val MessageMaxChars = 2_048
    private const val RecentDiagnosticsMaxChars = 120_000
    private val LogHistoryMaxAgeMs = TimeUnit.DAYS.toMillis(2)

    private val memoryLock = Any()
    private val fileLock = Any()
    private val droppedEntries = AtomicLong(0L)
    private val memoryEntries = ArrayDeque<DiagnosticEntry>(MemoryEntryLimit)
    private val executor =
        ThreadPoolExecutor(
            1,
            1,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(512),
            { runnable -> Thread(runnable, "SlockDiagnosticsWriter").apply { isDaemon = true } },
            { runnable, executor ->
                // record() is only called by the diagnostics dispatch worker. Waiting here keeps a
                // successful top-level flush from omitting an already accepted ordinary record.
                try {
                    executor.queue.put(runnable)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    droppedEntries.incrementAndGet()
                }
            }
        )

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var currentSessionDir: File? = null

    private var initializedRoot: File? = null

    // Guarded by fileLock.
    private var activeFile: File? = null
    private var activeWriter: BufferedOutputStream? = null
    private var activeBytesWritten: Long = 0L
    private var unflushedLines: Int = 0
    private var lastFlushMillis: Long = 0L

    @Volatile
    internal var maxFileBytesForTests: Long = LogMaxBytes

    @Volatile
    internal var writerOpenCountForTests: Int = 0

    @Volatile
    internal var writerFlushCountForTests: Int = 0

    @Volatile
    internal var onInitTaskExecutedForTests: ((threadName: String) -> Unit)? = null

    fun init(context: Context) {
        val applicationContext = context.applicationContext
        appContext = applicationContext
        // Run directory creation and retention pruning as the first queued task on the
        // single-threaded writer executor so cold start performs zero disk I/O on Main while
        // FIFO ordering still guarantees storage is ready before subsequent queued writes.
        executor.execute {
            initializeStorage(applicationContext)
        }
    }

    private fun initializeStorage(applicationContext: Context) {
        runCatching {
            onInitTaskExecutedForTests?.invoke(Thread.currentThread().name)
            synchronized(fileLock) {
                val root = logDir(applicationContext)
                if (initializedRoot == root) return
                root.mkdirs()
                val sessionDir =
                    (currentSessionDir?.takeIf { it.parentFile == root }
                        ?: File(root, RaftDiagnosticsLaunchSession.id).also { currentSessionDir = it })
                        .apply { mkdirs() }
                initializedRoot = root
                pruneOldSessions(root, sessionDir)
                pruneTotalBytes(root, File(sessionDir, LogFileName))
            }
        }
    }

    internal fun resetForTests() {
        flush()
        synchronized(fileLock) {
            closeWriterLocked()
            currentSessionDir = null
            initializedRoot = null
            maxFileBytesForTests = LogMaxBytes
            writerOpenCountForTests = 0
            writerFlushCountForTests = 0
        }
        synchronized(memoryLock) {
            memoryEntries.clear()
        }
        droppedEntries.set(0L)
        appContext = null
        onInitTaskExecutedForTests = null
    }

    internal fun record(record: SanitizedDiagnosticLog) {
        executor.execute {
            val entry = entryOf(record)
            remember(entry)
            append(entry)
        }
    }

    /** A line summarized out of the persistent log: kept only in the in-memory full-detail ring. */
    internal fun recordRecentOnly(record: SanitizedDiagnosticLog) {
        executor.execute { remember(entryOf(record)) }
    }

    private fun entryOf(record: SanitizedDiagnosticLog): DiagnosticEntry {
        val truncated = record.message.length > MessageMaxChars
        return DiagnosticEntry(
            timestamp = diagnosticsTimestamp(record.timestampMillis),
            level = record.level.trim().lowercase(Locale.US).ifBlank { "info" },
            tag = record.tag,
            event = record.message.substringBefore(' ', missingDelimiterValue = record.message).take(96),
            message = record.message.take(MessageMaxChars),
            thread = record.threadName,
            seq = record.sequence,
            dropped = droppedEntries.get() + record.droppedBeforeDispatch,
            truncated = truncated,
            timestampMillis = record.timestampMillis,
        )
    }

    fun hasFiles(context: Context): Boolean =
        synchronized(fileLock) {
            activeFile?.let { active ->
                activeBytesWritten > 0L && active.parentFile?.parentFile == logDir(context.applicationContext)
            } == true
        } || logFiles(context.applicationContext).any { it.isFile && it.length() > 0L }

    fun clearFiles(context: Context) {
        flush()
        runCatching {
            synchronized(fileLock) {
                closeWriterLocked()
                logDir(context.applicationContext).walkBottomUp()
                    .filter { it.isFile && isDiagnosticsLogFile(it) }
                    .forEach { it.delete() }
            }
        }
    }

    internal fun droppedEntryCount(): Long = droppedEntries.get()

    /** Flushes any buffered log lines asynchronously when the app leaves foreground. */
    fun onAppHidden() {
        executor.execute {
            runCatching {
                synchronized(fileLock) {
                    flushWriterLocked(System.currentTimeMillis())
                }
            }
        }
    }

    /**
     * Direct synchronous flush on the crashing thread without going through [executor].
     * Acquires [fileLock] directly and calls [flushWriterLocked] so buffered lines written just
     * before an uncaught exception reach disk ahead of crash handlers even if [executor] is busy.
     */
    fun flushForCrashDirect() {
        runCatching {
            synchronized(fileLock) {
                flushWriterLocked(System.currentTimeMillis())
            }
        }
    }

    internal fun awaitWriterQueueForTests() {
        executor.submit {}.get(2L, TimeUnit.SECONDS)
    }

    internal fun runOnWriterExecutorForTests(block: () -> Unit) {
        executor.execute(block)
    }

    fun flush(): Boolean =
        try {
            executor.submit {
                synchronized(fileLock) {
                    flushWriterLocked(System.currentTimeMillis())
                }
            }.get(2L, TimeUnit.SECONDS)
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Throwable) {
            false
        }

    fun logFiles(context: Context): List<File> {
        val appContext = context.applicationContext
        val nowMs = System.currentTimeMillis()
        return logFilesIn(dir = logDir(appContext), nowMs = nowMs)
    }

    internal fun logFilesIn(dir: File, nowMs: Long): List<File> {
        val sessions = diagnosticsSessionDirsIn(dir).take(LogMaxSessions)
        val sessionGroups =
            sessions
                .map { sessionDir ->
                    sessionDir.listFiles()
                        .orEmpty()
                        .filter {
                            it.isFile &&
                                it.length() > 0L &&
                                isDiagnosticsLogFile(it) &&
                                isRecentDiagnosticsLogFile(it, nowMs)
                        }
                        .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.absolutePath })
                }
        val flatFallback =
            if (sessions.size < LogMaxSessions) {
                flatDiagnosticsFilesIn(dir, nowMs)
            } else {
                emptyList()
            }
        val groups = sessionGroups + listOfNotNull(flatFallback.takeIf { it.isNotEmpty() })
        val newestFromEachLaunch = groups.mapNotNull { it.firstOrNull() }
        val remainingByRecency = groups.flatMap { it.drop(1) }
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.absolutePath })
        return (newestFromEachLaunch + remainingByRecency).distinct().take(LogExportMaxFiles)
    }

    /**
     * The ring's lines of the last [RecentMaxAgeMillis], newest kept first when they exceed
     * [maxChars]; whole lines only, oldest first.
     */
    fun exportRecentJsonl(maxChars: Int = RecentDiagnosticsMaxChars): String {
        val entries = snapshotMemoryEntries()
        val newest = entries.lastOrNull()?.timestampMillis ?: return ""
        val lines = ArrayList<String>()
        var chars = 0
        for (entry in entries.asReversed()) {
            if (newest - entry.timestampMillis > RecentMaxAgeMillis) break
            val line = entry.toJsonLine()
            if (chars + line.length + 1 > maxChars) break
            lines += line
            chars += line.length + 1
        }
        return lines.asReversed().joinToString(separator = "\n")
    }

    fun exportRecentText(context: Context, maxChars: Int = RecentDiagnosticsMaxChars): String {
        flush()
        val files = logFiles(context.applicationContext)
        val header =
            buildString {
                appendLine("App-owned recent diagnostics")
                appendLine(diagnosticsRetentionLabel(files.size))
            }
        val memoryJsonl = exportRecentJsonl(maxChars / 2)
        val fileBudget = (maxChars - header.length - memoryJsonl.length).coerceAtLeast(1_000)
        val fileText =
            files
                .take(6)
                .joinToString(separator = "\n\n") { file ->
                    buildString {
                        appendLine("### ${archiveRelativeLogPath(context, file)} (${file.length()} bytes)")
                        append(readTailText(file, (fileBudget / files.take(6).size).coerceAtLeast(1_000)))
                    }
                }
        return buildString {
            append(header)
            if (memoryJsonl.isNotBlank()) {
                appendLine()
                appendLine("### recent-memory.jsonl")
                appendLine(memoryJsonl)
            }
            if (fileText.isNotBlank()) {
                appendLine()
                append(fileText)
            }
        }.takeLast(maxChars)
    }

    private fun remember(entry: DiagnosticEntry) {
        synchronized(memoryLock) {
            while (memoryEntries.size >= MemoryEntryLimit) {
                memoryEntries.removeFirst()
            }
            memoryEntries.addLast(entry)
        }
    }

    private fun snapshotMemoryEntries(): List<DiagnosticEntry> =
        synchronized(memoryLock) { memoryEntries.toList() }

    private fun append(entry: DiagnosticEntry) {
        val context = appContext ?: run {
            droppedEntries.incrementAndGet()
            return
        }
        runCatching {
            synchronized(fileLock) {
                val root = logDir(context)
                val dir =
                    currentSessionDir?.takeIf { it.parentFile == root }
                        ?: File(root, RaftDiagnosticsLaunchSession.id).apply {
                            mkdirs()
                            currentSessionDir = this
                        }
                val active = File(dir, LogFileName)
                val lineBytes = (entry.toJsonLine() + "\n").toByteArray(StandardCharsets.UTF_8)
                var writer = ensureWriterLocked(active)
                val rotated =
                    if (activeBytesWritten >= maxFileBytesForTests) {
                        closeWriterLocked()
                        val didRotate = rotateLogsIfNeeded(active)
                        writer = ensureWriterLocked(active)
                        didRotate
                    } else {
                        false
                    }
                try {
                    writer.write(lineBytes)
                    activeBytesWritten += lineBytes.size
                    unflushedLines += 1
                    val now = System.currentTimeMillis()
                    if (unflushedLines >= FlushEveryLines || now - lastFlushMillis >= FlushIntervalMillis) {
                        flushWriterLocked(now)
                    }
                } catch (ioError: Throwable) {
                    closeWriterLocked()
                    throw ioError
                }
                if (rotated) pruneTotalBytes(root, active)
            }
        }.onFailure {
            droppedEntries.incrementAndGet()
        }
    }

    private fun ensureWriterLocked(active: File): BufferedOutputStream {
        val existing = activeWriter
        if (existing != null && activeFile == active) return existing
        if (existing != null) closeWriterLocked()
        active.parentFile?.mkdirs()
        activeBytesWritten = if (active.isFile) active.length() else 0L
        val created = BufferedOutputStream(FileOutputStream(active, true), WriterBufferBytes)
        activeFile = active
        activeWriter = created
        unflushedLines = 0
        lastFlushMillis = System.currentTimeMillis()
        writerOpenCountForTests += 1
        return created
    }

    private fun flushWriterLocked(nowMillis: Long) {
        val writer = activeWriter ?: return
        if (unflushedLines == 0) return
        writer.flush()
        unflushedLines = 0
        lastFlushMillis = nowMillis
        writerFlushCountForTests += 1
    }

    private fun closeWriterLocked() {
        val writer = activeWriter
        activeWriter = null
        activeFile = null
        activeBytesWritten = 0L
        val hadUnflushed = unflushedLines > 0
        unflushedLines = 0
        lastFlushMillis = 0L
        if (writer != null) {
            if (hadUnflushed) {
                runCatching {
                    writer.flush()
                    writerFlushCountForTests += 1
                }
            }
            runCatching { writer.close() }
        }
    }

    private fun rotateLogsIfNeeded(active: File): Boolean {
        if (!active.exists() || active.length() < maxFileBytesForTests) return false
        val dir = active.parentFile ?: return false
        for (index in LogMaxFiles - 1 downTo 1) {
            val source = File(dir, "$LogFileName.$index")
            val target = File(dir, "$LogFileName.${index + 1}")
            if (!source.exists()) continue
            if (index == LogMaxFiles - 1) {
                source.delete()
            } else {
                source.renameTo(target)
            }
        }
        active.renameTo(File(dir, "$LogFileName.1"))
        return true
    }

    private fun readTailText(file: File, maxChars: Int): String =
        runCatching {
            val maxBytes = (maxChars * 2).coerceAtLeast(1_000)
            val length = file.length()
            file.inputStream().buffered().use { input ->
                if (length > maxBytes) {
                    var remaining = length - maxBytes
                    while (remaining > 0L) {
                        val skipped = input.skip(remaining)
                        if (skipped <= 0L) break
                        remaining -= skipped
                    }
                }
                DiagnosticsSanitizer.sanitize(input.readBytes().toString(StandardCharsets.UTF_8)).takeLast(maxChars)
            }
        }.getOrElse { error ->
            "Unable to read diagnostics file ${file.name}: ${error.javaClass.simpleName}"
        }

    private fun diagnosticsTimestamp(timestampMillis: Long): String =
        requireNotNull(TimestampFormatter.get()).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(timestampMillis))

    private fun logDir(context: Context): File = File(context.filesDir, LogDirName)

    internal fun logRoot(context: Context): File = logDir(context.applicationContext)

    internal fun currentLaunchDir(context: Context): File =
        synchronized(fileLock) {
            val root = logDir(context.applicationContext)
            currentSessionDir?.takeIf { it.parentFile == root }
                ?: File(root, RaftDiagnosticsLaunchSession.id).apply {
                    mkdirs()
                    currentSessionDir = this
                }
        }

    internal fun relativeLogPathWithin(root: File, file: File): String? =
        runCatching {
            val canonicalRoot = root.canonicalFile
            val canonicalFile = file.canonicalFile
            val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator
            if (canonicalFile.path != canonicalRoot.path && !canonicalFile.path.startsWith(rootPrefix)) {
                null
            } else {
                canonicalFile.relativeTo(canonicalRoot).invariantSeparatorsPath
            }
        }.getOrNull()

    internal fun archiveRelativeLogPath(context: Context, file: File): String {
        val appContext = context.applicationContext
        return requireNotNull(relativeLogPathWithin(logRoot(appContext), file)) {
            "Diagnostics log escaped the Raft diagnostics root"
        }
    }

    private fun diagnosticsSessionDirsIn(root: File): List<File> =
        root.listFiles()
            .orEmpty()
            .filter { it.isDirectory && it.name.startsWith(SessionDirPrefix) }
            .sortedByDescending { it.name }

    private fun flatDiagnosticsFilesIn(root: File, nowMs: Long): List<File> =
        root.listFiles()
            .orEmpty()
            .filter {
                it.isFile &&
                    it.length() > 0L &&
                    isDiagnosticsLogFile(it) &&
                    isRecentDiagnosticsLogFile(it, nowMs)
            }
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.absolutePath })

    private fun pruneOldSessions(root: File, activeSession: File?) {
        diagnosticsSessionDirsIn(root)
            .filterNot { it == activeSession }
            .drop((LogMaxSessions - 1).coerceAtLeast(0))
            .forEach { it.deleteRecursively() }
    }

    private fun pruneTotalBytes(root: File, activeFile: File) {
        val files =
            diagnosticsSessionDirsIn(root)
                .flatMap { it.listFiles().orEmpty().filter(File::isFile) }
                .filter(::isDiagnosticsLogFile)
                .sortedBy { it.lastModified() }
                .toMutableList()
        var totalBytes = files.sumOf(File::length)
        for (file in files) {
            if (totalBytes <= LogMaxTotalBytes) break
            if (file == activeFile) continue
            val bytes = file.length()
            if (file.delete()) totalBytes -= bytes
        }
        pruneOldSessions(root, activeFile.parentFile)
    }

    private fun isDiagnosticsLogFile(file: File): Boolean =
        file.name.startsWith(LogFileName)

    private fun isRecentDiagnosticsLogFile(file: File, nowMs: Long): Boolean {
        val modifiedAt = file.lastModified()
        if (modifiedAt <= 0L) return false
        return modifiedAt >= nowMs - LogHistoryMaxAgeMs
    }

    private data class DiagnosticEntry(
        val timestamp: String,
        val level: String,
        val tag: String,
        val event: String,
        val message: String,
        val thread: String,
        val seq: Long,
        val dropped: Long,
        val truncated: Boolean,
        val timestampMillis: Long = 0L
    ) {
        fun toJsonLine(): String =
            JSONObject()
                .put("ts", timestamp)
                .put("level", level)
                .put("tag", tag)
                .put("event", event)
                .put("message", message)
                .put("thread", thread)
                .put("seq", seq)
                .put("dropped", dropped)
                .put("truncated", truncated)
                .toString()
    }

    private val TimestampFormatter =
        ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).apply {
                timeZone = TimeZone.getDefault()
            }
        }

    private const val SessionDirPrefix = "launch-"
}

internal object RaftDiagnosticsLaunchSession {
    val id: String = "launch-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}"
}

internal fun diagnosticsRetentionLabel(fileCount: Int): String =
    "Files: $fileCount (latest 5 launches, up to $DiagnosticsLogMaxTotalMiB MiB, max age 2 days)"
