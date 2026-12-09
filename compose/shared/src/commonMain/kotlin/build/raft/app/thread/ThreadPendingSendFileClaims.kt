package build.raft.app.thread

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Temporary composer files (picker / camera / editor / compressor output) that a message being
 * sent owns, so the composer draft no longer retires them.
 *
 * At send admission the draft is cleared (`CompleteSend`), and clearing a draft retires the
 * temporary files that leave it. The files of a draft that went out do not die with it: the
 * pending send owns them (its `ownedTemporaryFileRefs`). The sent-image local copy is read from
 * them, and the pending row shows them. That send retires them itself once it reaches its
 * terminal success, after the local copy is seeded. A claim is counted, so the same file in two
 * sends stays until both release it.
 *
 * dm:@artin:#210: without the claim, the draft clear deleted the picked file before the local
 * copy could read it (`sent_image_local_seed result=skipped`). The pending row's image went to
 * the error state until the server copy downloaded.
 */
internal class ThreadPendingSendFileClaimRegistry {
    private val lock = SynchronizedObject()
    private val claims = HashMap<String, Int>()

    fun claim(fileRefs: Collection<String>) {
        val refs = fileRefs.normalizedRefs()
        if (refs.isEmpty()) return
        synchronized(lock) { refs.forEach { ref -> claims[ref] = (claims[ref] ?: 0) + 1 } }
    }

    fun release(fileRefs: Collection<String>) {
        val refs = fileRefs.normalizedRefs()
        if (refs.isEmpty()) return
        synchronized(lock) {
            refs.forEach { ref ->
                val left = (claims[ref] ?: 0) - 1
                if (left > 0) claims[ref] = left else claims.remove(ref)
            }
        }
    }

    /** The subset of [fileRefs] a pending send still owns. */
    fun claimedAmong(fileRefs: Collection<String>): Set<String> {
        val refs = fileRefs.normalizedRefs()
        if (refs.isEmpty()) return emptySet()
        return synchronized(lock) { refs.filterTo(LinkedHashSet()) { ref -> ref in claims } }
    }

    fun clear() {
        synchronized(lock) { claims.clear() }
    }

    private fun Collection<String>.normalizedRefs(): Set<String> =
        mapNotNullTo(LinkedHashSet()) { ref -> ref.trim().takeIf(String::isNotBlank) }
}

/** Process-wide claims: one composer draft store and every thread route of the process share it. */
internal object ThreadPendingSendFileClaims {
    val registry = ThreadPendingSendFileClaimRegistry()
}
