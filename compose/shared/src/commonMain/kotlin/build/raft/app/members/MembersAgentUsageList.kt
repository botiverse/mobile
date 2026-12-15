package build.raft.app.members

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import build.raft.app.RaftAppSpacing
import build.raft.app.RaftContentLucideIcon
import build.raft.app.RaftLucideIcon
import build.raft.app.RaftLucideIconName
import build.raft.app.data.AgentUsageResponse
import build.raft.app.data.AgentUsageView
import build.raft.app.data.DataResult
import build.raft.app.data.RaftAgentsApiClient
import build.raft.app.data.ScreenError
import build.raft.app.data.UsageUnreportedReason
import build.raft.app.data.agentUsageRequestWindow
import build.raft.app.data.agentUsageUtcDay
import build.raft.app.data.defaultNowMillis
import build.raft.app.data.formatAgentUsageChange
import build.raft.app.data.formatAgentUsagePercent
import build.raft.app.data.formatAgentUsageTokens
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.raftArgbHex
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftBanner
import build.raft.designsystem.components.RaftBannerSize
import build.raft.designsystem.components.RaftBannerStatus
import build.raft.designsystem.components.RaftButton
import build.raft.designsystem.components.RaftButtonSize
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.components.RaftDropdownMenu
import build.raft.designsystem.components.RaftMenuItem
import build.raft.designsystem.components.RaftMenuLabel
import build.raft.designsystem.components.RaftMenuSeparator
import build.raft.designsystem.components.RaftPickerTriggerButton
import build.raft.designsystem.components.RaftPickerTriggerSize
import build.raft.designsystem.components.RaftPullToRefresh
import build.raft.designsystem.components.RaftSectionEyebrow
import build.raft.designsystem.components.RaftSegment
import build.raft.designsystem.components.RaftSegmentedControl
import build.raft.designsystem.components.RaftSeparator
import build.raft.designsystem.components.RaftSkeleton
import build.raft.designsystem.components.RaftSkeletonVariant
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftSafeAreaHorizontalPadding
import build.raft.designsystem.components.rememberRaftSkeletonDelayPassed
import build.raft.designsystem.motion.rememberRaftReducedMotion
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.LocalRaftContentColor
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.tokens.RaftRadius
import build.raft.designsystem.tokens.RaftUiPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

// Members › Agents › Usage (botiverse/slock `MembersAgentUsage.tsx`, #proj-o11y:#36 step 2;
// phone layout per #proj-o11y:#63): beside Details, the listed agents with their token usage for
// a period: a summary card (the bars pick a day), then the agents ranked. A phone lists them with
// their tokens, share of the total and change, sorted from a menu; a wide window shows the web's
// table with sortable columns. One request per period for all of them; a row opens the agent's
// profile on its Usage tab.

internal object MembersUsageTestTags {
    const val ViewSwitch = "members-view-switch"
    const val ViewDetails = "members-view-details"
    const val ViewUsage = "members-view-usage"
    const val View = "members-usage-view"
    const val Summary = "members-usage-summary"
    const val SummaryHeading = "members-usage-summary-heading"
    const val CacheReads = "members-usage-cache-reads"
    const val Total = "members-usage-total"
    const val Change = "members-usage-change"
    const val Reporting = "members-usage-reporting"
    const val Loading = "members-usage-loading"
    const val Error = "members-usage-error"
    const val Retry = "members-usage-retry"
    const val ListHeading = "members-usage-list-heading"
    const val SortTrigger = "members-usage-sort"
    const val SortKeyPrefix = "members-usage-sort-key-"
    const val SortDescending = "members-usage-sort-descending"
    const val SortAscending = "members-usage-sort-ascending"
    const val HeaderPrefix = "members-usage-header-"
    const val RowPrefix = "members-usage-row-"
    const val Tokens = "members-usage-tokens"
    const val Share = "members-usage-share"
    const val ChangeCell = "members-usage-change-cell"
    const val Note = "members-usage-note"
    const val Footnote = "members-usage-footnote"
}

/** What the Members page gives the usage view; null keeps the Agents tab on Details only. */
internal data class MembersAgentUsageInputs(
    val agentsApiClient: RaftAgentsApiClient?,
    val serverId: ServerId?,
    /** The reader's role on this server (`owner` / `admin` / `member` / `guest`); null while unknown. */
    val viewerRole: String?,
    val timeContext: RaftTimeContext,
    /** A row: the agent's profile, opened on its Usage tab (web `defaultAgentTabIntent: "usage"`). */
    val onOpenAgentUsage: (MemberProfile) -> Unit,
    val nowMillisProvider: () -> Long = ::defaultNowMillis,
)

/**
 * The usage view's state, as long as the page (web `useMembersAgentUsage`): which view, the
 * period, cache reads, the sort and the loaded answers per window.
 */
internal class MembersAgentUsageListState(initialView: MembersAgentsView = MembersAgentsView.Details) {
    var agentsView by mutableStateOf(initialView)
    var view by mutableStateOf(AgentUsageView())
    var withCacheReads by mutableStateOf(false)
    var sort by mutableStateOf(MembersUsageSort.Default)
    /** Retry after a failure: forget the answers and read again. */
    var attempt by mutableIntStateOf(0)
    /** A pull to refresh: read again, keeping the answer on screen meanwhile. */
    var refresh by mutableIntStateOf(0)
    /** The last [refresh] a read finished for; behind [refresh] while the pull's read runs. */
    var refreshed by mutableIntStateOf(0)
    var settled by mutableStateOf<Pair<String, AgentUsageLoadState>?>(null)
    val cachedResponses: MutableMap<String, AgentUsageResponse> = mutableMapOf()
    /**
     * The latest answer per server and period length: shown while the window moves to a new UTC
     * day and its read runs, rather than skeleton rows.
     */
    val latestByRange: MutableMap<String, AgentUsageResponse> = mutableMapOf()

