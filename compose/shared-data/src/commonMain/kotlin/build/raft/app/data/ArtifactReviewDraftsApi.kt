package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Per-server pending Artifact review draft summaries (`GET /api/artifacts/review-drafts`,
 * botiverse/slock #18510 / #18514, `#proj-workspace:#508`).
 *
 * Contract: `packages/shared/src/webArtifactsContract.ts` (`artifactWebPaths.reviewDraftSummaries`,
 * `ArtifactReviewDraftSummary`, `ArtifactWebReviewDraftSummaries`) served by
 * `packages/server/src/apps/artifacts/webReviews.ts` (`reviewDraftSummaries`).
 */

/** At most this many Artifacts returned by `GET /api/artifacts/review-drafts` (`ARTIFACT_REVIEW_DRAFT_SUMMARIES_MAX`). */
const val ARTIFACT_REVIEW_DRAFT_SUMMARIES_MAX: Int = 50

/** Failure retry backoff matching web `artifactDraftsStore.ts` (`RETRY_AFTER_MS`). */
const val ARTIFACT_REVIEW_DRAFTS_RETRY_AFTER_MS: Long = 30_000L

/** Focus/resume refresh staleness window matching web `artifactDraftsStore.ts` (`FOCUS_REFRESH_MS`). */
const val ARTIFACT_REVIEW_DRAFTS_FOCUS_REFRESH_MS: Long = 15_000L

@Serializable
private data class ArtifactReviewDraftActorWireDto(
    val name: String = "",
    val displayName: String = "",
)

@Serializable
private data class ArtifactReviewDraftBodyPartWireDto(
    val type: String = "",
    val text: String = "",
    val actor: ArtifactReviewDraftActorWireDto? = null,
)

@Serializable
private data class ArtifactReviewDraftSummaryWireDto(
    val artifactId: String = "",
    val title: String = "",
    val draftCount: Int = 1,
    val latestBody: List<ArtifactReviewDraftBodyPartWireDto> = emptyList(),
    val latestHasImages: Boolean = false,
    val updatedAt: String = "",
)

@Serializable
private data class ArtifactWebReviewDraftSummariesWireDto(
    val drafts: List<ArtifactReviewDraftSummaryWireDto> = emptyList(),
    val hasMore: Boolean = false,
)

/** One Artifact's pending server review drafts for the signed-in reader. */
data class ArtifactReviewDraftSummary(
    val artifactId: String,
    val title: String,
    /** Number of unexpired review drafts the reader holds on this Artifact (>= 1). */
    val draftCount: Int,
    /** Plain preview text of the reader's most recently updated review draft (mentions resolved). */
    val previewText: String,
    /** True when the most recently updated review draft carries one or more images. */
    val latestHasImages: Boolean,
    val updatedAtIso: String,
    /** Epoch ms parsed from [updatedAtIso], or null if unparseable. */
    val updatedAtEpochMillis: Long?,
)

/** Parsed answer from `GET /api/artifacts/review-drafts`. */
data class ArtifactReviewDraftSummariesPage(
    val drafts: List<ArtifactReviewDraftSummary>,
    val hasMore: Boolean,
)

/** Per-`(accountId, serverId)` snapshot of Artifact review draft summaries. */
data class ArtifactReviewDraftsState(
    val entries: List<ArtifactReviewDraftSummary> = emptyList(),
    val hasMore: Boolean = false,
    /** False only while the first load for this scope is still in-flight (matches web `settled`). */
    val settled: Boolean = true,
) {
    companion object {
        val Empty = ArtifactReviewDraftsState()
        val Unsettled = ArtifactReviewDraftsState(settled = false)
    }
}

private val artifactReviewDraftsJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

private val ArtifactReviewDraftSummaryOrder =
    Comparator<ArtifactReviewDraftSummary> { a, b ->
        val aMs = a.updatedAtEpochMillis ?: 0L
        val bMs = b.updatedAtEpochMillis ?: 0L
        when {
            aMs != bMs -> bMs.compareTo(aMs)
            else -> a.artifactId.compareTo(b.artifactId)
        }
    }

private fun formatReviewDraftBodyParts(parts: List<ArtifactReviewDraftBodyPartWireDto>): String =
    buildString {
        parts.forEach { part ->
            when (part.type) {
                "text" -> append(part.text)
                "mention" -> {
                    val label =
                        part.actor?.displayName?.takeIf { it.isNotBlank() }
                            ?: part.actor?.name?.takeIf { it.isNotBlank() }
                    if (label != null) {
                        append('@')
                        append(label)
                    }
                }
            }
        }
    }

/**
 * Parses `GET /api/artifacts/review-drafts` response body (`ArtifactWebReviewDraftSummaries`).
 * Returns null if the JSON is unreadable. Invalid artifact IDs are dropped defensively; surviving
 * entries are deduplicated by canonical artifact ID and sorted newest-edited first (tie-break by
 * artifact ID ascending), matching web `artifactDraftsStore.ts` `sortSummaries`.
 */
@RaftCoreInternalApi
fun parseArtifactReviewDraftSummaries(bodyText: String?): ArtifactReviewDraftSummariesPage? {
    val raw = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val dto =
        runCatching {
            artifactReviewDraftsJson.decodeFromString(ArtifactWebReviewDraftSummariesWireDto.serializer(), raw)
        }.getOrNull() ?: return null
    val parsed =
        dto.drafts.mapNotNull { item ->
            val id = artifactIdOrNull(item.artifactId.trim())?.let(::artifactCanonicalId) ?: return@mapNotNull null
            val updatedAtIso = item.updatedAt.trim()
            val updatedAtMs = updatedAtIso.takeIf { it.isNotEmpty() }?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() }
            ArtifactReviewDraftSummary(
                artifactId = id,
                title = item.title,
                draftCount = item.draftCount.coerceAtLeast(1),
                previewText = formatReviewDraftBodyParts(item.latestBody),
                latestHasImages = item.latestHasImages,
                updatedAtIso = updatedAtIso,
                updatedAtEpochMillis = updatedAtMs,
            )
        }
            .sortedWith(ArtifactReviewDraftSummaryOrder)
            .distinctBy { it.artifactId }
    return ArtifactReviewDraftSummariesPage(drafts = parsed, hasMore = dto.hasMore)
}

