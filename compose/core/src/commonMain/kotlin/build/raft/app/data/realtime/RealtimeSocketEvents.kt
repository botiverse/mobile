package build.raft.app.data.realtime

/**
 * Socket.IO event names emitted by the Slock server.
 *
 * Mirrors `packages/server/src/socket/index.ts` and the various route emit
 * sites (e.g. `routes/messages.ts`, `routes/tasks.ts`, `services/taskRealtimeEvents.ts`).
 */
object RealtimeSocketEvents {
    const val Connect = GeneratedRealtimeContract.SocketEvent.Connect
    const val ConnectError = GeneratedRealtimeContract.SocketEvent.ConnectError
    const val Disconnect = GeneratedRealtimeContract.SocketEvent.Disconnect
    const val Reconnect = GeneratedRealtimeContract.SocketEvent.Reconnect
    const val ReconnectAttempt = GeneratedRealtimeContract.SocketEvent.ReconnectAttempt
    const val ReconnectError = GeneratedRealtimeContract.SocketEvent.ReconnectError
    const val ReconnectFailed = GeneratedRealtimeContract.SocketEvent.ReconnectFailed
    const val RoomsJoined = GeneratedRealtimeContract.SocketEvent.RoomsJoined

    /**
     * Task #14c: the server's answer to every `join:channel` (`{ channelId }`, botiverse/slock #10457):
     * `channel:joined` once this socket is in `channel:<channelId>`, `channel:join_denied` otherwise.
     * Connection signals like [RoomsJoined]: never mapped to a RealtimeEvent, never in [ServerWireEvents].
     */
    const val ChannelJoined = GeneratedRealtimeContract.SocketEvent.ChannelJoined
    const val ChannelJoinDenied = GeneratedRealtimeContract.SocketEvent.ChannelJoinDenied
    const val SyncResume = GeneratedRealtimeContract.SocketEvent.SyncResume
    /**
     * Client-emitted with an ack (botiverse/slock #10982 `socket/syncResume.ts`): the ack answers
     * `{ horizon }` (or `{ error }`). Never a server frame, never in [ServerWireEvents].
     */
    const val SyncHorizon = GeneratedRealtimeContract.SocketEvent.SyncHorizon
    const val SyncResumeResponse = GeneratedRealtimeContract.SocketEvent.SyncResumeResponse
    const val JoinChannel = GeneratedRealtimeContract.SocketEvent.JoinChannel
    const val LeaveChannel = GeneratedRealtimeContract.SocketEvent.LeaveChannel
    const val Heartbeat = GeneratedRealtimeContract.SocketEvent.Heartbeat
    /**
     * Per-visible-scope heartbeat seq registration (botiverse/slock #18418, `heartbeatScopes.ts`).
     * Client-emitted `{ channelIds }` (at most [HeartbeatScopesMaxIds] ids); never in [ServerWireEvents].
     */
    const val HeartbeatScopes = GeneratedRealtimeContract.SocketEvent.HeartbeatScopes
    const val HeartbeatScopesMaxIds = 12
    const val MessageNew = GeneratedRealtimeContract.SocketEvent.MessageNew
    const val MessageUpdated = GeneratedRealtimeContract.SocketEvent.MessageUpdated
    /** Delete for me (slock #18123): personal hide event emitted to the viewer's own sockets (`user:<id>`). */
    const val MessageHidden = GeneratedRealtimeContract.SocketEvent.MessageHidden
    const val DirectMessageNew = GeneratedRealtimeContract.SocketEvent.DirectMessageNew
    const val ThreadFollowersUpdated = GeneratedRealtimeContract.SocketEvent.ThreadFollowersUpdated
    /** slock `emitExternalLinkedMessageUpdateToFrontend`: an edited bridged thread reply, to the parent's room. */
    const val ThreadReplyUpdated = GeneratedRealtimeContract.SocketEvent.ThreadReplyUpdated
    const val ThreadUpdated = GeneratedRealtimeContract.SocketEvent.ThreadUpdated
    const val ChannelUpdated = GeneratedRealtimeContract.SocketEvent.ChannelUpdated
    const val ChannelMembersUpdated = GeneratedRealtimeContract.SocketEvent.ChannelMembersUpdated
    /**
     * `channel:authority-updated` (`{ channelId, channelRole, authorityRevision }`, slock
     * `services/channelMembershipRoleOutbox.ts` / `#17055`): emitted to the viewer's own room when
     * their channel role changes. Carries no capabilities; clients re-read `GET /api/channels/:id`
     * for held channels when `authorityRevision` is newer than stored.
     */
    const val ChannelAuthorityUpdated = GeneratedRealtimeContract.SocketEvent.ChannelAuthorityUpdated
    /** read_receipts_v0: an agent peer's read watermark advanced, or a large scope's summary changed. */
    const val ScopeReadUpdated = GeneratedRealtimeContract.SocketEvent.ScopeReadUpdated
    const val TaskCreated = GeneratedRealtimeContract.SocketEvent.TaskCreated
    const val TaskUpdated = GeneratedRealtimeContract.SocketEvent.TaskUpdated
    const val TaskDeleted = GeneratedRealtimeContract.SocketEvent.TaskDeleted
    const val AgentActivity = GeneratedRealtimeContract.SocketEvent.AgentActivity