    /** A pull's read is running: the indicator shows, the answer stays. */
    val refreshing: Boolean get() = refreshed != refresh

    fun pullToRefresh() {
        refresh += 1
    }

    fun retry() {
        cachedResponses.clear()
        latestByRange.clear()
        settled = null
        attempt += 1
    }
}

/**
 * The usage window's UTC day (web `utcDay(currentTimeMs())`, read on each render there): a fixed
 * [RaftTimeContext.nowEpochMillis] (screenshots, fixtures) holds it; else the clock's, moved at
 * each UTC midnight and read again whenever the page resumes, so "Today" and the window follow
 * the date.
 */
@Composable
internal fun rememberAgentUsageUtcToday(
    timeContext: RaftTimeContext?,
    nowMillisProvider: () -> Long = ::defaultNowMillis,
): String {
    val fixed = timeContext?.nowEpochMillis
    val currentProvider by rememberUpdatedState(nowMillisProvider)
    var today by remember { mutableStateOf(agentUsageUtcDay(fixed ?: nowMillisProvider())) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(fixed, lifecycleOwner) {
        if (fixed != null) {
            today = agentUsageUtcDay(fixed)
            return@LaunchedEffect
        }
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = currentProvider()
                today = agentUsageUtcDay(now)
                delay(agentUsageMillisUntilNextUtcDay(now))
            }
        }
    }
    return if (fixed != null) agentUsageUtcDay(fixed) else today
}

/** How long from [epochMillis] until the next UTC day starts (at least 1 ms). */
internal fun agentUsageMillisUntilNextUtcDay(epochMillis: Long): Long {
    val day = 86_400_000L
    return day - ((epochMillis % day) + day) % day
}

/**
 * The one read of the usage view, made while [enabled]: `GET /agent-usage?from=&to=` without
 * `agents=`, for every agent the reader may inspect, for the window ending [today]. It reads
 * each time the view becomes active (web: the effect runs again once `enabled`), on each pull to
 * refresh and when the window moves; meanwhile the answer read before for the window (or, as the
 * day turns, the period's latest) stays on screen. A failure keeps it.
 */
@Composable
internal fun rememberMembersAgentUsageLoad(
    state: MembersAgentUsageListState,
    inputs: MembersAgentUsageInputs?,
    enabled: Boolean,
    today: String,
): AgentUsageLoadState {
    val window = remember(state.view.range, today) { agentUsageRequestWindow(state.view.range.days, today) }
    val serverKey = inputs?.serverId?.value.orEmpty()
    val cacheKey = "$serverKey\u0000${window.from}\u0000${window.to}"
    val rangeKey = "$serverKey\u0000${state.view.range.days}"
    val requestKey = "$cacheKey\u0000${state.attempt}"
    val refresh = state.refresh
    LaunchedEffect(requestKey, refresh, enabled, inputs?.agentsApiClient) {
        if (!enabled || inputs == null) return@LaunchedEffect
        val serverId = inputs.serverId?.value?.trim()?.takeIf { it.isNotEmpty() }?.let(::ServerId)
        val client = inputs.agentsApiClient
        if (serverId == null || client == null) {
            state.settled = requestKey to AgentUsageLoadState.Error
            state.refreshed = refresh
            return@LaunchedEffect
        }
        // What shows while the read runs: this window's answer, else nothing settled (the
        // period's latest answer, or the skeleton).
        val cached = state.cachedResponses[cacheKey]
        state.settled = cached?.let { requestKey to AgentUsageLoadState.Ready(it) }
        val result =
            try {
                client.agentUsage(serverId = serverId, from = window.from, to = window.to, agentId = null)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                DataResult.Error(ScreenError("agent_usage_load_failed"))
            }
        state.settled =
            requestKey to
                when (result) {
                    is DataResult.Content -> {
                        state.cachedResponses[cacheKey] = result.data
                        state.latestByRange[rangeKey] = result.data
                        AgentUsageLoadState.Ready(result.data)
                    }
                    is DataResult.Empty,
                    is DataResult.Error,
                    is DataResult.NoPermission -> cached?.let { AgentUsageLoadState.Ready(it) } ?: AgentUsageLoadState.Error
                }
        state.refreshed = refresh
    }
    val settled = state.settled
    val cached = state.cachedResponses[cacheKey]
    val latest = state.latestByRange[rangeKey]
    return when {
        settled?.first == requestKey -> settled.second
        cached != null -> AgentUsageLoadState.Ready(cached)
        latest != null -> AgentUsageLoadState.Ready(latest)
        else -> AgentUsageLoadState.Loading
    }
}

/**
 * The usage view's pull to refresh: the period read again, its answer on screen meanwhile. Not
 * while the first answer loads (its skeleton shows). The usage has no realtime, so the pull is
 * the standard one whatever `mobile_realtime_pull_refresh_off_v0` says.
 */
