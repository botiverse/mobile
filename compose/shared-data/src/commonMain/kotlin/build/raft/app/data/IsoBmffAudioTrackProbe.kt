package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * Random-access byte source for bounded ISO BMFF (`.mp4` / `.mov` / `.m4v` / `.3gp`) box scanning.
 * Implementations seek directly to [offset] without reading skipped payloads (such as `mdat`) into
 * memory.
 */
@RaftCoreInternalApi interface IsoBmffRandomAccessSource {
    val sizeBytes: Long

    /**
     * Reads up to [length] bytes starting at [offset] (returning fewer bytes only at EOF).
     * Returns null on I/O or seek failure.
     */
    fun readAt(offset: Long, length: Int): ByteArray?
}

/** In-memory [IsoBmffRandomAccessSource] backed by a [ByteArray]. */
@RaftCoreInternalApi class ByteArrayIsoBmffRandomAccessSource(
    private val bytes: ByteArray,
) : IsoBmffRandomAccessSource {
    override val sizeBytes: Long = bytes.size.toLong()

    override fun readAt(offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0 || offset >= sizeBytes) return null
        val start = offset.toInt()
        val end = minOf(bytes.size, start + length)
        return bytes.copyOfRange(start, end)
    }
}

/** Convenience overload for scanning an in-memory ISO BMFF buffer. */
@RaftCoreInternalApi fun isoBmffHasAudioTrack(bytes: ByteArray): Boolean =
    isoBmffHasAudioTrack(ByteArrayIsoBmffRandomAccessSource(bytes))

/**
 * Pure-Kotlin, bounded, random-access ISO BMFF (`.mp4` / `.mov` / `.m4v` / `.3gp`) container probe
 * that walks top-level boxes (supporting both `moov`-before-`mdat` and `moov`-after-`mdat`,
 * standard 32-bit sizes, 64-bit `largesize`, and `size == 0` to EOF) and inspects
 * `moov` -> `trak` -> `mdia` -> `hdlr` to check whether the container declares any `'soun'` track.
 *
 * Only box headers (8-16 bytes) and `hdlr` headers (12 bytes) are read — `mdat` and `minf`/`stbl`
 * sample tables are skipped by seeking, preventing OOM and limiting total I/O to a few kilobytes.
 * Malformed, truncated, or non-ISO-BMFF inputs fail safely to `false`.
 */
@RaftCoreInternalApi fun isoBmffHasAudioTrack(source: IsoBmffRandomAccessSource): Boolean =
    try {
        scanTopLevelForAudioTrack(source)
    } catch (_: Throwable) {
        false
    }

private const val ISO_BMFF_MAX_TOP_LEVEL_BOX_HOPS = 256
private const val ISO_BMFF_MAX_TOTAL_BOX_HOPS = 1024
private const val ISO_BMFF_MAX_MOOV_BOX_BYTES = 64L * 1024L * 1024L

private val FOURCC_FTYP = fourCc('f', 't', 'y', 'p')
private val FOURCC_MOOV = fourCc('m', 'o', 'o', 'v')
private val FOURCC_MDAT = fourCc('m', 'd', 'a', 't')
private val FOURCC_FREE = fourCc('f', 'r', 'e', 'e')
private val FOURCC_SKIP = fourCc('s', 'k', 'i', 'p')
private val FOURCC_WIDE = fourCc('w', 'i', 'd', 'e')
private val FOURCC_PNOT = fourCc('p', 'n', 'o', 't')
private val FOURCC_PDIN = fourCc('p', 'd', 'i', 'n')
private val FOURCC_STYP = fourCc('s', 't', 'y', 'p')
private val FOURCC_META = fourCc('m', 'e', 't', 'a')
private val FOURCC_UUID = fourCc('u', 'u', 'i', 'd')
private val FOURCC_TRAK = fourCc('t', 'r', 'a', 'k')
private val FOURCC_MDIA = fourCc('m', 'd', 'i', 'a')
private val FOURCC_HDLR = fourCc('h', 'd', 'l', 'r')
private val FOURCC_SOUN = fourCc('s', 'o', 'u', 'n')

private val VALID_INITIAL_TOP_LEVEL_BOXES: Set<Int> =
    setOf(
        FOURCC_FTYP,
        FOURCC_MOOV,
        FOURCC_MDAT,
        FOURCC_FREE,
        FOURCC_SKIP,
        FOURCC_WIDE,
        FOURCC_PNOT,
        FOURCC_PDIN,
        FOURCC_STYP,
        FOURCC_META,
        FOURCC_UUID,
    )

private data class IsoBmffBoxHeader(
    val type: Int,
    val payloadStart: Long,
    val boxEnd: Long,
)

private class IsoBmffScanBudget(
    private var remainingHops: Int = ISO_BMFF_MAX_TOTAL_BOX_HOPS,
) {
    fun consume(): Boolean {
        if (remainingHops <= 0) return false
        remainingHops -= 1
        return true
    }
}

