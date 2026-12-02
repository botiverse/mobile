package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.MessageDeleteResult
import build.raft.app.data.MessageEditResult
import build.raft.app.data.MessageEditSource
import build.raft.app.data.MessageEditSourceResult
import build.raft.app.data.MessageHideResult
import build.raft.app.data.MessageMutationRefusal
import build.raft.app.data.RaftMessageMutationApi
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.resources.StringDesc
import build.raft.app.thread.LocalThreadMessageMutationHost
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadLocalMessageMutation
import build.raft.app.thread.ThreadMessageDeleteConfirmTag
import build.raft.app.thread.ThreadMessageDeleteDialog
import build.raft.app.thread.ThreadMessageEditAccessory
import build.raft.app.thread.ThreadMessageEditCancelTag
import build.raft.app.thread.ThreadMessageEditComposerPort
import build.raft.app.thread.ThreadMessageEditConflictOverwriteTag
import build.raft.app.thread.ThreadMessageEditConflictViewTag
import build.raft.app.thread.ThreadMessageEditLoadingTag
import build.raft.app.thread.ThreadMessageEditedMarker
import build.raft.app.thread.ThreadMessageMutationHost
import build.raft.app.thread.ThreadMessageMutationToast
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * #proj-mobile:#523 (`message_edit_delete_v0`, design "编辑与删除消息" v18): the delete confirm,
 * the editing bar with the two-device conflict, and the "(edited)" marker, on Robolectric.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ThreadMessageEditDeleteUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun english() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    private val created = "2026-12-02T08:00:00.000Z"
    private val createdMillis = parseRaftTimestampEpochMillisOrNull(created)!!
    private val message =
        RaftThreadMessageItem(
            id = "m1",
            authorId = "u-me",
            authorName = "Ada",
            authorKind = "human",
            isOwn = true,
            timestampLabel = created,
            createdAtEpochMillis = createdMillis,
            body = "hello",
            // A list row: the server sends mutableUntil but no bodyRevision.
            mutableUntil = "2026-12-02T08:02:00.000Z",
        )

    private class FakeApi : RaftMessageMutationApi {
        val edits = ArrayDeque<MessageEditResult>()
        val editRevisions = mutableListOf<Long>()
        var deletes = 0

        /** When set, `GET .../edit` waits for it (the bar's loading state). */
        var sourceGate: CompletableDeferred<Unit>? = null

        override suspend fun editSource(serverId: ServerId, messageId: String): MessageEditSourceResult {
            sourceGate?.await()
            return MessageEditSourceResult.Ready(MessageEditSource("hello", 1L, "2026-12-02T08:02:00.000Z"))
        }

        override suspend fun edit(serverId: ServerId, messageId: String, content: String, expectedRevision: Long, requestId: String): MessageEditResult {
            editRevisions += expectedRevision
            return edits.removeFirst()
        }

        override suspend fun deleteForEveryone(serverId: ServerId, messageId: String): MessageDeleteResult {
            deletes++
            return MessageDeleteResult.Deleted("2026-12-02T08:01:00.000Z", "author", 0)
        }

        override suspend fun hideForMe(serverId: ServerId, messageId: String) = MessageHideResult.Done

        override suspend fun unhideForMe(serverId: ServerId, messageId: String) = MessageHideResult.Done
    }

    private class Composer : ThreadMessageEditComposerPort {
        var text = "draft"

        override fun currentText() = text

        override fun replaceText(text: String, focus: Boolean) {
            this.text = text
        }
    }

    private fun host(api: FakeApi, composer: Composer, applied: MutableList<ThreadLocalMessageMutation>, toasts: MutableList<ThreadMessageMutationToast>) =
        ThreadMessageMutationHost(
            serverId = "s1",
            api = api,
            composer = composer,
            applyLocal = { applied += it },
            toast = { toasts += it },
            scope = CoroutineScope(Dispatchers.Unconfined),
            nowMillis = { createdMillis + 1_000 },
        )

    @Test
    fun deleteConfirmSaysWhatOthersSeeAndDeletesForEveryone() = runRobolectricComposeUiTest {
        val api = FakeApi()
        val applied = mutableListOf<ThreadLocalMessageMutation>()
        val mutationHost = host(api, Composer(), applied, mutableListOf())
        mutationHost.requestDelete(message, canPost = true)
        setContent { Host { ThreadMessageDeleteDialog(mutationHost) } }
        onNodeWithText("Delete this message?").assertIsDisplayed()
        onNodeWithText("Ada deleted a message", substring = true).assertIsDisplayed()
        onNodeWithTag(ThreadMessageDeleteConfirmTag).performClick()
        waitForIdle()
        assertEquals(1, api.deletes)
        assertEquals(listOf<ThreadLocalMessageMutation>(ThreadLocalMessageMutation.Deleted("m1", "2026-12-02T08:01:00.000Z", "author")), applied)
        assertNull(mutationHost.deleteRequest.value)
    }

    @Test
    fun editingBarShowsTheConflictAndOverwritesOverTheCurrentVersion() = runRobolectricComposeUiTest {
        val api = FakeApi()
        val composer = Composer()
        val mutationHost = host(api, composer, mutableListOf(), mutableListOf())
        mutationHost.startEdit(message)
        assertEquals("hello", composer.text)
        api.edits += MessageEditResult.Refused(MessageMutationRefusal.RevisionConflict(2L, "theirs"))
        mutationHost.submitEdit("mine")
        setContent { Host { ThreadMessageEditAccessory(mutationHost) } }
        onNodeWithText("Editing").assertIsDisplayed()
        onNodeWithTag(ThreadMessageEditConflictViewTag).assertIsDisplayed()
        api.edits += MessageEditResult.Saved(3L, "t3", readByAgents = 0)
        composer.text = "mine"
        onNodeWithTag(ThreadMessageEditConflictOverwriteTag).performClick()
        waitForIdle()
        assertEquals(listOf(1L, 2L), api.editRevisions)
        assertNull(mutationHost.editSession.value)
        assertEquals("draft", composer.text)
    }

    @Test
    fun cancelWhileTheVersionLoadsGivesTheDraftBack() = runRobolectricComposeUiTest {
        val composer = Composer()
        val api = FakeApi().apply { sourceGate = CompletableDeferred() }
        val mutationHost = host(api, composer, mutableListOf(), mutableListOf())
        mutationHost.startEdit(message)
        setContent { Host { ThreadMessageEditAccessory(mutationHost) } }
        onNodeWithTag(ThreadMessageEditLoadingTag).assertIsDisplayed()
        assertEquals("draft", composer.text)
        onNodeWithTag(ThreadMessageEditCancelTag).performClick()
        api.sourceGate?.complete(Unit)
        waitForIdle()
        assertNull(mutationHost.editSession.value)
        assertEquals("draft", composer.text)
    }

    @Test
    fun editedMarkerShowsOnlyWithAHost() = runRobolectricComposeUiTest {
        val mutationHost = host(FakeApi(), Composer(), mutableListOf(), mutableListOf())
        val edited = message.copy(editedAt = "2026-12-02T08:00:30.000Z")
        setContent {
            Host {
                CompositionLocalProvider(LocalThreadMessageMutationHost provides mutationHost) {
                    ThreadMessageEditedMarker(edited, RaftTheme.typography.footnote)
                }
            }
        }
        onNodeWithText("(edited)").assertIsDisplayed()
    }

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager =
            remember {
                object : Pager() {}.apply {
                    pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                }
            }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftTheme(appearance = RaftAppearance.Light) {
                RaftDesignSystemTheme { content() }
            }
        }
    }
}
