package build.raft.app.thread

import build.raft.designsystem.haptics.rememberRaftHaptics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.base.BridgeModule
import build.raft.app.compat.pager.Pager
import build.raft.app.data.DataResult
import build.raft.app.data.NetworkMarketplaceInstallRecordDataSource
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.RaftManagedMcpConnectApiClient
import build.raft.app.data.RaftManagedMcpConnectNetworkApi
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftRatingPrompt
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SecondFactorStepUpCoordinator
import build.raft.app.data.SecondFactorStepUpDialogState
import build.raft.app.data.SecondFactorStepUpRepository
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.ThreadActionCardHandledBy
import build.raft.app.data.evaluateThreadActionCardAccess
import build.raft.app.data.featureFlagClientOs
import build.raft.app.data.isAgentMigrateAction
import build.raft.app.data.isInviteExternalAction
import build.raft.app.data.raftAppActionCardCapabilities
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.settings.ActionCardEventOpen
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.settings.currentServerSummary
import build.raft.app.settings.emitActionCardEventBestEffort
import build.raft.app.settings.openRaftOwnWebPage
import build.raft.app.settings.openRaftUpgradeDialog
import build.raft.app.settings.openSettingsBillingPage
import build.raft.app.settings.openSettingsFeedbackPage
import build.raft.app.settings.openSettingsMarketplacePage
import build.raft.app.settings.resolveUpgradeCardLaunch
import build.raft.app.raftOwnWebUrlForLog
import build.raft.app.raftPlatformFollowsAppStoreBillingRules
import build.raft.app.settings.raftUrlIsAppStoreRestrictedPurchaseUrl
import build.raft.app.settings.raftUrlIsOwnBillingPath
import build.raft.app.shell.RaftLinkNavigator
import build.raft.app.resources.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the page's action cards hand back to it: the step-up, the install dialog and the spec-card store and host. */
internal class ThreadRouteActionCards(
    val actionCardStepUp: SecondFactorStepUpCoordinator,
    val actionCardStepUpStateHolder: State<SecondFactorStepUpDialogState?>,
    val installAppDialogStore: ThreadInstallAppActionDialogStore,
    val installAppDialogStateHolder: State<ThreadInstallAppActionDialogState?>,
    val actionCardSpecStore: ThreadActionCardSpecStore,
    val actionCardSpecStateHolder: State<ThreadActionCardSpecDialogs>,
    val actionCardSpecHost: ThreadActionCardSpecHost,
    val channelActionDialogStates: ThreadChannelActionDialogStates = ThreadChannelActionDialogStates(),
)

/**
 * Whether [timelineSlice] (the authoritative message/origin holder after
 * [SharedThreadState.toRenderSlice] strips `payload.messages` and `payload.originMessage`)
 * contains at least one action-card message.
 */
internal fun threadTimelineHasActionCardMessages(timelineSlice: ThreadTimelineSlice): Boolean =
    timelineSlice.originMessage?.threadActionCard() != null ||
        timelineSlice.messages.any { message -> message.threadActionCard() != null }

/**
 * Resolves the known reply-thread channel id for [cardMessageId] from reply metadata or the
 * authoritative [timelineSlice] (never `renderedThread.messages`, which is stripped on render slices).
 */
internal fun resolveActionCardKnownThreadChannelId(
    cardMessageId: String,
    replyMetadataByParentId: Map<String, ThreadReplyMetadata>,
    timelineSlice: ThreadTimelineSlice,
): String? =
    replyMetadataByParentId[cardMessageId]?.threadChannelId?.takeIf { it.isNotBlank() }
        ?: timelineSlice.messages.firstOrNull { it.id == cardMessageId }?.threadChannelId?.takeIf { it.isNotBlank() }
        ?: timelineSlice.originMessage?.takeIf { it.id == cardMessageId }?.threadChannelId?.takeIf { it.isNotBlank() }

/**
 * The page's action cards: the step-up, the install dialog store, the spec-card store with its
 * effects, and the spec-card host. Called every composition of the page from where this code stood,
 * so its remembers keep their keys and their place; only the holder is new each time.
 */