    /**
     * Agent activity subscriptions (botiverse/slock 968d102d `packages/shared/src/agentActivitySubscriptions.ts`).
     * A socket whose handshake `auth.capabilities` lists [AgentActivitySubscriptionsCapability] gets the
     * detailed [AgentActivity] only for the agents it subscribed to ([AgentActivitySubscribe]
     * `{ agentIds }`, at most [AgentActivitySubscribeMaxIds] per emit, answered with
     * [AgentActivitySubscribed] `{ agentIds }` = the ids actually joined), and [AgentActivityState]
     * `{ agentId, state, activity, timestamp, serverSeq }` for every agent of the server, only when the
     * coarse state (offline / online / busy / error) changes. Both pushes share one serverSeq counter.
     */
    const val AgentActivityState = GeneratedRealtimeContract.SocketEvent.AgentActivityState
    const val AgentActivitySubscribe = GeneratedRealtimeContract.SocketEvent.AgentActivitySubscribe
    const val AgentActivityUnsubscribe = GeneratedRealtimeContract.SocketEvent.AgentActivityUnsubscribe
    const val AgentActivitySubscribed = GeneratedRealtimeContract.SocketEvent.AgentActivitySubscribed
    const val AgentActivitySubscriptionsCapability = "agent_activity_subscriptions_v1"
    const val AgentActivitySubscribeMaxIds = 200

