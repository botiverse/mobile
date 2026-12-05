package build.raft.app.shared

import androidx.lifecycle.Lifecycle
import build.raft.app.AndroidExternalShareInbox
import build.raft.app.AndroidExternalShareIntent
import build.raft.app.AndroidExternalShareTokenKey
import build.raft.app.cmp.host.RaftCmpPageArgs
import build.raft.app.data.RaftEnhancedNotifyCenter
import build.raft.app.data.RaftSystemNotificationContract
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject

/**
 * A host Activity that gets a new launch Intent rebuilds itself on it (`recreate()`). Android
 * delivers `onNewIntent` to an Activity that is paused or stopped, never resumed: a server's
 * window that already exists in the background (Multiple app windows: the switch reuses its
 * document task, `documentLaunchMode="intoExisting"`) is stopped when the switch brings its task
 * to the front. Recreated right there, while the task is still coming forward, the rebuilt
 * Activity could stay below resumed with its window never shown: the page composed but the
 * screen stayed white until the person sent the app to the background and back (Hands f0be77a8,
 * HUAWEI CMU-AL10, Android 16). So the rebuild waits for the resume that follows every new
 * Intent and runs from a resumed, visible Activity, the state `recreate()` is made for.
 */
internal fun raftHostRecreatesOnNewIntentNow(state: Lifecycle.State): Boolean =
    state.isAtLeast(Lifecycle.State.RESUMED)

/**
 * Tracks whether each live app shell has mounted its `slockSystemNotificationOpen` observer
 * (`AppShellWindowNavigationEventEffects`). Reference-counted per shell instance so overlapping
 * Activity recreation mount/dispose ordering never drops readiness to false.
 */
internal object AndroidSystemNotificationOpenReadiness {
    private val lock = Any()
    private var installed = false
    private val readyCounts = mutableMapOf<String, Int>()
    private var wildcardReadyCount = 0

