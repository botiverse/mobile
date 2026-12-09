package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager

/**
 * #proj-mobile:#604: the prefetch policy's view of the device. Unmetered = an active network with
 * `NET_CAPABILITY_NOT_METERED`; Data Saver = `RESTRICT_BACKGROUND_STATUS_ENABLED` (it applies to metered
 * networks only); Power Saver = `PowerManager.isPowerSaveMode`. Any missing service, permission or an
 * uninitialised context reads as offline: the queue stays paused (fail closed).
 */
@RaftCoreInternalApi actual fun platformSyncCorePrefetchDeviceConditions(): SyncCorePrefetchDeviceConditions =
    SyncCorePrefetchDeviceConditions {
        runCatching { readAndroidSyncCorePrefetchDeviceState(RaftAndroidSqlDatabaseContext.require()) }
            .getOrDefault(SyncCorePrefetchDeviceState.Unknown)
    }

private fun readAndroidSyncCorePrefetchDeviceState(context: Context): SyncCorePrefetchDeviceState {
    // The app's minSdk is 29; the library's 21 only needs the guard for lint.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return SyncCorePrefetchDeviceState.Unknown
    val connectivity =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return SyncCorePrefetchDeviceState.Unknown
    val capabilities =
        connectivity.activeNetwork?.let { network -> connectivity.getNetworkCapabilities(network) }
            ?: return SyncCorePrefetchDeviceState.Unknown
    if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
        return SyncCorePrefetchDeviceState.Unknown
    }
    val unmetered = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    val dataSaver =
        !unmetered && connectivity.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    val powerSave = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode ?: true
    return SyncCorePrefetchDeviceState(
        network = if (unmetered) SyncCorePrefetchNetwork.Unmetered else SyncCorePrefetchNetwork.Metered,
        lowPowerMode = powerSave,
        dataSaver = dataSaver,
    )
}
