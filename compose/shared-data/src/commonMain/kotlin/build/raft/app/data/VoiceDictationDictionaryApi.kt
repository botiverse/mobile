package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.reportProjectionRowDropped
import build.raft.app.model.ServerId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

// Personal voice dictation dictionary API (#wg-live:#47). Server contract: botiverse/slock staging
// d89185873f2fe8797bbd6c53f252d1fb2e1da82b (#17788):
// - `packages/server/src/routes/voiceDictationDictionary.ts` (mounted at
//   `/api/voice/dictation/dictionary`, auth + verified, no server membership required);
// - `packages/shared/src/voiceDictationContract.ts` (`voiceDictationDictionary*Schema`).
//
//   GET    ""                -> 200 {settings:{enabled, autoLearnEnabled}, entries:[{id, term, source,
//                               createdAt, updatedAt}], limits:{maxEntries, maxTermCodePoints,
//                               hotwordMaxCodePoints, maxInjectedHot, maxInjectedTerms}}
//   POST   "" {term, source?} -> 201 / 200 {entry, created}; 400 invalid_term {details:{reason}} |
//                               invalid_request; 404 voice_dictation_dictionary_disabled; 409
//                               dictionary_limit_reached {details:{maxEntries}}; 409 auto_learn_disabled
//                               (source "learned" while auto-learn is off); 429 dictionary_rate_limited
//   DELETE "/:entryId"       -> 204; 404 dictionary_entry_not_found
//   DELETE ""                -> 200 {deletedCount}
//   PATCH  "/settings" {enabled?, autoLearnEnabled?} -> 200 {settings}; 404 voice_dictation_dictionary_disabled
//
// With `voice_dictation_dictionary_v0` off, GET and both DELETEs keep working (view, export, delete);
// POST and PATCH answer 404 voice_dictation_dictionary_disabled. The server evaluates that flag for
// the user and the optional `X-Server-Id` (lowercased, verified active non-joint-storage membership),
// so POST / PATCH carry the server the app found the flag on. Term text is never logged.

@RaftCoreInternalApi const val VOICE_DICTATION_DICTIONARY_PATH: String = "voice/dictation/dictionary"

/** `source` of an entry the user typed in Settings. */
@RaftCoreInternalApi const val VOICE_DICTATION_DICTIONARY_SOURCE_MANUAL: String = "manual"

/** `source` of an entry added silently after the user corrected the same dictated term twice (artin 12-02). */
@RaftCoreInternalApi const val VOICE_DICTATION_DICTIONARY_SOURCE_LEARNED: String = "learned"

private val voiceDictationDictionaryJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

@RaftCoreInternalApi
@Serializable
data class VoiceDictationDictionarySettings(
    val enabled: Boolean = true,
    /** On unless the server says otherwise (server default true since slock migration 0866; artin 12-02). */
    val autoLearnEnabled: Boolean = true,
)

@RaftCoreInternalApi
@Serializable
data class VoiceDictationDictionaryEntry(
    val id: String,
    val term: String,
    /** Open string ("manual" | "learned" today); unknown values are kept, not dropped. */
    val source: String,
    val createdAt: String,
    val updatedAt: String,
)

@RaftCoreInternalApi
@Serializable
data class VoiceDictationDictionaryLimits(
    val maxEntries: Int = 200,
    val maxTermCodePoints: Int = VOICE_DICTATION_DICTIONARY_DEFAULT_MAX_TERM_CODE_POINTS,
    val hotwordMaxCodePoints: Int = 20,
    val maxInjectedHot: Int = 40,
    val maxInjectedTerms: Int = 80,
)

@RaftCoreInternalApi
data class VoiceDictationDictionarySnapshot(
    val settings: VoiceDictationDictionarySettings,
    /** Newest-updated first, as the server orders them. */
    val entries: List<VoiceDictationDictionaryEntry>,
    val limits: VoiceDictationDictionaryLimits,
)

