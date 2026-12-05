package build.raft.app.shared

import androidx.lifecycle.Lifecycle
import build.raft.app.cmp.host.RaftCmpPageArgs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hands f0be77a8 (HUAWEI CMU-AL10, Android 16, Multiple app windows): a server switch to a server
 * whose window already existed brought that stopped window forward with a new Intent, and the
 * host recreated itself inside onNewIntent. The page composed, but the window stayed white until
 * the app went to the background and back. The rebuild now waits for the resume that follows.
 */
class RaftHostNewIntentRecreateTest {
    @Test
    fun aNewIntentBelowResumedRebuildsOnTheNextResume() {
        assertFalse(raftHostRecreatesOnNewIntentNow(Lifecycle.State.CREATED))
        assertFalse(raftHostRecreatesOnNewIntentNow(Lifecycle.State.STARTED))
    }

    @Test
    fun aResumedHostRebuildsAtOnce() {
        assertTrue(raftHostRecreatesOnNewIntentNow(Lifecycle.State.RESUMED))
    }

    @Test
    fun externalLinkRevealPreservesOnlyAnAlreadyRunningAppShell() {
        assertTrue(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_APP_SHELL,
                incomingPageName = RaftCmpActivity.PAGE_APP_SHELL,
                preserveRequested = true,
            )
        )
        // Normal onNewIntent (notification tap, server switch, explicit page data) still rebuilds.
        assertFalse(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_APP_SHELL,
                incomingPageName = RaftCmpActivity.PAGE_APP_SHELL,
                preserveRequested = false,
            )
        )
        // Login or another non-shell host must still rebuild into the app shell.
        assertFalse(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_LOGIN,
                incomingPageName = RaftCmpActivity.PAGE_APP_SHELL,
                preserveRequested = true,
            )
        )
        assertFalse(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_APP_SHELL,
                incomingPageName = RaftCmpActivity.PAGE_LOGIN,
                preserveRequested = true,
            )
        )
        // A prior non-preserve onNewIntent already queued a rebuild on resume: do not skip it.
        assertFalse(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_APP_SHELL,
                incomingPageName = RaftCmpActivity.PAGE_APP_SHELL,
                preserveRequested = true,
                recreatePending = true,
            )
        )
    }

    @Test
    fun externalShareTokenParserExtractsOpaqueTokenAndRejectsForbiddenPayloadKeys() {
        assertEquals(
            "opaque-token_1234567890",
            externalShareTokenFromPageDataOrNull(
                """{"intent":"open_share_to_raft","externalShareToken":"opaque-token_1234567890"}"""
            )
        )
        assertNull(
            externalShareTokenFromPageDataOrNull(
                """{"intent":"open_share_to_raft","externalShareToken":"opaque-token_1234567890","text":"raw"}"""
            )
        )
        assertNull(
            externalShareTokenFromPageDataOrNull(
                """{"intent":"open_share_to_raft","externalShareToken":"../../bad"}"""
            )
        )
        assertNull(
            externalShareTokenFromPageDataOrNull(
                """{"intent":"open_thread","externalShareToken":"opaque-token_1234567890"}"""
            )
        )
        assertNull(externalShareTokenFromPageDataOrNull("{}"))
        assertNull(externalShareTokenFromPageDataOrNull(null))
    }

    @Test
    fun notificationTapPreservesLiveShellOnlyWhenObserverReadyAndShellMatches() {
        assertTrue(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_APP_SHELL,
                incomingPageName = RaftCmpActivity.PAGE_APP_SHELL,
                preserveRequested = true,
                recreatePending = false,
                hostAttached = true,
                notificationOpenEventPresent = true,
                notificationOpenReady = true,
                currentShellInstanceId = DEFAULT_ANDROID_SHELL_INSTANCE_ID,
                incomingShellInstanceId = DEFAULT_ANDROID_SHELL_INSTANCE_ID,
            )
        )
        // Observer not mounted yet: must fall back to recreate so the target is not dropped.
        assertFalse(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_APP_SHELL,
                incomingPageName = RaftCmpActivity.PAGE_APP_SHELL,
                preserveRequested = true,
                hostAttached = true,
                notificationOpenEventPresent = true,
                notificationOpenReady = false,
                currentShellInstanceId = DEFAULT_ANDROID_SHELL_INSTANCE_ID,
                incomingShellInstanceId = DEFAULT_ANDROID_SHELL_INSTANCE_ID,
            )
        )
        // Host not attached yet: fall back to recreate.
        assertFalse(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_APP_SHELL,
                incomingPageName = RaftCmpActivity.PAGE_APP_SHELL,
                preserveRequested = true,
                hostAttached = false,
                notificationOpenEventPresent = true,
                notificationOpenReady = true,
            )
        )
        // Mismatched multi-shell instance id: do not deliver into the wrong window.
        assertFalse(
            shouldPreserveLiveAppShellOnNewIntent(
                currentPageName = RaftCmpActivity.PAGE_APP_SHELL,
                incomingPageName = RaftCmpActivity.PAGE_APP_SHELL,
                preserveRequested = true,
                hostAttached = true,
                notificationOpenEventPresent = true,
                notificationOpenReady = true,
                currentShellInstanceId = "slock://shell/env/acct/server-a",
                incomingShellInstanceId = "slock://shell/env/acct/server-b",
            )
        )
    }

    @Test
    fun systemNotificationReadinessRefCountsOverlappingRecreatePerShell() {
        AndroidSystemNotificationOpenReadiness.resetForTest()
        try {
            assertFalse(AndroidSystemNotificationOpenReadiness.isReady("shell-a"))
            AndroidSystemNotificationOpenReadiness.onReady("shell-a")
            assertTrue(AndroidSystemNotificationOpenReadiness.isReady("shell-a"))
            assertFalse(AndroidSystemNotificationOpenReadiness.isReady("shell-b"))

            // Overlapping recreate: new instance mounts before old instance disposes.
            AndroidSystemNotificationOpenReadiness.onReady("shell-a")
            AndroidSystemNotificationOpenReadiness.onNotReady("shell-a")
            assertTrue(AndroidSystemNotificationOpenReadiness.isReady("shell-a"))

            AndroidSystemNotificationOpenReadiness.onNotReady("shell-a")
            assertFalse(AndroidSystemNotificationOpenReadiness.isReady("shell-a"))
        } finally {
            AndroidSystemNotificationOpenReadiness.resetForTest()
        }
    }

    @Test
    fun systemNotificationEventParserHandlesConversationActivityAppAndRejectsIncomplete() {
        val threadEvent =
            systemNotificationOpenEventFromPageDataOrNull(
                JSONObject()
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, "server-2")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID, "thread-9")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_CHANNEL_ID, "thread-9")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID, "reply-42")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_CHANNEL_ID, "chan-1")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_MESSAGE_ID, "parent-7")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_KIND, "thread")
                    .toString()
            )
        assertNotNull(threadEvent)
        assertEquals("server-2", threadEvent!!.getString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID))
        assertEquals("thread-9", threadEvent.getString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID))
        assertEquals("reply-42", threadEvent.getString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID))
        assertEquals("chan-1", threadEvent.getString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_CHANNEL_ID))
        assertEquals("parent-7", threadEvent.getString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_MESSAGE_ID))
        assertEquals("thread", threadEvent.getString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_KIND))

        val activityEvent =
            systemNotificationOpenEventFromPageDataOrNull(
                JSONObject()
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, "server-2")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET, RaftCmpActivity.NOTIFICATION_TARGET_ACTIVITY)
                    .toString()
            )
        assertNotNull(activityEvent)
        assertEquals(
            RaftCmpActivity.NOTIFICATION_TARGET_ACTIVITY,
            activityEvent!!.getString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET)
        )

        val appEvent =
            systemNotificationOpenEventFromPageDataOrNull(
                JSONObject()
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, "server-3")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET, RaftCmpActivity.NOTIFICATION_TARGET_APP)
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_APP_ID, "app-42")
                    .toString()
            )
        assertNotNull(appEvent)
        assertEquals("app-42", appEvent!!.getString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_APP_ID))

        // Missing kind or serverId must return null so legacy/incomplete payloads fall back to recreate.
        assertNull(
            systemNotificationOpenEventFromPageDataOrNull(
                JSONObject()
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, "server-2")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID, "chan-1")
                    .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID, "msg-1")
                    .toString()
            )
        )
        assertNull(systemNotificationOpenEventFromPageDataOrNull("{}"))
    }

    @Test
    fun nav3StackPreservesMatchingTopConversationAndClearsUnrelatedPages() {
        val channelTopPage =
            RaftCmpPageArgs(
                pageName = RaftCmpActivity.PAGE_THREAD,
                pageData =
                    JsonObject(
                        mapOf(
                            "payload" to
                                JsonPrimitive(
                                    JSONObject()
                                        .put("surfaceKind", "channel")
                                        .put("sourceThreadId", "chan-1")
                                        .put("streamChannelId", "chan-1")
                                        .toString()
                                )
                        )
                    )
            )
        val sameChannelNotif =
            JSONObject()
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, "server-1")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID, "chan-1")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_CHANNEL_ID, "chan-1")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID, "msg-2")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_KIND, "channel")
        val otherChannelNotif =
            JSONObject()
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, "server-2")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID, "chan-2")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_CHANNEL_ID, "chan-2")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID, "msg-9")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_KIND, "channel")
        val activityNotif =
            JSONObject()
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, "server-1")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET, RaftCmpActivity.NOTIFICATION_TARGET_ACTIVITY)

        // Shell only: never clears.
        assertFalse(shouldClearNav3StackForNotificationTap(1, null, otherChannelNotif))
        // Same conversation on top: keep so intake jumps to anchor in place.
        assertFalse(shouldClearNav3StackForNotificationTap(2, channelTopPage, sameChannelNotif))
        // Different / cross-server conversation on top: clear so shell uncovers and Back returns to Home.
        assertTrue(shouldClearNav3StackForNotificationTap(2, channelTopPage, otherChannelNotif))
        // Activity target with conversation on top: clear so shell uncovers and switches to Activity tab.
        assertTrue(shouldClearNav3StackForNotificationTap(2, channelTopPage, activityNotif))

        // Reply thread matching by parentChannelId + parentMessageId keeps stack.
        val replyTopPage =
            RaftCmpPageArgs(
                pageName = RaftCmpActivity.PAGE_THREAD,
                pageData =
                    JsonObject(
                        mapOf(
                            "payload" to
                                JsonPrimitive(
                                    JSONObject()
                                        .put("surfaceKind", "thread")
                                        .put("parentChannelId", "chan-1")
                                        .put("parentMessageId", "parent-7")
                                        .toString()
                                )
                        )
                    )
            )
        val sameReplyNotif =
            JSONObject()
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID, "server-1")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID, "thread-9")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_CHANNEL_ID, "chan-1")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_PARENT_MESSAGE_ID, "parent-7")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_MESSAGE_ID, "reply-42")
                .put(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_KIND, "thread")
        assertFalse(shouldClearNav3StackForNotificationTap(3, replyTopPage, sameReplyNotif))
        assertTrue(shouldClearNav3StackForNotificationTap(3, channelTopPage, sameReplyNotif))
    }
}
