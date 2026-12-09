package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * The iOS side of the landscape lock (#proj-workspace:#512), implemented by the app
 * (`RaftIosOrientationLock` in iOSApp.swift): on lock, the app delegate's
 * `supportedInterfaceOrientationsFor` reports `.landscape` for the controller then on top (the
 * viewer) while nothing is presented over it, and its scene is asked for landscape
 * (`requestGeometryUpdate`); on unlock it reports the Info.plist set again and the interface
 * follows the device (portrait only when the device lies flat).
 */
interface RaftIosOrientationApplier {
    fun applyLandscapeLock(landscape: Boolean)
}

object RaftIosOrientationHost {
    /** Installed at launch by the app delegate. */
    var applier: RaftIosOrientationApplier? = null

    /** Read by the app delegate's `application(_:supportedInterfaceOrientationsFor:)`. */
    var landscapeLocked: Boolean = false
        private set

    internal fun apply(landscape: Boolean) {
        landscapeLocked = landscape
        applier?.applyLandscapeLock(landscape)
    }
}

@Composable
internal actual fun rememberRaftLandscapeLockApplier(): RaftLandscapeLockApplier =
    remember { RaftLandscapeLockApplier { landscape -> RaftIosOrientationHost.apply(landscape) } }