@Serializable
private data class WireDictionaryResponse(
    val settings: VoiceDictationDictionarySettings,
    val entries: JsonArray,
    val limits: VoiceDictationDictionaryLimits,
)

@Serializable
private data class WireUpsertResponse(val entry: VoiceDictationDictionaryEntry, val created: Boolean = false)

@Serializable
private data class WireSettingsResponse(val settings: VoiceDictationDictionarySettings)

@Serializable
private data class WireErrorDetails(val reason: String? = null, val maxEntries: Int? = null)

@Serializable
private data class WireError(val error: String? = null, val code: String? = null, val details: WireErrorDetails? = null)

@Serializable
private data class WireUpsertRequest(val term: String, val source: String? = null)

@Serializable
private data class WireSettingsPatchRequest(val enabled: Boolean? = null, val autoLearnEnabled: Boolean? = null)

/** Why a dictionary request failed, in the terms the UI shows. */
@RaftCoreInternalApi
sealed interface VoiceDictationDictionaryFailure {
    val traceId: String?

    /** `400 invalid_term`: show the reason's localized copy. */
    data class InvalidTerm(val reason: VoiceDictationDictionaryInvalidReason, override val traceId: String?) :
        VoiceDictationDictionaryFailure

    /** `409 dictionary_limit_reached`. */
    data class LimitReached(val maxEntries: Int?, override val traceId: String?) : VoiceDictationDictionaryFailure

    /** `409 auto_learn_disabled`: a `learned` write while the account's auto-learn is off. */
    data class AutoLearnDisabled(override val traceId: String?) : VoiceDictationDictionaryFailure

    /** `404 voice_dictation_dictionary_disabled`: the flag is off for this user/server. */
    data class Disabled(override val traceId: String?) : VoiceDictationDictionaryFailure

    /** `404 dictionary_entry_not_found`. */
    data class NotFound(override val traceId: String?) : VoiceDictationDictionaryFailure

    /** `429 dictionary_rate_limited`. */
    data class RateLimited(override val traceId: String?) : VoiceDictationDictionaryFailure

    /** Anything else (network, 5xx, an unreadable body). */
    data class Failed(val code: String, val serverMessage: String?, override val traceId: String?) :
        VoiceDictationDictionaryFailure
}

@RaftCoreInternalApi
sealed interface VoiceDictationDictionaryResult<out T> {
    data class Ok<T>(val value: T) : VoiceDictationDictionaryResult<T>

    data class Err(val failure: VoiceDictationDictionaryFailure) : VoiceDictationDictionaryResult<Nothing>
}

@RaftCoreInternalApi
data class VoiceDictationDictionaryUpsert(val entry: VoiceDictationDictionaryEntry, val created: Boolean)

/** Parses `GET /api/voice/dictation/dictionary`; rows decode one by one (an unreadable row is logged and skipped). */
@RaftCoreInternalApi
fun parseVoiceDictationDictionarySnapshot(bodyText: String): VoiceDictationDictionarySnapshot? {
    val wire =
        runCatching { voiceDictationDictionaryJson.decodeFromString(WireDictionaryResponse.serializer(), bodyText) }
            .getOrNull() ?: return null
    val entries =
        wire.entries.mapIndexedNotNull { index, element: JsonElement ->
            runCatching { voiceDictationDictionaryJson.decodeFromJsonElement(VoiceDictationDictionaryEntry.serializer(), element) }
                .getOrNull()
                ?.takeIf { it.id.isNotBlank() && it.term.isNotEmpty() }
                ?: run {
                    reportProjectionRowDropped(source = "voice_dictation_dictionary", reason = "entry_unreadable", index = index)
                    null
                }
        }
    // The server sent rows and none decoded: an error, not an empty dictionary.
    if (wire.entries.isNotEmpty() && entries.isEmpty()) return null
    return VoiceDictationDictionarySnapshot(settings = wire.settings, entries = entries, limits = wire.limits)
}

