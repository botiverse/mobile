package build.raft.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.topLevelThreadId
import build.raft.app.resources.StringDesc
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h560dp")
class RaftDraftsRowUiTest {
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

    @Test
    fun failedSendDraftRowHasNoBareInlineDeleteButtonAndDeletesViaContextMenu() =
        runRobolectricComposeUiTest {
            var openedKey: String? = null
            var deletedKey: String? = null
            val directory =
                RaftDraftDirectory(
                    serverId = "s1",
                    channels = emptyMap(),
                    directMessages =
                        mapOf(
                            "dm-lagoon" to
                                HomeDirectMessageRow(
                                    threadId = topLevelThreadId(ChannelId("dm-lagoon")),
                                    channelId = ChannelId("dm-lagoon"),
                                    name = "Lagoon",
                                    directMessagePeerType = "agent",
                                ),
                        ),
                    channelSymbols = emptyMap(),
                    tasks = emptyList(),
                )
            val entry =
                RaftDraftEntry(
                    key = "failed-1",
                    text = "Please send me the logs",
                    editedAtEpochMillis = null,
                    place = RaftDraftPlace.Conversation("dm-lagoon", directMessage = true),
                    isFailedSend = true,
                    failedSendLocalId = "local-1",
                )

            setContent {
                RaftDesignSystemTheme {
                    val labels = rememberRaftDraftRowLabels()
                    val row = entry.toRaftDraftRowModel(directory, labels)
                    RaftDraftsPanel(
                        rows = listOf(row),
                        onClose = {},
                        onOpen = { openedKey = it },
                        bottomContentPadding = 0.dp,
                        timeContext = null,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        onDelete = { deletedKey = it },
                    )
                }
            }

            waitForIdle()
            onAllNodesWithText("Delete").assertCountEquals(0)

            onNodeWithText("Lagoon").performClick()
            waitForIdle()
            assertEquals("failed-1", openedKey)
            assertEquals(null, deletedKey)

            onNodeWithText("Lagoon").performTouchInput { longClick() }
            waitForIdle()
            onNodeWithText("Delete").performClick()
            waitForIdle()
            assertEquals("failed-1", deletedKey)
        }
}
