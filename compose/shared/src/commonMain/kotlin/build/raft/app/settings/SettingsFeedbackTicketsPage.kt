package build.raft.app.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.ActivityMonthResources
import build.raft.app.AttachmentOwnerLease
import build.raft.app.AuthenticatedProductPager
import build.raft.app.AuthenticatedProductRoute
import build.raft.app.ProcessAttachmentAuthScopes
import build.raft.app.RaftAttachmentOpenResultTerms
import build.raft.app.shell.RAFT_SHELL_INSTANCE_ID
import build.raft.app.shell.RAFT_SHELL_SERVER_ID
import build.raft.app.RaftAppSpacing
import build.raft.app.nav.ProvideRaftPushedPaneDepth
import build.raft.app.RaftBackHandler
import build.raft.app.RaftCenteredLoading
import build.raft.app.RaftColor
import build.raft.app.RaftHeaderStackedLines
import build.raft.app.RaftFilePreviewPayload
import build.raft.app.RaftHeaderIconAction
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.RaftTraceIdNote
import build.raft.app.ThreadComposerContentLeaf
import build.raft.app.ThreadComposerEditorOwner
import build.raft.app.ThreadComposerSurface
import build.raft.app.ThreadComposerUiState
import build.raft.app.activityDayLabel
import build.raft.app.base.BridgeModule
import build.raft.app.base.Utils
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.module.RouterModule
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Page
import build.raft.app.compat.pager.Pager
import build.raft.app.components.RaftIconSpinner
import build.raft.app.components.RaftStorePullToRefreshBox
import build.raft.app.currentAttachmentOwnerLease
import build.raft.app.currentRaftDateTimeContext
import build.raft.app.currentRaftEffectiveDateTimeContext
import build.raft.app.data.RaftFeedbackAgentDraftSent
import build.raft.app.downloads.RaftShareFileName
import build.raft.app.network.AttachmentDownloadLocalBytes
import build.raft.app.raftFileTypeIconName
import build.raft.app.raftPlatformSavedFileHost
import build.raft.app.raftSavedDownloadTargetFromResult
import build.raft.app.raftSavedDownloadToastMessage
import build.raft.app.raftSavedDownloadToastOpenScope
import build.raft.app.raftShowSavedDownloadToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import build.raft.app.data.BridgeSettingsPlatformCapabilities
import build.raft.app.data.DataResult
import build.raft.app.data.FeedbackAttachment
import build.raft.app.data.FeedbackAuthorType
import build.raft.app.data.FeedbackClient
import build.raft.app.data.FeedbackClosureReason
import build.raft.app.data.FeedbackComment
import build.raft.app.data.FeedbackErrorKind
import build.raft.app.data.FeedbackOpenedAttachment
import build.raft.app.data.FeedbackReporterCloseReason
import build.raft.app.data.FeedbackTicket
import build.raft.app.data.FeedbackTicketDetailState
import build.raft.app.data.FeedbackTicketFilter
import build.raft.app.data.FeedbackTicketKind
import build.raft.app.data.FeedbackTicketStatus
import build.raft.app.data.FeedbackTicketSyncEvent
import build.raft.app.data.FeedbackTicketsListPhase
import build.raft.app.data.FeedbackTicketsListState
import build.raft.app.nav.RAFT_REPLACE_CURRENT_PAGE
import build.raft.app.openRaftFilePreviewPage
import build.raft.app.optBoolean
import build.raft.app.optString
import build.raft.app.raftArgbHex
import build.raft.app.shell.raftBottomSafeAreaPadding
import build.raft.app.raftFeedbackWebViewClientKind
import build.raft.app.shell.raftShellStoreScope
import build.raft.designsystem.gesture.LocalRaftBackSwipeRegions
import build.raft.designsystem.gesture.rememberRaftBackSwipeDismiss
import build.raft.app.data.NetworkSettingsFeedbackTicketsRepository
import build.raft.app.data.RaftPrivacyMode
import build.raft.app.data.RaftSharedStoreRegistry
import build.raft.app.data.RaftTelemetryPrivacy
import build.raft.app.data.settingsFeedbackSendAllowed
import build.raft.app.encode
import build.raft.app.get
import build.raft.app.iconName
import build.raft.app.localized
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.data.SettingsFeedbackTicketsState
import build.raft.app.data.SettingsFeedbackTicketsStore
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.feedbackForeignClient
import build.raft.app.data.feedbackOwnClient
import build.raft.app.data.feedbackPreviewLine
import build.raft.app.markdown.RaftMarkdownBody
import build.raft.app.members.iconName
import build.raft.app.members.localized
import build.raft.app.model.MillisPerDay
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.civilDateFromEpochDay
import build.raft.app.model.floorDiv
import build.raft.app.resources.*
import build.raft.app.settings.iconName
import build.raft.app.sharedSettingsResolvedWebBaseUrl
import build.raft.app.thread.LocalThreadVoiceDictationHost
import build.raft.app.thread.currentServerSlug
import build.raft.app.thread.feedbackTicketIdOrNull
import build.raft.app.thread.icon
import build.raft.app.thread.iconName
import build.raft.app.thread.isRaftLinkIdentifier
import build.raft.app.thread.key
import build.raft.app.thread.rememberComposerVoiceDictationHost
import build.raft.app.traceId
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftChoiceList
import build.raft.designsystem.components.RaftChoiceListItem
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftIconTile
import build.raft.designsystem.components.RaftPanelNotice
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant
import build.raft.designsystem.components.RaftTab
import build.raft.designsystem.components.RaftTabs
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.io.encoding.Base64
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.jetbrains.compose.resources.StringResource
import kotlinx.coroutines.launch
import kotlin.io.encoding.ExperimentalEncodingApi

/*
 * Settings › Feedback (Android and iOS since 1.23, task #90; Compose desktop since 1.24): the
 * person's own feedback tickets, natively, in place of the web page's Hands FeedbackWorkspace
 * (`<web>/feedback/`, no longer opened by the App). Same reads and rules
 * (SettingsFeedbackTicketsStore), the same words (the Hands SDK's en / zh-CN copy). New feedback
 * opens the native submit form (SettingsHandsFeedbackPage), which files through the Raft server and
 * comes back to the new ticket. A server without the ticket routes shows the list's error state
 * with Retry and the failed read's trace ID.
 */

const val SETTINGS_FEEDBACK_TICKETS_PAGE = "compose_settings_feedback_tickets"

/** pageData key: the ticket to open on (a done feedback card's "View in Settings"); identity only. */
internal const val SETTINGS_FEEDBACK_TICKETS_TICKET_ID = "settingsFeedbackTicketsTicketId"

/**
 * pageData key: when true (pushed over an existing Feedback list page), this route renders only
 * the named ticket detail and lets native edge swipe-back / predictive back / Back pop directly
 * back to the underlying Feedback list (#proj-mobile:#381).
 */
internal const val SETTINGS_FEEDBACK_TICKETS_DETAIL_ONLY = "settingsFeedbackTicketsDetailOnly"

internal data class SettingsFeedbackTicketSyncNotice(
    val syncScope: String,
    val event: FeedbackTicketSyncEvent,
)

/**
 * Process-local event bus propagating ticket read/reply/close mutations from a pushed detail page
 * back to its underlying Feedback list page so the list row is already fresh during interactive
 * swipe-back peek (uses MutableSharedFlow, never top-level Compose snapshot state).
 */
internal object SettingsFeedbackTicketSyncBus {
    private val mutableEvents =
        MutableSharedFlow<SettingsFeedbackTicketSyncNotice>(
            extraBufferCapacity = 32,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val events: SharedFlow<SettingsFeedbackTicketSyncNotice> = mutableEvents.asSharedFlow()

    fun publish(syncScope: String, event: FeedbackTicketSyncEvent) {
        mutableEvents.tryEmit(SettingsFeedbackTicketSyncNotice(syncScope = syncScope, event = event))
    }
}

/**
 * Transient, one-shot summary handoff scoped by `(syncScope, ticketId)` so a pushed ticket detail
 * page renders the ticket title and status badge on frame 0 without stuffing content fields into
 * pageData or leaking stale summaries across deep links / account switches.
 */
internal object SettingsFeedbackTicketSummaryCache {
    private const val MAX_ENTRIES = 16
    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<Pair<String, String>, FeedbackTicket>()

    fun put(syncScope: String, ticket: FeedbackTicket) {
        val key = syncScope to ticket.id
        synchronized(lock) {
            entries.remove(key)
            entries[key] = ticket
            while (entries.size > MAX_ENTRIES) {
                val oldestKey = entries.entries.firstOrNull()?.key ?: break
                entries.remove(oldestKey)
            }
        }
    }

    fun take(syncScope: String, ticketId: String): FeedbackTicket? =
        synchronized(lock) { entries.remove(syncScope to ticketId) }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }
}

private fun settingsFeedbackTicketSyncScope(storeScope: RaftShellStoreScope): String =
    "${storeScope.shellInstanceId}:${storeScope.initialServerId.orEmpty()}"

@Page(SETTINGS_FEEDBACK_TICKETS_PAGE, supportInLocal = true)
internal class ComposeSettingsFeedbackTicketsPage :
    AuthenticatedProductPager(AuthenticatedProductRoute.SettingsFeedbackTickets) {
    // A ticket filed from the minimum build gate's Send feedback opens here: it stays reachable.
    override val raftMinBuildGateExempt: Boolean
        get() = true

    override fun willInit() {
        super.willInit()
        setAuthenticatedContent { SettingsFeedbackTicketsRoute(raftPageVisibleResumeTick, raftPageVisible) }
    }
}

internal fun settingsFeedbackTicketsPageData(
    storeScope: RaftShellStoreScope,
    ticketId: String? = null,
    detailOnly: Boolean = false,
    replaceCurrentPage: Boolean = false,
): JSONObject =
    JSONObject().apply {
        put("pageName", SETTINGS_FEEDBACK_TICKETS_PAGE)
        put(RAFT_SHELL_INSTANCE_ID, storeScope.shellInstanceId)
        storeScope.initialServerId?.let { put(RAFT_SHELL_SERVER_ID, it) }
        val normalizedTicketId = feedbackTicketIdOrNull(ticketId)
        normalizedTicketId?.let { put(SETTINGS_FEEDBACK_TICKETS_TICKET_ID, it) }
        if (detailOnly && normalizedTicketId != null) {
            put(SETTINGS_FEEDBACK_TICKETS_DETAIL_ONLY, true)
        }
        if (replaceCurrentPage) {
            put(RAFT_REPLACE_CURRENT_PAGE, true)
        }
    }

