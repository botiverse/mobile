package build.raft.app

import build.raft.app.resources.*
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.THREAD_MESSAGE_MENU_DELETE_MESSAGE_TAG
import build.raft.app.thread.THREAD_MESSAGE_MENU_EDIT_TAG
import build.raft.app.thread.ThreadMessageMenuAction
import build.raft.app.thread.threadMessageMenuActions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * #proj-mobile:#523 (`message_edit_delete_v0`): Edit and Delete of a sent message, their own group
 * at the end of the menu; without their callbacks (flag off, not allowed) the menu is unchanged.
 */
class ThreadMessageMenuEditDeleteTest {
    private val message = RaftThreadMessageItem(id = "m1", authorId = "u-me", authorName = "Me", authorKind = "human", isOwn = true, body = "hello")

    @Test
    fun editAndDeleteEndTheMenuInTheirOwnGroupAndRunTheirCallbacks() {
        var edits = 0
        var deletes = 0
        val actions = actions(onEdit = { edits++ }, onDeleteMessage = { deletes++ })
        val edit = actions.single { it.testTag == THREAD_MESSAGE_MENU_EDIT_TAG }
        val delete = actions.single { it.testTag == THREAD_MESSAGE_MENU_DELETE_MESSAGE_TAG }
        assertEquals(Res.string.message_action_edit.desc(), edit.label)
        assertEquals(RaftLucideIconName.Pencil, edit.icon)
        assertEquals("mutate", edit.group)
        assertEquals(Res.string.common_delete.desc(), delete.label)
        assertEquals("mutate", delete.group)
        assertEquals(listOf(edit, delete), actions.takeLast(2))
        edit.onClick()
        delete.onClick()
        assertEquals(1, edits)
        assertEquals(1, deletes)
    }

    @Test
    fun withoutCallbacksTheMenuIsExactlyAsBefore() {
        val before = actions(onEdit = null, onDeleteMessage = null)
        assertNull(before.firstOrNull { it.group == "mutate" })
        val onlyDelete = actions(onEdit = null, onDeleteMessage = {})
        assertEquals(before.size + 1, onlyDelete.size)
        assertEquals(before.map { it.label }, onlyDelete.dropLast(1).map { it.label })
    }

    private fun actions(onEdit: (() -> Unit)?, onDeleteMessage: (() -> Unit)?): List<ThreadMessageMenuAction> =
        threadMessageMenuActions(
            message = message,
            showReplyAction = true,
            showSaveAction = true,
            showFollowAction = false,
            showTaskStatusAction = false,
            showConvertToTaskAction = false,
            showCopyLinkAction = true,
            showShareMessagesAction = true,
            showCancelAction = false,
            showDeleteAction = false,
            onReply = {},
            onCopyLink = {},
            onCopy = {},
            onSelectText = {},
            onShareMessages = {},
            onSave = {},
            onFollowThread = {},
            onUnfollowThread = {},
            onTaskStatusChange = {},
            onConvertToTask = {},
            onCancel = {},
            onDelete = {},
            onEditMessage = onEdit,
            onDeleteMessage = onDeleteMessage,
        )
}
