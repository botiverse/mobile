package build.raft.app.markdown

import com.tencent.kuiklybase.markdown.model.RaftMarkdownDialect
import com.tencent.kuiklybase.markdown.model.RaftGFMFlavourDescriptor
import com.tencent.kuiklybase.markdown.model.parseMarkdownInlineSyntax
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.measureTime
import org.intellij.markdown.parser.MarkdownParser

class RaftMarkdownDialectTest {
    @Test
    fun mentionKeepsInternalDotButReturnsTrailingSentenceDotToText() {
        val source = "Ping @release.bot and @artin."
        val syntax = parseMarkdownInlineSyntax(source)

        assertEquals(listOf("@release.bot", "@artin"), syntax.raftRefs.map { it.sourceText })
        assertEquals(source.lastIndexOf('.'), syntax.raftRefs.last().endOffset)
    }

    @Test
    fun recognizesRaftRefsInOrdinaryGfmText() {
        assertEquals(
            listOf(
                "#1487",
                "@artin",
                "#visual-testing",
                "#visual_testing:c5c60593",
                "@release_bot",
            ),
            "Review #1487 with @artin in #visual-testing, #visual_testing:c5c60593, and @release_bot now."
                .raftRefs(),
        )
    }

    @Test
    fun bareTaskRefsUseTheWebAsciiWordBoundaries() {
        // Web: "see task #42 and (#7) but not path/#9" -> #42, #7.
        assertEquals(listOf("#42", "#7"), "see task #42 and (#7) but not path/#9".raftRefs())
        assertEquals(listOf("#12", "#13"), "去#12看看 #13，".raftRefs())
        assertEquals(emptyList<String>(), "word#2 snake_#4 #12a #12_".raftRefs())
    }

    @Test
    fun mentionsKeepTheWebFreeTextLeftBoundary() {
        // Web `createRaftUserRefRegex`: `(^|[^\p{L}\p{N}_-])@name`.
        assertEquals(listOf("@Alice"), "skip -@bob and _@bob, but notify - @Alice".raftRefs())
        assertEquals(listOf("@Alice"), "contact alice@example.com, then notify @Alice".raftRefs())
        assertEquals(emptyList<String>(), "ship foo@1.2.3 and node@22 today".raftRefs())
        assertEquals(emptyList<String>(), "草案@Mona".raftRefs())
        assertEquals(listOf("@Mona"), "草案，@Mona".raftRefs())
        assertEquals(listOf("@Mona"), "（@Mona）".raftRefs())
    }

    @Test
    fun externalTrackerNumbersStayPlainTextMatchingWebSlock19258() {
        // Shared vectors from botiverse/slock#19258 (`packages/shared/src/raftRefs.test.ts`).
        val ignored =
            listOf(
                "PR #58",
                "PR#58",
                "pr #58",
                "PR: #58",
                "PRs #57",
                "pull request #58",
                "pull requests #57, #58",
                "Pull #58",
                "pulls #58",
                "MR #58",
                "MRs #57 or #58",
                "Issue #55",
                "issue#55",
                "issues #55",
                "PRs #57, #58",
                "issues #9 and #55",
                "PRs #9, #57, and #58",
                "PRs #57 & #58",
                "GH #58",
                "看PR #58",
                "owner/repo#58",
                "PR #58 and Issue #55",
                "PR #58: fix crash",
            )
        for (source in ignored) {
            assertEquals(emptyList<String>(), source.raftRefs(), "expected no Raft ref in: $source")
        }

        // Lists stop on non-list words, explicit `task` keyword, or line breaks.
        assertEquals(listOf("#58"), "PR #57 fixes #58".raftRefs())
        assertEquals(listOf("#58"), "bug #58".raftRefs())
        assertEquals(listOf("#9"), "ticket #9".raftRefs())
        assertEquals(listOf("#58"), "PR task #58".raftRefs())
        assertEquals(listOf("#58"), "task #58".raftRefs())
        assertEquals(listOf("#58"), "see #58".raftRefs())
        assertEquals(listOf("#58"), "#58".raftRefs())
        assertEquals(listOf("#9", "#3"), "PR #58, PR#7 and task #9 or #3".raftRefs())
        assertEquals(listOf("#58"), "PRs #57 #58".raftRefs())
        assertEquals(listOf("#58"), "**PR** #58".raftRefs())
        assertEquals(listOf("#58"), "`PR` #58".raftRefs())
        assertEquals(listOf("#58"), "PR\n#58".raftRefs())

        // Whole-word left boundaries and higher-precedence Raft refs stay untouched.
        assertEquals(listOf("#58", "#59"), "APR #58, prior #59".raftRefs())
        assertEquals(listOf("#general:#58"), "PR #general:#58".raftRefs())
        assertEquals(listOf("#issue", "#58"), "#issue #58".raftRefs())
        assertEquals(listOf("@pr", "#58"), "@pr #58".raftRefs())
        assertEquals(listOf("#58:abcd1234"), "PR #58:abcd1234".raftRefs())
        assertEquals(listOf("#58 msg=abcd1234"), "PR #58 msg=abcd1234".raftRefs())
        assertEquals(listOf("#release-pr", "#5"), "#release-pr #5".raftRefs())
        assertEquals("#58-plans".raftRefs(), "PR #58-plans".raftRefs())

        // Hostile whitespace after a tracker word must remain linear.
        val hostileSpaces = "PR" + " ".repeat(30_000) + "x"
        val elapsed = measureTime {
            assertEquals(emptyList<String>(), hostileSpaces.raftRefs())
        }
        assertTrue(elapsed.inWholeMilliseconds < 500, "expected linear scan, took ${elapsed.inWholeMilliseconds}ms")
    }

    private fun String.raftRefs(): List<String> =
        RaftMarkdownDialect.inlineRefs(
            MarkdownParser(RaftGFMFlavourDescriptor()).buildMarkdownTreeFromString(this),
            this,
        ).map { ref -> ref.sourceText }
}