internal fun Pager.openSettingsFeedbackTicketsPage(
    storeScope: RaftShellStoreScope,
    ticketId: String? = null,
    replaceCurrentPage: Boolean = false,
) {
    acquireModule<RouterModule>(RouterModule.MODULE_NAME).openPage(
        SETTINGS_FEEDBACK_TICKETS_PAGE,
        settingsFeedbackTicketsPageData(
            storeScope = storeScope,
            ticketId = ticketId,
            replaceCurrentPage = replaceCurrentPage,
        ),
    )
}

/**
 * Pushes a feedback ticket detail as an independent stack page above the Feedback list so iOS
 * interactive swipe-back, Android predictive back, and the top-left Back button all return
 * directly to the list (#proj-mobile:#381).
 */
internal fun Pager.openSettingsFeedbackTicketDetailPage(
    storeScope: RaftShellStoreScope,
    ticketId: String,
    summary: FeedbackTicket? = null,
    replaceCurrentPage: Boolean = false,
) {
    val normalizedTicketId = feedbackTicketIdOrNull(ticketId) ?: return
    if (summary != null && summary.id == normalizedTicketId) {
        SettingsFeedbackTicketSummaryCache.put(settingsFeedbackTicketSyncScope(storeScope), summary)
    }
    acquireModule<RouterModule>(RouterModule.MODULE_NAME).openPage(
        SETTINGS_FEEDBACK_TICKETS_PAGE,
        settingsFeedbackTicketsPageData(
            storeScope = storeScope,
            ticketId = normalizedTicketId,
            detailOnly = true,
            replaceCurrentPage = replaceCurrentPage,
        ),
    )
}

/**
 * Settings › Feedback, from every entry (the Settings row, rail Help › Feedback, a done feedback
 * card's "View in Settings", an agent issue's "View Ticket"): the native ticket list, on [ticketId]
 * when one is named, on every platform.
 */
internal fun Pager.openSettingsFeedbackPage(storeScope: RaftShellStoreScope, ticketId: String? = null) {
    val (pageName, pageData) = settingsFeedbackPageRequest(storeScope, ticketId)
    acquireModule<RouterModule>(RouterModule.MODULE_NAME).openPage(pageName, pageData)
}

/** The page [openSettingsFeedbackPage] opens: the native ticket list (on [ticketId] when it is one). */
internal fun settingsFeedbackPageRequest(storeScope: RaftShellStoreScope, ticketId: String? = null): Pair<String, JSONObject> =
    SETTINGS_FEEDBACK_TICKETS_PAGE to settingsFeedbackTicketsPageData(storeScope, ticketId)

@Composable
private fun SettingsFeedbackTicketsRoute(resumeTick: Int, pageVisible: Boolean = true) {
    val pager = LocalActivity.current.getPager() as Pager
    val bridge = remember(pager.pagerId) { Utils.bridgeModule(pager.pagerId) }
    val storeScope =
        remember(pager.pageData.params.toString(), pager.pagerId) {
            pager.pageData.params.raftShellStoreScope(RaftShellStoreScope.Legacy.shellInstanceId)
        }
    val sharedStores = remember(bridge) { RaftSharedStoreRegistry.get(bridge) }
    val networkClient = remember(sharedStores, storeScope) { sharedStores.networkClient(storeScope) }
    val scope = rememberCoroutineScope()
    val initialTicketId =
        remember(pager.pageData.params) {
            feedbackTicketIdOrNull(pager.pageData.params.optString(SETTINGS_FEEDBACK_TICKETS_TICKET_ID))
        }
    val detailOnly =
        remember(pager.pageData.params, initialTicketId) {
            initialTicketId != null && pager.pageData.params.optBoolean(SETTINGS_FEEDBACK_TICKETS_DETAIL_ONLY, false)
        }
    val syncScope =
        remember(storeScope.shellInstanceId, storeScope.initialServerId) {
            settingsFeedbackTicketSyncScope(storeScope)
        }
    val initialSummary =
        remember(detailOnly, syncScope, initialTicketId) {
            if (detailOnly && initialTicketId != null) {
                SettingsFeedbackTicketSummaryCache.take(syncScope, initialTicketId)
            } else {
                null
            }
        }
    val apiEnvironment by sharedStores.apiEnvironmentStore.state.collectAsState()
    val listCacheKey =
        remember(sharedStores, apiEnvironment.apiBaseUrl, storeScope) {
            sharedStores.feedbackTicketsListCacheKeySync()
        }
    var skipNextResumeRefresh by remember { mutableStateOf(false) }
    val store =
        remember(networkClient, scope, initialTicketId, detailOnly, syncScope, listCacheKey) {
            val initialListSnapshot =
                if (!detailOnly && listCacheKey != null) {
                    sharedStores.feedbackTicketsListCache.peek(listCacheKey)
                } else {
                    null
                }
            SettingsFeedbackTicketsStore(
                repository = NetworkSettingsFeedbackTicketsRepository(networkClient, raftFeedbackWebViewClientKind(), bridge::log),
                scope = scope,
                logger = bridge::log,
                // The signed-in person's "sent an agent's draft" flag (web useAgentFeedbackSent(user.id)).
                agentDraftSent =
                    flow {
                        val userId = sharedStores.authStore(storeScope).readSession()?.user?.id
                        emitAll(RaftFeedbackAgentDraftSent.repository.sent(userId))
                    },
                // The Settings / Feedback dot follows the list's first page (each app's total, and
                // their sum), and a ticket read here answers its app's total (a reply read clears it).
                captureUnreadListRead = sharedStores.feedbackUnread::captureListRead,
                onTicketRead = sharedStores.feedbackUnread::onTicketRead,
                initialDetail = initialTicketId?.let { FeedbackTicketDetailState(ticketId = it, summary = initialSummary) },
                onTicketSynced = { event ->
                    if (detailOnly) {
                        SettingsFeedbackTicketSyncBus.publish(syncScope, event)
                    }
                },
                initialListSnapshot = initialListSnapshot,
                onListSnapshotUpdated = { snapshot ->
                    val currentKey = sharedStores.feedbackTicketsListCacheKeySync()
                    if (!detailOnly && listCacheKey != null && currentKey == listCacheKey) {
                        sharedStores.feedbackTicketsListCache.put(listCacheKey, snapshot)
                    }
                },
            )
        }
    LaunchedEffect(store) {
        store.start(
            initialTicketId = initialTicketId,
            loadList = !detailOnly,
            initialSummary = initialSummary,
        )
    }
    // Back from the app reads the list (or open detail) again, except right after popping a pushed
    // ticket detail where SettingsFeedbackTicketSyncBus already synced read/reply/close live and a
    // page-1 refresh would flash the spinner and truncate paginated Load More rows.
    LaunchedEffect(store, resumeTick) {
        if (resumeTick > 0) {
            if (skipNextResumeRefresh) {
                skipNextResumeRefresh = false
            } else {
                store.refresh()
            }
        }
    }
    if (!detailOnly) {
        // Keep the underlying list synced live as pushed detail pages mark tickets read, reply, or close.
        LaunchedEffect(store, syncScope) {
            SettingsFeedbackTicketSyncBus.events.collect { notice ->
                if (notice.syncScope != syncScope) return@collect
                when (val event = notice.event) {
                    is FeedbackTicketSyncEvent.Read -> store.applyExternalTicketRead(event.ticket)
                    is FeedbackTicketSyncEvent.Replied -> store.applyExternalTicketUpsert(event.ticket, event.reply)
                    is FeedbackTicketSyncEvent.Closed -> store.applyExternalTicketUpsert(event.ticket)
                }
            }
        }
        // A ticket just filed from the submit form: refresh the list while the form replaces itself with detail.
        LaunchedEffect(store) { store.followSettingsFeedbackFiledTickets(bridge::log, openInline = false) }
    }
    val state by store.state.collectAsState()
    // New Feedback only once the current server answered privacy mode off (its archive goes to Hands).
    val privacyMode by RaftTelemetryPrivacy.state.collectAsState()
    val router = remember(pager) { pager.acquireModule<RouterModule>(RouterModule.MODULE_NAME) }
    val timeContext = currentRaftDateTimeContext(null)
    // Copy Link (#119): the ticket's web address for an agent, on the Developer environment's web
    // URL (AGENTS.md "Environment Web Link URL Rule") and this session's server. Only where a Hands
    // app reads the ticket (Android, iOS): desktop has none, so no action there.
    val linkPlatform = remember { settingsFeedbackTicketLinkPlatform(raftFeedbackWebViewClientKind()) }
    val copiedMessage = stringResource(Res.string.common_copied)
    val copyLinkFailedMessage = stringResource(Res.string.thread_error_copy_link)
    val settingsCapabilities = remember(bridge, copiedMessage) { BridgeSettingsPlatformCapabilities(bridge, copiedMessage) }
    val authStore = remember(sharedStores, storeScope) { sharedStores.authStore(storeScope) }
    var currentSession by remember(authStore) { mutableStateOf<StoredAuthSession?>(null) }
    LaunchedEffect(authStore) {
        currentSession = authStore.readSession()
    }
    val voiceServerId =
        resolveSettingsFeedbackVoiceServerId(
            cardEntryServerId = null,
            storeScopeServerId = storeScope.initialServerId,
            session = currentSession,
        )
    val voiceDictationHost =
        rememberComposerVoiceDictationHost(
            sharedStores = sharedStores,
            storeScope = storeScope,
            active = pageVisible && state.detail != null,
            currentSession = currentSession,
            serverId = voiceServerId,
            prefetchIfUnresolved = true,
        )
    val copyTicketLink: ((String) -> Unit)? =
        linkPlatform?.let { platform ->
            { ticketId ->
                scope.launch {
                    val session = authStore.readSession()
                    val serverSlug =
                        session?.servers?.firstOrNull { it.id == storeScope.initialServerId }?.slug?.takeIf(String::isNotBlank)
                            ?: session?.currentServerSlug()
                    val webUrl = (settingsCapabilities.loadDeveloper() as? DataResult.Content)?.data?.webUrl
                    // A ticket of another app (the one list holds every app's) links to its own app.
                    val currentState = store.state.value
                    val ticket =
                        currentState.detail?.takeIf { it.ticketId == ticketId }?.ticket
                            ?: currentState.list.tickets.firstOrNull { it.id == ticketId }
                    val ticketSource = ticket?.source
                    val link = settingsFeedbackTicketLink(webUrl, serverSlug, ticketId, ticketSource ?: platform)
                    bridge.log("settings_feedback_tickets_copy_link ticket=${ticketId.take(8)} ok=${link != null}")
                    if (link != null) {
                        settingsCapabilities.bridgeCopyToClipboard(settingsFeedbackTicketCopyText(link, ticket?.message))
                    } else {
                        bridge.toast(copyLinkFailedMessage)
                    }
                }
            }
        }
    val attachmentSaveStrings = rememberFeedbackAttachmentSaveStrings()
    val openAttachment by rememberUpdatedState<suspend (FeedbackOpenedAttachment) -> Unit>({ opened ->
        raftHandleOpenedFeedbackAttachment(
            opened = opened,
            bridge = bridge,
            owner = currentAttachmentOwnerLease(storeScope),
            strings = attachmentSaveStrings,
            openImageViewer = { payload -> pager.openRaftFilePreviewPage(payload, sourceStoreScope = storeScope) },
        )
    })
    CompositionLocalProvider(LocalThreadVoiceDictationHost provides voiceDictationHost) {
        SettingsFeedbackTicketsScreen(
            state = state,
            timeContext = timeContext,
            actions =
                SettingsFeedbackTicketsActions(
                    onBack = {
                        voiceDictationHost.controller.cancel()
                        if (detailOnly || store.state.value.detail == null) {
                            router.closePage()
                        } else {
                            store.closeTicketView()
                        }
                    },
                    onNewFeedback = {
                        voiceDictationHost.controller.cancel()
                        skipNextResumeRefresh = false
                        bridge.log("settings_feedback_tickets_new_feedback")
                        pager.openSettingsHandsFeedbackPage(storeScope, returnToTickets = true)
                    },
                    onRefresh = {
                        skipNextResumeRefresh = false
                        store.refresh()
                    },
                    onRetryList = store::retryList,
                    onLoadMore = store::loadMore,
                    onFilter = store::setFilter,
                    onOpenTicket = { ticketId ->
                        if (feedbackTicketIdOrNull(ticketId) != null) {
                            val summary = store.state.value.list.tickets.firstOrNull { it.id == ticketId }
                            skipNextResumeRefresh = true
                            pager.openSettingsFeedbackTicketDetailPage(storeScope, ticketId, summary = summary)
                        } else {
                            store.openTicket(ticketId)
                        }
                    },
                    onRetryTicket = store::retryTicket,
                    onRefreshTicket = store::refreshTicket,
                    onLoadMoreReplies = store::loadMoreReplies,
                    onReplyChange = store::setReplyDraft,
                    onSendReply = store::sendReply,
                    onCloseTicket = store::closeTicket,
                    onClearCloseError = store::clearCloseError,
                    onOpenAttachment = { attachment -> store.openAttachment(attachment) { openAttachment(it) } },
                    onDismissAttachmentError = store::dismissAttachmentError,
                    onCopyTicketLink = copyTicketLink,
                ),
            bottomContentPadding = raftBottomSafeAreaPadding(),
            privacyMode = privacyMode,
            handlesDetailBackInPlace = !detailOnly,
        )
    }
}

