package build.raft.app

import build.raft.app.data.ArtifactLinkTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * iPad Artifact column report (1.38.0): the column has no float window, so its page's ⋯ must not show one. `hostMenu`
 * names `float-window` only where it is offered, and a document booted with the other list is not reused.
 */
class RaftArtifactViewerFloatWindowHostMenuTest {
    private val web = "https://app.raft.build"
    private val env = "https://api.raft.build/api"
    private val maya = RaftArtifactViewerScope(web, env, "user-maya", "server-northwind")
    private val channel = "c0c0c0c0-0000-4000-8000-000000000001"
    private val artifact = ArtifactLinkTarget("pt_d65a0269-1111-4000-8000-000000000001")
    private val token = "access-token-1"

    @Test
    fun floatWindowIsOfferedOnlyAsAPageWithTheInAppBrowser() {
        assertTrue(raftArtifactViewerOffersFloatWindow(inColumn = false, supportsInAppBrowser = true))
        assertFalse(raftArtifactViewerOffersFloatWindow(inColumn = true, supportsInAppBrowser = true))
        assertFalse(raftArtifactViewerOffersFloatWindow(inColumn = false, supportsInAppBrowser = false))
        assertFalse(raftArtifactViewerOffersFloatWindow(inColumn = true, supportsInAppBrowser = false))
    }

