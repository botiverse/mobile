package build.raft.app.core.data.diagnostics

import java.io.IOException
import java.io.InputStream
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Where a native crash happened, from the system's tombstone (#wg-mobile-feedback:#389).
 *
 * On Android 12+ `ApplicationExitInfo.getTraceInputStream` returns, for `crash_native`, a protobuf
 * `Tombstone` (AOSP system/core/debuggerd/proto/tombstone.proto; the field numbers used here are
 * the same from android12 to main). On Android 11, or once the system dropped it, it is null.
 *
 * PRIVACY: a tombstone also holds memory near the registers, log buffers, open files, the command
 * line and the abort message, any of which can contain message text or tokens. This reader is an
 * allowlist: it keeps only the fields of [NativeCrashTrace] and passes over every other field
 * without decoding it. The abort message is left out on purpose: it is free text (a CHECK or JNI
 * abort can quote app strings), so nothing can show it never carries app data.
 */

/** The crashing thread's native stack and signal: names of code only, never data of the process. */
internal data class NativeCrashTrace(
    /** "SIGSEGV"; null when the tombstone names none. */
    val signalName: String?,
    /** "SEGV_MAPERR"; null when the tombstone names none. */
    val signalCodeName: String?,
    /** `null`, `near_null` (first page) or `non_null`; null when the signal has no address. Never the address. */
    val faultAddressKind: String?,
    val threadName: String?,
    /** Innermost first; never empty. */
    val frames: List<Frame>,
) {
    data class Frame(
        /** The code file's name without its directory; [UnknownModule] when it is not a known kind of code file. */
        val module: String,
        /** The pc relative to [module]; 0 for [UnknownModule], where it could be any value. */
        val relativePc: Long,
        val function: String?,
        val buildId: String?,
    )

    companion object {
        const val UnknownModule = "unknown"
    }
}

internal enum class NativeTraceState(val label: String) {
    Parsed("parsed"),
    /** The system kept no trace: Android 11, or already dropped. */
    Missing("missing"),
    /** There was a trace, but no crashing thread with frames could be read from it. */
    Unreadable("unreadable"),
}

internal data class NativeTraceRead(val state: NativeTraceState, val trace: NativeCrashTrace? = null) {
    /**
     * Ticket metadata. `crash_native_frames` is the JSON the Hands SDK sends for its own native
     * records, so Hands symbolicates frames that have a build id. The fields Hands groups by
     * (`crash_exception_class`, `crash_top_frame`) and tells SDK records by (`crash_reason`) are
     * not touched here.
     */
    fun extras(): Map<String, Any?> =
        buildMap {
            put("crash_trace_state", state.label)
            val trace = trace ?: return@buildMap
            trace.signalName?.let { put("crash_signal_name", it) }
            trace.signalCodeName?.let { put("crash_signal_code_name", it) }
            trace.faultAddressKind?.let { put("crash_fault_addr_kind", it) }
            trace.threadName?.let { put("crash_thread_name", it) }
            put("crash_native_frames", framesJson(trace.frames))
        }

    /** The signal, thread and first [maxFrames] frames for the ticket text; null without a trace. */
    fun messageLines(maxFrames: Int = MaxMessageFrames): String? {
        val trace = trace ?: return null
        return buildString {
            append(trace.signalName ?: "native crash")
            trace.signalCodeName?.let { append(" (").append(it).append(')') }
            trace.faultAddressKind?.let { append(", fault address ").append(it) }
            trace.threadName?.let { append(", thread ").append(it) }
            trace.frames.take(maxFrames).forEachIndexed { index, frame ->
                append("\n#").append(index.toString().padStart(2, '0')).append(' ')
                append(frame.module).append("+0x").append(java.lang.Long.toHexString(frame.relativePc))
                frame.function?.let { append(' ').append(it) }
            }
        }
    }
}

/**
 * Reads the trace [open] returns, on the caller's thread (call it off the main one). Never throws:
 * garbage, a truncated trace or a failing stream is [NativeTraceState.Unreadable]. It stops as soon
 * as it has the signal and the crashing thread, and after [MaxTombstoneBytes] at the latest.
 */
internal fun readNativeCrashTrace(open: () -> InputStream?): NativeTraceRead =
    runCatching {
        val input = open() ?: return NativeTraceRead(NativeTraceState.Missing)
        val trace = input.use { readTombstone(BoundedProtoReader(it.buffered(), MaxTombstoneBytes)) }
        if (trace != null) NativeTraceRead(NativeTraceState.Parsed, trace) else NativeTraceRead(NativeTraceState.Unreadable)
    }.getOrElse { NativeTraceRead(NativeTraceState.Unreadable) }

/** A real one (Huawei, 142 threads) is 0.6 MB, with the threads in its first half. */
private const val MaxTombstoneBytes = 4L * 1024 * 1024
private const val MaxFrames = 24
private const val MaxMessageFrames = 8
private const val MaxFunctionChars = 96
private const val MaxThreadNameChars = 32
/** When Hands merges two reports it keeps the losing side's values only up to 8 KB in all (`crash_merge`). */
private const val MaxFramesJsonChars = 5_000
private const val NullPageBytes = 4096L