@Composable
internal fun MembersAgentUsagePullToRefresh(
    state: MembersAgentUsageListState,
    loadState: AgentUsageLoadState,
    content: @Composable () -> Unit,
) {
    RaftPullToRefresh(
        isRefreshing = state.refreshing,
        onRefresh = state::pullToRefresh,
        modifier = Modifier.fillMaxSize(),
        enabled = loadState !is AgentUsageLoadState.Loading,
        contentAlignment = Alignment.TopCenter,
    ) {
        content()
    }
}

/**
 * The Agents tab's Details / Usage switch (web Members `viewOptions`), with the period beside it
 * while Usage shows (web: the toolbar's period Select).
 */
@Composable
internal fun MembersAgentsViewBar(
    state: MembersAgentUsageListState,
    today: String,
    modifier: Modifier = Modifier,
) {
    val detailsLabel = stringResource(Res.string.members_view_details)
    val usageLabel = stringResource(Res.string.members_view_usage)
    val switchLabel = stringResource(Res.string.members_view_label)
    BoxWithConstraints(modifier.fillMaxWidth()) {
    // A phone's period is in the summary card, under its heading (web #18762); a table's is here.
    val showPeriod = maxWidth >= MembersUsageTableMinWidth
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .raftSafeAreaHorizontalPadding()
                .padding(start = MembersListContainerInset + RaftAppSpacing.Sm, end = MembersListContainerInset + RaftAppSpacing.Sm, top = RaftAppSpacing.Xs, bottom = RaftAppSpacing.Xs),
        horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Its accessible group name (web `members.page.view.label`), as the web's switch.
        RaftSegmentedControl(modifier = Modifier.semantics { contentDescription = switchLabel }.testTag(MembersUsageTestTags.ViewSwitch)) {
            RaftSegment(
                text = detailsLabel,
                selected = state.agentsView == MembersAgentsView.Details,
                onClick = { state.agentsView = MembersAgentsView.Details },
                icon = { RaftContentLucideIcon(RaftLucideIconName.Table2, size = 16.dp) },
                modifier = Modifier.testTag(MembersUsageTestTags.ViewDetails),
            )
            RaftSegment(
                text = usageLabel,
                selected = state.agentsView == MembersAgentsView.Usage,
                onClick = { state.agentsView = MembersAgentsView.Usage },
                icon = { RaftContentLucideIcon(RaftLucideIconName.ChartColumn, size = 16.dp) },
                modifier = Modifier.testTag(MembersUsageTestTags.ViewUsage),
            )
        }
        Spacer(Modifier.weight(1f))
        if (showPeriod && state.agentsView == MembersAgentsView.Usage) {
            AgentUsagePeriodSelect(view = state.view, today = today, onChange = { state.view = it })
        }
    }
    }
}

/** A list at least this wide shows the web's table instead of the phone's ranked rows. */
internal val MembersUsageTableMinWidth = 600.dp

/** The usage view's widest content: the web's columns all fit (its trend shows from 1040px). */
internal val MembersUsageContentMaxWidth = 1120.dp

/**
 * The body of the usage view: the summary, then the listed agents the server answered for,
 * [agents] in the page's search, sorted; or the failure with Retry, or rows of skeleton.
 */
