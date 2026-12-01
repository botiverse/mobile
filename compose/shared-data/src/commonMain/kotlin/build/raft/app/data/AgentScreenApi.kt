package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Bottega agent Screen view wire contract (`#wg-mobile-sync:#406`, botiverse/slock
 * `#17565`/`#17694`/`#17699`/`#17702`, `packages/shared/src/agentScreen.ts`,
 * `docs/contracts/agent-screen.md`).
 *
 * `GET /api/agents/:id/screen` returns `{ status: "none" }` or `{ status: "known", screen, receivedAt }`.
 * Any reply in another shape (for example a v1 text reply during a rolling deploy or rollback) is
 * rejected as `null` so the caller treats it as a failed read instead of crashing (`slock#17702`).
 */
@RaftCoreInternalApi const val AGENT_SCREEN_MAX_BYTES: Int = 256 * 1024
@RaftCoreInternalApi const val AGENT_SCREEN_MAX_WINDOWS: Int = 64
@RaftCoreInternalApi const val AGENT_SCREEN_MAX_NAME_CHARS: Int = 64
@RaftCoreInternalApi const val AGENT_SCREEN_MAX_LABEL_CHARS: Int = 512
@RaftCoreInternalApi const val AGENT_SCREEN_MAX_LINE_CHARS: Int = 4_000
/** How often the open Screen view polls `GET /api/agents/:id/screen` (`AGENT_SCREEN_POLL_MS`). */
@RaftCoreInternalApi const val AGENT_SCREEN_POLL_MS: Long = 10_000L

@RaftCoreInternalApi data class AgentScreenWindowCut(
    val at: Int,
    val lines: Int,
)

@RaftCoreInternalApi data class AgentScreenWindow(
    val id: String,
    val app: String,
    val title: String,
    val holding: String,
    val onScreen: Boolean,
    val focused: Boolean,
    val collapsed: Boolean = false,
    val changedAt: Long,
    val tokens: Long,
    val lines: List<String>,
    val cut: AgentScreenWindowCut? = null,
)

@RaftCoreInternalApi data class AgentScreenWire(
    val step: Long,
    val budget: Long,
    val promptTokens: Long,
    val windows: List<AgentScreenWindow>,
    val windowsLeftOut: Int? = null,
    val capturedAt: String,
)

@RaftCoreInternalApi sealed interface AgentScreenReadResponse {
    data object None : AgentScreenReadResponse

    data class Known(
        val screen: AgentScreenWire,
        val receivedAt: String,
    ) : AgentScreenReadResponse
}

private val agentScreenJson = Json { ignoreUnknownKeys = false }

private val AllowedScreenKeys = setOf("step", "budget", "promptTokens", "windows", "windowsLeftOut", "capturedAt")
private val AllowedWindowKeys =
    setOf("id", "app", "title", "holding", "onScreen", "focused", "collapsed", "changedAt", "tokens", "lines", "cut")
