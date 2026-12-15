package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.network.MultipartFile
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

// slock ad70fdaa, packages/server/src/routes/attachmentStickers.api.test.ts
class StickerReuseTest {
    @Test
    fun boundReuseReservesNewAttachmentAndOnlyMissingSourceFallsBack() = runTest {
        val owner = RaftExpectedAuthBinding("account", "access", "refresh", "server", "https://api.example.test/api")
        val old = newAttachmentUploadClientRequestId()
        val fresh = newAttachmentUploadClientRequestId()
        val key = newAttachmentUploadClientRequestId()
        var reply = HomeNetworkResponse(201, """{"attachment":{"id":"$fresh","filename":"wave.webp","mimeType":"image/webp","sizeBytes":76012,"thumbnailUrl":null}}""")
        val network = object : RaftNetworkClient, AuthorityBoundRaftNetworkClient {
            override suspend fun request(
                priority: DataRequestPriority, path: String, method: String, query: List<Pair<String, String>>,
                serverIdOverride: ServerId?, bodyText: String?,
            ): HomeNetworkResponse = error("unbound")
            override suspend fun uploadAttachmentsBound(
                priority: DataRequestPriority, channelId: ChannelId, files: List<MultipartFile>, expectedAuthority: RaftExpectedAuthBinding,
            ): HomeNetworkResponse = error("unexpected upload")
            override suspend fun requestBound(
                priority: DataRequestPriority, path: String, method: String, query: List<Pair<String, String>>,
                serverIdOverride: ServerId?, bodyText: String?, expectedAuthority: RaftExpectedAuthBinding,
            ): HomeNetworkResponse {
                assertEquals(owner, expectedAuthority)
                assertEquals("POST", method)
                assertEquals("attachments/$old/reuse", path)
                assertEquals(DataRequestPriority.Foreground, priority)
                val body = Json.parseToJsonElement(requireNotNull(bodyText)).jsonObject
                assertEquals(key, body.getValue("clientRequestId").jsonPrimitive.content)
                assertEquals("dest", body.getValue("channelId").jsonPrimitive.content)
                return reply
            }
        }
        val repo = checkNotNull(RealConversationRepository(
            sessionStore = InMemoryRaftAuthSessionStore(), networkClient = network,
        ).boundTo(owner))
        repeat(2) {
            val result = assertIs<DataResult.Content<AttachmentUploadResult>>(repo.reuseSticker(old, "dest", key))
            assertEquals(fresh, result.data.attachments.single().id.value)
        }
        reply = HomeNetworkResponse(404, null)
        assertNull(repo.reuseSticker(old, "dest", key))
        for (code in listOf(403, 409, 422, 500)) {
            reply = HomeNetworkResponse(code, null)
            assertIs<DataResult.Error>(repo.reuseSticker(old, "dest", key))
        }
    }
}
