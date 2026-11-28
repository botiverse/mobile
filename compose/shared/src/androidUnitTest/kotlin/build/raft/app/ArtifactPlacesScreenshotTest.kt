package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ArtifactExcerpt
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactSettled
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.ArtifactsHomeActor
import build.raft.app.data.ArtifactsHomeBehalf
import build.raft.app.data.ArtifactsHomeNews
import build.raft.app.data.ArtifactsHomeRow
import build.raft.app.data.ConversationArtifact
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.raftEpochDayForDate
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftArtifactLinkCardView
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Places that show an Artifact besides the card under a message (raft-design
 * `products/raft-chat/artifact-in-lists.md`, the place × info table; web slock #17371), the ones
 * without a golden of their own elsewhere:
 * - `artifacts.home.list-rows` (+ `.dark`): the Artifacts home page's list rows at 390dp: a channel
 *   Artifact with news and comments, a public one, a settled server-wide one, a DM's;
 * - `artifact.link-card`: an Artifact link's item card (the latest, then a link to an older version);
 * - `channel.announcement-picker.artifacts`: the pin picker's Artifacts.
 * The home page's tiles are `artifacts.home.tiles.corner`, search's hits `search.artifacts.results`,
 * a channel's Files `thread.files-tab.artifacts`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h720dp-xxhdpi")
class ArtifactPlacesScreenshotTest {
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
    fun homeListRowsLight() = capture("artifacts.home.list-rows", RaftAppAppearance.Light) { HomeListRows() }

    @Test
    fun homeListRowsDark() = capture("artifacts.home.list-rows.dark", RaftAppAppearance.Dark) { HomeListRows() }

    @Test
    fun linkCardLight() = capture("artifact.link-card", RaftAppAppearance.Light) { LinkCards() }

    @Test
    fun announcementPickerLight() =
        RaftRobolectricScreenshot.capture(
            "channel.announcement-picker.artifacts",
            RaftAppAppearance.Light,
            reportDir = REPORT_DIR,
            activities = activities,
            root = { ShadowDialog.getLatestDialog()?.window?.decorView },
        ) {
            Page {
                ChannelAnnouncementPickerDialog(
                    replacing = false,
                    channelName = "proj-workspace",
                    view =
                        ChannelAnnouncementPickerView.Ready(
                            choices = pickerArtifacts.map { channelAnnouncementChoice(it) },
                            hasMore = false,
                            loadingMore = false,
                        ),
                    running = false,
                    error = null,
                    onRetry = {},
                    onShowMore = {},
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

    private fun capture(name: String, appearance: RaftAppAppearance, content: @Composable () -> Unit) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = REPORT_DIR, activities = activities) {
            Page {
                Column(
                    Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas).padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    content()
                }
            }
        }

    @Composable
    private fun Page(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
            }
        CompositionLocalProvider(
            LocalActivity provides RaftPageActivity(pager),
            LocalRaftTimeContextProvider provides RaftTimeContextProvider(placesTimeContext),
        ) {
            RaftDesignSystemTheme { content() }
        }
    }

    @Composable
    private fun HomeListRows() {
        homeRows.forEach { row ->
            ArtifactsHomeListRow(
                row = row,
                readerId = "u1",
                serverName = "Northwind Labs",
                byOpened = false,
                wide = false,
                dimmed = false,
                settledEnabled = true,
                settling = false,
                onOpen = {},
                onCopyLink = null,
                onSetSettled = null,
                thumbnail = { r, _ -> ArtifactsHomeRowThumbnailPlaceholder(r.summary.kind) },
            )
        }
    }

    @Composable
    private fun LinkCards() {
        linkSummaries.forEach { summary ->
            RaftArtifactLinkCardView(summary, Modifier.padding(horizontal = 16.dp).fillMaxWidth())
        }
    }

    private companion object {
        const val REPORT_DIR = "build/reports/artifact-places-screenshots"
    }
}

private val placesTimeContext =
    RaftTimeContext(
        localOffsetMinutes = 0,
        todayEpochDay = raftEpochDayForDate(2026, 11, 18),
        nowEpochMillis = 1_794_996_000_000L,
    )

private val kirby = ArtifactsHomeActor("user", "u2", "kirby", "Kirby")
private val remy = ArtifactsHomeActor("agent", "a1", "remy", "Remy")
private val ottie = ArtifactsHomeActor("agent", "a2", "ottie", "Ottie", onBehalfOf = ArtifactsHomeBehalf("u1", "Tenny"))

private fun placeSummary(
    id: String,
    title: String,
    kind: ArtifactKind,
    home: ArtifactHome,
    version: Int = 3,
    latestVersion: Int = version,
    pinned: Boolean = false,
    authorName: String = "Kirby",
    updatedAt: String = "2026-11-18T07:00:00.000Z",
    commentCount: Int = 0,
    settled: ArtifactSettled? = null,
    description: String? = null,
    excerpt: ArtifactExcerpt? = null,
) =
    ArtifactSummary(
        id = id,
        title = title,
        description = description ?: excerpt?.text,
        kind = kind,
        version = version,
        pinned = pinned,
        latestVersion = latestVersion,
        home = home,
        descriptionIsExcerpt = description == null && excerpt != null,
        authorName = authorName,
        updatedAt = updatedAt,
        commentCount = commentCount,
        settled = settled,
        settledShown = settled != null,
        following = true,
        excerpt = excerpt,
    )

private val homeRows =
    listOf(
        ArtifactsHomeRow(
            summary =
                placeSummary(
                    "pt_launch",
                    "Launch plan",
                    ArtifactKind.Markdown,
                    ArtifactHome.Conversation("proj-workspace", dm = false),
                    commentCount = 5,
                ),
            author = ottie,
            openedAt = null,
            news = ArtifactsHomeNews(newerVersion = true, newComments = 2),
        ),
        ArtifactsHomeRow(
            summary = placeSummary("pt_pricing", "Pricing page draft", ArtifactKind.Html, ArtifactHome.Public, updatedAt = "2026-11-18T05:30:00.000Z"),
            author = kirby,
            openedAt = null,
            news = ArtifactsHomeNews(),
        ),
        ArtifactsHomeRow(
            summary =
                placeSummary(
                    "pt_metrics",
                    "Weekly metrics for the whole server, every team",
                    ArtifactKind.Csv,
                    ArtifactHome.Server,
                    updatedAt = "2026-11-17T16:00:00.000Z",
                    settled = ArtifactSettled(remy, "2026-11-17T17:00:00.000Z", 3),
                ),
            author = remy,
            openedAt = null,
            news = ArtifactsHomeNews(),
        ),
        ArtifactsHomeRow(
            summary =
                placeSummary(
                    "pt_notes",
                    "Notes for our 1:1",
                    ArtifactKind.Text,
                    ArtifactHome.Conversation("dm-kirby", dm = true, peerDisplayName = "Kirby"),
                    updatedAt = "2026-11-16T10:00:00.000Z",
                    commentCount = 1,
                ),
            author = kirby,
            openedAt = null,
            news = ArtifactsHomeNews(),
        ),
    )

private val linkSummaries =
    listOf(
        placeSummary(
            "pt_launch",
            "Launch plan",
            ArtifactKind.Markdown,
            ArtifactHome.Conversation("proj-workspace", dm = false),
            excerpt = ArtifactExcerpt("Launch plan\nEverything we need before the public beta opens next week, and who owns each part of it."),
        ),
        placeSummary(
            "pt_pricing",
            "Pricing page draft",
            ArtifactKind.Html,
            ArtifactHome.Public,
            version = 2,
            latestVersion = 4,
            pinned = true,
            authorName = "Remy",
            updatedAt = "2026-11-17T12:00:00.000Z",
            description = "The three plans side by side, with the yearly discount.",
        ),
    )

private fun pickerArtifact(id: String, title: String, kind: ArtifactKind, version: Int, updatedAt: String) =
    ConversationArtifact(
        summary = placeSummary(id, title, kind, ArtifactHome.Conversation("proj-workspace", dm = false), version = version),
        updatedAt = updatedAt,
    )

private val pickerArtifacts =
    listOf(
        pickerArtifact("pt_checklist", "Release checklist", ArtifactKind.Markdown, 4, "2026-11-18T09:15:00.000Z"),
        pickerArtifact("pt_diagram", "Architecture diagram", ArtifactKind.Html, 2, "2026-11-17T15:00:00.000Z"),
        pickerArtifact("pt_rows", "Sign-ups by week", ArtifactKind.Csv, 7, "2026-11-12T09:00:00.000Z"),
    )