@Composable
internal fun rememberThreadRouteActionCards(
    bridge: BridgeModule,
    pager: Pager,
    storeScope: RaftShellStoreScope,
    sharedStores: RaftSharedStoreProvider,
    threadInstanceKey: String,
    coroutineScope: CoroutineScope,
    dataSource: SharedThreadDataSource,
    threadViewModel: SharedThreadViewModel,
    genericActionCardSuccessLabel: String,
    /** `thread_action_card_changed`: a press refused for a stale version, the card redrawn (slock #18929). */
    actionCardChangedLabel: String,
    routeAuthRequired: (DataResult.NoPermission) -> Boolean,
    renderedThread: RaftThreadScreenPayload,
    timelineSlice: ThreadTimelineSlice,
    replyMetadataByParentId: Map<String, ThreadReplyMetadata>,
    onOpenThreadPayload: (RaftThreadScreenPayload) -> Unit,
    currentServerSlug: String?,
    sharedHomeState: SharedHomeState,
    currentSession: StoredAuthSession?,
    currentServerId: String?,
    threadServerMembersEntry: SharedServerMembersEntry,
    feedbackCardEntryEnabled: Boolean,
    linkNavigator: RaftLinkNavigator,
    taskParentChannelId: String? = null,
): ThreadRouteActionCards {
    // Only mount action-card StateFlow/SharedFlow collectors and localized toast stringResource
    // lookups once this conversation actually contains an action card (sticky latch per route).
    // Must read [timelineSlice] — `renderedThread` comes from `payload.withoutThreadTimelineContent()`.
    val hasActionCardMessages =
        remember(timelineSlice.messages, timelineSlice.originMessage) {
            threadTimelineHasActionCardMessages(timelineSlice)
        }
    var actionCardEffectsActive by remember(threadInstanceKey) { mutableStateOf(hasActionCardMessages) }
    if (hasActionCardMessages && !actionCardEffectsActive) {
        actionCardEffectsActive = true
    }

    // A card execute refused for a fresh second step (two-step verification on; approver-class
    // cards: Approve Login, Install App, and their spec-card forms): "Verify it's you", then the
    // card runs once more. One dialog for the typed commit, the install confirmation and spec cards.
    val actionCardStepUp =
        remember(sharedStores, storeScope, threadInstanceKey) {
            threadActionCardStepUpCoordinator(sharedStores.networkClient(storeScope))
        }
    val actionCardStepUpStateHolder =
        if (actionCardEffectsActive) {
            actionCardStepUp.state.collectAsState()
        } else {
            rememberUpdatedState<SecondFactorStepUpDialogState?>(null)
        }
    // web InstallAppCardDialog: an install card's button opens this; only its Install executes,
    // and what the admin consents to comes from the App's live Marketplace record.
    val marketplaceInstallRecordDataSource =
        remember(sharedStores, storeScope) {
            NetworkMarketplaceInstallRecordDataSource(sharedStores.networkClient(storeScope))
        }
    // A decided card buzzes when the server confirms it, never on the tap (#proj-mobile #467).
    val actionCardHaptics = rememberRaftHaptics()
    val latestCurrentServerId by rememberUpdatedState(currentServerId)
    val latestActionCardChangedLabel by rememberUpdatedState(actionCardChangedLabel)
    val latestActionCardThread by rememberUpdatedState(renderedThread)
    val installAppDialogStore =
        remember(threadInstanceKey) {
            threadInstallAppActionDialogStore(
                scope = coroutineScope,
                dataSource = dataSource,
                loadRecord = { card, fresh ->
                    val serverId = card.sourceServerId?.takeIf { it.isNotBlank() } ?: latestCurrentServerId
                    marketplaceInstallRecordDataSource.loadRecord(
                        clientId = card.clientId.orEmpty(),
                        serverIdOverride = serverId,
                        fresh = fresh,
                    )
                },
                forgetRecords = { card ->
                    val serverId = card.sourceServerId?.takeIf { it.isNotBlank() } ?: latestCurrentServerId
                    marketplaceInstallRecordDataSource.forget(serverIdOverride = serverId)
                },
                isPromptTextConsentEnabled = { card ->
                    val serverId = card.sourceServerId?.takeIf { it.isNotBlank() } ?: latestCurrentServerId
                    sharedStores.serverFeatureFlags.isAppPromptTextConsentEnabled(
                        serverId?.takeIf { it.isNotBlank() }?.let(::ServerId),
                    )
                },
                applyCard = { messageId, card -> threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(messageId, card)) },
                // The card's done line names what was installed.
                toastInstalled = {
                    actionCardHaptics.result(true)
                    bridge.toast(genericActionCardSuccessLabel)
                },
                routeAuthRequired = { result -> routeAuthRequired(result) },
                stepUp = actionCardStepUp,
                rereadCard = { messageId -> dataSource.rereadActionCard(messageId, latestActionCardThread.actionCardRereadChannelId()) },
                toastCardChanged = {
                    actionCardHaptics.result(false)
                    bridge.toast(latestActionCardChangedLabel)
                },
            )
        }
    val installAppDialogStateHolder =
        if (actionCardEffectsActive) {
            installAppDialogStore.state.collectAsState()
        } else {
            rememberUpdatedState<ThreadInstallAppActionDialogState?>(null)
        }

    val latestActionCardTimelineSlice by rememberUpdatedState(timelineSlice)
    val latestReplyMetadataByParentId by rememberUpdatedState(replyMetadataByParentId)
    val latestOnOpenThreadPayload by rememberUpdatedState(onOpenThreadPayload)
    val latestActionCardServerSlug by rememberUpdatedState(currentServerSlug)
    // A4: spec card Buttons that run the card (execute, its confirm, a form, close, invite_external)
    // go through this store; links and the typed path don't (threadActionCardSpecPress).
    val actionCardSpecStore =
        remember(threadInstanceKey) {
            ThreadActionCardSpecStore(
                scope = coroutineScope,
                execute = { messageId, card, form -> dataSource.executeActionCardSpec(messageId, card, form) },
                closeQuestion = { messageId, card -> dataSource.closeQuestionActionCard(messageId, card) },
                closeActionCard = { messageId, card -> dataSource.closeActionCard(messageId, card) },
                rereadActionCard = { messageId ->
                    dataSource.rereadActionCard(messageId, latestActionCardThread.actionCardRereadChannelId())
                },
                checkSeatRequest = { messageId, card -> dataSource.checkSeatRequest(messageId, card) },
                completeSeatRequest = { messageId, card -> dataSource.completeSeatRequest(messageId, card) },
                readExternalInviteAddresses = { messageId, card -> dataSource.readExternalInviteCardAddresses(messageId, card) },
                declineExternalInvite = { messageId, card -> dataSource.declineExternalInviteActionCard(messageId, card) },
                markExternalInvitesExecuted = { messageId, card, channelId, addresses ->
                    dataSource.markExternalInvitesActionCardExecuted(messageId, card, channelId, addresses)
                },
                reconfirmCard = { messageId, card -> dataSource.reconfirmActionCard(messageId, card) },
                stepUp = actionCardStepUp,
                applyCard = { messageId, card -> threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(messageId, card)) },
                onNoPermission = { result -> routeAuthRequired(result) },
                loadWebUrl = { sharedStores.apiEnvironmentStore.current().webUrl },
                openInBrowser = { url ->
                    openThreadActionCardWebUrl(
                        url = url,
                        activeWebUrl = sharedStores.apiEnvironmentStore.current().webUrl,
                        pager = pager,
                        storeScope = storeScope,
                        bridge = bridge,
                    )
                },
                onApproved = RaftRatingPrompt::onActionCardApproved,
                haptics = actionCardHaptics,
            )
        }
    // The page reads only the open confirm / form / seat-request / external-invite sheet; each card reads its own slice (ThreadActionCardSpecView).
    val actionCardSpecStateHolder =
        if (actionCardEffectsActive) {
            val actionCardSpecDialogsFlow =
                remember(actionCardSpecStore) {
                    actionCardSpecStore.state
                        .map { ThreadActionCardSpecDialogs(it.confirm, it.form, it.seatRequest, it.inviteExternal) }
                        .distinctUntilChanged()
                }
            val collected = actionCardSpecDialogsFlow.collectAsState(ThreadActionCardSpecDialogs())
            val actionCardAlreadyExecutedLabel = stringResource(Res.string.thread_action_card_already_executed)
            val actionCardAlreadyExecutedByTemplate =
                stringResource(Res.string.thread_action_card_already_executed_by, ThreadLocalizedFeedbackPlaceholder)
            val actionCardOpenInWebFailedLabel = stringResource(Res.string.thread_action_card_open_in_web_failed)
            val actionCardFrozenClosedLabel = stringResource(Res.string.thread_action_card_frozen_closed)
            LaunchedEffect(actionCardSpecStore) {
                actionCardSpecStore.effects.collect { effect ->
                    when (effect) {
                        is ThreadActionCardSpecEffect.AlreadyExecuted ->
                            bridge.toast(
                                when {
                                    effect.frozen -> actionCardFrozenClosedLabel
                                    effect.executedByUserName != null ->
                                        actionCardAlreadyExecutedByTemplate.replace(ThreadLocalizedFeedbackPlaceholder, effect.executedByUserName)
                                    else -> actionCardAlreadyExecutedLabel
                                }
                            )
                        ThreadActionCardSpecEffect.OpenInWebFailed -> bridge.toast(actionCardOpenInWebFailedLabel)
                        is ThreadActionCardSpecEffect.OpenSeatRequestInWeb ->
                            actionCardSpecStore.dispatch(
                                ThreadActionCardSpecIntent.OpenInWeb(
                                    effect.messageId,
                                    latestActionCardThread.threadMessageLink(effect.messageId, latestActionCardServerSlug),
                                )
                            )
                    }
                }
            }
            collected
        } else {
            rememberUpdatedState(remember { ThreadActionCardSpecDialogs() })
        }
    // Home's DM rows: a navigate to a message in a DM opens the DM route.
    val actionCardDirectMessageIds =
        remember(sharedHomeState.content) {
            (sharedHomeState.content as? SharedHomeContentState.Content)?.baseSnapshot?.directMessages.orEmpty().mapTo(HashSet()) { it.channelId.value }
        }
    val latestActionCardDirectMessageIds by rememberUpdatedState(actionCardDirectMessageIds)
    val evaluateMigrateAgentAccess =
        rememberThreadActionCardMigrateAccess(currentSession, currentServerId, threadServerMembersEntry)
    val evaluateInviteExternalAccess =
        rememberThreadActionCardInviteExternalAccess(currentSession, currentServerId, sharedHomeState)
    val featureFlagRevision = rememberServerFeatureFlagRevision(sharedStores.serverFeatureFlags)
    val mcpAccountModelEnabled =
        remember(sharedStores, currentServerId, featureFlagRevision) {
            sharedStores.serverFeatureFlags.isMcpAccountModelEnabled(currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId))
        }
    val mcpConnectCardHost =
        remember(sharedStores, storeScope, threadInstanceKey, dataSource, threadViewModel, bridge) {
            RealThreadMcpConnectCardHost(
                apiClient = RaftManagedMcpConnectApiClient(RaftManagedMcpConnectNetworkApi(sharedStores.networkClient(storeScope))),
                markExecuted = { messageId, card, mcpServerId, agentId ->
                    dataSource.markMcpConnectionActionCardExecuted(messageId, card, mcpServerId, agentId)
                },
                applyCard = { messageId, card -> threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(messageId, card)) },
                rereadCard = { messageId -> dataSource.rereadActionCard(messageId, latestActionCardThread.actionCardRereadChannelId()) },
                onNoPermission = { result -> routeAuthRequired(result) },
                openExternalUrl = { url -> bridge.hostCapabilities.openUrlInBrowser(url) },
                onApproved = RaftRatingPrompt::onActionCardApproved,
            )
        }
    val channelActionDialogStates = remember(threadInstanceKey) { ThreadChannelActionDialogStates() }
    val currentServerPlan =
        remember(currentSession, currentServerId) {
            val sid = currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            sid?.let { id -> currentSession?.servers?.firstOrNull { it.id == id }?.plan }
                ?: currentSession?.currentServerSummary()?.plan
        }
    val viewerServerRole =
        remember(currentSession, currentServerId) {
            val sid = currentServerId?.trim()?.takeIf { it.isNotEmpty() }
            sid?.let { id -> currentSession?.servers?.firstOrNull { it.id == id }?.role }
                ?: currentSession?.currentServerSummary()?.role
        }
    val isTaskConversation = renderedThread.isTaskConversationSurface()
    val carrierChannelId =
        when {
            renderedThread.surfaceKind == RaftThreadSurfaceKind.ReplyThread ->
                renderedThread.parentChannelId?.takeIf { it.isNotBlank() }
                    ?: renderedThread.sourceThreadId?.takeIf { it.isNotBlank() }
                    ?: renderedThread.streamChannelId?.takeIf { it.isNotBlank() }
            isTaskConversation ->
                taskParentChannelId?.takeIf { it.isNotBlank() }
                    ?: renderedThread.parentChannelId?.takeIf { it.isNotBlank() }
                    ?: renderedThread.sourceThreadId?.takeIf { it.isNotBlank() }
                    ?: renderedThread.streamChannelId?.takeIf { it.isNotBlank() }
            else ->
                renderedThread.sourceThreadId?.takeIf { it.isNotBlank() }
                    ?: renderedThread.streamChannelId?.takeIf { it.isNotBlank() }
        }
    val carrierIsLounge =
        remember(sharedHomeState.content, currentServerId, carrierChannelId) {
            val id = carrierChannelId ?: return@remember false
            if (RaftAgentLounges.lounge(currentServerId, id) != null) return@remember true
            val snapshot = (sharedHomeState.content as? SharedHomeContentState.Content)?.baseSnapshot ?: return@remember false
            snapshot.directMessages.any { it.lounge?.channelId?.value == id }
        }
    val carrierIsDirectMessage =
        renderedThread.surfaceKind == RaftThreadSurfaceKind.DirectMessage ||
            (renderedThread.surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
                (renderedThread.parentSurfaceKind == RaftThreadSurfaceKind.DirectMessage ||
                    renderedThread.parentChannelKind?.trim()?.lowercase() == "dm"))
    val carrierChannel =
        remember(sharedHomeState.content, carrierChannelId) {
            val id = carrierChannelId ?: return@remember null
            val snapshot = (sharedHomeState.content as? SharedHomeContentState.Content)?.baseSnapshot ?: return@remember null
            snapshot.channels.firstOrNull { it.channelId.value == id || it.threadId.value == id }
        }
    val carrierIsJoint =
        carrierChannel?.let {
            it.kind == ConversationKind.Joint || it.channelType?.trim()?.equals("joint", ignoreCase = true) == true
        } == true
    val carrierActiveJointServerIds = carrierChannel?.activeJointServerIds.orEmpty()
    val carrierJointPeerServerId = carrierChannel?.jointPeerServerId?.value
    val carrierJointPeerStatus = carrierChannel?.jointPeerStatus
    val serverRolesById =
        remember(currentSession?.servers) {
            currentSession?.servers.orEmpty().associate { it.id.trim() to it.role }
        }
    val serverSummariesById =
        remember(currentSession?.servers) {
            currentSession?.servers.orEmpty().associate { server ->
                val id = server.id.trim()
                id to ThreadActionCardServerSummary(id = id, name = server.name, role = server.role)
            }
        }
    val carrierChannelName =
        remember(carrierChannel, renderedThread.surfaceKind, isTaskConversation, renderedThread.title) {
            if (renderedThread.surfaceKind == RaftThreadSurfaceKind.ReplyThread || isTaskConversation) {
                carrierChannel?.name?.takeIf { it.isNotBlank() }
            } else {
                renderedThread.title.takeIf { it.isNotBlank() }
            }
        }
    val latestCarrierArchived by rememberUpdatedState(renderedThread.channelArchived)
    val latestCarrierJoined by rememberUpdatedState(renderedThread.joined)
    val latestCarrierChannelName by rememberUpdatedState(carrierChannelName)
    val latestCarrierIsDm by rememberUpdatedState(carrierIsDirectMessage)
    val latestCarrierIsLounge by rememberUpdatedState(carrierIsLounge)
    val latestServerMembers by rememberUpdatedState(threadServerMembersEntry.members)
    val evaluateCardAccess: (build.raft.app.data.ThreadActionCard) -> build.raft.app.data.ThreadActionCardBlockedReason? =
        remember(
            currentServerId,
            currentSession?.user?.id,
            viewerServerRole,
            serverRolesById,
            carrierIsJoint,
            carrierActiveJointServerIds,
            carrierJointPeerServerId,
            carrierJointPeerStatus,
            evaluateMigrateAgentAccess,
            evaluateInviteExternalAccess,
        ) {
            { card ->
                val migrateAccess = if (card.isAgentMigrateAction()) evaluateMigrateAgentAccess(card) else null
                val inviteAccess = if (card.isInviteExternalAction()) evaluateInviteExternalAccess(card) else null
                val addresseeId = card.questionAddresseeUserId?.trim()?.takeIf { it.isNotEmpty() }
                val addresseeName =
                    addresseeId?.let { id ->
                        latestServerMembers.firstOrNull { it.id.value == id }?.displayName?.trim()?.takeIf { it.isNotEmpty() }
                    } ?: card.questionAddresseeHandle?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
                val targetServerRole =
                    card.sourceServerId?.trim()?.takeIf { it.isNotEmpty() }?.let { sid -> serverRolesById[sid] }
                evaluateThreadActionCardAccess(
                    card = card,
                    viewerServerId = currentServerId,
                    viewerUserId = currentSession?.user?.id,
                    viewerServerRole = viewerServerRole,
                    carrierArchived = latestCarrierArchived,
                    carrierJoined = latestCarrierJoined,
                    carrierIsDirectMessage = latestCarrierIsDm,
                    carrierIsLounge = latestCarrierIsLounge,
                    carrierChannelName = latestCarrierChannelName,
                    canMigrateAgent = migrateAccess?.canMigrate,
                    migrateAgentName = migrateAccess?.agentName,
                    canFederateChannels = inviteAccess?.canInvite,
                    preparedRequestAddressedToViewer = card.preparedRequestAddressedToViewer(currentSession?.user?.id),
                    preparedRequestAddresseeName = addresseeName,
                    targetServerRole = targetServerRole,
                    carrierIsJoint = carrierIsJoint,
                    carrierActiveJointServerIds = carrierActiveJointServerIds,
                    carrierJointPeerServerId = carrierJointPeerServerId,
                    carrierJointPeerStatus = carrierJointPeerStatus,
                )
            }
        }
    // Not keyed on the store's state: each card selects its own slice of it.
    val actionCardSpecHost =
        remember(
            feedbackCardEntryEnabled,
            actionCardSpecStore,
            currentSession?.user?.id,
            currentServerId,
            currentServerPlan,
            viewerServerRole,
            serverSummariesById,
            evaluateMigrateAgentAccess,
            evaluateInviteExternalAccess,
            evaluateCardAccess,
            mcpAccountModelEnabled,
            mcpConnectCardHost,
            coroutineScope,
            channelActionDialogStates,
            bridge,
            linkNavigator,
        ) {
            ThreadActionCardSpecHost(
                capabilities = raftAppActionCardCapabilities(feedbackFormAvailable = feedbackCardEntryEnabled),
                state = actionCardSpecStore.state,
                onIntent = actionCardSpecStore::dispatch,
                openInWeb = { messageId ->
                    actionCardSpecStore.dispatch(
                        ThreadActionCardSpecIntent.OpenInWeb(
                            messageId,
                            latestActionCardThread.threadMessageLink(messageId, latestActionCardServerSlug),
                        )
                    )
                },
                openExternalUrl = { url ->
                    linkNavigator.open(url)
                },
                openInstalledAppSetupUrl = { url, appName, serverId ->
                    linkNavigator.openInstalledAppSetupUrl(
                        rawUrl = url,
                        appName = appName,
                        preferredServerId = serverId ?: currentServerId,
                    )
                },
                isDirectMessageChannel = { channelId -> channelId in latestActionCardDirectMessageIds },
                viewerUserId = currentSession?.user?.id,
                currentServerPlan = currentServerPlan,
                clientOs = featureFlagClientOs(),
                openFeedbackTicket = { ticketId ->
                    bridge.log("thread_feedback_ticket_open hasTicket=${ticketId != null}")
                    pager.openSettingsFeedbackPage(storeScope, ticketId = ticketId)
                },
                openPlan = {
                    bridge.log("thread_view_plan_open")
                    pager.openSettingsBillingPage(storeScope)
                },
                openUpgradeDialog = { messageId, card, gate ->
                    openPlanUpgradeActionCard(
                        messageId = messageId,
                        card = card,
                        gate = gate,
                        currentServerId = latestCurrentServerId,
                        evaluateCardAccess = evaluateCardAccess,
                        coroutineScope = coroutineScope,
                        sharedStores = sharedStores,
                        storeScope = storeScope,
                        pager = pager,
                        bridge = bridge,
                    )
                },
                evaluateMigrateAgentAccess = evaluateMigrateAgentAccess,
                evaluateInviteExternalAccess = evaluateInviteExternalAccess,
                evaluateCardAccess = evaluateCardAccess,
                mcpAccountModelEnabled = mcpAccountModelEnabled,
                onOpenMcpAppAccounts = { appId ->
                    pager.openSettingsMarketplacePage(storeScope = storeScope, mcpAppId = appId)
                },
                mcpConnectCardHost = mcpConnectCardHost,
                coroutineScope = coroutineScope,
                onShowToast = { message -> bridge.toast(message) },
                onShowWarningToast = { message -> bridge.toast(message) },
                viewerServerRole = viewerServerRole,
                cardServerLookup = { serverId -> serverSummariesById[serverId.trim()] },
                serverAgentsProvider = { latestServerMembers.filter { it.kind == MemberKind.Agent } },
                onOpenMigrateAgentBatch = { messageId, card ->
                    channelActionDialogStates.migrateAgentBatch.value =
                        ThreadMigrateAgentBatchActionDialogState(
                            messageId = messageId,
                            card = card,
                        )
                },
                onOpenCreateExternalAgent = { messageId, card ->
                    channelActionDialogStates.createExternalAgent.value = ThreadCreateExternalAgentDialogState(messageId, card)
                },
                onCancelExternalAgentLogin = { messageId, card ->
                    channelActionDialogStates.cancelExternalAgentLogin.value = ThreadCancelExternalAgentLoginDialogState(messageId, card)
                },
                resolveHandledByOpen = { cardMessageId, handledBy ->
                    val thread = latestActionCardThread
                    val knownThreadChannelId =
                        resolveActionCardKnownThreadChannelId(
                            cardMessageId = cardMessageId,
                            replyMetadataByParentId = latestReplyMetadataByParentId,
                            timelineSlice = latestActionCardTimelineSlice,
                        )
                    resolveActionCardHandledByNavigation(
                        renderedThread = thread,
                        cardMessageId = cardMessageId,
                        handledBy = handledBy,
                        knownThreadChannelId = knownThreadChannelId,
                    )?.let { target ->
                        {
                            openActionCardHandledByNavigation(
                                target = target,
                                renderedThread = latestActionCardThread,
                                threadViewModel = threadViewModel,
                                onOpenThreadPayload = latestOnOpenThreadPayload,
                                bridge = bridge,
                            )
                        }
                    }
                },
                log = { line -> bridge.log(line) },
            )
        }
    return ThreadRouteActionCards(
        actionCardStepUp = actionCardStepUp,
        actionCardStepUpStateHolder = actionCardStepUpStateHolder,
        installAppDialogStore = installAppDialogStore,
        installAppDialogStateHolder = installAppDialogStateHolder,
        actionCardSpecStore = actionCardSpecStore,
        actionCardSpecStateHolder = actionCardSpecStateHolder,
        actionCardSpecHost = actionCardSpecHost,
        channelActionDialogStates = channelActionDialogStates,
    )
}

