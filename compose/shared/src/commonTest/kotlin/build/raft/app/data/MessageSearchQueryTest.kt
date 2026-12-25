package build.raft.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Contract parity tests ported from `botiverse/slock` `packages/shared/src/messageSearchQuery.test.ts`
 * (slock #19960 / #19980, `#wg-mobile-sync:#622`).
 */
class MessageSearchQueryTest {
    /** Bytes in an address by the writer that escapes the most: all but letters, digits, `.`, `_`, `-`. */
    private fun inAddressBytes(q: String): Int {
        var bytes = 0
        var i = 0
        while (i < q.length) {
            val first = q[i]
            val cp =
                if (first.isHighSurrogate() && i + 1 < q.length && q[i + 1].isLowSurrogate()) {
                    i += 2
                    0x10000 + ((first.code - 0xD800) shl 10) + (q[i - 1].code - 0xDC00)
                } else {
                    i += 1
                    first.code
                }
            bytes +=
                when {
                    (cp in 'A'.code..'Z'.code) ||
                        (cp in 'a'.code..'z'.code) ||
                        (cp in '0'.code..'9'.code) ||
                        cp == '.'.code ||
                        cp == '_'.code ||
                        cp == '-'.code -> 1
                    cp < 0x80 -> 3
                    cp < 0x800 -> 6
                    cp < 0x10000 -> 9
                    else -> 12
                }
        }
        return bytes
    }

    /** What is one word to a search, or split into words only as a whole (matches web `writtenTogether`). */
    private fun writtenTogetherParts(text: String): List<String> {
        val parts = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            if (text[i].isWhitespace()) {
                i += 1
                continue
            }
            val start = i
            val firstHan = isHanTestChar(text[i].code)
            while (i < text.length && !text[i].isWhitespace() && isHanTestChar(text[i].code) == firstHan) {
                i += 1
            }
            parts += text.substring(start, i)
        }
        return parts
    }

    private fun isHanTestChar(cp: Int): Boolean =
        cp in 0x4E00..0x9FFF || cp in 0x3400..0x4DBF

    @Test
    fun textWithinAddressBudgetIsReturnedTrimmedUntouched() {
        assertEquals("deploy  failed", toMessageSearchQuery("  deploy  failed\n"))
        assertEquals("", toMessageSearchQuery(" \n "))
        val chinese = "发布失败".repeat(166)
        assertTrue(inAddressBytes(chinese) <= MESSAGE_SEARCH_QUERY_MAX_BYTES)
        assertEquals(chinese, toMessageSearchQuery(chinese))
        assertNull(messageSearchCutCharCount(chinese))
        assertNull(messageSearchCutCharCount("  deploy  failed\n"))
    }

    @Test
    fun longTextsAcrossLanguagesAndSymbolsAreTruncatedWithinBudgetOnCleanBoundaries() {
        val texts =
            mapOf(
                "English" to "The deploy failed twice, so we rolled back; see run_id 51621262099. ",
                "Chinese" to "发布失败两次，已经回滚。",
                "mixed" to "把 raft-server 回滚到 v1.78.6，见 run_id 51621262099。",
                "Japanese" to "デプロイが二回失敗したので、ロールバックしました。",
                "Russian" to "Развёртывание дважды не удалось, поэтому мы откатились. ",
                "emoji" to "👩‍🚀 done 🎉🎉 ",
                "punctuation" to "(~'!%&=+?#)[]{}<>\"\\ ",
            )
        for ((name, sentence) in texts) {
            val text = sentence.repeat(500).trim()
            val query = toMessageSearchQuery(text)
            assertTrue(text.startsWith(query), "$name: query must be a prefix")
            assertTrue(query.length < text.length, "$name: query must be shorter than overlong text")
            assertTrue(inAddressBytes(query) <= MESSAGE_SEARCH_QUERY_MAX_BYTES, "$name: bytes ${inAddressBytes(query)}")
            assertTrue(inAddressBytes(query) > MESSAGE_SEARCH_QUERY_MAX_BYTES - 300, "$name: filled most of budget (${inAddressBytes(query)})")
            assertEquals(query, toMessageSearchQuery(query), "$name: idempotent")
            assertEquals(query.trimEnd(), query, "$name: no trailing whitespace")
            val cutCount = messageSearchCutCharCount(text)
            assertEquals(messageSearchCodePointCount(query), cutCount, "$name: cut char count uses Unicode code points")
            assertNull(messageSearchCutCharCount(text, isComposing = true), "$name: suppressed during IME composition")
        }
    }

    @Test
    fun longTextIsNeverCutInsideUrlPathVersionOrHanWord() {
        val sentence = "发布失败https://app.raft.build/s/a/task/463#12 见 messages/search v1.78.6 恢复正常。"
        val cutIn = mutableSetOf<String>()
        for (shift in 0 until sentence.length) {
            val text = "啊".repeat(shift) + sentence.repeat(60)
            val query = toMessageSearchQuery(text)
            val queryWords = writtenTogetherParts(query)
            val fullWords = writtenTogetherParts(text)
            assertEquals(fullWords.take(queryWords.size), queryWords, "shift=$shift must not cut inside a written-together token")
            cutIn += fullWords[queryWords.size]
        }
        for (word in listOf("https://app.raft.build/s/a/task/463#12", "messages/search", "v1.78.6", "恢复正常")) {
            assertTrue(word in cutIn, "the limit should have fallen inside $word during sweep; saw $cutIn")
        }
    }

    @Test
    fun unbrokenJsonAndSingleLongTokensFallBackToWordOrCharacterBoundariesWithoutSplittingSurrogates() {
        val json = "[" + (0 until 900).joinToString(",") { """{"id":$it,"name":"n$it"}""" } + "]"
        for (text in listOf(json, "Response: $json")) {
            val query = toMessageSearchQuery(text)
            assertTrue(query.length > 2_000 && text.startsWith(query), "expected > 2000 chars prefix, got ${query.length}")
            assertTrue(inAddressBytes(query) <= MESSAGE_SEARCH_QUERY_MAX_BYTES)
            val lastChar = query.last()
            val nextChar = text[query.length]
            val lastIsWord = lastChar.isLetterOrDigit() || lastChar == '_'
            val nextIsWord = nextChar.isLetterOrDigit() || nextChar == '_'
            assertTrue(!(lastIsWord && nextIsWord), "must cut at a word boundary, got '$lastChar' | '$nextChar'")
        }
        assertEquals("a".repeat(MESSAGE_SEARCH_QUERY_MAX_BYTES), toMessageSearchQuery("a".repeat(100_000)))
        val mathA = "\uD835\uDC9C" // 𝒜 (U+1D49C, 12 URL-encoded bytes, 2 UTF-16 code units)
        val letters = toMessageSearchQuery(mathA.repeat(1_000))
        assertEquals(mathA.repeat(MESSAGE_SEARCH_QUERY_MAX_BYTES / 12), letters)
        assertEquals(MESSAGE_SEARCH_QUERY_MAX_BYTES / 12, messageSearchCodePointCount(letters))
        assertEquals(MESSAGE_SEARCH_QUERY_MAX_BYTES / 12, messageSearchCutCharCount(mathA.repeat(1_000)))
    }

    @Test
    fun searchRequestQueryCapsOverlongQParameter() {
        val pasted = "发布失败两次，已经回滚。".repeat(200)
        val expected = toMessageSearchQuery(pasted)
        val params = searchRequestQuery(pasted, limit = 30, offset = 0, cursor = null, options = SearchQueryOptions())
        assertEquals(expected, params.first { it.first == "q" }.second)
        assertTrue(inAddressBytes(params.first { it.first == "q" }.second) <= MESSAGE_SEARCH_QUERY_MAX_BYTES)
    }

    @Test
    fun bomAndNbspAreTrimmedAsEcmascriptWhitespaceWithoutFalseCutNotes() {
        val shortWithTrailingBom = "a".repeat(1_000) + "\uFEFF"
        assertEquals("a".repeat(1_000), toMessageSearchQuery(shortWithTrailingBom))
        assertNull(messageSearchCutCharCount(shortWithTrailingBom), "1 KB text + trailing BOM must not show a cut note")

        assertEquals("", toMessageSearchQuery("\uFEFF".repeat(1_000)))
        assertNull(messageSearchCutCharCount("\uFEFF".repeat(1_000)))

        assertEquals("a".repeat(MESSAGE_SEARCH_QUERY_MAX_BYTES), toMessageSearchQuery("\uFEFF" + "a".repeat(7_000)))
        assertEquals("a".repeat(MESSAGE_SEARCH_QUERY_MAX_BYTES), toMessageSearchQuery("\u00A0" + "a".repeat(7_000) + "\u00A0"))

        // Huge internal whitespace gap after a substantive prefix stops cleanly in beginningWrittenTogether with no trailing space.
        val prefix = "hello ".repeat(500).trimEnd()
        val midGap = "$prefix${" ".repeat(10_000)}world"
        assertEquals(prefix, toMessageSearchQuery(midGap))
        assertEquals(prefix.length, messageSearchCutCharCount(midGap))

        // Tiny prefix before a huge whitespace gap falls back to WORDS / CHARACTERS, matching slock byte-for-byte.
        val hugeGap = "hello" + " ".repeat(10_000) + "world"
        assertEquals("hello" + " ".repeat(1_998), toMessageSearchQuery(hugeGap))
        assertEquals(2_003, messageSearchCutCharCount(hugeGap))
    }
}
