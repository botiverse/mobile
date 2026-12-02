package build.raft.app.data

import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive

/**
 * `app_rating_prompt_requested`, vendored from botiverse/slock `packages/shared/src/productEvents.ts`
 * at [PinnedSlockSha] (#14522): one required property `trigger`, nothing else (no platform or app
 * version; the batch carries those).
 */
class RaftProductRatingPromptEventTest {
    private companion object {
        const val PinnedSlockSha = "fce0dd4ae7ff5fe6ac8a0fb3a25c09c8c0180a5a"
        val Triggers = setOf("task_result_viewed", "action_card_approved", "agent_reply_received")
        val Distributions = setOf("app_store", "google_play")
    }

    @Test
    fun theEventCarriesExactlyItsRegisteredTriggerAndOptionalDistribution() = runTest {
        assertEquals(PinnedSlockSha, RAFT_PRODUCT_EVENTS_APP_RATING_SLOCK_SHA)
        assertEquals(Triggers, RaftAppRatingPromptTrigger.entries.map { it.wire }.toSet())
        assertEquals(Distributions, RaftAppRatingPromptDistribution.entries.map { it.wire }.toSet())
        val transport = RecordingProductEventsTransport()
        val client = productEventsClient(transport).also { it.setSignedIn(ServerId("srv-a")) }
        val recorder = RaftProductEventsRecorder(client, nowEpochMillis = { testScheduler.currentTime })
        RaftAppRatingPromptTrigger.entries.forEach { trigger -> recorder.appRatingPromptRequested(trigger) }
        recorder.appRatingPromptRequested(RaftAppRatingPromptTrigger.AgentReplyReceived, RaftAppRatingPromptDistribution.AppStore)
        recorder.appRatingPromptRequested(RaftAppRatingPromptTrigger.TaskResultViewed, RaftAppRatingPromptDistribution.GooglePlay)
        client.flushNow()
        runCurrent()
        val events = transport.sentEvents
        assertEquals(List(Triggers.size + 2) { "app_rating_prompt_requested" }, events.map { it.event })
        assertEquals(
            RaftAppRatingPromptTrigger.entries.map { mapOf("trigger" to it.wire) } +
                listOf(
                    mapOf("trigger" to "agent_reply_received", "distribution" to "app_store"),
                    mapOf("trigger" to "task_result_viewed", "distribution" to "google_play"),
                ),
            events.map { event -> event.properties.mapValues { (_, value) -> value.jsonPrimitive.content } },
        )
    }
}