    /** The handshake `auth.capabilities` every socket of this app declares (a JSON array of strings). */
    val HandshakeCapabilities: List<String> = listOf(AgentActivitySubscriptionsCapability)
    const val AgentSeen = GeneratedRealtimeContract.SocketEvent.AgentSeen
    /** Agent typing line (slock `packages/shared/src/agentTyping.ts`): an agent is about to post into `channel:<channelId>`. */
    const val AgentTyping = GeneratedRealtimeContract.SocketEvent.AgentTyping
    /** Failed turn notice (`failed_turn_notice`, slock `packages/shared/src/failedTurnNotice.ts`): an agent turn failed in a conversation. */
    const val AgentTurnFailed = GeneratedRealtimeContract.SocketEvent.AgentTurnFailed
    /** Failed turn notice cleared (`failed_turn_notice`, slock `packages/shared/src/failedTurnNotice.ts`). */
    const val AgentTurnFailedCleared = GeneratedRealtimeContract.SocketEvent.AgentTurnFailedCleared
    /**
     * Codex Realtime voice call sideband (`codex_realtime_voice_v0`, slock `packages/shared/src/agentCodexRealtime.ts`
     * `AGENT_CODEX_REALTIME_SOCKET_EVENT`), emitted to `user:<callerId>` only: captions, error or close of a call this
     * person started.
     */
    const val AgentCodexRealtimeEvent = GeneratedRealtimeContract.SocketEvent.AgentCodexRealtimeEvent
    /** Conversation Worker status line (worker_v1, slock `packages/shared/src/workerEvents.ts`): Worker state for a thread/task in `channel:<channelId>`. */
    const val ConversationWorkerState = GeneratedRealtimeContract.SocketEvent.ConversationWorkerState
    const val AgentSession = GeneratedRealtimeContract.SocketEvent.AgentSession
    const val AgentCreated = GeneratedRealtimeContract.SocketEvent.AgentCreated
    /**
     * `{ agentId }` to `server:<id>` after any stored agent profile write (name, description, avatar,
     * pause; botiverse/slock #8954 `routes/agentUpdatedBroadcast.ts`). Like web, re-read `/agents`.
     */
    const val AgentUpdated = GeneratedRealtimeContract.SocketEvent.AgentUpdated
    const val AgentDeleted = GeneratedRealtimeContract.SocketEvent.AgentDeleted
    /**
     * Worker v1 (`docs/contracts/worker-snapshot.md`, `AgentWorkersChangedEvent`):
     * `{ agentId, digest, receivedAt }` to the agent's event room whenever a Computer snapshot
     * changes that agent's Worker rows. Payload-free nudge: the open Workers panel reads
     * `GET /api/agents/:id/workers` again when `digest` differs from its latest read.
     */
    const val AgentWorkersChanged = GeneratedRealtimeContract.SocketEvent.AgentWorkersChanged
    /**
     * Agent migration status update (`slock#19915/#19917`, `agentMigrationUpdatedPayloadSchema`):
     * `{ agentId, migrationRef, revision, state, ... }` pushed to members who may read the move.
     */
    const val AgentMigrationUpdated = GeneratedRealtimeContract.SocketEvent.AgentMigrationUpdated
    const val MachineStatus = GeneratedRealtimeContract.SocketEvent.MachineStatus
    const val MachineCapabilities = GeneratedRealtimeContract.SocketEvent.MachineCapabilities
    const val MachineUpdated = GeneratedRealtimeContract.SocketEvent.MachineUpdated
    const val ComputerUpgradeProgress = GeneratedRealtimeContract.SocketEvent.ComputerUpgradeProgress
    const val ComputerUpgradeDone = GeneratedRealtimeContract.SocketEvent.ComputerUpgradeDone
    const val MachineUpgradeRequest = GeneratedRealtimeContract.SocketEvent.MachineUpgradeRequest
    const val ComputerRestartDone = GeneratedRealtimeContract.SocketEvent.ComputerRestartDone
    const val ComputerPairingRequested = GeneratedRealtimeContract.SocketEvent.ComputerPairingRequested
    const val ComputerPairingVoided = GeneratedRealtimeContract.SocketEvent.ComputerPairingVoided
    const val ComputerPairingAlreadyAttached = GeneratedRealtimeContract.SocketEvent.ComputerPairingAlreadyAttached
    const val MachineRuntimeAuthUpdated = GeneratedRealtimeContract.SocketEvent.MachineRuntimeAuthUpdated
    const val RuntimeAuthLoginEvent = GeneratedRealtimeContract.SocketEvent.RuntimeAuthLoginEvent
    const val RuntimeAuthLoginResult = GeneratedRealtimeContract.SocketEvent.RuntimeAuthLoginResult
    const val DaemonStatus = GeneratedRealtimeContract.SocketEvent.DaemonStatus
    const val ServerMemberAdded = GeneratedRealtimeContract.SocketEvent.ServerMemberAdded
    const val ServerMemberUpdated = GeneratedRealtimeContract.SocketEvent.ServerMemberUpdated
    const val ServerMemberLeft = GeneratedRealtimeContract.SocketEvent.ServerMemberLeft
    const val ServerMemberRemoved = GeneratedRealtimeContract.SocketEvent.ServerMemberRemoved
    const val ServerMembershipRemoved = GeneratedRealtimeContract.SocketEvent.ServerMembershipRemoved
    const val ServerDeleted = GeneratedRealtimeContract.SocketEvent.ServerDeleted
    const val ServerPlanUpdated = GeneratedRealtimeContract.SocketEvent.ServerPlanUpdated
    const val ServerFeaturesChanged = GeneratedRealtimeContract.SocketEvent.ServerFeaturesChanged
    const val AppearanceUpdated = GeneratedRealtimeContract.SocketEvent.AppearanceUpdated
    const val UserProfileUpdated = GeneratedRealtimeContract.SocketEvent.UserProfileUpdated

