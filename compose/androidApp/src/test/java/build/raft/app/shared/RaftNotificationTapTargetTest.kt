package build.raft.app.shared

import android.app.Application
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Where a notification tap lands (slock docs/contracts/notifications.md §4.5): the conversation of
 * its legacy fields or its `route`, else its server's Activity (reminder / notice / test, agent).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RaftNotificationTapTargetTest {
    @Test
    fun anAgentRouteOpensActivityOnTheRoutesServer() {
        val pageData =
            requireNotNull(
                RaftCmpActivity.buildNotificationTapAppShellPageData(
                    JSONObject()
                        .put("serverId", "server-2")
                        .put("category", "agent_attention")
                        .put("route", """{"type":"agent","serverId":"server-3","agentId":"a1"}""")
                )
            )
        assertEquals("server-3", pageData.optString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID))
        assertEquals("activity", pageData.optString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET))
    }

    @Test
    fun aRouteWithAConversationOpensThatConversation() {
        val pageData =
            requireNotNull(
                RaftCmpActivity.buildNotificationTapAppShellPageData(
                    JSONObject()
                        .put("serverId", "server-2")
                        .put("conversationId", "dm-1")
                        .put("route", """{"type":"dm","serverId":"server-2","channelId":"dm-1","messageId":"m-1"}""")
                )
            )
        assertEquals("server-2", pageData.optString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID))
        assertEquals("dm-1", pageData.optString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_THREAD_ID))
        assertFalse(pageData.has(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET))
    }

    @Test
    fun anAppRouteOpensTheInstalledAppDetailOnTheRoutesServer() {
        val pageData =
            requireNotNull(
                RaftCmpActivity.buildNotificationTapAppShellPageData(
                    JSONObject()
                        .put("id", "app_permission_update:inst-1:abc")
                        .put("serverId", "server-2")
                        .put("category", "system_notice")
                        .put("route", """{"type":"app","serverId":"server-3","appId":"app-42"}""")
                )
            )
        assertEquals("server-3", pageData.optString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_SERVER_ID))
        assertEquals(RaftCmpActivity.NOTIFICATION_TARGET_APP, pageData.optString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_TARGET))
        assertEquals("app-42", pageData.optString(RaftCmpActivity.KEY_APP_SHELL_NOTIFICATION_APP_ID))
    }

    @Test
    fun unreadNotificationLaunchIntentRequestsLiveShellPreservationForSelfContainedTargets() {
        val context = RuntimeEnvironment.getApplication()
        val channelIntent =
            AndroidUnreadNotificationPoster.unreadNotificationLaunchIntent(
                context = context,
                request =
                    JSONObject()
                        .put("serverId", "server-1")
                        .put("threadId", "chan-1")
                        .put("channelId", "chan-1")
                        .put("messageId", "msg-1")
                        .put("kind", "channel"),
                multiShellHostEnabled = false,
                currentOwner = null,
                appTasksProvider = { emptyList() },
            )
        assertNotNull(channelIntent)
        assertTrue(channelIntent!!.getBooleanExtra(RaftCmpActivity.KEY_PRESERVE_LIVE_SHELL_ON_NEW_INTENT, false))

        val activityIntent =
            AndroidUnreadNotificationPoster.unreadNotificationLaunchIntent(
                context = context,
                request =
                    JSONObject()
                        .put("serverId", "server-2")
                        .put("category", "agent_attention")
                        .put("route", """{"type":"agent","serverId":"server-3","agentId":"a1"}"""),
                multiShellHostEnabled = false,
                currentOwner = null,
                appTasksProvider = { emptyList() },
            )
        assertNotNull(activityIntent)
        assertTrue(activityIntent!!.getBooleanExtra(RaftCmpActivity.KEY_PRESERVE_LIVE_SHELL_ON_NEW_INTENT, false))

        // Legacy payload missing kind cannot be delivered through the live event bus, so it stays recreate-safe.
        val legacyIntent =
            AndroidUnreadNotificationPoster.unreadNotificationLaunchIntent(
                context = context,
                request =
                    JSONObject()
                        .put("serverId", "server-1")
                        .put("threadId", "chan-1")
                        .put("messageId", "msg-1"),
                multiShellHostEnabled = false,
                currentOwner = null,
                appTasksProvider = { emptyList() },
            )
        assertNotNull(legacyIntent)
        assertFalse(legacyIntent!!.getBooleanExtra(RaftCmpActivity.KEY_PRESERVE_LIVE_SHELL_ON_NEW_INTENT, false))
    }

    @Test
    fun aGroupSummaryOpensItsOnlyConversationAndNothingForSeveral() {
        val context = RuntimeEnvironment.getApplication()
        fun entry(id: Int) =
            UnreadSummaryEntry(
                notificationId = id,
                channelId = AndroidUnreadNotificationPoster.UNREAD_DM_NOTIFICATION_CHANNEL_ID,
                title = "Conversation $id",
                latestLine = "Hello",
                count = 1,
                postedAtMillis = 1_000L,
                contentIntent =
                    android.app.PendingIntent.getActivity(
                        context,
                        id,
                        android.content.Intent("open-$id"),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                    ),
            )
        val only = entry(1001)
        assertEquals(only.contentIntent, AndroidUnreadNotificationPoster.unreadSummaryContentIntent(listOf(only)))
        assertEquals(null, AndroidUnreadNotificationPoster.unreadSummaryContentIntent(listOf(only, entry(1002))))
    }
}
