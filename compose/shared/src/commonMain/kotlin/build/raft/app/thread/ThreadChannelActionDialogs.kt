package build.raft.app.thread

import build.raft.designsystem.haptics.rememberRaftHaptics
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftDialogFooter
import build.raft.app.RaftDialogPresentation
import build.raft.app.RaftLogLevel
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.RaftUnifiedDialog
import build.raft.app.ThreadLaunchConversationIdentity
import build.raft.app.buildThreadLaunchConversationIdentity
import build.raft.app.compat.pager.Pager
import build.raft.app.currentRaftDateTimeContext
import build.raft.app.components.RaftUiBanner
import build.raft.app.components.RaftUiBannerSize
import build.raft.app.components.RaftUiBannerStatus
import build.raft.app.data.ArchivedNameCollision
import build.raft.app.data.CreateChannelRequest
import build.raft.app.data.CreateChannelResult
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.DataResult
import build.raft.app.data.ExternalInviteAnswer
import build.raft.app.data.ExternalInvitesApi
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.InviteConnectableServer
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.ScreenError
import build.raft.app.data.SendExternalInvitesResult
import build.raft.app.data.ServerConnectOutcome
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeIntent
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedHomeStore
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersLoadStatus
import build.raft.app.data.SharedServerMembersStore
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.archivedNameCollisionOrNull
import build.raft.app.data.isActionCardExpiredRefusal
import build.raft.app.data.isGuestServerRole
import build.raft.app.data.markedExpired
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.members.RaftMemberAvatar
import build.raft.app.members.RaftMemberAvatarIdentity
import build.raft.app.members.RaftMemberPickerKey
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.raftArgbHex
import build.raft.app.raftLogger
import build.raft.app.resources.*
import build.raft.app.CreateExternalChannelDataSource
import build.raft.app.CreateExternalChannelEffect
import build.raft.app.CreateExternalChannelIntent
import build.raft.app.CreateExternalChannelStore
import build.raft.app.ExternalInvitesEffect
import build.raft.app.externalChannelCreateAccess
import build.raft.app.get
import build.raft.app.postExternalInviteToasts
import build.raft.app.settings.CreateChannelSlackBridgeApplyResult
import build.raft.app.settings.RaftUpgradeGate
import build.raft.app.settings.SharedCreateChannelDialog
import build.raft.app.settings.SharedCreateChannelVisibility
import build.raft.app.settings.buildAppShellThreadPayload
import build.raft.app.settings.externalSlotUpgradeContext
import build.raft.app.settings.openRaftUpgradeDialog
import build.raft.app.settings.openSettingsBillingPage
import build.raft.app.settings.rememberCreateChannelSlackBridgeController
import build.raft.app.settings.settingsBillingOffersUpgrade
import build.raft.app.toThreadLaunchConversationIdentity
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Dialog state for confirming/editing a `channel:create` action card (web `CreateChannelDialog`). */
internal data class ThreadCreateChannelActionDialogState(
    val messageId: String,
    val card: ThreadActionCard,
    val submitting: Boolean = false,
    val errorMessage: String? = null,
    val errorTraceId: String? = null,
    val archivedCollision: ArchivedNameCollision? = null,
)

/** Dialog state for confirming/editing a `channel:add_member` action card (web `AddMembersDialog`). */
internal data class ThreadAddMembersActionDialogState(
    val messageId: String,
    val card: ThreadActionCard,
    val submitting: Boolean = false,
    val errorMessage: String? = null,
    val errorTraceId: String? = null,
)

/**
 * Groups the two channel action-card confirmation dialog states in one object so `ThreadPage.kt`
 * (`SharedThreadRouteContentContent`, JVM method-size ratcheted) adds zero extra captured locals.
 * Backed by [MutableStateFlow] rather than Compose snapshot state to satisfy guardrail #264.
 */
internal class ThreadChannelActionDialogStates(
    val createChannel: MutableStateFlow<ThreadCreateChannelActionDialogState?> = MutableStateFlow(null),
    val addMembers: MutableStateFlow<ThreadAddMembersActionDialogState?> = MutableStateFlow(null),
    val migrateAgentBatch: MutableStateFlow<ThreadMigrateAgentBatchActionDialogState?> = MutableStateFlow(null),
    val createExternalAgent: MutableStateFlow<ThreadCreateExternalAgentDialogState?> = MutableStateFlow(null),
    val cancelExternalAgentLogin: MutableStateFlow<ThreadCancelExternalAgentLoginDialogState?> = MutableStateFlow(null),
)

internal data class ThreadAddMemberCandidate(
    val kind: MemberKind,
    val id: String,
    val displayName: String,
    val handle: String?,
    val avatarWireValue: String?,
) {
    val pickerKey: RaftMemberPickerKey get() = RaftMemberPickerKey(kind, id)
}

/**
 * Resolves the removable candidate list for a `channel:add_member` action card (web
 * `AddMembersDialog`): filters out members already present in [existingMemberKeys] and Guests who
 * cannot be added to another channel, and resolves display names from [serverMembers].
 */
internal fun resolveChannelAddMembersCandidates(
    humanIds: List<String>,
    agentIds: List<String>,
    existingMemberKeys: Set<Pair<MemberKind, String>>,
    serverMembers: List<MemberProfile>,
    fallbackLabelForId: (MemberKind, String) -> String? = { _, _ -> null },
): List<ThreadAddMemberCandidate> {
    val profileByKey = serverMembers.associateBy { it.kind to it.id.value }
    val seen = LinkedHashSet<Pair<MemberKind, String>>()
    val out = ArrayList<ThreadAddMemberCandidate>(humanIds.size + agentIds.size)
    fun addIds(kind: MemberKind, ids: List<String>) {
        for (raw in ids) {
            val id = raw.trim()
            if (id.isEmpty()) continue
            val key = kind to id
            if (!seen.add(key)) continue
            if (key in existingMemberKeys) continue
            val profile = profileByKey[key]
            if (kind == MemberKind.Human && isGuestServerRole(profile?.serverRole)) continue
            val displayName =
                profile?.displayName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: profile?.handle?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
                    ?: fallbackLabelForId(kind, id)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: id
            val handle = profile?.handle?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }
            out +=
                ThreadAddMemberCandidate(
                    kind = kind,
                    id = id,
                    displayName = displayName,
                    handle = handle,
                    avatarWireValue = profile?.avatar?.wireValue,
                )
        }
    }
    addIds(MemberKind.Agent, agentIds)
    addIds(MemberKind.Human, humanIds)
    return out
}

