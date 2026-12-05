package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.canonical.message.MessageAggregateField
import build.raft.app.model.MemberKind
import kotlinx.coroutines.CancellationException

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
        for (kind in kinds) {
            val scope = SyncScopeKey(partition = partition, scopeId = cleanChannel, scopeKind = kind)
            if (generationEngine.recordHiddenForMeOverlay(scope, messageId, expectedGen)) {
                updated += 1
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
                LocalSendContextAndParent(
                    context =
                        CanonicalConversationContextV2.Thread(
                            replyScope = ReplyScopeRefV2(partition.serverId, cleanChannel),
                            parentTopLevelScope = parentTopLevel,
                            rootMessageRef = MessageRefV2(partition.serverId, rootId),
                        ),
                    replyMembership =
                        ReplyMembershipV2(
                            root = MessageRefV2(partition.serverId, rootId),
                            parentScope = ReplyScopeRefV2(partition.serverId, parentId),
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
        // Confirmed local HTTP send returns core message text/id/seq/author, while optional
        // aggregates (attachments/reactions/mentions/sender profile metadata/action metadata)
        // are marked unknown so a richer WS echo or HTTP snapshot fills them in cleanly.
        val CONFIRMED_LOCAL_SEND_UNKNOWN_AGGREGATES: Set<MessageAggregateField> =
            setOf(
                MessageAggregateField.SenderDescription,
                MessageAggregateField.SenderMembershipStatus,
                MessageAggregateField.Mentions,
                MessageAggregateField.Attachments,
                MessageAggregateField.Reactions,
                MessageAggregateField.ActionMetadata,
            )
    }
}

private fun MemberKind.toCanonicalSenderType(): String =
    when (this) {
        MemberKind.Agent -> "agent"
        MemberKind.System -> "system"
        MemberKind.Human,
        MemberKind.External -> "user"
    }