    @Test
    fun columnHostMenuHasNoFloatWindow() {
        val column = raftArtifactViewerOffersFloatWindow(inColumn = true, supportsInAppBrowser = true)
        assertEquals("desktop-mode,copy-link,share-link", raftArtifactViewerHostMenu(desktopModeOffered = true, floatWindowOffered = column))
        assertEquals("copy-link,share-link", raftArtifactViewerHostMenu(desktopModeOffered = false, floatWindowOffered = column))
        val url = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 48, langTag = "zh-CN", desktopModeOffered = false, floatWindowOffered = column)
        assertTrue("hostMenu=copy-link,share-link,row-expand&" in url)
        assertFalse("float-window" in url)
        assertFalse(raftArtifactViewerHostMenuOffersFloatWindow(url))
        assertFalse(raftArtifactViewerHostMenuOffersFloatWindow(raftArtifactViewerWarmUrl(web, channel, 48, "zh-CN", false, floatWindowOffered = false)))
    }

    @Test
    fun fullPageHostMenuKeepsFloatWindow() {
        val page = raftArtifactViewerOffersFloatWindow(inColumn = false, supportsInAppBrowser = true)
        assertEquals(RAFT_ARTIFACT_VIEWER_HOST_MENU, raftArtifactViewerHostMenu(desktopModeOffered = true, floatWindowOffered = page))
        assertEquals(RAFT_ARTIFACT_VIEWER_HOST_MENU_WITHOUT_DESKTOP, raftArtifactViewerHostMenu(desktopModeOffered = false, floatWindowOffered = page))
        val url = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, langTag = "zh-CN", desktopModeOffered = true, floatWindowOffered = page)
        assertTrue(raftArtifactViewerHostMenuOffersFloatWindow(url))
        assertTrue(raftArtifactViewerHostMenuOffersDesktop(url))
        // Callers that do not say: the full list, as before.
        assertEquals(RAFT_ARTIFACT_VIEWER_HOST_MENU, raftArtifactViewerHostMenu(desktopModeOffered = true))
    }

    @Test
    fun desktopModeRulesDoNotDependOnTheFloatWindow() {
        for (float in listOf(true, false)) {
            assertTrue("desktop-mode" in raftArtifactViewerHostMenu(true, float).split(','))
            assertFalse("desktop-mode" in raftArtifactViewerHostMenu(false, float).split(','))
            for (action in RaftArtifactViewerHostAction.entries) {
                val expected =
                    when (action) {
                        RaftArtifactViewerHostAction.DesktopMode -> false
                        RaftArtifactViewerHostAction.FloatWindow -> float
                        RaftArtifactViewerHostAction.RowExpand -> false
                        RaftArtifactViewerHostAction.OpenInNewWindow -> false
                        else -> true
                    }
                assertEquals(expected, action.wireName in raftArtifactViewerHostMenu(false, float).split(','))
            }
        }
    }

    @Test
    fun floatWindowIsReadWithEncodedCommasAndNotByPrefix() {
        assertTrue(raftArtifactViewerHostMenuOffersFloatWindow("$web/artifacts/x?hostMenu=copy-link%2Cfloat-window"))
        assertFalse(raftArtifactViewerHostMenuOffersFloatWindow("$web/artifacts/x?hostMenu=copy-link%2Cshare-link"))
        assertFalse(raftArtifactViewerHostMenuOffersFloatWindow("$web/artifacts/x?embed=raft-settings-v1"))
        assertFalse(raftArtifactViewerHostMenuOffersFloatWindow("$web/artifacts/x?hostMenu=float-windows"))
    }

    @Test
    fun keptDocumentMatchCoversDesktopModeAndFloatWindow() {
        for (desktop in listOf(true, false)) {
            for (float in listOf(true, false)) {
                val booted = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, desktopModeOffered = desktop, floatWindowOffered = float)
                val kept = RaftWebViewKeptDocument(src = booted, currentUrl = booted, loaded = true)
                for (wantDesktop in listOf(true, false)) {
                    for (wantFloat in listOf(true, false)) {
                        assertEquals(
                            desktop == wantDesktop && float == wantFloat,
                            raftArtifactViewerKeptDocumentHostMenuMatches(kept, wantDesktop, wantFloat),
                            "booted desktop=$desktop float=$float; wanted desktop=$wantDesktop float=$wantFloat",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun pageDocumentIsNotReusedInTheColumnAndColumnDocumentNotAsAPage() {
        val pool = LinkedHashMap<String, RaftWebViewKeptDocument>()
        val cache = RaftArtifactViewerCache(onKeptSlotDropped = { pool.remove(it) }, onKeptDocumentDropped = { pool.clear() })
        val key = maya.artifactKeepAliveKey(artifact, channel, hostHead = 48, langTag = "zh-CN")
        fun park(float: Boolean) {
            val booted = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 48, langTag = "zh-CN", desktopModeOffered = false, floatWindowOffered = float)
            pool[key] = RaftWebViewKeptDocument(src = booted, currentUrl = "$booted&hostToolbar=1", loaded = true)
            cache.rememberKeptDocument(maya, artifact, booted, token, slotKey = key, renderedArtifact = true)
            cache.noteKeptBoot(maya, channel, 48, "zh-CN", slotKey = key)
        }
        fun resolve(float: Boolean, reasons: MutableList<String>) =
            resolveRaftArtifactViewerKeptSlot(
                scope = maya,
                target = artifact,
                accessToken = token,
                conversationId = channel,
                hostHead = 48,
                langTag = "zh-CN",
                useMultiSlot = true,
                cache = cache,
                readKept = pool::get,
                promoteKept = { _, _ -> false },
                dropKept = { pool.remove(it) },
                onDroppedReason = { reasons += it },
                desktopModeOffered = false,
                floatWindowOffered = float,
            )

        // Booted with float-window: the column (no float window) drops it.
        park(float = true)
        assertFalse(
            raftArtifactViewerInitialWarmBarReady(maya, artifact, token, channel, 48, "zh-CN", true, cache = cache, readKept = pool::get, desktopModeOffered = false, floatWindowOffered = false),
        )
        val columnReasons = mutableListOf<String>()
        assertNull(resolve(float = false, columnReasons).document)
        assertEquals(listOf("host_menu_changed"), columnReasons)
        assertNull(pool[key])

        // Booted in the column: reused there, dropped where the float window is offered.
        park(float = false)
        assertTrue(
            raftArtifactViewerInitialWarmBarReady(maya, artifact, token, channel, 48, "zh-CN", true, cache = cache, readKept = pool::get, desktopModeOffered = false, floatWindowOffered = false),
        )
        val sameReasons = mutableListOf<String>()
        assertNotNull(resolve(float = false, sameReasons).document)
        assertEquals(emptyList(), sameReasons)
        val pageReasons = mutableListOf<String>()
        assertNull(resolve(float = true, pageReasons).document)
        assertEquals(listOf("host_menu_changed"), pageReasons)
    }

    @Test
    fun warmDocumentForAPageIsLeftWarmForAColumnViewer() {
        val pool = LinkedHashMap<String, RaftWebViewKeptDocument>()
        val cache = RaftArtifactViewerCache(onKeptSlotDropped = { pool.remove(it) }, onKeptDocumentDropped = { pool.clear() })
        val warm = raftArtifactViewerWarmUrl(web, channel, null, "zh-CN", desktopModeOffered = false, floatWindowOffered = true)
        pool[maya.keepAliveKey] = RaftWebViewKeptDocument(src = warm, currentUrl = warm, loaded = true)
        cache.markKeptWarm(maya, token, channel, null, "zh-CN", slotKey = maya.keepAliveKey)
        var promoted = false
        val reasons = mutableListOf<String>()
        val resolution =
            resolveRaftArtifactViewerKeptSlot(
                scope = maya,
                target = artifact,
                accessToken = token,
                conversationId = channel,
                hostHead = null,
                langTag = "zh-CN",
                useMultiSlot = true,
                cache = cache,
                readKept = pool::get,
                promoteKept = { _, _ -> promoted = true; true },
                dropKept = { pool.remove(it) },
                onDroppedReason = { reasons += it },
                desktopModeOffered = false,
                floatWindowOffered = false,
            )
        assertFalse(promoted)
        assertNull(resolution.document)
        assertEquals(listOf("prewarm_host_menu_skipped"), reasons)
        assertNotNull(pool[maya.keepAliveKey])
    }
}
