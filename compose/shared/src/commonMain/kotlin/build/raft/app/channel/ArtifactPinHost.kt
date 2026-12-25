package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import build.raft.app.data.ArtifactHome
import build.raft.app.data.ArtifactSummary
import build.raft.app.data.ChannelAnnouncementKey
import build.raft.app.data.ChannelAnnouncementSlice
import build.raft.app.data.ChannelAnnouncementUnavailableReason
import build.raft.app.data.DataResult
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.RaftChannelRowAnnouncement
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedChannelAnnouncementStore
import build.raft.app.data.SharedChannelAuthorityStore
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedHomeStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.WORKSPACE_ARTIFACTS_FEATURE_FLAG_KEY
import build.raft.app.data.authorityAllows
import build.raft.app.data.channelTypeSupportsAnnouncement
import build.raft.app.data.isAgentLoungeSlug
import build.raft.app.model.ChannelViewerAuthorityView
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/*
 * Pin / Unpin an Artifact to its conversation from its native context menus (message Artifact
 * cards and Artifacts home tiles/rows), matching web `botiverse/slock#20025`
 * (`apps/artifacts/artifactPin.ts`, `ArtifactPinDialog.tsx`, `components/channel/artifactPin.tsx`).
 */

/** What an Artifact's menu offers about its conversation's Pinned content (web `ArtifactPinOffer`). */
internal data class ArtifactPinOffer(
    val pinned: Boolean,
    val label: String,
    val place: String,
    val isDm: Boolean,
)

/** A replace or unpin awaiting confirmation outside the closed menu (web `ArtifactPinQuestion`). */
internal data class ArtifactPinQuestion(
    val key: ChannelAnnouncementKey,
    val artifactId: String,
    val place: String,
    val isDm: Boolean,
    val currentTitle: String,
    /** Title of the Artifact replacing [currentTitle]; null when unpinning [currentTitle]. */
    val nextTitle: String?,
)

/** Resolved pin-eligible conversation metadata for an Artifact. */
internal data class ArtifactPinConversationTarget(
    val channelId: String,
    val isDm: Boolean,
    val channelType: String,
    val place: String,
)

/**
 * Resolves the conversation an Artifact may be pinned to (web `pinHome` + `mayPin` conversation
 * checks + `channelDisplayName` / `dmPeer`):
 * - Must live in a conversation ([ArtifactHome.Conversation]) with a canonical `channelId`.
 * - Archived conversations, Agent Lounges, and joint channels without a local copy are excluded.
 * - Cross-checks the live [HomeSnapshot] for [serverId] when available so archived/lounge state
 *   and live channel/DM names stay authoritative.
 */
internal fun resolveArtifactPinTarget(
    summary: ArtifactSummary,
    snapshot: HomeSnapshot?,
    serverId: String,
): ArtifactPinConversationTarget? {
    if (summary.fromAnotherServer) return null
    val home = summary.home as? ArtifactHome.Conversation ?: return null
    if (home.archived || home.loungeAgent != null || home.sharedChannelWithoutCopy) return null
    val channelId = home.channelId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val matchingSnapshot = snapshot?.takeIf { it.server.id.value == serverId }
    if (home.dm) {
        // Mirror web `useStoredChannel(conversationId)`: require this viewer's loaded DM list to
        // hold the DM so a widened/shared DM Artifact is never offered to a non-participant.
        val dmRow = matchingSnapshot?.directMessages?.firstOrNull { it.channelId.value == channelId } ?: return null
        if (dmRow.archived) return null
        val peer =
            dmRow.name.trim().takeIf { it.isNotEmpty() }
                ?: home.peerDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: home.name.trim().takeIf { it.isNotEmpty() }
                ?: return null
        return ArtifactPinConversationTarget(
            channelId = channelId,
            isDm = true,
            channelType = "dm",
            place = peer,
        )
    }
    if (!home.joint && isAgentLoungeSlug(home.name)) return null
    val channelRow = matchingSnapshot?.channels?.firstOrNull { it.channelId.value == channelId }
    if (channelRow?.archived == true || !channelRow?.loungeAgentId.isNullOrBlank()) return null
    val isJoint = home.joint || channelRow?.channelType == "joint" || !channelRow?.jointChannelId.isNullOrBlank()
    val channelType =
        channelRow?.channelType ?: when {
            isJoint -> "joint"
            home.private -> "private"
            else -> "channel"
        }
    if (!channelTypeSupportsAnnouncement(channelType)) return null
    val rawName =
        (channelRow?.name?.trim()?.takeIf { it.isNotEmpty() } ?: home.name.trim())
            .removePrefix("#")
            .trim()
    if (rawName.isEmpty()) return null
    if (!isJoint && isAgentLoungeSlug(rawName)) return null
    // Mirror web `channelDisplayName` (`channelSigil`): every non-DM, non-Lounge channel carries `#`.
    val place = "#$rawName"
    return ArtifactPinConversationTarget(
        channelId = channelId,
        isDm = false,
        channelType = channelType,
        place = place,
    )
}

