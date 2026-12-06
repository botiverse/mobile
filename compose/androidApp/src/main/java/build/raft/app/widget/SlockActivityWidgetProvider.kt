package build.raft.app.widget

import build.raft.app.markdown.markdownToPreviewText
import build.raft.app.core.data.auth.AndroidAuthApiFactory
import build.raft.app.MainActivity
import build.raft.app.R
import build.raft.app.core.data.auth.androidMMKVAuthKeyValueStore
import build.raft.app.core.data.auth.androidMMKVActivityUnreadKeyValueStore
import build.raft.app.core.data.auth.androidMMKVApiEnvironmentKeyValueStore
import build.raft.app.core.data.diagnostics.RaftAppLog
import build.raft.app.core.data.network.RealRaftNetworkClientFactory
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.HomeConversationRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InboxFilter
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.KeyValueAuthSessionStore
import build.raft.app.data.ProcessActivityUnreadProjectionCache
import build.raft.app.data.RaftProcessForegroundGate
import build.raft.app.data.RealChannelRepository
import build.raft.app.data.RealInboxRepository
import build.raft.app.data.RealMemberRepository
import build.raft.app.data.RealSavedRepository
import build.raft.app.data.SharedApiEnvironmentStore
import build.raft.app.data.toConversationSummary
import build.raft.app.model.ConversationKind
import build.raft.app.model.ConversationSummary
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.avatarWireValueForRenderedAvatar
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

