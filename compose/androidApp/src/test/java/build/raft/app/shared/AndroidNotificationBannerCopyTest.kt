package build.raft.app.shared

import android.app.Application
import android.app.Notification
import androidx.core.app.NotificationCompat
import build.raft.app.data.PushPreviewMode
import build.raft.app.data.RaftNotificationLocalization
import build.raft.app.data.buildSystemUnreadNotificationRequestFromPush
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.ServerId
import build.raft.app.push.raftFcmUnreadNotificationRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Banner copy in the Android tray (slock docs/contracts/notifications.md §1.5, Android row of the copy
 * spec; FCM transport fcm.ts and mobile socket mobileSocket.ts @ fbc091209976f3d22d58f0cc65e330599c45bccf):
 * title = the conversation, subtitle = `setSubText`, body in a MessagingStyle line per message,
 * localization keys in the device language with the English fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidNotificationBannerCopyTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun aJoinedTitleIsSplitAndTheSubtitleIsTheSubText() {
        // FCM to an app of key set 1 / 2, and the mobile socket: `title · subtitle`.
        val joined = build(fcm("title" to "Thread in #general · Acme", "subtitle" to "Acme"))
        assertEquals("Thread in #general", joined.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_TITLE))
        // On Android 12+ (SDK 34), MessagingStyle ConversationLayout hides setSubText, so a non-DM
        // conversationTitle includes the subtitle to keep the server label visible on standalone cards.
        assertEquals("Thread in #general · Acme", titleOf(joined))
        assertEquals("Acme", joined.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertEquals("Acme", joined.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))
        // FCM to key set 3: the plain title and the subtitle on its own.
        val plain = build(fcm("title" to "Thread in #general", "subtitle" to "Acme"))
        assertEquals("Thread in #general", plain.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_TITLE))
        assertEquals("Thread in #general · Acme", titleOf(plain))
        assertEquals("Acme", plain.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertEquals("Acme", plain.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))
        // A receiver of one server: no subtitle or server name at all.
        val singleServer = build(fcm())
        assertEquals("#general", titleOf(singleServer))
        assertNull(singleServer.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        assertNull(singleServer.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))
    }

    @Test
    fun serverNameExtractsFromTaskSubtitlesWithoutMisreadingSingleServerChannel() {
        val dmTaskMulti =
            build(
                fcm(
                    "category" to "task_status",
                    "title" to "#4 Stamp record",
                    "body" to "Edgar changed title",
                    "subtitle" to "DM · Raft",
                    "subtitleKey" to "push.subtitle.dm_server",
                    "subtitleArgs" to """["Raft"]"""
                )
            )
        assertEquals("Raft", dmTaskMulti.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))

        val channelTaskMulti =
            build(
                fcm(
                    "category" to "task_status",
                    "title" to "#4 Stamp record",
                    "body" to "Edgar changed title",
                    "subtitle" to "#general · Raft"
                )
            )
        assertEquals("Raft", channelTaskMulti.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))

        val dmTaskSingle =
            build(
                fcm(
                    "category" to "task_status",
                    "title" to "#4 Stamp record",
                    "body" to "Edgar changed title",
                    "subtitle" to "DM",
                    "subtitleKey" to "push.subtitle.dm"
                )
            )
        assertNull(dmTaskSingle.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))

        val channelTaskSingle =
            build(
                fcm(
                    "category" to "task_status",
                    "title" to "#4 Stamp record",
                    "body" to "Edgar changed title",
                    "subtitle" to "#general"
                )
            )
        assertNull(channelTaskSingle.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))

        val loungeTaskMulti =
            build(
                fcm(
                    "category" to "task_status",
                    "title" to "#4 Stamp record",
                    "body" to "Edgar changed title",
                    "subtitle" to "Tenny’s Lounge · Raft",
                    "subtitleKey" to "push.subtitle.lounge_server",
                    "subtitleArgs" to """["Tenny","Raft"]"""
                )
            )
        assertEquals("Tenny’s Lounge · Raft", loungeTaskMulti.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertEquals("Raft", loungeTaskMulti.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))

        val loungeTaskSingle =
            build(
                fcm(
                    "category" to "task_status",
                    "title" to "#4 Stamp record",
                    "body" to "Edgar changed title",
                    "subtitle" to "Tenny · QA’s Lounge",
                    "subtitleKey" to "push.subtitle.lounge",
                    "subtitleArgs" to """["Tenny · QA"]"""
                )
            )
        assertEquals("Tenny · QA’s Lounge", loungeTaskSingle.extras.getCharSequence(Notification.EXTRA_SUB_TEXT).toString())
        assertNull(loungeTaskSingle.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_SERVER_NAME))
    }

    @Test
    fun loungeTitleKeysRenderWithAgentName() {
        val lounge =
            build(
                fcm(
                    "title" to "Tenny’s Lounge",
                    "titleKey" to "push.title.lounge",
                    "titleArgs" to """["Tenny"]""",
                    "subtitle" to "Acme"
                )
            )
        assertEquals("Tenny’s Lounge", lounge.extras.getString(AndroidUnreadNotificationGrouping.EXTRA_TITLE))
        assertEquals("Tenny’s Lounge · Acme", titleOf(lounge))

        val loungeThread =
            build(
                fcm(
                    "category" to "thread",
                    "title" to "Thread in Tenny’s Lounge",
                    "titleKey" to "push.title.thread_in_lounge",
                    "titleArgs" to """["Tenny"]"""
                )
            )
        assertEquals("Thread in Tenny’s Lounge", titleOf(loungeThread))

        val loungeTask =
            build(
                fcm(
                    "category" to "task_status",
                    "title" to "Task in Tenny’s Lounge",
                    "titleKey" to "push.title.task_in_lounge",
                    "titleArgs" to """["Tenny"]"""
                )
            )
        assertEquals("Task in Tenny’s Lounge", titleOf(loungeTask))
    }

    @Test
    fun mcpRevokeAndDeclineNoticesRenderFromKeySet6Keys() {
        val revoked =
            build(
                fcm(
                    "category" to "agent",
                    "title" to "fallback title",
                    "body" to "fallback body",
                    "titleKey" to "push.title.mcp_agent_app_revoked",
                    "titleArgs" to """["Penny","Notion"]""",
                    "bodyKey" to "push.body.mcp_agent_app_revoked",
                    "bodyArgs" to """["Ada","Notion","Penny","Acme"]"""
                )
            )
        assertEquals("Penny can no longer use Notion", titleOf(revoked))
        assertEquals("Ada turned off Notion for Penny on Acme.", bodyOf(revoked))

        val declined =
            build(
                fcm(
                    "category" to "agent",
                    "title" to "fallback title",
                    "body" to "fallback body",
                    "titleKey" to "push.title.mcp_account_request_declined",
                    "titleArgs" to """["Bob","Notion","Penny"]""",
                    "bodyKey" to "push.body.mcp_account_request_declined",
                    "bodyArgs" to """["Penny","Acme"]"""
                )
            )
        assertEquals("Bob didn’t share their Notion account with Penny", titleOf(declined))
        assertEquals("Penny asked on Acme and won’t ask them again for now.", bodyOf(declined))
    }

    @Test
    fun appRemovedByMakerNoticeRendersFromKeySet7Keys() {
        val removed =
            build(
                fcm(
                    "category" to "agent",
                    "title" to "fallback title",
                    "body" to "fallback body",
                    "titleKey" to "push.title.app_removed_by_maker",
                    "titleArgs" to """["Notion"]""",
                    "bodyKey" to "push.body.app_removed_by_maker",
                    "bodyArgs" to "[]"
                )
            )
        assertEquals("Notion was removed by its maker", titleOf(removed))
        assertEquals(
            "It no longer has access to this server: its sign-ins, agent logins and bot have ended.",
            bodyOf(removed)
        )
    }

    @Test
    fun sharedMcpSignInAgainNoticeRendersFromKeySet8KeysWithRepeatedArg() {
        val signInAgain =
            build(
                fcm(
                    "category" to "system_notice",
                    "title" to "fallback title",
                    "body" to "fallback body",
                    "titleKey" to "push.title.mcp_sign_in_again",
                    "titleArgs" to """["Notion"]""",
                    "bodyKey" to "push.body.mcp_shared_sign_in_again",
                    "bodyArgs" to """["Acme","Notion"]"""
                )
            )
        assertEquals("Sign in to Notion again", titleOf(signInAgain))
        assertEquals(
            "Agents on Acme can’t use Notion until someone signs in again: its sign-in was rejected. Settings › Apps › Notion.",
            bodyOf(signInAgain)
        )
    }

    private fun baseFcm(): Map<String, String> =
        mapOf(
            "serverId" to "server-1",
            "channelId" to "channel-1",
            "messageId" to "message-1",
            "kind" to "channel",
            "category" to "channel",
            "title" to "#general",
            "body" to "Alice: hello",
            "notificationKey" to "server-1:channel-1",
            "groupKey" to "server-1:channel-1"
        )

    private fun fcm(vararg pairs: Pair<String, String>): JSONObject = raftFcmUnreadNotificationRequest(baseFcm() + pairs.toMap())

    private fun build(request: JSONObject, mode: PushPreviewMode = PushPreviewMode.Full): Notification =
        AndroidUnreadNotificationPoster.buildUnreadNotification(
            context = context,
            channelId = "test-channel",
            request = request,
            previewMode = mode,
            contentIntent = null,
            whenMillis = 5_000L
        )

    private fun titleOf(notification: Notification): String =
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            ?.let { it.conversationTitle ?: it.messages.last().person?.name }
            ?.toString()
            ?: notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()

    private fun bodyOf(notification: Notification): String =
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            ?.messages
            ?.lastOrNull()
            ?.text
            ?.toString()
            ?: notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
}