@Composable
internal fun ThreadAddMembersActionDialog(
    messageId: String,
    targetChannelName: String?,
    draftHint: String?,
    candidates: List<ThreadAddMemberCandidate>,
    loadingMembers: Boolean,
    submitting: Boolean,
    errorMessage: String?,
    serverId: String?,
    onDismiss: () -> Unit,
    onConfirm: (selectedHumanIds: List<String>, selectedAgentIds: List<String>) -> Unit,
) {
    // Web AddMembersDialog seed-once rule: once non-empty candidates resolve, select all of them
    // once; subsequent store refreshes must not restore candidates the user already removed.
    var seeded by remember(messageId) { mutableStateOf(false) }
    var selectedKeys by remember(messageId) { mutableStateOf<Set<RaftMemberPickerKey>>(emptySet()) }
    LaunchedEffect(messageId, candidates) {
        if (!seeded && candidates.isNotEmpty()) {
            seeded = true
            selectedKeys = candidates.mapTo(LinkedHashSet()) { it.pickerKey }
        } else if (seeded) {
            val validKeys = candidates.mapTo(HashSet()) { it.pickerKey }
            selectedKeys = selectedKeys.filterTo(LinkedHashSet()) { it in validKeys }
        }
    }
    val visibleSelected = candidates.filter { it.pickerKey in selectedKeys }
    val selectedCount = visibleSelected.size
    val nothingToAdd = !loadingMembers && candidates.isEmpty()
    val commitLabel =
        when {
            submitting -> stringResource(Res.string.thread_add_member_adding)
            selectedCount == 1 -> stringResource(Res.string.channel_add_members_submit_one, 1)
            else -> stringResource(Res.string.channel_add_members_submit_other, selectedCount)
        }
    val canSubmit = !loadingMembers && !submitting && selectedCount > 0
    val commit = {
        if (canSubmit) {
            val humans = visibleSelected.filter { it.kind == MemberKind.Human }.map { it.id }
            val agents = visibleSelected.filter { it.kind == MemberKind.Agent }.map { it.id }
            onConfirm(humans, agents)
        }
    }
    val colors = RaftTheme.colors
    val channelLabel =
        targetChannelName?.trim()?.removePrefix("#")?.takeIf { it.isNotEmpty() }
            ?: stringResource(Res.string.channel_add_members_unknown_channel)

    RaftUnifiedDialog(
        title = stringResource(Res.string.channel_add_members_title),
        dismissEnabled = !submitting,
        dismissOnOutsideTap = false,
        onDismiss = onDismiss,
        presentation = RaftDialogPresentation.Sheet,
        commitLabel = commitLabel,
        onCommit = commit,
        commitEnabled = canSubmit,
        commitLoading = submitting,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "target-channel") {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, colors.lineSeam, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RaftLucideIcon(
                        name = RaftLucideIconName.Hash,
                        color = raftArgbHex(colors.foregroundMuted),
                        modifier = Modifier.size(16.dp),
                    )
                    RaftText(
                        text = channelLabel,
                        style = RaftTheme.typography.callout,
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    RaftText(
                        text = stringResource(Res.string.channel_add_members_target_channel_suffix),
                        style = RaftTheme.typography.footnote,
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            draftHint?.trim()?.takeIf { it.isNotEmpty() }?.let { hint ->
                item(key = "draft-hint") {
                    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        Box(modifier = Modifier.width(2.dp).fillMaxHeight().background(colors.lineSeam))
                        RaftText(
                            text = hint,
                            modifier = Modifier.padding(start = 10.dp),
                            style = RaftTheme.typography.callout,
                            color = colors.foregroundMuted,
                        )
                    }
                }
            }
            errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                item(key = "error") {
                    RaftUiBanner(
                        status = RaftUiBannerStatus.Warning,
                        description = err,
                        size = RaftUiBannerSize.Medium,
                    )
                }
            }
            if (nothingToAdd) {
                item(key = "nothing-to-add") {
                    RaftUiBanner(
                        status = RaftUiBannerStatus.Info,
                        description = stringResource(Res.string.channel_add_members_nothing_to_add),
                        size = RaftUiBannerSize.Medium,
                    )
                }
            } else {
                items(
                    items = visibleSelected,
                    key = { "${it.kind.name}:${it.id}" },
                ) { candidate ->
                    val removeLabel = stringResource(Res.string.channel_add_members_remove_from_list, candidate.displayName)
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .border(1.dp, colors.lineSeam, RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .testTag("action-card-add-member-row-${candidate.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        RaftMemberAvatar(
                            identity =
                                RaftMemberAvatarIdentity(
                                    serverId = serverId,
                                    memberId = candidate.id,
                                    kind = candidate.kind,
                                ),
                            label = candidate.displayName,
                            avatarSize = 28.dp,
                            carriedAvatarWireValue = candidate.avatarWireValue,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            RaftText(
                                text = candidate.displayName,
                                style = RaftTheme.typography.callout,
                                color = colors.foreground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            candidate.handle?.takeIf { !it.equals(candidate.displayName, ignoreCase = true) }?.let { handle ->
                                RaftText(
                                    text = "@$handle",
                                    style = RaftTheme.typography.footnote,
                                    color = colors.foregroundMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        RaftIconButton(
                            onClick = { selectedKeys = selectedKeys - candidate.pickerKey },
                            tooltip = removeLabel,
                            enabled = !submitting,
                            variant = RaftButtonVariant.Ghost,
                            contentDescription = removeLabel,
                            modifier = Modifier.testTag("action-card-add-member-remove-${candidate.id}"),
                        ) {
                            RaftLucideIcon(
                                name = RaftLucideIconName.X,
                                color = raftArgbHex(colors.foregroundMuted),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
        RaftDialogFooter(modifier = Modifier.padding(top = 16.dp)) {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                enabled = !submitting,
                variant = RaftButtonVariant.Default,
                size = RaftButtonSize.Lg,
            )
            RaftButton(
                text = commitLabel,
                onClick = commit,
                enabled = canSubmit,
                loading = submitting,
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                modifier = Modifier.testTag("action-card-add-members-submit"),
            )
        }
    }
}

/** Server metadata resolved for the `channel:create` action card dialog's External channel flow. */
internal data class ThreadCreateChannelServerMeta(
    val serverId: String?,
    val serverName: String,
    val serverRole: String?,
    val viewerEmail: String?,
)

internal fun resolveThreadCreateChannelServerMeta(
    currentServerId: String?,
    homeServer: ServerSummary?,
    session: StoredAuthSession?,
): ThreadCreateChannelServerMeta {
    val cleanServerId = currentServerId?.trim()?.takeIf { it.isNotEmpty() }
    val matchedHomeServer = homeServer?.takeIf { cleanServerId == null || it.id.value == cleanServerId }
    val targetSessionServerId = cleanServerId ?: session?.currentServerId
    val sessionServer =
        if (targetSessionServerId != null) {
            session?.servers?.firstOrNull { it.id == targetSessionServerId }
        } else {
            null
        }
    return ThreadCreateChannelServerMeta(
        serverId = matchedHomeServer?.id?.value ?: sessionServer?.id ?: cleanServerId,
        serverName = matchedHomeServer?.name?.takeIf { it.isNotBlank() } ?: sessionServer?.name.orEmpty(),
        serverRole = matchedHomeServer?.role ?: sessionServer?.role,
        viewerEmail = session?.user?.email?.trim()?.takeIf { it.isNotEmpty() },
    )
}

/**
 * Decorates a [CreateExternalChannelDataSource] for the `channel:create` action card:
 * injects `actionCardMessageId` + `actionCardConfirmationVersion`, sanitizes member IDs, and
 * fires [onChannelCreated] immediately when `POST /channels` succeeds (before external invites
 * or server connections run, matching web `CreateChannelDialog.tsx` `commitExternal`).
 */
internal class ThreadActionCardCreateExternalChannelDataSource(
    private val delegate: CreateExternalChannelDataSource,
    private val messageId: String,
    private val confirmationVersion: Int?,
    private val createChannel: suspend (CreateChannelRequest) -> DataResult<CreateChannelResult> = delegate::create,
    private val onChannelCreated: (HomeChannelRow, String) -> Unit = { _, _ -> },
) : CreateExternalChannelDataSource {
    override suspend fun freeLimitReached(): Boolean? = delegate.freeLimitReached()

    override suspend fun ownServers(): List<InviteConnectableServer>? = delegate.ownServers()

    override suspend fun previewForNewChannel(emails: List<String>) = delegate.previewForNewChannel(emails)

    override suspend fun create(request: CreateChannelRequest): DataResult<CreateChannelResult> {
        val decorated =
            request.copy(
                agentMemberIds = request.agentMemberIds.cleanActionCardIds(),
                userMemberIds = request.userMemberIds.cleanActionCardIds(),
                actionCardMessageId = messageId,
                actionCardConfirmationVersion = confirmationVersion,
            )
        val result = createChannel(decorated)
        if (result is DataResult.Content) {
            onChannelCreated(result.data.channel, decorated.name)
        }
        return result
    }

    override suspend fun send(
        channelId: ChannelId,
        emails: List<String>,
        connectMemberEmails: List<String>,
    ): DataResult<ExternalInviteAnswer<SendExternalInvitesResult>> =
        delegate.send(channelId, emails, connectMemberEmails)

    override suspend fun connect(
        channelId: ChannelId,
        serverIds: List<String>,
    ): DataResult<ExternalInviteAnswer<List<ServerConnectOutcome>>> =
        delegate.connect(channelId, serverIds)
}

private class NetworkExternalInviteCreateDelegate(
    private val networkClient: RaftNetworkClient,
    private val createChannel: suspend (CreateChannelRequest) -> DataResult<CreateChannelResult>,
    private val logger: (String) -> Unit = {},
) : CreateExternalChannelDataSource {
    private val api get() = ExternalInvitesApi(networkClient) { logger("create_external_channel $it") }

    override suspend fun freeLimitReached(): Boolean? =
        ((api.externalAvailability() as? DataResult.Content)?.data as? ExternalInviteAnswer.Ok)?.value?.freeLimitReached

    override suspend fun ownServers(): List<InviteConnectableServer>? =
        ((api.ownConnectableServers() as? DataResult.Content)?.data as? ExternalInviteAnswer.Ok)?.value?.servers

    override suspend fun previewForNewChannel(emails: List<String>) = api.previewForNewChannel(emails)

    override suspend fun create(request: CreateChannelRequest): DataResult<CreateChannelResult> = createChannel(request)

    override suspend fun send(
        channelId: ChannelId,
        emails: List<String>,
        connectMemberEmails: List<String>,
    ) = api.send(channelId, emails, makePrivate = false, connectInviteMemberEmails = connectMemberEmails)

    override suspend fun connect(channelId: ChannelId, serverIds: List<String>) =
        api.connectOwnServers(channelId, serverIds, makePrivate = false)
}

@Composable
internal fun ThreadChannelActionDialogsHost(
    dialogStates: ThreadChannelActionDialogStates,
    data: SharedThreadRouteContentData,
    labels: ThreadRouteLabels,
    payload: RaftThreadScreenPayload,
    threadViewModel: SharedThreadViewModel,
    sharedHomeStore: SharedHomeStore?,
    sharedHomeState: SharedHomeState,
    currentServerId: String?,
    threadServerMembersEntry: SharedServerMembersEntry?,
    serverMembersStore: SharedServerMembersStore?,
    pendingActionCardIds: MutableState<Set<String>>,
    coroutineScope: CoroutineScope,
    onOpenThreadPayload: (RaftThreadScreenPayload) -> Unit,
    routeAuthRequired: (DataResult.NoPermission) -> Boolean,
    pager: Pager? = null,
    externalDataSourceFactory: ((
        state: ThreadCreateChannelActionDialogState,
        onChannelCreated: (HomeChannelRow, String) -> Unit,
    ) -> CreateExternalChannelDataSource)? = null,
) {
    val bridge = data.bridge
    val dataSource = data.dataSource
    // A dialog-run Action Card buzzes result(true) as the server marks it done, and result(false)
    // when the server refuses it, as the spec-run cards do (#proj-mobile #467). A sign-in that takes
    // over stays silent.
    val actionCardHaptics = rememberRaftHaptics()
    val createChannelState by dialogStates.createChannel.collectAsState()
    val addMembersState by dialogStates.addMembers.collectAsState()
    val serverMembers = threadServerMembersEntry?.members.orEmpty()
    val membersLoading = threadServerMembersEntry?.status == SharedServerMembersLoadStatus.InFlight && serverMembers.isEmpty()
    val channelUnarchiveFailedMessage = stringResource(Res.string.channel_create_failed_unarchive)
    val currentTimeContext = currentRaftDateTimeContext(null)

    fun openConversationIdentity(
        identity: ThreadLaunchConversationIdentity,
        reasonTag: String,
    ) {
        val next =
            buildAppShellThreadPayload(
                conversation = identity,
                timeContext = currentTimeContext,
                alignOwnMessagesRight = payload.alignOwnMessagesRight,
                compactConsecutiveMessages = payload.compactConsecutiveMessages,
                onWarn = bridge::logWarn,
            )
        if (next != null) {
            onOpenThreadPayload(next)
        } else {
            bridge.logWarn("${reasonTag}_rejected reason=identity_unresolved")
        }
    }

    createChannelState?.let { state ->
        val initialKeys =
            remember(state.messageId, state.card.initialAgents, state.card.initialHumans) {
                buildSet {
                    state.card.initialAgents.forEach { id ->
                        id.trim().takeIf { it.isNotEmpty() }?.let { add(RaftMemberPickerKey(MemberKind.Agent, it)) }
                    }
                    state.card.initialHumans.forEach { id ->
                        id.trim().takeIf { it.isNotEmpty() }?.let { add(RaftMemberPickerKey(MemberKind.Human, it)) }
                    }
                }
            }
        val cleanServerId = currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)
        LaunchedEffect(state.messageId, cleanServerId, serverMembersStore) {
            if (cleanServerId != null) {
                serverMembersStore?.refreshMembers(cleanServerId, DataRequestPriority.Visible)
            }
        }
        val homeContent = sharedHomeState.content as? SharedHomeContentState.Content
        val homeServerNow = homeContent?.snapshot?.server?.takeIf { cleanServerId == null || it.id == cleanServerId }
        var homeServerLast by remember(state.messageId) { mutableStateOf(homeServerNow) }
        if (homeServerNow != null && homeServerNow != homeServerLast) {
            SideEffect { homeServerLast = homeServerNow }
        }
        val storedSession by
            produceState<StoredAuthSession?>(homeContent?.session, data.authStore, state.messageId) {
                value = runCatchingPreservingCancellation { data.authStore.readSession() }.getOrNull() ?: value
            }
        val serverMeta =
            resolveThreadCreateChannelServerMeta(
                currentServerId = currentServerId,
                homeServer = homeServerNow ?: homeServerLast,
                session = storedSession ?: homeContent?.session,
            )
        val latestState by rememberUpdatedState(state)
        val latestOnExternalChannelCreated by
            rememberUpdatedState<(HomeChannelRow, String) -> Unit> { channel, fallbackName ->
                val current = latestState
                sharedHomeStore?.dispatch(SharedHomeIntent.ChannelCreated(channel))
                sharedHomeStore?.dispatch(SharedHomeIntent.Refresh)
                pendingActionCardIds.value = pendingActionCardIds.value + current.messageId
                coroutineScope.launch {
                    try {
                        when (
                            val marked =
                                dataSource.markChannelCreateActionCardExecuted(
                                    messageId = current.messageId,
                                    card = current.card,
                                    channel = channel,
                                    fallbackName = fallbackName,
                                )
                        ) {
                            is DataResult.Content ->
                                threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(current.messageId, marked.data))
                            is DataResult.NoPermission ->
                                if (!routeAuthRequired(marked)) {
                                    bridge.logWarn("action_card_external_channel_mark_executed_denied messageId=${current.messageId}")
                                }
                            is DataResult.Error -> {
                                // Changed since drawn (409 CONFIRMATION_VERSION_MISMATCH): the card as it is now, else re-read.
                                redrawActionCardOnVersionMismatch(
                                    scope = coroutineScope,
                                    error = marked.error,
                                    applyCard = { card -> threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(current.messageId, card)) },
                                    rereadCard = { dataSource.rereadActionCard(current.messageId, payload.actionCardRereadChannelId()) },
                                )
                                bridge.logWarn("action_card_external_channel_mark_executed_failed messageId=${current.messageId} code=${marked.error.code}")
                            }
                            is DataResult.Empty ->
                                bridge.logWarn("action_card_external_channel_mark_executed_empty messageId=${current.messageId}")
                        }
                    } finally {
                        pendingActionCardIds.value = pendingActionCardIds.value - current.messageId
                    }
                }
            }
        val createExternalStoreForOpening =
            remember(state.messageId, serverMeta.serverId, externalDataSourceFactory) {
                val onCreated: (HomeChannelRow, String) -> Unit = { channel, fallbackName ->
                    latestOnExternalChannelCreated(channel, fallbackName)
                }
                val externalDataSource =
                    externalDataSourceFactory?.invoke(state, onCreated)
                        ?: run {
                            val networkClient = RaftSharedStoreRegistry.get(bridge).networkClient(data.storeScope)
                            val logger = raftLogger("SlockCreateExternalChannel", "create_external_channel", RaftLogLevel.Warn)
                            ThreadActionCardCreateExternalChannelDataSource(
                                delegate =
                                    NetworkExternalInviteCreateDelegate(
                                        networkClient = networkClient,
                                        createChannel = dataSource::createChannel,
                                        logger = logger,
                                    ),
                                messageId = state.messageId,
                                confirmationVersion = state.card.confirmationVersion,
                                createChannel = dataSource::createChannel,
                                onChannelCreated = onCreated,
                            )
                        }
                CreateExternalChannelStore(coroutineScope, externalDataSource)
            }
        val createExternalStoreState by createExternalStoreForOpening.state.collectAsState()
        LaunchedEffect(createExternalStoreForOpening, serverMeta.viewerEmail) {
            createExternalStoreForOpening.dispatch(CreateExternalChannelIntent.SetOwnEmail(serverMeta.viewerEmail))
        }
        val createExternalAccess =
            externalChannelCreateAccess(serverMeta.serverRole) || createExternalStoreState.created != null
        val createExternalStore = createExternalStoreForOpening.takeIf { createExternalAccess }
        val createExternalState = createExternalStore?.let { createExternalStoreState }
        val createChannelNameForToasts = createExternalState?.created?.channel?.name?.removePrefix("#").orEmpty()
        LaunchedEffect(createExternalState?.effects) {
            val store = createExternalStore ?: return@LaunchedEffect
            val pending = createExternalState?.effects.orEmpty()
            if (pending.isEmpty()) return@LaunchedEffect
            val toastEffects = mutableListOf<ExternalInvitesEffect>()
            val finishedChannels = mutableListOf<HomeChannelRow>()
            pending.forEach { effect ->
                store.dispatch(CreateExternalChannelIntent.ConsumeEffect(effect))
                when (effect) {
                    is CreateExternalChannelEffect.CreateFailed -> {
                        val current = dialogStates.createChannel.value
                        if (current != null) {
                            when (val result = effect.result) {
                                is DataResult.Error -> {
                                    if (result.error.isActionCardExpiredRefusal()) {
                                        threadViewModel.dispatch(
                                            SharedThreadIntent.ApplyActionCard(current.messageId, current.card.markedExpired()),
                                        )
                                        dialogStates.createChannel.value = null
                                    } else {
                                        val collision = result.error.archivedNameCollisionOrNull()
                                        dialogStates.createChannel.value =
                                            current.copy(
                                                submitting = false,
                                                archivedCollision = collision,
                                                errorMessage =
                                                    if (collision != null) {
                                                        null
                                                    } else {
                                                        result.error.serverMessage?.takeIf { it.isNotBlank() }
                                                            ?: labels.actionCardFailureLabels[current.card.type]
                                                            ?: labels.genericActionCardFailureLabel
                                                    },
                                                errorTraceId = result.error.traceId,
                                            )
                                    }
                                }
                                is DataResult.NoPermission -> {
                                    if (routeAuthRequired(result)) {
                                        dialogStates.createChannel.value = null
                                    } else {
                                        dialogStates.createChannel.value =
                                            current.copy(
                                                submitting = false,
                                                errorMessage =
                                                    result.blocker.serverMessage?.takeIf { it.isNotBlank() }
                                                        ?: labels.actionCardFailureLabels[current.card.type]
                                                        ?: labels.genericActionCardFailureLabel,
                                                errorTraceId = result.blocker.traceId,
                                            )
                                    }
                                }
                                is DataResult.Empty -> {
                                    dialogStates.createChannel.value =
                                        current.copy(
                                            submitting = false,
                                            errorMessage =
                                                labels.actionCardFailureLabels[current.card.type]
                                                    ?: labels.genericActionCardFailureLabel,
                                        )
                                }
                                is DataResult.Content -> Unit
                            }
                        }
                    }
                    is CreateExternalChannelEffect.Finished -> finishedChannels += effect.channel.channel
                    is CreateExternalChannelEffect.Toast -> toastEffects += effect.effect
                }
            }
            bridge.postExternalInviteToasts(
                effects = toastEffects,
                joint = false,
                channel = "#$createChannelNameForToasts",
                host = serverMeta.serverName,
            )
            finishedChannels.forEach { channel ->
                dialogStates.createChannel.value = null
                openConversationIdentity(
                    channel.toThreadLaunchConversationIdentity(),
                    "action_card_created_channel_open",
                )
            }
        }
        val actionCardNetworkClient =
            remember(bridge, data.storeScope) {
                RaftSharedStoreRegistry.get(bridge).networkClient(data.storeScope)
            }
        val actionCardServerId = serverMeta.serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)
        val actionCardSlackBridge =
            rememberCreateChannelSlackBridgeController(
                sessionKey = state.messageId,
                open = true,
                networkClient = actionCardNetworkClient,
                serverId = actionCardServerId,
                serverRole = serverMeta.serverRole,
            )
        SharedCreateChannelDialog(
            externalStore = createExternalStore,
            serverName = serverMeta.serverName,
            slackBridgeState = actionCardSlackBridge.bridgeState,
            selectedSlackChannelId = actionCardSlackBridge.selectedSlackChannelId,
            onSelectSlackChannel = { actionCardSlackBridge.selectSlackChannel(it) },
            onRefreshSlackBridge = {
                actionCardSlackBridge.refresh(
                    networkClient = actionCardNetworkClient,
                    serverId = actionCardServerId,
                    submitting = dialogStates.createChannel.value?.submitting == true,
                )
            },
            lockedAfterChannelCreate = actionCardSlackBridge.createdChannelForBridge != null,
            partialBridgeFailure = actionCardSlackBridge.partialFailure,
            onExternalCommitStart = {
                dialogStates.createChannel.value =
                    dialogStates.createChannel.value?.copy(
                        errorMessage = null,
                        errorTraceId = null,
                        archivedCollision = null,
                    )
            },
            onExternalUpgrade = {
                dialogStates.createChannel.value = null
                val hostPager = pager ?: return@SharedCreateChannelDialog
                if (settingsBillingOffersUpgrade()) {
                    val snapshot = (sharedHomeState.content as? SharedHomeContentState.Content)?.snapshot
                    hostPager.openRaftUpgradeDialog(
                        gate = RaftUpgradeGate.ExternalChannelFreeLimit,
                        storeScope = data.storeScope,
                        externalContext = snapshot?.let { externalSlotUpgradeContext(it.channels, it.server.id.value) },
                    )
                } else {
                    hostPager.openSettingsBillingPage(data.storeScope)
                }
            },
            submitting = state.submitting,
            membersLoading = membersLoading,
            members = serverMembers,
            errorMessage = state.errorMessage,
            errorTraceId = state.errorTraceId,
            archivedCollision = state.archivedCollision,
            onOpenArchivedCollision = {
                val collision = state.archivedCollision ?: return@SharedCreateChannelDialog
                if (state.submitting) return@SharedCreateChannelDialog
                dialogStates.createChannel.value = null
                openConversationIdentity(
                    buildThreadLaunchConversationIdentity(
                        kind = ConversationKind.Channel,
                        channelId = collision.archivedChannelId,
                        channelType = collision.archivedChannelType,
                    ),
                    "action_card_create_channel_archived_open",
                )
            },
            onUnarchiveArchivedCollision = {
                val collision = state.archivedCollision ?: return@SharedCreateChannelDialog
                if (state.submitting || !collision.canUnarchive) return@SharedCreateChannelDialog
                val submittingState = state.copy(submitting = true, errorMessage = null, errorTraceId = null)
                dialogStates.createChannel.value = submittingState
                coroutineScope.launch {
                    try {
                        when (val result = dataSource.unarchiveChannel(collision.archivedChannelId)) {
                            is DataResult.Content -> {
                                dialogStates.createChannel.value = null
                                sharedHomeStore?.dispatch(SharedHomeIntent.Refresh)
                                openConversationIdentity(
                                    result.data.toThreadLaunchConversationIdentity(),
                                    "action_card_create_channel_archived_unarchive",
                                )
                            }
                            is DataResult.Error -> {
                                dialogStates.createChannel.value =
                                    submittingState.copy(
                                        submitting = false,
                                        errorMessage = result.error.serverMessage?.takeIf { it.isNotBlank() } ?: channelUnarchiveFailedMessage,
                                        errorTraceId = result.error.traceId,
                                    )
                            }
                            is DataResult.NoPermission -> {
                                if (routeAuthRequired(result)) {
                                    dialogStates.createChannel.value = null
                                    return@launch
                                }
                                dialogStates.createChannel.value =
                                    submittingState.copy(
                                        submitting = false,
                                        errorMessage = result.blocker.serverMessage?.takeIf { it.isNotBlank() } ?: channelUnarchiveFailedMessage,
                                        errorTraceId = result.blocker.traceId,
                                    )
                            }
                            is DataResult.Empty -> {
                                dialogStates.createChannel.value =
                                    submittingState.copy(
                                        submitting = false,
                                        errorMessage = channelUnarchiveFailedMessage,
                                    )
                            }
                        }
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        dialogStates.createChannel.value =
                            submittingState.copy(
                                submitting = false,
                                errorMessage = channelUnarchiveFailedMessage,
                            )
                    }
                }
            },
            onClearArchivedCollision = {
                dialogStates.createChannel.value = dialogStates.createChannel.value?.copy(archivedCollision = null)
            },
            initialName = state.card.name.trim().removePrefix("#"),
            initialDescription = TextFieldValue(state.card.description.orEmpty()),
            initialVisibility = SharedCreateChannelVisibility.fromWireValue(state.card.visibility),
            initialSelectedMemberKeys = initialKeys,
            draftHint = state.card.draftHint,
            onDismiss = {
                if (dialogStates.createChannel.value?.submitting != true && createExternalState?.invite?.busy != true) {
                    dialogStates.createChannel.value = null
                }
            },
            onSubmit = { name, description, visibility, agentIds, userIds ->
                val liveState = dialogStates.createChannel.value ?: return@SharedCreateChannelDialog
                if (liveState.submitting) return@SharedCreateChannelDialog
                val submittingState = liveState.copy(submitting = true, errorMessage = null, errorTraceId = null, archivedCollision = null)
                dialogStates.createChannel.value = submittingState
                pendingActionCardIds.value = pendingActionCardIds.value + liveState.messageId
                coroutineScope.launch {
                    var createdChannel: HomeChannelRow? = actionCardSlackBridge.createdChannelForBridge
                    try {
                        val trimmedName = name.trim()
                        var markResult: DataResult<ThreadActionCard>? = null
                        if (createdChannel == null) {
                            if (!liveState.card.type.equals("channel:create", ignoreCase = true)) {
                                markResult = DataResult.Error(ScreenError(code = "action_card_unsupported", retryable = false))
                            } else if (trimmedName.isBlank()) {
                                markResult = DataResult.Error(ScreenError(code = "action_card_channel_name_missing", retryable = false))
                            } else {
                                when (
                                    val createResult =
                                        dataSource.createChannel(
                                            CreateChannelRequest(
                                                name = trimmedName,
                                                description = description?.trim()?.takeIf { it.isNotBlank() },
                                                visibility = visibility.trim().takeIf { it.isNotBlank() } ?: "public",
                                                agentMemberIds = agentIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                                                userMemberIds = userIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                                                actionCardMessageId = liveState.messageId,
                                                actionCardConfirmationVersion = liveState.card.confirmationVersion,
                                            )
                                        )
                                ) {
                                    is DataResult.Content -> {
                                        val channel = createResult.data.channel
                                        createdChannel = channel
                                        sharedHomeStore?.dispatch(SharedHomeIntent.ChannelCreated(channel))
                                        sharedHomeStore?.dispatch(SharedHomeIntent.Refresh)
                                    }
                                    is DataResult.Empty -> {
                                        markResult = DataResult.Error(ScreenError(code = "channel_create_empty", retryable = true))
                                    }
                                    is DataResult.Error -> markResult = createResult
                                    is DataResult.NoPermission -> markResult = createResult
                                }
                            }
                        }
                        val created = createdChannel
                        if (created != null) {
                            val bridgeOutcome =
                                actionCardSlackBridge.applyAfterChannelCreated(
                                    networkClient = actionCardNetworkClient,
                                    serverId = actionCardServerId,
                                    channel = created,
                                    visibility = visibility,
                                )
                            if (bridgeOutcome is CreateChannelSlackBridgeApplyResult.PartialFailure) {
                                dialogStates.createChannel.value =
                                    submittingState.copy(
                                        submitting = false,
                                        errorMessage = null,
                                        errorTraceId = bridgeOutcome.traceId,
                                    )
                                actionCardHaptics.result(false)
                                return@launch
                            }
                            markResult =
                                dataSource.markChannelCreateActionCardExecuted(
                                    messageId = liveState.messageId,
                                    card = liveState.card,
                                    channel = created,
                                    fallbackName = trimmedName,
                                )
                        }
                        when (val result = markResult) {
                            is DataResult.Content -> {
                                threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(liveState.messageId, result.data))
                                dialogStates.createChannel.value = null
                                actionCardHaptics.result(true)
                                bridge.toast(labels.actionCardSuccessLabels[liveState.card.type] ?: labels.genericActionCardSuccessLabel)
                            }
                            is DataResult.Empty,
                            null -> {
                                if (created != null) {
                                    dialogStates.createChannel.value = null
                                } else {
                                    dialogStates.createChannel.value =
                                        submittingState.copy(
                                            submitting = false,
                                            errorMessage = labels.actionCardFailureLabels[liveState.card.type] ?: labels.genericActionCardFailureLabel,
                                        )
                                    actionCardHaptics.result(false)
                                }
                            }
                            is DataResult.Error -> {
                                if (result.error.isActionCardExpiredRefusal()) {
                                    threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(liveState.messageId, liveState.card.markedExpired()))
                                    dialogStates.createChannel.value = null
                                    actionCardHaptics.result(false)
                                } else if (
                                    redrawActionCardOnVersionMismatch(
                                        scope = coroutineScope,
                                        error = result.error,
                                        applyCard = { card -> threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(liveState.messageId, card)) },
                                        rereadCard = { dataSource.rereadActionCard(liveState.messageId, payload.actionCardRereadChannelId()) },
                                    )
                                ) {
                                    // Changed since drawn (409 CONFIRMATION_VERSION_MISMATCH): the card is drawn as it
                                    // is now and the dialog closes. Never pressed again here.
                                    dialogStates.createChannel.value = null
                                    actionCardHaptics.result(false)
                                    bridge.toast(labels.actionCardChangedLabel)
                                } else if (created != null) {
                                    dialogStates.createChannel.value = null
                                } else {
                                    actionCardHaptics.result(false)
                                    val collision = result.error.archivedNameCollisionOrNull()
                                    dialogStates.createChannel.value =
                                        submittingState.copy(
                                            submitting = false,
                                            archivedCollision = collision,
                                            errorMessage =
                                                if (collision != null) {
                                                    null
                                                } else {
                                                    result.error.serverMessage?.takeIf { it.isNotBlank() }
                                                        ?: labels.actionCardFailureLabels[liveState.card.type]
                                                        ?: labels.genericActionCardFailureLabel
                                                },
                                            errorTraceId = result.error.traceId,
                                        )
                                }
                            }
                            is DataResult.NoPermission -> {
                                if (routeAuthRequired(result)) {
                                    dialogStates.createChannel.value = null
                                    return@launch
                                }
                                if (created != null) {
                                    dialogStates.createChannel.value = null
                                } else {
                                    dialogStates.createChannel.value =
                                        submittingState.copy(
                                            submitting = false,
                                            errorMessage = labels.actionCardFailureLabels[liveState.card.type] ?: labels.genericActionCardFailureLabel,
                                            errorTraceId = result.blocker.traceId,
                                        )
                                    actionCardHaptics.result(false)
                                }
                            }
                        }
                        created?.let { channel ->
                            openConversationIdentity(
                                channel.toThreadLaunchConversationIdentity(),
                                "action_card_created_channel_open",
                            )
                        }
                    } catch (cancellation: kotlinx.coroutines.CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        if (createdChannel != null && actionCardSlackBridge.createdChannelForBridge == null) {
                            dialogStates.createChannel.value = null
                        } else {
                            dialogStates.createChannel.value =
                                submittingState.copy(
                                    submitting = false,
                                    errorMessage =
                                        if (actionCardSlackBridge.createdChannelForBridge != null) {
                                            null
                                        } else {
                                            labels.actionCardFailureLabels[liveState.card.type] ?: labels.genericActionCardFailureLabel
                                        },
                                )
                        }
                        actionCardHaptics.result(false)
                    } finally {
                        pendingActionCardIds.value = pendingActionCardIds.value - liveState.messageId
                    }
                }
            },
        )
    }

    addMembersState?.let { state ->
        val targetChannelId =
            state.card.channel?.trim()?.takeIf { it.isNotEmpty() }
                ?: payload.parentChannelId?.trim()?.takeIf { payload.surfaceKind == RaftThreadSurfaceKind.ReplyThread && it.isNotEmpty() }
                ?: payload.sourceThreadId?.trim()?.takeIf { it.isNotEmpty() }
                ?: ""
        val cleanServerId = currentServerId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)
        val homeChannels = (sharedHomeState.content as? SharedHomeContentState.Content)?.baseSnapshot?.channels.orEmpty()
        val targetChannelName =
            homeChannels.firstOrNull { it.channelId.value == targetChannelId || it.threadId.value == targetChannelId }?.name?.takeIf { it.isNotBlank() }
                ?: payload.title.takeIf { payload.surfaceKind != RaftThreadSurfaceKind.ReplyThread && targetChannelId == payload.sourceThreadId && it.isNotBlank() }
                ?: state.card.resultChannelName?.takeIf { it.isNotBlank() }
        var existingMemberKeys by remember(state.messageId, targetChannelId) {
            mutableStateOf<Set<Pair<MemberKind, String>>>(emptySet())
        }
        var loadingChannelMembers by remember(state.messageId, targetChannelId) {
            mutableStateOf(cleanServerId != null && targetChannelId.isNotEmpty() && serverMembersStore != null)
        }
        LaunchedEffect(state.messageId, cleanServerId, targetChannelId, serverMembersStore) {
            if (cleanServerId != null) {
                serverMembersStore?.refreshMembers(cleanServerId, DataRequestPriority.Visible)
            }
            if (cleanServerId != null && targetChannelId.isNotEmpty() && serverMembersStore != null) {
                loadingChannelMembers = true
                when (val loaded = serverMembersStore.loadChannelMembers(cleanServerId, ChannelId(targetChannelId), DataRequestPriority.Visible)) {
                    is DataResult.Content -> {
                        existingMemberKeys = loaded.data.members.mapTo(HashSet()) { it.kind to it.id.value }
                    }
                    else -> Unit
                }
                loadingChannelMembers = false
            } else {
                loadingChannelMembers = false
            }
        }
        val names = LocalThreadActionCardNames.current
        val candidates =
            remember(state.card.humans, state.card.agents, existingMemberKeys, serverMembers, names) {
                resolveChannelAddMembersCandidates(
                    humanIds = state.card.humans,
                    agentIds = state.card.agents,
                    existingMemberKeys = existingMemberKeys,
                    serverMembers = serverMembers,
                    fallbackLabelForId = { kind, id ->
                        val entityKind = if (kind == MemberKind.Agent) ThreadActionCardEntityKind.Agent else ThreadActionCardEntityKind.Human
                        names.name(entityKind, id)
                    },
                )
            }
        ThreadAddMembersActionDialog(
            messageId = state.messageId,
            targetChannelName = targetChannelName,
            draftHint = state.card.draftHint,
            candidates = candidates,
            loadingMembers = loadingChannelMembers || membersLoading,
            submitting = state.submitting,
            errorMessage = state.errorMessage,
            serverId = currentServerId,
            onDismiss = {
                if (!state.submitting) dialogStates.addMembers.value = null
            },
            onConfirm = { selectedHumanIds, selectedAgentIds ->
                if (state.submitting) return@ThreadAddMembersActionDialog
                val submittingState = state.copy(submitting = true, errorMessage = null, errorTraceId = null)
                dialogStates.addMembers.value = submittingState
                pendingActionCardIds.value = pendingActionCardIds.value + state.messageId
                coroutineScope.launch {
                    try {
                        when (
                            val result =
                                dataSource.commitChannelAddMembersActionCardFromDialog(
                                    payload = payload,
                                    messageId = state.messageId,
                                    card = state.card,
                                    targetChannelId = targetChannelId,
                                    targetChannelName = targetChannelName,
                                    selectedHumanIds = selectedHumanIds,
                                    selectedAgentIds = selectedAgentIds,
                                )
                        ) {
                            is DataResult.Content -> {
                                threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(state.messageId, result.data))
                                dialogStates.addMembers.value = null
                                actionCardHaptics.result(true)
                                bridge.toast(labels.actionCardSuccessLabels[state.card.type] ?: labels.genericActionCardSuccessLabel)
                            }
                            is DataResult.Empty -> {
                                dialogStates.addMembers.value =
                                    submittingState.copy(
                                        submitting = false,
                                        errorMessage = labels.actionCardFailureLabels[state.card.type] ?: labels.genericActionCardFailureLabel,
                                    )
                                actionCardHaptics.result(false)
                            }
                            is DataResult.Error -> {
                                actionCardHaptics.result(false)
                                if (result.error.isActionCardExpiredRefusal()) {
                                    threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(state.messageId, state.card.markedExpired()))
                                    dialogStates.addMembers.value = null
                                } else if (
                                    redrawActionCardOnVersionMismatch(
                                        scope = coroutineScope,
                                        error = result.error,
                                        applyCard = { card -> threadViewModel.dispatch(SharedThreadIntent.ApplyActionCard(state.messageId, card)) },
                                        rereadCard = { dataSource.rereadActionCard(state.messageId, payload.actionCardRereadChannelId()) },
                                    )
                                ) {
                                    // Changed since drawn (409 CONFIRMATION_VERSION_MISMATCH): nobody was added; the card is drawn
                                    // as it is now and the dialog, drawn from the old one, closes. Never pressed again here.
                                    dialogStates.addMembers.value = null
                                    bridge.toast(labels.actionCardChangedLabel)
                                } else {
                                    dialogStates.addMembers.value =
                                        submittingState.copy(
                                            submitting = false,
                                            errorMessage =
                                                result.error.serverMessage?.takeIf { it.isNotBlank() }
                                                    ?: labels.actionCardFailureLabels[state.card.type]
                                                    ?: labels.genericActionCardFailureLabel,
                                            errorTraceId = result.error.traceId,
                                        )
                                }
                            }
                            is DataResult.NoPermission -> {
                                if (routeAuthRequired(result)) {
                                    dialogStates.addMembers.value = null
                                    return@launch
                                }
                                dialogStates.addMembers.value =
                                    submittingState.copy(
                                        submitting = false,
                                        errorMessage = labels.actionCardFailureLabels[state.card.type] ?: labels.genericActionCardFailureLabel,
                                        errorTraceId = result.blocker.traceId,
                                    )
                                actionCardHaptics.result(false)
                            }
                        }
                    } finally {
                        pendingActionCardIds.value = pendingActionCardIds.value - state.messageId
                    }
                }
            },
        )
    }
}