@Composable
internal fun MembersAgentUsageBody(
    state: MembersAgentUsageListState,
    loadState: AgentUsageLoadState,
    figures: MembersUsageFigures?,
    agents: List<MemberProfile>,
    today: String,
    timeContext: RaftTimeContext,
    width: Dp,
    onOpen: (MemberProfile) -> Unit,
    onRetry: () -> Unit,
    memberAvatarResolver: RaftMemberAvatarResolver,
    bottomContentPadding: Dp,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    val table = width >= MembersUsageTableMinWidth
    val shown =
        remember(figures, agents, state.sort, table) {
            figures?.let { f -> sortMembersUsageAgents(agents.filter { it.id.value in f.rows }, f.rows, if (table) state.sort else state.sort.forPhone()) }.orEmpty()
        }
    val skeleton = rememberRaftSkeletonDelayPassed(loading = loadState is AgentUsageLoadState.Loading)
    val tableLabel = stringResource(Res.string.members_usage_table_label)
    LazyColumn(
        state = listState,
        // Keep bottom clearance in contentPadding rather than a keyed footer spacer item so the
        // initial skeleton-delay frame (figures == null && !skeleton) never anchors LazyListState
        // on a trailing key and teleports to the bottom once a multi-screen agent list loads.
        contentPadding = PaddingValues(bottom = bottomContentPadding.coerceAtLeast(0.dp)),
        modifier =
            modifier
                .widthIn(max = MembersUsageContentMaxWidth)
                .fillMaxSize()
                .raftSafeAreaHorizontalPadding()
                .padding(horizontal = MembersListContainerInset)
                // The table's name (web `members.usage.tableLabel`).
                .then(if (table) Modifier.semantics { contentDescription = tableLabel } else Modifier)
                .testTag(MembersUsageTestTags.View),
    ) {
        when {
            loadState is AgentUsageLoadState.Error ->
                item(key = "usage_error") {
                    Box(Modifier.fillMaxWidth().padding(horizontal = RaftAppSpacing.Sm, vertical = RaftAppSpacing.Md)) {
                        RaftBanner(
                            description = stringResource(Res.string.agent_usage_load_failed),
                            status = RaftBannerStatus.Warning,
                            size = RaftBannerSize.Sm,
                            modifier = Modifier.testTag(MembersUsageTestTags.Error),
                            action = {
                                RaftButton(
                                    text = stringResource(Res.string.agent_usage_retry),
                                    onClick = onRetry,
                                    variant = RaftButtonVariant.Default,
                                    size = RaftButtonSize.Md,
                                    leadingIcon = { RaftContentLucideIcon(RaftLucideIconName.RefreshCw, size = 16.dp) },
                                    modifier = Modifier.testTag(MembersUsageTestTags.Retry),
                                )
                            },
                        )
                    }
                }
            figures == null ->
                if (skeleton) {
                    item(key = "usage_loading") { MembersUsageSkeleton() }
                }
            else -> {
                item(key = "usage_summary") {
                    MembersUsageSummary(state = state, figures = figures, today = today, timeContext = timeContext, phone = !table)
                }
                item(key = "usage_heading") {
                    MembersUsageListHeading(count = shown.size, state = state, showSort = !table)
                }
                if (table) {
                    item(key = "usage_table_head") { MembersUsageTableHead(state = state, width = width) }
                }
                items(shown.size, key = { "usage_${shown[it].id.value}" }, contentType = { "usage_row" }) { index ->
                    val member = shown[index]
                    val row = figures.rows.getValue(member.id.value)
                    if (table) {
                        MembersUsageTableRow(
                            member = member,
                            row = row,
                            share = figures.share(member.id.value),
                            state = state,
                            figures = figures,
                            today = today,
                            width = width,
                            memberAvatarResolver = memberAvatarResolver,
                            onClick = { onOpen(member) },
                        )
                    } else {
                        MembersUsagePhoneRow(
                            member = member,
                            row = row,
                            share = figures.share(member.id.value),
                            memberAvatarResolver = memberAvatarResolver,
                            onClick = { onOpen(member) },
                        )
                    }
                }
                item(key = "usage_footnote") {
                    RaftText(
                        text = membersUsageFootnote(figures.visible),
                        style = RaftTheme.typography.monoMeta,
                        color = RaftTheme.colors.foregroundHint,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = RaftAppSpacing.Sm, vertical = RaftAppSpacing.Md)
                                .testTag(MembersUsageTestTags.Footnote),
                    )
                }
            }
        }
    }
}

@Composable
private fun MembersUsageSkeleton() {
    val animated = !rememberRaftReducedMotion()
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = RaftAppSpacing.Sm, vertical = RaftAppSpacing.Md)
                .testTag(MembersUsageTestTags.Loading),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RaftSkeleton(modifier = Modifier.fillMaxWidth().height(200.dp), animated = animated)
        repeat(6) {
            RaftSkeleton(modifier = Modifier.fillMaxWidth(), variant = RaftSkeletonVariant.Line, animated = animated)
        }
    }
}

/** Web `UsageSummary`: the listed agents together, the headline, agents reporting, as-of, the bars. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MembersUsageSummary(
    state: MembersAgentUsageListState,
    figures: MembersUsageFigures,
    today: String,
    timeContext: RaftTimeContext,
    phone: Boolean,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val view = state.view
    // A phone counts no cache reads (it has no switch for them); the headline says so.
    val withCacheReads = state.withCacheReads && !phone
    val total = figures.total
    val period =
        when {
            view.day == today -> stringResource(Res.string.agent_usage_period_today)
            view.day != null -> agentUsageFormattedDayName(view.day.orEmpty())
            else -> agentUsagePeriodDaysLabel(view.range.days)
        }
    RaftCard(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = RaftAppSpacing.Sm, vertical = RaftAppSpacing.Sm)
                .testTag(MembersUsageTestTags.Summary),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RaftSectionEyebrow(
                    text =
                        if (phone) {
                            membersUsageSummaryHeadingCount(figures.visible)
                        } else {
                            membersUsageSummaryHeading(figures.visible, period)
                        },
                    modifier = Modifier.align(Alignment.CenterVertically).testTag(MembersUsageTestTags.SummaryHeading),
                )
                if (phone) {
                    // The period lives here on a phone, right under (or beside) the heading.
                    Box(Modifier.align(Alignment.CenterVertically)) {
                        AgentUsagePeriodSelect(view = view, today = today, onChange = { state.view = it })
                    }
                } else {
                    AgentUsageCacheReadsToggle(
                        checked = state.withCacheReads,
                        onCheckedChange = { state.withCacheReads = it },
                        testTag = MembersUsageTestTags.CacheReads,
                    )
                }
            }
            AgentUsageHeadline(
                figures = total,
                withCacheReads = withCacheReads,
                picked = view.day != null,
                note =
                    stringResource(
                        if (withCacheReads) Res.string.members_usage_all_tokens else Res.string.members_usage_without_cache_reads
                    ),
                headlineTestTag = MembersUsageTestTags.Total,
                changeTestTag = MembersUsageTestTags.Change,
            )
            if (!phone) Row(
                modifier = Modifier.semantics(mergeDescendants = true) {}.testTag(MembersUsageTestTags.Reporting),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RaftText(
                    text = stringResource(Res.string.members_usage_reporting),
                    style = typography.footnote.copy(fontWeight = FontWeight.Medium),
                    color = colors.foregroundHint,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
                RaftText(
                    text = figures.reporting.toString(),
                    style = typography.callout.copy(fontFamily = typography.monoMeta.fontFamily, fontFeatureSettings = "tnum"),
                    color = colors.foreground,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            AgentUsageFreshness(
                figures = total,
                pickedPast = view.day != null && view.day != today,
                today = today,
                timeContext = timeContext,
                alignEnd = false,
            )
            MembersAgentUsageDayBars(
                days = total.days,
                withCacheReads = withCacheReads,
                selectedDay = view.day,
                onSelectDay = { picked -> state.view = AgentUsageView(range = view.range, day = picked) },
                figuresInLegend = phone,
            )
        }
    }
}

@Composable
private fun MembersUsageSortKey.label(): String =
    when (this) {
        MembersUsageSortKey.Tokens -> stringResource(Res.string.members_usage_column_tokens)
        MembersUsageSortKey.Share -> stringResource(Res.string.members_usage_column_share)
        MembersUsageSortKey.PerTurn -> stringResource(Res.string.agent_usage_per_turn)
        MembersUsageSortKey.Change -> stringResource(Res.string.members_usage_sort_change)
        MembersUsageSortKey.Context -> stringResource(Res.string.agent_usage_context)
        MembersUsageSortKey.Name -> stringResource(Res.string.members_usage_sort_name)
    }

/**
 * The line over the agents: "Agents 12", and on a phone the Sort menu at its end ("↓ Tokens ▾",
 * #proj-o11y:#63): Tokens, Per turn, Change or Name, then the order (highest or lowest first;
 * A to Z or Z to A).
 */