/**
 * Whether this viewer may pin/unpin to [target] (web `mayPin` + `!unavailable` + `workspace_artifacts_v0`):
 * - In a DM: either participant.
 * - In a channel: `editChannelMetadata` must be known true (never while `Loading`).
 * - Hidden when pinning is unavailable on a joint channel ([ChannelAnnouncementUnavailableReason.JointServerOff]).
 */
internal fun canPinArtifactToConversation(
    target: ArtifactPinConversationTarget,
    workspaceArtifactsEnabled: Boolean,
    authorityView: ChannelViewerAuthorityView?,
    unavailable: ChannelAnnouncementUnavailableReason?,
): Boolean {
    if (!workspaceArtifactsEnabled || unavailable != null) return false
    if (!channelTypeSupportsAnnouncement(target.channelType)) return false
    if (target.isDm) return true
    return authorityView != null && authorityAllows(authorityView) { it.editChannelMetadata }
}

/**
 * Whether [artifactId] is the conversation's currently pinned Artifact: reads the fetched slice
 * once read, falling back to the channel row's last-seen `announcementArtifactId` before first read.
 */
internal fun isArtifactCurrentlyPinned(
    artifactId: String,
    slice: ChannelAnnouncementSlice,
    rowAnnouncement: RaftChannelRowAnnouncement?,
): Boolean {
    val currentId = if (slice.read) slice.announcement?.artifactId else rowAnnouncement?.artifactId
    return currentId == artifactId
}

/** Host contract bridging Artifact menus to core's announcement & authority stores. */
@Stable
internal interface ArtifactPinHost {
    /**
     * Reads only what local stores hold (never triggers network fetches). Call ONLY while the
     * menu is open.
     */
    @Composable
    fun rememberOffer(summary: ArtifactSummary): ArtifactPinOffer?

    /** Triggered once when the menu opens for [summary]: fetches authority (if needed) and pinned state. */
    fun onMenuOpened(summary: ArtifactSummary)

    /** Handles tapping Pin or Unpin: pins directly when empty, else opens confirmation dialog or shows toast. */
    fun startChange(summary: ArtifactSummary, unpin: Boolean)

    /** Renders the Replace / Unpin confirmation dialog outside the menu while a question is active. */
    @Composable
    fun ConfirmDialog()
}

internal val LocalArtifactPinHost = compositionLocalOf<ArtifactPinHost?> { null }

internal data class ArtifactPinLocalizedStrings(
    val pinTemplate: String,
    val dmPinTemplate: String,
    val unpinTemplate: String,
    val dmUnpinTemplate: String,
    val pinnedTemplate: String,
    val dmPinnedTemplate: String,
    val failed: String,
    val unavailableJoint: String,
) {
    fun menuLabel(pinned: Boolean, isDm: Boolean, place: String): String =
        formatPlace(
            when {
                isDm && pinned -> dmUnpinTemplate
                isDm -> dmPinTemplate
                pinned -> unpinTemplate
                else -> pinTemplate
            },
            place,
        )

    fun pinnedToast(isDm: Boolean, place: String): String =
        formatPlace(if (isDm) dmPinnedTemplate else pinnedTemplate, place)

    private fun formatPlace(template: String, place: String): String =
        template.replace("%1\$s", place).replace("%s", place)
}