@RaftCoreInternalApi
fun parseVoiceDictationDictionaryUpsert(bodyText: String): VoiceDictationDictionaryUpsert? =
    runCatching { voiceDictationDictionaryJson.decodeFromString(WireUpsertResponse.serializer(), bodyText) }
        .getOrNull()
        ?.let { VoiceDictationDictionaryUpsert(entry = it.entry, created = it.created) }

@RaftCoreInternalApi
fun parseVoiceDictationDictionarySettings(bodyText: String): VoiceDictationDictionarySettings? =
    runCatching { voiceDictationDictionaryJson.decodeFromString(WireSettingsResponse.serializer(), bodyText) }
        .getOrNull()
        ?.settings

/** Maps a non-2xx dictionary response to a [VoiceDictationDictionaryFailure]. */
@RaftCoreInternalApi
fun parseVoiceDictationDictionaryFailure(response: HomeNetworkResponse): VoiceDictationDictionaryFailure {
    val traceId = response.traceId
    val body = response.errorBodyText ?: response.bodyText
    val wire = body?.let { runCatching { voiceDictationDictionaryJson.decodeFromString(WireError.serializer(), it) }.getOrNull() }
    return when (wire?.code) {
        "invalid_term" ->
            VoiceDictationDictionaryInvalidReason.fromWire(wire.details?.reason)
                ?.let { VoiceDictationDictionaryFailure.InvalidTerm(it, traceId) }
                ?: VoiceDictationDictionaryFailure.Failed("invalid_term", wire.error, traceId)
        "dictionary_limit_reached" -> VoiceDictationDictionaryFailure.LimitReached(wire.details?.maxEntries, traceId)
        "auto_learn_disabled" -> VoiceDictationDictionaryFailure.AutoLearnDisabled(traceId)
        "voice_dictation_dictionary_disabled" -> VoiceDictationDictionaryFailure.Disabled(traceId)
        "dictionary_entry_not_found" -> VoiceDictationDictionaryFailure.NotFound(traceId)
        "dictionary_rate_limited" -> VoiceDictationDictionaryFailure.RateLimited(traceId)
        else ->
            VoiceDictationDictionaryFailure.Failed(
                code = wire?.code ?: "http_${response.code}",
                serverMessage = wire?.error,
                traceId = traceId,
            )
    }
}

@RaftCoreInternalApi
fun buildVoiceDictationDictionaryUpsertBody(term: String, source: String?): String =
    voiceDictationDictionaryJson.encodeToString(WireUpsertRequest.serializer(), WireUpsertRequest(term = term, source = source))

@RaftCoreInternalApi
fun buildVoiceDictationDictionarySettingsPatchBody(enabled: Boolean?, autoLearnEnabled: Boolean?): String =
    voiceDictationDictionaryJson.encodeToString(
        WireSettingsPatchRequest.serializer(),
        WireSettingsPatchRequest(enabled = enabled, autoLearnEnabled = autoLearnEnabled),
    )

@RaftCoreInternalApi
interface VoiceDictationDictionaryApi {
    suspend fun load(priority: DataRequestPriority): VoiceDictationDictionaryResult<VoiceDictationDictionarySnapshot>

    suspend fun upsert(term: String, source: String, flagServerId: ServerId?): VoiceDictationDictionaryResult<VoiceDictationDictionaryUpsert>

    suspend fun delete(entryId: String): VoiceDictationDictionaryResult<Unit>

    suspend fun clear(): VoiceDictationDictionaryResult<Unit>

    suspend fun patchSettings(
        enabled: Boolean?,
        autoLearnEnabled: Boolean?,
        flagServerId: ServerId?,
    ): VoiceDictationDictionaryResult<VoiceDictationDictionarySettings>
}

