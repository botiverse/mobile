package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** At most this many attachment ids in one `GET /api/artifacts/attachment-saves` request (`ARTIFACT_ATTACHMENT_SAVES_MAX_IDS`). */
const val ARTIFACT_ATTACHMENT_SAVES_MAX_IDS: Int = 50

/** Max attachment byte size for Save as Artifact text files (`ARTIFACT_SAVE_MAX_TEXT_BYTES`, 16 MiB). */
const val ARTIFACT_SAVE_MAX_TEXT_BYTES: Long = 16L * 1024L * 1024L

/** Max attachment byte size for Save as Artifact binary files (`ARTIFACT_SAVE_MAX_BINARY_BYTES`, 15 MiB). */
const val ARTIFACT_SAVE_MAX_BINARY_BYTES: Long = 15L * 1024L * 1024L

/** Extensions treated as text by `botiverse/slock` `artifactFiles.ts` (`artifactFileType`). */
private val ARTIFACT_TEXT_FILE_EXTENSIONS: Set<String> =
    setOf(
        "html",
        "htm",
        "md",
        "markdown",
        "txt",
        "csv",
        "tsv",
        "css",
        "js",
        "mjs",
        "json",
        "xml",
        "yaml",
        "yml",
        "svg",
    )

/** Whether [fileName] is classified as a text file under `artifactFileType` (16 MiB vs 15 MiB save cap). */
fun isArtifactTextFileName(fileName: String): Boolean {
    val base = fileName.substringAfterLast('/')
    val dot = base.lastIndexOf('.')
    if (dot <= 0 || dot >= base.lastIndex) return false
    return base.substring(dot + 1).lowercase() in ARTIFACT_TEXT_FILE_EXTENSIONS
}

/** Whether [attachmentId] is an optimistic/uploading placeholder that cannot be saved as an Artifact yet. */
fun isOptimisticAttachmentId(attachmentId: String): Boolean {
    val trimmed = attachmentId.trim()
    return trimmed.isEmpty() ||
        trimmed.startsWith("optimistic-att-") ||
        trimmed.startsWith("local-att-")
}

/**
 * Web `canSaveAsArtifact`: any file type except one still uploading or larger than an Artifact
 * file may be (16 MiB text, 15 MiB binary).
 */
fun canSaveAttachmentAsArtifact(
    attachmentId: String,
    fileName: String,
    sizeBytes: Long,
    pending: Boolean = false,
): Boolean {
    if (pending || isOptimisticAttachmentId(attachmentId)) return false
    val limit = if (isArtifactTextFileName(fileName)) ARTIFACT_SAVE_MAX_TEXT_BYTES else ARTIFACT_SAVE_MAX_BINARY_BYTES
    return sizeBytes <= limit
}

/** What an attachment was saved as (`ArtifactWebAttachmentSaves` entry `savedAs`). */
sealed interface ArtifactAttachmentSaveRef {
    data class Ok(val summary: ArtifactSummary) : ArtifactAttachmentSaveRef

    /** Saved as an Artifact the viewer cannot read: no title/version, only canonical id & url. */
    data class Unavailable(val artifactId: String, val url: String) : ArtifactAttachmentSaveRef
}

/** Why `POST /api/artifacts/save-attachment` failed (maps 1:1 to web `SaveFailureReason`). */
enum class ArtifactAttachmentSaveFailureReason(val retryable: Boolean) {
    Uploading(retryable = true),
    TooLarge(retryable = false),
    NotFound(retryable = false),
    UploadQuotaExceeded(retryable = false),
    SaveFailed(retryable = true),
}

/** Result of one `POST /api/artifacts/save-attachment` call. */
sealed interface ArtifactSaveAttachmentOutcome {
    data class Saved(val summary: ArtifactSummary, val created: Boolean) : ArtifactSaveAttachmentOutcome

    /** `409 ALREADY_SAVED`: already saved as an Artifact this viewer cannot see (toast only, no error line). */
    data object AlreadySavedHidden : ArtifactSaveAttachmentOutcome

    data class Failed(
        val reason: ArtifactAttachmentSaveFailureReason,
        val traceId: String? = null,
    ) : ArtifactSaveAttachmentOutcome
}