/**
 * The thread's action-card step-up (out of SharedThreadRouteContentContent, whose JVM method size
 * is ratcheted: scripts/ci/check_jvm_method_size.py).
 */
private fun threadActionCardStepUpCoordinator(networkClient: RaftNetworkClient): SecondFactorStepUpCoordinator {
    val repository = SecondFactorStepUpRepository(networkClient)
    return SecondFactorStepUpCoordinator(
        stepUp = repository::stepUp,
        passkeyOptions = repository::passkeyAssertionOptions,
        webStepUp = repository.webStepUp(),
    )
}

private fun openPlanUpgradeActionCard(
    messageId: String,
    card: build.raft.app.data.ThreadActionCard,
    gate: RaftUpgradeGate,
    currentServerId: String?,
    evaluateCardAccess: (build.raft.app.data.ThreadActionCard) -> build.raft.app.data.ThreadActionCardBlockedReason?,
    coroutineScope: CoroutineScope,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    pager: Pager,
    bridge: BridgeModule,
) {
    if (evaluateCardAccess(card) != null) {
        bridge.log("thread_upgrade_card_open_blocked messageId=$messageId type=${card.type}")
        return
    }
    val launch =
        resolveUpgradeCardLaunch(
            gate = gate,
            messageId = messageId,
            card = card,
            currentServerId = currentServerId,
        )
    bridge.log(
        "thread_upgrade_card_open messageId=$messageId gate=${launch.gate.wire} " +
            "source=${launch.source.wire} serverId=${launch.targetServerId.orEmpty()}"
    )
    launch.cardMessageId?.let { cardMsgId ->
        emitActionCardEventBestEffort(
            scope = coroutineScope,
            networkClient = sharedStores.networkClient(storeScope),
            messageId = cardMsgId,
            eventType = ActionCardEventOpen,
            logWarn = bridge::logWarn,
        )
    }
    pager.openRaftUpgradeDialog(
        gate = launch.gate,
        storeScope = storeScope,
        targetServerId = launch.targetServerId,
        source = launch.source,
        cardMessageId = launch.cardMessageId,
    )
}

