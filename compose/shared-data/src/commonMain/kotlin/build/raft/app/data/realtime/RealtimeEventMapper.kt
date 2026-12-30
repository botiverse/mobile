package build.raft.app.data.realtime

import build.raft.app.RaftCoreInternalApi

import build.raft.app.reportRealtimeEventDropped
import build.raft.app.reportUnknownTypeDropped
import build.raft.app.model.AgentActivitySubagentLineage
import build.raft.app.model.AvatarReference
import build.raft.app.toRaftAvatarLabel
import build.raft.app.MemberKindWireContract
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.normalizedNonDmChannelTypeOrNull
import build.raft.app.data.AgentActivityDetailKindClaudeRootPrivileges
import build.raft.app.data.ReplyPreviewWireSenderTypes
import build.raft.app.data.agentToolLogLabel
import build.raft.app.data.isAppLinkObjectKeySha256
import build.raft.app.data.agentToolStartHiddenInActivityLog
import build.raft.app.data.TaskAfterRefWireDto
import build.raft.app.data.TaskSourceMessageIdAbsent
import build.raft.app.data.reportedSourceMessageId
import build.raft.app.data.toDomain
import build.raft.app.data.parseRaftChannelConversionRow
import build.raft.app.data.parseRaftChannelRowAnnouncement
import build.raft.app.data.SettingsServerSidebarPinnedItem
import build.raft.app.data.ServerPushMode
import build.raft.app.data.PushPreviewMode
import build.raft.app.data.AgentActivityDetailKindIdle
import build.raft.app.data.agentLiveWaitNowMillis
import build.raft.app.data.parseAgentLiveWait
import build.raft.app.data.AgentActivityDetailKindRuntimeUnavailable
import build.raft.app.data.AgentActivityDetailKindWakeCrashLoopBlocked
import build.raft.app.data.AgentActivityStatusProjection
import build.raft.app.data.AgentRuntimeErrorCode
import build.raft.app.data.parseAgentAppliedReasoningEffort
import build.raft.app.data.parseAgentDeliveryHold
import build.raft.app.data.parseAgentDeliveryHoldLogEvent
import build.raft.app.data.parseAgentRunningWorkers
import build.raft.app.data.parseAgentServiceTier
import build.raft.app.data.parseAgentSubagentLineageStartedAt
import build.raft.app.data.parseAgentSubagentLineageTitle
import build.raft.app.data.parseRaftCredentialRefused
import build.raft.app.commentHostTypeOrNull
import build.raft.app.commentHostRouteKindOrNull
import build.raft.app.parseConversationKindOrNull
import build.raft.app.projectionRejectingDiagnosticsLogger
import build.raft.app.strictMemberKindOrNull
import build.raft.app.strictMessageTypeOrNull
import build.raft.app.strictTaskStatusOrNull
import build.raft.app.data.isKnownAgentMigrationState
import build.raft.app.model.AgentMigrationUpdated
import build.raft.app.model.AgentProfile
import build.raft.app.model.AgentCreated
import build.raft.app.model.AgentActivitySubscribed
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentStatus
import build.raft.app.model.AgentToolStuck
import build.raft.app.model.AgentSpawnFailure
import build.raft.app.model.AgentWakeCrashLoop
import build.raft.app.model.Attachment
import build.raft.app.model.AttachmentId
import build.raft.app.model.ChannelActivityNotificationPreference
import build.raft.app.model.ChannelAuthorityUpdated
import build.raft.app.model.ToAnswerChangeKind
import build.raft.app.model.ToAnswerChanged
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.Heartbeat
import build.raft.app.data.WireDelegatedBy
import build.raft.app.data.WireExternalAuthor
import build.raft.app.data.toMessageDelegatedBy
import build.raft.app.data.LenientWireExternalAuthorSerializer
import build.raft.app.data.decodeExternalMentionSpans
import build.raft.app.data.externalMessageAuthorOrFallback
import build.raft.app.data.externalSenderIdOrSyntheticKey
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.MemberProfile
import build.raft.app.model.providerLabel
import build.raft.app.model.Message
import build.raft.app.model.MessageCommentHostSource
import build.raft.app.model.MessageCommentRef
import build.raft.app.model.MessageConversationContext
import build.raft.app.model.MessageId
import build.raft.app.model.MessageReaction
import build.raft.app.model.MessageMention
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.NotificationPushReceived
import build.raft.app.model.NotificationAccountSettingsChanged
import build.raft.app.model.NotificationLevelChanged
import build.raft.app.model.NotificationNoticeReceived
import build.raft.app.model.NotificationRetracted
import build.raft.app.model.NotificationBadgeUpdated
import build.raft.app.data.RaftNotificationLevelSetting
import build.raft.app.data.parseRaftNotificationAccountSettingsObject
import build.raft.app.data.parseRaftNotificationRetractObject
import build.raft.app.data.parseRaftNotificationRouteObject
import build.raft.app.data.parseRaftNotificationLocalizationObject
import build.raft.app.data.parseRaftVersionedBadgeSnapshotObject
import build.raft.app.model.MessageType
import build.raft.app.model.MessageHidden
import build.raft.app.model.MessageUpdated
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.model.PerReceiverNotificationPrefsChanged
import build.raft.app.model.ServerNotificationPreferencesChanged
import build.raft.app.model.PerReceiverPinnedChanged
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.Presence
import build.raft.app.model.RealtimeAgentActivityDetail
import build.raft.app.model.RealtimeAgentActivityEntry
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ComputerPairingChangeKind
import build.raft.app.model.ComputerPairingChanged
import build.raft.app.model.ComputerRestartDone
import build.raft.app.model.RuntimeAuthLoginEventPushed
import build.raft.app.model.RuntimeAuthLoginResultPushed
import build.raft.app.model.RuntimeAuthUpdated
import build.raft.app.data.RuntimeAuthRuntime
import build.raft.app.data.isRuntimeAuthLoginId
import build.raft.app.data.toRuntimeAuthLoginOutcome
import build.raft.app.data.toRuntimeAuthLoginStep
import build.raft.app.model.ServerDeleted
import build.raft.app.model.ActivityChanged
import build.raft.app.model.ActivityDoneRowKind
import build.raft.app.model.ActivityDoneUpdated
import build.raft.app.data.isCanonicalPositiveActivitySeq
import build.raft.app.model.ServerFeaturesChanged
import build.raft.app.model.ServerPlanUpdated
import build.raft.app.model.ServerAppearanceUpdated
import build.raft.app.model.UserProfileUpdated
import build.raft.app.model.LinkCardChanged
import build.raft.app.model.LinkCardOperationChanged
import build.raft.app.model.ActorInvalidated
import build.raft.app.model.ActorInvalidatedRef
import build.raft.app.model.ActorUpdated
import build.raft.app.model.AgentWorkersChanged
import build.raft.app.model.MessageDisplayPrefsChanged
import build.raft.app.model.ProductFeedbackUnreadUpdated
import build.raft.app.model.FeedbackReportSessionRecord
import build.raft.app.model.ServerId
import build.raft.app.model.ServerMembershipRemoved
import build.raft.app.model.SyncResumeResponse
import build.raft.app.model.TaskCreated
import build.raft.app.model.TaskDeleted
import build.raft.app.data.isTaskV2Conversation
import build.raft.app.data.taskOpenableMessageId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.TaskUpdated
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadFollowersUpdated
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.canonical.message.CanonicalMessageCarry
import build.raft.app.data.AgentTypingWire
import build.raft.app.data.ScopeReadUpdatedWire
import build.raft.app.data.AgentCodexRealtimeEventWire
import build.raft.app.data.parseAgentTurnFailedClearedJson
import build.raft.app.data.toAgentCodexRealtimeEventReceived
import build.raft.app.data.parseAgentTurnFailedEventJson
import build.raft.app.data.parseConversationWorkerStateJson
import build.raft.app.data.toAgentTypingUpdated
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.WireForwardMessageBundle
import build.raft.app.data.projectAgentActivityStatus
import build.raft.app.data.toForwardMessageBundle
import build.raft.app.data.toScopeReadUpdated
import build.raft.app.data.toMessageItemMetadata
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import build.raft.app.network.sync.decodeCanonicalMessageWire
import build.raft.app.network.sync.ProductionFace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.time.TimeSource

/**
 * Decodes raw Socket.IO payloads into typed [RealtimeEvent]s.
 *
 * Field names mirror the canonical server emit shapes documented in
 *  - `packages/server/src/services/messageService.ts` — enriched message rows
 *  - `packages/server/src/services/taskService.ts` — `TaskInfo`
 *  - `packages/server/src/services/channelService.ts::getThreadInfo`
 *  - `packages/server/src/services/taskRealtimeEvents.ts`
 *  - `packages/server/src/socket/index.ts` — `sync:resume:response` / `heartbeat`
 *
 * Do NOT add speculative snake_case / alias fallbacks here. If the server
 * renames a field, change it in the DTO with a doc comment pointing at the
 * server commit.
 *
 * Input is a JSON string. Platform glue (Android Socket.IO `JSONObject`,
 * iOS dictionaries, etc.) must stringify the payload before calling [map].
 */
