package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.data.AppLocale
import build.raft.app.data.SettingsServerSidebarCustomSection
import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.data.SidebarBulkMoveTarget
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.designsystem.components.LocalRaftToastHostState
import build.raft.designsystem.components.RaftToastHostState
import build.raft.designsystem.components.RaftToastIntent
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

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h900dp")
class HomeSidebarSelectionUiTest {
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

    private fun channelItem(
        id: String,
        name: String,
        unreadCount: Int = 0,
        joined: Boolean = true,
    ): RaftHomeConversationItem =
        RaftHomeConversationItem(
            id = id,
            name = name,
            kind = "channel",
            channelType = "channel",
            unreadCount = unreadCount,
            joined = joined,
        )

    private fun dmItem(
        id: String,
        name: String,
        memberId: String,
        peerType: String = "user",
        unreadCount: Int = 0,
    ): RaftHomeConversationItem =
        RaftHomeConversationItem(
            id = id,
            name = name,
            kind = "dm",
            channelType = "dm",
            unreadCount = unreadCount,
            peerType = peerType,
            presenceMemberId = memberId,
        )

    private fun selectedRow(
        item: RaftHomeConversationItem,
        pinned: Boolean = false,
    ): HomeSidebarSelectedRowEntry =
        HomeSidebarSelectedRowEntry(
            key = item.id,
            conversation = item,
            bulkEntry = toSidebarBulkMoveEntry(item),
            pinned = pinned,
            hasUnread = item.unreadCount > 0 || item.markedUnread || item.mentioned,
            canLeave = canBulkLeaveHomeChannel(item),
        )

