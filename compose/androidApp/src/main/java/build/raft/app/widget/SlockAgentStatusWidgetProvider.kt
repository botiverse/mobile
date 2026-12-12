package build.raft.app.widget

import build.raft.app.core.data.auth.AndroidAuthApiFactory
import build.raft.app.MainActivity
import build.raft.app.R
import build.raft.app.RaftAgentStatusDotKind
import build.raft.app.raftAgentStatusDotKind
import build.raft.app.raftAgentWidgetStatusText
import build.raft.app.resources.StringDesc
import build.raft.app.resources.resolve
import build.raft.app.model.ExternalAgentRuntimeId
import build.raft.app.core.data.auth.androidMMKVAuthKeyValueStore
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.core.data.network.RealRaftNetworkClientFactory
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.AgentProviderLimitWindow
import build.raft.app.model.AgentStatus
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

class SlockAgentStatusWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        val widgetIds = appWidgetIds.copyOf()
        RaftWidgetBroadcastAsync.launch(goAsync()) {
            renderWidgetsFromCache(appContext, appWidgetManager, widgetIds)
            refreshWidgetsOnIo(appContext, appWidgetManager, widgetIds)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        if (appWidgetIds.isEmpty()) return
        val appContext = context.applicationContext
        val deletedIds = appWidgetIds.copyOf()
        RaftWidgetBroadcastAsync.launch(goAsync()) {
            val cache = RaftAgentWidgetCache(appContext)
            val config = RaftWidgetServerConfigStore(appContext)
            deletedIds.forEach { appWidgetId ->
                cache.clear(appWidgetId)
                config.clear(appWidgetId)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val appContext = context.applicationContext
            val requestedId =
                intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            RaftWidgetBroadcastAsync.launch(goAsync()) {
                val appWidgetManager = AppWidgetManager.getInstance(appContext)
                val appWidgetIds =
                    resolveWidgetIds(
                        requestedId = requestedId,
                        context = appContext,
                        appWidgetManager = appWidgetManager,
                        providerClass = SlockAgentStatusWidgetProvider::class.java
                    )
                if (appWidgetIds.isEmpty()) return@launch
                renderWidgetsFromCache(appContext, appWidgetManager, appWidgetIds, refreshing = true)
                refreshWidgetsOnIo(appContext, appWidgetManager, appWidgetIds)
            }
        }
    }

    companion object {
        private const val ACTION_REFRESH = "build.raft.app.widget.ACTION_REFRESH_AGENT_STATUS_WIDGET"
        private const val TAG = "SlockAgentWidget"
        private const val MAX_AGENT_ROWS = 3
        private const val PLACEHOLDER_AVATAR_LABEL = "A"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun refreshWidget(context: Context, appWidgetId: Int) {
            val appContext = context.applicationContext
            val appWidgetIds = intArrayOf(appWidgetId)
            scope.launch {
                val appWidgetManager = AppWidgetManager.getInstance(appContext)
                renderWidgetsFromCache(appContext, appWidgetManager, appWidgetIds, refreshing = true)
                refreshWidgetsOnIo(appContext, appWidgetManager, appWidgetIds)
            }
        }

        fun refreshAllWidgets(context: Context) {
            val appContext = context.applicationContext
            scope.launch {
                if (!RaftProcessForegroundGate.foreground.value) return@launch
                val appWidgetManager = AppWidgetManager.getInstance(appContext)
                val appWidgetIds =
                    appWidgetManager.getAppWidgetIds(
                        ComponentName(appContext, SlockAgentStatusWidgetProvider::class.java)
                    )
                if (appWidgetIds.isEmpty()) return@launch
                refreshWidgetsOnIo(appContext, appWidgetManager, appWidgetIds, requireForeground = true)
            }
        }

        private suspend fun refreshWidgetsOnIo(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
            requireForeground: Boolean = false,
        ) {
            val cache = RaftAgentWidgetCache(context)
            appWidgetIds.forEach { appWidgetId ->
                if (requireForeground && !RaftProcessForegroundGate.foreground.value) return
                val state = loadWidgetState(context, appWidgetId, cache.read(appWidgetId))
                if (requireForeground && !RaftProcessForegroundGate.foreground.value) return
                cache.write(appWidgetId, state)
                val views = buildRemoteViews(context, appWidgetId, state)
                appWidgetManager.updateAppWidget(appWidgetId, views)
            }
        }

        private suspend fun loadWidgetState(
            context: Context,
            appWidgetId: Int,
            previous: RaftAgentWidgetState
        ): RaftAgentWidgetState {
            val storedSessionStore = KeyValueAuthSessionStore(androidMMKVAuthKeyValueStore(context))
            val session = storedSessionStore.readSession()
                ?: return RaftAgentWidgetState(placeholder = RaftAgentWidgetPlaceholder.SignedOut)
            val selectedServer = RaftWidgetServerConfigStore(context).resolveServer(appWidgetId, session)
                ?: return previous.asStale(RaftWidgetStaleReason.ChooseServer)
            val scopedSession = session.copy(
                selectedServerId = selectedServer.id,
                selectedServerSlug = selectedServer.slug
            )
            val sessionStore = InMemoryRaftAuthSessionStore(scopedSession)
            val networkClient =
                RealRaftNetworkClientFactory.create(sessionStore, baseUrl = AndroidAuthApiFactory.currentBaseUrl(context))
            val response =
                runCatching {
                    networkClient.request(DataRequestPriority.Visible, path = "agents")
                }.getOrElse { throwable ->
                    RaftAppLog.w(TAG, "agent refresh failed: ${throwable.javaClass.simpleName}")
                    return previous.asStale(RaftWidgetStaleReason.CouldNotRefresh)
                }
            if (!response.isSuccessful) {
                return previous.asStale(RaftWidgetStaleReason.Code("http_${response.code}"))
            }
            val viewerIsGuest = selectedServer.role?.trim()?.equals("guest", ignoreCase = true) == true
            val agents =
                runCatching { response.bodyText?.toAgentWidgetSummaries(viewerIsGuest = viewerIsGuest).orEmpty() }
                    .getOrElse { return previous.asStale(RaftWidgetStaleReason.Code("agents_contract")) }
            val rows = agents
                .filter { it.hasSignal }
                .sortedWith(
                    compareByDescending<AgentWidgetSummary> { it.sortKey }
                        .thenBy { it.name.lowercase() }
                )
                .take(MAX_AGENT_ROWS)
                .map { it.toWidgetRow(context) }
            if (rows.isEmpty()) {
                return RaftAgentWidgetState(
                    placeholder = RaftAgentWidgetPlaceholder.NoAgents,
                    lastUpdatedAtMillis = System.currentTimeMillis()
                )
            }
            return RaftAgentWidgetState(
                rows = rows,
                lastUpdatedAtMillis = System.currentTimeMillis()
            )
        }

        internal data class AgentWidgetSummary(
            val id: String,
            val name: String,
            /** The app's status words for this row, resolved in the app language when drawn. */
            val detail: StringDesc,
            /** The row says something beyond "Offline": a status, a hold, a runtime or a description. */
            val hasDetail: Boolean,
            val status: AgentStatus?,
            /** The agent list's `blockedReason`: a held agent's light is orange, as in the app. */
            val blockedReason: String?,
            /** The agent's runtime id (`runtime`), so `runtime_retired` clears after switching. */
            val runtime: String? = null,
            /** The wire value the status came from (`activity ?: status`), for the app's dot mapping. */
            val statusWireValue: String?,
            /** Parsed delivery hold from `GET /agents`, for dot parity with the app. */
            val deliveryHold: AgentDeliveryHold? = null,
            /** Positive count of running Workers on its current Computer (`runningWorkers`, #16819). */
            val runningWorkers: Int? = null,
            val external: Boolean,
            val lastSeenAt: String?,
            val avatarWireValue: String?,
            val latestAt: String?,
            val sourceIndex: Int
        ) {
            val hasSignal: Boolean
                get() = status != null || hasDetail

            val sortKey: String
                get() =
                    listOf(
                        latestAt.orEmpty(),
                        status.rank().toString().padStart(3, '0'),
                        (Int.MAX_VALUE - sourceIndex).toString().padStart(10, '0')
                    ).joinToString("|")
        }

        internal fun parseAgentWidgetSummaries(
            bodyText: String,
            nowEpochMillis: Long = System.currentTimeMillis(),
            viewerIsGuest: Boolean = false,
        ): List<AgentWidgetSummary> = bodyText.toAgentWidgetSummaries(nowEpochMillis, viewerIsGuest = viewerIsGuest)

        internal fun String.toAgentWidgetSummaries(
            nowEpochMillis: Long = System.currentTimeMillis(),
            viewerIsGuest: Boolean = false,
        ): List<AgentWidgetSummary> {
            val array = toAgentWidgetArray() ?: return emptyList()
            return buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val name =
                        item.optString("displayName").takeIf { it.isNotBlank() }
                            ?: item.optString("name").takeIf { it.isNotBlank() }
                            ?: id
                    val activityDetail = item.optString("activityDetail").takeIf { it.isNotBlank() }
                    val activityDetailKind = item.optString("activityDetailKind").takeIf { it.isNotBlank() && it != "null" }?.trim()
                    val activity = item.optString("activity").takeIf { it.isNotBlank() }
                    val statusValue = item.optString("status").takeIf { it.isNotBlank() }
                    val status = AgentStatus.fromWireValue(activity ?: statusValue)
                    val runtime =
                        item.optString("runtime").takeIf { it.isNotBlank() }
                            ?: item.optJSONObject("runtimeProfile")
                                ?.optJSONObject("current")
                                ?.optString("runtime")
                                ?.takeIf { it.isNotBlank() }
                    val description = item.optString("description").takeIf { it.isNotBlank() }
                    val blockedReason = item.optString("blockedReason").takeIf { it.isNotBlank() && it != "null" }
                    val external = runtime == ExternalAgentRuntimeId || item.optBoolean("external", false)
                    val paused = item.optString("assistantPausedAt").takeIf { it.isNotBlank() && it != "null" } != null
                    val appBot = item.optString("managedByAppInstallId").takeIf { it.isNotBlank() && it != "null" } != null
                    val deliveryHold = item.optDeliveryHoldOrNull()
                    val hasActiveDeliveryHold =
                        deliveryHold.isActiveDeliveryHold(
                            status = status,
                            nowEpochMillis = nowEpochMillis,
                            external = external,
                            blocked = blockedReason != null,
                            appBot = appBot,
                        )
                    val hasCredentialHold = item.optCredentialHoldOrNull(activityDetailKind) != null
                    // Web displayRunningWorkers (slock #18895): a refused Raft credential hides Workers too.
                    val hasRaftCredentialHold = item.hasRaftCredentialHold(activityDetailKind)
                    val readinessState = item.optJSONObject("readiness")?.optString("state")?.trim()?.lowercase()
                    val holdingReadiness = readinessState == "blocked" || readinessState == "waiting" || readinessState == "offline"
                    val rawRunningWorkers =
                        if (paused || appBot || hasActiveDeliveryHold || hasCredentialHold || hasRaftCredentialHold || holdingReadiness) {
                            null
                        } else {
                            item.optRunningWorkersCountOrNull()
                        }
                    val runningWorkers =
                        if (rawRunningWorkers != null && viewerIsGuest) 1 else rawRunningWorkers
                    // The app's words (raft-design patterns/status.md): "Working…", "Computer update
                    // required", the daemon's detail while it works; an unknown status says Offline,
                    // as the gray light does (was "Online", which also made every agent count as live).
                    val detail =
                        raftAgentWidgetStatusText(
                            statusWireValue = activity ?: statusValue,
                            activityDetail = activityDetail,
                            blockedReason = blockedReason,
                            external = external,
                            runtime = runtime,
                            description = description,
                            runningWorkers = runningWorkers,
                            runningWorkersPresenceOnly = runningWorkers != null && viewerIsGuest,
                        )
                    val latestAt =
                        item.optString("updatedAt").takeIf { it.isNotBlank() }
                            ?: item.optString("activityAt").takeIf { it.isNotBlank() }
                            ?: item.optString("lastActivityAt").takeIf { it.isNotBlank() }
                            ?: item.optString("lastSeenAt").takeIf { it.isNotBlank() }
                            ?: item.optString("createdAt").takeIf { it.isNotBlank() }
                    add(
                        AgentWidgetSummary(
                            id = id,
                            name = name,
                            detail = detail,
                            hasDetail = blockedReason != null || runtime != null || description != null || runningWorkers != null,
                            status = status,
                            blockedReason = blockedReason,
                            runtime = runtime,
                            statusWireValue = activity ?: statusValue,
                            deliveryHold = deliveryHold,
                            runningWorkers = runningWorkers,
                            external = external,
                            lastSeenAt = item.optString("lastSeenAt").takeIf { it.isNotBlank() },
                            avatarWireValue = item.optString("avatarUrl").takeIf { it.isNotBlank() }
                                ?: "pixel:robot",
                            latestAt = latestAt,
                            sourceIndex = index
                        )
                    )
                }
            }
        }

        private const val DELIVERY_HOLD_MODEL_MAX_LENGTH = 64

        private fun JSONObject.optDeliveryHoldOrNull(): AgentDeliveryHold? {
            val obj = optJSONObject("deliveryHold") ?: return null
            val reason = AgentDeliveryHoldReason.fromWireValue(obj.opt("reason") as? String) ?: return null
            val since = obj.optFiniteNonNegativeLongOrNull("since") ?: return null
            val rawDetail = obj.opt("detail") as? String
            return when (reason) {
                AgentDeliveryHoldReason.CredentialInvalid ->
                    AgentDeliveryHold(
                        reason = AgentDeliveryHoldReason.CredentialInvalid,
                        credentialDetail = AgentCredentialHoldReason.fromWireValue(rawDetail),
                        since = since,
                    )
                AgentDeliveryHoldReason.ProviderLimit -> {
                    val rawModel = (obj.opt("model") as? String)?.trim()
                    val rawWindow = obj.opt("window") as? String
                    AgentDeliveryHold(
                        reason = AgentDeliveryHoldReason.ProviderLimit,
                        providerLimitDetail = AgentProviderLimitHoldKind.fromWireValue(rawDetail),
                        untilMs = obj.optFiniteNonNegativeLongOrNull("untilMs"),
                        since = since,
                        model = rawModel?.takeIf { it.isNotEmpty() && it.length <= DELIVERY_HOLD_MODEL_MAX_LENGTH },
                        window = AgentProviderLimitWindow.fromWireValue(rawWindow),
                        resetsAtMs = obj.optFiniteNonNegativeLongOrNull("resetsAtMs"),
                    )
                }
            }
        }

        private fun AgentDeliveryHold?.isActiveDeliveryHold(
            status: AgentStatus?,
            @Suppress("UNUSED_PARAMETER") nowEpochMillis: Long,
            external: Boolean,
            blocked: Boolean,
            appBot: Boolean,
        ): Boolean {
            if (this == null || appBot || external || blocked) return false
            if (status == null || status == AgentStatus.Offline || status == AgentStatus.Disconnected) return false
            // slock #18636: no client-side provider_limit expiry; the server's hold record decides release.
            return true
        }

        private fun JSONObject.optCredentialHoldOrNull(activityDetailKind: String?): AgentCredentialHoldReason? {
            if (activityDetailKind != "idle") return null
            val obj = optJSONObject("credentialHold") ?: return null
            return AgentCredentialHoldReason.fromWireValue(obj.opt("reason") as? String)
        }

        private fun JSONObject.hasRaftCredentialHold(activityDetailKind: String?): Boolean {
            if (activityDetailKind != "idle") return false
            return optJSONObject("raftCredentialHold")?.opt("reason") == "raft_credential_refused"
        }

        private fun JSONObject.optFiniteNonNegativeLongOrNull(key: String): Long? {
            val raw = opt(key) as? Number ?: return null
            if (raw is Long) return raw.takeIf { it >= 0L }
            if (raw is Int) return raw.toLong().takeIf { it >= 0L }
            val asDouble = raw.toDouble()
            if (!asDouble.isFinite() || asDouble < 0.0) return null
            return asDouble.toLong()
        }

        private fun JSONObject.optRunningWorkersCountOrNull(): Int? {
            val raw = opt("runningWorkers") as? Number ?: return null
            val asDouble = raw.toDouble()
            if (!asDouble.isFinite() || asDouble < 1.0 || asDouble > Int.MAX_VALUE.toDouble()) return null
            if (kotlin.math.truncate(asDouble) != asDouble) return null
            return asDouble.toInt()
        }

        private fun String.toAgentWidgetArray(): JSONArray? =
            runCatching { JSONArray(this) }.getOrNull()
                ?: runCatching {
                    val root = JSONObject(this)
                    root.optJSONArray("agents")
                        ?: root.optJSONArray("items")
                        ?: root.optJSONArray("results")
                        ?: root.optJSONArray("data")
                        ?: root.optJSONObject("data")?.optJSONArray("agents")
                        ?: root.optJSONObject("data")?.optJSONArray("items")
                        ?: root.optJSONObject("data")?.optJSONArray("results")
                }.getOrNull()

        private fun AgentStatus?.rank(): Int =
            when (this) {
                AgentStatus.Working -> 50
                AgentStatus.Thinking -> 45
                AgentStatus.Online -> 40
                AgentStatus.Idle -> 30
                AgentStatus.Error -> 20
                AgentStatus.Disconnected -> 10
                AgentStatus.Offline, null -> 0
            }

        private suspend fun AgentWidgetSummary.toWidgetRow(context: Context): RaftAgentWidgetRow {
            // The app's dot mapping, so the widget never shows a colour the app would not.
            val tone =
                when (raftAgentStatusDotKind(
                        statusWireValue,
                        external = external,
                        lastSeenAt = lastSeenAt,
                        nowEpochMillis = System.currentTimeMillis(),
                        blockedReason = blockedReason,
                        deliveryHold = deliveryHold,
                        runningWorkers = runningWorkers,
                        runtime = runtime,
                    )) {
                    RaftAgentStatusDotKind.Lime -> RaftAgentWidgetTone.Active
                    RaftAgentStatusDotKind.Yellow -> RaftAgentWidgetTone.Working
                    RaftAgentStatusDotKind.Cyan -> RaftAgentWidgetTone.External
                    RaftAgentStatusDotKind.Orange -> RaftAgentWidgetTone.Error
                    RaftAgentStatusDotKind.Gray -> RaftAgentWidgetTone.Offline
                }
            return RaftAgentWidgetRow(
                name = name,
                detail = detail.resolve(),
                avatarLabel = name.take(1).uppercase().ifBlank { "A" },
                statusTone = tone,
                avatarImagePath = avatarWireValue?.let { context.cacheRaftWidgetAvatarPath(it) }
            )
        }

        private fun renderWidgetsFromCache(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
            refreshing: Boolean = false
        ) {
            val cache = RaftAgentWidgetCache(context)
            appWidgetIds.forEach { widgetId ->
                appWidgetManager.updateAppWidget(
                    widgetId,
                    buildRemoteViews(context, widgetId, cache.read(widgetId, refreshing = refreshing))
                )
            }
        }

        private fun buildRemoteViews(context: Context, appWidgetId: Int, state: RaftAgentWidgetState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.raft_agent_status_widget)
            views.setOnClickPendingIntent(R.id.raft_agent_widget_root, launchAppIntent(context))
            views.setOnClickPendingIntent(R.id.raft_agent_widget_refresh, refreshIntent(context, appWidgetId))
            views.setTextViewText(R.id.raft_agent_widget_title, context.getString(R.string.raft_agent_widget_title))
            views.setTextViewText(R.id.raft_agent_widget_refresh, raftWidgetRefreshText(state.refreshing).resolve(context))
            views.setTextViewText(
                R.id.raft_agent_widget_updated,
                state.updatedText {
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.lastUpdatedAtMillis))
                }.resolve(context)
            )
            bindAgentRows(context, views, state)
            return views
        }

        private fun bindAgentRows(context: Context, views: RemoteViews, state: RaftAgentWidgetState) {
            val rows = state.rows.ifEmpty {
                listOf(
                    RaftAgentWidgetRow(
                        name = state.placeholderName().resolve(context),
                        detail = state.placeholderDetail().resolve(context),
                        avatarLabel = PLACEHOLDER_AVATAR_LABEL,
                        statusTone = RaftAgentWidgetTone.Offline
                    )
                )
            }
            val rowIds =
                intArrayOf(
                    R.id.raft_agent_widget_row_1,
                    R.id.raft_agent_widget_row_2,
                    R.id.raft_agent_widget_row_3
                )
            val avatarTextIds =
                intArrayOf(
                    R.id.raft_agent_widget_row_1_avatar,
                    R.id.raft_agent_widget_row_2_avatar,
                    R.id.raft_agent_widget_row_3_avatar
                )
            val avatarImageIds =
                intArrayOf(
                    R.id.raft_agent_widget_row_1_avatar_image,
                    R.id.raft_agent_widget_row_2_avatar_image,
                    R.id.raft_agent_widget_row_3_avatar_image
                )
            val dotIds =
                intArrayOf(
                    R.id.raft_agent_widget_row_1_status_dot,
                    R.id.raft_agent_widget_row_2_status_dot,
                    R.id.raft_agent_widget_row_3_status_dot
                )
            val detailIds =
                intArrayOf(
                    R.id.raft_agent_widget_row_1_detail,
                    R.id.raft_agent_widget_row_2_detail,
                    R.id.raft_agent_widget_row_3_detail
                )
            rowIds.indices.forEach { index ->
                val row = rows.getOrNull(index)
                views.setViewVisibility(rowIds[index], if (row == null) View.GONE else View.VISIBLE)
                if (row != null) {
                    val bitmap = row.avatarImagePath?.let { path -> runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }
                    if (bitmap != null) {
                        views.setViewVisibility(avatarImageIds[index], View.VISIBLE)
                        views.setViewVisibility(avatarTextIds[index], View.GONE)
                        views.setImageViewBitmap(avatarImageIds[index], bitmap)
                    } else {
                        views.setViewVisibility(avatarImageIds[index], View.GONE)
                        views.setViewVisibility(avatarTextIds[index], View.VISIBLE)
                        views.setTextViewText(avatarTextIds[index], row.avatarLabel.take(2).uppercase())
                    }
                    views.setInt(dotIds[index], "setBackgroundResource", row.statusTone.drawableRes)
                    views.setTextViewText(detailIds[index], "${row.name} · ${row.detail}")
                }
            }
        }

        private val RaftAgentWidgetTone.drawableRes: Int
            get() =
                when (this) {
                    RaftAgentWidgetTone.Active,
                    RaftAgentWidgetTone.Idle -> R.drawable.raft_widget_status_dot_active
                    RaftAgentWidgetTone.Working -> R.drawable.raft_widget_status_dot_working
                    RaftAgentWidgetTone.External -> R.drawable.raft_widget_status_dot_external
                    RaftAgentWidgetTone.Error -> R.drawable.raft_widget_status_dot_error
                    RaftAgentWidgetTone.Offline -> R.drawable.raft_widget_status_dot_offline
                }

        private fun launchAppIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
            return PendingIntent.getActivity(
                context,
                10,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun refreshIntent(context: Context, appWidgetId: Int): PendingIntent {
            val intent = Intent(context, SlockAgentStatusWidgetProvider::class.java)
                .setAction(ACTION_REFRESH)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            return PendingIntent.getBroadcast(
                context,
                2_000 + appWidgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun resolveWidgetIds(
            requestedId: Int,
            context: Context,
            appWidgetManager: AppWidgetManager,
            providerClass: Class<out AppWidgetProvider>
        ): IntArray =
            if (requestedId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                intArrayOf(requestedId)
            } else {
                appWidgetManager.getAppWidgetIds(ComponentName(context, providerClass))
            }
    }
}
