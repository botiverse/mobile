package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.data.ARTIFACT_REVIEW_DRAFTS_FOCUS_REFRESH_MS
import build.raft.app.data.ArtifactReviewDraftsState
import build.raft.app.data.RaftAgentLounges
import build.raft.app.data.DataRequestPriority
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeConversationRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.RaftDraftChannelPlace
import build.raft.app.data.RaftDraftPlaceKind
import build.raft.app.data.RaftFailedSendsSource
import build.raft.app.data.RaftNetworkClient
import build.raft.app.data.SharedArtifactReviewDraftsStore
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedPreferenceStore
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.SharedTasksDataStore
import build.raft.app.data.SharedTasksScope
import build.raft.app.data.ThreadPendingSendFailedListing
import build.raft.app.data.extractQuoteReplyPreviewText
import build.raft.app.data.formatTaskConversationRef
import build.raft.app.data.isAgentLoungeSlug
import build.raft.app.data.parseRaftDraftChannelPlace
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.TaskSummary
import build.raft.app.resources.*
import build.raft.app.shell.RaftAppShellBodyTopBanner
import build.raft.app.shell.RaftInlineListSelection
import build.raft.app.shell.opening
import build.raft.app.thread.icon
import build.raft.app.thread.key
import build.raft.app.thread.toThreadLaunchConversationIdentity
import build.raft.app.toThreadLaunchConversationIdentity
import build.raft.designsystem.components.RaftHoverTier
import build.raft.designsystem.components.raftPointerHover
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.raftStateOverlay
import build.raft.designsystem.components.rememberRaftStateOverlay
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftEmptyState
import build.raft.designsystem.components.RaftEmptyStateDefaults
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.rememberRaftInteractionSource

/*
 * Drafts (botiverse/slock #12159, server flag `drafts_section_v0`): every conversation where the person
 * has an unsent composer draft, in one list under Saved, newest first. Tapping a row opens where the
 * draft was typed; that composer reads the same draft key, so the text is still there.
 *
 * A draft key (SharedThreadComposerDraftRecord) already says where it was typed: `send` (the
 * conversation the composer posts into), and for a reply `parent` (the thread's root message) and
 * `mention` (the thread's parent channel). Most drafts are therefore placed from what this device has:
 * the Home channel and DM rows, and the task store for a task conversation. Only a conversation those
 * don't know (a task conversation whose task isn't loaded, a channel not in the sidebar, another
 * server's conversation) is asked for with the existing `GET /channels/:id`, three at a time; a 404
 * or 403 ("not here") is remembered, any other failure is asked again later. Drafts that can't be
 * placed on this server stay in storage and are simply not listed.
 *
 * Only the thread composer writes this store, so there are no dialog notes (forward, artifact share,
 * attachment comments) to leave out: they never reach it on mobile.
 */

/** Where a draft was typed, on the current server. */
internal sealed interface RaftDraftPlace {
    /** A channel or a DM: opens there. */
    data class Conversation(val channelId: String, val directMessage: Boolean) : RaftDraftPlace

    /** A reply thread: opens on its parent channel's thread ([threadChannelId] null before the thread exists). */
    data class Thread(
        val parentChannelId: String,
        val parentMessageId: String,
        val threadChannelId: String?,
    ) : RaftDraftPlace

    /** A task's own conversation (task v2). [parentChannelId] / [taskId] are null while unknown. */
    data class Task(
        val conversationChannelId: String,
        val parentChannelId: String?,
        val taskId: String?,
    ) : RaftDraftPlace

    /** Pending server review draft(s) on a visible Artifact (`GET /api/artifacts/review-drafts`, slock#18510/#18514). */
    data class Artifact(
        val artifactId: String,
        val title: String,
        val draftCount: Int,
        val hasImagesOnly: Boolean = false,
    ) : RaftDraftPlace
}

/** `drafts_item_opened.place` (web `trackDraftsItemOpened`): only the kind of place goes out. */
internal fun RaftDraftPlace.productEventPlace(): RaftDraftPlaceKind =
    when (this) {
        is RaftDraftPlace.Conversation -> if (directMessage) RaftDraftPlaceKind.Dm else RaftDraftPlaceKind.Channel
        is RaftDraftPlace.Thread -> RaftDraftPlaceKind.Thread
        is RaftDraftPlace.Task -> RaftDraftPlaceKind.Task
        is RaftDraftPlace.Artifact -> RaftDraftPlaceKind.Artifact
    }

/** What this device knows about the current server's conversations (Home rows and loaded tasks). */
@Immutable
internal data class RaftDraftDirectory(
    val serverId: String,
    val channels: Map<String, HomeChannelRow> = emptyMap(),
    val directMessages: Map<String, HomeDirectMessageRow> = emptyMap(),
    /** The Home sidebar's glyph per channel id ([activityChannelSymbolsByChannelId]). */
    val channelSymbols: Map<String, String> = emptyMap(),
    val tasks: List<TaskSummary> = emptyList(),
    val serverPublicPageLive: Boolean = false,
) {
    private val channelsByJointChannelId: Map<String, HomeChannelRow> =
        channels.values
            .mapNotNull { row ->
                row.jointChannelId?.trim()?.takeIf { it.isNotBlank() }?.let { jointId -> jointId to row }
            }
            .toMap()

    fun conversationRow(channelId: String?): HomeConversationRow? =
        channelId?.let { id -> directMessages[id] ?: channels[id] }

    fun jointChannelRow(jointChannelId: String?): HomeChannelRow? =
        jointChannelId?.trim()?.takeIf { it.isNotBlank() }?.let(channelsByJointChannelId::get)

    fun taskForConversation(conversationChannelId: String): TaskSummary? =
        tasks.firstOrNull { it.conversationChannelId?.value == conversationChannelId }

    fun task(taskId: String?, conversationChannelId: String): TaskSummary? =
        taskId?.let { id -> tasks.firstOrNull { it.id.value == id } } ?: taskForConversation(conversationChannelId)

    companion object {
        fun from(
            serverId: String,
            snapshot: HomeSnapshot?,
            tasks: List<TaskSummary>,
        ): RaftDraftDirectory {
            val home = snapshot?.takeIf { it.server.id.value == serverId }
            return RaftDraftDirectory(
                serverId = serverId,
                channels = home?.channels.orEmpty().associateBy { it.channelId.value },
                directMessages = home?.directMessages.orEmpty().associateBy { it.channelId.value },
                channelSymbols = home?.activityChannelSymbolsByChannelId().orEmpty(),
                tasks = tasks,
                serverPublicPageLive = home?.server?.publicPageLive == true,
            )
        }
    }
}

internal sealed interface RaftDraftPlaceResolution {
    data class Placed(val place: RaftDraftPlace) : RaftDraftPlaceResolution

    /** Not a conversation of this server (or no longer readable): left out of the list. */
    data object NotHere : RaftDraftPlaceResolution

    /** Only the server can say: ask `GET /channels/[channelId]`. */
    data class NeedsLookup(val channelId: String) : RaftDraftPlaceResolution
}

private val RaftDraftTopLevelChannelTypes = setOf("channel", "private", "joint")

/**
 * Places [this] draft on the directory's server. [lookups] holds the answers of `GET /channels/:id`
 * for this server: a value is the channel, a null value is "not here" (404/403); no entry is unasked.
 *
 * When [draftServerId] is known and differs from [directory.serverId], non-joint drafts resolve
 * directly to [RaftDraftPlaceResolution.NotHere] with zero network lookups. Joint-channel drafts
 * ([jointChannelId] non-blank) intentionally bypass that short-circuit so participating sibling
 * servers resolve them onto their local projection via [RaftDraftDirectory.jointChannelRow].
 */
