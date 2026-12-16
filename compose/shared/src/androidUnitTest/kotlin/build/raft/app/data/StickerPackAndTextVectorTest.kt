package build.raft.app.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Runs every case of the vendored shared `stickerText.v1.vector.json` (botiverse/slock
 * `f25afd0793`, `#19287`, `#proj-mobile:#702`) and verifies that the bundled `raft.otters@1`
 * canonical WebP files, `manifest.json`, `published.json`, and compiled [STICKER_PACKS] match
 * byte-for-byte.
 */
class StickerPackAndTextVectorTest {
    private val vectorBytes by lazy { resource("/stickers/stickerText.v1.vector.json") }
    private val vector by lazy { Json.parseToJsonElement(vectorBytes.decodeToString()).jsonObject }
    private val expectedLocales by lazy {
        vector.getValue("locales").jsonArray.map { it.jsonPrimitive.content }
    }

    @Test
    fun vendoredVectorMatchesPinnedSha256() {
        val digestLine = resource("/stickers/stickerText.v1.vector.sha256").decodeToString().trim()
        val expectedSha = digestLine.substringBefore(' ')
        assertEquals(expectedSha, sha256Hex(vectorBytes))
        assertEquals(1, vector.getValue("schemaVersion").jsonPrimitive.int)
        assertEquals(8, expectedLocales.size)
    }

