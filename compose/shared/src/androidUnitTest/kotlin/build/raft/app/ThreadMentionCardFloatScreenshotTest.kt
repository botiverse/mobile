package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.thread.ThreadComposerDock
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #proj-mobile:#643: the "@Volta isn't in #proj-security · Add / Dismiss" card floating over the end
 * of a channel's messages, pinned above the composer, with its soft top shadow; the messages run on
 * under it (they keep their place). Light and dark. Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h420dp-xxhdpi")
class ThreadMentionCardFloatScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun light() = capture("thread.mention-card.float", RaftAppAppearance.Light)

    @Test
    fun dark() = capture("thread.mention-card.float.dark", RaftAppAppearance.Dark)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                        // The list's box: its last messages end at the composer dock, as before the card.
                        Column(
                            Modifier.weight(1f).fillMaxWidth().background(RaftColor.SurfaceWhite).padding(horizontal = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
                        ) {
                            listOf(
                                "Release notes for 1.40.0 are in the doc.",
                                "@Volta can you check the security review before we ship?",
                                "Waiting on the last CI run.",
                                "Last message, under the card.",
                            ).forEach { line ->
                                Text(text = line, style = RaftType.Body, color = RaftColor.TextBlack)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        ThreadComposerDock {
                            ThreadComposerContent(
                                payload =
                                    RaftThreadComposerPayload(
                                        instanceId = "mention-float",
                                        placeholder = "Message #proj-mobile",
                                        pendingMentionActions = listOf(voltaNotInChannel),
                                    ),
                                onEvent = { _, _, _, _ -> },
                                attachmentPreviewEnabled = false,
                            )
                        }
                    }
                }
            }
        }

    private companion object {
        val voltaNotInChannel =
            RaftPendingMentionActionItem(
                resolutionId = "res-volta",
                channelName = "proj-security",
                targetType = "agent",
                targetHandle = "Volta",
                availableActions = listOf("add", "notify_only"),
            )
    }
}