internal fun SharedThreadComposerDraftRecord.resolveRaftDraftPlace(
    directory: RaftDraftDirectory,
    lookups: Map<String, RaftDraftChannelPlace?>,
    draftServerId: String? = null,
): RaftDraftPlaceResolution {
    val normalizedDraftServerId = draftServerId?.trim()?.takeIf { it.isNotBlank() }
    if (jointChannelId.isNullOrBlank() && normalizedDraftServerId != null && normalizedDraftServerId != directory.serverId) {
        return RaftDraftPlaceResolution.NotHere
    }
    val parentMessage = parentMessageId?.takeIf { it.isNotBlank() }
    if (parentMessage != null) {
        // A reply: `mention` is the thread's parent channel, `send` its stream (the parent itself
        // before the thread has a reply). A joint channel's reply thread shares one draft across
        // participating servers, so if the draft was saved on a sibling server we place it onto
        // this server's local projection of the same joint channel (with threadChannelId = null so
        // opening resolves this server's local thread projection).
        val parentChannel = mentionChannelId?.takeIf { it.isNotBlank() }
        if (parentChannel != null && directory.conversationRow(parentChannel) != null) {
            return RaftDraftPlaceResolution.Placed(
                RaftDraftPlace.Thread(
                    parentChannelId = parentChannel,
                    parentMessageId = parentMessage,
                    threadChannelId = sendChannelId.takeIf { it.isNotBlank() && it != parentChannel },
                )
            )
        }
        directory.jointChannelRow(jointChannelId)?.let { localJoint ->
            return RaftDraftPlaceResolution.Placed(
                RaftDraftPlace.Thread(
                    parentChannelId = localJoint.channelId.value,
                    parentMessageId = parentMessage,
                    threadChannelId = null,
                )
            )
        }
        if (parentChannel == null) return RaftDraftPlaceResolution.NotHere
        val thread =
            RaftDraftPlace.Thread(
                parentChannelId = parentChannel,
                parentMessageId = parentMessage,
                threadChannelId = sendChannelId.takeIf { it.isNotBlank() && it != parentChannel },
            )
        if (parentChannel !in lookups) return RaftDraftPlaceResolution.NeedsLookup(parentChannel)
        val answer = lookups[parentChannel] ?: return RaftDraftPlaceResolution.NotHere
        return if (answer.type in RaftDraftTopLevelChannelTypes || answer.type == "dm") {
            RaftDraftPlaceResolution.Placed(thread)
        } else {
            RaftDraftPlaceResolution.NotHere
        }
    }
    val conversation = sendChannelId
    directory.directMessages[conversation]?.let {
        return RaftDraftPlaceResolution.Placed(RaftDraftPlace.Conversation(conversation, directMessage = true))
    }
    directory.channels[conversation]?.let {
        return RaftDraftPlaceResolution.Placed(RaftDraftPlace.Conversation(conversation, directMessage = false))
    }
    directory.jointChannelRow(jointChannelId)?.let { localJoint ->
        return RaftDraftPlaceResolution.Placed(
            RaftDraftPlace.Conversation(localJoint.channelId.value, directMessage = false)
        )
    }
    directory.taskForConversation(conversation)?.let { task ->
        return RaftDraftPlaceResolution.Placed(
            RaftDraftPlace.Task(conversation, parentChannelId = task.channelId?.value, taskId = task.id.value)
        )
    }
    if (conversation !in lookups) return RaftDraftPlaceResolution.NeedsLookup(conversation)
    val answer = lookups[conversation] ?: return RaftDraftPlaceResolution.NotHere
    return when {
        answer.type == RaftTaskConversationChannelKind ->
            RaftDraftPlaceResolution.Placed(RaftDraftPlace.Task(conversation, answer.parentChannelId, answer.taskId))
        answer.type == "dm" ->
            RaftDraftPlaceResolution.Placed(RaftDraftPlace.Conversation(conversation, directMessage = true))
        answer.type in RaftDraftTopLevelChannelTypes ->
            RaftDraftPlaceResolution.Placed(RaftDraftPlace.Conversation(conversation, directMessage = false))
        answer.type == "thread" && answer.parentChannelId != null && answer.parentMessageId != null ->
            RaftDraftPlaceResolution.Placed(RaftDraftPlace.Thread(requireNotNull(answer.parentChannelId), requireNotNull(answer.parentMessageId), conversation))
        else -> RaftDraftPlaceResolution.NotHere
    }
}

/** One listed draft or failed-to-send message. */
@Immutable
internal data class RaftDraftEntry(
    val key: String,
    val text: String,
    val editedAtEpochMillis: Long?,
    val place: RaftDraftPlace,
    val isFailedSend: Boolean = false,
    val failedSendLocalId: String? = null,
    val attachmentCount: Int = 0,
    val parentConversationKind: ConversationKind? = null,
)

/** The Drafts list and the conversations still to ask the server about. */
@Immutable
internal data class RaftDraftListing(
    val entries: List<RaftDraftEntry> = emptyList(),
    val lookupChannelIds: Set<String> = emptySet(),
    /**
     * False while the drafts have not been read for the signed-in account yet (cold start before the
     * account binding is known): [entries] is then empty because nothing was read, not because
     * there are no drafts (architecture review B, site 7).
     */
    val recordsKnown: Boolean = true,
    /** True when server-side Artifact review drafts hit the 50-Artifact summary cap (`50+`). */
    val hasMore: Boolean = false,
    /** False while the initial Artifact review-draft summary load for this server is still in-flight. */
    val artifactDraftsSettled: Boolean = true,
) {
    val count: Int
        get() = entries.size

    /**
     * Every draft is placed (no server lookup or initial Artifact summary load outstanding), so
     * [count] is what the page lists: web DraftsPanel's `settled`, when `drafts_page_viewed` goes out.
     */
    val settled: Boolean
        get() = lookupChannelIds.isEmpty() && artifactDraftsSettled

    companion object {
        val Empty = RaftDraftListing()
    }
}

private const val RaftFailedSendEntryKeyPrefix = "failed-send:"
private const val RaftArtifactDraftEntryKeyPrefix = "artifact:"

/**
 * The listed drafts, failed-to-send messages, and server-synced Artifact review drafts: a composer
 * draft whose text is only whitespace (an attachment or an "as task" toggle alone keeps a key) is
 * not one; a failed-to-send message with text or attachments is included; an Artifact review draft
 * summary (including image-only drafts) is included; drafts this server can't place are omitted.
 * Newest first; drafts saved before edit times were kept come last, in key order.
 */
internal fun raftDraftListing(
    drafts: List<SharedThreadComposerDraftListing>,
    directory: RaftDraftDirectory,
    lookups: Map<String, RaftDraftChannelPlace?>,
    failedSends: List<ThreadPendingSendFailedListing> = emptyList(),
    artifactDrafts: ArtifactReviewDraftsState = ArtifactReviewDraftsState.Empty,
): RaftDraftListing {
    val entries = mutableListOf<RaftDraftEntry>()
    val lookupIds = linkedSetOf<String>()
    drafts.forEach { draft ->
        if (draft.text.isBlank()) return@forEach
        when (val resolution = draft.record.resolveRaftDraftPlace(directory, lookups, draftServerId = draft.serverId)) {
            is RaftDraftPlaceResolution.Placed -> {
                val resolvedParentKind =
                    (resolution.place as? RaftDraftPlace.Thread)?.let { thread ->
                        directory.conversationRow(thread.parentChannelId)?.kind
                            ?: lookups[thread.parentChannelId]?.toConversationKindOrNull()
                    }
                entries +=
                    RaftDraftEntry(
                        key = draft.record.key,
                        text = draft.text,
                        editedAtEpochMillis = draft.editedAtEpochMillis,
                        place = resolution.place,
                        parentConversationKind = resolvedParentKind,
                    )
            }
            is RaftDraftPlaceResolution.NeedsLookup -> lookupIds += resolution.channelId
            RaftDraftPlaceResolution.NotHere -> Unit
        }
    }
    failedSends.forEach { failed ->
        if (failed.text.isBlank() && failed.attachmentCount <= 0) return@forEach
        val entryKey = "$RaftFailedSendEntryKeyPrefix${failed.localId}"
        val record =
            SharedThreadComposerDraftRecord(
                key = entryKey,
                sendChannelId = failed.sendChannelId,
                parentMessageId = failed.parentMessageId,
                mentionChannelId = failed.mentionChannelId,
            )
        when (val resolution = record.resolveRaftDraftPlace(directory, lookups, draftServerId = failed.serverId)) {
            is RaftDraftPlaceResolution.Placed -> {
                val resolvedParentKind =
                    (resolution.place as? RaftDraftPlace.Thread)?.let { thread ->
                        failed.parentConversationKind
                            ?: directory.conversationRow(thread.parentChannelId)?.kind
                            ?: lookups[thread.parentChannelId]?.toConversationKindOrNull()
                    }
                entries +=
                    RaftDraftEntry(
                        key = entryKey,
                        text = failed.text,
                        editedAtEpochMillis = failed.createdAtEpochMillis,
                        place = resolution.place,
                        isFailedSend = true,
                        failedSendLocalId = failed.localId,
                        attachmentCount = failed.attachmentCount,
                        parentConversationKind = resolvedParentKind,
                    )
            }
            is RaftDraftPlaceResolution.NeedsLookup -> lookupIds += resolution.channelId
            RaftDraftPlaceResolution.NotHere -> Unit
        }
    }
    artifactDrafts.entries.forEach { summary ->
        val hasImagesOnly = summary.previewText.isBlank() && summary.latestHasImages
        entries +=
            RaftDraftEntry(
                key = "$RaftArtifactDraftEntryKeyPrefix${summary.artifactId}",
                text = summary.previewText,
                editedAtEpochMillis = summary.updatedAtEpochMillis,
                place =
                    RaftDraftPlace.Artifact(
                        artifactId = summary.artifactId,
                        title = summary.title,
                        draftCount = summary.draftCount,
                        hasImagesOnly = hasImagesOnly,
                    ),
            )
    }
    val deduplicated =
        entries
            .sortedWith(RaftDraftEntryOrder)
            .distinctBy { entry ->
                if (entry.isFailedSend) {
                    "failed:${entry.key}"
                } else {
                    entry.place.canonicalDraftListIdentity()
                }
            }
    return RaftDraftListing(
        entries = deduplicated,
        lookupChannelIds = lookupIds,
        hasMore = artifactDrafts.hasMore,
        artifactDraftsSettled = artifactDrafts.settled,
    )
}

