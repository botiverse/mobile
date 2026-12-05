package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.members.MembersServerRoleEditor
import build.raft.app.settings.SharedHomeSearchHistorySection
import build.raft.app.voice.VoiceFeedbackTagChip
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Rows the #proj-mobile:#563 audit evened out (artin: an item a different height or style from
 * the controls beside it), at a 412dp phone: the search history (tags and Edit / Clear), the
 * voice feedback tags beside the form's 32dp buttons, and the member role editor beside the
 * read-only role badge it replaces. Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StyleMismatchAuditScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test @Config(sdk = [34], qualifiers = "w412dp-h520dp-xxhdpi")
    fun auditRows() =
        RaftRobolectricScreenshot.capture("audit.style-rows", RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            RaftDesignSystemTheme { AuditRows() }
        }
}

@Composable
private fun AuditRows() {
    Column(
        Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas).padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SharedHomeSearchHistorySection(
            history = listOf("release notes", "wg-stage", "design tokens"),
            editing = false,
            onEditingChange = {},
            onSelect = {},
            onRemove = {},
            onClear = {},
        )
        SharedHomeSearchHistorySection(
            history = listOf("release notes", "wg-stage"),
            editing = true,
            onEditingChange = {},
            onSelect = {},
            onRemove = {},
            onClear = {},
        )
        Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VoiceFeedbackTagChip(label = "Wrong words", selected = true, enabled = true, onClick = {})
            VoiceFeedbackTagChip(label = "Too slow", selected = false, enabled = true, onClick = {})
            RaftButton(text = "Submit", onClick = {}, variant = RaftButtonVariant.Primary, size = RaftButtonSize.Md)
        }
        Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RaftBadge(text = "Member", appearance = RaftBadgeAppearance.Soft)
            Column(Modifier.padding(end = 16.dp)) {
                MembersServerRoleEditor(
                    displayValue = "Member",
                    expanded = false,
                    enabled = true,
                    saving = false,
                    saveEnabled = false,
                    options = emptyList(),
                    selectedId = "member",
                    error = null,
                    onToggle = {},
                    onSelect = {},
                    onSave = {},
                    onCancel = {},
                )
            }
        }
    }
}
