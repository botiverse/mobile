package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import build.raft.app.data.ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY
import build.raft.app.data.LatestMessageReplierRef
import build.raft.app.data.LatestMessageReplierType
import build.raft.app.data.SharedActivitySenderProfile
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.resolveEffectiveActivityReplyLineFlag
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.network.sync.DiagnosticFeatureFlagOverrideRegistry
import build.raft.app.network.sync.DiagnosticFeatureFlagScope
import build.raft.app.network.sync.DiagnosticFeatureFlagScopeKind
import build.raft.app.network.sync.ProcessDiagnosticFeatureFlagOverrides

/**
 * Read-only evaluation of [ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY] for [serverId] + diagnostics
 * override [registry]. Safe to call in composition (never writes registry state).
 */
internal fun resolveActivityReplyLineFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    registry: DiagnosticFeatureFlagOverrideRegistry,
    serverId: String?,
): Boolean =
    resolveEffectiveActivityReplyLineFlag(
        serverFeatureFlags = serverFeatureFlags,
        registry = registry,
        serverId = serverId,
    )

/** Records the diagnostics override decision off composition when diagnostics are entitled. */
internal fun recordActivityReplyLineFlagDecision(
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
    if (!registry.snapshot(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY).entitled) return
    val serverEffective =
        serverFeatureFlags?.isActivityReplyLineEnabled(ServerId(scope.serverId)) == true
    registry.decide(key = ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY, serverEffective = serverEffective, scope = scope)
}

/**
 * Observes [ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY] for [serverId] plus local diagnostics overrides,
 * without triggering any extra network fetch (web `useServerFeatureFlag(..., { prefetch: false })`).
 */
@Composable
internal fun rememberActivityReplyLineFlag(
    serverFeatureFlags: SharedServerFeatureFlags?,
    environmentId: String,
    accountId: String,
    serverId: String?,
): Boolean {
    val flagRevision = serverFeatureFlags?.snapshotRevision?.collectAsState()?.value ?: 0L
    val overrideRevisions =
        remember { ProcessDiagnosticFeatureFlagOverrides.registry.revisionFor(ACTIVITY_REPLY_LINE_FEATURE_FLAG_KEY) }
    val overrideRevision by overrideRevisions.collectAsState()
    val normalizedServerId = serverId?.trim().orEmpty()
    LaunchedEffect(serverFeatureFlags, environmentId, accountId, normalizedServerId, flagRevision) {
        if (normalizedServerId.isNotEmpty()) {
            recordActivityReplyLineFlagDecision(
                serverFeatureFlags = serverFeatureFlags,
                registry = ProcessDiagnosticFeatureFlagOverrides.registry,
                environmentId = environmentId,
                accountId = accountId,
                serverId = normalizedServerId,
            )
        }
    }
    return remember(serverFeatureFlags, normalizedServerId, flagRevision, overrideRevision) {
        resolveActivityReplyLineFlag(
            serverFeatureFlags = serverFeatureFlags,
            registry = ProcessDiagnosticFeatureFlagOverrides.registry,
            serverId = normalizedServerId,
        )
    }
}

/**
 * Formats the latest reply sender prefix matching line 2 (`activityConversationBodyText`) and
 * `botiverse/slock#19381` (`"{name}: "` with ASCII colon + space in every locale including zh/ja).
 * Attachment-only replies (`hasBody == false`) omit the colon and name the sender alone.
 */
internal fun formatActivityReplyLineSenderPrefix(senderName: String, hasBody: Boolean): String =
    if (hasBody) "$senderName: " else senderName

/**
 * Plain-text representation of the latest-reply segment (`"Sender: text"` or `"Sender"` or
 * `"This message was retracted."` / deleted-for-you line) for semantics & test assertions.
 */
internal fun formatActivityReplyLineLatestSegment(
    senderName: String?,
    replyText: String?,
): String {
    val cleanSender = senderName?.trim()?.takeIf { it.isNotEmpty() }
    val cleanBody = replyText?.takeIf { it.isNotEmpty() }
    return buildString {
        if (cleanSender != null) {
            append(formatActivityReplyLineSenderPrefix(cleanSender, hasBody = cleanBody != null))
        }
        if (cleanBody != null) {
            append(cleanBody)
        }
    }
}

internal fun LatestMessageReplierRef.toReplierAvatarIdentity(
    context: ActivityConversationListContext,
    dmPeersByPeerId: Map<String, ActivityConversationDmPeer>,
    joint: Boolean,
): ActivitySenderAvatarIdentity {
    if (type == LatestMessageReplierType.ExternalProjection) {
        // External IM bridge author: keep neutral human placeholder (web `humanPlaceholder={true}`).
        return ActivitySenderAvatarIdentity(
            senderKind = MemberKind.Human,
            avatarWireValue = null,
            label = "",
            senderId = null,
            jointSurface = false,
        )
    }
    val avatar =
        when (type) {
            LatestMessageReplierType.Agent ->
                context.liveAgentAvatarsById[id]
                    ?: dmPeersByPeerId[id]?.avatarWireValue
            LatestMessageReplierType.User ->
                dmPeersByPeerId[id]?.avatarWireValue
            LatestMessageReplierType.ExternalProjection -> null
        }
    return ActivitySenderAvatarIdentity(
        senderKind = type.toMemberKind(),
        avatarWireValue = avatar,
        label = "",
        senderId = id,
        jointSurface = joint,
    )
}

internal fun resolveReplierDirectoryName(
    senderId: String,
    senderType: LatestMessageReplierType,
    context: ActivityConversationListContext,
    senderProfiles: Map<String, SharedActivitySenderProfile>,
    dmPeersByPeerId: Map<String, ActivityConversationDmPeer>,
): String? {
    if (senderType == LatestMessageReplierType.ExternalProjection) return null
    val agentName =
        if (senderType == LatestMessageReplierType.Agent) {
            context.liveAgentNamesById[senderId]?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    val profileName = senderProfiles[senderId]?.displayName?.trim()?.takeIf { it.isNotEmpty() }
    val dmPeerName =
        dmPeersByPeerId[senderId]
            ?.displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    return agentName ?: profileName ?: dmPeerName
}
