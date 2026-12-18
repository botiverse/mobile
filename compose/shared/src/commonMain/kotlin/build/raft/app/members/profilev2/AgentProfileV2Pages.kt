package build.raft.app.members.profilev2

import build.raft.app.data.AGENT_PROFILE_V2_FEATURE_FLAG_KEY
import build.raft.app.data.AgentAppLoginLoadState
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.AgentRemindersLoadState
import build.raft.app.data.AgentSkillsState
import build.raft.app.members.reminders.ReminderRowSummary
import build.raft.app.members.reminders.reminderRowSummary
import build.raft.app.data.AgentUsageRange
import build.raft.app.data.AgentUsageResponse
import build.raft.app.data.AgentUsageSummary
import build.raft.app.data.AgentUsageView
import build.raft.app.data.RuntimeAccountUsageSnapshot
import build.raft.app.data.RuntimeAccountUsageWindow
import build.raft.app.data.RuntimeAccountUsageWindowStatus
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.chartAgentUsageTokens
import build.raft.app.data.formatAgentUsageTokens
import build.raft.app.data.claudeOAuthApps
import build.raft.app.data.isActiveGrant
import build.raft.app.data.raftSharedPreferenceStore
import build.raft.app.data.runtimeUsageAccountsForAgent
import build.raft.app.data.summarizeAgentUsage
import build.raft.app.members.MembersAgentDetailTab
import build.raft.app.members.serverOrderKey
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideMode
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.runtimeUsagePercentUsed

/**
 * Push-navigation sub-pages of the grouped Agent Profile v2 (`agent_profile_v2`,
 * botiverse/slock `features/agent/profile-v2/agentProfilePages.ts`).
 * Computer has no sub-page: it expands in place under Runs on ([AgentProfileV2RunsOn]).
 */
internal enum class AgentProfileV2Page(val tabKey: String) {
    Activity("activity"),
    Runtime("runtime"),
    Skills("skills"),
    Usage("usage"),
    Chat("chat"),
    Reminders("reminders"),
    Workspace("workspace"),
    Integrations("integrations"),
}

/**
 * Who sees which rows/pages on an agent's grouped profile (web `AgentProfileAccess`,
 * `agentProfilePages.ts`). Mirrors the tabbed profile's rights row for row.
 */
internal data class AgentProfileV2Access(
    val canViewPrivate: Boolean,
    val bounded: Boolean,
    val appManaged: Boolean,
    val archived: Boolean,
)

/**
 * The pages a viewer may open (web `visibleAgentProfilePages`, slock #19341/#19389).
 * A page someone cannot open has no row, and a group left with no rows is omitted.
 */
internal fun visibleAgentProfileV2Pages(access: AgentProfileV2Access): Set<AgentProfileV2Page> {
    if (access.appManaged) return emptySet()
    if (access.archived) {
        return if (access.canViewPrivate) setOf(AgentProfileV2Page.Workspace) else emptySet()
    }
    return buildSet {
        if (!access.bounded) add(AgentProfileV2Page.Runtime)
        if (access.canViewPrivate) {
            add(AgentProfileV2Page.Activity)
            add(AgentProfileV2Page.Skills)
            add(AgentProfileV2Page.Usage)
            add(AgentProfileV2Page.Chat)
            add(AgentProfileV2Page.Reminders)
            add(AgentProfileV2Page.Workspace)
            add(AgentProfileV2Page.Integrations)
        }
    }
}

/**
 * Maps an initial deep-link tab (`?agentTab=` / [MembersAgentDetailTab]) to an initial pushed
 * page when the viewer may open it; returns null for Profile or an inaccessible page.
 */
internal fun initialAgentProfileV2Page(
    initialTab: MembersAgentDetailTab?,
    visible: Set<AgentProfileV2Page>,
): AgentProfileV2Page? {
    val candidate =
        when (initialTab) {
            null, MembersAgentDetailTab.Profile -> null
            MembersAgentDetailTab.Activity -> AgentProfileV2Page.Activity
            MembersAgentDetailTab.Usage -> AgentProfileV2Page.Usage
            MembersAgentDetailTab.Chat -> AgentProfileV2Page.Chat
            MembersAgentDetailTab.Reminders -> AgentProfileV2Page.Reminders
            MembersAgentDetailTab.Workspace -> AgentProfileV2Page.Workspace
            MembersAgentDetailTab.Apps -> AgentProfileV2Page.Integrations
        }
    return candidate?.takeIf { it in visible }
}

