package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.TaskAmendResult
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The task head with its one pencil (artin 2026-12-11) on a 360x800dp phone, light and dark, as
 * the conversation page composes it (its first row, for a reader who may edit): idle (the title,
 * the one pencil beside it, the description folded, the facts) and editing (the title's field
 * over the description's, one Cancel and one Save, in place of both). Verify / record as
 * [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
class TaskHeadEditorScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun idleLight() = capture("task.head.editor.idle", RaftAppAppearance.Light, editing = false)

    @Test
    fun idleDark() = capture("task.head.editor.idle.dark", RaftAppAppearance.Dark, editing = false)

    @Test
    fun editingLight() = capture("task.head.editor.editing", RaftAppAppearance.Light, editing = true)

    @Test
    fun editingDark() = capture("task.head.editor.editing.dark", RaftAppAppearance.Dark, editing = true)

    private fun capture(name: String, appearance: RaftAppAppearance, editing: Boolean) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme { EditableHead(editing) }
            }
        }
}

private val Artin = MemberProfile(id = MemberId("user-artin"), displayName = "artin", handle = "artin", kind = MemberKind.Human)

private val EditorTask =
    TaskSummary(
        id = TaskId("task-204"),
        title = "Ship Mobile 1.38.0",
        status = TaskStatus.InProgress,
        taskNumber = 204,
        channelId = ChannelId("channel-apps"),
        channelName = "proj-apps",
        assignee = Artin,
        creator = Artin,
        description = "Cut the release branch, run the QA pass on Android and iOS, then publish the notes.",
        updatedAtLabel = "2026-12-09T11:14:00.000Z",
        createdAt = "2026-12-09T11:14:00.000Z",
        revision = 5L,
    )

@Composable
private fun EditableHead(editing: Boolean) {
    val scrollState = remember { TaskHeadScrollState().apply { if (editing) edit.open(EditorTask) } }
    Box(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        TaskConversationHeadRoute(
            task = EditorTask,
            state = TaskConversationHeaderState(ChannelId("conv-204")),
            details = TaskConversationDetailsState(),
            statusUpdating = false,
            assigneeCandidates = listOf(Artin),
            timeContext = null,
            onUpdateStatus = {},
            onAssign = {},
            onOpenSource = {},
            onOpenEarlierDiscussion = {},
            scrollState = scrollState,
            placement = TaskHeadPlacement.FirstRow,
            onAmend = { _, _ -> TaskAmendResult.Saved(EditorTask) },
        )
    }
}
