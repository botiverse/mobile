package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlin.math.floor

/**
 * The compact quota line a machine/runtime picker shows under each option (design-system rule,
 * #proj-mobile 3e35629b): "Claude Max · 5 小时 已用 28% · 本周 已用 60%". Usage says what is used
 * (raft-ui 0.50, web #11855).
 *
 * - Only the 5-hour and the weekly window, always in that order; a missing one is left out.
 * - A used-up window reads "5 小时 已用完，3 小时后恢复" (without a reset time: "已用完"); one the
 *   account's credits carry reads "本周 已达上限 · 正在使用积分" (slock #15374).
 * - Per-model windows (Claude "Current week (Opus)", a Codex model bucket) stay in the full card.
 *
 * Window ids carry no "5h / week" meaning on the wire (the Computer derives them from a hash of
 * the label: slock `packages/daemon/src/runtimeAccountUsage/oarAdapter.ts` `windowId`), so the
 * windows are recognised by their label per provider ([runtimeQuotaWindowClass]); a provider
 * whose windows match neither falls back to its tightest other window under its raw label.
 *
 * Where the Server already picked the agent's windows (the migration targets' `usage`,
 * botiverse/slock #18719) the line shows them all instead ([summarizeRuntimeQuotaWindows]).
 */
@RaftCoreInternalApi enum class RuntimeQuotaWindowKind {
    FiveHour,
    Week
}

/** What a usage window is for the compact line. */
@RaftCoreInternalApi sealed interface RuntimeQuotaWindowClass {
    data class Known(val kind: RuntimeQuotaWindowKind) : RuntimeQuotaWindowClass

    /** Scoped to one model: only the full usage card shows it. */
    data object PerModel : RuntimeQuotaWindowClass

    /** Not recognised: shown under its raw label only when nothing is recognised. */
    data object Other : RuntimeQuotaWindowClass
}

private val fiveHourLabels =
    Regex("""^(5\s*h|5\s*-?\s*hours?|five[\s_-]*hours?|300\s*m(in(utes)?)?)(\s+(limit|window|usage))?$""")
private val weekLabels =
    Regex("""^(weekly|week|1\s+week|7\s*-?\s*days?|7\s*d|seven[\s_-]*days?)(\s+(limit|window|usage|included usage))?$""")

/**
 * How [label] of a [provider] window reads on the compact line. The labels are the ones
 * `@botiverse/oar` 0.69 writes (runtimes/<provider>/account-usage.js):
 * - Claude: "Current session" (5 h), "Current week (all models)"; any other
 *   "Current week (…)" is per model.
 * - Codex: "<bucket> · <duration>" or "<duration>" ("5 hours", "1 week"); the default bucket
 *   is "Codex", any other bucket is a model's (e.g. "GPT-5.3-Codex-Spark · 5 hours").
 * - Kimi: "5h limit", "Weekly limit".
 * - Grok: "Weekly included usage".
 * Any provider also matches the generic spellings ("5-hour", "5 hours", "Weekly", "7 days").
 */
@RaftCoreInternalApi fun runtimeQuotaWindowClass(provider: RuntimeAccountUsageProvider?, label: String): RuntimeQuotaWindowClass {
    val clean = label.trim().lowercase().replace(Regex("\\s+"), " ")
    when (provider) {
        RuntimeAccountUsageProvider.Claude -> {
            if (clean == "current session") return RuntimeQuotaWindowClass.Known(RuntimeQuotaWindowKind.FiveHour)
            if (clean == "current week (all models)") return RuntimeQuotaWindowClass.Known(RuntimeQuotaWindowKind.Week)
            if (clean.startsWith("current week (")) return RuntimeQuotaWindowClass.PerModel
        }
        RuntimeAccountUsageProvider.Codex -> {
            val separator = clean.lastIndexOf(" · ")
            if (separator >= 0) {
                val bucket = clean.substring(0, separator).trim()
                val duration = clean.substring(separator + 3).trim()
                if (bucket != "codex") return RuntimeQuotaWindowClass.PerModel
                return genericRuntimeQuotaWindowClass(duration)
            }
        }
        RuntimeAccountUsageProvider.Kimi, RuntimeAccountUsageProvider.Grok, RuntimeAccountUsageProvider.Antigravity, null -> Unit
    }
    return genericRuntimeQuotaWindowClass(clean)
}