/**
 * Opens an action card's "Open in web" link with the App Store 3.1.1 guard and own-origin
 * authenticated WebView (out of SharedThreadRouteContentContent to stay below its JVM method-size cap).
 */
private fun openThreadActionCardWebUrl(
    url: String,
    activeWebUrl: String,
    pager: Pager,
    storeScope: RaftShellStoreScope,
    bridge: build.raft.app.base.BridgeModule,
) {
    bridge.log("thread_action_card_open_in_web")
    if (
        raftPlatformFollowsAppStoreBillingRules() &&
        raftUrlIsAppStoreRestrictedPurchaseUrl(url, activeWebUrl)
    ) {
        bridge.logWarn("thread_action_card_appstore_purchase_blocked url=${raftOwnWebUrlForLog(url)}")
        if (raftUrlIsOwnBillingPath(url, activeWebUrl)) {
            pager.openSettingsBillingPage(storeScope)
        }
    } else if (!pager.openRaftOwnWebPage(url, storeScope, activeWebBaseUrl = activeWebUrl)) {
        bridge.hostCapabilities.openUrlInBrowser(url)
    }
}

/** What tapping a withdrawn question card's `handledBy` link opens (slock #17265). */
internal sealed interface ActionCardHandledByNavigation {
    /** Focus (scroll to and highlight) [messageId] in the currently open conversation timeline. */
    data class JumpInCurrentConversation(val messageId: String) : ActionCardHandledByNavigation

