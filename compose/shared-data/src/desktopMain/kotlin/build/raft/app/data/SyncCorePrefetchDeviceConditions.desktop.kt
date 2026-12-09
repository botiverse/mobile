package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/** #proj-mobile:#604: a desktop is treated as on an unmetered network with normal power. */
@RaftCoreInternalApi actual fun platformSyncCorePrefetchDeviceConditions(): SyncCorePrefetchDeviceConditions =
    SyncCorePrefetchDeviceConditions { SyncCorePrefetchDeviceState(network = SyncCorePrefetchNetwork.Unmetered) }
