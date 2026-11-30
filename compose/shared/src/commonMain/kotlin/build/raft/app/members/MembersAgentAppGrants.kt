package build.raft.app.members

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftTraceIdNote
import build.raft.app.data.AgentAppGrantRevokeFailure
import build.raft.app.data.AgentAppGrantsRevoke
import build.raft.app.data.AgentAppGrantsRevokeIntent
import build.raft.app.data.AgentAppLoginItem
import build.raft.app.data.AgentAppLoginType
import build.raft.app.data.DataResult
import build.raft.app.data.isActiveGrant
import build.raft.app.get
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.*
import build.raft.app.traceId
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftDialog
import build.raft.designsystem.components.RaftDialogSize
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/*
 * The agent's Apps tab, one row per App (web AgentAppGrantsRow + RevokeAppGrantsDialog +
 * AppGrantAbilities, agentAppGrants.ts; botiverse/slock 31abbdefb #13293, with #14769's sentence,
 * on staging 5828cdce3e). An App can hold several grants for an agent (Stamp: the agent's sign-in,
 * and notifications); it is one row, saying in one plain line what it can do across them. Revoke
 * access takes every grant of it after a confirmation listing each one; with more than one grant,
 * Details opens them under the row grouped by how access was granted, each with its own Revoke.
 * The Revokes are for someone who may manage the agent's access; everyone else reads the rows.
 */

internal const val MembersAgentAppAbilitiesTag = "agent-app-abilities"
internal const val MembersAgentAppSourceTag = "agent-app-source"
internal const val MembersAgentAppPendingScopesTag = "agent-app-pending-scopes"
internal const val MembersAgentAppRevokeConfirmTag = "agent-app-revoke-confirm"
internal const val MembersAgentAppRevokePartialFailureTag = "agent-app-revoke-partial-failure"
internal const val MembersAgentAppRevokeReasonTag = "agent-app-revoke-reason"

internal fun membersAgentAppRowTag(clientId: String) = "agent-app-row-$clientId"

internal fun membersAgentAppRevokeTag(clientId: String) = "agent-app-revoke-$clientId"

internal fun membersAgentAppGrantDetailsTag(clientId: String) = "agent-app-grant-details-$clientId"

internal fun membersAgentAppGrantTag(grantId: String) = "agent-app-grant-$grantId"

internal fun membersAgentAppRevokeGrantTag(grantId: String) = "agent-app-revoke-grant-$grantId"

internal fun membersAgentAppRevokeItemTag(grantId: String) = "agent-app-revoke-item-$grantId"

internal fun membersAgentAppPendingRowTag(requestId: String) = "agent-app-pending-$requestId"

internal fun membersAgentAppPendingApproveTag(requestId: String) = "agent-app-pending-approve-$requestId"

internal fun membersAgentAppPendingDenyTag(requestId: String) = "agent-app-pending-deny-$requestId"

/** Pending access requests for this agent (web AgentAppAccessTab `pending`). */
internal fun membersAgentAppPendingRequests(items: List<AgentAppLoginItem>): List<AgentAppLoginItem> =
    items.filter { it.type == AgentAppLoginType.Pending && it.resolvedAt.isNullOrBlank() && it.revokedAt.isNullOrBlank() }

/** One App the agent has, with every live grant it holds (web `AgentAppGrantGroup`). */
internal data class MembersAgentAppGrantGroup(
    val clientId: String,
    val name: String,
    val description: String?,
    val homepageUrl: String?,
    val logoUrl: String? = null,
    /** The earliest grant's time: when the App first got access (null when no grant says). */
    val since: String?,
    val grants: List<AgentAppLoginItem>,
)

/** Web `groupGrantsByApp`: the live grants grouped by App (`clientId`), Apps and grants in the order the server lists them. */
internal fun membersAgentAppGrantGroups(items: List<AgentAppLoginItem>): List<MembersAgentAppGrantGroup> {
    val groups = LinkedHashMap<String, MembersAgentAppGrantGroup>()
    for (item in items) {
        if (!item.isActiveGrant) continue
        val group = groups[item.clientId]
        groups[item.clientId] =
            if (group == null) {
                MembersAgentAppGrantGroup(
                    clientId = item.clientId,
                    name = item.clientName,
                    description = item.clientDescription,
                    homepageUrl = item.clientHomepageUrl,
                    logoUrl = item.clientLogoUrl,
                    since = item.createdAt,
                    grants = listOf(item),
                )
            } else {
                group.copy(
                    logoUrl = group.logoUrl ?: item.clientLogoUrl,
                    grants = group.grants + item,
                    since = earliestGrantTime(group.since, item.createdAt),
                )
            }
    }
    return groups.values.toList()
}

