package build.raft.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import build.raft.app.data.SharedServerFeatureFlags
import build.raft.app.data.SharedToAnswerStore
import build.raft.app.data.ToAnswerStatus
import build.raft.app.data.ToAnswerWaitingIndex
import build.raft.app.data.waitingIndexForServer
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBadge
import build.raft.designsystem.components.RaftBadgeAppearance
import build.raft.designsystem.components.RaftBadgeVariant
import build.raft.designsystem.components.RaftStatusDot
import build.raft.designsystem.components.RaftStatusSize
import build.raft.designsystem.components.RaftStatusVariant

/**
 * Live per-conversation/thread/task/channel waiting counts for the active server (mirror of web
 * `store/toAnswerWaiting.ts`, botiverse/slock #18642). Defaults to [ToAnswerWaitingIndex.Empty]
 * when `to_answer_list` is off, idle, or outside a live server scope.
 */
internal val LocalToAnswerWaitingIndex = compositionLocalOf { ToAnswerWaitingIndex.Empty }

/**
 * Plural form for `thread.toAnswer.waitingTag` across all 8 locales (including Russian `=1` vs
 * `one` like 21 vs `few`/`many`/`other`, matching web `toAnswerWaiting.test.ts`).
 */
internal enum class ToAnswerWaitingTagForm {
    Single,
    OneWithCount,
    OtherWithCount,
}

internal fun toAnswerWaitingTagForm(count: Int, displayLocale: String): ToAnswerWaitingTagForm =
    when {
        count == 1 -> ToAnswerWaitingTagForm.Single
        toAnswerPluralCategory(count, displayLocale) == ToAnswerPluralCategory.One -> ToAnswerWaitingTagForm.OneWithCount
        else -> ToAnswerWaitingTagForm.OtherWithCount
    }

@Composable
internal fun toAnswerWaitingTagText(count: Int): String {
    val locale = rememberActionCardDisplayLocale()
    return when (toAnswerWaitingTagForm(count, locale)) {
        ToAnswerWaitingTagForm.Single -> stringResource(Res.string.activity_to_answer_waiting_tag_single)
        ToAnswerWaitingTagForm.OneWithCount -> stringResource(Res.string.activity_to_answer_waiting_tag_one, count)
        ToAnswerWaitingTagForm.OtherWithCount -> stringResource(Res.string.activity_to_answer_waiting_tag_other, count)
    }
}

/**
 * "Needs your answer" / "2 need your answer" tag (KMP port of web
 * `components/thread/WaitingOnYouTag.tsx`, botiverse/slock #18642): soft information [RaftBadge]
 * with a small square information [RaftStatusDot]. Renders nothing when [count] <= 0.
 */
@Composable
internal fun WaitingOnYouTag(
    count: Int,
    modifier: Modifier = Modifier,
    testTag: String = "waiting-on-you-tag",
) {
    if (count <= 0) return
    val text = toAnswerWaitingTagText(count)
    RaftBadge(
        text = text,
        modifier = modifier.testTag(testTag),
        appearance = RaftBadgeAppearance.Soft,
        variant = RaftBadgeVariant.Information,
        icon = {
            RaftStatusDot(
                variant = RaftStatusVariant.Information,
                size = RaftStatusSize.Sm,
            )
        },
    )
}

/**
 * Sidebar / Home channel row marker (KMP port of web `ChannelRow.tsx` square status light):
 * a small square information [RaftStatusDot] with its localized waiting count as accessible name.
 * Renders nothing when [count] <= 0.
 */
@Composable
internal fun ToAnswerWaitingChannelMarker(
    count: Int,
    modifier: Modifier = Modifier,
    testTag: String = "sidebar-to-answer-marker",
) {
    if (count <= 0) return
    val label = toAnswerWaitingTagText(count)
    RaftStatusDot(
        modifier = modifier.testTag(testTag),
        variant = RaftStatusVariant.Information,
        size = RaftStatusSize.Sm,
        contentDescription = label,
    )
}

