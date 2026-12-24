package build.raft.webcontainer

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalEncodingApi::class)
class WebContainerShareTest {
    private class FakeSink : WebContainerShareSink {
        val files = LinkedHashMap<String, List<Pair<String, ArrayList<Byte>>>>()
        val discarded = ArrayList<String>()
        var failWrites = false

        override fun open(id: String, fileNames: List<String>) {
            files[id] = fileNames.map { it to ArrayList<Byte>() }
        }

        override fun append(id: String, fileIndex: Int, bytes: ByteArray) {
            if (failWrites) error("disk full")
            files.getValue(id)[fileIndex].second.addAll(bytes.toList())
        }

        override fun discard(id: String) {
            discarded += id
            files.remove(id)
        }

        fun bytes(id: String, fileIndex: Int): ByteArray = files.getValue(id)[fileIndex].second.toByteArray()
    }

    private var now = 1_000L
    private val sink = FakeSink()

    private fun receiver(maxBytes: Long = WEB_CONTAINER_SHARE_MAX_BYTES) =
        WebContainerShareReceiver(sink = sink, nowMillis = { now }, maxBytes = maxBytes)

    private fun startMsg(
        id: String,
        title: String = "",
        text: String = "",
        url: String = "",
        vararg files: Triple<String, String, Long>,
    ): String =
        buildJsonObject {
            put("k", "share-start")
            put("title", title)
            put("text", text)
            put("url", url)
            put(
                "files",
                buildJsonArray {
                    files.forEach { (name, type, size) ->
                        add(
                            buildJsonObject {
                                put("name", name)
                                put("type", type)
                                put("size", size)
                            },
                        )
                    }
                },
            )
            put("s", id)
        }.toString()

    private fun chunkMsg(id: String, file: Int, index: Int, bytes: ByteArray): String =
        buildJsonObject {
            put("k", "share-chunk")
            put("f", file)
            put("i", index)
            put("d", Base64.encode(bytes))
            put("s", id)
        }.toString()

    private fun endMsg(id: String): String =
        buildJsonObject {
            put("k", "share-end")
            put("s", id)
        }.toString()

    private fun List<WebContainerShareSignal>?.singleFailure(): WebContainerShareSignal.Failed =
        assertIs<WebContainerShareSignal.Failed>(assertNotNull(this).single())

    @Test
    fun shimScriptTargetsContainerDownloadPortAndEnforcesTopFrame() {
        val script = buildWebContainerShareShimScript()
        assertTrue(script.contains("window.$WEB_CONTAINER_DOWNLOAD_PORT_NAME"))
        assertTrue(script.contains("window.top!==window"))
        assertTrue(script.contains("n.canShare=canShare"))
        assertTrue(script.contains("n.share=function"))
        assertTrue(script.contains("__raftShareSettle"))
        assertTrue(script.contains("__raftShareAck"))
        assertTrue(webContainerIsShareMessage(startMsg("s1")))
        assertFalse(webContainerIsShareMessage("""{"t":"d1","k":"start"}"""))
    }

    @Test
    fun streamsJpegShareToSinkAndDeduplicatesNames() {
        val receiver = receiver()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val extra = "recap".encodeToByteArray()
        assertEquals(
            emptyList(),
            receiver.accept(
                startMsg(
                    id = "s1_1000",
                    files =
                        arrayOf(
                            Triple("raft-2026-recap.jpg", "image/jpeg", jpeg.size.toLong()),
                            Triple("raft-2026-recap.jpg", "image/jpeg", extra.size.toLong()),
                        ),
                ),
            ),
        )
        assertEquals(listOf("raft-2026-recap.jpg", "raft-2026-recap (2).jpg"), sink.files.getValue("s1_1000").map { it.first })
        assertEquals(
            listOf<WebContainerShareSignal>(WebContainerShareSignal.Ack("s1_1000")),
            receiver.accept(chunkMsg("s1_1000", 0, 0, jpeg.copyOfRange(0, 4))),
        )
        assertEquals(
            listOf<WebContainerShareSignal>(WebContainerShareSignal.Ack("s1_1000")),
            receiver.accept(chunkMsg("s1_1000", 0, 1, jpeg.copyOfRange(4, jpeg.size))),
        )
        assertEquals(
            listOf<WebContainerShareSignal>(WebContainerShareSignal.Ack("s1_1000")),
            receiver.accept(chunkMsg("s1_1000", 1, 0, extra)),
        )
        val ready = assertIs<WebContainerShareSignal.Ready>(assertNotNull(receiver.accept(endMsg("s1_1000"))).single())
        assertEquals("", ready.request.title)
        assertEquals(listOf("raft-2026-recap.jpg", "raft-2026-recap (2).jpg"), ready.request.files.map { it.name })
        assertContentEquals(jpeg, sink.bytes("s1_1000", 0))
        assertContentEquals(extra, sink.bytes("s1_1000", 1))
        assertEquals(0, receiver.pendingCount)
        assertTrue(sink.discarded.isEmpty())
    }