/** ISO timestamps compare as text, as the web's `item.createdAt < group.since` does. */
private fun earliestGrantTime(a: String?, b: String?): String? =
    when {
        a == null -> b
        b == null -> a
        else -> minOf(a, b)
    }

/** Web AgentAppGrantsRow `source`: the row says how access was granted only when every grant came the same way. */
internal fun MembersAgentAppGrantGroup.onlyGrantSource(): String? = grants.map { it.grantSource }.distinct().singleOrNull()

/** Web `grantsBySource`: the grants by how access was granted (null: not recorded), sources in first-seen order. */
internal fun membersAgentAppGrantsBySource(grants: List<AgentAppLoginItem>): List<Pair<String?, List<AgentAppLoginItem>>> =
    grants.groupBy { it.grantSource }.toList()

/**
 * One pending App access request on the Apps tab (web AgentAppAccessTab pending section,
 * botiverse/slock#17263): lists requested permissions in plain words (never raw scope chips for
 * known permissions) and names its step buttons "Approve request" / "Deny request".
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MembersAgentAppPendingRequestRow(
    request: AgentAppLoginItem,
    canManage: Boolean,
    timeContext: RaftTimeContext,
    onApprove: (suspend () -> DataResult<Unit>)?,
    onDeny: (suspend () -> DataResult<Unit>)?,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val scope = rememberCoroutineScope()
    val approveFailed = stringResource(Res.string.member_app_approve_failed)
    val denyFailed = stringResource(Res.string.member_app_deny_failed)
    var busyAction by remember(request.id) { mutableStateOf<String?>(null) }
    var actionError by remember(request.id) { mutableStateOf<Pair<String, String?>?>(null) }

    fun submit(actionKey: String, fallbackError: String, block: suspend () -> DataResult<Unit>) {
        if (busyAction != null) return
        busyAction = actionKey
        actionError = null
        scope.launch {
            try {
                when (val result = block()) {
                    is DataResult.Content -> Unit
                    is DataResult.Error -> {
                        val message = result.error.serverMessage?.takeIf { it.isNotBlank() } ?: fallbackError
                        actionError = message to result.error.traceId
                    }
                    is DataResult.NoPermission -> {
                        val message = result.blocker.serverMessage?.takeIf { it.isNotBlank() } ?: fallbackError
                        actionError = message to result.blocker.traceId
                    }
                    is DataResult.Empty -> actionError = fallbackError to null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                actionError = fallbackError to null
            } finally {
                busyAction = null
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag(membersAgentAppPendingRowTag(request.id)),
        verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RaftText(
                    text = request.clientName,
                    style = typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                request.createdAt?.let {
                    RaftText(
                        text = it.membersReminderShortDateTime(timeContext),
                        style = typography.monoMeta,
                        color = colors.foregroundHint
                    )
                }
            }
            RaftBadge(
                text = stringResource(Res.string.member_app_pending_badge),
                appearance = RaftBadgeAppearance.Soft,
                variant = RaftBadgeVariant.Warning,
                icon = { RaftStatusDot(color = colors.taskStatusTodo) }
            )
        }
        if (request.scopes.isNotEmpty()) {
            MembersAgentAppGrantAbilities(
                scopes = request.scopes,
                modifier = Modifier.testTag(MembersAgentAppPendingScopesTag)
            )
        }
        actionError?.let { (message, traceId) ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RaftBanner(description = message, status = RaftBannerStatus.Warning, size = RaftBannerSize.Sm)
                RaftTraceIdNote(traceId)
            }
        }
        if (canManage && onApprove != null && onDeny != null) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
                verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)
            ) {
                RaftButton(
                    text = stringResource(Res.string.member_app_approve_request),
                    onClick = { submit("approve", approveFailed, onApprove) },
                    modifier = Modifier.testTag(membersAgentAppPendingApproveTag(request.id)),
                    variant = RaftButtonVariant.Primary,
                    size = RaftButtonSize.Md,
                    enabled = busyAction == null,
                    loading = busyAction == "approve"
                )
                RaftButton(
                    text = stringResource(Res.string.member_app_deny_request),
                    onClick = { submit("deny", denyFailed, onDeny) },
                    modifier = Modifier.testTag(membersAgentAppPendingDenyTag(request.id)),
                    variant = RaftButtonVariant.Default,
                    size = RaftButtonSize.Md,
                    enabled = busyAction == null,
                    loading = busyAction == "deny"
                )
            }
        }
    }
}

/**
 * One ordinary Raft App row inside the Apps tab's flat [RaftListRowGroup] (v33 D2 `agent-penny`,
 * `#wg-apps-ux:#45`, parity with `botiverse/slock#17617` `AgentAppGrantsRow.tsx`):
 * App logo + name (linking to its homepage), "Signs in as itself" / "Never with anyone's account",
 * and a Ghost "Revoke" button for managers (taking every grant after confirmation).
 * No "Active" badge, description, dates, grant source, per-grant details, or raw scopes on the row.
 */
