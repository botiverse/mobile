package build.raft.app

import build.raft.app.data.RaftMessageDeliveryWarning
import build.raft.app.data.RaftMessageDeliveryWarningReason
import build.raft.app.thread.dispatch
import build.raft.app.thread.isThreadComposerAtRest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #wg-mobile-sync:#585 (slock #19639): DM delivery warnings from `POST /api/v2/messages` live in
 * composer draft state until dismissed via ×, the next send, or a conversation switch.
 */
class ThreadComposerDeliveryWarningsTest {
    private val stopped =
        RaftMessageDeliveryWarning(targetId = "a1", reason = RaftMessageDeliveryWarningReason.AgentStopped)
    private val stuck =
        RaftMessageDeliveryWarning(targetId = "a1", reason = RaftMessageDeliveryWarningReason.AgentStuckOnTool)
    private val busyOnTool =
        RaftMessageDeliveryWarning(
            targetId = "a1",
            reason = RaftMessageDeliveryWarningReason.AgentStuckOnTool,
            outputUnreported = true,
        )

    private fun startedStore(instanceId: String = "composer-1", draftKey: String = "send=dm1|parent=_|mention=dm1") =
        SharedThreadComposerDraftStore().also { store ->
            store.dispatch(
                SharedThreadComposerDraftIntent.Start(
                    composer = RaftThreadComposerPayload(instanceId = instanceId),
                    draftKey = draftKey
                )
            )
        }

    @Test
    fun aCompletedSendShowsItsDeliveryWarningsUntilDismissed() {
        val store = startedStore()
        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "ping", seedAsTask = false))
        store.dispatch(SharedThreadComposerDraftIntent.BeginSend)
        store.dispatch(SharedThreadComposerDraftIntent.CompleteSend(deliveryWarnings = listOf(stopped)))

        assertEquals(listOf(stopped), store.state.value.deliveryWarnings)

        store.dispatch(SharedThreadComposerDraftIntent.DismissDeliveryWarnings)

        assertEquals(emptyList(), store.state.value.deliveryWarnings)
    }

    @Test
    fun applyPendingMentionActionsAlsoPublishesDeliveryWarnings() {
        val store = startedStore()
        store.dispatch(SharedThreadComposerDraftIntent.ApplyPendingMentionActions(deliveryWarnings = listOf(busyOnTool)))

        assertEquals(listOf(busyOnTool), store.state.value.deliveryWarnings)
    }

    @Test
    fun theNextSendClearsDeliveryWarningsAndACleanSendLeavesThemCleared() {
        val store = startedStore()
        store.dispatch(SharedThreadComposerDraftIntent.CompleteSend(deliveryWarnings = listOf(stuck)))

        store.dispatch(SharedThreadComposerDraftIntent.Change(seedText = "again", seedAsTask = false))
        store.dispatch(SharedThreadComposerDraftIntent.BeginSend)
        assertEquals(emptyList(), store.state.value.deliveryWarnings, "web clears deliveryWarnings as a send starts")

        store.dispatch(SharedThreadComposerDraftIntent.CompleteSend())
        store.dispatch(SharedThreadComposerDraftIntent.CompleteSend(deliveryWarnings = emptyList()))
        assertEquals(emptyList(), store.state.value.deliveryWarnings)
    }

    @Test
    fun switchingConversationsDropsDeliveryWarnings() {
        val store = startedStore()
        store.dispatch(SharedThreadComposerDraftIntent.CompleteSend(deliveryWarnings = listOf(stopped)))

        store.dispatch(
            SharedThreadComposerDraftIntent.Start(
                composer = RaftThreadComposerPayload(instanceId = "composer-2"),
                draftKey = "send=dm2|parent=_|mention=dm2"
            )
        )

        assertEquals(emptyList(), store.state.value.deliveryWarnings)
    }

    @Test
    fun warningPriorityMatchesWebMessageInput() {
        assertNull(threadComposerDeliveryWarningKind(emptyList()))
        assertEquals(ThreadComposerDeliveryWarningKind.AgentStopped, threadComposerDeliveryWarningKind(listOf(stopped)))
        assertEquals(ThreadComposerDeliveryWarningKind.AgentStuckOnTool, threadComposerDeliveryWarningKind(listOf(stuck)))
        assertEquals(ThreadComposerDeliveryWarningKind.AgentBusyOnTool, threadComposerDeliveryWarningKind(listOf(busyOnTool)))
        assertEquals(
            ThreadComposerDeliveryWarningKind.AgentStopped,
            threadComposerDeliveryWarningKind(listOf(busyOnTool, stopped)),
            "agent_stopped takes precedence over outputUnreported"
        )
        assertEquals(
            ThreadComposerDeliveryWarningKind.AgentBusyOnTool,
            threadComposerDeliveryWarningKind(listOf(stuck, busyOnTool)),
            "outputUnreported takes precedence over generic stuck"
        )
    }

    @Test
    fun onlyDmComposerSurfaceShowsDeliveryWarningsAndMarksComposerNotAtRest() {
        assertTrue(ThreadComposerSurface(kind = RaftThreadSurfaceKind.DirectMessage, channelId = "dm1").showsDeliveryWarningNotice())
        assertFalse(ThreadComposerSurface(kind = RaftThreadSurfaceKind.Channel, channelId = "c1").showsDeliveryWarningNotice())
        assertFalse(ThreadComposerSurface(kind = RaftThreadSurfaceKind.ReplyThread, channelId = "t1").showsDeliveryWarningNotice())
        assertFalse(ThreadComposerUiState(instanceId = "dm", deliveryWarnings = listOf(stopped)).isThreadComposerAtRest())
    }
}