@Composable
private fun MembersUsageListHeading(
    count: Int,
    state: MembersAgentUsageListState,
    showSort: Boolean,
) {
    val colors = RaftTheme.colors
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = MembersListMachineLabelInset, end = RaftAppSpacing.Sm, top = RaftAppSpacing.Sm)
                .testTag(MembersUsageTestTags.ListHeading),
        horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { heading() },
            horizontalArrangement = Arrangement.spacedBy(RaftAppSpacing.Sm),
        ) {
            RaftText(
                text = stringResource(Res.string.members_section_agents),
                style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
                color = colors.foregroundHint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
            )
            RaftText(
                text = count.toString(),
                style = RaftTheme.typography.monoMeta,
                color = colors.foregroundHint,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
        }
        if (showSort) MembersUsageSortMenu(state)
    }
}

/**
 * The sort (web #18762 `MembersUsageSortMenu`): a picker trigger that shows the key, filled once off
 * the default, its arrows wide to narrow for highest (or Z) first; the menu holds the key under
 * "Sort", then the order. A new key starts at its own first order.
 */
@Composable
private fun MembersUsageSortMenu(state: MembersAgentUsageListState) {
    var expanded by remember { mutableStateOf(false) }
    // A table's Share or Context sort reads as Tokens here (the menu has neither).
    val sort = state.sort.forPhone()
    val keyLabel = sort.key.label()
    val orderLabel = sort.orderLabel()
    val name = stringResource(Res.string.members_usage_sort_label, keyLabel, orderLabel)
    Box {
        RaftPickerTriggerButton(
            onClick = { expanded = true },
            hasValue = sort != MembersUsageSort.Default,
            size = RaftPickerTriggerSize.Default,
            horizontalPadding = 10.dp,
            contentGap = 6.dp,
            modifier =
                Modifier
                    .semantics { contentDescription = name }
                    .testTag(MembersUsageTestTags.SortTrigger),
        ) {
            RaftContentLucideIcon(
                if (sort.descending) RaftLucideIconName.ArrowDownWideNarrow else RaftLucideIconName.ArrowUpNarrowWide,
                size = 14.dp,
            )
            RaftText(
                text = keyLabel,
                style = RaftTheme.typography.control.copy(fontWeight = FontWeight.SemiBold),
                color = LocalRaftContentColor.current,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // The trigger's name says key and order ("Sort: Tokens, Highest first").
                modifier = Modifier.clearAndSetSemantics {},
            )
            RaftContentLucideIcon(RaftLucideIconName.ChevronDown, size = 12.dp)
        }
        RaftDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            minWidth = 200.dp,
            offset = 4.dp,
            alignEnd = true,
        ) {
            RaftMenuLabel(stringResource(Res.string.list_toolbar_sort))
            MembersUsageMenuSortKeys.forEach { key ->
                RaftMenuItem(
                    text = key.label(),
                    checked = sort.key == key,
                    onClick = {
                        expanded = false
                        if (sort.key != key) state.sort = MembersUsageSort.first(key)
                    },
                    modifier = Modifier.testTag("${MembersUsageTestTags.SortKeyPrefix}${key.name}"),
                )
            }
            RaftMenuSeparator()
            // The key's first order leads: highest first, or A to Z.
            val first = MembersUsageSort.first(sort.key).descending
            listOf(first, !first).forEach { descending ->
                val option = sort.copy(descending = descending)
                RaftMenuItem(
                    text = option.orderLabel(),
                    checked = sort.descending == descending,
                    onClick = {
                        expanded = false
                        state.sort = option
                    },
                    modifier = Modifier.testTag(if (descending) MembersUsageTestTags.SortDescending else MembersUsageTestTags.SortAscending),
                )
            }
        }
    }
}