private fun RaftDraftChannelPlace.toConversationKindOrNull(): ConversationKind? =
    when (type) {
        "dm" -> ConversationKind.DirectMessage
        "joint" -> ConversationKind.Joint
        "channel", "private" -> ConversationKind.Channel
        RaftTaskConversationChannelKind -> ConversationKind.Task
        else -> null
    }

private fun RaftDraftPlace.canonicalDraftListIdentity(): String =
    when (this) {
        is RaftDraftPlace.Conversation -> "conv:$directMessage:$channelId"
        is RaftDraftPlace.Thread -> "thread:$parentChannelId:$parentMessageId"
        is RaftDraftPlace.Task -> "task:$conversationChannelId"
        is RaftDraftPlace.Artifact -> "artifact:$artifactId"
    }

private val RaftDraftEntryOrder =
    Comparator<RaftDraftEntry> { a, b ->
        val at = a.editedAtEpochMillis
        val bt = b.editedAtEpochMillis
        when {
            at == null && bt == null -> a.key.compareTo(b.key)
            at == null -> 1
            bt == null -> -1
            at != bt -> bt.compareTo(at)
            else -> a.key.compareTo(b.key)
        }
    }

/** A `GET /channels/:id` answer for a draft lookup. */
internal sealed interface RaftDraftLookupResult {
    data class Found(val place: RaftDraftChannelPlace) : RaftDraftLookupResult

    /** 404: not this server's or deleted (channel UUIDs never move servers or resurrect). Persisted. */
    data object NotFound : RaftDraftLookupResult

    /** 403: not readable right now (e.g. removed from a private channel). Remembered in-memory only. */
    data object Forbidden : RaftDraftLookupResult

    /** Offline, 5xx, 429, a body that isn't a channel: asked again later. */
    data object Failed : RaftDraftLookupResult
}