/**
 * Maps a pushed page back to its legacy tab wire key for beside-column memory
 * (`LocalRaftProfileAgentTabReport`), or `"profile"` on the root page.
 */
internal fun AgentProfileV2Page?.toLegacyTabOrderKey(): String =
    when (this) {
        null -> MembersAgentDetailTab.Profile.serverOrderKey
        AgentProfileV2Page.Activity -> MembersAgentDetailTab.Activity.serverOrderKey
        AgentProfileV2Page.Usage -> MembersAgentDetailTab.Usage.serverOrderKey
        AgentProfileV2Page.Chat -> MembersAgentDetailTab.Chat.serverOrderKey
        AgentProfileV2Page.Reminders -> MembersAgentDetailTab.Reminders.serverOrderKey
        AgentProfileV2Page.Workspace -> MembersAgentDetailTab.Workspace.serverOrderKey
        AgentProfileV2Page.Integrations -> MembersAgentDetailTab.Apps.serverOrderKey
        AgentProfileV2Page.Runtime,
        AgentProfileV2Page.Skills -> MembersAgentDetailTab.Profile.serverOrderKey
    }

/**
 * Runtimes whose finished turns carry token counts (`slock` `RUNTIMES_REPORTING_TURN_TOKENS`
 * in `packages/shared/src/runtimeCatalog.ts`).
 */
internal val RUNTIMES_REPORTING_TURN_TOKENS: Set<String> =
    setOf(
        "claude",
        "codex",
        "pi-sdk",
        "builtin",
        "kimi-sdk",
        "pi",
        "qwen",
        "qoder",
        "dsh",
        "bottega",
        "muse",
    )

/** Web `runtimeReportsTurnTokens`: Usage row is shown only where the runtime counts turn tokens. */
internal fun runtimeReportsTurnTokens(runtime: String?): Boolean {
    val normalized = runtime?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    return normalized in RUNTIMES_REPORTING_TURN_TOKENS
}

/** The rows of Runs on that expand in place (web `AgentProfileExpandingRow`, slock #19389). */
internal enum class AgentProfileV2ExpandingRow(val wireValue: String) {
    Computer("computer"),
    Runtime("runtime"),
}

/** Preference key matching web `AGENT_PROFILE_OPEN_ROW_KEY`. */
internal const val AGENT_PROFILE_V2_OPEN_ROW_PREF_KEY: String = "slock:agentProfile:openRow:v1"

internal fun parseAgentProfileV2ExpandingRow(raw: String?): AgentProfileV2ExpandingRow? =
    when (raw?.trim()) {
        AgentProfileV2ExpandingRow.Computer.wireValue -> AgentProfileV2ExpandingRow.Computer
        AgentProfileV2ExpandingRow.Runtime.wireValue -> AgentProfileV2ExpandingRow.Runtime
        else -> null
    }

/** Single-open accordion toggle: tapping the open row closes it, tapping the other switches to it. */
internal fun toggleAgentProfileV2ExpandingRow(
    current: AgentProfileV2ExpandingRow?,
    tapped: AgentProfileV2ExpandingRow,
): AgentProfileV2ExpandingRow? = if (current == tapped) null else tapped

internal fun readRememberedAgentProfileV2OpenRow(): AgentProfileV2ExpandingRow? =
    runCatching { parseAgentProfileV2ExpandingRow(raftSharedPreferenceStore().getString(AGENT_PROFILE_V2_OPEN_ROW_PREF_KEY)) }
        .getOrNull()

internal fun writeRememberedAgentProfileV2OpenRow(row: AgentProfileV2ExpandingRow?) {
    runCatching {
        val store = raftSharedPreferenceStore()
        if (row != null) {
            store.putString(AGENT_PROFILE_V2_OPEN_ROW_PREF_KEY, row.wireValue)
        } else {
            store.putString(AGENT_PROFILE_V2_OPEN_ROW_PREF_KEY, null)
        }
    }
}

/**
 * Web `computerPlatformName` (`packages/web/src/utils/computerDevice.ts`):
 * `"darwin arm64"` -> `"macOS arm64"`, `"win32 x64"` -> `"Windows x64"`, `"linux x64"` -> `"Linux x64"`.
 */