/** In-flight or failed save state for one attachment under its message row. */
sealed interface ArtifactAttachmentSaveAttempt {
    data object Saving : ArtifactAttachmentSaveAttempt

    data class Failed(val reason: ArtifactAttachmentSaveFailureReason) : ArtifactAttachmentSaveAttempt
}

/** Per-message slice of saved refs and active attempts for a message's attachments. */
data class ArtifactAttachmentSavesSlice(
    val savedByAttachmentId: Map<String, ArtifactAttachmentSaveRef> = emptyMap(),
    val attemptsByAttachmentId: Map<String, ArtifactAttachmentSaveAttempt> = emptyMap(),
)

@Serializable
private data class SaveAttachmentRequestWireDto(
    val attachmentId: String,
)

private val artifactAttachmentSavesJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@RaftCoreInternalApi fun encodeSaveAttachmentRequest(attachmentId: String): String =
    artifactAttachmentSavesJson.encodeToString(
        SaveAttachmentRequestWireDto.serializer(),
        SaveAttachmentRequestWireDto(attachmentId = attachmentId),
    )

/**
 * Extracts a canonical `pt_…` artifact id from an `unavailable` entry's `url` (handles app hosts,
 * `artifacts.raft.build/<id>`, content hosts, and relative `/artifacts/<id>` paths).
 */
internal fun extractUnavailableArtifactId(url: String, appHosts: Collection<String> = emptyList()): String? {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return null
    parseArtifactLinkTarget(trimmed, appHosts)?.let { return it.canonicalId }
    val withoutQuery = trimmed.substringBefore('?').substringBefore('#').trimEnd('/')
    val segments = withoutQuery.split('/').filter { it.isNotEmpty() }
    val artifactsIdx = segments.indexOfLast { it == "artifacts" }
    if (artifactsIdx >= 0 && artifactsIdx + 1 < segments.size) {
        artifactIdOrNull(segments[artifactsIdx + 1])?.let { return artifactCanonicalId(it) }
    }
    return segments.lastOrNull()?.let(::artifactIdOrNull)?.let(::artifactCanonicalId)
}

/**
 * Parses `GET /api/artifacts/attachment-saves` (`{ saves: [{ attachmentId, savedAs }] }`).
 * Returns `null` when the payload as a whole cannot be read.
 */
