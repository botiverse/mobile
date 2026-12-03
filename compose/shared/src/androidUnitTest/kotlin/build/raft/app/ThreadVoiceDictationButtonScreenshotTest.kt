@file:OptIn(RaftCoreInternalApi::class)

package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.VoiceDictationTextRange
import build.raft.app.data.VoiceDictationV2Phase
import build.raft.app.data.VoiceDictationV2State
import build.raft.app.thread.ThreadVoiceDictationButton
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftStroke
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Light and dark visual verification of the composer voice dictation button states
 * (`#proj-mobile:#532`): Idle, Starting (neutral 1.5 dp spinner ring), Listening (yellow circle +
 * volume halo), Finishing (same neutral 1.5 dp spinner ring), and Reduced motion (static 12-to-3
 * o'clock arc and static halo). Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h680dp-xxhdpi")
class ThreadVoiceDictationButtonScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun dictationStatesLight() = capture("thread.voice-dictation-states", RaftAppAppearance.Light)

    @Test
    fun dictationStatesDark() = capture("thread.voice-dictation-states.dark", RaftAppAppearance.Dark)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(
            name = name,
            appearance = appearance,
            reportDir = "build/reports/home-screenshots",
            activities = activities,
        ) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme { VoiceDictationStatesSheet() }
            }
        }
}

@Composable
private fun VoiceDictationStatesSheet() {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.layerCanvas)
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RaftText(
            text = "Voice dictation button states",
            style = typography.body.copy(fontWeight = FontWeight.SemiBold),
            color = colors.foreground,
        )
        VoiceDictationStateRow(
            title = "Idle",
            subtitle = "Ghost mic button",
            state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle),
        )
        VoiceDictationStateRow(
            title = "Starting",
            subtitle = "Starting microphone… (1.5 dp neutral ring)",
            state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Connecting),
        )
        VoiceDictationStateRow(
            title = "Listening (max volume)",
            subtitle = "Active yellow circle + unclipped 44 dp halo",
            state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Listening, audioLevel = 1.0f),
        )
        VoiceDictationStateRow(
            title = "Finishing",
            subtitle = "Finishing dictation… (same neutral ring, non-blocking)",
            state =
                VoiceDictationV2State(
                    phase = VoiceDictationV2Phase.Idle,
                    hasBackgroundDrain = true,
                    provisionalRange = VoiceDictationTextRange(0, 5),
                ),
        )
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.layerCard, RoundedCornerShape(12.dp))
                    .border(RaftStroke.Hairline, colors.lineHairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                RaftText(
                    text = "Reduced motion",
                    style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                )
                RaftText(
                    text = "Static 12–3 o'clock ring + still halo",
                    style = typography.caption,
                    color = colors.foregroundMuted,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThreadVoiceDictationButton(
                    state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Connecting),
                    enabled = true,
                    onStart = {},
                    onStop = {},
                    reducedMotionOverride = true,
                )
                ThreadVoiceDictationButton(
                    state =
                        VoiceDictationV2State(
                            phase = VoiceDictationV2Phase.Idle,
                            hasBackgroundDrain = true,
                            provisionalRange = VoiceDictationTextRange(0, 5),
                        ),
                    enabled = true,
                    onStart = {},
                    onStop = {},
                    reducedMotionOverride = true,
                )
                ThreadVoiceDictationButton(
                    state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Listening, audioLevel = 1.0f),
                    enabled = true,
                    onStart = {},
                    onStop = {},
                    reducedMotionOverride = true,
                )
            }
        }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(colors.layerCard, RoundedCornerShape(12.dp))
                    .border(RaftStroke.Hairline, colors.lineHairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                RaftText(
                    text = "Pressed",
                    style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                )
                RaftText(
                    text = "Circular press fill (Idle, Starting, Listening)",
                    style = typography.caption,
                    color = colors.foregroundMuted,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThreadVoiceDictationButton(
                    state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Idle),
                    enabled = true,
                    onStart = {},
                    onStop = {},
                    pressedOverride = true,
                )
                ThreadVoiceDictationButton(
                    state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Connecting),
                    enabled = true,
                    onStart = {},
                    onStop = {},
                    pressedOverride = true,
                )
                ThreadVoiceDictationButton(
                    state = VoiceDictationV2State(phase = VoiceDictationV2Phase.Listening, audioLevel = 0.55f),
                    enabled = true,
                    onStart = {},
                    onStop = {},
                    pressedOverride = true,
                )
            }
        }
    }
}

@Composable
private fun VoiceDictationStateRow(
    title: String,
    subtitle: String,
    state: VoiceDictationV2State,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(colors.layerCard, RoundedCornerShape(12.dp))
                .border(RaftStroke.Hairline, colors.lineHairline, RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            RaftText(
                text = title,
                style = typography.callout.copy(fontWeight = FontWeight.SemiBold),
                color = colors.foreground,
            )
            RaftText(
                text = subtitle,
                style = typography.caption,
                color = colors.foregroundMuted,
            )
        }
        ThreadVoiceDictationButton(
            state = state,
            enabled = true,
            onStart = {},
            onStop = {},
        )
    }
}