@Composable
internal fun MembersAgentAppGrantsCard(
    group: MembersAgentAppGrantGroup,
    canManage: Boolean,
    timeContext: RaftTimeContext,
    onOpenUrl: (String) -> Unit,
    onRevoke: (whole: Boolean, grantIds: List<String>) -> Unit,
) {
    MembersAgentAppRow(
        rowTag = membersAgentAppRowTag(group.clientId),
        rowKey = group.clientId,
        name = group.name,
        logoUrl = group.logoUrl,
        homepageUrl = group.homepageUrl,
        account = stringResource(Res.string.member_app_row_signs_in_as_itself),
        accountLine = stringResource(Res.string.member_app_row_never_anyones_account),
        attention = null,
        onOpenUrl = onOpenUrl,
        actions =
            if (canManage) {
                {
                    val revokeAccessFor = stringResource(Res.string.member_app_revoke_access_for, group.name)
                    RaftButton(
                        text = stringResource(Res.string.member_app_revoke),
                        onClick = { onRevoke(true, group.grants.map { it.id }) },
                        modifier =
                            Modifier
                                .testTag(membersAgentAppRevokeTag(group.clientId))
                                .semantics { contentDescription = revokeAccessFor },
                        variant = RaftButtonVariant.Ghost,
                        size = RaftButtonSize.Md,
                    )
                }
            } else {
                null
            },
    )
}

/**
 * Plain-word permission list (web `PlainScope` / `AppGrantAbilities`, botiverse/slock#17263):
 * each known ability reads as a plain sentence without raw scope names; a scope this build has
 * no words for still shows as itself so nothing is hidden.
 */
@Composable
internal fun MembersAgentAppGrantAbilities(scopes: List<String>, modifier: Modifier = Modifier) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        membersAgentAppAbilities(scopes).forEach { item ->
            val ability = item.ability
            if (ability != null) {
                RaftText(text = stringResource(ability.long), style = typography.subhead, color = colors.foreground)
            } else {
                RaftText(text = item.rawScope.orEmpty(), style = typography.monoMeta, color = colors.foreground)
            }
        }
    }
}

/**
 * Web RevokeAppGrantsDialog: confirming a Revoke lists every grant it takes, in plain words with the
 * raw scopes in small text, under the red consequence. After a try where some didn't revoke, the
 * list holds only those ([grants], as the list now has them), each marked with why and, for an
 * answer, its trace ID; Try again retries what a retry can help, and when every one was refused
 * the only button is Close. A ConfirmDialog at size sm: the red confirm, Cancel first.
 */
