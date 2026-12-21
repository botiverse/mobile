package build.raft.app.thread

import build.raft.designsystem.haptics.RaftHaptics
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.SharedThreadComposerDraftIntent
import build.raft.app.SharedThreadComposerDraftViewModel
import build.raft.app.ThreadSendAttemptState
import build.raft.app.base.BridgeModule
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SharedHomeStore
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.ThreadApiResult
import build.raft.app.data.ThreadPendingSendInFlightRegistry
import build.raft.app.data.hasUnmodeledLocalSendMetadata
import build.raft.app.data.ownSentConversationIds
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.data.toDomainAttachment
import build.raft.app.data.toMessageDelegatedBy
import build.raft.app.data.toMessageMentions
import build.raft.app.isPendingSendEquivalentTo
import build.raft.app.messages
import build.raft.app.model.AvatarReference
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.network.RaftRequestTimeoutException
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalMessageWriteCoordinator
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.threadFailureReasonMessage
import build.raft.app.threadSendExceptionErrorCode
import build.raft.app.threadSendExceptionErrorMessage
import build.raft.app.threadSendFailureErrorCode
import build.raft.app.threadSendShouldSilentlyRetry
import kotlin.time.TimeSource
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val ThreadSendSilentRetryDelayMs = 900L
private const val ThreadSendMaxSilentRetries = 2

// task #1134: a send request whose socket stays open without a response beyond this bound is
// treated as a timeout so the row converges to failed + retry instead of hanging in "发送中"
// forever. Client-side cancellation may still leave a committed server request; the journaled
// randomId makes the follow-up retry idempotent server-side.
private const val ThreadSendRequestTimeoutMs = 30_000L

/**
 * The pending local message send: what used to be `sendPendingLocalMessage`, a local function of
 * `SharedThreadRouteContentContent`, moved verbatim with the constants only it reads. Built every
 * composition with that composition's values, as the local function captured them.
 */
