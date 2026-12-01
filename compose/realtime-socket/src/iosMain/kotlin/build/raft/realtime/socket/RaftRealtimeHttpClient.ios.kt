package build.raft.realtime.socket

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.plugins.websocket.WebSockets

@Suppress("UNUSED_PARAMETER")
actual fun createRaftRealtimeHttpClient(retryOnConnectionFailure: Boolean): HttpClient =
    HttpClient(Darwin) {
        install(WebSockets)
    }
