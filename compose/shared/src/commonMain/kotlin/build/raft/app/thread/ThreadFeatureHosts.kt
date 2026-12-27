package build.raft.app.thread

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import build.raft.app.LocalPendingMentionTargetMap
import build.raft.app.LocalRaftArtifactOpenConversation
import build.raft.app.members.LocalRaftChannelJointServers
import build.raft.app.LocalRaftBridgeSyncAudience
import build.raft.app.LocalChannelEntityStore
import build.raft.app.LocalRaftChannelKinds
import build.raft.app.rememberChannelEntityComposeSourceOrAmbient
import build.raft.app.rememberRaftBridgeSyncAudienceState
import build.raft.app.members.LocalRaftJointActorSurface
import build.raft.app.members.LocalRaftMemberAppBotResolver
import build.raft.app.members.LocalRaftMemberPreviewCardSource
import build.raft.app.members.LocalRaftProfileDescriptionArtifacts
import build.raft.app.LocalRaftTimeContextProvider
import build.raft.app.LocalSharedFollowedTaskUnread
import build.raft.app.LocalToAnswerWaitingIndex
import build.raft.app.SharedFollowedTaskUnreadContext
import build.raft.app.rememberToAnswerWaitingIndex
import build.raft.app.members.LocalRaftViewerServerLogos
import build.raft.app.LocalTaskHandbackAnswersEnabled
import build.raft.app.MemberDetailIdentity
import build.raft.app.rememberTaskHandbackAnswersEnabled
import build.raft.app.RaftAgentStatusResolver
import build.raft.app.members.RaftMemberAppBotResolver
import build.raft.app.members.RaftMemberAvatarResolver
import build.raft.app.members.RaftMemberModelLabelResolver
import build.raft.app.members.RaftMemberPreviewCardSource
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.RaftTimeContextProvider
import build.raft.app.SharedThreadComposerDraftViewModel
import build.raft.app.ThreadRouteIdentity
import build.raft.app.assistant.LocalThreadAssistantOtter
import build.raft.app.assistant.ThreadAssistantOtter
import build.raft.app.assistant.newAssistantOtterHostId
import build.raft.app.assistant.rememberThreadAssistantOtter
import build.raft.app.base.BridgeModule
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Pager
import build.raft.app.data.RaftKnownEntityResolver
import build.raft.app.data.RaftRealtimeEvents
import build.raft.app.data.RaftSharedStoreProvider
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SharedComputersStore
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedConversationIdentityProvider
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedHomeStore
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.SharedTasksProjectionSlice
import build.raft.app.data.SharedTasksViewModel
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.TaskConversationDetailsState
import build.raft.app.data.TaskConversationDetailsViewModel
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.TaskConversationHeaderViewModel
import build.raft.app.data.TasksUiState
import build.raft.app.data.appLinkViewerKey
import build.raft.app.data.artifactActorMemberKindOrNull
import build.raft.app.data.homeStateForPage
import build.raft.app.shell.LocalRaftLinkNavigator
import build.raft.app.shell.RaftLinkNavigator
import build.raft.app.markdown.LocalRaftMarkdownPlainCandidateSession
import build.raft.app.markdown.LocalRaftMarkdownRenderConfig
import build.raft.app.markdown.LocalRaftMarkdownTaskRefStatuses
import build.raft.app.markdown.LocalRaftMarkdownTaskStatuses
import build.raft.app.markdown.LocalRaftMarkdownTaskStatusesPending
import build.raft.app.markdown.LocalRaftMessagePermalinkLabelResolver
import build.raft.app.markdown.RaftMarkdownPlainCandidateSession
import build.raft.app.markdown.RaftMarkdownRenderConfig
import build.raft.app.markdown.RaftMessagePermalinkLabelResolver
import build.raft.app.markdown.raftMarkdownProvidedValuesWith
import build.raft.app.memberDetailIdentity
import build.raft.app.messages
import build.raft.app.openSettingsComputerPage
import build.raft.app.settingsComputerRouteIdentity
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.parseConversationKindOrNull
import build.raft.app.members.rememberRaftMemberModelLabelResolver
import build.raft.app.members.raftOriginServerLogos
import build.raft.app.raftPlatformMessageTextPointerSelectable
import build.raft.app.rememberRaftChannelKindsState
import build.raft.app.rememberThreadPendingMentionTargetMap
import build.raft.app.resolveRaftArtifactActorSourceServerId
import build.raft.app.members.rememberThreadProfileDescriptionArtifactHost
import build.raft.app.thread.memberDetailIdentity
import build.raft.app.traceId

/**
 * The thread page's feature hosts: in-place text selection, peer read receipts, agent typing, the
 * assistant's otter, app link previews, action card names, the member labels and preview cards, the
 * task conversation it shows, and the quote reply host. Called every composition of the page's
 * feature slots from where this code stood, so its remembers keep their keys and their place; only
 * the holder is new each time.
 */