@Composable
private fun MembersUsageSort.orderLabel(): String =
    when {
        key == MembersUsageSortKey.Name && !descending -> stringResource(Res.string.members_usage_sort_name_asc)
        key == MembersUsageSortKey.Name -> stringResource(Res.string.members_usage_sort_name_desc)
        descending -> stringResource(Res.string.members_usage_sort_highest_first)
        else -> stringResource(Res.string.members_usage_sort_lowest_first)
    }

@Composable
private fun UsageUnreportedReason.membersUsageNote(): String =
    when (this) {
        UsageUnreportedReason.ComputerTooOld -> stringResource(Res.string.members_usage_computer_too_old)
        UsageUnreportedReason.NoComputer -> stringResource(Res.string.members_usage_no_computer)
        UsageUnreportedReason.RuntimeNoUsage -> stringResource(Res.string.members_usage_runtime_no_usage)
        // An older server's "unknown" reads "No usage yet", as before it told them apart.
        UsageUnreportedReason.NotRun, UsageUnreportedReason.Unknown -> stringResource(Res.string.members_usage_no_usage_yet)
    }

private val MembersUsageRowShape = RoundedCornerShape(8.dp)

/**
 * A phone's row (web #18762 `UsagePhoneRow`): the avatar, the name with the tokens at its end; under
 * them the share of the total as a bar and the change in a 72dp box at the end. The share is said,
 * not shown, for a screen reader. An agent with no usage says why, its tokens "—".
 */
@Composable
private fun MembersUsagePhoneRow(
    member: MemberProfile,
    row: MembersUsageRow,
    share: Double?,
    memberAvatarResolver: RaftMemberAvatarResolver,
    onClick: () -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val dash = stringResource(Res.string.agent_usage_no_value)
    val shareLabel = stringResource(Res.string.members_usage_column_share)
    val shareText = share?.let { formatAgentUsagePercent(it) } ?: dash
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .raftClickable(onClick = onClick, shape = MembersUsageRowShape)
                .padding(horizontal = RaftAppSpacing.Sm, vertical = 10.dp)
                .testTag("${MembersUsageTestTags.RowPrefix}${member.id.value}"),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        MembersAvatar(member = member, avatarSize = 28.dp, showStatusOverlay = false, memberAvatarResolver = memberAvatarResolver)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RaftText(
                    text = member.usageName(),
                    style = typography.callout.copy(fontWeight = FontWeight.Medium),
                    color = colors.foreground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).alignByBaseline(),
                )
                RaftText(
                    text = row.tokens?.let(::formatAgentUsageTokens) ?: dash,
                    style = typography.monoMeta.copy(fontFeatureSettings = "tnum"),
                    color = colors.foreground,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline().testTag(MembersUsageTestTags.Tokens),
                )
            }
            val reason = row.noUsage
            if (reason != null) {
                RaftText(
                    text = reason.membersUsageNote(),
                    style = typography.footnote,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(MembersUsageTestTags.Note),
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    MembersUsageShareBar(
                        share = share,
                        modifier =
                            Modifier
                                .weight(1f)
                                .semantics { contentDescription = "$shareLabel $shareText" }
                                .testTag(MembersUsageTestTags.Share),
                    )
                    MembersUsageChange(change = row.change, modifier = Modifier.width(72.dp))
                }
            }
        }
    }
}

/**
 * The share of the total as a bar (web `ShareBar`): Meter's track and sticker fill, 6dp, the info
 * hue with a 1.5dp ink edge on `fill-medium`. Not a Meter: a share is no allowance.
 */
@Composable
private fun MembersUsageShareBar(share: Double?, modifier: Modifier = Modifier) {
    val colors = RaftTheme.colors
    val fraction = (share ?: 0.0).coerceIn(0.0, 1.0).toFloat()
    val shape = RoundedCornerShape(RaftRadius.Sticker)
    BoxWithConstraints(
        modifier
            .height(6.dp)
            .clip(shape)
            .background(colors.fillMedium, shape),
    ) {
        if (share != null && share > 0.0) {
            Box(
                Modifier
                    .width(maxOf(6.dp, maxWidth * fraction))
                    .fillMaxHeight()
                    .clip(shape)
                    .background(RaftUiPalette.info, shape)
                    .border(1.5.dp, RaftUiPalette.stickerInk, shape),
            )
        }
    }
}

/** The change against the prior period: ↗ / ↘ and "+12%", or "—". */
@Composable
private fun MembersUsageChange(change: Double?, modifier: Modifier = Modifier) {
    val colors = RaftTheme.colors
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {}.testTag(MembersUsageTestTags.ChangeCell),
        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (change != null) {
            RaftLucideIcon(
                if (change >= 0.0) RaftLucideIconName.ArrowUpRight else RaftLucideIconName.ArrowDownRight,
                modifier = Modifier.size(12.dp).clearAndSetSemantics {},
                color = raftArgbHex(colors.foregroundMuted),
            )
        }
        RaftText(
            text = change?.let(::formatAgentUsageChange) ?: stringResource(Res.string.agent_usage_no_value),
            style = RaftTheme.typography.monoMeta.copy(fontFeatureSettings = "tnum"),
            color = colors.foreground,
            maxLines = 1,
        )
    }
}

