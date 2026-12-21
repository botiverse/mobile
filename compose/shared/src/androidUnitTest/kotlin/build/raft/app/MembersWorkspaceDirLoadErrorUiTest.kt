package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentWorkspaceTreeSnapshot
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentWorkspaceTab
import build.raft.app.members.MembersAgentWorkspaceTreeState
import build.raft.app.members.MembersWorkspaceTestTags
import build.raft.app.model.MemberId
import build.raft.app.model.RaftWorkspaceFileKind
import build.raft.app.model.RaftWorkspaceNode
import build.raft.app.resources.StringDesc
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Web `agentWorkspaceDirLoadError.test.ts` (botiverse/slock #19718, #19728): a subfolder whose
 * listing failed shows "Couldn't load this folder." with a Retry button while expanded, hides the
 * error when collapsed, and replaces it with loading or children while retrying / once loaded.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h500dp")
class MembersWorkspaceDirLoadErrorUiTest {
    @get:Rule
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

    private val folderNode =
        RaftWorkspaceNode(
            id = "notes",
            name = "notes",
            path = "notes",
            kind = RaftWorkspaceFileKind.Folder,
        )

    private val childFileNode =
        RaftWorkspaceNode(
            id = "notes/todo.md",
            name = "todo.md",
            path = "notes/todo.md",
            kind = RaftWorkspaceFileKind.Markdown,
        )

    private val treeState =
        MembersAgentWorkspaceTreeState.Content(
            AgentWorkspaceTreeSnapshot(
                agentId = MemberId("agent-1"),
                rootPath = "~/.slock/agents/agent-1/",
                root =
                    RaftWorkspaceNode(
                        id = "root",
                        name = "",
                        path = "",
                        kind = RaftWorkspaceFileKind.Folder,
                        children = listOf(folderNode),
                    ),
            )
        )

    @Test
    fun expandedFailedSubfolderShowsErrorAndRetryInvokesRetryNotToggle() =
        runRobolectricComposeUiTest {
            val toggled = mutableListOf<String>()
            val retried = mutableListOf<String>()
            setContent {
                RaftDesignSystemTheme {
                    MembersAgentWorkspaceTab(
                        treeState = treeState,
                        expandedDirs = setOf("notes"),
                        loadedDirs = emptyMap(),
                        loadingDirs = emptySet(),
                        dirErrors = mapOf("notes" to "daemon_timeout"),
                        workspacePath = "~/.slock/agents/agent-1/",
                        onCopyPath = {},
                        onRefresh = {},
                        onToggleDirectory = { toggled += it },
                        onRetryDirectory = { retried += it },
                        onSelectFile = {},
                    )
                }
            }
            waitForIdle()
            onNodeWithTag("${MembersWorkspaceTestTags.DirLoadErrorPrefix}notes").assertExists()
            onNodeWithText("Couldn't load this folder.", useUnmergedTree = true).assertExists()
            val retryButton = onNodeWithTag("${MembersWorkspaceTestTags.DirLoadErrorRetryPrefix}notes")
            retryButton.assertExists().assertHasClickAction()
            onNodeWithText("Retry", useUnmergedTree = true).assertExists()
            retryButton.performClick()
            waitForIdle()
            assertEquals(listOf("notes"), retried)
            assertEquals(emptyList(), toggled)
        }

    @Test
    fun collapsedFailedSubfolderHidesErrorAndRetry() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    MembersAgentWorkspaceTab(
                        treeState = treeState,
                        expandedDirs = emptySet(),
                        loadedDirs = emptyMap(),
                        loadingDirs = emptySet(),
                        dirErrors = mapOf("notes" to "daemon_timeout"),
                        workspacePath = "~/.slock/agents/agent-1/",
                        onCopyPath = {},
                        onRefresh = {},
                        onToggleDirectory = {},
                        onRetryDirectory = {},
                        onSelectFile = {},
                    )
                }
            }
            waitForIdle()
            onNodeWithTag("${MembersWorkspaceTestTags.DirLoadErrorPrefix}notes").assertDoesNotExist()
            onNodeWithText("Couldn't load this folder.", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("${MembersWorkspaceTestTags.DirLoadErrorRetryPrefix}notes").assertDoesNotExist()
        }

    @Test
    fun loadingSubfolderHidesError() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    CompositionLocalProvider(LocalRaftSpinnerStillStep provides 0) {
                        MembersAgentWorkspaceTab(
                            treeState = treeState,
                            expandedDirs = setOf("notes"),
                            loadedDirs = emptyMap(),
                            loadingDirs = setOf("notes"),
                            dirErrors = mapOf("notes" to "daemon_timeout"),
                            workspacePath = "~/.slock/agents/agent-1/",
                            onCopyPath = {},
                            onRefresh = {},
                            onToggleDirectory = {},
                            onRetryDirectory = {},
                            onSelectFile = {},
                        )
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("${MembersWorkspaceTestTags.DirLoadErrorPrefix}notes").assertDoesNotExist()
            onNodeWithText("Loading…", useUnmergedTree = true).assertExists()
        }

    @Test
    fun loadedSubfolderShowsChildrenWithoutError() =
        runRobolectricComposeUiTest {
            setContent {
                RaftDesignSystemTheme {
                    MembersAgentWorkspaceTab(
                        treeState = treeState,
                        expandedDirs = setOf("notes"),
                        loadedDirs = mapOf("notes" to listOf(childFileNode)),
                        loadingDirs = emptySet(),
                        dirErrors = mapOf("notes" to "daemon_timeout"),
                        workspacePath = "~/.slock/agents/agent-1/",
                        onCopyPath = {},
                        onRefresh = {},
                        onToggleDirectory = {},
                        onRetryDirectory = {},
                        onSelectFile = {},
                    )
                }
            }
            waitForIdle()
            onNodeWithText("todo.md", useUnmergedTree = true).assertExists()
            onNodeWithTag("${MembersWorkspaceTestTags.DirLoadErrorPrefix}notes").assertDoesNotExist()
        }
}