private val AllowedCutKeys = setOf("at", "lines")
private val IsoDatetimeWithOffsetRegex =
    Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$""")

/**
 * Strictly parses a 2xx `GET /api/agents/:id/screen` body (`safeParseAgentScreenReadResponse` in
 * `packages/shared/src/agentScreen.ts`, `slock#17702`). Returns null for any unexpected shape.
 */
@RaftCoreInternalApi fun parseSharedAgentScreenRead(bodyText: String): AgentScreenReadResponse? {
    val root = runCatching { agentScreenJson.parseToJsonElement(bodyText) as? JsonObject }.getOrNull() ?: return null
    val status = root.strictString("status") ?: return null
    if (status == "none") return AgentScreenReadResponse.None
    if (status != "known") return null
    val receivedAt = root.strictString("receivedAt")?.takeIf { it.isNotEmpty() } ?: return null
    val screenObj = root["screen"] as? JsonObject ?: return null
    val screen = parseAgentScreenWire(screenObj) ?: return null
    return AgentScreenReadResponse.Known(screen = screen, receivedAt = receivedAt)
}

private fun parseAgentScreenWire(obj: JsonObject): AgentScreenWire? {
    if (obj.toString().encodeToByteArray().size > AGENT_SCREEN_MAX_BYTES) return null
    if (!obj.keys.all { it in AllowedScreenKeys }) return null
    val step = obj.strictNonNegativeLong("step") ?: return null
    val budget = obj.strictNonNegativeLong("budget") ?: return null
    val promptTokens = obj.strictNonNegativeLong("promptTokens") ?: return null
    val capturedAt = obj.strictString("capturedAt") ?: return null
    if (!IsoDatetimeWithOffsetRegex.matches(capturedAt) || parseRaftTimestampEpochMillisOrNull(capturedAt) == null) return null
    val windowsLeftOut =
        if ("windowsLeftOut" in obj) {
            val raw = obj.strictNonNegativeLong("windowsLeftOut") ?: return null
            if (raw < 1L || raw > Int.MAX_VALUE.toLong()) return null
            raw.toInt()
        } else {
            null
        }
    val windowsArray = obj["windows"] as? JsonArray ?: return null
    if (windowsArray.size > AGENT_SCREEN_MAX_WINDOWS) return null
    val windows =
        windowsArray.map { element ->
            val winObj = element as? JsonObject ?: return null
            parseAgentScreenWindow(winObj) ?: return null
        }
    return AgentScreenWire(
        step = step,
        budget = budget,
        promptTokens = promptTokens,
        windows = windows,
        windowsLeftOut = windowsLeftOut,
        capturedAt = capturedAt,
    )
}

private fun parseAgentScreenWindow(obj: JsonObject): AgentScreenWindow? {
    if (!obj.keys.all { it in AllowedWindowKeys }) return null
    val id = obj.strictString("id")?.takeIf { it.isNotEmpty() && it.length <= AGENT_SCREEN_MAX_NAME_CHARS } ?: return null
    val app = obj.strictString("app")?.takeIf { it.isNotEmpty() && it.length <= AGENT_SCREEN_MAX_NAME_CHARS } ?: return null
    val title = obj.strictString("title")?.takeIf { it.length <= AGENT_SCREEN_MAX_LABEL_CHARS } ?: return null
    val holding = obj.strictString("holding")?.takeIf { it.length <= AGENT_SCREEN_MAX_LABEL_CHARS } ?: return null
    val onScreen = obj.strictBoolean("onScreen") ?: return null
    val focused = obj.strictBoolean("focused") ?: return null
    val collapsed =
        if ("collapsed" in obj) {
            obj.strictBoolean("collapsed") ?: return null
        } else {
            false
        }
    val changedAt = obj.strictNonNegativeLong("changedAt") ?: return null
    val tokens = obj.strictNonNegativeLong("tokens") ?: return null
    val linesArray = obj["lines"] as? JsonArray ?: return null
    val lines =
        linesArray.map { element ->
            val primitive = element as? JsonPrimitive ?: return null
            if (!primitive.isString) return null
            val text = primitive.content
            if (text.length > AGENT_SCREEN_MAX_LINE_CHARS + 1) return null
            text
        }
    val cut =
        if ("cut" in obj) {
            val cutObj = obj["cut"] as? JsonObject ?: return null
            if (!cutObj.keys.all { it in AllowedCutKeys }) return null
            val at = cutObj.strictNonNegativeLong("at") ?: return null
            val cutLines = cutObj.strictNonNegativeLong("lines") ?: return null
            if (at > Int.MAX_VALUE.toLong() || cutLines < 1L || cutLines > Int.MAX_VALUE.toLong()) return null
            AgentScreenWindowCut(at = at.toInt(), lines = cutLines.toInt())
        } else {
            null
        }
    return AgentScreenWindow(
        id = id,
        app = app,
        title = title,
        holding = holding,
        onScreen = onScreen,
        focused = focused,
        collapsed = collapsed,
        changedAt = changedAt,
        tokens = tokens,
        lines = lines,
        cut = cut,
    )
}

private fun JsonObject.strictString(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    return if (primitive.isString) primitive.content else null
}

private fun JsonObject.strictBoolean(key: String): Boolean? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.booleanOrNull
}

private fun JsonObject.strictNonNegativeLong(key: String): Long? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val raw = primitive.content
    // Reject floating-point literals (e.g. `1.5`); require integer JSON numbers.
    if (raw.contains('.') || raw.contains('e') || raw.contains('E')) return null
    val value = primitive.longOrNull ?: return null
    return value.takeIf { it >= 0L }
}
