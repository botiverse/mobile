package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.data.ActivityArtifactHomeMetadata
import build.raft.app.data.ActivityGroupedEntry
import build.raft.app.data.ActivityObjectRow
import build.raft.app.data.AppLocale
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.activityObjectRowKey
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.StringDesc
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h600dp-xhdpi")
class ActivityArtifactTreeUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val fixedNow = parseRaftTimestampEpochMillisOrNull("2026-07-02T14:00:00.000Z", localOffsetMinutes = 0)!!
    private val fixedTimeContext = RaftTimeContext(localOffsetMinutes = 0, nowEpochMillis = fixedNow)

    @BeforeTest
    fun setEnglishLocale() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restoreLocale() {
        StringDesc.localeType = previousLocale
    }

    private fun artifactItem(
        objectId: String,
        title: String,
        eventAt: String,
        unreadCount: Int = 1,
        eventKind: String = "comment",
        actorId: String = "u-vera",
        actorName: String = "Vera",
        previewText: String? = "Section 3 looks solid now",
    ): InboxItem {
        val key = activityObjectRowKey("artifact", objectId)
        return InboxItem(
            key = key,
            kind = InboxItemKind.Object,
            channelId = ChannelId(key),
            channelName = title,
            unreadCount = unreadCount,
            lastMessageAt = eventAt,
            latestActivityAt = eventAt,
            activityObject =
                ActivityObjectRow(
                    objectKind = "artifact",
                    objectId = objectId,
                    title = title,
                    artifactKind = "markdown",
                    latestVersion = 2,
                    homeKind = "channel",
                    homeLabel = "#launch",
                    homeChannelId = "launch",
                    eventKind = eventKind,
                    reason = "following",
                    actorType = "user",
                    actorId = actorId,
                    actorName = actorName,
                    eventAt = eventAt,
                    previewText = previewText,
                    doneFrontierSeq = "10",
                ),
        )
    }

    @Test
    fun attachedArtifactsToggleExpandOpenChildAndShowCrossDayDate() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val parent =
            InboxItem(
                key = "channel:launch",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("launch"),
                channelName = "launch",
                channelKind = ConversationKind.Channel,
                unreadCount = 0,
                lastMessageId = MessageId("m1"),
                lastMessageSenderId = "u-lagoon",
                lastMessageSenderName = "Lagoon",
                lastMessageSenderKind = MemberKind.Agent,
                lastMessagePreview = "Posted the updated rollout checklist",
                lastMessageAt = "2026-07-02T12:00:00.000Z",
                latestMessageArtifactIds = listOf("pt_newest"),
            )
        val olderCrossDay =
            artifactItem(
                objectId = "pt_older",
                title = "API Schema Changes and Migration Plan",
                eventAt = "2026-06-30T09:15:00.000Z",
                unreadCount = 1,
                previewText = "Double checked section 3 parameters for backwards compatibility",
            )
        val newestSameDay =
            artifactItem(
                objectId = "pt_newest",
                title = "Launch Checklist",
                eventAt = "2026-07-02T13:55:00.000Z",
                unreadCount = 1,
                eventKind = "version",
                previewText = null,
            )
        val context = ActivityConversationListContext(activityArtifactTreeEnabled = true)
        val openedParents = mutableListOf<String>()
        val openedArtifacts = mutableListOf<String>()

        setContent {
            RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact) {
                Box(Modifier.width(390.dp)) {
                    ActivityConversationListRow(
                        item = parent,
                        model = parent.activityConversationRowModel(context, InboxFilter.All),
                        divider = false,
                        selected = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        canMarkDone = true,
                        openGestureKey = parent.key,
                        captureMenuAnchor = false,
                        onOpen = { openedParents += parent.key },
                        onOpenMenu = {},
                        attachedArtifacts = listOf(olderCrossDay, newestSameDay),
                        effectiveRowTime = newestSameDay.latestActivityAt,
                        onOpenArtifact = { openedArtifacts += it.key },
                        onOpenArtifactMenu = { _, _ -> },
                    )
                }
            }
        }
        waitForIdle()

        // Collapsed state shows "1 more Artifact updated" + newest Artifact only.
        onNodeWithTag(ActivityArtifactTiersTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(ActivityArtifactTiersMoreTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("1 more Artifact updated", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("activity-artifact-tier-pt_newest", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("activity-artifact-tier-pt_older", useUnmergedTree = true).assertDoesNotExist()

        // Expand reveals older cross-day Artifact above newest, with short date ("Jun 30") at rest.
        onNodeWithTag(ActivityArtifactTiersMoreTag, useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithText("Hide the other 1 Artifact", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("activity-artifact-tier-pt_older", useUnmergedTree = true).assertIsDisplayed()
        val times = onAllNodesWithTag(ActivityArtifactTierTimeTag, useUnmergedTree = true)
        times.assertCountEquals(2)
        times[0].assert(SemanticsMatcher.expectValue(ActivityReplyTierTimeShownKey, "Jun 30"))
        times[1].assert(SemanticsMatcher.expectValue(ActivityReplyTierTimeShownKey, "5m"))

        // Clicking a child Artifact opens ONLY the Artifact, not the parent conversation.
        onNodeWithTag("activity-artifact-tier-pt_newest", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf(newestSameDay.key), openedArtifacts)
        assertEquals(emptyList(), openedParents)
    }

    @Test
    fun artifactHomeRowRendersHeaderOnlyDmAndRoutesChildClicks() = runRobolectricComposeUiTest {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val dmArt =
            artifactItem(
                objectId = "pt_dm1",
                title = "Design Spec",
                eventAt = "2026-07-02T13:50:00.000Z",
                unreadCount = 2,
                eventKind = "version",
                actorId = "u-milo",
                actorName = "Milo",
                previewText = null,
            )
        val entry =
            ActivityGroupedEntry.ArtifactHome(
                key = "artifact-home:dm:dm-1",
                home =
                    ActivityArtifactHomeMetadata(
                        kind = "dm",
                        channelId = "dm-1",
                        label = "@Milo",
                        peerDisplayName = "Milo",
                        loungeAgent = null,
                    ),
                artifacts = listOf(dmArt),
                sortAt = "2026-07-02T13:50:00.000Z",
            )
        val openedHomes = mutableListOf<String>()
        val openedArtifacts = mutableListOf<String>()

        setContent {
            RaftTheme(appearance = RaftAppearance.Light, scale = RaftScale.Compact) {
                Box(Modifier.width(390.dp)) {
                    ActivityArtifactHomeRow(
                        entry = entry,
                        context = ActivityConversationListContext(activityArtifactTreeEnabled = true),
                        selectedFilter = InboxFilter.All,
                        senderProfiles = emptyMap(),
                        dmPeerNames = mapOf("dm-1" to "Milo"),
                        divider = false,
                        selected = false,
                        selectedArtifactKey = null,
                        menuOpen = false,
                        timeContext = fixedTimeContext,
                        agentStatusResolver = EmptyRaftAgentStatusResolver,
                        openGestureKey = entry.key,
                        captureMenuAnchor = false,
                        onOpenHome = { openedHomes += entry.key },
                        onOpenHomeMenu = {},
                        onOpenArtifact = { openedArtifacts += it.key },
                        onOpenArtifactMenu = { _, _ -> },
                        onDoneArtifacts = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag(ActivityArtifactHomeRowTag, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Milo", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(ActivityArtifactTiersTag, useUnmergedTree = true).assertIsDisplayed()
        // Newest Artifact row uses inline unread count instead of duplicating the header timestamp.
        onAllNodesWithTag(ActivityArtifactTierTimeTag, useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()

        onNodeWithTag("activity-artifact-tier-pt_dm1", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf(dmArt.key), openedArtifacts)
        assertEquals(emptyList(), openedHomes)
    }
}
