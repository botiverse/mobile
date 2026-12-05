package build.raft.app.shared

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import android.net.Uri
import android.os.Bundle
import android.service.notification.StatusBarNotification
import build.raft.app.R
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.KeyValuePushPreviewModePreferenceStore
import build.raft.app.data.PUSH_PREVIEW_MODE_UNREADABLE
import build.raft.app.data.PushPreviewMode
import build.raft.app.data.RaftAndroidNotificationChannelKind
import build.raft.app.data.RaftNotificationLocalization
import build.raft.app.data.RaftNotificationRetract
import build.raft.app.data.RaftPushDeliveryTransport
import build.raft.app.data.RaftRetractWatermarks
import build.raft.app.push.AndroidPushDeliveryTracker
import build.raft.app.data.parseRaftPushBadge
import build.raft.app.data.parseRaftPushSeq
import build.raft.app.data.raftAndroidNotificationChannelKind
import build.raft.app.data.RaftConversationReadHost
import build.raft.app.data.RaftConversationReadListener
import build.raft.app.data.SystemUnreadNotificationRequest
import build.raft.app.data.conversationKindWireValue
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.systemUnreadNotificationServerGate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import org.json.JSONArray
import org.json.JSONObject

internal object AndroidUnreadNotificationPoster {
    const val SHARED_NOTIFICATION_CHANNEL_ID = "shared-system-notifications-v1"

    internal const val UNREAD_GENERAL_NOTIFICATION_CHANNEL_ID = "slock-unread-general-v1"
    internal const val UNREAD_CHANNEL_NOTIFICATION_CHANNEL_ID = "slock-unread-channel-v1"
    // DMs ride a HIGH-importance channel (slock docs/contracts/notifications.md §4.3). A channel's
    // importance cannot change once created, so v1 (DEFAULT) is replaced by v2 and deleted.
    internal const val UNREAD_DM_NOTIFICATION_CHANNEL_ID = "slock-unread-dm-v2"
    internal const val LEGACY_UNREAD_DM_NOTIFICATION_CHANNEL_ID = "slock-unread-dm-v1"
    // Mentions and requests (task assigned, agent asks, reminders, account notices, tests). Also used
    // by the Settings test notification so the test exercises the same HIGH-importance channel.
    const val UNREAD_MENTION_NOTIFICATION_CHANNEL_ID = "slock-unread-mention-v1"

    fun postUnreadNotification(context: Context, request: SystemUnreadNotificationRequest): Map<String, Any> =
        postUnreadNotification(context, request.toJson())

