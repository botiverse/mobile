package build.raft.realtime.socket

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * WebSocket pings every [RAFT_REALTIME_PING_INTERVAL_SECONDS] fail a half-open socket (a silent
 * Wi-Fi/cellular NAT drop) in about 15-30 s, so the client reconnects instead of waiting for the
 * Engine.IO ping timeout. Reads are left to the ping: a quiet socket is healthy while pongs arrive.
 * Same values as the OkHttp client under the removed socket.io-client-java.
 */
internal const val RAFT_REALTIME_PING_INTERVAL_SECONDS = 15L
internal const val RAFT_REALTIME_CONNECT_TIMEOUT_SECONDS = 10L

/**
 * [IOException] carrier for a refused WebSocket upgrade (`503 Slock-Reason: server_busy` /
 * `server_draining` + `Retry-After`) so OkHttp's `RealCall.AsyncCall` forwards it cleanly through
 * `WebSocketListener.onFailure` into Ktor instead of treating it as an uncaught non-IO crash.
 * [RaftSocketIoClient] recovers [rejection] via [findWebSocketUpgradeRejection].
 */
internal class RaftWebSocketUpgradeRejectedIOException(
    val rejection: RaftWebSocketUpgradeRejectedException,
) : IOException(rejection.message, rejection)

actual fun createRaftRealtimeHttpClient(retryOnConnectionFailure: Boolean): HttpClient =
    HttpClient(OkHttp) {
        engine {
            config {
                pingInterval(RAFT_REALTIME_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
                connectTimeout(RAFT_REALTIME_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                readTimeout(0L, TimeUnit.MILLISECONDS)
                writeTimeout(20L, TimeUnit.SECONDS)
                retryOnConnectionFailure(retryOnConnectionFailure)
                addInterceptor { chain ->
                    val request = chain.request()
                    val response = chain.proceed(request)
                    if (
                        response.code == RaftWebSocketUpgradeRejectedException.HTTP_SERVICE_UNAVAILABLE &&
                        request.header("Upgrade").equals("websocket", ignoreCase = true)
                    ) {
                        val reason =
                            response.header(RaftWebSocketUpgradeRejectedException.SLOCK_REASON_HEADER)
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                        val retryAfterMillis =
                            parseSocketRetryAfterMillis(
                                response.header(RaftWebSocketUpgradeRejectedException.RETRY_AFTER_HEADER),
                            )
                        response.close()
                        throw RaftWebSocketUpgradeRejectedIOException(
                            RaftWebSocketUpgradeRejectedException(
                                statusCode = response.code,
                                slockReason = reason,
                                retryAfterMillis = retryAfterMillis,
                            ),
                        )
                    }
                    response
                }
            }
        }
        install(WebSockets)
    }
