package build.raft.app.image

import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.SharedThreadComposerAttachment
import build.raft.app.SharedThreadComposerDraftPersistence
import build.raft.app.thread.ThreadPendingSendFileClaimRegistry
import build.raft.app.thread.threadComposerSendTakeOverLocalImages
import build.raft.app.thread.threadInlineImageSourcePlan
import build.raft.app.thread.threadPendingSendOwnedTemporaryFileRefs
import build.raft.app.thread.threadSentAttachmentLocalImageSources
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * dm:@artin:#210: a sent image's bubble shows the picked image from the moment it is sent, through
 * the pending -> sent handoff. The device showed a broken-image icon for about 2 s, then blank, then
 * the server image.
 *
 * Root cause: the draft clear at send admission (`CompleteSend`) retired the picked file. The
 * sent-image local copy then could not read it (`sent_image_local_seed result=skipped`), and the
 * pending row lost the file it showed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RaftSentImageOriginalHandoffTest {
    /** Device files: draft retirement deletes them, the local-copy seed reads them. */
    private class Device(scope: CoroutineScope, val readGate: CompletableDeferred<Unit>? = null) {
        val files = mutableMapOf(PickedFileRef to PickedBytes)
        val retired = mutableListOf<String>()
        val claims = ThreadPendingSendFileClaimRegistry()
        val draft =
            SharedThreadComposerDraftPersistence(
                store = InMemoryRaftKeyValueStore(),
                retireTemporaryFileRefs = { _, refs ->
                    refs.forEach { ref ->
                        retired += ref
                        files.remove(ref)
                    }
                },
                pendingSendFileClaims = claims,
            )
        val store = mutableMapOf<String, RaftSentAttachmentImageBytes>()
        val sentImages =
            RaftSentAttachmentLocalImageRegistry(
                maxEntries = 64,
                maxSeedBytes = 1024,
                scope = scope,
                readLocalFile = { fileRef ->
                    readGate?.await()
                    files[fileRef]
                },
                storeProvider = {
                    object : RaftSentAttachmentImageStore {
                        override suspend fun write(key: String, bytes: ByteArray, mimeType: String?): Boolean {
                            store[key] = RaftSentAttachmentImageBytes(bytes, mimeType)
                            return true
                        }

                        override suspend fun read(key: String): RaftSentAttachmentImageBytes? = store[key]

                        override fun remove(key: String) {
                            store.remove(key)
                        }
                    }
                },
            )

        init {
            draft.save(DraftKey, "", asTask = false, uploadedAttachments = listOf(pickedImage()))
        }

        /** What `handleComposerSend` does, in its order: hand over the files, then clear the draft. */
        fun send() {
            val attachments = listOf(pickedImage())
            threadComposerSendTakeOverLocalImages(
                ownedTemporaryFileRefs = threadPendingSendOwnedTemporaryFileRefs(attachments, listOf(AttachmentId)),
                localImageSources = threadSentAttachmentLocalImageSources(attachments, listOf(AttachmentId)),
                fileClaims = claims,
                sentImages = sentImages,
            )
            draft.clear(DraftKey) // CompleteSend at admission
        }
    }

    @Test
    fun draftClearAtSendAdmissionLeavesThePickedFileToTheSendAndTheLocalCopyIsSeeded() = runTest {
        val device = Device(scope = this)

        device.send()
        advanceUntilIdle()

        assertEquals(emptyList(), device.retired, "the draft must not retire a file the send owns")
        assertTrue(PickedFileRef in device.files, "the pending row and the local copy still read the picked file")
        assertNull(device.draft.read(DraftKey), "the draft itself is cleared")
        assertContentEquals(PickedBytes, device.sentImages.read(AttachmentId)?.bytes, "local copy seeded from the picked file")
        assertEquals(raftSentAttachmentModel(AttachmentId), device.sentImages.localModel(AttachmentId))
    }

    @Test
    fun laterDraftWritesWhileTheSendIsOutLeaveItsFilesAlone() = runTest {
        val device = Device(scope = this)
        device.send()
        advanceUntilIdle()

        // Another draft write while the send is still out must not take the file either.
        device.draft.save(DraftKey, "typing", asTask = false)
        device.draft.clear(DraftKey)
        assertTrue(PickedFileRef in device.files)

        device.claims.release(listOf(PickedFileRef))
        assertEquals(emptySet(), device.claims.claimedAmong(listOf(PickedFileRef)))
    }

    @Test
    fun aFileClaimedByTwoSendsStaysUntilBothRelease() {
        val claims = ThreadPendingSendFileClaimRegistry()
        claims.claim(listOf(PickedFileRef))
        claims.claim(listOf(" $PickedFileRef "))
        claims.release(listOf(PickedFileRef))
        assertEquals(setOf(PickedFileRef), claims.claimedAmong(listOf(PickedFileRef, "file:///other.jpg")))
        claims.release(listOf(PickedFileRef))
        assertEquals(emptySet(), claims.claimedAmong(listOf(PickedFileRef)))
    }

    @Test
    fun localModelExistsBeforeThePendingRowRendersAndTheFetchWaitsForTheCopy() = runTest {
        val gate = CompletableDeferred<Unit>()
        val device = Device(scope = this, readGate = gate)

        device.send()
        // No coroutine has run yet: this is the pending row's first composition.
        assertEquals(raftSentAttachmentModel(AttachmentId), device.sentImages.localModel(AttachmentId))
        val fetch = async { device.sentImages.read(AttachmentId) }
        runCurrent()
        assertFalse(fetch.isCompleted, "the fetcher waits for the copy instead of failing")

        gate.complete(Unit)
        advanceUntilIdle()
        assertContentEquals(PickedBytes, fetch.await()?.bytes)
    }

    @Test
    fun pendingRowAndSentMessageRenderTheSameLocalSource() = runTest {
        val device = Device(scope = this)
        device.send()
        advanceUntilIdle()
        val localModel = device.sentImages.localModel(AttachmentId)
        assertNotNull(localModel)

        listOf(false, true).forEach { mayAnimate ->
            // The pending row's thumbnail is the picked file (its previewUri).
            val pending =
                threadInlineImageSourcePlan(
                    thumbnailUrl = PickedFileRef,
                    fallbackUrl = null,
                    localModel = localModel,
                    mayAnimate = mayAnimate,
                )
            // The canonical echo: direct uploads carry no thumbnail yet.
            val sent =
                threadInlineImageSourcePlan(
                    thumbnailUrl = null,
                    fallbackUrl = null,
                    localModel = localModel,
                    mayAnimate = mayAnimate,
                )
            assertEquals(raftSentAttachmentModel(AttachmentId), pending.source, "pending, mayAnimate=$mayAnimate")
            assertEquals(pending.source, sent.source, "no source change at the handoff, mayAnimate=$mayAnimate")
            assertFalse(sent.requestRemoteFallback, "the sent bubble does not ask for the server copy")
        }
    }

    @Test
    fun serverImageIsOnlyTheFallbackWhileTheLocalCopyIsThere() = runTest {
        val device = Device(scope = this)
        device.send()
        advanceUntilIdle()
        val localModel = device.sentImages.localModel(AttachmentId)

        val withThumbnail =
            threadInlineImageSourcePlan(
                thumbnailUrl = ServerThumbnail,
                fallbackUrl = null,
                localModel = localModel,
            )
        assertEquals(localModel, withThumbnail.source)
        assertEquals(ServerThumbnail, withThumbnail.fallbackSource, "the server image replaces the local one only on its error")

        // An animated image moves to the server thumbnail once it has one; the local copy stays as
        // its fallback and the surface keeps the local frame as the underlay until it decodes.
        val animated =
            threadInlineImageSourcePlan(
                thumbnailUrl = ServerThumbnail,
                fallbackUrl = null,
                localModel = localModel,
                mayAnimate = true,
            )
        assertEquals(ServerThumbnail, animated.source)
        assertEquals(localModel, animated.fallbackSource)
    }

    private companion object {
        const val DraftKey = "send=channel-1|parent=_|mention=channel-1"
        const val AttachmentId = "att-1"
        const val PickedFileRef = "file:///data/cache/thread-attachments/photo.jpg"
        const val ServerThumbnail = "https://cdn.example/thumbs/att-1.webp"
        val PickedBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x02)

        fun pickedImage() =
            SharedThreadComposerAttachment(
                id = AttachmentId,
                fileName = "photo.jpg",
                sizeBytes = PickedBytes.size.toLong(),
                mimeType = "image/jpeg",
                previewUri = PickedFileRef,
                status = "ready",
                fileRef = PickedFileRef,
                source = "platform_picker",
            )
    }
}
