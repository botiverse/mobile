package build.raft.app

import build.raft.app.data.ArtifactLinkTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 1.40.0 (iPad Artifact column report): `hostMenu` names Desktop Mode only where it is offered, so the page's ⋯ never
 * shows a Desktop Mode item that does nothing; a document booted with the other list is not reused.
 */
class RaftArtifactViewerHostMenuTest {
    private val web = "https://app.raft.build"
    private val env = "https://api.raft.build/api"
    private val maya = RaftArtifactViewerScope(web, env, "user-maya", "server-northwind")
    private val channel = "c0c0c0c0-0000-4000-8000-000000000001"
    private val artifact = ArtifactLinkTarget("pt_d65a0269-1111-4000-8000-000000000001")
    private val token = "access-token-1"

    @Test
    fun hostMenuNamesDesktopModeOnlyWhereOffered() {
        assertEquals("desktop-mode,copy-link,share-link,float-window", raftArtifactViewerHostMenu(desktopModeOffered = true))
        assertEquals("copy-link,share-link,float-window", raftArtifactViewerHostMenu(desktopModeOffered = false))
        // Every other App item stays in both lists (RowExpand is the Artifact column's alone;
        // OpenInNewWindow is offered only when multi-scene standalone Artifact windows are supported).
        for (action in RaftArtifactViewerHostAction.entries) {
            val page = action != RaftArtifactViewerHostAction.RowExpand && action != RaftArtifactViewerHostAction.OpenInNewWindow
            assertEquals(page, action.wireName in raftArtifactViewerHostMenu(true).split(','))
            assertEquals(page && action != RaftArtifactViewerHostAction.DesktopMode, action.wireName in raftArtifactViewerHostMenu(false).split(','))
        }
    }