    /**
     * The person's product-feedback unread total (botiverse/slock `packages/shared/src/productFeedbackUnread.ts`),
     * to their own `user:<id>` room: `product_feedback:unread` `{ userId, unreadTotal }` is the web app's
     * total (the desktop app's), `product_feedback:app_unread` `{ source, unreadTotal }` a mobile app's.
     * Each client takes only its own (RaftFeedbackUnreadStore).
     */
    const val ProductFeedbackUnread = GeneratedRealtimeContract.SocketEvent.ProductFeedbackUnread
    const val ProductFeedbackAppUnread = GeneratedRealtimeContract.SocketEvent.ProductFeedbackAppUnread
    /**
     * `feedback_report:session_record` `{ feedbackReportId, sessionRecord }`: what the agent's
     * Computer answered about a report's session record, sent to the reporter's own user room
     * (RaftFeedbackSessionRecordAnswers).
     */
    const val FeedbackReportSessionRecord = GeneratedRealtimeContract.SocketEvent.FeedbackReportSessionRecord
    const val ActivityChanged = GeneratedRealtimeContract.SocketEvent.ActivityChanged
    /**
     * `activity_done:updated` (botiverse/slock #16816 `packages/shared/src/activityDoneEvent.ts`):
     * the person marked one of their Activity rows Done or undid it on one of their devices. Sent
     * to their own `user:<id>` room after commit: `{ serverId, rowKind, rowId, objectKind?, done, position }`.
     */
    const val ActivityDoneUpdated = GeneratedRealtimeContract.SocketEvent.ActivityDoneUpdated
    /**
     * `activity_pins:updated` (`#proj-chat:#78`, botiverse/slock `packages/shared/src/activityPins.ts`):
     * the person's Activity pins on `serverId` changed (pinned, unpinned, reordered, or unpinned by
     * Done / Unfollow) on one of their devices. Sent to their own `user:<id>` room after commit;
     * carries `{ serverId }` only (clients refetch `GET /api/activity/pins`).
     */
    const val ActivityPinsUpdated = GeneratedRealtimeContract.SocketEvent.ActivityPinsUpdated
    /**
     * `to-answer:changed` (botiverse/slock #17252 / #17261, `packages/shared/src/toAnswer.ts`,
     * `docs/contracts/to-answer.md`): sent to the `user:<id>:server:<id>` room of each person who
     * may list an action card when one is posted (`opened`) or stops waiting (`ended`). No card
     * content; not replayed on reconnect.
     */
    const val ToAnswerChanged = GeneratedRealtimeContract.SocketEvent.ToAnswerChanged
    const val AnnouncementNew = GeneratedRealtimeContract.SocketEvent.AnnouncementNew
    const val ReminderFired = GeneratedRealtimeContract.SocketEvent.ReminderFired
    const val ReminderScheduled = GeneratedRealtimeContract.SocketEvent.ReminderScheduled
    const val ReminderCanceled = GeneratedRealtimeContract.SocketEvent.ReminderCanceled

