package build.raft.designsystem.text

import platform.Foundation.NSLock

// Skia's paragraph adds letter spacing after each glyph (Run::addLetterSpacesEvenly).
internal actual val raftLetterSpacingIsCentered: Boolean = false

// Skia adds letter spacing after each glyph; nothing falls before a line.
internal actual val raftLetterSpacingTrimmedAtLineStart: Boolean = false

internal actual class RaftAutospaceLock actual constructor() {
    private val lock = NSLock()

    actual fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