internal suspend fun RaftNetworkClient.fetchRaftDraftChannelPlace(serverId: String, channelId: String): RaftDraftLookupResult {
    val response =
        try {
            request(
                priority = DataRequestPriority.Background,
                path = "channels/$channelId",
                serverIdOverride = ServerId(serverId),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return RaftDraftLookupResult.Failed
        }
    return when {
        response.isSuccessful ->
            parseRaftDraftChannelPlace(response.bodyText)?.let(RaftDraftLookupResult::Found) ?: RaftDraftLookupResult.Failed
        response.code == 404 -> RaftDraftLookupResult.NotFound
        response.code == 403 -> RaftDraftLookupResult.Forbidden
        else -> RaftDraftLookupResult.Failed
    }
}

/** Shared-preference key holding persisted 404 misses for the currently signed-in account. */
internal const val RaftDraftPlaceNotFoundStorageKey: String = "drafts:placeNotFound.v1"

/** Cap persisted 404 misses per `(account, serverId)` scope (most recent kept) so storage stays bounded. */
internal const val RaftDraftPlaceNotFoundMaxPerServer: Int = 256

private const val RaftDraftPlaceNotFoundMaxServers: Int = 64

@Serializable
private data class PersistedDraftPlaceNotFoundDocument(
    val account: String,
    val byServer: Map<String, List<String>> = emptyMap(),
)

private val draftPlaceNotFoundJson = Json { ignoreUnknownKeys = true }

/**
 * The server's answers about draft conversations, per signed-in account and server (a draft's
 * conversation doesn't move, but what one account may read another may not).
 *
 * Confirmed HTTP `404` ([RaftDraftLookupResult.NotFound]) misses are persisted per `(account, serverId)`
 * across cold starts when [store] / [storeProvider] is available, capped at [maxPersistedNotFoundPerServer]
 * most-recent channel ids per server. HTTP `403` ([RaftDraftLookupResult.Forbidden]) misses stay
 * in-memory only so re-invited private channels recover after a restart.
 *
 * Answers live only while their account is bound: [bindAccount] with another account, or none
 * (sign-out), drops both in-memory answers and persisted `404` misses, matching
 * [SharedThreadComposerDraftAccounts]. At most [maxConcurrent] lookups run at once across callers.
 */
internal class RaftDraftPlaceLookups(
    maxConcurrent: Int = 3,
    store: SharedPreferenceStore? = null,
    private val storeProvider: () -> SharedPreferenceStore? = { store },
    private val maxPersistedNotFoundPerServer: Int = RaftDraftPlaceNotFoundMaxPerServer,
) {
    init {
        require(maxPersistedNotFoundPerServer > 0) { "maxPersistedNotFoundPerServer must be positive" }
    }

    /** Whose answers: the draft account's storage token (environment + user) and the server. */
    data class Scope(val account: String, val serverId: String)

    private val lock = SynchronizedObject()
    private val inFlight = mutableSetOf<Pair<Scope, String>>()
    private val semaphore = Semaphore(maxConcurrent)
    private var boundAccount: String? = null
    private val boundAccountFlow = MutableStateFlow<String?>(null)
    /** Persisted 404 misses for [boundAccount], per serverId, oldest first. Guarded by [lock]. */
    private val persistedNotFoundByServer = LinkedHashMap<String, LinkedHashSet<String>>()
    private val answers = MutableStateFlow<Map<Scope, Map<String, RaftDraftChannelPlace?>>>(emptyMap())

    /** (account, server) -> channelId -> answer (null: not here). Only the bound account's are kept. */
    val state: StateFlow<Map<Scope, Map<String, RaftDraftChannelPlace?>>> = answers.asStateFlow()

    /** The currently bound account storage token, or null while unbound / signed out. */
    val boundAccountState: StateFlow<String?> = boundAccountFlow.asStateFlow()

    /** The bound account's scope on [serverId]; null while no account is bound (nothing is asked). */
    fun scope(serverId: String): Scope? = synchronized(lock) { boundAccount }?.let { Scope(it, serverId) }

    /**
     * The signed-in account is now [account] (null: signed out).
     * - First binding in a process hydrates persisted 404 misses belonging to [account] (and wipes
     *   stale misses from any different prior account).
     * - Switching accounts or signing out clears both in-memory answers and persisted 404 misses.
     */
    fun bindAccount(account: String?) {
        val normalized = account?.trim()?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            val previous = boundAccount
            if (normalized == null) {
                boundAccount = null
                inFlight.clear()
                persistedNotFoundByServer.clear()
                answers.value = emptyMap()
                boundAccountFlow.value = null
                clearPersistedNotFoundLocked()
                return
            }
            if (normalized == previous) return
            boundAccount = normalized
            inFlight.clear()
            persistedNotFoundByServer.clear()
            if (previous != null) {
                clearPersistedNotFoundLocked()
                answers.value = emptyMap()
                boundAccountFlow.value = normalized
                return
            }
            val restored = loadPersistedNotFoundLocked(normalized)
            persistedNotFoundByServer.putAll(restored)
            answers.value =
                restored.entries
                    .filter { (_, ids) -> ids.isNotEmpty() }
                    .associate { (serverId, ids) ->
                        Scope(normalized, serverId) to ids.associateWith { null }
                    }
            boundAccountFlow.value = normalized
        }
    }

    /**
     * Asks for each of [channelIds] not answered or in flight yet for the bound account on [serverId].
     * Returns true when every asked id was answered (found or not here); false when one failed and
     * should be asked again later. An answer that arrives after the account changed is dropped.
     */
    suspend fun ensure(
        serverId: String,
        channelIds: Collection<String>,
        fetch: suspend (serverId: String, channelId: String) -> RaftDraftLookupResult,
    ): Boolean {
        val scope = scope(serverId) ?: return true
        val toAsk =
            synchronized(lock) {
                val known = answers.value[scope].orEmpty()
                channelIds
                    .filter { id -> id !in known && (scope to id) !in inFlight }
                    .distinct()
                    .also { ids -> ids.forEach { id -> inFlight += scope to id } }
            }
        if (toAsk.isEmpty()) return true
        val results =
            try {
                coroutineScope {
                    toAsk.map { id ->
                        async {
                            val result = semaphore.withPermit { fetch(serverId, id) }
                            val answer =
                                when (result) {
                                    is RaftDraftLookupResult.Found -> result.place
                                    RaftDraftLookupResult.NotFound,
                                    RaftDraftLookupResult.Forbidden -> null
                                    RaftDraftLookupResult.Failed -> return@async false
                                }
                            synchronized(lock) {
                                if (boundAccount == scope.account) {
                                    answers.update { all -> all + (scope to (all[scope].orEmpty() + (id to answer))) }
                                    if (result is RaftDraftLookupResult.NotFound) {
                                        recordPersistedNotFoundLocked(scope.account, scope.serverId, id)
                                    }
                                }
                            }
                            true
                        }
                    }.awaitAll()
                }
            } finally {
                synchronized(lock) { toAsk.forEach { id -> inFlight -= scope to id } }
            }
        return results.all { it }
    }

    private fun loadPersistedNotFoundLocked(expectedAccount: String): LinkedHashMap<String, LinkedHashSet<String>> {
        val prefs = runCatching(storeProvider).getOrNull() ?: return LinkedHashMap()
        val raw = runCatching { prefs.getString(RaftDraftPlaceNotFoundStorageKey) }.getOrNull() ?: return LinkedHashMap()
        if (raw.isBlank()) return LinkedHashMap()
        val decoded =
            runCatching {
                draftPlaceNotFoundJson.decodeFromString(PersistedDraftPlaceNotFoundDocument.serializer(), raw)
            }.getOrNull()
        if (decoded == null || decoded.account != expectedAccount) {
            clearPersistedNotFoundLocked()
            return LinkedHashMap()
        }
        val restored = LinkedHashMap<String, LinkedHashSet<String>>()
        decoded.byServer.entries.forEach { (rawServerId, rawIds) ->
            val serverId = rawServerId.trim().takeIf { it.isNotBlank() } ?: return@forEach
            val ids =
                rawIds
                    .asSequence()
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .distinct()
                    .toList()
                    .takeLast(maxPersistedNotFoundPerServer)
            if (ids.isNotEmpty()) {
                restored[serverId] = LinkedHashSet(ids)
            }
        }
        while (restored.size > RaftDraftPlaceNotFoundMaxServers) {
            val oldestServer = restored.keys.firstOrNull() ?: break
            restored.remove(oldestServer)
        }
        return restored
    }

    private fun recordPersistedNotFoundLocked(account: String, serverId: String, channelId: String) {
        val normalizedServer = serverId.trim().takeIf { it.isNotBlank() } ?: return
        val normalizedChannel = channelId.trim().takeIf { it.isNotBlank() } ?: return
        val ids = persistedNotFoundByServer.remove(normalizedServer) ?: LinkedHashSet()
        ids.remove(normalizedChannel)
        ids.add(normalizedChannel)
        while (ids.size > maxPersistedNotFoundPerServer) {
            val oldest = ids.firstOrNull() ?: break
            ids.remove(oldest)
        }
        persistedNotFoundByServer[normalizedServer] = ids
        while (persistedNotFoundByServer.size > RaftDraftPlaceNotFoundMaxServers) {
            val oldestServer = persistedNotFoundByServer.keys.firstOrNull() ?: break
            persistedNotFoundByServer.remove(oldestServer)
        }
        savePersistedNotFoundLocked(account)
    }

    private fun savePersistedNotFoundLocked(account: String) {
        val prefs = runCatching(storeProvider).getOrNull() ?: return
        val encoded =
            if (persistedNotFoundByServer.isEmpty()) {
                null
            } else {
                val doc =
                    PersistedDraftPlaceNotFoundDocument(
                        account = account,
                        byServer = persistedNotFoundByServer.mapValues { (_, ids) -> ids.toList() },
                    )
                draftPlaceNotFoundJson.encodeToString(PersistedDraftPlaceNotFoundDocument.serializer(), doc)
            }
        runCatching { prefs.putString(RaftDraftPlaceNotFoundStorageKey, encoded) }
    }

    private fun clearPersistedNotFoundLocked() {
        val prefs = runCatching(storeProvider).getOrNull() ?: return
        runCatching { prefs.putString(RaftDraftPlaceNotFoundStorageKey, null) }
    }
}

/** What the Drafts row and page read beyond the draft store; present only while `drafts_section_v0` is on. */
internal class RaftDraftsSource(
    val networkClient: RaftNetworkClient?,
    val tasksDataStore: SharedTasksDataStore?,
    val failedSendsSource: RaftFailedSendsSource? = null,
    val artifactReviewDraftsStore: SharedArtifactReviewDraftsStore? = null,
    val serverFeatureFlags: SharedServerFeatureFlags? = null,
)

internal fun initialRaftDraftDirectoryTasks(
    tasksDataStore: SharedTasksDataStore?,
    serverId: String,
): List<TaskSummary> =
    tasksDataStore?.projection(serverId, SharedTasksScope.Server)?.tasks.orEmpty()

/**
 * The current server's [RaftDraftDirectory] from its Home [snapshot] and loaded tasks; null while
 * Drafts is off ([source] null) or Home has not loaded this server yet.
 */
@Composable
internal fun rememberRaftDraftDirectory(source: RaftDraftsSource?, snapshot: HomeSnapshot?): RaftDraftDirectory? {
    val serverId = snapshot?.server?.id?.value?.takeIf { it.isNotBlank() }
    if (source == null || serverId == null) return null
    val tasks =
        key(source.tasksDataStore, serverId) {
            val tasksFlow =
                remember(source.tasksDataStore, serverId) {
                    source.tasksDataStore?.projectionFlow(serverId, SharedTasksScope.Server)?.map { it.tasks }
                        ?: flowOf(emptyList())
                }
            val initialTasks =
                remember(source.tasksDataStore, serverId) {
                    initialRaftDraftDirectoryTasks(source.tasksDataStore, serverId)
                }
            tasksFlow.collectAsState(initialTasks).value
        }
    return remember(serverId, snapshot, tasks) { RaftDraftDirectory.from(serverId, snapshot, tasks) }
}

/** The app's one lookup cache (Home's count and the Drafts list read the same answers). */
internal val SharedRaftDraftPlaceLookups =
    RaftDraftPlaceLookups(
        storeProvider = { runCatching { raftSharedPreferenceStore() }.getOrNull() },
    )

