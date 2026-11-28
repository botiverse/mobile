package build.raft.app

import build.raft.app.data.ArtifactLinkTarget
import build.raft.webcontainer.WebIsolationScope
import build.raft.webcontainer.pool.WebContainerKeepAlivePool
import build.raft.webcontainer.pool.WebContainerPoolKey
import build.raft.webcontainer.pool.WebPooledContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #proj-mobile:#441: a warm viewer WebView is booted again after the warm slot was promoted to an
 * Artifact, even with Artifacts parked; a full pool gives up its least-recently parked Artifact of
 * the scope (never the one on screen, never another surface's entry); never two warm slots.
 */
class RaftArtifactViewerRewarmTest {
    private class FakeView(var url: String) : WebPooledContainer {
        override val isolationScope: WebIsolationScope = WebIsolationScope.Default
        override val isDarkTheme: Boolean = false
        var destroyed = false
            private set

        override fun isHealthy(): Boolean = !destroyed

        override fun destroy() {
            destroyed = true
        }
    }

    private val web = "https://app.raft.build"
    private val maya = RaftArtifactViewerScope(web, "https://api.raft.build/api", "user-maya", "server-northwind")
    private val channel = "c0c0c0c0-0000-4000-8000-000000000001"
    private val lang = "zh-CN"
    private val token = "access-token-1"
    private val artifactA = ArtifactLinkTarget("pt_d65a0269-1111-4000-8000-000000000001")
    private val artifactB = ArtifactLinkTarget("pt_0a8e2b76-2222-4000-8000-000000000002")
    private val artifactC = ArtifactLinkTarget("pt_0a8e2b76-3333-4000-8000-000000000003")
    private val warmUrl = raftArtifactViewerWarmUrl(web, channel, hostHead = null, langTag = lang)

    private val pool = WebContainerKeepAlivePool<FakeView>(maxEntries = 3, nowMs = { 0L })
    private val cache = RaftArtifactViewerCache(onKeptSlotDropped = { pool.drop(key(it)) }, onKeptDocumentDropped = { pool.clearAll() })

    private fun key(k: String) = WebContainerPoolKey(k, WebIsolationScope.Default, isDarkTheme = false)

    private fun readKept(k: String): RaftWebViewKeptDocument? =
        pool.peek(key(k))?.let { RaftWebViewKeptDocument(src = it.url, currentUrl = it.url, loaded = true) }

    private fun slot(target: ArtifactLinkTarget) = maya.artifactKeepAliveKey(target, channel, hostHead = null, langTag = lang)

    /** What [RaftArtifactViewerPrewarmRuntime] does once settled; returns whether a warm slot was booted. */
    private fun prewarm(): Boolean {
        val boot =
            raftArtifactViewerPrepareWarmSlot(
                scope = maya,
                keptDocumentPresent = { readKept(it) != null },
                evictEldestParkedArtifact = { prefix ->
                    pool.evictEldestMatchingIfFull { it.keepAliveKey.startsWith(prefix) }?.keepAliveKey
                },
                onParkedArtifactEvicted = { cache.forgetSlotMetadataOnly(maya, it) },
            )
        if (boot) {
            cache.markKeptWarm(maya, token, channel, hostHead = null, langTag = lang, slotKey = maya.keepAliveKey)
            assertTrue(pool.park(key(maya.keepAliveKey), FakeView(warmUrl)))
        }
        return boot
    }

    /** Opens [target]: resolves (promoting the warm slot when it has none) and takes its WebView on screen. */
    private fun open(target: ArtifactLinkTarget): Pair<RaftArtifactKeptResolution, FakeView?> {
        val resolution =
            resolveRaftArtifactViewerKeptSlot(
                scope = maya,
                target = target,
                accessToken = token,
                conversationId = channel,
                hostHead = null,
                langTag = lang,
                useMultiSlot = true,
                cache = cache,
                readKept = ::readKept,
                promoteKept = { from, to -> pool.promote(key(from), key(to)) != null },
                dropKept = { pool.drop(key(it)) },
            )
        return resolution to pool.take(key(resolution.slotKey))
    }

    /** Closes the viewer: its WebView is parked under the Artifact's slot, showing it. */
    private fun close(target: ArtifactLinkTarget, view: FakeView?) {
        val shown = view ?: FakeView("")
        shown.url = raftArtifactViewerEmbeddedPageUrl(web, target, channel, null, lang) + "&hostToolbar=1"
        assertTrue(pool.park(key(slot(target)), shown))
        cache.rememberKeptDocument(maya, target, shown.url, token, slotKey = slot(target), renderedArtifact = true)
        cache.noteKeptBoot(maya, channel, null, lang, slotKey = slot(target))
    }

    @Test
    fun afterPromotionAWarmSlotIsBootedAgainWithArtifactsParked() {
        assertTrue(prewarm())
        val (openA, viewA) = open(artifactA)
        assertTrue(openA.promotedPrewarm)
        assertNotNull(viewA)
        close(artifactA, viewA)

        // Artifact A is parked now; before #441 this skipped the prewarm forever.
        assertTrue(pool.hasAnyMatching { it.keepAliveKey.startsWith(maya.artifactKeepAlivePrefix) })
        assertTrue(prewarm(), "a new warm slot must be booted once the old one was promoted")

        // So the next new Artifact opens on the warm path too, and A is still parked.
        val (openB, viewB) = open(artifactB)
        assertTrue(openB.promotedPrewarm)
        assertNotNull(viewB)
        assertNotNull(readKept(slot(artifactA)))
    }

    @Test
    fun neverTwoWarmSlots() {
        assertTrue(prewarm())
        val warm = pool.peek(key(maya.keepAliveKey))
        assertFalse(prewarm())
        assertFalse(prewarm())
        assertSame(warm, pool.peek(key(maya.keepAliveKey)))
        assertEquals(1, pool.size)
    }

    @Test
    fun fullPoolEvictsTheLeastRecentlyParkedArtifactNeverTheOneOnScreenOrAnotherSurface() {
        // Another surface's entry is the oldest in the pool; A and B were opened and closed.
        val appTab = FakeView("https://app.example/")
        assertTrue(pool.park(key("raft-app-tab|x"), appTab))
        close(artifactA, null)
        close(artifactB, null)

        // A again: its parked WebView goes on screen. The pool has room, so nothing is evicted.
        val (reopenA, viewA) = open(artifactA)
        assertFalse(reopenA.promotedPrewarm)
        assertNotNull(viewA)
        assertTrue(prewarm())
        assertEquals(3, pool.size)

        // C on the warm slot; A closes (parked again): the pool is full, C is on screen.
        val (openC, viewC) = open(artifactC)
        assertTrue(openC.promotedPrewarm)
        val onScreenC = assertNotNull(viewC)
        close(artifactA, viewA)
        assertEquals(3, pool.size)
        val parkedB = assertNotNull(pool.peek(key(slot(artifactB))))

        assertTrue(prewarm())

        assertTrue(parkedB.destroyed, "the least-recently parked Artifact makes room for the warm slot")
        assertNull(readKept(slot(artifactB)))
        assertFalse(cache.keptDocumentShows(maya, artifactB, slot(artifactB)))
        assertFalse(viewA.destroyed, "a more recently parked Artifact stays")
        assertNotNull(readKept(slot(artifactA)))
        assertFalse(onScreenC.destroyed, "the Artifact on screen is never evicted")
        assertFalse(appTab.destroyed, "another surface's entry is not given up for an Artifact prewarm")
        assertNotNull(readKept(maya.keepAliveKey))
        assertEquals(3, pool.size)
    }
}
