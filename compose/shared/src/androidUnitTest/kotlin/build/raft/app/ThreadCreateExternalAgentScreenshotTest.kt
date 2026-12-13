package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AgentCreateExternalActionCardType
import build.raft.app.data.CreateExternalAgentOutcome
import build.raft.app.data.ExternalAgentRunBy
import build.raft.app.data.ThreadActionCard
import build.raft.app.thread.ExternalAgentChannelRow
import build.raft.app.thread.ExternalAgentSubmitResult
import build.raft.app.thread.ThreadCreateExternalAgentDialogContent
import build.raft.app.thread.ThreadExternalAgentCreatedContent
import build.raft.designsystem.components.RaftDialogSheetDefaults
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The sheet an `agent:create_external` card's Create agent opens (#raft-architecture:#80): the
 * phone sheet's surface (no window) at 90% of a phone's height. The form run by the proposer
 * (English light and dark, Chinese), and the made sheet waiting for the proposer to claim the
 * login (Chinese). Reports land in `build/reports/home-screenshots/`; verify / record as
 * [RaftRobolectricScreenshot] (the Chinese goldens are CI's render).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ThreadCreateExternalAgentScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val channelA = "aaaaaaaa-0000-4000-8000-000000000001"
    private val channelB = "bbbbbbbb-0000-4000-8000-000000000002"
    private val card =
        ThreadActionCard(
            type = AgentCreateExternalActionCardType,
            state = "prepared",
            name = "tenny-card-test",
            description = "Temporary test agent for the agent:create_external card flow. Safe to delete after the test.",
            confirmationVersion = 1,
            requesterAgentId = "agent-proposer",
            externalAgentRunBy = "proposer",
            externalAgentChannels = listOf(channelA, channelB),
        )
    private val rows =
        listOf(
            ExternalAgentChannelRow(channelA, "raft-architecture", addable = true),
            ExternalAgentChannelRow(channelB, "ops", addable = true),
        )
    private val created =
        CreateExternalAgentOutcome.Created(
            card = null,
            agentId = "agent-new",
            name = "tenny-card-test",
            runBy = ExternalAgentRunBy.Proposer,
            channelIds = listOf(channelA, channelB),
            loginClaimExpiresAt = "2026-12-14T13:40:00.000Z",
        )

    @Test
    fun formLight() = captureForm("thread.external-agent-card.form", RaftAppAppearance.Light)

    @Test
    fun formDark() = captureForm("thread.external-agent-card.form.dark", RaftAppAppearance.Dark)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-xxhdpi")
    fun formChinese() = captureForm("thread.external-agent-card.form.zh", RaftAppAppearance.Light)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-xxhdpi")
    fun createdChinese() =
        capture("thread.external-agent-card.created.zh", RaftAppAppearance.Light) {
            ThreadExternalAgentCreatedContent(
                created = created,
                proposerName = "@Tenny",
                channelName = { id -> rows.firstOrNull { it.id == id }?.name },
                serverUrl = "https://raft.test",
                formatTimestamp = { "12月14日 21:40" },
                onDone = {},
                surfaceOnly = true,
            )
        }

    private fun captureForm(name: String, appearance: RaftAppAppearance) =
        capture(name, appearance) {
            ThreadCreateExternalAgentDialogContent(
                card = card,
                proposerName = "@Tenny",
                proposerKnownExternal = false,
                channels = rows,
                channelName = { id -> rows.firstOrNull { it.id == id }?.name },
                submit = { ExternalAgentSubmitResult.Closed(keepOpen = true) },
                onDismiss = {},
                serverUrl = "https://raft.test",
                surfaceOnly = true,
            )
        }

    private fun capture(name: String, appearance: RaftAppAppearance, sheet: @Composable () -> Unit) {
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxHeight(RaftDialogSheetDefaults.HeightFraction).wrapContentHeight(Alignment.Bottom)) { sheet() }
                }
            }
        }
    }
}
