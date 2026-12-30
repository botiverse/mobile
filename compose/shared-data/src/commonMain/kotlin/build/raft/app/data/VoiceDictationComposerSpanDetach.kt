package build.raft.app.data

import kotlin.math.abs
import kotlin.math.ceil

/**
 * Active mid-recording manual-edit reconciliation and detached snapshot prefix alignment for
 * thin-client voice dictation v2 (`#wg-mobile-sync:#641`, `#triage:#1047`, `botiverse/slock#20307`).
 *
 * When the user edits or clears text inside the dictated span while recording is still active,
 * everything already delivered by the server is frozen as `frozenServerText` and handed over to the
 * user, and subsequent cumulative `{ deck: "text" }` snapshots only append newly spoken words after
 * the cut without overwriting or resurrecting edited/deleted text.
 */

internal data class VoiceDictationMinimalDiff(
    val replaceStart: Int,
    val replaceEnd: Int,
    val insertedText: String,
)

internal fun voiceDictationMinimalDiff(before: String, after: String): VoiceDictationMinimalDiff {
    var prefixLen = 0
    val minLen = minOf(before.length, after.length)
    while (prefixLen < minLen && before[prefixLen] == after[prefixLen]) {
        prefixLen += 1
    }
    var suffixLen = 0
    val maxSuffix = minLen - prefixLen
    while (
        suffixLen < maxSuffix &&
        before[before.length - 1 - suffixLen] == after[after.length - 1 - suffixLen]
    ) {
        suffixLen += 1
    }
    return VoiceDictationMinimalDiff(
        replaceStart = prefixLen,
        replaceEnd = before.length - suffixLen,
        insertedText = after.substring(prefixLen, after.length - suffixLen),
    )
}

internal data class VoiceDictationDetachedSnapshot(
    val text: String,
    val stableLen: Int,
    val refined: Boolean,
)

internal sealed interface VoiceDictationDetachedExtractResult {
    data object Noop : VoiceDictationDetachedExtractResult

    data class Apply(
        val snapshot: VoiceDictationDetachedSnapshot,
        val forceEmit: Boolean = false,
    ) : VoiceDictationDetachedExtractResult
}

internal data class VoiceDictationDetachedMutableState(
    var frozenServerText: String,
    var lastSnapshotText: String,
    var lastStableLen: Int,
    var lastLeadingJoinLen: Int,
    var lastTrailingJoinLen: Int,
    var stopping: Boolean,
    var spanStart: Int,
    var spanEnd: Int,
    var clearProvisional: Boolean = false,
)

private val VoiceDictationBoundaryClosingPunctChars: Set<Char> =
    setOf('.', ',', '!', '?', ';', ':', '，', '。', '！', '？', '；', '：', '、', '…')

internal fun isVoiceDictationBoundaryClosingPunctOrSpace(ch: Char): Boolean =
    ch in VoiceDictationBoundaryClosingPunctChars || ch.isWhitespace()

private fun isVoiceDictationNormalizedSkip(ch: Char): Boolean =
    ch.isWhitespace() || !ch.isLetterOrDigit()

private fun isVoiceDictationAsciiWordChar(ch: Char): Boolean =
    (ch in 'A'..'Z') || (ch in 'a'..'z') || (ch in '0'..'9')

internal fun voiceDictationTrimDetachedCut(
    text: String,
    cut: Int,
    absorbLeadingPunct: Boolean,
): Int {
    var nextCut = cut.coerceIn(0, text.length)
    if (absorbLeadingPunct) {
        while (nextCut < text.length && isVoiceDictationBoundaryClosingPunctOrSpace(text[nextCut])) {
            nextCut += 1
        }
    } else {
        while (nextCut < text.length && text[nextCut] == ' ') {
            nextCut += 1
        }
    }
    return nextCut
}

/**
 * Matches [prefix] against the start of [text] ignoring punctuation/symbols/whitespace and ASCII
 * case, returning the end index in [text] after the last matched letter/digit, or null if [prefix]
 * does not match.
 */