internal const val RaftDraftLookupRetryMillis = 30_000L

private val EmptyArtifactReviewDraftsStatesFlow:
    StateFlow<Map<SharedArtifactReviewDraftsStore.Scope, ArtifactReviewDraftsState>> =
    MutableStateFlow(emptyMap())

/**
 * The current server's draft listing (composer drafts + durably failed sends), kept up to date with
 * the draft store, pending-send journal, Home and the task store, asking the server (three at a
 * time) for what only it can place, once Home has loaded ([directory] built from a Home snapshot:
 * before that every channel draft would look unknown and cost a request).
 */
@Composable
internal fun rememberRaftDraftListing(
    directory: RaftDraftDirectory?,
    draftPersistSlice: SharedThreadComposerDraftPersistSlice?,
    networkClient: RaftNetworkClient?,
    /** Re-read the stored texts (they change without the set of keys changing). */
    refreshTick: Int = 0,
    lookups: RaftDraftPlaceLookups = SharedRaftDraftPlaceLookups,
    failedSendsSource: RaftFailedSendsSource? = null,
    artifactReviewDraftsStore: SharedArtifactReviewDraftsStore? = null,
    /** Whether `workspace_artifacts_v0` is loaded and enabled for [directory]'s server. */
    artifactsEnabled: Boolean = false,
    /** Signed-in user ID for scoping server-synced Artifact review drafts. */
    accountId: String? = null,
    /** True on the Drafts page itself: forces a fresh `GET /api/artifacts/review-drafts` on mount / return. */
    refreshArtifactDraftsOnMount: Boolean = false,
    /** False when the hosting surface (e.g. Home tab) is covered/inactive so no background refresh fires. */
    artifactRefreshActive: Boolean = true,
): RaftDraftListing {
    if (directory == null || draftPersistSlice == null) return RaftDraftListing.Empty
    val records by draftPersistSlice.activeDraftRecordsState.collectAsState()
    val recordsKnown by draftPersistSlice.activeDraftRecordsKnown.collectAsState()
    val drafts = remember(draftPersistSlice, records, refreshTick) { draftPersistSlice.draftListings() }
    val failedSendsFlow =
        remember(failedSendsSource, directory.serverId, refreshTick) {
            failedSendsSource?.observe(directory.serverId) ?: flowOf(emptyList())
        }
    val initialFailedSends =
        remember(failedSendsSource, directory.serverId, refreshTick) {
            failedSendsSource?.current(directory.serverId).orEmpty()
        }
    val failedSends by failedSendsFlow.collectAsState(initialFailedSends)
    val allAnswers by lookups.state.collectAsState()
    val boundAccount by lookups.boundAccountState.collectAsState()
    val serverAnswers =
        boundAccount?.let { account -> allAnswers[RaftDraftPlaceLookups.Scope(account, directory.serverId)] }.orEmpty()
    val artifactAccountId = accountId?.trim()?.takeIf { it.isNotEmpty() }
    val allArtifactDrafts by (artifactReviewDraftsStore?.states ?: EmptyArtifactReviewDraftsStatesFlow).collectAsState()
    val artifactDrafts =
        if (artifactsEnabled && artifactReviewDraftsStore != null && artifactAccountId != null) {
            allArtifactDrafts[SharedArtifactReviewDraftsStore.Scope(artifactAccountId, directory.serverId)]
                ?: ArtifactReviewDraftsState.Unsettled
        } else {
            ArtifactReviewDraftsState.Empty
        }
    if (artifactsEnabled && artifactReviewDraftsStore != null && artifactAccountId != null && artifactRefreshActive) {
        LaunchedEffect(
            artifactReviewDraftsStore,
            artifactAccountId,
            directory.serverId,
            refreshTick,
            refreshArtifactDraftsOnMount,
        ) {
            artifactReviewDraftsStore.refresh(
                accountId = artifactAccountId,
                serverId = directory.serverId,
                force = refreshArtifactDraftsOnMount,
                minAgeMillis = if (refreshArtifactDraftsOnMount) null else ARTIFACT_REVIEW_DRAFTS_FOCUS_REFRESH_MS,
                priority = if (refreshArtifactDraftsOnMount) DataRequestPriority.Visible else DataRequestPriority.Background,
            )
        }
    }
    val listing =
        remember(drafts, failedSends, artifactDrafts, directory, serverAnswers, recordsKnown) {
            raftDraftListing(drafts, directory, serverAnswers, failedSends, artifactDrafts).copy(recordsKnown = recordsKnown)
        }
    if (networkClient != null && boundAccount != null) {
        LaunchedEffect(boundAccount, directory.serverId, listing.lookupChannelIds, networkClient) {
            val ids = listing.lookupChannelIds
            if (ids.isEmpty()) return@LaunchedEffect
            while (!lookups.ensure(directory.serverId, ids) { serverId, id -> networkClient.fetchRaftDraftChannelPlace(serverId, id) }) {
                delay(RaftDraftLookupRetryMillis)
            }
        }
    }
    return listing
}

// ---------------------------------------------------------------------------------------------
// Opening
// ---------------------------------------------------------------------------------------------

/**
 * Where tapping a draft goes: a channel / DM opens there, a thread on its parent channel's thread, a
 * task its own conversation. Channels and threads go through the shared resolver (the directory may
 * know the conversation better); null while a parent can't be resolved yet.
 */
internal fun RaftDraftEntry.toHomeMessageOpenRequest(
    serverId: String,
    directory: RaftDraftDirectory,
    conversationDirectory: SharedConversationDirectoryState,
): HomeMessageOpenRequest? {
    val targetAnchorMessageId =
        failedSendLocalId?.trim()?.takeIf { it.isNotBlank() }
            ?: key.takeIf { isFailedSend && it.startsWith(RaftFailedSendEntryKeyPrefix) }
                ?.removePrefix(RaftFailedSendEntryKeyPrefix)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
    return when (val place = place) {
        is RaftDraftPlace.Task ->
            HomeMessageOpenRequest(
                conversationIdentity = taskConversationLaunchIdentity(ChannelId(place.conversationChannelId)),
                anchorMessageId = targetAnchorMessageId,
            )
        is RaftDraftPlace.Conversation ->
            directory.conversationRow(place.channelId)
                ?.let { row -> HomeMessageOpenRequest(row.toThreadLaunchConversationIdentity(), anchorMessageId = targetAnchorMessageId) }
                ?: resolveRaftDraftOpenRequest(
                    serverId,
                    ConversationOpenSourceMessageIdentity(
                        source = ConversationOpenSource.Draft,
                        messageId = targetAnchorMessageId,
                        channelId = place.channelId,
                        conversationKind = if (place.directMessage) ConversationKind.DirectMessage else ConversationKind.Channel,
                    ),
                    conversationDirectory,
                )
        is RaftDraftPlace.Thread -> {
            val parentRow = directory.conversationRow(place.parentChannelId)
            resolveRaftDraftOpenRequest(
                serverId,
                ConversationOpenSourceMessageIdentity(
                    source = ConversationOpenSource.Draft,
                    messageId = targetAnchorMessageId,
                    channelId = null,
                    threadChannelId = place.threadChannelId,
                    parentChannelId = place.parentChannelId,
                    parentMessageId = place.parentMessageId,
                    conversationKind = ConversationKind.Thread,
                    parentConversationKind = parentRow?.kind ?: parentConversationKind,
                    jointChannelId = parentRow?.jointChannelId,
                ),
                conversationDirectory,
            )
        }
        // Artifact drafts open in the Artifact viewer with comments expanded, not as a conversation thread.
        is RaftDraftPlace.Artifact -> null
    }
}

private fun resolveRaftDraftOpenRequest(
    serverId: String,
    identity: ConversationOpenSourceMessageIdentity,
    conversationDirectory: SharedConversationDirectoryState,
): HomeMessageOpenRequest? =
    (resolveOpenRequest(serverId, identity, conversationDirectory) as? ConversationOpenResolution.Resolved)?.request

// ---------------------------------------------------------------------------------------------
// Rows
// ---------------------------------------------------------------------------------------------

internal enum class RaftDraftCanonicalOverlayKind {
    Channel,
    Thread,
    Task,
}

