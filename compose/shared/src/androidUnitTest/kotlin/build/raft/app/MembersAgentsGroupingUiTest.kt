package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.AppLocale
import build.raft.app.data.MembersAgentsGrouping
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentsGroupActionTestTag
import build.raft.app.members.MembersListContent
import build.raft.app.members.MembersSearchTestTag
import build.raft.app.members.MembersTab
import build.raft.app.members.RaftMembersPayload
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Members page's Agents list is one list by default and By computer once the reader picks it,
 * the choice kept (web Members `GroupSelect`, slock #14068 `DEFAULT_AGENTS_GROUPING = "none"`).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class MembersAgentsGroupingUiTest {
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

    private fun androidx.compose.ui.test.ComposeUiTest.show(
        store: MembersGroupingTestStore = MembersGroupingTestStore(grouping = null),
        showGuests: Boolean = true,
    ) {
        setContent {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                MembersListVisualContent(store = store, showGuests = showGuests)
            }
        }
    }

    @Test
    fun theSearchMatchesNameOrHandleAcrossTabs() =
        runRobolectricComposeUiTest {
            show()
            onNodeWithTag(MembersSearchTestTag).performTextInput("vol")
            onNodeWithText("Volta").assertExists()
            onAllNodesWithText("Tenny").assertCountEquals(0)
            onAllNodesWithText("artin").assertCountEquals(0)

            onNodeWithTag(MembersSearchTestTag).performTextReplacement("nobody")
            onNodeWithText("No members match “nobody”.").assertExists()
        }

    private fun creatorFixturePayload(showHumanDirectory: Boolean = true): RaftMembersPayload =
        RaftMembersPayload(
            instanceId = "members-creator-ui-test",
            showHumanDirectory = showHumanDirectory,
            showGuests = true,
            members =
                listOf(
                    MemberProfile(
                        id = MemberId("u-artin"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human,
                    ),
                    MemberProfile(
                        id = MemberId("a-reef"),
                        displayName = "Reef",
                        handle = "reef",
                        kind = MemberKind.Agent,
                        roleDescription = "codex",
                        agentCreatorType = "human",
                        agentCreatorId = "u-artin",
                        agentCreatorName = "Artin",
                        agentCreatorUserId = "u-artin",
                        permissionBadges = listOf("codex", "computer:Studio Mac", "computer-id:m-1"),
                    ),
                    MemberProfile(
                        id = MemberId("a-helper"),
                        displayName = "Helper",
                        handle = "helper",
                        kind = MemberKind.Agent,
                        roleDescription = "claude",
                        agentCreatorType = "agent",
                        agentCreatorId = "a-reef",
                        agentCreatorName = "Reef",
                        permissionBadges = listOf("claude", "computer:Build Box", "computer-id:m-2"),
                    ),
                    MemberProfile(
                        id = MemberId("a-orphan"),
                        displayName = "Orphan",
                        handle = "orphan",
                        kind = MemberKind.Agent,
                        roleDescription = "opencode",
                        permissionBadges = listOf("opencode"),
                    ),
                ),
        )

    @Test
    fun byCreatorGroupsAgentsWithSelfSuffixAgentTagAndComputerSubtitle() =
        runRobolectricComposeUiTest {
            val store = MembersGroupingTestStore(grouping = MembersAgentsGrouping.Creator)
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    MembersListContent(
                        payload = creatorFixturePayload(showHumanDirectory = true),
                        onAddHuman = {},
                        onOpenMember = {},
                        currentUserId = "u-artin",
                        agentGroupCollapseStore = store,
                        initialTab = MembersTab.Agents,
                    )
                }
            }
            onNodeWithText("Artin").assertExists()
            onNodeWithText("(you)").assertExists()
            onNodeWithText("Agent").assertExists()
            onNodeWithText("No known creator").assertExists()
            // Under By creator, rows still show their computer on the runtime line.
            onNodeWithText("Studio Mac", substring = true).assertExists()
            onNodeWithText("Build Box", substring = true).assertExists()
        }

    @Test
    fun hiddenHumansFallsBackFromByCreatorToByComputerAndOmitsCreatorOption() =
        runRobolectricComposeUiTest {
            val store = MembersGroupingTestStore(grouping = MembersAgentsGrouping.Creator)
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    MembersListContent(
                        payload = creatorFixturePayload(showHumanDirectory = false),
                        onAddHuman = {},
                        onOpenMember = {},
                        currentUserId = "u-artin",
                        agentGroupCollapseStore = store,
                        initialTab = MembersTab.Agents,
                    )
                }
            }
            // Falls back to By computer headings; creator headings are never shown.
            onNodeWithText("Studio Mac").assertExists()
            onNodeWithText("Build Box").assertExists()
            onAllNodesWithText("(you)").assertCountEquals(0)
            onAllNodesWithText("No known creator").assertCountEquals(0)

            // Opening the Group menu omits "By creator".
            onNodeWithTag(MembersAgentsGroupActionTestTag).performClick()
            onNodeWithText("No grouping").assertExists()
            onAllNodesWithText("By creator").assertCountEquals(0)
        }
}