internal fun agentProfileV2ComputerPlatformName(os: String?): String? {
    val reported = os?.trim().orEmpty()
    if (reported.isEmpty()) return null
    val parts = reported.split(Regex("\\s+"))
    val platform = parts.firstOrNull().orEmpty().lowercase()
    val name =
        when {
            platform.startsWith("darwin") || platform == "macos" -> "macOS"
            platform.startsWith("win") -> "Windows"
            platform.startsWith("linux") -> "Linux"
            else -> null
        } ?: return reported
    val rest = parts.drop(1)
    return if (rest.isEmpty()) name else "$name ${rest.joinToString(" ")}"
}

/** Web `agentChatCount`: visible (non-archived) channels + DMs; null while detail is absent or seeded. */
internal fun agentProfileV2ChatCount(detail: AgentDetailSnapshot?): Int? {
    if (detail == null || detail.fromSeed) return null
    val visibleChannels = detail.channels.count { it.archivedAt.isNullOrBlank() }
    return visibleChannels + detail.directMessages.size
}

/** Pending reminders count shown on the Reminders row; null while detail is absent or seeded. */
internal fun agentProfileV2ReminderCount(detail: AgentDetailSnapshot?): Int? {
    if (detail == null || detail.fromSeed) return null
    return detail.reminders.size
}

/**
 * Reminders row summary for Agent Profile v2 (`reminder_runs_v0`, web `useReminderRowSummary`):
 * returns null while detail is absent/seeded, while the list is loading or errored, or while
 * `runsOn` is enabled and the `status=scheduled,fired` response has not landed yet.
 */
internal fun agentProfileV2ReminderSummary(
    detail: AgentDetailSnapshot?,
    runsOn: Boolean,
    nowMs: Long,
): ReminderRowSummary? {
    if (detail == null || detail.fromSeed) return null
    val snapshot = detail.remindersSnapshot
    if (snapshot != null && (snapshot.loadState == AgentRemindersLoadState.Loading || snapshot.loadState == AgentRemindersLoadState.Error)) {
        return null
    }
    if (runsOn && snapshot?.includesFired != true) return null
    return reminderRowSummary(items = detail.reminders, runsOn = runsOn, nowMs = nowMs)
}

/**
 * Web `agentSkillsCount`: total skills across groups when the Computer returned a fresh (`Ok`)
 * list and the agent has a Computer; null otherwise so the row shows no stale/misleading number.
 */
internal fun agentProfileV2SkillsCount(detail: AgentDetailSnapshot?): Int? {
    if (detail == null || detail.fromSeed) return null
    val machineId = detail.summary?.machineId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (detail.skills.state != AgentSkillsState.Ok) return null
    return detail.skills.groups.sumOf { group -> group.paths.sumOf { path -> path.skills.size } }
}

/**
 * Web `agentAppsCount`: distinct OAuth apps with active grants + optional MCP apps count.
 * Null until app logins are loaded (or when app logins failed).
 */
internal fun agentProfileV2AppsCount(
    detail: AgentDetailSnapshot?,
    mcpAppsCount: Int? = null,
): Int? {
    if (detail == null || detail.fromSeed) return null
    if (detail.appLogins.loadState != AgentAppLoginLoadState.Content) return null
    val oauthAppCount =
        detail.appLogins.items
            .asSequence()
            .filter { it.isActiveGrant }
            .map { it.clientId }
            .distinct()
            .count()
    return oauthAppCount + (mcpAppsCount ?: 0)
}

/**
 * Web `useAgentTokenUsageValue` (`agent.profile.usage.last7Days`): the agent's own 7-day token
 * total with cache reads off (`"1.2M tokens · 7d"`). Returns null when the response is absent or
 * reports no usable figures (`NotReported` / `noData`).
 */
internal fun agentProfileV2TokenUsage7dValue(
    response: AgentUsageResponse?,
    agentId: String,
    template: String,
): String? {
    if (response == null) return null
    val summary =
        summarizeAgentUsage(
            response = response,
            agentId = agentId,
            view = AgentUsageView(range = AgentUsageRange.Days7, day = null),
            withCacheReads = false,
        )
    val total =
        when (summary) {
            AgentUsageSummary.Empty -> 0L
            is AgentUsageSummary.Ready -> {
                if (summary.figures.noData) return null
                chartAgentUsageTokens(summary.figures.sums, withCacheReads = false) ?: return null
            }
            is AgentUsageSummary.Unsupported -> return null
        }
    val formattedTokens = formatAgentUsageTokens(total)
    return template.replace("%1\$s", formattedTokens)
}

/** The usage cell turns orange (`warning-strong`) from 80% or used up (web `WARN_PERCENT = 80`). */
internal const val AGENT_PROFILE_V2_ACCOUNT_WARN_PERCENT: Int = 80

