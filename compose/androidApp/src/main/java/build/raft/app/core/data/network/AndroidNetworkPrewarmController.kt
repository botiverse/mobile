package build.raft.app.core.data.network

import android.content.Context
import build.raft.app.core.data.auth.AndroidAuthApiFactory
import build.raft.app.core.data.auth.androidMMKVAuthKeyValueStore
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.data.RaftNetworkClient
import build.raft.app.model.ServerId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal object AndroidNetworkPrewarmController {
    private const val LOG_TAG = "SlockNetworkPrewarm"
    internal const val MIN_PREWARM_INTERVAL_MILLIS = 2L * 60L * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var prewarmJob: Job? = null
    private var lastAttemptAtMillis: Long? = null

    fun prewarmForegroundConnection(
        context: Context,
        source: String = "unknown"
    ) {
        val appContext = context.applicationContext
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (!shouldStartPrewarm(now, lastAttemptAtMillis, MIN_PREWARM_INTERVAL_MILLIS)) {
                RaftAppLog.d(LOG_TAG, "network_prewarm_skip reason=rate_limited source=$source")
                return
            }
            if (prewarmJob?.isActive == true) {
                RaftAppLog.d(LOG_TAG, "network_prewarm_skip reason=in_flight source=$source")
                return
            }
            lastAttemptAtMillis = now
            prewarmJob =
                scope.launch {
                    try {
                        runPrewarm(appContext, source)
                    } finally {
                        synchronized(lock) {
                            if (prewarmJob === coroutineContext[Job]) {
                                prewarmJob = null
                            }
                        }
                    }
                }
        }
    }

    fun cancel(reason: String = "unknown") {
        val job =
            synchronized(lock) {
                prewarmJob.also { prewarmJob = null }
            }
        job?.cancel()
        RaftAppLog.d(LOG_TAG, "network_prewarm_cancel reason=$reason")
    }

    private suspend fun runPrewarm(
        context: Context,
        source: String
    ) {
        val startedAt = System.currentTimeMillis()
        val sessionStore = KeyValueAuthSessionStore(androidMMKVAuthKeyValueStore(context))
        val session = sessionStore.readSession()
        val accessToken = session?.accessToken?.takeIf { it.isNotBlank() }
        val serverId = session?.currentServerId?.takeIf { it.isNotBlank() }
        if (accessToken == null || serverId == null) {
            RaftAppLog.d(
                LOG_TAG,
                "network_prewarm_skip reason=missing_session source=$source hasToken=${accessToken != null} hasServer=${serverId != null}"
            )
            return
        }

        val baseUrl = AndroidAuthApiFactory.currentBaseUrl(context)
        RaftAppLog.d(LOG_TAG, "network_prewarm_start source=$source path=auth/me")
        try {
            val response =
                executeForegroundPrewarm(
                    networkClient = RealRaftNetworkClientFactory.create(sessionStore, baseUrl = baseUrl),
                    serverId = serverId,
                )
            RaftAppLog.w(
                LOG_TAG,
                "endpoint category=network_prewarm path=auth/me method=GET " +
                    "requestBytes=0 responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} " +
                    "errorBytes=${response.errorBodyText?.encodeToByteArray()?.size ?: 0} " +
                    "code=${response.code} durationMs=${System.currentTimeMillis() - startedAt} " +
                    "result=${if (response.isSuccessful) "success" else "http_or_network_error"}"
            )
            RaftAppLog.d(
                LOG_TAG,
                "network_prewarm_result source=$source path=auth/me code=${response.code} " +
                    "durationMs=${System.currentTimeMillis() - startedAt} success=${response.isSuccessful}"
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            RaftAppLog.w(
                LOG_TAG,
                "network_prewarm_failed source=$source path=auth/me " +
                    "durationMs=${System.currentTimeMillis() - startedAt} reason=${error::class.simpleName.orEmpty()}"
            )
        }
    }

    /**
     * Route foreground connection prewarm through authenticated [RaftNetworkClient.request] rather
     * than raw `requestRawAbsoluteUrl`: when the stored access JWT expired while backgrounded,
     * [build.raft.app.data.RaftNetworkAuthMiddleware] proactively refreshes once via the process
     * single-flight coordinator before touching `GET /api/auth/me` (avoiding guaranteed 401s and
     * allowing coalescing with startup `auth/me` in `RaftAuthMeSingleFlight`).
     */
    internal suspend fun executeForegroundPrewarm(
        networkClient: RaftNetworkClient,
        serverId: String,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Background,
            path = "auth/me",
            serverIdOverride = ServerId(serverId),
        )

    internal fun shouldStartPrewarm(
        nowMillis: Long,
        lastAttemptAtMillis: Long?,
        minIntervalMillis: Long = MIN_PREWARM_INTERVAL_MILLIS
    ): Boolean {
        val lastAttempt = lastAttemptAtMillis ?: return true
        return nowMillis - lastAttempt >= minIntervalMillis
    }
}