@Composable
internal fun MembersAgentAppRevokeDialog(
    revoke: AgentAppGrantsRevoke,
    grants: List<AgentAppLoginItem>,
    inFlight: Boolean,
    onIntent: (AgentAppGrantsRevokeIntent) -> Unit,
    agentName: String? = null,
) {
    val failures = revoke.failures
    val onlyRefused = revoke.onlyRefused
    val dismiss = { onIntent(AgentAppGrantsRevokeIntent.Close) }
    val cleanAgentName = agentName?.trim()?.takeIf { it.isNotEmpty() }
    val title =
        if (cleanAgentName != null) {
            stringResource(Res.string.member_app_revoke_from_title, revoke.appName, cleanAgentName)
        } else {
            stringResource(if (revoke.whole) Res.string.member_app_revoke_confirm_title else Res.string.member_app_revoke_grant_confirm_title)
        }
    RaftDialog(
        onDismissRequest = dismiss,
        title = title,
        size = RaftDialogSize.Sm,
        dismissOnClickOutside = false,
        closeLabel = stringResource(Res.string.common_close),
        footer = {
            if (!onlyRefused) {
                RaftButton(
                    text = stringResource(Res.string.common_cancel),
                    onClick = dismiss,
                    variant = RaftButtonVariant.Ghost,
                    size = RaftButtonSize.Lg,
                    enabled = !inFlight
                )
            }
            RaftButton(
                text =
                    stringResource(
                        when {
                            onlyRefused -> Res.string.common_close
                            failures != null -> Res.string.member_app_revoke_retry
                            else -> Res.string.member_app_revoke
                        }
                    ),
                onClick = { onIntent(AgentAppGrantsRevokeIntent.Confirm) },
                modifier = Modifier.testTag(MembersAgentAppRevokeConfirmTag),
                variant = if (onlyRefused) RaftButtonVariant.Default else RaftButtonVariant.Danger,
                size = RaftButtonSize.Lg,
                loading = inFlight,
                loadingLabel = stringResource(Res.string.member_app_revoking)
            )
        }
    ) {
        RaftBanner(
            description =
                stringResource(
                    if (revoke.whole) Res.string.member_app_revoke_confirm_message else Res.string.member_app_revoke_grant_confirm_message,
                    revoke.appName
                ),
            status = RaftBannerStatus.Destructive,
            size = RaftBannerSize.Sm
        )
        if (failures != null) {
            RaftBanner(
                description =
                    stringResource(
                        if (grants.size == 1) Res.string.member_app_revoke_partial_failed_one else Res.string.member_app_revoke_partial_failed_other,
                        grants.size
                    ),
                status = RaftBannerStatus.Warning,
                size = RaftBannerSize.Sm,
                modifier = Modifier.testTag(MembersAgentAppRevokePartialFailureTag)
            )
        }
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm)) {
            grants.forEach { grant ->
                val failure = failures?.get(grant.id)
                Column(
                    modifier = Modifier.fillMaxWidth().testTag(membersAgentAppRevokeItemTag(grant.id)),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        MembersAgentAppGrantAbilities(grant.scopes, modifier = Modifier.weight(1f))
                        if (failure != null) {
                            RaftBadge(
                                text =
                                    stringResource(
                                        if (failure is AgentAppGrantRevokeFailure.Refused) {
                                            Res.string.member_app_revoke_not_allowed
                                        } else {
                                            Res.string.member_app_revoke_not_revoked
                                        }
                                    ),
                                appearance = RaftBadgeAppearance.Soft,
                                variant = RaftBadgeVariant.Warning
                            )
                        }
                    }
                    if (failure != null) MembersAgentAppRevokeFailureReason(failure)
                }
            }
        }
    }
}

/**
 * Web FailureReason: why one grant didn't revoke. A refusal says retrying won't help, a server
 * failure says try again, each with what the server said and its trace ID; no answer says it may
 * not have been revoked (and has no trace ID: nothing answered).
 */
@Composable
private fun MembersAgentAppRevokeFailureReason(failure: AgentAppGrantRevokeFailure) {
    val lines =
        when (failure) {
            AgentAppGrantRevokeFailure.NoAnswer -> listOf(stringResource(Res.string.member_app_revoke_no_answer))
            is AgentAppGrantRevokeFailure.Refused ->
                listOfNotNull(
                    stringResource(Res.string.member_app_revoke_refused_line),
                    failure.reason?.let { stringResource(Res.string.member_app_revoke_server_said, it) }
                )
            is AgentAppGrantRevokeFailure.Failed ->
                listOfNotNull(
                    stringResource(Res.string.member_app_revoke_server_failed),
                    failure.reason?.let { stringResource(Res.string.member_app_revoke_server_said, it) }
                )
        }
    val traceId =
        when (failure) {
            AgentAppGrantRevokeFailure.NoAnswer -> null
            is AgentAppGrantRevokeFailure.Refused -> failure.traceId
            is AgentAppGrantRevokeFailure.Failed -> failure.traceId
        }
    Column(modifier = Modifier.fillMaxWidth().testTag(MembersAgentAppRevokeReasonTag)) {
        lines.forEach { line ->
            RaftText(text = line, style = RaftTheme.typography.footnote, color = RaftTheme.colors.foregroundMuted)
        }
        RaftTraceIdNote(traceId)
    }
}