private fun genericRuntimeQuotaWindowClass(clean: String): RuntimeQuotaWindowClass =
    when {
        fiveHourLabels.matches(clean) -> RuntimeQuotaWindowClass.Known(RuntimeQuotaWindowKind.FiveHour)
        weekLabels.matches(clean) -> RuntimeQuotaWindowClass.Known(RuntimeQuotaWindowKind.Week)
        else -> RuntimeQuotaWindowClass.Other
    }

/** One window on the line: its name, what is used, and whether it is used up. */
@RaftCoreInternalApi data class RuntimeQuotaSegment(
    /** Null: shown under [rawLabel] (the fallback when no window is recognised). */
    val kind: RuntimeQuotaWindowKind?,
    val rawLabel: String,
    val percentUsed: Int,
    val usedUp: Boolean,
    val resetsAt: String?,
    /** Used up, but the account runs on its credits (slock #15374): "Week limit reached · using credits". */
    val onCredits: Boolean = false,
)

/** The facts of a compact line; [formatRuntimeQuotaLine] turns them into text. */
@RaftCoreInternalApi data class RuntimeQuotaSummary(
    val provider: RuntimeAccountUsageProvider,
    val planLabel: String?,
    val segments: List<RuntimeQuotaSegment>,
    /** The account needs attention (signed out, unsupported, error) and has no window to show. */
    val attention: Boolean
)

/** Web `runtimeUsagePercentUsed`: whole percent used, JavaScript rounding (floor(x + 0.5)). */
@RaftCoreInternalApi fun runtimeQuotaPercentUsed(usedRatio: Double): Int = floor(usedRatio.coerceIn(0.0, 1.0) * 100.0 + 0.5).toInt()

/**
 * The compact line's facts for one runtime's usage [read], or null when there is nothing
 * trustworthy to say (no read, no snapshot yet, no account, no usable window).
 * Like the web's bulk dialog it reads the Computer's default account.
 */
@RaftCoreInternalApi fun summarizeRuntimeQuota(
    provider: RuntimeAccountUsageProvider,
    read: RuntimeAccountUsageRead?
): RuntimeQuotaSummary? {
    val available = read as? RuntimeAccountUsageRead.Available ?: return null
    // The Computer's default account, never an agent's own folder's (slock #15348).
    val account = defaultRuntimeUsageAccount(available.snapshot) ?: return null
    val plan = account.planLabel?.trim()?.takeIf { it.isNotEmpty() }
    val usable =
        account.windows.filter { window ->
            window.status != RuntimeAccountUsageWindowStatus.Unavailable && window.usedRatio != null
        }
    val classified = usable.map { it to runtimeQuotaWindowClass(provider, it.label) }
    val known =
        RuntimeQuotaWindowKind.entries.mapNotNull { kind ->
            classified.firstOrNull { (_, cls) -> cls == RuntimeQuotaWindowClass.Known(kind) }?.first?.toSegment(kind, account)
        }
    val segments =
        known.ifEmpty {
            // Nothing recognised: the tightest unrecognised window, under its own label.
            classified
                .filter { (_, cls) -> cls == RuntimeQuotaWindowClass.Other }
                .maxByOrNull { (window, _) -> window.usedRatio ?: 0.0 }
                ?.first
                ?.toSegment(kind = null, account = account)
                ?.let(::listOf)
                .orEmpty()
        }
    val healthy = account.health == RuntimeAccountUsageHealth.Ok || account.health == RuntimeAccountUsageHealth.RateLimited
    if (segments.isEmpty()) {
        return if (healthy) null else RuntimeQuotaSummary(provider, plan, emptyList(), attention = true)
    }
    return RuntimeQuotaSummary(provider, plan, segments, attention = false)
}