internal fun voiceDictationMatchNormalizedPrefix(text: String, prefix: String): Int? {
    var i = 0
    var j = 0
    var matchedAny = false
    while (i < prefix.length) {
        val pCh = prefix[i]
        if (isVoiceDictationNormalizedSkip(pCh)) {
            i += 1
            continue
        }
        while (j < text.length && isVoiceDictationNormalizedSkip(text[j])) {
            j += 1
        }
        if (j >= text.length) return null
        val tCh = text[j]
        if (pCh.lowercaseChar() != tCh.lowercaseChar()) return null
        matchedAny = true
        i += 1
        j += 1
    }
    return if (matchedAny) j else null
}

internal fun voiceDictationFindNearestTailAnchor(
    text: String,
    tail: String,
    expectedPos: Int,
): Int {
    if (tail.length < 2) return -1
    val maxDrift = minOf(4, maxOf(2, ceil(expectedPos * 0.35).toInt()))
    var bestIdx = -1
    var bestDist = Int.MAX_VALUE
    var from = (expectedPos - maxDrift).coerceAtLeast(0)
    while (from <= text.length - tail.length) {
        val idx = text.indexOf(tail, startIndex = from)
        if (idx < 0 || idx > expectedPos + maxDrift) break
        val dist = abs(idx - expectedPos)
        if (dist < bestDist) {
            bestDist = dist
            bestIdx = idx
        }
        from = idx + 1
    }
    return bestIdx
}

internal fun voiceDictationIsSuffixPreserved(
    prev: String,
    curr: String,
    spanStart: Int,
    spanEnd: Int,
    selEnd: Int,
): Pair<Boolean, String> {
    val oldSuffix = if (spanEnd <= prev.length) prev.substring(spanEnd) else ""
    if (oldSuffix.isEmpty()) return true to oldSuffix
    if (curr.length < oldSuffix.length || !curr.endsWith(oldSuffix)) {
        return false to oldSuffix
    }
    val suffixStart = curr.length - oldSuffix.length
    val prefixIntact =
        spanStart <= prev.length &&
            spanStart <= curr.length &&
            curr.substring(0, spanStart) == prev.substring(0, spanStart)
    return (selEnd <= suffixStart || prefixIntact) to oldSuffix
}

/**
 * Extracts only the newly spoken tail after [state.frozenServerText] from a cumulative v2 snapshot
 * (`botiverse/slock#20307` `extractDetachedV2Snapshot`).
 */