internal class ThreadFeatureHosts(
    val inPlaceTextSelectionHost: ThreadInPlaceTextSelectionHost,
    val peerReadReceipts: ThreadPeerReadReceiptsUi?,
    val agentTyping: ThreadAgentTypingUi?,
    val failedTurns: ThreadFailedTurnsUi?,
    val agentStatusChipsEnabled: Boolean,
    val workerV1Enabled: Boolean,
    val workerConversation: ThreadWorkerConversationUi?,
    val assistantOtter: ThreadAssistantOtter?,
    val appLinkPreviewHost: ThreadAppLinkPreviewHost?,
    val actionCardNames: ThreadActionCardNameLookup,
    val channelJointServers: List<build.raft.app.model.MemberServerRef>,
    val memberModelLabelResolver: RaftMemberModelLabelResolver,
    val memberPreviewCardSource: RaftMemberPreviewCardSource,
    val viewerServerLogos: Map<String, String>,
    val taskConversationId: ChannelId?,
    val taskConversationHeaderViewModel: TaskConversationHeaderViewModel?,
    val taskConversationHeaderState: TaskConversationHeaderState?,
    val taskConversationParentChannelId: ChannelId?,
    val taskConversationTasksViewModel: SharedTasksViewModel?,
    val taskConversationTasksState: TasksUiState?,
    val taskConversationTask: TaskSummary?,
    val threadTaskTitlesByNumber: Map<Int, String>,
    val taskConversationDetailsViewModel: TaskConversationDetailsViewModel?,
    val taskConversationDetailsState: TaskConversationDetailsState,
    val taskConversationJointSurface: Boolean,
    val effectiveMessageAvatarResolver: RaftMemberAvatarResolver,
    val quoteReplyHost: ThreadQuoteReplyHost,
    val voiceDictationHost: ThreadVoiceDictationHost,
)

