package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.MemberId
import build.raft.app.model.RealtimeRefreshRequired
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** One realtime `reminder:fired` / `reminder:scheduled` / `reminder:canceled` nudge on [serverId]. */
@RaftCoreInternalApi data class RaftAgentRemindersChangedSignal(
    val serverId: String,
    val ownerAgentId: MemberId?,
    val reminderId: String?,
    val reason: String,
)

/**
 * Process-wide `reminder:*` nudges for open Agent Detail › Reminders panels (`reminder_runs_v0`,
 * botiverse/slock `#19465` `AgentDetailPanel.tsx`). Mirrors [RaftAgentWorkersChangedSignals]:
 * never suspends the publisher, drops oldest on burst.
 */
@RaftCoreInternalApi class RaftAgentRemindersChangedSignals {
    private val _events =
        MutableSharedFlow<RaftAgentRemindersChangedSignal>(
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val events: SharedFlow<RaftAgentRemindersChangedSignal> = _events.asSharedFlow()

    fun publish(serverId: String, event: RealtimeRefreshRequired) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanOwner = event.memberId?.value?.trim()?.takeIf { it.isNotEmpty() }?.let(::MemberId)
        val cleanReminderId = event.subjectId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanReason = event.reason.trim().ifEmpty { "reminder:changed" }
        _events.tryEmit(
            RaftAgentRemindersChangedSignal(
                serverId = cleanServer,
                ownerAgentId = cleanOwner,
                reminderId = cleanReminderId,
                reason = cleanReason,
            )
        )
    }
}