internal fun voiceDictationExtractDetachedSnapshot(
    state: VoiceDictationDetachedMutableState,
    normalizedText: String,
    normalizedStableLen: Int,
    refined: Boolean,
): VoiceDictationDetachedExtractResult {
    val frozen = state.frozenServerText
    if (frozen.isEmpty()) {
        return VoiceDictationDetachedExtractResult.Apply(
            VoiceDictationDetachedSnapshot(normalizedText, normalizedStableLen, refined),
        )
    }

    // 1. Exact prefix match.
    if (normalizedText.startsWith(frozen)) {
        val cut = frozen.length
        val absorbPunct =
            state.lastSnapshotText.isEmpty() ||
                (refined && state.lastSnapshotText.firstOrNull()?.let(::isVoiceDictationBoundaryClosingPunctOrSpace) != true)
        val deltaStart = voiceDictationTrimDetachedCut(normalizedText, cut, absorbPunct)
        if (absorbPunct && deltaStart > cut && !state.stopping) {
            val extended = normalizedText.substring(0, deltaStart).trimEnd()
            if (extended.isNotEmpty()) state.frozenServerText = extended
        }
        val deltaText = normalizedText.substring(deltaStart)
        if (deltaText.isEmpty() && state.lastSnapshotText.isEmpty()) {
            return VoiceDictationDetachedExtractResult.Noop
        }
        return VoiceDictationDetachedExtractResult.Apply(
            VoiceDictationDetachedSnapshot(
                text = deltaText,
                stableLen = (normalizedStableLen - deltaStart).coerceAtLeast(0),
                refined = refined,
            ),
        )
    }

    // 2. Refinement frame that rewrote the frozen prefix.
    if (refined) {
        val normCut = voiceDictationMatchNormalizedPrefix(normalizedText, frozen)
        if (normCut != null) {
            val absorbPunct =
                state.lastSnapshotText.isEmpty() ||
                    state.lastSnapshotText.firstOrNull()?.let(::isVoiceDictationBoundaryClosingPunctOrSpace) != true
            val deltaStart = voiceDictationTrimDetachedCut(normalizedText, normCut, absorbPunct)
            val newFrozen = normalizedText.substring(0, deltaStart).trimEnd()
            if (newFrozen.isNotEmpty()) state.frozenServerText = newFrozen
            val deltaText = normalizedText.substring(deltaStart)
            if (deltaText.isEmpty() && state.lastSnapshotText.isEmpty()) {
                return VoiceDictationDetachedExtractResult.Noop
            }
            return VoiceDictationDetachedExtractResult.Apply(
                VoiceDictationDetachedSnapshot(
                    text = deltaText,
                    stableLen = (normalizedStableLen - deltaStart).coerceAtLeast(0),
                    refined = true,
                ),
            )
        }

        val anchorIdx = voiceDictationFindNearestTailAnchor(normalizedText, state.lastSnapshotText, frozen.length)
        if (anchorIdx > 0) {
            val newFrozen = normalizedText.substring(0, anchorIdx).trimEnd()
            if (newFrozen.isNotEmpty()) state.frozenServerText = newFrozen
            return VoiceDictationDetachedExtractResult.Apply(
                VoiceDictationDetachedSnapshot(
                    text = normalizedText.substring(anchorIdx),
                    stableLen = (normalizedStableLen - anchorIdx).coerceAtLeast(0),
                    refined = true,
                ),
            )
        }

        if (state.lastSnapshotText.isNotEmpty() && normalizedText.endsWith(state.lastSnapshotText)) {
            val deltaStart = normalizedText.length - state.lastSnapshotText.length
            val newFrozen = normalizedText.substring(0, deltaStart).trimEnd()
            if (newFrozen.isNotEmpty()) state.frozenServerText = newFrozen
            val deltaStableLen = (normalizedStableLen - deltaStart).coerceAtLeast(0)
            if (deltaStableLen == state.lastStableLen && !state.stopping) {
                return VoiceDictationDetachedExtractResult.Noop
            }
            return VoiceDictationDetachedExtractResult.Apply(
                VoiceDictationDetachedSnapshot(
                    text = state.lastSnapshotText,
                    stableLen = deltaStableLen,
                    refined = true,
                ),
            )
        }

        if (state.stopping) {
            if (normalizedStableLen >= normalizedText.length) state.clearProvisional = true
            return VoiceDictationDetachedExtractResult.Noop
        }

        val serverStable = normalizedText.substring(0, normalizedStableLen)
        val trimmedPartial = normalizedText.substring(normalizedStableLen).trimStart()
        val contentEnd = (state.spanEnd - state.lastTrailingJoinLen).coerceAtLeast(state.spanStart)
        if (trimmedPartial.isEmpty()) {
            state.frozenServerText = normalizedText
            state.spanStart = state.spanEnd
            state.lastLeadingJoinLen = 0
            state.lastTrailingJoinLen = 0
            state.lastSnapshotText = ""
            state.lastStableLen = 0
            state.clearProvisional = true
            return VoiceDictationDetachedExtractResult.Noop
        }
        if (state.lastSnapshotText.endsWith(trimmedPartial) && contentEnd - trimmedPartial.length >= state.spanStart) {
            if (serverStable.isNotEmpty()) state.frozenServerText = serverStable
            state.spanStart = contentEnd - trimmedPartial.length
            state.lastLeadingJoinLen = 0
            state.lastSnapshotText = trimmedPartial
            state.lastStableLen = 0
            return VoiceDictationDetachedExtractResult.Apply(
                snapshot = VoiceDictationDetachedSnapshot(text = trimmedPartial, stableLen = 0, refined = false),
                forceEmit = true,
            )
        }
        state.frozenServerText = if (serverStable.isNotEmpty()) serverStable else normalizedText
        state.spanStart = state.spanEnd
        state.lastLeadingJoinLen = 0
        state.lastTrailingJoinLen = 0
        state.lastSnapshotText = ""
        state.lastStableLen = 0
        state.clearProvisional = true
        return VoiceDictationDetachedExtractResult.Apply(
            VoiceDictationDetachedSnapshot(text = trimmedPartial, stableLen = 0, refined = false),
        )
    }

    // 3. Non-refined ASR revision of the frozen prefix (capitalization, punctuation, homophone, or backtrack).
    val normCut = voiceDictationMatchNormalizedPrefix(normalizedText, frozen)
    if (normCut != null) {
        val absorbPunct = state.lastSnapshotText.isEmpty()
        val deltaStart = voiceDictationTrimDetachedCut(normalizedText, normCut, absorbPunct)
        val newFrozen = normalizedText.substring(0, deltaStart).trimEnd()
        if (newFrozen.isNotEmpty()) state.frozenServerText = newFrozen
        val deltaText = normalizedText.substring(deltaStart)
        if (deltaText.isEmpty() && state.lastSnapshotText.isEmpty()) {
            return VoiceDictationDetachedExtractResult.Noop
        }
        return VoiceDictationDetachedExtractResult.Apply(
            VoiceDictationDetachedSnapshot(
                text = deltaText,
                stableLen = (normalizedStableLen - deltaStart).coerceAtLeast(0),
                refined = false,
            ),
        )
    }

    val anchorIdx = voiceDictationFindNearestTailAnchor(normalizedText, state.lastSnapshotText, frozen.length)
    if (anchorIdx > 0) {
        val newFrozen = normalizedText.substring(0, anchorIdx).trimEnd()
        if (newFrozen.isNotEmpty()) state.frozenServerText = newFrozen
        return VoiceDictationDetachedExtractResult.Apply(
            VoiceDictationDetachedSnapshot(
                text = normalizedText.substring(anchorIdx),
                stableLen = (normalizedStableLen - anchorIdx).coerceAtLeast(0),
                refined = false,
            ),
        )
    }

    if (normalizedText.length <= frozen.length) {
        if (normalizedText.isNotEmpty()) state.frozenServerText = normalizedText
        if (state.lastSnapshotText.isEmpty()) return VoiceDictationDetachedExtractResult.Noop
        return VoiceDictationDetachedExtractResult.Apply(
            VoiceDictationDetachedSnapshot(text = "", stableLen = 0, refined = false),
        )
    }

    var cut = frozen.length
    if (cut > 0 && cut < normalizedText.length && normalizedText[cut - 1].isHighSurrogate()) {
        cut += 1
    }
    if (
        cut > 0 &&
        cut < normalizedText.length &&
        isVoiceDictationAsciiWordChar(normalizedText[cut - 1]) &&
        isVoiceDictationAsciiWordChar(normalizedText[cut])
    ) {
        while (cut < normalizedText.length && isVoiceDictationAsciiWordChar(normalizedText[cut])) {
            cut += 1
        }
    }
    val absorbPunct = state.lastSnapshotText.isEmpty()
    val deltaStart = voiceDictationTrimDetachedCut(normalizedText, cut, absorbPunct)
    val newFrozen = normalizedText.substring(0, deltaStart).trimEnd()
    if (newFrozen.isNotEmpty()) state.frozenServerText = newFrozen
    val deltaText = normalizedText.substring(deltaStart)
    if (deltaText.isEmpty() && state.lastSnapshotText.isEmpty()) {
        return VoiceDictationDetachedExtractResult.Noop
    }
    return VoiceDictationDetachedExtractResult.Apply(
        VoiceDictationDetachedSnapshot(
            text = deltaText,
            stableLen = (normalizedStableLen - deltaStart).coerceAtLeast(0),
            refined = false,
        ),
    )
}