@Immutable
internal data class RaftDraftCanonicalChannelOverlay(
    val serverId: String,
    val channelId: String,
    val serverPublicPageLive: Boolean,
    val kind: RaftDraftCanonicalOverlayKind,
    val taskNumber: Int? = null,
    val fallbackParentKind: ConversationKind? = null,
)

/** What a draft row shows. Strings are resolved by the caller ([RaftDraftRowLabels]). */
@Immutable
internal data class RaftDraftRowModel(
    val key: String,
    val leading: ActivityConversationRowModel,
    val leadingLabel: String,
    val title: String,
    /** A task's `#channel:#7 ·` before the text. */
    val prefix: String?,
    /** The draft's first non-blank line, a quote reply's own words first. */
    val preview: String,
    /** ISO-8601, for the relative time; null for a draft without an edit time. */
    val editedAt: String?,
    /** True when this row represents a durably failed local message send rather than an unsent composer draft. */
    val isFailedSend: Boolean = false,
    /** True when this row can be removed directly from the Drafts list (failed sends and local composer drafts). */
    val canDelete: Boolean = false,
    /** Optional non-DM channel overlay target subscribed narrowly in [RaftDraftRow]. */
    val canonicalOverlay: RaftDraftCanonicalChannelOverlay? = null,
)

/** The localized words a draft row needs. */
@Immutable
internal data class RaftDraftRowLabels(
    val threadIn: (String) -> String,
    val taskUntitled: String,
    val unknownConversation: String,
    val prefix: (String) -> String,
    val attachments: (Int) -> String = { count -> if (count == 1) "1 attachment" else "$count attachments" },
    val untitledArtifact: String = "Untitled Artifact",
    val artifactPendingCount: (Int) -> String = { count -> if (count == 1) "1 draft" else "$count drafts" },
    val artifactImageOnly: String = "Image",
)

private fun HomeConversationRow.raftDraftDmPeer(): ActivityConversationDmPeer =
    ActivityConversationDmPeer(
        peerId = presenceMemberId?.value?.takeIf { it.isNotBlank() },
        peerIsAgent = directMessagePeerType.equals("agent", ignoreCase = true),
        avatarWireValue = directMessagePeerAvatarWireValue,
        displayName = name.takeIf { it.isNotBlank() },
        activityMuted = false,
    )

/** `#name` for a channel, the person for a DM (web DraftsPanel `channelRef`). */
private fun HomeConversationRow?.raftDraftChannelRef(fallback: String): String =
    when {
        this == null -> fallback
        kind == ConversationKind.DirectMessage -> name
        else -> "#${name.trimStart('#')}"
    }

internal fun RaftDraftEntry.toRaftDraftRowModel(directory: RaftDraftDirectory, labels: RaftDraftRowLabels): RaftDraftRowModel {
    // web DraftsPanel (botiverse/slock #16158): a quote reply's draft reads its own words, or the
    // quote's words while nothing is typed after it, never `>` or its `msg=` line.
    val rawPreview = extractQuoteReplyPreviewText(text).lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
    val preview = rawPreview.ifEmpty { if (attachmentCount > 0) labels.attachments(attachmentCount) else "" }
    val editedAt = editedAtEpochMillis?.let { Instant.fromEpochMilliseconds(it).toString() }
    val canDelete = isFailedSend || place !is RaftDraftPlace.Artifact
    fun leading(
        kind: ActivityConversationLeadingKind,
        dmPeer: ActivityConversationDmPeer?,
        channelSymbol: String,
        threadInDirectMessage: Boolean = false,
        taskConversation: Boolean = false,
        lounge: ActivityConversationLounge? = null,
        objectIcon: RaftLucideIconName? = null,
    ) = ActivityConversationRowModel(
        leadingKind = kind,
        dmPeer = dmPeer,
        title = null,
        threadChannelLabel = null,
        threadInDirectMessage = threadInDirectMessage,
        channelSymbol = channelSymbol,
        sender = null,
        preview = null,
        muted = false,
        strong = false,
        showMentionMarker = false,
        unreadCount = 0,
        showUnreadCount = false,
        hasDraft = true,
        taskNumber = null,
        taskStatus = null,
        taskConversation = taskConversation,
        lounge = lounge,
        objectIcon = objectIcon,
    )
    // Agent Lounge v0: a draft in a Lounge (or a thread in one) names the Lounge; no list holds it.
    fun loungeOf(channelId: String?): ActivityConversationLounge? =
        RaftAgentLounges.loungeAnyServer(channelId)?.let { ActivityConversationLounge(it.agentId, it.displayAgentName.orEmpty()) }
    return when (val place = place) {
        is RaftDraftPlace.Conversation -> {
            val row = directory.conversationRow(place.channelId)
            val lounge = if (row == null && !place.directMessage) loungeOf(place.channelId) else null
            val name =
                lounge?.let { agentLoungeTitleNow(it.agentName) }
                    ?: row?.name?.trimStart('#')?.takeIf { it.isNotBlank() }
                    ?: labels.unknownConversation
            RaftDraftRowModel(
                key = key,
                leading =
                    if (place.directMessage) {
                        leading(ActivityConversationLeadingKind.DirectMessage, row?.raftDraftDmPeer(), "#")
                    } else {
                        leading(ActivityConversationLeadingKind.Channel, null, directory.channelSymbols[place.channelId] ?: "#", lounge = lounge)
                    },
                leadingLabel = name,
                title = name,
                prefix = null,
                preview = preview,
                editedAt = editedAt,
                isFailedSend = isFailedSend,
                canDelete = canDelete,
                canonicalOverlay =
                    if (!place.directMessage && lounge == null && !isAgentLoungeSlug(row?.name)) {
                        RaftDraftCanonicalChannelOverlay(
                            serverId = directory.serverId,
                            channelId = place.channelId,
                            serverPublicPageLive = directory.serverPublicPageLive,
                            kind = RaftDraftCanonicalOverlayKind.Channel,
                        )
                    } else {
                        null
                    },
            )
        }
        is RaftDraftPlace.Thread -> {
            val parent = directory.conversationRow(place.parentChannelId)
            val inDm = parent?.kind == ConversationKind.DirectMessage
            val parentLounge = if (parent == null) loungeOf(place.parentChannelId) else null
            RaftDraftRowModel(
                key = key,
                leading =
                    leading(
                        ActivityConversationLeadingKind.Thread,
                        parent?.takeIf { inDm }?.raftDraftDmPeer(),
                        directory.channelSymbols[place.parentChannelId] ?: "#",
                        threadInDirectMessage = inDm,
                        lounge = parentLounge,
                    ),
                leadingLabel = parentLounge?.agentName ?: parent?.name.orEmpty(),
                title =
                    labels.threadIn(
                        parentLounge?.let { agentLoungeTitleNow(it.agentName) }
                            ?: parent.raftDraftChannelRef(labels.unknownConversation)
                    ),
                prefix = null,
                preview = preview,
                editedAt = editedAt,
                isFailedSend = isFailedSend,
                canDelete = canDelete,
                canonicalOverlay =
                    if (!inDm && parentLounge == null && !isAgentLoungeSlug(parent?.name)) {
                        RaftDraftCanonicalChannelOverlay(
                            serverId = directory.serverId,
                            channelId = place.parentChannelId,
                            serverPublicPageLive = directory.serverPublicPageLive,
                            kind = RaftDraftCanonicalOverlayKind.Thread,
                        )
                    } else {
                        null
                    },
            )
        }
        is RaftDraftPlace.Task -> {
            val task = directory.task(place.taskId, place.conversationChannelId)
            val parentId = place.parentChannelId ?: task?.channelId?.value
            val parent = directory.conversationRow(parentId)
            val inDm = parent?.kind == ConversationKind.DirectMessage || task?.channelType.equals("dm", ignoreCase = true)
            val taskNumber = task?.taskNumber
            val ref =
                if (taskNumber != null) {
                    formatTaskConversationRef(taskNumber, parent?.name ?: task.channelName, parent?.kind)
                } else {
                    parent?.let { it.raftDraftChannelRef(labels.unknownConversation) }
                }
            RaftDraftRowModel(
                key = key,
                leading =
                    leading(
                        ActivityConversationLeadingKind.Thread,
                        parent?.takeIf { inDm }?.raftDraftDmPeer(),
                        parentId?.let(directory.channelSymbols::get) ?: "#",
                        threadInDirectMessage = inDm,
                        taskConversation = true,
                    ),
                leadingLabel = parent?.name.orEmpty(),
                title = task?.title?.takeIf { it.isNotBlank() } ?: labels.taskUntitled,
                prefix = ref?.let(labels.prefix),
                preview = preview,
                editedAt = editedAt,
                isFailedSend = isFailedSend,
                canDelete = canDelete,
                canonicalOverlay =
                    if (!inDm && !parentId.isNullOrBlank() && !isAgentLoungeSlug(parent?.name ?: task?.channelName)) {
                        RaftDraftCanonicalChannelOverlay(
                            serverId = directory.serverId,
                            channelId = parentId,
                            serverPublicPageLive = directory.serverPublicPageLive,
                            kind = RaftDraftCanonicalOverlayKind.Task,
                            taskNumber = taskNumber,
                            fallbackParentKind = parent?.kind,
                        )
                    } else {
                        null
                    },
            )
        }
        is RaftDraftPlace.Artifact -> {
            val title = place.title.trim().ifEmpty { labels.untitledArtifact }
            val artifactPreview =
                rawPreview.ifEmpty {
                    if (place.hasImagesOnly) labels.artifactImageOnly else ""
                }
            RaftDraftRowModel(
                key = key,
                leading =
                    leading(
                        ActivityConversationLeadingKind.Object,
                        dmPeer = null,
                        channelSymbol = "#",
                        objectIcon = RaftLucideIconName.Artifact,
                    ),
                leadingLabel = title,
                title = title,
                prefix = if (place.draftCount > 1) labels.prefix(labels.artifactPendingCount(place.draftCount)) else null,
                preview = artifactPreview,
                editedAt = editedAt,
                isFailedSend = false,
                canDelete = canDelete,
            )
        }
    }
}