/** The Hands app a copied ticket link names (`raft-android`, `raft-ios`); null where there is none (desktop). */
internal fun settingsFeedbackTicketLinkPlatform(clientKind: String): String? =
    clientKind.takeIf { it == "android" || it == "ios" }

/**
 * A ticket's web address, to hand it to an agent (#119): the web's Settings › Feedback ticket route
 * (slock `packages/web/src/feedback/feedbackPaths.ts` `feedbackTicketPath`:
 * `/s/{slug}/settings/feedback/ticket/{encodeURIComponent(id)}`) on [webUrl], the Developer
 * environment's web URL (blank or null is production), plus `?platform=android|ios|ohos`, so the
 * agent reads the ticket and its diagnostics from that Hands app. [platform] is the Hands app the
 * ticket lives in: this app's, or the ticket's `source` in the one list across apps (slock #14722);
 * a web ticket (`web`) needs no platform, as the web reads its own app by default. The web reads the
 * ticket from the path only (AboutFeedbackDialog `feedbackWorkspaceRouteFromPath`), so the link still
 * opens it there. Null without a server slug, a ticket id, or a known [platform].
 */
internal fun settingsFeedbackTicketLink(webUrl: String?, serverSlug: String?, ticketId: String, platform: String): String? {
    val slug = serverSlug?.trim()?.takeIf(::isRaftLinkIdentifier) ?: return null
    val id = ticketId.trim().takeIf(String::isNotEmpty) ?: return null
    val query =
        when (platform) {
            "android", "ios", "ohos" -> "?platform=$platform"
            "web" -> ""
            else -> return null
        }
    return "${sharedSettingsResolvedWebBaseUrl(webUrl)}/s/$slug/settings/feedback/ticket/${id.encodeUriComponent()}$query"
}

/**
 * Formats clipboard text for Copy Link on a feedback ticket (#proj-mobile:dcf007d7): a single-line,
 * whitespace-normalized excerpt of [message] (truncated cleanly by Unicode code points so CJK and
 * emoji never split surrogate pairs) followed by a newline and [link]. Blank/null [message] returns
 * [link] unchanged.
 */
internal fun settingsFeedbackTicketCopyText(
    link: String,
    message: String?,
    maxExcerptChars: Int = 80,
): String {
    if (maxExcerptChars <= 0) return link
    val trimmed = message?.trim()?.takeIf { it.isNotEmpty() } ?: return link
    val normalized =
        buildString(trimmed.length) {
            var inWhitespace = false
            for (ch in trimmed) {
                if (ch.isWhitespace()) {
                    if (!inWhitespace) {
                        append(' ')
                        inWhitespace = true
                    }
                } else {
                    append(ch)
                    inWhitespace = false
                }
            }
        }
    if (normalized.isEmpty()) return link
    val excerpt = truncateFeedbackExcerptCodePoints(normalized, maxExcerptChars)
    return "$excerpt\n$link"
}

private fun truncateFeedbackExcerptCodePoints(
    text: String,
    maxCodePoints: Int,
): String {
    var codePoints = 0
    var i = 0
    var cutIndex = -1
    val limitBeforeEllipsis = (maxCodePoints - 1).coerceAtLeast(0)
    while (i < text.length) {
        val step =
            if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                2
            } else {
                1
            }
        if (codePoints == limitBeforeEllipsis) {
            cutIndex = i
        }
        codePoints += 1
        i += step
        if (codePoints > maxCodePoints) {
            val end = if (cutIndex >= 0) cutIndex else 0
            return "${text.substring(0, end).trimEnd()}…"
        }
    }
    return text
}

/** JavaScript `encodeURIComponent`: UTF-8, all but `A-Z a-z 0-9 - _ . ! ~ * ' ( )` escaped. */
private fun String.encodeUriComponent(): String =
    buildString {
        encodeToByteArray().forEach { byte ->
            val value = byte.toInt() and 0xFF
            val char = value.toChar()
            if (value < 0x80 && (char.isLetterOrDigit() || char in "-_.!~*'()")) {
                append(char)
            } else {
                append('%').append(value.toString(16).uppercase().padStart(2, '0'))
            }
        }
    }

/**
 * Each ticket the submit form files ([SettingsFeedbackFiledTicketHandoff]): the list is read again
 * and the ticket opens, as soon as it is filed. Not when the page shows again: on iOS the list,
 * covered by the form's push, does not compose, so its reappear tick never came back from the form
 * and the new ticket was missing until a manual refresh (1.23, Hands 464d47ae). Runs until cancelled.
 */
internal suspend fun SettingsFeedbackTicketsStore.followSettingsFeedbackFiledTickets(
    log: (String) -> Unit = {},
    openInline: Boolean = true,
) {
    SettingsFeedbackFiledTicketHandoff.offered.collect { offered ->
        if (offered == null) return@collect
        val ticketId = SettingsFeedbackFiledTicketHandoff.take() ?: return@collect
        log("settings_feedback_tickets_open_filed ticket=${ticketId.take(8)} inline=$openInline")
        refresh()
        if (openInline || feedbackTicketIdOrNull(ticketId) == null) {
            openTicket(ticketId)
        }
    }
}

/** What the page's controls do. */
internal class SettingsFeedbackTicketsActions(
    val onBack: () -> Unit = {},
    val onNewFeedback: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onRetryList: () -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onFilter: (FeedbackTicketFilter) -> Unit = {},
    val onOpenTicket: (String) -> Unit = {},
    val onRetryTicket: () -> Unit = {},
    val onRefreshTicket: () -> Unit = {},
    val onLoadMoreReplies: () -> Unit = {},
    val onReplyChange: (String) -> Unit = {},
    val onSendReply: () -> Unit = {},
    val onCloseTicket: (FeedbackReporterCloseReason) -> Unit = {},
    val onClearCloseError: () -> Unit = {},
    val onOpenAttachment: (FeedbackAttachment) -> Unit = {},
    val onDismissAttachmentError: () -> Unit = {},
    /** Copy Link in an open ticket's head; null (desktop, no Hands app) shows none. */
    val onCopyTicketLink: ((String) -> Unit)? = null,
)

/**
 * The reply field under a ticket. Production uses the conversation composer (its keyboard lift,
 * as the submit form does); tests may pass a plain field.
 */
internal typealias SettingsFeedbackReplyComposer =
    @Composable (draft: String, enabled: Boolean, sending: Boolean, error: String?, onChange: (String) -> Unit, onSend: () -> Unit) -> Unit