// The table's tracks (web `COL`): below 760dp of list Per turn and Context give way, below 1040dp the trend.
private val ColTokens = 104.dp
private val ColShare = 60.dp
private val ColPerTurn = 84.dp
private val ColContext = 70.dp
private val ColChange = 124.dp
private val ColTrend = 84.dp
private val TableWithDetailsMinWidth = 760.dp
private val TableWithTrendMinWidth = 1040.dp
private val TrendWidth = 80.dp
private val TrendHeight = 20.dp

@Composable
private fun RowScope.TableCell(width: Dp, content: @Composable () -> Unit) {
    Box(Modifier.width(width), contentAlignment = Alignment.CenterEnd) { content() }
}

/** The table's heading line: every column sorts (web `SortHeading`), Share too (it orders as Tokens, with its own arrow). */
@Composable
private fun MembersUsageTableHead(state: MembersAgentUsageListState, width: Dp) {
    val view = state.view
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                SortHeading(MembersUsageSortKey.Name, stringResource(Res.string.members_usage_column_agent), state, alignEnd = false, tag = "name")
            }
            TableCell(ColTokens) { SortHeading(MembersUsageSortKey.Tokens, stringResource(Res.string.members_usage_column_tokens), state, tag = "tokens") }
            TableCell(ColShare) { SortHeading(MembersUsageSortKey.Share, stringResource(Res.string.members_usage_column_share), state, tag = "share") }
            if (width >= TableWithDetailsMinWidth) {
                TableCell(ColPerTurn) { SortHeading(MembersUsageSortKey.PerTurn, stringResource(Res.string.agent_usage_per_turn), state, tag = "perTurn") }
                TableCell(ColContext) { SortHeading(MembersUsageSortKey.Context, stringResource(Res.string.agent_usage_context), state, tag = "context") }
            }
            TableCell(ColChange) {
                SortHeading(
                    MembersUsageSortKey.Change,
                    stringResource(if (view.day != null) Res.string.members_usage_column_vs_day else Res.string.members_usage_column_vs_prior),
                    state,
                    tag = "change",
                )
            }
            if (width >= TableWithTrendMinWidth) {
                Box(Modifier.width(ColTrend).padding(start = 4.dp)) {
                    RaftText(
                        text = agentUsagePeriodDaysLabel(view.range.days),
                        style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
                        color = RaftTheme.colors.foregroundHint,
                        maxLines = 1,
                    )
                }
            }
        }
        RaftSeparator()
    }
}

