package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.markdown.ThreadMarkdownTag
import build.raft.app.markdown.ThreadMarkdownTagKind
import build.raft.app.markdown.raftTextWithoutInlineGaps
import build.raft.app.members.EmptyRaftMemberAvatarResolver
import build.raft.app.members.LocalRaftMemberPreviewCardSource
import build.raft.app.members.RaftMarkdownExternalMentionAnnotationTag
import build.raft.app.members.RaftMarkdownMentionAnnotationTag
import build.raft.app.members.RaftMemberPreviewCardSource
import build.raft.app.members.decodeRaftExternalMentionAnnotation
import build.raft.app.model.ChannelExternalMemberProfile
import build.raft.app.model.ExternalMentionSpan
import build.raft.app.model.ExternalMessageAuthor
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadMessageTranslationUi
import build.raft.app.thread.raftMessageBodyTextStyle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * End-to-end Compose UI coverage for botiverse/slock #17989 + #17991 (`externalMentionSpans` on
 * human, agent, and `external_projection` messages rendered through [ThreadMessageCard]).
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w420dp-h800dp")
class ThreadMessageExternalMentionSpansUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class Calls {
        val openedTags = mutableListOf<ThreadMarkdownTag>()
    }

    private val externalMembers =
        mapOf(
            "proj-bob" to
                ChannelExternalMemberProfile(
                    id = "proj-bob",
                    provider = "slack",
                    displayName = "Bob Smith",
                    actorKind = "human",
                    workspaceName = "Acme Slack",
                ),
            "proj-zhang" to
                ChannelExternalMemberProfile(
                    id = "proj-zhang",
                    provider = "feishu",
                    displayName = "张三",
                    actorKind = "human",
                    workspaceName = "Acme Feishu",
                ),
            "proj-carol" to
                ChannelExternalMemberProfile(
                    id = "proj-carol",
                    provider = "slack",
                    displayName = "Carol External",
                    actorKind = "human",
                    workspaceName = "Acme Slack",
                ),
        )

    private fun spanOf(content: String, label: String, id: String): ExternalMentionSpan {
        val start = content.indexOf(label)
        assertTrue(start >= 0, "Expected $label in $content")
        return ExternalMentionSpan(id = id, label = label, start = start, end = start + label.length)
    }

    private fun ComposeUiTest.showMessage(
        message: RaftThreadMessageItem,
        translation: ThreadMessageTranslationUi? = null,
        isMarkdownTagValid: (ThreadMarkdownTag) -> Boolean = { false },
        resolveMarkdownTagLabel: ((ThreadMarkdownTag) -> String)? = null,
    ): Calls {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        val calls = Calls()
        val previewSource =
            RaftMemberPreviewCardSource(
                serverMembersStore = null,
                serverId = "server-1",
                agentStatusResolver = EmptyRaftAgentStatusResolver,
                memberAvatarResolver = EmptyRaftMemberAvatarResolver,
                resolveMention = { null },
                resolveExternalMember = { projectionId -> externalMembers[projectionId] },
            )
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftMemberPreviewCardSource provides previewSource,
            ) {
                RaftDesignSystemTheme {
                    Column(Modifier.width(400.dp)) {
                        ThreadMessageCard(
                            message = message,
                            messageBodyTextStyle = raftMessageBodyTextStyle("md"),
                            timestampLabel = "10:00 AM",
                            isMarkdownTagValid = isMarkdownTagValid,
                            resolveMarkdownTagLabel = resolveMarkdownTagLabel,
                            onShowActions = {},
                            onOpenMember = {},
                            onOpenThread = {},
                            onOpenTask = {},
                            onOpenTaskStatusMenu = {},
                            onToggleReaction = {},
                            onOpenAttachment = {},
                            onOpenMarkdownTag = { tag, _ -> calls.openedTags += tag },
                            onOpenMarkdownUrl = {},
                            translation = translation,
                        )
                    }
                }
            }
        }
        waitForIdle()
        return calls
    }

    private fun ComposeUiTest.bodyNode(needle: String) =
        onNode(hasText(needle, substring = true), useUnmergedTree = true)

    private fun ComposeUiTest.bodyLayout(needle: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        bodyNode(needle).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    private fun TextLayoutResult.visibleCharCenterIn(start: Int, end: Int): Offset {
        val text = layoutInput.text.text
        val idx = (start until end).first { text[it] != '\u2060' && text[it] != '\uFFFC' && !text[it].isWhitespace() }
        return getBoundingBox(idx).center
    }

    private fun ComposeUiTest.externalChipCenter(
        needle: String,
        expectedProjectionId: String,
        expectedLabel: String,
    ): Offset {
        val layout = bodyLayout(needle)
        val annotated = layout.layoutInput.text
        val range =
            annotated.getStringAnnotations(RaftMarkdownExternalMentionAnnotationTag, 0, annotated.length)
                .firstOrNull { decodeRaftExternalMentionAnnotation(it.item)?.projectionId == expectedProjectionId }
        assertTrue(range != null, "Expected external mention '$expectedProjectionId' in '${annotated.raftTextWithoutInlineGaps()}'")
        assertEquals(expectedLabel, annotated.subSequence(range.start, range.end).raftTextWithoutInlineGaps())
        return layout.visibleCharCenterIn(range.start, range.end)
    }

    private fun ComposeUiTest.raftMentionCenter(
        needle: String,
        expectedMentionItem: String,
        expectedDisplayLabel: String,
    ): Offset {
        val layout = bodyLayout(needle)
        val annotated = layout.layoutInput.text
        val range =
            annotated.getStringAnnotations(RaftMarkdownMentionAnnotationTag, 0, annotated.length)
                .firstOrNull { it.item == expectedMentionItem }
        assertTrue(range != null, "Expected Raft mention '$expectedMentionItem' in '${annotated.raftTextWithoutInlineGaps()}'")
        assertEquals(expectedDisplayLabel, annotated.subSequence(range.start, range.end).raftTextWithoutInlineGaps())
        return layout.visibleCharCenterIn(range.start, range.end)
    }

    @Test
    fun humanMessageChipsExternalMentionAndAdjacentRaftMentionSeparately() =
        runRobolectricComposeUiTest {
            val body = "@bob.smith（Slack） and @bob"
            val message =
                RaftThreadMessageItem(
                    id = "m-human-ui-1",
                    authorId = "u-alice",
                    authorName = "Alice",
                    authorKind = "human",
                    externalAuthor = null,
                    body = body,
                    externalMentionSpans = listOf(spanOf(body, "@bob.smith（Slack）", "proj-bob")),
                )
            val calls =
                showMessage(
                    message = message,
                    isMarkdownTagValid = { tag ->
                        tag.kind == ThreadMarkdownTagKind.ExternalMention ||
                            (tag.kind == ThreadMarkdownTagKind.UserMention && tag.label == "@bob")
                    },
                    resolveMarkdownTagLabel = { tag ->
                        when (tag.kind) {
                            ThreadMarkdownTagKind.UserMention -> "@Bob"
                            else -> tag.label
                        }
                    },
                )

            val raftPos = raftMentionCenter("and @Bob", "@bob", "@Bob")
            bodyNode("and @Bob").performTouchInput { click(raftPos) }
            waitForIdle()

            assertEquals(
                listOf(ThreadMarkdownTagKind.UserMention to null),
                calls.openedTags.map { it.kind to it.externalProjectionId },
            )
            assertEquals(listOf("@bob"), calls.openedTags.map { it.label })

            val externalPos = externalChipCenter("and @Bob", "proj-bob", "@bob.smith（Slack）")
            bodyNode("and @Bob").performTouchInput { click(externalPos) }
            waitForIdle()

            assertTrue(
                onAllNodes(hasText("Bob Smith"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
                "tapping external mention on human message opens external identity preview card",
            )
            assertEquals(
                listOf(
                    ThreadMarkdownTagKind.UserMention to null,
                    ThreadMarkdownTagKind.ExternalMention to "proj-bob",
                ),
                calls.openedTags.map { it.kind to it.externalProjectionId },
            )
        }

    @Test
    fun agentMessageChipsFeishuExternalMentionAndOpensExternalPreviewCard() =
        runRobolectricComposeUiTest {
            val body = "请 @张三 确认发布"
            val message =
                RaftThreadMessageItem(
                    id = "m-agent-ui-1",
                    authorId = "a-helper",
                    authorName = "Helper",
                    authorKind = "agent",
                    externalAuthor = null,
                    body = body,
                    externalMentionSpans = listOf(spanOf(body, "@张三", "proj-zhang")),
                )
            val calls = showMessage(message = message)

            val pos = externalChipCenter("确认发布", "proj-zhang", "@张三")
            bodyNode("确认发布").performTouchInput { click(pos) }
            waitForIdle()

            assertTrue(
                onAllNodes(hasText("Acme Feishu", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
                "tapping external mention on agent message opens Feishu external identity preview card",
            )
            assertEquals(
                listOf(ThreadMarkdownTagKind.ExternalMention to "proj-zhang"),
                calls.openedTags.map { it.kind to it.externalProjectionId },
            )
        }

    @Test
    fun externalProjectionInboundAtMentionRemainsExternalEvenWithSameNamedRaftUser() =
        runRobolectricComposeUiTest {
            val body = "hi @carol please check"
            val message =
                RaftThreadMessageItem(
                    id = "m-ext-ui-1",
                    authorId = "ext-u-1",
                    authorName = "Slack Sam",
                    authorKind = "external",
                    externalAuthor = ExternalMessageAuthor(displayName = "Slack Sam", provider = "slack", actorKind = "human"),
                    body = body,
                    externalMentionSpans = listOf(spanOf(body, "@carol", "proj-carol")),
                )
            val calls =
                showMessage(
                    message = message,
                    isMarkdownTagValid = { tag ->
                        tag.kind == ThreadMarkdownTagKind.ExternalMention ||
                            (tag.kind == ThreadMarkdownTagKind.UserMention && tag.label == "@carol")
                    },
                    resolveMarkdownTagLabel = { "@Raft Carol" },
                )

            val pos = externalChipCenter("please check", "proj-carol", "@carol")
            bodyNode("please check").performTouchInput { click(pos) }
            waitForIdle()

            assertTrue(
                onAllNodes(hasText("Carol External"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
                "tapping inbound @carol on external_projection message opens external preview card",
            )
            assertEquals(
                listOf(ThreadMarkdownTagKind.ExternalMention to "proj-carol"),
                calls.openedTags.map { it.kind to it.externalProjectionId },
            )
        }

    @Test
    fun humanMessageBilingualOriginalRetainsExternalMentionChip() =
        runRobolectricComposeUiTest {
            val original = "请 @张三 确认"
            val translated = "Please ask Zhang San to confirm"
            val message =
                RaftThreadMessageItem(
                    id = "m-human-bilingual-1",
                    authorId = "u-alice",
                    authorName = "Alice",
                    authorKind = "human",
                    externalAuthor = null,
                    body = original,
                    externalMentionSpans = listOf(spanOf(original, "@张三", "proj-zhang")),
                )
            val calls =
                showMessage(
                    message = message,
                    translation =
                        ThreadMessageTranslationUi(
                            messageId = message.id,
                            displayBody = translated,
                            bilingualOriginalBody = original,
                        ),
                )

            val translatedAnnotated = bodyLayout("Please ask Zhang San").layoutInput.text
            assertTrue(
                translatedAnnotated.getStringAnnotations(RaftMarkdownExternalMentionAnnotationTag, 0, translatedAnnotated.length).isEmpty(),
                "translated body does not apply raw original-body externalMentionSpans",
            )

            val pos = externalChipCenter("确认", "proj-zhang", "@张三")
            bodyNode("确认").performTouchInput { click(pos) }
            waitForIdle()

            assertTrue(
                onAllNodes(hasText("Acme Feishu", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
                "bilingual original on human message chips externalMentionSpans",
            )
            assertEquals(
                listOf(ThreadMarkdownTagKind.ExternalMention to "proj-zhang"),
                calls.openedTags.map { it.kind to it.externalProjectionId },
            )
        }
}
