package build.raft.app.data.realtime

import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.MessageNew
import build.raft.app.model.RealtimeEvent

/**
 * slock#19646 (#raft-architecture:#67): the server sends `dm:new` and the `message:new` of a reply in a followed
 * thread or task under a private channel or a DM to the person's `user:<id>` room, which spans all their servers, so
 * one server's socket also gets those of the person's other servers. Each now names its server (`dm:new` `serverId`,
 * `conversationContext.serverId`). Returns that server when it is not [connectionServerId]: the event creates no DM,
 * unread or thread/task reply on this server. Null when it names this server or no server (an older server: taken as
 * this one's, as web `isFromAnotherServer`).
 */
fun RealtimeEvent.otherServerIdOrNull(connectionServerId: String): String? {
    val named =
        when (this) {
            is DirectMessageCreated -> serverId?.value
            is MessageNew -> message.conversationContext?.serverId?.value
            else -> null
        }?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val connection = connectionServerId.trim().takeIf(String::isNotEmpty) ?: return null
    return named.takeIf { it != connection }
}
