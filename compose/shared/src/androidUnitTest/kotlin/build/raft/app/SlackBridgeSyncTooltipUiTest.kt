package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import build.raft.app.model.RaftBridgeSyncAudience
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Slack's "Sync waiting" Badge says why messages are held (botiverse/slock #12616, web
 * `ChannelBridgeSyncBadge` + `slackPairWaitingReasonId`): the shared sentence, then the reason; a
 * delivery Raft can't confirm yet says so instead of "waiting for the channel configuration".
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SlackBridgeSyncTooltipUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val originalLocaleType = StringDesc.localeType

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = originalLocaleType
    }

    @Test
    fun slackWaitingTooltipNamesTheReason() = runRobolectricComposeUiTest {
        StringDesc.localeType = StringDesc.LocaleType.Custom("en")
        val shown = mutableMapOf<RaftBridgeSyncReason, String>()
        val reasons =
            listOf(
                RaftBridgeSyncReason.SlackWaitingConfirming,
                RaftBridgeSyncReason.SlackWaitingInviteApp,
                RaftBridgeSyncReason.SlackWaiting,
            )
        setContent {
            reasons.forEach { reason -> shown[reason] = raftBridgeSyncTooltipText(reason, RaftBridgeSyncAudience.Member) }
        }
        waitForIdle()
        val held = "Messages to Slack are held in order and will be sent automatically once this is resolved."
        assertEquals(
            "$held Raft can't confirm yet that an earlier message reached Slack, so new messages are held. " +
                "If this doesn't clear, contact Raft support.",
            shown[RaftBridgeSyncReason.SlackWaitingConfirming],
        )
        assertEquals("$held Invite the Raft app back to the Slack channel.", shown[RaftBridgeSyncReason.SlackWaitingInviteApp])
        // A reason the app does not know: the sentence alone.
        assertEquals(held, shown[RaftBridgeSyncReason.SlackWaiting])
    }
}
