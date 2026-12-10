package build.raft.app.data

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The iOS host's network-available signal (#proj-mobile:#602), the one Android's
 * `AndroidAppScopeRealtimeOwner.onNetworkAvailable` posts: an authoritative `slock.hostNetworkStatus`
 * online event, so the reachability gate stops short-circuiting requests at once, a refresh that failed
 * offline runs again, and pages re-check what they show. Until now iOS never posted it, and a gate
 * opened during a bad spell kept answering the foreground sync with `http_0` for up to 15 s.
 *
 * `RaftIosNetworkPathMonitor` calls it on the main thread (as Android posts it on its main looper), only
 * on an unsatisfied → satisfied edge or a change of the satisfied path's interfaces, debounced; never for
 * every path update. iOS posts no offline event (Android's offline banner source stays Android-only).
 */
fun raftPostIosHostNetworkOnline(source: String) {
    RaftEventBuses.appScope().post(
        eventName = RaftHostNetworkNotifyContract.EventName,
        eventData =
            buildJsonObject {
                put(RaftHostNetworkNotifyContract.KeyStatus, RaftHostNetworkNotifyContract.StatusOnline)
                put(RaftHostNetworkNotifyContract.KeyOnline, true)
                put(RaftHostNetworkNotifyContract.KeySource, source)
            },
        crossProcess = false,
        source = "ios_host",
    )
}

/**
 * The satisfied network path's primary interface changed (Wi-Fi ⇄ cellular, wired; #proj-mobile:#602):
 * the connections pooled on the previous interface are stranded, so every Darwin lane is replaced, as on
 * a return after a long background (running calls finish on their own session). `RaftIosNetworkPathMonitor`
 * calls it debounced, only on an actual change of the primary interface, never on every path update.
 */
fun raftRefreshIosConnectionsForNetworkChange(reason: String) {
    build.raft.app.network.RaftKtorProcessClients.refreshConnectionsIfCreated(reason = reason)
}