/** The thread page's feature hosts: see [ThreadFeatureHosts]. */
@Composable
internal fun rememberThreadFeatureHosts(
    bridge: BridgeModule,
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    active: Boolean,
    currentSession: StoredAuthSession?,
    currentServerId: String?,
    newMessageMenuEnabled: Boolean,
    copiedLabel: String,
    renderedThread: RaftThreadScreenPayload,
    renderedTimelineSlice: ThreadTimelineSlice,
    initialRouteIdentity: ThreadRouteIdentity,
    serverMembersStore: SharedServerMembersStore?,
    agentStatusResolver: RaftAgentStatusResolver,
    onOpenMemberProfile: (RaftThreadScreenPayload, ThreadTimelineSlice, MemberDetailIdentity) -> Unit,
    sharedHomeState: SharedHomeState,
    threadViewerIsGuest: Boolean,
    threadServerMembersEntry: SharedServerMembersEntry,
    knownEntityResolver: RaftKnownEntityResolver,
    knownEntityAccountId: String?,
    computersStore: SharedComputersStore?,
    conversationDirectoryLookupIds: List<String>,
    taskConversation: ThreadTaskConversationState,
    headerProjectionServerId: ServerId?,
    billingDirectoryProjections: Map<String, SharedConversationDirectoryProjection>,
    conversationIdentityProvider: SharedConversationIdentityProvider?,
    memberAvatarResolver: RaftMemberAvatarResolver,
    threadMembersServerId: ServerId?,
    threadMembersChannelId: ChannelId?,
    markdownTaskContextProjectionSlice: SharedTasksProjectionSlice,
    serverTaskProjectionSlice: SharedTasksProjectionSlice,
    markdownTaskContextChannelId: ChannelId?,
    jointMessageSurface: Boolean,
    messageAvatarResolver: RaftMemberAvatarResolver,
    composerDraftViewModel: SharedThreadComposerDraftViewModel,
    threadViewModel: SharedThreadViewModel,
    realtimeEvents: RaftRealtimeEvents? = null,
    onUserDictationStart: (() -> Unit)? = null,
): ThreadFeatureHosts {
    // #proj-mobile:#425 / #proj-mobile:#87: in-place SelectionContainer stays on pointer-selectable
    // surfaces (desktop, Designed-for-iPad on Mac, and iPad with a hardware mouse/trackpad attached)
    // for mouse drag, double-click, and Cmd+C. In pointerOnly mode, finger touch gestures (long-press
    // action sheet, double-tap reactions, press wash, pull-to-refresh) remain untouched even when a
    // mouse or trackpad is attached on iPad; partial touch selection lives inside Select Text mode.
    val inPlaceSelectionEnabled = raftPlatformMessageTextPointerSelectable()
    val inPlaceTextSelectionHost =
        remember(bridge, copiedLabel) {
            ThreadInPlaceTextSelectionHost(
                enabled = inPlaceSelectionEnabled,
                pointerOnly = true,
                // Web: copying a selection shows nothing (artin 2026-11-02).
                copyText = { text -> bridge.copyToPasteboard(text) },
                copyTextWithToast = { text ->
                    bridge.copyToPasteboard(text)
                    bridge.briefToast(copiedLabel)
                },
            )
        }
    SideEffect {
        inPlaceTextSelectionHost.setEnabled(inPlaceSelectionEnabled)
    }
    // read_receipts_v0: other participants' read positions for this page's scope (null = no hydrate).
    val peerReadReceipts =
        rememberThreadPeerReadReceipts(
            payload = renderedThread,
            sharedStores = sharedStores,
            storeScope = storeScope,
            serverId = currentServerId,
            accountId = currentSession?.user?.id,
            active = active,
            serverMembersStore = serverMembersStore,
        )
    // The line above the composer: who is about to post into this conversation and, in a
    // channel, who of its agents is working (null = nobody). A Working now row opens the agent.
    val agentTyping =
        rememberThreadAgentTyping(
            payload = renderedThread,
            sharedStores = sharedStores,
            storeScope = storeScope,
            serverId = currentServerId,
            serverMembersStore = serverMembersStore,
            agentStatusResolver = agentStatusResolver,
            openAgent = { agentId ->
                memberDetailIdentity(agentId, MemberKind.Agent, currentServerId)?.let { identity ->
                    onOpenMemberProfile(renderedThread, renderedTimelineSlice, identity)
                }
            },
        )
    // worker_v1: per-server feature gate for the conversation Worker status line and worker.ended record rows.
    val workerV1FlagRevision = rememberServerFeatureFlagRevision(sharedStores.serverFeatureFlags)
    val workerV1ServerId = currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)
    val workerV1Enabled =
        remember(sharedStores.serverFeatureFlags, workerV1ServerId, workerV1FlagRevision) {
            sharedStores.serverFeatureFlags.isWorkerV1Enabled(workerV1ServerId)
        }
    val failedTurnNoticeEnabled =
        remember(sharedStores.serverFeatureFlags, workerV1ServerId, workerV1FlagRevision) {
            sharedStores.serverFeatureFlags.isFailedTurnNoticeEnabled(workerV1ServerId)
        }
    val agentStatusChipsEnabled =
        remember(sharedStores.serverFeatureFlags, workerV1ServerId, workerV1FlagRevision) {
            sharedStores.serverFeatureFlags.isAgentStatusChipsEnabled(workerV1ServerId)
        }
    val quotaResetAutoResumeEnabled =
        remember(sharedStores.serverFeatureFlags, workerV1ServerId, workerV1FlagRevision) {
            sharedStores.serverFeatureFlags.isQuotaResetAutoResumeEnabled(workerV1ServerId)
        }
    val failedTurns =
        rememberThreadFailedTurns(
            failedTurnNoticeEnabled = failedTurnNoticeEnabled,
            quotaResetAutoResumeEnabled = quotaResetAutoResumeEnabled,
            payload = renderedThread,
            sharedStores = sharedStores,
            storeScope = storeScope,
            serverId = currentServerId,
            serverMembersStore = serverMembersStore,
            realtimeEvents = realtimeEvents,
            onShowToast = { text -> bridge.briefToast(text) },
            onShowErrorToast = { text, traceId -> bridge.errorToast(text, traceId) },
            onCopyText = { text ->
                bridge.copyToPasteboard(text)
                bridge.briefToast(copiedLabel)
            },
            openAgent = { agentId ->
                memberDetailIdentity(agentId, MemberKind.Agent, currentServerId)?.let { identity ->
                    onOpenMemberProfile(renderedThread, renderedTimelineSlice, identity)
                }
            },
        )
    val typingAgentIds =
        remember(agentTyping) {
            agentTyping?.agents?.mapTo(HashSet()) { it.agentId }.orEmpty()
        }
    val workerConversation =
        rememberThreadWorkerConversation(
            workerV1Enabled = workerV1Enabled,
            payload = renderedThread,
            taskConversation = taskConversation,
            sharedStores = sharedStores,
            storeScope = storeScope,
            serverId = currentServerId,
            serverMembersStore = serverMembersStore,
            typingAgentIds = typingAgentIds,
            realtimeEvents = realtimeEvents,
            openAgent = { agentId ->
                memberDetailIdentity(agentId, MemberKind.Agent, currentServerId)?.let { identity ->
                    onOpenMemberProfile(renderedThread, renderedTimelineSlice, identity)
                }
            },
        )
    // The personal assistant's otter (web AssistantOtterAnchor): on this conversation's composer
    // when the assistant is ready with its DM, never on that DM or a thread in it.
    val assistantOtterHostId = remember { newAssistantOtterHostId() }
    val assistantOtterInSplitPane = threadInSplitDetailPane()
    val assistantOtterReplyThread = renderedThread.surfaceKind == RaftThreadSurfaceKind.ReplyThread
    val assistantOtter =
        rememberThreadAssistantOtter(
            store = remember(sharedStores, storeScope) { sharedStores.myAssistantStore(storeScope) },
            featureFlags = sharedStores.serverFeatureFlags,
            serverMembersStore = serverMembersStore,
            homeState = sharedHomeState,
            serverId = currentServerId,
            userId = currentSession?.user?.id,
            viewerIsGuest = threadViewerIsGuest,
            conversationChannelId =
                if (assistantOtterReplyThread) renderedThread.parentChannelId else renderedThread.streamChannelId,
            hostId = assistantOtterHostId,
            wide = assistantOtterInSplitPane,
            replyThread = assistantOtterReplyThread,
            pageActive = active,
            // A thread's composer also names the thread: opened from here, the assistant's DM
            // attaches it (web ThreadPanel's AssistantOtterAnchor threadParentMessageId/Text).
            threadParentMessageId =
                renderedThread.parentMessageId?.takeIf { assistantOtterReplyThread && it.isNotBlank() }
                    ?: renderedThread.originParentMessageId?.takeIf { assistantOtterReplyThread && it.isNotBlank() },
            threadParentText =
                renderedTimelineSlice.originMessage
                    ?.takeIf { message ->
                        assistantOtterReplyThread &&
                            message.id == (renderedThread.parentMessageId ?: renderedThread.originParentMessageId)
                    }
                    ?.body,
        )
    // App link previews (artin #20 lane L): this viewer on this Server, asked once per conversation.
    val appLinkPreviewViewerId = currentSession?.user?.id?.takeIf(String::isNotBlank)
    val appLinkPreviewConversationId = renderedThread.streamChannelId ?: initialRouteIdentity.instanceKey
    val currentPageActive by rememberUpdatedState(active)
    val currentOnOpenMemberProfile by rememberUpdatedState(onOpenMemberProfile)
    val currentArtifactThread by rememberUpdatedState(renderedThread)
    val currentArtifactTimelineSlice by rememberUpdatedState(renderedTimelineSlice)
    val currentArtifactMembersStore by rememberUpdatedState(serverMembersStore)
    val artifactPinHost =
        build.raft.app.rememberArtifactPinHost(
            serverId = currentServerId,
            announcementStore = remember(sharedStores, storeScope) { sharedStores.channelAnnouncementStore(storeScope) },
            channelAuthorityStore = sharedStores.channelAuthorityStore,
            homeStore = remember(sharedStores, storeScope) { sharedStores.sharedHomeStore(storeScope) },
            featureFlags = sharedStores.serverFeatureFlags,
            onSuccessToast = { message ->
                bridge.toastWithIntent(message, build.raft.designsystem.components.RaftToastIntent.Success)
            },
            onErrorToast = { message, traceId -> bridge.errorToast(message, traceId) },
            conversationKey = appLinkPreviewConversationId,
        )
    val appLinkPreviewHost =
        remember(sharedStores, appLinkPreviewViewerId, currentServerId, appLinkPreviewConversationId, artifactPinHost) {
            val viewerId = appLinkPreviewViewerId
            val serverId = currentServerId
            if (viewerId == null || serverId == null) {
                null
            } else {
                ThreadAppLinkPreviewHost(
                    store = sharedStores.appLinkPreviewStore,
                    viewerKey = appLinkViewerKey(viewerId, serverId),
                    serverId = serverId,
                    conversationId = appLinkPreviewConversationId,
                    toast = { message -> bridge.toast(message) },
                    toastWithIntent = { message, intent -> bridge.toastWithIntent(message, intent) },
                    toastWithAction = { message, actionLabel, onAction -> bridge.toastWithAction(message, actionLabel, onAction) },
                    errorToast = { message, traceId -> bridge.errorToast(message, traceId) },
                    copyText = { text -> bridge.copyToPasteboard(text) },
                    // Workspace Artifacts links (behind workspace_artifacts_v0, read per message).
                    artifacts =
                        ThreadArtifactLinkHost(
                            summaries = sharedStores.artifactSummaryStore,
                            appHosts = sharedStores.clientConfigStore.appHosts,
                            featureFlags = sharedStores.serverFeatureFlags,
                            webBaseUrl = sharedStores.apiEnvironmentStore.current().webUrl,
                            screenshots = sharedStores.artifactScreenshotStore,
                            readerId = viewerId,
                            follows = sharedStores.artifactFollowStore,
                            isPageVisible = { currentPageActive },
                            attachmentSaves = sharedStores.artifactAttachmentSavesStore,
                            onOpenActorProfile = { actor ->
                                val actorId = actor.id?.trim()?.takeIf { it.isNotEmpty() }
                                val kind = artifactActorMemberKindOrNull(actor)
                                if (actorId != null && kind != null) {
                                    val sourceServerId =
                                        resolveRaftArtifactActorSourceServerId(
                                            actorId = actorId,
                                            kind = kind,
                                            serverId = serverId,
                                            membersStore = currentArtifactMembersStore,
                                        )
                                    memberDetailIdentity(actorId, kind, sourceServerId?.value ?: serverId)?.let { identity ->
                                        currentOnOpenMemberProfile(currentArtifactThread, currentArtifactTimelineSlice, identity)
                                    }
                                }
                            },
                            pinHost = artifactPinHost,
                        ),
                    // The batched link-card read (App link cards v2).
                    batchedRead = true,
                    installedAppOrigins = sharedStores.threadInstalledAppOriginResolver(viewerId, serverId),
                )
            }
        }
    // Action cards store ids; show the names this server's roster (and channels) already hold.
    val actionCardNames =
        rememberThreadActionCardNameLookup(
            members = threadServerMembersEntry,
            serverId = currentServerId,
            jointActors = serverMembersStore?.jointActors,
            knownEntities = knownEntityResolver,
            accountId = knownEntityAccountId,
            knownEntitiesRevision = sharedHomeState.content,
            // Computers are named from this server's list only (botiverse/slock #14234).
            computersStore = computersStore,
        )
    // The profile card an @mention in a message, or an author's avatar, opens under a mouse or
    // trackpad pointer (web MentionLink): a mention is the member its click opens.
    val currentMentionThread by rememberUpdatedState(renderedThread)
    // Connected servers of this external channel (or parent channel for reply threads / tasks):
    // feeds server logos & names into message authors, @ badges, and profile preview cards.
    val channelJointServers =
        rememberThreadChannelJointServers(
            lookupIds = conversationDirectoryLookupIds,
            parentChannelId = renderedThread.parentChannelId,
            taskParentChannelId = taskConversation.parentChannelId?.value,
            serverId = headerProjectionServerId?.value,
            projections = billingDirectoryProjections,
            conversationIdentityProvider = conversationIdentityProvider,
            homeContentRevision = sharedHomeState.content,
        )
    val memberModelLabelResolver =
        rememberRaftMemberModelLabelResolver(
            serverMembersStore = serverMembersStore,
            serverId = headerProjectionServerId?.value,
            knownServers = channelJointServers,
        )
    val openComputerPager = LocalActivity.current.getPager() as? Pager
    val openComputerServerId = headerProjectionServerId?.value ?: currentServerId ?: storeScope.initialServerId
    val memberPreviewCardSource =
        remember(
            serverMembersStore,
            headerProjectionServerId,
            agentStatusResolver,
            memberAvatarResolver,
            threadMembersServerId,
            threadMembersChannelId,
            channelJointServers,
            threadViewerIsGuest,
            openComputerPager,
            openComputerServerId,
            storeScope,
        ) {
            RaftMemberPreviewCardSource(
                serverMembersStore = serverMembersStore,
                serverId = headerProjectionServerId?.value,
                agentStatusResolver = agentStatusResolver,
                memberAvatarResolver = memberAvatarResolver,
                knownServers = channelJointServers,
                viewerIsGuest = threadViewerIsGuest,
                resolveMention = { label ->
                    val serverMembers =
                        if (serverMembersStore == null || threadMembersServerId == null) {
                            emptyList()
                        } else {
                            serverMembersStore.currentServerMembers(threadMembersServerId) +
                                threadMembersChannelId
                                    ?.let { serverMembersStore.currentChannelMembers(threadMembersServerId, it) }
                                    .orEmpty()
                        }
                    currentMentionThread.resolveMarkdownMentionOpenTarget(label, serverMembers)?.identity
                },
                resolveExternalMember = { projectionId ->
                    if (serverMembersStore == null || threadMembersServerId == null || threadMembersChannelId == null) {
                        null
                    } else {
                        serverMembersStore
                            .currentChannelExternalMembers(threadMembersServerId, threadMembersChannelId)
                            .firstOrNull { it.id == projectionId }
                    }
                },
                onOpenComputer =
                    if (openComputerPager != null && !openComputerServerId.isNullOrBlank()) {
                        { machineId ->
                            settingsComputerRouteIdentity(openComputerServerId, machineId)?.let { target ->
                                openComputerPager.openSettingsComputerPage(storeScope, target)
                            }
                        }
                    } else {
                        null
                    },
            )
        }
    // Member labels (web #14535/#15817): viewer's joined servers overlaid with this external
    // channel's `jointServers[].serverAvatarUrl` so badges show other servers' logos too.
    val viewerServerLogos =
        remember(currentSession?.servers, channelJointServers) {
            raftOriginServerLogos(currentSession?.servers.orEmpty().map { it.id to it.avatarUrl }, channelJointServers)
        }
    val taskConversationId = taskConversation.conversationId
    val taskConversationHeaderViewModel = taskConversation.headerViewModel
    val taskConversationHeaderState = taskConversation.headerState
    val taskConversationParentChannelId = taskConversation.parentChannelId
    val taskConversationTasksViewModel = taskConversation.tasksViewModel
    val taskConversationTasksState = taskConversation.tasksState
    val taskConversationTask = taskConversation.task
    val threadTaskTitlesByNumber =
        remember(
            markdownTaskContextProjectionSlice.tasks,
            serverTaskProjectionSlice,
            markdownTaskContextChannelId,
            taskConversationTask,
        ) {
            threadTaskTitlesByNumber(
                channelTasks = markdownTaskContextProjectionSlice.tasks,
                serverProjectionSlice = serverTaskProjectionSlice,
                currentChannelId = markdownTaskContextChannelId?.value,
                currentTask = taskConversationTask,
            )
        }
    val taskConversationDetailsViewModel = taskConversation.detailsViewModel
    val taskConversationDetailsState = taskConversation.detailsState
    val taskConversationJointSurface =
        resolveThreadJointSurface(
            jointMessageSurface = jointMessageSurface,
            taskChannelType = taskConversationTask?.channelType,
            taskParentChannelId = taskConversationParentChannelId,
            currentServerId = currentServerId,
            conversationIdentityProvider = conversationIdentityProvider,
        )
    val effectiveMessageAvatarResolver =
        remember(messageAvatarResolver, taskConversationJointSurface) {
            messageAvatarResolver.forJointSurface(taskConversationJointSurface)
        }
    val quoteReplyHost =
        rememberThreadQuoteReplyHost(
            serverId = currentServerId,
            renderedThread = renderedThread,
            timelineMessages = renderedTimelineSlice.messages,
            originMessage = renderedTimelineSlice.originMessage,
            serverMembersStore = serverMembersStore,
            currentSession = currentSession,
            memberAvatarResolver = effectiveMessageAvatarResolver,
            composerDraftViewModel = composerDraftViewModel,
            threadViewModel = threadViewModel,
            bridge = bridge,
        )
    val voiceDictationHost =
        rememberThreadVoiceDictationHost(
            sharedStores = sharedStores,
            storeScope = storeScope,
            active = active,
            currentSession = currentSession,
            currentServerId = currentServerId,
            headerProjectionServerId = headerProjectionServerId,
            renderedThread = renderedThread,
            viewerIsGuest = threadViewerIsGuest,
            timelineMessages = renderedTimelineSlice.messages,
            originMessage = renderedTimelineSlice.originMessage,
            onUserDictationStart = onUserDictationStart,
        )
    return ThreadFeatureHosts(
        inPlaceTextSelectionHost = inPlaceTextSelectionHost,
        peerReadReceipts = peerReadReceipts,
        agentTyping = agentTyping,
        failedTurns = failedTurns,
        agentStatusChipsEnabled = agentStatusChipsEnabled,
        workerV1Enabled = workerV1Enabled,
        workerConversation = workerConversation,
        assistantOtter = assistantOtter,
        appLinkPreviewHost = appLinkPreviewHost,
        actionCardNames = actionCardNames,
        channelJointServers = channelJointServers,
        memberModelLabelResolver = memberModelLabelResolver,
        memberPreviewCardSource = memberPreviewCardSource,
        viewerServerLogos = viewerServerLogos,
        taskConversationId = taskConversationId,
        taskConversationHeaderViewModel = taskConversationHeaderViewModel,
        taskConversationHeaderState = taskConversationHeaderState,
        taskConversationParentChannelId = taskConversationParentChannelId,
        taskConversationTasksViewModel = taskConversationTasksViewModel,
        taskConversationTasksState = taskConversationTasksState,
        taskConversationTask = taskConversationTask,
        threadTaskTitlesByNumber = threadTaskTitlesByNumber,
        taskConversationDetailsViewModel = taskConversationDetailsViewModel,
        taskConversationDetailsState = taskConversationDetailsState,
        taskConversationJointSurface = taskConversationJointSurface,
        effectiveMessageAvatarResolver = effectiveMessageAvatarResolver,
        quoteReplyHost = quoteReplyHost,
        voiceDictationHost = voiceDictationHost,
    )
}

