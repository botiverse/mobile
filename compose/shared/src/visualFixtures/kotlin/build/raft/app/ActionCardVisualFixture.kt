package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import build.raft.app.base.BasePager
import build.raft.app.base.Utils
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Page
import build.raft.app.compat.pager.Pager
import build.raft.app.data.AgentActivityTurn
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentMigrationBatchApi
import build.raft.app.data.AgentMigrationBatchCheck
import build.raft.app.data.AgentMigrationBatchItem
import build.raft.app.data.AgentMigrationBatchItemPrecheck
import build.raft.app.data.AgentMigrationBatchPrecheck
import build.raft.app.data.AgentMigrationBatchResult
import build.raft.app.data.AgentMigrationBatchSummary
import build.raft.app.data.AgentMigrationBatchView
import build.raft.app.data.SharedServerMemberStatus
import build.raft.app.data.WireActionCardMetadata
import build.raft.app.data.parseSharedAgentActivityTurnPage
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.toMessageMetadata
import build.raft.app.data.toThreadActionCard
import build.raft.app.members.MembersAgentProfileStatus
import build.raft.app.members.MembersAgentRecentActivityCard
import build.raft.app.members.MembersAgentStatusPartGap
import build.raft.app.members.membersAgentRecentActivityOtter
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.thread.LocalThreadActionCardNames
import build.raft.app.thread.LocalThreadActionCardSpecHost
import build.raft.app.thread.LocalThreadViewerServerId
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadActionCardEntityKind
import build.raft.app.thread.ThreadActionCardNameLookup
import build.raft.app.thread.ThreadActionCardSpecHost
import build.raft.app.thread.ThreadMessageCard
import build.raft.app.thread.ThreadMigrateAgentBatchActionDialogContent
import build.raft.app.thread.raftMessageBodyTextStyle
import build.raft.designsystem.theme.RaftTheme

const val ACTION_CARD_VISUAL_PAGE = "compose_action_card_visual"
const val AGENT_NOW_CARD_VISUAL_PAGE = "compose_agent_now_card_visual"

/** `visualFixture` values of [ACTION_CARD_VISUAL_PAGE]: which of the web's `METADATA` the card is. */
const val ACTION_CARD_VISUAL_BATCH_PREPARED = "agent_migrate_batch"
const val ACTION_CARD_VISUAL_BATCH_RUNNING = "agent_migrate_batch_running"
const val ACTION_CARD_VISUAL_QUESTION_ANSWERED = "question_answered"
const val ACTION_CARD_VISUAL_QUESTION_ANSWERED_ZH = "question_answered_zh"
const val ACTION_CARD_VISUAL_QUESTION_ANSWERED_MANY = "question_answered_many"
const val ACTION_CARD_VISUAL_QUESTION_ANSWERED_MANY_ZH = "question_answered_many_zh"

/** A question card waiting for Ava, answered with buttons, whose question has a long description (slock #17686's shape). */
const val ACTION_CARD_VISUAL_QUESTION_DESCRIPTION = "question_description"

/** Param: open the batch's confirm page over the card, as the web case's click on its button does. */
const val ACTION_CARD_VISUAL_OPEN_BATCH_DIALOG = "openBatchDialog"

/** Param: the case column's width (the web's `width: 640, maxWidth: 100%`): 640, or the phone's 390. */
const val ACTION_CARD_VISUAL_COLUMN_WIDTH = "columnWidth"

// The web case's ids (ActionCardCases.tsx): the viewer Ava, Wendy, the asking agent Scout, Juno,
// the server and its two computers.
private const val VisualServerId = "0b1c2d3e-4f50-4617-8293-a4b5c6d7e8f9"
private const val VisualViewerId = "7c8d9e0f-1a2b-4c3d-8e5f-607182930415"
private const val VisualWendyId = "2d3e4f5a-6b7c-4d8e-9f0a-1b2c3d4e5f60"
private const val VisualScoutId = "3e4f5a6b-7c8d-4e9f-8a1b-2c3d4e5f6071"
private const val VisualJunoId = "8a1b2c3d-4e5f-4607-8182-930415263748"
private const val VisualMacMiniId = "5a6b7c8d-9e0f-4a1b-8c3d-4e5f60718293"
private const val VisualHetznerOldId = "6b7c8d9e-0f1a-4b2c-9d4e-5f6071829305"
private const val VisualBatchId = "9b2c3d4e-5f60-4718-8293-a4b5c6d7e8f0"