/**
 * Keeps [toAnswerStore] read and live for [serverId] while `to_answer_list` is enabled, wherever
 * the person is in the app (KMP port of web `features/thread/useToAnswerListLive.ts`, mounted in
 * the app shell like `MainLayout.tsx`). When the flag is off (or turns off), nothing is read and
 * any previously loaded list is cleared immediately so no waiting mark stays visible.
 */
@Composable
internal fun ToAnswerListLiveEffect(
    toAnswerStore: SharedToAnswerStore,
    serverFeatureFlags: SharedServerFeatureFlags,
    serverId: String?,
) {
    val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
    val flagRevision by serverFeatureFlags.snapshotRevision.collectAsState()
    val enabled =
        remember(serverFeatureFlags, cleanServerId, flagRevision) {
            cleanServerId != null && serverFeatureFlags.isToAnswerListEnabled(ServerId(cleanServerId))
        }
    LaunchedEffect(toAnswerStore, cleanServerId, enabled) {
        if (enabled && cleanServerId != null) {
            toAnswerStore.ensureLoaded(cleanServerId)
        } else if (toAnswerStore.state.value.status != ToAnswerStatus.Idle) {
            toAnswerStore.clear()
        }
    }
    val freshnessToken = remember { Any() }
    LaunchedEffect(toAnswerStore, freshnessToken, cleanServerId, enabled) {
        toAnswerStore.observeFreshness(
            token = freshnessToken,
            serverId = cleanServerId.takeIf { enabled },
            visible = enabled && cleanServerId != null,
        )
    }
    DisposableEffect(toAnswerStore, freshnessToken) {
        onDispose {
            toAnswerStore.stopObservingFreshness(freshnessToken)
        }
    }
}

/**
 * Observes [toAnswerStore] and [serverFeatureFlags] for [serverId] and projects the live
 * [ToAnswerWaitingIndex] (empty while the flag is off, idle, or bound to another server).
 */
@Composable
internal fun rememberToAnswerWaitingIndex(
    toAnswerStore: SharedToAnswerStore,
    serverFeatureFlags: SharedServerFeatureFlags,
    serverId: ServerId?,
): ToAnswerWaitingIndex {
    val cleanServerId = serverId?.value?.trim()?.takeIf { it.isNotEmpty() }
    val flagRevision by serverFeatureFlags.snapshotRevision.collectAsState()
    val enabled =
        remember(serverFeatureFlags, cleanServerId, flagRevision) {
            cleanServerId != null && serverFeatureFlags.isToAnswerListEnabled(ServerId(cleanServerId))
        }
    val state by toAnswerStore.state.collectAsState()
    return remember(enabled, cleanServerId, state.status, state.serverId, state.items, state.ended) {
        if (!enabled || cleanServerId == null) {
            ToAnswerWaitingIndex.Empty
        } else {
            state.waitingIndexForServer(cleanServerId)
        }
    }
}

/**
 * App-shell helper (equivalent to web `MainLayout` calling `useToAnswerListLive`): keeps
 * [toAnswerStore] live app-wide for [serverId] while `to_answer_list` is enabled and returns its
 * [ToAnswerWaitingIndex] for [LocalToAnswerWaitingIndex].
 */
@Composable
internal fun rememberAppShellToAnswerWaitingIndex(
    toAnswerStore: SharedToAnswerStore,
    serverFeatureFlags: SharedServerFeatureFlags,
    serverId: String?,
): ToAnswerWaitingIndex {
    ToAnswerListLiveEffect(
        toAnswerStore = toAnswerStore,
        serverFeatureFlags = serverFeatureFlags,
        serverId = serverId,
    )
    val parsedServerId = remember(serverId) { serverId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId) }
    return rememberToAnswerWaitingIndex(
        toAnswerStore = toAnswerStore,
        serverFeatureFlags = serverFeatureFlags,
        serverId = parsedServerId,
    )
}
