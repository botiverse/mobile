package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.canonical.message.MessageAggregateField
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadActionCardClosedBy
import build.raft.app.data.ThreadActionCardHandledBy
import build.raft.app.data.ThreadActionCardSeatOutcome
import build.raft.app.data.toCanonicalStickerWire
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Outcome of folding a [SyncCoreLocalMessageWrite] into the durable CanonicalMessageV2 store
 * (`dm:@artin:#189`).
 */
@RaftCoreInternalApi sealed interface CanonicalMessageV2LocalWriteResult {
    data object Disabled : CanonicalMessageV2LocalWriteResult
    data class Skipped(val reason: String) : CanonicalMessageV2LocalWriteResult
    data class Applied(val scopesUpdated: Int) : CanonicalMessageV2LocalWriteResult
    data class Failed(val reason: String) : CanonicalMessageV2LocalWriteResult
}

/**
 * Folds confirmed local message writes (`SendConfirmed`, `MessageEdited`, `MessageRetracted`,
 * `MessageHiddenForMe`) from [SyncCoreLocalMessageWriteCoordinator] directly into durable
 * [CanonicalMessageV2GenerationEngine] (`dm:@artin:#189`).
 *
 * Strictly gated by [unifiedMessageStoreEnabled]: performs zero SQLite work when disabled.
 * Optimistic pending/reverted writes stay in MMKV pending-send journal and are never written
 * to canonical V2 storage until HTTP 200 confirms a real server `(id, seq)`.
 */