internal class ThreadRoutePendingSender(
    private val bridge: BridgeModule,
    private val threadViewModel: SharedThreadViewModel,
    private val currentSession: StoredAuthSession?,
    private val threadSendScope: CoroutineScope,
    private val dataSource: SharedThreadDataSource,
    private val composerDraftViewModel: SharedThreadComposerDraftViewModel,
    private val sharedHomeStore: SharedHomeStore?,
    private val serverMembersStore: SharedServerMembersStore?,
    private val threadMembersServerId: ServerId?,
    private val coroutineScope: CoroutineScope,
    /** A send the server refuses after the finger left buzzes result(false) (#proj-mobile #467). */
    private val haptics: RaftHaptics? = null,
    /** Where [haptics] plays: the send runs on [threadSendScope] (Default), and iOS plays only on main. */
    private val hapticsContext: CoroutineContext = Dispatchers.Main,
    /** Localized copy shown when `POST /messages` meets `503 primary_unavailable` (#proj-deploy:#50). */
    private val writeUnconfirmedLabel: String = "",
    /** Sync Core local-write coordinator (`dm:@artin:#188`): projects local sends to Activity at 0ms. */
    private val localMessageWriteCoordinator: SyncCoreLocalMessageWriteCoordinator? = null,
) {
    fun sendPendingLocalMessage(
        localMessageId: String,
        context: RaftThreadPendingSendContext,
        startedFromComposer: Boolean,
        authority: ThreadLocalSendAuthority
    ) {
        val sendBasePayload = threadViewModel.state.value.payload
        val sendProvenance = authority.provenance
        val sendRoute = authority.route
        val localMessage =
            sendBasePayload.messages.firstOrNull { it.id == localMessageId }
                ?: buildThreadPendingSendMessage(
                    localMessageId = localMessageId,
                    context = context,
                    session = currentSession,
                    timestampLabel = buildThreadPendingSendTimestampLabel(bridge, sendBasePayload.nowEpochMillis)
                )
        val sendStartedAt = TimeSource.Monotonic.markNow()
        bridge.performanceMarker(
            phase = "composer_send",
            routeName = "kuikly_thread",
            event = "start",
            threadId = context.channelId,
            metadata =
                mapOf(
                    "asTask" to context.asTask.toString(),
                    "attachments" to context.attachmentIds.size.toString(),
                    "hasText" to context.body.isNotBlank().toString(),
                    "bodyLength" to context.body.length.toString()
                )
        )
        val localWriteOwner =
            SyncCoreLocalWriteOwner.orNull(
                environmentId = sendProvenance.environmentId,
                serverId = sendProvenance.serverId,
                principalId = sendProvenance.principalId.ifBlank { currentSession?.user?.id.orEmpty() },
            )
        val optimisticStreamChannelId =
            (context.streamChannelId?.takeIf { it.isNotBlank() } ?: context.channelId)
                .trim()
                .takeIf { it.isNotEmpty() }
                ?.let(::ChannelId)
        val optimisticAuthor =
            currentSession?.user?.let { user ->
                MemberProfile(
                    id = MemberId(user.id),
                    displayName = localMessage.authorName.ifBlank { user.bestDisplayName },
                    handle = user.name?.takeIf { it.isNotBlank() } ?: user.bestDisplayName,
                    kind = MemberKind.Human,
                    avatar = AvatarReference.fromWireValue(localMessage.avatarWireValue ?: user.avatarUrl),
                )
            }
        if (localWriteOwner != null && optimisticStreamChannelId != null && optimisticAuthor != null) {
            localMessageWriteCoordinator?.publish(
                SyncCoreLocalMessageWrite.OptimisticSendStaged(
                    owner = localWriteOwner,
                    streamChannelId = optimisticStreamChannelId,
                    localMessageId = localMessageId,
                    randomId = context.randomId.orEmpty(),
                    body = localMessage.body,
                    timestampLabel = localMessage.timestampLabel,
                    author = optimisticAuthor,
                    parentChannelId =
                        sendBasePayload.parentChannelId
                            ?.takeIf { it.isNotBlank() && sendRoute.surfaceKind == RaftThreadSurfaceKind.ReplyThread }
                            ?.let(::ChannelId),
                    parentMessageId = context.parentMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
                )
            )
        }
        // Registers this send's randomId with the process-wide in-flight fence BEFORE the job
        // starts, so the pending-send drainer never treats a journaled row as orphaned while an
        // attempt owns it. invokeOnCompletion covers every return/cancellation path.
        ThreadPendingSendInFlightRegistry.begin(context.randomId)
        threadSendScope.launch {
            fun sendAuthorityStillCurrent(): Boolean =
                dataSource.isCurrentReplyCacheProvenanceForLocalSend(sendProvenance) &&
                    threadViewModel.state.value.payload
                        .resolveThreadRouteIdentity()
                        .isPendingSendEquivalentTo(sendRoute)

            if (!sendAuthorityStillCurrent()) {
                bridge.logWarn(
                    "thread_send_drop localMessageId=$localMessageId " +
                        "channelId=${context.channelId} reason=owner_changed_before_request"
                )
                return@launch
            }

            suspend fun markFailed(errorCode: String?, errorMessage: String? = null) {
                threadViewModel.accept(
                    SharedThreadIntent.ApplyLocalSendFailure(
                        messageId = localMessageId,
                        errorCode = errorCode,
                        errorMessage = errorMessage,
                        expectedProvenance = sendProvenance,
                        expectedRoute = sendRoute,
                        randomId = context.randomId,
                    )
                )
                if (startedFromComposer && sendAuthorityStillCurrent()) {
                    composerDraftViewModel.dispatch(SharedThreadComposerDraftIntent.CompleteInlineSendFailure)
                }
                // The failed row shows now: a refusal (blocked, no permission, a quota) buzzes, on
                // the main thread; network trouble retries by itself and stays silent.
                if (threadSendFailureBuzzes(errorCode) && sendAuthorityStillCurrent()) {
                    haptics?.resultOnMain(false, hapticsContext)
                }
            }

            suspend fun keepSendingUnconfirmed(result: String, errorCode: String?, httpCode: Int? = null) {
                bridge.logWarn(
                    "thread_send_unconfirmed localMessageId=$localMessageId " +
                        "channelId=${context.channelId} result=$result code=${errorCode.orEmpty()} " +
                        "httpCode=${httpCode?.toString().orEmpty()} action=mark_failed"
                )
                // The request may already have committed server-side. A retry uses the same
                // randomId, so the server-side idempotency key prevents a duplicate message.
                markFailed(errorCode, "Delivery could not be confirmed. Tap retry to try again.")
            }

            val sendAttemptState =
                ThreadSendAttemptState(
                    randomId = context.randomId,
                    maxSilentRetries = ThreadSendMaxSilentRetries
                )
            while (true) {
                if (!sendAuthorityStillCurrent()) {
                    bridge.logWarn(
                        "thread_send_drop localMessageId=$localMessageId " +
                            "channelId=${context.channelId} reason=owner_changed_before_attempt"
                    )
                    return@launch
                }
                val attempt = sendAttemptState.attempt
                val sendResult =
                    runCatchingPreservingCancellation {
                        withTimeoutOrNull(ThreadSendRequestTimeoutMs) {
                            dataSource.sendMessage(
                                channelId = context.channelId,
                                body = context.body,
                                asTask = context.asTask,
                                attachmentIds = context.attachmentIds,
                                sticker = context.stickerSourceKey != null,
                                stickerRef = context.stickerRef,
                                randomId = sendAttemptState.randomId,
                                mentions = context.mentions,
                            )
                        }
                            ?: throw RaftRequestTimeoutException(
                                "send request exceeded ${ThreadSendRequestTimeoutMs}ms"
                            )
                    }
                val sendException = sendResult.exceptionOrNull()
                if (sendException != null) {
                    val errorCode = threadSendExceptionErrorCode(sendException)
                    val errorType = sendException::class.simpleName.orEmpty().ifBlank { "Throwable" }
                    val durationMs = sendStartedAt.elapsedNow().inWholeMilliseconds
                    bridge.log(
                        "thread_send_exception localMessageId=$localMessageId " +
                            "channelId=${context.channelId} errorType=$errorType " +
                            "mapped=$errorCode attempt=$attempt durationMs=$durationMs"
                    )
                    if (sendAttemptState.advanceForSilentRetry(threadSendShouldSilentlyRetry(errorCode))) {
                        bridge.log(
                            "thread_send_silent_retry localMessageId=$localMessageId " +
                                "channelId=${context.channelId} reason=$errorCode attempt=$attempt"
                        )
                        delay(ThreadSendSilentRetryDelayMs)
                        continue
                    }
                    bridge.performanceMarker(
                        phase = "composer_send",
                        routeName = "kuikly_thread",
                        event = "end",
                        threadId = context.channelId,
                        durationMs = durationMs,
                        metadata =
                            mapOf(
                                "result" to "exception",
                                "code" to errorCode,
                                "errorType" to errorType,
                                "attempt" to attempt.toString()
                            )
                    )
                    if (threadSendShouldSilentlyRetry(errorCode)) {
                        keepSendingUnconfirmed("exception", errorCode)
                    } else {
                        markFailed(errorCode, threadSendExceptionErrorMessage(sendException))
                    }
                    return@launch
                }
                val sendResponse = sendResult.getOrThrow()
                val sentPage =
                    when (sendResponse) {
                        is ThreadApiResult.Success -> sendResponse.data
                        is ThreadApiResult.Failure -> {
                            val errorCode =
                                threadSendFailureErrorCode(
                                    contractCode = sendResponse.contractCode,
                                    errorBodyText = sendResponse.errorBodyText,
                                    httpCode = sendResponse.code
                                )
                            val errorMessage = threadFailureReasonMessage(sendResponse.errorBodyText)
                            if (sendAttemptState.advanceForSilentRetry(
                                    threadSendShouldSilentlyRetry(errorCode, sendResponse.code)
                                )
                            ) {
                                bridge.log(
                                    "thread_send_silent_retry localMessageId=$localMessageId " +
                                        "channelId=${context.channelId} reason=$errorCode httpCode=${sendResponse.code} attempt=$attempt"
                                )
                                delay(ThreadSendSilentRetryDelayMs)
                                continue
                            }
                            bridge.performanceMarker(
                                phase = "composer_send",
                                routeName = "kuikly_thread",
                                event = "end",
                                threadId = context.channelId,
                                durationMs = sendStartedAt.elapsedNow().inWholeMilliseconds,
                                metadata =
                                    mapOf(
                                        "result" to "failure",
                                        "code" to errorCode,
                                        "httpCode" to sendResponse.code.toString(),
                                        "contractCode" to sendResponse.contractCode.orEmpty(),
                                        "errorBytes" to (sendResponse.errorBodyText?.length ?: 0).toString(),
                                        "attempt" to attempt.toString()
                                    )
                            )
                            if (build.raft.app.data.isPrimaryUnavailableResponse(sendResponse.code, sendResponse.errorBodyText)) {
                                // 503 primary_unavailable (#proj-deploy:#50): never blind-retry writes; keep
                                // the user's typed text intact in the composer when possible so they can
                                // inspect and resend once service recovers.
                                if (
                                    startedFromComposer &&
                                    sendAuthorityStillCurrent() &&
                                    context.attachmentIds.isEmpty() &&
                                    composerDraftViewModel.state.value.seedText.isBlank()
                                ) {
                                    threadViewModel.accept(SharedThreadIntent.CancelLocalSend(localMessageId))
                                    composerDraftViewModel.dispatch(
                                        SharedThreadComposerDraftIntent.RestoreAfterFailure(
                                            seedText = context.body,
                                            seedAsTask = context.asTask,
                                            failureLabel = writeUnconfirmedLabel,
                                            structuredMentions = context.mentions,
                                        )
                                    )
                                    writeUnconfirmedLabel.takeIf { it.isNotBlank() }?.let(bridge::toast)
                                } else {
                                    markFailed(build.raft.app.data.PRIMARY_UNAVAILABLE_CODE, null)
                                }
                            } else if (threadSendShouldSilentlyRetry(errorCode, sendResponse.code)) {
                                keepSendingUnconfirmed("failure", errorCode, sendResponse.code)
                            } else {
                                markFailed(errorCode, errorMessage)
                            }
                            return@launch
                        }
                    }
                if (sentPage.messages.isEmpty()) {
                    if (sendAttemptState.advanceForSilentRetry(eligible = true)) {
                        bridge.log(
                            "thread_send_silent_retry localMessageId=$localMessageId " +
                                "channelId=${context.channelId} reason=empty_response attempt=$attempt"
                        )
                        delay(ThreadSendSilentRetryDelayMs)
                        continue
                    }
                    bridge.performanceMarker(
                        phase = "composer_send",
                        routeName = "kuikly_thread",
                        event = "end",
                        threadId = context.channelId,
                        durationMs = sendStartedAt.elapsedNow().inWholeMilliseconds,
                        metadata = mapOf("result" to "empty", "attempt" to attempt.toString())
                    )
                    keepSendingUnconfirmed("empty_response", "empty_response")
                    return@launch
                }
                context.stickerSourceKey?.let { key ->
                    val linked = sentPage.messages.flatMap { it.attachments }.firstOrNull {
                        it.presentation == "sticker" && it.id in context.attachmentIds
                    }
                    if (linked != null && sendAuthorityStillCurrent()) {
                        build.raft.app.data.runCatchingPreservingCancellation {
                            build.raft.app.data.raftSharedPreferenceStore().putString(key, linked.id)
                        }
                    }
                }
                threadViewModel.accept(
                    SharedThreadIntent.ReplaceLocalSendWithSentPage(
                        messageId = localMessageId,
                        page = sentPage,
                        expectedProvenance = sendProvenance,
                        expectedRoute = sendRoute
                    )
                )
                // Sync Core local-write confirmation (`dm:@artin:#188`): promote the optimistic
                // Activity row to the canonical HTTP 200 message (`id` + `seq`) and hold high-water
                // against lagging `/channels/inbox` reads until the server catches up.
                if (localWriteOwner != null) {
                    val wireSent = sentPage.messages.lastOrNull()
                    val confirmedStreamId =
                        wireSent?.threadId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                            ?: wireSent?.channelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                            ?: optimisticStreamChannelId
                    if (wireSent != null && confirmedStreamId != null) {
                        val confirmedAuthor =
                            optimisticAuthor?.copy(
                                displayName = wireSent.senderName?.takeIf { it.isNotBlank() } ?: optimisticAuthor.displayName,
                            ) ?: MemberProfile(
                                id = MemberId(wireSent.senderId.ifBlank { localWriteOwner.principalId }),
                                displayName = wireSent.senderName?.takeIf { it.isNotBlank() } ?: localMessage.authorName,
                                handle = wireSent.senderName?.takeIf { it.isNotBlank() } ?: localMessage.authorName,
                                kind = MemberKind.Human,
                                avatar = AvatarReference.fromWireValue(localMessage.avatarWireValue),
                            )
                        val confirmedMessage =
                            Message(
                                id = MessageId(wireSent.id),
                                threadId = ThreadId(confirmedStreamId.value),
                                channelId = confirmedStreamId,
                                threadChannelId = wireSent.threadId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
                                seq = wireSent.seq,
                                author = confirmedAuthor,
                                timestampLabel = wireSent.createdAt?.takeIf { it.isNotBlank() } ?: localMessage.timestampLabel,
                                body = wireSent.content.ifBlank { localMessage.body },
                                attachments = wireSent.attachments.map { it.toDomainAttachment() },
                                senderMembershipStatus = wireSent.senderMembershipStatus,
                                parentMessageId = context.parentMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
                                delegatedBy = wireSent.delegatedBy.toMessageDelegatedBy(),
                                mentions = wireSent.mentions.toMessageMentions(),
                            )
                        localMessageWriteCoordinator?.publish(
                            SyncCoreLocalMessageWrite.SendConfirmed(
                                owner = localWriteOwner,
                                streamChannelId = confirmedStreamId,
                                localMessageId = localMessageId,
                                randomId = context.randomId ?: wireSent.randomId,
                                message = confirmedMessage,
                                parentChannelId =
                                    sendBasePayload.parentChannelId
                                        ?.takeIf { it.isNotBlank() && sendRoute.surfaceKind == RaftThreadSurfaceKind.ReplyThread }
                                        ?.let(::ChannelId),
                                parentMessageId = context.parentMessageId?.takeIf { it.isNotBlank() }?.let(::MessageId),
                                hasUnmodeledActionMetadata = wireSent.hasUnmodeledLocalSendMetadata(),
                            )
                        )
                    }
                }
                // Task #59 & slock #16474: replying in a hidden DM shows it in Home's DM list right away,
                // and posting in a Lounge or one of its threads keeps the Lounge's `listed` state in sync.
                val ownSentChannelIds =
                    sentPage.ownSentConversationIds(
                        fallbackChannelId = context.channelId,
                        parentConversationId = sendBasePayload.parentChannelId.takeIf { sendRoute.surfaceKind == RaftThreadSurfaceKind.ReplyThread }
                    )
                val loungeParentChannelId =
                    when (sendRoute.surfaceKind) {
                        RaftThreadSurfaceKind.Channel ->
                            sendBasePayload.parentChannelId?.takeIf { it.isNotBlank() } ?: context.channelId
                        RaftThreadSurfaceKind.ReplyThread ->
                            sendBasePayload.parentChannelId?.takeIf { it.isNotBlank() }
                        RaftThreadSurfaceKind.DirectMessage -> null
                        else -> sendBasePayload.parentChannelId?.takeIf { it.isNotBlank() }
                    }
                if (ownSentChannelIds.isNotEmpty()) {
                    sharedHomeStore?.dispatch(
                        SharedHomeIntent.OwnMessagesSent(
                            serverId = sendProvenance.serverId,
                            channelIds = ownSentChannelIds,
                            loungeParentChannelId = loungeParentChannelId,
                        )
                    )
                }
                // Agent Lounge v0: your first post in a Lounge joins it (no Join step), so its row
                // shows under the agent's DM right away.
                if (sendRoute.surfaceKind == RaftThreadSurfaceKind.Channel) {
                    RaftAgentLounges.markJoined(sendProvenance.serverId, context.channelId)
                }
                bridge.performanceMarker(
                    phase = "composer_send",
                    routeName = "kuikly_thread",
                    event = "end",
                    threadId = context.channelId,
                    durationMs = sendStartedAt.elapsedNow().inWholeMilliseconds,
                    metadata =
                        mapOf(
                            "result" to "success",
                            "messages" to sentPage.messages.size.toString(),
                            "attempt" to attempt.toString()
                        )
                )
                val pendingMentionActions = sentPage.pendingMentionActions.map { it.toRaftPendingMentionActionItem() }
                val externalShareTokens =
                    (context.externalShareSources.map { source -> source.token } +
                        context.attachments
                            .filter { attachment -> attachment.source == "external_share" }
                            .mapNotNull { attachment -> attachment.externalShareToken?.takeIf(String::isNotBlank) })
                        .distinct()
                if (externalShareTokens.isNotEmpty()) {
                    val envelopeRepository =
                        build.raft.app.data.RaftExternalShareEnvelopeRepositoryProvider.create()
                    externalShareTokens.forEach { token ->
                        runCatchingPreservingCancellation { envelopeRepository.delete(token) }
                            .onFailure { error ->
                                bridge.logWarn(
                                    "external_share_cleanup_failed error=${error::class.simpleName.orEmpty()}"
                                )
                            }
                    }
                }
                if (sendAuthorityStillCurrent()) {
                    if (startedFromComposer) {
                        composerDraftViewModel.dispatch(
                            SharedThreadComposerDraftIntent.CompleteSend(
                                pendingMentionActions = pendingMentionActions,
                                unresolvedMentionHandles = sentPage.unresolvedMentionHandles,
                                deliveryWarnings = sentPage.deliveryWarnings,
                            )
                        )
                    } else {
                        composerDraftViewModel.dispatch(
                            SharedThreadComposerDraftIntent.ApplyPendingMentionActions(
                                pendingMentionActions = pendingMentionActions,
                                unresolvedMentionHandles = sentPage.unresolvedMentionHandles,
                                deliveryWarnings = sentPage.deliveryWarnings,
                            )
                        )
                    }
                    if (pendingMentionActions.isNotEmpty() && serverMembersStore != null && threadMembersServerId != null) {
                        if (serverMembersStore.currentServerMembers(threadMembersServerId).isEmpty()) {
                            coroutineScope.launch {
                                serverMembersStore.refreshMembers(threadMembersServerId, DataRequestPriority.Background)
                            }
                        }
                    }
                } else {
                    bridge.logWarn(
                        "thread_send_success_terminal_projection_dropped localMessageId=$localMessageId " +
                            "channelId=${context.channelId} reason=owner_changed_after_response"
                    )
                }
                if (context.ownedTemporaryFileRefs.isNotEmpty()) {
                    // The local image copy for the sent bubble must be taken before the files go.
                    build.raft.app.image.RaftSentAttachmentLocalImages.registry.awaitSeeded(
                        attachmentIds = context.attachmentIds,
                        timeoutMillis = ThreadSentImageLocalSeedRetireWaitMs
                    )
                    // The send owned these files since admission (dm:@artin:#210); it is done with them.
                    ThreadPendingSendFileClaims.registry.release(context.ownedTemporaryFileRefs)
                    bridge.retireFilePreviewTemporaryFiles(
                        sessionId = "thread-send-$localMessageId",
                        fileRefs = context.ownedTemporaryFileRefs
                    )
                }
                return@launch
            }
        }.invokeOnCompletion { ThreadPendingSendInFlightRegistry.end(context.randomId) }
    }
}