    @Test
    fun rejectsOutOfOrderOversizedAndInvalidMessages() {
        val receiver = receiver(maxBytes = 8L)
        assertNull(receiver.accept("""{"t":"d1","k":"chunk","d":"AA=="}"""))
        assertNull(receiver.accept("not-json"))
        assertEquals(
            "too_large",
            receiver.accept(startMsg("s1", files = arrayOf(Triple("a.jpg", "image/jpeg", 9L)))).singleFailure().reason,
        )
        assertEquals(emptyList(), receiver.accept(startMsg("s2", files = arrayOf(Triple("a.jpg", "image/jpeg", 4L)))))
        assertEquals(
            "chunk_order",
            receiver.accept(chunkMsg("s2", 0, 1, byteArrayOf(1, 2))).singleFailure().reason,
        )
        assertTrue(sink.files.isEmpty())
    }

    @Test
    fun expiresSilentShareAndEvictsOldestOverLimit() {
        val receiver = receiver()
        repeat(WEB_CONTAINER_SHARE_MAX_PENDING) { idx ->
            assertEquals(emptyList(), receiver.accept(startMsg("s$idx", files = arrayOf(Triple("a.jpg", "image/jpeg", 2L)))))
        }
        val evicted = receiver.accept(startMsg("s_new", files = arrayOf(Triple("a.jpg", "image/jpeg", 2L)))).singleFailure()
        assertEquals("s0", evicted.id)
        assertEquals("AbortError", evicted.errorName)
        assertEquals("evicted", evicted.reason)

        now += WEB_CONTAINER_SHARE_IDLE_TIMEOUT_MS + 1L
        val expired = receiver.expire()
        assertEquals(WEB_CONTAINER_SHARE_MAX_PENDING, expired.size)
        assertTrue(expired.all { it is WebContainerShareSignal.Failed && it.reason == "expired" })
        assertEquals(0, receiver.pendingCount)
    }

    @Test
    fun sanitizesHostileFileNamesAndResolvesIntentTypes() {
        val used = HashSet<String>()
        assertEquals("x.txt", webContainerShareFileName("../x", "text/plain", used))
        assertEquals("evil.pdf", webContainerShareFileName("..\\..\\evil.pdf", "", used))
        assertEquals("download.jpg", webContainerShareFileName("", "image/jpeg", used))
        assertEquals("download (2).jpg", webContainerShareFileName("..", "image/jpeg", used))
        val longMp4 = webContainerShareFileName("a".repeat(220) + ".mp4", "", used)
        assertTrue(longMp4.encodeToByteArray().size <= WEB_CONTAINER_SHARE_MAX_FILE_NAME_UTF8_BYTES)
        assertTrue(longMp4.endsWith(".mp4"))
        assertEquals("image/jpeg", webContainerShareIntentType(listOf("image/jpeg")))
        assertEquals("image/*", webContainerShareIntentType(listOf("image/jpeg", "image/png")))
        assertEquals("*/*", webContainerShareIntentType(listOf("image/jpeg", "application/pdf")))
        assertEquals("hello", webContainerShareText("title", "hello", ""))
        assertEquals("title", webContainerShareText("title", "", ""))
    }
}
