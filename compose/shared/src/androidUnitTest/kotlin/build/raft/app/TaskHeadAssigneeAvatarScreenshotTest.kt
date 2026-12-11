package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.taskStatusOptions
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberKind
import build.raft.app.model.TaskStatus
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The task head's facts with an agent assignee whose profile opens from its avatar, online (its
 * presence light), beside a Source with a person's face (artin, 1.40.0: the assignee's avatar was
 * near-round with its light cut off, while the Source face beside it kept the sticker). Both faces
 * are the one design-system avatar: the 4dp sticker with its ink edge, the presence light whole in
 * the assignee's corner. Light and dark. Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h360dp-xxhdpi")
class TaskHeadAssigneeAvatarScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun light() = capture("task.head.assignee-avatar", RaftAppAppearance.Light)

    @Test
    fun dark() = capture("task.head.assignee-avatar.dark", RaftAppAppearance.Dark)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
                        TaskHeadFrame {
                            TaskHeadContent(
                                model = Model,
                                onOpenSource = {},
                                onOpenEarlierDiscussion = {},
                                agentStatusResolver = { id ->
                                    flowOf(
                                        RaftAgentStatusIndicatorState(
                                            status = AgentStatus.Online,
                                            color = RaftColor.AccentLime,
                                            label = "Online",
                                            external = false,
                                        ).takeIf { id == "agent-lagoon" },
                                    )
                                },
                                onOpenAssigneeProfile = {},
                            )
                        }
                    }
                }
            }
        }

    private companion object {
        val Model =
            TaskConversationHeadModel(
                bar =
                    TaskConversationHeaderBarModel(
                        status = TaskStatus.InProgress,
                        statusOptions = taskStatusOptions(TaskStatus.InProgress, v2Task = true),
                        statusUpdating = false,
                        assigneeName = "Lagoon",
                        assigneeEditable = true,
                        followed = true,
                        followPending = false,
                    ),
                title = "One avatar design across the app",
                description = null,
                source =
                    TaskHeadSource(
                        authorName = "artin",
                        authorKind = MemberKind.Human,
                        authorAvatarWireValue = null,
                        preview = "We don't need this many avatar designs",
                        time = "09:12",
                        authorId = "user-artin",
                    ),
                createdBy = "artin",
                creator = TaskHeadPerson(MemberKind.Human, "user-artin"),
                avatarServerId = "server-1",
                createdAt = TaskHeadDateTime(2026, 12, 11, 9, 14),
                earlierDiscussion = null,
                assignee = TaskHeadAssignee(kind = MemberKind.Agent, id = "agent-lagoon", displayName = "Lagoon", avatarWireValue = "pixel:robot"),
                history = TaskHeadHistory.Rows(emptyList()),
            )
    }
}