/** Web `windowUsedUp`: used up by provider status or `usedRatio >= 1.0`. */
internal fun agentProfileV2WindowUsedUp(window: RuntimeAccountUsageWindow): Boolean =
    window.status == RuntimeAccountUsageWindowStatus.LimitReached || (window.usedRatio ?: 0.0) >= 1.0

/** Web `accountUsageWarns`: true when any parseable window is >= 80% or used up. */
internal fun agentProfileV2AccountUsageWarns(windows: List<RuntimeAccountUsageWindow>): Boolean =
    windows.any { window ->
        window.status != RuntimeAccountUsageWindowStatus.Unavailable &&
            (agentProfileV2WindowUsedUp(window) || runtimeUsagePercentUsed(window.usedRatio ?: 0.0) >= AGENT_PROFILE_V2_ACCOUNT_WARN_PERCENT)
    }

/**
 * Web `AgentAccountUsage` (`useAgentAccountUsage.ts`): Account section state inside Runtime & model.
 */
internal sealed interface AgentProfileV2AccountUsage {
    data object None : AgentProfileV2AccountUsage
    data object SignedOut : AgentProfileV2AccountUsage
    data class Windows(
        val windows: List<RuntimeAccountUsageWindow>,
        val warn: Boolean,
    ) : AgentProfileV2AccountUsage
}

/**
 * Resolves [AgentProfileV2AccountUsage] from a loaded [RuntimeAccountUsageSnapshot] and sign-out
 * signal (pure, matches web `useAgentAccountUsage.ts` rule for rule):
 * - An agent signed in with its own account (`account.agentIds` contains `agentId`) shows `None`.
 * - Signed out on the Computer (and not on its own account) shows `SignedOut`.
 * - Otherwise flattens `runtimeUsageAccountsForAgent` excluding Claude OAuth Apps windows.
 */
internal fun resolveAgentProfileV2AccountUsage(
    snapshot: RuntimeAccountUsageSnapshot?,
    agentId: String,
    signedOutOnComputer: Boolean,
): AgentProfileV2AccountUsage {
    val ownAccount = snapshot?.accounts?.any { account -> account.agentIds?.contains(agentId) == true } == true
    if (!ownAccount && signedOutOnComputer) return AgentProfileV2AccountUsage.SignedOut
    if (ownAccount) return AgentProfileV2AccountUsage.None
    val windows =
        runtimeUsageAccountsForAgent(snapshot, agentId)
            .flatMap { account -> account.windows.filterNot { it.claudeOAuthApps } }
    if (windows.isEmpty()) return AgentProfileV2AccountUsage.None
    return AgentProfileV2AccountUsage.Windows(
        windows = windows,
        warn = agentProfileV2AccountUsageWarns(windows),
    )
}

/**
 * Read-only evaluation of [AGENT_PROFILE_V2_FEATURE_FLAG_KEY] for [serverId] plus local
 * Diagnostics override [registry]. Safe to call during composition.
 */
internal fun resolveAgentProfileV2Flag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean {
    val normalizedServerId = serverId?.trim().orEmpty()
    val serverEffective =
        normalizedServerId.isNotEmpty() &&
            serverFeatureFlags?.isAgentProfileV2Enabled(ServerId(normalizedServerId)) == true
    val snapshot = registry.snapshot(AGENT_PROFILE_V2_FEATURE_FLAG_KEY)
    if (!snapshot.entitled) return serverEffective
    return when (snapshot.mode) {
        DiagnosticFeatureFlagOverrideMode.ForceOn -> true
        DiagnosticFeatureFlagOverrideMode.ForceOff -> false
        DiagnosticFeatureFlagOverrideMode.Server -> serverEffective
    }
}

/** Records the diagnostics override decision off composition when diagnostics are entitled. */
internal fun recordAgentProfileV2FlagDecision(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    environmentId: String,
    accountId: String,
    serverId: String,
) {
    val scope =
        DiagnosticFeatureFlagScope(
            environmentId = environmentId.trim().trimEnd('/'),
            accountId = accountId.trim(),
            serverId = serverId.trim(),
        )
    if (!scope.isValidFor(DiagnosticFeatureFlagScopeKind.ServerExact)) return
    if (!registry.snapshot(AGENT_PROFILE_V2_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isAgentProfileV2Enabled(ServerId(scope.serverId)) == true
    registry.decide(key = AGENT_PROFILE_V2_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}
