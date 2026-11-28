package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ArtifactCardUnseen
import build.raft.app.data.ArtifactFacts
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactSummary
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.thread.ArtifactCardCommentsButtonTestTag
import build.raft.app.thread.ArtifactCardNewCommentsTestTag
import build.raft.app.thread.ArtifactCardNewVersionTestTag
import build.raft.app.thread.ArtifactMessageCard
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What is new to the reader on an Artifact's chat card is in its meta line (web slock #17371
 * `ArtifactMetaLine` `news`; artin via Kirby, #proj-mobile:#444): a newer version is the accent
 * "Updated" after the time, new comments turn the count into the accent "💬 3 · 2 new", still the
 * button that opens the comments; nothing by the title; the card as tall as one without news.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ArtifactMessageCardNewsUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val seen =
        ArtifactSummary(
            id = "pt_0b6e0f7e-1c1a-4c4e-9a65-0f5e2b1d7a11",
            title = "Q3 revenue report",
            description = "Revenue by region with the October forecast.",
            kind = ArtifactKind.Html,
            version = 4,
            pinned = false,
            latestVersion = 4,
            home = ArtifactHome.Server,
            authorName = "Lagoon",
            updatedAt = "2026-11-21T06:00:00.000Z",
            commentCount = 3,
            facts = ArtifactFacts(sizeBytes = 100),
        )
    private val timeContext =
        RaftTimeContext(localOffsetMinutes = 8 * 60, todayEpochDay = raftEpochDayForDate(2026, 11, 21), nowEpochMillis = 1_795_248_000_000L)

    @Test
    fun newsIsInTheMetaLineAndKeepsTheCardHeight() = runRobolectricComposeUiTest {
        var summary by mutableStateOf(seen)
        var commentsOpened = 0
        setContent {
            CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext)) {
                RaftDesignSystemTheme {
                    Box(Modifier.width(360.dp).testTag("card")) {
                        ArtifactMessageCard(summary, onOpen = {}, onOpenComments = { commentsOpened++ })
                    }
                }
            }
        }
        waitForIdle()
        val plainHeight = onNodeWithTag("card").getBoundsInRoot().let { it.bottom - it.top }
        onNodeWithTag(ArtifactCardNewVersionTestTag, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(ArtifactCardNewCommentsTestTag, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(ArtifactCardCommentsButtonTestTag).assertContentDescriptionEquals("3 comments")

        summary = seen.copy(unseen = ArtifactCardUnseen(newerVersion = true, newComments = 2, firstNewComment = null))
        waitForIdle()
        onNodeWithTag(ArtifactCardNewVersionTestTag, useUnmergedTree = true).assertContentDescriptionEquals("New version since you last looked")
        onNodeWithTag(ArtifactCardNewCommentsTestTag, useUnmergedTree = true).assertExists()
        onNodeWithTag(ArtifactCardCommentsButtonTestTag).assertContentDescriptionEquals("3 comments, 2 new comments")
        assertEquals(plainHeight, onNodeWithTag("card").getBoundsInRoot().let { it.bottom - it.top }, "a card with news is as tall as one without")

        onNodeWithTag(ArtifactCardCommentsButtonTestTag).performClick()
        waitForIdle()
        assertEquals(1, commentsOpened)
    }
}