    @OptIn(build.raft.app.RaftCoreInternalApi::class)
    fun install() {
        synchronized(lock) {
            if (installed) return
            installed = true
        }
        RaftEnhancedNotifyCenter.observe(RaftSystemNotificationContract.OpenReadyEventName) { eventData ->
            val shellId =
                (eventData?.get(ANDROID_SHELL_INSTANCE_ID_KEY) as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.trim()
            onReady(shellId)
        }
        RaftEnhancedNotifyCenter.observe(RaftSystemNotificationContract.OpenNotReadyEventName) { eventData ->
            val shellId =
                (eventData?.get(ANDROID_SHELL_INSTANCE_ID_KEY) as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.trim()
            onNotReady(shellId)
        }
    }

    internal fun onReady(shellInstanceId: String?) {
        synchronized(lock) {
            val normalized = shellInstanceId?.trim()?.takeIf { it.isNotEmpty() }
            if (normalized == null) {
                wildcardReadyCount += 1
            } else {
                readyCounts[normalized] = (readyCounts[normalized] ?: 0) + 1
            }
        }
    }

    internal fun onNotReady(shellInstanceId: String?) {
        synchronized(lock) {
            val normalized = shellInstanceId?.trim()?.takeIf { it.isNotEmpty() }
            if (normalized == null) {
                wildcardReadyCount = (wildcardReadyCount - 1).coerceAtLeast(0)
            } else {
                val next = ((readyCounts[normalized] ?: 0) - 1).coerceAtLeast(0)
                if (next == 0) readyCounts.remove(normalized) else readyCounts[normalized] = next
            }
        }
    }

    fun isReady(shellInstanceId: String?): Boolean =
        synchronized(lock) {
            if (wildcardReadyCount > 0) return true
            val normalized = shellInstanceId?.trim()?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_ANDROID_SHELL_INSTANCE_ID
            (readyCounts[normalized] ?: 0) > 0
        }

    internal fun resetForTest() {
        synchronized(lock) {
            readyCounts.clear()
            wildcardReadyCount = 0
        }
    }
}

/**
 * Decides whether an incoming `onNewIntent` for an already-live app shell should be handled in
 * place without calling `recreate()`:
 * - External link / Share-to-Raft / Download Center reveal intents (#proj-mobile:#311).
 * - Notification tap intents (#proj-mobile:#555) whose target can be delivered directly to the
 *   live shell's `slockSystemNotificationOpen` observer (`notificationOpenReady == true`),
 *   avoiding the ~1.5 s Activity teardown/rebuild while falling back to `recreate()` if the
 *   observer is not mounted yet, the shell instance does not match, or a recreate is already queued.
 */
internal fun shouldPreserveLiveAppShellOnNewIntent(
    currentPageName: String,
    incomingPageName: String,
    preserveRequested: Boolean,
    recreatePending: Boolean = false,
    hostAttached: Boolean = true,
    notificationOpenEventPresent: Boolean = false,
    notificationOpenReady: Boolean = false,
    currentShellInstanceId: String? = null,
    incomingShellInstanceId: String? = null,
): Boolean {
    if (!preserveRequested || recreatePending || !hostAttached) return false
    if (currentPageName != RaftCmpActivity.PAGE_APP_SHELL || incomingPageName != RaftCmpActivity.PAGE_APP_SHELL) {
        return false
    }
    val normalizedCurrent = currentShellInstanceId?.trim()?.takeIf { it.isNotEmpty() }
    val normalizedIncoming = incomingShellInstanceId?.trim()?.takeIf { it.isNotEmpty() }
    if (normalizedCurrent != null && normalizedIncoming != null && normalizedCurrent != normalizedIncoming) {
        return false
    }
    if (notificationOpenEventPresent && !notificationOpenReady) return false
    return true
}

internal fun shellInstanceIdFromPageDataOrNull(pageDataText: String?): String? {
    val raw = pageDataText?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    return json.optNonNullString(ANDROID_SHELL_INSTANCE_ID_KEY).takeIf { it.isNotEmpty() }
}

/**
 * Extracts a validated `slockSystemNotificationOpen` event payload from an incoming app-shell
 * `pageData` JSON string when a preserved `onNewIntent` delivers a notification tap directly into
 * a live shell. Returns null for non-notification intents or incomplete legacy payloads so the
 * caller can safely fall back to `recreate()` without dropping the target.
 */
internal fun systemNotificationOpenEventFromPageDataOrNull(pageDataText: String?): JSONObject? {
    val raw = pageDataText?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    val serverId = json.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID)
    if (serverId.isEmpty()) return null

    val target = json.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET)
    if (target == RaftCmpActivity.NOTIFICATION_TARGET_APP) {
        val appId = json.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_APP_ID)
        if (appId.isEmpty()) return null
        return JSONObject()
            .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, serverId)
            .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET, target)
            .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_APP_ID, appId)
    }
    if (target == RaftCmpActivity.NOTIFICATION_TARGET_ACTIVITY) {
        return JSONObject()
            .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, serverId)
            .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET, target)
    }

    val threadId = json.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID)
    val messageId = json.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID)
    val kind = json.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_KIND)
    if (threadId.isEmpty() || messageId.isEmpty() || kind !in SystemNotificationLiveRouteKinds) {
        return null
    }
    return JSONObject().apply {
        put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, serverId)
        put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID, threadId)
        put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID, messageId)
        put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_KIND, kind)
        SystemNotificationOptionalCopyKeys.forEach { key ->
            val value = json.optNonNullString(key)
            if (value.isNotEmpty()) put(key, value)
        }
    }
}

/**
 * Decides whether a preserved notification tap should clear pushed pages above the app shell on
 * `nav3Stack` before posting `slockSystemNotificationOpen`:
 * - Activity / App targets always uncover the shell so its tab/app effects run immediately.
 * - Conversation targets keep the stack when the topmost pushed page is already that exact
 *   conversation (allowing `RaftShellNavigationIntake` to jump to the message anchor in place);
 *   otherwise they clear unrelated pages so cross-server switches recompose immediately and Back
 *   returns cleanly to Home.
 */