@Composable
internal fun SettingsFeedbackTicketsScreen(
    state: SettingsFeedbackTicketsState,
    timeContext: RaftTimeContext?,
    actions: SettingsFeedbackTicketsActions,
    bottomContentPadding: androidx.compose.ui.unit.Dp = 0.dp,
    /** The client this app files as: a ticket filed on another one names it on its row and its first message. */
    ownClient: FeedbackClient? = feedbackOwnClient(raftFeedbackWebViewClientKind()),
    replyComposer: SettingsFeedbackReplyComposer = { draft, enabled, sending, error, onChange, onSend ->
        SettingsFeedbackThreadReplyComposer(draft, enabled, sending, error, onChange, onSend, bottomContentPadding)
    },
    /**
     * The current server's privacy mode: New Feedback is offered only when it is off; on or
     * unknown, the list says why in its place (the feedback's diagnostics archive goes to Hands).
     */
    privacyMode: RaftPrivacyMode = RaftPrivacyMode.Off,
    /**
     * True when detail is rendered in-place over the list in the same page (deep link without a
     * list underneath, or unit tests); false when detail is a dedicated pushed stack page whose
     * native swipe-back / predictive back pops directly back to the Feedback list (#proj-mobile:#381).
     */
    handlesDetailBackInPlace: Boolean = true,
) {
    val detail = state.detail
    val listState = remember(state.list.filter) { LazyListState() }
    var closeDialogOpen by remember(detail?.ticketId) { mutableStateOf(false) }
    val openCloseDialog = {
        actions.onClearCloseError()
        closeDialogOpen = true
    }
    val inPlaceDetail = handlesDetailBackInPlace && detail != null
    RaftBackHandler(
        enabled = inPlaceDetail,
        label = "settings_feedback_ticket",
        blocksBackSwipe = true,
    ) { actions.onBack() }
    val swipeBackToList =
        rememberRaftBackSwipeDismiss(
            enabled = inPlaceDetail,
            onDismiss = actions.onBack,
        )
    val showListBehindDetailForBackSwipe = inPlaceDetail && LocalRaftBackSwipeRegions.current != null
    val ticket = detail?.ticket
    ProvideRaftPushedPaneDepth(pushed = inPlaceDetail, onNavigateBack = actions.onBack) {
    SettingsDetailShell(
        title = ticket?.title?.ifBlank { null } ?: stringResource(Res.string.settings_feedback_title),
        subtitle = "",
        iconName = if (detail == null) RaftLucideIconName.Feedback else null,
        onBack = actions.onBack,
        imePaddingEnabled = detail == null,
        titleContent = if (detail != null && ticket != null) {
            { FeedbackTicketHeadTitle(ticket) }
        } else {
            null
        },
        trailingContent =
            if (detail != null) {
                val showClose = detail.canClose && ticket?.status != FeedbackTicketStatus.Resolved
                val onCopyLink = actions.onCopyTicketLink
                if (showClose || onCopyLink != null) {
                    {
                        Row(horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Xs), verticalAlignment = Alignment.CenterVertically) {
                            if (onCopyLink != null) {
                                RaftHeaderIconAction(
                                    icon = RaftLucideIconName.Link,
                                    contentDescription = stringResource(Res.string.thread_action_copy_link),
                                    onClick = { onCopyLink(detail.ticketId) },
                                )
                            }
                            if (showClose) {
                                RaftHeaderIconAction(
                                    icon = RaftLucideIconName.CircleCheck,
                                    contentDescription = stringResource(Res.string.settings_feedback_tickets_close_ticket),
                                    onClick = openCloseDialog,
                                )
                            }
                        }
                    }
                } else {
                    null
                }
            } else {
                null
            },
    ) {
        if (detail == null) {
            FeedbackTicketList(
                state.list,
                timeContext,
                actions,
                bottomContentPadding,
                ownClient = ownClient,
                showAgentHint = state.showAgentHint,
                newFeedbackBlocked = settingsFeedbackNewFeedbackNotice(privacyMode),
                listState = listState,
            )
        } else if (showListBehindDetailForBackSwipe) {
            Box(Modifier.fillMaxSize()) {
                // Visible during the iOS swipe-back peek; hidden from semantics/touches while detail covers it.
                Box(Modifier.fillMaxSize().clearAndSetSemantics {}) {
                    FeedbackTicketList(
                        state.list,
                        timeContext,
                        actions,
                        bottomContentPadding,
                        ownClient = ownClient,
                        showAgentHint = state.showAgentHint,
                        newFeedbackBlocked = settingsFeedbackNewFeedbackNotice(privacyMode),
                        listState = listState,
                    )
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(swipeBackToList)
                        .background(RaftColor.Canvas)
                        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                ) {
                    FeedbackTicketDetail(detail, timeContext, actions, replyComposer, bottomContentPadding, ownClient = ownClient, onOpenCloseDialog = openCloseDialog)
                }
            }
        } else {
            FeedbackTicketDetail(detail, timeContext, actions, replyComposer, bottomContentPadding, ownClient = ownClient, onOpenCloseDialog = openCloseDialog)
        }
    }
    }
    if (detail != null && closeDialogOpen) {
        // A finished close shuts the dialog.
        LaunchedEffect(detail.ticket?.status) { if (detail.ticket?.status == FeedbackTicketStatus.Closed) closeDialogOpen = false }
        if (detail.canClose) {
            FeedbackCloseDialog(
                initialReason = if (ticket?.status == FeedbackTicketStatus.Resolved) FeedbackReporterCloseReason.Completed else FeedbackReporterCloseReason.NoLongerNeeded,
                closing = detail.closing,
                error = detail.closeError,
                onConfirm = actions.onCloseTicket,
                onDismiss = { if (!detail.closing) closeDialogOpen = false },
            )
        }
    }
}

/**
 * The ticket's title and meta take the head's free width, so its status, Copy Link and Close Ticket
 * sit together at the trailing edge whatever the title's length (artin 11-22: they followed a short
 * title, leaving the head's end empty).
 */
