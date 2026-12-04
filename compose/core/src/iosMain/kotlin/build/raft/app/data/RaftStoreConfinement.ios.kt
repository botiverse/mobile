package build.raft.app.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import platform.Foundation.NSThread

@kotlin.native.concurrent.ThreadLocal
internal actual object RaftStoreConfinement {
    private var depth = 0
    private var simulatedMainDepth = 0

    actual fun enter() {
        depth += 1
    }

    actual fun exit() {
        depth -= 1
    }

    actual fun isConfined(): Boolean = depth > 0

    actual fun enterSimulatedMainThread() {
        simulatedMainDepth += 1
    }

    actual fun exitSimulatedMainThread() {
        simulatedMainDepth -= 1
    }

    actual fun isSimulatedMainThread(): Boolean = simulatedMainDepth > 0

    actual fun currentThreadLabel(): String =
        if (NSThread.isMainThread) "main" else NSThread.currentThread.name?.takeIf { it.isNotEmpty() } ?: "background"
}

internal actual fun isPlatformMainThread(): Boolean = NSThread.isMainThread

internal actual val RaftBlockingIoDispatcher: CoroutineDispatcher
    get() = Dispatchers.IO