/**
 * The web's action-card visual cases (slock packages/web/visual-testing/ActionCardCases.tsx
 * `ActionCardCase`): one message of Scout's carrying the card, in a 640dp column (the phone's
 * width under that) with 16dp around it, drawn by the live [ThreadMessageCard] from the case's
 * served `actionMetadata` ([ActionCardVisualFixtureData]) read the way a fetched message is.
 * With [ACTION_CARD_VISUAL_OPEN_BATCH_DIALOG] the batch's confirm page is open over it, the live
 * [ThreadMigrateAgentBatchActionDialogContent] answered by the web case's own batch read
 * (`batchView`). No network.
 */
@Page(ACTION_CARD_VISUAL_PAGE, supportInLocal = true)
internal class ActionCardVisualPage : BasePager() {
    override fun willInit() {
        super.willInit()
        setContent { ActionCardVisualContent() }
    }
}

/**
 * The agent profile's Recent activity card for a held agent (slock
 * packages/web/visual-testing/AgentNowCardCases.tsx, `held-retry-narrow`): the live
 * [MembersAgentRecentActivityCard] with [MembersAgentProfileStatus] as the profile passes it, for
 * Otter, held at a spent usage limit, seen by someone who may restart it; the web case's four
 * turns read by the app's own turn parser. In the web's `px-5 py-4` section, full width.
 */
@Page(AGENT_NOW_CARD_VISUAL_PAGE, supportInLocal = true)
internal class AgentNowCardVisualPage : BasePager() {
    override fun willInit() {
        super.willInit()
        setContent { AgentNowCardVisualContent() }
    }
}

private fun actionCardVisualMetadataJson(fixture: String): String =
    when (fixture) {
        ACTION_CARD_VISUAL_BATCH_RUNNING -> ACTION_CARD_VISUAL_BATCH_RUNNING_JSON
        ACTION_CARD_VISUAL_QUESTION_ANSWERED -> ACTION_CARD_VISUAL_QUESTION_ANSWERED_JSON
        ACTION_CARD_VISUAL_QUESTION_ANSWERED_ZH -> ACTION_CARD_VISUAL_QUESTION_ANSWERED_ZH_JSON
        ACTION_CARD_VISUAL_QUESTION_ANSWERED_MANY -> ACTION_CARD_VISUAL_QUESTION_ANSWERED_MANY_JSON
        ACTION_CARD_VISUAL_QUESTION_ANSWERED_MANY_ZH -> ACTION_CARD_VISUAL_QUESTION_ANSWERED_MANY_ZH_JSON
        ACTION_CARD_VISUAL_QUESTION_DESCRIPTION -> ACTION_CARD_VISUAL_QUESTION_DESCRIPTION_JSON
        else -> ACTION_CARD_VISUAL_BATCH_PREPARED_JSON
    }

/** Scout's message with the card, its metadata as a fetched message's `actionMetadata` becomes. */
private fun actionCardVisualMessage(fixture: String): RaftThreadMessageItem {
    val wire = RealtimeEventMapper.json.decodeFromString(WireActionCardMetadata.serializer(), actionCardVisualMetadataJson(fixture))
    val card = requireNotNull(wire.toThreadActionCard()) { "visual action card $fixture did not parse" }
    return RaftThreadMessageItem(
        id = "visual-action-card",
        authorId = VisualScoutId,
        authorName = "Scout",
        authorKind = "agent",
        avatarLabel = "SC",
        timestampLabel = "2026-11-29T09:41:00Z",
        messageType = "Chat",
        body = "",
        metadata = card.toMessageMetadata(),
    )
}

/** Web `primeStores`: the server's people, agents and the computers the viewer (an owner) lists. */
private val ActionCardVisualNames =
    ThreadActionCardNameLookup { kind, id ->
        when (kind) {
            ThreadActionCardEntityKind.Human ->
                when (id) {
                    VisualViewerId -> "Ava"
                    VisualWendyId -> "Wendy"
                    else -> null
                }
            ThreadActionCardEntityKind.Agent ->
                when (id) {
                    VisualScoutId -> "Scout"
                    VisualJunoId -> "Juno"
                    else -> null
                }
            ThreadActionCardEntityKind.Computer ->
                when (id) {
                    VisualMacMiniId -> "Mac mini"
                    VisualHetznerOldId -> "hetzner-old"
                    else -> null
                }
            ThreadActionCardEntityKind.Channel -> null
        }
    }