@Composable
private fun RowScope.FeedbackTicketHeadTitle(ticket: FeedbackTicket) {
    RaftHeaderStackedLines(
        modifier = Modifier.weight(1f),
        gap = 2.dp,
        secondary = {
            RaftText(
                feedbackTicketMetaLine(ticket),
                style = RaftTheme.typography.footnote,
                color = RaftTheme.colors.foregroundMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    ) {
        RaftText(
            ticket.title,
            style = RaftTheme.typography.headline.copy(fontWeight = FontWeight.SemiBold),
            color = RaftTheme.colors.foreground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Spacer(Modifier.width(8.dp))
    FeedbackStatusChip(ticket)
}

/** "Bug · Closed as Completed" (web PanelMeta). */
@Composable
private fun feedbackTicketMetaLine(ticket: FeedbackTicket): String {
    val kind = stringResource(if (ticket.kind == FeedbackTicketKind.Bug) Res.string.settings_feedback_tickets_kind_bug else Res.string.settings_feedback_tickets_kind_idea)
    val reason = ticket.closureReason?.takeIf { ticket.status == FeedbackTicketStatus.Closed } ?: return kind
    return "$kind · " + stringResource(Res.string.settings_feedback_tickets_closed_reason, stringResource(reason.labelResource()))
}

private fun FeedbackClosureReason.labelResource(): StringResource =
    when (this) {
        FeedbackClosureReason.Completed -> Res.string.settings_feedback_tickets_reason_completed
        FeedbackClosureReason.NoLongerNeeded -> Res.string.settings_feedback_tickets_reason_no_longer_needed
        FeedbackClosureReason.NotPlanned -> Res.string.settings_feedback_tickets_reason_not_planned
        FeedbackClosureReason.CannotReproduce -> Res.string.settings_feedback_tickets_reason_cannot_reproduce
        FeedbackClosureReason.Duplicate -> Res.string.settings_feedback_tickets_reason_duplicate
    }

/** Web FeedbackStatusChip: a soft badge with a status light; closed as completed reads Resolved. */
@Composable
internal fun FeedbackStatusChip(ticket: FeedbackTicket) {
    val status = ticket.displayStatus
    val (badge, light, label) =
        when (status) {
            FeedbackTicketStatus.Open -> Triple(RaftBadgeVariant.Warning, RaftStatusVariant.Warning, Res.string.settings_feedback_tickets_status_open)
            FeedbackTicketStatus.InProgress -> Triple(RaftBadgeVariant.Information, RaftStatusVariant.Information, Res.string.settings_feedback_tickets_status_in_progress)
            FeedbackTicketStatus.Resolved -> Triple(RaftBadgeVariant.Success, RaftStatusVariant.Success, Res.string.settings_feedback_tickets_status_resolved)
            FeedbackTicketStatus.Closed -> Triple(RaftBadgeVariant.Muted, RaftStatusVariant.Muted, Res.string.settings_feedback_tickets_status_closed)
        }
    RaftBadge(
        text = stringResource(label),
        appearance = RaftBadgeAppearance.Soft,
        variant = badge,
        icon = { RaftStatusDot(variant = light, size = RaftStatusSize.Sm) },
    )
}

@Composable
private fun FeedbackTicketList(
    list: FeedbackTicketsListState,
    timeContext: RaftTimeContext?,
    actions: SettingsFeedbackTicketsActions,
    bottomContentPadding: androidx.compose.ui.unit.Dp,
    ownClient: FeedbackClient?,
    showAgentHint: Boolean = false,
    /** Why New Feedback is not offered (privacy mode on or unknown); null offers it. */
    newFeedbackBlocked: String? = null,
    listState: LazyListState = rememberLazyListState(),
) {
    Column(Modifier.fillMaxSize()) {
        newFeedbackBlocked?.let { reason ->
            RaftBanner(
                description = reason,
                status = RaftBannerStatus.Info,
                size = RaftBannerSize.Sm,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(RaftTheme.colors.layerCanvas)
                        .padding(start = 16.dp, top = 12.dp, end = 16.dp)
                        .testTag(SettingsFeedbackTicketsPrivacyNoticeTag),
            )
        }
        // The inbox only, above its New Feedback (web AboutFeedbackDialog: `px-4 pt-3`).
        if (showAgentHint) {
            FeedbackAgentHint(Modifier.fillMaxWidth().background(RaftTheme.colors.layerCanvas).padding(start = 16.dp, top = 12.dp, end = 16.dp))
        }
        // One row: the status tabs once there is something to filter, and the one pink button (web).
        Row(
            Modifier.fillMaxWidth().background(RaftTheme.colors.layerCanvas).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (list.tickets.isNotEmpty()) {
                RaftTabs(Modifier.weight(1f)) {
                    FeedbackTicketFilter.entries.forEach { filter ->
                        RaftTab(
                            text = stringResource(filter.labelResource()),
                            selected = list.filter == filter,
                            onClick = { actions.onFilter(filter) },
                        )
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (newFeedbackBlocked == null) {
                RaftButton(
                    text = stringResource(Res.string.settings_feedback_tickets_new_feedback),
                    onClick = actions.onNewFeedback,
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Md,
                    leadingIcon = { RaftLucideIcon(RaftLucideIconName.Plus, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.testTag(SettingsFeedbackTicketsNewFeedbackTag),
                )
            }
        }
        RaftStorePullToRefreshBox(
            refreshing = list.refreshing,
            onRefresh = actions.onRefresh,
            enabled = list.phase != FeedbackTicketsListPhase.Loading,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().testTag(SettingsFeedbackTicketsListTag),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = bottomContentPadding + 16.dp),
            ) {
                // An error over rows already shown (a refresh, Load More) is a banner; the rows stay.
                if (list.phase == FeedbackTicketsListPhase.Ready && list.error != null) {
                    item(key = "error") {
                        FeedbackErrorBanner(list.error, list.retrying, actions.onRetryList, Modifier.padding(16.dp), traceId = list.errorTraceId)
                    }
                }
                when (list.phase) {
                    FeedbackTicketsListPhase.Loading ->
                        item(key = "loading") {
                            RaftCenteredLoading(
                                message = stringResource(Res.string.settings_feedback_tickets_loading),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                            )
                        }
                    FeedbackTicketsListPhase.Failed ->
                        item(key = "failed") {
                            RaftEmptyState(
                                title = stringResource(list.error.messageResource()),
                                icon = { build.raft.app.components.RaftSlotIcon(RaftLucideIconName.TriangleAlert) },
                                actions = {
                                    FeedbackRetryWithTraceId(list.retrying, actions.onRetryList, list.errorTraceId)
                                },
                            )
                        }
                    FeedbackTicketsListPhase.Ready -> {
                        val visible = list.visibleTickets
                        // No tickets yet but more to read (the merged list's empty page): Load More, not "No feedback yet".
                        if (visible.isEmpty() && !(list.tickets.isEmpty() && list.nextCursor != null)) {
                            item(key = "empty") {
                                val (title, body) = list.emptyKind.emptyResources()
                                RaftEmptyState(
                                    title = stringResource(title),
                                    description = stringResource(body),
                                    icon = { build.raft.app.components.RaftSlotIcon(RaftLucideIconName.MessageSquare) },
                                )
                            }
                        }
                        items(visible, key = { it.id }) { ticket ->
                            FeedbackTicketRow(ticket, timeContext, filedFrom = feedbackForeignClient(ticket, ownClient), onClick = { actions.onOpenTicket(ticket.id) })
                        }
                        if (list.nextCursor != null) {
                            item(key = "more") {
                                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                    RaftButton(
                                        text = stringResource(if (list.loadingMore) Res.string.settings_feedback_tickets_loading_more else Res.string.settings_feedback_tickets_load_more),
                                        onClick = actions.onLoadMore,
                                        enabled = !list.loadingMore,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Web FeedbackAgentHint (slock #14053): any agent can draft feedback. It promotes one feature at the
 * top of a list page, so it is an info Banner (one line, its Info icon, small): no
 * button, so New Feedback stays the page's one action, and no ×. Part of the page rather than news,
 * so it is not announced as live. Gone once this person has sent an agent's draft (#14076,
 * [SettingsFeedbackTicketsState.showAgentHint]).
 */
@Composable
private fun FeedbackAgentHint(modifier: Modifier = Modifier) {
    // Web slock#18632 dropped the bold "Did you know?" lead: the hint is one plain sentence.
    val text = stringResource(Res.string.settings_feedback_agent_hint)
    Box(modifier.testTag(SettingsFeedbackAgentHintTag)) {
        RaftBanner(description = AnnotatedString(text), status = RaftBannerStatus.Info, size = RaftBannerSize.Sm, live = false)
    }
}

internal const val SettingsFeedbackAgentHintTag = "settings_feedback_agent_hint"
internal const val SettingsFeedbackTicketsListTag = "settings_feedback_tickets_list"
internal const val SettingsFeedbackTicketThreadTag = "settings_feedback_ticket_thread"

private fun FeedbackTicketFilter.labelResource(): StringResource =
    when (this) {
        FeedbackTicketFilter.All -> Res.string.settings_feedback_tickets_filter_all
        FeedbackTicketFilter.Active -> Res.string.settings_feedback_tickets_filter_active
        FeedbackTicketFilter.Ended -> Res.string.settings_feedback_tickets_filter_ended
    }

private fun FeedbackTicketFilter.emptyResources(): Pair<StringResource, StringResource> =
    when (this) {
        FeedbackTicketFilter.All -> Res.string.settings_feedback_tickets_empty_all_title to Res.string.settings_feedback_tickets_empty_all_body
        FeedbackTicketFilter.Active -> Res.string.settings_feedback_tickets_empty_active_title to Res.string.settings_feedback_tickets_empty_active_body
        FeedbackTicketFilter.Ended -> Res.string.settings_feedback_tickets_empty_ended_title to Res.string.settings_feedback_tickets_empty_ended_body
    }

/** The web SDK's error copy for each transport error. */
internal fun FeedbackErrorKind?.messageResource(): StringResource =
    when (this) {
        FeedbackErrorKind.Conflict -> Res.string.settings_feedback_tickets_error_conflict
        FeedbackErrorKind.Invalid -> Res.string.settings_feedback_tickets_error_invalid
        FeedbackErrorKind.NotFound -> Res.string.settings_feedback_tickets_error_not_found
        FeedbackErrorKind.RateLimited -> Res.string.settings_feedback_tickets_error_rate_limited
        FeedbackErrorKind.Unauthorized -> Res.string.settings_feedback_tickets_error_unauthorized
        FeedbackErrorKind.Unavailable, FeedbackErrorKind.NotSupported, null -> Res.string.settings_feedback_tickets_error_unavailable
    }

/** An error state's Retry, with the failed read's trace ID under it (AGENTS.md "Errors carry the trace ID"). */
@Composable
private fun FeedbackRetryWithTraceId(retrying: Boolean, onRetry: () -> Unit, traceId: String?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RaftButton(
            text = stringResource(Res.string.settings_feedback_tickets_retry),
            onClick = onRetry,
            loading = retrying,
        )
        RaftTraceIdNote(traceId)
    }
}

@Composable
private fun FeedbackErrorBanner(
    kind: FeedbackErrorKind?,
    retrying: Boolean,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    traceId: String? = null,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FeedbackErrorBannerBody(kind, retrying, onRetry)
        RaftTraceIdNote(traceId)
    }
}

@Composable
private fun FeedbackErrorBannerBody(kind: FeedbackErrorKind?, retrying: Boolean, onRetry: (() -> Unit)?) {
    RaftBanner(
        description = stringResource(kind.messageResource()),
        status = RaftBannerStatus.Warning,
        size = RaftBannerSize.Sm,
        action =
            onRetry?.let { retry ->
                {
                    RaftButton(
                        text = stringResource(Res.string.settings_feedback_tickets_retry),
                        onClick = retry,
                        loading = retrying,
                        enabled = !retrying,
                    )
                }
            },
    )
}

/**
 * Web FeedbackTicketRow: kind and first line, the latest comment, status / replies / new, the time.
 * [filedFrom]: the client it was filed on when that is not this one (design
 * settings.md "Feedback", option G; Hands feedback-react 0.5.6): the same Badge as its first
 * message, last in the metadata, and the row's label ends with "Filed on …".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedbackTicketRow(ticket: FeedbackTicket, timeContext: RaftTimeContext?, filedFrom: FeedbackClient?, onClick: () -> Unit) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val newCount = ticket.newCount
    val title = ticket.title
    val unreadLabel =
        if (newCount > 0) stringResource(Res.string.settings_feedback_tickets_unread_label, title, newCount) else title
    val label =
        if (filedFrom != null) {
            stringResource(Res.string.settings_feedback_tickets_filed_on_label, unreadLabel, stringResource(filedFrom.labelResource()))
        } else {
            unreadLabel
        }
    Row(
        Modifier
            .fillMaxWidth()
            .raftClickable(onClick = onClick, onClickLabel = title)
            .semantics(mergeDescendants = false) { contentDescription = label }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            RaftLucideIcon(
                if (ticket.kind == FeedbackTicketKind.Bug) RaftLucideIconName.Bug else RaftLucideIconName.Sparkles,
                modifier = Modifier.size(18.dp),
                color = raftArgbHex(colors.foregroundMuted),
            )
            if (ticket.unread) {
                RaftStatusDot(
                    modifier = Modifier.align(Alignment.TopEnd),
                    variant = RaftStatusVariant.Accent,
                    size = RaftStatusSize.Xs,
                    contentDescription = null,
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RaftText(
                    title,
                    modifier = Modifier.weight(1f),
                    style = typography.subhead.copy(fontWeight = if (ticket.unread) FontWeight.Bold else FontWeight.SemiBold),
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                feedbackListTimeLabel(ticket.activityAt, timeContext)?.let { time ->
                    Spacer(Modifier.width(8.dp))
                    RaftText(time, style = typography.footnote, color = colors.foregroundMuted, maxLines = 1)
                }
            }
            val latest = ticket.latestComment
            val preview = latest?.let { feedbackPreviewLine(it.bodyPreview) }.orEmpty()
            if (latest != null && preview.isNotEmpty()) {
                RaftText(
                    "${stringResource(latest.authorType.senderResource())}: $preview",
                    style = typography.callout,
                    color = colors.foregroundMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // Wraps rather than clips once the client joins the state, the replies and the new count.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                FeedbackStatusChip(ticket)
                RaftBadge(
                    text = feedbackReplyCountLabel(ticket.commentCount),
                    appearance = RaftBadgeAppearance.Outline,
                    variant = RaftBadgeVariant.Muted,
                )
                if (newCount > 0) {
                    RaftBadge(
                        text = stringResource(Res.string.settings_feedback_tickets_new_count, if (newCount > 99) "99+" else newCount.toString()),
                        appearance = RaftBadgeAppearance.Solid,
                        variant = RaftBadgeVariant.Accent,
                    )
                }
                if (filedFrom != null) FeedbackFiledFromBadge(filedFrom, testTag = SettingsFeedbackTicketRowFiledFromTag)
            }
        }
    }
}

@Composable
private fun feedbackReplyCountLabel(count: Int): String =
    when (count) {
        0 -> stringResource(Res.string.settings_feedback_tickets_replies_none)
        1 -> stringResource(Res.string.settings_feedback_tickets_replies_one)
        else -> stringResource(Res.string.settings_feedback_tickets_replies_other, count)
    }

private fun FeedbackAuthorType.senderResource(): StringResource =
    when (this) {
        FeedbackAuthorType.Reporter -> Res.string.settings_feedback_tickets_sender_you
        FeedbackAuthorType.Staff -> Res.string.settings_feedback_tickets_sender_team
        FeedbackAuthorType.System -> Res.string.settings_feedback_tickets_sender_update
    }

/** The list's time (web formatListTime): the clock today, "Yesterday", else the date. */
internal sealed interface FeedbackListTime {
    data class Clock(val text: String) : FeedbackListTime

    data object Yesterday : FeedbackListTime

    data class Date(val month: Int, val day: Int, val year: Int?) : FeedbackListTime
}

internal fun feedbackListTime(epochMillis: Long, timeContext: RaftTimeContext?): FeedbackListTime? {
    val context = timeContext ?: return null
    val today = context.resolvedTodayEpochDay() ?: return null
    val day = context.localEpochDay(epochMillis)
    return when (day) {
        today -> FeedbackListTime.Clock(context.formatClock(epochMillis))
        today - 1 -> FeedbackListTime.Yesterday
        else -> {
            val date = civilDateFromEpochDay(day)
            val now = civilDateFromEpochDay(today)
            FeedbackListTime.Date(date.month, date.day, date.year.takeIf { it != now.year })
        }
    }
}

@Composable
private fun feedbackListTimeLabel(epochMillis: Long, timeContext: RaftTimeContext?): String? =
    when (val time = feedbackListTime(epochMillis, timeContext)) {
        null -> null
        is FeedbackListTime.Clock -> time.text
        FeedbackListTime.Yesterday -> stringResource(Res.string.activity_list_day_yesterday)
        is FeedbackListTime.Date -> {
            val month = stringResource(ActivityMonthResources[time.month - 1])
            if (time.year != null) {
                stringResource(Res.string.settings_feedback_tickets_list_date_year, month, time.day, time.year)
            } else {
                stringResource(Res.string.settings_feedback_tickets_list_date, month, time.day)
            }
        }
    }

@Composable
private fun FeedbackTicketDetail(
    detail: FeedbackTicketDetailState,
    timeContext: RaftTimeContext?,
    actions: SettingsFeedbackTicketsActions,
    replyComposer: SettingsFeedbackReplyComposer,
    bottomContentPadding: androidx.compose.ui.unit.Dp,
    ownClient: FeedbackClient?,
    onOpenCloseDialog: () -> Unit,
) {
    val ticket = detail.ticket
    Column(Modifier.fillMaxSize()) {
        // Resolved by the team: the one question left (web PanelNotice).
        if (detail.canClose && ticket?.status == FeedbackTicketStatus.Resolved) {
            RaftPanelNotice(
                message = stringResource(Res.string.settings_feedback_tickets_resolved_notice),
                modifier = Modifier.testTag(SettingsFeedbackTicketsResolvedNoticeTag),
                status = RaftBannerStatus.Success,
                actions = {
                    RaftButton(
                        text = stringResource(Res.string.settings_feedback_tickets_close_ticket),
                        onClick = onOpenCloseDialog,
                        variant = RaftButtonVariant.Ghost,
                        enabled = !detail.closing,
                    )
                },
            )
        }
        if (detail.attachmentError) {
            RaftBanner(
                description = stringResource(Res.string.settings_feedback_tickets_attachment_open_error),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                onDismiss = actions.onDismissAttachmentError,
            )
        }
        RaftStorePullToRefreshBox(
            refreshing = detail.refreshing,
            onRefresh = actions.onRefreshTicket,
            enabled = detail.detail != null,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            FeedbackTicketThread(detail, timeContext, actions, ownClient)
        }
        val read = detail.detail
        if (read != null && read.ticket.status == FeedbackTicketStatus.Closed) {
            RaftText(
                stringResource(Res.string.settings_feedback_tickets_closed_description),
                modifier = Modifier.fillMaxWidth().background(RaftTheme.colors.layerCanvas).padding(horizontal = 16.dp, vertical = 12.dp).padding(bottom = bottomContentPadding),
                style = RaftTheme.typography.callout,
                color = RaftTheme.colors.foregroundMuted,
            )
        } else if (read != null) {
            replyComposer(
                detail.replyDraft,
                !detail.closing,
                detail.sending,
                detail.replyError?.let { stringResource(it.messageResource()) },
                actions.onReplyChange,
                actions.onSendReply,
            )
        }
    }
}

@Composable
private fun FeedbackTicketThread(
    detail: FeedbackTicketDetailState,
    timeContext: RaftTimeContext?,
    actions: SettingsFeedbackTicketsActions,
    ownClient: FeedbackClient?,
) {
    val read = detail.detail
    val listState = rememberLazyListState()
    // Opened at the latest message, as the web's conversation does.
    LaunchedEffect(detail.ticketId, read?.comments?.size) {
        if (read != null) listState.scrollToItem(maxOf(0, listState.layoutInfo.totalItemsCount - 1))
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag(SettingsFeedbackTicketThreadTag),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (read == null) {
            if (detail.loadError != null) {
                item(key = "failed") {
                    RaftEmptyState(
                        title = stringResource(detail.loadError.messageResource()),
                        icon = { build.raft.app.components.RaftSlotIcon(RaftLucideIconName.TriangleAlert) },
                        actions = {
                            FeedbackRetryWithTraceId(detail.retrying, actions.onRetryTicket, detail.loadErrorTraceId)
                        },
                    )
                }
            } else {
                item(key = "loading") {
                    RaftCenteredLoading(
                        message = stringResource(Res.string.settings_feedback_tickets_loading),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
                    )
                }
            }
            return@LazyColumn
        }
        if (detail.loadError != null) {
            item(key = "error") {
                FeedbackErrorBanner(detail.loadError, detail.retrying, actions.onRetryTicket, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), traceId = detail.loadErrorTraceId)
            }
        }
        val ticket = read.ticket
        item(key = "day-${ticket.id}") { FeedbackDateDivider(ticket.createdAt, timeContext) }
        item(key = "ticket-${ticket.id}") {
            FeedbackConversationMessage(
                authorType = FeedbackAuthorType.Reporter,
                body = ticket.message,
                createdAt = ticket.createdAt,
                timeContext = timeContext,
                // Filed on another client: named once, here, after the first message's time (design F).
                filedFrom = feedbackForeignClient(ticket, ownClient),
                attachments = read.attachments,
                openingAttachmentId = detail.openingAttachmentId,
                onOpenAttachment = actions.onOpenAttachment,
                continuation = false,
            )
        }
        var previousAuthor = FeedbackAuthorType.Reporter
        var previousAt = ticket.createdAt
        read.comments.forEach { comment ->
            val newDay = feedbackLocalDay(previousAt, timeContext) != feedbackLocalDay(comment.createdAt, timeContext)
            if (newDay) item(key = "day-${comment.id}") { FeedbackDateDivider(comment.createdAt, timeContext) }
            val continuation = !newDay && previousAuthor == comment.authorType
            item(key = comment.id) {
                if (comment.authorType == FeedbackAuthorType.System) {
                    FeedbackSystemMessage(comment, timeContext)
                } else {
                    FeedbackConversationMessage(
                        authorType = comment.authorType,
                        body = comment.body,
                        createdAt = comment.createdAt,
                        timeContext = timeContext,
                        continuation = continuation,
                    )
                }
            }
            previousAuthor = comment.authorType
            previousAt = comment.createdAt
        }
        if (read.nextCommentCursor != null) {
            item(key = "more-replies") {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    RaftButton(
                        text = stringResource(if (detail.loadingMoreReplies) Res.string.settings_feedback_tickets_loading_more else Res.string.settings_feedback_tickets_load_more_replies),
                        onClick = actions.onLoadMoreReplies,
                        enabled = !detail.loadingMoreReplies,
                    )
                }
            }
        }
    }
}

private fun feedbackLocalDay(epochMillis: Long, timeContext: RaftTimeContext?): Long =
    timeContext?.localEpochDay(epochMillis) ?: floorDiv(epochMillis, MillisPerDay)

@Composable
private fun FeedbackDateDivider(epochMillis: Long, timeContext: RaftTimeContext?) {
    val today = timeContext?.resolvedTodayEpochDay() ?: return
    val label = activityDayLabel(feedbackLocalDay(epochMillis, timeContext), today).localized()
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).size(height = 1.dp, width = 0.dp).background(RaftTheme.colors.lineHairline))
        RaftText(label, modifier = Modifier.padding(horizontal = 8.dp), style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
        Box(Modifier.weight(1f).size(height = 1.dp, width = 0.dp).background(RaftTheme.colors.lineHairline))
    }
}

@Composable
private fun feedbackClock(epochMillis: Long, timeContext: RaftTimeContext?): String =
    currentRaftEffectiveDateTimeContext(timeContext).formatClock(epochMillis)

/** Web FeedbackConversationMessage: sender and time, the text, the ticket's attachments. */
@Composable
private fun FeedbackConversationMessage(
    authorType: FeedbackAuthorType,
    body: String,
    createdAt: Long,
    timeContext: RaftTimeContext?,
    continuation: Boolean,
    filedFrom: FeedbackClient? = null,
    attachments: List<FeedbackAttachment> = emptyList(),
    openingAttachmentId: String? = null,
    onOpenAttachment: (FeedbackAttachment) -> Unit = {},
) {
    val colors = RaftTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (continuation) 2.dp else 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.width(32.dp)) {
            if (!continuation) {
                RaftIconTile {
                    RaftLucideIcon(
                        if (authorType == FeedbackAuthorType.Reporter) RaftLucideIconName.User else RaftLucideIconName.MessageSquare,
                        modifier = Modifier.size(16.dp),
                        color = raftArgbHex(colors.foregroundMuted),
                    )
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!continuation) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RaftText(stringResource(authorType.senderResource()), style = RaftTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold), color = colors.foreground)
                    RaftText(feedbackClock(createdAt, timeContext), style = RaftTheme.typography.footnote, color = colors.foregroundMuted)
                    if (filedFrom != null) FeedbackFiledFromBadge(filedFrom)
                }
            }
            RaftMarkdownBody(body = body, modifier = Modifier.fillMaxWidth())
            if (attachments.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    attachments.forEach { attachment ->
                        FeedbackAttachmentRow(attachment, opening = openingAttachmentId == attachment.id, onOpen = { onOpenAttachment(attachment) })
                    }
                }
            }
        }
    }
}

/**
 * The client a ticket was filed on, when it is not this one (design settings.md "Feedback"): an
 * outline muted Badge with the client's icon and name, after the first message's time and last in
 * the list row's metadata.
 */
@Composable
internal fun FeedbackFiledFromBadge(client: FeedbackClient, testTag: String = SettingsFeedbackTicketFiledFromTag) {
    val colors = RaftTheme.colors
    RaftBadge(
        text = stringResource(client.labelResource()),
        modifier = Modifier.testTag(testTag),
        appearance = RaftBadgeAppearance.Outline,
        variant = RaftBadgeVariant.Muted,
        icon = { RaftLucideIcon(client.iconName(), modifier = Modifier.size(14.dp), color = raftArgbHex(colors.foregroundMuted)) },
    )
}

internal const val SettingsFeedbackTicketFiledFromTag = "settings_feedback_ticket_filed_from"
internal const val SettingsFeedbackTicketRowFiledFromTag = "settings_feedback_ticket_row_filed_from"

private fun FeedbackClient.labelResource(): StringResource =
    when (this) {
        FeedbackClient.Web -> Res.string.settings_feedback_ticket_client_web
        FeedbackClient.Desktop -> Res.string.settings_feedback_ticket_client_desktop
        FeedbackClient.Android -> Res.string.settings_feedback_ticket_client_android
        FeedbackClient.Ios -> Res.string.settings_feedback_ticket_client_ios
        FeedbackClient.Ohos -> Res.string.settings_feedback_ticket_client_ohos
    }

/** Design settings.md "Feedback": `globe` Web, `monitor` Desktop, `smartphone` the phone apps. */
private fun FeedbackClient.iconName(): RaftLucideIconName =
    when (this) {
        FeedbackClient.Web -> RaftLucideIconName.Globe
        FeedbackClient.Desktop -> RaftLucideIconName.Monitor
        FeedbackClient.Android, FeedbackClient.Ios, FeedbackClient.Ohos -> RaftLucideIconName.Smartphone
    }

/**
 * One of the ticket's files: an image opens in the image viewer, and any other file (such as a
 * Computer diagnostics `.zip`, slock #17377) downloads through the authenticated server proxy and
 * saves/exports to the device.
 */
@Composable
private fun FeedbackAttachmentRow(attachment: FeedbackAttachment, opening: Boolean, onOpen: () -> Unit) {
    val colors = RaftTheme.colors
    val actionLabel =
        stringResource(
            if (attachment.isImage) {
                Res.string.settings_feedback_tickets_open_attachment
            } else {
                Res.string.settings_feedback_tickets_download_attachment
            },
            attachment.filename,
        )
    val rowShape = RoundedCornerShape(8.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(rowShape)
            .background(colors.layerCard, rowShape)
            .raftClickable(onClick = onOpen, enabled = !opening, onClickLabel = actionLabel)
            .semantics { contentDescription = actionLabel }
            .testTag(settingsFeedbackAttachmentRowTag(attachment.id))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (opening) {
            Box(Modifier.testTag(settingsFeedbackAttachmentLoadingTag(attachment.id))) {
                RaftIconSpinner(size = 16.dp, color = colors.foregroundMuted)
            }
        } else {
            RaftLucideIcon(
                feedbackAttachmentIconName(attachment),
                modifier = Modifier.size(16.dp),
                color = raftArgbHex(colors.foregroundMuted),
            )
        }
        RaftText(attachment.filename, modifier = Modifier.weight(1f), style = RaftTheme.typography.callout, color = colors.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (attachment.sizeBytes > 0) {
            RaftText(build.raft.app.format.RaftFormat.bytes(attachment.sizeBytes), style = RaftTheme.typography.footnote, color = colors.foregroundMuted, maxLines = 1)
        }
        if (!attachment.isImage && !opening) {
            RaftLucideIcon(
                RaftLucideIconName.Download,
                modifier = Modifier.size(16.dp),
                color = raftArgbHex(colors.foregroundMuted),
            )
        }
    }
}

internal fun settingsFeedbackAttachmentRowTag(attachmentId: String): String =
    "settings_feedback_ticket_attachment_$attachmentId"

internal fun settingsFeedbackAttachmentLoadingTag(attachmentId: String): String =
    "settings_feedback_ticket_attachment_loading_$attachmentId"

internal fun feedbackAttachmentIconName(attachment: FeedbackAttachment): RaftLucideIconName =
    if (attachment.isImage) {
        RaftLucideIconName.Image
    } else {
        raftFileTypeIconName(fileName = attachment.filename, mimeType = attachment.contentType)
    }

@Composable
private fun FeedbackSystemMessage(comment: FeedbackComment, timeContext: RaftTimeContext?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            feedbackPreviewLine(comment.body) + " · " + feedbackClock(comment.createdAt, timeContext),
            style = RaftTheme.typography.footnote,
            color = RaftTheme.colors.foregroundMuted,
        )
    }
}

/** Web FeedbackCloseDialog: why it is closed (it works now / no longer needed), then Close Ticket. */
@Composable
private fun FeedbackCloseDialog(
    initialReason: FeedbackReporterCloseReason,
    closing: Boolean,
    error: FeedbackErrorKind?,
    onConfirm: (FeedbackReporterCloseReason) -> Unit,
    onDismiss: () -> Unit,
) {
    var reason by remember(initialReason) { mutableStateOf(initialReason) }
    val items =
        listOf(
            RaftChoiceListItem(
                value = FeedbackReporterCloseReason.Completed,
                label = stringResource(Res.string.settings_feedback_tickets_close_choice_completed),
                descriptions = listOf(AnnotatedString(stringResource(Res.string.settings_feedback_tickets_close_choice_completed_hint))),
            ),
            RaftChoiceListItem(
                value = FeedbackReporterCloseReason.NoLongerNeeded,
                label = stringResource(Res.string.settings_feedback_tickets_close_choice_no_longer_needed),
                descriptions = listOf(AnnotatedString(stringResource(Res.string.settings_feedback_tickets_close_choice_no_longer_needed_hint))),
            ),
        )
    RaftDialog(
        onDismissRequest = onDismiss,
        title = stringResource(Res.string.settings_feedback_tickets_close_ticket),
        description = stringResource(Res.string.settings_feedback_tickets_close_description),
        dismissOnClickOutside = !closing,
        showClose = false,
        footer = {
            RaftButton(
                text = stringResource(Res.string.common_cancel),
                onClick = onDismiss,
                variant = RaftButtonVariant.Ghost,
                size = RaftButtonSize.Lg,
                enabled = !closing,
            )
            RaftButton(
                text = stringResource(Res.string.settings_feedback_tickets_close_ticket),
                onClick = { onConfirm(reason) },
                variant = RaftButtonVariant.Primary,
                size = RaftButtonSize.Lg,
                loading = closing,
                loadingLabel = stringResource(Res.string.settings_feedback_tickets_closing),
                enabled = !closing,
            )
        },
    ) {
        RaftChoiceList(
            items = items,
            value = reason,
            onValueChange = { reason = it },
            searchPlaceholder = "",
            clearSearchLabel = "",
            noMatchLabel = "",
            emptyLabel = "",
            enabled = !closing,
        )
        if (error != null) {
            FeedbackErrorBanner(error, retrying = false, onRetry = null, modifier = Modifier.padding(top = 12.dp))
        }
    }
}

/**
 * The reply field: the conversation composer the submit form uses (its keyboard lift and send
 * button), text only. Sending clears it; a failed send puts the text back and says why.
 */
@Composable
private fun SettingsFeedbackThreadReplyComposer(
    draft: String,
    enabled: Boolean,
    sending: Boolean,
    error: String?,
    onChange: (String) -> Unit,
    onSend: () -> Unit,
    bottomContentPadding: androidx.compose.ui.unit.Dp,
) {
    val editorOwner = remember { ThreadComposerEditorOwner(seedText = draft, seedAsTask = false) }
    // A failed send puts its text back into an empty field.
    LaunchedEffect(error) {
        if (error != null && editorOwner.text.isBlank() && draft.isNotBlank()) {
            editorOwner.applyProgrammaticText(
                sourceSessionId = editorOwner.editorSessionId,
                nextText = draft,
                cursor = draft.length,
                publishAsSynced = true,
            )
        }
    }
    Column(Modifier.fillMaxWidth().background(RaftColor.SurfaceWhite)) {
        ThreadComposerContentLeaf(
            attachmentPreviewEnabled = false,
            surface = ThreadComposerSurface(kind = RaftThreadSurfaceKind.Channel, channelId = "settings-feedback-reply", showTaskButton = false),
            state =
                ThreadComposerUiState(
                    instanceId = "settings-feedback-reply",
                    seedText = draft,
                    placeholder = stringResource(Res.string.settings_feedback_tickets_reply_placeholder),
                    enabled = enabled && !sending,
                    attachmentActionsEnabled = false,
                    originalImageOptionEnabled = false,
                    attachmentReorderEnabled = false,
                    composerMode = if (sending) "sending" else if (error != null) "failed" else "idle",
                    statusLabel = error,
                    suggestionsEnabled = false,
                ),
            editorOwner = editorOwner,
            dismissKeyboardOnBlur = true,
            onEvent = { action, value, _, _ ->
                when (action) {
                    "change" -> onChange(value.orEmpty())
                    "send" -> {
                        val textToSend = value ?: editorOwner.text
                        if (textToSend.isNotBlank() && !sending) {
                            onChange(textToSend)
                            onSend()
                            editorOwner.applyProgrammaticText(
                                sourceSessionId = editorOwner.editorSessionId,
                                nextText = "",
                                cursor = 0,
                                publishAsSynced = true,
                            )
                        }
                    }
                }
            },
            contentPaddingTop = 10.dp,
            contentPaddingBottom = 8.dp,
            hostPaddingHorizontal = RaftAppSpacing.Sm,
            hostPaddingTop = 12.dp,
            keyboardLiftBottomContentPadding = bottomContentPadding + RaftAppSpacing.Lg,
        )
    }
}

/**
 * The image viewer's payload for an attachment read into memory: a `data:` URI the image loader
 * decodes itself (Coil's base64 data fetcher), so nothing is written to disk. Null for a file
 * that is not an image (such as a Computer diagnostics `.zip`, which routes to
 * [raftSaveFeedbackAttachment] instead of opening an image viewer).
 */
@OptIn(ExperimentalEncodingApi::class)
internal fun FeedbackOpenedAttachment.toFeedbackImagePreviewPayload(): RaftFilePreviewPayload? {
    val rawMime = bytes.contentType?.takeIf { it.isNotBlank() } ?: attachment.contentType
    val mime = RaftShareFileName.normalizedMimeType(rawMime)?.takeIf { it.startsWith("image/") } ?: return null
    val name = attachment.filename
    return RaftFilePreviewPayload(
        kind = "image",
        requestedKind = "image",
        titleDesc = Res.string.file_preview_image.desc(),
        subtitle = name,
        name = name,
        path = name,
        meta = attachment.sizeBytes.takeIf { it > 0L }?.let { build.raft.app.format.RaftFormat.bytes(it) }.orEmpty(),
        imageUrl = "data:$mime;base64," + Base64.encode(bytes.bytes),
        externalFileName = name,
        externalMimeType = mime,
        attachmentId = attachment.id,
    )
}

internal class FeedbackAttachmentSaveRequest(
    val attachmentId: String,
    val fileName: String,
    val mimeType: String,
    val localUrl: String,
    val bytes: ByteArray,
)

internal data class FeedbackAttachmentSaveStrings(
    val saved: String,
    val savedToDownloads: String,
    val alreadySaved: String,
    val savedToFiles: String,
    val failed: String,
    val openError: String,
    val openAction: String,
    val openResultTerms: RaftAttachmentOpenResultTerms,
)

internal enum class FeedbackAttachmentDispatchOutcome {
    OpenedImageViewer,
    Saved,
    Cancelled,
    Failed,
}

@Composable
private fun rememberFeedbackAttachmentSaveStrings(): FeedbackAttachmentSaveStrings {
    val failed = stringResource(Res.string.file_preview_error_download_attachment)
    return FeedbackAttachmentSaveStrings(
        saved = stringResource(Res.string.file_preview_private_download_saved),
        savedToDownloads = stringResource(Res.string.file_preview_download_saved),
        alreadySaved = stringResource(Res.string.file_preview_download_already_saved),
        savedToFiles = stringResource(Res.string.file_preview_export_saved),
        failed = failed,
        openError = stringResource(Res.string.settings_feedback_tickets_attachment_open_error),
        openAction = stringResource(Res.string.file_preview_action_open),
        openResultTerms =
            RaftAttachmentOpenResultTerms(
                downloadStopped = stringResource(Res.string.file_preview_download_stopped),
                unableToDownloadAttachment = failed,
                noAppCanOpenFile = stringResource(Res.string.file_preview_error_no_app),
                storageUnavailable = stringResource(Res.string.file_preview_error_storage_unavailable),
                downloadFailed = stringResource(Res.string.file_preview_download_failed),
                unableToOpenAttachment = stringResource(Res.string.file_preview_error_open_attachment),
            ),
    )
}

/** Stable, URL-safe and filesystem-safe download identity for a feedback ticket attachment. */
internal fun feedbackAttachmentDownloadId(attachmentId: String): String {
    val safe =
        buildString(attachmentId.length) {
            attachmentId.trim().forEach { ch ->
                if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_') {
                    append(ch)
                }
            }
        }
    if (safe.isNotEmpty()) {
        return "feedback-${safe.take(64)}"
    }
    var hash = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
    for (byte in attachmentId.encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xff)
        hash *= 0x100000001b3L
    }
    return "feedback-" + hash.toULong().toString(16).padStart(16, '0')
}

/**
 * Resolves the MIME type to pass when exporting a non-image ticket attachment. Never promotes a
 * claimed `image/` metadata type over a server `application/octet-stream` response, while
 * restoring `application/zip` for diagnostics `.zip` archives served as `application/octet-stream`
 * (slock #17377).
 */
internal fun FeedbackOpenedAttachment.resolvedNonImageMimeType(): String {
    val responseMime = RaftShareFileName.normalizedMimeType(bytes.contentType)
    if (responseMime != null && !RaftShareFileName.isGenericMimeType(responseMime)) {
        return responseMime
    }
    val metaMime = RaftShareFileName.normalizedMimeType(attachment.contentType)
    if (metaMime != null && !RaftShareFileName.isGenericMimeType(metaMime) && !metaMime.startsWith("image/")) {
        return metaMime
    }
    return when (RaftShareFileName.extensionOf(attachment.filename)?.lowercase()) {
        "zip" -> "application/zip"
        else -> responseMime ?: metaMime ?: "application/octet-stream"
    }
}

internal fun FeedbackOpenedAttachment.toFeedbackAttachmentSaveRequest(): FeedbackAttachmentSaveRequest {
    val mimeType = resolvedNonImageMimeType()
    val downloadAttachmentId = feedbackAttachmentDownloadId(attachment.id)
    val fallbackExtension = if (mimeType == "application/zip") "zip" else null
    val rawName = attachment.filename.takeIf { it.isNotBlank() } ?: "feedback-attachment-${attachment.id}"
    val safeFileName = RaftShareFileName.sanitize(rawName, fallbackExtension = fallbackExtension)
    return FeedbackAttachmentSaveRequest(
        attachmentId = downloadAttachmentId,
        fileName = safeFileName,
        mimeType = mimeType,
        localUrl = "${AttachmentDownloadLocalBytes.SCHEME}://download/$downloadAttachmentId",
        bytes = bytes.bytes,
    )
}

/**
 * Dispatches an authenticated feedback ticket attachment read from the server (slock #17377):
 * `image/` MIME responses open in the in-app image preview viewer; any other file (e.g. Computer
 * diagnostics `.zip`, often served as `application/octet-stream`) saves/exports through the host's
 * `saveAttachment` path with a localized completion toast and mobile Open/Share action.
 */
internal suspend fun raftHandleOpenedFeedbackAttachment(
    opened: FeedbackOpenedAttachment,
    bridge: BridgeModule,
    owner: AttachmentOwnerLease?,
    strings: FeedbackAttachmentSaveStrings,
    openImageViewer: (RaftFilePreviewPayload) -> Boolean,
    hasDesktopDownloadBar: Boolean = raftPlatformSavedFileHost() != null,
    openScope: CoroutineScope = raftSavedDownloadToastOpenScope,
): FeedbackAttachmentDispatchOutcome {
    val imagePayload = opened.toFeedbackImagePreviewPayload()
    if (imagePayload != null) {
        return if (openImageViewer(imagePayload)) {
            FeedbackAttachmentDispatchOutcome.OpenedImageViewer
        } else {
            bridge.logWarn("settings_feedback_tickets_attachment_viewer_rejected")
            bridge.errorToast(strings.openError)
            FeedbackAttachmentDispatchOutcome.Failed
        }
    }
    return raftSaveFeedbackAttachment(
        opened = opened,
        bridge = bridge,
        owner = owner,
        strings = strings,
        hasDesktopDownloadBar = hasDesktopDownloadBar,
        openScope = openScope,
    )
}

internal suspend fun raftSaveFeedbackAttachment(
    opened: FeedbackOpenedAttachment,
    bridge: BridgeModule,
    owner: AttachmentOwnerLease?,
    strings: FeedbackAttachmentSaveStrings,
    hasDesktopDownloadBar: Boolean = raftPlatformSavedFileHost() != null,
    openScope: CoroutineScope = raftSavedDownloadToastOpenScope,
): FeedbackAttachmentDispatchOutcome {
    if (owner == null || !ProcessAttachmentAuthScopes.allows(owner)) {
        bridge.logWarn("settings_feedback_tickets_attachment_save_failed reason=no_owner")
        bridge.errorToast(strings.failed)
        return FeedbackAttachmentDispatchOutcome.Failed
    }
    val request = opened.toFeedbackAttachmentSaveRequest()
    if (request.bytes.isEmpty() || !AttachmentDownloadLocalBytes.isLocal(request.localUrl)) {
        bridge.logWarn("settings_feedback_tickets_attachment_save_failed reason=invalid_payload")
        bridge.errorToast(strings.failed)
        return FeedbackAttachmentDispatchOutcome.Failed
    }
    bridge.log("settings_feedback_tickets_attachment_save bytes=${request.bytes.size} mime=${request.mimeType}")
    val result =
        bridge.saveAttachment(
            url = request.localUrl,
            attachmentId = request.attachmentId,
            fileName = request.fileName,
            owner = owner,
            mimeType = request.mimeType,
            localBytes = AttachmentDownloadLocalBytes.Source(request.bytes, request.fileName, request.mimeType),
        )
    return when (val status = result?.optString("status").orEmpty()) {
        "saved", "exported" -> {
            bridge.log("settings_feedback_tickets_attachment_save_result status=$status")
            val toastMessage =
                raftSavedDownloadToastMessage(
                    result = result,
                    saved = strings.saved,
                    savedToDownloads = strings.savedToDownloads,
                    alreadySaved = strings.alreadySaved,
                    savedToFiles = strings.savedToFiles,
                )
            val openTarget =
                raftSavedDownloadTargetFromResult(
                    attachmentId = request.attachmentId,
                    fallbackFileName = request.fileName,
                    owner = owner,
                    mimeType = request.mimeType,
                    result = result,
                )
            raftShowSavedDownloadToast(
                bridge = bridge,
                message = toastMessage,
                openLabel = strings.openAction,
                target = openTarget,
                openResultTerms = strings.openResultTerms,
                hasDesktopDownloadBar = hasDesktopDownloadBar,
                openScope = openScope,
            )
            FeedbackAttachmentDispatchOutcome.Saved
        }
        "cancelled" -> {
            bridge.log("settings_feedback_tickets_attachment_save_result status=cancelled")
            FeedbackAttachmentDispatchOutcome.Cancelled
        }
        else -> {
            bridge.logWarn(
                "settings_feedback_tickets_attachment_save_failed status=${status.ifBlank { "none" }} " +
                    "errorKind=${result?.optString("errorKind").orEmpty().ifBlank { "none" }}",
            )
            bridge.errorToast(strings.failed)
            FeedbackAttachmentDispatchOutcome.Failed
        }
    }
}

internal const val SettingsFeedbackTicketsNewFeedbackTag = "settings_feedback_tickets_new_feedback"
internal const val SettingsFeedbackTicketsPrivacyNoticeTag = "settings_feedback_tickets_privacy_notice"
internal const val SettingsFeedbackTicketsResolvedNoticeTag = "settings_feedback_tickets_resolved_notice"

/** Why the list does not offer New Feedback under [mode] (null when privacy mode is off and it does). */
@Composable
internal fun settingsFeedbackNewFeedbackNotice(mode: RaftPrivacyMode): String? =
    when {
        settingsFeedbackSendAllowed(mode) -> null
        mode == RaftPrivacyMode.On -> stringResource(Res.string.settings_feedback_privacy_mode_on)
        else -> stringResource(Res.string.settings_feedback_privacy_mode_unknown)
    }
