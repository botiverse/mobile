package build.raft.app.nav

import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.SceneStrategyScope
import build.raft.app.AUTH_ABOUT_PAGE
import build.raft.app.CHANNEL_SETTINGS_PAGE
import build.raft.app.RAFT_FILE_PREVIEW_PAGE
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.SETTINGS_ACCOUNT_PAGE
import build.raft.app.thread.THREAD_PAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

/**
 * Pure unit tests for [RaftOverlaySceneStrategy], [RaftOverlayScene], [raftOverlaySceneApplies],
 * [raftStackTopIsOverlay], and [raftStackOverlaidTopIndex] (#proj-mobile:#774 PR 6).
 */
class RaftOverlaySceneStrategyTest {
    private fun entry(
        pageName: String,
        contentKey: String = pageName,
    ): NavEntry<String> =
        NavEntry(
            key = contentKey,
            contentKey = contentKey,
            metadata = raftPagePresentationMetadata(pageName),
        ) {}

    @Test
    fun overlayAppliesOnlyWhenWideWithUnderlyingEntryAndDialogLightboxPresentation() {
        assertTrue(raftOverlaySceneApplies(wide = true, entryCount = 2, topPresentation = RaftPagePresentation.DialogLightbox))
        assertTrue(raftOverlaySceneApplies(wide = true, entryCount = 3, topPresentation = RaftPagePresentation.DialogLightbox))

        assertFalse(raftOverlaySceneApplies(wide = false, entryCount = 2, topPresentation = RaftPagePresentation.DialogLightbox))
        assertFalse(raftOverlaySceneApplies(wide = true, entryCount = 1, topPresentation = RaftPagePresentation.DialogLightbox))
        assertFalse(raftOverlaySceneApplies(wide = true, entryCount = 0, topPresentation = RaftPagePresentation.DialogLightbox))
        assertFalse(raftOverlaySceneApplies(wide = true, entryCount = 2, topPresentation = RaftPagePresentation.FullWindow))
        assertFalse(raftOverlaySceneApplies(wide = true, entryCount = 2, topPresentation = RaftPagePresentation.DetailSubStack))
        assertFalse(
            raftOverlaySceneApplies(
                wide = true,
                entryCount = 2,
                topPresentation = RaftPagePresentation.Supporting(RaftSupportingPaneSlot.Details),
            ),
        )
    }

    @Test
    fun wideStrategyReturnsOverlaySceneForFilePreviewOverWorkspace() {
        val shell = entry(RAFT_APP_SHELL_PAGE, "shell#0")
        val preview = entry(RAFT_FILE_PREVIEW_PAGE, "preview#1")
        val strategy = RaftOverlaySceneStrategy<String>(enabled = true)
        val scope = SceneStrategyScope<String>(onBack = {})

        val scene = with(strategy) { scope.calculateScene(listOf(shell, preview)) }
        val overlay = assertIs<RaftOverlayScene<String>>(scene)
        assertEquals("preview#1", overlay.key)
        assertEquals(listOf(preview), overlay.entries)
        assertEquals(listOf(shell), overlay.overlaidEntries)
        assertEquals(listOf(shell), overlay.previousEntries)
    }

    @Test
    fun narrowStrategyReturnsNullSoFilePreviewKeepsFullWindowScene() {
        val shell = entry(RAFT_APP_SHELL_PAGE, "shell#0")
        val preview = entry(RAFT_FILE_PREVIEW_PAGE, "preview#1")
        val strategy = RaftOverlaySceneStrategy<String>(enabled = false)
        val scope = SceneStrategyScope<String>(onBack = {})

        val scene = with(strategy) { scope.calculateScene(listOf(shell, preview)) }
        assertNull(scene)
    }

    @Test
    fun singleRootDialogLightboxReturnsNullToPreserveNonEmptyOverlaidEntries() {
        val previewOnly = entry(RAFT_FILE_PREVIEW_PAGE, "preview#0")
        val strategy = RaftOverlaySceneStrategy<String>(enabled = true)
        val scope = SceneStrategyScope<String>(onBack = {})

        val scene = with(strategy) { scope.calculateScene(listOf(previewOnly)) }
        assertNull(scene)
    }

    @Test
    fun nonLightboxTopReturnsNullEvenWhenLightboxSitsBelowIt() {
        val shell = entry(RAFT_APP_SHELL_PAGE, "shell#0")
        val preview = entry(RAFT_FILE_PREVIEW_PAGE, "preview#1")
        val about = entry(AUTH_ABOUT_PAGE, "about#2")
        val details = entry(CHANNEL_SETTINGS_PAGE, "details#3")
        val account = entry(SETTINGS_ACCOUNT_PAGE, "account#4")
        val strategy = RaftOverlaySceneStrategy<String>(enabled = true)
        val scope = SceneStrategyScope<String>(onBack = {})

        assertNull(with(strategy) { scope.calculateScene(listOf(shell, preview, about)) })
        assertNull(with(strategy) { scope.calculateScene(listOf(shell, details)) })
        assertNull(with(strategy) { scope.calculateScene(listOf(shell, account)) })
    }

    @Test
    fun stackOverlaidTopIndexResolvesUnderlyingVisiblePageAcrossStackShapes() {
        val stack = RaftPageStack()
        assertFalse(raftStackTopIsOverlay(stack.pages, wide = true))
        assertEquals(-1, raftStackOverlaidTopIndex(stack.pages, wide = true))

        // Push file preview over root shell.
        stack.open(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap()), from = stack.pages.last())
        assertTrue(raftStackTopIsOverlay(stack.pages, wide = true))
        assertEquals(0, raftStackOverlaidTopIndex(stack.pages, wide = true))
        assertFalse(raftStackTopIsOverlay(stack.pages, wide = false))
        assertEquals(-1, raftStackOverlaidTopIndex(stack.pages, wide = false))

        // Push a non-lightbox page above file preview -> overlay yields to full-window top.
        stack.open(AUTH_ABOUT_PAGE, JsonObject(emptyMap()), from = stack.pages.last())
        assertFalse(raftStackTopIsOverlay(stack.pages, wide = true))
        assertEquals(-1, raftStackOverlaidTopIndex(stack.pages, wide = true))

        // Pop back to file preview -> overlay resumes over root shell.
        stack.back()
        assertTrue(raftStackTopIsOverlay(stack.pages, wide = true))
        assertEquals(0, raftStackOverlaidTopIndex(stack.pages, wide = true))

        // Pop back to root, push thread, then push file preview -> underlying visible page is thread (index 1).
        stack.back()
        stack.open(THREAD_PAGE, JsonObject(emptyMap()), from = stack.pages.last())
        stack.open(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap()), from = stack.pages.last())
        assertTrue(raftStackTopIsOverlay(stack.pages, wide = true))
        assertEquals(1, raftStackOverlaidTopIndex(stack.pages, wide = true))
    }

    @Test
    fun strategyAndOverlaySceneEqualityFollowStructuralIdentity() {
        val shell = entry(RAFT_APP_SHELL_PAGE, "shell#0")
        val preview = entry(RAFT_FILE_PREVIEW_PAGE, "preview#1")
        val first = RaftOverlayScene(preview, listOf(shell), listOf(shell), onBack = {})
        val second = RaftOverlayScene(preview, listOf(shell), listOf(shell), onBack = {})
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())

        assertEquals(RaftOverlaySceneStrategy<String>(enabled = true), RaftOverlaySceneStrategy<String>(enabled = true))
        assertNotEquals(RaftOverlaySceneStrategy<String>(enabled = true), RaftOverlaySceneStrategy<String>(enabled = false))
    }
}