// Wire types, and `field << 3 | type` tags of tombstone.proto.
private const val Varint = 0
private const val Fixed64 = 1
private const val Bytes = 2
private const val Fixed32 = 5
private const val TombstoneTid = 6 shl 3 or Varint
private const val TombstoneSignal = 10 shl 3 or Bytes
private const val TombstoneThreads = 16 shl 3 or Bytes
private const val MapKey = 1 shl 3 or Varint
private const val MapValue = 2 shl 3 or Bytes
private const val SignalName = 2 shl 3 or Bytes
private const val SignalCodeName = 4 shl 3 or Bytes
private const val SignalHasFaultAddress = 8 shl 3 or Varint
private const val SignalFaultAddress = 9 shl 3 or Varint
private const val ThreadName = 2 shl 3 or Bytes
private const val ThreadBacktrace = 4 shl 3 or Bytes
private const val FrameRelPc = 1 shl 3 or Varint
private const val FrameFunctionName = 4 shl 3 or Bytes
private const val FrameFileName = 6 shl 3 or Bytes
private const val FrameBuildId = 8 shl 3 or Bytes

private class TombstoneSignalInfo(val name: String?, val codeName: String?, val faultAddressKind: String?)

private class TombstoneThread(val name: String?, val frames: List<NativeCrashTrace.Frame>)

private fun readTombstone(reader: BoundedProtoReader): NativeCrashTrace? {
    var crashedTid: Long? = null
    var signal: TombstoneSignalInfo? = null
    var thread: TombstoneThread? = null
    while (signal == null || thread == null) {
        when (val tag = reader.nextTag() ?: break) {
            TombstoneTid -> crashedTid = reader.varint()
            TombstoneSignal -> signal = reader.message { readSignal(reader) }
            TombstoneThreads -> reader.message { readCrashedThread(reader, crashedTid) }?.let { thread = it }
            else -> reader.skip(tag)
        }
    }
    val crashed = thread?.takeIf { it.frames.isNotEmpty() } ?: return null
    return NativeCrashTrace(signal?.name, signal?.codeName, signal?.faultAddressKind, crashed.name, crashed.frames)
}

private fun readSignal(reader: BoundedProtoReader): TombstoneSignalInfo {
    var name: String? = null
    var codeName: String? = null
    var hasFaultAddress = false
    var faultAddress = 0L
    while (true) {
        when (val tag = reader.nextTag() ?: break) {
            SignalName -> name = constantName(reader.string(64))
            SignalCodeName -> codeName = constantName(reader.string(64))
            SignalHasFaultAddress -> hasFaultAddress = reader.varint() != 0L
            SignalFaultAddress -> faultAddress = reader.varint()
            else -> reader.skip(tag)
        }
    }
    val kind =
        when {
            !hasFaultAddress -> null
            faultAddress == 0L -> "null"
            faultAddress in 1 until NullPageBytes -> "near_null"
            else -> "non_null"
        }
    return TombstoneSignalInfo(name, codeName, kind)
}

/** One entry of `map<uint32, Thread> threads` (key first); null when it is not the crashed thread's. */
private fun readCrashedThread(reader: BoundedProtoReader, crashedTid: Long?): TombstoneThread? {
    var tid: Long? = null
    while (true) {
        when (val tag = reader.nextTag() ?: return null) {
            MapKey -> tid = reader.varint()
            MapValue -> {
                if (tid == null || tid != crashedTid) return null
                return reader.message { readThread(reader) }
            }
            else -> reader.skip(tag)
        }
    }
}

private fun readThread(reader: BoundedProtoReader): TombstoneThread {
    var name: String? = null
    val frames = mutableListOf<NativeCrashTrace.Frame>()
    while (frames.size < MaxFrames) {
        when (val tag = reader.nextTag() ?: break) {
            ThreadName -> name = printable(reader.string(MaxThreadNameChars))
            ThreadBacktrace -> frames += reader.message { readFrame(reader) }
            else -> reader.skip(tag)
        }
    }
    return TombstoneThread(name, frames)
}

private fun readFrame(reader: BoundedProtoReader): NativeCrashTrace.Frame {
    var relativePc = 0L
    var function: String? = null
    var module: String? = null
    var buildId: String? = null
    while (true) {
        when (val tag = reader.nextTag() ?: break) {
            FrameRelPc -> relativePc = reader.varint()
            FrameFunctionName -> function = printable(reader.string(MaxFunctionChars))
            FrameFileName -> module = codeFileName(reader.string(1024))
            FrameBuildId -> buildId = reader.string(64).lowercase().takeIf(BuildIdPattern::matches)
            else -> reader.skip(tag)
        }
    }
    return NativeCrashTrace.Frame(
        module = module ?: NativeCrashTrace.UnknownModule,
        // Outside a known code file the pc is not relative to anything: after a jump through a
        // corrupted pointer it is that pointer, i.e. process data.
        relativePc = if (module != null) relativePc else 0L,
        function = function,
        buildId = buildId,
    )
}