class RealtimeEventMapper(
    private val diagnosticsLogger: (String) -> Unit = projectionRejectingDiagnosticsLogger,
    // Canonical projection gateway (sync-core messages shadow). Default no-op keeps the mapper
    // decoupled and unchanged in behavior (returns null: zero decode, null carry); the provider injects the
    // real gateway. The gateway owns the face selection and the
    // ONE canonical decode per frame — the mapper only attaches the returned carry to the event.
    private val messageShadowObserver: MessageShadowObserver = MessageShadowObserver.NoOp,
    /** Receipt clock of `agent:activity` `liveWait` (monotonic, never the wall clock). */
    private val monotonicNowMillis: () -> Long = ::agentLiveWaitNowMillis,
) {

    /**
     * Single entry point for all platforms.
     *
     * Accepts whatever the Socket.IO / bridge layer happens to hand us:
     *  - `null` → `null`
     *  - `String` (raw JSON, e.g. `"{...}"`)
     *  - `JsonElement` (already parsed)
     *  - `Map` / `List` / primitives (test fixtures, Kuikly bridge dictionaries)
     *  - Any other type whose `toString()` is valid JSON (e.g. Android
     *    `org.json.JSONObject` / `JSONArray`, iOS dictionaries via
     *    `NSJSONSerialization`). We never reach into platform classes from
     *    commonMain — we just rely on their `toString()` contract.
     *
     * Returns `null` for anything we can't decode into a known event.
     */
    fun map(eventName: String, payload: Any?): RealtimeEvent? {
        val startedAt = TimeSource.Monotonic.markNow()
        val element = payload.toJsonObjectOrNull()
        val decodeFailuresBefore = decodeFailureCount
        var reason: String? = null
        val event =
            if (element == null) {
                reason = "payload_not_object"
                null
            } else {
                try {
                    mapElement(eventName, element)
                } catch (_: SerializationException) {
                    reason = "decode"
                    null
                }
            }
        diagnosticsLogger(
            "realtime_payload_parse eventName=$eventName payloadType=${payload.realtimePayloadType()} " +
                "mapped=${if (event != null) "typed" else ""} result=${if (event != null) "success" else "ignored"} " +
                "durationMs=${startedAt.elapsedNow().inWholeMilliseconds} dispatcher=caller"
        )
        if (event == null) {
            // Never silent: every dropped live event leaves one line in the diagnostics ring.
            // `decode` = a DTO failed to decode (a required field missing / wrong type);
            // `unmapped` = decoded but rejected (an unknown value or a missing id) or not an event
            // this mapper produces. Keys only, never values.
            val resolvedReason =
                reason ?: if (decodeFailureCount != decodeFailuresBefore) "decode" else "unmapped"
            reportRealtimeEventDropped(
                eventName = eventName,
                reason = resolvedReason,
                keys = element?.keys.orEmpty(),
                diagnostics = diagnosticsLogger,
            )
        }
        return event
    }

    /**
     * DTO decode failures seen by this mapper, so [map] can tell `decode` from `unmapped` in its
     * drop line. Diagnostics only: a race between two frames can only mislabel a reason.
     */
    private var decodeFailureCount: Int = 0

    private fun Any?.realtimePayloadType(): String =
        when (this) {
            null -> "null"
            is String -> "String"
            is JsonObject -> "JsonObject"
            is JsonElement -> "JsonElement"
            is Map<*, *> -> "Map"
            is List<*> -> "List"
            is Number -> "Number"
            is Boolean -> "Boolean"
            else -> "Other"
        }

    private fun Any?.toJsonObjectOrNull(): JsonObject? {
        val element = when (this) {
            null -> return null
            is JsonObject -> this
            is JsonElement -> this
            is String -> {
                if (isBlank()) return null
                runCatching { json.parseToJsonElement(this) }.getOrNull() ?: return null
            }
            is Map<*, *>, is List<*>, is Number, is Boolean ->
                this.toJsonElement() ?: return null
            else -> runCatching { json.parseToJsonElement(toString()) }.getOrNull() ?: return null
        }
        return element as? JsonObject
    }

    /**
     * Invoke the flag-gated canonical projection gateway ONCE for this frame, FAIL-OPEN. The gateway is
     * diagnostic-plus-carry only and must never affect the authoritative realtime event: any failure of the
     * gateway (flag lookup, canonical pipeline, or the diagnostics logger itself) is swallowed here so the
     * legacy [Message] still reaches the store/UI unchanged — the carry is just null and the shadow fold
     * lane skips this frame. (AD2: mapper-boundary isolation.)
     */
    private fun observeShadow(eventName: String, element: JsonObject, mapped: Message): CanonicalMessageCarry? =
        runCatching { messageShadowObserver.observe(eventName, element, mapped) }
            .onFailure { error ->
                runCatching {
                    diagnosticsLogger(
                        "message_shadow_observer_failed eventName=$eventName error=${error::class.simpleName}",
                    )
                }
            }
            .getOrNull()

    /**
     * Message storage Phase 3b: decode each resume row once, fail-open (a refused row is just absent). The server's
     * resume rows never carry `randomId` (its sync select has no such column), so an absent key is decoded as an
     * explicit null here; whoever stores the fact must treat that randomId as unknown.
     */
    private fun SyncResumeResponse.withResumeCanonical(element: JsonObject): SyncResumeResponse {
        val rows = element["messages"] as? JsonArray
        val carries = ArrayList<build.raft.app.canonical.message.CanonicalMessageCarry>(rows?.size ?: 0)
        val misses = ArrayList<String?>()
        rows?.forEach { raw ->
            val row = raw as? JsonObject
            val carry = runCatching {
                row ?: return@runCatching null
                val withRandomId = if (row.containsKey("randomId")) row else JsonObject(row + ("randomId" to JsonNull))
                decodeCanonicalMessageWire(withRandomId, ProductionFace.EnrichedUpdated)
            }.getOrNull()
            if (carry != null) {
                carries += carry
            } else {
                misses += (row?.get("channelId") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            }
        }
        if (misses.isNotEmpty()) {
            runCatching { diagnosticsLogger("sync_resume_canonical_decode rows=${rows?.size ?: 0} decoded=${carries.size}") }
        }
        val updatedRows = if (!refreshUnavailable && updated != null) element[RealtimeSyncHorizon.UpdatedKey] as? JsonArray else null
        val updatedCarries = ArrayList<build.raft.app.canonical.message.CanonicalMessageCarry>(updatedRows?.size ?: 0)
        updatedRows?.forEach { raw ->
            val row = raw as? JsonObject ?: return@forEach
            val carry = runCatching {
                val withRandomId = if (row.containsKey("randomId")) row else JsonObject(row + ("randomId" to JsonNull))
                decodeCanonicalMessageWire(withRandomId, ProductionFace.EnrichedUpdated)
            }.getOrNull()
            if (carry != null) updatedCarries += carry
        }
        return copy(
            decodedCanonical = carries,
            canonicalDecodeMisses = misses,
            decodedUpdatedCanonical = updatedCarries,
        )
    }

    private fun mapElement(eventName: String, element: JsonObject): RealtimeEvent? = try {
        when (eventName) {
            RealtimeSocketEvents.MessageNew ->
                decodeMessageWire(element)?.toDomain(diagnosticsLogger)
                    ?.let { mapped ->
                        MessageNew(mapped, observeShadow(eventName, element, mapped), element.systemProvenanceOrNull())
                    }
            RealtimeSocketEvents.MessageUpdated ->
                decodeMessageWire(element)?.toDomain(diagnosticsLogger)
                    ?.withRealtimeReactionsClearedIfExplicitNull(element)
                    ?.let { mapped -> MessageUpdated(mapped, observeShadow(eventName, element, mapped)) }
            RealtimeSocketEvents.MessageHidden ->
                decodeOrNull(MessageHiddenWireDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.DirectMessageNew -> decodeDirectMessageNew(element)
            RealtimeSocketEvents.ThreadFollowersUpdated ->
                decodeOrNull(ThreadFollowersUpdatedDto.serializer(), element)
                    ?.threadChannelId?.takeIf { it.isNotBlank() }?.let { ThreadFollowersUpdated(ChannelId(it)) }
            // read_receipts_v0 (slock services/readReceiptService.ts emitScopeReadUpdated).
            RealtimeSocketEvents.ScopeReadUpdated ->
                decodeOrNull(ScopeReadUpdatedWire.serializer(), element)?.toScopeReadUpdated()
            RealtimeSocketEvents.ThreadUpdated ->
                decodeOrNull(ThreadUpdatedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.ThreadReplyUpdated ->
                decodeOrNull(ThreadReplyUpdatedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.ChannelUpdated -> decodeChannelUpdated(element)
            RealtimeSocketEvents.ChannelMembersUpdated ->
                decodeChannelRefresh(element, RealtimeRefreshScope.ChannelMembers, RealtimeSocketEvents.ChannelMembersUpdated)
            RealtimeSocketEvents.ChannelAuthorityUpdated -> decodeChannelAuthorityUpdated(element)
            RealtimeSocketEvents.ToAnswerChanged -> decodeToAnswerChanged(element)
            // Mobile-local: the native host could not replay a reconnect gap (see RealtimeLocalEvents).
            RealtimeLocalEvents.CatchUpRequired ->
                RealtimeRefreshRequired(
                    scope = RealtimeRefreshScope.Home,
                    reason = stringField(element, "reason") ?: RealtimeLocalEvents.CatchUpRequired,
                    serverId = stringField(element, "serverId")?.let(::ServerId),
                )
            RealtimeSocketEvents.TaskCreated ->
                decodeOrNull(TaskCreatedDto.serializer(), element)?.toDomain(diagnosticsLogger)
            RealtimeSocketEvents.TaskUpdated ->
                decodeOrNull(TaskUpdatedDto.serializer(), element)?.toDomain(diagnosticsLogger)
            RealtimeSocketEvents.TaskDeleted ->
                decodeOrNull(TaskDeletedDto.serializer(), element)?.let {
                    TaskDeleted(
                        taskId = TaskId(it.taskId),
                        conversationChannelId = it.conversationChannelId?.trim()?.takeIf(String::isNotBlank)?.let(::ChannelId),
                    )
                }
            RealtimeSocketEvents.AgentSeen ->
                decodeOrNull(AgentSeenDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.AgentActivity ->
                decodeOrNull(AgentActivityDto.serializer(), element)?.toDomain(monotonicNowMillis, diagnosticsLogger)
            RealtimeSocketEvents.AgentActivityState ->
                decodeOrNull(AgentActivityStateDto.serializer(), element)?.toDomain(diagnosticsLogger)
            RealtimeSocketEvents.AgentActivitySubscribed ->
                decodeOrNull(AgentActivitySubscribedDto.serializer(), element)?.let { dto ->
                    AgentActivitySubscribed(dto.agentIds.map(String::trim).filter(String::isNotEmpty).distinct())
                }
            // Agent typing line (slock packages/shared/src/agentTyping.ts AgentTypingEvent).
            RealtimeSocketEvents.AgentTyping ->
                decodeOrNull(AgentTypingWire.serializer(), element)?.toAgentTypingUpdated()
            // Agent failed-turn notice (failed_turn_notice, slock packages/shared/src/failedTurnNotice.ts).
            RealtimeSocketEvents.AgentTurnFailed ->
                parseAgentTurnFailedEventJson(element)
            RealtimeSocketEvents.AgentTurnFailedCleared ->
                parseAgentTurnFailedClearedJson(element)
            // Codex Realtime voice call sideband (codex_realtime_voice_v0, slock packages/shared/src/agentCodexRealtime.ts).
            RealtimeSocketEvents.AgentCodexRealtimeEvent ->
                decodeOrNull(AgentCodexRealtimeEventWire.serializer(), element)?.toAgentCodexRealtimeEventReceived()
            // Conversation Worker status line (worker_v1, slock packages/shared/src/workerEvents.ts).
            RealtimeSocketEvents.ConversationWorkerState ->
                parseConversationWorkerStateJson(element)
            RealtimeSocketEvents.AgentSession ->
                decodeSubjectRefresh(element, RealtimeRefreshScope.Agents, eventName)
            RealtimeSocketEvents.AgentCreated ->
                decodeSubjectRefresh(element, RealtimeRefreshScope.Agents, eventName)
            RealtimeSocketEvents.AgentUpdated ->
                decodeSubjectRefresh(element, RealtimeRefreshScope.Agents, eventName)
            RealtimeSocketEvents.AgentDeleted ->
                decodeSubjectRefresh(element, RealtimeRefreshScope.Agents, eventName)
            RealtimeSocketEvents.AgentWorkersChanged ->
                decodeOrNull(AgentWorkersChangedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.AgentMigrationUpdated ->
                decodeOrNull(AgentMigrationUpdatedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.MachineStatus,
            RealtimeSocketEvents.MachineCapabilities,
            RealtimeSocketEvents.MachineUpdated,
            RealtimeSocketEvents.ComputerUpgradeProgress,
            RealtimeSocketEvents.ComputerUpgradeDone,
            RealtimeSocketEvents.DaemonStatus ->
                decodeSubjectRefresh(element, RealtimeRefreshScope.Machines, eventName)
            // machine:upgrade-request (`slock#20321`): carries `{ machineId, upgradeRequest }`
            // so the row updates in place immediately while the `/machines` re-read is throttled.
            RealtimeSocketEvents.MachineUpgradeRequest ->
                decodeSubjectRefresh(element, RealtimeRefreshScope.Machines, eventName).copy(
                    machineUpgradeRequest =
                        build.raft.app.data.parseComputerUpgradeRequestSnapshot(element["upgradeRequest"]),
                )
            RealtimeSocketEvents.ComputerRestartDone ->
                decodeOrNull(ComputerRestartDoneDto.serializer(), element)?.toDomain()
            // Add Computer's pairing (slock docs/contracts/computer-pairing.md): `{pairingRef, reason?}`.
            RealtimeSocketEvents.ComputerPairingRequested,
            RealtimeSocketEvents.ComputerPairingVoided,
            RealtimeSocketEvents.ComputerPairingAlreadyAttached ->
                stringField(element, "pairingRef")?.trim()?.takeIf { it.isNotEmpty() }?.let { ref ->
                    val kind =
                        when (eventName) {
                            RealtimeSocketEvents.ComputerPairingRequested -> ComputerPairingChangeKind.Requested
                            RealtimeSocketEvents.ComputerPairingVoided -> ComputerPairingChangeKind.Voided
                            else -> ComputerPairingChangeKind.AlreadyAttached
                        }
                    ComputerPairingChanged(kind, ref, stringField(element, "reason")?.takeIf { it.isNotBlank() })
                }
            // Runtime sign-in from the app (slock docs/contracts/runtime-auth.md, RuntimeAuth.kt).
            RealtimeSocketEvents.MachineRuntimeAuthUpdated ->
                stringField(element, "machineId")?.trim()?.takeIf { it.isNotEmpty() }?.let(::RuntimeAuthUpdated)
            RealtimeSocketEvents.RuntimeAuthLoginEvent ->
                element.runtimeAuthLoginHeader()?.let { header ->
                    element["event"]?.toRuntimeAuthLoginStep()?.let { step ->
                        RuntimeAuthLoginEventPushed(header.serverId, header.machineId, header.runtime, header.loginId, step)
                    }
                }
            RealtimeSocketEvents.RuntimeAuthLoginResult ->
                element.runtimeAuthLoginHeader()?.let { header ->
                    element["result"]?.toRuntimeAuthLoginOutcome()?.let { outcome ->
                        RuntimeAuthLoginResultPushed(header.serverId, header.machineId, header.runtime, header.loginId, outcome)
                    }
                }
            RealtimeSocketEvents.ServerMemberAdded,
            RealtimeSocketEvents.ServerMemberUpdated,
            RealtimeSocketEvents.ServerMemberLeft,
            RealtimeSocketEvents.ServerMemberRemoved ->
                decodeServerMemberRefresh(element, eventName)
            RealtimeSocketEvents.ServerMembershipRemoved ->
                decodeOrNull(ServerMembershipRemovedDto.serializer(), element)?.serverId?.let {
                    ServerMembershipRemoved(ServerId(it))
                }
            RealtimeSocketEvents.ServerDeleted -> {
                val dto = decodeOrNull(ServerDeletedDto.serializer(), element)
                dto?.serverId?.let { ServerDeleted(ServerId(it)) }
            }
            RealtimeSocketEvents.ServerPlanUpdated -> {
                val dto = decodeOrNull(ServerPlanUpdatedDto.serializer(), element)
                dto?.let { ServerPlanUpdated(ServerId(it.serverId), it.plan) }
            }
            RealtimeSocketEvents.AppearanceUpdated ->
                decodeOrNull(ServerAppearanceUpdatedDto.serializer(), element)
                    ?.takeIf { it.serverId.isNotBlank() }
                    ?.let { ServerAppearanceUpdated(ServerId(it.serverId), it.theme, it.themeDecor) }
            RealtimeSocketEvents.UserProfileUpdated ->
                decodeOrNull(UserProfileUpdatedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.ProductFeedbackUnread ->
                decodeOrNull(ProductFeedbackUnreadDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.ProductFeedbackAppUnread ->
                decodeOrNull(ProductFeedbackAppUnreadDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.FeedbackReportSessionRecord ->
                decodeOrNull(FeedbackReportSessionRecordDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.LinkCardOperationChanged ->
                decodeOrNull(LinkCardOperationChangedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.LinkCardChanged ->
                decodeOrNull(LinkCardChangedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.ActorUpdated ->
                decodeOrNull(ActorUpdatedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.ActorInvalidated ->
                element.parseActorInvalidatedOrNull()
            RealtimeSocketEvents.MessageDisplayPrefsUpdated ->
                decodeOrNull(MessageDisplayPrefsUpdatedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.ServerFeaturesChanged ->
                decodeOrNull(ServerFeaturesChangedDto.serializer(), element)
                    ?.takeIf { it.serverId.isNotBlank() }
                    ?.let { ServerFeaturesChanged(ServerId(it.serverId), it.keys) }
            RealtimeSocketEvents.ActivityChanged ->
                element.parseActivityChangedOrNull()
            RealtimeSocketEvents.ActivityDoneUpdated ->
                element.parseActivityDoneUpdatedOrNull()
            RealtimeSocketEvents.ActivityPinsUpdated ->
                decodeOrNull(ServerListChangedDto.serializer(), element)
                    ?.takeIf { it.serverId.trim().isNotEmpty() }
                    ?.let { build.raft.app.model.ActivityPinsUpdated(ServerId(it.serverId.trim())) }
            RealtimeSocketEvents.RailPlacesUpdated ->
                element.parseRailPlacesUpdatedOrNull()
            RealtimeSocketEvents.MobilePlacesUpdated ->
                element.parseMobilePlacesUpdatedOrNull()
            RealtimeSocketEvents.RailPlacesAppsChanged ->
                element.parseRailPlacesAppsChangedOrNull()
            RealtimeSocketEvents.JointInvitesChanged ->
                decodeOrNull(ServerListChangedDto.serializer(), element)
                    ?.takeIf { it.serverId.isNotBlank() }
                    ?.let { build.raft.app.model.JointInvitesChanged(ServerId(it.serverId)) }
            RealtimeSocketEvents.PermissionUpdatesChanged ->
                decodeOrNull(ServerListChangedDto.serializer(), element)
                    ?.takeIf { it.serverId.isNotBlank() }
                    ?.let { build.raft.app.model.PermissionUpdatesChanged(ServerId(it.serverId)) }
            RealtimeSocketEvents.SeatJoinBlocksChanged ->
                decodeOrNull(ServerListChangedDto.serializer(), element)
                    ?.takeIf { it.serverId.isNotBlank() }
                    ?.let { build.raft.app.model.SeatJoinBlocksChanged(ServerId(it.serverId)) }
            RealtimeSocketEvents.AnnouncementNew ->
                RealtimeRefreshRequired(
                    scope = RealtimeRefreshScope.Announcements,
                    reason = RealtimeSocketEvents.AnnouncementNew
                )
            RealtimeSocketEvents.ReminderFired,
            RealtimeSocketEvents.ReminderScheduled,
            RealtimeSocketEvents.ReminderCanceled ->
                decodeReminderRefresh(element, eventName)
            RealtimeSocketEvents.SyncResumeResponse ->
                decodeOrNull(SyncResumeResponseDto.serializer(), element)?.toDomainOrRecovery(diagnosticsLogger)
                    ?.let { mapped -> if (mapped is SyncResumeResponse) mapped.withResumeCanonical(element) else mapped }
            RealtimeSocketEvents.Heartbeat ->
                decodeOrNull(HeartbeatDto.serializer(), element)?.let { dto ->
                    Heartbeat(
                        seq = dto.seq,
                        scopeSeqs = parseHeartbeatScopeSeqs(dto.scopeSeqs),
                    )
                }
            RealtimeSocketEvents.ReadStateUpdated ->
                decodeOrNull(ReadStateUpdatedDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.ReadStateUpdatedBulk ->
                decodeOrNull(ReadStateUpdatedBulkDto.serializer(), element)?.toDomain()
            RealtimeSocketEvents.NotificationPrefsUpdated ->
                decodeOrNull(NotificationPrefsUpdatedDto.serializer(), element)?.toDomain(
                    diagnostics = diagnosticsLogger,
                    canonicalServerModePresent = (element["prefs"] as? JsonObject)?.containsKey("serverPushMode") == true
                )
            RealtimeSocketEvents.NotificationRetract ->
                parseRaftNotificationRetractObject(element)?.let { retract ->
                    NotificationRetracted(
                        serverId = ServerId(retract.serverId),
                        groupKey = retract.groupKey,
                        conversationId = retract.conversationId,
                        throughSeq = retract.throughSeq
                    )
                }
            RealtimeSocketEvents.NotificationBadge ->
                parseRaftVersionedBadgeSnapshotObject(element)?.let(::NotificationBadgeUpdated)
            RealtimeSocketEvents.PinnedUpdated ->
                decodeOrNull(PinnedUpdatedDto.serializer(), element)?.toDomain(diagnosticsLogger)
            RealtimeSocketEvents.NotificationPush ->
                decodeOrNull(NotificationPushDto.serializer(), element)?.let { dto ->
                    dto.toDomainOrNull(diagnosticsLogger)
                        ?: dto.toNoticeOrNull()
                        ?: dto.toUnknownKindNoticeOrNull(diagnosticsLogger)
                }
            else -> null
        }
    } catch (failure: SerializationException) {
        decodeFailureCount++
        throw failure
    }

    private fun decodeDirectMessageNew(element: JsonObject): RealtimeEvent? {
        if ("id" in element || "senderId" in element || "senderType" in element || "content" in element) return null
        val channelId = (element["channelId"] as? JsonPrimitive)?.contentOrNull
            ?: return null
        val serverId = (element["serverId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
        return DirectMessageCreated(ChannelId(channelId), serverId?.let(::ServerId))
    }

    private fun decodeChannelRefresh(
        element: JsonObject,
        scope: RealtimeRefreshScope,
        reason: String
    ): RealtimeRefreshRequired =
        RealtimeRefreshRequired(
            scope = scope,
            reason = reason,
            serverId = stringField(element, "serverId")?.let(::ServerId),
            channelId =
                stringField(element, "channelId")
                    ?.let(::ChannelId)
                    ?: stringField(element, "id")?.let(::ChannelId)
        )

    /**
     * `channel:updated` is `{ channel }` with the channel's row (slock channelRealtimeEvents.ts
     * publishChannelUpdate / emitJointProjectionUpdates: archive, unarchive, edits) or an id-only
     * `{ channelId }` (routes/channels.ts: joint disconnect, external relation). The row's `id`
     * names the channel and its `archivedAt` says whether it is archived, so an open page can
     * follow an archive without reloading. The conversion worker's rows also carry the channel's
     * conversion (ChannelConversionApi.kt), which the conversation's strip follows, and every row
     * the stored `announcementArtifactId`, which the announcement store compares with the one it
     * holds (SharedChannelAnnouncementStore.kt).
     */
    private fun decodeChannelUpdated(element: JsonObject): RealtimeRefreshRequired {
        val base = decodeChannelRefresh(element, RealtimeRefreshScope.Home, RealtimeSocketEvents.ChannelUpdated)
        val row = element["channel"] as? JsonObject ?: return base
        val archivedAt = row["archivedAt"]
        val channelName = stringField(row, "name")?.trim()?.takeIf { it.isNotEmpty() }
        val descriptionElement = row["description"]
        val descriptionPresent =
            "description" in row &&
                (descriptionElement is JsonNull || (descriptionElement is JsonPrimitive && descriptionElement.isString))
        val channelDescription =
            if (descriptionPresent) {
                (descriptionElement as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        val channelType = stringField(row, "type").normalizedNonDmChannelTypeOrNull()
        val channelGuestVisible = booleanField(row, "visitorVisible") ?: booleanField(row, "guestVisible")
        return base.copy(
            serverId = base.serverId ?: stringField(row, "serverId")?.let(::ServerId),
            channelId = base.channelId ?: stringField(row, "id")?.let(::ChannelId),
            channelArchived =
                when {
                    archivedAt == null -> null
                    archivedAt is JsonNull -> false
                    archivedAt is JsonPrimitive && archivedAt.isString -> archivedAt.content.isNotBlank()
                    else -> null
                },
            channelConversion = parseRaftChannelConversionRow(row),
            channelAnnouncement = parseRaftChannelRowAnnouncement(row),
            channelName = channelName,
            channelDescription = channelDescription,
            channelDescriptionPresent = descriptionPresent,
            channelType = channelType,
            channelGuestVisible = channelGuestVisible,
        )
    }

    /**
     * `channel:authority-updated` (`{ channelId, channelRole, authorityRevision }`, slock
     * `services/channelMembershipRoleOutbox.ts` / `channelRealtimeSync.ts` #17055): requires a
     * non-blank string `channelId` and a numeric `authorityRevision`; `channelRole` is optional.
     */
    private fun decodeChannelAuthorityUpdated(element: JsonObject): ChannelAuthorityUpdated? {
        val channelId =
            (element["channelId"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        val authorityRevision =
            (element["authorityRevision"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.longOrNull
                ?: return null
        val channelRole =
            (element["channelRole"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        return ChannelAuthorityUpdated(
            channelId = ChannelId(channelId),
            channelRole = channelRole,
            authorityRevision = authorityRevision,
        )
    }

    /**
     * `to-answer:changed` (botiverse/slock #17252 / #17261, `packages/shared/src/toAnswer.ts`):
     * `{ serverId, messageId, change: "opened" }` or
     * `{ serverId, messageId, change: "ended", state, byUserId?, byName? }`.
     * Matches web `parseToAnswerChanged`: malformed payloads are dropped cleanly.
     */
    private fun decodeToAnswerChanged(element: JsonObject): ToAnswerChanged? {
        val serverId =
            (element["serverId"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        val messageId =
            (element["messageId"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
        val changeWire =
            (element["change"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?: return null
        return when (ToAnswerChangeKind.fromWire(changeWire)) {
            ToAnswerChangeKind.Opened ->
                ToAnswerChanged(
                    serverId = ServerId(serverId),
                    messageId = MessageId(messageId),
                    change = ToAnswerChangeKind.Opened,
                )
            ToAnswerChangeKind.Ended -> {
                val state =
                    (element["state"] as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.content
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: return null
                val byUserId =
                    (element["byUserId"] as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.content
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                val byName =
                    (element["byName"] as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.content
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                ToAnswerChanged(
                    serverId = ServerId(serverId),
                    messageId = MessageId(messageId),
                    change = ToAnswerChangeKind.Ended,
                    state = state,
                    byUserId = byUserId,
                    byName = byName,
                )
            }
            null -> null
        }
    }

    private fun decodeServerMemberRefresh(element: JsonObject, reason: String): RealtimeRefreshRequired =
        RealtimeRefreshRequired(
            scope = RealtimeRefreshScope.ServerMembers,
            reason = reason,
            serverId = stringField(element, "serverId")?.let(::ServerId),
            memberId =
                stringField(element, "userId")
                    ?.let(::MemberId)
                    ?: stringField(element, "memberId")?.let(::MemberId)
        )

    /**
     * `reminder:fired` (`{ reminderId, ownerAgentId, ... }`), `reminder:canceled`
     * (`{ reminderId, ownerAgentId }`), and `reminder:scheduled` (`{ reminder: { reminderId,
     * ownerAgentId, ... } }`, slock `packages/server/src/apps/reminder/realtime.ts`): preserve both
     * `ownerAgentId` (`memberId`) and `reminderId` (`subjectId`) so an open agent profile reloads
     * quietly only when its own reminders change.
     */
    private fun decodeReminderRefresh(
        element: JsonObject,
        reason: String,
    ): RealtimeRefreshRequired {
        val nestedReminder = element["reminder"] as? JsonObject
        val ownerAgentId =
            stringField(element, "ownerAgentId")
                ?: nestedReminder?.let { stringField(it, "ownerAgentId") }
                ?: stringField(element, "agentId")
        val reminderId =
            stringField(element, "reminderId")
                ?: nestedReminder?.let { stringField(it, "reminderId") }
                ?: stringField(element, "id")
        return RealtimeRefreshRequired(
            scope = RealtimeRefreshScope.Reminders,
            reason = reason,
            serverId = stringField(element, "serverId")?.let(::ServerId),
            memberId = ownerAgentId?.let(::MemberId),
            subjectId = reminderId,
        )
    }

    private fun decodeSubjectRefresh(
        element: JsonObject,
        scope: RealtimeRefreshScope,
        reason: String
    ): RealtimeRefreshRequired =
        RealtimeRefreshRequired(
            scope = scope,
            reason = reason,
            serverId = stringField(element, "serverId")?.let(::ServerId),
            subjectId =
                stringField(element, "agentId")
                    ?: stringField(element, "machineId")
                    ?: stringField(element, "daemonId")
                    ?: stringField(element, "reminderId")
                    ?: stringField(element, "id")
        )

    private fun stringField(element: JsonObject, name: String): String? =
        (element[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun booleanField(element: JsonObject, name: String): Boolean? =
        (element[name] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    private fun decodeMessageWire(element: JsonObject): MessageWireDto? =
        decodeOrNull(MessageWireDto.serializer(), element)

    private fun <T> decodeOrNull(
        serializer: kotlinx.serialization.KSerializer<T>,
        element: JsonObject,
    ): T? = try {
        json.decodeFromJsonElement(serializer, element)
    } catch (_: SerializationException) {
        decodeFailureCount++
        null
    }

    @RaftCoreInternalApi companion object {
        @RaftCoreInternalApi val json: Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            explicitNulls = false
        }
    }
}

private fun Any?.toJsonElement(): JsonElement? = when (this) {
    null -> null
    is JsonElement -> this
    is Map<*, *> -> buildJsonObject {
        for ((key, value) in this@toJsonElement) {
            val name = key?.toString() ?: continue
            put(name, value.toJsonElement() ?: JsonPrimitive(null as String?))
        }
    }
    is List<*> -> buildJsonArray {
        for (v in this@toJsonElement) {
            add(v.toJsonElement() ?: JsonPrimitive(null as String?))
        }
    }
    is String -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    else -> JsonPrimitive(toString())
}

// ── Wire DTOs ────────────────────────────────────────────────────────────────
// Field names match the canonical server emit shapes. See class-level docstring.

@Serializable
private data class MessageWireDto(
    val id: String,
    val seq: Long? = null,
    val channelId: String? = null,
    val senderType: String? = null,
    val senderId: String? = null,
    val messageType: String? = null,
    val content: String = "",
    val randomId: String? = null,
    val threadId: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    val senderName: String? = null,
    val senderDescription: String? = null,
    val senderMembershipStatus: String? = null,
    val attachments: List<AttachmentWireDto> = emptyList(),
    val reactions: List<MessageReactionWireDto>? = null,
    val actionMetadata: WireActionCardMetadata? = null,
    val commentRef: CommentRefWireDto? = null,
    val forwardBundle: WireForwardMessageBundle? = null,
    val conversationContext: ConversationContextWireDto? = null,
    /** Slack-bridge external sender attribution (present iff senderType=external_projection). */
    @Serializable(with = LenientWireExternalAuthorSerializer::class)
    val externalAuthor: WireExternalAuthor? = null,
    /** `MessageMention[]` (web `messageStore.ts`); null/absent on producers that omit it. */
    val mentions: List<MessageMentionWireDto>? = null,
    /** Slack-bridge external mention spans (`ExternalMentionSpan[]`, slock #17299), read leniently. */
    val externalMentionSpans: JsonElement? = null,
    /** Viewer-scoped resolved quotes when present (room broadcasts omit them). */
    val resolvedQuotes: JsonElement? = null,
    /** Viewer-scoped quote statuses when present (room broadcasts omit them; slock #18101). */
    val quoteStatuses: JsonElement? = null,
    /** RFC 077 `DelegatedByLabel | null` (`messageRealtimeProducerRegistry.ts` lists `delegatedBy`). */
    val delegatedBy: WireDelegatedBy? = null,
    /** RFC 077 PR 2b: set when the owner retracted the message; `content` is then the placeholder. */
    val deletedAt: String? = null,
    /**
     * Message edit & delete (slock #17863, `message_edit_delete_v0`): `message:new` /
     * `message:updated` carry `deletedBy`, `editedAt` and `mutableUntil`
     * (messageRealtimeProducerRegistry.ts); only the `message:updated` echo of an edit or delete
     * carries `bodyRevision`, as a decimal string (a JSON number is read leniently; compared as a
     * number by [build.raft.app.data.parseMessageBodyRevision]). All optional; an edit never starts from these (it calls
     * `GET /api/messages/:id/edit`). Absent on older servers.
     */
    val deletedBy: String? = null,
    val editedAt: String? = null,
    val bodyRevision: JsonElement? = null,
    val mutableUntil: String? = null,
    /** Delete for me (slock #18123): placeholder for a hidden thread root that keeps its replies. */
    val hiddenForMe: Boolean = false,
    /** Server-authored Codex Realtime voice call UUID (`messages.voice_call_id`, `#wg-live:#80`). */
    val voiceCallId: String? = null,
    val replyCount: Int = 0,
    /** Notifications noise cut step 1a (slock #16667): `false` for history-only / skip notices; absent on older servers. */
    val countsUnread: Boolean? = null,
    /** Notifications noise cut step 2c (slock #16828): `true` for task lifecycle lines quiet for people; absent on older servers. */
    val quietForPeople: Boolean? = null,
    /** System-message subtype (`worker.ended`, etc.); null for chat or untyped system notices. */
    val systemSubtype: String? = null,
)

/**
 * `message:hidden` (slock #18123, `hideMessageForUser`): emitted to `user:<id>` with
 * `{ messageId, channelId, hidden: true, hiddenForMe?: true }`.
 */
@Serializable
private data class MessageHiddenWireDto(
    val messageId: String = "",
    val channelId: String = "",
    val hidden: Boolean = false,
    val hiddenForMe: Boolean = false,
)

private fun MessageHiddenWireDto.toDomain(): MessageHidden? {
    if (!hidden) return null
    val cleanMessageId = messageId.trim().takeIf(String::isNotEmpty) ?: return null
    val cleanChannelId = channelId.trim().takeIf(String::isNotEmpty) ?: return null
    return MessageHidden(
        messageId = MessageId(cleanMessageId),
        channelId = ChannelId(cleanChannelId),
        hiddenForMe = hiddenForMe,
    )
}

/** One `mentions[]` entry: `{ type: "user" | "agent" | "external"; id; name; displayName? }`. */
@Serializable
private data class MessageMentionWireDto(
    val type: String = "",
    val id: String = "",
    val name: String = "",
)

/**
 * Optional conversation identity on `message:*` emits (server task #86 /
 * mobile task #425). `channelType` carries `channels.type` verbatim
 * (channel|private|joint|dm|thread); the parent fields are set only for
 * thread messages. Absent on servers that pre-date the field.
 */
@Serializable
@RaftCoreInternalApi data class ConversationContextWireDto(
    val channelType: String? = null,
    val parentMessageId: String? = null,
    val parentChannelId: String? = null,
    val parentChannelType: String? = null,
    // task v2 conversations only (slock messageService.ts `buildFrontendConversationContext`)
    val taskId: String? = null,
    // slock#19646: under a private channel or a DM only, the conversation's server
    val serverId: String? = null,
)

@Serializable
private data class MessageReactionWireDto(
    val emoji: String,
    val count: Int = 0,
    val reactorIds: List<String> = emptyList(),
    val reactorNames: List<String> = emptyList(),
)

@Serializable
private data class AttachmentWireDto(
    val id: String,
    val filename: String,
    val mimeType: String,
    val sizeBytes: Long? = null,
    val thumbnailUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val commentCount: Int = 0,
    val rasterPreviewUrl: String? = null,
    val hasThumbnail: Boolean? = null,
    val videoEncoding: String? = null,
)

@Serializable
private data class CommentHostSourceWireDto(
    val type: String = "",
    val routeKind: String = "",
    val channelId: String = "",
    val parentMessageId: String? = null,
    val threadChannelId: String? = null,
    val rootThreadChannelId: String? = null,
)

@Serializable
private data class CommentRefWireDto(
    val attachmentId: String = "",
    val filename: String = "",
    val hostMessageId: String? = null,
    val hostSource: CommentHostSourceWireDto? = null,
    val anchorLabel: String? = null,
)

@Serializable
private data class ThreadFollowersUpdatedDto(val threadChannelId: String)

/**
 * `thread:reply_updated`: the edited reply as the enriched message payload (slock
 * `emitExternalLinkedMessageUpdateToFrontend`, `projectRichMessageSocketPayload`) with its
 * `conversationContext` (`FrontendConversationContext`). Only the fields the parent's inline
 * replies need are read.
 */
@Serializable
private data class ThreadReplyUpdatedDto(
    val id: String = "",
    val channelId: String = "",
    val seq: Long? = null,
    val content: String? = null,
    val updatedAt: String? = null,
    val conversationContext: ThreadReplyConversationContextDto? = null,
    /** The message's attachments, when the payload carries the list (counted for the inline row's label). */
    val attachments: JsonElement? = null,
)

@Serializable
private data class ThreadReplyConversationContextDto(
    val channelType: String = "",
    val parentMessageId: String? = null,
    val parentChannelId: String? = null,
    val parentChannelType: String? = null,
)

private fun ThreadReplyUpdatedDto.toDomain(): ThreadReplyUpdated? {
    val context = conversationContext ?: return null
    if (context.channelType != "thread") return null
    return ThreadReplyUpdated(
        parentMessageId = MessageId(context.parentMessageId?.takeIf { it.isNotBlank() } ?: return null),
        parentChannelId = ChannelId(context.parentChannelId?.takeIf { it.isNotBlank() } ?: return null),
        parentChannelType = context.parentChannelType?.takeIf { it.isNotBlank() } ?: return null,
        threadChannelId = ChannelId(channelId.takeIf { it.isNotBlank() } ?: return null),
        messageId = MessageId(id.takeIf { it.isNotBlank() } ?: return null),
        seq = seq?.takeIf { it > 0L } ?: return null,
        content = content ?: return null,
        updatedAt = updatedAt?.takeIf { it.isNotBlank() } ?: return null,
        attachmentCount = (attachments as? JsonArray)?.size,
    )
}

@Serializable
private data class ThreadUpdatedDto(
    val parentMessageId: String,
    val threadChannelId: String? = null,
    val channelId: String? = null,
    val threadId: String? = null,
    val replyCount: Int = 0,
    val lastReplyAt: String? = null,
    val participantIds: List<String> = emptyList(),
    val unreadCount: Int? = null,
    val firstUnreadMessageId: String? = null,
    val latestReply: ThreadLatestReplyDto? = null,
    val syncCoreReplyWindow: ThreadRepliesSyncWindowEnvelopeDto? = null,
)

@Serializable
private data class ThreadRepliesSyncWindowEnvelopeDto(
    val producer: String = "",
    val discussion: ThreadRepliesDiscussionDto? = null,
    val window: ThreadRepliesSyncWindowDto? = null,
)

@Serializable
private data class ThreadRepliesDiscussionDto(
    val root: ThreadRepliesRootDto? = null,
    val relation: ThreadRepliesRelationDto? = null,
    val parentScopeKey: ThreadRepliesParentScopeDto? = null,
    val backing: String = "",
)

@Serializable
private data class ThreadRepliesRootDto(
    val kind: String = "",
    val serverId: String = "",
    val id: String = "",
)

@Serializable
private data class ThreadRepliesRelationDto(val kind: String = "")

@Serializable
private data class ThreadRepliesParentScopeDto(
    val serverId: String = "",
    val scopeKind: String = "",
    val scopeId: String = "",
)

@Serializable
private data class ThreadRepliesSyncWindowDto(
    val kind: String = "",
    val scopeCursor: String? = null,
    val epoch: String? = null,
)

@Serializable
private data class ThreadLatestReplyDto(
    val id: String = "",
    val seq: Long? = null,
    val content: String = "",
    val senderId: String = "",
    val senderType: String = "user",
    val senderName: String = "",
    val senderDisplayName: String? = null,
    val senderAvatarUrl: String? = null,
    val createdAt: String = "",
    val updatedAt: String? = null,
    val messageType: String? = null,
    /** The reply is the enriched message payload, so it carries `mentions` like `message:new`. */
    val mentions: List<MessageMentionWireDto>? = null,
    val conversationContext: ConversationContextWireDto? = null,
    val delegatedBy: WireDelegatedBy? = null,
    val deletedAt: String? = null,
    val countsUnread: Boolean? = null,
    val quietForPeople: Boolean? = null,
    /** botiverse/slock #17700: the reply's visible attachments; older servers send only [attachments]. */
    val attachmentCount: Int? = null,
    val attachments: JsonElement? = null,
    /** botiverse/slock #18192: authoritative body revision (decimal bigint string or number). */
    val bodyRevision: JsonElement? = null,
)

@Serializable
private data class TaskInfoWireDto(
    val id: String,
    val revision: Long? = null,
    val messageId: String? = null,
    val channelId: String? = null,
    val channelName: String? = null,
    val channelType: String? = null,
    val taskNumber: Int? = null,
    val title: String,
    val status: String? = null,
    val createdByType: String? = null,
    val createdById: String? = null,
    val createdByName: String? = null,
    val claimedByType: String? = null,
    val claimedById: String? = null,
    val claimedByName: String? = null,
    val claimedAt: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    // The same projection's last activity (`activityAt` = lastActivityAt ?? updatedAt), so a
    // realtime fold places the row where the Tasks page's server sort does, as an HTTP read does.
    val lastActivityAt: String? = null,
    val activityAt: String? = null,
    // When it was done (set only while done), what the Tasks page's `completed_since` bound reads.
    val completedAt: String? = null,
    // slock `taskService.ts` task projection (`task:updated` carries the full projected DTO,
    // `projectTaskCreated` the same v2 fields): without them a realtime fold turned a v2 task back
    // into a pre-v2 one (its id as a message id, no conversation, no reply count).
    val description: String? = null,
    val readOnlyReason: String? = null,
    val hostMessageId: String? = null,
    // slock `projectTaskCreated` / the `task:updated` task DTO: the message the task hangs under
    // (default: the field is missing; an explicit null decodes as null).
    val sourceMessageId: String? = TaskSourceMessageIdAbsent,
    val sourceRecorded: Boolean? = null,
    val conversationChannelId: String? = null,
    val conversationAnchored: Boolean? = null,
    val conversationReplyCount: Int? = null,
    val isLegacy: Boolean? = null,
    val after: List<TaskAfterRefWireDto>? = null,
    val before: List<TaskAfterRefWireDto>? = null,
    val beforeCount: Int? = null,
)

@Serializable
private data class TaskCreatedDto(
    val channelId: String? = null,
    val tasks: List<TaskInfoWireDto> = emptyList(),
)

@Serializable
private data class TaskUpdatedDto(
    val channelId: String? = null,
    val task: TaskInfoWireDto,
)

@Serializable
private data class TaskDeletedDto(
    val channelId: String? = null,
    val taskId: String,
    val conversationChannelId: String? = null,
)

@Serializable
private data class AgentSeenDto(
    val agentId: String,
    val lastSeenAt: String,
)

/** Shared `AgentActivityStatePayload` (botiverse/slock 968d102d `agentActivitySubscriptions.ts`, #16333, #16819, #16868). */
@Serializable
private data class AgentActivityStateDto(
    val agentId: String,
    val state: String,
    val activity: String? = null,
    val serverSeq: Long,
    /** Shared `DeliveryHoldActivityDiagnostic`, carried on coarse state too (botiverse/slock #16333). */
    val deliveryHold: JsonElement? = null,
    /** Positive count of running Workers on its current Computer (joint peer: 1 or absent, #16819). */
    val runningWorkers: JsonElement? = null,
    /** Live service tier reported by the session (e.g. `default`, `priority`, `fast`, `flex`, #16868). */
    val serviceTier: JsonElement? = null,
    /** Live applied reasoning effort reported by the session (e.g. `medium`, `high`, #18001). */
    val appliedReasoningEffort: JsonElement? = null,
)

@Serializable
private data class AgentActivitySubscribedDto(
    val agentIds: List<String> = emptyList(),
)

@Serializable
private data class AgentActivityDto(
    val agentId: String,
    val activity: String? = null,
    val activityKind: String? = null,
    val detail: String? = null,
    val detailKind: String? = null,
    val entries: List<JsonObject> = emptyList(),
    val timestamp: JsonElement? = null,
    val serverSeq: Long? = null,
    /** Shared `WakeCrashLoopActivityDiagnostic`, sent with detailKind `wake_crash_loop_blocked`. */
    val wakeCrashLoop: WakeCrashLoopDto? = null,
    /** Shared `SpawnFailureActivityDiagnostic`, sent with detailKind `runtime_unavailable`. */
    val spawnFailure: SpawnFailureDto? = null,
    /** Shared `ToolStuckActivityDiagnostic`, on every frame while the agent is stuck on a tool call. */
    val toolStuck: ToolStuckDto? = null,
    /** Shared `AgentLiveWaitSnapshot` (botiverse/slock #19834): parsed via [parseAgentLiveWait]. */
    val liveWait: JsonElement? = null,
    /** Shared `CredentialHoldActivityDiagnostic`, sent with detailKind `idle` (botiverse/slock #13276). */
    val credentialHold: CredentialHoldDto? = null,
    /** Shared `RaftCredentialHoldActivityDiagnostic`, sent with detailKind `idle` (botiverse/slock #18895). */
    val raftCredentialHold: JsonElement? = null,
    /** Shared `DeliveryHoldActivityDiagnostic`, on every frame while deliveries are held (botiverse/slock #16333). */
    val deliveryHold: JsonElement? = null,
    /** Positive count of running Workers on its current Computer (joint peer: 1 or absent, #16819). */
    val runningWorkers: JsonElement? = null,
    /** Live service tier reported by the session (e.g. `default`, `priority`, `fast`, `flex`, #16868). */
    val serviceTier: JsonElement? = null,
    /** Live applied reasoning effort reported by the session (e.g. `medium`, `high`, #18001). */
    val appliedReasoningEffort: JsonElement? = null,
    /** #wg-rbac:#57 (server #13949): the runtime error's code on an error frame, for every viewer. */
    val errorCode: String? = null,
    /** Daemon heartbeat keepalive frame (`slock#19525` `runningTurnReader`): never signals a new turn. */
    val isHeartbeat: Boolean? = null,
    /** Initial/refresh replay frame (`slock#19525` `runningTurnReader`): never signals a new turn. */
    val isRefreshOnly: Boolean? = null,
)

/**
 * Shared `CredentialHoldActivityDiagnostic` (botiverse/slock #13276 packages/shared/src/index.ts):
 * the typed reason an idle frame showing the daemon's held notice carries. The server passes only a
 * known reason through (`normalizeCredentialHoldActivityDiagnostic`).
 */
@Serializable
@RaftCoreInternalApi data class CredentialHoldDto(
    val reason: String? = null,
)

/**
 * The hold reason of an `idle` status (web `activityTypedCarriers`); null for any other kind, and
 * for a reason this app does not know (a newer daemon's: the plain status, as before the carrier).
 */
@RaftCoreInternalApi fun CredentialHoldDto?.toAgentCredentialHold(detailKind: String?): AgentCredentialHoldReason? {
    if (this == null || detailKind?.trim() != AgentActivityDetailKindIdle) return null
    return AgentCredentialHoldReason.fromWireValue(reason)
}

/** Shared `ToolStuckActivityDiagnostic` (botiverse/slock packages/shared/src/index.ts, #10409). */
@Serializable
@RaftCoreInternalApi data class ToolStuckDto(
    val toolName: String? = null,
    val toolDetailKind: String? = null,
    val startedAtMs: Long? = null,
    val quietSinceMs: Long? = null,
    val thresholdMs: Long? = null,
    val queuedMessages: Int? = null,
    /** Only ever sent as true (slock #19639): the runtime does not report what a running call prints. */
    val outputUnreported: Boolean? = null,
)

/** The stuck report, or null without a tool name or quiet start (not shown then). */
@RaftCoreInternalApi fun ToolStuckDto?.toAgentToolStuck(
    frameServerMillis: Long? = null,
    receivedAtMs: Long = 0L,
): AgentToolStuck? {
    if (this == null) return null
    val tool = toolName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val quietSince = quietSinceMs ?: startedAtMs ?: return null
    return AgentToolStuck(
        toolName = tool,
        toolDetailKind = toolDetailKind?.trim()?.takeIf { it.isNotEmpty() },
        startedAtMs = startedAtMs ?: quietSince,
        quietSinceMs = quietSince,
        thresholdMs = (thresholdMs ?: 0L).coerceAtLeast(0L),
        queuedMessages = (queuedMessages ?: 0).coerceAtLeast(0),
        quietMillisAtFrame = frameServerMillis?.let { (it - quietSince).coerceAtLeast(0L) },
        receivedAtMs = receivedAtMs,
        outputUnreported = outputUnreported == true,
    )
}

/**
 * The fields of shared `WakeCrashLoopActivityDiagnostic` the client shows (botiverse/slock
 * 24873fd5be37 packages/shared/src/index.ts; `lastExitReason` from #10860, absent on older servers).
 */
/** The fields of shared `SpawnFailureActivityDiagnostic` the client shows (botiverse/slock task #1123, #1242, #13460). */
@Serializable
@RaftCoreInternalApi data class SpawnFailureDto(
    val reason: String? = null,
    val lookupReason: String? = null,
    /** The agent's model the start failed on (`model_not_found`, `model_unsupported`). */
    val model: String? = null,
    /** The server paused automatic restarts after this failure. */
    val autoRestartPaused: Boolean? = null,
    /**
     * Server-written epoch ms of the next automatic try, only while a pause that retries by itself
     * is in effect (botiverse/slock #13460, filled by #13486). Read as a number so a fractional
     * value never fails the whole frame.
     */
    val pauseRetryAtMs: Double? = null,
)

/** The start-failure carrier of a `runtime_unavailable` status (web agentStore); null for any other kind or without a reason. */
@RaftCoreInternalApi fun SpawnFailureDto?.toAgentSpawnFailure(detailKind: String?): AgentSpawnFailure? {
    if (this == null || detailKind?.trim() != AgentActivityDetailKindRuntimeUnavailable) return null
    val failureReason = reason?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return AgentSpawnFailure(
        reason = failureReason,
        lookupReason = lookupReason?.trim()?.takeIf { it.isNotEmpty() },
        model = model?.trim()?.takeIf { it.isNotEmpty() },
        autoRestartPaused = autoRestartPaused == true,
        pauseRetryAtMs = pauseRetryAtMs?.takeIf { it.isFinite() && it > 0.0 }?.toLong(),
    )
}

@Serializable
@RaftCoreInternalApi data class WakeCrashLoopDto(
    val earlyExitCount: Int? = null,
    val lastExitReason: String? = null,
)

/** The pause carrier of a `wake_crash_loop_blocked` status; null for any other kind or without a count. */
@RaftCoreInternalApi fun WakeCrashLoopDto?.toAgentWakeCrashLoop(detailKind: String?): AgentWakeCrashLoop? {
    if (this == null || detailKind?.trim() != AgentActivityDetailKindWakeCrashLoopBlocked) return null
    val count = earlyExitCount?.takeIf { it > 0 } ?: return null
    return AgentWakeCrashLoop(earlyExitCount = count, lastExitReason = lastExitReason?.trim()?.takeIf { it.isNotEmpty() })
}

@Serializable
private data class ServerMembershipRemovedDto(
    val serverId: String,
)

@Serializable
private data class ServerDeletedDto(
    val serverId: String,
)

/**
 * `computer:restart:done` as the server relays it: the Computer's frame (`type`, `requestId`, `ok`,
 * `error?`; packages/shared/src/index.ts) with `machineId` added (services/agentOrchestrator.ts).
 */
@Serializable
private data class ComputerRestartDoneDto(
    val machineId: String? = null,
    val requestId: String? = null,
    val ok: Boolean = false,
    val error: String? = null,
) {
    fun toDomain(): ComputerRestartDone? {
        val machine = machineId?.takeIf { it.isNotBlank() } ?: return null
        val request = requestId?.takeIf { it.isNotBlank() } ?: return null
        return ComputerRestartDone(machineId = machine, requestId = request, ok = ok, error = error?.takeIf { it.isNotBlank() })
    }
}

/** The routing fields every runtime login push carries (web `loginPushHeader`), checked; null when any is off. */
private class RuntimeAuthLoginHeader(val serverId: String, val machineId: String, val runtime: String, val loginId: String)

private fun JsonObject.runtimeAuthLoginHeader(): RuntimeAuthLoginHeader? {
    fun text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val serverId = text("serverId") ?: return null
    val machineId = text("machineId") ?: return null
    val runtime = text("runtime")?.takeIf { RuntimeAuthRuntime.fromWire(it) != null } ?: return null
    val loginId = text("loginId")?.takeIf(::isRuntimeAuthLoginId) ?: return null
    return RuntimeAuthLoginHeader(serverId, machineId, runtime, loginId)
}

/**
 * Fail-open parser for `activity:changed` (botiverse/slock `#17040`
 * `packages/shared/src/activityObjectsContract.ts` `ActivityChangedEvent`):
 * `{ serverId, source, cause?, object?: { objectKind, objectId }, requestId? }`.
 * Malformed optional fields degrade to `null` without dropping the frame.
 */
private fun JsonObject.parseActivityChangedOrNull(): ActivityChanged? {
    fun strictString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    val serverId = strictString("serverId") ?: return null
    val source = strictString("source") ?: "object"
    val cause = strictString("cause")
    val objectRef =
        (this["object"] as? JsonObject)?.let { obj ->
            val objectKind =
                (obj["objectKind"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            val objectId =
                (obj["objectId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            if (objectKind != null && objectId != null) {
                build.raft.app.model.ActivityChangedObjectRef(objectKind = objectKind, objectId = objectId)
            } else {
                null
            }
        }
    val requestId = strictString("requestId")
    return ActivityChanged(
        serverId = ServerId(serverId),
        source = source,
        cause = cause,
        objectRef = objectRef,
        requestId = requestId,
    )
}

/**
 * Strict parser for `activity_done:updated` (botiverse/slock #16816
 * `packages/shared/src/activityDoneEvent.ts`, web `packages/web/src/store/inboxDoneEvent.ts`
 * `parseDoneEvent`):
 * - `serverId`, `rowId`: non-blank strings
 * - `rowKind`: one of `channel | dm | thread | task | object`
 * - `objectKind`: required non-blank string when `rowKind == "object"`, ignored otherwise
 * - `done`: strict JSON boolean
 * - `position`: JSON `null` or canonical positive decimal string (`^[1-9][0-9]*$`); must be `null` when `done == false`
 */
private fun JsonObject.parseActivityDoneUpdatedOrNull(): ActivityDoneUpdated? {
    fun strictString(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    val serverId = strictString("serverId")?.takeIf { it.isNotBlank() } ?: return null
    val rowId = strictString("rowId")?.takeIf { it.isNotBlank() } ?: return null
    val rowKind = strictString("rowKind")?.let(ActivityDoneRowKind::fromWire) ?: return null
    val donePrimitive = (this["done"] as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
    val done =
        when (donePrimitive.content) {
            "true" -> true
            "false" -> false
            else -> return null
        }
    val positionElement = this["position"] ?: return null
    val position: String? =
        when {
            positionElement is JsonNull -> null
            positionElement is JsonPrimitive && positionElement.isString && isCanonicalPositiveActivitySeq(positionElement.content) ->
                positionElement.content
            else -> return null
        }
    if (!done && position != null) return null
    val objectKind =
        if (rowKind == ActivityDoneRowKind.Object) {
            strictString("objectKind")?.takeIf { it.isNotBlank() } ?: return null
        } else {
            null
        }
    return ActivityDoneUpdated(
        serverId = ServerId(serverId),
        rowKind = rowKind,
        rowId = rowId,
        objectKind = objectKind,
        done = done,
        position = position,
    )
}

/**
 * Strict parser for `rail_places:updated` (botiverse/slock #16682 + #16773 `routes/servers.ts`
 * `emitRailPlacesUpdated`): `{ serverId, places, desktopPlaces?, placesVersion }`. Prefers
 * `desktopPlaces` (Chat and Activity in their stored spots) and falls back to `places` with
 * kept places prepended for older servers.
 */
private fun JsonObject.parseRailPlacesUpdatedOrNull(): build.raft.app.model.RailPlacesUpdated? {
    val serverId =
        (this["serverId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            ?: return null
    val places = build.raft.app.data.parseRaftRailPlacesList(this) ?: return null
    val versionPrimitive = (this["placesVersion"] as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
    val placesVersion =
        versionPrimitive.intOrNull?.takeIf { it >= 0 && versionPrimitive.content == it.toString() }
            ?: return null
    return build.raft.app.model.RailPlacesUpdated(
        serverId = ServerId(serverId),
        places = places,
        placesVersion = placesVersion,
    )
}

/**
 * Strict parser for `mobile_places:updated` (botiverse/slock #16964 + #17449 + #17482
 * `routes/servers.ts` `emitMobilePlacesUpdated`): `{ serverId, mobilePlaces, mobilePlacesVersion, mobileBarCount? }`.
 * Optional `mobileBarCount` accepts any whole positive integer `>= 1` (clamped to `50`), treating
 * absent/null/invalid values safely as null.
 */
private fun JsonObject.parseMobilePlacesUpdatedOrNull(): build.raft.app.model.MobilePlacesUpdated? {
    val serverId =
        (this["serverId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            ?: return null
    val placesArray = this["mobilePlaces"] as? JsonArray ?: return null
    val versionPrimitive = (this["mobilePlacesVersion"] as? JsonPrimitive)?.takeIf { !it.isString } ?: return null
    val mobilePlacesVersion =
        versionPrimitive.intOrNull?.takeIf { it >= 0 && versionPrimitive.content == it.toString() }
            ?: return null
    val barCountElement = this["mobileBarCount"]
    val parsedBarCount = build.raft.app.data.parseRaftMobileBarCountOrNull(barCountElement)
    return build.raft.app.model.MobilePlacesUpdated(
        serverId = ServerId(serverId),
        mobilePlaces = build.raft.app.data.parseRaftMobilePlacesArray(placesArray),
        mobilePlacesVersion = mobilePlacesVersion,
        mobileBarCount = parsedBarCount,
        serverSupportsMobileBarCount = build.raft.app.data.hasRaftMobileBarCountField(barCountElement),
    )
}

/**
 * Strict parser for `rail_places:apps_changed` (botiverse/slock #17449 `listChangedEvents.ts`):
 * `{ serverId }` only (non-blank string required).
 */
private fun JsonObject.parseRailPlacesAppsChangedOrNull(): build.raft.app.model.RailPlacesAppsChanged? {
    val serverId =
        (this["serverId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
            ?: return null
    return build.raft.app.model.RailPlacesAppsChanged(ServerId(serverId))
}

/** slock `packages/shared/src/listChangedEvents.ts` `ListChangedEvent`: `{ serverId }` only. */
@Serializable
private data class ServerListChangedDto(
    val serverId: String,
)

/** slock `packages/shared/src/featuresChanged.ts` `ServerFeaturesChangedEvent`: `{ serverId, keys }`. */
@Serializable
private data class ServerFeaturesChangedDto(
    val serverId: String,
    val keys: List<String> = emptyList(),
)

/**
 * `appearance:updated` `{ serverId, theme, themeDecor }` (botiverse/slock@aed2ba714
 * routes/servers.ts:2012, spreading services/serverService.ts `MemberAppearance`).
 */
@Serializable
private data class ServerAppearanceUpdatedDto(
    val serverId: String,
    val theme: String? = null,
    val themeDecor: Boolean? = null,
)

/** `user:profile-updated` (botiverse/slock d311e6f0f9 `userProfileUpdatedEventSchema`, a strict object). */
@Serializable
private data class UserProfileUpdatedDto(
    val serverId: String,
    val userId: String,
    val name: String,
    val displayName: String? = null,
    val avatarUrl: String? = null,
    // Optional: Gravatar is being retired (#triage:#238); a missing field must not drop the whole event.
    val gravatarHash: String = "",
) {
    fun toDomain(): UserProfileUpdated? {
        val server = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val user = userId.trim().takeIf { it.isNotEmpty() } ?: return null
        return UserProfileUpdated(
            serverId = ServerId(server),
            userId = MemberId(user),
            name = name,
            displayName = displayName,
            avatarUrl = avatarUrl,
            gravatarHash = gravatarHash,
        )
    }
}

/** `product_feedback:unread` (botiverse/slock f0f773995 `ProductFeedbackUnreadEvent`): the web app's total. */
@Serializable
private data class ProductFeedbackUnreadDto(
    val userId: String,
    val unreadTotal: Int,
) {
    fun toDomain(): ProductFeedbackUnreadUpdated? {
        val user = userId.trim().takeIf { it.isNotEmpty() } ?: return null
        if (unreadTotal < 0) return null
        return ProductFeedbackUnreadUpdated(ProductFeedbackUnreadUpdated.WebSource, user, unreadTotal)
    }
}

/** `link_card.operation_changed` (slock shared `LinkCardOperationChangedEvent`): snake_case on the wire. */
@Serializable
private data class LinkCardOperationChangedDto(
    @SerialName("operation_id") val operationId: String,
    @SerialName("receipt_revision") val receiptRevision: Long,
) {
    fun toDomain(): LinkCardOperationChanged? {
        val id = operationId.trim().takeIf { it.isNotEmpty() } ?: return null
        if (receiptRevision < 0) return null
        return LinkCardOperationChanged(id, receiptRevision)
    }
}

/**
 * `link_card.changed` (slock shared `LinkCardChangedEvent`): snake_case on the wire. Read as the web
 * reads it (`linkCardChangedRereads.ts` `eventSchema`): `app` of 1-200 characters and a digest of 64
 * lowercase hex characters, anything else is no event.
 */
@Serializable
private data class LinkCardChangedDto(
    val app: String,
    @SerialName("object_key_sha256") val objectKeySha256: String,
) {
    fun toDomain(): LinkCardChanged? {
        if (app.length !in 1..200 || !isAppLinkObjectKeySha256(objectKeySha256)) return null
        return LinkCardChanged(app, objectKeySha256)
    }
}

/** `message_display_prefs:updated` (slock `emitMessageDisplayPrefsUpdated`). */
@Serializable
private data class MessageDisplayPrefsUpdatedDto(
    val serverId: String,
    val scopeId: String,
    val prefs: MessageDisplayPrefsWireDto,
    val prefsVersion: Long? = null,
) {
    fun toDomain(): MessageDisplayPrefsChanged? {
        val server = serverId.trim().takeIf { it.isNotEmpty() } ?: return null
        val scope = scopeId.trim().takeIf { it.isNotEmpty() } ?: return null
        // Web `normalizeMessageDisplayPrefs`: anything but `true` is off; a bad version is dropped.
        return MessageDisplayPrefsChanged(ServerId(server), scope, prefs.collapseLongMessages == true, prefsVersion?.takeIf { it >= 0 })
    }
}

@Serializable
private data class MessageDisplayPrefsWireDto(val collapseLongMessages: Boolean? = null)

/** `agent:workers:changed` (slock `workersSnapshot.ts` `AgentWorkersChangedEvent`). */
@Serializable
private data class AgentWorkersChangedDto(
    val agentId: String? = null,
    val digest: String? = null,
    val receivedAt: String? = null,
) {
    fun toDomain(): AgentWorkersChanged? {
        val cleanAgentId = agentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanDigest = digest?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanReceivedAt = receivedAt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return AgentWorkersChanged(
            agentId = MemberId(cleanAgentId),
            digest = cleanDigest,
            receivedAt = cleanReceivedAt,
        )
    }
}

/** `agent:migration-updated` (slock#19915/#19917, `agentMigrationUpdatedPayloadSchema`). */
@Serializable
private data class AgentMigrationUpdatedDto(
    val agentId: String? = null,
    val migrationRef: String? = null,
    val revision: Int? = null,
    val state: String? = null,
) {
    fun toDomain(): AgentMigrationUpdated? {
        val cleanAgentId = agentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanRef = migrationRef?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanRevision = revision?.takeIf { it > 0 } ?: return null
        val cleanState = state?.trim()?.takeIf { isKnownAgentMigrationState(it) } ?: return null
        return AgentMigrationUpdated(
            agentId = MemberId(cleanAgentId),
            migrationRef = cleanRef,
            revision = cleanRevision,
            state = cleanState,
        )
    }
}

/** `actor:updated` (slock `actorUpdatedEventSchema`). Like web, only an agent is applied. */
@Serializable
private data class ActorUpdatedDto(
    val kind: String,
    val id: String,
    val homeServerId: String,
    val name: String,
    val displayName: String? = null,
    val avatarUrl: String? = null,
) {
    fun toDomain(): ActorUpdated? {
        if (kind != "agent") return null
        val cleanId = id.trim().takeIf { it.isNotEmpty() } ?: return null
        val home = homeServerId.trim().takeIf { it.isNotEmpty() } ?: return null
        return ActorUpdated(MemberKind.Agent, cleanId, home, name, displayName, avatarUrl?.takeIf { it.isNotBlank() })
    }
}

/**
 * `actor:invalidated` (slock #18482 `actorInvalidatedEventSchema`): leniently parses
 * `{ actors: [{ kind, id }] }`, dropping malformed entries and returning null if none remain.
 */
private fun JsonElement.parseActorInvalidatedOrNull(): ActorInvalidated? {
    val obj = this as? JsonObject ?: return null
    val actors = obj["actors"] as? JsonArray ?: return null
    val refs =
        actors.mapNotNull { item ->
            val entry = item as? JsonObject ?: return@mapNotNull null
            val kind =
                when ((entry["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()) {
                    "agent" -> MemberKind.Agent
                    "human" -> MemberKind.Human
                    else -> return@mapNotNull null
                }
            val id =
                (entry["id"] as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
            ActorInvalidatedRef(kind = kind, id = id)
        }
    return refs.takeIf { it.isNotEmpty() }?.let(::ActorInvalidated)
}

/** `product_feedback:app_unread` (botiverse/slock f0f773995 `ProductFeedbackAppUnreadEvent`): a mobile app's total. */
@Serializable
private data class ProductFeedbackAppUnreadDto(
    val source: String,
    val unreadTotal: Int,
) {
    fun toDomain(): ProductFeedbackUnreadUpdated? {
        val app = source.trim().takeIf { it.isNotEmpty() && it != ProductFeedbackUnreadUpdated.WebSource } ?: return null
        if (unreadTotal < 0) return null
        return ProductFeedbackUnreadUpdated(app, userId = null, unreadTotal = unreadTotal)
    }
}

/**
 * `feedback_report:session_record` (botiverse/slock `FeedbackReportSessionRecordEvent`):
 * `{ feedbackReportId, sessionRecord: "attached" | "not_attached" }`. Another answer is no answer
 * (web `sessionRecordAnswerFor`), logged and dropped.
 */
@Serializable
private data class FeedbackReportSessionRecordDto(
    val feedbackReportId: String,
    val sessionRecord: String,
) {
    fun toDomain(): FeedbackReportSessionRecord? {
        val reportId = feedbackReportId.trim().takeIf { it.isNotEmpty() } ?: return null
        val attached =
            when (sessionRecord) {
                "attached" -> true
                "not_attached" -> false
                else -> {
                    reportUnknownTypeDropped("feedback_report_session_record", "sessionRecord", sessionRecord)
                    return null
                }
            }
        return FeedbackReportSessionRecord(reportId, attached)
    }
}

@Serializable
private data class ServerPlanUpdatedDto(
    val serverId: String,
    val plan: String,
)

@Serializable
private data class SyncResumeResponseDto(
    val messages: List<MessageWireDto> = emptyList(),
    val currentSeq: Long = 0L,
    val hasMore: Boolean = false,
    // slock #10982 (`socket/syncResume.ts`): additive; kept as raw JSON so only a JSON string is a horizon.
    val horizon: JsonElement? = null,
    val horizonReset: Boolean = false,
    // slock #19142 (`socket/syncResume.ts`): additive; raw JSON distinguishes absent/non-array (older server -> null)
    // from an explicit array (`[]` or `[...]`), and only JSON boolean `true` counts for `refreshUnavailable`.
    val updated: JsonElement? = null,
    val refreshUnavailable: JsonElement? = null,
)

@Serializable
private data class HeartbeatDto(
    val seq: Long,
    val ts: Long? = null,
    val scopeSeqs: JsonElement? = null,
)

private fun parseHeartbeatScopeSeqs(raw: JsonElement?): Map<String, Long>? {
    val obj = raw as? JsonObject ?: return null
    val parsed = LinkedHashMap<String, Long>(obj.size)
    for ((key, value) in obj) {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty() || cleanKey.length > 128) continue
        val primitive = value as? JsonPrimitive ?: continue
        if (primitive.isString) continue
        val seq = primitive.longOrNull ?: continue
        if (seq >= 0L) {
            parsed[cleanKey] = seq
        }
    }
    return parsed
}

// RFC 041 per-receiver state push (server PR #4175, `routes/channels.ts`
// emit sites). `readStateVersion`/`prefsVersion` are required: an event we
// cannot version-gate is unusable, so decode failure drops it (fail closed)
// and hydrate reconciles.
@Serializable
private data class ReadStateUpdatedDto(
    val serverId: String? = null,
    val scopeId: String,
    val maxReadSeq: Long? = null,
    val readStateVersion: Long,
    val unreadCount: JsonElement? = null,
    // botiverse/slock #11795: `markedUnread: true` only when the scope is marked unread (absent = not).
    // Raw like unreadCount: a malformed mark is dropped, never the watermark it rides on.
    val markedUnread: JsonElement? = null,
)

@Serializable
private data class ReadStateScopeWireDto(
    val scopeId: String,
    val maxReadSeq: Long? = null,
    val readStateVersion: Long,
    val unreadCount: JsonElement? = null,
    // botiverse/slock #11795: `markedUnread: true` only when the scope is marked unread (absent = not).
    // Raw like unreadCount: a malformed mark is dropped, never the watermark it rides on.
    val markedUnread: JsonElement? = null,
)

@Serializable
private data class ReadStateUpdatedBulkDto(
    val serverId: String? = null,
    val scopes: List<ReadStateScopeWireDto> = emptyList(),
)

@Serializable
private data class NotificationPrefsWireDto(
    val activityMuted: Boolean? = null,
    val muteFromSeq: Long? = null,
    val serverPushMuted: Boolean? = null,
    val serverPushMentionsOnly: Boolean? = null,
    val serverPushMode: String? = null,
    val pushPreviewMode: String? = null,
)

// task #459: server-qualified notification payload (server PR #4233,
// `buildNotificationPushSocketTargets` — DTO fields checked verbatim against
// staging 31042ed06). Identity fields are the contract: an event whose
// identity cannot yield a safe open target is dropped (fail closed) — the
// banner never guesses, same doctrine as #434.
@Serializable
private data class NotificationPushDto(
    val serverId: String,
    // Null for an event without a message (reminder, system_notice, test; contract §4.1).
    val kind: String? = null,
    val channelId: String? = null,
    val threadId: String? = null,
    val parentChannelId: String? = null,
    val parentMessageId: String? = null,
    val messageId: String? = null,
    val title: String = "",
    val body: String = "",
    val tag: String = "",
    val url: String? = null,
    val serverName: String? = null,
    val channelName: String? = null,
    val parentChannelKind: String? = null,
    val senderId: String? = null,
    val senderType: String? = null,
    val senderName: String? = null,
    val messagePreview: String? = null,
    val mentioned: Boolean? = null,
    // Unified notification envelope (slock docs/contracts/notifications.md §4.1).
    val id: String? = null,
    val category: String? = null,
    val seq: Long? = null,
    val groupKey: String? = null,
    val conversationId: String? = null,
    val route: JsonObject? = null,
    val silent: Boolean? = null,
    // Banner copy (contract §1.5): the context line and the localization keys (slock mobileSocket.ts).
    val subtitle: String? = null,
    val localization: JsonElement? = null,
    // Push delivery observability (#proj-mobile:#405): server-sampled opaque UUID + phone alert hint.
    val deliveryId: String? = null,
    val phoneAlert: Boolean? = null,
)

/**
 * `notification_prefs:updated`. A channel mute keeps its original shape (`prefs.activityMuted`, no
 * `type`); the unified contract (§2.3) adds `type: "account" | "server" | "channel" | "thread"`
 * with `level` (or `settings` for the account). An account update has no scope or prefsVersion.
 */
@Serializable
private data class NotificationPrefsUpdatedDto(
    val type: String? = null,
    val serverId: String? = null,
    val scopeId: String = "",
    val prefs: NotificationPrefsWireDto = NotificationPrefsWireDto(),
    val prefsVersion: Long? = null,
    val level: String? = null,
    val settings: JsonObject? = null,
)

@Serializable
private data class PinnedUpdatedDto(
    val serverId: String? = null,
    val pinned: List<SettingsServerSidebarPinnedItem> = emptyList(),
    val pinnedVersion: Long,
)

// ── DTO → domain mappers ─────────────────────────────────────────────────────

private fun MessageWireDto.toDomain(diagnostics: (String) -> Unit): Message? {
    if (hiddenForMe) {
        val channelIdValue = channelId
        return Message(
            id = MessageId(id),
            threadId = ThreadId(channelIdValue ?: threadId ?: id),
            channelId = channelIdValue?.let(::ChannelId),
            threadChannelId = threadId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
            seq = seq,
            author = MemberProfile(id = MemberId(""), displayName = "", handle = "", kind = MemberKind.Human, presence = Presence.Offline),
            timestampLabel = createdAt ?: "",
            createdAtEpochMillis = parseRaftTimestampEpochMillisOrNull(createdAt),
            body = "",
            messageType = MessageType.Chat,
            replyCount = replyCount,
            hiddenForMe = true,
            countsUnread = countsUnread != false,
            quietForPeople = quietForPeople == true,
        )
    }
    val resolvedMessageType = messageType.strictMessageTypeOrNull("realtime_message_type", diagnostics) ?: return null
    val senderKind =
        senderType.strictMemberKindOrNull(
            source = "realtime_message_sender",
            diagnostics = diagnostics,
            contract = MemberKindWireContract.MessageSender,
        ) ?: return null
    val external = senderKind == MemberKind.External
    // A missing/partial externalAuthor renders with a fallback author, never drops the message.
    val resolvedExternalAuthor =
        if (external) {
            externalMessageAuthorOrFallback(externalAuthor, senderName, "realtime_message_sender", id, diagnostics)
        } else {
            null
        }
    // An External sender (Slack bridge) may arrive without a sender id: it gets a stable synthetic
    // key, never a navigation target. User/agent senders still require a real id.
    val authorId =
        if (resolvedExternalAuthor != null) {
            externalSenderIdOrSyntheticKey(senderId, resolvedExternalAuthor, id)
        } else {
            senderId?.trim()?.takeIf { it.isNotBlank() }
                ?: run {
                    diagnostics("projection_value_rejected source=realtime_message_sender field=member_id value=blank")
                    return null
                }
        }
    val authorKind = if (resolvedMessageType == MessageType.System) MemberKind.System else senderKind
    val author = MemberProfile(
        id = MemberId(authorId),
        displayName = resolvedExternalAuthor?.displayName ?: senderName ?: authorId,
        handle = senderName ?: resolvedExternalAuthor?.displayName ?: authorId,
        kind = authorKind,
        description = if (resolvedExternalAuthor != null) resolvedExternalAuthor.providerLabel() else senderDescription,
        avatar = resolvedExternalAuthor?.avatarUrl?.let(AvatarReference::fromWireValue),
        avatarLabel = (resolvedExternalAuthor?.displayName ?: senderName ?: authorId).toRaftAvatarLabel(),
        presence = Presence.Offline,
    )
    val channelIdValue = channelId
    // The message wire row only carries the channel it lives in. Thread linkage
    // (`threadChannelId`, `parentMessageId`, `replyCount`) is delivered via
    // `thread:updated` events and REST responses, not via `message:*` events.
    return Message(
        id = MessageId(id),
        threadId = ThreadId(channelIdValue ?: threadId ?: id),
        channelId = channelIdValue?.let(::ChannelId),
        threadChannelId = null,
        seq = seq,
        author = author,
        // A message update may advance updatedAt when its task state, reply
        // projection, reactions, or body changes. The timeline label remains
        // the immutable creation time; otherwise an in-place update makes an
        // older row appear newer than the rows rendered after it.
        timestampLabel = createdAt ?: "",
        createdAtEpochMillis = parseRaftTimestampEpochMillisOrNull(createdAt),
        body = content,
        messageType = resolvedMessageType,
        systemEventType = null,
        metadata = actionMetadata.toMessageItemMetadata(),
        attachments = attachments.map { it.toDomain() },
        randomId = randomId?.takeIf { it.isNotBlank() },
        senderMembershipStatus = senderMembershipStatus,
        replyCount = 0,
        parentMessageId = null,
        updatedAtLabel = updatedAt,
        reactions = reactions?.mapNotNull { it.toDomain() },
        commentRef = commentRef?.toDomain(),
        forwardBundle = forwardBundle.toForwardMessageBundle() ?: actionMetadata.toForwardMessageBundle(),
        conversationContext = conversationContext?.toDomain(),
        externalAuthor = resolvedExternalAuthor,
        delegatedBy = delegatedBy.toMessageDelegatedBy(authorKind),
        deletedAt = deletedAt?.takeIf { it.isNotBlank() },
        deletedBy = deletedBy?.trim()?.takeIf { it.isNotEmpty() },
        editedAt = editedAt?.takeIf { it.isNotBlank() },
        bodyRevision = build.raft.app.data.parseMessageBodyRevision(bodyRevision),
        mutableUntil = mutableUntil?.takeIf { it.isNotBlank() },
        voiceCallId = voiceCallId?.trim()?.takeIf { it.isNotEmpty() },
        mentions = mentions.toDomainMentions(),
        externalMentionSpans = decodeExternalMentionSpans(externalMentionSpans, authorKind),
        resolvedQuotes =
            build.raft.app.data.decodeResolvedInlineQuotes(
                element = resolvedQuotes,
                absentMeansNone = false,
                source = "realtime_message_resolved_quotes",
                diagnostics = diagnostics,
            ),
        quoteStatuses =
            build.raft.app.data.decodeQuoteStatuses(
                element = quoteStatuses,
                absentMeansNone = false,
                source = "realtime_message_quote_statuses",
                diagnostics = diagnostics,
            ),
        countsUnread = countsUnread != false,
        quietForPeople = quietForPeople == true,
        systemSubtype = systemSubtype?.trim()?.takeIf { it.isNotEmpty() },
    )
}

private fun List<MessageMentionWireDto>?.toDomainMentions(): List<MessageMention> =
    orEmpty().mapNotNull { mention ->
        val type = mention.type.trim()
        val id = mention.id.trim()
        if (type.isEmpty() || id.isEmpty()) null else MessageMention(type = type, id = id, name = mention.name)
    }

// Kind strings parse through the #417 contract: unknown values become null
// (never a guessed Channel), and the whole context is dropped when it says
// nothing — consumers treat that the same as an old server omitting it.
@RaftCoreInternalApi fun ConversationContextWireDto.toDomain(): MessageConversationContext? {
    val context = MessageConversationContext(
        channelKind = parseConversationKindOrNull(channelType),
        parentMessageId = parentMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        parentChannelId = parentChannelId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
        parentChannelKind = parseConversationKindOrNull(parentChannelType),
        taskId = taskId?.trim()?.takeIf { it.isNotBlank() && parseConversationKindOrNull(channelType) == ConversationKind.Task }?.let(::TaskId),
        serverId = serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId),
    )
    return context.takeIf {
        it.channelKind != null ||
            it.parentMessageId != null ||
            it.parentChannelId != null ||
            it.parentChannelKind != null
    }
}

/**
 * The provenance columns a rich `message:new` payload keeps (slock messageRealtimeEvents.ts
 * `projectRichMessageSocketPayload` strips only storage keys): present only when the frame has a
 * `systemSubtype` key, explicit null included (web `"systemSubtype" in message`).
 */
private fun JsonObject.systemProvenanceOrNull(): MessageSystemProvenance? {
    if (!containsKey("systemSubtype")) return null
    fun text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun bool(key: String): Boolean? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
    return MessageSystemProvenance(
        systemSubtype = text("systemSubtype"),
        causalActorType = text("causalActorType"),
        causalActorId = text("causalActorId"),
        countsUnread = bool("countsUnread"),
        agentOnly = bool("agentOnly"),
        quietForPeople = bool("quietForPeople"),
    )
}

// A `message:updated` event that omits the `reactions` field is a partial update
// (e.g. a content or attachment edit) and must keep the message's existing reactions.
// An event carrying `reactions: null` (or `[]`) is authoritative-empty and must clear
// them — this is how a web-side "remove last reaction" reaches mobile. kotlinx collapses
// both "field absent" and "explicit null" into a null DTO field, so we consult the raw
// JSON to recover the tri-state: only an explicit JSON null becomes an empty list here.
// `[]` already decodes to a non-null empty list, and an absent field stays null so the
// realtime merge (mergeRealtimeUpdate) preserves existing reactions.
private fun Message.withRealtimeReactionsClearedIfExplicitNull(element: JsonObject): Message =
    if (reactions == null && element["reactions"] is JsonNull) {
        copy(reactions = emptyList())
    } else {
        this
    }

private fun MessageReactionWireDto.toDomain(): MessageReaction? {
    val cleanEmoji = emoji.takeIf { it.isNotBlank() } ?: return null
    if (count < 0) return null
    return MessageReaction(
        emoji = cleanEmoji,
        count = count,
        reactorIds = reactorIds,
        reactorNames = reactorNames
    )
}

private fun AttachmentWireDto.toDomain(): Attachment = Attachment(
    id = AttachmentId(id),
    name = filename,
    mimeType = mimeType,
    sizeBytes = sizeBytes ?: 0L,
    sizeLabel = "",
    thumbnailUrl = thumbnailUrl,
    width = width,
    height = height,
    commentCount = commentCount.coerceAtLeast(0),
    rasterPreviewUrl = rasterPreviewUrl,
    hasThumbnail = hasThumbnail,
    videoEncoding = videoEncoding,
)

private fun CommentRefWireDto.toDomain(): MessageCommentRef? {
    val cleanAttachmentId = attachmentId.takeIf { it.isNotBlank() } ?: return null
    val cleanFilename = filename.takeIf { it.isNotBlank() } ?: return null
    return MessageCommentRef(
        attachmentId = AttachmentId(cleanAttachmentId),
        filename = cleanFilename,
        hostMessageId = hostMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        hostSource = hostSource?.toDomain(),
        anchorLabel = anchorLabel?.takeIf { it.isNotBlank() }
    )
}

private fun CommentHostSourceWireDto.toDomain(): MessageCommentHostSource? {
    val cleanType = type.commentHostTypeOrNull() ?: return null
    val cleanRouteKind = routeKind.commentHostRouteKindOrNull() ?: return null
    val cleanChannelId = channelId.takeIf { it.isNotBlank() } ?: return null
    return MessageCommentHostSource(
        type = cleanType,
        routeKind = cleanRouteKind,
        channelId = ChannelId(cleanChannelId),
        parentMessageId = parentMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        threadChannelId = threadChannelId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
        rootThreadChannelId = rootThreadChannelId?.takeIf { it.isNotBlank() }?.let(::ChannelId)
    )
}

private fun ThreadUpdatedDto.toDomain(): ThreadUpdated? {
    val cleanParentMessageId = parentMessageId.takeIf { it.isNotBlank() } ?: return null
    val cleanThreadChannelId =
        threadChannelId?.takeIf { it.isNotBlank() }
            ?: channelId?.takeIf { it.isNotBlank() }
            ?: threadId?.takeIf { it.isNotBlank() }
            ?: return null
    return ThreadUpdated(
        parentMessageId = MessageId(cleanParentMessageId),
        threadChannelId = ChannelId(cleanThreadChannelId),
        replyCount = replyCount,
        lastReplyAt = lastReplyAt,
        participantIds = participantIds.map(::MemberId),
        unreadCount = unreadCount,
        firstUnreadMessageId = firstUnreadMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        latestReply = latestReply?.toReplyPreview(),
        syncCoreReplyWindow = syncCoreReplyWindow?.toDomain(),
        latestReplyMentions = latestReply?.mentions.toDomainMentions(),
        parentChannelId =
            latestReply?.conversationContext?.parentChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: syncCoreReplyWindow?.discussion?.parentScopeKey?.scopeId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId),
        parentChannelType =
            latestReply?.conversationContext?.parentChannelType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
        latestReplyChannelType =
            latestReply?.conversationContext?.channelType?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
        latestReplyMessageType =
            if (latestReply?.messageType.equals("system", ignoreCase = true)) MessageType.System else MessageType.Chat,
        latestReplyDelegatedBy =
            latestReply?.let { reply ->
                val senderKind =
                    when (reply.senderType.trim().lowercase()) {
                        "agent" -> MemberKind.Agent
                        "system" -> MemberKind.System
                        "external", "external_projection" -> MemberKind.External
                        else -> MemberKind.Human
                    }
                reply.delegatedBy.toMessageDelegatedBy(senderKind)
            },
        latestReplyRetracted = !latestReply?.deletedAt.isNullOrBlank(),
        latestReplyCountsUnread = latestReply?.countsUnread != false,
        latestReplyQuietForPeople = latestReply?.quietForPeople == true,
    )
}

private fun ThreadRepliesSyncWindowEnvelopeDto.toDomain(): build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope? {
    val discussion = discussion ?: return null
    val root = discussion.root ?: return null
    val relation = discussion.relation ?: return null
    val parentScope = discussion.parentScopeKey ?: return null
    val window = window ?: return null
    if (
        producer.isBlank() ||
        root.kind.isBlank() ||
        root.serverId.isBlank() ||
        root.id.isBlank() ||
        relation.kind.isBlank() ||
        parentScope.serverId.isBlank() ||
        parentScope.scopeKind.isBlank() ||
        parentScope.scopeId.isBlank() ||
        discussion.backing.isBlank() ||
        window.kind.isBlank()
    ) {
        return null
    }
    return build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope(
        producer = producer,
        rootKind = root.kind,
        rootServerId = root.serverId,
        rootMessageId = root.id,
        relationKind = relation.kind,
        parentScopeServerId = parentScope.serverId,
        parentScopeKind = parentScope.scopeKind,
        parentScopeId = parentScope.scopeId,
        backing = discussion.backing,
        windowKind = window.kind,
        scopeCursor = window.scopeCursor,
        epoch = window.epoch,
    )
}

private fun ThreadLatestReplyDto.toReplyPreview(): ReplyPreview? {
    val cleanMessageId = id.trim().takeIf { it.isNotBlank() } ?: return null
    val orderedSeq = seq?.takeIf { it > 0L } ?: return null
    val projectedSenderType =
        if (messageType.equals("system", ignoreCase = true)) {
            "system"
        } else {
            senderType.trim().lowercase()
        }
    if (projectedSenderType !in ReplyPreviewWireSenderTypes) return null
    val cleanSenderName = senderName.trim()
    return ReplyPreview(
        messageId = cleanMessageId,
        seq = orderedSeq,
        content = content,
        senderId = senderId.trim(),
        senderType = projectedSenderType,
        senderName = cleanSenderName,
        senderAvatarUrl = senderAvatarUrl?.trim()?.takeIf { it.isNotBlank() },
        createdAt = createdAt.trim(),
        senderDisplayName = senderDisplayName?.trim()?.takeIf { it.isNotBlank() },
        updatedAt = updatedAt?.trim()?.takeIf { it.isNotBlank() },
        // The realtime payload carries the message's whole `content`, never a cut preview.
        truncated = false,
        // web projectThreadReplyFrame: the server's count, else the message's own attachment list.
        attachmentCount = (attachmentCount ?: (attachments as? JsonArray)?.size)?.takeIf { it > 0 },
        bodyRevision = build.raft.app.network.sync.parseCanonicalBodyRevisionString(bodyRevision),
    )
}

private fun TaskCreatedDto.toDomain(diagnostics: (String) -> Unit): TaskCreated? {
    val list = tasks.mapNotNull { it.toDomain(envelopeChannelId = channelId, diagnostics = diagnostics) }
    return if (list.isEmpty()) null else TaskCreated(list)
}

private fun TaskUpdatedDto.toDomain(diagnostics: (String) -> Unit): TaskUpdated? =
    task.toDomain(envelopeChannelId = channelId, diagnostics = diagnostics)?.let(::TaskUpdated)

private fun TaskInfoWireDto.toDomain(
    envelopeChannelId: String? = null,
    diagnostics: (String) -> Unit,
): TaskSummary? {
    val resolvedStatus = status.strictTaskStatusOrNull("realtime_task", diagnostics) ?: return null
    val taskV2 = isTaskV2Conversation(isLegacy, conversationAnchored, conversationChannelId)
    val resolvedMessageId = taskOpenableMessageId(id, messageId, hostMessageId, taskV2)
    val resolvedReadOnlyReason = readOnlyReason?.takeIf { it.isNotBlank() }
    return TaskSummary(
        id = TaskId(id),
        revision = revision,
        title = title,
        status = resolvedStatus,
        taskNumber = taskNumber,
        messageId = resolvedMessageId,
        parentMessageId = resolvedMessageId,
        channelId = (channelId ?: envelopeChannelId)?.takeIf { it.isNotBlank() }?.let(::ChannelId),
        threadId = null,
        isThreadTask = channelType?.lowercase() == RaftThreadSurfaceKind.ReplyThread,
        assignee = memberFrom(type = claimedByType, id = claimedById, name = claimedByName, diagnostics = diagnostics),
        creator = memberFrom(type = createdByType, id = createdById, name = createdByName, diagnostics = diagnostics),
        channelName = channelName,
        updatedAtLabel = updatedAt ?: createdAt.orEmpty(),
        canClaim = resolvedReadOnlyReason == null,
        description = description?.trim()?.takeIf { it.isNotBlank() },
        readOnlyReason = resolvedReadOnlyReason,
        channelType = channelType?.trim()?.takeIf { it.isNotBlank() },
        hostMessageId = hostMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
        sourceMessageId = sourceMessageId.reportedSourceMessageId(),
        sourceMessageReported = sourceMessageId != TaskSourceMessageIdAbsent,
        sourceRecorded = sourceRecorded,
        conversationChannelId = conversationChannelId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
        conversationAnchored = taskV2,
        conversationReplyCount = conversationReplyCount?.coerceAtLeast(0),
        isLegacy = isLegacy == true,
        createdAt = createdAt?.trim()?.takeIf { it.isNotBlank() },
        claimedAt = claimedAt?.trim()?.takeIf { it.isNotBlank() },
        activityAt = (activityAt ?: lastActivityAt ?: updatedAt)?.trim()?.takeIf { it.isNotBlank() },
        completedAt = completedAt?.trim()?.takeIf { it.isNotBlank() },
        after = after?.mapNotNull { it.toDomain() }.orEmpty(),
        before = before?.mapNotNull { it.toDomain() },
        beforeCount = beforeCount?.coerceAtLeast(0),
        afterReported = after != null,
        beforeReported = before != null,
    )
}

private fun AgentSeenDto.toDomain(): MemberPresenceUpdated? {
    val cleanId = agentId.trim().takeIf { it.isNotBlank() } ?: return null
    val seen = lastSeenAt.trim().takeIf { it.isNotBlank() } ?: return null
    return MemberPresenceUpdated(
        memberId = MemberId(cleanId),
        // The server emits agent:seen only for external agents; presence is
        // derived — Active means "seen", not a runtime state.
        presence = Presence.Active,
        kind = MemberKind.Agent,
        lastSeenAt = seen
    )
}

private fun AgentActivityDto.toDomain(
    monotonicNowMillis: () -> Long,
    diagnostics: (String) -> Unit,
): MemberPresenceUpdated? {
    val resolvedActivity = activityKind?.takeIf { it.isNotBlank() } ?: activity
    val projectedActivity = entries.latestAgentActivityProjection()
        ?: AgentStatus.fromAgentActivityWireValue(resolvedActivity)
            ?.let { status ->
                AgentActivityStatusProjection(
                    status = status,
                    detail = detail,
                    detailKind = detailKind?.trim()?.takeIf { it.isNotBlank() }
                )
            }
        ?: return null
    val status = projectedActivity.status
    return MemberPresenceUpdated(
        memberId = MemberId(agentId),
        presence = status.presence,
        kind = MemberKind.Agent,
        agentStatus = status,
        statusLabel = projectedActivity.detail,
        detailKind = projectedActivity.detailKind,
        activityToolName = projectedActivity.toolName,
        serverSeq = serverSeq,
        wakeCrashLoop = wakeCrashLoop.toAgentWakeCrashLoop(projectedActivity.detailKind),
        spawnFailure = spawnFailure.toAgentSpawnFailure(projectedActivity.detailKind),
        credentialHold = credentialHold.toAgentCredentialHold(projectedActivity.detailKind),
        raftCredentialRefused = parseRaftCredentialRefused(raftCredentialHold, projectedActivity.detailKind),
        deliveryHold = parseAgentDeliveryHold(deliveryHold),
        runningWorkers = parseAgentRunningWorkers(runningWorkers),
        serviceTier = parseAgentServiceTier(serviceTier),
        appliedReasoningEffort =
            parseAgentAppliedReasoningEffort(appliedReasoningEffort)
                .takeUnless { status == AgentStatus.Offline || status == AgentStatus.Disconnected },
        // Web attachSocketTypedCarriers (#13985): the code rides only an error frame.
        errorCode = AgentRuntimeErrorCode.fromWire(errorCode).takeIf { status == AgentStatus.Error },
        toolStuck =
            toolStuck.toAgentToolStuck(
                // The server stamps the frame with its own clock in epoch ms.
                frameServerMillis = (timestamp as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
                receivedAtMs = kotlin.time.Clock.System.now().toEpochMilliseconds(),
            ),
        // The frame's own activity, not the one projected from its entries: the server cleared by it.
        liveWait =
            parseAgentLiveWait(
                element = liveWait,
                activity = resolvedActivity,
                detailKind = detailKind,
                monotonicNowMillis = monotonicNowMillis,
                diagnostics = diagnostics,
            ),
        activityEntries = entries.toRealtimeAgentActivityEntries(
            agentId = agentId,
            timestamp = timestamp,
            serverSeq = serverSeq
        ),
        isHeartbeat = isHeartbeat == true,
        isRefreshOnly = isRefreshOnly == true,
    )
}

/**
 * The coarse state as a presence fact: the detailed activity it came from when that is a status the app
 * knows (working / thinking keep their own dot), else the coarse state itself (busy = working).
 */
private fun AgentActivityStateDto.toDomain(diagnostics: (String) -> Unit): MemberPresenceUpdated? {
    val id = agentId.trim().takeIf(String::isNotEmpty) ?: return null
    val coarse =
        when (state) {
            "offline" -> AgentStatus.Offline
            "online" -> AgentStatus.Online
            "busy" -> AgentStatus.Working
            "error" -> AgentStatus.Error
            else -> {
                reportUnknownTypeDropped("realtime_agent_activity", "state", state, diagnostics = diagnostics)
                return null
            }
        }
    val status = AgentStatus.fromAgentActivityWireValue(activity)?.takeIf { it.presence == coarse.presence } ?: coarse
    return MemberPresenceUpdated(
        memberId = MemberId(id),
        presence = status.presence,
        kind = MemberKind.Agent,
        agentStatus = status,
        serverSeq = serverSeq,
        deliveryHold = parseAgentDeliveryHold(deliveryHold),
        runningWorkers = parseAgentRunningWorkers(runningWorkers),
        serviceTier = parseAgentServiceTier(serviceTier),
        appliedReasoningEffort =
            parseAgentAppliedReasoningEffort(appliedReasoningEffort)
                .takeUnless { status == AgentStatus.Offline || status == AgentStatus.Disconnected },
        coarseState = true,
    )
}

private fun List<JsonObject>.latestAgentActivityProjection(): AgentActivityStatusProjection? {
    for (index in indices.reversed()) {
        val projection = this[index].toAgentActivityProjection()
        if (projection != null) return projection
    }
    return null
}

private fun JsonObject.toAgentActivityProjection(): AgentActivityStatusProjection? =
    projectAgentActivityStatus(
        kind = stringValue("kind"),
        activity = resolvedActivityValue(),
        detail = stringValue("detail"),
        text = stringValue("text"),
        toolName = stringValue("toolName"),
        detailKind = stringValue("detailKind")
    )

private fun List<JsonObject>.toRealtimeAgentActivityEntries(
    agentId: String,
    timestamp: JsonElement?,
    serverSeq: Long?
): List<RealtimeAgentActivityEntry> {
    val timestampLabel = timestamp.activityTimestampString()
    return mapIndexedNotNull { index, entry ->
        entry.toRealtimeAgentActivityEntry(
            agentId = agentId,
            timestamp = timestampLabel,
            serverSeq = serverSeq,
            index = index
        )
    }
}

private fun JsonObject.toRealtimeAgentActivityEntry(
    agentId: String,
    timestamp: String?,
    serverSeq: Long?,
    index: Int
): RealtimeAgentActivityEntry? {
    val kind = stringValue("kind")?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val normalizedKind = kind.lowercase()
    val id = realtimeAgentActivityId(
        agentId = agentId,
        serverSeq = serverSeq,
        timestamp = timestamp,
        index = index,
        kind = normalizedKind,
        entry = this
    )
    fun entry(
        type: String,
        title: String,
        body: String? = null,
        details: List<Pair<String, String>> = body?.let { listOf("Detail" to it) } ?: emptyList(),
        toolName: String? = null,
        toolInput: String? = null,
        statusActivity: String? = null,
        statusDetail: String? = null,
        statusDetailKind: String? = null,
        callId: String? = null,
        isSubagent: Boolean = false,
        subagentType: String? = null,
        expandable: Boolean = false,
        refTextEnabled: Boolean = false,
        deliveryHold: build.raft.app.model.AgentDeliveryHoldLogEvent? = null,
    ): RealtimeAgentActivityEntry =
        RealtimeAgentActivityEntry(
            id = id,
            type = type,
            title = title,
            body = body?.sanitizeActivityText(),
            timestamp = timestamp,
            details = details.map { (label, value) ->
                RealtimeAgentActivityDetail(label = label, value = value.sanitizeActivityText())
            },
            toolName = toolName,
            toolInput = toolInput?.sanitizeActivityText(),
            statusActivity = statusActivity,
            statusDetail = statusDetail,
            isSubagent = isSubagent,
            subagentType = subagentType,
            expandable = expandable,
            refTextEnabled = refTextEnabled,
            statusDetailKind = statusDetailKind,
            callId = callId,
            subagent = subagentLineage(),
            deliveryHold = deliveryHold,
        )
    return when (normalizedKind) {
        "thinking" ->
            entry(
                type = "thinking",
                title = "Thinking",
                body = stringValue("text"),
                isSubagent = hasSubagentLineage(),
                subagentType = subagentType(),
                expandable = true
            )
        "tool_start" -> {
            val toolName = stringValue("toolName").orEmpty()
            if (toolName.shouldHideToolStartInActivityLog()) {
                null
            } else {
                val input = this["toolInput"].toToolInputPreview()
                entry(
                    type = "tool_start",
                    title = toolName.toToolLogLabel(),
                    body = input,
                    details = listOfNotNull(
                        toolName.takeIf { it.isNotBlank() }?.let { "Tool" to it },
                        input?.let { "Input" to it },
                    ),
                    toolName = toolName.takeIf { it.isNotBlank() },
                    toolInput = input,
                    callId = stringValue("callId")?.takeIf { it.isNotBlank() },
                    isSubagent = hasSubagentLineage(),
                    subagentType = subagentType()
                )
            }
        }
        "text" ->
            entry(
                type = "text",
                title = "Output",
                body = stringValue("text"),
                isSubagent = hasSubagentLineage(),
                subagentType = subagentType(),
                expandable = true
            )
        "slock_action" ->
            entry(
                type = "slock_action",
                title = stringValue("title")?.takeIf { it.isNotBlank() } ?: "Raft action",
                body = stringValue("text") ?: stringValue("message"),
                expandable = true,
                refTextEnabled = true
            )
        "system" ->
            entry(
                type = "system",
                title = stringValue("title")?.takeIf { it.isNotBlank() } ?: "System",
                body = stringValue("text") ?: stringValue("message"),
                isSubagent = hasSubagentLineage(),
                subagentType = subagentType(),
                expandable = true,
                refTextEnabled = true,
                deliveryHold = parseAgentDeliveryHoldLogEvent(this["deliveryHold"]),
            )
        "compaction_started" ->
            entry(
                type = "compaction_started",
                title = "Context Compaction Started"
            )
        "compaction_finished" ->
            entry(
                type = "compaction_finished",
                title = "Context Compaction Finished"
            )
        // Web RawActivityLog renders nothing for a finished turn's summary (the Overview reads it).
        "turn_summary" -> null
        "status", "agent_status" -> {
            val activity = resolvedActivityValue()
            val detail = stringValue("detail").orEmpty()
            val display = resolveTrajectoryStatusDisplay(
                activity = activity,
                detail = detail,
                detailKind = stringValue("detailKind"),
            )
            entry(
                type = "status",
                title = display.first,
                body = display.second.takeIf { it.isNotBlank() },
                statusActivity = activity,
                statusDetail = stringValue("detail"),
                statusDetailKind = stringValue("detailKind"),
                isSubagent = hasSubagentLineage(),
                subagentType = subagentType(),
                refTextEnabled = true
            )
        }
        else ->
            entry(
                type = normalizedKind,
                title = stringValue("summary")
                    ?: resolvedActivityValue()?.toAgentActivityTitle()
                    ?: normalizedKind.toAgentActivityTitle(),
                body = stringValue("detail")
                    ?: stringValue("message")
                    ?: stringValue("text")
                    ?: stringValue("toolName")
                    ?: stringValue("name"),
                details = listOfNotNull(
                    (stringValue("detail") ?: stringValue("message") ?: stringValue("text"))?.let { "Detail" to it },
                    stringValue("toolName")?.let { "Tool" to it },
                ),
            )
    }
}

private fun realtimeAgentActivityId(
    agentId: String,
    serverSeq: Long?,
    timestamp: String?,
    index: Int,
    kind: String,
    entry: JsonObject
): String {
    val source = serverSeq?.let { "seq:$it" }
        ?: "ts:${timestamp.orEmpty()}:h:${entry.toString().stableActivityHash()}"
    return "realtime:$agentId:$source:$index:$kind"
}

private fun JsonElement?.activityTimestampString(): String? =
    (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

private fun JsonElement?.toToolInputPreview(): String? {
    if (this == null || this is JsonNull) return null
    val raw =
        when (this) {
            is JsonPrimitive -> contentOrNull.orEmpty()
            is JsonObject -> {
                val keys =
                    keys
                        .filterNot { it.isSensitiveActivityKey() }
                        .take(4)
                        .joinToString(", ")
                if (keys.isBlank()) "Structured input" else "Structured input: $keys"
            }
            else -> "Structured input"
        }
    return raw.sanitizeActivityText().takeIf { it.isNotBlank() }
}

private fun resolveTrajectoryStatusDisplay(
    activity: String?,
    detail: String,
    detailKind: String? = null,
): Pair<String, String> {
    if (activity == "working" && (detailKind == "starting" || detail == "Starting…")) {
        return "Starting" to ""
    }
    if (activity == "online") {
        val lifecycleTitle = when (detailKind) {
            "computer_started" -> "Started"
            "computer_restarted" -> "Restarted"
            "computer_upgraded" -> "Upgraded"
            else -> null
        }
        if (lifecycleTitle != null) return lifecycleTitle to detail
    }
    if (activity == "error" && detailKind == "computer_operation_failed") {
        return "Computer operation failed" to detail
    }
    if (activity == "offline") {
        val primary =
            when {
                detailKind == "stopped" -> "Stopped"
                detailKind == "machine_disconnected" -> "Disconnected"
                // botiverse/slock #12892: Claude Code refused to start as root (web reads it as Crashed).
                detailKind == "runtime_crashed" || detailKind == AgentActivityDetailKindClaudeRootPrivileges -> "Crashed"
                detail == "Stopped" -> "Stopped"
                detail == "Machine disconnected" -> "Disconnected"
                detail.startsWith("Crashed") -> "Crashed"
                else -> "Offline"
            }
        val secondary = when {
            primary == "Crashed" -> detail.removePrefix("Crashed").trim().removeSurrounding("(", ")")
            primary == "Stopped" && detail.isNotBlank() && detail != "Stopped" -> detail
            else -> ""
        }
        return primary to secondary
    }
    val primary =
        when (activity) {
            "online" -> "Idle"
            "thinking" -> "Thinking"
            "working" -> "Working"
            "error" -> "Error"
            else -> activity?.toAgentActivityTitle() ?: "Status"
        }
    return primary to detail
}

private fun JsonObject.stringValue(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.resolvedActivityValue(): String? =
    stringValue("activityKind")?.takeIf { it.isNotBlank() } ?: stringValue("activity")

private fun JsonObject.subagentType(): String? =
    (this["subagent"] as? JsonObject)
        ?.stringValue("subagentType")
        ?.takeIf { it.isNotBlank() }

private fun JsonObject.hasSubagentLineage(): Boolean =
    this["subagent"] is JsonObject

/** slock `SubagentLineage.subagent`: the bounded ids, tokens, optional title and start time a sub-agent's row carries. */
private fun JsonObject.subagentLineage(): AgentActivitySubagentLineage? {
    val lineage = this["subagent"] as? JsonObject ?: return null
    fun field(key: String) = lineage.stringValue(key)?.takeIf { it.isNotBlank() }
    return AgentActivitySubagentLineage(
        parentToolUseId = field("parentToolUseId"),
        subagentType = field("subagentType"),
        model = field("model"),
        taskId = field("taskId"),
        phase = field("phase"),
        outcome = field("outcome"),
        title = parseAgentSubagentLineageTitle(lineage["title"]),
        startedAt = parseAgentSubagentLineageStartedAt(lineage["startedAt"]),
    )
}

/**
 * Web `shouldHideToolStartInActivityLog`, and as before any namespaced `send_message`
 * (`mcp__slock__send_message`): a send says nothing its message doesn't.
 */
private fun String.shouldHideToolStartInActivityLog(): Boolean =
    agentToolStartHiddenInActivityLog(trim()) ||
        trim().substringAfterLast("__").substringAfterLast("/").substringAfterLast(".") == "send_message"

/** Web `getToolLogLabel` ([agentToolLogLabel]); a nameless call keeps a generic title. */
private fun String.toToolLogLabel(): String =
    agentToolLogLabel(trim()).ifBlank { "Agent activity" }

private fun String.toAgentActivityTitle(): String =
    replace("_", " ")
        .replace("-", " ")
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        .ifBlank { "Agent activity" }

private fun String.isSensitiveActivityKey(): Boolean {
    val lower = lowercase()
    return lower == "authorization" ||
        lower == "cookie" ||
        lower.contains("token") ||
        lower.contains("password") ||
        lower.contains("secret") ||
        lower.contains("credential")
}

private fun String.sanitizeActivityText(): String {
    val trimmed = trim()
    if (trimmed.isBlank()) return ""
    val lower = trimmed.lowercase()
    val credentialLike =
        "authorization" in lower ||
            "bearer " in lower ||
            "cookie" in lower ||
            "access_token" in lower ||
            "refresh_token" in lower ||
            "password" in lower ||
            "sk_agent_" in lower ||
            "sk_machine_" in lower
    if (credentialLike) return "[redacted]"
    return if (trimmed.length > 1200) trimmed.take(1200) + "…" else trimmed
}

private fun String.stableActivityHash(): String {
    var hash = 0
    for (char in this) {
        hash = hash * 31 + char.code
    }
    return hash.toString()
}

private fun SyncResumeResponseDto.toDomainOrRecovery(diagnostics: (String) -> Unit): RealtimeEvent {
    val projectedMessages = ArrayList<Message>(messages.size)
    messages.forEach { wireMessage ->
        val projected = wireMessage.toDomain(diagnostics)
        if (projected == null) {
            val recoverySeq = maxOf(currentSeq, messages.mapNotNull { it.seq }.maxOrNull() ?: 0L)
            diagnostics(
                "sync_resume_projection_rejected recovery=${if (recoverySeq > 0L) "heartbeat" else "home_refresh"} " +
                    "currentSeq=${currentSeq.coerceAtLeast(0L)}"
            )
            return if (recoverySeq > 0L) {
                Heartbeat(recoverySeq)
            } else {
                RealtimeRefreshRequired(
                    scope = RealtimeRefreshScope.Home,
                    reason = "sync_resume_projection_rejected",
                )
            }
        }
        projectedMessages += projected
    }
    val wireRefreshUnavailable =
        (refreshUnavailable as? JsonPrimitive)?.takeIf { !it.isString }?.content == "true"
    var effectiveRefreshUnavailable = wireRefreshUnavailable
    val projectedUpdated: List<Message>? =
        if (wireRefreshUnavailable) {
            null
        } else {
            (updated as? JsonArray)?.let { rawArray ->
                val list = ArrayList<Message>(rawArray.size)
                var failed = false
                for (rawItem in rawArray) {
                    val rowObj = rawItem as? JsonObject
                    val wireDto =
                        if (rowObj != null) {
                            try {
                                RealtimeEventMapper.json.decodeFromJsonElement(MessageWireDto.serializer(), rowObj)
                            } catch (_: SerializationException) {
                                null
                            }
                        } else {
                            null
                        }
                    val mapped =
                        if (rowObj != null) {
                            wireDto?.toDomain(diagnostics)?.withRealtimeReactionsClearedIfExplicitNull(rowObj)
                        } else {
                            null
                        }
                    if (mapped == null) {
                        failed = true
                    } else {
                        list += mapped
                    }
                }
                if (failed) {
                    diagnostics("sync_resume_updated_projection_rejected count=${rawArray.size} decoded=${list.size}")
                    effectiveRefreshUnavailable = true
                    null
                } else {
                    list
                }
            }
        }
    return SyncResumeResponse(
        messages = projectedMessages,
        currentSeq = currentSeq,
        hasMore = hasMore,
        horizon = RealtimeSyncHorizon.parseJson(horizon),
        horizonReset = horizonReset,
        updated = projectedUpdated,
        refreshUnavailable = effectiveRefreshUnavailable,
    )
}

// Optional counts are hints; malformed counts must not discard a valid watermark.
// Matches server emitReadStateUpdated[Bulk] at slock 2172d9b38 (PR #9113).
private fun JsonElement?.readStateUnreadCountOrNull(): Int? {
    val value = this as? JsonPrimitive ?: return null
    if (value.isString) return null
    return value.content.toIntOrNull()?.takeIf { it >= 0 }
}

// botiverse/slock #11795 (web readStateSync `markedUnread === true`): only the JSON literal true marks.
private fun JsonElement?.isReadStateMarkedUnread(): Boolean {
    val value = this as? JsonPrimitive ?: return false
    return !value.isString && value.content == "true"
}

private fun ReadStateUpdatedDto.toDomain(): PerReceiverReadStateChanged? {
    val cleanScopeId = scopeId.takeIf { it.isNotBlank() } ?: return null
    val cleanMaxReadSeq = maxReadSeq?.takeIf { it >= 0L } ?: return null
    if (readStateVersion <= 0L) return null
    return PerReceiverReadStateChanged(
        serverId = serverId?.takeIf { it.isNotBlank() }?.let(::ServerId),
        scopes = listOf(
            PerReceiverReadStateScope(
                scopeId = ChannelId(cleanScopeId),
                maxReadSeq = cleanMaxReadSeq,
                readStateVersion = readStateVersion,
                unreadCount = unreadCount.readStateUnreadCountOrNull(),
                markedUnread = markedUnread.isReadStateMarkedUnread()
            )
        )
    )
}

private fun ReadStateUpdatedBulkDto.toDomain(): PerReceiverReadStateChanged? {
    val cleanScopes = scopes.mapNotNull { scope ->
        val cleanScopeId = scope.scopeId.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val cleanMaxReadSeq = scope.maxReadSeq?.takeIf { it >= 0L } ?: return@mapNotNull null
        if (scope.readStateVersion <= 0L) return@mapNotNull null
        PerReceiverReadStateScope(
            scopeId = ChannelId(cleanScopeId),
            maxReadSeq = cleanMaxReadSeq,
            readStateVersion = scope.readStateVersion,
            unreadCount = scope.unreadCount.readStateUnreadCountOrNull(),
            markedUnread = scope.markedUnread.isReadStateMarkedUnread()
        )
    }
    if (cleanScopes.isEmpty()) return null
    return PerReceiverReadStateChanged(
        serverId = serverId?.takeIf { it.isNotBlank() }?.let(::ServerId),
        scopes = cleanScopes
    )
}

private fun NotificationPrefsUpdatedDto.toDomain(
    diagnostics: (String) -> Unit,
    canonicalServerModePresent: Boolean
): RealtimeEvent? {
    if (type == "account") {
        val parsed = settings?.let(::parseRaftNotificationAccountSettingsObject) ?: return null
        return NotificationAccountSettingsChanged(parsed)
    }
    val cleanScopeId = scopeId.takeIf { it.isNotBlank() } ?: return null
    val prefsVersion = prefsVersion ?: return null
    if ((type == "channel" || type == "thread") && prefs.activityMuted == null) {
        val cleanServerId = serverId?.takeIf { it.isNotBlank() } ?: return null
        val setting = RaftNotificationLevelSetting.fromWire(level) ?: run {
            diagnostics("projection_value_rejected source=realtime_notification_level field=level value=unknown")
            return null
        }
        return NotificationLevelChanged(
            serverId = ServerId(cleanServerId),
            scope = type,
            scopeId = cleanScopeId,
            level = setting.wireName,
            prefsVersion = prefsVersion
        )
    }
    val serverMode = if (canonicalServerModePresent) {
        ServerPushMode.fromWire(prefs.serverPushMode)
            ?: run {
                diagnostics(
                    "projection_value_rejected source=realtime_server_notification field=server_push_mode value=unknown"
                )
                return null
            }
    } else {
        when {
                prefs.serverPushMuted == true -> ServerPushMode.None
                prefs.serverPushMentionsOnly == true -> ServerPushMode.Mentions
                prefs.serverPushMuted == false || prefs.serverPushMentionsOnly == false -> ServerPushMode.All
                else -> null
            }
    }
    if (serverMode != null) {
        val previewMode =
            prefs.pushPreviewMode?.let { raw ->
                // Only the three canonical wire values are accepted (the retired "private" included
                // among the rejected); an unrecognized value is rejected rather than silently defaulted.
                PushPreviewMode.fromWire(raw)
                    ?: run {
                        diagnostics(
                            "projection_value_rejected source=realtime_server_notification " +
                                "field=push_preview_mode value=unknown"
                        )
                        return null
                    }
            }
        val cleanServerId = serverId?.takeIf { it.isNotBlank() } ?: cleanScopeId
        return ServerNotificationPreferencesChanged(
            serverId = ServerId(cleanServerId),
            serverPushMode = serverMode.wireName,
            pushPreviewMode = previewMode?.wireName,
            prefsVersion = prefsVersion
        )
    }
    val activityMuted = prefs.activityMuted ?: return null
    return PerReceiverNotificationPrefsChanged(
        serverId = serverId?.takeIf { it.isNotBlank() }?.let(::ServerId),
        scopeId = ChannelId(cleanScopeId),
        preference = ChannelActivityNotificationPreference(
            activityMuted = activityMuted,
            muteFromSeq = prefs.muteFromSeq,
            activityMuteSupported = true
        ),
        prefsVersion = prefsVersion
    )
}

private fun PinnedUpdatedDto.toDomain(diagnostics: (String) -> Unit): PerReceiverPinnedChanged? {
    val cleanPinned =
        pinned.mapNotNull { item ->
            val kind = item.kind.trim().lowercase().takeIf { it == "channel" || it == "agent" || it == "human" }
            if (kind == null) reportUnknownTypeDropped("realtime_pinned", "pinned_kind", item.kind, diagnostics = diagnostics)
            val id = item.id.trim().takeIf { it.isNotBlank() }
            if (kind != null && id != null) SettingsServerSidebarPinnedItem(kind = kind, id = id) else null
        }
    return PerReceiverPinnedChanged(
        serverId = serverId?.takeIf { it.isNotBlank() }?.let(::ServerId),
        pinned = cleanPinned,
        pinnedVersion = pinnedVersion
    )
}

// Fail-closed per kind: a thread notification without its parent pair (or a
// channel/dm one without a channel id) cannot yield a provable open target —
// drop it rather than let a guessed surface reach the banner (#434/#441).
private fun NotificationPushDto.toDomainOrNull(
    diagnostics: (String) -> Unit,
): NotificationPushReceived? {
    val cleanServerId = serverId.takeIf { it.isNotBlank() } ?: return null
    val cleanMessageId = messageId?.takeIf { it.isNotBlank() } ?: return null
    val parsedKind = kind?.let(::parseConversationKindOrNull) ?: return null
    val cleanChannelId = channelId?.takeIf { it.isNotBlank() }
    val cleanThreadId = threadId?.takeIf { it.isNotBlank() }
    val cleanParentChannelId = parentChannelId?.takeIf { it.isNotBlank() }
    val cleanParentMessageId = parentMessageId?.takeIf { it.isNotBlank() }
    when (parsedKind) {
        ConversationKind.Thread ->
            if (cleanParentChannelId == null || cleanParentMessageId == null || cleanThreadId == null) return null
        ConversationKind.Channel,
        ConversationKind.Joint,
        ConversationKind.DirectMessage ->
            if (cleanChannelId == null) return null
        else -> return null
    }
    val cleanSenderId = senderId?.trim()?.takeIf { it.isNotBlank() }
    val cleanSenderType = senderType?.trim()?.takeIf { it.isNotBlank() }
    val senderKind =
        if (cleanSenderId != null && cleanSenderType != null) {
            cleanSenderType.strictMemberKindOrNull(
                source = "notification_push_sender",
                diagnostics = diagnostics,
                contract = MemberKindWireContract.MessageSender,
            )
        } else {
            null
        }
    if ((cleanSenderId == null) != (cleanSenderType == null)) {
        diagnostics("projection_value_rejected source=notification_push_sender field=member_identity value=incomplete")
    }
    return NotificationPushReceived(
        serverId = ServerId(cleanServerId),
        kind = parsedKind,
        channelId = cleanChannelId?.let(::ChannelId),
        threadId = cleanThreadId?.let(::ChannelId),
        parentChannelId = cleanParentChannelId?.let(::ChannelId),
        parentMessageId = cleanParentMessageId?.let(::MessageId),
        messageId = MessageId(cleanMessageId),
        title = title,
        body = body,
        tag = tag,
        serverName = serverName?.takeIf { it.isNotBlank() },
        channelName = channelName?.takeIf { it.isNotBlank() },
        parentChannelKind =
            parentChannelKind
                ?.let(::parseConversationKindOrNull)
                ?.takeIf { it == ConversationKind.Channel || it == ConversationKind.Joint || it == ConversationKind.DirectMessage },
        senderId = cleanSenderId?.takeIf { senderKind != null }?.let(::MemberId),
        senderKind = senderKind,
        senderName = senderName?.takeIf { it.isNotBlank() },
        messagePreview = messagePreview?.takeIf { it.isNotBlank() },
        mentioned = mentioned,
        notificationId = id?.takeIf { it.isNotBlank() },
        category = category?.takeIf { it.isNotBlank() },
        seq = seq,
        groupKey = groupKey?.takeIf { it.isNotBlank() },
        conversationId = conversationId?.takeIf { it.isNotBlank() },
        routeJson = route?.takeIf { parseRaftNotificationRouteObject(it) != null }?.toString(),
        silent = silent,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        localization = parseRaftNotificationLocalizationObject(localization as? JsonObject),
        deliveryId = deliveryId?.trim()?.takeIf { it.isNotEmpty() },
        phoneAlert = phoneAlert,
    )
}

/**
 * The fallback for a message push [toDomainOrNull] refused. A `kind` this client does not route
 * (task, system, a kind a newer server added, unparseable) becomes a generic notice — it posts
 * under its group and a tap opens the app (Activity) — instead of vanishing. A known kind missing
 * its open target stays dropped (fail-closed, #434/#441). Either way the drop/fallback is logged.
 */
private fun NotificationPushDto.toUnknownKindNoticeOrNull(diagnostics: (String) -> Unit): NotificationNoticeReceived? {
    val cleanServerId = serverId.takeIf { it.isNotBlank() } ?: return null
    val cleanMessageId = messageId?.takeIf { it.isNotBlank() }
    if (cleanMessageId == null) {
        // No message and no category/groupKey: not a notice either (contract §4.1).
        diagnostics("projection_value_rejected source=notification_push field=notice value=incomplete")
        return null
    }
    when (kind?.let(::parseConversationKindOrNull)) {
        ConversationKind.Thread,
        ConversationKind.Channel,
        ConversationKind.Joint,
        ConversationKind.DirectMessage -> {
            diagnostics("projection_value_rejected source=notification_push field=target value=incomplete")
            return null
        }
        else -> Unit
    }
    reportUnknownTypeDropped("notification_push", "kind", kind, fallback = "notice", diagnostics = diagnostics)
    return NotificationNoticeReceived(
        serverId = ServerId(cleanServerId),
        category = category?.takeIf { it.isNotBlank() } ?: "message",
        groupKey =
            groupKey?.takeIf { it.isNotBlank() }
                ?: conversationId?.takeIf { it.isNotBlank() }
                ?: "message:$cleanServerId:$cleanMessageId",
        notificationId = id?.takeIf { it.isNotBlank() },
        title = title,
        body = body,
        routeJson = route?.takeIf { parseRaftNotificationRouteObject(it) != null }?.toString(),
        silent = silent,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        localization = parseRaftNotificationLocalizationObject(localization as? JsonObject),
        deliveryId = deliveryId?.trim()?.takeIf { it.isNotEmpty() },
        phoneAlert = phoneAlert,
    )
}

/**
 * An event without a message (contract §4.1): accepted when it names its `category` and `groupKey`;
 * anything else without a message stays dropped.
 */
private fun NotificationPushDto.toNoticeOrNull(): NotificationNoticeReceived? {
    if (!messageId.isNullOrBlank()) return null
    val cleanServerId = serverId.takeIf { it.isNotBlank() } ?: return null
    val cleanCategory = category?.takeIf { it.isNotBlank() } ?: return null
    val cleanGroupKey = groupKey?.takeIf { it.isNotBlank() } ?: return null
    return NotificationNoticeReceived(
        serverId = ServerId(cleanServerId),
        category = cleanCategory,
        groupKey = cleanGroupKey,
        notificationId = id?.takeIf { it.isNotBlank() },
        title = title,
        body = body,
        routeJson = route?.takeIf { parseRaftNotificationRouteObject(it) != null }?.toString(),
        silent = silent,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        localization = parseRaftNotificationLocalizationObject(localization as? JsonObject),
        deliveryId = deliveryId?.trim()?.takeIf { it.isNotEmpty() },
        phoneAlert = phoneAlert,
    )
}

private fun memberFrom(
    type: String?,
    id: String?,
    name: String?,
    diagnostics: (String) -> Unit,
): MemberProfile? {
    if (id.isNullOrBlank()) return null
    val label = name?.trim().orEmpty().ifBlank { id }
    val kind =
        type.strictMemberKindOrNull(
            source = "realtime_task_member",
            diagnostics = diagnostics,
            contract = MemberKindWireContract.InternalActor,
        ) ?: return null
    return MemberProfile(
        id = MemberId(id),
        displayName = label,
        handle = label,
        kind = kind,
        avatarLabel = label.toRaftAvatarLabel(),
        presence = Presence.Offline,
    )
}
