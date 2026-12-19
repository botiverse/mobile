package build.raft.app

import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.ThreadId
import build.raft.app.settings.agentDmLinkComposerDraftKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * `?intent=dm&draft=hello` (`botiverse/slock#19569`): the preset fills the DM's composer draft only
 * when that draft has no text, as web's `AgentDmLinkIntent` (`setDraft` only for an empty draft).
 */
class AgentDmLinkDraftPresetTest {
    private val preset = "Hi! Here's something I'd like to do with you:"

    private fun dm(channelId: String = "dm-1") =
        HomeDirectMessageRow(
            threadId = ThreadId(channelId),
            channelId = ChannelId(channelId),
            kind = ConversationKind.DirectMessage,
            name = "agent-1",
            directMessagePeerType = "agent",
            presenceMemberId = MemberId("agent-1"),
        )

    @Test
    fun presetFillsAnEmptyDmDraftThatTheDmComposerThenShows() {
        val persistSlice = SharedThreadComposerDraftPersistSlice(SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore()))
        val draftKey = assertNotNull(agentDmLinkComposerDraftKey(dm()))
        assertTrue(draftKey.startsWith("send=dm-1|parent=_|"), draftKey)

        assertTrue(persistSlice.fillEmptyDraftText(draftKey, preset, serverId = "server-1"))

        val store = SharedThreadComposerDraftStore(persistSlices = listOf(persistSlice))
        store.dispatch(
            SharedThreadComposerDraftIntent.Start(
                composer = RaftThreadComposerPayload(instanceId = "composer-dm"),
                draftKey = draftKey,
            )
        )
        assertEquals(preset, store.state.value.seedText)
    }

    @Test
    fun presetLeavesADraftThePersonAlreadyTypedAlone() {
        val persistence = SharedThreadComposerDraftPersistence(InMemoryRaftKeyValueStore())
        val persistSlice = SharedThreadComposerDraftPersistSlice(persistence)
        val draftKey = assertNotNull(agentDmLinkComposerDraftKey(dm()))
        val store = SharedThreadComposerDraftStore(persistSlices = listOf(persistSlice))
        store.dispatch(
            SharedThreadComposerDraftIntent.Start(
                composer = RaftThreadComposerPayload(instanceId = "composer-dm"),
                draftKey = draftKey,
            )
        )
        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "my own words"))

        assertFalse(persistSlice.fillEmptyDraftText(draftKey, preset, serverId = "server-1"))
        assertEquals("my own words", persistence.read(draftKey)?.text)
    }
}