internal fun shouldClearNav3StackForNotificationTap(
    stackPageCount: Int,
    topPage: RaftCmpPageArgs?,
    notificationEvent: JSONObject,
): Boolean {
    if (stackPageCount <= 1) return false
    val target = notificationEvent.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET)
    if (target == RaftCmpActivity.NOTIFICATION_TARGET_ACTIVITY || target == RaftCmpActivity.NOTIFICATION_TARGET_APP) {
        return true
    }
    if (topPage == null || topPage.pageName != RaftCmpActivity.PAGE_THREAD) return true
    val payloadText =
        (topPage.pageData["payload"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return true
    val topPayload = runCatching { JSONObject(payloadText) }.getOrNull() ?: return true
    val topSurfaceKind = topPayload.optNonNullString("surfaceKind").ifEmpty { "channel" }
    val topTimelineIds =
        listOf(
            topPayload.optNonNullString("streamChannelId"),
            topPayload.optNonNullString("sourceThreadId"),
            topPayload.optNonNullString("threadId"),
        ).filterTo(mutableSetOf()) { it.isNotEmpty() }

    val taskConversationId =
        notificationEvent.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TASK_CONVERSATION_CHANNEL_ID)
    if (taskConversationId.isNotEmpty()) {
        return taskConversationId !in topTimelineIds
    }

    val kind = notificationEvent.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_KIND)
    val threadId = notificationEvent.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID)
    val channelId = notificationEvent.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_CHANNEL_ID)
    val parentChannelId = notificationEvent.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_CHANNEL_ID)
    val parentMessageId = notificationEvent.optNonNullString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_MESSAGE_ID)

    if (kind == "thread" || (parentChannelId.isNotEmpty() && parentMessageId.isNotEmpty())) {
        if (topSurfaceKind != "thread") return true
        if (threadId.isNotEmpty() && threadId in topTimelineIds) return false
        val topParentChannelId = topPayload.optNonNullString("parentChannelId")
        val topParentMessageId =
            topPayload.optNonNullString("parentMessageId")
                .ifEmpty { topPayload.optNonNullString("originParentMessageId") }
        val parentMatches =
            parentChannelId.isNotEmpty() &&
                parentMessageId.isNotEmpty() &&
                topParentChannelId == parentChannelId &&
                topParentMessageId == parentMessageId
        return !parentMatches
    }

    if (topSurfaceKind == "thread") return true
    val targetIds = listOf(threadId, channelId).filter { it.isNotEmpty() }
    return targetIds.none { it in topTimelineIds }
}

private val SystemNotificationLiveRouteKinds = setOf("channel", "dm", "thread")

private val SystemNotificationOptionalCopyKeys =
    listOf(
        RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_CHANNEL_ID,
        RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_CHANNEL_ID,
        RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_MESSAGE_ID,
        RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_CATEGORY,
        RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TASK_ID,
        RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TASK_CONVERSATION_CHANNEL_ID,
        RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TASK_MESSAGE_ID,
    )

/**
 * Extracts a validated opaque external-share token from an incoming app-shell `pageData` JSON
 * string when a preserved `onNewIntent` delivers Share-to-Raft into an already-live shell.
 * Rejects any forbidden content/auth fields, matching `ExternalShareLaunch.externalShareLaunchRequestOrNull`.
 */
internal fun externalShareTokenFromPageDataOrNull(pageDataText: String?): String? {
    val raw = pageDataText?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    if (json.optString("intent").trim() != AndroidExternalShareIntent) return null
    if (ExternalShareForbiddenIncomingPageDataKeys.any(json::has)) return null
    val token = json.optString(AndroidExternalShareTokenKey).trim()
    return token.takeIf(AndroidExternalShareInbox::isSafeToken)
}

internal fun shouldOpenDownloadCenterFromPageData(pageDataText: String?): Boolean {
    val raw = pageDataText?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return false
    return json.optBoolean(RaftCmpActivity.KEY_APP_SHELL_OPEN_DOWNLOAD_CENTER, false)
}

private val ExternalShareForbiddenIncomingPageDataKeys =
    listOf(
        "text",
        "subject",
        "items",
        "attachments",
        "targets",
        "envelope",
        "accessToken",
        "refreshToken",
    )

/** Which way the shell window got to its first frame, for [raftNewWindowFirstFrameLine]. */
internal enum class RaftNewWindowPath(val wireName: String) {
    /** A new Activity (a new document task). */
    Created("created"),

    /** An existing window of that server, rebuilt on the new Intent. */
    Reused("reused"),
}

/**
 * The diagnostics line for the first drawn frame of a shell window that a server switch opened:
 * how long after the tap ([tapEpochMillis], wall clock, from the page data) the window first drew.
 * Null without a tap (any other window or page) or for a clock that went backwards.
 */
internal fun raftNewWindowFirstFrameLine(
    tapEpochMillis: Long,
    nowEpochMillis: Long,
    path: RaftNewWindowPath,
    page: String,
): String? {
    if (tapEpochMillis <= 0L) return null
    val elapsed = nowEpochMillis - tapEpochMillis
    if (elapsed < 0L) return null
    return "app_shell_new_window_first_frame ms=$elapsed path=${path.wireName} page=$page"
}

/**
 * The host window's colour before the page draws: the cream splash colour only behind the light
 * Home cold-start splash; otherwise the canvas the page paints (light or dark, the server theme's).
 */
internal fun raftHostWindowBackgroundArgb(
    dark: Boolean,
    homeSplash: Boolean,
    canvasArgb: Int,
    splashArgb: Int,
): Int = if (!dark && homeSplash) splashArgb else canvasArgb

/** A host window counts as shown when it is started and its decor view is shown. */
internal fun raftHostWindowVisible(state: Lifecycle.State, decorShown: Boolean): Boolean =
    state.isAtLeast(Lifecycle.State.STARTED) && decorShown