    // RFC 041 per-receiver state push, emitted to the caller's `user:<id>`
    // room from `routes/channels.ts` (server PR #4175).
    const val ReadStateUpdated = GeneratedRealtimeContract.SocketEvent.ReadStateUpdated
    const val ReadStateUpdatedBulk = GeneratedRealtimeContract.SocketEvent.ReadStateUpdatedBulk
    const val NotificationPrefsUpdated = GeneratedRealtimeContract.SocketEvent.NotificationPrefsUpdated
    const val PinnedUpdated = GeneratedRealtimeContract.SocketEvent.PinnedUpdated

    /**
     * `rail_places:updated` (botiverse/slock #16682 `routes/servers.ts` `emitRailPlacesUpdated`):
     * the person changed their per-server rail places (`places`, `placesVersion`) on another
     * client. Sent to `user:<id>` with `{ serverId, places, placesVersion }`.
     */
    const val RailPlacesUpdated = GeneratedRealtimeContract.SocketEvent.RailPlacesUpdated

    /**
     * `mobile_places:updated` (botiverse/slock #16964 + #17449 `routes/servers.ts`
     * `emitMobilePlacesUpdated`): the person changed their per-server mobile/tablet navigation
     * places (`mobilePlaces`, `mobilePlacesVersion`, optional `mobileBarCount`) on another client.
     * Sent to `user:<id>` with `{ serverId, mobilePlaces, mobilePlacesVersion, mobileBarCount }`.
     */
    const val MobilePlacesUpdated = GeneratedRealtimeContract.SocketEvent.MobilePlacesUpdated

    /**
     * `rail_places:apps_changed` (botiverse/slock #17449 `packages/shared/src/listChangedEvents.ts`
     * `RAIL_PLACE_APPS_CHANGED_EVENT`): `{ serverId }` to `server:<id>` whenever the Apps a member
     * may put in their rail or mobile places (installs, pauses, removals, deletions, or homepage,
     * name, or icon edits) may have changed. Payload-free: clients re-read
     * `GET /servers/:id/sidebar-order`.
     */
    const val RailPlacesAppsChanged = GeneratedRealtimeContract.SocketEvent.RailPlacesAppsChanged

    // task #459: server-qualified notification stream, emitted to the caller's
    // `user:<id>` room at the sendPushNotifications call point (server PR
    // #4233, staging 31042ed06).
    const val NotificationPush = GeneratedRealtimeContract.SocketEvent.NotificationPush

    // Unified notification contract (slock docs/contracts/notifications.md §5): the server closes
    // notifications of a conversation that was read on any device; every client reports whether
    // the user is actively using it.
    const val NotificationRetract = GeneratedRealtimeContract.SocketEvent.NotificationRetract
    // Versioned badge SSOT (`#proj-notification:#9` / slock#17392): full cross-server badge snapshot
    // `{ computedAt, total, byServer: [{ serverId, count, readSeq }] }` emitted to `user:<id>`.
    const val NotificationBadge = GeneratedRealtimeContract.SocketEvent.NotificationBadge
    const val PresenceActivity = "presence:activity"

    /**
     * botiverse/slock #12939 `packages/shared/src/listChangedEvents.ts` `JOINT_INVITES_CHANGED_EVENT`:
     * `{ serverId }` to the invitee's `user:<id>:server:<id>` once a joint-channel invite to them is
     * created, resent or accepted. Payload-free: read `GET /channels/joint-invites` again.
     */
    const val JointInvitesChanged = GeneratedRealtimeContract.SocketEvent.JointInvitesChanged

    /**
     * botiverse/slock `packages/shared/src/listChangedEvents.ts` `PERMISSION_UPDATES_CHANGED_EVENT`:
     * `{ serverId }` to `server:<id>` whenever an installed App's pending permission updates or
     * admin review state changes. Payload-free: owners/admins read `GET /integrations/permission-updates`.
     */
    const val PermissionUpdatesChanged = GeneratedRealtimeContract.SocketEvent.PermissionUpdatesChanged