@RaftCoreInternalApi
class VoiceDictationDictionaryNetworkApi(
    private val networkClient: RaftNetworkClient,
) : VoiceDictationDictionaryApi {
    override suspend fun load(priority: DataRequestPriority): VoiceDictationDictionaryResult<VoiceDictationDictionarySnapshot> {
        val response = transport { networkClient.requestAccountScoped(priority = priority, path = VOICE_DICTATION_DICTIONARY_PATH) }
        if (!response.isSuccessful) return VoiceDictationDictionaryResult.Err(parseVoiceDictationDictionaryFailure(response))
        return response.bodyText?.let(::parseVoiceDictationDictionarySnapshot)
            ?.let { VoiceDictationDictionaryResult.Ok(it) }
            ?: unreadable(response)
    }

    override suspend fun upsert(
        term: String,
        source: String,
        flagServerId: ServerId?,
    ): VoiceDictationDictionaryResult<VoiceDictationDictionaryUpsert> {
        val body = buildVoiceDictationDictionaryUpsertBody(term, source)
        val response = transport { serverBound(method = "POST", path = VOICE_DICTATION_DICTIONARY_PATH, body = body, serverId = flagServerId) }
        if (!response.isSuccessful) return VoiceDictationDictionaryResult.Err(parseVoiceDictationDictionaryFailure(response))
        return response.bodyText?.let(::parseVoiceDictationDictionaryUpsert)
            ?.let { VoiceDictationDictionaryResult.Ok(it) }
            ?: unreadable(response)
    }

    override suspend fun delete(entryId: String): VoiceDictationDictionaryResult<Unit> {
        val response =
            transport {
                networkClient.requestAccountScoped(
                    priority = DataRequestPriority.Foreground,
                    path = "$VOICE_DICTATION_DICTIONARY_PATH/${entryId.trim()}",
                    method = "DELETE",
                )
            }
        return if (response.isSuccessful) {
            VoiceDictationDictionaryResult.Ok(Unit)
        } else {
            VoiceDictationDictionaryResult.Err(parseVoiceDictationDictionaryFailure(response))
        }
    }

    override suspend fun clear(): VoiceDictationDictionaryResult<Unit> {
        val response =
            transport {
                networkClient.requestAccountScoped(
                    priority = DataRequestPriority.Foreground,
                    path = VOICE_DICTATION_DICTIONARY_PATH,
                    method = "DELETE",
                )
            }
        return if (response.isSuccessful) {
            VoiceDictationDictionaryResult.Ok(Unit)
        } else {
            VoiceDictationDictionaryResult.Err(parseVoiceDictationDictionaryFailure(response))
        }
    }

    override suspend fun patchSettings(
        enabled: Boolean?,
        autoLearnEnabled: Boolean?,
        flagServerId: ServerId?,
    ): VoiceDictationDictionaryResult<VoiceDictationDictionarySettings> {
        val body = buildVoiceDictationDictionarySettingsPatchBody(enabled, autoLearnEnabled)
        val response =
            transport { serverBound(method = "PATCH", path = "$VOICE_DICTATION_DICTIONARY_PATH/settings", body = body, serverId = flagServerId) }
        if (!response.isSuccessful) return VoiceDictationDictionaryResult.Err(parseVoiceDictationDictionaryFailure(response))
        return response.bodyText?.let(::parseVoiceDictationDictionarySettings)
            ?.let { VoiceDictationDictionaryResult.Ok(it) }
            ?: unreadable(response)
    }

    private suspend fun serverBound(method: String, path: String, body: String, serverId: ServerId?): HomeNetworkResponse =
        if (serverId != null) {
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = path,
                method = method,
                serverIdOverride = serverId,
                bodyText = body,
            )
        } else {
            networkClient.requestAccountScoped(priority = DataRequestPriority.Foreground, path = path, method = method, bodyText = body)
        }

    private suspend fun transport(block: suspend () -> HomeNetworkResponse): HomeNetworkResponse =
        runCatchingPreservingCancellation { block() }
            .getOrElse { HomeNetworkResponse(code = 0, bodyText = null, transportDiagnostics = it::class.simpleName) }

    private fun unreadable(response: HomeNetworkResponse): VoiceDictationDictionaryResult<Nothing> =
        VoiceDictationDictionaryResult.Err(
            VoiceDictationDictionaryFailure.Failed(code = "unreadable_response", serverMessage = null, traceId = response.traceId),
        )
}
