package build.raft.app

import build.raft.app.data.SharedMessageTranslationEntry
import build.raft.app.data.SharedMessageTranslationSettings
import build.raft.app.data.SharedMessageTranslationState
import build.raft.app.data.SharedMessageTranslationStatus
import build.raft.app.data.TranslationDisplayPreference
import build.raft.app.data.TranslationModePreference
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageMenuTranslateState
import build.raft.app.thread.ThreadTimelineSlice
import build.raft.app.thread.resolveThreadMessageTranslationUi
import build.raft.app.thread.threadActionMessage
import build.raft.app.thread.threadMessageMenuCapabilities
import build.raft.app.thread.threadMessageMenuTranslateState
import build.raft.app.thread.toThreadReplyMetadata
import build.raft.app.thread.translationMessages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #228 (artin): on a reply thread's page, the parent message at the top translates like any
 * other message: its menu offers Translate, the page asks for its translation with the replies,
 * and its translated body resolves from the same entry.
 */
class ThreadRootMessageTranslationTest {
    private val settings =
        SharedMessageTranslationSettings(
            loaded = true,
            serverId = "server-1",
            serverTranslationEnabled = true,
            providerAvailable = true,
            translationMode = TranslationModePreference.Automatic,
            effectiveLanguage = "en",
            preferredTranslationDisplay = TranslationDisplayPreference.Translated,
        )

    private fun message(id: String, body: String) =
        RaftThreadMessageItem(id = id, authorId = "a1", authorName = "Alice", isOwn = false, messageType = "Chat", body = body)

    private val root = message("root", "这个发布可以周四上线吗？")
    private val reply = message("r1", "可以，测试都过了。")

    private fun slice(originStatus: String = "ready") =
        ThreadTimelineSlice(
            status = "ready",
            originStatus = originStatus,
            messages = listOf(reply),
            originMessage = root,
            focusedMessageId = null,
            focusedMessageRequestNonce = 0,
            canLoadMoreBefore = false,
            canLoadMoreAfter = false,
            olderMessagesStatus = "idle",
            newerMessagesStatus = "idle",
            emptyTitle = "",
            emptyDetail = null,
            sourceThreadId = null,
            alignOwnMessagesRight = false,
            compactConsecutiveMessages = false,
            surfaceKind = "thread",
            showMessageSaveAction = true,
            showReactionActions = true,
            showTaskOpenActions = true,
            showTaskStatusActions = true,
            canConvertMessagesToTasks = true,
            beginningReplyCountLabel = null,
        )

    @Test
    fun theRootsMenuOffersTranslate() {
        val actionMessage = assertNotNull(slice().threadActionMessage("root", emptyMap()))
        val state = SharedMessageTranslationState(settings = settings)
        val translate = threadMessageMenuTranslateState(actionMessage, state, translationAvailable = true)
        assertEquals(ThreadMessageMenuTranslateState.Available, translate)
        val capabilities =
            threadMessageMenuCapabilities(
                message = actionMessage,
                replyMetadata = actionMessage.toThreadReplyMetadata(),
                slice = slice(),
                writeActionsEnabled = true,
                translate = translate,
            )
        assertEquals(ThreadMessageMenuTranslateState.Available, capabilities.translate)

        val pendingState =
            SharedMessageTranslationState(
                settings = settings,
                entries =
                    mapOf(
                        "root" to
                            SharedMessageTranslationEntry(
                                messageId = "root",
                                status = SharedMessageTranslationStatus.Pending,
                                originalContent = root.body,
                            )
                    ),
            )
        assertEquals(
            ThreadMessageMenuTranslateState.Pending,
            threadMessageMenuTranslateState(actionMessage, pendingState, translationAvailable = true),
        )

        val translatedState =
            SharedMessageTranslationState(
                settings = settings,
                entries =
                    mapOf(
                        "root" to
                            SharedMessageTranslationEntry(
                                messageId = "root",
                                status = SharedMessageTranslationStatus.Translated,
                                translatedContent = "Can this release ship on Thursday?",
                                originalContent = root.body,
                            )
                    ),
            )
        assertEquals(
            ThreadMessageMenuTranslateState.Hidden,
            threadMessageMenuTranslateState(actionMessage, translatedState, translationAvailable = true),
        )
    }

    @Test
    fun thePageAsksToTranslateTheRootFirst() {
        assertEquals(listOf("root", "r1"), slice().translationMessages().map { it.id })
        // Empty reply thread (no replies yet): still asks for the parent message.
        assertEquals(listOf("root"), slice().copy(messages = emptyList()).translationMessages().map { it.id })
        // Not shown (no origin row): not asked for.
        assertEquals(listOf("r1"), slice(originStatus = "none").translationMessages().map { it.id })
        // Already in the timeline: asked for once.
        assertEquals(listOf("root", "r1"), slice().copy(messages = listOf(root, reply)).translationMessages().map { it.id })
    }

    @Test
    fun theRootsTranslationResolvesToItsBody() {
        val entry =
            SharedMessageTranslationEntry(
                messageId = "root",
                status = SharedMessageTranslationStatus.Translated,
                translatedContent = "Can this release ship on Thursday?",
                originalContent = root.body,
            )
        val ui = assertNotNull(resolveThreadMessageTranslationUi(root, SharedMessageTranslationState(settings, mapOf("root" to entry))))
        assertEquals("Can this release ship on Thursday?", ui.displayBody)
        assertEquals("Show original", ui.indicator?.actionLabel)

        val showingOriginalUi =
            assertNotNull(
                resolveThreadMessageTranslationUi(
                    root,
                    SharedMessageTranslationState(settings, mapOf("root" to entry.copy(showOriginal = true))),
                )
            )
        assertNull(showingOriginalUi.displayBody)
        assertTrue(showingOriginalUi.showOriginal)
        assertEquals("Show translation", showingOriginalUi.indicator?.actionLabel)
    }

    @Test
    fun aPendingRootKeepsItsOriginalBody() {
        val entry =
            SharedMessageTranslationEntry(messageId = "root", status = SharedMessageTranslationStatus.Pending, originalContent = root.body)
        val ui = assertNotNull(resolveThreadMessageTranslationUi(root, SharedMessageTranslationState(settings, mapOf("root" to entry))))
        assertNull(ui.displayBody, "no placeholder replaces the words: the original stays")
        assertTrue(ui.indicator?.pending == true)
    }
}