    @Test
    fun toolbarRendersCountMarkReadPinUndoAndConditionalLeaveDialog() = runRobolectricComposeUiTest {
        val toastHost = RaftToastHostState()
        val ch1 = channelItem(id = "ch-1", name = "design", unreadCount = 3)
        val dm1 = dmItem(id = "dm-1", name = "Alice", memberId = "u-1", peerType = "user", unreadCount = 0)
        val rows = listOf(selectedRow(ch1), selectedRow(dm1))
        val markedReadIds = mutableListOf<String>()
        val leftIds = mutableListOf<String>()
        val movedTargets = mutableListOf<SidebarBulkMoveTarget>()
        var undoServerId: String? = null
        var clearCount = 0

        assertEquals(SettingsServerSidebarPinnedItem("human", "u-1"), rows[1].bulkEntry.ref)
        assertEquals(SettingsServerSidebarPinnedItem("channel", "dm-1"), rows[1].bulkEntry.staleRef)

        setContent {
            MigrationFixtureHost {
                CompositionLocalProvider(LocalRaftToastHostState provides toastHost) {
                    Box(Modifier.fillMaxSize()) {
                        HomeSidebarSelectionBar(
                            serverId = "srv-1",
                            selectedRows = rows,
                            customSections =
                                listOf(
                                    SettingsServerSidebarCustomSection(
                                        id = "sec-work",
                                        name = "Work",
                                        emoji = null,
                                        sortMode = "manual",
                                    )
                                ),
                            sectionOrder = listOf("system:pinned", "sec-work", "system:channels", "system:dms"),
                            sectionPlacements = emptyList(),
                            pinnedItems = emptyList(),
                            labels = RaftHomeShellLabels.localized(),
                            bottomSafeArea = 0.dp,
                            onBulkMoveSidebarItems = { _, target -> movedTargets += target },
                            onUndoBulkMoveSidebarItems = { _, _, srv -> undoServerId = srv },
                            onCreateSectionForSelection = { _, _ -> },
                            onMarkSelectedRead = { ids -> markedReadIds += ids },
                            onBulkLeaveChannels = { ids -> leftIds += ids },
                            onClear = { clearCount++ },
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }

        onNodeWithTag(HomeSidebarSelectionTags.Bar).assertIsDisplayed()
        onNodeWithText("2 selected").assertIsDisplayed()

        // Mark as read only marks unread items (ch-1, not dm-1)
        onNodeWithTag(HomeSidebarSelectionTags.MarkRead).assertIsDisplayed().performClick()
        runOnIdle {
            assertEquals(listOf("ch-1"), markedReadIds)
            assertEquals(1, clearCount)
            assertTrue(toastHost.visible.any { it.title == "Marked 1 conversation as read" })
        }

        // Pin moves both to Pinned and exposes server-scoped Undo toast action
        onNodeWithTag(HomeSidebarSelectionTags.Pin).performClick()
        runOnIdle {
            assertEquals(listOf<SidebarBulkMoveTarget>(SidebarBulkMoveTarget.Pinned), movedTargets)
            val undoToast = toastHost.visible.last()
            assertEquals("Undo", undoToast.actionLabel)
            undoToast.onAction?.invoke()
            assertEquals("srv-1", undoServerId)
        }

        // Leave is shown because #design is leavable; dialog warns about 1 skipped conversation (DM)
        onNodeWithTag(HomeSidebarSelectionTags.Leave).performClick()
        onNodeWithText("Leave 1 channel?").assertIsDisplayed()
        onNodeWithText("1 other selected conversation can't be left here and won't be changed.").assertIsDisplayed()
        onNodeWithTag(HomeSidebarSelectionTags.LeaveConfirm).performClick()
        runOnIdle {
            assertEquals(listOf("ch-1"), leftIds)
            assertTrue(toastHost.visible.any { it.title == "Left 1 channel" })
        }
    }

    @Test
    fun toolbarHidesLeaveActionWhenNoSelectedRowIsLeavableAndFlipsPinToUnpinWhenAllPinned() = runRobolectricComposeUiTest {
        val toastHost = RaftToastHostState()
        val allChannel = channelItem(id = "ch-all", name = "all", unreadCount = 0)
        val dm1 = dmItem(id = "dm-1", name = "Alice", memberId = "u-1")
        val rows = listOf(selectedRow(allChannel, pinned = true), selectedRow(dm1, pinned = true))
        val movedTargets = mutableListOf<SidebarBulkMoveTarget>()

        setContent {
            MigrationFixtureHost {
                CompositionLocalProvider(LocalRaftToastHostState provides toastHost) {
                    Box(Modifier.fillMaxSize()) {
                        HomeSidebarSelectionBar(
                            serverId = "srv-1",
                            selectedRows = rows,
                            customSections = emptyList(),
                            sectionOrder = emptyList(),
                            sectionPlacements = emptyList(),
                            pinnedItems =
                                listOf(
                                    SettingsServerSidebarPinnedItem("channel", "ch-all"),
                                    SettingsServerSidebarPinnedItem("human", "u-1"),
                                ),
                            labels = RaftHomeShellLabels.localized(),
                            bottomSafeArea = 0.dp,
                            onBulkMoveSidebarItems = { _, target -> movedTargets += target },
                            onUndoBulkMoveSidebarItems = { _, _, _ -> },
                            onCreateSectionForSelection = { _, _ -> },
                            onMarkSelectedRead = {},
                            onBulkLeaveChannels = {},
                            onClear = {},
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }

        onNodeWithTag(HomeSidebarSelectionTags.Bar).assertIsDisplayed()
        onAllNodesWithTag(HomeSidebarSelectionTags.Leave).assertCountEquals(0)
        onNodeWithTag(HomeSidebarSelectionTags.Pin).performClick()
        runOnIdle {
            assertEquals(listOf<SidebarBulkMoveTarget>(SidebarBulkMoveTarget.Home), movedTargets)
        }
    }

    @Test
    fun tappingRowCheckboxTogglesSelectionDirectly() = runRobolectricComposeUiTest {
        var toggledCount = 0
        setContent {
            MigrationFixtureHost {
                var checked by remember { mutableStateOf(false) }
                HomeSidebarSelectableRowWrapper(
                    rowKey = "ch-1",
                    checked = checked,
                    onToggle = {
                        checked = !checked
                        toggledCount++
                    },
                ) { mod ->
                    Box(mod)
                }
            }
        }
        onNodeWithTag(HomeSidebarSelectionTags.rowCheckbox("ch-1")).assertIsDisplayed().performClick()
        runOnIdle { assertEquals(1, toggledCount) }
    }

    @Test
    fun allSkippedMoveToCustomSectionShowsErrorToastWithoutUndo() = runRobolectricComposeUiTest {
        val toastHost = RaftToastHostState()
        val lounge =
            RaftHomeConversationItem(
                id = "lounge-1",
                name = "Reef's Lounge",
                kind = "channel",
                channelType = "channel",
                agentLounge = RaftHomeAgentLoungeRow(channelId = "lounge-1", agentId = "a-1", agentName = "Reef"),
            )
        val rows = listOf(selectedRow(lounge))
        val movedTargets = mutableListOf<SidebarBulkMoveTarget>()

        setContent {
            MigrationFixtureHost {
                CompositionLocalProvider(LocalRaftToastHostState provides toastHost) {
                    Box(Modifier.fillMaxSize()) {
                        HomeSidebarSelectionBar(
                            serverId = "srv-1",
                            selectedRows = rows,
                            customSections =
                                listOf(
                                    SettingsServerSidebarCustomSection(
                                        id = "sec-work",
                                        name = "Work",
                                        emoji = null,
                                        sortMode = "manual",
                                    )
                                ),
                            sectionOrder = listOf("sec-work"),
                            sectionPlacements = emptyList(),
                            pinnedItems = emptyList(),
                            labels = RaftHomeShellLabels.localized(),
                            bottomSafeArea = 0.dp,
                            onBulkMoveSidebarItems = { _, target -> movedTargets += target },
                            onUndoBulkMoveSidebarItems = { _, _, _ -> },
                            onCreateSectionForSelection = { _, _ -> },
                            onMarkSelectedRead = {},
                            onBulkLeaveChannels = {},
                            onClear = {},
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                    }
                }
            }
        }

        onNodeWithTag(HomeSidebarSelectionTags.Move).performClick()
        onNodeWithText("Work").assertIsDisplayed().performClick()
        runOnIdle {
            assertTrue(movedTargets.isEmpty())
            val toast = toastHost.visible.last()
            assertEquals("Couldn't move selected conversations to Work", toast.title)
            assertEquals(RaftToastIntent.Error, toast.intent)
            assertEquals(null, toast.actionLabel)
        }
    }
}
