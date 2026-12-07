package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.PlatformFile
import build.raft.app.thread.threadComposerImageAnnotationPayload
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Multi-image composer upload preview: swiping from the first image to the second and tapping Edit
 * must open the second image in the editor, both after settle and when Edit is tapped while the
 * gallery index is still catching up.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h760dp-xxhdpi")
class ComposerImageGallerySwipeEditUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val firstImage =
        PlatformFile(
            id = "picked-1",
            fileName = "first.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 1024L,
            previewUri = "file:///cache/picker/first.jpg",
            fileRef = "file:///cache/picker/first.jpg",
            source = "platform_picker",
        )

    private val secondImage =
        PlatformFile(
            id = "picked-2",
            fileName = "second.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 2048L,
            previewUri = "file:///cache/picker/second.jpg",
            fileRef = "file:///cache/picker/second.jpg",
            source = "platform_picker",
        )

    @Test
    fun swipingToSecondImageAndTappingEditOpensSecondImage() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val initialPayload =
                requireNotNull(
                    threadComposerImageAnnotationPayload(
                        threadInstanceKey = "thread-1",
                        actionId = "composer-action-1",
                        files = listOf(firstImage, secondImage),
                        originalImage = false,
                    )
                )
            var currentPayload: RaftFilePreviewPayload = initialPayload
            var editingImageUrl: String? = null
            var editingIndex: Int = -1
            var activeFlow: RaftFilePreviewComposerImageEditFlow? = null

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                var payload by remember { mutableStateOf(initialPayload) }
                val liveGalleryPageIndex = remember { mutableStateOf(initialPayload.imageGalleryIndex) }
                val editFlow = rememberRaftFilePreviewComposerImageEditFlow(payload)
                var editMode by editFlow::editMode
                currentPayload = payload
                activeFlow = editFlow

                fun selectIndex(index: Int) {
                    payload.withImageGalleryIndex(index)?.let { next ->
                        payload = next
                        liveGalleryPageIndex.value = next.imageGalleryIndex
                    }
                }

                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                        Column(Modifier.fillMaxSize()) {
                            if (editMode) {
                                editingImageUrl = payload.imageUrl
                                editingIndex = payload.imageGalleryIndex
                                Box(Modifier.weight(1f).fillMaxWidth().testTag(EDITOR_TAG))
                            } else {
                                Box(Modifier.weight(1f).fillMaxWidth().testTag(GALLERY_TAG)) {
                                    RaftFilePreviewPayloadContent(
                                        payload = payload,
                                        onOpenUrl = {},
                                        onImageGalleryIndexChange = ::selectIndex,
                                        onImageGalleryVisibleIndexChange = { liveGalleryPageIndex.value = it },
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                RaftFilePreviewComposerImageActionBar(
                                    payload = payload,
                                    enabled = true,
                                    onEdit = {
                                        val targetIndex = liveGalleryPageIndex.value
                                        if (
                                            payload.imageGallery.size > 1 &&
                                            targetIndex in payload.imageGallery.indices &&
                                            targetIndex != payload.imageGalleryIndex
                                        ) {
                                            selectIndex(targetIndex)
                                        }
                                        editMode = true
                                    },
                                    onComplete = {},
                                )
                            }
                        }
                    }
                }
            }

            waitForIdle()
            assertEquals(0, currentPayload.imageGalleryIndex)
            assertEquals(firstImage.previewUri, currentPayload.imageUrl)
            onNodeWithText("1/2").assertExists()

            onNodeWithTag(GALLERY_TAG).performTouchInput {
                swipeLeft(startX = right * 0.9f, endX = right * 0.1f, durationMillis = 150)
            }
            waitForIdle()

            assertEquals(1, currentPayload.imageGalleryIndex)
            assertEquals(secondImage.previewUri, currentPayload.imageUrl)
            onNodeWithText("2/2").assertExists()

            onNodeWithText("Edit").performClick()
            waitForIdle()

            onNodeWithTag(EDITOR_TAG).assertExists()
            assertEquals(1, editingIndex)
            assertEquals(secondImage.previewUri, editingImageUrl)

            // Returning from the editor keeps the second image selected.
            runOnIdle { assertFalse(requireNotNull(activeFlow).back(saving = false)) }
            waitForIdle()
            onNodeWithTag(GALLERY_TAG).assertExists()
            assertEquals(1, currentPayload.imageGalleryIndex)
            onNodeWithText("2/2").assertExists()
        }

    @Test
    fun editSyncedInSameClickAsGallerySelectionDoesNotResetEditMode() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val initialPayload =
                requireNotNull(
                    threadComposerImageAnnotationPayload(
                        threadInstanceKey = "thread-2",
                        actionId = "composer-action-2",
                        files = listOf(firstImage, secondImage),
                        originalImage = false,
                    )
                )
            var currentPayload: RaftFilePreviewPayload = initialPayload
            var inEditMode = false

            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                var payload by remember { mutableStateOf(initialPayload) }
                val editFlow = rememberRaftFilePreviewComposerImageEditFlow(payload)
                var editMode by editFlow::editMode
                currentPayload = payload
                inEditMode = editMode

                RaftTheme(appearance = RaftAppearance.Light) {
                    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                        RaftFilePreviewComposerImageActionBar(
                            payload = payload,
                            enabled = true,
                            onEdit = {
                                payload.withImageGalleryIndex(1)?.let { payload = it }
                                editMode = true
                            },
                            onComplete = {},
                        )
                    }
                }
            }

            waitForIdle()
            onNodeWithText("Edit").performClick()
            waitForIdle()

            assertTrue(inEditMode)
            assertEquals(1, currentPayload.imageGalleryIndex)
            assertEquals(secondImage.previewUri, currentPayload.imageUrl)
        }

    private companion object {
        const val GALLERY_TAG = "composer-image-gallery-host"
        const val EDITOR_TAG = "composer-image-editor-host"
    }
}
