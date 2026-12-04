package build.raft.app.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual object RaftStoreConfinement {
    // [0] = store-dispatcher confinement depth, [1] = simulated main-thread depth (tests only).
    private val depths = ThreadLocal<IntArray>()

    private fun counters(): IntArray = depths.get() ?: IntArray(2).also(depths::set)

    actual fun enter() {
        counters()[0] += 1
    }

    actual fun exit() {
        counters()[0] -= 1
    }

    actual fun isConfined(): Boolean = (depths.get()?.get(0) ?: 0) > 0

    actual fun enterSimulatedMainThread() {
        counters()[1] += 1
    }

    actual fun exitSimulatedMainThread() {
        counters()[1] -= 1
    }

    actual fun isSimulatedMainThread(): Boolean = (depths.get()?.get(1) ?: 0) > 0

    actual fun currentThreadLabel(): String = Thread.currentThread().name
}

internal actual val RaftBlockingIoDispatcher: CoroutineDispatcher
    get() = Dispatchers.IO
