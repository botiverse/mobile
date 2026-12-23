package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.AgentBackgroundTaskBucket
import build.raft.app.model.AgentLiveWait
import build.raft.app.model.AgentLiveWaitBackground
import build.raft.app.model.AgentLiveWaitPhase
import build.raft.app.model.AgentStatus
import build.raft.app.network.raftDeviceMonotonicClockSnapshotOrNull
import build.raft.app.reportProjectionRowDropped
import build.raft.app.reportUnknownTypeDropped
import build.raft.app.strictProjectionDiagnosticsLogger
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * Wire contract of `liveWait`, verified against botiverse/slock #19834
 * 32964a7e362fed2ee3e7e4620b10a4eb935138bf:
 * - packages/shared/src/index.ts `AgentLiveWaitSnapshot`, `AgentLiveWaitPhase`;
 * - packages/server/src/services/liveWaitActivitySnapshot.ts (the limits below, and what makes a snapshot malformed);
 * - packages/server/src/services/agentOrchestrator.ts (the `agent:activity` push; when a phase or snapshot clears);
 * - packages/server/src/routes/agents.ts (`GET /agents`, `GET /agents/:id`).
 * `turnEnded` is from botiverse/slock #19859 9b17bcc55343, same files.
 */

/** Shared `AgentLiveWaitSnapshot` as the server sends it (`observedAtMs` exists on inbound frames only). */
@Serializable
private data class AgentLiveWaitWireDto(
    /** Read by its `kind` first: a newer kind may have any shape. */
    val phase: JsonElement? = null,
    val subagentsReported: Boolean,
    val background: AgentLiveWaitBackgroundWireDto? = null,
    /** Only ever `true`. As on the server, any other value drops this flag and not the snapshot. */
    val turnEnded: JsonElement? = null,
    val serverNowMs: Long,
)

@Serializable
private data class AgentLiveWaitToolPhaseWireDto(
    val toolName: String,
    val toolDetailKind: String,
    val callId: String? = null,
    val startedAtMs: Long,
    val openCount: Int,
    val outputUnreported: Boolean? = null,
    val quietSinceMs: Long? = null,
)

@Serializable
private data class AgentLiveWaitSincePhaseWireDto(
    val sinceMs: Long,
)

@Serializable
private data class AgentLiveWaitBackgroundWireDto(
    val subagents: AgentBackgroundTaskBucketWireDto? = null,
    val commands: AgentBackgroundTaskBucketWireDto? = null,
    val remoteTasks: AgentBackgroundTaskBucketWireDto? = null,
)

@Serializable
private data class AgentBackgroundTaskBucketWireDto(
    val count: Int,
    val oldestStartedAtMs: Long,
)

private val liveWaitJson = Json { ignoreUnknownKeys = true }

private const val LiveWaitSource = "agent_live_wait"

/** Server `MAX_TOOL_NAME_LENGTH`. */
private const val LiveWaitToolNameMaxLength = 128

/** Server `MAX_COUNT`. */
private const val LiveWaitMaxCount = 1_000_000

/** Server `PLAIN_CALL_ID_RE`: an opaque id only, so no command text or path can come in through it. */
private val LiveWaitPlainCallId = Regex("[A-Za-z0-9_.:-]{1,128}")

/** Shared detail kinds on which the server drops the whole snapshot, whatever the activity. */
private val LiveWaitEndingDetailKinds = setOf("stopped", "machine_disconnected")

/**
 * This device's monotonic clock for `liveWait` ages. It counts OS sleep where the platform can
 * (`TimeSource.Monotonic` does not on Android and iOS, so ages would lag after a sleep).
 */
@RaftCoreInternalApi fun agentLiveWaitNowMillis(): Long =
    raftDeviceMonotonicClockSnapshotOrNull()?.boottimeMs ?: raftForegroundGateNowMillis()

/**
 * The `liveWait` of one frame or REST row, or null: absent (an older server, nothing to wait on),
 * malformed (reported; only this field is dropped), or not valid for [activity] / [detailKind].
 *
 * As in the server's snapshot write: an offline, stopped or disconnected agent waits on nothing, and
 * outside a turn (any activity but working / thinking) only background work is left. An unknown phase
 * `kind` is no phase, and the rest is kept.
 */