@RaftCoreInternalApi
interface RaftArtifactReviewDraftsApi {
    suspend fun list(
        serverId: String,
        priority: DataRequestPriority = DataRequestPriority.Background,
    ): HomeNetworkResponse
}

@RaftCoreInternalApi
class NetworkRaftArtifactReviewDraftsApi(
    private val networkClient: RaftNetworkClient,
) : RaftArtifactReviewDraftsApi {
    override suspend fun list(
        serverId: String,
        priority: DataRequestPriority,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = priority,
            path = "artifacts/review-drafts",
            serverIdOverride = ServerId(serverId),
        )
}

/**
 * In-memory per-`(accountId, serverId)` store of server-synced Artifact review draft summaries
 * (`GET /api/artifacts/review-drafts`), matching web `artifactDraftsStore.ts`:
 * - Deduplicates in-flight fetches per scope.
 * - Treats 403/404 as definite absence (empty & settled until invalidated or server changes).
 * - Applies [ARTIFACT_REVIEW_DRAFTS_RETRY_AFTER_MS] backoff on transient failures unless `force = true`.
 * - Fences stale in-flight completions across [clearAll] (sign-out / account switch) and [dropServer].
 */
@RaftCoreInternalApi
class SharedArtifactReviewDraftsStore(
    private val api: RaftArtifactReviewDraftsApi,
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long,
    private val diagnosticsLogger: ((String) -> Unit)? = null,
) {
    data class Scope(
        val accountId: String,
        val serverId: String,
    )

    private val lock = SynchronizedObject()
    private val mutableStates = MutableStateFlow<Map<Scope, ArtifactReviewDraftsState>>(emptyMap())
    val states: StateFlow<Map<Scope, ArtifactReviewDraftsState>> = mutableStates.asStateFlow()

    private var globalGeneration: Long = 0L
    private val serverGenerations = mutableMapOf<String, Long>()
    private val inFlightJobs = mutableMapOf<Scope, Job>()
    private val fetchedAtMillis = mutableMapOf<Scope, Long>()
    private val failedAtMillis = mutableMapOf<Scope, Long>()

    fun observe(accountId: String, serverId: String): Flow<ArtifactReviewDraftsState> {
        val cleanAccount = accountId.trim()
        val cleanServer = serverId.trim()
        if (cleanAccount.isEmpty() || cleanServer.isEmpty()) {
            return states.map { ArtifactReviewDraftsState.Empty }.distinctUntilChanged()
        }
        val key = Scope(cleanAccount, cleanServer)
        return states.map { map -> map[key] ?: ArtifactReviewDraftsState.Unsettled }.distinctUntilChanged()
    }

    fun current(accountId: String, serverId: String): ArtifactReviewDraftsState {
        val cleanAccount = accountId.trim()
        val cleanServer = serverId.trim()
        if (cleanAccount.isEmpty() || cleanServer.isEmpty()) return ArtifactReviewDraftsState.Empty
        val key = Scope(cleanAccount, cleanServer)
        return mutableStates.value[key] ?: ArtifactReviewDraftsState.Unsettled
    }

    /**
     * Fetches review draft summaries for `(accountId, serverId)` if needed.
     * - When [force] is false and a fetch succeeded within [minAgeMillis] (or ever, if [minAgeMillis]
     *   is null), returns immediately.
     * - When [force] is false and the previous fetch failed within [ARTIFACT_REVIEW_DRAFTS_RETRY_AFTER_MS],
     *   returns immediately.
     * - Coalesces concurrent calls for the same scope.
     */
    fun refresh(
        accountId: String,
        serverId: String,
        force: Boolean = false,
        minAgeMillis: Long? = null,
        priority: DataRequestPriority = DataRequestPriority.Background,
    ): Job? {
        val cleanAccount = accountId.trim()
        val cleanServer = serverId.trim()
        if (cleanAccount.isEmpty() || cleanServer.isEmpty()) return null
        val key = Scope(cleanAccount, cleanServer)
        val job: Job =
            synchronized(lock) {
                val active = inFlightJobs[key]
                if (active != null && active.isActive) return active
                val now = nowMillis()
                if (!force) {
                    val lastFetched = fetchedAtMillis[key]
                    if (lastFetched != null && (minAgeMillis == null || now - lastFetched < minAgeMillis)) {
                        return null
                    }
                    val lastFailed = failedAtMillis[key]
                    if (lastFailed != null && now - lastFailed < ARTIFACT_REVIEW_DRAFTS_RETRY_AFTER_MS) {
                        return null
                    }
                }
                val launchGen = globalGeneration
                val launchServerGen = serverGenerations[cleanServer] ?: 0L
                lateinit var launched: Job
                launched =
                    scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val response = api.list(cleanServer, priority)
                            val parsed = if (response.isSuccessful) parseArtifactReviewDraftSummaries(response.bodyText) else null
                            val definiteAbsence = !response.isSuccessful && (response.code == 403 || response.code == 404)
                            val completedAt = nowMillis()
                            synchronized(lock) {
                                if (globalGeneration != launchGen || (serverGenerations[cleanServer] ?: 0L) != launchServerGen) {
                                    return@synchronized
                                }
                                when {
                                    parsed != null -> {
                                        fetchedAtMillis[key] = completedAt
                                        failedAtMillis.remove(key)
                                        mutableStates.update { current ->
                                            current + (
                                                key to
                                                    ArtifactReviewDraftsState(
                                                        entries = parsed.drafts,
                                                        hasMore = parsed.hasMore,
                                                        settled = true,
                                                    )
                                                )
                                        }
                                    }
                                    definiteAbsence -> {
                                        fetchedAtMillis[key] = completedAt
                                        failedAtMillis.remove(key)
                                        mutableStates.update { current ->
                                            current + (key to ArtifactReviewDraftsState.Empty)
                                        }
                                    }
                                    else -> {
                                        failedAtMillis[key] = completedAt
                                        diagnosticsLogger?.invoke(
                                            "artifact_review_drafts_load_failed serverId=$cleanServer code=${response.code} parsed=false"
                                        )
                                        mutableStates.update { current ->
                                            val prior = current[key] ?: ArtifactReviewDraftsState.Empty
                                            current + (key to prior.copy(settled = true))
                                        }
                                    }
                                }
                            }
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (error: Exception) {
                            val completedAt = nowMillis()
                            synchronized(lock) {
                                if (globalGeneration != launchGen || (serverGenerations[cleanServer] ?: 0L) != launchServerGen) {
                                    return@synchronized
                                }
                                failedAtMillis[key] = completedAt
                                diagnosticsLogger?.invoke(
                                    "artifact_review_drafts_load_exception serverId=$cleanServer error=${error::class.simpleName}"
                                )
                                mutableStates.update { current ->
                                    val prior = current[key] ?: ArtifactReviewDraftsState.Empty
                                    current + (key to prior.copy(settled = true))
                                }
                            }
                        } finally {
                            synchronized(lock) {
                                if (inFlightJobs[key] === launched) {
                                    inFlightJobs.remove(key)
                                }
                            }
                        }
                    }
                inFlightJobs[key] = launched
                launched
            }
        job.start()
        return job
    }

    /**
     * Clears freshness/backoff timers and fences/cancels any pre-invalidation in-flight fetches for
     * [serverId] while keeping cached summaries visible so the UI does not flash empty before the
     * next refresh lands.
     */
    fun invalidateServer(serverId: String) {
        val cleanServer = serverId.trim()
        if (cleanServer.isEmpty()) return
        val toCancel =
            synchronized(lock) {
                serverGenerations[cleanServer] = (serverGenerations[cleanServer] ?: 0L) + 1L
                fetchedAtMillis.keys.removeAll { it.serverId == cleanServer }
                failedAtMillis.keys.removeAll { it.serverId == cleanServer }
                val jobs = inFlightJobs.entries.filter { it.key.serverId == cleanServer }.map { it.value }
                inFlightJobs.keys.removeAll { it.serverId == cleanServer }
                jobs
            }
        toCancel.forEach { it.cancel() }
    }

    /** Drops all cached summaries and cancels in-flight fetches for [serverId] (lost membership). */
    fun dropServer(serverId: String) {
        val cleanServer = serverId.trim()
        if (cleanServer.isEmpty()) return
        val toCancel =
            synchronized(lock) {
                serverGenerations[cleanServer] = (serverGenerations[cleanServer] ?: 0L) + 1L
                fetchedAtMillis.keys.removeAll { it.serverId == cleanServer }
                failedAtMillis.keys.removeAll { it.serverId == cleanServer }
                val jobs = inFlightJobs.entries.filter { it.key.serverId == cleanServer }.map { it.value }
                inFlightJobs.keys.removeAll { it.serverId == cleanServer }
                mutableStates.update { current -> current.filterKeys { it.serverId != cleanServer } }
                jobs
            }
        toCancel.forEach { it.cancel() }
    }

    /** Clears all cached summaries, timers, and in-flight jobs (sign-out / account change). */
    fun clearAll() {
        val toCancel =
            synchronized(lock) {
                globalGeneration += 1L
                serverGenerations.clear()
                fetchedAtMillis.clear()
                failedAtMillis.clear()
                val jobs = inFlightJobs.values.toList()
                inFlightJobs.clear()
                mutableStates.value = emptyMap()
                jobs
            }
        toCancel.forEach { it.cancel() }
    }
}
