package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ArtifactExcerpt
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.ArtifactsHomeActor
import build.raft.app.data.ArtifactsHomeNews
import build.raft.app.data.ArtifactsHomeRow
import build.raft.app.data.ConversationArtifact
import build.raft.app.data.SearchArtifactHit
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ArtifactMetaAuthorTestTag
import build.raft.app.thread.ArtifactMetaLine
import build.raft.app.thread.ArtifactMetaPlace
import build.raft.app.thread.ArtifactMetaPlaceTestTag
import build.raft.app.thread.ArtifactMetaTimeTestTag
import build.raft.app.thread.ArtifactMetaVersionTestTag
import build.raft.app.thread.RaftArtifactLinkCardView
import build.raft.app.thread.ThreadFilesArtifactRow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Which facts each place that shows an Artifact says, per raft-design
 * `products/raft-chat/artifact-in-lists.md` (the place × info table; web slock #17371). The home
 * page's tiles and rows are in [ArtifactsHomeUiTest], the card under a message in
 * [ArtifactMessageCardNewsUiTest] and `ThreadArtifactMessageRefsTest`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ArtifactPlacesFactsUiTest {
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

    private val timeContext =
        RaftTimeContext(localOffsetMinutes = 0, todayEpochDay = raftEpochDayForDate(2026, 11, 18), nowEpochMillis = 1_794_996_000_000L)

    private fun ComposeUiTest.show(content: @Composable () -> Unit) {
        setContent {
            CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext)) {
                RaftDesignSystemTheme { Box(Modifier.width(390.dp)) { content() } }
            }
        }
        waitForIdle()
    }

    private fun summary(
        home: ArtifactHome = ArtifactHome.Conversation("growth", dm = false),
        version: Int = 3,
        latestVersion: Int = version,
        pinned: Boolean = false,
        description: String? = null,
        excerpt: ArtifactExcerpt? = null,
    ) = ArtifactSummary(
        id = "pt_plan",
        title = "Launch plan",
        description = description ?: excerpt?.text,
        kind = ArtifactKind.Markdown,
        version = version,
        pinned = pinned,
        latestVersion = latestVersion,
        home = home,
        descriptionIsExcerpt = description == null && excerpt != null,
        authorName = "Kirby",
        updatedAt = "2026-11-18T07:00:00.000Z",
        commentCount = 2,
        excerpt = excerpt,
    )

    private fun hit(home: ArtifactHome) =
        SearchArtifactHit(
            row =
                ArtifactsHomeRow(
                    summary = summary(home = home),
                    author = ArtifactsHomeActor("user", "u2", "kirby", "Kirby"),
                    openedAt = null,
                    news = ArtifactsHomeNews(newComments = 1),
                ),
        )

    @Test
    fun theMetaLineSaysOnlyWhatThePlaceAsksFor() = runRobolectricComposeUiTest {
        show {
            Column {
                // The home page's tile: who and where, nothing else.
                ArtifactMetaLine(author = "Kirby", place = ArtifactMetaPlace(ArtifactHome.Conversation("growth", dm = false)))
                // A deleted conversation's home has no name: no place rather than an icon alone.
                ArtifactMetaLine(author = "Remy", place = ArtifactMetaPlace(ArtifactHome.Conversation("", dm = false)), time = "2 hours ago")
            }
        }
        onAllNodesWithTag(ArtifactMetaAuthorTestTag, useUnmergedTree = true).assertCountEquals(2)
        onAllNodesWithTag(ArtifactMetaPlaceTestTag, useUnmergedTree = true).assertCountEquals(1)
        onNodeWithText("growth", useUnmergedTree = true).assertExists()
        onAllNodesWithTag(ArtifactMetaTimeTestTag, useUnmergedTree = true).assertCountEquals(1)
        onAllNodesWithTag(ArtifactMetaVersionTestTag, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aSearchHitSaysWhereItLivesNotWhoOrWhen() = runRobolectricComposeUiTest {
        show {
            Column {
                HomeSearchArtifactHitRow(hit(ArtifactHome.Public), HomeSearchArtifactsContext("launch", "Northwind Labs", null), selected = false, onOpen = {})
                HomeSearchArtifactHitRow(hit(ArtifactHome.Conversation("", dm = false)), HomeSearchArtifactsContext("launch", "Northwind Labs", null), selected = false, onOpen = {})
            }
        }
        onAllNodesWithTag(HomeSearchArtifactsTags.Hit, useUnmergedTree = true).assertCountEquals(2)
        // The place, once, for the hit whose home has a name; a deleted conversation's hit has no second line.
        onAllNodesWithTag(HomeSearchArtifactsTags.Place, useUnmergedTree = true).assertCountEquals(1)
        onNodeWithText("Anyone with the link", useUnmergedTree = true).assertExists()
        onAllNodesWithText("Kirby", substring = true, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("ago", substring = true, useUnmergedTree = true).assertCountEquals(0)
        // No news and no type chip in a search row: its type is the leading tile.
        onAllNodesWithText("new", substring = true, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("MD", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aChannelFilesRowSaysWhenNotItsVersionOrPlace() = runRobolectricComposeUiTest {
        show {
            ThreadFilesArtifactRow(ConversationArtifact(summary(version = 12), "2026-11-18T07:00:00.000Z"), divider = false, onClick = {})
        }
        onNodeWithText("Launch plan", useUnmergedTree = true).assertExists()
        onAllNodesWithText("v12", substring = true, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("growth", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun aPinPickerChoiceSaysWhenItChangedNotItsVersion() = runRobolectricComposeUiTest {
        var meta: String? = null
        var time: String? = null
        show {
            meta = channelAnnouncementChoice(ConversationArtifact(summary(version = 4), "2026-11-18T07:00:00.000Z")).meta
            time = raftRelativeTimestampLabel("2026-11-18T07:00:00.000Z")
        }
        // When it changed, and only that: a pin shows the latest, which says nothing about its version.
        assertTrue(!time.isNullOrBlank())
        assertEquals(time, meta)
    }

    @Test
    fun aLinkCardSaysTheTypeAndAnOlderVersionNeverWhereItLives() = runRobolectricComposeUiTest {
        show {
            Column {
                RaftArtifactLinkCardView(summary(home = ArtifactHome.Public, excerpt = ArtifactExcerpt("Launch plan\nEverything we need before the beta.")))
                RaftArtifactLinkCardView(summary(version = 2, latestVersion = 4, pinned = true, description = "The three plans."))
            }
        }
        onAllNodesWithText("MD", useUnmergedTree = true).assertCountEquals(2)
        // The latest says nothing about its version; an older one says both.
        onAllNodesWithText("v3", substring = true, useUnmergedTree = true).assertCountEquals(0)
        onNodeWithText("v2 · latest v4", substring = true, useUnmergedTree = true).assertExists()
        // Who changed it and when; not where it lives.
        onAllNodesWithText("Kirby updated", substring = true, useUnmergedTree = true).assertCountEquals(2)
        onAllNodesWithText("Anyone with the link", substring = true, useUnmergedTree = true).assertCountEquals(0)
        onAllNodesWithText("growth", substring = true, useUnmergedTree = true).assertCountEquals(0)
        // The start of its text without the title it repeats.
        onNodeWithText("Everything we need before the beta.", useUnmergedTree = true).assertExists()
        onNodeWithText("The three plans.", useUnmergedTree = true).assertExists()
    }
}
