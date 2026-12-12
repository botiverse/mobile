package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

/**
 * Web `isMachineController` (slock `utils/canManageMachine.ts`): the viewer is this Computer's
 * controller when the server says so (`controlledByCurrentUser`), when they attached it, or when
 * they are its `creator`.
 */
@RaftCoreInternalApi fun isComputerRuntimeRescanController(
    controlledByCurrentUser: Boolean?,
    attachedByCurrentUser: Boolean,
    creatorId: String?,
    currentUserId: String?,
): Boolean {
    val me = currentUserId?.trim()?.takeIf { it.isNotEmpty() }
    return controlledByCurrentUser == true || attachedByCurrentUser || (me != null && creatorId?.trim() == me)
}

/**
 * Whether the runtime field's rescan (↻) is offered (web `useRuntimeFormRescan`, slock #18922): the
 * Computer is online and the viewer may ask it to detect its runtimes again, by the rescan route's
 * rule (`POST …/runtimes/rescan`: its controller, or a role with `editMachines`), never a broader
 * management right.
 */
@RaftCoreInternalApi fun canRescanComputerRuntimes(online: Boolean, canEditMachines: Boolean, controller: Boolean): Boolean =
    online && (canEditMachines || controller)
