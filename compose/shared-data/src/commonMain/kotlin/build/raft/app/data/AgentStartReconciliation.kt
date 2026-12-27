package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.isRaftHandleCodePoint
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId

/**
 * True when live activity reports the agent process is running (not offline, disconnected,
 * or in runtime error). Used to reconcile uncertain Start timeouts (e.g. 504
 * `machine_affinity_replay_timeout`) when the Computer acknowledged the start anyway
 * (web `isAgentLiveRunningActivity`, botiverse/slock #19512 / #triage:#922).
 */
@RaftCoreInternalApi fun isAgentLiveRunningActivity(status: AgentStatus?): Boolean =
    status == AgentStatus.Online || status == AgentStatus.Working || status == AgentStatus.Thinking

/** Wire-string overload of [isAgentLiveRunningActivity] (`"online"`, `"working"`, `"thinking"`). */
@RaftCoreInternalApi fun isAgentLiveRunningActivityWire(activity: String?): Boolean =
    isAgentLiveRunningActivity(AgentStatus.fromAgentActivityWireValue(activity))

/**
 * True when a failed Start result is an explicit client/server refusal (HTTP 4xx, permission
 * blocker, or local single-flight guard) rather than an uncertain 5xx/transport timeout.
 * Explicit 4xx refusals always surface even if live activity reports the agent running.
 */
@RaftCoreInternalApi fun DataResult<*>.isExplicitAgentStartRefusal(): Boolean =
    when (this) {
        is DataResult.NoPermission -> true
        is DataResult.Empty -> true
        is DataResult.Error -> error.isExplicitAgentStartRefusal()
        is DataResult.Content -> false
    }

/** See [DataResult.isExplicitAgentStartRefusal]. */
@RaftCoreInternalApi fun ScreenError.isExplicitAgentStartRefusal(): Boolean {
    httpStatus?.let { status -> return status in 400..499 }
    val normalizedCode = code.trim().lowercase()
    if (
        normalizedCode == "second_factor_required" ||
        normalizedCode == "agent_start_in_flight" ||
        normalizedCode == "auth_required" ||
        normalizedCode == "auth_session" ||
        normalizedCode == "unauthenticated" ||
        normalizedCode == "server_forbidden"
    ) {
        return true
    }
    if (normalizedCode.startsWith("http_")) {
        val parsed = normalizedCode.removePrefix("http_").toIntOrNull()
        if (parsed != null) return parsed in 400..499
    }
    return when (serverCode?.trim()?.lowercase()) {
        "machine_offline", "machine_unassigned", "computer_access_revoked" -> true
        else -> false
    }
}

/**
 * Reconciles an uncertain Start failure (e.g. 504 `machine_affinity_replay_timeout` or other
 * non-4xx transport timeout) as succeeded when live activity already reports the agent running
 * (`Online`, `Working`, or `Thinking`). Explicit 4xx refusals and offline failures pass through
 * unchanged (web `agentStore.startAgent`, botiverse/slock #19512 / #triage:#922).
 */
@RaftCoreInternalApi fun reconcileAgentStartResult(
    agentId: MemberId,
    result: DataResult<AgentLifecycleActionResult>,
    liveActivity: AgentStatus?,
): DataResult<AgentLifecycleActionResult> {
    if (result is DataResult.Content && result.data.success) return result
    if (result.isExplicitAgentStartRefusal()) return result
    if (!isAgentLiveRunningActivity(liveActivity)) return result
    return DataResult.Content(
        AgentLifecycleActionResult(
            agentId = agentId,
            success = true,
            action = "start",
        )
    )
}

/** [ScreenError.serverFields] key set to `"true"` when `POST /agents/:id/start` refused `409 machine_offline` with `startPending: true` (slock #20235). */
@RaftCoreInternalApi const val AGENT_START_PENDING_SERVER_FIELD = "startPending"

/** True when the refusal code is `machine_offline` (web `isMachineOfflineError`). */
@RaftCoreInternalApi fun ScreenError.isMachineOfflineRefusal(): Boolean =
    serverCode?.trim()?.lowercase() == "machine_offline" || code.trim().lowercase() == "machine_offline"