/** The web case's eight checks of a move (`batchView`). */
private val ActionCardVisualBatchChecks =
    listOf("permission", "source_matches", "no_active_migration", "target_online", "source_online", "runtime", "workspace_size", "target_disk")

/** Web `batchView(running)`: the batch running (Scout moved, Juno moving), or waiting with Juno's target disk short. */
private fun actionCardVisualBatchView(running: Boolean): AgentMigrationBatchView {
    val agents = listOf(VisualScoutId, VisualJunoId)
    return AgentMigrationBatchView(
        batch =
            AgentMigrationBatchSummary(
                id = VisualBatchId,
                state = if (running) "running" else "pending",
                manifestSha256 = "0".repeat(64),
                expiresAt = "2999-01-01T00:00:00.000Z",
                confirmedAt = if (running) "2026-11-29T09:41:00.000Z" else null,
            ),
        items =
            agents.mapIndexed { index, agentId ->
                AgentMigrationBatchItem(
                    index = index,
                    agentId = agentId,
                    sourceMachineId = VisualHetznerOldId,
                    targetMachineId = VisualMacMiniId,
                    state = if (!running) "pending" else if (index == 0) "succeeded" else "running",
                )
            },
        precheck =
            if (running) {
                null
            } else {
                AgentMigrationBatchPrecheck(
                    ok = false,
                    checkedAt = "2026-11-29T09:40:00.000Z",
                    items =
                        agents.mapIndexed { index, agentId ->
                            AgentMigrationBatchItemPrecheck(
                                index = index,
                                agentId = agentId,
                                sourceMachineId = VisualHetznerOldId,
                                targetMachineId = VisualMacMiniId,
                                ok = index == 0,
                                checks =
                                    ActionCardVisualBatchChecks.map { check ->
                                        if (index == 1 && check == "target_disk") {
                                            AgentMigrationBatchCheck(
                                                check = check,
                                                status = "fail",
                                                code = "MIGRATION_TARGET_DISK_FULL",
                                                message = "Mac mini has 3.1 GB free; the moves to it need 7.4 GB.",
                                            )
                                        } else {
                                            AgentMigrationBatchCheck(check = check, status = "pass")
                                        }
                                    },
                            )
                        },
                )
            },
    )
}

/** The web case's api stub: the batch read answers [view]; nothing is ever confirmed, stopped or withdrawn. */
private class ActionCardVisualBatchApi(private val view: AgentMigrationBatchView) : AgentMigrationBatchApi {
    override suspend fun readBatch(batchId: String): AgentMigrationBatchResult<AgentMigrationBatchView> = AgentMigrationBatchResult.Ok(view)

    override suspend fun confirmBatch(batchId: String, manifestSha256: String): AgentMigrationBatchResult<Unit> = AgentMigrationBatchResult.Ok(Unit)

    override suspend fun stopBatch(batchId: String): AgentMigrationBatchResult<Unit> = AgentMigrationBatchResult.Ok(Unit)

    override suspend fun withdrawBatch(batchId: String): AgentMigrationBatchResult<Unit> = AgentMigrationBatchResult.Ok(Unit)
}