private fun scanTopLevelForAudioTrack(source: IsoBmffRandomAccessSource): Boolean {
    val fileSize = source.sizeBytes
    if (fileSize < 8L) return false
    val budget = IsoBmffScanBudget()
    var offset = 0L
    var topLevelHops = 0
    while (offset <= fileSize - 8L && topLevelHops < ISO_BMFF_MAX_TOP_LEVEL_BOX_HOPS && budget.consume()) {
        val box = readBoxHeader(source, offset, fileSize) ?: return false
        if (topLevelHops == 0 && box.type !in VALID_INITIAL_TOP_LEVEL_BOXES) {
            return false
        }
        topLevelHops += 1
        if (box.type == FOURCC_MOOV) {
            val moovSize = box.boxEnd - offset
            if (moovSize <= ISO_BMFF_MAX_MOOV_BOX_BYTES &&
                moovHasAudioTrack(source, box.payloadStart, box.boxEnd, budget)
            ) {
                return true
            }
        }
        if (box.boxEnd <= offset) return false
        offset = box.boxEnd
    }
    return false
}

private fun moovHasAudioTrack(
    source: IsoBmffRandomAccessSource,
    start: Long,
    end: Long,
    budget: IsoBmffScanBudget,
): Boolean {
    var offset = start
    while (offset <= end - 8L && budget.consume()) {
        val box = readBoxHeader(source, offset, end) ?: return false
        if (box.type == FOURCC_TRAK && trakHasAudioHandler(source, box.payloadStart, box.boxEnd, budget)) {
            return true
        }
        if (box.boxEnd <= offset) return false
        offset = box.boxEnd
    }
    return false
}

private fun trakHasAudioHandler(
    source: IsoBmffRandomAccessSource,
    start: Long,
    end: Long,
    budget: IsoBmffScanBudget,
): Boolean {
    var offset = start
    while (offset <= end - 8L && budget.consume()) {
        val box = readBoxHeader(source, offset, end) ?: return false
        if (box.type == FOURCC_MDIA && mdiaHasAudioHandler(source, box.payloadStart, box.boxEnd, budget)) {
            return true
        }
        if (box.boxEnd <= offset) return false
        offset = box.boxEnd
    }
    return false
}

private fun mdiaHasAudioHandler(
    source: IsoBmffRandomAccessSource,
    start: Long,
    end: Long,
    budget: IsoBmffScanBudget,
): Boolean {
    var offset = start
    while (offset <= end - 8L && budget.consume()) {
        val box = readBoxHeader(source, offset, end) ?: return false
        if (box.type == FOURCC_HDLR && hdlrIsAudio(source, box.payloadStart, box.boxEnd)) {
            return true
        }
        if (box.boxEnd <= offset) return false
        offset = box.boxEnd
    }
    return false
}

private fun hdlrIsAudio(
    source: IsoBmffRandomAccessSource,
    payloadStart: Long,
    boxEnd: Long,
): Boolean {
    // FullBox('hdlr'): version(1) + flags(3) + pre_defined/component_type(4) + handler_type(4)
    if (boxEnd - payloadStart < 12L) return false
    val bytes = source.readAt(payloadStart, 12) ?: return false
    if (bytes.size < 12) return false
    return readInt32BE(bytes, 8) == FOURCC_SOUN
}

private fun readBoxHeader(
    source: IsoBmffRandomAccessSource,
    offset: Long,
    containerEnd: Long,
): IsoBmffBoxHeader? {
    if (offset < 0L || offset > containerEnd - 8L) return null
    val remaining = containerEnd - offset
    val toRead = minOf(16L, remaining).toInt()
    val header = source.readAt(offset, toRead) ?: return null
    if (header.size < 8) return null
    val size32 = readUInt32BE(header, 0)
    val type = readInt32BE(header, 4)
    val headerSize: Long
    val boxSize: Long
    when {
        size32 == 0L -> {
            headerSize = 8L
            boxSize = remaining
        }
        size32 == 1L -> {
            if (header.size < 16) return null
            val largeSize = readInt64BE(header, 8)
            if (largeSize < 16L) return null
            headerSize = 16L
            boxSize = largeSize
        }
        size32 < 8L -> return null
        else -> {
            headerSize = 8L
            boxSize = size32
        }
    }
    if (boxSize < headerSize || boxSize > remaining) return null
    return IsoBmffBoxHeader(
        type = type,
        payloadStart = offset + headerSize,
        boxEnd = offset + boxSize,
    )
}

private fun fourCc(a: Char, b: Char, c: Char, d: Char): Int =
    ((a.code and 0xFF) shl 24) or
        ((b.code and 0xFF) shl 16) or
        ((c.code and 0xFF) shl 8) or
        (d.code and 0xFF)

private fun readInt32BE(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 0xFF) shl 24) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
        (bytes[offset + 3].toInt() and 0xFF)

private fun readUInt32BE(bytes: ByteArray, offset: Int): Long =
    readInt32BE(bytes, offset).toLong() and 0xFFFF_FFFFL

private fun readInt64BE(bytes: ByteArray, offset: Int): Long =
    ((bytes[offset].toLong() and 0xFFL) shl 56) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 48) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 40) or
        ((bytes[offset + 3].toLong() and 0xFFL) shl 32) or
        ((bytes[offset + 4].toLong() and 0xFFL) shl 24) or
        ((bytes[offset + 5].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 6].toLong() and 0xFFL) shl 8) or
        (bytes[offset + 7].toLong() and 0xFFL)