internal fun resolveThreadJointSurface(
    jointMessageSurface: Boolean,
    taskChannelType: String?,
    taskParentChannelId: ChannelId?,
    currentServerId: String?,
    conversationIdentityProvider: SharedConversationIdentityProvider?,
): Boolean =
    jointMessageSurface ||
        parseConversationKindOrNull(taskChannelType) == ConversationKind.Joint ||
        (taskParentChannelId?.value?.let { id ->
            currentServerId?.let(::ServerId)?.let { server ->
                conversationIdentityProvider?.resolveProjection(server, id)?.conversationKind == ConversationKind.Joint
            }
        } == true)

/**
 * The composition locals the thread page's feature slots provide, built from the feature hosts and
 * the page's values. Called every composition of the feature slots from where this code stood, so
 * the remembers inside keep their keys and their place.
 */
@Composable
internal fun rememberThreadProvidedValues(
    sharedStores: RaftSharedStoreProvider,
    storeScope: RaftShellStoreScope,
    bridge: BridgeModule,
    currentSession: StoredAuthSession?,
    currentServerId: String?,
    headerProjectionServerId: ServerId?,
    renderedThread: RaftThreadScreenPayload,
    sharedHomeStore: SharedHomeStore?,
    quoteReplyHost: ThreadQuoteReplyHost,
    voiceDictationHost: ThreadVoiceDictationHost? = null,
    viewerServerLogos: Map<String, String>,
    channelJointServers: List<build.raft.app.model.MemberServerRef>,
    memberPreviewCardSource: RaftMemberPreviewCardSource,
    appLinkPreviewHost: ThreadAppLinkPreviewHost?,
    inPlaceTextSelectionHost: ThreadInPlaceTextSelectionHost,
    peerReadReceipts: ThreadPeerReadReceiptsUi?,
    agentTyping: ThreadAgentTypingUi?,
    failedTurns: ThreadFailedTurnsUi? = null,
    agentStatusChipsEnabled: Boolean = false,
    workerV1Enabled: Boolean = false,
    workerConversation: ThreadWorkerConversationUi? = null,
    assistantOtter: ThreadAssistantOtter?,
    threadRouteAttachmentActions: ThreadRouteAttachmentActions,
    attachmentDownloadHost: ThreadAttachmentDownloadHost?,
    messagePermalinkLabelResolver: RaftMessagePermalinkLabelResolver,
    markdownTaskStatuses: Map<Int, TaskStatus>?,
    markdownTaskRefStatuses: Map<String, TaskStatus>,
    threadTaskTitlesByNumber: Map<Int, String>,
    markdownTaskContextChannelId: ChannelId?,
    singleParagraphLightPathEnabled: Boolean,
    threadReverseLayoutEnabled: Boolean,
    feedbackCardEntryEnabled: Boolean,
    taskConversationJointSurface: Boolean,
    messageBodyOwnerKey: String?,
    actionCardNames: ThreadActionCardNameLookup,
    threadServerMembersEntry: SharedServerMembersEntry,
    threadChannelMembersSlice: SharedServerChannelMembersSlice,
    threadMembersServerId: ServerId?,
    serverMembersStore: SharedServerMembersStore?,
    actionCardSpecHost: ThreadActionCardSpecHost,
    threadKeyboardTapDismissal: ThreadKeyboardTapDismissal,
    threadPointerSessionKey: Int,
    threadMessageLongPressGestureOwnerStore: ThreadMessageLongPressGestureOwnerStore,
    pendingReactionVisuals: Map<ThreadReactionPendingKey, ThreadReactionPendingVisual>,
    memberAppBotResolver: RaftMemberAppBotResolver,
    timeContextProvider: RaftTimeContextProvider,
    plainCandidateCensusSession: RaftMarkdownPlainCandidateSession?,
    messageMutationHost: ThreadMessageMutationHost? = null,
    voiceCallRecordViewerHost: ThreadVoiceCallRecordViewerHost? = null,
    linkNavigator: RaftLinkNavigator? = null,
    threadHeaderCatchUpFlow: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
): Array<ProvidedValue<*>> {
    val channelEntitySource = rememberChannelEntityComposeSourceOrAmbient(sharedStores.channelEntityStore)
    val threadProvidedValues = raftMarkdownProvidedValuesWith(
        listOfNotNull<ProvidedValue<*>>(
            linkNavigator?.let { LocalRaftLinkNavigator provides it },
            threadHeaderCatchUpFlow?.let { LocalThreadHeaderCatchUpFlow provides it },
            LocalPhoneConversationHeaderPrimaryConfig provides
                rememberPhoneConversationHeaderPrimaryConfig(
                    flags = sharedStores.serverFeatureFlags,
                    serverId = headerProjectionServerId,
                ),
            LocalTaskWaitingOnYouEnabled provides
                rememberTaskWaitingOnYouEnabled(
                    flags = sharedStores.serverFeatureFlags,
                    serverId = headerProjectionServerId ?: currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId),
                ),
            LocalTaskHandbackAnswersEnabled provides
                rememberTaskHandbackAnswersEnabled(
                    flags = sharedStores.serverFeatureFlags,
                    serverId = headerProjectionServerId ?: currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId),
                ),
            LocalToAnswerWaitingIndex provides
                rememberToAnswerWaitingIndex(
                    toAnswerStore = sharedStores.toAnswerStore,
                    serverFeatureFlags = sharedStores.serverFeatureFlags,
                    serverId = headerProjectionServerId ?: currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId),
                ),
            LocalThreadMessageGenUiEnabled provides
                rememberThreadMessageGenUiEnabled(
                    flags = sharedStores.serverFeatureFlags,
                    serverId = headerProjectionServerId ?: currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId),
                ),
            LocalThreadMessageActionMetadataHost provides
                rememberThreadMessageActionMetadataHost(
                    sharedStores = sharedStores,
                    storeScope = storeScope,
                    serverId = headerProjectionServerId?.value ?: currentServerId,
                    surfaceKind = renderedThread.surfaceKind,
                    defaultChannelId = renderedThread.actionCardRereadChannelId(),
                    parentChannelId = renderedThread.parentChannelId,
                    originMessageId =
                        renderedThread.originMessage?.id
                            ?: renderedThread.parentMessageId
                            ?: renderedThread.originParentMessageId,
                ),
            LocalThreadQuoteReplyHost provides quoteReplyHost,
            LocalThreadVoiceDictationHost provides voiceDictationHost,
            LocalThreadSyncCorePrefetchGate provides
                remember(sharedStores.syncCorePrefetchQueue, currentServerId) {
                    ThreadSyncCorePrefetchGate(
                        flagRevision = sharedStores.syncCorePrefetchQueue.flagRevision,
                        isEnabled = { sharedStores.syncCorePrefetchQueue.isEnabled(currentServerId) },
                    )
                },
            LocalRaftViewerServerLogos provides viewerServerLogos,
            LocalRaftChannelJointServers provides channelJointServers,
            // One channel-kind glyph per channel (forward targets, composer suggestions). Read
            // from values this lambda already captures (see the JVM-limit note below).
            LocalChannelEntityStore provides channelEntitySource,
            LocalRaftChannelKinds provides
                rememberRaftChannelKindsState(
                    homeState = sharedHomeStore.homeStateForPage(),
                    channelEntitySource = channelEntitySource,
                ),
            LocalRaftBridgeSyncAudience provides rememberRaftBridgeSyncAudienceState(sharedHomeStore.homeStateForPage()),
            LocalRaftMemberPreviewCardSource provides memberPreviewCardSource,
            LocalThreadAppLinkPreviewHost provides appLinkPreviewHost,
            build.raft.app.agents.LocalAgentMigrationReadHub provides
                remember(sharedStores, storeScope) { sharedStores.agentMigrationReadHub(storeScope) },
            LocalRaftProfileDescriptionArtifacts provides rememberThreadProfileDescriptionArtifactHost(appLinkPreviewHost),
            // The conversation its Artifacts (cards, links, Files) are opened from (`hostConversation`).
            // From values this lambda already captures (see the JVM-limit note below).
            LocalRaftArtifactOpenConversation provides renderedThread.artifactOpenConversationId(),
            LocalThreadInPlaceTextSelectionHost provides inPlaceTextSelectionHost,
            LocalThreadPeerReadReceipts provides peerReadReceipts,
            LocalThreadAgentTyping provides agentTyping,
            LocalThreadFailedTurns provides failedTurns,
            LocalThreadAgentStatusChips provides agentStatusChipsEnabled,
            LocalThreadWorkerV1Enabled provides workerV1Enabled,
            LocalThreadWorkerConversation provides workerConversation,
            LocalThreadAssistantOtter provides assistantOtter,
            LocalThreadMessageMutationHost provides messageMutationHost,
            LocalThreadVoiceCallRecordViewerHost provides voiceCallRecordViewerHost,
            // The assistant DM's receipt and WeChat notice cards. Read from values this lambda
            // already captures (see the JVM-limit note below).
            LocalThreadAssistantDmCards provides
                rememberThreadAssistantDmCardsHost(
                    sharedStores = sharedStores,
                    storeScope = storeScope,
                    serverId = currentServerId,
                    userId = currentSession?.user?.id,
                    conversationChannelId =
                        renderedThread.streamChannelId.takeIf { renderedThread.surfaceKind != RaftThreadSurfaceKind.ReplyThread },
                    bridge = bridge,
                ),
            LocalThreadInlineVideoPreviewHost provides threadRouteAttachmentActions.inlineVideoPreviewHost(),
            LocalThreadInlineAudioPreviewHost provides threadRouteAttachmentActions.inlineAudioPreviewHost(),
            LocalThreadInlineImageFallbackHost provides threadRouteAttachmentActions.inlineImageFallbackHost(),
            LocalThreadAttachmentDownloadHost provides attachmentDownloadHost,
            build.raft.app.files.LocalThreadAttachmentDiffSummaryHost provides
                remember(sharedStores, storeScope, currentSession?.user?.id) {
                    build.raft.app.files.RaftThreadAttachmentDiffSummaryHost(sharedStores.networkClient(storeScope))
                },
            LocalRaftMessagePermalinkLabelResolver provides messagePermalinkLabelResolver,
            LocalRaftMarkdownTaskStatuses provides markdownTaskStatuses,
            LocalRaftMarkdownTaskRefStatuses provides markdownTaskRefStatuses,
            LocalThreadTaskTitlesByNumber provides threadTaskTitlesByNumber,
            // The conversation has a task source that has not loaded yet: task refs keep the
            // status chip's shape in a neutral look until it does.
            LocalRaftMarkdownTaskStatusesPending provides
                (markdownTaskStatuses == null && markdownTaskContextChannelId != null),
            // web MessageMarkdownBody: a Raft message permalink in a message body is a
            // PermalinkReferenceChip (link icon, the conversation, a mono "msg"), not a bare URL.
            LocalRaftMarkdownRenderConfig provides
                remember(singleParagraphLightPathEnabled) {
                    RaftMarkdownRenderConfig(
                        renderMessagePermalinksAsTag = true,
                        singleParagraphLightPath = singleParagraphLightPathEnabled,
                    )
                },
            LocalThreadReverseLayout provides threadReverseLayoutEnabled,
            LocalThreadFeedbackCardEntryEnabled provides feedbackCardEntryEnabled,
            LocalThreadViewerServerId provides currentServerId,
            // A joint channel's conversation (including a task conversation in one, slock #14517):
            // every person's face (hand-off card, task head, typing, followers, composer chips)
            // reads the other server's people as its message rows do.
            LocalRaftJointActorSurface provides taskConversationJointSurface,
            // The Add Reaction picker keeps its skin tone and frequently used emoji per account.
            LocalRaftEmojiPickerOwnerKey provides messageBodyOwnerKey,
            LocalThreadActionCardNames provides actionCardNames,
            LocalThreadReminderNoticeHost provides
                rememberThreadReminderNoticeHost(
                    sharedStores = sharedStores,
                    storeScope = storeScope,
                    bridge = bridge,
                    currentSession = currentSession,
                    currentServerId = currentServerId,
                    headerProjectionServerId = headerProjectionServerId,
                    renderedThread = renderedThread,
                    threadServerMembersEntry = threadServerMembersEntry,
                ),
            LocalPendingMentionTargetMap provides
                rememberThreadPendingMentionTargetMap(
                    serverMembersEntry = threadServerMembersEntry,
                    channelMembersSlice = threadChannelMembersSlice,
                    payloadMembers = renderedThread.members,
                    payloadMemberCandidates = renderedThread.memberCandidates,
                    serverId = threadMembersServerId,
                    jointActors = serverMembersStore?.jointActors,
                ),
            LocalThreadActionCardSpecHost provides actionCardSpecHost,
            LocalThreadKeyboardTapDismissal provides threadKeyboardTapDismissal,
            LocalThreadMessagePointerSessionKey provides threadPointerSessionKey,
            LocalThreadMessageLongPressGestureOwnerStore provides
                threadMessageLongPressGestureOwnerStore,
            LocalThreadPendingReactionVisuals provides pendingReactionVisuals,
            LocalRaftMemberAppBotResolver provides memberAppBotResolver,
            LocalRaftTimeContextProvider provides timeContextProvider,
            LocalSharedFollowedTaskUnread provides
                run {
                    val unreadServerId = currentServerId ?: headerProjectionServerId?.value
                    remember(unreadServerId, sharedStores.followedTaskUnreadStore) {
                        SharedFollowedTaskUnreadContext(
                            serverId = unreadServerId,
                            store = sharedStores.followedTaskUnreadStore,
                        )
                    }
                }
        ).toTypedArray(),
        LocalRaftMarkdownPlainCandidateSession,
        plainCandidateCensusSession
    )
    return threadProvidedValues
}