@Composable
internal fun rememberRaftDraftRowLabels(): RaftDraftRowLabels {
    val threadIn = stringResource(Res.string.drafts_row_thread_in, RaftDraftLabelSlot)
    val taskUntitled = stringResource(Res.string.drafts_row_task_untitled)
    val unknown = stringResource(Res.string.drafts_row_unknown_conversation)
    val prefix = stringResource(Res.string.activity_list_thread_channel, RaftDraftLabelSlot)
    val attachmentsOne = stringResource(Res.string.thread_inline_reply_attachments_one)
    val attachmentsMany = stringResource(Res.string.thread_inline_reply_attachments_many, 0)
    val untitledArtifact = stringResource(Res.string.artifacts_activity_untitled)
    val artifactPendingCount = stringResource(Res.string.drafts_row_artifact_pending_count, 0)
    val artifactImageOnly = stringResource(Res.string.drafts_row_artifact_image)
    return remember(
        threadIn,
        taskUntitled,
        unknown,
        prefix,
        attachmentsOne,
        attachmentsMany,
        untitledArtifact,
        artifactPendingCount,
        artifactImageOnly,
    ) {
        RaftDraftRowLabels(
            threadIn = { name -> threadIn.replace(RaftDraftLabelSlot, name) },
            taskUntitled = taskUntitled,
            unknownConversation = unknown,
            prefix = { ref -> prefix.replace(RaftDraftLabelSlot, ref) },
            attachments = { count ->
                if (count <= 1) attachmentsOne else attachmentsMany.replace("0", count.toString())
            },
            untitledArtifact = untitledArtifact,
            artifactPendingCount = { count -> artifactPendingCount.replace("0", count.toString()) },
            artifactImageOnly = artifactImageOnly,
        )
    }
}

/** Stands in for a format argument so a label can be filled outside composition. */
private const val RaftDraftLabelSlot = "\uE000"

private const val RaftDraftMarkInlineId = "draft-row-mark"

/** web DraftsPanel's pencil: 14px in the hint colour, before the text's first line. */
private val RaftDraftMarkSize = 14.dp

/** `before:left-16`: the hairline starts where the text column starts, as on Activity rows. */
private val RaftDraftDividerStart = 64.dp

/**
 * A draft drawn as an Activity row (web DraftsPanel `DraftItem`, raft-ui InboxItem compact): the same
 * conversation tile, the conversation as the title with the edit time at its end, and under it a
 * pencil, a task's `#channel:#7 ·`, then the draft's first line. A draft has nothing to mark done,
 * read or unfollow, so the row has no swipe or menu.
 */
@Composable
private fun rememberDraftRowChannelOverlay(
    model: RaftDraftRowModel,
): RaftDraftRowModel {
    val overlay = model.canonicalOverlay ?: return model
    val source = LocalChannelEntityStore.current
    val resolvedPair =
        remember(source, overlay.serverId, overlay.channelId) {
            derivedStateOf {
                val entity = source.readEntity(overlay.serverId, overlay.channelId)
                val pending = if (entity == null) source.readPendingPatch(overlay.serverId, overlay.channelId) else null
                if (entity == null && pending == null) null else (entity to pending)
            }
        }.value ?: return model
    val entity = resolvedPair.first
    val pending = resolvedPair.second
    if (entity?.loungeAgentId != null) return model
    val resolvedName = (entity?.name ?: pending?.name)?.takeIf { it.isNotBlank() && !isAgentLoungeSlug(it) }
    val resolvedKind =
        entity?.conversationKind
            ?: when (pending?.channelType) {
                "joint" -> ConversationKind.Joint
                "channel", "private" -> ConversationKind.Channel
                else -> overlay.fallbackParentKind
            }
    val resolvedSymbol =
        when {
            entity != null -> entity.raftChannelKindGlyph(overlay.serverPublicPageLive).symbol
            pending?.channelType != null ->
                raftChannelKindGlyph(
                    channelType = pending.channelType,
                    onPublicPage =
                        build.raft.app.components.channelOnPublicPage(
                            serverPublicPageLive = overlay.serverPublicPageLive,
                            channelKind = pending.channelType,
                            guestVisible = pending.expectedVisitorVisibleFor(resolvedName.orEmpty()) ?: false,
                            archived = pending.archived ?: false,
                        ),
                ).symbol
            else -> model.leading.channelSymbol
        }
    val nextLeading =
        if (resolvedSymbol != model.leading.channelSymbol) {
            model.leading.copy(channelSymbol = resolvedSymbol)
        } else {
            model.leading
        }
    val nextLeadingLabel = resolvedName ?: model.leadingLabel
    return when (overlay.kind) {
        RaftDraftCanonicalOverlayKind.Channel ->
            model.copy(
                leading = nextLeading,
                leadingLabel = nextLeadingLabel,
                title = resolvedName ?: model.title,
            )
        RaftDraftCanonicalOverlayKind.Thread -> {
            val nextTitle =
                if (resolvedName != null) {
                    stringResource(Res.string.drafts_row_thread_in, "#$resolvedName")
                } else {
                    model.title
                }
            model.copy(
                leading = nextLeading,
                leadingLabel = nextLeadingLabel,
                title = nextTitle,
            )
        }
        RaftDraftCanonicalOverlayKind.Task -> {
            val nextPrefix =
                if (resolvedName != null) {
                    val ref =
                        overlay.taskNumber?.let { number ->
                            formatTaskConversationRef(number, resolvedName, resolvedKind)
                        } ?: "#$resolvedName"
                    stringResource(Res.string.activity_list_thread_channel, ref)
                } else {
                    model.prefix
                }
            model.copy(
                leading = nextLeading,
                leadingLabel = nextLeadingLabel,
                prefix = nextPrefix,
            )
        }
    }
}