    /** Open the card's own reply thread ([parentMessageId] in [parentChannelId]) focused on [focusedMessageId]. */
    data class OpenCardThread(
        val parentMessageId: String,
        val parentChannelId: String,
        val threadChannelId: String?,
        val focusedMessageId: String,
    ) : ActionCardHandledByNavigation

    /** Open the parent conversation (channel or DM) focused on [focusedMessageId]. */
    data class OpenParentConversation(val focusedMessageId: String) : ActionCardHandledByNavigation
}

/**
 * Resolves where tapping a withdrawn question card's `handledBy` link should navigate (slock #17265):
 * - Channel / DM: in-card-thread opens the card's reply thread focused on `handledBy.messageId`;
 *   same-conversation jumps to `handledBy.messageId` in place.
 * - Reply thread: an origin card's in-card-thread message jumps in place and its same-conversation
 *   message opens the parent channel/DM focused on `handledBy.messageId`; a reply card's
 *   same-conversation message jumps in place; nested threads do not exist (null).
 * - Task conversation: same-conversation jumps in place; nested threads do not exist (null).
 */
internal fun resolveActionCardHandledByNavigation(
    renderedThread: RaftThreadScreenPayload,
    cardMessageId: String,
    handledBy: ThreadActionCardHandledBy,
    knownThreadChannelId: String? = null,
): ActionCardHandledByNavigation? {
    val cleanCardId = cardMessageId.trim().takeIf { it.isNotEmpty() } ?: return null
    val targetMessageId = handledBy.messageId.trim().takeIf { it.isNotEmpty() } ?: return null
    if (renderedThread.surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
        val isOriginCard =
            cleanCardId == renderedThread.parentMessageId?.trim() ||
                cleanCardId == renderedThread.originParentMessageId?.trim()
        return when {
            isOriginCard && handledBy.inCardThread ->
                ActionCardHandledByNavigation.JumpInCurrentConversation(targetMessageId)
            isOriginCard && !handledBy.inCardThread ->
                if (renderedThread.parentChannelId?.isNotBlank() == true) {
                    ActionCardHandledByNavigation.OpenParentConversation(targetMessageId)
                } else {
                    null
                }
            !handledBy.inCardThread ->
                ActionCardHandledByNavigation.JumpInCurrentConversation(targetMessageId)
            else -> null
        }
    }
    if (renderedThread.isTaskConversationSurface()) {
        return if (handledBy.inCardThread) {
            null
        } else {
            ActionCardHandledByNavigation.JumpInCurrentConversation(targetMessageId)
        }
    }
    if (handledBy.inCardThread) {
        val parentChannelId = renderedThread.replyParentChannelIdForNestedOpen()?.takeIf { it.isNotBlank() } ?: return null
        return ActionCardHandledByNavigation.OpenCardThread(
            parentMessageId = cleanCardId,
            parentChannelId = parentChannelId,
            threadChannelId = knownThreadChannelId?.trim()?.takeIf { it.isNotEmpty() },
            focusedMessageId = targetMessageId,
        )
    }
    return ActionCardHandledByNavigation.JumpInCurrentConversation(targetMessageId)
}

