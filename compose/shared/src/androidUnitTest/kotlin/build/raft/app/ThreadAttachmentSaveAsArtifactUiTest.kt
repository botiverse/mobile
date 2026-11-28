package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ArtifactAttachmentSaveAttempt
import build.raft.app.data.ArtifactAttachmentSaveFailureReason
import build.raft.app.data.ArtifactAttachmentSaveRef
import build.raft.app.data.ArtifactAttachmentSavesSlice
import build.raft.app.data.ArtifactFacts
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactKind
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadAttachmentArtifactSaveBinding
import build.raft.app.thread.ThreadAttachmentArtifactSaveMenu
import build.raft.app.thread.ThreadAttachmentArtifactSaveTags
import build.raft.app.thread.ThreadSavedAttachmentArtifactLines
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h800dp-xxhdpi")
class ThreadAttachmentSaveAsArtifactUiTest {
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

    private val reportAttachment =
        RaftThreadAttachmentItem(
            id = "att-1",
            name = "report.pdf",
            mimeType = "application/pdf",
            sizeBytes = 2048L,
            sizeLabel = "2 KB",
        )

    private val notesAttachment =
        RaftThreadAttachmentItem(
            id = "att-2",
            name = "notes.md",
            mimeType = "text/markdown",
            sizeBytes = 512L,
            sizeLabel = "512 B",
        )

    private val sampleSummary =
        ArtifactSummary(
            id = "pt_11111111-1111-1111-1111-111111111111",
            title = "Q4 Report",
            description = null,
            kind = ArtifactKind.Pdf,
            version = 3,
            pinned = false,
            latestVersion = 3,
            home = ArtifactHome.Server,
            authorName = "Alice",
            updatedAt = "2026-11-28T10:00:00Z",
            commentCount = 0,
            facts = ArtifactFacts(sizeBytes = 2048),
        )

    @Test
    fun attachmentOverflowMenuTriggersSaveAsArtifactAndDownload() = runRobolectricComposeUiTest {
        var downloads = 0
        var saves = 0
        setContent {
            Host {
                ThreadAttachmentArtifactSaveMenu(
                    attachment = reportAttachment,
                    saving = false,
                    onDownload = { downloads += 1 },
                    onSaveAsArtifact = { saves += 1 },
                )
            }
        }
        waitForIdle()

        onNodeWithTag(ThreadAttachmentArtifactSaveTags.menuTrigger("att-1")).performClick()
        waitForIdle()
        onNodeWithText("Save as Artifact", useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, saves)
        assertEquals(0, downloads)

        onNodeWithTag(ThreadAttachmentArtifactSaveTags.menuTrigger("att-1")).performClick()
        waitForIdle()
        onNodeWithText("Download", useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(1, downloads)
    }

    @Test
    fun savedAndFailedRowsRenderVersionBadgeOpenLinkAndRetry() = runRobolectricComposeUiTest {
        val openedSaved = mutableListOf<String>()
        val retried = mutableListOf<String>()
        val binding =
            ThreadAttachmentArtifactSaveBinding(
                slice =
                    ArtifactAttachmentSavesSlice(
                        savedByAttachmentId = mapOf("att-1" to ArtifactAttachmentSaveRef.Ok(sampleSummary)),
                        attemptsByAttachmentId = mapOf("att-2" to ArtifactAttachmentSaveAttempt.Failed(ArtifactAttachmentSaveFailureReason.SaveFailed)),
                    ),
                onSave = { retried += it.id },
                onOpenSaved = { openedSaved += it.id },
                onOpenUnavailable = {},
            )
        setContent {
            Host {
                ThreadSavedAttachmentArtifactLines(
                    attachments = listOf(reportAttachment, notesAttachment),
                    binding = binding,
                    alignEnd = false,
                )
            }
        }
        waitForIdle()

        onNodeWithText("Q4 Report", useUnmergedTree = true).assertIsDisplayed().performClick()
        onNodeWithText("v3", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("notes.md: Couldn't save it as an Artifact.", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(ThreadAttachmentArtifactSaveTags.retryLink("att-2")).assertIsDisplayed().performClick()
        waitForIdle()

        assertEquals(listOf("pt_11111111-1111-1111-1111-111111111111"), openedSaved)
        assertEquals(listOf("att-2"), retried)
    }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme { content() }
        }
    }
}
