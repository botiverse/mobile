package build.raft.designsystem.components

import platform.Foundation.NSNumber
import platform.Foundation.NSProcessInfo
import platform.Foundation.valueForKey

// Read once: an app's process never moves between an iPad and a Mac. Read by its getter name: the Kotlin/Native
// Foundation bindings have no accessor for `-[NSProcessInfo isiOSAppOnMac]` (iOS 14+), as :shared-data reads it.
private val raftIosRunsOnMac: Boolean =
    (NSProcessInfo.processInfo.valueForKey("isiOSAppOnMac") as? NSNumber)?.boolValue == true

actual fun raftPlatformPullToRefreshStyle(): RaftPullToRefreshStyle = raftIosPullToRefreshStyle(onMac = raftIosRunsOnMac)