internal class RaftArtifactPinHost(
    private val serverId: String,
    private val announcementStore: SharedChannelAnnouncementStore,
    private val channelAuthorityStore: SharedChannelAuthorityStore?,
    private val homeStateFlow: StateFlow<SharedHomeState>?,
    private val fallbackHomeSnapshot: StateFlow<HomeSnapshot?>? = null,
    private val workspaceArtifactsEnabled: () -> Boolean,
    private val featureFlagRevisionFlow: StateFlow<Long>?,
    private val scope: CoroutineScope,
    private val stringsProvider: () -> ArtifactPinLocalizedStrings,
    private val onSuccessToast: (String) -> Unit,
    private val onErrorToast: (String, String?) -> Unit,
) : ArtifactPinHost {
    private val lock = SynchronizedObject()
    private var visit = 0L
    private val underWay = mutableSetOf<String>()
    private var activeQuestion by mutableStateOf<ArtifactPinQuestion?>(null)

    private fun currentHomeSnapshot(): HomeSnapshot? =
        (homeStateFlow?.value?.content as? SharedHomeContentState.Content)?.snapshot
            ?: fallbackHomeSnapshot?.value

    fun dispose() {
        synchronized(lock) {
            visit += 1L
        }
        activeQuestion = null
    }

    private fun isCurrentVisit(asked: Long): Boolean = synchronized(lock) { visit == asked }

    @Composable
    override fun rememberOffer(summary: ArtifactSummary): ArtifactPinOffer? {
        val flagRevision = featureFlagRevisionFlow?.collectAsState()?.value ?: 0L
        val enabled = remember(flagRevision, serverId) { workspaceArtifactsEnabled() }
        if (!enabled) return null
        val liveHomeState = homeStateFlow?.collectAsState()?.value
        val fallbackSnapshot = fallbackHomeSnapshot?.collectAsState()?.value
        val snapshot = (liveHomeState?.content as? SharedHomeContentState.Content)?.snapshot ?: fallbackSnapshot
        val target =
            remember(summary, snapshot, serverId) {
                resolveArtifactPinTarget(summary, snapshot, serverId)
            } ?: return null
        val key = remember(serverId, target.channelId) { ChannelAnnouncementKey(serverId, target.channelId) }
        val authorityView: ChannelViewerAuthorityView? =
            if (target.isDm) {
                null
            } else {
                val store = channelAuthorityStore
                if (store == null) {
                    null
                } else {
                    val observed by
                        remember(store, serverId, target.channelId) {
                            store.observe(serverId, target.channelId)
                        }.collectAsState(store.viewOf(serverId, target.channelId))
                    observed
                }
            }
        val slice by
            remember(announcementStore, key) {
                announcementStore.slice(key)
            }.collectAsState(announcementStore.current(key))
        if (!canPinArtifactToConversation(target, enabled, authorityView, slice.unavailable)) {
            return null
        }
        val pinned = isArtifactCurrentlyPinned(summary.id, slice, announcementStore.rowAnnouncement(key))
        val label =
            when {
                target.isDm && pinned -> stringResource(Res.string.channel_announcement_menu_dm_unpin, target.place)
                target.isDm -> stringResource(Res.string.channel_announcement_menu_dm_pin, target.place)
                pinned -> stringResource(Res.string.channel_announcement_menu_unpin, target.place)
                else -> stringResource(Res.string.channel_announcement_menu_pin, target.place)
            }
        return ArtifactPinOffer(
            pinned = pinned,
            label = label,
            place = target.place,
            isDm = target.isDm,
        )
    }

    override fun onMenuOpened(summary: ArtifactSummary) {
        if (!workspaceArtifactsEnabled()) return
        val target = resolveArtifactPinTarget(summary, currentHomeSnapshot(), serverId) ?: return
        val key = ChannelAnnouncementKey(serverId, target.channelId)
        scope.launch {
            try {
                if (!target.isDm) {
                    channelAuthorityStore?.ensureChannelAuthority(serverId, target.channelId)
                }
                val liveTarget = resolveArtifactPinTarget(summary, currentHomeSnapshot(), serverId) ?: return@launch
                val authorityView = if (liveTarget.isDm) null else channelAuthorityStore?.viewOf(serverId, liveTarget.channelId)
                // Intentionally ignore cached `unavailable` here (matching web `artifactPin.tsx` `opened`):
                // re-reading on menu open allows recovering if a sharing server re-enabled pinning.
                if (
                    canPinArtifactToConversation(
                        target = liveTarget,
                        workspaceArtifactsEnabled = workspaceArtifactsEnabled(),
                        authorityView = authorityView,
                        unavailable = null,
                    )
                ) {
                    announcementStore.loadOnMenuOpen(key)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
        }
    }

    override fun startChange(summary: ArtifactSummary, unpin: Boolean) {
        if (!workspaceArtifactsEnabled()) return
        val target = resolveArtifactPinTarget(summary, currentHomeSnapshot(), serverId) ?: return
        val asked =
            synchronized(lock) {
                if (!underWay.add(summary.id)) return
                visit
            }
        val key = ChannelAnnouncementKey(serverId, target.channelId)
        val strings = stringsProvider()
        scope.launch {
            try {
                when (val current = announcementStore.currentAnnouncement(key)) {
                    is DataResult.Content -> {
                        if (!isCurrentVisit(asked)) return@launch
                        val announcement = current.data.announcement
                        val unavailable = current.data.unavailable
                        val pinnedHere = announcement?.artifactId == summary.id
                        if (unpin) {
                            // Unpinned or replaced meanwhile: nothing of this Artifact's to take down.
                            if (pinnedHere) {
                                activeQuestion =
                                    ArtifactPinQuestion(
                                        key = key,
                                        artifactId = summary.id,
                                        place = target.place,
                                        isDm = target.isDm,
                                        currentTitle = summary.title,
                                        nextTitle = null,
                                    )
                            }
                            return@launch
                        }
                        if (unavailable != null) {
                            onErrorToast(strings.unavailableJoint, null)
                            return@launch
                        }
                        if (announcement != null && !pinnedHere) {
                            activeQuestion =
                                ArtifactPinQuestion(
                                    key = key,
                                    artifactId = summary.id,
                                    place = target.place,
                                    isDm = target.isDm,
                                    currentTitle = announcement.title,
                                    nextTitle = summary.title,
                                )
                            return@launch
                        }
                        if (!pinnedHere) {
                            when (val updated = announcementStore.setAnnouncement(key, summary.id)) {
                                is DataResult.Content -> Unit
                                is DataResult.Error -> {
                                    if (isCurrentVisit(asked)) {
                                        onErrorToast(
                                            updated.error.serverMessage?.takeIf { it.isNotBlank() } ?: strings.failed,
                                            updated.error.traceId,
                                        )
                                    }
                                    return@launch
                                }
                                else -> {
                                    if (isCurrentVisit(asked)) onErrorToast(strings.failed, null)
                                    return@launch
                                }
                            }
                        }
                        if (isCurrentVisit(asked)) {
                            onSuccessToast(strings.pinnedToast(target.isDm, target.place))
                        }
                    }
                    is DataResult.Error -> {
                        if (isCurrentVisit(asked)) {
                            onErrorToast(
                                current.error.serverMessage?.takeIf { it.isNotBlank() } ?: strings.failed,
                                current.error.traceId,
                            )
                        }
                    }
                    else -> {
                        if (isCurrentVisit(asked)) onErrorToast(strings.failed, null)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                synchronized(lock) {
                    underWay.remove(summary.id)
                }
            }
        }
    }

    @Composable
    override fun ConfirmDialog() {
        val question = activeQuestion ?: return
        val liveSlice by
            remember(announcementStore, question.key) {
                announcementStore.slice(question.key)
            }.collectAsState(announcementStore.current(question.key))
        var running by remember(question) { mutableStateOf(false) }
        var error by remember(question) { mutableStateOf<ScreenError?>(null) }
        val close = {
            if (!running) activeQuestion = null
        }
        val nextTitle = question.nextTitle
        val dialogChannelName = if (question.isDm) question.place else question.place.removePrefix("#")
        if (nextTitle == null) {
            // An unpin of this Artifact never takes down another one pinned meanwhile.
            val replacedMeanwhile = liveSlice.read && liveSlice.announcement?.artifactId != question.artifactId
            ChannelAnnouncementConfirmDialog(
                title = stringResource(Res.string.channel_announcement_remove_title),
                body =
                    channelAnnouncementRemoveBody(
                        currentTitle = question.currentTitle,
                        channelName = dialogChannelName,
                        isDm = question.isDm,
                    ),
                confirmLabel = stringResource(Res.string.channel_announcement_details_remove),
                confirmTag = ChannelAnnouncementTestTags.RemoveConfirm,
                running = running,
                error = error,
                onConfirm = {
                    if (running) return@ChannelAnnouncementConfirmDialog
                    if (replacedMeanwhile) {
                        activeQuestion = null
                        return@ChannelAnnouncementConfirmDialog
                    }
                    running = true
                    error = null
                    scope.launch {
                        try {
                            when (val result = announcementStore.setAnnouncement(question.key, null)) {
                                is DataResult.Content -> {
                                    if (activeQuestion == question) activeQuestion = null
                                }
                                is DataResult.Error -> {
                                    error = result.error
                                }
                                else -> {
                                    error = ScreenError("channel_announcement_failed", retryable = true)
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            error = ScreenError("channel_announcement_failed", retryable = true)
                        } finally {
                            running = false
                        }
                    }
                },
                onDismiss = close,
            )
        } else {
            // What is pinned may change while asking: a replace names what it would replace now.
            val currentTitle =
                liveSlice.announcement?.takeIf { it.artifactId != question.artifactId }?.title ?: question.currentTitle
            ChannelAnnouncementConfirmDialog(
                title = stringResource(Res.string.channel_announcement_replace_title),
                body =
                    channelAnnouncementReplaceBody(
                        nextTitle = nextTitle,
                        currentTitle = currentTitle,
                        channelName = dialogChannelName,
                        isDm = question.isDm,
                    ),
                confirmLabel = stringResource(Res.string.channel_announcement_details_replace),
                confirmTag = ChannelAnnouncementTestTags.ReplaceConfirm,
                running = running,
                error = error,
                onConfirm = {
                    if (running) return@ChannelAnnouncementConfirmDialog
                    running = true
                    error = null
                    scope.launch {
                        try {
                            when (val result = announcementStore.setAnnouncement(question.key, question.artifactId)) {
                                is DataResult.Content -> {
                                    if (activeQuestion == question) activeQuestion = null
                                }
                                is DataResult.Error -> {
                                    error = result.error
                                }
                                else -> {
                                    error = ScreenError("channel_announcement_failed", retryable = true)
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            error = ScreenError("channel_announcement_failed", retryable = true)
                        } finally {
                            running = false
                        }
                    }
                },
                onDismiss = close,
            )
        }
    }
}

@Composable
internal fun rememberArtifactPinLocalizedStrings(): ArtifactPinLocalizedStrings =
    ArtifactPinLocalizedStrings(
        pinTemplate = stringResource(Res.string.channel_announcement_menu_pin, "%1\$s"),
        dmPinTemplate = stringResource(Res.string.channel_announcement_menu_dm_pin, "%1\$s"),
        unpinTemplate = stringResource(Res.string.channel_announcement_menu_unpin, "%1\$s"),
        dmUnpinTemplate = stringResource(Res.string.channel_announcement_menu_dm_unpin, "%1\$s"),
        pinnedTemplate = stringResource(Res.string.channel_announcement_menu_pinned, "%1\$s"),
        dmPinnedTemplate = stringResource(Res.string.channel_announcement_menu_dm_pinned, "%1\$s"),
        failed = stringResource(Res.string.channel_announcement_menu_failed),
        unavailableJoint = stringResource(Res.string.channel_announcement_details_unavailable_joint),
    )

@Composable
internal fun rememberArtifactPinHost(
    serverId: String?,
    announcementStore: SharedChannelAnnouncementStore?,
    channelAuthorityStore: SharedChannelAuthorityStore?,
    homeStore: SharedHomeStore?,
    featureFlags: SharedServerFeatureFlags?,
    onSuccessToast: (String) -> Unit,
    onErrorToast: (String, String?) -> Unit,
    conversationKey: Any? = null,
): ArtifactPinHost? {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (announcementStore == null) return null
    val scope = rememberCoroutineScope()
    val strings = rememberArtifactPinLocalizedStrings()
    val stringsHolder = remember { arrayOf(strings) }
    stringsHolder[0] = strings
    val successHolder = remember { arrayOf(onSuccessToast) }
    successHolder[0] = onSuccessToast
    val errorHolder = remember { arrayOf(onErrorToast) }
    errorHolder[0] = onErrorToast
    val homeStateFlow = homeStore?.state
    val host =
        remember(cleanServerId, announcementStore, channelAuthorityStore, homeStateFlow, featureFlags, scope) {
            RaftArtifactPinHost(
                serverId = cleanServerId,
                announcementStore = announcementStore,
                channelAuthorityStore = channelAuthorityStore,
                homeStateFlow = homeStateFlow,
                workspaceArtifactsEnabled = {
                    featureFlags?.isEnabled(ServerId(cleanServerId), WORKSPACE_ARTIFACTS_FEATURE_FLAG_KEY) ?: true
                },
                featureFlagRevisionFlow = featureFlags?.snapshotRevision,
                scope = scope,
                stringsProvider = { stringsHolder[0] },
                onSuccessToast = { msg -> successHolder[0](msg) },
                onErrorToast = { msg, traceId -> errorHolder[0](msg, traceId) },
            )
        }
    DisposableEffect(host, conversationKey) {
        onDispose { host.dispose() }
    }
    return host
}