/**
 * The compact line's facts for an [account] whose windows are already the ones to show (web
 * `runtimeUsageWindowsLine`, botiverse/slock #18719: the migration targets' `usage`, picked by the
 * Server for the agent): every readable window, as given and in its order, none picked or dropped
 * by name (#wg-agent-migration:#46: Antigravity's "Gemini Models · Weekly"). A window
 * [runtimeQuotaWindowClass] recognises reads "5h" / "Week"; any other under the Computer's own
 * label. An account that needs attention (not `ok`, not rate limited, which its windows already
 * say) reads "needs attention"; a healthy one with no readable window has no line (null).
 */
@RaftCoreInternalApi fun summarizeRuntimeQuotaWindows(
    provider: RuntimeAccountUsageProvider,
    account: RuntimeAccountUsageAccount,
): RuntimeQuotaSummary? {
    val plan = account.planLabel?.trim()?.takeIf { it.isNotEmpty() }
    val attention = RuntimeQuotaSummary(provider, plan, emptyList(), attention = true)
    if (account.health != RuntimeAccountUsageHealth.Ok && account.health != RuntimeAccountUsageHealth.RateLimited) return attention
    val segments =
        account.windows
            .filter { it.status != RuntimeAccountUsageWindowStatus.Unavailable && it.usedRatio != null }
            .map { window ->
                val kind = (runtimeQuotaWindowClass(provider, window.label) as? RuntimeQuotaWindowClass.Known)?.kind
                window.toSegment(kind, account)
            }
    if (segments.isEmpty()) return if (account.health == RuntimeAccountUsageHealth.Ok) null else attention
    return RuntimeQuotaSummary(provider, plan, segments, attention = false)
}

private fun RuntimeAccountUsageWindow.toSegment(kind: RuntimeQuotaWindowKind?, account: RuntimeAccountUsageAccount): RuntimeQuotaSegment {
    val ratio = usedRatio ?: 0.0
    val usedUp = status == RuntimeAccountUsageWindowStatus.LimitReached || ratio >= 1.0
    return RuntimeQuotaSegment(
        kind = kind,
        rawLabel = label,
        percentUsed = if (usedUp) 100 else runtimeQuotaPercentUsed(ratio),
        usedUp = usedUp,
        resetsAt = resetsAt?.takeIf(::isPlausibleUsageResetAt),
        onCredits = usedUp && account.carriedByCredits(this),
    )
}

/** The localized words of a compact line; the picker builds it from MR strings. */
@RaftCoreInternalApi class RuntimeQuotaLineCopy(
    val fiveHour: String,
    val week: String,
    /** "5 小时 已用 28%": (window, "28%"). */
    val used: (window: String, percent: String) -> String,
    /** "5 小时 已用完，3 小时后恢复": (window, relative reset). */
    val usedUp: (window: String, reset: String) -> String,
    val usedUpNoReset: (window: String) -> String,
    /** "Claude Max · 需要处理": (plan). */
    val attention: (plan: String) -> String,
    /** "本周 已达上限 · 正在使用积分": (window); a full window the account's credits carry (slock #15374). */
    val onCredits: (window: String) -> String = usedUpNoReset,
)

/** The brand name a line starts with ("Claude Max"): never translated. */
@RaftCoreInternalApi fun RuntimeAccountUsageProvider.quotaBrand(): String =
    when (this) {
        RuntimeAccountUsageProvider.Claude -> "Claude"
        RuntimeAccountUsageProvider.Codex -> "Codex"
        RuntimeAccountUsageProvider.Kimi -> "Kimi"
        RuntimeAccountUsageProvider.Grok -> "Grok"
        RuntimeAccountUsageProvider.Antigravity -> "Antigravity"
    }

/** "Claude Max" from the provider and its plan ("max" reads "Max"); the brand alone with no plan. */
@RaftCoreInternalApi fun runtimeQuotaPlanName(provider: RuntimeAccountUsageProvider, planLabel: String?): String {
    val brand = provider.quotaBrand()
    // Web `formatRuntimePlanName` (slock #15557): known lowercase codes capitalised, any other name as sent.
    val shown = formatRuntimePlanName(planLabel) ?: return brand
    return if (shown.startsWith(brand, ignoreCase = true)) shown else "$brand $shown"
}