    /**
     * botiverse/slock `#11576` `packages/shared/src/listChangedEvents.ts` `SEAT_JOIN_BLOCKS_CHANGED_EVENT`:
     * `{ serverId }` to `server:<id>` whenever who a full invite or join link turned away may have
     * changed. Payload-free: non-guest viewers read `GET /servers/:id/seat-join-blocks`.
     */
    const val SeatJoinBlocksChanged = GeneratedRealtimeContract.SocketEvent.SeatJoinBlocksChanged

    /**
     * Interactive link card receipt hint (RFC 076 §6.8; botiverse/slock
     * `services/linkCardReceiptHints.ts`, shared `LINK_CARD_OPERATION_CHANGED_EVENT`):
     * `{ operation_id, receipt_revision }` to the viewer's `user:<id>:server:<id>` room whenever one of
     * their link card operations' receipt changes. No content: read `POST /link-cards/status` again.
     */
    const val LinkCardOperationChanged = GeneratedRealtimeContract.SocketEvent.LinkCardOperationChanged

    /**
     * A link card's object changed (botiverse/slock `services/linkCardChangedHints.ts`, shared
     * `LINK_CARD_CHANGED_EVENT`): `{ app, object_key_sha256 }` to the viewer's `user:<id>:server:<id>`
     * room, only to people who read a card of that object there in the last 24 hours. No content: the
     * cards on screen that carry the digest are read again.
     */
    const val LinkCardChanged = GeneratedRealtimeContract.SocketEvent.LinkCardChanged

    /**
     * botiverse/slock `packages/shared/src/actorResolveContract.ts` `ACTOR_UPDATED_EVENT`: an agent
     * of another server, seen here through a joint channel, changed its name or avatar.
     * `{ kind, id, homeServerId, name, displayName, avatarUrl }` to the joint projection channel
     * rooms; patches that actor's resolved row (web `applyActorUpdatedEvent`).
     */
    const val ActorUpdated = GeneratedRealtimeContract.SocketEvent.ActorUpdated

    /**
     * botiverse/slock #18482 (`ACTOR_INVALIDATED_EVENT`): a joint channel's peer agent was deleted;
     * carries `{ actors: [{ kind, id }] }` only, so clients drop cached rows and re-resolve via
     * `POST /api/actors/resolve` to learn `deletedAt`.
     */
    const val ActorInvalidated = GeneratedRealtimeContract.SocketEvent.ActorInvalidated

    /**
     * botiverse/slock `routes/channels.ts` `emitMessageDisplayPrefsUpdated`: the person changed a
     * conversation's message display preferences on another device or tab.
     * `{ serverId, scopeId, prefs: { collapseLongMessages }, prefsVersion }` to their `user:<id>` room.
     */
    const val MessageDisplayPrefsUpdated = GeneratedRealtimeContract.SocketEvent.MessageDisplayPrefsUpdated

    /**
     * Sent to the member's own `user:<id>` room about one of their servers, so the socket of
     * whichever server the app has open receives it: the payload `serverId` names the server
     * that changed, not the connected one. Gates that drop a payload naming another server than
     * the connection's let these through (web applies them by payload `serverId`).
     */
    val UserScopedServerEvents: Set<String> =
        // A notification (and its retraction) of any of the member's servers reaches whichever
        // server's socket is open: the app shows other workspaces' notifications too (contract §4.5).
        // notification_prefs:updated is applied by its payload serverId too (levels, the badge's
        // server levels); a channel mute names a channel id the other server's Home does not hold.
        setOf(AppearanceUpdated, NotificationPush, NotificationRetract, NotificationPrefsUpdated, ActivityPinsUpdated)

    /**
     * Every server event the transports subscribe to: exactly the contract's `serverWireEvents`
     * (compose/realtime-contract/realtime_contract.json). The iOS host subscribes from the same
     * generated list (`GeneratedRealtimeContract.SocketEvent.serverWireEvents`), so add a new event
     * to the JSON and regenerate; never append a literal here.
     */
    val ServerWireEvents: List<String> = GeneratedRealtimeContract.SocketEvent.ServerWireEvents
}
