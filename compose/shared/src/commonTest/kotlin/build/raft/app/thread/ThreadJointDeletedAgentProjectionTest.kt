package build.raft.app.thread

import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.RaftJointActorRefStore
import build.raft.app.data.ResolvedActor
import build.raft.app.model.MemberKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #triage:#785 (`slock#18476` + `slock#18482`): a deleted remote agent in a joint channel resolved
 * with `deletedAt` renders identically to a local deleted agent (dimmed avatar, DELETED badge, no
 * profile/mention chrome, no live status dot), and v1 persisted actor rows predating `deletedAt`
 * are bypassed on upgrade to v2.
 */
class ThreadJointDeletedAgentProjectionTest {
    private val remoteAgentId = "0b6f7d1e-6666-4e4e-9b9b-000000000006"
    private val deletedAt = "2026-12-07T02:27:00.000Z"

    private fun baseRemoteAgentMessage() =
        RaftThreadMessageItem(
            id = "msg-1",
            authorId = remoteAgentId,
            authorName = "PeerBot",
            authorHandle = "peerbot",
            authorKind = "agent",
            body = "hello from peer server",
        )

    @Test
    fun resolvedDeletedAtMarksRemoteAgentMessageAsDeleted() {
        val liveActor =
            ResolvedActor(
                kind = MemberKind.Agent,
                id = remoteAgentId,
                homeServerId = "server-b",
                name = "peerbot",
                displayName = "PeerBot",
                avatarUrl = "https://cdn.test/peer.webp",
                gravatarHash = null,
                deletedAt = null,
            )
        val liveMessage = baseRemoteAgentMessage().withJointAuthorDeletedAt(liveActor)
        assertFalse(liveMessage.isDeletedThreadAuthor())
        assertNull(liveMessage.threadAuthorBadgeLabel())
        assertTrue(liveMessage.canOpenThreadAuthorProfile())
        assertNotNull(liveMessage.threadAuthorMentionTarget())
        assertTrue(liveMessage.showsAgentStatusIndicator())

        val deletedActor = liveActor.copy(deletedAt = deletedAt)
        val deletedMessage = baseRemoteAgentMessage().withJointAuthorDeletedAt(deletedActor)
        assertTrue(deletedMessage.isDeletedThreadAuthor())
        assertEquals("DELETED", deletedMessage.threadAuthorBadgeLabel())
        assertFalse(deletedMessage.canOpenThreadAuthorProfile())
        assertNull(deletedMessage.threadAuthorMentionTarget())
        assertFalse(deletedMessage.showsAgentStatusIndicator())
    }

    @Test
    fun humanResolvedActorNeverMarksMessageAsDeletedAgent() {
        val humanActor =
            ResolvedActor(
                kind = MemberKind.Human,
                id = "0b6f7d1e-5555-4e4e-9b9b-000000000005",
                homeServerId = "server-b",
                name = "alice",
                displayName = "Alice",
                avatarUrl = null,
                gravatarHash = null,
                deletedAt = deletedAt,
            )
        val message =
            baseRemoteAgentMessage()
                .copy(authorId = humanActor.id, authorKind = "human")
                .withJointAuthorDeletedAt(humanActor)
        assertFalse(message.isDeletedThreadAuthor())
        assertNull(message.threadAuthorBadgeLabel())
    }

    @Test
    fun jointActorRefStoreV2PersistsDeletedAtIgnoresV1AndSupportsRemove() {
        val prefs = InMemoryRaftKeyValueStore()
        val serverId = "server-a"
        val ownerKey = "https://api.raft.build|user-1"
        // Legacy v1 cache predating deletedAt must not hydrate into v2 store.
        prefs.putString(
            "raft:joint-actor-refs:v1:server:$serverId",
            """{"owner":"$ownerKey","actors":{"$remoteAgentId":{"kind":"agent","id":"$remoteAgentId","homeServerId":"server-b","name":"peerbot"}}}""",
        )
        val store = RaftJointActorRefStore(prefs)
        assertTrue(store.readServer(serverId, ownerKey).isEmpty())

        val deletedActor =
            ResolvedActor(
                kind = MemberKind.Agent,
                id = remoteAgentId,
                homeServerId = "server-b",
                name = "peerbot",
                displayName = "PeerBot",
                avatarUrl = "https://cdn.test/peer.webp",
                gravatarHash = null,
                deletedAt = deletedAt,
            )
        store.record(serverId, ownerKey, listOf(deletedActor))

        val reloaded = RaftJointActorRefStore(prefs)
        assertEquals(deletedAt, reloaded.readServer(serverId, ownerKey)[remoteAgentId]?.deletedAt)

        reloaded.remove(serverId, ownerKey, listOf(remoteAgentId))
        assertNull(RaftJointActorRefStore(prefs).readServer(serverId, ownerKey)[remoteAgentId])
    }
}