/** One piece of a compact line; [usedUp] marks a used-up window (drawn in `warning-strong`). */
@RaftCoreInternalApi data class RuntimeQuotaLinePart(val text: String, val usedUp: Boolean = false)

/**
 * The compact line in pieces: the plan, then each window ("5 小时 已用 28%"), or the plan's
 * "needs attention" alone. [resetLabel] turns a reset timestamp into its relative words
 * ("3 小时后"); null or blank drops the reset.
 */
@RaftCoreInternalApi fun runtimeQuotaLineParts(
    summary: RuntimeQuotaSummary,
    copy: RuntimeQuotaLineCopy,
    resetLabel: (String) -> String?
): List<RuntimeQuotaLinePart> {
    val plan = runtimeQuotaPlanName(summary.provider, summary.planLabel)
    if (summary.segments.isEmpty()) return listOf(RuntimeQuotaLinePart(copy.attention(plan)))
    val windows =
        summary.segments.map { segment ->
            val name =
                when (segment.kind) {
                    RuntimeQuotaWindowKind.FiveHour -> copy.fiveHour
                    RuntimeQuotaWindowKind.Week -> copy.week
                    null -> segment.rawLabel
                }
            if (segment.onCredits) {
                // Not drawn as used up: the account still runs.
                RuntimeQuotaLinePart(copy.onCredits(name))
            } else if (segment.usedUp) {
                val reset = segment.resetsAt?.let(resetLabel)?.trim()?.takeIf { it.isNotEmpty() }
                RuntimeQuotaLinePart(if (reset != null) copy.usedUp(name, reset) else copy.usedUpNoReset(name), usedUp = true)
            } else {
                RuntimeQuotaLinePart(copy.used(name, "${segment.percentUsed}%"))
            }
        }
    return listOf(RuntimeQuotaLinePart(plan)) + windows
}

/** The compact line as one string: "Claude Max · 5 小时 已用 28% · 本周 已用 60%" ([runtimeQuotaLineParts]). */
@RaftCoreInternalApi fun formatRuntimeQuotaLine(
    summary: RuntimeQuotaSummary,
    copy: RuntimeQuotaLineCopy,
    resetLabel: (String) -> String?
): String = runtimeQuotaLineParts(summary, copy, resetLabel).joinToString(" · ") { it.text }

/**
 * Web `canViewMachineRuntimeAccountUsage` (slock `packages/web/src/utils/
 * machineRuntimeUsageVisibility.ts`): the person who attached the Computer, its creator, or a
 * role with `editMachines` (owner / admin, `packages/shared/src/serverPermissions.ts`). The
 * server still answers 403 to anyone else; this only keeps pickers from asking.
 */
@RaftCoreInternalApi fun canViewMachineRuntimeAccountUsage(
    attachedByCurrentUser: Boolean,
    creatorId: String?,
    currentUserId: String?,
    canEditMachines: Boolean
): Boolean {
    val me = currentUserId?.trim()?.takeIf { it.isNotEmpty() }
    return attachedByCurrentUser || (me != null && creatorId?.trim() == me) || canEditMachines
}

/** Who is looking: the facts of [canViewMachineRuntimeAccountUsage] that are not the machine's. */
@RaftCoreInternalApi data class RuntimeAccountUsageViewer(
    val currentUserId: String?,
    val canEditMachines: Boolean
)

/** The viewer of [session]'s current server: owner and admin hold `editMachines`. */
@RaftCoreInternalApi fun runtimeAccountUsageViewerFor(session: StoredAuthSession?): RuntimeAccountUsageViewer? {
    val current = session ?: return null
    val serverId = current.currentServerId?.trim()?.takeIf { it.isNotEmpty() }
    val role = serverId?.let { id -> current.servers.firstOrNull { it.id == id }?.role?.trim()?.lowercase() }
    return RuntimeAccountUsageViewer(
        currentUserId = current.user.id,
        canEditMachines = role == "owner" || role == "admin"
    )
}