@Composable
internal fun RaftDraftRow(
    model: RaftDraftRowModel,
    divider: Boolean,
    selected: Boolean,
    timeContext: RaftTimeContext?,
    agentStatusResolver: RaftAgentStatusResolver,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
) {
    val model = rememberDraftRowChannelOverlay(model)
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val hairline = colors.lineHairline
    val density = LocalDensity.current
    val titleLine = with(density) { typography.subhead.lineHeight.toDp() }
    val bodyLine = with(density) { typography.callout.lineHeight.toDp() }
    val draftLabel = stringResource(Res.string.drafts_row_draft_label)
    val failedSendLabel = stringResource(Res.string.drafts_row_failed_send_label)
    val openLabel = stringResource(Res.string.common_open)
    val deleteLabel = stringResource(Res.string.common_delete)
    val deleteAction = onDelete?.takeIf { model.canDelete }
    var pressed by remember(model.key) { mutableStateOf(false) }
    var menuOpen by remember(model.key) { mutableStateOf(false) }
    val hoverSource = rememberRaftInteractionSource()
    val hover = rememberRaftStateOverlay(hoverSource, RaftHoverTier.Cell, selected = selected || pressed || menuOpen)
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .then(
                    when {
                        selected -> Modifier.background(colors.infoSoft)
                        pressed -> Modifier.background(colors.fillMedium)
                        else -> Modifier
                    }
                )
                .raftStateOverlay(hover, RectangleShape)
                .raftPointerHover(hoverSource)
                .then(
                    if (divider) {
                        Modifier.drawBehind {
                            val start = RaftDraftDividerStart.toPx()
                            drawLine(hairline, Offset(start, 0f), Offset(size.width, 0f), strokeWidth = 1.dp.toPx())
                        }
                    } else {
                        Modifier
                    }
                )
                .raftSafeAreaHorizontalPadding(),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .activityRowGestures(
                        gestureKey = "draft-open:${model.key}",
                        captureMenuAnchor = deleteAction != null,
                        onClick = onOpen,
                        onOpenMenu = { if (deleteAction != null) menuOpen = true },
                        onPressedChange = { pressed = it },
                    )
                    .semantics(mergeDescendants = true) {
                        role = Role.Button
                        onClick(label = openLabel) {
                            onOpen()
                            true
                        }
                    }
                    .padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActivityConversationLeading(model.leading, model.leadingLabel, agentStatusResolver)
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.height(titleLine),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RaftText(
                        text = model.title,
                        modifier = Modifier.weight(1f),
                        style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (model.editedAt != null) {
                        RaftRelativeTimestampText(
                            value = model.editedAt,
                            timeContext = timeContext,
                            style = typography.monoMeta.copy(fontFeatureSettings = "tnum"),
                            color = colors.foregroundHint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            clampFuture = true,
                            toggleEnabled = false,
                            modifier = Modifier.widthIn(max = 96.dp),
                        )
                    }
                }
                val markWidth = with(density) { (RaftDraftMarkSize + 4.dp).toSp() }
                val markHeight = with(density) { RaftDraftMarkSize.toSp() }
                val markIcon = if (model.isFailedSend) RaftLucideIconName.TriangleAlert else RaftLucideIconName.Pencil
                val markColor = if (model.isFailedSend) colors.dangerStrong else colors.foregroundHint
                val inlineContent =
                    remember(markWidth, markHeight, markIcon, markColor) {
                        mapOf(
                            RaftDraftMarkInlineId to
                                InlineTextContent(Placeholder(markWidth, markHeight, PlaceholderVerticalAlign.TextCenter)) {
                                    RaftLucideIcon(
                                        markIcon,
                                        Modifier.padding(end = 4.dp).size(RaftDraftMarkSize),
                                        color = raftArgbHex(markColor),
                                    )
                                }
                        )
                    }
                val danger = colors.dangerStrong
                val body =
                    remember(model.isFailedSend, failedSendLabel, danger, model.prefix, model.preview) {
                        buildAnnotatedString {
                            appendInlineContent(RaftDraftMarkInlineId, alternateText = " ")
                            if (model.isFailedSend) {
                                withStyle(SpanStyle(color = danger, fontWeight = FontWeight.Medium)) {
                                    append(failedSendLabel)
                                }
                                if (model.prefix != null || model.preview.isNotEmpty()) {
                                    append(" ")
                                }
                            }
                            model.prefix?.let { append("$it ") }
                            append(model.preview)
                        }
                    }
                ActivityExcerptBesideMarks(
                    text = body,
                    // Screen readers hear "Draft:" (or "Failed to send:") where the mark icon is.
                    accessibilityText =
                        listOfNotNull(
                            if (model.isFailedSend) failedSendLabel else draftLabel,
                            model.prefix,
                            model.preview.takeIf { it.isNotEmpty() },
                        ).joinToString(" "),
                    style = typography.callout,
                    color = colors.foregroundMuted,
                    inlineContent = inlineContent,
                    lineHeight = bodyLine,
                    marks = {},
                )
            }
        }
        if (deleteAction != null) {
            RaftDropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                minWidth = 192.dp,
            ) {
                RaftMenuItem(
                    text = deleteLabel,
                    leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.Trash2, size = 16.dp) },
                    onClick = {
                        menuOpen = false
                        deleteAction()
                    },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Panel
// ---------------------------------------------------------------------------------------------

/**
 * The Drafts page (web DraftsPanel): Saved's header ("Drafts", "N drafts") and the rows, or an empty
 * state. Drafts are this device's, so there is no loading, paging or pull to refresh; a row goes away
 * once its draft is sent or emptied.
 */
@Composable
internal fun RaftDraftsPanel(
    rows: List<RaftDraftRowModel>,
    onClose: (() -> Unit)?,
    onOpen: (key: String) -> Unit,
    bottomContentPadding: Dp,
    timeContext: RaftTimeContext?,
    agentStatusResolver: RaftAgentStatusResolver,
    topSafeAreaPadding: Dp = 0.dp,
    listState: LazyListState = rememberLazyListState(),
    onTitleClick: (() -> Unit)? = null,
    inlineListSelection: RaftInlineListSelection? = null,
    /** False while the drafts are not read yet: no empty state ([RaftDraftListing.recordsKnown]). */
    recordsKnown: Boolean = true,
    /** True when server-side Artifact review drafts hit the summary cap (`50+`). */
    hasMore: Boolean = false,
    /** False while initial server draft lookups are still in-flight: avoid flashing empty state. */
    settled: Boolean = true,
    onDelete: ((key: String) -> Unit)? = null,
) {
    var selectedKey by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
        RaftPanelBackHeader(
            title = stringResource(Res.string.drafts_title),
            subtitle =
                when {
                    hasMore -> stringResource(Res.string.drafts_count_more, rows.size)
                    rows.size == 1 -> stringResource(Res.string.drafts_count_one, rows.size)
                    else -> stringResource(Res.string.drafts_count, rows.size)
                },
            onBack = onClose,
            topSafeArea = topSafeAreaPadding,
            onTitleClick = onTitleClick,
        )
        RaftAppShellBodyTopBanner()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(top = 4.dp),
        ) {
            if (rows.isEmpty() && recordsKnown && settled) {
                item(key = "drafts-empty") {
                    RaftEmptyState(
                        title = stringResource(Res.string.drafts_empty_title),
                        description = stringResource(Res.string.drafts_empty_detail),
                        icon = { RaftContentLucideIcon(RaftLucideIconName.Pencil, size = RaftEmptyStateDefaults.IconSize) },
                        modifier = Modifier.fillMaxWidth().height(300.dp),
                    )
                }
            }
            items(rows.size, key = { index -> "draft-${rows[index].key}" }) { index ->
                val row = rows[index]
                RaftDraftRow(
                    model = row,
                    divider = index > 0,
                    selected = (inlineListSelection?.selectedRowKey ?: selectedKey) == row.key,
                    timeContext = timeContext,
                    agentStatusResolver = agentStatusResolver,
                    onOpen = {
                        if (inlineListSelection == null) selectedKey = row.key
                        inlineListSelection.opening(row.key) { onOpen(row.key) }
                    },
                    onDelete =
                        if (onDelete != null && row.canDelete) {
                            {
                                if (selectedKey == row.key) selectedKey = null
                                onDelete(row.key)
                            }
                        } else {
                            null
                        },
                )
            }
            item(key = "drafts-bottom") { Spacer(Modifier.height(bottomContentPadding)) }
        }
    }
}