/**
 * Web `isStartPendingRefusal` (`utils/machineOfflineError.ts`, slock #20235):
 * true when `POST /agents/:id/start` returned `409 machine_offline` with `startPending: true`,
 * meaning the server asked the Cloud Computer to wake and will carry out this Start once up.
 */
@RaftCoreInternalApi fun ScreenError.isStartPendingRefusal(): Boolean =
    isMachineOfflineRefusal() &&
        (httpStatus == null || httpStatus == 409) &&
        serverFields[AGENT_START_PENDING_SERVER_FIELD] == "true"

private const val RefusalSentenceMaxChars = 500

/**
 * Web `refusalSentenceOf(err)` (`packages/web/src/utils/apiErrorResponse.ts` +
 * `packages/shared/src/refusal.ts` `showableRefusalSentence`): returns the server's human-readable
 * refusal sentence ONLY for explicit non-401 4xx refusals when it passes showability checks
 * (single line, at most 500 chars, contains whitespace, no CLI command/flag, no control/bidi
 * characters on the raw string, not HTML or stack trace). Returns null for 5xx, 401, transport
 * timeouts, bare codes, or unshowable text so callers keep their localized fallback.
 */
/**
 * Mirrors `showableRefusalSentence` in `botiverse/slock` `packages/shared/src/refusal.ts` without
 * Regex Unicode property escapes (which crash Kotlin/Native on iOS): accepts a single-line human
 * sentence of at most 500 chars with whitespace and no control / line-break / bidi / CLI-command
 * characters on the raw string, rejecting bare error codes, HTML pages, and stack traces.
 */
@RaftCoreInternalApi fun showableRefusalSentence(raw: String?): String? {
    if (raw == null) return null
    if (raw.any { isUnshowableRefusalChar(it) }) return null
    val sentence = usableServerRefusalMessage(raw) ?: return null
    if (sentence.length > RefusalSentenceMaxChars) return null
    if (!sentence.any { it.isWhitespace() }) return null
    if (containsRefusalCliCommandOrFlag(sentence)) return null
    return sentence
}

@RaftCoreInternalApi fun ScreenError.agentLifecycleRefusalSentenceOrNull(): String? {
    if (!isExplicitAgentStartRefusal()) return null
    if (httpStatus == 401 || isAuthSessionError()) return null
    if (code.trim().lowercase() == "agent_start_in_flight") return null
    return showableRefusalSentence(serverMessage)
}

/**
 * Matches web `REFUSAL_COMMAND_PATTERN = /(^|[^\p{L}\p{N}_@.-])raft [a-z]|(^|[\s`'"(])--[a-z]/u`
 * without Regex Unicode property escapes (which crash Kotlin/Native on iOS).
 */
private fun containsRefusalCliCommandOrFlag(sentence: String): Boolean {
    var search = 0
    while (true) {
        val idx = sentence.indexOf("raft ", startIndex = search)
        if (idx < 0) break
        if (idx + 5 < sentence.length && sentence[idx + 5] in 'a'..'z') {
            val boundary =
                if (idx == 0) {
                    true
                } else {
                    val prevCp = codePointBefore(sentence, idx)
                    !prevCp.isRaftHandleCodePoint() && prevCp != '@'.code && prevCp != '.'.code
                }
            if (boundary) return true
        }
        search = idx + 1
    }
    search = 0
    while (true) {
        val idx = sentence.indexOf("--", startIndex = search)
        if (idx < 0) break
        if (idx + 2 < sentence.length && sentence[idx + 2] in 'a'..'z') {
            val boundary =
                idx == 0 ||
                    sentence[idx - 1].isWhitespace() ||
                    sentence[idx - 1] in "`'\"("
            if (boundary) return true
        }
        search = idx + 1
    }
    return false
}

private fun codePointBefore(text: String, index: Int): Int {
    val last = text[index - 1]
    if (last.isLowSurrogate() && index >= 2 && text[index - 2].isHighSurrogate()) {
        return 0x10000 + ((text[index - 2].code - 0xD800) shl 10) + (last.code - 0xDC00)
    }
    return last.code
}

private fun isUnshowableRefusalChar(ch: Char): Boolean {
    val code = ch.code
    if (code <= 0x1F || code in 0x7F..0x9F) return true
    if (code == 0x2028 || code == 0x2029) return true
    if (code in 0x202A..0x202E || code in 0x2066..0x2069) return true
    return false
}
