package build.raft.app.members.reminders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Session-scoped memory of reminder IDs whose `GET /api/reminders/:id/runs` returned HTTP 403
 * (web `packages/web/src/features/agent/reminders/reminderAccess.ts`, `fd01b335`).
 *
 * Once refused, any open conversation reminder notice for that reminder degrades immediately back
 * to plain text so the viewer isn't offered a link to a page that will refuse again. Cleared on
 * account sign-out or session switch.
 */
internal object ReminderAccessRegistry {
    private val lock = SynchronizedObject()
    private val forbiddenIds = HashSet<String>()
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun markForbidden(reminderId: String) {
        val clean = reminderId.trim().takeIf { it.isNotEmpty() } ?: return
        val added =
            synchronized(lock) {
                forbiddenIds.add(clean)
            }
        if (added) {
            _revision.update { it + 1L }
        }
    }

    fun isForbidden(reminderId: String): Boolean {
        val clean = reminderId.trim().takeIf { it.isNotEmpty() } ?: return false
        return synchronized(lock) { clean in forbiddenIds }
    }

    fun clear() {
        val cleared =
            synchronized(lock) {
                if (forbiddenIds.isEmpty()) {
                    false
                } else {
                    forbiddenIds.clear()
                    true
                }
            }
        if (cleared) {
            _revision.update { it + 1L }
        }
    }

    internal fun clearForTests() {
        clear()
    }
}

@Composable
internal fun rememberReminderForbidden(reminderId: String): Boolean {
    val revision by ReminderAccessRegistry.revision.collectAsState()
    return remember(reminderId, revision) { ReminderAccessRegistry.isForbidden(reminderId) }
}