    fun postUnreadNotification(context: Context, request: JSONObject): Map<String, Any> {
        val appContext = context.applicationContext
        // Every server's notification is shown, not only the selected workspace's (contract §4.5);
        // its tap switches to that server first.
        val serverGate = systemUnreadNotificationServerGate(notificationServerId = request.optString("serverId"))
        if (!serverGate.shouldPost) {
            return mapOf("status" to "error", "code" to serverGate.code)
        }
        // A late alert whose retraction already arrived: the conversation was read meanwhile.
        if (isAlreadyRetracted(request)) {
            return mapOf("status" to "ok", "code" to "already_retracted")
        }
        ensureSharedNotificationChannels(appContext)
        if (!hasNotificationPermission(appContext)) {
            return mapOf("status" to "error", "code" to "permission_denied")
        }
        if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) {
            return mapOf("status" to "error", "code" to "notifications_disabled")
        }
        val category = request.optString("category")
        val channelId = notificationChannelIdForCategory(category, mentioned = request.optBoolean("mentioned", false))
        if (isNotificationChannelBlocked(appContext, channelId)) {
            return mapOf("status" to "error", "code" to "channel_blocked", "channelId" to channelId)
        }
        return runCatching {
            postGroupedUnreadNotification(
                context = appContext,
                channelId = channelId,
                request = request,
                previewMode = currentPushPreviewMode()
            )
        }.getOrElse { error ->
            mapOf(
                "status" to "error",
                "code" to "post_failed",
                "message" to (error.message ?: error.javaClass.simpleName)
            )
        }
    }

    private val groupingLock = Any()

    /** Monotonic time of the grouping state; tests replace it with a clock they advance. */
    @Volatile
    internal var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

    private val recentPosts = UnreadRecentPosts(clock = { clock() })

    /** Orders posts against reads: every conversation post takes the next value. */
    private val postCounter = AtomicLong()

    /** The [postCounter] value of each conversation's last post; must hold [groupingLock]. */
    private val lastPostMarks = mutableMapOf<Int, Long>()

    /**
     * The retraction identity (`groupKey`, newest `seq`) of each conversation this process posted, for
     * a retraction that arrives before the tray lists the post; must hold [groupingLock].
     */
    private val postedGroupSeqs = mutableMapOf<Int, Pair<String, Long?>>()

    /**
     * The server's own badge term per server (`serverBadge` of the newest alert / sync / retract
     * push, contract §1.4): the summary's number. Absent: the summary counts its conversations'
     * messages. Must hold [groupingLock].
     */
    private val serverBadges = mutableMapOf<String, Int>()

    /** What the retractions this process saw already closed (review N1). */
    internal val retractWatermarks = RaftRetractWatermarks()

    /** True when an alert request is already covered by a recorded retraction watermark. */
    internal fun isAlreadyRetracted(request: JSONObject, nowMillis: Long = System.currentTimeMillis()): Boolean =
        retractWatermarks.covers(
            AndroidUnreadNotificationGrouping.retractionGroupKey(request),
            parseRaftPushSeq(request.optString("seq")),
            nowMillis,
        )

    /** The conversations each server's posted summary counted; must hold [groupingLock]. */
    private val postedSummaryConversations = mutableMapOf<String, Set<Int>>()

    /** Servers whose summary update is deferred ([SUMMARY_COALESCE_MILLIS]); must hold [groupingLock]. */
    private val pendingSummaryServers = mutableSetOf<String>()

    /**
     * How long a summary update that changes no conversation membership waits, so a burst of messages
     * updates it once instead of once per message.
     */
    internal const val SUMMARY_COALESCE_MILLIS = 1_000L

    private val backgroundExecutor: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "raft-unread-notifications").apply { isDaemon = true }
        }
    }

    /** Serialized single-thread dispatcher shared with realtime notification post/retract work. */
    internal val backgroundDispatcher: CoroutineDispatcher by lazy {
        backgroundExecutor.asCoroutineDispatcher()
    }

    /** Runs a deferred summary update; tests replace it to run the update when they choose. */
    @Volatile
    internal var summaryScheduler: (delayMillis: Long, task: () -> Unit) -> Unit = { delayMillis, task ->
        backgroundExecutor.schedule({ runCatching(task) }, delayMillis, TimeUnit.MILLISECONDS)
    }

    /**
     * Clears a conversation's notification when the user reads it in the app (shared
     * [RaftConversationReadHost]): reading #general in the app must not leave its pushes in the tray,
     * nor count them again with the next one. Off the caller's (often main) thread: it takes the
     * grouping lock a burst of pushes may hold and talks to the notification service.
     */
    fun installConversationReadListener(context: Context) {
        val appContext = context.applicationContext
        RaftConversationReadHost.listener =
            RaftConversationReadListener { serverId, channelId ->
                // Taken now, on the reader's thread: a message posted after this read, while the clear
                // waits for the background thread and the lock, stays.
                val readMark = postCounter.get()
                backgroundRunner { clearConversation(appContext, serverId, channelId, readMark) }
            }
    }

    /** Runs the clear of a read conversation off the reader's thread; tests run it when they choose. */
    @Volatile
    internal var backgroundRunner: (task: () -> Unit) -> Unit = { task ->
        backgroundExecutor.execute { runCatching(task) }
    }

    /**
     * Cancels the notification of conversation [channelId] of [serverId] and forgets its messages, so
     * the next message there starts from one; its server's summary is recounted, or removed with the
     * last conversation. A conversation without a notification costs only a tray read.
     *
     * [readMark] is [postCounter] when the user read it: a conversation posted to after that has a
     * message the read did not cover, and is left alone. The read position itself (a seq) cannot be
     * compared: neither the FCM data nor the realtime notification event carries the message's seq.
     */
    @SuppressLint("MissingPermission") // Only cancels, or re-posts a summary over posted conversations.
    fun clearConversation(context: Context, serverId: String, channelId: String, readMark: Long = Long.MAX_VALUE) {
        val appContext = context.applicationContext
        val conversationKey =
            AndroidUnreadNotificationGrouping.conversationKey(
                JSONObject().put("serverId", serverId).put("channelId", channelId)
            )
        val notificationId = AndroidUnreadNotificationGrouping.conversationNotificationId(conversationKey)
        runCatching {
            synchronized(groupingLock) {
                if (recentPosts.isCleared(notificationId)) return@synchronized
                if ((lastPostMarks[notificationId] ?: 0L) > readMark) return@synchronized
                val shown =
                    recentPosts.has(notificationId) ||
                        activeUnreadNotifications(appContext).any {
                            it.tag == AndroidUnreadNotificationGrouping.CONVERSATION_TAG && it.id == notificationId
                        }
                if (!shown) return@synchronized
                recentPosts.clear(notificationId)
                NotificationManagerCompat.from(appContext)
                    .cancel(AndroidUnreadNotificationGrouping.CONVERSATION_TAG, notificationId)
                refreshServerSummary(appContext, serverId.trim(), SummaryRefresh.Now)
            }
        }
    }

    /**
     * A conversation was read on some device (FCM `retract`, socket `notification:retract`; contract
     * §4.3 / §5): cancels each conversation notification of [retract]'s group whose newest seq is at
     * most its `throughSeq` (all of the group when null), then recounts or removes the server's
     * summary. A notification with a newer message stays.
     */
    @SuppressLint("MissingPermission") // Only cancels, or re-posts a summary over posted conversations.
    fun retract(context: Context, retract: RaftNotificationRetract): Int {
        val appContext = context.applicationContext
        val nowMs = System.currentTimeMillis()
        retractWatermarks.record(retract, nowMs)
        build.raft.app.data.RaftBadgeTelemetry.recordRetract(
            groupKey = retract.groupKey,
            throughSeq = retract.throughSeq,
            retractedAtMs = nowMs,
        )
        return runCatching {
            synchronized(groupingLock) {
                val fromTray =
                    activeUnreadNotifications(appContext)
                        .filter { posted ->
                            posted.tag == AndroidUnreadNotificationGrouping.CONVERSATION_TAG &&
                                !recentPosts.isCleared(posted.id) &&
                                retract.covers(
                                    AndroidUnreadNotificationGrouping.retractionGroupKey(posted.notification.extras),
                                    AndroidUnreadNotificationGrouping.retractionSeq(posted.notification.extras)
                                )
                        }
                        .map { it.id }
                val justPosted =
                    postedGroupSeqs
                        .filter { (id, identity) -> recentPosts.has(id) && retract.covers(identity.first, identity.second) }
                        .keys
                val targets = (fromTray + justPosted).toSet()
                if (targets.isEmpty()) return@synchronized 0
                val manager = NotificationManagerCompat.from(appContext)
                for (id in targets) {
                    recentPosts.clear(id)
                    postedGroupSeqs.remove(id)
                    manager.cancel(AndroidUnreadNotificationGrouping.CONVERSATION_TAG, id)
                }
                refreshServerSummary(appContext, retract.serverId.trim(), SummaryRefresh.Now)
                targets.size
            }
        }.getOrDefault(0)
    }

    /**
     * A push named [serverId]'s own badge term (`serverBadge`): the server's summary shows it as its
     * number from now on, re-posted at once when it is in the tray.
     */
    @SuppressLint("MissingPermission") // Only re-posts a summary over posted conversations.
    fun applyServerBadge(context: Context, serverId: String, serverBadge: Int) {
        val appContext = context.applicationContext
        val server = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        runCatching {
            synchronized(groupingLock) {
                if (serverBadges[server] == serverBadge) return@synchronized
                serverBadges[server] = serverBadge
                if (postedSummaryConversations.containsKey(server)) {
                    refreshServerSummary(appContext, server, SummaryRefresh.Now)
                }
            }
        }
    }

    /**
     * The user swiped conversation [notificationId] away (null: an older delete intent without the id):
     * forget it, then recount or remove the summaries.
     */
    fun onConversationDismissed(context: Context, notificationId: Int?) {
        if (notificationId != null) {
            synchronized(groupingLock) { recentPosts.clear(notificationId) }
        }
        refreshUnreadGroupSummaries(context)
    }

    /** Forgets every recent post and summary state (tests). */
    internal fun resetGroupingState() {
        synchronized(groupingLock) {
            recentPosts.reset()
            lastPostMarks.clear()
            postedGroupSeqs.clear()
            serverBadges.clear()
            retractWatermarks.clear()
            postedSummaryConversations.clear()
            pendingSummaryServers.clear()
        }
    }

    private enum class SummaryRefresh {
        /** After a conversation post: immediately when the summary's conversations changed, else coalesced. */
        AfterPost,

        /** Re-post now (or cancel when no conversation is left). */
        Now,

        /** Like [Now], but leaves a posted summary that already has the right count alone. */
        IfChanged
    }

    /**
     * Posts [request] into its conversation notification and refreshes its server's group summary
     * (see [AndroidUnreadNotificationGrouping] for the shape). The gates (server, permission, channel)
     * are the caller's. Serialized: FCM and the local realtime path post from different threads, and
     * each post reads the conversation's history before it replaces it.
     */
    @SuppressLint("MissingPermission") // hasNotificationPermission is checked by the caller.
    internal fun postGroupedUnreadNotification(
        context: Context,
        channelId: String,
        request: JSONObject,
        previewMode: PushPreviewMode,
        whenMillis: Long = System.currentTimeMillis(),
        contentIntent: (notificationId: Int) -> PendingIntent? = { id ->
            unreadNotificationContentIntent(context.applicationContext, request, id)
        }
    ): Map<String, Any> = synchronized(groupingLock) {
        val appContext = context.applicationContext
        val serverId = request.optString("serverId").trim()
        val conversationKey = AndroidUnreadNotificationGrouping.conversationKey(request)
        val notificationId = AndroidUnreadNotificationGrouping.conversationNotificationId(conversationKey)
        val previous =
            recentPosts.history(notificationId)
                ?: activeUnreadNotifications(appContext)
                    .firstOrNull { it.tag == AndroidUnreadNotificationGrouping.CONVERSATION_TAG && it.id == notificationId }
                    ?.let { UnreadConversationHistory.readFrom(it.notification.extras) }
                ?: UnreadConversationHistory.EMPTY
        val incomingMessageId = request.optString("messageId").trim()
        val duplicateMessage = incomingMessageId.isNotEmpty() && incomingMessageId in previous.messageIds
        val resolvedContentIntent = contentIntent(notificationId)
        val notification =
            buildUnreadNotification(
                context = appContext,
                channelId = channelId,
                request = request,
                previewMode = previewMode,
                contentIntent = resolvedContentIntent,
                whenMillis = whenMillis,
                previous = previous,
                deleteIntent = unreadNotificationDismissIntent(appContext, notificationId)
            )
        NotificationManagerCompat.from(appContext)
            .notify(AndroidUnreadNotificationGrouping.CONVERSATION_TAG, notificationId, notification)
        lastPostMarks[notificationId] = postCounter.incrementAndGet()
        parseRaftPushBadge(request.optString("serverBadge"))?.let { serverBadges[serverId] = it }
        postedGroupSeqs[notificationId] =
            AndroidUnreadNotificationGrouping.retractionGroupKey(notification.extras).orEmpty() to
                AndroidUnreadNotificationGrouping.retractionSeq(notification.extras)
        val history = UnreadConversationHistory.readFrom(notification.extras)
        recentPosts.record(
            notificationId = notificationId,
            serverId = serverId,
            history = history,
            entry =
                UnreadSummaryEntry(
                    notificationId = notificationId,
                    channelId = channelId,
                    title = notification.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_TITLE).orEmpty(),
                    latestLine = history.lines.lastOrNull().orEmpty(),
                    count = history.count,
                    postedAtMillis = whenMillis,
                    serverName =
                        notification.extras
                            .getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME)
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() },
                    contentIntent = resolvedContentIntent,
                )
        )
        refreshServerSummary(appContext, serverId, SummaryRefresh.AfterPost)
        mapOf(
            "status" to "ok",
            "code" to "posted",
            "notificationId" to notificationId,
            "channelId" to channelId,
            "count" to history.count,
            "duplicate" to duplicateMessage
        )
    }

    /**
     * Cancels every group summary left without a conversation and recounts the others. A summary is
     * only removed with its children when the user swipes the whole group; a conversation tapped open
     * (auto-cancel) or swiped on its own leaves the summary behind, which Android then shows as a
     * stale standalone notification. Called when a conversation notification is dismissed
     * ([RaftUnreadNotificationDismissReceiver]) and when the app comes to the foreground, which is
     * where a tap on a conversation notification lands.
     */
    fun refreshUnreadGroupSummaries(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            synchronized(groupingLock) {
                val active = activeUnreadNotifications(appContext)
                // Whatever is not in the tray by now was dismissed, unless it was posted a moment ago.
                val keptByGrace = recentPosts.retainOnly(trayConversationIds(active))
                val serverIds =
                    active
                        .mapNotNull { it.notification.extras?.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_ID) }
                        .toSet() + postedSummaryConversations.keys
                for (serverId in serverIds) refreshServerSummary(appContext, serverId, SummaryRefresh.IfChanged)
                // A conversation the tray does not list only because it was posted a moment ago, or
                // because it was tapped open right after: look again once the grace is over.
                for (serverId in keptByGrace) deferSummary(appContext, serverId)
            }
        }
    }

    /**
     * Must hold [groupingLock]. Only re-posts a summary that has conversations, which were themselves
     * posted with the permission; without it Android drops the post.
     *
     * Android rate-limits a package's notification updates (a few per second) and sheds the excess, so
     * a burst must not cost two notify calls per message. After a post ([SummaryRefresh.AfterPost]) the
     * summary is posted at once only when its conversations changed (the first one, a new one), which
     * keeps the group bundled; a new message in a conversation it already counts only marks the summary
     * pending, and one deferred update ([SUMMARY_COALESCE_MILLIS]) recounts it for the whole burst.
     */
    @SuppressLint("MissingPermission")
    private fun refreshServerSummary(context: Context, serverId: String, refresh: SummaryRefresh) {
        val summaryId = AndroidUnreadNotificationGrouping.summaryNotificationId(serverId)
        val entries = unreadSummaryEntries(context, serverId)
        val manager = NotificationManagerCompat.from(context)
        if (entries.isEmpty()) {
            manager.cancel(AndroidUnreadNotificationGrouping.SUMMARY_TAG, summaryId)
            postedSummaryConversations.remove(serverId)
            pendingSummaryServers.remove(serverId)
            return
        }
        val conversations = entries.map { it.notificationId }.toSet()
        when (refresh) {
            SummaryRefresh.AfterPost ->
                if (postedSummaryConversations[serverId] == conversations) {
                    deferSummary(context, serverId)
                    return
                }
            SummaryRefresh.IfChanged -> {
                val posted =
                    activeUnreadNotifications(context)
                        .firstOrNull { it.tag == AndroidUnreadNotificationGrouping.SUMMARY_TAG && it.id == summaryId }
                val postedServerName =
                    posted?.notification?.extras
                        ?.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                if (
                    posted != null &&
                        postedSummaryConversations[serverId] == conversations &&
                        posted.notification.number == summaryNumber(serverId, entries) &&
                        postedServerName == summaryServerName(entries)
                ) {
                    postedSummaryConversations[serverId] = conversations
                    return
                }
            }
            SummaryRefresh.Now -> Unit
        }
        manager.notify(
            AndroidUnreadNotificationGrouping.SUMMARY_TAG,
            summaryId,
            buildUnreadGroupSummary(
                context = context,
                serverId = serverId,
                channelId = summaryChannelId(context, entries),
                entries = entries,
                contentIntent =
                    unreadSummaryContentIntent(
                        context = context,
                        serverId = serverId,
                        summaryId = summaryId,
                        entries = entries,
                    ),
                number = summaryNumber(serverId, entries)
            )
        )
        postedSummaryConversations[serverId] = conversations
        pendingSummaryServers.remove(serverId)
    }

    /** Must hold [groupingLock]. The server's own badge term when a push named one, else the tray's message count. */
    private fun summaryNumber(serverId: String, entries: List<UnreadSummaryEntry>): Int =
        serverBadges[serverId] ?: entries.sumOf { it.count }

    /** Must hold [groupingLock]. One deferred update per server, however many ask for it. */
    private fun deferSummary(context: Context, serverId: String) {
        if (pendingSummaryServers.add(serverId)) {
            summaryScheduler(SUMMARY_COALESCE_MILLIS) { flushPendingSummary(context, serverId) }
        }
    }

    /**
     * The deferred update. Every post it covers is at least a moment old by now, so the tray has it:
     * a conversation the tray does not list was tapped open or dismissed, and the post records must not
     * bring it back into a summary without children.
     */
    internal fun flushPendingSummary(context: Context, serverId: String) {
        runCatching {
            synchronized(groupingLock) {
                // Already posted by a later membership change, or cancelled with the last conversation.
                if (serverId !in pendingSummaryServers) return@synchronized
                pendingSummaryServers.remove(serverId)
                val conversationsInTray = trayConversationIds(activeUnreadNotifications(context))
                val keptByGrace = recentPosts.retainOnly(conversationsInTray, graceMillis = FLUSH_RETAIN_GRACE_MILLIS)
                refreshServerSummary(context, serverId, SummaryRefresh.Now)
                // A post too young to judge yet (or shed by the rate limit): one more look later.
                for (pendingServerId in keptByGrace) deferSummary(context, pendingServerId)
            }
        }
    }

    /**
     * How young a post absent from the tray may be and still count in a deferred update. A deferred
     * update covers posts already in the tray (same conversations), and a new conversation posts its
     * summary at once, so only a post that has not reached the tray in that short time is spared.
     */
    private const val FLUSH_RETAIN_GRACE_MILLIS = 250L

    private fun trayConversationIds(active: List<StatusBarNotification>): Set<Int> =
        active.filter { it.tag == AndroidUnreadNotificationGrouping.CONVERSATION_TAG }.map { it.id }.toSet()

    /**
     * The channel a server's summary is posted on: the channel of its newest conversation that is not
     * blocked. A summary on a channel the user turned off (only "mentions" left on, say) is dropped by
     * Android, and the group falls apart; its conversations' channels were enabled when they posted.
     */
    internal fun summaryChannelId(context: Context, entries: List<UnreadSummaryEntry>): String =
        entries
            .map { it.channelId }
            .filter { it.isNotBlank() }
            .distinct()
            .firstOrNull { !isNotificationChannelBlocked(context, it) }
            ?: UNREAD_GENERAL_NOTIFICATION_CHANNEL_ID

    /**
     * The conversations of [serverId] still in the tray, newest first, plus the ones this process
     * posted a moment ago that `activeNotifications` may not list yet, minus the ones it cleared a moment
     * ago that it may still list ([UnreadRecentPosts]).
     */
    private fun unreadSummaryEntries(context: Context, serverId: String): List<UnreadSummaryEntry> {
        val fromTray =
            activeUnreadNotifications(context)
                .filter {
                    it.tag == AndroidUnreadNotificationGrouping.CONVERSATION_TAG &&
                        it.notification.extras?.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_ID) == serverId &&
                        // Cancelled a moment ago: the tray may not have caught up.
                        !recentPosts.isCleared(it.id)
                }
                .associate { posted ->
                    val extras = posted.notification.extras
                    val history = UnreadConversationHistory.readFrom(extras)
                    posted.id to
                        UnreadSummaryEntry(
                            notificationId = posted.id,
                            channelId = NotificationCompat.getChannelId(posted.notification).orEmpty(),
                            title = extras.getString(AndroidUnreadNotificationGrouping.EXTRA_TITLE).orEmpty(),
                            latestLine = history.lines.lastOrNull().orEmpty(),
                            count = history.count.coerceAtLeast(1),
                            postedAtMillis = posted.notification.`when`,
                            serverName =
                                extras
                                    .getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME)
                                    ?.trim()
                                    ?.takeIf { it.isNotEmpty() },
                            contentIntent = posted.notification.contentIntent,
                        )
                }
        return (fromTray + recentPosts.entries(serverId)).values.sortedByDescending { it.postedAtMillis }
    }

    private fun activeUnreadNotifications(context: Context): List<StatusBarNotification> =
        runCatching {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .activeNotifications
                .filter {
                    it.tag == AndroidUnreadNotificationGrouping.CONVERSATION_TAG ||
                        it.tag == AndroidUnreadNotificationGrouping.SUMMARY_TAG
                }
        }.getOrDefault(emptyList())

    /**
     * The tray notification of one conversation, with [request] as its newest message. Both entry
     * points build it here: FCM (`RaftFirebaseMessagingService`, possibly already redacted by the
     * server) and the local realtime path (`AndroidAppScopeRealtimeHostContext`, raw content, the only
     * path on devices without GMS). [previewMode] is the device's choice from
     * [KeyValuePushPreviewModePreferenceStore]; the title, the collapsed text and every listed message
     * use resolved text, and the lock screen gets a content-free public version.
     *
     * [previous] is what the conversation's notification already shows. The expanded view lists the
     * recent messages, one line each with its sender ([unreadMessagingStyle]), never a bare "N new
     * messages"; the collapsed text is the newest, the count is the notification number, and the
     * subtitle is the header's sub text. The history rides in the extras for the next message
     * ([UnreadConversationHistory]).
     */
    internal fun buildUnreadNotification(
        context: Context,
        channelId: String,
        request: JSONObject,
        previewMode: PushPreviewMode,
        contentIntent: PendingIntent?,
        strings: PushPreviewStrings = AndroidResourcePushPreviewStrings(context),
        whenMillis: Long = System.currentTimeMillis(),
        previous: UnreadConversationHistory = UnreadConversationHistory.EMPTY,
        deleteIntent: PendingIntent? = null
    ): Notification {
        val appContext = context.applicationContext
        val text =
            resolveUnreadNotificationText(
                request = request,
                devicePreviewMode = previewMode,
                strings = strings,
                defaultTitle = appContext.getString(R.string.app_name),
                defaultBody = appContext.getString(R.string.notification_unread_default_text)
            )
        val incomingMessageId = request.optString("messageId").trim()
        val duplicateMessage = incomingMessageId.isNotEmpty() && incomingMessageId in previous.messageIds
        val history = previous.appended(incomingMessageId, text.body, text.sender, whenMillis)
        val countText =
            appContext.resources.getQuantityString(R.plurals.notification_unread_message_count, history.count, history.count)
        val serverId = request.optString("serverId").trim()
        // Lock screen: "Raft · 1 new message", nothing about the conversation (contract §1.5 Android row).
        val publicVersion =
            NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_stat_raft)
                .setContentTitle(text.publicTitle)
                .setContentText(countText)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setWhen(whenMillis)
                .setShowWhen(true)
                .build()
        val directMessage = isDirectMessage(request, request.optString("category").trim())
        // Android 12+ ConversationLayout ignores setSubText on MessagingStyle notifications, so a
        // standalone channel/thread card in a multi-server account would otherwise hide its server.
        val messagingConversationTitle =
            if (!directMessage && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !text.subtitle.isNullOrBlank()) {
                "${text.title} · ${text.subtitle}"
            } else {
                text.title
            }
        val style: NotificationCompat.Style =
            if (history.senders.any { it.isNotBlank() }) {
                unreadMessagingStyle(
                    selfName = appContext.getString(R.string.app_name),
                    conversationTitle = messagingConversationTitle,
                    directMessage = directMessage,
                    history = history,
                    fallbackMillis = whenMillis
                )
            } else if (history.count > 1) {
                // No sender to draw (a notice, a redacted preview): the recent lines as they are.
                NotificationCompat.InboxStyle()
                    .setSummaryText(countText)
                    .also { inbox -> history.lines.forEach { inbox.addLine(it) } }
            } else {
                NotificationCompat.BigTextStyle().bigText(text.body)
            }
        val extras =
            Bundle().apply {
                putString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_ID, serverId)
                text.serverName?.let { putString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME, it) }
                putString(AndroidUnreadNotificationGrouping.EXTRA_CONVERSATION_KEY, AndroidUnreadNotificationGrouping.conversationKey(request))
                putString(AndroidUnreadNotificationGrouping.EXTRA_GROUP_KEY, AndroidUnreadNotificationGrouping.retractionGroupKey(request))
                parseRaftPushSeq(request.optString("seq"))?.let { putLong(AndroidUnreadNotificationGrouping.EXTRA_SEQ, it) }
                putString(AndroidUnreadNotificationGrouping.EXTRA_TITLE, text.title)
                history.writeTo(this)
            }
        val highPriority =
            channelId == UNREAD_DM_NOTIFICATION_CHANNEL_ID || channelId == UNREAD_MENTION_NOTIFICATION_CHANNEL_ID
        return NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_stat_raft)
            .setContentTitle(text.title)
            .setContentText(text.body)
            // The context line (server label for a receiver of 2+ servers), in the header.
            .setSubText(text.subtitle)
            .setStyle(style)
            .setNumber(history.count)
            // Launchers that badge show a dot or this count (contract §1.4 "where supported").
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            // The account sound setting is off (FCM `silent: "true"`, socket `silent: true`).
            .setSilent(unreadNotificationSilent(request))
            // If the same message already arrived via the other transport (socket vs FCM), update
            // in place without ringing, vibrating, or popping heads-up a second time.
            .setOnlyAlertOnce(duplicateMessage)
            // Pre-O devices take the priority from the notification, not its channel.
            .setPriority(if (highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setGroup(AndroidUnreadNotificationGrouping.groupKey(serverId))
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setWhen(whenMillis)
            .setShowWhen(true)
            .setContentIntent(contentIntent)
            .setDeleteIntent(deleteIntent)
            .setAutoCancel(true)
            .addExtras(extras)
            .build()
    }

    /**
     * One line per listed message with its sender (contract §1.5 Android row), for a conversation
     * with at least one known sender: the conversation is the title, a message whose sender is
     * unknown (an older build's line) is drawn under the conversation's name, and a sender's
     * `Sender: ` prefix is not repeated in its line. A DM is a one-to-one conversation: its sender
     * is the title, so it has no conversation title of its own.
     */
    internal fun unreadMessagingStyle(
        selfName: String,
        conversationTitle: String,
        directMessage: Boolean,
        history: UnreadConversationHistory,
        fallbackMillis: Long
    ): NotificationCompat.MessagingStyle {
        val self = Person.Builder().setName(selfName.ifBlank { "Raft" }).setKey("raft-self").build()
        val people = mutableMapOf<String, Person>()
        fun personFor(name: String): Person =
            people.getOrPut(name) { Person.Builder().setName(name).setKey("raft-sender:$name").build() }
        val style =
            NotificationCompat.MessagingStyle(self)
                .setConversationTitle(conversationTitle.takeUnless { directMessage })
                .setGroupConversation(!directMessage)
        val fallbackName = conversationTitle.ifBlank { selfName.ifBlank { "Raft" } }
        history.lines.forEachIndexed { index, line ->
            val sender = history.senders.getOrNull(index).orEmpty()
            val time = history.times.getOrNull(index)?.takeIf { it > 0L } ?: fallbackMillis
            style.addMessage(
                NotificationCompat.MessagingStyle.Message(
                    unreadMessageLineText(line, sender),
                    time,
                    personFor(sender.ifBlank { fallbackName })
                )
            )
        }
        return style
    }

    /** [line] without its sender's `Sender: ` prefix (`Sender：` in the zh / ja templates). */
    internal fun unreadMessageLineText(line: String, sender: String): String {
        if (sender.isBlank()) return line
        for (separator in listOf(": ", "：", ":")) {
            val prefix = sender + separator
            if (line.length > prefix.length && line.startsWith(prefix)) return line.substring(prefix.length).trimStart()
        }
        return line
    }

    /**
     * The group summary of one server: what Android shows for the bundle where it renders one (the
     * collapsed group on older launchers, wearables), and what keeps the server's conversations
     * together. It lists each conversation with its newest message, newest first, and counts every
     * unread message across them. It never alerts (`GROUP_ALERT_CHILDREN`): the conversation that
     * changed already did. [channelId] is one of its conversations' channels ([summaryChannelId]).
     */
    internal fun summaryServerName(entries: List<UnreadSummaryEntry>): String? =
        entries.firstNotNullOfOrNull { it.serverName?.trim()?.takeIf { name -> name.isNotEmpty() } }

    internal fun buildUnreadGroupSummary(
        context: Context,
        serverId: String,
        channelId: String,
        entries: List<UnreadSummaryEntry>,
        contentIntent: PendingIntent?,
        /** The summary's number: the server's badge term (`serverBadge`) when known. */
        number: Int = entries.sumOf { it.count }
    ): Notification {
        val appContext = context.applicationContext
        val total = entries.sumOf { it.count }
        val countText =
            appContext.resources.getQuantityString(R.plurals.notification_unread_message_count, total, total)
        val appName = appContext.getString(R.string.app_name)
        val serverName = summaryServerName(entries)
        val summaryTitle = serverName ?: appName
        val summaryHeaderText = listOfNotNull(serverName, countText).joinToString(" · ")
        val inbox =
            NotificationCompat.InboxStyle()
                .setBigContentTitle(summaryTitle)
                .setSummaryText(summaryHeaderText)
        entries.take(AndroidUnreadNotificationGrouping.MAX_LINES).forEach { entry ->
            inbox.addLine(listOf(entry.title, entry.latestLine).filter { it.isNotBlank() }.joinToString(": "))
        }
        val publicVersion =
            NotificationCompat.Builder(appContext, channelId)
                .setSmallIcon(R.drawable.ic_stat_raft)
                .setContentTitle(appName)
                .setContentText(countText)
                .build()
        return NotificationCompat.Builder(appContext, channelId)
            .setSmallIcon(R.drawable.ic_stat_raft)
            .setContentTitle(summaryTitle)
            .setContentText(countText)
            .setStyle(inbox)
            .setNumber(number)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setGroup(AndroidUnreadNotificationGrouping.groupKey(serverId))
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            .setWhen(entries.maxOfOrNull { it.postedAtMillis } ?: System.currentTimeMillis())
            .setShowWhen(true)
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .addExtras(
                Bundle().apply {
                    putString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_ID, serverId)
                    serverName?.let { putString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME, it) }
                }
            )
            .build()
    }

    /**
     * The store already maps a missing choice to full and a corrupt one to hidden; a store that cannot
     * be opened at all is unreadable too and fails closed the same way.
     */
    private fun currentPushPreviewMode(): PushPreviewMode =
        runCatching {
            PushPreviewMode.fromWire(
                KeyValuePushPreviewModePreferenceStore(raftSharedPreferenceStore()).readPushPreviewModeSync()
            )
        }.getOrNull() ?: PushPreviewMode.fromWire(PUSH_PREVIEW_MODE_UNREADABLE) ?: PushPreviewMode.Hidden

    fun hasNotificationPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context.applicationContext, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    fun ensureSharedNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // DMs move to v2 (HIGH; a channel's importance is fixed once it exists). v2 is created once,
        // from what the user made of v1, and v1 goes only once nothing is showing on it.
        val legacyDm = runCatching { manager.getNotificationChannel(LEGACY_UNREAD_DM_NOTIFICATION_CHANNEL_ID) }.getOrNull()
        val dmChannel =
            NotificationChannel(
                UNREAD_DM_NOTIFICATION_CHANNEL_ID,
                appContext.getString(R.string.notification_unread_dm_channel_name),
                dmChannelImportance(legacyDm?.importance)
            ).apply {
                description = appContext.getString(R.string.notification_unread_dm_channel_description)
                if (legacyDm != null && manager.getNotificationChannel(UNREAD_DM_NOTIFICATION_CHANNEL_ID) == null) {
                    copyUserChoicesFrom(legacyDm)
                }
            }
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(
                    SHARED_NOTIFICATION_CHANNEL_ID,
                    appContext.getString(R.string.settings_notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = appContext.getString(R.string.settings_notification_channel_description)
                    enableVibration(false)
                },
                NotificationChannel(
                    UNREAD_GENERAL_NOTIFICATION_CHANNEL_ID,
                    appContext.getString(R.string.notification_unread_general_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = appContext.getString(R.string.notification_unread_general_channel_description)
                },
                NotificationChannel(
                    UNREAD_CHANNEL_NOTIFICATION_CHANNEL_ID,
                    appContext.getString(R.string.notification_unread_channel_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = appContext.getString(R.string.notification_unread_channel_channel_description)
                },
                dmChannel,
                NotificationChannel(
                    UNREAD_MENTION_NOTIFICATION_CHANNEL_ID,
                    appContext.getString(R.string.notification_unread_mention_channel_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = appContext.getString(R.string.notification_unread_mention_channel_description)
                }
            )
        )
        retireLegacyDmChannel(manager)
    }

    /**
     * v2's importance from v1's (null: no v1, a fresh install). v1 was created at DEFAULT, so DEFAULT
     * means untouched and becomes HIGH; anything else is the user's choice (blocked, lowered, raised)
     * and stays.
     */
    internal fun dmChannelImportance(legacyImportance: Int?): Int =
        when (legacyImportance) {
            null, NotificationManager.IMPORTANCE_DEFAULT -> NotificationManager.IMPORTANCE_HIGH
            else -> legacyImportance
        }

    /** Sound, vibration, lock screen and Do Not Disturb choices the user made on v1. */
    private fun NotificationChannel.copyUserChoicesFrom(legacy: NotificationChannel) {
        setSound(legacy.sound, legacy.audioAttributes)
        enableVibration(legacy.shouldVibrate())
        legacy.vibrationPattern?.let { vibrationPattern = it }
        enableLights(legacy.shouldShowLights())
        lockscreenVisibility = legacy.lockscreenVisibility
        setBypassDnd(legacy.canBypassDnd())
        setShowBadge(legacy.canShowBadge())
    }

    /** Deletes v1 once v2 exists and none of v1's notifications is in the tray (deleting cancels them). */
    private fun retireLegacyDmChannel(manager: NotificationManager) {
        runCatching {
            if (manager.getNotificationChannel(LEGACY_UNREAD_DM_NOTIFICATION_CHANNEL_ID) == null) return
            if (manager.getNotificationChannel(UNREAD_DM_NOTIFICATION_CHANNEL_ID) == null) return
            val showing =
                manager.activeNotifications.any { it.notification.channelId == LEGACY_UNREAD_DM_NOTIFICATION_CHANNEL_ID }
            if (!showing) manager.deleteNotificationChannel(LEGACY_UNREAD_DM_NOTIFICATION_CHANNEL_ID)
        }
    }

    fun isNotificationChannelBlocked(context: Context, channelId: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val appContext = context.applicationContext
        val channel =
            (appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .getNotificationChannel(channelId)
        return channel?.importance == NotificationManager.IMPORTANCE_NONE
    }

    private fun unreadNotificationContentIntent(context: Context, request: JSONObject, notificationId: Int): PendingIntent? {
        val appContext = context.applicationContext
        val intent = unreadNotificationLaunchIntent(appContext, request)
            ?: appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ?: return null
        intent.putExtra(EXTRA_RAFT_APP_OPEN_SOURCE, RAFT_APP_OPEN_SOURCE_PUSH_NOTIFICATION)
        AndroidPushDeliveryTracker.putDeliveryOpenExtras(intent, request)
        return PendingIntent.getActivity(
            appContext,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /**
     * A tap on a server's group summary opens the single conversation directly when only one
     * conversation is in the group (OEMs such as Huawei/EMUI collapse even a single grouped
     * notification onto its summary card), or switches to that server's Activity tab when multiple
     * conversations are grouped — always preserving a live app shell instead of bouncing through
     * MainActivity with `clearTask=true` (Hands `3fef070a`).
     */
    internal fun unreadSummaryContentIntent(
        context: Context,
        serverId: String,
        summaryId: Int,
        entries: List<UnreadSummaryEntry>,
    ): PendingIntent? {
        val appContext = context.applicationContext
        if (entries.size == 1) {
            entries.single().contentIntent?.let { return it }
        }
        val intent =
            unreadSummaryLaunchIntent(
                context = appContext,
                serverId = serverId,
                summaryId = summaryId,
            ) ?: appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_RAFT_APP_OPEN_SOURCE, RAFT_APP_OPEN_SOURCE_PUSH_NOTIFICATION)
            } ?: return null
        return PendingIntent.getActivity(
            appContext,
            summaryId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun unreadSummaryLaunchIntent(
        context: Context,
        serverId: String,
        summaryId: Int,
        multiShellHostEnabled: Boolean =
            runCatching {
                KeyValueChatLayoutPreferenceStore(raftSharedPreferenceStore())
                    .readMultiShellHostEnabledSync()
            }.getOrDefault(false),
        currentOwner: AndroidShellRouteOwner? = currentAndroidShellRouteOwner(context.applicationContext),
        appTasksProvider: () -> List<AndroidAppTaskSnapshot>? = { snapshotAndroidAppTasks(context.applicationContext) },
    ): Intent? {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val basePageData =
            RaftCmpActivity.buildNotificationActivityAppShellPageData(
                serverId = cleanServerId,
                notificationId = "summary-$summaryId",
            )
        return buildAppShellNotificationIntent(
            context = context.applicationContext,
            basePageData = basePageData,
            notificationServerId = cleanServerId,
            multiShellHostEnabled = multiShellHostEnabled,
            currentOwner = currentOwner,
            appTasksProvider = appTasksProvider,
        ).apply {
            putExtra(EXTRA_RAFT_APP_OPEN_SOURCE, RAFT_APP_OPEN_SOURCE_PUSH_NOTIFICATION)
        }
    }

    /**
     * Fired when the user dismisses conversation [notificationId], so it is forgotten and its server's
     * summary is recounted or removed. One per conversation (request code = its id).
     */
    private fun unreadNotificationDismissIntent(context: Context, notificationId: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            notificationId,
            Intent(context, RaftUnreadNotificationDismissReceiver::class.java)
                .putExtra(RaftUnreadNotificationDismissReceiver.EXTRA_NOTIFICATION_ID, notificationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    internal fun unreadNotificationLaunchIntent(
        context: Context,
        request: JSONObject,
        multiShellHostEnabled: Boolean =
            runCatching {
                KeyValueChatLayoutPreferenceStore(raftSharedPreferenceStore())
                    .readMultiShellHostEnabledSync()
            }.getOrDefault(false),
        currentOwner: AndroidShellRouteOwner? = currentAndroidShellRouteOwner(context.applicationContext),
        appTasksProvider: () -> List<AndroidAppTaskSnapshot>? = { snapshotAndroidAppTasks(context.applicationContext) },
    ): Intent? {
        val appContext = context.applicationContext
        val basePageData =
            RaftCmpActivity.buildNotificationTapAppShellPageData(request) ?: return null
        val notificationServerId =
            basePageData.optString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID).trim().takeIf { it.isNotEmpty() }
                ?: request.optString("serverId").trim().takeIf { it.isNotEmpty() }
        return buildAppShellNotificationIntent(
            context = appContext,
            basePageData = basePageData,
            notificationServerId = notificationServerId,
            multiShellHostEnabled = multiShellHostEnabled,
            currentOwner = currentOwner,
            appTasksProvider = appTasksProvider,
        )
    }

    private fun buildAppShellNotificationIntent(
        context: Context,
        basePageData: JSONObject,
        notificationServerId: String?,
        multiShellHostEnabled: Boolean,
        currentOwner: AndroidShellRouteOwner?,
        appTasksProvider: () -> List<AndroidAppTaskSnapshot>?,
    ): Intent {
        val appContext = context.applicationContext
        val routeOwner = notificationAndroidShellRouteOwner(currentOwner, notificationServerId)
        val launcherOwnsNotificationServer =
            multiShellHostEnabled &&
                routeOwner != null &&
                run {
                    val liveLauncher = AndroidShellWindowRegistry.windowOrNull(DEFAULT_ANDROID_SHELL_INSTANCE_ID)?.first
                    val persistedLauncherServer =
                        AndroidShellWindowStore.persistedLauncherServerId(routeOwner.environmentId, routeOwner.accountId)
                    val effectiveLiveLauncherServer = persistedLauncherServer ?: liveLauncher?.serverId
                    (liveLauncher != null && effectiveLiveLauncherServer == routeOwner.serverId) ||
                        AndroidShellWindowStore.reconcile(
                            appTasks = appTasksProvider(),
                            environmentId = routeOwner.environmentId,
                            accountId = routeOwner.accountId,
                            prune = false,
                        ).any { !it.documentShell && it.serverId == routeOwner.serverId }
                }
        val pageData =
            basePageData.apply {
                put(ANDROID_DOCUMENT_SHELL_KEY, !launcherOwnsNotificationServer)
                routeOwner?.let { withAndroidShellRouteOwner(it) }
            }
        val target = resolveAndroidShellLaunchTarget(pageData, multiShellHostEnabled)
        val resolvedPageData = pageData.withAndroidShellLaunchTarget(target)
        val resolvedPageDataText = RaftPageData.fromJson(resolvedPageData).text
        val preserveLiveShell = systemNotificationOpenEventFromPageDataOrNull(resolvedPageDataText) != null
        return Intent(appContext, raftAppShellHostActivityClass(target))
            .putExtra(RaftCmpActivity.KEY_PAGE_NAME, RaftCmpActivity.PAGE_APP_SHELL)
            .putExtra(RaftCmpActivity.KEY_PAGE_DATA, resolvedPageDataText)
            .apply {
                if (preserveLiveShell) {
                    putExtra(RaftCmpActivity.KEY_PRESERVE_LIVE_SHELL_ON_NEW_INTENT, true)
                }
                if (target.documentShell) {
                    data = Uri.parse(target.shellInstanceId)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_RETAIN_IN_RECENTS)
                } else {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                }
            }
    }

    /** The account sound setting is off for this post (FCM `silent: "true"`, socket `silent: true`). */
    internal fun unreadNotificationSilent(request: JSONObject): Boolean = request.optBoolean("silent", false)

    /**
     * Contract §4.3: `dm` → the DM channel (HIGH); mentions and requests → the mention channel (HIGH);
     * everything else → the channel channel (DEFAULT). The pre-contract wire values of this app's own
     * local requests map the same way ([raftAndroidNotificationChannelKind]).
     */
    internal fun notificationChannelIdForCategory(category: String, mentioned: Boolean = false): String =
        when (raftAndroidNotificationChannelKind(category.takeIf { it.isNotBlank() }, mentioned)) {
            RaftAndroidNotificationChannelKind.DirectMessage -> UNREAD_DM_NOTIFICATION_CHANNEL_ID
            RaftAndroidNotificationChannelKind.Mention -> UNREAD_MENTION_NOTIFICATION_CHANNEL_ID
            RaftAndroidNotificationChannelKind.Channel -> UNREAD_CHANNEL_NOTIFICATION_CHANNEL_ID
        }

    internal fun SystemUnreadNotificationRequest.toJson(): JSONObject =
        JSONObject()
            .put("serverId", serverId)
            .put("serverName", serverName.orEmpty())
            .put("messageId", messageId)
            .put("threadId", threadId)
            .put("channelId", channelId.orEmpty())
            .put("parentChannelId", parentChannelId.orEmpty())
            .put("parentMessageId", parentMessageId.orEmpty())
            .put("kind", conversationKindWireValue().orEmpty())
            .put("category", contractCategory ?: category.wireValue)
            .put("title", title)
            .put("body", body)
            .put("notificationKey", notificationKey)
            .put("senderName", senderName.orEmpty())
            .put("mentioned", mentioned)
            .put("groupKey", groupKey.orEmpty())
            .put("seq", seq?.toString().orEmpty())
            .put("silent", silent)
            .put("route", routeJson.orEmpty())
            .put("subtitle", subtitle.orEmpty())
            .put("deliveryId", deliveryId.orEmpty())
            .apply {
                if (!deliveryId.isNullOrBlank()) {
                    put("deliveryTransport", RaftPushDeliveryTransport.MobileSocket.wire)
                    put("deliveryOccurredAtMs", System.currentTimeMillis())
                }
            }
            .putRaftNotificationLocalization(localization)

    /**
     * The socket's `localization` object in the FCM data shape (`titleKey`, `titleArgs` as a JSON
     * array string, ...), so both entry points render through [resolveUnreadNotificationText].
     */
    internal fun JSONObject.putRaftNotificationLocalization(localization: RaftNotificationLocalization?): JSONObject {
        localization ?: return this
        fun part(name: String, key: String?, args: List<String>) {
            key?.takeIf { it.isNotBlank() } ?: return
            put("${name}Key", key)
            put("${name}Args", JSONArray(args).toString())
        }
        part("title", localization.titleKey, localization.titleArgs)
        part("subtitle", localization.subtitleKey, localization.subtitleArgs)
        part("body", localization.bodyKey, localization.bodyArgs)
        return this
    }
}
