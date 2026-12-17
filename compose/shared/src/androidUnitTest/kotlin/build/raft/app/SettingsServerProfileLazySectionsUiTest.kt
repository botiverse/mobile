package build.raft.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import build.raft.app.data.AppLocale
import build.raft.app.data.ArchivedAgent
import build.raft.app.data.ArchivedAgentWorkspace
import build.raft.app.data.ArchivedChannel
import build.raft.app.data.JointChannelRole
import build.raft.app.data.ServerJointConnection
import build.raft.app.data.ServerJointConnectionPeer
import build.raft.app.data.SharedOrphanedJointChannelsIntent
import build.raft.app.data.SharedOrphanedJointChannelsState
import build.raft.app.data.SharedServerArchiveIntent
import build.raft.app.data.SharedServerArchiveState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.settings.RaftSharedSettingsPayload
import build.raft.app.settings.SETTINGS_SERVER_PROFILE_LIST_TAG
import build.raft.app.settings.SettingsArchivedAgentsSectionTag
import build.raft.app.settings.SettingsArchivedAgentsToggleTag
import build.raft.app.settings.SettingsArchivedChannelsSectionTag
import build.raft.app.settings.SettingsArchivedChannelsToggleTag
import build.raft.app.settings.SettingsLazyListRowPosition
import build.raft.app.settings.SettingsOrphanedJointChannelsConfirmButtonTag
import build.raft.app.settings.SettingsOrphanedJointChannelsConfirmDialogTag
import build.raft.app.settings.SettingsOrphanedJointChannelsSectionTag
import build.raft.app.settings.SettingsOrphanedJointChannelsToggleTag
import build.raft.app.settings.SettingsOrphanedJointChannelsUi
import build.raft.app.settings.SettingsServerArchiveUi
import build.raft.app.settings.SharedSettingsServerContent
import build.raft.app.settings.settingsArchivedAgentRowTag
import build.raft.app.settings.settingsArchivedChannelRowTag
import build.raft.app.settings.settingsLazyListRowPosition
import build.raft.app.settings.settingsOrphanedJointChannelDisconnectTag
import build.raft.app.settings.settingsOrphanedJointChannelRowTag
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression guard for `#proj-mobile:#708`: expanding large Orphaned Joint Channels, Archived
 * Channels, or Archived Agents sections on Server Profile must virtualize rows directly into the
 * outer `LazyColumn` instead of composing every row eagerly inside a single item.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class SettingsServerProfileLazySectionsUiTest {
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

    private fun testTagPrefixMatcher(prefix: String): SemanticsMatcher =
        SemanticsMatcher("testTag starts with '$prefix'") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }

    private fun emptyPayload() =
        RaftSharedSettingsPayload(
            instanceId = "settings-server-lazy-test",
            heroLabel = "Acme",
            sections = emptyList(),
        )

    private fun buildOrphanedConnections(count: Int): List<ServerJointConnection> =
        List(count) { i ->
            ServerJointConnection(
                channelId = "ch-$i",
                name = "task-$i",
                role = JointChannelRole.Participant,
                memberCount = 0,
                isMember = false,
                archived = false,
                servers =
                    listOf(
                        ServerJointConnectionPeer("srv-host", "Beta", JointChannelRole.Host),
                        ServerJointConnectionPeer("srv-1", "Acme", JointChannelRole.Participant),
                    ),
            )
        }

    @Test
    fun orphanedJointChannels2500ItemsVirtualizesAndSupportsScrollToggleAndConfirmDialog() = runRobolectricComposeUiTest {
        val totalCount = 2_500
        val orphanedList = buildOrphanedConnections(totalCount)
        val intents = mutableListOf<SharedOrphanedJointChannelsIntent>()
        var state by mutableStateOf(
            SharedOrphanedJointChannelsState(
                serverId = "srv-1",
                orphaned = orphanedList,
            )
        )
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = null,
                    serverRole = "owner",
                    actionState = null,
                    expectedServerSlug = "acme",
                    showProfileCard = false,
                    orphanedJointChannels =
                        SettingsOrphanedJointChannelsUi(
                            state = state,
                            serverName = "Acme",
                            canFederate = true,
                            dispatch = { intent ->
                                intents += intent
                                when (intent) {
                                    is SharedOrphanedJointChannelsIntent.OpenConfirm ->
                                        state = state.copy(confirmingChannelId = intent.channelId)
                                    SharedOrphanedJointChannelsIntent.DismissConfirm ->
                                        state = state.copy(confirmingChannelId = null)
                                    else -> Unit
                                }
                            },
                        ),
                    onAction = { _, _ -> },
                )
            }
        }

        // Starts collapsed above threshold (> 5 items): header + count visible, zero rows composed.
        onNodeWithTag(SettingsOrphanedJointChannelsSectionTag).assertIsDisplayed()
        onNodeWithText("2500").assertIsDisplayed()
        val orphanedRowMatcher = testTagPrefixMatcher("orphaned-joint-channel-row-")
        assertEquals(0, onAllNodes(orphanedRowMatcher).fetchSemanticsNodes().size)

        // Expand section: only the visible window is composed (not all 2,500 rows).
        onNodeWithTag(SettingsOrphanedJointChannelsToggleTag).performClick()
        waitForIdle()
        onNodeWithTag(settingsOrphanedJointChannelRowTag("ch-0")).assertIsDisplayed()
        val initialComposedRows = onAllNodes(orphanedRowMatcher).fetchSemanticsNodes().size
        assertTrue(
            initialComposedRows in 1..60,
            "expected only the visible viewport window to be composed, found $initialComposedRows of $totalCount",
        )
        onAllNodesWithTag(settingsOrphanedJointChannelRowTag("ch-2499")).assertCountEquals(0)

        // Scroll to the middle of the 2,500-item list: later row composes and early row is recycled.
        onNodeWithTag(SETTINGS_SERVER_PROFILE_LIST_TAG).performScrollToKey("orphaned-joint-channel-ch-1200")
        waitForIdle()
        onNodeWithTag(settingsOrphanedJointChannelRowTag("ch-1200")).assertIsDisplayed()
        onAllNodesWithTag(settingsOrphanedJointChannelRowTag("ch-0")).assertCountEquals(0)
        val midComposedRows = onAllNodes(orphanedRowMatcher).fetchSemanticsNodes().size
        assertTrue(
            midComposedRows in 1..60,
            "expected virtualized window after scrolling to index 1200, found $midComposedRows of $totalCount",
        )

        // Scroll to the final row (header scrolled far off-screen), open confirm dialog, and confirm.
        onNodeWithTag(SETTINGS_SERVER_PROFILE_LIST_TAG).performScrollToKey("orphaned-joint-channel-ch-2499")
        waitForIdle()
        onNodeWithTag(settingsOrphanedJointChannelRowTag("ch-2499")).assertIsDisplayed()
        onNodeWithTag(settingsOrphanedJointChannelDisconnectTag("ch-2499")).assertIsDisplayed().performClick()
        waitForIdle()
        onNodeWithTag(SettingsOrphanedJointChannelsConfirmDialogTag).assertIsDisplayed()
        onNodeWithTag(SettingsOrphanedJointChannelsConfirmButtonTag).performClick()
        waitForIdle()
        runOnIdle {
            assertEquals(
                listOf<SharedOrphanedJointChannelsIntent>(
                    SharedOrphanedJointChannelsIntent.OpenConfirm("ch-2499"),
                    SharedOrphanedJointChannelsIntent.ConfirmDisconnect,
                ),
                intents,
            )
        }
        state = state.copy(confirmingChannelId = null)
        waitForIdle()

        // Scroll back to header and collapse: all rows are unmounted again.
        onNodeWithTag(SETTINGS_SERVER_PROFILE_LIST_TAG).performScrollToKey("$SettingsOrphanedJointChannelsSectionTag-header")
        waitForIdle()
        onNodeWithTag(SettingsOrphanedJointChannelsToggleTag).performClick()
        waitForIdle()
        assertEquals(0, onAllNodes(orphanedRowMatcher).fetchSemanticsNodes().size)
    }

    @Test
    fun archivedChannelsAndAgentsLargeListsVirtualizeAndPreserveToggleStateAcrossScroll() = runRobolectricComposeUiTest {
        val channelCount = 500
        val agentCount = 500
        val channels =
            List(channelCount) { i ->
                ArchivedChannel(
                    id = "arc-ch-$i",
                    name = "archived-channel-$i",
                    type = "channel",
                    archivedAt = "2026-10-01T08:00:00.000Z",
                    hasExternalRelation = false,
                )
            }
        val agents =
            List(agentCount) { i ->
                ArchivedAgent(
                    agentId = "arc-ag-$i",
                    name = "ArchivedAgent$i",
                    avatarUrl = null,
                    archivedAt = "2026-10-01T08:00:00.000Z",
                    workspace = ArchivedAgentWorkspace.Deleted,
                    machineName = null,
                )
            }
        val archiveIntents = mutableListOf<SharedServerArchiveIntent>()
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = null,
                    serverRole = "owner",
                    actionState = null,
                    expectedServerSlug = "acme",
                    showProfileCard = false,
                    archive =
                        SettingsServerArchiveUi(
                            state = SharedServerArchiveState(serverId = "srv-1", channels = channels, agents = agents),
                            canArchiveChannels = true,
                            dispatch = { archiveIntents += it },
                        ),
                    onAction = { _, _ -> },
                )
            }
        }

        val channelRowMatcher = testTagPrefixMatcher("archived-channel-row-")
        val agentRowMatcher = testTagPrefixMatcher("archived-agent-row-")

        // Both large lists start collapsed.
        onNodeWithTag(SettingsArchivedChannelsSectionTag).assertIsDisplayed()
        onNodeWithTag(SettingsArchivedAgentsSectionTag).assertIsDisplayed()
        assertEquals(0, onAllNodes(channelRowMatcher).fetchSemanticsNodes().size)
        assertEquals(0, onAllNodes(agentRowMatcher).fetchSemanticsNodes().size)

        // Expand archived channels: only the visible window is composed.
        onNodeWithTag(SettingsArchivedChannelsToggleTag).performClick()
        waitForIdle()
        onNodeWithTag(settingsArchivedChannelRowTag("arc-ch-0")).assertIsDisplayed()
        val composedChannels = onAllNodes(channelRowMatcher).fetchSemanticsNodes().size
        assertTrue(composedChannels in 1..60, "expected virtualized channel rows, found $composedChannels")
        onAllNodesWithTag(settingsArchivedChannelRowTag("arc-ch-499")).assertCountEquals(0)

        // Scroll far into archived channels (header off-screen): stays expanded & recycles early rows.
        onNodeWithTag(SETTINGS_SERVER_PROFILE_LIST_TAG).performScrollToKey("archived-channel-arc-ch-250")
        waitForIdle()
        onNodeWithTag(settingsArchivedChannelRowTag("arc-ch-250")).assertIsDisplayed()
        onAllNodesWithTag(settingsArchivedChannelRowTag("arc-ch-0")).assertCountEquals(0)

        // Collapse archived channels and expand archived agents.
        onNodeWithTag(SETTINGS_SERVER_PROFILE_LIST_TAG).performScrollToKey("$SettingsArchivedChannelsSectionTag-header")
        waitForIdle()
        onNodeWithTag(SettingsArchivedChannelsToggleTag).performClick()
        waitForIdle()
        assertEquals(0, onAllNodes(channelRowMatcher).fetchSemanticsNodes().size)

        onNodeWithTag(SettingsArchivedAgentsToggleTag).performClick()
        waitForIdle()
        onNodeWithTag(settingsArchivedAgentRowTag("arc-ag-0")).assertIsDisplayed()
        val composedAgents = onAllNodes(agentRowMatcher).fetchSemanticsNodes().size
        assertTrue(composedAgents in 1..60, "expected virtualized agent rows, found $composedAgents")
        onAllNodesWithTag(settingsArchivedAgentRowTag("arc-ag-499")).assertCountEquals(0)

        onNodeWithTag(SETTINGS_SERVER_PROFILE_LIST_TAG).performScrollToKey("archived-agent-arc-ag-499")
        waitForIdle()
        onNodeWithTag(settingsArchivedAgentRowTag("arc-ag-499")).assertIsDisplayed()
        onAllNodesWithTag(settingsArchivedAgentRowTag("arc-ag-0")).assertCountEquals(0)
    }

    @Test
    fun asyncLoadedLargeSectionStillStartsCollapsed() = runRobolectricComposeUiTest {
        var orphanedState by mutableStateOf(
            SharedOrphanedJointChannelsState(serverId = "srv-1", orphaned = emptyList())
        )
        setContent {
            MigrationFixtureHost {
                SharedSettingsServerContent(
                    payload = emptyPayload(),
                    profileName = "Acme",
                    onProfileNameChange = {},
                    serverSnapshot = null,
                    serverRole = "owner",
                    actionState = null,
                    expectedServerSlug = "acme",
                    showProfileCard = false,
                    orphanedJointChannels =
                        SettingsOrphanedJointChannelsUi(
                            state = orphanedState,
                            serverName = "Acme",
                            canFederate = true,
                            dispatch = {},
                        ),
                    onAction = { _, _ -> },
                )
            }
        }

        // Initially hidden while loading (empty).
        onAllNodesWithTag(SettingsOrphanedJointChannelsSectionTag).assertCountEquals(0)

        // Large list arrives asynchronously -> must start collapsed (> 5 threshold).
        orphanedState = orphanedState.copy(orphaned = buildOrphanedConnections(200))
        waitForIdle()
        onNodeWithTag(SettingsOrphanedJointChannelsSectionTag).assertIsDisplayed()
        onNodeWithText("200").assertIsDisplayed()
        onAllNodesWithTag(settingsOrphanedJointChannelRowTag("ch-0")).assertCountEquals(0)

        // Manual tap expands and composes visible rows.
        onNodeWithTag(SettingsOrphanedJointChannelsToggleTag).performClick()
        waitForIdle()
        onNodeWithTag(settingsOrphanedJointChannelRowTag("ch-0")).assertIsDisplayed()
    }

    @Test
    fun lazyListRowPositionCoversSingleFirstMiddleAndLast() {
        assertEquals(SettingsLazyListRowPosition.Single, settingsLazyListRowPosition(0, 1))
        assertEquals(SettingsLazyListRowPosition.First, settingsLazyListRowPosition(0, 2))
        assertEquals(SettingsLazyListRowPosition.Last, settingsLazyListRowPosition(1, 2))
        assertEquals(SettingsLazyListRowPosition.First, settingsLazyListRowPosition(0, 3))
        assertEquals(SettingsLazyListRowPosition.Middle, settingsLazyListRowPosition(1, 3))
        assertEquals(SettingsLazyListRowPosition.Last, settingsLazyListRowPosition(2, 3))
        assertEquals(SettingsLazyListRowPosition.Middle, settingsLazyListRowPosition(1200, 2500))
        assertEquals(SettingsLazyListRowPosition.Last, settingsLazyListRowPosition(2499, 2500))
    }
}
