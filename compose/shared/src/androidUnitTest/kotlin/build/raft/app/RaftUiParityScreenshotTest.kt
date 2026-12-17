package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentReminderSummary
import build.raft.app.members.MembersAgentReminderCard
import build.raft.app.model.RaftTimeContext
import build.raft.app.settings.SettingsVoiceDictionaryTags
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * raft-ui parity parts with no other shot (slock #19210, #19212), light and dark:
 * - `members.agent.reminder-refs`: an agent's reminder cards, one whose message reference opens
 *   the message (the soft `information` reference badge) and one with nothing to open (`muted`).
 * - `settings.voice-dictionary.tags`: the personal dictionary's words as removable tags, one long
 *   enough to wrap the row, one being removed.
 * Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h520dp-xxhdpi")
class RaftUiParityScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun reminderRefsLight() = reminders("members.agent.reminder-refs", RaftAppAppearance.Light)

    @Test
    fun reminderRefsDark() = reminders("members.agent.reminder-refs.dark", RaftAppAppearance.Dark)

    @Test
    fun dictionaryTagsLight() = dictionary("settings.voice-dictionary.tags", RaftAppAppearance.Light)

    @Test
    fun dictionaryTagsDark() = dictionary("settings.voice-dictionary.tags.dark", RaftAppAppearance.Dark)

    private fun reminders(name: String, appearance: RaftAppAppearance) =
        capture(name, appearance) {
            val time = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = ReminderFixtureNowMillis)
            MembersAgentReminderCard(
                AgentReminderSummary(
                    id = "r1",
                    title = "Check the release checklist",
                    fireAt = "2026-12-18T09:00:00.000Z",
                    recurrenceDescription = "Every weekday at 09:00",
                    messageRef = "#release:msg-7f3a",
                    messagePermalink = "https://app.raft.build/s/acme/c/release?msg=7f3a",
                ),
                time,
                onOpenMessageRef = {},
            )
            MembersAgentReminderCard(
                AgentReminderSummary(
                    id = "r2",
                    title = "Follow up on the outage review",
                    fireAt = "2026-12-19T15:30:00.000Z",
                    messageRef = "#ops:msg-91c0",
                ),
                time,
                onOpenMessageRef = {},
            )
        }

    private fun dictionary(name: String, appearance: RaftAppAppearance) =
        capture(name, appearance) {
            SettingsVoiceDictionaryTags(
                entries =
                    listOf(
                        "1" to "Raft",
                        "2" to "botiverse",
                        "3" to "Kubernetes",
                        "4" to "Stamp",
                        "5" to "a longer phrase people say often",
                        "6" to "Roborazzi",
                        "7" to "Compose Multiplatform",
                        "8" to "huxijin",
                    ),
                removing = { it == "4" },
                onRemove = {},
            )
        }

    private fun capture(name: String, appearance: RaftAppAppearance, content: @Composable () -> Unit) {
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            RaftDesignSystemTheme {
                Column(
                    Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { content() }
            }
        }
    }
}

/** 2026-12-17T08:00:00Z. */
private const val ReminderFixtureNowMillis = 1_797_494_400_000L