class SlockActivityWidgetProvider : AppWidgetProvider() {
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
            val cache = RaftWidgetCache(appContext)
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
                        providerClass = SlockActivityWidgetProvider::class.java
                    )
                if (appWidgetIds.isEmpty()) return@launch
                renderWidgetsFromCache(appContext, appWidgetManager, appWidgetIds, refreshing = true)
                refreshWidgetsOnIo(appContext, appWidgetManager, appWidgetIds)
            }
        }
    }

    companion object {
        private const val ACTION_REFRESH = "build.raft.app.widget.ACTION_REFRESH_STATUS_WIDGET"
        private const val TAG = "SlockStatusWidget"
        private const val MAX_HOME_ROWS = 3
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
                        ComponentName(appContext, SlockActivityWidgetProvider::class.java)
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
            val cache = RaftWidgetCache(context)
            appWidgetIds.forEach { appWidgetId ->
                if (requireForeground && !RaftProcessForegroundGate.foreground.value) return
                val state = loadWidgetState(context, appWidgetId, cache.read(appWidgetId), requireForeground)
                if (requireForeground && !RaftProcessForegroundGate.foreground.value) return
                cache.write(appWidgetId, state)
                val views = buildRemoteViews(context, appWidgetId, state)
                appWidgetManager.updateAppWidget(appWidgetId, views)
            }
        }

        private suspend fun loadWidgetState(
            context: Context,
            appWidgetId: Int,
            previous: RaftWidgetState,
            requireForeground: Boolean = false,
        ): RaftWidgetState {
            val storedSessionStore = KeyValueAuthSessionStore(androidMMKVAuthKeyValueStore(context))
            val session = storedSessionStore.readSession()
                ?: return RaftWidgetState.SignedOut
            val selectedServer = RaftWidgetServerConfigStore(context).resolveServer(appWidgetId, session)
                ?: return RaftWidgetState.Error(
                    kind = RaftWidgetErrorKind.ChooseServer,
                    lastUpdatedAtMillis = previous.lastUpdatedAtMillis
                )
            val scopedSession = session.copy(
                selectedServerId = selectedServer.id,
                selectedServerSlug = selectedServer.slug
            )
            val persistedActivityUnread =
                ProcessActivityUnreadProjectionCache(androidMMKVActivityUnreadKeyValueStore(context)).read(
                    environmentId =
                        SharedApiEnvironmentStore(androidMMKVApiEnvironmentKeyValueStore(context))
                            .current()
                            .apiBaseUrl,
                    accountId = session.user.id,
                    serverId = selectedServer.id
                )
            val sessionStore = InMemoryRaftAuthSessionStore(scopedSession)
            val serverId = ServerId(selectedServer.id)
            val networkClient =
                RealRaftNetworkClientFactory.create(sessionStore, baseUrl = AndroidAuthApiFactory.currentBaseUrl(context))
            suspend fun fetchHome(): DataResult<HomeSnapshot>? =
                runCatching { RealChannelRepository(sessionStore, networkClient).getHome(serverId) }
                    .onFailure { throwable -> RaftAppLog.w(TAG, "home refresh failed: ${throwable.javaClass.simpleName}") }
                    .getOrNull()
            var homeResult = fetchHome() ?: return previous.asStale(RaftWidgetStaleReason.CouldNotRefresh)
            var attempt = 1
            while (attempt < WIDGET_HOME_ATTEMPTS) {
                if (requireForeground && !RaftProcessForegroundGate.foreground.value) break
                val errorCode = (homeResult as? DataResult.Error)?.error?.code ?: break
                if (!isWidgetTransientCancel(errorCode)) break
                // The first refresh after the configure screen closes races the app's background edge, which
                // retires in-flight reads (status 0, "lifecycle_retired"); a read is safe to repeat.
                RaftAppLog.d(TAG, "home refresh cancelled code=$errorCode attempt=$attempt; retrying")
                delay(WIDGET_HOME_RETRY_DELAY_MS)
                if (requireForeground && !RaftProcessForegroundGate.foreground.value) break
                attempt++
                homeResult = fetchHome() ?: return previous.asStale(RaftWidgetStaleReason.CouldNotRefresh)
            }
            val home = when (homeResult) {
                is DataResult.Content -> homeResult.data
                is DataResult.Empty -> return previous.asStale(RaftWidgetStaleReason.NoConversations)
                is DataResult.Error -> return previous.asStale(RaftWidgetStaleReason.Code(homeResult.error.code))
                is DataResult.NoPermission -> return previous.asStale(RaftWidgetStaleReason.Code(homeResult.blocker.code))
            }
            val inboxUnread =
                when (val result = runCatching {
                    RealInboxRepository(sessionStore, networkClient).loadInitial(serverId, InboxFilter.All, limit = 1)
                }.getOrNull()) {
                    is DataResult.Content -> result.data.totalUnreadCount
                    is DataResult.Empty -> 0
                    else -> persistedActivityUnread?.totalUnreadCount ?: previous.activityUnreadCount
                }
            val savedCount =
                when (val result = runCatching {
                    RealSavedRepository(sessionStore, networkClient).loadInitial(serverId, limit = 1)
                }.getOrNull()) {
                    is DataResult.Content -> result.data.totalCount
                    is DataResult.Empty -> 0
                    else -> previous.savedCount
                }
            val memberProfiles =
                when (val result = runCatching {
                    RealMemberRepository(sessionStore, networkClient).getMembers(DataRequestPriority.Visible, serverId)
                }.getOrNull()) {
                    is DataResult.Content -> result.data.members
                    else -> emptyList()
                }
            val membersById = memberProfiles.associateBy { it.id.value }
            return RaftWidgetState.Content(
                serverName = home.server.name,
                unreadCount = home.unreadTotal,
                activityUnreadCount = inboxUnread,
                savedCount = savedCount,
                rows = home.toWidgetRows(context, membersById),
                lastUpdatedAtMillis = System.currentTimeMillis(),
                staleReason = null
            )
        }

        private fun renderWidgetsFromCache(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray,
            refreshing: Boolean = false
        ) {
            val cache = RaftWidgetCache(context)
            appWidgetIds.forEach { widgetId ->
                appWidgetManager.updateAppWidget(
                    widgetId,
                    buildRemoteViews(context, widgetId, cache.read(widgetId, refreshing = refreshing))
                )
            }
        }

        private fun buildRemoteViews(context: Context, appWidgetId: Int, state: RaftWidgetState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.raft_activity_widget)
            views.setOnClickPendingIntent(R.id.raft_widget_root, launchAppIntent(context))
            views.setOnClickPendingIntent(R.id.raft_widget_refresh, refreshIntent(context, appWidgetId))
            views.setTextViewText(R.id.raft_widget_title, state.titleText().resolve(context))
            views.setTextViewText(R.id.raft_widget_detail, state.detailText().resolve(context))
            views.setTextViewText(
                R.id.raft_widget_updated,
                state.updatedText { state.lastUpdatedAtMillis.widgetTimeLabel() }.resolve(context)
            )
            views.setTextViewText(R.id.raft_widget_refresh, raftWidgetRefreshText(state.refreshing).resolve(context))
            val showStats = state is RaftWidgetState.Content
            views.setViewVisibility(R.id.raft_widget_stats, if (showStats) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.raft_widget_rows, if (showStats) View.VISIBLE else View.GONE)
            if (state is RaftWidgetState.Content) {
                views.setTextViewText(R.id.raft_widget_activity_value, state.activityUnreadCount.displayCount())
                views.setTextViewText(R.id.raft_widget_saved_value, state.savedCount.displayCount())
                bindHomeRows(views, state.rows)
            }
            return views
        }

        private fun bindHomeRows(views: RemoteViews, rows: List<RaftWidgetHomeRow>) {
            val rowIds =
                intArrayOf(
                    R.id.raft_widget_row_1,
                    R.id.raft_widget_row_2,
                    R.id.raft_widget_row_3
                )
            val avatarTextIds =
                intArrayOf(
                    R.id.raft_widget_row_1_avatar,
                    R.id.raft_widget_row_2_avatar,
                    R.id.raft_widget_row_3_avatar
                )
            val avatarImageIds =
                intArrayOf(
                    R.id.raft_widget_row_1_avatar_image,
                    R.id.raft_widget_row_2_avatar_image,
                    R.id.raft_widget_row_3_avatar_image
                )
            val titleIds =
                intArrayOf(
                    R.id.raft_widget_row_1_title,
                    R.id.raft_widget_row_2_title,
                    R.id.raft_widget_row_3_title
                )
            val detailIds =
                intArrayOf(
                    R.id.raft_widget_row_1_detail,
                    R.id.raft_widget_row_2_detail,
                    R.id.raft_widget_row_3_detail
                )
            val countIds =
                intArrayOf(
                    R.id.raft_widget_row_1_count,
                    R.id.raft_widget_row_2_count,
                    R.id.raft_widget_row_3_count
                )
            rowIds.indices.forEach { index ->
                val row = rows.getOrNull(index)
                views.setViewVisibility(rowIds[index], if (row == null) View.GONE else View.VISIBLE)
                if (row != null) {
                    views.setTextViewText(titleIds[index], row.title)
                    views.setTextViewText(detailIds[index], row.detail)
                    views.setTextViewText(countIds[index], row.unreadCount.displayCount())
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
                }
            }
        }

        private fun launchAppIntent(context: Context): PendingIntent {
            val intent = Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
            return PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun refreshIntent(context: Context, appWidgetId: Int): PendingIntent {
            val intent = Intent(context, SlockActivityWidgetProvider::class.java)
                .setAction(ACTION_REFRESH)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            return PendingIntent.getBroadcast(
                context,
                1_000 + appWidgetId,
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

        private fun Int.displayCount(): String =
            if (this > 99) "99+" else this.coerceAtLeast(0).toString()

        private suspend fun build.raft.app.data.HomeSnapshot.toWidgetRows(
            context: Context,
            membersById: Map<String, MemberProfile>
        ): List<RaftWidgetHomeRow> =
            (channels + directMessages)
                .filter { it.unreadCount > 0 || it.mentionCount > 0 }
                .sortedWith(
                    compareByDescending<HomeConversationRow> { it.mentionCount }
                        .thenByDescending { it.unreadCount }
                        .thenBy { it.name.lowercase() }
                )
                .take(MAX_HOME_ROWS)
                .map { conversation ->
                    conversation.toConversationSummary().toWidgetRow(
                        context = context,
                        member = conversation.presenceMemberId?.value?.let(membersById::get)
                    )
                }

        private suspend fun ConversationSummary.toWidgetRow(context: Context, member: MemberProfile?): RaftWidgetHomeRow {
            // Resolved now, like the agent widget's status words: the row is cached as text.
            val title = raftWidgetRowTitle(name).resolve(context)
            val detail =
                raftWidgetRowDetail(
                    preview = lastMessagePreview?.let(::markdownToPreviewText),
                    senderName = lastMessageSenderName,
                    // A thread's subtitle is its root message's Markdown.
                    subtitle = subtitle?.let { if (kind == ConversationKind.Thread) markdownToPreviewText(it) else it },
                    kind = kind
                ).resolve(context)
            val avatarWireValue = member?.avatarWireValueForRenderedAvatar()
            val imagePath = avatarWireValue?.let { context.cacheRaftWidgetAvatarPath(it) }
            return RaftWidgetHomeRow(
                title = title,
                detail = detail,
                avatarLabel =
                    member?.avatarLabel?.takeIf { it.isNotBlank() }
                        ?: if (kind == ConversationKind.DirectMessage) title.take(1).uppercase() else "#",
                unreadCount = maxOf(unreadCount, mentionCount),
                avatarImagePath = imagePath
            )
        }

        private fun Long.widgetTimeLabel(): String =
            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(this))
    }
}

private const val WIDGET_HOME_ATTEMPTS = 3
private const val WIDGET_HOME_RETRY_DELAY_MS = 1_000L

/** A transport cancellation (HTTP status 0, e.g. "home_http_0") rather than a server answer. */
internal fun isWidgetTransientCancel(errorCode: String): Boolean = errorCode.endsWith("_http_0")
