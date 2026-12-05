package build.raft.app

import build.raft.app.base.BridgeModule
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.module.Module
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.PagerManager
import build.raft.app.data.RaftShellStoreScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for local playback URI resolution & caching (`dm:@artin:#192`):
 * downloaded videos and audio reuse their verified local `file://` / `content://` copy
 * instead of re-streaming and buffering from remote signed URLs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaftAttachmentLocalPlaybackUriTest {
    @AfterTest
    fun tearDown() {
        RaftAttachmentLocalPlaybackUriCache.clearForTest()
    }

    @Test
    fun recognizesLocalPlaybackUrisAndRejectsRemoteUrls() {
        assertTrue("file:///var/mobile/clip.mp4".isLocalAttachmentPlaybackUri())
        assertTrue("FILE:///tmp/demo.mov".isLocalAttachmentPlaybackUri())
        assertTrue("content://media/external/downloads/123".isLocalAttachmentPlaybackUri())
        assertFalse("https://cdn.raft.build/clip.mp4".isLocalAttachmentPlaybackUri())
        assertFalse("http://localhost/clip.mp4".isLocalAttachmentPlaybackUri())
        assertFalse("file://".isLocalAttachmentPlaybackUri())
        assertFalse("content://".isLocalAttachmentPlaybackUri())
        assertFalse("".isLocalAttachmentPlaybackUri())
    }

    @Test
    fun pathToFileUriPercentEncodesSpacesReservedCharsAndUnicode() {
        assertEquals(
            "file:///var/mobile/Containers/demo%20clip%20%231.mp4",
            raftAttachmentPathToFileUri("/var/mobile/Containers/demo clip #1.mp4"),
        )
        assertEquals(
            "file:///data/user/0/build.raft/cache/%E5%BD%95%E5%B1%8F.mp4",
            raftAttachmentPathToFileUri("/data/user/0/build.raft/cache/录屏.mp4"),
        )
        assertNull(raftAttachmentPathToFileUri("relative/path.mp4"))
        assertNull(raftAttachmentPathToFileUri("   "))
    }

    @Test
    fun extractsLocalPlaybackUriFromAndroidPublicDownloadAndIosPrivateCacheStatus() {
        val androidPublic =
            JSONObject()
                .put("status", "ok")
                .put("cached", true)
                .put("uri", "content://media/external/downloads/42")
                .put("privateCached", false)
                .put("privatePath", "")
        assertEquals("content://media/external/downloads/42", raftAttachmentCacheLocalPlaybackUri(androidPublic))

        val iosCached =
            JSONObject()
                .put("status", "ok")
                .put("cached", true)
                .put("privateCached", true)
                .put("privatePath", "/var/mobile/Library/Caches/demo clip.mp4")
                .put("uri", "file:///var/mobile/Library/Caches/demo%20clip.mp4")
        assertEquals("file:///var/mobile/Library/Caches/demo%20clip.mp4", raftAttachmentCacheLocalPlaybackUri(iosCached))

        val privateOnly =
            JSONObject()
                .put("status", "ok")
                .put("cached", false)
                .put("uri", "")
                .put("privateCached", true)
                .put("privatePath", "/data/cache/raft 录屏.mp4")
        assertEquals(
            "file:///data/cache/raft%20%E5%BD%95%E5%B1%8F.mp4",
            raftAttachmentCacheLocalPlaybackUri(privateOnly),
        )

        val missing = JSONObject().put("status", "missing").put("cached", false).put("privateCached", false)
        assertNull(raftAttachmentCacheLocalPlaybackUri(missing))
        assertNull(raftAttachmentCacheLocalPlaybackUri(null))
    }

    @Test
    fun cacheIsolatesByOwnerAndIgnoresRemoteUrls() {
        val ownerA = bindOwner("shell-a", "server-a")
        val ownerB = bindOwner("shell-b", "server-b")

        RaftAttachmentLocalPlaybackUriCache.put(ownerA, "att-1", "https://cdn.raft.build/att-1.mp4")
        assertNull(RaftAttachmentLocalPlaybackUriCache.get(ownerA, "att-1"))

        RaftAttachmentLocalPlaybackUriCache.put(ownerA, "att-1", "file:///cache/att-1.mp4")
        assertEquals("file:///cache/att-1.mp4", RaftAttachmentLocalPlaybackUriCache.get(ownerA, "att-1"))
        assertNull(RaftAttachmentLocalPlaybackUriCache.get(ownerB, "att-1"))

        RaftAttachmentLocalPlaybackUriCache.evict(ownerA, "att-1")
        assertNull(RaftAttachmentLocalPlaybackUriCache.get(ownerA, "att-1"))
    }

    @Test
    fun resolveLocalThreadMediaPreviewHydratesDirectlyFromLocalCacheAndUpgradesRemotePreview() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val owner = bindOwner("shell-local-video", "server-1")
        var statusPayload =
            JSONObject()
                .put("status", "ok")
                .put("cached", true)
                .put("uri", "content://media/external/downloads/99")
        val (pager, bridge) = attachStatusBridge("local-video-preview-test") { statusPayload }
        try {
            val loadingPayload =
                RaftFilePreviewPayload(
                    kind = "loading",
                    requestedKind = "video",
                    name = "demo.mp4",
                    externalFileName = "demo.mp4",
                    externalMimeType = "video/mp4",
                    source = RaftFilePreviewSourceThreadAttachment,
                    attachmentId = "att-video-99",
                )

            // 1. Initial load hits local cache directly -> kind="video" with local content:// URI.
            val hydrated =
                loadingPayload.resolveLocalThreadMediaPreviewIfAvailable(
                    bridge = bridge,
                    owner = owner,
                    savedFileHost = null,
                )
            assertNotNull(hydrated)
            assertEquals("video", hydrated.kind)
            assertEquals("content://media/external/downloads/99", hydrated.videoUrl)
            assertFalse(hydrated.audioOnly)
            assertEquals("content://media/external/downloads/99", RaftAttachmentLocalPlaybackUriCache.get(owner, "att-video-99"))

            // 2. Bypassed failed local URI returns null so caller falls back to remote signed URL.
            val bypassed =
                loadingPayload.resolveLocalThreadMediaPreviewIfAvailable(
                    bridge = bridge,
                    owner = owner,
                    bypassedLocalUris = setOf("content://media/external/downloads/99"),
                    savedFileHost = null,
                )
            assertNull(bypassed)

            // 3. An already-open remote video payload upgrades to local URI once downloaded.
            val remotePayload =
                loadingPayload.copy(
                    kind = "video",
                    videoUrl = "https://cdn.raft.build/signed/att-video-99.mp4",
                )
            val upgraded =
                remotePayload.upgradeVideoToLocalDownloadIfAvailable(
                    bridge = bridge,
                    owner = owner,
                    savedFileHost = null,
                )
            assertEquals("content://media/external/downloads/99", upgraded.videoUrl)

            // 4. Cache miss evicts any stale in-memory entry.
            statusPayload = JSONObject().put("status", "missing").put("cached", false)
            val missed =
                resolveLocalAttachmentPlaybackUri(
                    bridge = bridge,
                    attachmentId = "att-video-99",
                    fileName = "demo.mp4",
                    owner = owner,
                    mimeType = "video/mp4",
                    savedFileHost = null,
                )
            assertNull(missed)
            assertNull(RaftAttachmentLocalPlaybackUriCache.get(owner, "att-video-99"))
        } finally {
            PagerManager.unregister(pager)
            Dispatchers.resetMain()
        }
    }

    private fun bindOwner(shellId: String, serverId: String): AttachmentOwnerLease =
        assertNotNull(
            ProcessAttachmentAuthScopes.bind(
                storeScope = RaftShellStoreScope.create(shellId),
                session = SharedThreadStoreTest.sampleSession(),
                selectedServerId = serverId,
            )
        )

    private fun attachStatusBridge(
        pagerId: String,
        statusProvider: () -> JSONObject,
    ): Pair<Pager, BridgeModule> {
        val transport =
            HostBridgeTransport { method, _, callback ->
                if (method == BridgeModule.ATTACHMENT_CACHE_STATUS && callback != null) {
                    callback(statusProvider().toString())
                }
            }
        val noopNavigator =
            object : RaftCmpNavigator {
                override fun openPage(pageName: String, pageData: JsonObject) = Unit

                override fun closePage() = Unit
            }
        val pager =
            object : Pager() {
                override fun createExternalModules(): Map<String, Module> =
                    mapOf(BridgeModule.MODULE_NAME to BridgeModule())
            }.also {
                it.pagerId = pagerId
                it.pageData = PageData(JSONObject())
                it.host = RaftCmpHost(BridgeWireHostCapabilities(transport), noopNavigator, bridgeTransport = transport)
                PagerManager.register(it)
            }
        return pager to pager.acquireModule<BridgeModule>(BridgeModule.MODULE_NAME)
    }
}
