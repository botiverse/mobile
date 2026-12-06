package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.ReadReceiptPrediction
import build.raft.app.data.ReadReceiptRequest
import build.raft.app.model.ChannelId
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.TaskId
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Origin surface of a local ViewerState write so the emitting store avoids redundant self-projection. */
@RaftCoreInternalApi enum class SyncCoreViewerWriteSource {
    Home,
    Activity,
    Thread,
    Unknown,
}

/**
 * Canonical local ViewerState write lifecycle events coordinated by Sync Core (`dm:@artin:#191`).
 *
 * Replaces ad-hoc point-to-point callbacks across `ReadReceiptCoordinator`, `SharedHomeStore`,
 * `SharedActivityStore`, `SharedFollowedTaskUnreadStore`, `SharedTasksDataStore`, OS notification
 * dismissal, and `ReadStateV1`: every local read prediction, read acknowledgement, read failure,
 * mark-unread, mark-done, and thread follow/unfollow publishes once here under a strict
 * `(environmentId, serverId, principalId)` owner partition.
 */
@RaftCoreInternalApi sealed interface SyncCoreViewerStateWrite {
    val owner: SyncCoreLocalWriteOwner
    val channelId: ChannelId

    /** Optimistic local read prediction (from `ReadReceiptCoordinator`). */
    data class ReadPredicted(
        override val owner: SyncCoreLocalWriteOwner,
        override val channelId: ChannelId,
        val prediction: ReadReceiptPrediction,
        val taskId: TaskId? = null,
    ) : SyncCoreViewerStateWrite

    /**
     * Server-confirmed read acknowledgement — either from `ReadReceiptCoordinator.onResult`
     * (single conversation read) or from Home's `conversation-read-all` acknowledgement.
     */
    data class ReadAcknowledged(
        override val owner: SyncCoreLocalWriteOwner,
        override val channelId: ChannelId,
        val request: ReadReceiptRequest? = null,
        val succeeded: Boolean = true,
        val readStateVersion: Long? = null,
        val maxReadSeq: Long? = null,
        val readSeq: Long? = null,
        val taskId: TaskId? = null,
        val readStateEvent: PerReceiverReadStateChanged? = null,
        val invalidateReason: String = "read_ack",
    ) : SyncCoreViewerStateWrite

    /** Local read receipt request failed; rolls back prediction cleanly across stores. */
    data class ReadFailed(
        override val owner: SyncCoreLocalWriteOwner,
        override val channelId: ChannelId,
        val request: ReadReceiptRequest,
    ) : SyncCoreViewerStateWrite

    /** Conversation explicitly marked unread locally (from Home, Activity, or Thread). */
    data class MarkedUnread(
        override val owner: SyncCoreLocalWriteOwner,
        override val channelId: ChannelId,
        val unreadCount: Int = 1,
        val markedUnread: Boolean = false,
        val taskId: TaskId? = null,
        val source: SyncCoreViewerWriteSource = SyncCoreViewerWriteSource.Unknown,
    ) : SyncCoreViewerStateWrite

    /** Conversation marked Done (archived) locally from Activity. */
    data class MarkedDone(
        override val owner: SyncCoreLocalWriteOwner,
        override val channelId: ChannelId,
        val taskId: TaskId? = null,
    ) : SyncCoreViewerStateWrite

    /** Thread or task conversation follow state changed locally. */
    data class ThreadFollowChanged(
        override val owner: SyncCoreLocalWriteOwner,
        override val channelId: ChannelId,
        val following: Boolean,
        val parentChannelId: ChannelId? = null,
        val taskId: TaskId? = null,
    ) : SyncCoreViewerStateWrite
}

/**
 * Process-wide Sync Core coordinator for local ViewerState writes (`dm:@artin:#191`).
 *
 * Delivers writes synchronously to [onWrite] so Home, Activity, Tasks, ReadStateV1, and OS
 * notifications stay atomically consistent at 0ms, and broadcasts on [events] for observers.
 */
@RaftCoreInternalApi class SyncCoreViewerStateWriteCoordinator(
    private val onWrite: (SyncCoreViewerStateWrite) -> Unit = {},
) {
    private val mutableEvents =
        MutableSharedFlow<SyncCoreViewerStateWrite>(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )

    val events: SharedFlow<SyncCoreViewerStateWrite> = mutableEvents.asSharedFlow()

    fun publish(write: SyncCoreViewerStateWrite) {
        onWrite(write)
        mutableEvents.tryEmit(write)
    }
}
