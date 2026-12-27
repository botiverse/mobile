package build.raft.app.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sent-message mention rendering with CJK suffixes glued directly onto a non-CJK handle
 * (parity with `botiverse/slock` `resolveRaftMentionHandle` in `packages/shared/src/raftRefs.ts`).
 */
class RaftMarkdownMentionCjkSuffixTest {
    @Test
    fun resolveRaftMentionHandlePrefixMatchesSlockVectors() {
        val knownBasic = setOf("innout-r173", "ops", "小林")
        assertEquals("innout-r173", resolveRaftMentionHandlePrefix("innout-r173") { it in knownBasic })
        assertEquals("innout-r173", resolveRaftMentionHandlePrefix("innout-r173你好") { it in knownBasic })
        assertEquals("ops", resolveRaftMentionHandlePrefix("ops的") { it in knownBasic })
        assertEquals("ops", resolveRaftMentionHandlePrefix("opsさん") { it in knownBasic })
        assertEquals("ops", resolveRaftMentionHandlePrefix("ops와") { it in knownBasic })
        assertEquals("小林", resolveRaftMentionHandlePrefix("小林") { it in knownBasic })

        // Never split inside one script (Latin->Latin or CJK->CJK).
        assertNull(resolveRaftMentionHandlePrefix("opsteam") { it in knownBasic })
        assertNull(resolveRaftMentionHandlePrefix("innout-r173n哦好") { it in knownBasic })
        assertNull(resolveRaftMentionHandlePrefix("小林子") { it in knownBasic })

        // Longer known handle wins for exact match, and rejects ambiguous shorter prefix split.
        val knownAmbiguous = setOf("ops", "ops君")
        assertEquals("ops君", resolveRaftMentionHandlePrefix("ops君") { it in knownAmbiguous })
        assertNull(resolveRaftMentionHandlePrefix("ops君的") { it in knownAmbiguous })
    }

    @Test
    fun plannerAndRichTextDocumentNarrowMentionAndPreserveTrailingCjkText() {
        val known = setOf("innout-r173", "artin")
        val labels = mapOf("@innout-r173" to "@QA Bystander r173", "@artin" to "@artin")
        val planner = RaftMarkdownInlineTokenPlanner()

        val single = "@innout-r173你好"
        val plan =
            planner.plan(
                content = single,
                highlightedMentions = setOf("innout-r173"),
                isTagValid = { tag ->
                    tag.kind == ThreadMarkdownTagKind.UserMention && tag.label.removePrefix("@") in known
                },
                resolveTagLabel = { tag -> labels[tag.label] },
            )
        assertEquals(1, plan.tokens.size)
        val token = plan.tokens.single()
        assertEquals(0 until 12, token.range)
        assertEquals("@innout-r173", token.label)
        assertEquals("@QA Bystander r173", token.resolvedLabel)
        assertTrue(token.highlighted)

        val doc = buildRaftRichTextDocumentFromMarkdownPlan(source = single, content = single, tokenPlan = plan)
        assertEquals(2, doc.inlineTokens.size)
        assertEquals(RaftRichTextInlineKind.RaftRef, doc.inlineTokens[0].kind)
        assertEquals(RaftRichTextRange(0, 12), doc.inlineTokens[0].range)
        assertEquals("@innout-r173", doc.inlineTokens[0].sourceText)
        assertEquals("@QA Bystander r173", doc.inlineTokens[0].text)
        assertEquals(RaftRichTextInlineKind.Text, doc.inlineTokens[1].kind)
        assertEquals(RaftRichTextRange(12, 14), doc.inlineTokens[1].range)
        assertEquals("你好", doc.inlineTokens[1].text)
        assertEquals("@innout-r173", doc.actions.single().label)

        // Multiple CJK-glued mentions in one line preserve surrounding and trailing text.
        val multi = "hi @innout-r173你好 and @artinさん!"
        val multiPlan =
            planner.plan(
                content = multi,
                isTagValid = { tag ->
                    tag.kind == ThreadMarkdownTagKind.UserMention && tag.label.removePrefix("@") in known
                },
                resolveTagLabel = { tag -> labels[tag.label] },
            )
        assertEquals(listOf("@innout-r173", "@artin"), multiPlan.tokens.map { it.label })
        assertEquals(listOf("@QA Bystander r173", "@artin"), multiPlan.tokens.map { it.resolvedLabel })

        // Quoted `@innout-r173你好` still stays plain text (slock #14349).
        val quotedPlan =
            planner.plan(
                content = "> @innout-r173你好",
                isTagValid = { tag ->
                    tag.kind == ThreadMarkdownTagKind.UserMention && tag.label.removePrefix("@") in known
                },
                resolveTagLabel = { tag -> labels[tag.label] },
            )
        assertEquals(emptyList(), quotedPlan.tokens)
    }
}
