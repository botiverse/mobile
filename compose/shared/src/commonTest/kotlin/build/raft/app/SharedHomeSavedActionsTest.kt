package build.raft.app

import build.raft.app.data.InboxItem
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MessageId
import build.raft.app.settings.SavedListTopAnchorAction
import build.raft.app.settings.resolveSavedListTopAnchorAction
import build.raft.app.settings.sharedHomeSavedPermalink
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals

class SharedHomeSavedActionsTest {
    @Test
    fun savedPermalinkUsesChannelRouteForChannelMessage() {
        val item =
            InboxItem(
                key = "saved-channel",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("channel-1"),
                channelName = "general",
                lastMessageId = MessageId("message-1")
            )

        assertEquals(
            "https://app.raft.build/s/raft/channel/channel-1?msg=message-1",
            sharedHomeSavedPermalink(item, "raft")
        )
    }

    @Test
    fun savedPermalinkKeepsThreadOnParentChannelRoute() {
        val item =
            InboxItem(
                key = "saved-thread",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("thread-1"),
                channelName = "thread",
                parentChannelId = ChannelId("channel-1"),
                parentChannelName = "general",
                parentChannelKind = ConversationKind.Channel,
                parentMessageId = MessageId("parent-1"),
                latestActivityMessageId = MessageId("reply-1")
            )

        assertEquals(
            "https://app.raft.build/s/raft/channel/channel-1?msg=reply-1&thread=channel-1%3Aparent-1",
            sharedHomeSavedPermalink(item, "raft")
        )
    }

    @Test
    fun savedListTopAnchorActionDoesNothingOnInitialPopulateOrUnchangedHead() {
        assertEquals(
            SavedListTopAnchorAction.None,
            resolveSavedListTopAnchorAction(
                previousServerId = null,
                currentServerId = "srv-a",
                previousHeadKey = null,
                currentHeadKey = "saved-1",
            )
        )
        assertEquals(
            SavedListTopAnchorAction.None,
            resolveSavedListTopAnchorAction(
                previousServerId = "srv-a",
                currentServerId = "srv-a",
                previousHeadKey = "saved-1",
                currentHeadKey = "saved-1",
            )
        )
        assertEquals(
            SavedListTopAnchorAction.None,
            resolveSavedListTopAnchorAction(
                previousServerId = "srv-a",
                currentServerId = "srv-a",
                previousHeadKey = "saved-1",
                currentHeadKey = null,
            )
        )
    }

    @Test
    fun savedListTopAnchorActionKeepsTopWhenHeadChangesOnSameServer() {
        assertEquals(
            SavedListTopAnchorAction.KeepTopIfParked,
            resolveSavedListTopAnchorAction(
                previousServerId = "srv-a",
                currentServerId = "srv-a",
                previousHeadKey = "saved-6",
                currentHeadKey = "saved-1",
            )
        )
        assertEquals(
            SavedListTopAnchorAction.KeepTopIfParked,
            resolveSavedListTopAnchorAction(
                previousServerId = null,
                currentServerId = null,
                previousHeadKey = "saved-6",
                currentHeadKey = "saved-1",
            )
        )
    }

    @Test
    fun savedListTopAnchorActionResetsToTopOnServerSwitch() {
        assertEquals(
            SavedListTopAnchorAction.ResetToTop,
            resolveSavedListTopAnchorAction(
                previousServerId = "srv-a",
                currentServerId = "srv-b",
                previousHeadKey = "saved-a1",
                currentHeadKey = null,
            )
        )
        assertEquals(
            SavedListTopAnchorAction.ResetToTop,
            resolveSavedListTopAnchorAction(
                previousServerId = "srv-a",
                currentServerId = "srv-b",
                previousHeadKey = "saved-a1",
                currentHeadKey = "saved-b1",
            )
        )
    }
}