@RaftCoreInternalApi fun parseAgentLiveWait(
    element: JsonElement?,
    activity: String?,
    detailKind: String?,
    monotonicNowMillis: () -> Long = ::agentLiveWaitNowMillis,
    diagnostics: (String) -> Unit = strictProjectionDiagnosticsLogger,
): AgentLiveWait? {
    if (element == null || element is JsonNull) return null
    val status = AgentStatus.fromAgentActivityWireValue(activity)
    val kind = detailKind?.trim()
    if (status == AgentStatus.Offline || kind in LiveWaitEndingDetailKinds) return null
    val parsed =
        try {
            liveWaitJson.decodeFromJsonElement(AgentLiveWaitWireDto.serializer(), element)
                .toDomain(monotonicNowMillis(), diagnostics)
        } catch (_: SerializationException) {
            reportProjectionRowDropped(LiveWaitSource, "decode_failed", diagnostics = diagnostics)
            return null
        } catch (_: IllegalArgumentException) {
            reportProjectionRowDropped(LiveWaitSource, "invalid_value", diagnostics = diagnostics)
            return null
        }
    if (status.isLiveWork()) return parsed
    return parsed.takeIf { it.background != null }?.copy(phase = null)
}

private fun AgentLiveWaitWireDto.toDomain(receivedAtMonotonicMs: Long, diagnostics: (String) -> Unit): AgentLiveWait {
    require(serverNowMs >= 0L)
    val sentPhase = phase?.takeIf { it !is JsonNull }
    val work = background?.toDomain()
    return AgentLiveWait(
        phase = sentPhase?.toLiveWaitPhase(diagnostics),
        subagentsReported = subagentsReported,
        background = work,
        // The server's own rule: a phase, also one this app does not know, is a turn still running.
        turnEnded = turnEnded == JsonPrimitive(true) && sentPhase == null && work != null,
        serverNowMs = serverNowMs,
        receivedAtMonotonicMs = receivedAtMonotonicMs,
    )
}

private fun JsonElement.toLiveWaitPhase(diagnostics: (String) -> Unit): AgentLiveWaitPhase? {
    val kind = ((this as? JsonObject)?.get("kind") as? JsonPrimitive)?.takeIf { it.isString }?.content
    require(!kind.isNullOrEmpty())
    return when (kind) {
        "tool" -> liveWaitJson.decodeFromJsonElement(AgentLiveWaitToolPhaseWireDto.serializer(), this).toDomain()
        "waiting_model" -> AgentLiveWaitPhase.WaitingModel(liveWaitSinceMs())
        "compacting" -> AgentLiveWaitPhase.Compacting(liveWaitSinceMs())
        "retrying" -> AgentLiveWaitPhase.Retrying(liveWaitSinceMs())
        else -> {
            reportUnknownTypeDropped(LiveWaitSource, "phase_kind", kind, fallback = "no_phase", diagnostics = diagnostics)
            null
        }
    }
}

private fun JsonElement.liveWaitSinceMs(): Long =
    liveWaitJson.decodeFromJsonElement(AgentLiveWaitSincePhaseWireDto.serializer(), this).sinceMs.also { require(it >= 0L) }

private fun AgentLiveWaitToolPhaseWireDto.toDomain(): AgentLiveWaitPhase.Tool {
    require(toolName.isNotEmpty() && toolName.length <= LiveWaitToolNameMaxLength)
    require(toolDetailKind.isNotEmpty())
    require(startedAtMs >= 0L && openCount in 1..LiveWaitMaxCount)
    val unreported = outputUnreported == true
    val quietSince = quietSinceMs.takeUnless { unreported }
    require(quietSince == null || quietSince >= startedAtMs)
    return AgentLiveWaitPhase.Tool(
        toolName = toolName,
        toolDetailKind = toolDetailKind,
        callId = callId?.takeIf(LiveWaitPlainCallId::matches),
        sinceMs = startedAtMs,
        openCount = openCount,
        outputUnreported = unreported,
        quietSinceMs = quietSince,
    )
}

private fun AgentLiveWaitBackgroundWireDto.toDomain(): AgentLiveWaitBackground? =
    AgentLiveWaitBackground(
        subagents = subagents?.toDomain(),
        commands = commands?.toDomain(),
        remoteTasks = remoteTasks?.toDomain(),
    ).takeIf { it != AgentLiveWaitBackground() }

private fun AgentBackgroundTaskBucketWireDto.toDomain(): AgentBackgroundTaskBucket {
    require(count in 1..LiveWaitMaxCount && oldestStartedAtMs >= 0L)
    return AgentBackgroundTaskBucket(count = count, oldestStartedAtMs = oldestStartedAtMs)
}