@Composable
private fun ActionCardVisualContent() {
    val pager = LocalActivity.current.getPager() as Pager
    val params = pager.pageData.params
    val fixture = params.optString("visualFixture")
    val instanceId = params.optString("instanceId")
    val columnWidth = params.optInt(ACTION_CARD_VISUAL_COLUMN_WIDTH, 640).dp
    val bridge = remember(pager.pagerId) { Utils.bridgeModule(pager.pagerId) }
    val message = remember(fixture) { actionCardVisualMessage(fixture) }
    // The web case's clock and zone (VisualFixtureData.Locale): the card's done time and the
    // confirm page's times as `formatMessageTime` writes them there.
    val timeContext =
        remember {
            RaftTimeContext(
                localOffsetMinutes = VisualFixtureData.Locale.UTC_OFFSET_MINUTES,
                todayEpochDay = VisualFixtureData.Locale.TODAY_EPOCH_DAY.toLong(),
                nowEpochMillis = VisualFixtureData.Locale.NOW_EPOCH_MILLIS,
            )
        }
    val timeContextProvider = remember { RaftTimeContextProvider(timeContext) }
    val messageTime = rememberRaftMessageTimeFormat()
    val executedTimeLabel =
        remember(fixture, messageTime) {
            val executedAt = RealtimeEventMapper.json.decodeFromString(WireActionCardMetadata.serializer(), actionCardVisualMetadataJson(fixture)).toThreadActionCard()?.executedAt
            messageTime.format(executedAt, timeContext)
        }
    var dialogOpen by remember { mutableStateOf(params.optBoolean(ACTION_CARD_VISUAL_OPEN_BATCH_DIALOG, false)) }
    var lastBottom by remember { mutableIntStateOf(-1) }
    val host =
        remember {
            ThreadActionCardSpecHost(
                viewerUserId = VisualViewerId,
                onOpenMigrateAgentBatch = { _, _ -> dialogOpen = true },
            )
        }
    val textStyle = remember { raftMessageBodyTextStyle(null) }
    CompositionLocalProvider(
        LocalThreadActionCardSpecHost provides host,
        LocalThreadActionCardNames provides ActionCardVisualNames,
        LocalThreadViewerServerId provides VisualServerId,
    ) {
        // Web `<main className="min-h-screen bg-layer-canvas p-0">`.
        Box(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
            Column(
                modifier =
                    Modifier
                        .width(columnWidth)
                        .wrapContentHeight(align = Alignment.Top, unbounded = true)
                        .onGloballyPositioned { coordinates ->
                            // The case's element bounds: the harness crops to this bottom edge.
                            val bottom = (coordinates.positionInRoot().y + coordinates.size.height).toInt()
                            if (bottom != lastBottom) {
                                lastBottom = bottom
                                bridge.log("thread_visual_content_bounds instanceId=$instanceId contentBottomPx=$bottom")
                            }
                        }
                        // Web `flex flex-col gap-4 p-4`.
                        .padding(16.dp),
            ) {
                ThreadMessageCard(
                    message = message,
                    messageBodyTextStyle = textStyle,
                    memberAvatarResolver = ThreadVisualMemberAvatarResolver,
                    showReplyAction = false,
                    taskOpenEnabled = false,
                    taskStatusActionsEnabled = false,
                    showSaveAction = false,
                    onShowActions = {},
                    onOpenMember = {},
                    onOpenThread = {},
                    onOpenTask = {},
                    onOpenTaskStatusMenu = {},
                    onToggleReaction = {},
                    onOpenAttachment = {},
                    onOpenMarkdownTag = { _, _ -> },
                    onOpenMarkdownUrl = {},
                    outerPadding = 0.dp,
                    actionCardExecutedTimeLabel = executedTimeLabel,
                )
            }
        }
        if (dialogOpen) {
            val running = fixture == ACTION_CARD_VISUAL_BATCH_RUNNING
            val api = remember(running) { ActionCardVisualBatchApi(actionCardVisualBatchView(running)) }
            CompositionLocalProvider(LocalRaftTimeContextProvider provides timeContextProvider) {
            ThreadMigrateAgentBatchActionDialogContent(
                batchId = VisualBatchId,
                revision = fixture,
                api = api,
                // Web `primeStores`: the viewer is the server's owner.
                isAdminOrOwner = true,
                resolveAgentName = { id -> ActionCardVisualNames.name(ThreadActionCardEntityKind.Agent, id) ?: id.take(8) },
                resolveComputerName = { id -> ActionCardVisualNames.name(ThreadActionCardEntityKind.Computer, id) ?: id.take(8) },
                onDismiss = {},
            )
            }
        }
    }
}

private const val NowCardMinute = 60_000L

/** Web `turn(id, minutesAgo, rest)`: two minutes long, completed unless [rest] says otherwise. */
private fun nowCardTurnJson(id: String, minutesAgo: Int, rest: String): String {
    val startedAt = VisualFixtureData.Locale.NOW_EPOCH_MILLIS - minutesAgo * NowCardMinute
    return """{"v":1,"id":"$id","startedAt":$startedAt,"endedAt":${startedAt + 2 * NowCardMinute},"problems":[],"problemCount":0,$rest}"""
}