    @Test
    fun formatStickerTextMatchesEverySharedVectorCaseAcrossAllEightLocales() {
        val formatCases = vector.getValue("format").jsonArray.map { it.jsonObject }
        assertTrue(formatCases.isNotEmpty())
        val failures = mutableListOf<String>()
        var checked = 0

        for (case in formatCases) {
            val name = case.getValue("name").jsonPrimitive.content
            val inputObj = case.getValue("input").jsonObject
            val body = inputObj["body"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull
            val stickerElem = inputObj["sticker"]?.takeUnless { it is JsonNull }
            val sticker =
                stickerElem?.let {
                    val obj = it.jsonObject
                    StickerRef(
                        packId = obj.getValue("packId").jsonPrimitive.content,
                        version = obj.getValue("version").jsonPrimitive.int,
                        stickerId = obj.getValue("stickerId").jsonPrimitive.content,
                    )
                }
            val legacySticker = inputObj.getValue("legacySticker").jsonPrimitive.boolean
            val input = StickerTextInput(body = body, sticker = sticker, legacySticker = legacySticker)
            val expectedByLocale = case.getValue("expected").jsonObject

            for (locale in expectedLocales) {
                val expected = expectedByLocale.getValue(locale).jsonPrimitive.content
                val actual = formatStickerText(input, locale)
                if (actual != expected) {
                    failures += "$name[$locale]: expected <$expected> but was <$actual>"
                } else {
                    checked++
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        assertEquals(formatCases.size * expectedLocales.size, checked)
    }

    @Test
    fun stickerCaptionPlacementMatchesEverySharedVectorCase() {
        val cases = vector.getValue("captionPlacement").jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        val failures = mutableListOf<String>()

        for (case in cases) {
            val name = case.getValue("name").jsonPrimitive.content
            val body = case.getValue("body").takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull
            val expected = case.getValue("expected").jsonPrimitive.content
            val actual = stickerCaptionPlacement(body).wireValue
            if (actual != expected) {
                failures += "$name ($body): expected <$expected> but was <$actual>"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    @Test
    fun bundledStickerPackFilesManifestAndPublishedLockMatchCompiledRegistryByteForByte() {
        val stickersRoot = locateBundledStickersRoot()
        val publishedFile = File(stickersRoot, "published.json")
        assertTrue(publishedFile.isFile, "Missing bundled published.json at ${publishedFile.path}")
        val publishedEntries = Json.parseToJsonElement(publishedFile.readText()).jsonArray.map { it.jsonObject }
        assertEquals(STICKER_PACKS.size, publishedEntries.size)

        for (entry in publishedEntries) {
            val packId = entry.getValue("packId").jsonPrimitive.content
            val version = entry.getValue("version").jsonPrimitive.int
            val compiledPack = assertNotNull(findStickerPack(packId, version), "Missing compiled pack $packId@$version")

            val manifestFile = File(stickersRoot, "packs/$packId/$version/manifest.json")
            assertTrue(manifestFile.isFile, "Missing bundled manifest.json at ${manifestFile.path}")
            val manifestObj = Json.parseToJsonElement(manifestFile.readText()).jsonObject

            assertEquals(manifestObj.getValue("schemaVersion").jsonPrimitive.int, compiledPack.schemaVersion)
            assertEquals(manifestObj.getValue("packId").jsonPrimitive.content, compiledPack.packId)
            assertEquals(manifestObj.getValue("version").jsonPrimitive.int, compiledPack.version)

            val manifestNames = manifestObj.getValue("names").jsonObject.mapValues { it.value.jsonPrimitive.content }
            assertEquals(manifestNames, compiledPack.names)
            assertEquals(expectedLocales.toSet(), compiledPack.names.keys)

            val manifestItems = manifestObj.getValue("items").jsonArray.map { it.jsonObject }
            val publishedItems = entry.getValue("items").jsonArray.map { it.jsonObject }
            assertEquals(manifestItems.size, compiledPack.items.size)
            assertEquals(publishedItems.size, compiledPack.items.size)

            manifestItems.forEachIndexed { index, manifestItem ->
                val compiledItem = compiledPack.items[index]
                val publishedItem = publishedItems[index]

                assertEquals(manifestItem.getValue("id").jsonPrimitive.content, compiledItem.id)
                assertEquals(publishedItem.getValue("id").jsonPrimitive.content, compiledItem.id)
                assertEquals(manifestItem.getValue("emoji").jsonPrimitive.content, compiledItem.emoji)
                val manifestLabels = manifestItem.getValue("labels").jsonObject.mapValues { it.value.jsonPrimitive.content }
                assertEquals(manifestLabels, compiledItem.labels)
                assertEquals(expectedLocales.toSet(), compiledItem.labels.keys)
                assertEquals(manifestItem.getValue("file").jsonPrimitive.content, compiledItem.file)
                assertEquals(manifestItem.getValue("mimeType").jsonPrimitive.content, compiledItem.mimeType)
                assertEquals(manifestItem.getValue("sha256").jsonPrimitive.content, compiledItem.sha256)
                assertEquals(publishedItem.getValue("sha256").jsonPrimitive.content, compiledItem.sha256)
                assertEquals(manifestItem.getValue("bytes").jsonPrimitive.int, compiledItem.bytes)
                assertEquals(manifestItem.getValue("width").jsonPrimitive.int, compiledItem.width)
                assertEquals(manifestItem.getValue("height").jsonPrimitive.int, compiledItem.height)

                val webpFile = File(stickersRoot, compiledItem.file)
                assertTrue(webpFile.isFile, "Missing canonical WebP ${webpFile.path}")
                val webpBytes = webpFile.readBytes()
                assertEquals(compiledItem.bytes, webpBytes.size, "Byte size drift for ${compiledItem.file}")
                assertEquals(compiledItem.sha256, sha256Hex(webpBytes), "SHA-256 drift for ${compiledItem.file}")
                assertEquals("files/stickers/${compiledItem.file}", compiledItem.bundledFile.path)
            }
        }
    }

    @Test
    fun parseStickerRefResolveAndCapabilitiesEnforceBoundaries() {
        assertEquals(
            listOf(StickerPackCapability(packId = "raft.otters", versions = listOf(1))),
            stickerPackCapabilities(),
        )
        val validJson = Json.parseToJsonElement("""{"packId":"raft.otters","version":1,"stickerId":"thumbs-up"}""")
        val parsed = assertNotNull(parseStickerRef(validJson))
        assertEquals(StickerRef("raft.otters", 1, "thumbs-up"), parsed)
        val resolved = assertNotNull(resolveSticker(parsed))
        assertEquals("👍", resolved.item.emoji)

        // Malformed wire shapes are rejected.
        val malformed =
            listOf(
                "null",
                "[]",
                """{"packId":"RAFT.OTTERS","version":1,"stickerId":"thumbs-up"}""",
                """{"packId":"raft.otters","version":0,"stickerId":"thumbs-up"}""",
                """{"packId":"raft.otters","version":-1,"stickerId":"thumbs-up"}""",
                """{"packId":"raft.otters","version":"1","stickerId":"thumbs-up"}""",
                """{"packId":"raft.otters","version":1.5,"stickerId":"thumbs-up"}""",
                """{"packId":"raft.otters","version":1,"stickerId":"thumbs_up"}""",
                """{"packId":"${"a".repeat(65)}","version":1,"stickerId":"ok"}""",
                """{"packId":"raft.otters","version":1,"stickerId":"${"a".repeat(65)}"}""",
            )
        for (raw in malformed) {
            assertNull(parseStickerRef(Json.parseToJsonElement(raw)), "Expected null for $raw")
        }

        // Unknown packs / versions / items parse cleanly as shape-valid refs but do not resolve.
        val unknown = assertNotNull(parseStickerRef(Json.parseToJsonElement("""{"packId":"raft.cats","version":2,"stickerId":"wave"}""")))
        assertNull(resolveSticker(unknown))
    }

    @Test
    fun graphemeClusterCounterHandlesCompoundEmojiAndFlagsDeterministically() {
        assertEquals(0, countStickerGraphemeClusters(""))
        assertEquals(1, countStickerGraphemeClusters("👨‍👩‍👧‍👦"))
        assertEquals(1, countStickerGraphemeClusters("👩‍💻"))
        assertEquals(1, countStickerGraphemeClusters("😵‍💫"))
        assertEquals(1, countStickerGraphemeClusters("🏳️‍🌈"))
        assertEquals(1, countStickerGraphemeClusters("👍🏽"))
        assertEquals(1, countStickerGraphemeClusters("1️⃣"))
        assertEquals(1, countStickerGraphemeClusters("🇧🇷"))
        assertEquals(2, countStickerGraphemeClusters("🇧🇷🇺🇸"))
        assertEquals(7, countStickerGraphemeClusters("Nao\u0303 vai"))
        assertEquals(8, countStickerGraphemeClusters("👍👍👍👍👍👍👍👍"))
        assertEquals(9, countStickerGraphemeClusters("👍👍👍👍👍👍👍👍👍"))
        assertEquals(
            "Don't send yet · [贴纸] 👍 水獭点赞",
            formatStickerText(
                StickerTextInput(
                    body = "Don't send yet",
                    sticker = StickerRef("raft.otters", 1, "thumbs-up"),
                    legacySticker = false,
                ),
                locale = "zh_CN",
            ),
        )
    }

    private fun resource(path: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream(path)) { "missing test resource $path" }.readBytes()

    private fun locateBundledStickersRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            val candidate = File(dir, "compose/shared-data/src/commonMain/composeResources/files/stickers")
            if (File(candidate, "published.json").isFile) return candidate
            dir = dir.parentFile
        }
        error("Could not locate compose/shared-data/src/commonMain/composeResources/files/stickers from ${System.getProperty("user.dir")}")
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
