package build.raft.app

import build.raft.app.thread.threadInlineImageFallsBackToServerCopy
import build.raft.app.thread.threadInlineImageShowsFailure
import build.raft.app.thread.threadInlineImageSourcePlan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * dm:@artin:#208: a just-sent image whose local sources fail (its local copy and the picked file on
 * the pending row) showed the broken-image icon, then blank, then the server image. It must go
 * straight to the server copy instead of ever drawing the broken icon.
 */
class ThreadInlineImageSentLocalFailureTest {
    private val localModel = "raft-sent-attachment:att-1"
    private val pickedPreview = "content://media/picker/0/com.android.providers.media.photopicker/media/1000"

    /** Replays the tile: tries every source of the plan, all fail; returns whether the icon shows. */
    private fun brokenIconAfterLocalFailure(thumbnailUrl: String?): Pair<Boolean, Boolean> {
        val plan = threadInlineImageSourcePlan(thumbnailUrl = thumbnailUrl, fallbackUrl = null, localModel = localModel)
        val sourceCount = listOfNotNull(plan.source, plan.fallbackSource).distinct().size
        val fallsBack =
            threadInlineImageFallsBackToServerCopy(
                plan = plan,
                sourceCount = sourceCount,
                failedSources = sourceCount,
                deviceLocalSourcesFailed = false,
            )
        if (!fallsBack) {
            return threadInlineImageShowsFailure(sourceCount, sourceCount, awaitingRemoteFallback = false) to false
        }
        // The tile drops its device-local sources and asks for the server copy.
        val serverPlan =
            threadInlineImageSourcePlan(
                thumbnailUrl = thumbnailUrl,
                fallbackUrl = null,
                localModel = localModel,
                deviceLocalSourcesFailed = true,
            )
        val serverSourceCount = listOfNotNull(serverPlan.source, serverPlan.fallbackSource).distinct().size
        return threadInlineImageShowsFailure(
            sourceCount = serverSourceCount,
            failedSources = 0,
            awaitingRemoteFallback = serverPlan.requestRemoteFallback,
        ) to serverPlan.requestRemoteFallback
    }

    @Test
    fun pendingRowWhoseLocalCopyAndPickedFileFailWaitsForTheServerCopyInsteadOfTheBrokenIcon() {
        val (brokenIcon, requestedServerCopy) = brokenIconAfterLocalFailure(thumbnailUrl = pickedPreview)
        assertFalse(brokenIcon, "a failed local source of a just-sent image must not draw the broken icon")
        assertTrue(requestedServerCopy, "the server copy is requested once the local sources failed")
    }

    @Test
    fun canonicalEchoWhoseLocalCopyFailsWaitsForTheServerCopyInsteadOfTheBrokenIcon() {
        val (brokenIcon, requestedServerCopy) = brokenIconAfterLocalFailure(thumbnailUrl = null)
        assertFalse(brokenIcon)
        assertTrue(requestedServerCopy)
    }

    @Test
    fun serverPlanKeepsServerThumbnailsAndDropsOnlyDeviceLocalSources() {
        val plan =
            threadInlineImageSourcePlan(
                thumbnailUrl = "https://cdn.example/thumbs/att-1.webp",
                fallbackUrl = null,
                localModel = localModel,
                deviceLocalSourcesFailed = true,
            )
        assertEquals("https://cdn.example/thumbs/att-1.webp", plan.source)
        assertNull(plan.fallbackSource)
        assertFalse(plan.requestRemoteFallback)
    }

    @Test
    fun aServerOnlyImageThatFailsStillShowsTheFailedPlaceholder() {
        val plan =
            threadInlineImageSourcePlan(
                thumbnailUrl = "https://cdn.example/thumbs/att-2.webp",
                fallbackUrl = null,
                localModel = null,
            )
        assertFalse(
            threadInlineImageFallsBackToServerCopy(plan, sourceCount = 1, failedSources = 1, deviceLocalSourcesFailed = false)
        )
        assertTrue(threadInlineImageShowsFailure(sourceCount = 1, failedSources = 1, awaitingRemoteFallback = false))
    }

    @Test
    fun theServerCopyIsTriedOnlyOnce() {
        val plan = threadInlineImageSourcePlan(thumbnailUrl = pickedPreview, fallbackUrl = null, localModel = localModel)
        assertFalse(
            threadInlineImageFallsBackToServerCopy(plan, sourceCount = 2, failedSources = 2, deviceLocalSourcesFailed = true)
        )
        assertFalse(
            threadInlineImageFallsBackToServerCopy(plan, sourceCount = 2, failedSources = 1, deviceLocalSourcesFailed = false),
            "only once every source failed",
        )
    }
}