fun parseArtifactAttachmentSavesResponse(
    bodyText: String?,
    appHosts: Collection<String> = emptyList(),
): Map<String, ArtifactAttachmentSaveRef>? {
    val root = bodyText?.let { runCatching { artifactAttachmentSavesJson.parseToJsonElement(it) }.getOrNull() } as? JsonObject ?: return null
    val saves = root["saves"] as? kotlinx.serialization.json.JsonArray ?: return null
    val result = LinkedHashMap<String, ArtifactAttachmentSaveRef>()
    for (element in saves) {
        val entry = element as? JsonObject ?: continue
        val attachmentId = (entry["attachmentId"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val savedAs = entry["savedAs"] as? JsonObject ?: continue
        val status = (savedAs["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        when (status) {
            "ok" -> {
                val cardElement = savedAs["card"] ?: continue
                val card =
                    runCatching { artifactAttachmentSavesJson.decodeFromJsonElement(ArtifactCardWireDto.serializer(), cardElement) }.getOrNull()
                        ?: continue
                val summary = card.toArtifactSummaryOrNull() ?: continue
                result[attachmentId] = ArtifactAttachmentSaveRef.Ok(summary)
            }
            "unavailable" -> {
                val url = (savedAs["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                val id = extractUnavailableArtifactId(url, appHosts) ?: continue
                result[attachmentId] = ArtifactAttachmentSaveRef.Unavailable(artifactId = id, url = url)
            }
        }
    }
    return result
}

/** Parses a 2xx `POST /api/artifacts/save-attachment` (`{ artifact: { card }, created }`). */
fun parseArtifactSaveAttachmentResponse(bodyText: String?): ArtifactSaveAttachmentOutcome.Saved? {
    val root = bodyText?.let { runCatching { artifactAttachmentSavesJson.parseToJsonElement(it) }.getOrNull() } as? JsonObject ?: return null
    val artifactObj = root["artifact"] as? JsonObject
    val cardElement: JsonElement = artifactObj?.get("card") ?: root["card"] ?: return null
    val card =
        runCatching { artifactAttachmentSavesJson.decodeFromJsonElement(ArtifactCardWireDto.serializer(), cardElement) }.getOrNull()
            ?: return null
    val summary = card.toArtifactSummaryOrNull() ?: return null
    val created = (root["created"] as? JsonPrimitive)?.booleanOrNull ?: true
    return ArtifactSaveAttachmentOutcome.Saved(summary = summary, created = created)
}

/** Parses a non-2xx `POST /api/artifacts/save-attachment` error body into a typed failure outcome. */
fun parseArtifactSaveAttachmentError(
    bodyText: String?,
    traceId: String? = null,
): ArtifactSaveAttachmentOutcome {
    val root = bodyText?.let { runCatching { artifactAttachmentSavesJson.parseToJsonElement(it) }.getOrNull() } as? JsonObject
    val code =
        ((root?.get("code") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: (root?.get("error") as? JsonPrimitive)?.takeIf { it.isString }?.content)
            ?.trim()
            ?.uppercase()
    val details = root?.get("details") as? JsonObject
    val detailReason = (details?.get("reason") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.lowercase()
    return when (code) {
        "ALREADY_SAVED" -> ArtifactSaveAttachmentOutcome.AlreadySavedHidden
        "FILE_UPLOAD_QUOTA_EXCEEDED", "UPLOAD_QUOTA_EXCEEDED" ->
            ArtifactSaveAttachmentOutcome.Failed(ArtifactAttachmentSaveFailureReason.UploadQuotaExceeded, traceId)
        "ATTACHMENT_NOT_SAVABLE" ->
            ArtifactSaveAttachmentOutcome.Failed(
                if (detailReason == "uploading") {
                    ArtifactAttachmentSaveFailureReason.Uploading
                } else {
                    ArtifactAttachmentSaveFailureReason.TooLarge
                },
                traceId,
            )
        "ATTACHMENT_NOT_FOUND" ->
            ArtifactSaveAttachmentOutcome.Failed(ArtifactAttachmentSaveFailureReason.NotFound, traceId)
        else -> ArtifactSaveAttachmentOutcome.Failed(ArtifactAttachmentSaveFailureReason.SaveFailed, traceId)
    }
}

@RaftCoreInternalApi interface RaftArtifactAttachmentSavesApi {
    suspend fun attachmentSaves(serverId: String, attachmentIds: List<String>): HomeNetworkResponse

    suspend fun saveAttachment(serverId: String, attachmentId: String): HomeNetworkResponse
}

@RaftCoreInternalApi class NetworkRaftArtifactAttachmentSavesApi(
    private val networkClient: RaftNetworkClient,
) : RaftArtifactAttachmentSavesApi {
    override suspend fun attachmentSaves(serverId: String, attachmentIds: List<String>): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "artifacts/attachment-saves",
            query = listOf("attachmentIds" to attachmentIds.joinToString(",")),
            serverIdOverride = ServerId(serverId),
        )

    override suspend fun saveAttachment(serverId: String, attachmentId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "artifacts/save-attachment",
            method = "POST",
            serverIdOverride = ServerId(serverId),
            bodyText = encodeSaveAttachmentRequest(attachmentId),
        )
}

internal data class SharedArtifactAttachmentSavesState(
    /** Server-confirmed lookups (`GET /attachment-saves`): `null` means queried and not saved/not visible. */
    val fetchedByServer: Map<String, Map<String, ArtifactAttachmentSaveRef?>> = emptyMap(),
    /** Saver's own optimistic session bridge (`POST /save-attachment`), mirroring web `useSavedThisSession`. */
    val savedThisSessionByServer: Map<String, Map<String, ArtifactAttachmentSaveRef.Ok>> = emptyMap(),
    /** `serverId -> (attachmentId -> in-flight or failed save attempt)`. */
    val attemptsByServer: Map<String, Map<String, ArtifactAttachmentSaveAttempt>> = emptyMap(),
)

/**
 * Per-server batched lookup and save coordinator for "Save as Artifact" on message attachments
 * (web `artifactAttachmentSaves.ts` + `ArtifactAttachment.tsx`, Parity #8).
 */
class SharedArtifactAttachmentSavesStore @RaftCoreInternalApi constructor(
    private val api: RaftArtifactAttachmentSavesApi,
    private val scope: CoroutineScope,
    private val appHostsProvider: () -> Collection<String> = { emptyList() },
) {
    private val _state = MutableStateFlow(SharedArtifactAttachmentSavesState())
    internal val state: StateFlow<SharedArtifactAttachmentSavesState> = _state.asStateFlow()

    private val lock = SynchronizedObject()
    private val pendingByServer = LinkedHashMap<String, LinkedHashSet<String>>()
    private val inFlightByServer = LinkedHashMap<String, MutableSet<String>>()
    private val scheduledServers = HashSet<String>()
    private val generationByServer = HashMap<String, Long>()
    /** Per-(serverId, attachmentId) epoch bumped on local save so older in-flight GETs never wipe it. */
    private val saveEpochByKey = HashMap<Pair<String, String>, Long>()
    private var globalGeneration: Long = 0L

    fun sliceFor(serverId: String, attachmentIds: Collection<String>): ArtifactAttachmentSavesSlice =
        _state.value.sliceFor(serverId, attachmentIds)

    fun stateFlowFor(serverId: String, attachmentIds: Collection<String>): Flow<ArtifactAttachmentSavesSlice> {
        val cleanIds = attachmentIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()
        if (serverId.isBlank() || cleanIds.isEmpty()) {
            return MutableStateFlow(ArtifactAttachmentSavesSlice())
        }
        return state
            .map { current -> current.sliceFor(serverId, cleanIds) }
            .distinctUntilChanged()
    }

    /** Queues [attachmentIds] for batched `GET /api/artifacts/attachment-saves` lookup (50 IDs/request). */
    fun request(serverId: String, attachmentIds: Collection<String>, again: Boolean = false) {
        val cleanServer = serverId.trim()
        if (cleanServer.isEmpty()) return
        val ids = attachmentIds.mapNotNull { id -> id.trim().takeIf { !isOptimisticAttachmentId(it) } }.distinct()
        if (ids.isEmpty()) return
        val shouldSchedule =
            synchronized(lock) {
                val known = _state.value.fetchedByServer[cleanServer].orEmpty()
                val inFlight = inFlightByServer[cleanServer].orEmpty()
                val pending = pendingByServer.getOrPut(cleanServer) { LinkedHashSet() }
                for (id in ids) {
                    if (!again && (id in known || id in inFlight)) continue
                    pending.add(id)
                }
                pending.isNotEmpty() && scheduledServers.add(cleanServer)
            }
        if (shouldSchedule) {
            scope.launch {
                delay(0)
                flushServer(cleanServer)
            }
        }
    }

    private fun flushServer(serverId: String) {
        val batchInfo =
            synchronized(lock) {
                scheduledServers.remove(serverId)
                val ids = pendingByServer.remove(serverId)?.toList().orEmpty()
                if (ids.isEmpty()) return
                val inFlight = inFlightByServer.getOrPut(serverId) { HashSet() }
                inFlight.addAll(ids)
                val epochs = ids.associateWith { id -> saveEpochByKey[serverId to id] ?: 0L }
                FlushBatch(
                    ids = ids,
                    globalGen = globalGeneration,
                    serverGen = generationByServer[serverId] ?: 0L,
                    saveEpochs = epochs,
                )
            }
        for (chunk in batchInfo.ids.chunked(ARTIFACT_ATTACHMENT_SAVES_MAX_IDS)) {
            scope.launch {
                try {
                    val response = runCatchingPreservingCancellation { api.attachmentSaves(serverId, chunk) }.getOrNull()
                    if (response != null && response.isSuccessful) {
                        val parsed = parseArtifactAttachmentSavesResponse(response.bodyText, appHostsProvider())
                        if (parsed != null) {
                            synchronized(lock) {
                                if (globalGeneration != batchInfo.globalGen || (generationByServer[serverId] ?: 0L) != batchInfo.serverGen) {
                                    return@synchronized
                                }
                                _state.update { current ->
                                    val nextFetched = HashMap(current.fetchedByServer[serverId].orEmpty())
                                    val nextSession = HashMap(current.savedThisSessionByServer[serverId].orEmpty())
                                    for (id in chunk) {
                                        val startedEpoch = batchInfo.saveEpochs[id] ?: 0L
                                        val currentEpoch = saveEpochByKey[serverId to id] ?: 0L
                                        if (currentEpoch != startedEpoch) continue
                                        val serverRef = parsed[id]
                                        nextFetched[id] = serverRef
                                        // Once a post-save server read answers for this attachment, server answer wins.
                                        if (startedEpoch > 0L) {
                                            nextSession.remove(id)
                                        }
                                    }
                                    current.copy(
                                        fetchedByServer = current.fetchedByServer + (serverId to nextFetched),
                                        savedThisSessionByServer =
                                            if (nextSession.isEmpty()) {
                                                current.savedThisSessionByServer - serverId
                                            } else {
                                                current.savedThisSessionByServer + (serverId to nextSession)
                                            },
                                    )
                                }
                            }
                        }
                    }
                } finally {
                    synchronized(lock) {
                        if (globalGeneration == batchInfo.globalGen && (generationByServer[serverId] ?: 0L) == batchInfo.serverGen) {
                            inFlightByServer[serverId]?.removeAll(chunk.toSet())
                            if (inFlightByServer[serverId]?.isEmpty() == true) {
                                inFlightByServer.remove(serverId)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Saves [attachmentId] as an Artifact via `POST /api/artifacts/save-attachment`.
     * Runs on the store's own [scope] so scrolling the message row off-screen does not cancel the
     * in-flight save or wedge the attachment in `Saving` state.
     * Returns `null` if a save is already in flight or if the server/account scope was cleared.
     */
    suspend fun saveAttachment(serverId: String, attachmentId: String): ArtifactSaveAttachmentOutcome? {
        val cleanServer = serverId.trim()
        val cleanId = attachmentId.trim()
        if (cleanServer.isEmpty() || isOptimisticAttachmentId(cleanId)) return null
        val gens =
            synchronized(lock) {
                if (_state.value.attemptsByServer[cleanServer]?.get(cleanId) is ArtifactAttachmentSaveAttempt.Saving) {
                    return null
                }
                _state.update { current ->
                    val nextAttempts = HashMap(current.attemptsByServer[cleanServer].orEmpty())
                    nextAttempts[cleanId] = ArtifactAttachmentSaveAttempt.Saving
                    current.copy(attemptsByServer = current.attemptsByServer + (cleanServer to nextAttempts))
                }
                globalGeneration to (generationByServer[cleanServer] ?: 0L)
            }
        val (askedGlobal, askedServer) = gens

        val deferred =
            scope.async {
                var committed = false
                try {
                    val response = runCatchingPreservingCancellation { api.saveAttachment(cleanServer, cleanId) }.getOrNull()
                    val outcome: ArtifactSaveAttachmentOutcome =
                        when {
                            response == null -> ArtifactSaveAttachmentOutcome.Failed(ArtifactAttachmentSaveFailureReason.SaveFailed)
                            response.isSuccessful ->
                                parseArtifactSaveAttachmentResponse(response.bodyText)
                                    ?: ArtifactSaveAttachmentOutcome.Failed(ArtifactAttachmentSaveFailureReason.SaveFailed, response.traceId)
                            else -> {
                                val errorBody = response.errorBodyText?.takeIf { it.isNotBlank() } ?: response.bodyText
                                parseArtifactSaveAttachmentError(errorBody, response.traceId)
                            }
                        }

                    val accepted =
                        synchronized(lock) {
                            if (globalGeneration != askedGlobal || (generationByServer[cleanServer] ?: 0L) != askedServer) {
                                false
                            } else {
                                _state.update { current ->
                                    val nextAttempts = HashMap(current.attemptsByServer[cleanServer].orEmpty())
                                    val nextSession = HashMap(current.savedThisSessionByServer[cleanServer].orEmpty())
                                    when (outcome) {
                                        is ArtifactSaveAttachmentOutcome.Saved -> {
                                            val key = cleanServer to cleanId
                                            saveEpochByKey[key] = (saveEpochByKey[key] ?: 0L) + 1L
                                            nextSession[cleanId] = ArtifactAttachmentSaveRef.Ok(outcome.summary)
                                            nextAttempts.remove(cleanId)
                                        }
                                        ArtifactSaveAttachmentOutcome.AlreadySavedHidden -> {
                                            nextAttempts.remove(cleanId)
                                        }
                                        is ArtifactSaveAttachmentOutcome.Failed -> {
                                            nextAttempts[cleanId] = ArtifactAttachmentSaveAttempt.Failed(outcome.reason)
                                        }
                                    }
                                    current.copy(
                                        savedThisSessionByServer =
                                            if (nextSession.isEmpty()) {
                                                current.savedThisSessionByServer - cleanServer
                                            } else {
                                                current.savedThisSessionByServer + (cleanServer to nextSession)
                                            },
                                        attemptsByServer =
                                            if (nextAttempts.isEmpty()) {
                                                current.attemptsByServer - cleanServer
                                            } else {
                                                current.attemptsByServer + (cleanServer to nextAttempts)
                                            },
                                    )
                                }
                                committed = true
                                true
                            }
                        }
                    if (!accepted) return@async null
                    if (outcome is ArtifactSaveAttachmentOutcome.Saved) {
                        request(cleanServer, listOf(cleanId), again = true)
                    }
                    outcome
                } finally {
                    if (!committed) {
                        synchronized(lock) {
                            if (globalGeneration == askedGlobal && (generationByServer[cleanServer] ?: 0L) == askedServer) {
                                _state.update { current ->
                                    val serverAttempts = current.attemptsByServer[cleanServer] ?: return@update current
                                    if (serverAttempts[cleanId] !is ArtifactAttachmentSaveAttempt.Saving) return@update current
                                    val nextAttempts = HashMap(serverAttempts).apply { remove(cleanId) }
                                    current.copy(
                                        attemptsByServer =
                                            if (nextAttempts.isEmpty()) {
                                                current.attemptsByServer - cleanServer
                                            } else {
                                                current.attemptsByServer + (cleanServer to nextAttempts)
                                            },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        return deferred.await()
    }

    /** Synchronously clears all servers (account switch / sign-out). */
    fun clearAll() {
        synchronized(lock) {
            globalGeneration += 1L
            pendingByServer.clear()
            inFlightByServer.clear()
            scheduledServers.clear()
            generationByServer.clear()
            saveEpochByKey.clear()
            _state.value = SharedArtifactAttachmentSavesState()
        }
    }

    /** Synchronously drops one server's cached saves and in-flight attempts (server access loss). */
    fun dropServer(serverId: String) {
        val cleanServer = serverId.trim()
        if (cleanServer.isEmpty()) return
        synchronized(lock) {
            generationByServer[cleanServer] = (generationByServer[cleanServer] ?: 0L) + 1L
            pendingByServer.remove(cleanServer)
            inFlightByServer.remove(cleanServer)
            scheduledServers.remove(cleanServer)
            saveEpochByKey.keys.removeAll { it.first == cleanServer }
            _state.update { current ->
                current.copy(
                    fetchedByServer = current.fetchedByServer - cleanServer,
                    savedThisSessionByServer = current.savedThisSessionByServer - cleanServer,
                    attemptsByServer = current.attemptsByServer - cleanServer,
                )
            }
        }
    }
}

private data class FlushBatch(
    val ids: List<String>,
    val globalGen: Long,
    val serverGen: Long,
    val saveEpochs: Map<String, Long>,
)

private fun SharedArtifactAttachmentSavesState.sliceFor(
    serverId: String,
    attachmentIds: Collection<String>,
): ArtifactAttachmentSavesSlice {
    val fetched = fetchedByServer[serverId].orEmpty()
    val session = savedThisSessionByServer[serverId].orEmpty()
    val serverAttempts = attemptsByServer[serverId].orEmpty()
    val saved = LinkedHashMap<String, ArtifactAttachmentSaveRef>()
    val attempts = LinkedHashMap<String, ArtifactAttachmentSaveAttempt>()
    for (id in attachmentIds) {
        val ref = session[id] ?: fetched[id]
        if (ref != null) saved[id] = ref
        serverAttempts[id]?.let { attempts[id] = it }
    }
    return ArtifactAttachmentSavesSlice(savedByAttachmentId = saved, attemptsByAttachmentId = attempts)
}
