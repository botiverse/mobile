package build.raft.app

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AuthenticatedRouteOwner
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.ThreadAttachmentOpenTarget
import build.raft.app.model.ForwardMessageAttachment
import build.raft.app.model.ForwardMessageBundle
import build.raft.app.model.ForwardMessageItem
import build.raft.app.thread.LocalThreadInlineImageFallbackHost
import build.raft.app.thread.RaftThreadAttachmentItem
import build.raft.app.thread.ThreadForwardBundleCard
import build.raft.app.thread.ThreadInlineAttachmentUrlBatcher
import build.raft.app.thread.ThreadInlineAttachmentUrlRefreshCoalesceMillis
import build.raft.app.thread.ThreadInlineImageFailedPlaceholderTestTag
import build.raft.app.thread.ThreadInlineImageFallbackHost
import build.raft.app.thread.ThreadInlineImageFallbackState
import build.raft.app.thread.ThreadMessageAttachments
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import coil3.compose.asPainter
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * End-to-end Compose UI behavior tests for inline image single signed-URL refetch:
 * - First load failure on a non-thumbnail signed-URL image invalidates the cached URL, keeps
 *   loading appearance while refetching, and retries once before showing the failure placeholder.
 * - An identical refetched URL (minted within the same second) still triggers a fresh single retry.
 * - A failed or empty refetch transitions straight to the failure placeholder.
 * - Concurrent tile failures coalesce into one `/attachments/urls` batch within 50 ms.
 * - Thumbnail sources show the placeholder immediately without requesting a signed URL.
 * - Forwarded-bundle inline image galleries share the exact same behavior.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThreadInlineImageRefetchOnceUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val owner =
        AuthenticatedRouteOwner(
            environmentId = "https://api.raft.build",
            accountId = "user-1",
            serverId = "server-1",
        )

    private fun ComposeUiTest.advance(millis: Long) {
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeBy(millis)
        waitForIdle()
    }

    private fun ComposeUiTest.placeholderCount(): Int =
        onAllNodesWithTag(ThreadInlineImageFailedPlaceholderTestTag, useUnmergedTree = true).fetchSemanticsNodes().size

    @Composable
    private fun InlineImageHost(
        urlCache: RaftFilePreviewAttachmentUrlCache,
        fetchBatch: suspend (List<String>) -> ThreadApiResult<Map<String, ThreadAttachmentOpenTarget>>,
        previewHandler: AsyncImagePreviewHandler,
        content: @Composable () -> Unit,
    ) {
        val scope = rememberCoroutineScope()
        val stateHolder = remember { mutableStateOf(ThreadInlineImageFallbackState()) }
        var state by stateHolder
        val batcher =
            remember(scope, urlCache) {
                ThreadInlineAttachmentUrlBatcher(
                    coroutineScope = scope,
                    ownerProvider = { owner },
                    urlCache = urlCache,
                    fetchBatch = fetchBatch,
                    readState = { stateHolder.value },
                    writeState = { next -> stateHolder.value = next },
                    debounceMillis = 30L,
                    refreshCoalesceMillis = ThreadInlineAttachmentUrlRefreshCoalesceMillis,
                )
            }
        val host =
            ThreadInlineImageFallbackHost(
                state = state,
                requestFallback = batcher::request,
                onFallbackError = batcher::invalidateAndRetry,
                retryFallback = batcher::retry,
                peekCachedUrl = batcher::peekCachedUrl,
            )
        CompositionLocalProvider(
            LocalInspectionMode provides true,
            LocalAsyncImagePreviewHandler provides previewHandler,
            LocalThreadInlineImageFallbackHost provides host,
        ) {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize()) {
                    content()
                }
            }
        }
    }

    private fun successState(request: coil3.request.ImageRequest): AsyncImagePainter.State.Success {
        val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).asImage()
        return AsyncImagePainter.State.Success(image.asPainter(request.context), SuccessResult(image, request))
    }

    private fun errorState(request: coil3.request.ImageRequest): AsyncImagePainter.State.Error =
        AsyncImagePainter.State.Error(null, ErrorResult(null, request, IllegalStateException("load failed")))

    private fun signedAttachment(id: String, name: String = "shot.png", thumbnailUrl: String? = null) =
        RaftThreadAttachmentItem(
            id = id,
            name = name,
            mimeType = "image/png",
            sizeBytes = 1024,
            thumbnailUrl = thumbnailUrl,
        )

    @Test
    fun firstLoadErrorKeepsLoadingDuringHeldRefetchRetriesOnceThenShowsPlaceholder() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            val urlCache = RaftFilePreviewAttachmentUrlCache()
            val batches = mutableListOf<List<String>>()
            val imageLoads = mutableListOf<String>()
            val releaseRefetch = CompletableDeferred<Unit>()
            val handler =
                AsyncImagePreviewHandler { _, request ->
                    imageLoads += request.data.toString()
                    errorState(request)
                }

            setContent {
                InlineImageHost(
                    urlCache = urlCache,
                    fetchBatch = { ids ->
                        batches += ids
                        val attempt = batches.size
                        if (attempt == 2) releaseRefetch.await()
                        ThreadApiResult.Success(
                            ids.associateWith { id ->
                                ThreadAttachmentOpenTarget("https://files.example/$id-$attempt.png", null)
                            }
                        )
                    },
                    previewHandler = handler,
                ) {
                    ThreadMessageAttachments(
                        attachments = listOf(signedAttachment("att-img")),
                        alignEnd = false,
                        onOpenAttachment = {},
                    )
                }
            }

            // Initial batch (30ms debounce) resolves att-img-1.png, which fails and triggers a 50ms refresh.
            advance(40L)
            assertEquals(listOf(listOf("att-img")), batches)
            assertEquals(listOf("https://files.example/att-img-1.png"), imageLoads)
            assertEquals(0, placeholderCount(), "must stay in loading appearance while refetch is queued")

            // Refresh batch fires at 50ms and is held: still no failed placeholder.
            advance(60L)
            assertEquals(2, batches.size)
            assertEquals(listOf("att-img"), batches[1])
            assertEquals(0, placeholderCount(), "must stay in loading appearance while refetch is in flight")

            // Release fresh URL att-img-2.png, which also fails -> placeholder appears with no 3rd fetch.
            releaseRefetch.complete(Unit)
            advance(100L)
            assertEquals(
                listOf("https://files.example/att-img-1.png", "https://files.example/att-img-2.png"),
                imageLoads,
            )
            assertEquals(1, placeholderCount())
            assertEquals(2, batches.size, "one automatic refetch only")
        }

    @Test
    fun identicalRefetchedUrlStillTriggersSingleRetryBeforePlaceholder() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            val urlCache = RaftFilePreviewAttachmentUrlCache()
            val batches = mutableListOf<List<String>>()
            val imageLoads = mutableListOf<String>()
            val handler =
                AsyncImagePreviewHandler { _, request ->
                    imageLoads += request.data.toString()
                    errorState(request)
                }

            setContent {
                InlineImageHost(
                    urlCache = urlCache,
                    fetchBatch = { ids ->
                        batches += ids
                        ThreadApiResult.Success(
                            ids.associateWith { id ->
                                ThreadAttachmentOpenTarget("https://files.example/$id-same.png", null)
                            }
                        )
                    },
                    previewHandler = handler,
                ) {
                    ThreadMessageAttachments(
                        attachments = listOf(signedAttachment("att-img")),
                        alignEnd = false,
                        onOpenAttachment = {},
                    )
                }
            }

            advance(40L)
            assertEquals(1, batches.size)
            assertEquals(listOf("https://files.example/att-img-same.png"), imageLoads)
            assertEquals(0, placeholderCount())

            // Coalesced refetch returns the exact same URL -> Coil loads it a second time, then stops.
            advance(100L)
            assertEquals(2, batches.size, "one automatic refetch only")
            assertEquals(
                listOf("https://files.example/att-img-same.png", "https://files.example/att-img-same.png"),
                imageLoads,
                "identical refetched URL must still trigger a second load attempt",
            )
            assertEquals(1, placeholderCount())
        }

    @Test
    fun failedRefetchShowsPlaceholderImmediately() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            val urlCache = RaftFilePreviewAttachmentUrlCache()
            val batches = mutableListOf<List<String>>()
            val handler = AsyncImagePreviewHandler { _, request -> errorState(request) }

            setContent {
                InlineImageHost(
                    urlCache = urlCache,
                    fetchBatch = { ids ->
                        batches += ids
                        if (batches.size == 2) {
                            ThreadApiResult.Failure(code = 503, contractCode = "unavailable")
                        } else {
                            ThreadApiResult.Success(
                                ids.associateWith { id ->
                                    ThreadAttachmentOpenTarget("https://files.example/$id-1.png", null)
                                }
                            )
                        }
                    },
                    previewHandler = handler,
                ) {
                    ThreadMessageAttachments(
                        attachments = listOf(signedAttachment("att-img")),
                        alignEnd = false,
                        onOpenAttachment = {},
                    )
                }
            }

            advance(120L)
            assertEquals(2, batches.size)
            assertEquals(1, placeholderCount())
        }

    @Test
    fun concurrentGalleryFailuresCoalesceIntoOneRefreshBatch() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            val urlCache = RaftFilePreviewAttachmentUrlCache()
            val batches = mutableListOf<List<String>>()
            val handler =
                AsyncImagePreviewHandler { _, request ->
                    val url = request.data.toString()
                    if (url.endsWith("-1.png")) errorState(request) else successState(request)
                }

            setContent {
                InlineImageHost(
                    urlCache = urlCache,
                    fetchBatch = { ids ->
                        batches += ids
                        val attempt = batches.size
                        ThreadApiResult.Success(
                            ids.associateWith { id ->
                                ThreadAttachmentOpenTarget("https://files.example/$id-$attempt.png", null)
                            }
                        )
                    },
                    previewHandler = handler,
                ) {
                    ThreadMessageAttachments(
                        attachments = listOf(signedAttachment("att-a", "a.png"), signedAttachment("att-b", "b.png")),
                        alignEnd = false,
                        onOpenAttachment = {},
                    )
                }
            }

            advance(120L)
            assertEquals(
                listOf(listOf("att-a", "att-b"), listOf("att-a", "att-b")),
                batches,
                "concurrent failures in one gallery must coalesce into a single refresh batch",
            )
            assertEquals(0, placeholderCount())
        }

    @Test
    fun mixedGalleryThumbnailFailureShowsPlaceholderWithoutUrlRequest() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            val urlCache = RaftFilePreviewAttachmentUrlCache()
            val batches = mutableListOf<List<String>>()
            val handler =
                AsyncImagePreviewHandler { _, request ->
                    val url = request.data.toString()
                    if (url == "https://cdn.example/thumb.png") errorState(request) else successState(request)
                }

            setContent {
                InlineImageHost(
                    urlCache = urlCache,
                    fetchBatch = { ids ->
                        batches += ids
                        ThreadApiResult.Success(
                            ids.associateWith { id ->
                                ThreadAttachmentOpenTarget("https://files.example/$id-1.png", null)
                            }
                        )
                    },
                    previewHandler = handler,
                ) {
                    ThreadMessageAttachments(
                        attachments =
                            listOf(
                                signedAttachment("att-img", "shot.png", thumbnailUrl = null),
                                signedAttachment("att-thumb", "thumb.png", thumbnailUrl = "https://cdn.example/thumb.png"),
                            ),
                        alignEnd = false,
                        onOpenAttachment = {},
                    )
                }
            }

            advance(200L)
            assertEquals(1, placeholderCount(), "only the failed thumbnail tile shows a placeholder")
            assertEquals(
                listOf(listOf("att-img")),
                batches,
                "thumbnail load failure must not trigger any /attachments/urls request",
            )
        }

    @Test
    fun forwardedBundleInlineImageRefetchesOnceIncludingIdenticalUrlThenShowsPlaceholder() =
        runRobolectricComposeUiTest {
            mainClock.autoAdvance = false
            val urlCache = RaftFilePreviewAttachmentUrlCache()
            val batches = mutableListOf<List<String>>()
            val imageLoads = mutableListOf<String>()
            val releaseRefetch = CompletableDeferred<Unit>()
            val handler =
                AsyncImagePreviewHandler { _, request ->
                    imageLoads += request.data.toString()
                    errorState(request)
                }
            val bundle =
                ForwardMessageBundle(
                    id = "fwd-1",
                    title = "Forwarded",
                    messages =
                        listOf(
                            ForwardMessageItem(
                                id = "fwd-msg-1",
                                authorId = "user-1",
                                authorName = "Alice",
                                body = "",
                                attachmentsProjected = true,
                                attachments =
                                    listOf(
                                        ForwardMessageAttachment(
                                            id = "att-fwd",
                                            filename = "shot.png",
                                            mimeType = "image/png",
                                        )
                                    ),
                            )
                        ),
                )

            setContent {
                InlineImageHost(
                    urlCache = urlCache,
                    fetchBatch = { ids ->
                        batches += ids
                        if (batches.size == 2) releaseRefetch.await()
                        ThreadApiResult.Success(
                            ids.associateWith { id ->
                                ThreadAttachmentOpenTarget("https://files.example/$id-same.png", null)
                            }
                        )
                    },
                    previewHandler = handler,
                ) {
                    ThreadForwardBundleCard(
                        bundle = bundle,
                        messageBodyTextStyle = RaftType.Body,
                    )
                }
            }

            advance(40L)
            assertEquals(listOf(listOf("att-fwd")), batches)
            assertEquals(listOf("https://files.example/att-fwd-same.png"), imageLoads)
            assertEquals(0, placeholderCount())

            advance(60L)
            assertEquals(2, batches.size)
            assertEquals(0, placeholderCount(), "forwarded tile stays in loading appearance while refetching")

            releaseRefetch.complete(Unit)
            advance(100L)
            assertEquals(
                listOf("https://files.example/att-fwd-same.png", "https://files.example/att-fwd-same.png"),
                imageLoads,
                "forwarded tile retries once even on an identical refetched URL",
            )
            assertEquals(1, placeholderCount())
            assertEquals(2, batches.size, "one automatic refetch only")
        }
}
