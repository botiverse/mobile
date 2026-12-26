package build.raft.app.shared

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidWebViewFileChooserTest {

    @Test
    fun artifactCommentImageAcceptTypesUseImageWildcardWithExtraMimeTypesAndMultiple() {
        val intent =
            buildWebViewFileChooserIntent(
                acceptTypes = arrayOf("image/png,image/jpeg,image/webp,image/gif"),
                allowMultiple = true,
            )

        assertEquals(Intent.ACTION_GET_CONTENT, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("image/*", intent.type)
        assertArrayEquals(
            arrayOf("image/png", "image/jpeg", "image/webp", "image/gif"),
            intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )
        assertTrue(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertTrue(isConstrainedWebViewFileChooserIntent(intent))
    }

    @Test
    fun splitArrayAcceptTypesAndExtensionsNormalizeCleanly() {
        val intent =
            buildWebViewFileChooserIntent(
                acceptTypes = arrayOf(" IMAGE/PNG ", ".jpg", ".webp", "image/jpeg; charset=utf-8", ""),
                allowMultiple = false,
            )

        assertEquals("image/*", intent.type)
        assertArrayEquals(
            arrayOf("image/png", "image/jpeg", "image/webp"),
            intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )
        assertFalse(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    }

    @Test
    fun mixedMediaFamiliesAndWildcardsFallBackToUniversalPrimaryTypeWithExtraMimeTypes() {
        val mixedDocs =
            buildWebViewFileChooserIntent(
                acceptTypes = arrayOf("image/png", "application/pdf"),
                allowMultiple = true,
            )
        assertEquals("*/*", mixedDocs.type)
        assertArrayEquals(
            arrayOf("image/png", "application/pdf"),
            mixedDocs.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )
        assertTrue(mixedDocs.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertTrue(isConstrainedWebViewFileChooserIntent(mixedDocs))

        val mixedMediaWildcards =
            buildWebViewFileChooserIntent(
                acceptTypes = arrayOf("image/*", "video/*"),
                allowMultiple = true,
            )
        assertEquals("*/*", mixedMediaWildcards.type)
        assertArrayEquals(
            arrayOf("image/*", "video/*"),
            mixedMediaWildcards.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )

        val wildcardAndConcreteOtherFamily =
            buildWebViewFileChooserIntent(
                acceptTypes = arrayOf("image/*", "video/mp4"),
                allowMultiple = false,
            )
        assertEquals("*/*", wildcardAndConcreteOtherFamily.type)
        assertArrayEquals(
            arrayOf("image/*", "video/mp4"),
            wildcardAndConcreteOtherFamily.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )
    }

    @Test
    fun singleMimeTypeSetsPrimaryTypeWithoutExtraMimeTypes() {
        val intent =
            buildWebViewFileChooserIntent(
                acceptTypes = arrayOf("image/png"),
                allowMultiple = false,
            )

        assertEquals("image/png", intent.type)
        assertFalse(intent.hasExtra(Intent.EXTRA_MIME_TYPES))
        assertTrue(isConstrainedWebViewFileChooserIntent(intent))
    }

    @Test
    fun wildcardUnknownExtensionOrInvalidMimeTokensFailOpenToUnconstrainedType() {
        val invalidInputs =
            listOf(
                arrayOf("image/png", "*/*"),
                arrayOf("*/png"),
                arrayOf("image/*png"),
                arrayOf("image/png*"),
                arrayOf("x/user@example.com?token=secret"),
                arrayOf("image/png", ".unknownext123"),
                arrayOf("image/png", "not-a-mime"),
            )

        for (acceptTypes in invalidInputs) {
            val intent =
                buildWebViewFileChooserIntent(
                    acceptTypes = acceptTypes,
                    allowMultiple = true,
                    mimeTypeForExtension = { null },
                )
            assertEquals("Expected */* for ${acceptTypes.contentToString()}", "*/*", intent.type)
            assertFalse(intent.hasExtra(Intent.EXTRA_MIME_TYPES))
            assertFalse(isConstrainedWebViewFileChooserIntent(intent))
        }
    }

    @Test
    fun familyWildcardCollapsesRedundantSubtypes() {
        val intent =
            buildWebViewFileChooserIntent(
                acceptTypes = arrayOf("image/*", "image/png", "image/jpeg"),
                allowMultiple = true,
            )

        assertEquals("image/*", intent.type)
        assertFalse(intent.hasExtra(Intent.EXTRA_MIME_TYPES))
    }

    @Test
    fun fallbackIntentIsUnconstrainedAndPreservesMultipleFlag() {
        val multi = buildFallbackWebViewFileChooserIntent(allowMultiple = true)
        assertEquals(Intent.ACTION_GET_CONTENT, multi.action)
        assertTrue(multi.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("*/*", multi.type)
        assertFalse(multi.hasExtra(Intent.EXTRA_MIME_TYPES))
        assertTrue(multi.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertFalse(isConstrainedWebViewFileChooserIntent(multi))

        val single = buildFallbackWebViewFileChooserIntent(allowMultiple = false)
        assertEquals("*/*", single.type)
        assertFalse(single.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    }

    @Test
    fun launchWithFallbackRetriesUnconstrainedOnConstrainedActivityNotFound() {
        val primary = buildWebViewFileChooserIntent(arrayOf("image/png", "image/jpeg"), allowMultiple = true)
        val launched = mutableListOf<Intent>()
        var fallbacks = 0

        launchWebViewFileChooserWithFallback(
            primaryIntent = primary,
            allowMultiple = true,
            onFallback = { fallbacks += 1 },
        ) { intent ->
            launched += intent
            if (launched.size == 1) throw ActivityNotFoundException("no image picker")
        }

        assertEquals(1, fallbacks)
        assertEquals(2, launched.size)
        assertEquals("image/*", launched[0].type)
        assertEquals("*/*", launched[1].type)
        assertFalse(launched[1].hasExtra(Intent.EXTRA_MIME_TYPES))
        assertTrue(launched[1].getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    }

    @Test
    fun launchWithFallbackDoesNotRetryUnconstrainedOrSecurityExceptionAndPropagatesDoubleFailure() {
        val unconstrained = buildWebViewFileChooserIntent(null, allowMultiple = false)
        var unconstrainedAttempts = 0
        var unconstrainedFallbacks = 0
        assertThrows(ActivityNotFoundException::class.java) {
            launchWebViewFileChooserWithFallback(
                primaryIntent = unconstrained,
                allowMultiple = false,
                onFallback = { unconstrainedFallbacks += 1 },
            ) {
                unconstrainedAttempts += 1
                throw ActivityNotFoundException("no file picker")
            }
        }
        assertEquals(1, unconstrainedAttempts)
        assertEquals(0, unconstrainedFallbacks)

        val constrained = buildWebViewFileChooserIntent(arrayOf("image/png"), allowMultiple = false)
        var securityAttempts = 0
        assertThrows(SecurityException::class.java) {
            launchWebViewFileChooserWithFallback(primaryIntent = constrained, allowMultiple = false) {
                securityAttempts += 1
                throw SecurityException("denied")
            }
        }
        assertEquals(1, securityAttempts)

        var doubleFailAttempts = 0
        assertThrows(ActivityNotFoundException::class.java) {
            launchWebViewFileChooserWithFallback(primaryIntent = constrained, allowMultiple = true) {
                doubleFailAttempts += 1
                throw ActivityNotFoundException("none")
            }
        }
        assertEquals(2, doubleFailAttempts)
    }

    @Test
    fun fileChooserParamsOverloadReadsModeAndAcceptTypes() {
        val params =
            object : WebChromeClient.FileChooserParams() {
                override fun getMode(): Int = MODE_OPEN_MULTIPLE
                override fun getAcceptTypes(): Array<String> =
                    arrayOf("image/png", "image/jpeg", "image/webp", "image/gif")
                override fun isCaptureEnabled(): Boolean = false
                override fun getTitle(): CharSequence? = null
                override fun getFilenameHint(): String? = null
                override fun createIntent(): Intent = Intent(Intent.ACTION_GET_CONTENT)
            }

        val intent = buildWebViewFileChooserIntent(params)
        assertEquals("image/*", intent.type)
        assertArrayEquals(
            arrayOf("image/png", "image/jpeg", "image/webp", "image/gif"),
            intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )
        assertTrue(intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    }

    @Test
    fun parseResultExtractsSingleAndMultipleUrisFromClipDataWhenDataIsNull() {
        val first = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/101")
        val second = Uri.parse("content://media/picker/0/com.android.providers.media.photopicker/media/102")

        val singleClipIntent =
            Intent().apply {
                clipData = ClipData.newRawUri("selected", first)
            }
        assertArrayEquals(
            arrayOf(first),
            parseWebViewFileChooserResult(Activity.RESULT_OK, singleClipIntent, allowMultiple = true),
        )

        val multiClipIntent =
            Intent().apply {
                clipData =
                    ClipData.newRawUri("selected", first).apply {
                        addItem(ClipData.Item(second))
                        addItem(ClipData.Item(first))
                    }
            }
        assertArrayEquals(
            arrayOf(first, second),
            parseWebViewFileChooserResult(Activity.RESULT_OK, multiClipIntent, allowMultiple = true),
        )
    }

    @Test
    fun parseResultHandlesClipDataWithNullOrEmptyUrisAndCombinedIntentData() {
        val first = Uri.parse("content://media/picker/0/media/1")
        val second = Uri.parse("content://media/picker/0/media/2")

        val textClipWithData =
            Intent().apply {
                clipData =
                    ClipData.newPlainText("label", "no-uri").apply {
                        addItem(ClipData.Item(Uri.EMPTY))
                    }
                data = first
            }
        assertArrayEquals(
            arrayOf(first),
            parseWebViewFileChooserResult(Activity.RESULT_OK, textClipWithData, allowMultiple = true),
        )

        val bothSame =
            Intent().apply {
                clipData = ClipData.newRawUri("selected", first)
                data = first
            }
        assertArrayEquals(
            arrayOf(first),
            parseWebViewFileChooserResult(Activity.RESULT_OK, bothSame, allowMultiple = true),
        )

        val bothDistinct =
            Intent().apply {
                clipData = ClipData.newRawUri("selected", first)
                data = second
            }
        assertArrayEquals(
            arrayOf(first, second),
            parseWebViewFileChooserResult(Activity.RESULT_OK, bothDistinct, allowMultiple = true),
        )
        assertArrayEquals(
            arrayOf(first),
            parseWebViewFileChooserResult(Activity.RESULT_OK, bothDistinct, allowMultiple = false),
        )

        val emptyUriOnly =
            Intent().apply {
                clipData = ClipData.newRawUri("empty", Uri.EMPTY)
                data = Uri.EMPTY
            }
        assertNull(parseWebViewFileChooserResult(Activity.RESULT_OK, emptyUriOnly, allowMultiple = true))
    }

    @Test
    fun parseResultCapsClipDataToFirstUriWhenMultipleNotAllowed() {
        val first = Uri.parse("content://media/picker/0/media/1")
        val second = Uri.parse("content://media/picker/0/media/2")
        val intent =
            Intent().apply {
                clipData =
                    ClipData.newRawUri("selected", first).apply {
                        addItem(ClipData.Item(second))
                    }
            }

        assertArrayEquals(
            arrayOf(first),
            parseWebViewFileChooserResult(Activity.RESULT_OK, intent, allowMultiple = false),
        )
    }

    @Test
    fun parseResultFallsBackToIntentDataAndHandlesCancelOrEmpty() {
        val uri = Uri.parse("content://com.android.providers.media.documents/document/image%3A42")
        val dataOnly = Intent().apply { data = uri }

        assertArrayEquals(
            arrayOf(uri),
            parseWebViewFileChooserResult(Activity.RESULT_OK, dataOnly, allowMultiple = false),
        )
        assertNull(parseWebViewFileChooserResult(Activity.RESULT_CANCELED, dataOnly, allowMultiple = true))
        assertNull(parseWebViewFileChooserResult(Activity.RESULT_OK, null, allowMultiple = true))
        assertNull(parseWebViewFileChooserResult(Activity.RESULT_OK, Intent(), allowMultiple = true))
    }
}
