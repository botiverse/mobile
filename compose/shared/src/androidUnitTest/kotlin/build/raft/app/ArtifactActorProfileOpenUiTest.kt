package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ArtifactFacts
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.ArtifactsHomeActor
import build.raft.app.data.ArtifactsHomeBehalf
import build.raft.app.data.ArtifactsHomeNews
import build.raft.app.data.ArtifactsHomeRow
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.ArtifactCardMenuTags
import build.raft.app.thread.ArtifactMessageCard
import build.raft.app.thread.ArtifactMetaAuthorLinkTestTag
import build.raft.app.thread.ArtifactMetaAuthorTestTag
import build.raft.app.thread.ArtifactMetaLine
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
 * Compose UI tests for tapping an Artifact author name across [ArtifactMetaLine],
 * [ArtifactMessageCard], [ArtifactsHomeTile], and [ArtifactsHomeListRow] (#proj-workspace:#523):
 * - Tapping an openable agent, human, or own ("You") author opens the profile and consumes the
 *   click without firing the enclosing card/tile/row `onOpen`.
 * - For personal assistants (`"Ottie for you"`), only `"Ottie"` is clickable while tapping
 *   `"for you"` passes through to the enclosing card's `onOpen`.
 * - Non-openable actors (`gone = "deleted"`, `gone = "system"`, omitted `id`) and `preview = true`
 *   cards render plain text with no `artifact-meta-author-link` target.
 * - Layout dimensions at rest match plain non-interactive `ArtifactMetaLine`.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class ArtifactActorProfileOpenUiTest {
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
        RaftTimeContext(
            localOffsetMinutes = 8 * 60,
            todayEpochDay = raftEpochDayForDate(2026, 11, 21),
            nowEpochMillis = 1_795_248_000_000L,
        )

    private fun ComposeUiTest.show(content: @Composable () -> Unit) {
        setContent {
            CompositionLocalProvider(LocalRaftTimeContextProvider provides RaftTimeContextProvider(timeContext)) {
                RaftDesignSystemTheme {
                    Box(Modifier.width(360.dp)) { content() }
                }
            }
        }
        waitForIdle()
    }

    private fun cardSummary(author: ArtifactsHomeActor?): ArtifactSummary =
        ArtifactSummary(
            id = "pt_0b6e0f7e-1c1a-4c4e-9a65-0f5e2b1d7a11",
            title = "Q3 revenue report",
            description = "Revenue by region with the October forecast.",
            kind = ArtifactKind.Html,
            version = 4,
            pinned = false,
            latestVersion = 4,
            home = ArtifactHome.Conversation("proj-workspace", dm = false),
            authorName = author?.displayName.orEmpty(),
            updatedAt = "2026-11-21T06:00:00.000Z",
            commentCount = 3,
            facts = ArtifactFacts(sizeBytes = 100),
            author = author,
        )

    @Test
    fun messageCardAuthorTapOpensProfileWithoutOpeningCardAndRespectsBehalfAndNonOpenableActors() = runRobolectricComposeUiTest {
        val readerId = "u_self"
        val agent = ArtifactsHomeActor("agent", "a_lagoon", "lagoon", "Lagoon")
        val ownUser = ArtifactsHomeActor("user", readerId, "kirby", "Kirby")
        val assistant =
            ArtifactsHomeActor(
                type = "agent",
                id = "a_ottie",
                name = "ottie",
                displayName = "Ottie",
                onBehalfOf = ArtifactsHomeBehalf(id = readerId, displayName = "Kirby"),
            )
        val deleted = ArtifactsHomeActor("user", "u_gone", "former", "Former", gone = "deleted")
        val system = ArtifactsHomeActor("agent", "a_sys", "sys", "System Bot", gone = "system")
        val outsider = ArtifactsHomeActor("agent", null, "remote", "Remote Agent")

        var currentActor by mutableStateOf<ArtifactsHomeActor?>(agent)
        var previewMode by mutableStateOf(false)
        var cardOpens = 0
        val openedActors = mutableListOf<String>()

        show {
            ArtifactMessageCard(
                summary = cardSummary(currentActor),
                onOpen = { cardOpens++ },
                readerId = readerId,
                preview = previewMode,
                onOpenAuthor = { actor -> openedActors += "${actor.type}:${actor.id}" },
            )
        }

        // 1. Agent author: tapping author opens profile and does NOT trigger card `onOpen`.
        onNodeWithTag(ArtifactMetaAuthorLinkTestTag).assertContentDescriptionEquals("Lagoon")
        onNodeWithTag(ArtifactMetaAuthorLinkTestTag).performClick()
        waitForIdle()
        assertEquals(listOf("agent:a_lagoon"), openedActors)
        assertEquals(0, cardOpens)

        // 2. Own ("You") author: still clickable and opens own user profile without opening card.
        currentActor = ownUser
        waitForIdle()
        onNodeWithText("You", useUnmergedTree = true).assertExists()
        onNodeWithTag(ArtifactMetaAuthorLinkTestTag).assertContentDescriptionEquals("You")
        onNodeWithTag(ArtifactMetaAuthorLinkTestTag).performClick()
        waitForIdle()
        assertEquals(listOf("agent:a_lagoon", "user:$readerId"), openedActors)
        assertEquals(0, cardOpens)

        // 3. Personal assistant ("Ottie for you"): only "Ottie" is the link target; tapping "for you" opens the card.
        currentActor = assistant
        waitForIdle()
        onNodeWithText("Ottie for you", useUnmergedTree = true).assertExists()
        val fullBounds = onNodeWithTag(ArtifactMetaAuthorTestTag, useUnmergedTree = true).getBoundsInRoot()
        val linkBounds = onNodeWithTag(ArtifactMetaAuthorLinkTestTag).getBoundsInRoot()
        assertTrue(
            linkBounds.right > linkBounds.left && linkBounds.right < fullBounds.right - 12.dp,
            "link target covers only 'Ottie', not ' for you' (link=$linkBounds, full=$fullBounds)",
        )
        onNodeWithTag(ArtifactMetaAuthorLinkTestTag).performClick()
        waitForIdle()
        assertEquals(listOf("agent:a_lagoon", "user:$readerId", "agent:a_ottie"), openedActors)
        assertEquals(0, cardOpens)

        // Tap the trailing "for you" words: passes through to outer card `onOpen`.
        onNodeWithTag(ArtifactMetaAuthorTestTag, useUnmergedTree = true).performTouchInput {
            click(Offset(width - 2f, height / 2f))
        }
        waitForIdle()
        assertEquals(1, cardOpens)
        assertEquals(3, openedActors.size)

        // 4. Preview card disables author link.
        previewMode = true
        waitForIdle()
        onAllNodesWithTag(ArtifactMetaAuthorLinkTestTag, useUnmergedTree = true).assertCountEquals(0)
        previewMode = false

        // 5. Deleted, system, and outsider (omitted id) render plain non-clickable text.
        for (nonOpenable in listOf(deleted, system, outsider)) {
            currentActor = nonOpenable
            waitForIdle()
            onAllNodesWithTag(ArtifactMetaAuthorLinkTestTag, useUnmergedTree = true).assertCountEquals(0)
        }
        onNodeWithTag(ArtifactCardMenuTags.Card).performClick()
        waitForIdle()
        assertEquals(2, cardOpens)
    }

    @Test
    fun homeTileAndListRowAuthorTapConsumesClickWithoutOpeningArtifact() = runRobolectricComposeUiTest {
        val tileAuthor = ArtifactsHomeActor("agent", "a_tile", "remy", "Remy")
        val rowAuthor = ArtifactsHomeActor("user", "u_row", "kirby", "Kirby")
        val tileRow =
            ArtifactsHomeRow(
                summary = cardSummary(tileAuthor),
                author = tileAuthor,
                openedAt = null,
                news = ArtifactsHomeNews(),
            )
        val listRow =
            ArtifactsHomeRow(
                summary = cardSummary(rowAuthor).copy(id = "pt_22222222-1c1a-4c4e-9a65-0f5e2b1d7a22", title = "Launch checklist"),
                author = rowAuthor,
                openedAt = null,
                news = ArtifactsHomeNews(),
            )
        var tileOpened = 0
        var rowOpened = 0
        val openedAuthors = mutableListOf<String>()

        show {
            Column {
                ArtifactsHomeTile(
                    row = tileRow,
                    readerId = "u_other",
                    serverName = "Northwind Labs",
                    byOpened = false,
                    dimmed = false,
                    settledEnabled = false,
                    settling = false,
                    onOpen = { tileOpened++ },
                    onCopyLink = null,
                    onSetSettled = null,
                    onOpenAuthor = { openedAuthors += "tile:${tileAuthor.id}" },
                    cover = { r, _, corner -> ArtifactsHomeTilePlaceholder(r.summary.kind, corner = corner) },
                )
                ArtifactsHomeListRow(
                    row = listRow,
                    readerId = "u_other",
                    serverName = "Northwind Labs",
                    byOpened = false,
                    wide = false,
                    dimmed = false,
                    settledEnabled = false,
                    settling = false,
                    onOpen = { rowOpened++ },
                    onCopyLink = null,
                    onSetSettled = null,
                    onOpenAuthor = { openedAuthors += "row:${rowAuthor.id}" },
                    thumbnail = { r, _ -> ArtifactsHomeRowThumbnailPlaceholder(r.summary.kind) },
                )
            }
        }

        val links = onAllNodesWithTag(ArtifactMetaAuthorLinkTestTag)
        links.assertCountEquals(2)
        links[0].performClick()
        waitForIdle()
        assertEquals(listOf("tile:a_tile"), openedAuthors)
        assertEquals(0, tileOpened)

        links[1].performClick()
        waitForIdle()
        assertEquals(listOf("tile:a_tile", "row:u_row"), openedAuthors)
        assertEquals(0, rowOpened)
    }

    @Test
    fun interactiveMetaLineKeepsExactAtRestDimensions() = runRobolectricComposeUiTest {
        show {
            Column {
                Box(Modifier.testTag("plain")) {
                    ArtifactMetaLine(author = "Ottie", authorBehalf = "for you", time = "2h ago", commentCount = 3)
                }
                Box(Modifier.testTag("linked")) {
                    ArtifactMetaLine(author = "Ottie", authorBehalf = "for you", time = "2h ago", commentCount = 3, onOpenAuthor = {})
                }
            }
        }
        val plainBounds = onNodeWithTag("plain").getBoundsInRoot()
        val linkedBounds = onNodeWithTag("linked").getBoundsInRoot()
        assertEquals(plainBounds.right - plainBounds.left, linkedBounds.right - linkedBounds.left)
        assertEquals(plainBounds.bottom - plainBounds.top, linkedBounds.bottom - linkedBounds.top)
    }
}
