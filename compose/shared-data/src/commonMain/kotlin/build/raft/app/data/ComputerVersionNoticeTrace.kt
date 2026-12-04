package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * `slock.computer.version_notice` — whether the reinstall notice at the top of a Computer's detail
 * page (`RaftComputerVersionNotice`, tier `reinstall`: the server refused this Computer at connect
 * within the 7-day refusal window for being below the version floor, or for reporting no version)
 * is seen and acted on (`#proj-raft-computer:#148`, web `slock #18135`, `utils/computerVersionNoticeTrace.ts`).
 *
 * Sent through [RaftClientTraceEvents] (`/api/web-traces`), where the trace-upload worker sets the
 * server resource attribute `slock.server_id` and [raftClientTraceDefaultAttrs] adds
 * `clientPlatform` (`android` / `ios`), `appVersion`, and `app_build`. Privacy mode suppresses it
 * like all client trace telemetry.
 *
 * Fields:
 *   step              `shown` | `action`
 *   machine_id        the Computer's id, raw, only when UUID-shaped; otherwise omitted (Q8 exception)
 *   computer_version  the version it was refused with, when known and version-shaped; omitted otherwise
 *   reason            `computer_version_unsupported` | `computer_version_unknown`
 *   can_manage        whether this person gets the commands (non-managers are only asked to get an admin)
 *   action            `action` only: `copy_command` | `install_guide`
 *
 * `shown` goes once per session per Computer, however often the notice recomposes or is reopened,
 * with the first render's values. Only the `reinstall` tier reports; the `upgrade` tier (including
 * its manual install fallback) reports nothing.
 */
@RaftCoreInternalApi const val RaftComputerVersionNoticeTraceName = "slock.computer.version_notice"

@RaftCoreInternalApi enum class ComputerVersionNoticeAction(val wireValue: String) {
    CopyCommand("copy_command"),
    InstallGuide("install_guide"),
}

@RaftCoreInternalApi data class ComputerVersionNoticeContext(
    val machineId: String,
    val computerVersion: String?,
    val reason: String,
    val canManage: Boolean,
)

private val ComputerVersionNoticeUuidRegex =
    Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", RegexOption.IGNORE_CASE)

private val ComputerVersionNoticeVersionRegex =
    Regex("^v?\\d{1,6}\\.\\d{1,6}\\.\\d{1,6}(?:[-+][0-9A-Za-z.-]{1,40})?$")

@RaftCoreInternalApi fun computerVersionNoticeTraceAttrs(
    step: String,
    context: ComputerVersionNoticeContext,
    action: ComputerVersionNoticeAction? = null,
): JsonObject =
    JsonObject(
        buildMap {
            put("step", JsonPrimitive(step))
            if (action != null) {
                put("action", JsonPrimitive(action.wireValue))
            }
            // Q8 exception (RFC 040 §4; Tenny, privacy owner, #proj-raft-computer:#148
            // afd685ec): `machine_id` may go raw on slock.computer.version_notice only,
            // and only UUID-shaped. Never add the Computer's name, hostname, path or
            // owner (or any other id) to this event without a new ruling.
            if (ComputerVersionNoticeUuidRegex.matches(context.machineId)) {
                put("machine_id", JsonPrimitive(context.machineId.lowercase()))
            }
            val version = context.computerVersion
            if (version != null && ComputerVersionNoticeVersionRegex.matches(version)) {
                put("computer_version", JsonPrimitive(version))
            }
            put("reason", JsonPrimitive(context.reason))
            put("can_manage", JsonPrimitive(context.canManage))
        },
    )

private typealias ComputerVersionNoticeEmitter = (serverId: String, name: String, attrs: JsonObject) -> Unit

/** Process-wide emitter and per-session `shown` deduplication for `slock.computer.version_notice`. */
@RaftCoreInternalApi object RaftComputerVersionNoticeTrace {
    private val lock = SynchronizedObject()
    private val shownThisSession = HashSet<String>()
    private val defaultEmitter: ComputerVersionNoticeEmitter = { serverId, _, attrs ->
        RaftClientTraceEvents.emitComputerVersionNotice(serverId, attrs)
    }
    private var emitter: ComputerVersionNoticeEmitter = defaultEmitter

    /** Test seam: replace the sink; null restores [RaftClientTraceEvents.emitComputerVersionNotice]. */
    @RaftCoreInternalApi fun setEmitterForTest(next: ComputerVersionNoticeEmitter?) {
        synchronized(lock) {
            emitter = next ?: defaultEmitter
        }
    }

    /** Clears which Computers' notices were reported shown (called on sign-out and in tests). */
    @RaftCoreInternalApi fun resetShown() {
        synchronized(lock) {
            shownThisSession.clear()
        }
    }

    /** The notice is on screen. Once per session per Computer. */
    @RaftCoreInternalApi fun reportShown(
        serverId: String?,
        context: ComputerVersionNoticeContext,
    ) {
        val server = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val key = "$server:${context.machineId.lowercase()}"
        val sink =
            synchronized(lock) {
                if (!shownThisSession.add(key)) return
                emitter
            }
        emitSafely(sink, server, computerVersionNoticeTraceAttrs(step = "shown", context = context))
    }

    /** The person took one of the notice's ways out (`copy_command` or `install_guide`). Every time. */
    @RaftCoreInternalApi fun reportAction(
        serverId: String?,
        context: ComputerVersionNoticeContext,
        action: ComputerVersionNoticeAction,
    ) {
        val server = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val sink = synchronized(lock) { emitter }
        emitSafely(sink, server, computerVersionNoticeTraceAttrs(step = "action", context = context, action = action))
    }

    private fun emitSafely(
        sink: ComputerVersionNoticeEmitter,
        serverId: String,
        attrs: JsonObject,
    ) {
        try {
            sink(serverId, RaftComputerVersionNoticeTraceName, attrs)
        } catch (_: Throwable) {
            // Reporting must never affect the notice.
        }
    }
}