private fun openActionCardHandledByNavigation(
    target: ActionCardHandledByNavigation,
    renderedThread: RaftThreadScreenPayload,
    threadViewModel: SharedThreadViewModel,
    onOpenThreadPayload: (RaftThreadScreenPayload) -> Unit,
    bridge: BridgeModule,
) {
    when (target) {
        is ActionCardHandledByNavigation.JumpInCurrentConversation -> {
            bridge.log("thread_action_card_handled_by_open mode=jump target=${target.messageId.take(8)}")
            threadViewModel.dispatch(
                SharedThreadIntent.JumpToMessage(
                    messageId = target.messageId,
                    switchToTab = RaftThreadTab.Chat.wireValue,
                    unreadThreadPill = false,
                )
            )
        }
        is ActionCardHandledByNavigation.OpenCardThread -> {
            bridge.log(
                "thread_action_card_handled_by_open mode=card_thread " +
                    "parent=${target.parentMessageId.take(8)} target=${target.focusedMessageId.take(8)}"
            )
            onOpenThreadPayload(
                renderedThread.replyThreadLoadingPayload(
                    parentMessageId = target.parentMessageId,
                    parentChannelId = target.parentChannelId,
                    threadChannelId = target.threadChannelId,
                    focusedMessageId = target.focusedMessageId,
                )
            )
        }
        is ActionCardHandledByNavigation.OpenParentConversation -> {
            bridge.log("thread_action_card_handled_by_open mode=parent target=${target.focusedMessageId.take(8)}")
            onOpenThreadPayload(renderedThread.parentMessageContextLoadingPayload(parentMessageId = target.focusedMessageId))
        }
    }
}