@Composable
private fun SortHeading(
    key: MembersUsageSortKey,
    label: String,
    state: MembersAgentUsageListState,
    tag: String,
    alignEnd: Boolean = true,
) {
    val colors = RaftTheme.colors
    val active = state.sort.key == key
    Row(
        modifier =
            Modifier
                .raftClickable(
                    onClick = {
                        val current = state.sort
                        state.sort = if (current.key == key) current.copy(descending = !current.descending) else MembersUsageSort.first(key)
                    },
                    shape = RoundedCornerShape(4.dp),
                    selected = active,
                )
                .padding(horizontal = 2.dp, vertical = 2.dp)
                .testTag("${MembersUsageTestTags.HeaderPrefix}$tag"),
        horizontalArrangement = Arrangement.spacedBy(2.dp, if (alignEnd) Alignment.End else Alignment.Start),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RaftText(
            text = label,
            style = RaftTheme.typography.footnote.copy(fontWeight = FontWeight.Bold),
            color = if (active) colors.foreground else colors.foregroundHint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (active) {
            RaftLucideIcon(
                RaftLucideIconName.ArrowRight,
                modifier = Modifier.size(12.dp).rotate(if (state.sort.descending) 90f else -90f).clearAndSetSemantics {},
                color = raftArgbHex(colors.foreground),
            )
        }
    }
}

@Composable
private fun MembersUsageTableRow(
    member: MemberProfile,
    row: MembersUsageRow,
    share: Double?,
    state: MembersAgentUsageListState,
    figures: MembersUsageFigures,
    today: String,
    width: Dp,
    memberAvatarResolver: RaftMemberAvatarResolver,
    onClick: () -> Unit,
) {
    val colors = RaftTheme.colors
    val typography = RaftTheme.typography
    val dash = stringResource(Res.string.agent_usage_no_value)
    val meta = typography.monoMeta.copy(fontFeatureSettings = "tnum")
    Column {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .raftClickable(onClick = onClick, shape = MembersUsageRowShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("${MembersUsageTestTags.RowPrefix}${member.id.value}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MembersAvatar(member = member, avatarSize = 24.dp, showStatusOverlay = false, memberAvatarResolver = memberAvatarResolver)
                Column(Modifier.weight(1f)) {
                    RaftText(
                        text = member.usageName(),
                        style = typography.callout.copy(fontWeight = FontWeight.Medium),
                        color = colors.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    row.noUsage?.let { reason ->
                        RaftText(
                            text = reason.membersUsageNote(),
                            style = typography.caption,
                            color = colors.foregroundHint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag(MembersUsageTestTags.Note),
                        )
                    }
                }
            }
            TableCell(ColTokens) {
                RaftText(
                    text = row.tokens?.let(::formatAgentUsageTokens) ?: dash,
                    style = meta,
                    color = colors.foreground,
                    maxLines = 1,
                    modifier = Modifier.testTag(MembersUsageTestTags.Tokens),
                )
            }
            TableCell(ColShare) {
                RaftText(
                    text = share?.let { formatAgentUsagePercent(it) } ?: dash,
                    style = meta,
                    color = colors.foregroundMuted,
                    maxLines = 1,
                    modifier = Modifier.testTag(MembersUsageTestTags.Share),
                )
            }
            if (width >= TableWithDetailsMinWidth) {
                TableCell(ColPerTurn) {
                    RaftText(text = row.perTurn?.let(::formatAgentUsageTokens) ?: dash, style = meta, color = colors.foregroundMuted, maxLines = 1)
                }
                TableCell(ColContext) {
                    val context = row.context
                    val percent = context?.let { formatAgentUsagePercent(it.used.toDouble() / it.window.toDouble(), maxFractionDigits = 0) }
                    // Web's title on the cell ("96K of 200K"), said after the percent.
                    val title =
                        context?.let {
                            stringResource(Res.string.members_usage_context_title, formatAgentUsageTokens(it.used.toDouble()), formatAgentUsageTokens(it.window.toDouble()))
                        }
                    RaftText(
                        text = percent ?: dash,
                        style = meta,
                        color = colors.foregroundMuted,
                        maxLines = 1,
                        modifier = if (title != null) Modifier.semantics { contentDescription = "$percent, $title" } else Modifier,
                    )
                }
            }
            TableCell(ColChange) { MembersUsageChange(change = row.change) }
            if (width >= TableWithTrendMinWidth) {
                val days = figures.total.days
                val mark = state.view.day?.let { day -> days.indexOfFirst { it.day == day } } ?: (days.size - 1)
                val partial = days.indexOfFirst { it.partial }
                Box(Modifier.width(ColTrend).padding(start = 4.dp), contentAlignment = Alignment.CenterStart) {
                    MembersUsageTrend(values = row.trend, mark = mark, partial = partial)
                }
            }
        }
        RaftSeparator()
    }
}

/**
 * Web `Trend`: a day's tokens over the range as a line, the picked day (else the last) marked.
 * Today, still in progress, is the last point: its segment dashed and its dot hollow, so a partial
 * day doesn't read as a drop. Decorative: the row's figures say it.
 */
@Composable
private fun MembersUsageTrend(values: List<Long?>, mark: Int, partial: Int) {
    val line = RaftUiPalette.paletteLavender600
    val ink = RaftUiPalette.stickerInk
    Canvas(Modifier.size(TrendWidth, TrendHeight).clearAndSetSemantics {}) {
        val max = maxOf(1L, values.maxOf { it ?: 0L }).toFloat()
        val pad = 2.dp.toPx()
        val step = (size.width - 2 * pad) / maxOf(1, values.size - 1)
        val points =
            values.mapIndexed { index, value ->
                value?.let { Offset(pad + index * step, size.height - 3.dp.toPx() - (size.height - 6.dp.toPx()) * it / max) }
            }
        val strokeWidth = 2.dp.toPx()
        fun polyline(list: List<Offset>, effect: PathEffect?) {
            if (list.size < 2) return
            val path = Path().apply {
                moveTo(list.first().x, list.first().y)
                list.drop(1).forEach { lineTo(it.x, it.y) }
            }
            drawPath(path, line, style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect))
        }
        val wholeEnd = if (partial < 0) points.size else partial
        polyline(points.take(wholeEnd).filterNotNull(), null)
        if (partial > 0) {
            val a = points.getOrNull(partial - 1)
            val b = points.getOrNull(partial)
            if (a != null && b != null) polyline(listOf(a, b), PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
        }
        val lastKnown = points.indexOfLast { it != null }
        val markIndex = if (points.getOrNull(mark) != null) mark else lastKnown
        val marked = points.getOrNull(markIndex) ?: return@Canvas
        val radius = 2.5.dp.toPx()
        if (markIndex == partial) {
            drawCircle(line, radius, marked, style = Stroke(1.5.dp.toPx()))
        } else {
            drawCircle(line, radius, marked)
            drawCircle(ink, radius, marked, style = Stroke(1.dp.toPx()))
        }
    }
}

@Composable
private fun membersUsageSummaryHeading(count: Int, period: String): String =
    when (agentUsagePluralForm(count.toLong())) {
        AgentUsagePluralForm.One -> stringResource(Res.string.members_usage_summary_heading_one, count, period)
        AgentUsagePluralForm.Few -> stringResource(Res.string.members_usage_summary_heading_few, count, period)
        AgentUsagePluralForm.Other -> stringResource(Res.string.members_usage_summary_heading_other, count, period)
    }

@Composable
private fun membersUsageFootnote(count: Int): String =
    when (agentUsagePluralForm(count.toLong())) {
        AgentUsagePluralForm.One -> stringResource(Res.string.members_usage_footnote_one, count)
        AgentUsagePluralForm.Few -> stringResource(Res.string.members_usage_footnote_few, count)
        AgentUsagePluralForm.Other -> stringResource(Res.string.members_usage_footnote_other, count)
    }

@Composable
private fun membersUsageSummaryHeadingCount(count: Int): String =
    when (agentUsagePluralForm(count.toLong())) {
        AgentUsagePluralForm.One -> stringResource(Res.string.members_usage_summary_heading_count_one, count)
        AgentUsagePluralForm.Few -> stringResource(Res.string.members_usage_summary_heading_count_few, count)
        AgentUsagePluralForm.Other -> stringResource(Res.string.members_usage_summary_heading_count_other, count)
    }