/** Web `AGENT_NOW_CARD_TURNS`, newest first: the card's "Last turn", then its three rows. */
private val AgentNowCardVisualTurns: List<AgentActivityTurn> =
    run {
        val reconciler = """"trigger":{"display":{"kind":"thread","channelName":"proj-raft-computer-reconciler","senderName":"Tenny"}}"""
        val summaries =
            listOf(
                nowCardTurnJson(
                    "last", 5,
                    """$reconciler,"outcome":"completed","actions":[{"kind":"read_messages","count":3},{"kind":"read_file","count":6},{"kind":"send_message","count":1}],"toolCalls":10,"messagesSent":1,"lastReplyMessageId":"visual-reply-last"""",
                ),
                nowCardTurnJson(
                    "long", 18,
                    """$reconciler,"outcome":"completed","actions":[{"kind":"read_file","count":12},{"kind":"run_command","count":7},{"kind":"edit_file","count":4},{"kind":"run_checks","count":2},{"kind":"send_message","count":1}],"toolCalls":26,"messagesSent":2,"lastReplyMessageId":"visual-reply-long"""",
                ),
                nowCardTurnJson(
                    "failed", 41,
                    """"trigger":{"display":{"kind":"channel","channelName":"proj-runtime","senderName":"Tenny"}},"outcome":"failed","actions":[{"kind":"run_command","count":3},{"kind":"read_file","count":2}],"toolCalls":5,"messagesSent":0""",
                ),
                nowCardTurnJson(
                    "short", 66,
                    """"trigger":{"display":{"kind":"dm","senderName":"xxchan"}},"outcome":"completed","actions":[{"kind":"read_messages","count":1}],"toolCalls":1,"messagesSent":0""",
                ),
            )
        requireNotNull(parseSharedAgentActivityTurnPage("""{"summaries":[${summaries.joinToString(",")}]}""")) { "visual now-card turns did not parse" }.turns
    }

@Composable
private fun AgentNowCardVisualContent() {
    val pager = LocalActivity.current.getPager() as Pager
    val instanceId = pager.pageData.params.optString("instanceId")
    val bridge = remember(pager.pagerId) { Utils.bridgeModule(pager.pagerId) }
    var lastBottom by remember { mutableIntStateOf(-1) }
    val now = VisualFixtureData.Locale.NOW_EPOCH_MILLIS
    val timeContext =
        remember {
            RaftTimeContext(
                localOffsetMinutes = VisualFixtureData.Locale.UTC_OFFSET_MINUTES,
                todayEpochDay = VisualFixtureData.Locale.TODAY_EPOCH_DAY.toLong(),
                nowEpochMillis = now,
            )
        }
    val timeContextProvider = remember { RaftTimeContextProvider(timeContext) }
    // Web: Otter online and idle, its deliveries held at a spent usage limit for three more days.
    val status =
        remember {
            SharedServerMemberStatus(
                status = AgentStatus.Online,
                presence = AgentStatus.Online.presence,
                detailKind = "idle",
                runtime = "claude",
                model = "claude-opus-5-5",
                external = false,
                deliveryHold =
                    AgentDeliveryHold(
                        reason = AgentDeliveryHoldReason.ProviderLimit,
                        providerLimitDetail = AgentProviderLimitHoldKind.QuotaExhausted,
                        untilMs = now + 3 * 24 * 60 * NowCardMinute,
                        since = now - NowCardMinute,
                    ),
            ).toRaftAgentStatusIndicatorState(nowEpochMillis = now)
        }
    val member = remember { MemberProfile(id = MemberId("visual-now-card-agent"), displayName = "Otter", handle = "otter", kind = MemberKind.Agent) }
    val summary =
        remember {
            AgentDetailSummary(id = "visual-now-card-agent", name = "otter", displayName = "Otter", status = "active", runtime = "claude", model = "claude-opus-5-5")
        }
    CompositionLocalProvider(LocalRaftTimeContextProvider provides timeContextProvider) {
        Box(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .onGloballyPositioned { coordinates ->
                            val bottom = (coordinates.positionInRoot().y + coordinates.size.height).toInt()
                            if (bottom != lastBottom) {
                                lastBottom = bottom
                                bridge.log("thread_visual_content_bounds instanceId=$instanceId contentBottomPx=$bottom")
                            }
                        }
                        // Web `<section className="w-full px-5 py-4">`.
                        .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                MembersAgentRecentActivityCard(
                    finished = AgentNowCardVisualTurns,
                    running = null,
                    otter = membersAgentRecentActivityOtter(status.status),
                    timeContext = timeContext,
                    onOpenActivity = {},
                ) {
                    // As the profile passes it (MembersAgentProfile: `itemTop = 0.dp`), with Retry (`canRestart`).
                    MembersAgentProfileStatus(
                        member = member,
                        summary = summary,
                        agentStatusObservedState = status,
                        agentStatusIndicatorState = status,
                        showActivityDetail = true,
                        timeContext = timeContext,
                        onRetry = {},
                        itemTop = 0.dp,
                        partGap = MembersAgentStatusPartGap,
                    )
                }
            }
        }
    }
}
