package build.raft.app.base

/**
 * Zero-PII sanitizer contract for `BridgeModule.performanceMarker` payloads that may be persisted
 * to local diagnostics bundles (`raft-diagnostics.jsonl` on iOS, `RaftPerformanceDiagnostics` on
 * Android) and uploaded with user feedback.
 *
 * Rules:
 * - Only explicitly allowlisted metadata keys are retained; unknown keys (including raw IDs such
 *   as `serverId`, titles, or free-form strings) are dropped.
 * - Allowlisted values must be non-negative ASCII integers, booleans (`"true"`/`"false"`), or
 *   members of a finite closed set. Values outside the expected type/set (e.g. a server UUID
 *   passed in `from`/`to`) are dropped.
 * - `sceneId` is restricted to `<route>` or `<route>:(unknown|none|<1..8 hex>)`, guaranteeing raw
 *   thread/channel/server identifiers never reach diagnostics logs.
 */
internal object RaftPerformanceMarkerContract {
    private val SAFE_TOKEN_REGEX = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private val NON_NEGATIVE_INT_REGEX = Regex("^[0-9]{1,12}$")
    private val SHORT_HEX_HASH_REGEX = Regex("^[0-9a-f]{1,8}$")

    private val NUMERIC_KEYS: Set<String> =
        setOf(
            "network_ms",
            "recompose_layout_ms",
            "queryLen",
            "messages",
            "attempt",
            "tasks",
            "channels",
            "attachments",
            "bodyLength",
            "httpCode",
            "errorBytes",
            "generation",
            "reconcileGeneration",
            "width",
            "height",
            "budgetMs",
            "layoutBudgetMs",
            "drawBudgetMs",
        )

    private val BOOLEAN_KEYS: Set<String> =
        setOf(
            "refresh",
            "anchor",
            "primaryTab",
            "visitedBefore",
            "hasSnapshot",
            "refreshing",
            "activeThread",
            "asTask",
            "hasText",
            "withinBudget",
            "layoutWithinBudget",
            "drawWithinBudget",
        )

    private val RESULT_VALUES: Set<String> =
        setOf(
            "ok",
            "empty",
            "error",
            "success",
            "failure",
            "failed",
            "exception",
            "cancelled",
            "timeout",
            "aborted",
            "retry",
            "skipped",
            "cached",
            "network",
        )

    private val STATUS_VALUES: Set<String> =
        setOf(
            "ready",
            "loading",
            "empty",
            "error",
            "failed",
            "idle",
            "unknown",
            "cached",
            "stale",
            "offline",
            "rendered",
        )

    private val KIND_VALUES: Set<String> =
        setOf(
            "channel",
            "dm",
            "thread",
            "task",
            "agent_dm",
            "group_dm",
        )

    private val TAB_VALUES: Set<String> =
        setOf(
            "home",
            "tasks",
            "activity",
            "agents",
            "settings",
            "search",
            "members",
            "more",
            "dm",
            "inbox",
            "channels",
            "discover",
            "profile",
            "workspace",
            "notes",
            "artifacts",
        )

    private val CLOSED_SET_KEYS: Map<String, Set<String>> =
        mapOf(
            "result" to RESULT_VALUES,
            "status" to STATUS_VALUES,
            "kind" to KIND_VALUES,
            "tab" to TAB_VALUES,
            "from" to TAB_VALUES,
            "to" to TAB_VALUES,
        )

    fun sanitizeToken(raw: String?, fallback: String): String {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed.isNotEmpty() && SAFE_TOKEN_REGEX.matches(trimmed)) trimmed else fallback
    }

    fun sanitizeThreadHash(raw: String?): String {
        val trimmed = raw?.trim()?.lowercase().orEmpty()
        return if (trimmed == "unknown" || trimmed == "none" || SHORT_HEX_HASH_REGEX.matches(trimmed)) {
            trimmed
        } else {
            "unknown"
        }
    }

    /**
     * Accepts only `<safeRoute>` or `<safeRoute>:(unknown|none|<1..8 lowercase hex>)`.
     * Any arbitrary/UUID `sceneId` falls back to `fallbackSceneId` (typically `<safeRoute>:<hash>`
     * or `<safeRoute>`).
     */
    fun sanitizeSceneId(
        rawSceneId: String?,
        safeRoute: String,
        fallbackSceneId: String = safeRoute,
    ): String {
        val trimmed = rawSceneId?.trim().orEmpty()
        if (trimmed.isEmpty()) return fallbackSceneId
        if (trimmed == safeRoute) return trimmed
        val prefix = "$safeRoute:"
        if (trimmed.startsWith(prefix)) {
            val suffix = trimmed.removePrefix(prefix)
            if (suffix == "unknown" || suffix == "none" || SHORT_HEX_HASH_REGEX.matches(suffix)) {
                return trimmed
            }
        }
        return fallbackSceneId
    }

    /**
     * Filters `metadata` through the strict key allowlist and value-type / closed-set validators.
     * Keys not in the allowlist or values outside their allowed type/closed set are dropped.
     */
    fun sanitizeMetadata(metadata: Map<String, String>): Map<String, String> {
        if (metadata.isEmpty()) return emptyMap()
        val sanitized = LinkedHashMap<String, String>(metadata.size)
        for ((rawKey, rawValue) in metadata) {
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isEmpty() || value.isEmpty()) continue
            val acceptedValue = validateValue(key, value) ?: continue
            sanitized[key] = acceptedValue
        }
        return sanitized
    }

    private fun validateValue(key: String, value: String): String? {
        if (key in NUMERIC_KEYS) {
            return value.takeIf { NON_NEGATIVE_INT_REGEX.matches(it) }
        }
        if (key in BOOLEAN_KEYS) {
            val lower = value.lowercase()
            return lower.takeIf { it == "true" || it == "false" }
        }
        val allowedSet = CLOSED_SET_KEYS[key] ?: return null
        val lower = value.lowercase()
        return lower.takeIf { it in allowedSet }
    }
}