@RaftCoreInternalApi class CanonicalMessageV2LocalWriteApplier(
    private val generationEngine: CanonicalMessageV2GenerationEngine,
    private val logger: (String) -> Unit = {},
) {
    suspend fun apply(
        write: SyncCoreLocalMessageWrite,
        unifiedMessageStoreEnabled: Boolean,
    ): CanonicalMessageV2LocalWriteResult {
        if (!unifiedMessageStoreEnabled) return CanonicalMessageV2LocalWriteResult.Disabled
        val partition =
            DurablePartitionKey(
                environmentId = write.owner.environmentId,
                serverId = write.owner.serverId,
                principalId = write.owner.principalId,
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            )
        val cleanChannel = write.streamChannelId.value.trim()
        if (cleanChannel.isEmpty()) {
            return CanonicalMessageV2LocalWriteResult.Skipped("blank_channel")
        }
        return try {
            when (write) {
                is SyncCoreLocalMessageWrite.OptimisticSendStaged,
                is SyncCoreLocalMessageWrite.OptimisticSendReverted ->
                    CanonicalMessageV2LocalWriteResult.Skipped("non_canonical_write")

                is SyncCoreLocalMessageWrite.MessageHiddenForMe ->
                    applyHiddenForMe(partition, cleanChannel, write)

                is SyncCoreLocalMessageWrite.MessageEdited ->
                    applyEdited(partition, cleanChannel, write)

                is SyncCoreLocalMessageWrite.MessageRetracted ->
                    applyRetracted(partition, cleanChannel, write)

                is SyncCoreLocalMessageWrite.SendConfirmed ->
                    applySendConfirmed(partition, cleanChannel, write)

                is SyncCoreLocalMessageWrite.ActionCardUpdated ->
                    applyActionCardUpdated(partition, cleanChannel, write)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (throwable: Throwable) {
            val error = throwable::class.simpleName ?: "unknown"
            logger(
                "canonical_v2_local_write outcome=failed server=${partition.serverId} " +
                    "scope=$cleanChannel kind=${write::class.simpleName} error=$error",
            )
            CanonicalMessageV2LocalWriteResult.Failed(error)
        }
    }

    private suspend fun applyHiddenForMe(
        partition: DurablePartitionKey,
        cleanChannel: String,
        write: SyncCoreLocalMessageWrite.MessageHiddenForMe,
    ): CanonicalMessageV2LocalWriteResult {
        val messageId = write.messageId.value.trim().takeIf { it.isNotEmpty() }
            ?: return CanonicalMessageV2LocalWriteResult.Skipped("blank_message_id")
        val expectedGen = generationEngine.partitionGeneration(partition)
        val kinds = generationEngine.baselinedScopeKinds(partition, cleanChannel).ifEmpty { listOf("channel") }
        var updated = 0
        val evictedAttachmentIds = LinkedHashSet<String>()
        for (kind in kinds) {
            val scope = SyncScopeKey(partition = partition, scopeId = cleanChannel, scopeKind = kind)
            generationEngine.readFactById(scope, messageId)?.envelope?.fact?.attachments?.forEach { att ->
                att.id.trim().takeIf(String::isNotEmpty)?.let(evictedAttachmentIds::add)
            }
            if (generationEngine.recordHiddenForMeOverlay(scope, messageId, expectedGen)) {
                updated += 1
            }
        }
        if (updated > 0 && evictedAttachmentIds.isNotEmpty()) {
            build.raft.app.data.runCatchingPreservingCancellation {
                build.raft.app.data.RaftImageCacheHooks.evictAttachmentImageCaches(evictedAttachmentIds)
            }
        }
        return if (updated > 0) {
            CanonicalMessageV2LocalWriteResult.Applied(updated)
        } else {
            CanonicalMessageV2LocalWriteResult.Skipped("already_hidden_or_revoked")
        }
    }

    private suspend fun applyEdited(
        partition: DurablePartitionKey,
        cleanChannel: String,
        write: SyncCoreLocalMessageWrite.MessageEdited,
    ): CanonicalMessageV2LocalWriteResult {
        val messageId = write.messageId.value.trim().takeIf { it.isNotEmpty() }
            ?: return CanonicalMessageV2LocalWriteResult.Skipped("blank_message_id")
        val expectedGen = generationEngine.partitionGeneration(partition)
        val kinds = generationEngine.baselinedScopeKinds(partition, cleanChannel)
        if (kinds.isEmpty()) return CanonicalMessageV2LocalWriteResult.Skipped("no_baselined_scope")
        val normalizedBodyRev = normalizeCanonicalBodyRevision(write.bodyRevision)
        val normalizedEditedAt = normalizeCanonicalTimestamp(write.editedAt)
        var updated = 0
        for (kind in kinds) {
            val scope = SyncScopeKey(partition = partition, scopeId = cleanChannel, scopeKind = kind)
            val committed =
                generationEngine.withScopeWriter(scope) {
                    val existing = generationEngine.readFactById(scope, messageId) ?: return@withScopeWriter false
                    // RFC 077: retraction is one-way; never rewrite a retracted message.
                    if (existing.envelope.fact.deletedAt != null) return@withScopeWriter false
                    val nextFact =
                        existing.envelope.fact.copy(
                            content = write.body,
                            bodyRevision = normalizedBodyRev ?: existing.envelope.fact.bodyRevision,
                            editedAt = normalizedEditedAt ?: existing.envelope.fact.editedAt,
                            updatedAt = normalizedEditedAt ?: existing.envelope.fact.updatedAt,
                        )
                    val nextEnvelope = existing.envelope.copy(fact = nextFact)
                    val result =
                        generationEngine.applyCoverage(
                            scope = scope,
                            envelopes = listOf(nextEnvelope),
                            coverage = null,
                            revAtRequest = generationEngine.storedLocalRev(partition),
                            userDriven = false,
                            expectedPartitionGeneration = expectedGen,
                            threadParent = scopeThreadParent(scope, existing.envelope),
                            insertOnly = false,
                            unknownFieldsByFactId =
                                if (existing.unknownFields.isEmpty()) emptyMap()
                                else mapOf(nextFact.id to existing.unknownFields),
                            runPartitionRetention = false,
                            countsAsScopeCommit = false,
                        )
                    result == CanonicalMessageV2CommitResult.Committed
                }
            if (committed) updated += 1
        }
        return if (updated > 0) {
            CanonicalMessageV2LocalWriteResult.Applied(updated)
        } else {
            CanonicalMessageV2LocalWriteResult.Skipped("fact_absent_or_unchanged")
        }
    }

    private suspend fun applyRetracted(
        partition: DurablePartitionKey,
        cleanChannel: String,
        write: SyncCoreLocalMessageWrite.MessageRetracted,
    ): CanonicalMessageV2LocalWriteResult {
        val messageId = write.messageId.value.trim().takeIf { it.isNotEmpty() }
            ?: return CanonicalMessageV2LocalWriteResult.Skipped("blank_message_id")
        val normalizedDeletedAt = normalizeCanonicalRetraction(write.deletedAt)
            ?: return CanonicalMessageV2LocalWriteResult.Skipped("missing_deleted_at")
        val expectedGen = generationEngine.partitionGeneration(partition)
        val kinds = generationEngine.baselinedScopeKinds(partition, cleanChannel)
        if (kinds.isEmpty()) return CanonicalMessageV2LocalWriteResult.Skipped("no_baselined_scope")
        var updated = 0
        for (kind in kinds) {
            val scope = SyncScopeKey(partition = partition, scopeId = cleanChannel, scopeKind = kind)
            val committed =
                generationEngine.withScopeWriter(scope) {
                    val existing = generationEngine.readFactById(scope, messageId) ?: return@withScopeWriter false
                    val nextFact =
                        existing.envelope.fact.copy(
                            content = "",
                            attachments = emptyList(),
                            reactions = emptyList(),
                            deletedAt = existing.envelope.fact.deletedAt ?: normalizedDeletedAt,
                        )
                    val nextEnvelope = existing.envelope.copy(fact = nextFact)
                    val result =
                        generationEngine.applyCoverage(
                            scope = scope,
                            envelopes = listOf(nextEnvelope),
                            coverage = null,
                            revAtRequest = generationEngine.storedLocalRev(partition),
                            userDriven = false,
                            expectedPartitionGeneration = expectedGen,
                            threadParent = scopeThreadParent(scope, existing.envelope),
                            insertOnly = false,
                            unknownFieldsByFactId = emptyMap(),
                            runPartitionRetention = false,
                            countsAsScopeCommit = false,
                        )
                    result == CanonicalMessageV2CommitResult.Committed
                }
            if (committed) updated += 1
        }
        return if (updated > 0) {
            CanonicalMessageV2LocalWriteResult.Applied(updated)
        } else {
            CanonicalMessageV2LocalWriteResult.Skipped("fact_absent_or_unchanged")
        }
    }

    private suspend fun applySendConfirmed(
        partition: DurablePartitionKey,
        cleanChannel: String,
        write: SyncCoreLocalMessageWrite.SendConfirmed,
    ): CanonicalMessageV2LocalWriteResult {
        val message = write.message
        if (write.hasUnmodeledActionMetadata || message.messageType != MessageType.Chat || message.forwardBundle != null) {
            return CanonicalMessageV2LocalWriteResult.Skipped("unsupported_local_send_metadata")
        }
        val messageId = message.id.value.trim().takeIf { it.isNotEmpty() }
            ?: return CanonicalMessageV2LocalWriteResult.Skipped("blank_message_id")
        val seq = message.seq?.takeIf { it > 0L }
            ?: return CanonicalMessageV2LocalWriteResult.Skipped("missing_seq")
        val createdAt = normalizeCanonicalTimestamp(message.timestampLabel)
            ?: return CanonicalMessageV2LocalWriteResult.Skipped("invalid_created_at")
        val expectedGen = generationEngine.partitionGeneration(partition)
        val kinds = generationEngine.baselinedScopeKinds(partition, cleanChannel)
        if (kinds.isEmpty()) return CanonicalMessageV2LocalWriteResult.Skipped("no_baselined_scope")

        var updated = 0
        for (kind in kinds) {
            val scope = SyncScopeKey(partition = partition, scopeId = cleanChannel, scopeKind = kind)
            val committed =
                generationEngine.withScopeWriter(scope) {
                    val contextAndParent =
                        buildContextAndParent(
                            partition = partition,
                            scope = scope,
                            cleanChannel = cleanChannel,
                            write = write,
                        ) ?: return@withScopeWriter false
                    val fact =
                        CanonicalMessageNodeV2(
                            id = messageId,
                            seq = seq,
                            senderType = message.author.kind.toCanonicalSenderType(),
                            senderId = message.author.id.value.trim().ifEmpty { partition.principalId },
                            content = message.body,
                            messageType = "chat",
                            createdAt = createdAt,
                            randomId = write.randomId?.trim()?.takeIf { it.isNotEmpty() },
                            senderName = message.author.displayName.ifBlank { message.author.handle }.ifBlank { "Member" },
                            senderMembershipStatus = message.senderMembershipStatus,
                            mentions = message.mentions.map { CanonicalMentionV2(id = it.id, name = it.name, type = it.type) },
                            attachments = message.attachments.map {
                                CanonicalAttachmentV2(
                                    id = it.id.value,
                                    filename = it.name,
                                    mimeType = it.mimeType,
                                    sizeBytes = it.sizeBytes,
                                    width = it.width,
                                    height = it.height,
                                    thumbnailUrl = it.thumbnailUrl,
                                    hasThumbnail = it.hasThumbnail,
                                    presentation = it.presentation,
                                    sticker = it.sticker?.toCanonicalStickerWire(),
                                    videoEncoding = it.videoEncoding,
                                )
                            },
                        )
                    val envelope =
                        CanonicalMessageEnvelopeV2(
                            fact = fact,
                            context = contextAndParent.context,
                            replyMembership = contextAndParent.replyMembership,
                        )
                    val result =
                        generationEngine.applyCoverage(
                            scope = scope,
                            envelopes = listOf(envelope),
                            coverage = null,
                            revAtRequest = generationEngine.storedLocalRev(partition),
                            userDriven = false,
                            expectedPartitionGeneration = expectedGen,
                            threadParent = contextAndParent.threadParent,
                            insertOnly = true,
                            unknownFieldsByFactId = mapOf(messageId to CONFIRMED_LOCAL_SEND_UNKNOWN_AGGREGATES),
                            runPartitionRetention = false,
                            countsAsScopeCommit = false,
                        )
                    result == CanonicalMessageV2CommitResult.Committed
                }
            if (committed) updated += 1
        }
        return if (updated > 0) {
            CanonicalMessageV2LocalWriteResult.Applied(updated)
        } else {
            CanonicalMessageV2LocalWriteResult.Skipped("scope_not_writable")
        }
    }

    private suspend fun applyActionCardUpdated(
        partition: DurablePartitionKey,
        cleanChannel: String,
        write: SyncCoreLocalMessageWrite.ActionCardUpdated,
    ): CanonicalMessageV2LocalWriteResult {
        val messageId = write.messageId.value.trim().takeIf { it.isNotEmpty() }
            ?: return CanonicalMessageV2LocalWriteResult.Skipped("blank_message_id")
        val candidateChannels =
            listOfNotNull(
                cleanChannel,
                write.parentChannelId?.value?.trim()?.takeIf { it.isNotEmpty() },
            ).distinct()
        val expectedGen = generationEngine.partitionGeneration(partition)
        var anyBaselined = false
        var updated = 0
        for (channelId in candidateChannels) {
            val kinds = generationEngine.baselinedScopeKinds(partition, channelId)
            if (kinds.isEmpty()) continue
            anyBaselined = true
            for (kind in kinds) {
                val scope = SyncScopeKey(partition = partition, scopeId = channelId, scopeKind = kind)
                val committed =
                    generationEngine.withScopeWriter(scope) {
                        val existing = generationEngine.readFactById(scope, messageId) ?: return@withScopeWriter false
                        if (existing.envelope.fact.deletedAt != null) return@withScopeWriter false
                        val existingCard =
                            existing.envelope.fact.actionMetadata
                                ?.takeIf { it.canonicalActionMetadataKindOrNull() == "action-card" }
                                ?: return@withScopeWriter false
                        val nextCard = mergeThreadActionCard(existingCard, write.card)
                        if (nextCard == existingCard) return@withScopeWriter false
                        val nextFact = existing.envelope.fact.copy(actionMetadata = nextCard)
                        val nextEnvelope = existing.envelope.copy(fact = nextFact)
                        val result =
                            generationEngine.applyCoverage(
                                scope = scope,
                                envelopes = listOf(nextEnvelope),
                                coverage = null,
                                revAtRequest = generationEngine.storedLocalRev(partition),
                                userDriven = false,
                                expectedPartitionGeneration = expectedGen,
                                threadParent = scopeThreadParent(scope, existing.envelope),
                                insertOnly = false,
                                unknownFieldsByFactId =
                                    if (existing.unknownFields.isEmpty()) emptyMap()
                                    else mapOf(nextFact.id to existing.unknownFields),
                                runPartitionRetention = false,
                                countsAsScopeCommit = false,
                            )
                        result == CanonicalMessageV2CommitResult.Committed
                    }
                if (committed) updated += 1
            }
        }
        return when {
            updated > 0 -> CanonicalMessageV2LocalWriteResult.Applied(updated)
            !anyBaselined -> CanonicalMessageV2LocalWriteResult.Skipped("no_baselined_scope")
            else -> CanonicalMessageV2LocalWriteResult.Skipped("fact_absent_or_unchanged")
        }
    }

    private fun mergeThreadActionCard(
        existing: JsonObject,
        incoming: ThreadActionCard,
    ): JsonObject {
        fun existingString(key: String): String? =
            (existing[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        fun existingInt(key: String): Int? =
            (existing[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull()
        fun existingBoolean(key: String): Boolean? =
            (existing[key] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

        val existingState = existingString("state")?.takeIf { it.isNotBlank() } ?: "prepared"
        val existingVer = existingInt("confirmationVersion")?.takeIf { it >= 0 }
        val incomingStateRaw = incoming.state.trim().takeIf { it.isNotEmpty() } ?: existingState
        val incomingVer = incoming.confirmationVersion?.takeIf { it >= 0 }
        if (
            build.raft.messagesync.core.isRegressingActionCardState(
                storedState = existingState,
                incomingState = incomingStateRaw,
                storedConfirmationVersion = existingVer,
                incomingConfirmationVersion = incomingVer,
            )
        ) {
            return existing
        }
        val nextState = incomingStateRaw
        val isLegitimateReopen =
            existingState.lowercase() in LOCAL_WRITE_TERMINAL_STATES &&
                nextState.lowercase() !in LOCAL_WRITE_TERMINAL_STATES
        val nextExecutedAt =
            incoming.executedAt?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (isLegitimateReopen) null else existingString("executedAt")
        val nextExecutedByUserName =
            incoming.executedByUserName?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (isLegitimateReopen) null else existingString("executedByUserName")
        val nextExecutedByUserId =
            incoming.executedByUserId?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (isLegitimateReopen) null else existingString("executedByUserId")
        val nextSourceServerId =
            incoming.sourceServerId?.trim()?.takeIf { it.isNotEmpty() } ?: existingString("sourceServerId")
        val nextTargetServerName =
            incoming.targetServerName?.trim()?.takeIf { it.isNotEmpty() } ?: existingString("targetServerName")
        val nextConfirmationVersion = listOfNotNull(incomingVer, existingVer).maxOrNull()
        val nextPresentation = mergeActionCardPresentation(existing["presentation"] as? JsonObject, incoming)
        val incomingResultKind = incoming.resultKind?.trim()?.takeIf { it.isNotEmpty() }
        val nextResultObj: JsonObject? =
            if (incomingResultKind == null) {
                // Preserve existing opaque result verbatim when incoming carries no result update.
                null
            } else {
                val existingResultObj = existing["result"] as? JsonObject
                val existingResult =
                    existingResultObj?.let { rawResult ->
                        runCatching {
                            ACTION_CARD_WRITE_JSON.decodeFromJsonElement(CanonicalActionCardResultV2.serializer(), rawResult)
                        }.getOrNull()
                    }
                val encodedNext =
                    mergeActionCardResult(existingResult, incoming)?.let { res ->
                        ACTION_CARD_WRITE_JSON.encodeToJsonElement(CanonicalActionCardResultV2.serializer(), res).jsonObject
                    }
                if (encodedNext == null) {
                    null
                } else {
                    val existingKind = (existingResultObj?.get("kind") as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (existingResultObj != null && existingKind == incomingResultKind) {
                        JsonObject(
                            LinkedHashMap<String, JsonElement>(existingResultObj.size + encodedNext.size).apply {
                                putAll(existingResultObj)
                                encodedNext.forEach { (k, v) -> if (v !is JsonNull) put(k, v) }
                            },
                        )
                    } else {
                        encodedNext
                    }
                }
            }
        val nextExpiresAt = incoming.expiresAt?.trim()?.takeIf { it.isNotEmpty() } ?: existingString("expiresAt")
        val nextRequesterUserId =
            incoming.requesterUserId?.trim()?.takeIf { it.isNotEmpty() } ?: existingString("requesterUserId")
        val nextRequesterAgentId =
            incoming.requesterAgentId?.trim()?.takeIf { it.isNotEmpty() } ?: existingString("requesterAgentId")
        val nextAnswererCanClose =
            if (nextState.equals("prepared", ignoreCase = true)) {
                incoming.answererCanClose.takeIf { it } ?: existingBoolean("answererCanClose")
            } else {
                null
            }
        val nextClosedAt =
            incoming.closedAt?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (isLegitimateReopen) null else existingString("closedAt")
        val nextClosedBy =
            incoming.closedBy?.let { closedBy ->
                runCatching {
                    ACTION_CARD_WRITE_JSON.encodeToJsonElement(ThreadActionCardClosedBy.serializer(), closedBy).jsonObject
                }.getOrNull()
            } ?: if (isLegitimateReopen) null else (existing["closedBy"] as? JsonObject)
        val nextHandledBy =
            incoming.handledBy?.let { handledBy ->
                runCatching {
                    ACTION_CARD_WRITE_JSON.encodeToJsonElement(ThreadActionCardHandledBy.serializer(), handledBy).jsonObject
                }.getOrNull()
            } ?: if (isLegitimateReopen) null else (existing["handledBy"] as? JsonObject)
        val nextSeatOutcome =
            incoming.seatOutcome?.toWireJsonObject()
                ?: if (isLegitimateReopen) null else (existing["seatOutcome"] as? JsonObject)

        val merged = LinkedHashMap<String, JsonElement>(existing.size + 12)
        existing.forEach { (k, v) -> merged[k] = v }
        merged["state"] = JsonPrimitive(nextState)
        if (nextExecutedAt != null) merged["executedAt"] = JsonPrimitive(nextExecutedAt) else if (isLegitimateReopen) merged.remove("executedAt")
        if (nextExecutedByUserName != null) merged["executedByUserName"] = JsonPrimitive(nextExecutedByUserName) else if (isLegitimateReopen) merged.remove("executedByUserName")
        if (nextExecutedByUserId != null) merged["executedByUserId"] = JsonPrimitive(nextExecutedByUserId) else if (isLegitimateReopen) merged.remove("executedByUserId")
        if (nextResultObj != null) {
            merged["result"] = nextResultObj
        } else if (isLegitimateReopen) {
            merged.remove("result")
        }
        if (nextSourceServerId != null) merged["sourceServerId"] = JsonPrimitive(nextSourceServerId)
        if (nextTargetServerName != null) merged["targetServerName"] = JsonPrimitive(nextTargetServerName)
        if (nextConfirmationVersion != null) merged["confirmationVersion"] = JsonPrimitive(nextConfirmationVersion)
        if (nextPresentation != null) merged["presentation"] = nextPresentation
        if (nextExpiresAt != null) merged["expiresAt"] = JsonPrimitive(nextExpiresAt)
        if (nextRequesterUserId != null) merged["requesterUserId"] = JsonPrimitive(nextRequesterUserId)
        if (nextRequesterAgentId != null) merged["requesterAgentId"] = JsonPrimitive(nextRequesterAgentId)
        if (nextAnswererCanClose != null) {
            merged["answererCanClose"] = JsonPrimitive(nextAnswererCanClose)
        } else {
            merged.remove("answererCanClose")
        }
        if (nextClosedAt != null) merged["closedAt"] = JsonPrimitive(nextClosedAt) else if (isLegitimateReopen) merged.remove("closedAt")
        if (nextClosedBy != null) merged["closedBy"] = nextClosedBy else if (isLegitimateReopen) merged.remove("closedBy")
        if (nextHandledBy != null) merged["handledBy"] = nextHandledBy else if (isLegitimateReopen) merged.remove("handledBy")
        if (nextSeatOutcome != null) merged["seatOutcome"] = nextSeatOutcome else if (isLegitimateReopen) merged.remove("seatOutcome")
        return JsonObject(merged)
    }

    private fun mergeActionCardPresentation(
        existing: JsonObject?,
        incoming: ThreadActionCard,
    ): JsonObject? {
        val parsedCard =
            incoming.presentationCardJson
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { raw -> runCatching { ACTION_CARD_WRITE_JSON.parseToJsonElement(raw) }.getOrNull() }
        val title = incoming.presentationTitle?.trim()?.takeIf { it.isNotEmpty() }
        val confirmLabel = incoming.presentationConfirmLabel?.trim()?.takeIf { it.isNotEmpty() }
        val warning = incoming.presentationWarning?.trim()?.takeIf { it.isNotEmpty() }
        if (existing == null && parsedCard == null && title == null && confirmLabel == null && warning == null && !incoming.genericApprovalAllowed) {
            return null
        }
        val merged = LinkedHashMap<String, JsonElement>()
        if (existing != null) merged.putAll(existing)
        if (title != null) merged["title"] = JsonPrimitive(title)
        if (confirmLabel != null) merged["confirmLabel"] = JsonPrimitive(confirmLabel)
        if (warning != null) merged["warning"] = JsonPrimitive(warning)
        if (incoming.genericApprovalAllowed && !merged.containsKey("genericApprovalAllowed")) {
            merged["genericApprovalAllowed"] = JsonPrimitive(true)
        }
        if (parsedCard != null) merged["card"] = parsedCard
        return if (merged.isEmpty()) existing else JsonObject(merged)
    }

    private fun mergeActionCardResult(
        existing: CanonicalActionCardResultV2?,
        incoming: ThreadActionCard,
    ): CanonicalActionCardResultV2? {
        val kind = incoming.resultKind?.trim()?.takeIf { it.isNotEmpty() } ?: return existing
        val sameKind = existing?.takeIf { it.kind == kind }
        val allowed = CANONICAL_ACTION_CARD_RESULT_KEYS_BY_KIND[kind].orEmpty()
        fun optStr(key: String, incomingVal: String?, existingVal: String?): String? =
            if (key in allowed) {
                incomingVal?.trim()?.takeIf { it.isNotEmpty() } ?: existingVal
            } else {
                null
            }
        val incomingResultId = incoming.resultId?.trim()?.takeIf { it.isNotEmpty() }
        val incomingResultName = incoming.resultName?.trim()?.takeIf { it.isNotEmpty() }
        val isEntityKind = kind == "channel" || kind == "agent"
        val isChannelMembers = kind == "channel-members"
        val isOwnerRecovery = kind == "integration-app-owner-recovery"
        val isClientResultKind = !isEntityKind && !isChannelMembers && !isOwnerRecovery && kind != "mcp-connection"
        return CanonicalActionCardResultV2(
            kind = kind,
            id = if (isEntityKind) (incomingResultId ?: sameKind?.id) else sameKind?.id,
            name = if (isEntityKind) (incomingResultName ?: sameKind?.name) else sameKind?.name,
            channelId = if (isChannelMembers) (incomingResultId ?: sameKind?.channelId) else sameKind?.channelId,
            channelName =
                if (isChannelMembers) {
                    incoming.resultChannelName?.trim()?.takeIf { it.isNotEmpty() } ?: sameKind?.channelName
                } else {
                    sameKind?.channelName
                },
            addedHumanIds =
                if (isChannelMembers) {
                    incoming.resultAddedHumanIds.ifEmpty { sameKind?.addedHumanIds.orEmpty() }
                } else {
                    sameKind?.addedHumanIds.orEmpty()
                },
            addedAgentIds =
                if (isChannelMembers) {
                    incoming.resultAddedAgentIds.ifEmpty { sameKind?.addedAgentIds.orEmpty() }
                } else {
                    sameKind?.addedAgentIds.orEmpty()
                },
            mode = optStr("mode", null, sameKind?.mode),
            requestId = optStr("requestId", incoming.requestId, sameKind?.requestId),
            grantId = optStr("grantId", null, sameKind?.grantId),
            mcpServerId = optStr("mcpServerId", incoming.mcpServerId, sameKind?.mcpServerId),
            serverId = optStr("serverId", null, sameKind?.serverId),
            agentId =
                optStr(
                    "agentId",
                    incoming.agentId ?: if (kind == "mcp-connection") incomingResultId else null,
                    sameKind?.agentId,
                ),
            agentName = optStr("agentName", incoming.agentName, sameKind?.agentName),
            clientId =
                optStr(
                    "clientId",
                    incoming.clientId ?: if (isClientResultKind) incomingResultId else null,
                    sameKind?.clientId,
                ),
            clientKey = optStr("clientKey", incoming.clientKey, sameKind?.clientKey),
            clientName =
                optStr(
                    "clientName",
                    incoming.clientName ?: if (isClientResultKind) incomingResultName else null,
                    sameKind?.clientName,
                ),
            ownerAgentId =
                optStr(
                    "ownerAgentId",
                    if (isOwnerRecovery) incomingResultId else null,
                    sameKind?.ownerAgentId,
                ),
            ownerAgentName =
                optStr(
                    "ownerAgentName",
                    if (isOwnerRecovery) incomingResultName else null,
                    sameKind?.ownerAgentName,
                ),
            returnUrl = optStr("returnUrl", null, sameKind?.returnUrl),
            homepageUrl = optStr("homepageUrl", null, sameKind?.homepageUrl),
            agentManifestUrl = optStr("agentManifestUrl", null, sameKind?.agentManifestUrl),
            setupUrl = optStr("setupUrl", incoming.resultSetupUrl, sameKind?.setupUrl),
            setupDescription = optStr("setupDescription", null, sameKind?.setupDescription),
            scopes =
                if ("scopes" in allowed) {
                    incoming.scopes.takeIf { it.isNotEmpty() } ?: sameKind?.scopes
                } else {
                    null
                },
            unsafeDemoUrlOverride = if ("unsafeDemoUrlOverride" in allowed) sameKind?.unsafeDemoUrlOverride else null,
            ticketId = optStr("ticketId", incoming.resultTicketId, sameKind?.ticketId),
            reference = optStr("reference", null, sameKind?.reference),
            source = optStr("source", incoming.resultSource, sameKind?.source),
            targetMachineId = optStr("targetMachineId", incoming.resultTargetMachineId, sameKind?.targetMachineId),
            addresses = if ("addresses" in allowed) (incoming.resultAddresses ?: sameKind?.addresses) else null,
            batchId = optStr("batchId", incoming.batchId, sameKind?.batchId),
            state = optStr("state", incoming.resultBatchState, sameKind?.state),
            outcome = optStr("outcome", incoming.resultOutcome, sameKind?.outcome),
        )
    }

    private suspend fun buildContextAndParent(
        partition: DurablePartitionKey,
        scope: SyncScopeKey,
        cleanChannel: String,
        write: SyncCoreLocalMessageWrite.SendConfirmed,
    ): LocalSendContextAndParent? {
        return when (scope.scopeKind) {
            "channel" ->
                LocalSendContextAndParent(
                    context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Channel(partition.serverId, cleanChannel)),
                    replyMembership = null,
                    threadParent = null,
                )

            "private" ->
                LocalSendContextAndParent(
                    context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Private(partition.serverId, cleanChannel)),
                    replyMembership = null,
                    threadParent = null,
                )

            "dm" ->
                LocalSendContextAndParent(
                    context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.DirectMessage(partition.serverId, cleanChannel)),
                    replyMembership = null,
                    threadParent = null,
                )

            "joint" ->
                LocalSendContextAndParent(
                    context = CanonicalConversationContextV2.TopLevel(TopLevelScopeRefV2.Joint(partition.serverId, cleanChannel)),
                    replyMembership = null,
                    threadParent = null,
                )

            CANONICAL_MESSAGE_V2_TASK_SCOPE_KIND -> {
                val parentScopeId =
                    write.parentChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }
                        ?: generationEngine.storedCursor(scope)?.parentScopeId?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return null
                LocalSendContextAndParent(
                    context =
                        CanonicalConversationContextV2.TopLevel(
                            TopLevelScopeRefV2.Task(
                                serverId = partition.serverId,
                                scopeId = cleanChannel,
                                parentScopeId = parentScopeId,
                            ),
                        ),
                    replyMembership = null,
                    threadParent = null,
                )
            }

            "thread" -> {
                val cursor = generationEngine.storedCursor(scope) ?: return null
                val parentKind = cursor.parentScopeKind?.takeIf { it in CANONICAL_MESSAGE_V2_REPLY_PARENT_SCOPE_KINDS } ?: return null
                val parentId = cursor.parentScopeId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                val rootId = cursor.rootMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                val parentTopLevel = topLevelScopeRefOrNull(parentKind, partition.serverId, parentId) ?: return null
                val replyScope = ReplyScopeRefV2(partition.serverId, cleanChannel)
                val rootMessageRef = MessageRefV2(partition.serverId, rootId)
                LocalSendContextAndParent(
                    context =
                        CanonicalConversationContextV2.Thread(
                            replyScope = replyScope,
                            parentTopLevelScope = parentTopLevel,
                            rootMessageRef = rootMessageRef,
                        ),
                    replyMembership =
                        ReplyMembershipV2(
                            root = rootMessageRef,
                            parentScope = replyScope,
                        ),
                    threadParent =
                        CanonicalMessageV2ThreadParent(
                            parentScopeKind = parentKind,
                            parentScopeId = parentId,
                            rootMessageId = rootId,
                        ),
                )
            }

            else -> null
        }
    }

    private fun scopeThreadParent(
        scope: SyncScopeKey,
        envelope: CanonicalMessageEnvelopeV2,
    ): CanonicalMessageV2ThreadParent? {
        if (scope.scopeKind != "thread") return null
        val threadContext = envelope.context as? CanonicalConversationContextV2.Thread ?: return null
        val parentKind =
            when (threadContext.parentTopLevelScope) {
                is TopLevelScopeRefV2.Channel -> "channel"
                is TopLevelScopeRefV2.Private -> "private"
                is TopLevelScopeRefV2.DirectMessage -> "dm"
                is TopLevelScopeRefV2.Joint -> "joint"
                is TopLevelScopeRefV2.Task -> return null
            }
        return CanonicalMessageV2ThreadParent(
            parentScopeKind = parentKind,
            parentScopeId = threadContext.parentTopLevelScope.scopeId,
            rootMessageId = threadContext.rootMessageRef.messageId,
        )
    }

    private fun topLevelScopeRefOrNull(
        scopeKind: String,
        serverId: String,
        scopeId: String,
    ): TopLevelScopeRefV2? =
        when (scopeKind) {
            "channel" -> TopLevelScopeRefV2.Channel(serverId, scopeId)
            "private" -> TopLevelScopeRefV2.Private(serverId, scopeId)
            "dm" -> TopLevelScopeRefV2.DirectMessage(serverId, scopeId)
            "joint" -> TopLevelScopeRefV2.Joint(serverId, scopeId)
            else -> null
        }

    private data class LocalSendContextAndParent(
        val context: CanonicalConversationContextV2,
        val replyMembership: ReplyMembershipV2?,
        val threadParent: CanonicalMessageV2ThreadParent?,
    )

    private companion object {
        val ACTION_CARD_WRITE_JSON: Json = Json { ignoreUnknownKeys = true }
        val LOCAL_WRITE_TERMINAL_STATES: Set<String> =
            setOf("executed", "closed", "withdrawn", "expired", "declined")

        // Confirmed local HTTP send populates core message fields plus attachments, mentions, and
        // membership status from the HTTP 200 response; only the two V2-allowed partial aggregates
        // (SenderDescription, Reactions) remain unknown so SqlDelightCanonicalMessageV2Store accepts
        // the write and a subsequent WS echo or HTTP snapshot fills them in cleanly.
        val CONFIRMED_LOCAL_SEND_UNKNOWN_AGGREGATES: Set<MessageAggregateField> =
            CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES.toSet()
    }
}

private fun ThreadActionCardSeatOutcome.toWireJsonObject(): JsonObject =
    when (this) {
        is ThreadActionCardSeatOutcome.Invites ->
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("invites"),
                    "sent" to JsonPrimitive(sent),
                    "failed" to JsonPrimitive(failed),
                ),
            )
        is ThreadActionCardSeatOutcome.Promoted ->
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("promoted"),
                    "name" to JsonPrimitive(name),
                    "role" to JsonPrimitive(role),
                ),
            )
        is ThreadActionCardSeatOutcome.ReadyAgentCreate ->
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("ready"),
                    "purpose" to JsonPrimitive("agent:create"),
                    "name" to JsonPrimitive(name),
                ),
            )
        ThreadActionCardSeatOutcome.ReadyAssistantCreate ->
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("ready"),
                    "purpose" to JsonPrimitive("assistant:create"),
                ),
            )
        is ThreadActionCardSeatOutcome.ReadyInvite ->
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("ready"),
                    "purpose" to JsonPrimitive("invite"),
                    "count" to JsonPrimitive(count),
                ),
            )
        is ThreadActionCardSeatOutcome.ReadyMemberPromote ->
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("ready"),
                    "purpose" to JsonPrimitive("member:promote"),
                    "name" to JsonPrimitive(name),
                    "role" to JsonPrimitive(role),
                ),
            )
        ThreadActionCardSeatOutcome.ReadyJoin ->
            JsonObject(
                mapOf(
                    "kind" to JsonPrimitive("ready"),
                    "purpose" to JsonPrimitive("join"),
                ),
            )
        ThreadActionCardSeatOutcome.RequesterCannot ->
            JsonObject(mapOf("kind" to JsonPrimitive("requester_cannot")))
        ThreadActionCardSeatOutcome.NotNeeded ->
            JsonObject(mapOf("kind" to JsonPrimitive("not_needed")))
    }

private fun MemberKind.toCanonicalSenderType(): String =
    when (this) {
        MemberKind.Agent -> "agent"
        MemberKind.System -> "system"
        MemberKind.Human,
        MemberKind.External -> "user"
    }
