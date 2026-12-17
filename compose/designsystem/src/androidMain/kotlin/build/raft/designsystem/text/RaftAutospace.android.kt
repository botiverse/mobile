package build.raft.designsystem.text

// Minikin adds letter spacing half before and half after each character (LayoutCore.cpp).
internal actual val raftLetterSpacingIsCentered: Boolean = true

// Android 15 Minikin drops the letter spacing before a line's first character and after its last.
internal actual val raftLetterSpacingTrimmedAtLineStart: Boolean = android.os.Build.VERSION.SDK_INT >= 35

internal actual class RaftAutospaceLock actual constructor() {
    actual fun <T> withLock(block: () -> T): T = synchronized(this, block)
}
