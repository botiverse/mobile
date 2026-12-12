package build.raft.app

import build.raft.app.data.ThreadActionCard
import build.raft.app.data.isOlderActionCardCopy
import build.raft.app.data.toMessageMetadata
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.mergeRealtimeUpdate
import build.raft.app.thread.preserveStableTimelineFrom
import build.raft.app.thread.threadActionCard
import build.raft.app.thread.withActionCard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * slock#18926: an action card goes from an ended state (executed, closed, withdrawn, expired,
 * declined) back to an open one only when both copies carry `confirmationVersion` and the incoming
 * one is strictly higher (the server raises it when it reopens an approval card). The same or an
 * absent version, or a lower one, is an older copy and the ended card stays. Every screen merge
 * that holds a card reads this: the refresh / catch-up / restored frame
 * ([preserveStableTimelineFrom], messages and origin), the realtime update ([mergeRealtimeUpdate])
 * and the execute answer ([withActionCard]).
 */
class ActionCardReopenConfirmationVersionTest {
    private fun card(state: String, confirmationVersion: Int?) =
        ThreadActionCard(
            type = "channel:create",
            state = state,
            name = "launch",
            confirmationVersion = confirmationVersion,
        )

    private val endedStates = listOf("executed", "closed", "withdrawn", "expired", "declined")
    private val openStates = listOf("prepared", "frozen", "reconfirm_required")

    private fun row(card: ThreadActionCard, id: String = "m-card") =
        RaftThreadMessageItem(
            id = id,
            authorId = "agent-scout",
            authorName = "Scout",
            authorKind = "agent",
            timestampLabel = "2026-12-12T04:00:00Z",
            seq = 26583000,
            body = "",
            metadata = card.toMessageMetadata(),
        )

    private fun payload(vararg messages: RaftThreadMessageItem, origin: RaftThreadMessageItem? = null) =
        RaftThreadScreenPayload(sourceThreadId = "thread-1", status = "content", messages = messages.toList(), originMessage = origin)

    private fun RaftThreadMessageItem.cardState(): String? = threadActionCard()?.state

    /** Each version pair: (held, incoming) and whether the open copy reopens the ended card. */
    private val versionCases =
        listOf(
            Triple(2, 2, false), // the same version
            Triple(null, 3, false), // the held copy carries none
            Triple(2, null, false), // the incoming copy carries none
            Triple(null, null, false), // neither
            Triple(3, 2, false), // lower
            Triple(2, 3, true), // strictly higher
        )

    @Test
    fun theRuleItselfOnEveryEndedAndOpenState() {
        for (ended in endedStates) {
            for (open in openStates) {
                for ((heldVersion, incomingVersion, reopens) in versionCases) {
                    assertEquals(
                        !reopens,
                        isOlderActionCardCopy(
                            held = card(ended, heldVersion).toMessageMetadata(),
                            incoming = card(open, incomingVersion).toMessageMetadata(),
                        ),
                        "$ended v$heldVersion <- $open v$incomingVersion",
                    )
                }
            }
        }
    }

    @Test
    fun aRefreshOrCatchUpCopyReopensOnlyOnAStrictlyHigherVersion() {
        for ((heldVersion, incomingVersion, reopens) in versionCases) {
            val live = payload(row(card("executed", heldVersion)))
            val read = payload(row(card("prepared", incomingVersion)))

            assertEquals(
                if (reopens) "prepared" else "executed",
                read.preserveStableTimelineFrom(live).messages.single().cardState(),
                "v$heldVersion <- v$incomingVersion",
            )
        }
    }

    @Test
    fun theOriginMessageReopensOnlyOnAStrictlyHigherVersion() {
        for ((heldVersion, incomingVersion, reopens) in versionCases) {
            val live = payload(origin = row(card("withdrawn", heldVersion)))
            val read = payload(origin = row(card("prepared", incomingVersion)))

            assertEquals(
                if (reopens) "prepared" else "withdrawn",
                read.preserveStableTimelineFrom(live).originMessage?.cardState(),
                "v$heldVersion <- v$incomingVersion",
            )
        }
    }

    @Test
    fun aRealtimeUpdateReopensOnlyOnAStrictlyHigherVersion() {
        for ((heldVersion, incomingVersion, reopens) in versionCases) {
            val merged = row(card("expired", heldVersion)).mergeRealtimeUpdate(row(card("prepared", incomingVersion)))

            assertEquals(
                if (reopens) "prepared" else "expired",
                merged.cardState(),
                "v$heldVersion <- v$incomingVersion",
            )
            if (reopens) assertEquals(incomingVersion, merged.threadActionCard()?.confirmationVersion)
        }
    }

    @Test
    fun theExecuteAnswerReopensOnlyOnAStrictlyHigherVersion() {
        for ((heldVersion, incomingVersion, reopens) in versionCases) {
            val applied = payload(row(card("closed", heldVersion))).withActionCard("m-card", card("prepared", incomingVersion))

            assertEquals(
                if (reopens) "prepared" else "closed",
                applied.messages.single().cardState(),
                "v$heldVersion <- v$incomingVersion",
            )
        }
    }

    @Test
    fun aReopenedCardStillEndsAgainAndAnotherEndStillLands() {
        // Same-state / other-end rules (#6746) are untouched: the reopened card's own end lands, and
        // an ended copy of another end is the server's word whatever its version.
        val reopened = row(card("prepared", 3))
        assertEquals("executed", reopened.mergeRealtimeUpdate(row(card("executed", 3))).cardState())
        assertFalse(isOlderActionCardCopy(held = card("executed", 3).toMessageMetadata(), incoming = card("expired", 2).toMessageMetadata()))
        assertTrue(isOlderActionCardCopy(held = card("executed", 3).toMessageMetadata(), incoming = card("prepared", 3).toMessageMetadata()))
    }
}