    @Test
    fun openInNewWindowIsOfferedOnlyOutsideStandaloneWindowWhenSupported() {
        assertTrue(raftArtifactViewerOffersOpenInNewWindow(standaloneWindow = false, supportsStandaloneWindow = true))
        assertFalse(raftArtifactViewerOffersOpenInNewWindow(standaloneWindow = true, supportsStandaloneWindow = true))
        assertFalse(raftArtifactViewerOffersOpenInNewWindow(standaloneWindow = false, supportsStandaloneWindow = false))
        assertFalse(raftArtifactViewerOffersOpenInNewWindow(standaloneWindow = true, supportsStandaloneWindow = false))

        val withNewWindow = raftArtifactViewerHostMenu(desktopModeOffered = false, floatWindowOffered = false, rowExpandOffered = true, openInNewWindowOffered = true)
        assertEquals("copy-link,share-link,row-expand,open-in-new-window", withNewWindow)
        val withoutNewWindow = raftArtifactViewerHostMenu(desktopModeOffered = false, floatWindowOffered = false, rowExpandOffered = false, openInNewWindowOffered = false)
        assertEquals("copy-link,share-link", withoutNewWindow)

        val offeredUrl = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 48, langTag = "zh-CN", desktopModeOffered = false, floatWindowOffered = false, openInNewWindowOffered = true)
        val standaloneUrl = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = null, langTag = "zh-CN", desktopModeOffered = false, floatWindowOffered = false, openInNewWindowOffered = false)
        assertTrue(raftArtifactViewerHostMenuOffersOpenInNewWindow(offeredUrl))
        assertFalse(raftArtifactViewerHostMenuOffersOpenInNewWindow(standaloneUrl))
        assertTrue(raftArtifactViewerHostMenuOffersOpenInNewWindow("$web/artifacts/x?hostMenu=copy-link%2Copen-in-new-window"))
        assertFalse(raftArtifactViewerHostMenuOffersOpenInNewWindow("$web/artifacts/x?hostMenu=open-in-new-windows"))

        val keptOffered = RaftWebViewKeptDocument(src = offeredUrl, currentUrl = offeredUrl, loaded = true)
        assertTrue(raftArtifactViewerKeptDocumentHostMenuMatches(keptOffered, desktopModeOffered = false, floatWindowOffered = false, openInNewWindowOffered = true))
        assertFalse(raftArtifactViewerKeptDocumentHostMenuMatches(keptOffered, desktopModeOffered = false, floatWindowOffered = false, openInNewWindowOffered = false))
    }

    @Test
    fun embeddedUrlsCarryTheOfferedList() {
        val offered = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 48, langTag = "zh-CN", desktopModeOffered = true)
        val notOffered = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 48, langTag = "zh-CN", desktopModeOffered = false)
        assertTrue("hostMenu=desktop-mode,copy-link,share-link,float-window" in offered)
        assertTrue("hostMenu=copy-link,share-link,float-window" in notOffered)
        assertFalse("desktop-mode" in notOffered)
        assertTrue(raftArtifactViewerHostMenuOffersDesktop(offered))
        assertFalse(raftArtifactViewerHostMenuOffersDesktop(notOffered))
        // The rest of the contract is the same either way.
        assertEquals(offered.replace("desktop-mode,", ""), notOffered)

        assertFalse(raftArtifactViewerHostMenuOffersDesktop(raftArtifactViewerWarmUrl(web, channel, 48, "zh-CN", desktopModeOffered = false)))
        assertTrue(raftArtifactViewerHostMenuOffersDesktop(raftArtifactViewerWarmUrl(web, channel, 48, "zh-CN", desktopModeOffered = true)))
        assertFalse(raftArtifactViewerEmbedQuery(desktopModeOffered = false).contains("desktop-mode"))
        // Default (callers that do not know): the full list, as before.
        assertEquals(RaftArtifactViewerEmbedQuery, raftArtifactViewerEmbedQuery().substringBefore("&hostConversation"))
    }

    @Test
    fun hostMenuIsReadWithEncodedCommasAndWithoutOne() {
        assertTrue(raftArtifactViewerHostMenuOffersDesktop("$web/artifacts/x?hostMenu=copy-link%2Cdesktop-mode"))
        assertFalse(raftArtifactViewerHostMenuOffersDesktop("$web/artifacts/x?hostMenu=copy-link%2Cshare-link"))
        assertFalse(raftArtifactViewerHostMenuOffersDesktop("$web/artifacts/x?embed=raft-settings-v1"))
        assertFalse(raftArtifactViewerHostMenuOffersDesktop("$web/artifacts/x?hostMenu=desktop-modes"))
    }

    @Test
    fun keptDocumentMatchesByTheListItBootedWith() {
        val bootedOffered = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, desktopModeOffered = true)
        val bootedNot = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, desktopModeOffered = false)
        // The source (first address) decides, not where the page's address went since.
        val kept = RaftWebViewKeptDocument(src = bootedOffered, currentUrl = bootedNot, loaded = true)
        assertTrue(raftArtifactViewerKeptDocumentHostMenuMatches(kept, desktopModeOffered = true))
        assertFalse(raftArtifactViewerKeptDocumentHostMenuMatches(kept, desktopModeOffered = false))
        // No source known: the current address.
        val noSrc = RaftWebViewKeptDocument(src = "", currentUrl = bootedNot, loaded = true)
        assertTrue(raftArtifactViewerKeptDocumentHostMenuMatches(noSrc, desktopModeOffered = false))
    }

    @Test
    fun keptSlotBootedWithTheOtherListIsDroppedAndOneWithTheSameIsReused() {
        val pool = LinkedHashMap<String, RaftWebViewKeptDocument>()
        val cache = RaftArtifactViewerCache(onKeptSlotDropped = { pool.remove(it) }, onKeptDocumentDropped = { pool.clear() })
        val key = maya.artifactKeepAliveKey(artifact, channel, hostHead = 48, langTag = "zh-CN")
        val booted = raftArtifactViewerEmbeddedPageUrl(web, artifact, channel, hostHead = 48, langTag = "zh-CN", desktopModeOffered = true)
        fun park() {
            pool[key] = RaftWebViewKeptDocument(src = booted, currentUrl = "$booted&hostToolbar=1", loaded = true)
            cache.rememberKeptDocument(maya, artifact, booted, token, slotKey = key, renderedArtifact = true)
            cache.noteKeptBoot(maya, channel, 48, "zh-CN", slotKey = key)
        }
        fun resolve(offered: Boolean, reasons: MutableList<String>) =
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
                desktopModeOffered = offered,
            )

        park()
        val sameReasons = mutableListOf<String>()
        assertNotNull(resolve(offered = true, sameReasons).document)
        assertEquals(emptyList(), sameReasons)
        assertTrue(
            raftArtifactViewerInitialWarmBarReady(maya, artifact, token, channel, 48, "zh-CN", true, cache = cache, readKept = pool::get, desktopModeOffered = true),
        )
        assertFalse(
            raftArtifactViewerInitialWarmBarReady(maya, artifact, token, channel, 48, "zh-CN", true, cache = cache, readKept = pool::get, desktopModeOffered = false),
        )

        // Now opened where Desktop Mode is not offered (a wider column): the parked document's ⋯ would show a dead item.
        val reasons = mutableListOf<String>()
        val resolution = resolve(offered = false, reasons)
        assertNull(resolution.document)
        assertEquals(listOf("host_menu_changed"), reasons)
        assertNull(pool[key])
    }

    @Test
    fun warmDocumentWithTheOtherListIsLeftWarmNotPromoted() {
        val pool = LinkedHashMap<String, RaftWebViewKeptDocument>()
        val cache = RaftArtifactViewerCache(onKeptSlotDropped = { pool.remove(it) }, onKeptDocumentDropped = { pool.clear() })
        val warm = raftArtifactViewerWarmUrl(web, channel, null, "zh-CN", desktopModeOffered = true)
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
            )
        assertFalse(promoted)
        assertFalse(resolution.promotedPrewarm)
        assertNull(resolution.document)
        assertEquals(listOf("prewarm_host_menu_skipped"), reasons)
        assertNotNull(pool[maya.keepAliveKey])
    }
}
