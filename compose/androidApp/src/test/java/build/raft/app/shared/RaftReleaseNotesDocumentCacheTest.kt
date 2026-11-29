package build.raft.app.shared

import build.raft.app.network.SharedDownloadedBytes
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RaftReleaseNotesDocumentCacheTest {
    private val sampleUrl = "https://hands.build/notes/raft-android?version_code=13200007&lang=zh-CN"

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("release_notes_cache_test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun prefetchCachesLargeReleaseHistoryOverLegacy256KbLimitAndServesFromDisk() = withTempDir { dir ->
        // Hands /notes/raft-android renders cumulative release history (~300 KB and growing).
        val largeHtml = ("<!doctype html><html><body>" + "a".repeat(320 * 1024) + "</body></html>").toByteArray()
        val fetchCount = AtomicInteger(0)
        val cache =
            RaftReleaseNotesDocumentCache(
                cacheDir = dir,
                fetcher = {
                    fetchCount.incrementAndGet()
                    SharedDownloadedBytes(bytes = largeHtml, contentType = "text/html; charset=utf-8")
                },
                logWarn = {},
            )

        assertTrue(cache.prefetch(sampleUrl))
        assertEquals(1, fetchCount.get())

        // Second prefetch sees disk hit and avoids network.
        assertTrue(cache.prefetch(sampleUrl))
        assertEquals(1, fetchCount.get())

        // WebView load hits disk immediately without hitting network.
        val doc = cache.loadForWebView(sampleUrl)
        assertNotNull(doc)
        assertEquals("disk", doc!!.source)
        assertEquals("text/html", doc.mimeType)
        assertArrayEquals(largeHtml, doc.bytes)
        assertEquals(1, fetchCount.get())
    }

    @Test
    fun refreshAfterOpenDetectsUnchangedAndUpdatedHtmlAndPreservesCacheOnFailure() = withTempDir { dir ->
        val v1 = "<html><body>v1 notes</body></html>".toByteArray()
        val v2 = "<html><body>v2 updated notes</body></html>".toByteArray()
        val serverPayload = AtomicReference<Result<SharedDownloadedBytes>>(
            Result.success(SharedDownloadedBytes(bytes = v1, contentType = "text/html; charset=utf-8"))
        )
        val fetchCount = AtomicInteger(0)
        val cache =
            RaftReleaseNotesDocumentCache(
                cacheDir = dir,
                fetcher = {
                    fetchCount.incrementAndGet()
                    serverPayload.get().getOrThrow()
                },
                logWarn = {},
            )

        // Prefetch caches v1 alongside update download.
        assertTrue(cache.prefetch(sampleUrl))
        assertEquals(1, fetchCount.get())

        // Open #1: serves cached v1 from disk; background refresh sees identical v1 -> Unchanged.
        val open1 = cache.loadForWebView(sampleUrl)
        assertEquals("disk", open1!!.source)
        assertArrayEquals(v1, open1.bytes)
        assertEquals(RaftReleaseNotesRefreshOutcome.Unchanged, cache.refreshAfterOpen(sampleUrl))
        assertEquals(2, fetchCount.get())

        // Server edits release notes to v2.
        serverPayload.set(Result.success(SharedDownloadedBytes(bytes = v2, contentType = "text/html; charset=utf-8")))

        // Open #2: still serves v1 immediately from disk; background refresh fetches v2 -> Updated!
        val open2 = cache.loadForWebView(sampleUrl)
        assertEquals("disk", open2!!.source)
        assertArrayEquals(v1, open2.bytes)
        assertEquals(RaftReleaseNotesRefreshOutcome.Updated, cache.refreshAfterOpen(sampleUrl))
        assertEquals(3, fetchCount.get())

        // WebView reloads after Updated and immediately gets v2 from disk.
        val reloaded = cache.loadForWebView(sampleUrl)
        assertEquals("disk", reloaded!!.source)
        assertArrayEquals(v2, reloaded.bytes)
        assertEquals(3, fetchCount.get())

        // Open #3 while offline: serves v2 from disk; background refresh fails safely without clobbering disk.
        serverPayload.set(Result.failure(RuntimeException("offline")))
        val open3 = cache.loadForWebView(sampleUrl)
        assertEquals("disk", open3!!.source)
        assertArrayEquals(v2, open3.bytes)
        assertEquals(RaftReleaseNotesRefreshOutcome.Failed, cache.refreshAfterOpen(sampleUrl))
        val stillCached = cache.loadForWebView(sampleUrl)
        assertEquals("disk", stillCached!!.source)
        assertArrayEquals(v2, stillCached.bytes)
    }

    @Test
    fun coldMissSkipsRedundantImmediateRefreshThenRevalidatesOnNextOpen() = withTempDir { dir ->
        val v1 = "<html><body>initial</body></html>".toByteArray()
        val v2 = "<html><body>edited</body></html>".toByteArray()
        val payload = AtomicReference(v1)
        val fetchCount = AtomicInteger(0)
        val cache =
            RaftReleaseNotesDocumentCache(
                cacheDir = dir,
                fetcher = {
                    fetchCount.incrementAndGet()
                    SharedDownloadedBytes(bytes = payload.get(), contentType = "text/html")
                },
                logWarn = {},
            )

        // Cold open: loadForWebView fetches live from network.
        val cold = cache.loadForWebView(sampleUrl)
        assertEquals("network", cold!!.source)
        assertArrayEquals(v1, cold.bytes)
        assertEquals(1, fetchCount.get())

        // Immediate refresh for the same cold open skips duplicate network fetch.
        assertEquals(RaftReleaseNotesRefreshOutcome.AlreadyFresh, cache.refreshAfterOpen(sampleUrl))
        assertEquals(1, fetchCount.get())

        // Subsequent open (or resume) now hits disk and revalidates against network.
        payload.set(v2)
        val warm = cache.loadForWebView(sampleUrl)
        assertEquals("disk", warm!!.source)
        assertArrayEquals(v1, warm.bytes)
        assertEquals(RaftReleaseNotesRefreshOutcome.Updated, cache.refreshAfterOpen(sampleUrl))
        assertEquals(2, fetchCount.get())
        assertArrayEquals(v2, cache.loadForWebView(sampleUrl)!!.bytes)
    }

    @Test
    fun concurrentPrefetchAndWebViewLoadDeduplicateIntoSingleNetworkFetch() = withTempDir { dir ->
        val html = "<html><body>shared flight</body></html>".toByteArray()
        val fetchCount = AtomicInteger(0)
        val fetchEntered = CountDownLatch(1)
        val releaseFetch = CountDownLatch(1)
        val cache =
            RaftReleaseNotesDocumentCache(
                cacheDir = dir,
                fetcher = {
                    fetchCount.incrementAndGet()
                    fetchEntered.countDown()
                    assertTrue(releaseFetch.await(5, TimeUnit.SECONDS))
                    SharedDownloadedBytes(bytes = html, contentType = "text/html")
                },
                logWarn = {},
            )

        val pool = Executors.newFixedThreadPool(2)
        try {
            val prefetchFuture = pool.submit<Boolean> { cache.prefetch(sampleUrl) }
            assertTrue(fetchEntered.await(5, TimeUnit.SECONDS))
            val webViewFuture = pool.submit<RaftReleaseNotesDocument?> { cache.loadForWebView(sampleUrl) }
            Thread.sleep(50)
            releaseFetch.countDown()

            assertTrue(prefetchFuture.get(5, TimeUnit.SECONDS))
            val doc = webViewFuture.get(5, TimeUnit.SECONDS)
            assertNotNull(doc)
            assertArrayEquals(html, doc!!.bytes)
            assertEquals(1, fetchCount.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun validatesUrlNormalizesFragmentRejectsBadPayloadsAndCleansOldFiles() = withTempDir { dir ->
        assertTrue(RaftReleaseNotesDocumentCache.isReleaseNotesUrl(sampleUrl))
        assertTrue(RaftReleaseNotesDocumentCache.isReleaseNotesUrl("$sampleUrl#v13200007"))
        assertFalse(RaftReleaseNotesDocumentCache.isReleaseNotesUrl("http://hands.build/notes/raft-android?version_code=13200007"))
        assertFalse(RaftReleaseNotesDocumentCache.isReleaseNotesUrl("https://example.com/notes/raft-android?version_code=13200007"))
        assertFalse(RaftReleaseNotesDocumentCache.isReleaseNotesUrl("https://hands.build/other/raft-android?version_code=13200007"))
        assertFalse(RaftReleaseNotesDocumentCache.isReleaseNotesUrl("https://hands.build/notes/raft-android?version_code=abc"))
        assertEquals(
            sampleUrl,
            RaftReleaseNotesDocumentCache.canonicalReleaseNotesUrl("$sampleUrl#section"),
        )

        val warnings = mutableListOf<String>()
        val cache =
            RaftReleaseNotesDocumentCache(
                cacheDir = dir,
                fetcher = { url ->
                    when {
                        "version_code=100" in url ->
                            SharedDownloadedBytes(bytes = "{}".toByteArray(), contentType = "application/json")
                        "version_code=101" in url ->
                            SharedDownloadedBytes(bytes = ByteArray(1024), contentType = "text/html")
                        else ->
                            SharedDownloadedBytes(bytes = "<html>ok $url</html>".toByteArray(), contentType = "text/html")
                    }
                },
                maxBytes = 512,
                maxFiles = 2,
                logWarn = { warnings += it },
            )

        assertFalse(cache.prefetch("https://hands.build/notes/raft-android?version_code=100&lang=en"))
        assertFalse(cache.prefetch("https://hands.build/notes/raft-android?version_code=101&lang=en"))
        assertEquals(2, warnings.size)
        assertNull(cache.loadForWebView("https://example.com/notes/raft-android?version_code=102"))
        assertEquals(
            RaftReleaseNotesRefreshOutcome.InvalidUrl,
            cache.refreshAfterOpen("https://example.com/notes/raft-android?version_code=102"),
        )

        // Fragment URL shares the same cache entry as bare URL.
        val u1 = "https://hands.build/notes/raft-android?version_code=201&lang=en"
        val u2 = "https://hands.build/notes/raft-android?version_code=202&lang=en"
        val u3 = "https://hands.build/notes/raft-android?version_code=203&lang=en"
        assertTrue(cache.prefetch(u1))
        assertEquals("disk", cache.loadForWebView("$u1#top")!!.source)
        assertTrue(cache.prefetch(u2))
        assertTrue(cache.prefetch(u3))

        val htmlFiles = dir.listFiles()?.filter { it.name.endsWith(".html") }.orEmpty()
        assertEquals(2, htmlFiles.size)
    }
}