private val BuildIdPattern = Regex("[0-9a-f]{8,64}")
private val ConstantNamePattern = Regex("[A-Z][A-Z0-9_]{2,31}")
private val CodeFilePattern =
    Regex("""[A-Za-z0-9_.+@-]{1,80}\.(so|apk|jar|dex|odex|vdex|oat|art)(\.[A-Za-z0-9]{1,12}){0,2}""")
private val CodeFilesWithoutExtension = setOf("app_process64", "app_process32", "linker64", "linker", "[vdso]")

/** "SIGSEGV", "SEGV_MAPERR"; null for the "?" of an unknown one or anything else. */
private fun constantName(value: String): String? = value.takeIf(ConstantNamePattern::matches)

private fun printable(value: String): String? =
    value.map { if (it in ' '..'~') it else '?' }.joinToString("").trim().ifEmpty { null }

/**
 * The file name of `/data/app/~~x==/build.raft.app-y==/lib/arm64/libfoo.so` or
 * `.../base.apk!libfoo.so`, without its path; null when it is not a kind of file code is loaded from.
 */
private fun codeFileName(path: String): String? =
    path.substringAfterLast('/').substringAfterLast('!')
        .takeIf { CodeFilePattern.matches(it) || it in CodeFilesWithoutExtension }

/** Hands' `crash_native_frames`: `{index, offset, soname, build_id}`, plus the function; the outermost frames are dropped when too long. */
private fun framesJson(frames: List<NativeCrashTrace.Frame>): String {
    val entries = mutableListOf<String>()
    var chars = 2
    for ((index, frame) in frames.withIndex()) {
        val entry =
            JsonObject(
                buildMap {
                    put("index", JsonPrimitive(index))
                    put("offset", JsonPrimitive("0x" + java.lang.Long.toHexString(frame.relativePc)))
                    put("soname", JsonPrimitive(frame.module))
                    frame.buildId?.let { put("build_id", JsonPrimitive(it)) }
                    frame.function?.let { put("function", JsonPrimitive(it)) }
                },
            ).toString()
        chars += entry.length + 1
        if (chars > MaxFramesJsonChars) break
        entries += entry
    }
    return entries.joinToString(",", "[", "]")
}

/**
 * Just enough protobuf to walk one message tree without holding it: fields are read in place or
 * passed over, never past [limit] (the enclosing message, and overall the byte budget). Any
 * malformed length, tag or early end throws [IOException].
 */
private class BoundedProtoReader(private val input: InputStream, private var limit: Long) {
    private var position = 0L
    private var depth = 0
    private val scratch = ByteArray(4096)

    /** The next field's tag, or null at the end of the current message (or of the input, outside any). */
    fun nextTag(): Int? {
        if (position >= limit) return null
        val first = input.read()
        if (first < 0) {
            if (depth == 0) return null
            throw IOException("truncated")
        }
        position += 1
        val tag = varint(first)
        if (tag !in 8..Int.MAX_VALUE.toLong()) throw IOException("bad tag")
        return tag.toInt()
    }

    fun varint(): Long = varint(readByte())

    private fun varint(first: Int): Long {
        var byte = first
        var value = 0L
        var shift = 0
        while (true) {
            value = value or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return value
            shift += 7
            if (shift >= 64) throw IOException("bad varint")
            byte = readByte()
        }
    }

    /** Reads a nested message with [read]; whatever it leaves unread is passed over. */
    fun <T> message(read: () -> T): T {
        val length = length()
        val end = position + length
        val outer = limit
        limit = end
        depth += 1
        val value = read()
        skipBytes(end - position)
        depth -= 1
        limit = outer
        return value
    }

    /** At most the first [maxBytes] bytes of a string field. */
    fun string(maxBytes: Int): String {
        val length = length()
        val bytes = ByteArray(minOf(length, maxBytes.toLong()).toInt())
        readFully(bytes, bytes.size)
        skipBytes(length - bytes.size)
        return String(bytes, Charsets.UTF_8)
    }

    fun skip(tag: Int) {
        when (tag and 7) {
            Varint -> varint()
            Fixed64 -> skipBytes(8)
            Bytes -> skipBytes(length())
            Fixed32 -> skipBytes(4)
            else -> throw IOException("bad wire type")
        }
    }

    private fun length(): Long {
        val length = varint()
        if (length < 0 || length > limit - position) throw IOException("bad length")
        return length
    }

    private fun readByte(): Int {
        if (position >= limit) throw IOException("past end")
        val byte = input.read()
        if (byte < 0) throw IOException("truncated")
        position += 1
        return byte
    }

    /** Reads instead of [InputStream.skip], which on a file can go past its end. */
    private fun skipBytes(count: Long) {
        var left = count
        while (left > 0) {
            val chunk = minOf(left, scratch.size.toLong()).toInt()
            readFully(scratch, chunk)
            left -= chunk
        }
    }

    private fun readFully(target: ByteArray, count: Int) {
        if (count > limit - position) throw IOException("past end")
        var done = 0
        while (done < count) {
            val read = input.read(target, done, count - done)
            if (read <= 0) throw IOException("truncated")
            done += read
        }
        position += count
    }
}
