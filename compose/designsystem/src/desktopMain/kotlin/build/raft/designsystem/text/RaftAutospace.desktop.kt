package build.raft.designsystem.text

// Skia's paragraph adds letter spacing after each glyph (Run::addLetterSpacesEvenly).
internal actual val raftLetterSpacingIsCentered: Boolean = false

// Skia adds letter spacing after each glyph; nothing falls before a line.
internal actual val raftLetterSpacingTrimmedAtLineStart: Boolean = false

internal actual class RaftAutospaceLock actual constructor() {
    actual fun <T> withLock(block: () -> T): T = synchronized(this, block)
}
